import type { ReaderPreferences, ReaderPositionReport } from '@shuku/reader-core';

export type SpeechPreferences = ReaderPreferences['speech'];
export type SpeechPassage = { text: string; language?: string; position: ReaderPositionReport };
export type SpeechSource = {
  resourceId: string;
  userId: string;
  namespace: string;
  title: string;
  passages: AsyncGenerator<SpeechPassage>;
  localOnly?: boolean;
  signal?: AbortSignal;
  restore?: (position: ReaderPositionReport) => Promise<boolean>;
  release: () => void;
  save: (position: ReaderPositionReport) => void;
};
export type SpeechStatus = 'starting' | 'playing' | 'paused' | 'failed';
export type SpeechProblem = 'unsupported' | 'voice' | 'content' | 'engine';
type Snapshot = Pick<SpeechSource, 'resourceId' | 'userId' | 'namespace' | 'title'> & {
  status: SpeechStatus;
  problem?: SpeechProblem;
  /** A paused utterance remains resumable while auto-read owns visual progress. */
  reading?: boolean;
  position?: ReaderPositionReport;
};

// The active utterance is also its callback identity. Android browsers may implement
// pause as cancel, so resume always replays the retained sentence.
export class ReaderSpeech {
  private launch?: { userId: string; resourceId: string; token: string };

  // The URL alone is never an instruction to speak on reload or history restoration.
  requestFromDetail(userId: string, resourceId: string) {
    const token = Array.from(crypto.getRandomValues(new Uint32Array(3))).join('-');
    this.launch = { userId, resourceId, token };
    return '/reader/' + encodeURIComponent(resourceId) + '?readAloud=' + token;
  }

  consumeLaunch(userId: string, resourceId: string, token: string | null) {
    if (!this.launch || this.launch.userId !== userId || this.launch.resourceId !== resourceId
        || this.launch.token !== token) return false;
    this.launch = undefined;
    return true;
  }

  private listeners = new Set<() => void>();
  private source?: SpeechSource;
  private preparing?: SpeechSource;
  private request: Snapshot | null = null;
  private snapshot: Snapshot | null = null;
  private utterance?: SpeechSynthesisUtterance;
  private passage?: SpeechPassage;
  private preferences?: SpeechPreferences;

  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };
  current = () => this.snapshot;
  forReader(resourceId: string, userId: string) {
    return [this.request, this.snapshot].find((item) => item?.resourceId === resourceId && item.userId === userId) ?? null;
  }

  activate(namespace: string | null) {
    if (!namespace) this.launch = undefined;
    if ((this.snapshot && this.snapshot.namespace !== namespace) || (this.request && this.request.namespace !== namespace)) {
      this.stop();
    }
  }
  private publish(snapshot: Snapshot | null) {
    this.snapshot = snapshot;
    this.listeners.forEach((listener) => listener());
  }

  start(source: SpeechSource, preferences: SpeechPreferences) {
    this.preparing?.release();
    this.preparing = source;
    const { userId, resourceId, title, namespace } = source;
    this.request = { userId, resourceId, title, namespace, status: 'starting' };
    this.publish(this.snapshot);
    void this.prepare(source, preferences);
    // Cancel only this owner. A pending request may coexist with another book's active voice.
    return () => {
      if (this.preparing === source) this.cancelRequest(resourceId, userId);
      else if (this.source === source) {
        this.release();
        this.publish(null);
      }
    };
  }

  // Opening an empty page or selecting a missing voice must not evict a playing book.
  private async prepare(source: SpeechSource, preferences: SpeechPreferences) {
    const reject = (problem: SpeechProblem) => {
      if (source !== this.preparing || !this.request) return;
      this.preparing = undefined;
      source.release();
      this.request = { ...this.request, status: 'failed', problem };
      this.publish(this.snapshot);
    };
    if (!window.speechSynthesis || !window.SpeechSynthesisUtterance) return reject('unsupported');
    try {
      const first = await source.passages.next();
      if (source !== this.preparing) return;
      if (first.done) return reject('content');
      if (source.localOnly && !window.speechSynthesis.getVoices().length) {
        await waitForVoices(window.speechSynthesis, source.signal);
        if (source !== this.preparing) return;
      }
      if ((preferences.voice || source.localOnly) && !selectedVoice(preferences.voice, source.localOnly, first.value.text)) {
        return reject('voice');
      }
      this.release();
      this.source = source;
      this.preferences = preferences;
      this.passage = first.value;
      this.preparing = undefined;
      const request = this.request;
      this.request = null;
      this.publish(request);
      this.speak();
    } catch (error) {
      if (this.preparing !== source) return;
      console.error('Reader speech preparation failed', error);
      reject('content');
    }
  }

  cancelRequest(resourceId: string, userId: string) {
    if (this.request?.resourceId !== resourceId || this.request.userId !== userId) return;
    this.preparing?.release();
    this.preparing = undefined;
    this.request = null;
    this.publish(this.snapshot);
  }

  private async advance(source: SpeechSource) {
    try {
      const next = await source.passages.next();
      if (this.source !== source) return;
      if (next.done) {
        if (!this.snapshot?.position) this.fail('content');
        else { this.release(); this.publish(null); }
        return;
      }
      this.passage = next.value;
      if (this.snapshot?.status !== 'paused') this.speak();
    } catch (error) {
      if (this.source !== source) return;
      console.error('Reader speech content failed', error);
      this.fail('content');
    }
  }

  private speak() {
    const source = this.source;
    const passage = this.passage;
    const preferences = this.preferences;
    if (!source || !passage || !preferences) return;
    try {
      const utterance = new SpeechSynthesisUtterance(passage.text);
      if (passage.language) utterance.lang = passage.language;
      const selected = preferences.voice;
      if (selected || source.localOnly) {
        const voice = selectedVoice(selected, source.localOnly, passage.text);
        if (!voice) return this.fail('voice');
        utterance.voice = voice;
        utterance.lang = voice.lang;
      }
      utterance.rate = preferences.speed;
      this.utterance = utterance;
      utterance.onstart = () => {
        if (this.utterance !== utterance || !this.snapshot) return;
        source.save(passage.position);
        this.publish({ ...this.snapshot, status: 'playing', position: passage.position });
      };
      utterance.onend = () => {
        if (this.utterance !== utterance) return;
        this.utterance = undefined;
        this.passage = undefined;
        void this.advance(source);
      };
      utterance.onerror = (event) => {
        if (this.utterance === utterance) this.fail(event.error === 'voice-unavailable' ? 'voice' : 'engine');
      };
      window.speechSynthesis.speak(utterance);
    } catch (error) {
      console.error('Reader speech failed', error);
      this.fail('engine');
    }
  }

  configure(preferences: SpeechPreferences) {
    this.preferences = preferences;
  }

  private cancel() {
    if (!this.utterance) return;
    this.utterance = undefined;
    window.speechSynthesis.cancel();
  }

  pause = () => {
    if (this.snapshot?.status !== 'playing') return;
    this.cancel();
    this.publish({ ...this.snapshot, status: 'paused' });
  };
  yieldToReading(resourceId: string, userId: string) {
    const current = this.snapshot;
    if (current?.status === 'paused' && !current.reading && current.userId === userId && current.resourceId === resourceId) {
      this.publish({ ...current, reading: true });
    }
  }

  yieldPausedSource(signal?: AbortSignal) {
    const current = this.snapshot;
    if (!signal || this.source?.signal !== signal || current?.status !== 'paused') return false;
    this.yieldToReading(current.resourceId, current.userId);
    return true;
  }

  resume = () => {
    const current = this.snapshot;
    const source = this.source;
    if (current?.status !== 'paused' || !source) return;
    const starting: Snapshot = { ...current, status: 'starting', reading: false, problem: undefined };
    this.publish(starting);
    if (!source.restore || !this.passage) { this.speak(); return; }
    void source.restore(this.passage.position).then((restored) => {
      if (this.snapshot !== starting || this.source !== source) return;
      if (restored) this.speak();
      else this.publish({ ...current, problem: 'content' });
    }, () => {
      if (this.snapshot === starting && this.source === source) this.publish({ ...current, problem: 'content' });
    });
  };
  private fail(problem: SpeechProblem) {
    const snapshot = this.snapshot;
    this.release();
    if (snapshot) this.publish({ ...snapshot, status: 'failed', problem });
  }
  private release() {
    this.cancel();
    const source = this.source;
    this.source = undefined;
    this.passage = undefined;
    this.preferences = undefined;
    source?.release();
  }
  stop = () => {
    this.preparing?.release();
    this.preparing = undefined;
    this.request = null;
    this.release();
    this.publish(null);
  };
}

// Chromium populates the voice list asynchronously on its first use. Never fall back
// to an unspecified (possibly remote) voice while a PDF waits for the local list.
function waitForVoices(engine: SpeechSynthesis, signal?: AbortSignal) {
  return new Promise<void>((resolve) => {
    const finish = () => {
      clearTimeout(timeout);
      signal?.removeEventListener('abort', finish);
      engine.removeEventListener('voiceschanged', refresh);
      resolve();
    };
    const refresh = () => { if (engine.getVoices().length) finish(); };
    const timeout = setTimeout(finish, 2000);
    engine.addEventListener('voiceschanged', refresh);
    signal?.addEventListener('abort', finish, { once: true });
    if (signal?.aborted) finish();
    else refresh();
  });
}

function selectedVoice(selected: SpeechPreferences['voice'], localOnly: boolean | undefined, text: string) {
  const voices = window.speechSynthesis.getVoices().filter(voice => !localOnly || voice.localService);
  if (selected) return voices.find(voice => voice.voiceURI === selected.id && voice.lang === selected.language);
  const language = /[\u3040-\u30ff]/.test(text) ? 'ja' : /[\uac00-\ud7af]/.test(text) ? 'ko'
    : /\p{Script=Han}/u.test(text) ? 'zh' : /[a-z]/i.test(text) ? 'en' : undefined;
  const matching = language ? voices.filter(voice => voice.lang.toLowerCase().split(/[-_]/)[0] === language) : voices;
  return matching.find(voice => voice.default) ?? matching[0] ?? voices.find(voice => voice.default) ?? voices[0];
}

export const readerSpeech = new ReaderSpeech();
