import { readerBookmarkStorageKey } from './v3/bookmarks';
export { activateOriginalPublicationUser, clearOriginalPublicationData } from './v3/original-publication/publication-storage-runtime';
export { readerSpeech } from './v3/reader-speech';
export { SavedComicList } from './ui/comic-offline';

export async function syncPendingReaderNotes(userId: string, signal: AbortSignal) {
  const { flushPendingReaderNotes } = await import('./v3/browser-notebook');
  if (!signal.aborted) await flushPendingReaderNotes(userId, signal);
}

export async function syncPendingReaderBookmarks(userId: string, signal: AbortSignal) {
  const prefix = readerBookmarkStorageKey(userId, '');
  if (!Object.keys(localStorage).some((key) => key.startsWith(prefix))) return;
  const { flushPendingReaderBookmarks } = await import('./v3/browser-bookmarks');
  if (!signal.aborted) await flushPendingReaderBookmarks(userId, signal);
}
