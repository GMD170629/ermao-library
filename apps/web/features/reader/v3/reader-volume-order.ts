import type { ReaderBootstrap, ReaderResource } from './api';

export type VolumeTurn = {
  edge: 'start' | 'end';
  automatic?: { continuous: boolean; seconds: number; speed: number };
};

type Entry = Pick<ReaderResource, 'resourceIndex' | 'sortOrder' | 'title' | 'id'>;

function compareText(a: string, b: string) {
  return a < b ? -1 : a > b ? 1 : 0;
}

/** Matches the native reader and the shared reader-volume-order-v1 cases. */
export function compareReadingOrder(a: Entry, b: Entry) {
  return (a.resourceIndex ?? Infinity) - (b.resourceIndex ?? Infinity)
    || a.sortOrder - b.sortOrder
    || compareText(a.title.toLowerCase(), b.title.toLowerCase())
    || compareText(a.id, b.id);
}

export function readingVolumes(bootstrap: ReaderBootstrap, ranks: ReadonlyMap<string, number>, type = bootstrap.readerType) {
  const ordered = bootstrap.availableResources.filter((entry) =>
    entry.bookId === bootstrap.book.id && entry.readerType === type).sort(compareReadingOrder);
  if (!ranks.size) return ordered;
  // Only fill slots from the displayed directory, keeping unseen pages and other volume numbers in place.
  const shown = ordered.filter((entry) => ranks.has(entry.id)).sort((a, b) =>
    (a.resourceIndex ?? Infinity) - (b.resourceIndex ?? Infinity) || ranks.get(a.id)! - ranks.get(b.id)!);
  let index = 0;
  return ordered.map((entry) => ranks.has(entry.id) ? shown[index++]! : entry);
}

export function adjacentVolume(
  entries: readonly ReaderResource[], current: number, forward: boolean,
  options?: { skipRead: boolean; skipDuplicates: boolean }
) {
  const origin = entries[current];
  if (!origin) return;
  const step = forward ? 1 : -1;
  for (let index = current + step; entries[index]; index += step) {
    const row = entries[index]!;
    if (options?.skipDuplicates && origin.resourceIndex !== null && row.resourceIndex === origin.resourceIndex) continue;
    if (forward && options?.skipRead && row.resourceCompleted) continue;
    return row;
  }
}
