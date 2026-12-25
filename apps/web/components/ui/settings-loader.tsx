'use client';

import { useEffect, useState, type ReactNode } from 'react';
import { useI18n } from '@/i18n/provider';
import { Button } from './button';

type Load<T> = (signal: AbortSignal) => Promise<T>;

// An editor only mounts with confirmed settings. Its saves share the same lifetime as the read.
export function SettingsLoader<T>({ load, message, children }: {
  load: Load<T>;
  message: string;
  children: (value: T, signal: AbortSignal) => ReactNode;
}) {
  const { t } = useI18n();
  const [attempt, retry] = useState(0);
  const [result, setResult] = useState<{
    attempt: number;
    load: Load<T>;
    ready: { value: T; signal: AbortSignal } | null;
  }>();

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    queueMicrotask(() => {
      if (signal.aborted) return;
      void load(signal).then((value) => {
        if (!signal.aborted) setResult({ attempt, load, ready: { value, signal } });
      }).catch(() => {
        if (!signal.aborted) setResult({ attempt, load, ready: null });
      });
    });
    return () => controller.abort();
  }, [load, attempt]);

  if (result?.load !== load || result.attempt !== attempt) {
    return <div className="shuku-loading-panel p-5 text-sm" role="status">{t('正在读取设置')}</div>;
  }
  if (!result.ready) return <div role="alert" className="flex flex-wrap items-center gap-4 rounded-2xl bg-red-50 p-4 text-sm text-red-700">
    {t(message)}
    <Button variant="secondary" onClick={() => retry((n) => n + 1)}>{t('重试')}</Button>
  </div>;
  return children(result.ready.value, result.ready.signal);
}
