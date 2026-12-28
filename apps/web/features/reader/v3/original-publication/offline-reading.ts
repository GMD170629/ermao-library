import { openReaderVolume } from '../offline-comic';
import { currentAuthorizationVersion, currentUserId } from '../../../../lib/user-preferences';
import { emitReaderDebug } from '../../../../lib/reader/debug';
import { decodeReaderOpening, readerOpening, ReaderBootstrapError, type ReaderBootstrap } from '../api';
import { BrowserPublicationStore, browserPublicationNamespace, type OriginalDownloadProgress } from './browser-publication-store';
import { originalIdentity } from './indexeddb-publication-storage';
import { originalPublicationStorage } from './publication-storage-runtime';
import { requestOriginalDownload } from './api/client';

export async function offlineReaderOpenings(signal: AbortSignal) {
  const user = currentUserId();
  const rows = await originalPublicationStorage.openings();
  const entries: ReaderBootstrap[] = [];
  for (const row of rows) {
    signal.throwIfAborted();
    try {
      const entry = await decodeReaderOpening(row.opening, signal);
      const version = entry.offlineAuthorizationVersion;
      if (version === undefined || entry.source.kind !== 'reflowable'
        || (user && (entry.userId !== user || currentAuthorizationVersion(user) !== version))) continue;
      const namespace = browserPublicationNamespace(entry.userId, version);
      if (namespace !== row.namespace || originalIdentity({ ...entry.source.originalResource, namespace }) !== row.identity) continue;
      entries.push(entry);
    } catch (error) {
      signal.throwIfAborted();
      emitReaderDebug('warning', 'READER_OPENING_INVALID', { cause: error instanceof Error ? error.name : 'invalid' });
    }
  }
  return entries;
}

export async function readerBootstrapForOpening(resourceId: string, signal: AbortSignal, password?: string) {
  try { return await openReaderVolume(resourceId, signal, password); }
  catch (error) {
    signal.throwIfAborted();
    // A server denial or malformed response must never become permission to open a cached resource.
    if (!(error instanceof TypeError)) throw error;
    const local = (await offlineReaderOpenings(signal)).find((item) => item.resource.id === resourceId);
    if (!local) throw new ReaderBootstrapError('OFFLINE_UNAVAILABLE', 'OFFLINE_UNAVAILABLE');
    return local;
  }
}

export async function ensureReaderOriginal(bootstrap: ReaderBootstrap, signal: AbortSignal, onProgress?: (value: OriginalDownloadProgress) => void) {
  if (bootstrap.source.kind !== 'reflowable') throw new Error('READIUM_SOURCE_INVALID');
  const offline = bootstrap.offlineAuthorizationVersion !== undefined;
  const authorizationVersion = bootstrap.offlineAuthorizationVersion ?? currentAuthorizationVersion(bootstrap.userId);
  const descriptor = {
    ...bootstrap.source.originalResource,
    namespace: browserPublicationNamespace(bootstrap.userId, authorizationVersion)
  };
  const store = new BrowserPublicationStore(originalPublicationStorage, requestOriginalDownload);
  const original = await store.ensure(descriptor, { signal, onProgress, retainOnClose: true, localOnly: offline });
  signal.throwIfAborted();
  // The transfer verifies the bytes. Publish the offline entry only after the
  // format adapter has also accepted this exact publication.
  async function rememberOpening() {
    signal.throwIfAborted();
    if (offline) return true;
    try {
      return await originalPublicationStorage.rememberOpening(descriptor, readerOpening(bootstrap, authorizationVersion), signal);
    } catch (error) {
      signal.throwIfAborted();
      emitReaderDebug('warning', 'READER_OFFLINE_METADATA_FAILED', { cause: error instanceof Error ? error.name : 'storage' });
      return false;
    }
  }
  return { ...original, rememberOpening };
}
