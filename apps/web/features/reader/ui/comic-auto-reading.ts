import { useEffect, useRef, useState, type RefObject } from 'react';
import type { ReaderControls, ReaderSettings } from '../reader-shell';
import type { ComicTools } from './comic-page-tools';

/** Own timers only while foreground reading is active. Any input takes back control. */
export function useComicAutoReading(
  settings: ReaderSettings, tools: ComicTools | undefined,
  controls: RefObject<ReaderControls | null>, suppressClick: RefObject<number>
) {
  const [running, setRunning] = useState(false);
  const scrolling = settings.comicFlow === 'scrolled';
  const reader = tools?.reader;
  const speed = settings.comicScrollSpeed;
  const seconds = settings.comicTurnSeconds;
  const active = useRef(false);
  const pauseTouch = useRef(false);
  useEffect(() => {
    if (!running || !reader) return;
    let timer = 0;
    let frame = 0;
    let last = performance.now();
    let disposed = false;
    active.current = true;
    const stop = (event?: Event) => {
      if (event?.target instanceof Element && event.target.closest('[data-comic-auto]')) return;
      active.current = false;
      if (event?.type === 'pointerdown') {
        pauseTouch.current = (event as PointerEvent).pointerType === 'touch';
        suppressClick.current = Date.now() + 500;
        event.stopPropagation();
      }
      setRunning(false);
    };
    function scroll(now: number) {
      if (disposed || !active.current) return;
      const elapsed = Math.max(0, Math.min(100, now - last));
      last = now;
      const state = reader?.automaticState();
      if (state === 'failed' || (state === 'ready' && !reader?.scrollAutomatically(elapsed * speed / 1000))) stop();
      else frame = requestAnimationFrame(scroll);
    }
    function schedule() {
      if (disposed || !active.current) return;
      const state = reader?.automaticState();
      if (state === 'failed') return stop();
      if (state !== 'ready') {
        timer = window.setTimeout(schedule, 80);
        return;
      }
      timer = window.setTimeout(async () => {
        if (disposed || !active.current) return;
        if (reader?.automaticState() !== 'ready') return schedule();
        const moved = await controls.current?.next().catch(() => false);
        if (disposed || !active.current) return;
        if (moved) schedule();
        else stop();
      }, seconds * 1000);
    }
    if (scrolling) frame = requestAnimationFrame(scroll);
    else schedule();
    const events = ['pointerdown', 'keydown', 'wheel', 'visibilitychange'];
    events.forEach((event) => document.addEventListener(event, stop, true));
    window.addEventListener('blur', stop);
    return () => {
      active.current = false;
      disposed = true;
      window.clearTimeout(timer);
      cancelAnimationFrame(frame);
      events.forEach((event) => document.removeEventListener(event, stop, true));
      window.removeEventListener('blur', stop);
    };
  }, [running, reader, scrolling, speed, seconds, controls, suppressClick]);
  return { running, setRunning, pauseTouch };
}
