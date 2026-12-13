import { useCallback, useEffect, useRef, useState } from 'react';
import { useI18n } from '@/i18n/provider';
import {
  api,
  ApiFailure,
  randomKey,
  send,
  stage,
  type Credentials,
  type Grant,
  type Detail,
  type PhoneView,
  type Selected,
  type Status,
  type Target,
  type Task,
} from './transport';

type Pending = Task & { files: Selected[]; target: Target; reason?: string };
export type Control = 'pause' | 'resume' | 'cancel' | 'retry' | 'rescan';
export function useTransfers(phone: boolean, credentials: Credentials | null, grant: Grant | null) {
  const { t } = useI18n();
  const [rows, setRows] = useState<Task[]>([]);
  const [drafts, setDrafts] = useState<Pending[]>([]);
  const [count, setCount] = useState(30);
  const [revision, refreshState] = useState(0);
  const refresh = useCallback(() => refreshState((r) => r + 1), []);
  const [status, setStatus] = useState<Status | null>(null);
  const [view, setView] = useState<PhoneView | null>(null);
  const [selection, select] = useState('');
  const [detail, setDetail] = useState<Detail | null>(null);
  const [offline, setOffline] = useState(false),
    [invalid, setInvalid] = useState(false);
  const [error, setError] = useState('');
  const [speeds, setSpeeds] = useState<Record<string, number>>({});
  const lifecycle = useRef<AbortController | null>(null);
  const retained = useRef(new Map<string, { files: Selected[]; target: Target }>());
  useEffect(() => {
    const current = new AbortController();
    lifecycle.current = current;
    return () => current.abort();
  }, []);
  const reason = (error: unknown) =>
    error instanceof ApiFailure && error.message ? error.message : t('网络连接失败，请检查后重试');
  useEffect(() => {
    if (phone && !credentials) return;
    const controller = new AbortController(),
      signal = controller.signal;
    let timer: number,
      previous: Task[] = [],
      last = performance.now();
    const poll = async () => {
      let delay = 1200;
      try {
        let items: Task[],
          current: Detail | null = null;
        if (credentials) {
          const result = await api<PhoneView>(
            'wifi/sender' + (selection ? '?taskId=' + encodeURIComponent(selection) : ''),
            signal,
            'GET',
            undefined,
            credentials,
          );
          if (signal.aborted) return;
          setView(result);
          items = result.items;
          const selected = items.find((item) => item.id === selection);
          if (selected && result.files) current = { ...selected, files: result.files };
          if (result.ended && !items.some((item) => ['active', 'import'].includes(stage(item)))) delay = 0;
        } else {
          const [list, one, state] = await Promise.all([
            api<{ items: Task[] }>('transfers?pageSize=' + count, signal),
            selection ? api<Detail>('transfers/' + encodeURIComponent(selection), signal) : null,
            grant
              ? api<Status>('transfers/wifi/sessions/' + grant.id, signal).catch((e) => {
                  if (e instanceof ApiFailure && e.status === 404)
                    return {
                      ended: true,
                      connected: false,
                      device: null,
                      targetDirectory: '',
                      libraryId: '',
                    };
                  throw e;
                })
              : null,
          ]);
          if (signal.aborted) return;
          items = list.items;
          current = one;
          setStatus(state);
          if (!grant && !items.some((row) => stage(row) === 'active' || stage(row) === 'import'))
            delay = 5000;
        }
        const now = performance.now(),
          rates: Record<string, number> = {};
        for (const row of items) {
          const prev = previous.find((p) => p.id === row.id);
          if (prev && prev.transferredBytes < row.transferredBytes)
            rates[row.id] = (1000 * (row.transferredBytes - prev.transferredBytes)) / (now - last);
          if (row.transferStatus === 'PUBLISHED') retained.current.delete(row.id);
        }
        previous = items;
        last = now;
        setSpeeds(rates);
        setRows(items);
        setDetail(current);
        setOffline(false);
        setInvalid(false);
        setDrafts((old) => old.filter((d) => !items.some((i) => i.id === d.id)));
      } catch (e) {
        if (signal.aborted) return;
        if (phone && e instanceof ApiFailure && e.status === 404) {
          setInvalid(true);
          delay = 0;
        } else setOffline(true);
      }
      if (delay && !signal.aborted) timer = window.setTimeout(poll, delay);
    };
    void poll();
    return () => {
      controller.abort();
      clearTimeout(timer);
    };
  }, [phone, credentials, grant, count, revision, selection]);
  async function act(id: string, control: Control) {
    const signal = lifecycle.current!.signal;
    try {
      setError('');
      await api<Detail>('transfers/' + id + '/' + control, signal, 'POST');
      if (!signal.aborted) refresh();
    } catch (e) {
      if (!signal.aborted) setError(reason(e));
    }
  }
  async function upload(files: Selected[], target: Target, replace?: string) {
    if (!files.length) {
      setError(t('请选择要导入的文件'));
      return;
    }
    if (phone && !credentials) return;
    if (!lifecycle.current || lifecycle.current.signal.aborted) return;
    setError('');
    const signal = lifecycle.current!.signal;
    const id = randomKey(),
      totalBytes = files.reduce((total, f) => total + f.file.size, 0);
    const item: Pending = {
      ...target,
      id,
      files,
      target,
      displayName: files[0].path.split('/')[0],
      fileCount: files.length,
      origin: phone ? 'WIFI' : 'WEB',
      totalBytes,
      transferredBytes: 0,
      transferStatus: 'TRANSFERRING',
      sessionId: null,
      importStatus: null,
      errorCode: null,
    };
    setDrafts((old) => [item, ...old.filter((o) => o.id !== replace)]);
    const started = performance.now();
    const patch = (values: Partial<Pending>) =>
      setDrafts((old) => old.map((d) => (d.id === id ? { ...d, ...values } : d)));
    try {
      const tid = await send(files, target, credentials, signal, (ratio) => {
        const transferredBytes = Math.round(totalBytes * ratio);
        patch({ transferredBytes, transferStatus: ratio === 1 ? 'PUBLISHING' : 'TRANSFERRING' });
        setSpeeds((old) => ({
          ...old,
          [id]: (transferredBytes * 1000) / Math.max(1, performance.now() - started),
        }));
      });
      if (signal.aborted) return;
      patch({ id: tid, transferStatus: 'PUBLISHED', transferredBytes: totalBytes });
      refresh();
    } catch (e) {
      if (signal.aborted) return;
      if (e instanceof ApiFailure && e.failed?.transferId) {
        // Never resend a sibling that was already published.
        const failed = e.failed;
        retained.current.set(failed.transferId, { files: files.slice(-failed.files.length), target });
        setDrafts((items) => items.filter((item) => item.id !== id));
        setError(reason(e));
      } else patch({ errorCode: 'UPLOAD_FAILED', reason: reason(e), transferStatus: 'FAILED' });
      refresh();
    }
  }
  const run = async <T>(work: (signal: AbortSignal) => Promise<T>, done: (value: T) => void) => {
    const signal = lifecycle.current!.signal;
    setError('');
    try {
      const result = await work(signal);
      if (!signal.aborted) {
        done(result);
        refresh();
      }
    } catch (e) {
      if (!signal.aborted) setError(reason(e));
    }
  };
  const visible = rows.filter(
    (row) =>
      !drafts.some((d) => d.id === row.id) &&
      !(phone && row.transferStatus === 'TRANSFERRING' && drafts.length),
  );
  const retry = detail && retained.current.get(detail.id);
  const retryFailed =
    retry && !view?.ended
      ? () => {
          retained.current.delete(detail!.id);
          select('');
          void upload(retry.files, retry.target);
        }
      : null;
  return {
    retryFailed,
    all: [...drafts, ...visible],
    drafts,
    speeds,
    more: !phone && rows.length === count,
    loadMore: () => setCount((n) => n + 30),
    act,
    run,
    upload,
    selection,
    select,
    detail: detail?.id === selection ? detail : null,
    view,
    status,
    offline,
    invalid,
    error,
    setError,
    refresh,
  };
}
export type Transfers = ReturnType<typeof useTransfers>;
