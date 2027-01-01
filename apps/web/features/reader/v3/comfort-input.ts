import { readerIllustration, type ReaderComfort, type ReaderInputAction } from '@shuku/reader-core';
import { hasActiveTextSelection, isReaderControlTarget, isReaderKeyboardControlTarget, readerKeyName } from './input-router';
import { tapAction } from './reader-bindings';

export type ComfortInput = {
  settings: Pick<ReaderComfort, 'edgeLight' | 'keys'> & { zones: ReaderInputAction[] };
  blocked: boolean;
  brightness: number;
  light: (fraction: number) => void;
  pause: () => void;
  press: () => void;
  pausedOnPress?: () => boolean;
  action: (action: ReaderInputAction) => void;
  illustration: (url: string) => void;
};

export function contentTap(input: ComfortInput | undefined, doc: Document | null, x: number, y: number, imageX = x, imageY = y) {
  if (!input) return false;
  if (input.blocked || x < 0 || x > 1 || y < 0 || y > 1) return true;
  if (doc) {
    const image = readerIllustration(doc, imageX, imageY);
    if (image) {
      input.illustration(image);
      return true;
    }
  }
  // Consume the completed tap after the same pointerdown paused the reader.
  if (input.pausedOnPress?.()) return true;
  input.action(tapAction(input.settings.zones, x, y));
  return true;
}

export function bindComfortInputs(doc: Document, signal: AbortSignal, current: () => ComfortInput | undefined) {
  const view = doc.defaultView;
  if (!view) return;
  const capture = { capture: true, signal };
  const consume = (event: Event) => {
    event.preventDefault();
    event.stopImmediatePropagation();
  };
  const enabled = (event: Event) => {
    const input = current();
    if (!input || input.blocked || event.defaultPrevented) return;
    if (event.type === 'keydown' ? isReaderKeyboardControlTarget(event.target, (event as KeyboardEvent).key)
      : isReaderControlTarget(event.target)) return;
    if (hasActiveTextSelection(doc.getSelection())) { input.pause(); return; }
    return input;
  };
  doc.addEventListener('keydown', (event) => {
    if (event.isComposing) return;
    const input = enabled(event);
    const key = readerKeyName(event);
    if (!input || !key) return;
    const action = Object.hasOwn(input.settings.keys, key) ? input.settings.keys[key] : undefined;
    if (action !== 'auto') input.pause();
    if (!action) return;
    consume(event);
    if (!event.repeat || action === 'previous' || action === 'next') input.action(action);
  }, capture);

  let wheelAt = -Infinity;
  doc.addEventListener('wheel', (event) => {
    if (event.ctrlKey || event.metaKey || !event.deltaY) return;
    const input = enabled(event);
    const action = input?.settings.keys[event.deltaY < 0 ? 'wheelUp' : 'wheelDown'];
    if (action !== 'auto') input?.pause();
    if (!input || !action) return;
    consume(event);
    const now = performance.now();
    if (now - wheelAt > 160) {
      wheelAt = now;
      input.action(action);
    }
  }, { ...capture, passive: false });

  const mouse = (event: MouseEvent) => {
    if (event.button !== 3 && event.button !== 4) return;
    const input = enabled(event);
    const action = input?.settings.keys[event.button === 3 ? 'mouseBack' : 'mouseForward'];
    if (!input || !action) return;
    consume(event);
    if (event.type === 'mousedown') {
      if (action !== 'auto') input.pause();
      input.action(action);
    }
  };
  doc.addEventListener('mousedown', mouse, capture);
  doc.addEventListener('mouseup', mouse, capture);
  doc.addEventListener('auxclick', mouse, capture);
  doc.addEventListener('pointerdown', (event) => {
    const input = current();
    if (!input || input.blocked || isReaderControlTarget(event.target)) return;
    if ([3, 4].includes(event.button) && input.settings.keys[event.button === 3 ? 'mouseBack' : 'mouseForward']) {
      event.stopImmediatePropagation();
      return;
    }
    input.press();
  }, capture);

  let edge: { x: number; y: number; initial: number; active: boolean } | undefined;
  doc.addEventListener('touchstart', (event) => {
    const input = enabled(event);
    const point = event.touches[0];
    edge = input?.settings.edgeLight && event.touches.length === 1 && point && point.clientX <= 28
      ? { x: point.clientX, y: point.clientY, initial: input.brightness, active: false } : undefined;
  }, { ...capture, passive: true });
  doc.addEventListener('touchmove', (event) => {
    const touch = event.touches[0];
    if (!edge || !touch || event.touches.length !== 1) return;
    const dy = edge.y - touch.clientY;
    if (!edge.active && Math.abs(dy) < 7) return;
    if (!edge.active && Math.abs(dy) < Math.abs(touch.clientX - edge.x)) { edge = undefined; return; }
    edge.active = true;
    consume(event);
    current()?.light(Math.max(0.1, Math.min(1, edge.initial + dy / (view.innerHeight * 0.7))));
  }, { ...capture, passive: false });
  const end = (event: TouchEvent) => {
    if (edge?.active) consume(event);
    edge = undefined;
  };
  doc.addEventListener('touchend', end, { ...capture, passive: false });
  doc.addEventListener('touchcancel', end, { ...capture, passive: false });
}
