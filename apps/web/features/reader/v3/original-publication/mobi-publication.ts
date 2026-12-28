import {
  READER_SAFETY_RULE_IDS,
  type ReaderReadingProgression,
  type ReaderWritingMode,
  type ReaderSafetyRuleId,
  type ReflowableFormat
} from '@shuku/reader-core';
import { createLocalPublication, type ReadiumPublication } from './local-publication';
import { chapterEntriesToToc, chaptersFromMobi } from './chapter-core';
import { MobiWorkerClient } from './mobi-worker-client';
import {
  preflightReflowableXml,
  rejectReaderSafety,
  ReaderSafetyPolicyError,
  rewriteAuthoredDocumentReferences,
  sanitizeAuthoredCss,
  sanitizeAuthoredMarkup
} from '../security/reader-safety-policy';

const MOBI_FORMATS: readonly ReflowableFormat[] = ['mobi', 'azw', 'azw3', 'prc'];

function safeInternalHref(index: number): string {
  return `mobi/resource-${index}.xhtml`;
}

function decodeResourceText(bytes: Uint8Array, failureRuleId: ReaderSafetyRuleId): string {
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch (cause) {
    rejectReaderSafety(failureRuleId, { cause });
  }
}

async function sanitizeMarkup(
  bytes: Uint8Array,
  title: string,
  resolveAssetUrl: (sourceName: string) => Promise<string | null>,
  mediaType: 'text/html' | 'image/svg+xml' = 'text/html',
  failureRuleId: ReaderSafetyRuleId = READER_SAFETY_RULE_IDS.REFLOWABLE_REQUIRED_READING_ORDER_MARKUP
): Promise<Uint8Array> {
  const source = preflightReflowableXml(
    decodeResourceText(bytes, failureRuleId)
  );
  // MOBI6 and PalmDOC commonly contain valid HTML which is not XHTML.
  // Parse with the HTML algorithm, then serialize the sanitized DOM as the
  // XHTML bytes expected by the local Readium Publication.
  const document = new DOMParser().parseFromString(source, mediaType);
  if (!document.documentElement || document.querySelector('parsererror')
    || (mediaType === 'text/html' && !document.body)) {
    rejectReaderSafety(failureRuleId);
  }
  for (const legacy of [...document.querySelectorAll('*')].filter((element) => element.localName.includes(':'))) {
    const replacement = document.createElement('span');
    for (const attribute of [...legacy.attributes]) {
      if (!attribute.name.includes(':') && attribute.name.toLowerCase() !== 'xmlns') {
        replacement.setAttribute(attribute.name, attribute.value);
      }
    }
    replacement.append(...legacy.childNodes);
    legacy.replaceWith(replacement);
  }
  sanitizeAuthoredMarkup(document);
  await rewriteAuthoredDocumentReferences(document, async (value) => {
    const raw = value.split('#', 1)[0] ?? '';
    const key = raw.replace(/^\.\//, '');
    return resolveAssetUrl(key);
  });
  if (mediaType === 'image/svg+xml') {
    return new TextEncoder().encode(new XMLSerializer().serializeToString(document));
  }
  let head = document.querySelector('head');
  if (!head) {
    head = document.createElementNS('http://www.w3.org/1999/xhtml', 'head');
    document.documentElement.prepend(head);
  }
  if (!head.querySelector('title')) {
    const titleElement = document.createElementNS('http://www.w3.org/1999/xhtml', 'title');
    titleElement.textContent = title;
    head.append(titleElement);
  }
  return new TextEncoder().encode(new XMLSerializer().serializeToString(document));
}

async function rewriteCssUrls(
  source: string,
  resolveAssetUrl: (sourceName: string, ancestors?: ReadonlySet<number>) => Promise<string | null>,
  ancestors: ReadonlySet<number>
): Promise<string> {
  return sanitizeAuthoredCss(source, (raw) => resolveAssetUrl(raw, ancestors));
}

/** Opens MOBI/AZW/AZW3/PRC through the same mobi-core C ABI used by native apps. */
export async function openMobiPublication(
  blob: Blob,
  format: ReflowableFormat,
  fallbackTitle: string,
  readingProgression: ReaderReadingProgression,
  writingMode: ReaderWritingMode,
  signal?: AbortSignal
): Promise<ReadiumPublication> {
  if (!MOBI_FORMATS.includes(format)) throw new Error('MOBI_FORMAT_INVALID');
  const client = new MobiWorkerClient(signal);
  const objectUrls = new Map<string, string>();
  try {
    const opened = await client.open(blob, `publication.${format}`);
    if (opened.readingOrder.length === 0 || new Set(opened.readingOrder).size !== opened.readingOrder.length) {
      throw new Error('PUBLICATION_STRUCTURE_INVALID');
    }
    const resourceByIndex = new Map(opened.resources.map((resource) => [resource.index, {
      ...resource,
      mediaType: resource.mediaType.split(';', 1)[0]?.trim().toLowerCase() || 'application/octet-stream'
    }]));
    if (resourceByIndex.size !== opened.resources.length) throw new Error('PUBLICATION_STRUCTURE_INVALID');
    for (const resource of opened.resources) {
      if (!resource.sourceName.trim()) throw new Error('PUBLICATION_STRUCTURE_INVALID');
    }
    const readingOrderSet = new Set(opened.readingOrder);
    if (opened.readingOrder.some((index) => !resourceByIndex.has(index))) {
      throw new Error('MOBI_READING_ORDER_INVALID');
    }
    const resourceByName = new Map<string, number>();
    for (const resource of opened.resources) {
      resourceByName.set(resource.sourceName, resource.index);
      resourceByName.set(resource.sourceName.split('/').pop() ?? resource.sourceName, resource.index);
    }
    const rawReads = new Map<number, Promise<Uint8Array>>();
    const markupReads = new Map<number, Promise<Uint8Array>>();
    const preparedReads = new Map<number, Promise<Uint8Array>>();
    const assetUrls = new Map<number, Promise<string | null>>();
    const readResource = (resourceIndex: number): Promise<Uint8Array> => {
      const existing = rawReads.get(resourceIndex);
      if (existing) return existing;
      const resource = resourceByIndex.get(resourceIndex);
      if (!resource) return Promise.reject(new Error('MOBI_RESOURCE_MISSING'));
      const pending = client.read(resourceIndex).then((bytes) => {
        if (bytes.byteLength !== resource.decodedLength) {
          rejectReaderSafety(readingOrderSet.has(resourceIndex)
            ? READER_SAFETY_RULE_IDS.REFLOWABLE_REQUIRED_READING_ORDER_MARKUP
            : READER_SAFETY_RULE_IDS.REFLOWABLE_OPTIONAL_RESOURCE_FAILURE);
        }
        return new Uint8Array(bytes);
      });
      rawReads.set(resourceIndex, pending);
      return pending;
    };
    const readPreparedResource = (
      resourceIndex: number,
      ancestors: ReadonlySet<number> = new Set()
    ): Promise<Uint8Array> => {
      const existing = preparedReads.get(resourceIndex);
      if (existing) return existing;
      const pending = (async () => {
        const resource = resourceByIndex.get(resourceIndex);
        if (!resource) throw new Error('MOBI_RESOURCE_MISSING');
        let bytes = await readResource(resourceIndex);
        if (resource.mediaType === 'text/css') {
          const nextAncestors = new Set(ancestors);
          nextAncestors.add(resourceIndex);
          bytes = new TextEncoder().encode(await rewriteCssUrls(
            decodeResourceText(bytes, READER_SAFETY_RULE_IDS.REFLOWABLE_OPTIONAL_RESOURCE_FAILURE),
            resolveAssetUrl,
            nextAncestors
          ));
        } else if (resource.mediaType === 'image/svg+xml') {
          const nextAncestors = new Set(ancestors);
          nextAncestors.add(resourceIndex);
          bytes = await sanitizeMarkup(
            bytes, '', (raw) => resolveAssetUrl(raw, nextAncestors), 'image/svg+xml',
            READER_SAFETY_RULE_IDS.REFLOWABLE_OPTIONAL_RESOURCE_FAILURE
          );
        }
        return bytes;
      })();
      preparedReads.set(resourceIndex, pending);
      return pending;
    };
    const resolveAssetUrl = (sourceName: string, ancestors: ReadonlySet<number> = new Set()): Promise<string | null> => {
      const normalized = sourceName.replace(/^\.\//, '').split('#', 1)[0] ?? '';
      const resourceIndex = resourceByName.get(normalized) ?? resourceByName.get(normalized.split('/').pop() ?? '');
      if (resourceIndex === undefined || readingOrderSet.has(resourceIndex) || ancestors.has(resourceIndex)) {
        return Promise.resolve(null);
      }
      const existing = assetUrls.get(resourceIndex);
      if (existing) return existing;
      const pending = (async () => {
        const resource = resourceByIndex.get(resourceIndex);
        if (!resource) return null;
        let bytes: Uint8Array;
        try {
          bytes = await readPreparedResource(resourceIndex, ancestors);
        } catch (cause) {
          if (cause instanceof ReaderSafetyPolicyError && cause.action === 'BLOCK_RESOURCE') return null;
          throw cause;
        }
        const url = URL.createObjectURL(new Blob([Uint8Array.from(bytes).buffer], { type: resource.mediaType }));
        objectUrls.set(url, resource.mediaType);
        return url;
      })();
      assetUrls.set(resourceIndex, pending);
      return pending;
    };
    const readingOrder = opened.readingOrder.map((resourceIndex, position) => {
      const resource = resourceByIndex.get(resourceIndex);
      if (!resource) throw new Error('MOBI_READING_ORDER_INVALID');
      const title = opened.toc.find((entry) => entry.resourceIndex === resourceIndex)?.title ?? `Section ${position + 1}`;
      return {
        href: safeInternalHref(resourceIndex),
        type: 'application/xhtml+xml',
        title,
        size: resource.decodedLength,
        positionLength: resource.decodedLength,
        read: () => {
          const existing = markupReads.get(resourceIndex);
          if (existing) return existing;
          const pending = readResource(resourceIndex).then((bytes) => sanitizeMarkup(bytes, title, resolveAssetUrl));
          markupReads.set(resourceIndex, pending);
          return pending;
        }
      };
    });
    const chapterResult = await chaptersFromMobi(opened.toc.map((entry) => ({
      parentIndex: entry.parentIndex,
      title: entry.title,
      targetHref: resourceByIndex.has(entry.resourceIndex)
        ? (() => {
          const href = safeInternalHref(entry.resourceIndex);
          return entry.fragment ? `${href}#${encodeURIComponent(entry.fragment)}` : href;
        })()
        : null
    })));
    const toc = chapterEntriesToToc(chapterResult.entries);
    return createLocalPublication({
      title: opened.title ?? fallbackTitle,
      language: opened.language,
      readingProgression,
      writingMode,
      readingOrder,
      toc,
      extraResources: [...resourceByIndex.values()]
        .filter((resource) => !readingOrderSet.has(resource.index))
        .map((resource) => ({
          href: `mobi/resource-${resource.index}`,
          type: resource.mediaType,
          size: resource.decodedLength,
          read: () => readPreparedResource(resource.index)
        })),
      // Native Readium uses the libmobi part names. Keep the Web navigator's
      // internal links private when creating cross-device comic positions.
      chapterHrefs: new Map(opened.readingOrder.map(index => [
        safeInternalHref(index), resourceByIndex.get(index)!.sourceName
      ])),
      assetTypes: objectUrls,
      onClose: () => {
        for (const url of objectUrls.keys()) URL.revokeObjectURL(url);
        void client.close().catch(() => client.terminate());
      }
    });
  } catch (cause) {
    client.terminate();
    for (const url of objectUrls.keys()) URL.revokeObjectURL(url);
    throw cause;
  }
}
