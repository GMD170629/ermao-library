import type { LibraryAdminFileBatch, LibraryAdminFileFinding } from '@/generated/management';

export type FileScan = {
  status: 'idle' | 'running' | 'paused' | 'limited' | 'failed' | 'complete';
  checked: number;
  textSamples: number;
  total: number | null;
  after: string;
  windowStart: number;
  items: LibraryAdminFileFinding[];
};

export const initialScan: FileScan = {
  status: 'idle', checked: 0, textSamples: 0, total: null, after: '', windowStart: 0, items: []
};

export function startScan(scan: FileScan, restart: boolean): FileScan {
  const base = restart ? initialScan : scan;
  return {
    ...base, status: 'running',
    ...(base.status === 'limited' && { items: [], windowStart: base.checked })
  };
}

export function appendBatch(scan: FileScan, batch: LibraryAdminFileBatch): FileScan {
  // Retain findings only, never one result per healthy file. Stop at a
  // batch boundary so a large offline mount cannot exhaust browser memory.
  const items = batch.items.length ? scan.items.concat(batch.items) : scan.items;
  return {
    ...scan, items, textSamples: scan.textSamples + batch.textSamples,
    checked: scan.checked + batch.checked, total: batch.total ?? scan.total,
    status: !batch.nextCursor ? 'complete' : items.length >= 1024 ? 'limited' : 'running',
    after: batch.nextCursor ?? ''
  };
}
