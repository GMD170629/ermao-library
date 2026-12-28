'use client';

import { Download, Trash2, CheckCircle2 } from 'lucide-react';
import { useEffect, useState, useSyncExternalStore } from 'react';
import { useI18n } from '../../../i18n/provider';
import { savedComics, removeSavedComic, type OfflineComic } from '../v3/offline-comic';
import { comicReaderPath } from '../v3/offline-comic-shell';
import type { ComicVolume } from '../v3/original-publication/indexeddb-publication-storage';

function fileSize(bytes: number, locale: string) {
  const mb = bytes >= 1024 * 1024;
  return new Intl.NumberFormat(locale, {
    style: 'unit', unit: mb ? 'megabyte' : 'kilobyte', maximumFractionDigits: 1
  }).format(bytes / (mb ? 1024 * 1024 : 1024));
}

export function ComicOfflineControl({ volume }: { volume: OfflineComic }) {
  const { locale, t } = useI18n();
  const { saved, count, total, busy, bytes, message } = useSyncExternalStore(volume.subscribe, volume.snapshot, volume.snapshot);
  const [confirm, setConfirm] = useState(false);
  const action = 'flex min-h-11 shrink-0 items-center gap-1.5 rounded-xl px-2 text-sm shuku-reader-accent-text hover:bg-current/5';
  const note = message && {
    storage: t('无法写入浏览器存储，请检查可用空间后重试。'),
    failed: t('整卷还没存完，请检查网络后重试。'),
    changed: t('本卷已更新，请重新打开后再保存。'),
    removed: t('已移除离线副本，书签和阅读进度已保留。'),
    https: t('请使用 HTTPS 打开书库，再保存加密漫画。')
  }[message];
  return <div data-comic-offline="" className="shuku-reader-control-border col-span-full rounded-xl border p-2 text-sm">
    {busy === 'preparing' ? <>
      <div className="flex items-center justify-between gap-2">
        <span role="status">{t('正在保存 {value0} / {value1} 页', { value0: count, value1: total })} · {fileSize(bytes, locale)}</span>
        <button type="button" className={action} onClick={volume.cancel}>{t('取消')}</button>
      </div>
      <progress className="w-full" max={total} value={count} aria-label={t('整卷下载进度')} />
    </> : saved ? <>
      <div className="flex items-center justify-between gap-2">
        <span className="flex items-center gap-1.5"><CheckCircle2 size={18} />{saved.coldStart ? t('可离线阅读') : t('已保存本卷')} · {fileSize(saved.bytes, locale)}</span>
        <button type="button" disabled={Boolean(busy)} className={action} onClick={() => {
          if (confirm) { setConfirm(false); void volume.remove(); }
          else setConfirm(true);
        }}><Trash2 size={16} />{confirm ? t('确认移除') : t('移除副本')}</button>
      </div>
      {confirm ? <button className={action} onClick={() => setConfirm(false)}>{t('保留副本')}</button> : null}
      {!saved.coldStart && <p className="px-1 text-xs opacity-75">{t('当前地址无法离线启动，请保留这个标签页。')}</p>}
    </> : <button type="button" className={action + ' w-full justify-center'} onClick={volume.prepare}>
      <Download size={18} />{t('保存整卷供离线阅读')}
    </button>}
    {note && <p role="status" className="px-1 text-xs">{note}</p>}
  </div>;
}

export function SavedComicList() {
  const { locale, t } = useI18n();
  const [books, setBooks] = useState<ComicVolume[]>([]);
  const [failed, setFailed] = useState(false);
  const [confirm, setConfirm] = useState('');
  useEffect(() => {
    let active = true;
    void savedComics().then(list => { if (active) setBooks(list); }, () => { if (active) setFailed(true); });
    return () => { active = false; };
  }, []);
  if (failed) return <p role="status">{t('无法访问离线漫画，请检查浏览器存储设置。')}</p>;
  if (!books.length) return null;
  return <section className="mt-6 rounded-2xl bg-white/5 p-4 text-left">
    <h2 className="font-medium">{t('离线漫画')}</h2>
    <ul className="mt-2 divide-y divide-white/10">{books.map(item =>
      <li key={item.id} className="flex items-center justify-between gap-3 py-2">
        <a href={comicReaderPath(item.resourceId)} className="flex min-h-11 min-w-0 flex-1 flex-col justify-center">
          <span className="break-words">{item.title}</span>
          <span className="text-xs text-slate-300">{t('{value0} 页', { value0: item.pages })} · {fileSize(item.bytes, locale)}</span>
        </a>
        <button className="min-h-11 shrink-0 px-2 text-sm text-blue-200" onClick={() => {
          if (confirm !== item.id) { setConfirm(item.id); return; }
          void removeSavedComic(item).then(() => {
            setBooks(items => items.filter(book => book.id !== item.id));
            setConfirm('');
          }, () => setFailed(true));
        }}>{confirm === item.id ? t('确认移除') : t('移除副本')}</button>
        {confirm === item.id && <button className="min-h-11 text-sm" onClick={() => setConfirm('')}>{t('取消')}</button>}
      </li>
    )}</ul>
  </section>;
}
