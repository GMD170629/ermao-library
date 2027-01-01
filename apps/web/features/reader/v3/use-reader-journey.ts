import type { ReaderCommand, ReaderPositionReport } from '@shuku/reader-core';
import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import { currentAuthorizationVersion } from '../../../lib/user-preferences';
import { currentReaderServerIdentity, readerChapterVisits } from '../../../lib/reader/v5-storage';
import { useI18n } from '@/i18n/provider';
import type { ReaderBootstrap } from './api';
import { ReaderJourney, type ReaderJump, type ReaderVisit } from './reader-journey';
import { readerSpeech } from './reader-speech';
import type { ReadiumWebReaderAdapter } from './adapters/readium-adapter';
import type { ReaderFootnote } from './adapters/readium-footnotes';
import type { useReaderSession } from './use-reader-session';
import type { PublicationDirectory } from './original-publication/local-publication';

export type ReaderJourneyControls = {
  state: ReaderVisit;
  getSnapshot: () => ReaderVisit;
  dismissReturn: ReaderJourney['dismissReturn'];
  directory: PublicationDirectory;
  visited: ReadonlySet<string>;
  footnote: ReaderFootnote | null;
  closeNote: () => void;
  openNote: (href: string, whole?: boolean) => Promise<void>;
  move: (kind: ReaderJump, command?: ReaderCommand) => Promise<boolean>;
  commit: () => void;
};

export function useReaderJourney(
  bootstrap: ReaderBootstrap, readium: ReadiumWebReaderAdapter | null,
  save: (report: ReaderPositionReport) => void,
  notice: (message: string) => void, openingNote: boolean
) {
  const { t } = useI18n();
  const [journey] = useState(() => new ReaderJourney(openingNote && bootstrap.readerType === 'reflowable'));
  const state = useSyncExternalStore(journey.subscribe, journey.getSnapshot, journey.getSnapshot);
  const [footnote, setFootnote] = useState<ReaderFootnote | null>(null);
  const [visited, setVisited] = useState<ReadonlySet<string>>(new Set());
  const recorded = useRef(new Set<string>());
  const scope = useMemo(() => {
    const source = bootstrap.source;
    if (source.kind !== 'reflowable' || !source.originalResource) return null;
    return JSON.stringify([currentReaderServerIdentity(), bootstrap.userId, currentAuthorizationVersion(bootstrap.userId),
      bootstrap.resource.id, source.originalResource.assetId, source.originalResource.assetVersion]);
  }, [bootstrap]);
  useEffect(() => {
    let active = true;
    journey.open();
    const close = () => { active = false; journey.close(); };
    window.addEventListener('shuku:private-data-clearing', close);
    if (scope) void readerChapterVisits.list(scope).then((keys) => {
      if (!active) return;
      keys.forEach((key) => recorded.current.add(key));
      setVisited(new Set(recorded.current));
    }).catch((reason) => console.warn('Reader chapter visits unavailable', reason));
    return () => { close(); window.removeEventListener('shuku:private-data-clearing', close); };
  }, [scope, journey]);

  const remember = useCallback((position: ReaderPositionReport) => {
    if (!journey.writable) return;
    const id = position.presentation.chapter?.navigationKey;
    if (!id || !scope || recorded.current.has(id)) return;
    recorded.current.add(id);
    setVisited(new Set(recorded.current));
    void readerChapterVisits.mark(scope, id).catch((reason) => console.warn('Reader chapter visit could not be saved', reason));
  }, [journey, scope]);

  const capture = useCallback((position: ReaderPositionReport) => {
    if (!journey.writable) return;
    const playing = readerSpeech.current();
    if (playing && !playing.reading && playing.status !== 'failed' && playing.userId === bootstrap.userId && playing.resourceId === bootstrap.resource.id) return;
    remember(position);
    save(position);
  }, [bootstrap, journey, remember, save]);

  const beginNote = useCallback((note: ReaderFootnote | null) => {
    if (!note) notice(t('无法打开这条脚注'));
    else setFootnote(note);
  }, [notice, t]);
  const closeNote = useCallback(() => setFootnote(null), []);
  const move = useCallback((navigate: ReturnType<typeof useReaderSession>['navigate'], kind: ReaderJump, command?: ReaderCommand) =>
    navigate(async (execute) => {
      if (!readium) return command ? execute(command) : false;
      if (kind !== 'remote') {
        const playing = readerSpeech.current();
        if (playing?.userId === bootstrap.userId && playing.resourceId === bootstrap.resource.id) readerSpeech.stop();
      }
      const accepted = await journey.move(kind, readium.currentPosition, async (target) => {
        if (target) return execute({ type: 'go-to-position', position: target });
        return command ? execute(command) : kind === 'consult';
      });
      if (!accepted && kind !== 'remote' && kind !== 'return') notice(t('无法跳转到这个位置，请从目录重新选择'));
      if (accepted && readium.currentPosition && journey.writable) capture(readium.currentPosition);
      if (accepted) closeNote();
      return accepted;
    }), [readium, bootstrap.userId, bootstrap.resource.id, journey, closeNote, capture, notice, t]);

  const commit = useCallback(() => {
    const next = journey.commit(readium?.currentPosition ?? null);
    if (next) capture(next);
  }, [readium, journey, capture]);

  return { journey, capture, remember, state, move, commit, visited, footnote, beginNote, closeNote };
}
