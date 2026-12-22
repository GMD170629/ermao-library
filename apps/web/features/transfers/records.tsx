import { useEffect, useRef, useState, type ReactNode } from 'react';
import Link from 'next/link';
import {
  AlertCircle,
  ArrowDownToLine,
  ArrowUpFromLine,
  BookOpen,
  Check,
  ChevronRight,
  CircleCheck,
  Clock3,
  File,
  FileText,
  Folder,
  FolderOpen,
  Headphones,
  Inbox,
  LoaderCircle,
  Pause,
  Play,
  RotateCcw,
  X,
} from 'lucide-react';
import { useI18n } from '@/i18n/provider';
import { withBasePath } from '@/lib/base-path';
import { leaf, locationName, stage, type Task, type Result, type Detail } from './transport';
import type { Transfers } from './use-transfers';

export function Modal({
  title,
  close,
  drawer,
  children,
}: {
  title: string;
  close: () => void;
  drawer?: boolean;
  children: ReactNode;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  const { t } = useI18n();
  useEffect(() => {
    const dialog = ref.current!;
    dialog.showModal();
    return () => dialog.close();
  }, []);
  return (
    <dialog
      ref={ref}
      className={drawer ? 'drawer' : ''}
      aria-label={title}
      onCancel={(e) => {
        e.preventDefault();
        close();
      }}
      onClick={(e) => {
        if (e.target === ref.current) close();
      }}
    >
      <section>
        <div className="dialogHead">
          <h2>{title}</h2>
          <button className="icon" aria-label={t('关闭')} onClick={close}>
            <X />
          </button>
        </div>
        {children}
      </section>
    </dialog>
  );
}
function useLabels() {
  const { t, formatNumber } = useI18n();
  const size = (n: number) =>
    formatNumber(n >= 1048576 ? n / 1048576 : n / 1024, { maximumFractionDigits: 1 }) +
    (n >= 1048576 ? ' MB' : ' KB');
  const source = (item: Task) =>
    item.origin === 'WIFI' ? t('WiFi 传书') : item.origin === 'WEB' ? t('本机上传') : t('链接下载');
  const status = (item: Task) => {
    if (item.transferStatus === 'CANCELLED') return t('已取消');
    if (item.transferStatus === 'PAUSED') return t('已暂停');
    if (item.errorCode === 'SCAN_REGISTRATION_FAILED') return t('扫描登记失败');
    if (item.transferStatus === 'FAILED') return t('传输失败');
    if (item.importStatus === 'PARTIAL') return t('部分失败');
    if (stage(item) === 'error') return t('入库失败');
    if (stage(item) === 'done') return t('已入库');
    if (stage(item) === 'import')
      return item.importStatus === 'RUNNING' ? t('正在入库') : t('已保存，等待扫描');
    if (item.transferStatus === 'QUEUED') return t('等待传输');
    if (['PUBLISHING', 'TRANSFERRED'].includes(item.transferStatus)) return t('正在保存');
    return item.origin === 'HTTP' ? t('下载中') : t('上传中');
  };
  return { t, size, status, source };
}
function State({ item }: { item: Task }) {
  const { status } = useLabels(),
    kind = stage(item),
    paused = item.transferStatus === 'PAUSED';
  const Icon = paused
    ? Pause
    : kind === 'done'
      ? CircleCheck
      : kind === 'error'
        ? AlertCircle
        : kind === 'import'
          ? LoaderCircle
          : item.origin === 'HTTP'
            ? ArrowDownToLine
            : ArrowUpFromLine;
  return (
    <span className={'state ' + (paused ? 'paused' : kind)}>
      <Icon className={kind === 'import' ? 'spin' : ''} />
      {status(item)}
    </span>
  );
}
function FileIcon({ item }: { item: Task }) {
  const audio = /\.(mp3|m4b|flac|m4a|ogg)$/i.test(item.displayName);
  const [Icon, tint] = audio
    ? [Headphones, 'lilac']
    : item.fileCount > 1
      ? [Folder, 'gold']
      : /\.pdf$/i.test(item.displayName)
        ? [FileText, 'rose']
        : [BookOpen, 'jade'];
  return (
    <div className={'fileIcon ' + tint}>
      <Icon />
    </div>
  );
}
function Controls({ item, hub }: { item: Task; hub: Transfers }) {
  const { t } = useI18n(),
    paused = item.transferStatus === 'PAUSED';
  if (
    !['HTTP', 'SOURCE'].includes(item.origin) ||
    !['QUEUED', 'TRANSFERRING', 'PAUSED'].includes(item.transferStatus)
  )
    return null;
  return (
    <div className="actions">
      <button
        className="icon"
        aria-label={paused ? t('继续') : t('暂停')}
        onClick={() => hub.act(item.id, paused ? 'resume' : 'pause')}
      >
        {paused ? <Play /> : <Pause />}
      </button>
      <button className="icon" aria-label={t('取消下载')} onClick={() => hub.act(item.id, 'cancel')}>
        <X />
      </button>
    </div>
  );
}
function Row({ item, hub, phone }: { item: Task; hub: Transfers; phone: boolean }) {
  const { t, size, source } = useLabels();
  const active = ['TRANSFERRING', 'PAUSED'].includes(item.transferStatus);
  const pending = hub.drafts.find((d) => d.id === item.id);
  const speed = hub.speeds[item.id];
  const info = [
    !phone && source(item),
    item.fileCount > 1 && t('{value0} 个文件', { value0: item.fileCount }),
    active && size(item.transferredBytes),
    item.totalBytes != null && size(item.totalBytes),
    active && !!speed && size(speed) + '/s',
  ]
    .filter(Boolean)
    .join(' · ');
  return (
    <article className="row">
      <FileIcon item={item} />
      <div className="grow">
        {pending ? (
          <strong data-i18n-skip="">{item.displayName}</strong>
        ) : (
          <button
            className="rowTitle"
            data-i18n-skip=""
            title={item.displayName}
            onClick={() => hub.select(item.id)}
          >
            {item.displayName}
          </button>
        )}
        <small>{info}</small>
        {active && (
          <div className="progress">
            <progress
              value={item.totalBytes ? item.transferredBytes : undefined}
              max={item.totalBytes || 1}
              aria-label={item.displayName}
            />
            {!!item.totalBytes && (
              <span>{Math.min(100, Math.floor((100 * item.transferredBytes) / item.totalBytes))}%</span>
            )}
          </div>
        )}
        {!phone && (
          <small className="path" data-i18n-skip="">
            <Folder />
            {locationName(item)}
          </small>
        )}
        {pending?.reason && <p className="red">{pending.reason}</p>}
      </div>
      <div className="rowEnd">
        <State item={item} />
        <Controls item={item} hub={hub} />
        {pending?.reason && !hub.view?.ended && (
          <button className="softlink" onClick={() => hub.upload(pending.files, pending.target, pending.id)}>
            {t('重新发送')}
          </button>
        )}
      </div>
      {!pending && <ChevronRight className="chev" />}
    </article>
  );
}
function Tree({ files, relocated, depth = 0 }: { files: Result[]; relocated: Set<Result>; depth?: number }) {
  const { t, size } = useLabels();
  const groups = new Map<string, Result[]>(),
    flat: Result[] = [];
  for (const f of files) {
    const parts = (f.originalPath || f.relativePath).split('/');
    if (parts.length <= depth + 1) {
      flat.push(f);
      continue;
    }
    const name = parts[depth];
    if (!groups.has(name)) groups.set(name, []);
    groups.get(name)!.push(f);
  }
  return (
    <>
      {[...groups].map(([name, items]) => (
        <details key={name} open={depth === 0}>
          <summary>
            <Folder />
            <strong data-i18n-skip="">{name}</strong>
            <small>{items.length}</small>
          </summary>
          <div>
            <Tree files={items} relocated={relocated} depth={depth + 1} />
          </div>
        </details>
      ))}
      {flat.map((f, i) => (
        <div className="treeFile" key={i}>
          <File />
          <span className="grow">
            <span data-i18n-skip="">{leaf(f.originalPath || f.relativePath)}</span>
            {relocated.has(f) && (
              <small className="mt-1 block">
                {t('当前文件路径')} <span data-i18n-skip="">{f.relativePath}</span>
              </small>
            )}
            {f.errorCode && (
              <small className="red">
                {f.errorCode === 'UPLOAD_NOT_RECOGNIZED' ? t('未识别为图书') : f.errorCode}
              </small>
            )}
          </span>
          {f.sizeBytes !== null && <small>{size(f.sizeBytes)}</small>}
          {f.errorCode ? (
            <AlertCircle className="red" />
          ) : f.importStatus === 'SUCCEEDED' ? (
            <Check className="green" />
          ) : (
            <Clock3 />
          )}
        </div>
      ))}
    </>
  );
}
function TaskDetail({ item, hub, phone }: { item: Detail; hub: Transfers; phone: boolean }) {
  const { t, source, status } = useLabels();
  const [failedOnly, toggle] = useState(false);
  const failed = item.files.filter(
    (f) => f.errorCode || f.importStatus === 'FAILED' || f.publicationStatus === 'FAILED',
  );
  const ids = [
    ...new Set(item.files.filter((f) => f.importStatus === 'SUCCEEDED').flatMap((f) => f.bookIds)),
  ];
  const relocated = new Set(item.files.filter((file) =>
    !phone && file.publicationStatus === 'PUBLISHED' && file.originalPath &&
    [item.targetDirectory, file.originalPath].filter(Boolean).join('/') !== file.relativePath
  ));
  const saved = item.files.some((f) => f.publicationStatus === 'PUBLISHED');
  const step =
    stage(item) === 'done'
      ? 4
      : item.files.some((f) => f.scanStatus === 'SUCCEEDED')
        ? 3
        : saved
          ? 2
          : ['TRANSFERRED', 'PUBLISHING'].includes(item.transferStatus)
            ? 1
            : 0;
  const canRetry =
    ['HTTP', 'SOURCE'].includes(item.origin) &&
    ['FAILED', 'CANCELLED'].includes(item.transferStatus) &&
    item.errorCode !== 'PUBLICATION_UNCERTAIN';
  const problem = stage(item) === 'error';
  return (
    <>
      <div className="detailHeading">
        <FileIcon item={item} />
        <div className="grow">
          <h3 data-i18n-skip="">{item.displayName}</h3>
          <small>
            {source(item)} · {t('{value0} 个文件', { value0: item.fileCount })}
          </small>
        </div>
        <State item={item} />
      </div>
      <div className="destination">
        <small>{t(relocated.size ? '接收时的保存位置' : '保存位置')}</small>
        <strong data-i18n-skip="">
          <FolderOpen />
          {locationName(item)}
        </strong>
      </div>
      <div className="steps">
        {[t('文件接收'), t('保存到磁盘'), t('扫描书库'), t('图书入库')].map((label, i) => (
          <div key={i} className={i < step ? 'green' : i === step ? (problem ? 'red' : 'orange') : ''}>
            {i < step ? <CircleCheck /> : i === step && problem ? <AlertCircle /> : <Clock3 />}
            {label}
            <small>{i < step ? t('已完成') : i === step ? status(item) : '—'}</small>
          </div>
        ))}
      </div>
      {problem && (
        <div className="notice">
          {item.errorCode || failed[0]?.errorCode || status(item)}
          {saved && <p>{t('已保存的文件可以重新扫描，无需重复上传。')}</p>}
          {item.transferStatus === 'FAILED' && !canRetry && !hub.retryFailed && (
            <p>{t('请重新选择未保存的文件。')}</p>
          )}
        </div>
      )}
      {!!ids.length && (
        <section className="books">
          <h3>
            {t('识别结果')} · {t('{value0} 本图书', { value0: ids.length })}
          </h3>
          {!phone &&
            ids.map((id) => (
              <Link key={id} href={'/books/' + encodeURIComponent(id)}>
                <span
                  className="bookCover"
                  style={{
                    backgroundImage:
                      'url(' + withBasePath('/api/books/' + encodeURIComponent(id) + '/cover') + ')',
                  }}
                />
                <span className="grow" data-i18n-skip="">
                  {item.bookTitles?.[id] || item.displayName}
                </span>
                {t('查看图书')}
                <ChevronRight />
              </Link>
            ))}
        </section>
      )}
      <div className="between">
        <h3>
          {t('文件列表')} · {item.files.length}
        </h3>
        {failed.length > 0 && (
          <button className="softlink" onClick={() => toggle(!failedOnly)}>
            {failedOnly ? t('显示全部') : t('只看失败')}
          </button>
        )}
      </div>
      <div className="tree">
        <Tree files={failedOnly && failed.length ? failed : item.files} relocated={relocated} />
      </div>
      {hub.retryFailed && (
        <footer>
          <button className="primary" onClick={hub.retryFailed}>
            {t('仅重试失败项')}
          </button>
        </footer>
      )}
      {!phone && (
        <footer>
          <Controls item={item} hub={hub} />
          {canRetry && (
            <button className="primary" onClick={() => hub.act(item.id, 'retry')}>
              <RotateCcw />
              {t('重试下载')}
            </button>
          )}
          {saved && stage(item) !== 'import' && (
            <button className="secondary" onClick={() => hub.act(item.id, 'rescan')}>
              {t('重新扫描')}
            </button>
          )}
        </footer>
      )}
      {hub.error && <p role="alert">{hub.error}</p>}
    </>
  );
}
export function Records({ hub, phone = false }: { hub: Transfers; phone?: boolean }) {
  const { t } = useI18n();
  const [filter, set] = useState('all');
  const shown = hub.all.filter((i) => filter === 'all' || stage(i) === filter);
  const filters = [
    ['all', t('全部')],
    ['active', t('传输中')],
    ['import', t('入库中')],
    ['done', t('已完成')],
    ['error', t('异常')],
  ];
  return (
    <section className="history">
      {phone ? (
        <h3 className="phoneList">
          {t('本次传输')} <span>{hub.all.length}</span>
        </h3>
      ) : (
        <>
          <h2>{t('传输记录')}</h2>
          <div className="filters">
            {filters.map(([id, label]) => (
              <button key={id} aria-pressed={filter === id} onClick={() => set(id)}>
                {label}
                <span>{hub.all.filter((i) => id === 'all' || stage(i) === id).length}</span>
              </button>
            ))}
          </div>
        </>
      )}
      <div className="rows" key={filter}>
        {shown.map((item) => (
          <Row key={item.id} item={item} phone={phone} hub={hub} />
        ))}
        {!shown.length && (
          <div className="empty">
            <Inbox />
            {t('暂无传输记录')}
          </div>
        )}
        {hub.more && (
          <button className="secondary" onClick={hub.loadMore}>
            {t('加载更多')}
          </button>
        )}
      </div>
      {hub.selection && (
        <Modal drawer title={t('传输详情')} close={() => hub.select('')}>
          {hub.detail ? (
            <TaskDetail item={hub.detail} hub={hub} phone={phone} />
          ) : (
            <p>{hub.offline ? t('网络连接失败，请检查后重试') : t('加载中')}</p>
          )}
        </Modal>
      )}
    </section>
  );
}
