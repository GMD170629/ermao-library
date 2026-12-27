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
