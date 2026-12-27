'use client';

import { BookOpen, Check, ChevronDown, ChevronLeft, ChevronRight, Download, FileText, LoaderCircle, RotateCcw, X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { useI18n } from '@/i18n/provider';
import type { ReaderVolumes, VolumeOutline } from '../v3/use-reader-volumes';

const action = 'flex min-h-11 min-w-11 shrink-0 items-center justify-center gap-1 rounded-xl px-2 text-sm hover:bg-current/5 disabled:opacity-40';

function VolumeDownload({ volumes, id, title }: { volumes: ReaderVolumes; id: string; title: string }) {
  const { t, formatNumber } = useI18n();
  const status = volumes.status[id];
  if (status?.status === 'ready') return <span className="inline-flex shrink-0 items-center gap-1 px-2 text-xs opacity-75">
    <Check size={14} />{t('已离线')}
  </span>;
  if (status?.status === 'loading') return <button type="button" className={action} onClick={() => volumes.cancel(id)}
    aria-label={t('取消下载《{title}》', { title })}>
    {status.percent !== undefined ? formatNumber(status.percent, { maximumFractionDigits: 0 }) + '%' : <LoaderCircle size={16} className="animate-spin" />}
    <X size={14} />
  </button>;
  return <button type="button" className={action} onClick={() => volumes.prepare(id)}
    title={t('下载《{title}》供离线阅读', { title })} aria-label={t('下载《{title}》供离线阅读', { title })}>
    <Download size={16} />{status?.status === 'failed' ? t('重试') : t('下载')}
  </button>;
}

function VolumeChapters({ volumes, id }: { volumes: ReaderVolumes; id: string }) {
  const { formatNumber, t } = useI18n();
  const [page, setPage] = useState(1);
  const [retry, setRetry] = useState(0);
  const [result, setResult] = useState<VolumeOutline | 'error' | null>(null);
  const preview = volumes.preview;
  useEffect(() => {
    const controller = new AbortController();
    setResult(null);
    void preview(id, page, controller.signal).then((value) => {
      if (!controller.signal.aborted) setResult(value);
    }).catch(() => { if (!controller.signal.aborted) setResult('error'); });
    return () => controller.abort();
  }, [id, page, retry, preview]);
  if (!result) return <div role="status" className="p-3 text-sm opacity-70">{t('正在读取目录…')}</div>;
  if (result === 'error') return <button type="button" onClick={() => setRetry(retry + 1)} className="reader-list-action"><RotateCcw aria-hidden/>{t('未能读取目录，点击重试')}</button>;
  return <div className="reader-setting-group mx-2 mb-2 text-sm">
    {!result.items.length && <p className="p-3 opacity-70">{t('暂无可跳转章节')}</p>}
    {result.items.map((item) => <button type="button" key={item.id} disabled={!item.key} onClick={() => volumes.open(id, item.key)}
      style={{ paddingInlineStart: 'min(' + (14 + item.depth * 14) + 'px, 36%)' }}
      className="reader-setting-row hover:bg-current/5 disabled:opacity-70">
      <FileText className="reader-list-icon" aria-hidden/>{item.title}
    </button>)}
    {result.pages > 1 && <div className="flex items-center justify-between">
      <button type="button" className="reader-list-action" disabled={page === 1} onClick={() => setPage(page - 1)}><ChevronLeft aria-hidden/>{t('上一页')}</button>
      <span>{formatNumber(page)} / {formatNumber(result.pages)}</span>
      <button type="button" className="reader-list-action" disabled={page >= result.pages} onClick={() => setPage(page + 1)}>{t('下一页')}<ChevronRight aria-hidden/></button>
    </div>}
  </div>;
}

export function ReaderVolumeList({ volumes, showCurrent }: { volumes: ReaderVolumes; showCurrent: () => void }) {
  const { t, formatNumber } = useI18n();
  const [expanded, setExpanded] = useState('');
  const current = useRef<HTMLDivElement>(null);
  const previous = volumes.entries[volumes.current - 1];
  const next = volumes.entries[volumes.current + 1];
  const percent = (value: number) => formatNumber(value, { maximumFractionDigits: 1 }) + '%';
  useEffect(() => {
    current.current?.scrollIntoView({ block: 'center' });
  }, []);
  return <div className="flex min-h-0 flex-1 flex-col pt-1">
    <div className="flex items-center justify-between">
      <span className="reader-list-meta mr-auto" title={t('按各卷阅读进度的平均值计算')}>{t('整部作品 {percent}', { percent: percent(volumes.total) })}</span>
      {previous && <button type="button" className="reader-list-action" onClick={() => volumes.open(previous.id)}><ChevronLeft size={15} />{t('上一卷')}</button>}
      {next && <button type="button" className="reader-list-action" onClick={() => volumes.open(next.id)}>{t('下一卷')}<ChevronRight size={15} /></button>}
    </div>
    <div className="min-h-0 flex-1 overflow-auto overscroll-contain" data-pwa-scroll="true">
      <div className="reader-setting-group">
        {volumes.entries.map((volume, index) => {
          const active = index === volumes.current;
          const open = expanded === volume.id;
          return <div ref={active ? current : undefined} key={volume.id} className="reader-setting-row reader-list-row flex-col">
            <div className={'flex w-full items-center rounded-[inherit] ' + (active ? 'shuku-reader-accent-selected' : '')}>
              <button type="button" className="flex min-h-[var(--visual-component-reader-controls-setting-row-height)] min-w-0 flex-1 items-center gap-2.5 rounded-[inherit] py-1 pl-3.5 text-left hover:bg-current/5"
                aria-current={active ? 'location' : undefined} onClick={() => active ? showCurrent() : volumes.open(volume.id)}>
                <BookOpen className="reader-list-icon" aria-hidden/>
                <span className="min-w-0">
                  <span className="block truncate">{volume.title}</span>
                  <span className="reader-list-meta block">
                    {active && t('当前卷') + ' · '}{percent(!active && volume.resourceCompleted ? 100 : volume.progress)}
                    {volumes.status[volume.id]?.status === 'failed' && ' · ' + t('下载失败')}
                  </span>
                </span>
              </button>
              <VolumeDownload volumes={volumes} id={volume.id} title={volume.title} />
              <button type="button" aria-expanded={open} aria-label={t('《{title}》的章节', { title: volume.title })} className={action}
                onClick={() => active ? showCurrent() : setExpanded(open ? '' : volume.id)}>
                {open ? <ChevronDown size={15}/> : <ChevronRight size={15}/>}
              </button>
            </div>
            {open && <div className="w-full"><VolumeChapters volumes={volumes} id={volume.id} /></div>}
          </div>;
        })}
      </div>
    </div>
  </div>;
}

export function NextVolume({ volumes }: { volumes: ReaderVolumes }) {
  const next = volumes.entries[volumes.current + 1];
  const { t } = useI18n();
  if (!next || !volumes.nextPrompt) return null;
  return <aside data-reader-control="true" className="shuku-reader-control-border absolute inset-x-3 bottom-[calc(10.5rem+var(--shuku-safe-area-bottom))] z-30 mx-auto max-w-md rounded-2xl border bg-[var(--shuku-reading-paper)] p-3 shadow-md">
    <div className="mb-2 flex items-center gap-2">
      <span className="flex-1 truncate text-sm font-medium">{next.title}</span>
      <VolumeDownload volumes={volumes} id={next.id} title={next.title} />
    </div>
    <div className="reader-action-row">
      <button type="button" onClick={volumes.dismiss}><X/>{t('留在当前卷')}</button>
      <button type="button" onClick={() => volumes.open(next.id)}><BookOpen/>{t('继续读下一卷')}</button>
    </div>
  </aside>;
}
