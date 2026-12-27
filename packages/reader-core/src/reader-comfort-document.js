// Runs in the active Readium content document on all three platforms. Retain
// fractional distance even on a WebView which rounds every scroll assignment.
export function readerAutoScroll(doc, command, speed, horizontal, rtl) {
  const view = doc.defaultView;
  const root = doc.scrollingElement || doc.documentElement;
  if (!view || !root) return 'idle';
  const key = '__ermaoReaderScroll';
  const previous = doc[key];
  if (command === 'status') {
    if (previous) previous.speed = speed;
    return previous?.status || 'idle';
  }
  if (previous) previous.end('idle');
  if (command !== 'start') return 'idle';

  const state = { status: 'running', speed, frame: 0, end };
  doc[key] = state;
  let last;
  let fraction = 0;
  const events = ['pointerdown', 'touchstart', 'wheel', 'keydown', 'visibilitychange'];
  function pause() { end('paused'); }
  function end(status) {
    state.status = status;
    view.cancelAnimationFrame(state.frame);
    for (const event of events) doc.removeEventListener(event, pause, true);
    view.removeEventListener('pagehide', pause);
    if (status === 'idle') delete doc[key];
  }
  for (const event of events) doc.addEventListener(event, pause, { passive: true, capture: true });
  view.addEventListener('pagehide', pause);

  const backward = horizontal && rtl;
  let positive = false;
  if (backward) {
    const box = doc.createElement('div');
    box.style.cssText = 'position:absolute;visibility:hidden;width:4px;overflow:scroll;direction:rtl;top:0;left:0;';
    const inner = doc.createElement('div');
    inner.style.width = '8px';
    box.appendChild(inner);
    root.appendChild(box);
    positive = box.scrollLeft > 0;
    box.remove();
  }
  function step(now) {
    if (state.status !== 'running') return;
    if (doc.hidden || !root.isConnected) return pause();
    const limit = horizontal ? root.scrollWidth - view.innerWidth : root.scrollHeight - view.innerHeight;
    const offset = !horizontal ? root.scrollTop : !backward ? root.scrollLeft
      : positive ? limit - root.scrollLeft : -root.scrollLeft;
    if (limit - offset <= 1) return end('boundary');
    if (last != null) fraction += state.speed * Math.min(100, now - last) / 1000;
    last = now;
    const distance = Math.floor(fraction);
    if (distance > 0) {
      fraction -= distance;
      const target = Math.min(limit, Math.max(0, offset) + distance);
      if (horizontal) root.scrollTo({ left: !backward ? target : positive ? limit - target : -target, behavior: 'instant' });
      else root.scrollTo({ top: target, behavior: 'instant' });
    }
    state.frame = view.requestAnimationFrame(step);
  }
  state.frame = view.requestAnimationFrame(step);
  return state.status;
}

// Read only pixels that the SDK already rendered. No source URL is opened by
// the host app, even for an illustration referenced by a remote publication.
export function readerIllustration(doc, x, y) {
  const view = doc.defaultView;
  if (!view || doc.getSelection()?.toString().trim()) return '';
  const hit = doc.elementFromPoint(x * view.innerWidth, y * view.innerHeight);
  if (!hit || hit.closest('a,button,input,textarea,select,[contenteditable=true]')) return '';
  const img = hit.closest('img,image') || (hit.localName === 'svg' && hit.querySelector('image'));
  if (!img) return '';
  try {
    const rect = img.getBoundingClientRect();
    const canvas = doc.createElementNS('http://www.w3.org/1999/xhtml', 'canvas');
    canvas.width = img.naturalWidth || Math.round(rect.width * view.devicePixelRatio);
    canvas.height = img.naturalHeight || Math.round(rect.height * view.devicePixelRatio);
    if (!canvas.width || !canvas.height) return '';
    canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height);
    return canvas.toDataURL('image/png');
  } catch {
    return '';
  }
}
