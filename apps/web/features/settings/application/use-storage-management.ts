'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { clearStorage, getStorageUsage, type StorageCategory, type UsagePayload } from '../api/storage-client';

export function useStorageManagement() {
  const [usage, setUsage] = useState<UsagePayload | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(false);
  const controller = useRef<AbortController | null>(null);

  const refresh = useCallback(async (force = true) => {
    controller.current?.abort();
    const current = new AbortController();
    controller.current = current;
    setLoading(true);
    setError(false);
    try {
      const result = await getStorageUsage(current.signal, undefined, force);
      if (!current.signal.aborted) setUsage(result);
    } catch {
      if (!current.signal.aborted) setError(true);
    } finally {
      if (!current.signal.aborted) setLoading(false);
    }
  }, []);

  useEffect(() => {
    let active = true;
    queueMicrotask(() => { if (active) void refresh(false); });
    return () => {
      active = false;
      controller.current?.abort();
    };
  }, [refresh]);

  async function clear(category: StorageCategory, signal: AbortSignal) {
    function update(result: UsagePayload) {
      if (signal.aborted) return;
      setUsage((previous) => previous && {
        ...previous,
        categories: previous.categories.map((row) => row.id === category ? result.categories[0] : row)
      });
    }
    try {
      update(await clearStorage(category, signal));
    } catch (reason) {
      // A failed cleanup may already have removed some files.
      if (!signal.aborted) {
        try {
          update(await getStorageUsage(signal, category));
        } catch {
          if (!signal.aborted) setError(true);
        }
      }
      throw reason;
    }
  }

  return { usage, loading, error, refresh, clear };
}
