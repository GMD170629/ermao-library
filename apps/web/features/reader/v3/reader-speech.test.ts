import assert from 'node:assert/strict';
import test from 'node:test';
import { ReaderSpeech, type SpeechPassage, type SpeechSource } from './reader-speech';

test('candidate text, voice and cancellation failures leave active speech intact until namespace teardown', async () => {
  const engine = new ReaderSpeech();
  const releases: string[] = [];
  const spoken: string[] = [];
  let cancellations = 0;
  class Utterance {
    constructor(readonly text: string) {}
    onstart?: () => void;
  }
  const synthesis = {
    getVoices: () => [],
    speak(utterance: Utterance) { spoken.push(utterance.text); utterance.onstart?.(); },
    cancel() { cancellations++; }
  };
  const source = (resourceId: string, wait?: Promise<void>): SpeechSource => ({
    resourceId, title: resourceId, userId: 'user', namespace: 'user-1',
    save() {}, release() { releases.push(resourceId); },
    passages: (async function* (): AsyncGenerator<SpeechPassage> {
      await wait;
      if (resourceId === 'empty') return;
      yield { text: resourceId, position: {
        locator: { href: 'section.xhtml', type: 'application/xhtml+xml' },
        presentation: { currentHref: 'section.xhtml', displayPercent: 0, totalProgression: 0, chapter: null, playback: null, page: null }
      } };
    })()
  });
  const defaults = { speed: 1, voice: null };
  const tick = () => new Promise<void>((resolve) => setImmediate(resolve));
  const original = Object.getOwnPropertyDescriptors(globalThis);
  const globals = { window: { speechSynthesis: synthesis, SpeechSynthesisUtterance: Utterance }, SpeechSynthesisUtterance: Utterance };
  try {
    Object.assign(globalThis, globals);
    engine.start(source('first'), defaults);
    await tick();
    assert.equal(engine.current()?.status, 'playing');
    engine.start(source('empty'), defaults);
    await tick();
    assert.equal(engine.forReader('empty', 'user')?.problem, 'content');
    engine.start(source('missing'), { speed: 1, voice: { id: 'gone', language: 'zh-CN' } });
    await tick();
    assert.equal(engine.forReader('missing', 'user')?.problem, 'voice');
    let complete: (() => void) | undefined;
    const delayed = new Promise<void>((resolve) => { complete = resolve; });
    engine.start(source('pending', delayed), defaults);
    engine.cancelRequest('pending', 'user');
    complete?.();
    await tick();
    assert.deepEqual(spoken, ['first']);
    assert.equal(engine.current()?.resourceId, 'first');
    assert.equal(cancellations, 0);
    engine.activate('user-2');
    assert.equal(cancellations, 1);
    assert.equal(engine.current(), null);
    assert.deepEqual(releases, ['empty', 'missing', 'pending', 'first']);
  } finally {
    for (const key of Object.keys(globals)) {
      const prior = Reflect.get(original, key);
      if (prior) Object.defineProperty(globalThis, key, prior);
      else Reflect.deleteProperty(globalThis, key);
    }
  }
});

test('only the matching live detail action starts speech, never reload or a different account', () => {
  const player = new ReaderSpeech();
  const url = new URL(player.requestFromDetail('a', 'r'), 'https://example.org');
  const token = url.searchParams.get('readAloud');
  assert.equal(player.consumeLaunch('b', 'r', token), false);
  assert.equal(player.consumeLaunch('a', 'x', token), false);
  assert.equal(player.consumeLaunch('a', 'r', token), true);
  assert.equal(player.consumeLaunch('a', 'r', token), false);
  assert.equal(new ReaderSpeech().consumeLaunch('a', 'r', token), false);
});

test('a PDF waits for cold local voices, rejects network voices and ignores cancelled attempts', async () => {
  const engine = new ReaderSpeech();
  class Utterance {
    constructor(readonly text: string) {}
    onstart?: () => void;
    voice?: { voiceURI: string };
  }
  const spoken: string[] = [];
  const voices: { voiceURI: string; lang: string; localService: boolean; default: boolean }[] = [];
  const synthesis = Object.assign(new EventTarget(), {
    getVoices: () => voices,
    speak(utterance: Utterance) { spoken.push(utterance.voice!.voiceURI); utterance.onstart?.(); },
    cancel() {}
  });
  const restored: string[] = [];
  const start = (resourceId: string) => {
    const controller = new AbortController();
    return engine.start({
      resourceId, title: resourceId, userId: 'user', namespace: 'user-1', localOnly: true,
      signal: controller.signal, save() {}, release() { controller.abort(); },
      restore: async (position) => { restored.push(String(position.locator.href)); return true; },
      passages: (async function* (): AsyncGenerator<SpeechPassage> {
        yield { text: 'The first page.', position: {
          locator: { href: 'publication.pdf', type: 'application/pdf' },
          presentation: { currentHref: 'publication.pdf', displayPercent: 0, totalProgression: 0, chapter: null, playback: null, page: null }
        } };
      })()
    }, { speed: 1, voice: null });
  };
  const tick = () => new Promise<void>((resolve) => setImmediate(resolve));
  const original = Object.getOwnPropertyDescriptors(globalThis);
  const globals = { window: { speechSynthesis: synthesis, SpeechSynthesisUtterance: Utterance }, SpeechSynthesisUtterance: Utterance };
  try {
    Object.assign(globalThis, globals);
    const cancel = start('cancelled');
    await tick();
    assert.equal(engine.forReader('cancelled', 'user')?.status, 'starting');
    cancel();
    start('first');
    await tick();
    voices.push({ voiceURI: 'online', lang: 'en-US', localService: false, default: true });
    synthesis.dispatchEvent(new Event('voiceschanged'));
    await tick();
    assert.equal(engine.forReader('first', 'user')?.problem, 'voice');
    assert.deepEqual(spoken, []);
    voices.length = 0;
    start('second');
    await tick();
    voices.push({ voiceURI: 'local', lang: 'en-US', localService: true, default: true });
    synthesis.dispatchEvent(new Event('voiceschanged'));
    await tick();
    assert.equal(engine.current()?.status, 'playing');
    assert.deepEqual(spoken, ['local']);
    cancel();
    assert.equal(engine.current()?.resourceId, 'second');
    engine.pause();
    engine.yieldToReading('other', 'user');
    assert.ok(!engine.current()?.reading);
    engine.yieldToReading('second', 'user');
    assert.equal(engine.current()?.status, 'paused');
    assert.equal(engine.current()?.reading, true);
    engine.resume();
    assert.equal(engine.current()?.status, 'starting');
    assert.deepEqual(spoken, ['local']);
    await tick();
    assert.deepEqual(restored, ['publication.pdf']);
    assert.deepEqual(spoken, ['local', 'local']);
    assert.equal(engine.current()?.reading, false);
    assert.equal(engine.current()?.status, 'playing');
    engine.pause();
    engine.resume();
    engine.stop();
    await tick();
    assert.deepEqual(spoken, ['local', 'local']);
  } finally {
    engine.stop();
    for (const key of Object.keys(globals)) {
      const prior = Reflect.get(original, key);
      if (prior) Object.defineProperty(globalThis, key, prior);
      else Reflect.deleteProperty(globalThis, key);
    }
  }
});
