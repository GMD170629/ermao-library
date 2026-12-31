/** Keep missing and legacy placeholder authors blank in presentation. */
export function authorDisplayLabel(author: string | null | undefined): string {
  const value = author?.trim() ?? '';
  return value === '未知作者' ? '' : value;
}

export type ResourceFormat =
  | 'COMIC' | 'CBZ' | 'CBR' | 'RAR' | 'ZIP' | 'CB7' | '7Z' | 'EPUB' | 'PDF' | 'AUDIO'
  | 'MP3' | 'M4A' | 'M4B' | 'MOBI' | 'AZW' | 'AZW3' | 'PRC' | 'FB2' | 'TXT'
  | 'IMAGE_DIR' | 'AUDIOBOOK_DIR';
export type ReaderType = 'reflowable' | 'comic' | 'pdf' | 'audio';
export type PublicationStatus = 'UNKNOWN' | 'ONGOING' | 'COMPLETED' | 'HIATUS' | 'CANCELLED';
export type TrackingStatus = 'NOT_TRACKING' | 'TRACKING' | 'PAUSED' | 'IGNORED';

export type ResourceImportSummary = Readonly<{
  ready: number;
  pending: number;
  failed: number;
  failedFiles?: number;
}>;

export type ResourceAssetView = Readonly<{
  id: string;
  title: string;
  path?: string;
  resourceId: string;
  sourceNodeId: string;
  role: string;
  mimeType: string;
  sourceFormat: ResourceFormat | null;
  sortOrder: number;
  sizeBytes: number;
  size: string;
  mtimeMs: number;
  durationMs?: number | null;
  codec?: string | null;
  bitrate?: number | null;
  sampleRate?: number | null;
  channels?: number | null;
  discNumber?: number | null;
  trackNumber?: number | null;
  url: string;
  downloadUrl: string;
}>;

export type ExternalEntry = Readonly<{
  providerId: string;
  externalId: string;
  providerName: string;
  url: string | null;
}>;

export type ReadableResourceView = Readonly<{
  externalEntries?: readonly ExternalEntry[];
  id: string;
  bookId: string;
  sourceNodeId: string;
  title: string;
  description: string;
  generatedFields?: string[];
  resourceIndex: number | null;
  sortOrder: number;
  format: ResourceFormat;
  readerType: ReaderType;
  subtitle?: string | null;
  publisher: string | null;
  publishedAt: string | null;
  language: string | null;
  isbn: string | null;
  identifier: string | null;
  narrator: string | null;
  abridged: boolean | null;
  importStatus: string;
  importError: string | null;
  coverUrl: string;
  sizeBytes: number;
  pageCount: number | null;
  chapterCount: number | null;
  durationMs: number | null;
  trackCount: number | null;
  progress: number;
  lastReadAt: string | null;
  hidden: boolean;
  readable: boolean;
  kindleSendAvailable: boolean;
  assets: ResourceAssetView[];
}>;

export type BookView = Readonly<{
  externalEntries?: readonly ExternalEntry[];
  id: string;
  sourceNodeId: string;
  title: string;
  author: string;
  description: string;
  generatedFields?: string[];
  seriesName: string | null;
  seriesIndex: number | null;
  tags: string[];
  publicationStatus: PublicationStatus;
  trackingStatus: TrackingStatus;
  ignored: boolean;
  organized: boolean;
  metadataQuality: number;
  addedAt: string;
  updatedAt: string;
  coverUrl: string;
  coverStatus: string;
  gradient: string;
  continueResourceId: string | null;
  continueResourceTitle?: string | null;
  continueResourceProgress?: number;
  continueReaderType?: ReaderType | null;
  completed: boolean;
  resources: ReadableResourceView[];
  resourceImportSummary: ResourceImportSummary;
  metadataState?: "WAITING_IMPORT" | "QUEUED" | "RUNNING" | "COMPLETED" | "FAILED";
  metadataPending?: boolean;
  metadataOnlineState?: string | null;
}>;

export const readingLabels = { READING: '在读', UNREAD: '未读', FINISHED: '已读' } as const;
export type BookReadingStatus = keyof typeof readingLabels;

export function bookReadingStatus(book: Pick<BookView, 'completed' | 'resources'>): BookReadingStatus {
  if (book.completed) return 'FINISHED';
  return book.resources.some((resource) => !resource.hidden && resource.progress > 0)
    ? 'READING'
    : 'UNREAD';
}

export function allBookResources(book: BookView): ReadableResourceView[] {
  return book.resources;
}

export function resourceById(book: BookView, resourceId: string | null | undefined): ReadableResourceView | null {
  if (!resourceId) return null;
  return book.resources.find((resource) => resource.id === resourceId) ?? null;
}
