import {
  READER_SCROLL_BOUNDARY_EPSILON_CSS_PIXELS,
  READER_SCROLL_VIEWPORT_FRACTION,
  readerScrollAxis,
  type ReaderPageTurnDirection,
  type ReaderReadingProgression,
  type ReaderWritingMode
} from '@shuku/reader-core';

import { readerSwipeIntent } from '../input-router';

type RtlScrollLeftModel = 'negative' | 'reverse' | 'default';

type ScrollViewportMetrics = Readonly<{
  current: number;
  maximum: number;
  viewport: number;
}>;

type ScrollViewportPlan = Readonly<{
  atBoundary: boolean;
  target: number;
}>;

function bounded(value: number, maximum: number) {
  return Math.max(0, Math.min(Math.max(0, maximum), value));
}

export function normalizedHorizontalScrollOffset(
  rawOffset: number,
  maximum: number,
  progression: ReaderReadingProgression,
  model: RtlScrollLeftModel
) {
  if (progression === 'ltr') return bounded(rawOffset, maximum);
  if (model === 'negative') return bounded(-rawOffset, maximum);
  if (model === 'reverse') return bounded(rawOffset, maximum);
  return bounded(maximum - rawOffset, maximum);
}

export function rawHorizontalScrollOffset(
  normalizedOffset: number,
  maximum: number,
  progression: ReaderReadingProgression,
  model: RtlScrollLeftModel
) {
  const offset = bounded(normalizedOffset, maximum);
  if (progression === 'ltr') return offset;
  if (model === 'negative') return -offset;
  if (model === 'reverse') return offset;
  return maximum - offset;
}

export function createScrollViewportPlan(
  metrics: ScrollViewportMetrics,
  direction: ReaderPageTurnDirection
): ScrollViewportPlan {
  const maximum = Math.max(0, metrics.maximum);
  const current = bounded(metrics.current, maximum);
  const atBoundary = direction === 'previous'
    ? current <= READER_SCROLL_BOUNDARY_EPSILON_CSS_PIXELS
    : maximum - current <= READER_SCROLL_BOUNDARY_EPSILON_CSS_PIXELS;
  if (atBoundary) return { atBoundary: true, target: current };
  const delta = Math.max(0, metrics.viewport) * READER_SCROLL_VIEWPORT_FRACTION;
  return {
    atBoundary: false,
    target: bounded(current + (direction === 'next' ? delta : -delta), maximum)
  };
}

function detectRtlScrollLeftModel(document: Document): RtlScrollLeftModel {
  const outer = document.createElement('div');
  const inner = document.createElement('div');
  outer.dir = 'rtl';
  outer.style.cssText = 'position:absolute;left:-10000px;top:-10000px;width:4px;height:1px;overflow:scroll;visibility:hidden;';
  inner.style.width = '8px';
  inner.style.height = '1px';
  outer.append(inner);
  document.body.append(outer);
  let model: RtlScrollLeftModel;
  if (outer.scrollLeft > 0) {
    model = 'default';
  } else {
    outer.scrollLeft = 1;
    model = outer.scrollLeft === 0 ? 'negative' : 'reverse';
  }
  outer.remove();
  return model;
}

async function waitForScrollSettle(window: Window, root: Element, axis: 'vertical' | 'horizontal') {
  const offset = () => axis === 'vertical' ? root.scrollTop : root.scrollLeft;
  const startedAt = window.performance.now();
  let previous = offset();
  let stableFrames = 0;
  while (window.performance.now() - startedAt < 600) {
    await new Promise<void>((resolve) => window.requestAnimationFrame(() => resolve()));
    const current = offset();
    // A decelerating smooth scroll can still move one CSS pixel per frame.
    // Treat only stationary frames as settled before starting a queued jump.
    if (current === previous) stableFrames += 1;
    else stableFrames = 0;
    previous = current;
    if (window.performance.now() - startedAt >= 120 && stableFrames >= 3) return;
  }
}

export async function advanceScrollViewport(input: Readonly<{
  document: Document;
  direction: ReaderPageTurnDirection;
  writingMode: ReaderWritingMode;
  readingProgression: ReaderReadingProgression;
  animated: boolean;
}>): Promise<'moved' | 'boundary' | 'unavailable'> {
  const root = input.document.scrollingElement;
  const window = input.document.defaultView;
  if (!root || !window) return 'unavailable';
  const axis = readerScrollAxis(input.writingMode);
  const horizontalMaximum = Math.max(0, root.scrollWidth - window.innerWidth);
  const verticalMaximum = Math.max(0, root.scrollHeight - window.innerHeight);
  const rtlModel = input.readingProgression === 'rtl' && axis === 'horizontal'
    ? detectRtlScrollLeftModel(input.document)
    : 'reverse';
  const current = axis === 'vertical'
    ? root.scrollTop
    : normalizedHorizontalScrollOffset(root.scrollLeft, horizontalMaximum, input.readingProgression, rtlModel);
  const plan = createScrollViewportPlan({
    current,
    maximum: axis === 'vertical' ? verticalMaximum : horizontalMaximum,
    viewport: axis === 'vertical' ? window.innerHeight : window.innerWidth
  }, input.direction);
  if (plan.atBoundary) return 'boundary';
  const behavior: ScrollBehavior = input.animated ? 'smooth' : 'auto';
  if (axis === 'vertical') {
    root.scrollTo({ top: plan.target, behavior });
  } else {
    root.scrollTo({
      left: rawHorizontalScrollOffset(plan.target, horizontalMaximum, input.readingProgression, rtlModel),
      behavior
    });
  }
  await waitForScrollSettle(window, root, axis);
  return 'moved';
}

export function positionScrollResourceEdge(input: Readonly<{
  document: Document;
  direction: ReaderPageTurnDirection;
  writingMode: ReaderWritingMode;
  readingProgression: ReaderReadingProgression;
}>) {
  const root = input.document.scrollingElement;
  const window = input.document.defaultView;
  if (!root || !window) return false;
  const axis = readerScrollAxis(input.writingMode);
  const maximum = axis === 'vertical'
    ? Math.max(0, root.scrollHeight - window.innerHeight)
    : Math.max(0, root.scrollWidth - window.innerWidth);
  const target = input.direction === 'previous' ? maximum : 0;
  const rtlModel = input.readingProgression === 'rtl' && axis === 'horizontal'
    ? detectRtlScrollLeftModel(input.document)
    : 'reverse';
  // Set the edge once. Further frames belong to the user's next gesture.
  if (axis === 'vertical') {
    root.scrollTo({ top: target, behavior: 'instant' });
  } else {
    root.scrollTo({
      left: rawHorizontalScrollOffset(target, maximum, input.readingProgression, rtlModel),
      behavior: 'instant'
    });
  }
  const current = axis === 'vertical' ? root.scrollTop
    : normalizedHorizontalScrollOffset(root.scrollLeft, maximum, input.readingProgression, rtlModel);
  return Math.abs(current - target) <= READER_SCROLL_BOUNDARY_EPSILON_CSS_PIXELS;
}

/** Only physical input past a boundary may leave a volume. Layout changes,
 * programmatic restores and the scroll event that reveals the last line cannot. */
export function bindScrollBoundaryInput(
  surface: Document | HTMLElement, signal: AbortSignal,
  viewport: () => { root: Element; horizontal?: boolean; rtl?: boolean } | undefined,
  turn: (forward: boolean) => void
) {
  function atEdge(forward: boolean) {
    const view = viewport();
    if (!view) return false;
    const { root, horizontal, rtl } = view;
    const maximum = horizontal ? root.scrollWidth - root.clientWidth : root.scrollHeight - root.clientHeight;
    const offset = horizontal
      ? normalizedHorizontalScrollOffset(root.scrollLeft, maximum, rtl ? 'rtl' : 'ltr',
          rtl ? detectRtlScrollLeftModel(root.ownerDocument) : 'reverse')
      : root.scrollTop;
    return (forward ? maximum - offset : offset) <= READER_SCROLL_BOUNDARY_EPSILON_CSS_PIXELS;
  }
  let touch: { x: number; y: number; time: number; start: boolean; end: boolean } | undefined;
  const options = { passive: true, signal };
  surface.addEventListener('touchstart', (event: Event) => {
    const touches = (event as TouchEvent).touches;
    const first = touches.length === 1 ? touches[0] : undefined;
    touch = first ? { x: first.clientX, y: first.clientY, time: event.timeStamp, start: atEdge(false), end: atEdge(true) } : undefined;
  }, options);
  surface.addEventListener('touchcancel', () => { touch = undefined; }, options);
  surface.addEventListener('touchend', (event: Event) => {
    const begin = touch;
    touch = undefined;
    const end = (event as TouchEvent).changedTouches[0];
    const view = viewport();
    if (!begin || !end || !view || event.defaultPrevented) return;
    const dx = end.clientX - begin.x;
    const dy = end.clientY - begin.y;
    const intent = readerSwipeIntent(view.horizontal ? dx : dy, view.horizontal ? dy : dx, event.timeStamp - begin.time,
      view.horizontal && view.rtl ? 'rtl' : 'ltr');
    if (intent === 'next' && begin.end && atEdge(true)) turn(true);
    if (intent === 'previous' && begin.start && atEdge(false)) turn(false);
  }, options);
  surface.addEventListener('wheel', (event: Event) => {
    const wheel = event as WheelEvent;
    const view = viewport();
    if (!view || wheel.ctrlKey || wheel.defaultPrevented) return;
    const delta = view.horizontal ? wheel.deltaX * (view.rtl ? -1 : 1) : wheel.deltaY;
    if (delta && atEdge(delta > 0)) turn(delta > 0);
  }, options);
}
