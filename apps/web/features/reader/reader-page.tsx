'use client';

import { BookOpen } from 'lucide-react';
import { useEffect, useState } from 'react';
import { APP_BASE_PATH, withBasePath } from '../../lib/base-path';
import { useI18n } from '../../i18n/provider';
import { offlineReaderOpenings } from './v3/original-publication/offline-reading';
import { ReaderV5Page } from './v3/reader-v3-page';

export { ReaderV5Page as ReaderPage };

export function OfflineReaderShelf() {
  const { t } = useI18n();
  const [selected, setSelected] = useState('');
  const [entries, setEntries] = useState<{ id: string; title: string }[]>([]);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    const controller = new AbortController();
    const prefix = APP_BASE_PATH + '/reader/';
    const offlineReader = new URL(location.href).searchParams.get('reader');
    if (offlineReader || location.pathname.startsWith(prefix)) {
      setSelected(offlineReader || decodeURIComponent(location.pathname.slice(prefix.length)));
    } else {
      void offlineReaderOpenings(controller.signal).then((books) => {
        if (!controller.signal.aborted) setEntries(books.map(({ resource, book }) => ({
          id: resource.id, title: book.title === resource.title ? book.title : `${book.title} · ${resource.title}`
        })));
      }).catch(() => { if (!controller.signal.aborted) setFailed(true); });
    }
    const clear = () => { controller.abort(); setEntries([]); setSelected(''); };
    window.addEventListener('shuku:private-data-clearing', clear);
    return () => { controller.abort(); window.removeEventListener('shuku:private-data-clearing', clear); };
  }, []);
  if (selected) return <ReaderV5Page resourceId={selected} />;
  if (failed) return <p role="alert">{t('浏览器本地缓存读写失败，请重试。')}</p>;
  if (!entries.length) return null;
  return <div className="my-5 text-left">
    <h2 className="mb-2 text-sm text-slate-300">{t('可离线阅读')}</h2>
    <div className="divide-y divide-white/15 border-y border-white/15">
      {entries.map((entry) => <a key={entry.id} href={withBasePath('/reader/' + encodeURIComponent(entry.id))}
        className="flex min-h-12 items-center gap-3 py-3 font-medium">
        <BookOpen size={18} className="shrink-0"/><span data-i18n-skip>{entry.title}</span>
      </a>)}
    </div>
  </div>;
}
