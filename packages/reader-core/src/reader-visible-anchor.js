// A locator may identify a spine item containing several sections without
// naming the visible section. This optional display projection never edits it.
export function readerAnchorElements(document, fragments) {
  const items = [];
  for (const [index, fragment] of fragments.entries()) {
    if (!fragment) continue;
    let id = fragment;
    try { id = decodeURIComponent(fragment); } catch { /* literal percent sign */ }
    const node = document.getElementById(id);
    if (node) items.push({ node, index });
  }
  return items.sort((a, b) => a.node === b.node ? 0 : a.node.compareDocumentPosition(b.node) & 4 ? -1 : 1);
}

export function visibleReaderAnchor(document, items, requested) {
  const view = document.defaultView;
  if (!view || !items.length) return -1;
  function visible(rect) {
    return rect && rect.right >= 0 && rect.left < view.innerWidth && rect.bottom >= 0 && rect.top < view.innerHeight;
  }
  function unique(i) {
    const item = items[i];
    return item && item.node !== items[i - 1]?.node && item.node !== items[i + 1]?.node ? item.index : -1;
  }
  if (requested) {
    const node = document.getElementById(requested);
    if (visible(node?.getClientRects()[0])) {
      const i = items.findIndex((item) => item.node === node);
      if (i >= 0) return unique(i);
    }
  }
  const rtl = view.getComputedStyle(document.documentElement).direction === 'rtl';
  let low = 0;
  let high = items.length;
  while (low < high) {
    const mid = (low + high) >>> 1;
    const rect = items[mid].node.getClientRects()[0];
    if (!rect) return -1;
    const after = (rtl ? rect.right <= 0 : rect.left >= view.innerWidth) || rect.top >= view.innerHeight;
    if (after) high = mid;
    else low = mid + 1;
  }
  // Prefer the first heading on screen, or the closest preceding one.
  let i = low - 1;
  while (i > 0 && visible(items[i - 1].node.getClientRects()[0])) i--;
  return unique(i);
}

// A successful SDK callback can mean that only the resource was opened.
// Check HTML targets in that resource without deriving a new reading position.
export function readerLocatorAnchorExists(document, fragments, selector) {
  const fragment = fragments.find(item => item && !item.includes('(') && !item.includes('='));
  if (fragment) {
    const raw = fragment.replace(/^#/, '');
    let id = raw;
    try { id = decodeURIComponent(raw); } catch { /* unescaped publication ID */ }
    return !!document && (!!document.getElementById(id) || !!document.getElementById(raw)
      || Array.from(document.getElementsByName(id)).some(node => node.localName === 'a'));
  }
  if (typeof selector !== 'string' || !selector.trim()) return true;
  try { return !!document?.querySelector(selector); } catch { return false; }
}
