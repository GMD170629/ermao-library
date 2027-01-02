import { useCallback, useEffect, useRef, useState, type Dispatch, type RefObject, type SetStateAction } from 'react';
import { readerAutoScroll, type ReaderInputAction, type ReaderKind } from '@shuku/reader-core';
import type { ReaderControls, ReaderSettings } from '../reader-shell';
import type { ComicReaderAdapter } from './adapters/comic-adapter';
import type { PdfReaderAdapter } from './adapters/pdf-adapter';
import type { ReadiumWebReaderAdapter } from './adapters/readium-adapter';
import { readerBindings } from './reader-bindings';
import { bindComfortInputs, type ComfortInput } from './comfort-input';

export type AutoReading = { continuous: boolean; seconds: number; speed: number; paused: boolean };
export type AutoReadingControls = {
  playback: AutoReading | null;
  setPlayback: Dispatch<SetStateAction<AutoReading | null>>;
};

type Input = AutoReadingControls & {
  pausedPdf: boolean;
  adapter?: ReadiumWebReaderAdapter;
  resume?: import('./reader-volume-order').VolumeTurn['automatic'];
  controls: ReaderControls | null;
  format: ReaderKind;
  fixed?: Pick<ComicReaderAdapter | PdfReaderAdapter, 'automaticState' | 'scrollAutomatically'>;
  suppressClick: RefObject<number>;
  settings: ReaderSettings;
  blocked: boolean;
  speaking: boolean;
  dismiss: () => void;
  action: (action: ReaderInputAction) => void;
};

export type ReadingComfort = ReturnType<typeof useReadingComfort>;

export function useReadingComfort({ playback, setPlayback, pausedPdf, adapter, fixed, format, resume, suppressClick, controls, settings, blocked, speaking, dismiss, action }: Input) {
  const pdf = format === 'pdf';
  const auto: 'off' | 'paused' | 'running' = !playback ? 'off' : playback.paused ? 'paused' : 'running';
  const seconds = playback?.seconds ?? (pdf ? settings.pdfTurnSeconds : fixed ? settings.comicTurnSeconds : settings.comfort.turnSeconds ?? 15);
  const speed = playback?.speed ?? (pdf ? settings.pdfScrollSpeed : fixed ? settings.comicScrollSpeed : settings.comfort.scrollSpeed ?? 32);
  const pauseTouch = useRef(false);
  const [brightness, setBrightness] = useState(1);
  const [image, setImage] = useState('');
  const vertical = format === 'reflowable' && settings.writingMode === 'vertical';
  const rtl = settings.readingProgression === 'rtl';
  const manualFlow = pdf ? settings.pdfFlow : fixed ? settings.comicFlow : settings.ebookFlow;
  const continuous = playback?.continuous ?? (vertical || manualFlow === 'continuous' || manualFlow === 'scrolled');
  const previousFlow = useRef(manualFlow);
  useEffect(() => {
    if (previousFlow.current !== manualFlow || speaking) setPlayback(null);
    previousFlow.current = manualFlow;
  }, [manualFlow, speaking, setPlayback]);
  const timing = useRef({ deadline: 0, remaining: 0 });
  function remainingMs() {
    const { deadline, remaining } = timing.current;
    return deadline ? Math.max(0, deadline - performance.now()) : remaining;
  }
  const triggers = useRef<ComfortInput | undefined>(undefined);
  const running = auto === 'running';
  const pausedOnPress = useRef(false);
  const latest = useRef({ controls, speed });
  latest.current = { controls, speed };

  const pause = useCallback(() => { setPlayback((session) => session && !session.paused ? { ...session, paused: true } : session); }, [setPlayback]);
  const resumed = useRef(false);
  useEffect(() => {
    if (!resume || resumed.current || (!fixed && !adapter) || blocked) return;
    resumed.current = true;
    if (document.visibilityState === 'visible') start(resume.continuous, resume.seconds, resume.speed);
  });

  function toggle() {
    if (running) { pause(); return; }
    if ((!adapter && !fixed) || speaking) return;
    start(continuous, seconds, speed);
  }
  function start(scroll: boolean, interval: number, rate: number) {
    if ((!adapter && !fixed) || speaking) return;
    if (auto === 'off' || interval !== seconds || scroll !== continuous) {
      timing.current = { deadline: 0, remaining: interval * 1000 };
    }
    dismiss();
    setPlayback({ continuous: scroll, seconds: interval, speed: rate, paused: false });
  }

  const { grid, guided, keys } = readerBindings(settings, format, false, continuous);
  triggers.current = adapter || fixed ? {
    settings: { zones: grid, keys, edgeLight: settings.comfort.edgeLight }, blocked: blocked || !!image, brightness, light: setBrightness, pause,
    pausedOnPress: () => pausedOnPress.current,
    press: () => { if (fixed) return; pausedOnPress.current = running; pause(); },
    action: (value) => {
      if (value === 'auto' && !speaking) toggle();
      else action(value);
    },
    illustration: (url) => { pause(); dismiss(); setImage(url); }
  } : undefined;

  useEffect(() => {
    if (!adapter && !fixed) return;
    const controller = new AbortController();
    const current = () => triggers.current;
    if (adapter) adapter.comfortInput = current;
    bindComfortInputs(document, controller.signal, current);
    document.addEventListener('visibilitychange', () => { if (document.hidden) pause(); }, { signal: controller.signal });
    window.addEventListener('pagehide', pause, { signal: controller.signal });
    return () => {
      if (adapter?.comfortInput === current) adapter.comfortInput = undefined;
      controller.abort();
    };
  }, [adapter, fixed, pause]);

  useEffect(() => {
    if (!adapter && !fixed) { setPlayback(null); return; }
    if (!running) return;
    if (speaking || blocked || image) { pause(); return; }
    let active = true;
    let timer: number;
    let frame = 0;
    let last = performance.now();
    let doc: Document | null = null;
    const clock = timing.current;
    function delay() {
      if (continuous) return window.setTimeout(tick, 180);
      const state = fixed?.automaticState(continuous);
      if (state === 'failed') { setPlayback(null); return 0; }
      if (state === 'waiting') return window.setTimeout(() => { if (active) timer = delay(); }, 80);
      clock.deadline = performance.now() + clock.remaining;
      return window.setTimeout(tick, clock.remaining);
    }
    function stopDocument() {
      if (doc) readerAutoScroll(doc, 'stop', 0, vertical, rtl);
      doc = null;
    }
    async function turn() {
      const moved = await latest.current.controls?.next().catch(() => false);
      if (!active) return;
      if (moved) timer = delay();
      else setPlayback(null);
    }
    function tick() {
      if (!active) return;
      if (!continuous) {
        clock.deadline = 0;
        clock.remaining = seconds * 1000;
        if (fixed && fixed.automaticState(continuous) !== 'ready') timer = delay();
        else void turn();
        return;
      }
      const next = adapter?.scrollingDocument() ?? null;
      if (doc !== next) stopDocument();
      const start = !doc;
      doc = next;
      if (doc) {
        if (start || adapter?.preservingPosition) adapter?.beginContentMovement(doc);
        const state = readerAutoScroll(doc, start ? 'start' : 'status', latest.current.speed, vertical, rtl);
        if (state === 'paused') { pause(); return; }
        if (state === 'idle') doc = null;
        if (state === 'boundary') { stopDocument(); void turn(); return; }
      }
      timer = delay();
    }
    function scrollFrame(now: number) {
      if (!active || !fixed) return;
      const elapsed = Math.max(0, Math.min(100, now - last));
      last = now;
      const state = fixed.automaticState(continuous);
      if (state === 'failed') { setPlayback(null); return; }
      if (state === 'ready' && !fixed.scrollAutomatically(elapsed * latest.current.speed / 1000)) {
        void turn();
        return;
      }
      frame = requestAnimationFrame(scrollFrame);
    }
    const inputs = new AbortController();
    if (fixed) {
      const interrupt = (event: Event) => {
        if (event.target instanceof Element && event.target.closest('[data-reader-control]')) return;
        if (event.type === 'pointerdown') {
          pauseTouch.current = (event as PointerEvent).pointerType === 'touch';
          suppressClick.current = Date.now() + 500;
          event.stopPropagation();
        }
        active = false;
        pause();
      };
      const options = { signal: inputs.signal, capture: true };
      for (const type of ['pointerdown', 'keydown', 'wheel', 'visibilitychange']) {
        document.addEventListener(type, interrupt, options);
      }
      window.addEventListener('blur', interrupt, options);
      window.addEventListener('pagehide', interrupt, options);
    }
    if (fixed && continuous) frame = requestAnimationFrame(scrollFrame);
    else if (continuous) tick();
    else timer = delay();
    return () => {
      active = false;
      inputs.abort();
      cancelAnimationFrame(frame);
      window.clearTimeout(timer);
      if (clock.deadline) {
        clock.remaining = Math.max(0, clock.deadline - performance.now());
        clock.deadline = 0;
      }
      stopDocument();
    };
  }, [adapter, fixed, continuous, running, seconds, speaking, blocked, image, vertical, rtl, suppressClick, setPlayback, pause]);

  return {
    format, grid, guided, pauseTouch, vertical, pausedPdf,
    auto, running, pause, toggle, continuous, speaking, speed, seconds, start, remainingMs,
    brightness, setBrightness, image, closeImage: () => setImage(''), stop: () => setPlayback(null),
    input: triggers.current
  };
}
