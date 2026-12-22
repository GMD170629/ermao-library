'use client';

import { useRouter } from 'next/navigation';
import { useEffect, useRef, useState } from 'react';
import { AdminAccessDenied } from '@/lib/management-api';
import { fetchFileBatch } from '../api/admin-health';
import { appendBatch, initialScan, startScan } from '../model/file-scan';

export function useHealthScan(libraryId: string) {
  const router = useRouter();
  const [scan, setScan] = useState(initialScan);
  const active = useRef<AbortController | null>(null);

  useEffect(() => () => active.current?.abort(), []);

  function pause() {
    active.current?.abort();
    active.current = null;
    setScan((checkpoint) => checkpoint.status === 'running' ? { ...checkpoint, status: 'paused' } : checkpoint);
  }

  async function run(restart = false) {
    active.current?.abort();
    const controller = new AbortController();
    active.current = controller;
    const { signal } = controller;
    let checkpoint = startScan(scan, restart || scan.status === 'complete');
    setScan(checkpoint);
    try {
      while (checkpoint.status === 'running') {
        const batch = await fetchFileBatch(signal, libraryId, checkpoint.after);
        if (signal.aborted) return;
        checkpoint = appendBatch(checkpoint, batch);
        setScan(checkpoint);
      }
    } catch (error) {
      if (signal.aborted) return;
      if (error instanceof AdminAccessDenied) {
        setScan(initialScan);
        router.replace('/forbidden');
        return;
      }
      setScan({ ...checkpoint, status: 'failed' });
    } finally {
      if (active.current === controller) active.current = null;
    }
  }

  return { scan, run, pause };
}

export type HealthScan = ReturnType<typeof useHealthScan>;
