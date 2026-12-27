import type { Publication } from '@readium/shared';
import { bareHref, findReadiumPublicationResource, hasExplicitScheme, isAllowedReadiumExternalHref, resolveReadiumHref } from './readium-navigation';
import { fragmentId } from './readium-chapter-selection';

export type ReaderFootnote = Readonly<{
  href: string;
  content: Array<{ text: string; href?: string }>;
  inReadingOrder: boolean;
}>;

export function isNoteReference(link: Element) {
  return (link.getAttribute('epub:type') ?? link.getAttributeNS('http://www.idpf.org/2007/ops', 'type') ?? '')
    .split(/\s+/u).includes('noteref') || link.getAttribute('role') === 'doc-noteref';
}

function isNote(element: Element) {
  const type = element.getAttribute('epub:type') ?? element.getAttributeNS('http://www.idpf.org/2007/ops', 'type') ?? '';
  return /(?:^|\s)(footnote|endnote|rearnote)(?:$|\s)/u.test(type)
    || ['doc-footnote', 'doc-endnote'].includes(element.getAttribute('role') ?? '');
}

export function publicationLink(raw: string, current: string, publication: Publication) {
  if (hasExplicitScheme(raw)) return isAllowedReadiumExternalHref(raw) ? raw : null;
  const resolved = resolveReadiumHref(raw, current);
  const target = findReadiumPublicationResource(publication.readingOrder.items, [resolved])
    ?? findReadiumPublicationResource(publication.resources?.items ?? [], [resolved]);
  return target ? bareHref(target.href) + resolved.slice(bareHref(resolved).length) : null;
}

/** Read the existing sanitized Publication. Return text runs, never an authored HTML subtree. */
export async function readFootnote(publication: Publication, href: string, explicit: boolean, wholeDocument = false): Promise<ReaderFootnote | null> {
  if (hasExplicitScheme(href)) return null;
  const spine = findReadiumPublicationResource(publication.readingOrder.items, [href]);
  const link = spine ?? findReadiumPublicationResource(publication.resources?.items ?? [], [href]);
  if (!link || (!spine && !['application/xhtml+xml', 'text/html'].includes(link.type ?? ''))) return null;
  const resource = publication.get(link);
  try {
    const xml = await resource.readAsString();
    if (!xml) return null;
    const doc = new DOMParser().parseFromString(xml, 'application/xhtml+xml');
    const id = fragmentId(href);
    const target = id && !wholeDocument ? doc.getElementById(id) : doc.body;
    if (!target) return null;
    let note: Element | null = target;
    while (note && !isNote(note)) note = note.parentElement;
    if (!note && !explicit) return null;
    const root = wholeDocument ? target : note ?? target.closest('aside,li,p') ?? target;
    const content: ReaderFootnote['content'] = [];
    function append(text: string, href?: string) {
      const last = content.at(-1);
      if (last && last.href === href) last.text += text;
      else if (text) content.push({ text, ...(href ? { href } : {}) });
    }
    function visit(node: Node, currentLink?: string) {
      if (node.nodeType === Node.TEXT_NODE) { append(node.textContent?.replace(/\s+/gu, ' ') ?? '', currentLink); return; }
      if (node.nodeType !== Node.ELEMENT_NODE) return;
      const el = node as Element;
      if (el.matches('script,style,template,rt,[aria-hidden="true"]')) return;
      const raw = el.localName === 'a' ? el.getAttribute('href') : null;
      const destination = raw ? publicationLink(raw, href, publication) ?? undefined : currentLink;
      if (el.localName === 'img') append(el.getAttribute('alt') ?? '', destination);
      for (const child of el.childNodes) visit(child, destination);
      if (el.matches('br,p,li,div,blockquote,h1,h2,h3,h4,h5,h6')) append('\n');
    }
    visit(root);
    return content.some((run) => run.text.trim()) ? { href, inReadingOrder: Boolean(spine), content } : null;
  } finally {
    resource.close();
  }
}
