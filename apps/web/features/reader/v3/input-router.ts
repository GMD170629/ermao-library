import { readerPhysicalHorizontalPageTurn } from '@shuku/reader-core';

export type ReaderDirection = 'ltr' | 'rtl';
export type ReaderInputIntent = 'previous' | 'next' | 'first' | 'last' | 'escape' | 'toggle-controls';

export type ReaderViewportRect = {
  left: number;
  top: number;
  width: number;
  height: number;
};

type KeyInput = Pick<KeyboardEvent, 'key' | 'shiftKey'>;
type RepeatableKeyInput = Pick<KeyboardEvent, 'key'> & Partial<Pick<KeyboardEvent, 'repeat'>>;

type ActiveKeyboardNavigation = {
  held: boolean;
  inFlight: boolean;
};

export type ReaderInputPreferences = Readonly<{
  tapZones?: 'standard' | 'reversed' | 'disabled';
  keyboardPageTurn?: boolean;
  volumeKeyPageTurn?: boolean;
}>;

function physicalSideIntent(side: 'left' | 'right', direction: ReaderDirection): 'previous' | 'next' {
  return readerPhysicalHorizontalPageTurn(side, direction);
}

export function isReaderControlTarget(target: EventTarget | null) {
  const element = target as Element | null;
  if (!element || typeof element.closest !== 'function') return false;
  const editable = element.closest('input, textarea, select, button, [contenteditable="true"]');
  return Boolean(editable || element.closest('a, [role="button"], [data-reader-control="true"]'));
}

/**
 * Text-entry controls always retain their keyboard behavior. Navigation keys
 * may still turn pages when focus is left on a toolbar button after a click;
 * Space remains reserved for the focused control's native activation.
 */
export function isReaderKeyboardControlTarget(
  target: EventTarget | null,
  key: string
) {
  const element = target as Element | null;
  if (!element || typeof element.closest !== 'function') return false;
  if (element.closest('input, textarea, select, [contenteditable]:not([contenteditable="false"])')) {
    return true;
  }
  if (key !== ' ') return false;
  return Boolean(
    element.closest('button, a, [role="button"], [data-reader-control="true"]')
  );
}

export function hasActiveTextSelection(selection: Selection | null | undefined) {
  return Boolean(selection && !selection.isCollapsed && selection.toString().trim());
}

export function readerKeyIntent(input: KeyInput, direction: ReaderDirection, preferences: ReaderInputPreferences = {}): ReaderInputIntent | null {
  if (input.key === 'Escape') return 'escape';
  if (preferences.volumeKeyPageTurn && (input.key === 'AudioVolumeUp' || input.key === 'VolumeUp')) return 'previous';
  if (preferences.volumeKeyPageTurn && (input.key === 'AudioVolumeDown' || input.key === 'VolumeDown')) return 'next';
  if (preferences.keyboardPageTurn === false) return null;
  if (input.key === 'ArrowLeft') return physicalSideIntent('left', direction);
  if (input.key === 'ArrowRight') return physicalSideIntent('right', direction);
  if (input.key === 'PageUp' || (input.key === ' ' && input.shiftKey)) return 'previous';
  if (input.key === 'PageDown' || input.key === ' ') return 'next';
  if (input.key === 'Home') return 'first';
  if (input.key === 'End') return 'last';
  return null;
}

/**
 * Keeps keyboard auto-repeat aligned with rendered navigation throughput.
 * Physical presses remain discrete intents; a held key may repeat only after
 * its prior turn settles, and keyup prevents any later repeat from starting.
 */
export class ReaderKeyboardNavigationController {
  private readonly activeKeys = new Map<string, ActiveKeyboardNavigation>();

  keyDown(input: RepeatableKeyInput, navigate: () => unknown) {
    const current = this.activeKeys.get(input.key);
    if (input.repeat && (!current?.held || current.inFlight)) return false;
    const active = input.repeat ? current : { held: true, inFlight: false };
    if (!active) return false;
    active.held = true;
    active.inFlight = true;
    this.activeKeys.set(input.key, active);
    const settle = () => {
      if (this.activeKeys.get(input.key) !== active) return;
      active.inFlight = false;
      if (!active.held) this.activeKeys.delete(input.key);
    };
    try {
      void Promise.resolve(navigate()).then(settle, settle);
    } catch (reason) {
      settle();
      throw reason;
    }
    return true;
  }

  keyUp(input: Pick<KeyboardEvent, 'key'>) {
    const active = this.activeKeys.get(input.key);
    if (!active) return;
    active.held = false;
    if (!active.inFlight) this.activeKeys.delete(input.key);
  }

  reset() {
    this.activeKeys.clear();
  }
}

export function readerPointerIntent(
  clientX: number,
  clientY: number,
  viewportWidth: number,
  viewportHeight: number,
  direction: ReaderDirection,
  tapZones: ReaderInputPreferences['tapZones'] = 'standard'
): ReaderInputIntent | null {
  if (viewportWidth <= 0 || viewportHeight <= 0) return null;
  if (clientX < 0 || clientY < 0 || clientX > viewportWidth || clientY > viewportHeight) return null;
  if (tapZones === 'disabled') return 'toggle-controls';
  const resolvedDirection = tapZones === 'reversed' ? (direction === 'rtl' ? 'ltr' : 'rtl') : direction;
  if (clientX < viewportWidth * 0.33) return physicalSideIntent('left', resolvedDirection);
  if (clientX > viewportWidth * 0.67) return physicalSideIntent('right', resolvedDirection);
  return 'toggle-controls';
}

export function comicTapIntent(
  x: number, y: number, layout: 'edges' | 'left' | 'right' | 'grid',
  zones: ReaderInputPreferences['tapZones'], rtl: boolean, vertical: boolean
): ReaderInputIntent {
  if (zones === 'disabled' || !(x >= 0 && x <= 1 && y >= 0 && y <= 1)) return 'toggle-controls';
  const column = x < 0.33 ? -1 : x > 0.67 ? 1 : 0;
  const row = y < 0.33 ? -1 : y > 0.67 ? 1 : 0;
  const horizontal = rtl ? -column : column;
  let turn = vertical ? row : horizontal;
  if (layout === 'left' || layout === 'right') {
    const thumb = layout === 'left' ? -1 : 1;
    turn = row > 0 || column === thumb ? 1 : row < 0 || column === -thumb ? -1 : 0;
  } else if (layout === 'grid') turn = row || horizontal;
  if (!turn) return 'toggle-controls';
  return (turn > 0) !== (zones === 'reversed') ? 'next' : 'previous';
}

export function readerPointerIntentInViewport(
  clientX: number,
  clientY: number,
  viewport: ReaderViewportRect,
  direction: ReaderDirection,
  tapZones: ReaderInputPreferences['tapZones'] = 'standard'
) {
  return readerPointerIntent(
    clientX - viewport.left,
    clientY - viewport.top,
    viewport.width,
    viewport.height,
    direction,
    tapZones
  );
}

export function projectReaderFramePointer(
  clientX: number,
  clientY: number,
  frameViewportWidth: number,
  frameViewportHeight: number,
  frame: ReaderViewportRect
) {
  if (frameViewportWidth <= 0 || frameViewportHeight <= 0 || frame.width <= 0 || frame.height <= 0) return null;
  return {
    clientX: frame.left + (clientX * frame.width / frameViewportWidth),
    clientY: frame.top + (clientY * frame.height / frameViewportHeight)
  };
}

export function readerFramePointerIntent(
  clientX: number,
  clientY: number,
  frameViewportWidth: number,
  frameViewportHeight: number,
  frame: ReaderViewportRect,
  viewport: ReaderViewportRect,
  direction: ReaderDirection,
  tapZones: ReaderInputPreferences['tapZones'] = 'standard'
) {
  const projected = projectReaderFramePointer(
    clientX,
    clientY,
    frameViewportWidth,
    frameViewportHeight,
    frame
  );
  if (!projected) return null;
  return readerPointerIntentInViewport(projected.clientX, projected.clientY, viewport, direction, tapZones);
}

export function readerSwipeIntent(deltaX: number, deltaY: number, elapsedMs: number, direction: ReaderDirection): ReaderInputIntent | null {
  if (elapsedMs > 900 || Math.abs(deltaX) < 48 || Math.abs(deltaX) <= Math.abs(deltaY) * 1.15) return null;
  if (direction === 'rtl') return deltaX > 0 ? 'next' : 'previous';
  return deltaX < 0 ? 'next' : 'previous';
}

export function readerPinchZoom(startZoom: number, startDistance: number, currentDistance: number, maximum = 2.4) {
  if (startDistance <= 0 || currentDistance <= 0) return Math.max(0.6, Math.min(maximum, startZoom));
  return Math.max(0.6, Math.min(maximum, startZoom * (currentDistance / startDistance)));
}
