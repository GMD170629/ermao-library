'use client';

import { useEffect, useRef, useState } from 'react';
import { useToast } from '@/components/ui/feedback';
import { useI18n } from '@/i18n/provider';
import { scanLibrary } from './api/client';

export function useLibraryScan() {
  const { t } = useI18n();
  const toast = useToast();
  const [scanningIds, setScanningIds] = useState<Set<string>>(new Set());
  const scanRequests = useRef(new Map<string, AbortController>());
  useEffect(() => {
    const requests = scanRequests.current;
    return () => { for (const controller of requests.values()) controller.abort(); requests.clear(); };
  }, []);

  async function requestScan(libraryId: string, onQueued?: () => void) {
    if (scanRequests.current.has(libraryId)) return;
    const controller = new AbortController();
    scanRequests.current.set(libraryId, controller);
    setScanningIds((current) => new Set(current).add(libraryId));
    try {
      const result = await scanLibrary(libraryId, controller.signal);
      if (!controller.signal.aborted) {
        toast.success(t(result.enqueued ? '已加入扫描队列' : '扫描任务已存在'));
        onQueued?.();
      }
    } catch {
      if (!controller.signal.aborted) toast.error(t('扫描入队失败'));
    } finally {
      if (scanRequests.current.get(libraryId) === controller) scanRequests.current.delete(libraryId);
      if (!controller.signal.aborted) setScanningIds((current) => {
        const next = new Set(current);
        next.delete(libraryId);
        return next;
      });
    }
  }

  return { scanningIds, requestScan };
}
