'use client';

import { useRouter } from 'next/navigation';
import { useEffect, useState } from 'react';
import { AdminAccessDenied } from '@/lib/management-api';

type Read<T> = (signal: AbortSignal) => Promise<T>;

export function useAdminQuery<T>(read: Read<T>, nextPoll?: (data: T) => number, summaryScope?: string) {
  const router = useRouter();
  const [revision, setRevision] = useState(0);
  const [result, setResult] = useState<{ read: Read<T>; revision: number; summaryScope?: string; data: T | null; at: Date }>();

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    let timer: number | undefined;
    async function load() {
      if (signal.aborted) return;
      try {
        const data = await read(signal);
        if (signal.aborted) return;
        setResult({ read, revision, summaryScope, data, at: new Date() });
        const delay = nextPoll?.(data);
        if (delay) timer = window.setTimeout(load, delay);
      } catch (error) {
        if (signal.aborted) return;
        if (error instanceof AdminAccessDenied) router.replace('/forbidden');
        setResult({ read, revision, summaryScope, data: null, at: new Date() });
      }
    }
    queueMicrotask(load);
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [read, revision, router, nextPoll, summaryScope]);

  // Hide the previous scope synchronously on filter changes, before effects run.
  const current = result?.read === read && result.revision === revision ? result : null;
  return {
    refreshKey: revision,
    data: current?.data,
    // Chart totals remain valid while paging or filtering the rows in the same report.
    previousInScope: !current && summaryScope !== undefined && result?.summaryScope === summaryScope &&
      result.revision === revision ? result.data : undefined,
    updated: current?.data ? current.at : null,
    refresh: () => setRevision((value) => value + 1)
  };
}
