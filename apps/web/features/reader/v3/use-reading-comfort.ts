import { useEffect, useRef, useState } from 'react';
import { readerAutoScroll, type ReaderInputAction } from '@shuku/reader-core';
import type { ReaderControls, ReaderSettings } from '../reader-shell';
import type { ReadiumWebReaderAdapter } from './adapters/readium-adapter';
import { bindComfortInputs, type ComfortInput } from './comfort-input';

type Input = {
  adapter?: ReadiumWebReaderAdapter;
  controls: ReaderControls | null;
  settings: ReaderSettings;
  blocked: boolean;
  speaking: boolean;
  dismiss: () => void;
  action: (action: ReaderInputAction) => void;
};

export type ReadingComfort = ReturnType<typeof useReadingComfort>;

export function useReadingComfort({ adapter, controls, settings, blocked, speaking, dismiss, action }: Input) {
  const [auto, setAuto] = useState<'off' | 'paused' | 'running'>('off');
  const [seconds, setSeconds] = useState(15);
  const [speed, setSpeed] = useState(32);
  const [brightness, setBrightness] = useState(1);
  const [image, setImage] = useState('');
  const vertical = settings.writingMode === 'vertical';
  const rtl = settings.readingProgression === 'rtl';
  const [scrolling, setScrolling] = useState(false);
  const continuous = auto === 'off' ? vertical || settings.ebookFlow === 'scrolled' : scrolling;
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
  function toggle() {
    if (running) { pause(); return; }
    if (!adapter || speaking) return;
    start(continuous, seconds, speed);
  }
  function start(scroll: boolean, interval: number, rate: number) {
    if (!adapter || speaking) return;
    if (auto === 'off' || interval !== seconds || scroll !== continuous) {
      timing.current = { deadline: 0, remaining: interval * 1000 };
    }
    setScrolling(scroll);
    setSeconds(interval);
    setSpeed(rate);
    dismiss();
    setAuto('running');
  }

  triggers.current = adapter ? {
    settings: settings.comfort, blocked: blocked || !!image, brightness, light: setBrightness, pause,
    pausedOnPress: () => pausedOnPress.current,
    press: () => { pausedOnPress.current = running; pause(); },
    action: (value) => {
      if (value === 'auto' && !speaking) toggle();
      else action(value);
    },
    illustration: (url) => { pause(); dismiss(); setImage(url); }
  } : undefined;

  useEffect(() => {
    if (!adapter) return;
    const controller = new AbortController();
    const current = () => triggers.current;
    adapter.comfortInput = current;
    bindComfortInputs(document, controller.signal, current);
    document.addEventListener('visibilitychange', () => { if (document.hidden) pause(); }, { signal: controller.signal });
    window.addEventListener('pagehide', pause, { signal: controller.signal });
    return () => {
      if (adapter.comfortInput === current) adapter.comfortInput = undefined;
      controller.abort();
    };
  }, [adapter]);

  useEffect(() => {
    if (!adapter) { setAuto('off'); return; }
    if (!running) return;
    if (speaking || blocked || image) { pause(); return; }
    let active = true;
    let timer: number;
    let doc: Document | null = null;
    const clock = timing.current;
    function delay() {
      if (continuous) return window.setTimeout(tick, 180);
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
        void turn();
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
    if (continuous) tick();
    else timer = delay();
    return () => {
      active = false;
      window.clearTimeout(timer);
      if (clock.deadline) {
        clock.remaining = Math.max(0, clock.deadline - performance.now());
        clock.deadline = 0;
      }
      stopDocument();
    };
  }, [adapter, continuous, running, seconds, speaking, blocked, image, vertical, rtl]);

  return {
    auto, running, pause, toggle, continuous, speaking, speed, seconds, start, remainingMs,
    brightness, setBrightness, image, closeImage: () => setImage(''), stop: () => setAuto('off'),
    input: triggers.current
  };
}
