import {
  OriginalPublicationStoreError,
  ORIGINAL_CHUNK_BYTES,
  type OriginalArtifact,
  type OriginalPublicationDescriptor,
  type OriginalStoragePort,
  type OriginalStoreSession
} from './original-store-contract';

export const ORIGINAL_DATABASE_NAME = 'shuku-reader-originals-v1';

const METADATA = 'metadata';
const CHUNKS = 'chunks';
const SESSION_KEY = 'session';

// Explicitly pinned comics share the account transaction and deletion path
// with originals. They have their own keys, outside automatic file eviction.
export type ComicBytes = { bytes: ArrayBuffer; iv?: Uint8Array<ArrayBuffer> };
export type StoredComicPage = { type: string; display: ComicBytes; original?: ComicBytes };
export type ComicVolume = {
  id: string;
  resourceId: string;
  title: string;
  revision: string;
  pages: number;
  bytes: number;
  count: number;
  salt?: Uint8Array<ArrayBuffer>;
  owner: OriginalStoreSession;
  coldStart: boolean;
};
const comicKey = (resourceId: string) => 'comic:' + resourceId;
const pendingKey = (resourceId: string) => 'comic-download:' + resourceId;

type ArtifactRecord = {
  key: string;
  namespace: string;
  epoch: string;
  identity: string;
  resource: string;
  mime: string;
  size: number;
  length: number;
  count: number;
  complete: boolean;
  writer?: string;
  opening?: unknown;
};

export function originalIdentity(descriptor: OriginalPublicationDescriptor): string {
  return JSON.stringify([descriptor.namespace, descriptor.resourceId, descriptor.assetId,
    descriptor.assetVersion, descriptor.sourceFormat, descriptor.mimeType, descriptor.sizeBytes]);
}
function resource(descriptor: OriginalPublicationDescriptor): string {
  return JSON.stringify([descriptor.namespace, descriptor.resourceId, descriptor.assetId]);
}
function object(value: unknown): Record<string, unknown> {
  if (typeof value !== 'object' || value === null) throw new OriginalPublicationStoreError('ORIGINAL_CACHE_IO');
  return value as Record<string, unknown>;
}
function artifactRecord(value: unknown): ArtifactRecord {
  const item = object(value);
  if (typeof item.key !== 'string' || !item.key.startsWith('artifact:')
    || typeof item.namespace !== 'string' || typeof item.epoch !== 'string'
    || typeof item.identity !== 'string' || typeof item.resource !== 'string'
    || typeof item.mime !== 'string' || typeof item.complete !== 'boolean'
    || typeof item.size !== 'number' || !Number.isSafeInteger(item.size) || item.size < 0
    || typeof item.length !== 'number' || !Number.isSafeInteger(item.length) || item.length < 0 || item.length > item.size
    || typeof item.count !== 'number' || !Number.isSafeInteger(item.count) || item.count < 0 || item.count > item.length) {
    throw new OriginalPublicationStoreError('ORIGINAL_CACHE_IO');
  }
  return { key: item.key, namespace: item.namespace, epoch: item.epoch, identity: item.identity,
    resource: item.resource, mime: item.mime, complete: item.complete, size: item.size,
    length: item.length, count: item.count, writer: typeof item.writer === 'string' ? item.writer : undefined, opening: item.opening };
}
function uniqueId(): string {
  return [...crypto.getRandomValues(new Uint32Array(4))].map((part) => part.toString(16).padStart(8, '0')).join('');
}
function request<T>(operation: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    operation.onsuccess = () => resolve(operation.result);
    operation.onerror = () => reject(operation.error ?? new OriginalPublicationStoreError('ORIGINAL_CACHE_IO'));
  });
}
function aborted(): DOMException { return new DOMException('Reader session changed', 'AbortError'); }

/** One database for original bytes. Every write checks the session in the same transaction. */
export class IndexedDbPublicationStorage implements OriginalStoragePort {
  private database: Promise<IDBDatabase> | null = null;
  private transition: Promise<void> = Promise.resolve();
  private requestedNamespace: string | null = null;

  constructor(private readonly factory: () => IDBFactory = () => indexedDB) {}

  private open(): Promise<IDBDatabase> {
    if (this.database) return this.database;
    const opening = new Promise<IDBDatabase>((resolve, reject) => {
      const operation = this.factory().open(ORIGINAL_DATABASE_NAME, 1);
      let blocked = false;
      operation.onupgradeneeded = () => {
        const db = operation.result;
        const metadata = db.createObjectStore(METADATA, { keyPath: 'key' });
        metadata.createIndex('identity', 'identity');
        metadata.createIndex('namespace', 'namespace');
        db.createObjectStore(CHUNKS, { keyPath: ['artifact', 'index'] });
      };
      operation.onsuccess = () => {
        const db = operation.result;
        if (blocked) { db.close(); return; }
        db.onversionchange = () => { db.close(); this.database = null; };
        db.onclose = () => { this.database = null; };
        resolve(db);
      };
      operation.onerror = () => reject(operation.error ?? new OriginalPublicationStoreError('ORIGINAL_CACHE_IO'));
      operation.onblocked = () => { blocked = true; reject(new OriginalPublicationStoreError('ORIGINAL_CACHE_IO')); };
    });
    this.database = opening;
    void opening.catch(() => { if (this.database === opening) this.database = null; });
    return opening;
  }

  private async transaction<T>(mode: IDBTransactionMode, action: (tx: IDBTransaction) => Promise<T>, signal?: AbortSignal): Promise<T> {
    const db = await this.open();
    signal?.throwIfAborted();
    const tx = db.transaction([METADATA, CHUNKS], mode);
    const cancel = () => { try { tx.abort(); } catch { /* transaction already committed */ } };
    signal?.addEventListener('abort', cancel, { once: true });
    const completed = new Promise<void>((resolve, reject) => {
      tx.oncomplete = () => resolve();
      tx.onabort = () => reject(tx.error ?? aborted());
      tx.onerror = () => { /* onabort owns transaction failure */ };
    });
    // Observe early aborts while a request is still settling.
    void completed.catch(() => undefined);
    try {
      const result = await action(tx);
      await completed;
      return result;
    } catch (error) {
      try { tx.abort(); } catch { /* already settled */ }
      await completed.catch(() => undefined);
      throw error;
    } finally { signal?.removeEventListener('abort', cancel); }
  }

  private async authorize(tx: IDBTransaction, session: OriginalStoreSession): Promise<void> {
    const value: unknown = await request(tx.objectStore(METADATA).get(SESSION_KEY));
    if (!value) throw aborted();
    const stored = object(value);
    if (stored.namespace !== session.namespace || stored.epoch !== session.epoch) throw aborted();
  }

  /** Same-namespace activation preserves complete files and does not invalidate another tab. */
  activate(namespace: string | null): Promise<void> {
    this.requestedNamespace = namespace;
    const next = this.transition.catch(() => undefined).then(() => this.transaction('readwrite', async (tx) => {
      const metadata = tx.objectStore(METADATA);
      const value: unknown = await request(metadata.get(SESSION_KEY));
      if (namespace !== null && value && object(value).namespace === namespace) return;
      await request(metadata.clear());
      await request(tx.objectStore(CHUNKS).clear());
      await request(metadata.put({ key: SESSION_KEY, namespace, epoch: uniqueId() }));
    }));
    this.transition = next;
    return next;
  }

  async session(namespace: string): Promise<OriginalStoreSession> {
    await this.transition.catch((cause: unknown) => {
      // Retry a failed activation only while it is still the latest authorized intent.
      // A successful activation followed by another tab's logout must never be replayed.
      if (this.requestedNamespace !== namespace) throw cause;
      return this.activate(namespace);
    });
    return this.transaction('readonly', async (tx) => {
      const value: unknown = await request(tx.objectStore(METADATA).get(SESSION_KEY));
      if (!value) throw aborted();
      const item = object(value);
      if (item.namespace !== namespace || typeof item.epoch !== 'string') throw aborted();
      return { namespace, epoch: item.epoch };
    });
  }

  private async remove(tx: IDBTransaction, id: string): Promise<void> {
    await request(tx.objectStore(CHUNKS).delete(IDBKeyRange.bound([id, 0], [id, Number.MAX_SAFE_INTEGER])));
    await request(tx.objectStore(METADATA).delete(id));
  }

  async currentSession(): Promise<OriginalStoreSession | null> {
    await this.transition;
    return this.transaction('readonly', async tx => {
      const stored = await request(tx.objectStore(METADATA).get(SESSION_KEY));
      return stored && typeof stored.namespace === 'string' && stored.namespace && typeof stored.epoch === 'string'
        ? { namespace: stored.namespace, epoch: stored.epoch } : null;
    });
  }

  async comics(owner: OriginalStoreSession, resourceId?: string): Promise<ComicVolume[]> {
    return this.transaction('readonly', async tx => {
      await this.authorize(tx, owner);
      const range = resourceId ? IDBKeyRange.only(comicKey(resourceId)) : IDBKeyRange.bound('comic:', 'comic;');
      const rows: (ComicVolume & { key: string })[] = await request(tx.objectStore(METADATA).getAll(range));
      return rows.filter(row => row.owner?.epoch === owner.epoch && row.owner.namespace === owner.namespace
        && row.key === comicKey(row.resourceId) && row.count === row.pages && row.pages > 0);
    });
  }

  async startComic(input: Omit<ComicVolume, 'count' | 'bytes' | 'id' | 'coldStart'>): Promise<ComicVolume> {
    return this.transaction('readwrite', async tx => {
      await this.authorize(tx, input.owner);
      const metadata = tx.objectStore(METADATA);
      const key = pendingKey(input.resourceId);
      const previous: ComicVolume | undefined = await request(metadata.get(key));
      if (previous) await this.remove(tx, previous.id);
      const staged = { ...input, id: 'comic-body:' + uniqueId(), count: 0, bytes: 0, coldStart: false };
      await request(metadata.put({ ...staged, key }));
      return staged;
    });
  }

  async appendComic(volume: ComicVolume, index: number, page: StoredComicPage, signal: AbortSignal): Promise<number> {
    return this.transaction('readwrite', async tx => {
      await this.authorize(tx, volume.owner);
      const metadata = tx.objectStore(METADATA);
      const record: ComicVolume | undefined = await request(metadata.get(pendingKey(volume.resourceId)));
      if (!record || record.id !== volume.id || index !== record.count || index >= record.pages) throw aborted();
      const size = page.display.bytes.byteLength + (page.original?.bytes.byteLength ?? 0);
      if (!size) throw new OriginalPublicationStoreError('ORIGINAL_CACHE_IO');
      await request(tx.objectStore(CHUNKS).add({ artifact: record.id, index: index + 1, page }));
      record.count += 1;
      record.bytes += size;
      await request(metadata.put(record));
      return record.bytes;
    }, signal);
  }

  async publishComic(volume: ComicVolume, snapshot: ComicBytes, coldStart: boolean, signal: AbortSignal): Promise<ComicVolume> {
    return this.transaction('readwrite', async tx => {
      await this.authorize(tx, volume.owner);
      const metadata = tx.objectStore(METADATA);
      const key = comicKey(volume.resourceId);
      const pending = pendingKey(volume.resourceId);
      const record: ComicVolume | undefined = await request(metadata.get(pending));
      if (!record || record.id !== volume.id || record.count !== record.pages || !record.count) throw aborted();
      const old: ComicVolume | undefined = await request(metadata.get(key));
      await request(tx.objectStore(CHUNKS).add({ artifact: record.id, index: 0, snapshot }));
      const published = { ...record, key, coldStart, bytes: record.bytes + snapshot.bytes.byteLength };
      await request(metadata.put(published));
      await request(metadata.delete(pending));
      if (old) await this.remove(tx, old.id);
      return published;
    }, signal);
  }

  async comicData(volume: ComicVolume, index: number): Promise<{ snapshot?: ComicBytes; page?: StoredComicPage }> {
    return this.transaction('readonly', async tx => {
      await this.authorize(tx, volume.owner);
      const stored = await request(tx.objectStore(CHUNKS).get([volume.id, index]));
      if (!stored || stored.artifact !== volume.id || stored.index !== index) {
        throw new OriginalPublicationStoreError('ORIGINAL_CACHE_IO');
      }
      return stored;
    });
  }

  async removeComic(volume: ComicVolume, pending = false): Promise<void> {
    await this.transaction('readwrite', async tx => {
      await this.authorize(tx, volume.owner);
      const metadata = tx.objectStore(METADATA);
      const key = pending ? pendingKey(volume.resourceId) : comicKey(volume.resourceId);
      const record: ComicVolume | undefined = await request(metadata.get(key));
      if (record?.id !== volume.id) return;
      await this.remove(tx, volume.id);
      await request(metadata.delete(key));
    });
  }

  async read(session: OriginalStoreSession, descriptor: OriginalPublicationDescriptor): Promise<Blob | null> {
    return this.transaction('readwrite', async (tx) => {
      await this.authorize(tx, session);
      const values: unknown[] = await request(tx.objectStore(METADATA).index('identity').getAll(originalIdentity(descriptor)));
      for (const value of values) {
        const item = object(value);
        if (typeof item.key !== 'string' || !item.key.startsWith('artifact:')) {
          throw new OriginalPublicationStoreError('ORIGINAL_CACHE_IO');
        }
        try {
          const record = artifactRecord(value);
          if (!record.complete || record.epoch !== session.epoch) continue;
          if (record.length !== descriptor.sizeBytes || record.size !== descriptor.sizeBytes
            || record.namespace !== session.namespace || record.resource !== resource(descriptor)
            || record.mime !== descriptor.mimeType) throw new OriginalPublicationStoreError('ORIGINAL_CACHE_IO');
          return await this.readChunks(tx, record);
        } catch (cause) {
          if (!(cause instanceof OriginalPublicationStoreError)) throw cause;
          // Invalid cached metadata/bytes are disposable; an actual IDB failure still propagates.
          await this.remove(tx, item.key);
        }
      }
      return null;
    });
  }

  private async readChunks(tx: IDBTransaction, record: ArtifactRecord, verifyOnly = false): Promise<Blob> {
    const parts: Blob[] = [];
    let length = 0;
    for (let index = 0; index < record.count; index += 1) {
      const chunk = object(await request(tx.objectStore(CHUNKS).get([record.key, index])));
      // Some WebKit stores reject Blob writes. Older cached books keep
      // their Blob parts until normal eviction or replacement.
      const part = chunk.bytes instanceof ArrayBuffer ? new Blob([chunk.bytes]) : chunk.blob;
      if (chunk.artifact !== record.key || chunk.index !== index || !(part instanceof Blob)
        || part.size === 0 || part.size > ORIGINAL_CHUNK_BYTES) {
        throw new OriginalPublicationStoreError('ORIGINAL_CACHE_IO');
      }
      length += part.size;
      if (length > record.size) throw new OriginalPublicationStoreError('ORIGINAL_CACHE_IO');
      if (!verifyOnly) parts.push(part);
    }
    if (length !== record.length) throw new OriginalPublicationStoreError('ORIGINAL_CACHE_IO');
    return new Blob(parts, { type: record.mime });
  }

  async rememberOpening(descriptor: OriginalPublicationDescriptor, opening: unknown, signal: AbortSignal) {
    const session = await this.session(descriptor.namespace);
    return this.transaction('readwrite', async (tx) => {
      await this.authorize(tx, session);
      const metadata = tx.objectStore(METADATA);
      const matches: unknown[] = await request(metadata.index('identity').getAll(originalIdentity(descriptor)));
      const match = matches.map(artifactRecord).find((r) => r.complete && r.epoch === session.epoch && r.length === descriptor.sizeBytes);
      if (!match) return false;
      await request(metadata.put({ ...match, opening }));
      return true;
    }, signal);
  }

  /** Cold PWA launches have no sessionStorage. Only the active IDB session may enumerate its own originals. */
  async openings() {
    await this.transition;
    return this.transaction('readonly', async (tx) => {
      const metadata = tx.objectStore(METADATA);
      const value: unknown = await request(metadata.get(SESSION_KEY));
      if (!value) return [];
      const { namespace, epoch } = object(value);
      if (typeof namespace !== 'string' || typeof epoch !== 'string') return [];
      const rows: unknown[] = await request(metadata.index('namespace').getAll(namespace));
      return rows.flatMap((row) => {
        const item = object(row);
        if (item.key === SESSION_KEY || item.epoch !== epoch || !item.opening) return [];
        const record = artifactRecord(item);
        return record.complete && record.length === record.size
          ? [{ namespace, opening: record.opening, identity: record.identity }] : [];
      });
    });
  }

  async resume(session: OriginalStoreSession, descriptor: OriginalPublicationDescriptor): Promise<OriginalArtifact | null> {
    return this.transaction('readwrite', async (tx) => {
      await this.authorize(tx, session);
      const metadata = tx.objectStore(METADATA);
      const candidates: unknown[] = await request(metadata.index('identity').getAll(originalIdentity(descriptor)));
      const partials = candidates.map(artifactRecord).filter((item) => !item.complete && item.epoch === session.epoch
        && item.namespace === session.namespace && item.resource === resource(descriptor) && item.size === descriptor.sizeBytes);
      for (const record of partials.sort((a, b) => b.length - a.length)) {
        if (record.length === 0) continue;
        // A crash after the last chunk but before EOF is not a verified publication.
        if (record.length === record.size) { await this.remove(tx, record.key); continue; }
        try { await this.readChunks(tx, record, true); }
        catch (error) {
          if (!(error instanceof OriginalPublicationStoreError)) throw error;
          await this.remove(tx, record.key);
          continue;
        }
        // Claim the prefix atomically. A late callback from the old writer can
        // neither append to it nor discard a newer writer's bytes.
        const writer = uniqueId();
        await request(metadata.put({ ...record, writer }));
        return { id: record.key, session, writer, offset: record.length };
      }
      return null;
    });
  }

  async begin(session: OriginalStoreSession, descriptor: OriginalPublicationDescriptor): Promise<OriginalArtifact> {
    const id = `artifact:${uniqueId()}`;
    const writer = uniqueId();
    await this.transaction('readwrite', async (tx) => {
      await this.authorize(tx, session);
      await request(tx.objectStore(METADATA).put({ key: id, namespace: session.namespace, epoch: session.epoch,
        identity: originalIdentity(descriptor), resource: resource(descriptor), mime: descriptor.mimeType,
        size: descriptor.sizeBytes, length: 0, count: 0, complete: false, writer } satisfies ArtifactRecord));
    });
    return { id, session, writer, offset: 0 };
  }

  async append(artifact: OriginalArtifact, bytes: ArrayBuffer): Promise<void> {
    if (bytes.byteLength <= 0 || bytes.byteLength > ORIGINAL_CHUNK_BYTES) throw new OriginalPublicationStoreError('ORIGINAL_LENGTH_INVALID');
    await this.transaction('readwrite', async (tx) => {
      await this.authorize(tx, artifact.session);
      const metadata = tx.objectStore(METADATA);
      const record = artifactRecord(await request(metadata.get(artifact.id)));
      if (record.complete || record.epoch !== artifact.session.epoch || record.writer !== artifact.writer) throw aborted();
      if (record.length + bytes.byteLength > record.size) throw new OriginalPublicationStoreError('ORIGINAL_LENGTH_INVALID');
      await request(tx.objectStore(CHUNKS).put({ artifact: artifact.id, index: record.count, bytes }));
      await request(metadata.put({ ...record, length: record.length + bytes.byteLength, count: record.count + 1 }));
    });
  }

  async complete(artifact: OriginalArtifact, signal: AbortSignal): Promise<void> {
    await this.transaction('readwrite', async (tx) => {
      await this.authorize(tx, artifact.session);
      const metadata = tx.objectStore(METADATA);
      const record = artifactRecord(await request(metadata.get(artifact.id)));
      if (record.complete || record.epoch !== artifact.session.epoch || record.writer !== artifact.writer) throw aborted();
      if (record.length !== record.size) throw new OriginalPublicationStoreError('ORIGINAL_LENGTH_INVALID');
      await request(metadata.put({ ...record, complete: true }));
      const values: unknown[] = await request(metadata.index('namespace').getAll(artifact.session.namespace));
      for (const value of values) {
        const item = object(value);
        if (item.key === SESSION_KEY) continue;
        const old = artifactRecord(value);
        if (old.key !== artifact.id && old.resource === record.resource && (old.complete || old.identity !== record.identity)) await this.remove(tx, old.key);
      }
    }, signal);
  }

  async discard(artifact: OriginalArtifact): Promise<void> {
    await this.transaction('readwrite', async (tx) => {
      const value: unknown = await request(tx.objectStore(METADATA).get(artifact.id));
      if (value && !object(value).complete && object(value).writer === artifact.writer) await this.remove(tx, artifact.id);
    });
  }

  async reclaim(session: OriginalStoreSession, descriptor: OriginalPublicationDescriptor): Promise<number> {
    return this.transaction('readwrite', async (tx) => {
      await this.authorize(tx, session);
      const values: unknown[] = await request(tx.objectStore(METADATA).index('namespace').getAll(session.namespace));
      let deleted = 0;
      for (const value of values) {
        if (object(value).key === SESSION_KEY) continue;
        const record = artifactRecord(value);
        if (record.complete && record.identity !== originalIdentity(descriptor)) {
          await this.remove(tx, record.key);
          deleted += 1;
        }
      }
      return deleted;
    });
  }
}
