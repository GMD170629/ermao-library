// Also bundled into the mobile Readium adapters by generate-reader-settings.py.
// Only document-local style markers are owned here. No text, selection or location writes.
export function markReaderParagraphs(document, typography, optimization) {
  const { enabled, deduplicateIndent, indentUnindented } = optimization;
  const key = [typography.preservePublisherStyles, typography.paragraphIndent, enabled, deduplicateIndent, indentUnindented].join('/');
  const body = document.body;
  if (!body || body.dataset.shukuParagraphStyle === key) return;
  body.dataset.shukuParagraphStyle = key;
  document.querySelectorAll('[data-shuku-smart-paragraph], .shuku-smart-no-indent, .shuku-smart-auto-indent').forEach((p) => {
    p.removeAttribute('data-shuku-smart-paragraph');
    p.classList.remove('shuku-smart-no-indent', 'shuku-smart-auto-indent');
  });
  if (typography.preservePublisherStyles) return;
  const changes = [];
  for (const p of document.querySelectorAll('p')) {
    const text = p.textContent || '';
    if (!text.trim()) {
      if (p.querySelector('img, svg, video')) changes.push([p, false, 'shuku-smart-no-indent']);
      continue;
    }
    if (p.closest('blockquote, pre, code, li, table, figure, figcaption, [role="heading"], [role="listitem"]')
      || p.childElementCount > 4 || p.querySelector('img, svg, video, audio, math, ruby, table')) continue;
    let context = p;
    while (context && context !== body && !/(?:poem|poetry|verse|stanza|title|heading|subtitle|caption|code|preformatted)/i.test(
      context.id + ' ' + (context.getAttribute('class') || '')
    )) context = context.parentElement;
    if (context !== body) continue;
    let marker;
    if (enabled && document.defaultView) {
      const leading = /^(?:\u3000|\u00a0{2,}| {2,})/.test(text);
      const indent = parseFloat(document.defaultView.getComputedStyle(p).textIndent);
      const indented = Number.isFinite(indent) && Math.abs(indent) > 0.5;
      if (deduplicateIndent && leading && indented) marker = 'shuku-smart-no-indent';
      if (indentUnindented && !leading && !indented) marker = 'shuku-smart-auto-indent';
    }
    changes.push([p, true, marker]);
  }
  for (const [p, safe, marker] of changes) {
    if (safe) p.setAttribute('data-shuku-smart-paragraph', 'true');
    if (marker) p.classList.add(marker);
  }
}

export function readerPaperPattern(texture, dark) {
  const ink = dark ? '255,255,255' : '56,38,12';
  if (texture === 'lines' || texture === 'grid') {
    const stroke = 'rgba(' + ink + ',.105)';
    const vertical = texture === 'grid' ? ',linear-gradient(90deg,' + stroke + ' 1px,transparent 1px)' : '';
    return { image: 'linear-gradient(' + stroke + ' 1px,transparent 1px)' + vertical, size: '24px 24px' };
  }
  if (texture === 'dots') return { image: 'radial-gradient(circle,rgba(' + ink + ',.24) 1px,transparent 1.3px)', size: '15px 15px' };
  if (texture === 'mist') return {
    image: 'radial-gradient(ellipse 60% 40% at 18% 120.5%,rgba(67,140,134,.18) 99%,transparent 100%),radial-gradient(ellipse 60% 40% at 96% 101%,rgba(67,140,134,.18) 99%,transparent 100%),linear-gradient(to bottom right,rgba(67,140,134,.23),transparent,rgba(67,140,134,.24))',
    size: '100% 100%'
  };
  if (texture === 'dusk') return {
    image: 'radial-gradient(circle at 78% 22%,rgba(255,181,68,.49),transparent 40%),linear-gradient(to bottom right,rgba(228,123,85,.23),transparent,rgba(228,123,85,.24))',
    size: '100% 100%'
  };
  if (texture === 'aurora') return {
    image: 'radial-gradient(circle at 18% 22%,rgba(29,207,172,.44),transparent 65%),linear-gradient(to bottom right,rgba(87,103,229,.23),transparent,rgba(87,103,229,.24))',
    size: '100% 100%'
  };
  if (texture === 'linen') return {
    image: 'linear-gradient(90deg,rgba(' + ink + ',.13) 1px,transparent 1px),linear-gradient(rgba(' + ink + ',.10) 1px,transparent 1px)',
    size: '5px 5px,5px 5px'
  };
  if (texture === 'paper') return {
    image: 'radial-gradient(circle at 20% 26%,rgba(' + ink + ',.18) .65px,transparent 1.2px),radial-gradient(circle at 67% 78%,rgba(' + ink + ',.12) .6px,transparent 1.3px),radial-gradient(ellipse at 36% 55%,rgba(' + ink + ',.09) 1px,transparent 1.6px)',
    size: '7px 9px,11px 13px,17px 11px'
  };
  return { image: 'none', size: 'auto' };
}

export function readerTextStyle(epub, surface) {
  const { typography, optimization, design } = epub;
  const guard = 'body:is(#shuku-style#shuku-style#shuku-style, *)';
  const rules = [];
  const add = (selector, css) => rules.push(selector + ' { ' + css + ' }');
  if (surface.link) add(guard + ' a, ' + guard + ' a *', 'color: ' + surface.link + ' !important;');
  if (!design.ruby) add(guard + ' ruby :is(rt, rp, rtc)', 'display: none !important;');
  if (design.columnGap > 0 && epub.flow === 'paginated' && epub.spreadMode !== 'single' && epub.writingMode === 'horizontal') {
    add(':root', '--RS__colGap: ' + design.columnGap + 'px !important;');
  }
  if (!typography.preservePublisherStyles) {
    if (epub.letterSpacing < 0) add(guard + ', ' + guard + ' *', 'letter-spacing: ' + epub.letterSpacing + 'em !important;');
    if (surface.fontStack) add(guard + ', ' + guard + ' *', 'font-family: ' + surface.fontStack + ' !important;');
    const paragraph = guard + ' [data-shuku-smart-paragraph="true"]';
    if (typography.textAlign !== 'publisher') add(paragraph, 'text-align: ' + typography.textAlign + ' !important;');
    add(paragraph, 'margin-block: ' + typography.paragraphSpacing + 'em !important; ' +
      'font-variant-ligatures: ' + (design.ligatures ? 'common-ligatures' : 'none') + ' !important; ' +
      'word-spacing: ' + design.wordSpacing + 'em !important; ' +
      'hyphens: ' + (design.hyphens ? 'auto' : 'none') + ' !important; -webkit-hyphens: ' + (design.hyphens ? 'auto' : 'none') + ' !important;');
    add(guard + ' .shuku-smart-no-indent', 'text-indent: 0 !important;');
    add(guard + ' .shuku-smart-auto-indent', 'text-indent: ' + typography.paragraphIndent + 'em !important;');
    if (optimization.enabled) {
      add(paragraph, 'text-autospace: ideograph-alpha ideograph-numeric; line-break: strict; word-break: normal; hanging-punctuation: allow-end;');
      add(guard + ' :is(h1,h2,h3,h4,h5,h6)', 'margin-block-end: .8em !important; break-after: avoid;');
    }
    if (design.headingScale && design.headingScale !== 1.2) {
      for (let level = 1; level <= 6; level++) {
        add(guard + ' h' + level, 'font-size: ' + Math.pow(design.headingScale, (7 - level) / 2).toFixed(3) + 'rem !important;');
      }
    }
  }
  return rules.join('\n');
}
