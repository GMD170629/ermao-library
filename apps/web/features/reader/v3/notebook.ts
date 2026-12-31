export const markColors = ['yellow', 'green', 'blue', 'pink', 'purple'] as const;
export const markStyles = ['highlight', 'underline', 'wavy', 'strike'] as const;
export type MarkColor = typeof markColors[number];
export type MarkStyle = typeof markStyles[number];
export const markTint: Record<MarkColor, string> = {
  yellow: '#e4a724', green: '#32aa78', blue: '#428fe4', pink: '#e56c93', purple: '#9969dc'
};

export type TextAnchor = {
  edition: string;
  spine: number;
  offset: number | null;
  locator: Record<string, unknown>;
};
export type TextExcerpt = { anchor: TextAnchor; quote: string; chapter: string };
export type Annotation = TextExcerpt & {
  body: string;
  tags: string[];
  color: MarkColor;
  style: MarkStyle;
  createdAt: number;
  updatedAt: number;
};
export type ReaderNote = Annotation & { id: string };
export type MarkAppearance = Pick<Annotation, 'color' | 'style'>;
export type MarkChange = { color: MarkColor } | { style: MarkStyle };
export type LibraryNote = Omit<ReaderNote, 'anchor'> & { resourceId: string; bookId: string; title: string };
export type NoteChange = { id: string; mutationId: string; revision: number; value: Annotation | null };
type Entry = {
  id: string;
  remote?: NoteChange;
  pending?: NoteChange;
  sent?: string;
  conflict?: boolean;
};
export type Notebook = {
  cursor: number;
  entries: Entry[];
  history: string[];
  bookId: string;
  title: string;
  resourceId: string;
};

export function visibleNotes(book: Notebook): ReaderNote[] {
  return book.entries.flatMap(({ id, pending, remote }) => {
    const value = (pending ?? remote)?.value;
    return value ? [{ id, ...value }] : [];
  }).sort((a, b) => a.anchor.spine - b.anchor.spine ||
    Number(a.anchor.locator.locations && (a.anchor.locator.locations as {progression?: number}).progression || 0) -
    Number(b.anchor.locator.locations && (b.anchor.locator.locations as {progression?: number}).progression || 0)
    || a.createdAt - b.createdAt);
}

export function sameAnnotation(current: Annotation | null | undefined, original: Annotation) {
  return current?.updatedAt === original.updatedAt && current.body === original.body && current.style === original.style &&
    current.color === original.color && current.quote === original.quote && JSON.stringify(current.tags) === JSON.stringify(original.tags);
}

export function markAppearance(raw: unknown): MarkAppearance {
  if (raw && typeof raw === 'object' && 'color' in raw && 'style' in raw) {
    const color = markColors.find((item) => item === raw.color);
    const style = markStyles.find((item) => item === raw.style);
    if (color && style) return { color, style };
  }
  return { color: 'yellow', style: 'highlight' };
}

function currentAnnotation(book: Notebook, id: string) {
  const entry = book.entries.find((row) => row.id === id);
  return (entry?.pending ?? entry?.remote)?.value;
}

export function changedMarkAppearance(before: Notebook, after: Notebook, id: string): MarkAppearance | undefined {
  const previous = currentAnnotation(before, id);
  const next = currentAnnotation(after, id);
  if (!next || (next.color === previous?.color && next.style === previous?.style)) return;
  return { color: next.color, style: next.style };
}

export function restyleNote(book: Notebook, id: string, change: MarkChange, mutationId: string, now: number) {
  // Re-read the other field in the transaction, even when two taps preceded the next render.
  const value = currentAnnotation(book, id);
  if (!value || ('color' in change ? value.color === change.color : value.style === change.style)) return book;
  return changeNote(book, id, { ...value, ...change, updatedAt: now }, mutationId);
}

export function changeNote(book: Notebook, id: string, value: Annotation | null, mutationId: string, original?: Annotation): Notebook {
  const previous = book.entries.find((entry) => entry.id === id);
  if (previous?.conflict || previous?.remote?.value === null) return book;
  if (original && !sameAnnotation((previous?.pending ?? previous?.remote)?.value, original)) return book;
  const entries = book.entries.filter((entry) => entry.id !== id);
  if (value || previous?.remote || previous?.sent) {
    entries.push({ ...previous, id, pending: { id, value, mutationId, revision: previous?.remote?.revision ?? 0 } });
  }
  return { ...book, entries };
}

function mergeChanges(base: Annotation, local: Annotation, other: Annotation): Annotation | null {
  const merged = { ...other, updatedAt: Math.max(local.updatedAt, other.updatedAt) };
  for (const field of ['color', 'style', 'body', 'tags', 'anchor', 'quote', 'chapter'] as const) {
    const before = JSON.stringify(base[field]);
    const mine = JSON.stringify(local[field]);
    const theirs = JSON.stringify(other[field]);
    if (before === mine || mine === theirs) continue;
    if (before !== theirs) return null;
    Object.assign(merged, { [field]: local[field] });
  }
  return merged;
}

function reconcile(previous: Entry | undefined, remote: NoteChange): Entry {
  const { id } = remote;
  if (previous?.remote && previous.remote.revision >= remote.revision) return previous;
  const pending = previous?.pending;
  if (!pending || remote.mutationId === pending.mutationId || (!remote.value && !pending.value)) return { id, remote };
  // An edit may have arrived locally while the previous PUT was in flight.
  if (remote.mutationId === previous.sent) {
    return { id, remote, pending: { ...pending, revision: remote.revision } };
  }
  if (!previous.conflict && previous.remote?.value && pending.value && remote.value) {
    const value = mergeChanges(previous.remote.value, pending.value, remote.value);
    if (value) return { id, remote, pending: { ...pending, revision: remote.revision, value } };
  }
  return { id, remote, pending, conflict: true };
}

// Only an ordered incremental read can advance the cursor. A PUT may skip other devices' edits.
export function receiveNotes(book: Notebook, rows: NoteChange[], pulled: boolean): Notebook {
  const entries = new Map(book.entries.map((entry) => [entry.id, entry]));
  let cursor = book.cursor;
  for (const row of rows) {
    entries.set(row.id, reconcile(entries.get(row.id), row));
    if (pulled) cursor = Math.max(cursor, row.revision);
  }
  return { ...book, entries: Array.from(entries.values()), cursor };
}

export function resolveNote(book: Notebook, id: string, copyId: string | null, mutationId: string): Notebook {
  const entry = book.entries.find((item) => item.id === id);
  if (!entry?.pending || !entry.conflict) return book;
  const next = { ...book, entries: book.entries.map((item) => item !== entry ? item : { id, remote: item.remote }) };
  if (!copyId) return next;
  return changeNote(next, entry.pending.value ? copyId : id, entry.pending.value, mutationId);
}

export function noteTags(input: string): string[] {
  return Array.from(new Set(input.split(/[,，、\n]/).map((word) => word.trim()).filter(Boolean)));
}

export function noteMatches(note: Omit<ReaderNote, 'anchor'> & { title?: string }, keyword: string, color: string, style: string) {
  return (!color || color === note.color) && (!style || style === note.style) &&
    [note.title ?? '', note.chapter, note.quote, note.body, ...note.tags].some((word) => word.toLocaleLowerCase().includes(keyword.trim().toLocaleLowerCase()));
}

export type NoteGrouping = 'timeline' | 'books' | 'topics';

export function groupLibraryNotes(notes: LibraryNote[], mode: NoteGrouping, day: (time: number) => string) {
  const groups = new Map<string, { key: string; title: string; notes: LibraryNote[] }>();
  for (const note of notes) {
    const keys = mode === 'topics' ? new Set(note.tags.length ? note.tags : [''])
      : [mode === 'books' ? note.bookId : day(note.updatedAt)];
    for (const key of keys) {
      const group = groups.get(key) ?? { key, title: mode === 'books' ? note.title : key, notes: [] as LibraryNote[] };
      group.notes.push(note);
      groups.set(key, group);
    }
  }
  return Array.from(groups.values());
}

export function noteExport(notes: (ReaderNote | LibraryNote)[], title: string, markdown: boolean) {
  const lines = [(markdown ? '# ' : '') + title];
  let chapter: string | undefined;
  for (const note of notes) {
    const heading = 'title' in note ? [note.title, note.chapter].filter(Boolean).join(' · ') : note.chapter;
    if (chapter !== heading) {
      chapter = heading;
      if (chapter) lines.push((markdown ? '## ' : '') + chapter);
    }
    lines.push(markdown ? note.quote.split('\n').map((line) => '> ' + line).join('\n') : note.quote);
    if (note.body) lines.push(note.body);
    if (note.tags.length) lines.push(note.tags.map((tag) => '#' + tag).join(' '));
  }
  return lines.join('\n\n') + '\n';
}
