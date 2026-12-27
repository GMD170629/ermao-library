function blockSelector(block) {
  const doc = block.ownerDocument;
  const path = [];
  for (let current = block; current && current !== doc.body; current = current.parentElement) {
    if (current.id && doc.getElementById(current.id) === current) {
      return ['#' + CSS.escape(current.id), ...path].join(' > ');
    }
    let index = 1;
    for (let prev = current.previousElementSibling; prev; prev = prev.previousElementSibling) {
      if (prev.localName === current.localName) index++;
    }
    path.unshift(current.localName + ':nth-of-type(' + index + ')');
  }
  return ['body', ...path].join(' > ');
}

export function readerElementVisible(element) {
  const view = element.ownerDocument.defaultView;
  return view && view.getComputedStyle(element).visibility === 'visible'
    && Array.from(element.getClientRects()).some((rect) =>
      rect.width > 0 && rect.height > 0 && rect.right > 0 && rect.bottom > 0
      && rect.left < view.innerWidth && rect.top < view.innerHeight);
}

// Retained Readium frames overlap. Only inspect the navigator's active document.
export function readerVisibleTextStart(doc) {
  if (!doc?.body || doc.body.dataset.shukuResourceError) return null;
  const walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT);
  for (let node = walker.nextNode(); node; node = walker.nextNode()) {
    const parent = node.parentElement;
    if (!parent || !node.textContent?.trim() || parent.closest('script,style,rt,[hidden],[aria-hidden=true]')) continue;
    const range = doc.createRange();
    range.selectNodeContents(node);
    const view = doc.defaultView;
    if (!view || !Array.from(range.getClientRects()).some((rect) => rect.width && rect.height &&
      rect.bottom > 0 && rect.right > 0 && rect.top < view.innerHeight && rect.left < view.innerWidth)) continue;
    const block = parent.closest('p,h1,h2,h3,h4,h5,h6,li,blockquote,pre,td,th,div,section,body');
    if (!block || !readerElementVisible(block)) continue;
    range.selectNodeContents(doc.body);
    range.setEndBefore(block);
    const offset = block === doc.body ? 0 : range.toString().length;
    return { selector: blockSelector(block), offset, node, block };
  }
  return null;
}

export function readerSelectedQuote(doc) {
  const selection = doc.getSelection();
  if (!selection || selection.isCollapsed || !selection.rangeCount) return null;
  const range = selection.getRangeAt(0);
  const node = range.commonAncestorContainer;
  const element = node.nodeType === Node.ELEMENT_NODE ? node : node.parentElement;
  const block = element?.closest('p,h1,h2,h3,h4,h5,h6,li,blockquote,pre,td,th,div,section,body');
  const quote = range.toString();
  if (!block || !quote.trim()) return null;
  const around = doc.createRange();
  around.selectNodeContents(block);
  around.setEnd(range.startContainer, range.startOffset);
  const before = around.toString();
  around.selectNodeContents(block);
  around.setStart(range.endContainer, range.endOffset);
  return {
    selector: blockSelector(block), offset: before.length, highlight: quote,
    before: before.slice(-48), after: around.toString().slice(0, 48)
  };
}

export function readerBookmarkQuote(doc) {
  const first = readerVisibleTextStart(doc);
  const view = doc?.defaultView;
  if (!first || !doc || !view) return null;
  const { node, block, selector } = first;
  const text = node.textContent ?? '';
  const segments = typeof Intl.Segmenter === 'function' ? new Intl.Segmenter(undefined, { granularity: 'sentence' }).segment(text)
    : [{ index: 0, segment: text }];
  const range = doc.createRange();
  for (const { index, segment } of segments) {
    if (!segment.trim()) continue;
    range.setStart(node, index);
    range.setEnd(node, index + segment.length);
    if (!Array.from(range.getClientRects()).some((rect) => rect.width && rect.height && rect.bottom > 0 &&
        rect.right > 0 && rect.top < view.innerHeight && rect.left < view.innerWidth)) continue;
    range.selectNodeContents(block);
    range.setEnd(node, index);
    const before = range.toString();
    const quote = segment.trim();
    const offset = before.length + segment.indexOf(quote);
    return {
      selector, offset, highlight: quote,
      before: (block.textContent?.slice(0, offset) ?? before).slice(-48),
      after: block.textContent?.slice(offset + quote.length, offset + quote.length + 48) ?? ''
    };
  }
  return null;
}
