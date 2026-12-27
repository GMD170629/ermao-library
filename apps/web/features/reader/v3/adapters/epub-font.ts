import { type ReaderPreferences, type ReaderFontFamily } from '@shuku/reader-core';
import { readerStyleAssets } from '../../../../lib/reader/v5-storage';
import { withBasePath } from '../../../../lib/base-path';

export type EpubFontResolution = {
  stack: string;
  source: 'system' | 'embedded' | 'fallback';
  localFaces?: string;
  release?: () => void;
  embedded?: { family: string; url: string; release?: () => void };
};

type FontProfile = {
  systemFamilies: string[];
  generic: 'sans-serif' | 'serif';
  embeddedFamily: string;
  embeddedUrl: string;
};

const profiles: Record<ReaderFontFamily, FontProfile> = {
  pingfang: { systemFamilies: ['PingFang SC', 'Hiragino Sans GB'], generic: 'sans-serif', embeddedFamily: 'Shuku Reader Sans', embeddedUrl: withBasePath('/fonts/reader/sans.woff2') },
  songti: { systemFamilies: ['Songti SC', 'STSong', 'SimSun'], generic: 'serif', embeddedFamily: 'Shuku Reader Songti', embeddedUrl: withBasePath('/fonts/reader/songti.woff2') },
  kaiti: { systemFamilies: ['Kaiti SC', 'STKaiti', 'KaiTi'], generic: 'serif', embeddedFamily: 'Shuku Reader Kaiti', embeddedUrl: withBasePath('/fonts/reader/kaiti.woff2') }
};

function quotedStack(families: string[], generic: FontProfile['generic']) {
  return [...families.map((family) => `"${family}"`), generic].join(', ');
}

export function fallbackEpubFont(family: ReaderFontFamily): EpubFontResolution {
  const profile = profiles[family];
  return { stack: quotedStack(profile.systemFamilies, profile.generic), source: 'fallback' };
}

export type ResolveEpubFontOptions = {
  signal: AbortSignal;
  fetch?: typeof globalThis.fetch;
  fontSet?: Pick<FontFaceSet, 'check'> | null;
  FontFace?: typeof globalThis.FontFace;
  document?: Document | null;
  timeoutMs?: number;
  createObjectURL?: (blob: Blob) => string;
  revokeObjectURL?: (url: string) => void;
};

function canvasDetectsFont(document: Document, family: string) {
  const canvas = document.createElement('canvas');
  const context = canvas.getContext('2d');
  if (!context) return false;
  const sample = 'mmmmmmmmmmWWWWW汉字';
  return ['monospace', 'sans-serif', 'serif'].some((baseline) => {
    context.font = `72px ${baseline}`;
    const fallbackWidth = context.measureText(sample).width;
    context.font = `72px "${family}", ${baseline}`;
    return Math.abs(context.measureText(sample).width - fallbackWidth) > 0.01;
  });
}

function systemFontAvailable(family: string, options: ResolveEpubFontOptions) {
  if (options.fontSet) {
    try {
      return options.fontSet.check(`16px "${family}"`, '汉字');
    } catch {
      return false;
    }
  }
  try {
    return options.document ? canvasDetectsFont(options.document, family) : false;
  } catch {
    return false;
  }
}

function combineSignals(first: AbortSignal, second: AbortSignal) {
  if (typeof AbortSignal.any === 'function') return AbortSignal.any([first, second]);
  const controller = new AbortController();
  const abort = () => controller.abort();
  if (first.aborted || second.aborted) controller.abort();
  else {
    first.addEventListener('abort', abort, { once: true });
    second.addEventListener('abort', abort, { once: true });
  }
  return controller.signal;
}

export async function resolveEpubFont(family: ReaderFontFamily, options: ResolveEpubFontOptions): Promise<EpubFontResolution> {
  const profile = profiles[family];
  const systemFamily = profile.systemFamilies.find((candidate) => systemFontAvailable(candidate, options));
  if (systemFamily) {
    return { stack: quotedStack([systemFamily, ...profile.systemFamilies.filter((candidate) => candidate !== systemFamily)], profile.generic), source: 'system' };
  }

  const timeoutController = new AbortController();
  const timeout = setTimeout(() => timeoutController.abort(), options.timeoutMs ?? 10_000);
  const signal = combineSignals(options.signal, timeoutController.signal);
  try {
    const response = await (options.fetch ?? globalThis.fetch)(profile.embeddedUrl, { signal, cache: 'force-cache' });
    if (!response.ok) throw new Error(`Reader font failed (${response.status})`);
    const bytes = await response.arrayBuffer();
    if (options.FontFace) await new options.FontFace(profile.embeddedFamily, bytes).load();
    if (options.signal.aborted) throw new DOMException('The operation was aborted', 'AbortError');
    const objectUrl = options.createObjectURL?.(new Blob([bytes], { type: 'font/woff2' }));
    let released = false;
    return {
      stack: `"${profile.embeddedFamily}", ${quotedStack(profile.systemFamilies, profile.generic)}`,
      source: 'embedded',
      embedded: {
        family: profile.embeddedFamily,
        url: objectUrl ?? profile.embeddedUrl,
        release: objectUrl && options.revokeObjectURL
          ? () => {
            if (released) return;
            released = true;
            options.revokeObjectURL?.(objectUrl);
          }
          : undefined
      }
    };
  } catch (reason) {
    if (options.signal.aborted) throw reason;
    return fallbackEpubFont(family);
  } finally {
    clearTimeout(timeout);
  }
}

export function epubStyleKey(preferences: ReaderPreferences) {
  const { personal, fontFamily } = preferences.epub;
  return JSON.stringify([fontFamily, personal.chineseFont, personal.latinFont]);
}

export async function resolveEpubStyle(
  preferences: ReaderPreferences, userId: string | undefined, options: ResolveEpubFontOptions
): Promise<EpubFontResolution> {
  const { personal, fontFamily } = preferences.epub;
  const base = await resolveEpubFont(fontFamily, options);
  const urls = new Map<string, string>();
  const asset = async (id: string) => {
    if (!userId || !id || options.signal.aborted) return undefined;
    if (urls.has(id)) return urls.get(id);
    const blob = await readerStyleAssets.read(userId, id).catch(() => null);
    if (!blob || options.signal.aborted) return undefined;
    const url = URL.createObjectURL(blob);
    urls.set(id, url);
    return url;
  };
  const faces: string[] = [];
  const families: string[] = [];
  for (const [id, name] of [[personal.latinFont, 'Latin'], [personal.chineseFont, 'Chinese']]) {
    if (!id) continue;
    const generic = ['sans-serif', 'serif', 'monospace'].includes(id);
    const url = generic ? undefined : await asset(id);
    if (!generic && !url) continue;
    const family = '"Shuku Local ' + name + '"';
    const range = name === 'Latin' ? 'unicode-range: U+0000-024F, U+1E00-1EFF, U+2000-206F;' : '';
    const source = url ? 'url("' + url + '")' : 'local("' + ({ serif: 'Times New Roman', 'sans-serif': 'Arial', monospace: 'Courier New' }[id] ?? id) + '")';
    faces.push('@font-face { font-family: ' + family + '; src: ' + source + '; font-display: swap; ' + range + ' }');
    families.push(family);
  }
  return {
    ...base,
    stack: [...families, base.stack].join(', '),
    localFaces: faces.join('\n'),
    release() {
      base.embedded?.release?.();
      for (const url of urls.values()) URL.revokeObjectURL(url);
      urls.clear();
    }
  };
}
