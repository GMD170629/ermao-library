export type BookContentSort = 'name-asc' | 'name-desc' | 'updated-desc' | 'updated-asc' | 'type-asc' | 'size-desc';
export type BookContentLayout = 'grid' | 'list';

export type BookContentEntry = Readonly<{
  sourceNodeId: string;
  parentSourceNodeId: string | null;
  name: string;
  title: string;
  description: string | null;
  kind: 'FOLDER' | 'FILE';
  physicalKind: 'REGULAR_FILE' | 'DIRECTORY' | 'SYMLINK' | 'OTHER';
  sizeBytes: number | null;
  observedAt: string;
  hasChildren: boolean;
  resourceId: string | null;
  representativeResourceId: string | null;
  coverUrl: string | null;
}>;

export type BookContentsPage = Readonly<{
  bookId: string;
  currentSourceNodeId: string | null;
  currentResourceId: string | null;
  currentNode: BookContentEntry | null;
  currentResourceIds: string[];
  parentSourceNodeId: string | null;
  breadcrumbs: BookContentEntry[];
  entries: BookContentEntry[];
  page: number;
  pageSize: number;
  total: number;
  totalPages: number;
}>;

export type SourceNodeMetadataCandidate = Readonly<{
  generatedFields?: string[];
  sourceIssues?: string[];
  generationSource?: "AI_GENERATED" | null;
  generationNeedsReview?: boolean;
  generationReason?: string | null;
  generationRevision?: string | null;
  id: string;
  source: string;
  title: string | null;
  author: string | null;
  description: string | null;
  tags: string[];
  seriesName: string | null;
  seriesIndex: number | null;
  publisher: string | null;
  publishedAt: string | null;
  language: string | null;
  isbn: string | null;
  identifier: string | null;
  narrator: string | null;
  abridged: boolean | null;
  resourceIndex: number | null;
  coverUrl: string | null;
  confidence: number;
}>;

export function bookContentSortQuery(sort: BookContentSort): Readonly<{ sort: 'name' | 'type' | 'updated' | 'size'; direction: 'asc' | 'desc' }> {
  if (sort === 'name-desc') return { sort: 'name', direction: 'desc' };
  if (sort === 'updated-desc') return { sort: 'updated', direction: 'desc' };
  if (sort === 'updated-asc') return { sort: 'updated', direction: 'asc' };
  if (sort === 'type-asc') return { sort: 'type', direction: 'asc' };
  if (sort === 'size-desc') return { sort: 'size', direction: 'desc' };
  return { sort: 'name', direction: 'asc' };
}

export function isDirectResourceEntry(entry: BookContentEntry): boolean {
  return Boolean(entry.resourceId);
}

export function isSourceDirectoryEntry(entry: BookContentEntry): boolean {
  return entry.kind === 'FOLDER' && !isDirectResourceEntry(entry);
}

export type MetadataIdentity = Readonly<{
  title: string | null;
  author: string | null;
  needsReview: boolean;
  reason: string;
}>;

// Keep only the most recently displayed directory. The reader still decides membership from its own bootstrap.
let displayed: { key: string; user: string; book: string; pages: Map<number, string[]> } | undefined;

export function rememberBookContentOrder(user: string, sort: BookContentSort,
  page: Pick<BookContentsPage, 'bookId' | 'currentSourceNodeId' | 'pageSize' | 'page' | 'entries'>) {
  const key = JSON.stringify([user, page.bookId, page.currentSourceNodeId, sort, page.pageSize]);
  if (displayed?.key !== key) displayed = { key, user, book: page.bookId, pages: new Map() };
  displayed.pages.set(page.page, page.entries.flatMap((entry) => entry.resourceId ? [entry.resourceId] : []));
}

export function bookContentRanks(user: string, book: string): ReadonlyMap<string, number> {
  const ranks = new Map<string, number>();
  if (!user || displayed?.user !== user || displayed.book !== book) return ranks;
  for (const [, ids] of [...displayed.pages].sort(([a], [b]) => a - b)) {
    for (const id of ids) if (!ranks.has(id)) ranks.set(id, ranks.size);
  }
  return ranks;
}
