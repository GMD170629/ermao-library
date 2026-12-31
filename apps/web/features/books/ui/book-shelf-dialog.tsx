'use client';

import { useEffect, useRef, useState } from 'react';
import { Button } from '../../../components/ui/button';
import { Library } from 'lucide-react';
import { useToast } from '../../../components/ui/feedback';
import { useI18n } from '@/i18n/provider';
import { addBookToShelf, fetchBookShelfMemberships, type BookShelfMembership } from '../../shelves/public';

export function BookShelfDialog({ book, returnFocusTo, onClose }: {
  book: Readonly<{ id: string; title: string }>;
  returnFocusTo: HTMLElement | null;
  onClose: () => void;
}) {
  const { t } = useI18n();
  const feedback = useToast();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const saveRequest = useRef<AbortController | null>(null);
  const [shelves, setShelves] = useState<BookShelfMembership[]>([]);
  const [shelfId, setShelfId] = useState('');
  const [loading, setLoading] = useState(true);
  const [loadFailed, setLoadFailed] = useState(false);
  const [saveFailed, setSaveFailed] = useState(false);
  const [saving, setSaving] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const dialog = dialogRef.current;
    dialog?.showModal();
    return () => {
      dialog?.close();
      if (returnFocusTo?.isConnected) returnFocusTo.focus();
    };
  }, [returnFocusTo]);

  useEffect(() => () => saveRequest.current?.abort(), []);

  useEffect(() => {
    const controller = new AbortController();
    fetchBookShelfMemberships(book.id, controller.signal).then((items) => {
      if (controller.signal.aborted) return;
      setShelves(items);
      setLoading(false);
    }).catch(() => {
      if (controller.signal.aborted) return;
      setLoadFailed(true);
      setLoading(false);
    });
    return () => controller.abort();
  }, [attempt, book.id]);

  const canAdd = shelves.some((shelf) => shelf.id === shelfId && !shelf.containsBook);

  async function save() {
    if (saveRequest.current || !canAdd) return;
    const controller = new AbortController();
    saveRequest.current = controller;
    setSaving(true);
    setSaveFailed(false);
    try {
      await addBookToShelf(book.id, shelfId, controller.signal);
      if (controller.signal.aborted) return;
      feedback.success(t('图书已加入所选书架'));
      onClose();
    } catch {
      if (!controller.signal.aborted) setSaveFailed(true);
    } finally {
      saveRequest.current = null;
      if (!controller.signal.aborted) setSaving(false);
    }
  }

  return <dialog ref={dialogRef} aria-label={t('加入书架')} onCancel={(event) => {
    event.preventDefault();
    if (!saveRequest.current) onClose();
  }} className="w-[calc(100%-2rem)] max-w-md rounded-3xl bg-[var(--visual-color-app-surface)] p-6 text-[var(--visual-color-app-text-primary)] shadow-2xl backdrop:bg-black/45">
    <div className="flex items-center gap-3">
      <span className="grid h-11 w-11 shrink-0 place-items-center rounded-xl bg-[var(--visual-color-app-accent-softer)] text-[var(--visual-color-app-brand-accent)]">
        <Library size={22} aria-hidden="true" />
      </span>
      <div className="min-w-0">
        <h2 className="text-lg font-semibold">{t('加入书架')}</h2>
        <p data-i18n-skip className="line-clamp-2 break-words text-sm text-[var(--visual-color-app-text-secondary)]">{book.title}</p>
      </div>
    </div>
    {loading ? <p role="status" className="mt-5">{t('正在读取书架…')}</p> : loadFailed ? <div className="mt-5">
      <p role="alert">{t('读取书架失败')}</p>
      <Button variant="secondary" className="mt-3" onClick={() => { setLoadFailed(false); setLoading(true); setAttempt((value) => value + 1); }}>{t('重试')}</Button>
    </div> : shelves.length === 0 ? <p role="status" className="mt-5">{t('暂无普通书架')}</p>
      : shelves.every((shelf) => shelf.containsBook) ? <p role="status" className="mt-5">{t('这本书已在所有普通书架中')}</p>
      : <fieldset disabled={saving} className="mt-5 min-w-0">
      <legend className="mb-2 text-sm font-medium">{t('选择书架')}</legend>
      <div className="max-h-[40dvh] divide-y divide-[var(--visual-color-app-divider)] overflow-y-auto overscroll-contain rounded-xl border border-[var(--visual-color-app-divider)]">
        {shelves.map((shelf) => (
          <label key={shelf.id} className="flex min-h-12 cursor-pointer items-center gap-3 px-4 py-3 text-sm transition-colors hover:bg-[var(--visual-color-app-navigation)] has-[:checked]:bg-[var(--visual-color-app-accent-softer)] has-[:checked]:font-medium has-[:disabled]:cursor-not-allowed has-[:disabled]:opacity-60">
            <span data-i18n-skip className="min-w-0 flex-1 break-words">{shelf.containsBook ? t('{value0}（已加入）', { value0: shelf.name }) : shelf.name}</span>
            <input type="radio" name="shelf" disabled={shelf.containsBook} value={shelf.id} checked={shelfId === shelf.id}
              onChange={() => { setShelfId(shelf.id); setSaveFailed(false); }}
              className="h-4 w-4 shrink-0 accent-[var(--visual-color-app-action-accent)]" />
          </label>
        ))}
      </div>
      <p className="mt-2 text-xs text-[var(--visual-color-app-text-secondary)]">{t('不会从其他书架移除')}</p>
    </fieldset>}
    {saveFailed ? <p role="alert" className="mt-3">{t('保存书架失败')} {t('请稍后重试')}</p> : null}
    <div className="mt-6 grid grid-cols-2 gap-3">
      <Button variant="secondary" disabled={saving} onClick={onClose}>{t('取消')}</Button>
      <Button variant="secondary" aria-busy={saving} disabled={saving || loading || loadFailed || !canAdd} onClick={() => void save()}>
        {saving ? t('正在保存…') : t('加入书架')}
      </Button>
    </div>
  </dialog>;
}
