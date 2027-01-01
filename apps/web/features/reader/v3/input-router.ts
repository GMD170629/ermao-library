import { defaultPageKeys } from './reader-bindings';

export type ReaderDirection = 'ltr' | 'rtl';
export type ReaderInputIntent = 'previous' | 'next' | 'first' | 'last' | 'escape' | 'toggle-controls';

export type ReaderViewportRect = {
  left: number;
  top: number;
  width: number;
  height: number;
};

type KeyInput = Pick<KeyboardEvent, 'key' | 'shiftKey'> & Partial<Pick<KeyboardEvent, 'ctrlKey' | 'altKey' | 'metaKey'>>;
type RepeatableKeyInput = Pick<KeyboardEvent, 'key'> & Partial<Pick<KeyboardEvent, 'repeat'>>;

type ActiveKeyboardNavigation = {
  held: boolean;
  inFlight: boolean;
};

export type ReaderInputPreferences = Readonly<{
  keyboardPageTurn?: boolean;
  comic?: boolean;
  volumeKeyPageTurn?: boolean;
}>;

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

export function readerKeyName(event: KeyInput) {
  if (['Control', 'Shift', 'Alt', 'Meta', 'Dead', 'Unidentified', 'Process'].includes(event.key)) return '';
  const key = event.key === ' ' ? 'Space' : event.key.length === 1 ? event.key.toLowerCase() : event.key;
  return [event.ctrlKey && 'Ctrl', event.altKey && 'Alt', event.shiftKey && 'Shift', event.metaKey && 'Meta', key].filter(Boolean).join('+');
}

export function readerKeyIntent(input: KeyInput, direction: ReaderDirection, preferences: ReaderInputPreferences = {}): ReaderInputIntent | null {
  if (input.key === 'Escape') return 'escape';
  if (preferences.volumeKeyPageTurn && (input.key === 'AudioVolumeUp' || input.key === 'VolumeUp')) return 'previous';
  if (preferences.volumeKeyPageTurn && (input.key === 'AudioVolumeDown' || input.key === 'VolumeDown')) return 'next';
  if (preferences.keyboardPageTurn === false) return null;
  const key = readerKeyName(input);
  const defaults = defaultPageKeys(direction === 'rtl', !!preferences.comic);
  if (Object.hasOwn(defaults, key)) return defaults[key];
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

export function readerViewportPoint(clientX: number, clientY: number, viewport: ReaderViewportRect) {
  if (viewport.width <= 0 || viewport.height <= 0) return null;
  const x = (clientX - viewport.left) / viewport.width;
  const y = (clientY - viewport.top) / viewport.height;
  return x >= 0 && x <= 1 && y >= 0 && y <= 1 ? { x, y } : null;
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

export function readerSwipeIntent(deltaX: number, deltaY: number, elapsedMs: number, direction: ReaderDirection): ReaderInputIntent | null {
  if (elapsedMs > 900 || Math.abs(deltaX) < 48 || Math.abs(deltaX) <= Math.abs(deltaY) * 1.15) return null;
  if (direction === 'rtl') return deltaX > 0 ? 'next' : 'previous';
  return deltaX < 0 ? 'next' : 'previous';
}

export function readerPinchZoom(startZoom: number, startDistance: number, currentDistance: number, maximum = 2.4) {
  if (startDistance <= 0 || currentDistance <= 0) return Math.max(0.6, Math.min(maximum, startZoom));
  return Math.max(0.6, Math.min(maximum, startZoom * (currentDistance / startDistance)));
}
