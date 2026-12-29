import { useEffect, useRef, useState, type RefObject } from 'react';
import { readerAutoScroll, type ReaderInputAction } from '@shuku/reader-core';
import type { ReaderControls, ReaderSettings } from '../reader-shell';
import type { ComicReaderAdapter } from './adapters/comic-adapter';
import type { PdfReaderAdapter } from './adapters/pdf-adapter';
import type { ReadiumWebReaderAdapter } from './adapters/readium-adapter';
import { bindComfortInputs, type ComfortInput } from './comfort-input';

type Input = {
  adapter?: ReadiumWebReaderAdapter;
  resume?: import('./reader-volume-order').VolumeTurn['automatic'];
  controls: ReaderControls | null;
  pdf: boolean;
  fixed?: Pick<ComicReaderAdapter | PdfReaderAdapter, 'automaticState' | 'scrollAutomatically'>;
  suppressClick: RefObject<number>;
  settings: ReaderSettings;
  blocked: boolean;
  speaking: boolean;
  dismiss: () => void;
  action: (action: ReaderInputAction) => void;
};

export type ReadingComfort = ReturnType<typeof useReadingComfort>;

export function useReadingComfort({ adapter, fixed, pdf, resume, suppressClick, controls, settings, blocked, speaking, dismiss, action }: Input) {
  const [auto, setAuto] = useState<'off' | 'paused' | 'running'>('off');
  const [textSeconds, setSeconds] = useState(settings.comfort.turnSeconds ?? 15);
  const [textSpeed, setSpeed] = useState(settings.comfort.scrollSpeed ?? 32);
  const seconds = pdf ? settings.pdfTurnSeconds : fixed ? settings.comicTurnSeconds : auto === 'off' ? settings.comfort.turnSeconds ?? 15 : textSeconds;
  const speed = pdf ? settings.pdfScrollSpeed : fixed ? settings.comicScrollSpeed : auto === 'off' ? settings.comfort.scrollSpeed ?? 32 : textSpeed;
  const pauseTouch = useRef(false);
  const [brightness, setBrightness] = useState(1);
  const [image, setImage] = useState('');
  const vertical = settings.writingMode === 'vertical';
  const rtl = settings.readingProgression === 'rtl';
  const [scrolling, setScrolling] = useState(false);
  const continuous = pdf ? settings.pdfFlow === 'continuous' : fixed ? settings.comicFlow === 'scrolled'
    : auto === 'off' ? vertical || settings.ebookFlow === 'scrolled' : scrolling;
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

  function pause() { setAuto((previous) => previous === 'running' ? 'paused' : previous); }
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
    if (!fixed) {
      setScrolling(scroll);
      setSeconds(interval);
      setSpeed(rate);
    }
    dismiss();
    setAuto('running');
  }

  triggers.current = adapter || fixed ? {
    settings: settings.comfort, blocked: blocked || !!image, brightness, light: setBrightness, pause,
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
  }, [adapter, fixed]);

  useEffect(() => {
    if (!adapter && !fixed) { setAuto('off'); return; }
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
      if (state === 'failed') { setAuto('off'); return 0; }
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
      else setAuto('off');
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
      if (state === 'failed') { setAuto('off'); return; }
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
  }, [adapter, fixed, continuous, running, seconds, speaking, blocked, image, vertical, rtl, suppressClick]);

  return {
    format: pdf ? 'pdf' as const : fixed ? 'comic' as const : 'reflowable' as const, pauseTouch,
    auto, running, pause, toggle, continuous, speaking, speed, seconds, start, remainingMs,
    brightness, setBrightness, image, closeImage: () => setImage(''), stop: () => setAuto('off'),
    input: triggers.current
  };
}
