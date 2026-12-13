import { createRoot } from 'react-dom/client';
import { useState, useEffect, useRef, useContext, createContext } from 'react';
import {
  AlertCircle,
  ArrowDownToLine,
  ArrowLeft,
  ArrowUpFromLine,
  ArrowUpRight,
  BookOpen,
  Bookmark,
  Check,
  ChevronRight,
  CircleCheck,
  Clock3,
  CloudUpload,
  Copy,
  File,
  FileArchive,
  FileAudio,
  FileText,
  Folder,
  FolderOpen,
  FolderPlus,
  Grid2X2,
  Headphones,
  House,
  Image as Picture,
  Inbox,
  Layers,
  Link2,
  LoaderCircle,
  Monitor,
  PanelsTopLeft,
  Pause,
  Play,
  Plus,
  RotateCcw,
  ScanLine,
  Search,
  SlidersHorizontal,
  Smartphone,
  TabletSmartphone,
  Wifi,
  WifiOff,
  X,
} from 'lucide-react';
import {
  advance,
  destination,
  interrupt,
  batch,
  ext,
  file,
  formats,
  folderSupport,
  fromDrop,
  fromInput,
  group,
  lastPath,
  leaf,
  library,
  mb,
  newId,
  nodeAt,
  parent,
  parseLinks,
  phases,
  recover,
  results,
  samples,
  seed,
  total,
} from './model.js';

const Context = createContext(null);
const useDemo = () => useContext(Context);
let english = false;
const tr = (cn, en) => (english ? en : cn);
const size = (n) =>
  new Intl.NumberFormat(english ? 'en-US' : 'zh-CN', { maximumFractionDigits: 1 }).format(
    n >= mb ? n / mb : n / 1024,
  ) + (n >= mb ? ' MB' : ' KB');
const count = (n) => tr(n + ' 个文件', n + ' file' + (n === 1 ? '' : 's'));
const bookCount = (n) => tr(n + ' 本图书', n + ' book' + (n === 1 ? '' : 's'));
const devices = () => [
  ['desktop', Monitor, tr('电脑端', 'Desktop')],
  ['mobile', Smartphone, tr('手机端', 'Phone')],
  ['both', TabletSmartphone, tr('双端联动', 'Both')],
];
const methods = () => [
  ['WEB', CloudUpload, tr('本机上传', 'Local')],
  ['WIFI', Wifi, tr('WiFi 传书', 'WiFi')],
  ['HTTP', Link2, tr('链接下载', 'HTTP')],
];
const source = (t) => methods().find((m) => m[0] === t.origin)[2];
const demoName = (i) =>
  [
    tr('单本电子书', 'Single ebook'),
    tr('电子书合集', 'Ebook collection'),
    tr('漫画第 01 卷', 'Comic volume'),
    tr('有声书全集', 'Audiobook'),
    tr('多级目录', 'Nested folders'),
  ][i];
const faultLabels = () => ({
  network: tr('网络中断', 'Connection lost'),
  save: tr('文件保存失败', 'Save failed'),
  scan: tr('扫描登记失败', 'Scan request failed'),
  parse: tr('入库失败', 'Import failed'),
  unknown: tr('未识别为图书', 'Unrecognized file'),
  partial: tr('部分失败', 'Partial failure'),
  large: tr('文件超过 2 GiB', 'File exceeds 2 GiB'),
});
function phaseText(t) {
  if (t.errorCode) return faultLabels()[t.errorCode];
  if (t.paused) return tr('已暂停', 'Paused');
  return {
    TRANSFERRING: t.origin === 'HTTP' ? tr('下载中', 'Downloading') : tr('上传中', 'Uploading'),
    PUBLISHING: tr('正在保存', 'Saving'),
    SCANNING: tr('正在扫描', 'Scanning'),
    IMPORTING: tr('正在入库', 'Importing'),
    SUCCEEDED: tr('已入库', 'Imported'),
    CANCELLED: tr('已取消', 'Cancelled'),
  }[t.phase];
}
function IconButton({ icon: Icon, label, ...props }) {
  return (
    <button className="icon" aria-label={label} title={label} {...props}>
      <Icon />
    </button>
  );
}
function Brand() {
  return (
    <div className="brand">
      <img src="/brand.png" alt="" />
      {tr('二毛图书', 'Ermao Books')}
    </div>
  );
}
function Toolbar() {
  const { mode, setMode, open, reset, setLang, session, connect } = useDemo();
  return (
    <header id="bar">
      <span className="preview">
        <PanelsTopLeft />
        {tr('交互原型', 'Prototype')}
        <span>{tr('模拟数据', 'Demo data')}</span>
      </span>
      <div className="segments">
        {devices().map(([id, Icon, label]) => (
          <button key={id} aria-pressed={mode === id} onClick={() => setMode(id)}>
            <Icon />
            {label}
          </button>
        ))}
      </div>
      <div className="tools">
        {mode === 'desktop' && session.state === 'waiting' && (
          <button
            onClick={() => {
              setMode('both');
              connect();
            }}
          >
            <ScanLine />
            {tr('模拟扫码', 'Simulate scan')}
          </button>
        )}
        <button
          aria-label={tr('演示工具', 'Scenarios')}
          onClick={() => open('demo')}
          title={tr('示例文件与异常模拟', 'Sample files & scenarios')}
        >
          <SlidersHorizontal />
          <span>{tr('演示工具', 'Scenarios')}</span>
        </button>
        <button onClick={() => setLang(!english)} aria-label={tr('English', '简体中文')}>
          {tr('EN', '中')}
        </button>
        <IconButton icon={RotateCcw} label={tr('重置原型', 'Reset')} onClick={reset} />
      </div>
    </header>
  );
}
function Nav() {
  const { page, go, enter, open } = useDemo();
  function item(id, Icon, label) {
    return (
      <button
        title={label}
        aria-label={label}
        key={id}
        className={page === id ? 'selected' : ''}
        onClick={() => (id === 'center' ? enter() : go(id))}
      >
        <Icon />
        <span>{label}</span>
      </button>
    );
  }
  return (
    <nav className="nav">
      <Brand />
      <button
        className="navSearch"
        aria-label={tr('搜索图书', 'Search books')}
        onClick={() => open('search')}
      >
        <Search />
        <span>{tr('搜索图书', 'Search books')}</span>
        <kbd>Ctrl K</kbd>
      </button>
      {item('home', House, tr('首页', 'Home'))}
      {item('center', CloudUpload, tr('上传中心', 'Uploads'))}
      <small>{tr('图书库', 'Library')}</small>
      {item('library', Grid2X2, tr('全部', 'All books'))}
      {Object.keys(library).map((k, i) => item(k, [BookOpen, Picture, Headphones][i], k))}
      <small>{tr('我的书架', 'Shelves')}</small>
      {[tr('正在阅读', 'Reading'), tr('待读清单', 'To read'), tr('我的收藏', 'Favorites')].map((k) =>
        item(k, Bookmark, k),
      )}
      <div className="account">
        <img src="/brand.png" alt="" />
        <span>
          {tr('管理员', 'Admin')}
          <small>{tr('演示账户', 'Demo account')}</small>
        </span>
      </div>
    </nav>
  );
}
function Desktop() {
  const returnName = useReturnName();
  const { page, back, method, setMethod, target, open, session, selectWifi, queue, toast } = useDemo();
  const [drag, setDrag] = useState(false);
  function dragOver(e) {
    if (page !== 'center' || !e.dataTransfer.types.includes('Files')) return;
    e.preventDefault();
    setDrag(true);
  }
  async function drop(e) {
    if (page !== 'center') return;
    e.preventDefault();
    setDrag(false);
    if (e.target.closest('.pick')) return;
    try {
      const list = await fromDrop(e.dataTransfer);
      if (list.length) queue(list, 'WEB');
      else toast(tr('没有找到文件', 'No files found'));
    } catch {
      toast(tr('读取失败，请重新选择文件', 'Could not read files. Select again.'));
    }
  }
  return (
    <div
      className="desktop"
      onDragOver={dragOver}
      onDragLeave={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget)) setDrag(false);
      }}
      onDrop={drop}
    >
      {drag && (
        <div className="dropHint">
          <CloudUpload />
          {tr('松开即可上传到 ', 'Release to upload to ')}
          {target}
        </div>
      )}
      <Nav />
      {page !== 'center' ? (
        <LibraryPage />
      ) : (
        <main>
          <button className="back" onClick={back}>
            <ArrowLeft />
            {tr('返回', 'Back to ')}
            {returnName}
          </button>
          <div className="heading">
            <h1>{tr('图书上传中心', 'Book uploads')}</h1>
            {session.id && method !== 'WIFI' && (
              <button className="online" onClick={selectWifi}>
                <Wifi />
                {tr('WiFi 接收中', 'WiFi active')}
              </button>
            )}
          </div>
          <div className="workspace">
            <aside>
              <h3>{tr('保存位置', 'Save to')}</h3>
              <button className="target" onClick={() => open('dir')}>
                <span className="folder">
                  <FolderOpen />
                </span>
                <span className="grow">
                  <strong>{target.split('/')[0]}</strong>
                  <small>{target.split('/').slice(1).join(' / ') || tr('根目录', 'Root')}</small>
                </span>
                <ChevronRight />
              </button>
              <h3>{tr('获取方式', 'Transfer method')}</h3>
              <div className="methods">
                {methods().map(([id, Icon, label]) => (
                  <button
                    key={id}
                    aria-pressed={id === method}
                    onClick={() => (id === 'WIFI' ? selectWifi() : setMethod(id))}
                  >
                    <Icon />
                    {label}
                  </button>
                ))}
              </div>
              <div hidden={method !== 'WEB'}>
                <Picker />
              </div>
              <div hidden={method !== 'HTTP'}>
                <HttpForm />
              </div>
              {method === 'WIFI' && <WifiPanel />}
            </aside>
            <History />
          </div>
        </main>
      )}
    </div>
  );
}
function useReturnName() {
  const { from } = useDemo();
  return from === 'home' ? tr('首页', 'home') : from === 'library' ? tr('图书库', 'library') : from;
}
function Picker({ phone = false }) {
  const { queue, open, toast, noFolder, session, network } = useDemo();
  const files = useRef(),
    folder = useRef(),
    counter = useRef(0);
  const [over, setOver] = useState(false);
  const origin = phone ? 'WIFI' : 'WEB';
  const allowed = folderSupport && (!phone || !noFolder);
  const disabled = phone && (session.state !== 'connected' || !network);
  function add(list) {
    if (!list.length) return toast(tr('没有找到文件', 'No files found'));
    queue(list, origin);
  }
  function change(e) {
    add(fromInput(e.target.files));
    e.target.value = '';
  }
  return (
    <div
      className={'pick ' + (over ? 'over' : '')}
      onDragEnter={(e) => {
        e.preventDefault();
        counter.current++;
        setOver(true);
      }}
      onDragOver={(e) => e.preventDefault()}
      onDragLeave={() => {
        if (--counter.current <= 0) setOver(false);
      }}
      onDrop={async (e) => {
        e.preventDefault();
        counter.current = 0;
        setOver(false);
        if (disabled) return;
        try {
          add(await fromDrop(e.dataTransfer));
        } catch {
          toast(tr('读取失败，请重新选择文件', 'Could not read files. Select again.'));
        }
      }}
    >
      <input hidden ref={files} type="file" multiple onChange={change} />
      <input hidden ref={folder} type="file" multiple webkitdirectory="" onChange={change} />
      <img className="illustration" src="/folder.svg" alt="" />
      <strong>
        {over
          ? tr('松开即可上传', 'Drop to upload')
          : phone
            ? tr('选择要发送的图书', 'Choose books to send')
            : tr('拖拽文件或文件夹到这里', 'Drop files or folders here')}
      </strong>
      <small>
        {phone
          ? tr('选择后立即发送，可继续添加', 'Send instantly, then add more')
          : tr('支持多选，保留文件夹结构', 'Select multiple files and keep folders')}
      </small>
      <div className="buttons">
        <button className="primary" disabled={disabled} onClick={() => files.current.click()}>
          <Plus />
          {tr('选择文件', 'Files')}
        </button>
        {allowed && (
          <button className="secondary" disabled={disabled} onClick={() => folder.current.click()}>
            <FolderPlus />
            {tr('选择文件夹', 'Folder')}
          </button>
        )}
      </div>
      {!allowed && (
        <small>
          {tr(
            '当前浏览器不支持选择文件夹，请多选文件。',
            'Folder selection unavailable. Select multiple files instead.',
          )}
        </small>
      )}
      <button className="softlink" onClick={() => open('formats')}>
        {tr('查看支持的文件格式', 'Supported file types')}
        <ChevronRight />
      </button>
    </div>
  );
}
function HttpForm() {
  const { queue, toast } = useDemo();
  const [text, set] = useState(''),
    [name, rename] = useState('');
  const rows = parseLinks(text),
    valid = rows.filter((r) => !r.invalid);
  return (
    <form
      className="http"
      onSubmit={(e) => {
        e.preventDefault();
        if (!valid.length || valid.length !== rows.length) return;
        valid.forEach((r, i) =>
          queue(
            [file(leaf((valid.length === 1 && name.trim()) || r.name) || 'download.epub', mb * (18 + i * 3))],
            'HTTP',
          ),
        );
        set('');
        rename('');
        toast(tr('已添加下载任务', 'Downloads added'));
      }}
    >
      <label>
        {tr('下载链接', 'Download URLs')}
        <textarea
          rows="5"
          value={text}
          placeholder={'https://example.com/a.epub\nhttps://example.com/b.pdf'}
          onChange={(e) => {
            set(e.target.value);
            rename('');
          }}
        />
      </label>
      <small>
        {tr('每行一个链接 · 已识别 ' + valid.length + ' 个', 'One URL per line · ' + valid.length + ' valid')}
      </small>
      {rows
        .filter((r) => r.invalid)
        .map((r) => (
          <p key={r.invalid} className="red">
            {tr(
              '第 ' + r.invalid + ' 行需要 HTTP 或 HTTPS 链接',
              'Line ' + r.invalid + ' needs an HTTP or HTTPS URL',
            )}
          </p>
        ))}
      {rows.length === 1 && valid.length === 1 && (
        <label>
          {tr('文件名（选填）', 'Filename (optional)')}
          <input value={name} placeholder={valid[0].name} onChange={(e) => rename(e.target.value)} />
        </label>
      )}
      <button className="primary" disabled={!valid.length || valid.length !== rows.length}>
        <ArrowDownToLine />
        {tr('开始下载', 'Start download')}
      </button>
    </form>
  );
}
// Deliberately decorative. No external scan target or bearer credential.
function DemoCode({ id }) {
  let n = [...id].reduce((a, c) => (a * 31 + c.charCodeAt(0)) >>> 0, 0);
  const cells = [];
  for (let y = 0; y < 29; y++)
    for (let x = 0; x < 29; x++) {
      if ((x < 8 && y < 8) || (x > 20 && y < 8) || (x < 8 && y > 20)) continue;
      n = (Math.imul(n, 1664525) + 1013904223) >>> 0;
      if (n % 13 < 6) cells.push('M' + x + ' ' + y + 'h1v1h-1z');
    }
  return (
    <svg viewBox="-2 -2 33 33" className="qr" aria-label={tr('演示二维码', 'Demo QR code')}>
      <path d={cells.join('')} />
      {[
        [0, 0],
        [22, 0],
        [0, 22],
      ].map(([x, y]) => (
        <g key={x + '-' + y} transform={'translate(' + x + ' ' + y + ')'}>
          <rect width="7" height="7" rx=".7" />
          <rect x="1" y="1" width="5" height="5" fill="white" />
          <rect x="2" y="2" width="3" height="3" />
        </g>
      ))}
    </svg>
  );
}
function WifiPanel() {
  const { session, open, toast, network, selectWifi, setMode, connect, mode } = useDemo();
  if (!session.id)
    return (
      <div className="wifi">
        <WifiOff />
        <h3>{tr('传书已结束', 'Session ended')}</h3>
        <button className="primary" onClick={selectWifi}>
          {tr('重新开启传书', 'Start a new session')}
        </button>
      </div>
    );
  const url = location.origin + '/#send/' + session.id;
  const connected = session.state === 'connected';
  return (
    <div className="wifi">
      <DemoCode id={session.id} />
      <strong className={network ? 'green' : 'red'}>
        <i />
        {!network
          ? tr('网络中断', 'Offline')
          : connected
            ? tr('我的 iPhone 已连接', 'My iPhone connected')
            : tr('等待设备连接', 'Waiting for device')}
      </strong>
      <small>
        {!network
          ? tr('可在演示工具中恢复网络', 'Restore the network in Scenarios')
          : connected
            ? tr('接收中，可在手机上继续添加文件', 'Ready to receive more files')
            : mode === 'both'
              ? tr('演示二维码 · 在右侧手机上模拟扫码', 'Demo QR · Simulate scan on the right')
              : tr('演示二维码 · 点击模拟扫码体验发送', 'Demo QR · Simulate a scan to send')}
      </small>
      {!connected && mode === 'desktop' && (
        <button
          className="primary"
          onClick={() => {
            setMode('both');
            connect();
          }}
          disabled={!network || session.state === 'connecting'}
        >
          <ScanLine />
          {tr('模拟扫码', 'Simulate scan')}
        </button>
      )}
      <div className="copy">
        <input
          readOnly
          value={url}
          aria-label={tr('专属链接', 'Session link')}
          onFocus={(e) => e.target.select()}
        />
        <IconButton
          icon={Copy}
          label={tr('复制传书链接', 'Copy link')}
          onClick={async () => {
            try {
              await navigator.clipboard.writeText(url);
              toast(tr('已复制演示链接', 'Demo link copied'));
            } catch {
              toast(tr('请选中链接手动复制', 'Select and copy the link manually'));
            }
          }}
        />
      </div>
      <button className="danger" onClick={() => open('end')}>
        {tr('结束传书', 'End session')}
      </button>
    </div>
  );
}

function FileIcon({ task: t }) {
  const folder = t.files.length > 1 || parent(t.files[0].relativePath);
  const type = ext(t.displayName);
  const [Icon, tint] = folder
    ? t.displayName.includes('有声')
      ? [Headphones, 'lilac']
      : [Folder, 'gold']
    : type === 'pdf'
      ? [FileText, 'rose']
      : type === 'epub'
        ? [BookOpen, 'jade']
        : type === 'mp3'
          ? [FileAudio, 'lilac']
          : [FileArchive, 'blue'];
  return (
    <div className={'fileIcon ' + tint}>
      <Icon />
    </div>
  );
}
function taskName(t) {
  return (
    t.displayName +
    (t.multi ? tr(' 等 ' + t.files.length + ' 个文件', ' + ' + (t.files.length - 1) + ' more') : '')
  );
}
function Status({ t }) {
  const key = group(t);
  const Icon = t.paused
    ? Pause
    : key === 'done'
      ? CircleCheck
      : key === 'error'
        ? AlertCircle
        : key === 'import'
          ? LoaderCircle
          : t.origin === 'HTTP'
            ? ArrowDownToLine
            : ArrowUpFromLine;
  return (
    <span className={'state ' + (t.paused ? 'paused' : key)}>
      <Icon className={key === 'import' ? 'spin' : ''} />
      {phaseText(t)}
    </span>
  );
}
function Progress({ t }) {
  return (
    <div className="progress">
      <progress value={t.progress} max="1" aria-label={phaseText(t)} />
      <span>{Math.floor(t.progress * 100)}%</span>
    </div>
  );
}
function retryLabel(t) {
  if (t.phase === 'CANCELLED') return tr('重新下载', 'Download again');
  if (t.errorCode === 'large') return tr('重新选择', 'Reselect');
  if (t.errorCode === 'partial') return tr('仅重试失败项', 'Retry failed files');
  if (t.errorCode === 'save') return tr('重试保存', 'Retry save');
  if (t.errorCode === 'network')
    return t.origin === 'HTTP' ? tr('重新下载', 'Restart') : tr('重新发送', 'Resend');
  return tr('重新扫描', 'Rescan');
}
function Actions({ t, full, phone }) {
  const { change, open, network, session, reselect } = useDemo();
  const canControl = t.origin === 'HTTP' && t.phase === 'TRANSFERRING';
  const failed = group(t) === 'error';
  const again = () => change(t.id, recover);
  const toggle = () =>
    change(t.id, (current) => ({
      ...current,
      paused: !current.paused,
      transferStatus: current.paused ? 'TRANSFERRING' : 'PAUSED',
    }));
  const cancel = () =>
    change(t.id, (current) => ({
      ...current,
      phase: 'CANCELLED',
      transferStatus: 'CANCELLED',
      paused: false,
    }));
  if (canControl)
    return (
      <div className="actions">
        <IconButton
          icon={t.paused ? Play : Pause}
          label={t.paused ? tr('继续', 'Resume') : tr('暂停', 'Pause')}
          disabled={!network && t.paused}
          onClick={toggle}
        />
        <IconButton icon={X} label={tr('取消下载', 'Cancel download')} onClick={cancel} />
      </div>
    );
  if (!full) return null;
  if (failed) {
    const pick = t.files.some((f) => f.errorCode === 'large') || t.lost;
    const needPhone = t.errorCode === 'network' && t.origin === 'WIFI';
    return (
      <div className="buttons">
        {t.errorCode === 'network' && t.origin === 'HTTP' && (
          <button
            className="secondary"
            disabled={!network}
            onClick={() =>
              change(t.id, (c) => ({
                ...recover(c),
                elapsed: c.elapsed,
                progress: c.progress,
                transferredBytes: c.transferredBytes,
              }))
            }
          >
            {tr('继续下载', 'Resume')}
          </button>
        )}
        {needPhone && (t.sessionId !== session.id || !network) ? (
          <small>{tr('请在手机重新连接后发送', 'Reconnect the phone to resend')}</small>
        ) : pick ? (
          <label className="primary">
            {tr('重新选择文件', 'Choose files again')}
            <input
              type="file"
              multiple
              onChange={(e) => {
                const list = fromInput(e.target.files);
                if (list.length) reselect(t, list);
              }}
            />
          </label>
        ) : (
          <button
            className="primary"
            disabled={!network && t.origin === 'HTTP' && ['network', null, undefined].includes(t.errorCode)}
            onClick={again}
          >
            <RotateCcw />
            {retryLabel(t)}
          </button>
        )}
      </div>
    );
  }
  if (!phone && t.phase === 'SUCCEEDED' && results(t).length === 1)
    return (
      <button className="primary" onClick={() => open('book', { id: t.id, index: 0 })}>
        {tr('查看图书', 'View book')}
        <ArrowUpRight />
      </button>
    );
}
function Row({ t, phone = false }) {
  const { open } = useDemo();
  const active = t.phase === 'TRANSFERRING';
  const speed = size((t.totalBytes * 1000) / t.duration) + '/s';
  const wifi = t.origin === 'WIFI';
  const details = [
    phone ? '' : source(t) + (wifi ? ' · iPhone' : ''),
    t.files.length > 1 ? count(t.files.length) : '',
    active ? size(t.transferredBytes) + ' / ' + size(t.totalBytes) : size(t.totalBytes),
    active && !t.paused ? speed : '',
  ]
    .filter(Boolean)
    .join(' · ');
  return (
    <article className="row">
      <FileIcon task={t} />
      <div className="grow">
        <button
          className="rowTitle"
          title={taskName(t) + ' — ' + t.target}
          onClick={() => open('detail', { id: t.id, phone })}
        >
          {taskName(t)}
        </button>
        <small>{details}</small>
        {active && <Progress t={t} />}
        {!phone && (
          <small className="path" title={t.target}>
            <Folder />
            {t.target.replaceAll('/', ' / ')}
          </small>
        )}
      </div>
      <div className="rowEnd">
        <Status t={t} />
        <Actions t={t} phone={phone} />
      </div>
      <ChevronRight className="chev" />
    </article>
  );
}
function History() {
  const { tasks, filter, setFilter, open } = useDemo();
  const items = tasks.filter((t) => filter === 'all' || group(t) === filter);
  return (
    <section className="history">
      <div className="between">
        <h2>{tr('传输记录', 'Transfers')}</h2>
        <button className="softlink" onClick={() => open('samples', { phone: false })}>
          <Layers />
          {tr('示例文件', 'Samples')}
        </button>
      </div>
      <div className="filters">
        {[
          ['all', tr('全部', 'All')],
          ['active', tr('传输中', 'Active')],
          ['import', tr('入库中', 'Importing')],
          ['done', tr('已完成', 'Done')],
          ['error', tr('异常', 'Issues')],
        ].map(([id, label]) => (
          <button key={id} aria-pressed={filter === id} onClick={() => setFilter(id)}>
            {label}
            <span>{tasks.filter((t) => id === 'all' || group(t) === id).length}</span>
          </button>
        ))}
      </div>
      <div className="rows" key={filter}>
        {items.map((t) => (
          <Row t={t} key={t.id} />
        ))}
        {!items.length && (
          <div className="empty">
            <Inbox />
            {tr('暂无相关记录', 'No matching transfers')}
          </div>
        )}
      </div>
    </section>
  );
}
function Phone() {
  const { session, network, connect, open, tasks, setNetwork } = useDemo();
  const ready = session.state === 'connected';
  const inactive = session.state === 'ended' || session.state === 'invalid';
  const list = tasks.filter(
    (t) => t.origin === 'WIFI' && t.sessionId && t.sessionId === (session.id || session.previous),
  );
  return (
    <div className="phoneStage">
      <div className="phone">
        <div className="phoneHead">
          <Brand />
          <span role="status" className={network && ready ? 'green' : ''}>
            <i />
            {!network
              ? tr('网络中断', 'Offline')
              : ready
                ? tr('已连接', 'Connected')
                : inactive
                  ? tr('未连接', 'Disconnected')
                  : tr('等待连接', 'Waiting')}
          </span>
        </div>
        <div className="phoneBody">
          <h1>{tr('WiFi 传书', 'WiFi transfer')}</h1>
          {session.target && session.state !== 'invalid' && (
            <div className="destination">
              <small>{tr('上传到', 'Send to')}</small>
              <strong>
                <FolderOpen />
                {session.target.replaceAll('/', ' / ')}
              </strong>
            </div>
          )}
          {!network ? (
            <div className="blank">
              <WifiOff />
              <h3>{tr('网络连接已中断', 'Connection lost')}</h3>
              <button className="primary" onClick={() => setNetwork(true)}>
                {tr('重新连接', 'Reconnect')}
              </button>
            </div>
          ) : ready ? (
            <>
              <Picker phone />
              <button className="softlink example" onClick={() => open('samples', { phone: true })}>
                <Layers />
                {tr('使用示例文件', 'Use samples')}
              </button>
            </>
          ) : (
            <div className="blank">
              {inactive ? <WifiOff /> : <ScanLine />}
              <h3>
                {session.state === 'invalid'
                  ? tr('传书链接无效', 'Invalid link')
                  : inactive
                    ? tr('本次传书已结束', 'Session ended')
                    : session.state === 'connecting'
                      ? tr('正在连接二毛图书…', 'Connecting…')
                      : tr('扫描电脑上的二维码', 'Scan the code on your computer')}
              </h3>
              <small>
                {inactive
                  ? tr('请重新扫描电脑上的二维码。', 'Scan a new code on the computer.')
                  : tr('无需登录，扫码即可发送图书', 'No sign-in needed')}
              </small>
              <button
                className="primary"
                hidden={!!linkedId}
                disabled={session.state === 'connecting'}
                onClick={connect}
              >
                <ScanLine />
                {inactive ? tr('模拟重新扫码', 'Scan again') : tr('模拟扫码', 'Simulate scan')}
              </button>
            </div>
          )}
          <h3 className="phoneList">
            {tr('本次传输', 'This session')} <span>{list.length}</span>
          </h3>
          {list.map((t) => (
            <Row phone key={t.id} t={t} />
          ))}
          {!list.length && (
            <div className="empty">
              <Inbox />
              {tr('暂无传输记录', 'No transfers yet')}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
function Cover({ book, index }) {
  return (
    <div className={'cover c' + (index % 5)}>
      <small>ERMAO &nbsp; / &nbsp; BOOKS</small>
      <strong>{book.name}</strong>
      <div />
      <small>{book.format}</small>
    </div>
  );
}
function LibraryPage({ search = false }) {
  const { tasks, page, open, enter } = useDemo();
  const [query, setQuery] = useState('');
  const all = tasks.flatMap((t) => results(t).map((b, i) => ({ ...b, index: i, task: t })));
  const shown = all.filter((b) =>
    search
      ? b.name.toLowerCase().includes(query.toLowerCase())
      : page in library
        ? b.task.target.split('/')[0] === page
        : true,
  );
  return (
    <main className="library">
      {search ? (
        <input
          autoFocus
          placeholder={tr('搜索图书', 'Search books')}
          value={query}
          onChange={(e) => setQuery(e.target.value)}
        />
      ) : (
        <div className="between">
          <h1>
            {page === 'home' ? tr('首页', 'Home') : page === 'library' ? tr('图书库', 'Library') : page}
          </h1>
          <IconButton
            icon={Plus}
            className="primary"
            label={tr('上传读物', 'Upload books')}
            onClick={enter}
          />
        </div>
      )}
      {page === 'home' && !search && <h2>{tr('最近添加', 'Recently added')}</h2>}
      <div className="shelf">
        {shown.map((b) => (
          <button key={b.id} onClick={() => open('book', { id: b.task.id, index: b.index })}>
            <Cover index={b.index + b.task.displayName.length} book={b} />
            <strong>{b.name}</strong>
          </button>
        ))}
      </div>
      {!shown.length && <p>{tr('暂无图书', 'No books')}</p>}
    </main>
  );
}

function FileTree({ files }) {
  const root = { dirs: new Map(), files: [] };
  for (const f of files) {
    let node = root;
    const parts = f.relativePath.split('/');
    for (const k of parts.slice(0, -1)) {
      if (!node.dirs.has(k)) node.dirs.set(k, { dirs: new Map(), files: [], count: 0 });
      node = node.dirs.get(k);
      node.count++;
    }
    node.files.push(f);
  }
  function render(n, level) {
    return (
      <>
        {[...n.dirs].map(([k, child]) => (
          <details key={k} open={level === 0}>
            <summary>
              <Folder />
              <strong>{k}</strong>
              <small>{child.count}</small>
            </summary>
            <div>{render(child, level + 1)}</div>
          </details>
        ))}
        {n.files.map((f) => (
          <div className="treeFile" key={f.publishedPath}>
            <File />
            <span className="grow">
              {leaf(f.relativePath)}
              {f.publishedPath !== f.relativePath && <small> → {leaf(f.publishedPath)}</small>}
              {f.errorCode && <small className="red">{faultLabels()[f.errorCode]}</small>}
            </span>
            <small>{size(f.size)}</small>
            {f.errorCode ? (
              <AlertCircle className="red" />
            ) : f.publicationStatus === 'PUBLISHED' ? (
              <Check className="green" />
            ) : (
              <Clock3 />
            )}
          </div>
        ))}
      </>
    );
  }
  return <div className="tree">{render(root, 0)}</div>;
}
function Detail({ t, phone }) {
  const { open } = useDemo();
  const books = results(t);
  const [onlyFailed, setOnly] = useState(false);
  const failures = t.files.filter((f) => f.errorCode);
  const index = t.errorCode
    ? ({ network: 0, save: 1, large: 0, scan: 2 }[t.errorCode] ?? 3)
    : phases.indexOf(t.phase);
  return (
    <>
      <div className="detailHeading">
        <FileIcon task={t} />
        <div className="grow">
          <h3>{taskName(t)}</h3>
          <small>
            {source(t)}
            {t.origin === 'WIFI' ? ' · iPhone' : ''} · {count(t.files.length)} · {size(t.totalBytes)}
          </small>
        </div>
        <Status t={t} />
      </div>
      {t.phase === 'TRANSFERRING' && <Progress t={t} />}
      <div className="destination">
        <small>{tr('保存位置', 'Destination')}</small>
        <strong>
          <FolderOpen />
          {t.target.replaceAll('/', ' / ')}
        </strong>
      </div>
      {t.transferStatus === 'PUBLISHED' && group(t) === 'import' && (
        <p className="green">{tr('已保存，等待书库识别', 'Saved. Waiting for library recognition.')}</p>
      )}
      <div className="steps">
        {[
          tr('文件接收', 'Receive'),
          tr('保存到磁盘', 'Save to disk'),
          tr('扫描书库', 'Scan library'),
          tr('图书入库', 'Import books'),
        ].map((text, i) => {
          const ok = index > i,
            error = index === i && t.errorCode;
          return (
            <div key={i} className={ok ? 'green' : error ? 'red' : i === index ? 'orange' : ''}>
              {ok ? (
                <CircleCheck />
              ) : error ? (
                <AlertCircle />
              ) : i === index && !t.paused ? (
                <LoaderCircle className="spin" />
              ) : (
                <Clock3 />
              )}
              {text}
              <small>{ok ? tr('已完成', 'Done') : i === index ? phaseText(t) : '—'}</small>
            </div>
          );
        })}
      </div>
      {t.errorCode && (
        <div className="notice">
          {
            {
              network: tr('连接中断，文件尚未保存。', 'Disconnected before saving.'),
              save: tr(
                '已接收文件，未能保存到目标目录。',
                'Received but could not save to the selected folder.',
              ),
              scan: tr('文件已保存，扫描任务未能创建。', 'Saved, but the scan could not start.'),
              parse: tr(
                '文件已保存，解析失败。可以重新扫描，无需再次上传。',
                'Saved but could not be parsed. Rescan without uploading again.',
              ),
              unknown: tr(
                '未识别到可用的图书资源，请检查文件格式和目录。',
                'Check the file type and folder layout.',
              ),
              large: tr('单个文件不能超过 2 GiB。', 'Each file must be at most 2 GiB.'),
              partial: tr(
                failures.length + ' 个文件失败，其他文件已保留。',
                failures.length + ' failed. Other files were kept.',
              ),
            }[t.errorCode]
          }
          {t.lost && tr('请重新选择原文件。', ' Reselect the original file.')}
        </div>
      )}
      {books.length > 0 && (
        <section className="books">
          <h3>
            {tr('识别结果', 'Results')} · {bookCount(books.length)}
          </h3>
          {books.map((b, i) => (
            <button key={b.id} disabled={phone} onClick={() => open('book', { id: t.id, index: i })}>
              <Cover book={b} index={i + t.displayName.length} />
              <div className="grow">
                <strong>{b.name}</strong>
                <small>
                  {b.format} · {count(b.files.length)}
                </small>
              </div>
              {!phone && <ChevronRight />}
            </button>
          ))}
        </section>
      )}
      <div className="between">
        <h3>
          {tr('文件列表', 'Files')} · {t.files.length}
        </h3>
        {failures.length > 0 && (
          <button className="softlink" onClick={() => setOnly(!onlyFailed)}>
            {onlyFailed ? tr('显示全部', 'All files') : tr('只看失败', 'Failed only')}
          </button>
        )}
      </div>
      <FileTree files={onlyFailed && failures.length ? failures : t.files} />
      <footer>
        <Actions t={t} full phone={phone} />
      </footer>
    </>
  );
}
function Directory() {
  const { target, choose, session, open, dirFault, setDirFault } = useDemo();
  const [path, setPath] = useState(target);
  const [busy, setBusy] = useState(true);
  useEffect(() => {
    const timer = setTimeout(() => setBusy(false), 210);
    return () => clearTimeout(timer);
  }, [path]);
  const move = (p) => {
    if (p !== path) {
      setBusy(true);
      setPath(p);
    }
  };
  const dirs = Object.keys(nodeAt(path) || {});
  const parts = path.split('/').filter(Boolean);
  return (
    <>
      <div className="crumbs">
        <button onClick={() => move('')}>{tr('书库', 'Libraries')}</button>
        {parts.map((part, i) => (
          <span key={i}>
            <ChevronRight />
            <button onClick={() => move(parts.slice(0, i + 1).join('/'))}>{part}</button>
          </span>
        ))}
      </div>
      <div className="dirList">
        {path && (
          <button onClick={() => move(parent(path))}>
            <ArrowLeft />
            {tr('返回上级', 'Up one level')}
          </button>
        )}
        {busy ? (
          <div className="empty">
            <LoaderCircle className="spin" />
            {tr('加载中', 'Loading')}
          </div>
        ) : dirFault ? (
          <div className="empty">
            <AlertCircle />
            {dirFault === 'gone'
              ? tr('原目录已失效，请重新选择', 'Folder unavailable. Choose again.')
              : tr('读取目录失败', 'Cannot load folders')}
            <button
              className="secondary"
              onClick={() => {
                setDirFault('');
                move('');
              }}
            >
              {tr('重新加载', 'Reload')}
            </button>
          </div>
        ) : dirs.length ? (
          dirs.map((k) => (
            <button key={k} onClick={() => move(path ? path + '/' + k : k)}>
              <Folder />
              <span className="grow">{k}</span>
              <ChevronRight />
            </button>
          ))
        ) : (
          <div className="empty">
            <FolderOpen />
            {tr('没有子目录，可直接选择此位置', 'No subfolders. You can select this location.')}
          </div>
        )}
      </div>
      <footer>
        <button
          className="primary"
          disabled={!path || busy || !!dirFault}
          onClick={() => (session.id && path !== target ? open('move', { path }) : choose(path))}
        >
          {tr('确认选择', 'Select folder')}
        </button>
      </footer>
    </>
  );
}
function Tools() {
  const {
    queue,
    session,
    network,
    setNetwork,
    noFolder,
    setNoFolder,
    open,
    close,
    mode,
    setMode,
    setDirFault,
    invalid,
  } = useDemo();
  function fault(key) {
    const list =
      key === 'partial'
        ? samples[1]
        : key === 'lost'
          ? [file('本机文档.pdf')]
          : [file('示例读物.epub', 12 * mb)];
    const item = queue(list, key === 'lost' ? 'WEB' : session.state === 'connected' ? 'WIFI' : 'HTTP', key);
    if (item) open('detail', { id: item.id, phone: mode === 'mobile' });
  }
  return (
    <div className="demo">
      <h3>{tr('添加示例批次', 'Add sample batch')}</h3>
      <div className="demoGrid">
        {samples.map((list, i) => (
          <button
            key={i}
            onClick={() => {
              if (queue(list, session.state === 'connected' ? 'WIFI' : 'WEB')) {
                if (mode === 'mobile' && session.state !== 'connected') setMode('both');
                close();
              }
            }}
          >
            {demoName(i)}
          </button>
        ))}
      </div>
      <h3>{tr('会话与设备', 'Session and device')}</h3>
      <div className="demoGrid">
        <button
          onClick={() => {
            setNetwork(!network);
            close();
          }}
        >
          {network ? tr('模拟断网', 'Go offline') : tr('恢复网络', 'Go online')}
        </button>
        <button
          onClick={() => {
            invalid();
            close();
          }}
        >
          {tr('无效链接', 'Invalid link')}
        </button>
        <button
          onClick={() => {
            setNoFolder(!noFolder);
            setMode('both');
            close();
          }}
        >
          {noFolder ? tr('恢复文件夹选择', 'Enable folders') : tr('手机不支持文件夹', 'No folder picker')}
        </button>
        {['gone', 'error'].map((v, i) => (
          <button
            key={v}
            onClick={() => {
              setDirFault(v);
              open('dir');
            }}
          >
            {i ? tr('目录读取失败', 'Folder read error') : tr('目录失效', 'Folder missing')}
          </button>
        ))}
      </div>
      <h3>{tr('生成异常任务', 'Create an issue')}</h3>
      <div className="demoGrid">
        {['network', 'save', 'scan', 'parse', 'unknown', 'partial', 'lost'].map((k) => (
          <button key={k} onClick={() => fault(k)}>
            {faultLabels()[k] || tr('本地文件需重选', 'Reselect local file')}
          </button>
        ))}
      </div>
      <p>
        {tr(
          '演示只读取文件名、大小和目录结构，不会上传文件或访问下载链接。',
          'This demo reads names, sizes and paths only. No uploads or URL requests.',
        )}
      </p>
    </div>
  );
}
function Dialog() {
  const { dialog, close, open, choose, end, tasks, session, queue, mode } = useDemo();
  const ref = useRef(null);
  useEffect(() => {
    const d = ref.current;
    d.showModal();
    return () => d.close();
  }, []);
  const { kind, id, phone, path, index } = dialog;
  const task = tasks.find((t) => t.id === id);
  const book = task && results(task)[index];
  const active = tasks.some(
    (t) => t.origin === 'WIFI' && t.sessionId === session.id && t.phase === 'TRANSFERRING',
  );
  const titles = {
    dir: tr('选择保存位置', 'Select destination'),
    move: tr('更改接收位置？', 'Change destination?'),
    end: tr('结束传书？', 'End session?'),
    samples: tr('选择示例文件', 'Choose a sample'),
    demo: tr('演示工具', 'Demo controls'),
    formats: tr('支持的文件格式', 'Supported file types'),
    detail: tr('传输详情', 'Transfer details'),
    search: tr('搜索图书', 'Search books'),
    book: tr('图书详情', 'Book details'),
  };
  return (
    <dialog
      ref={ref}
      className={
        (kind === 'detail' || kind === 'book' ? 'drawer ' : '') + (phone ? 'phoneDialog ' + mode : '')
      }
      aria-labelledby="dialogTitle"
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
          <h2 id="dialogTitle">{titles[kind]}</h2>
          <IconButton icon={X} label={tr('关闭', 'Close')} onClick={close} />
        </div>
        {kind === 'dir' && <Directory />}
        {kind === 'demo' && <Tools />}
        {kind === 'search' && <LibraryPage search />}
        {kind === 'samples' && (
          <div className="samples">
            {samples.map((list, i) => (
              <button
                key={i}
                onClick={() => {
                  if (queue(list, phone ? 'WIFI' : 'WEB')) close();
                }}
              >
                <FileIcon task={{ displayName: demoName(i), files: list }} />
                <div className="grow">
                  <strong>{demoName(i)}</strong>
                  <small>
                    {count(list.length)} · {size(total(list))}
                  </small>
                </div>
                <Plus />
              </button>
            ))}
          </div>
        )}
        {kind === 'detail' && task && <Detail t={task} phone={phone} />}
        {kind === 'book' && book && (
          <div className="book">
            <Cover book={book} index={task.displayName.length + index} />
            <h2>{book.name}</h2>
            <p>
              {book.format} · {count(book.files.length)} · {size(total(book.files))}
            </p>
            <p>{task.target}</p>
            <button className="secondary" onClick={() => open('detail', { id })}>
              {tr('查看传输详情', 'View transfer')}
            </button>
          </div>
        )}
        {kind === 'formats' && (
          <>
            {formats.map((g, i) => (
              <div className="format" key={g.id}>
                <h3>
                  {
                    [
                      tr('电子书', 'Ebooks'),
                      tr('文档与漫画', 'Documents and comics'),
                      tr('有声书', 'Audiobooks'),
                      tr('其他音频', 'Other audio'),
                    ][i]
                  }
                </h3>
                <p>{g.formats.join(' · ')}</p>
              </div>
            ))}
            <p>
              {tr(
                '图片漫画请按文件夹发送。单个文件最大 2 GiB。',
                'Send comic images in a folder. Maximum 2 GiB per file.',
              )}
            </p>
          </>
        )}
        {['move', 'end'].includes(kind) && (
          <>
            <p>
              {kind === 'move'
                ? tr(
                    '新的传书位置为 ' + path + '。专属链接将更新，手机需要重新扫码。',
                    'New folder: ' + path + '. The link will change. Scan again on the phone.',
                  )
                : tr(
                    '专属链接将立即失效，已保存的文件会继续入库。',
                    'The link will stop accepting uploads. Saved files will continue importing.',
                  )}
            </p>
            {active && (
              <p>
                {tr(
                  '正在发送的批次会继续完成，保存位置不变。',
                  'Current batches will finish in their original folder.',
                )}
              </p>
            )}
            <footer>
              <button className="secondary" onClick={close}>
                {tr('取消', 'Cancel')}
              </button>
              <button className="primary" onClick={() => (kind === 'move' ? choose(path) : end())}>
                {kind === 'move' ? tr('更新链接', 'Update link') : tr('确认结束', 'End session')}
              </button>
            </footer>
          </>
        )}
      </section>
    </dialog>
  );
}

const preview = new URLSearchParams(location.search);
const initialMode = devices().some(([id]) => id === preview.get('view'))
  ? preview.get('view')
  : innerWidth < 620
    ? 'mobile'
    : 'desktop';
const linkedId = location.hash.match(/^#send\/([\w-]+)$/)?.[1];
const waiting = (path) => {
  const id = newId().slice(0, 8);
  return {
    id,
    state: 'waiting',
    target: path,
    transferSession: { sessionId: id, actorId: 'demo', target: destination(path) },
  };
};
function App({ reset }) {
  const [lang, setLang] = useState(() => localStorage.getItem('ermao-demo-lang') === 'en');
  english = lang;
  const [mode, setMode] = useState(linkedId ? 'mobile' : initialMode);
  const [target, setTarget] = useState(lastPath);
  const [page, setPage] = useState('center'),
    [from, setFrom] = useState('library');
  const [method, setMethod] = useState(!linkedId && preview.get('wifi') === '1' ? 'WIFI' : 'WEB'),
    [filter, setFilter] = useState('all');
  const [tasks, setTasks] = useState(linkedId ? [] : seed);
  const [dialog, setDialog] = useState(null),
    [notice, setNotice] = useState(null);
  const [noFolder, setNoFolder] = useState(false),
    [dirFault, setDirFault] = useState('');
  const [network, online] = useState(true);
  const [session, setSession] = useState(() =>
    method === 'WIFI' ? waiting(target) : { id: null, state: linkedId ? 'connecting' : 'idle' },
  );
  const channel = useRef(null);
  const open = (kind, props = {}) => setDialog({ kind, ...props });
  const close = () => {
    setDialog(null);
    setDirFault('');
  };
  const toast = (message) => setNotice({ message });
  const go = (p) => {
    setPage(p);
    setFrom(p);
  };
  const enter = () => setPage('center');
  const back = () => setPage(from);

  function choose(path) {
    if (path !== target && session.id) setSession(waiting(path));
    setTarget(path);
    localStorage.setItem('ermao-demo-dir', path);
    close();
  }
  function selectWifi() {
    if (!session.id) setSession(waiting(target));
    setMethod('WIFI');
  }
  function connect() {
    if (!network) return;
    if (linkedId) {
      channel.current?.postMessage({ op: 'join' });
      return;
    }
    enter();
    setMethod('WIFI');
    setSession({ ...(session.id ? session : waiting(target)), state: 'connecting' });
  }
  function end() {
    setSession({ id: null, previous: session.id, state: 'ended', target: session.target });
    close();
  }
  function invalid() {
    setSession({ id: null, state: 'invalid' });
    setMode('both');
  }
  function reselect(t, list) {
    if (linkedId) {
      channel.current?.postMessage({ op: 'reselect', id: t.id, list });
      return;
    }
    const good = t.files.filter((f) => f.importStatus === 'SUCCEEDED');
    const retained = tasks.filter((task) => task.id !== t.id);
    if (good.length) retained.push({ ...t, files: good });
    const next = batch(list, t.origin, t.target, retained, t.sessionId);
    change(t.id, () => ({ ...next, id: t.id, files: [...next.files, ...good] }));
  }
  function change(id, fn) {
    if (linkedId) {
      channel.current?.postMessage({ op: 'retry', id });
      return;
    }
    setTasks((items) => items.map((t) => (t.id === id ? fn(t) : t)));
  }
  function setNetwork(value) {
    if (linkedId) {
      channel.current?.postMessage({ op: 'online' });
      return;
    }
    online(value);
    if (!value)
      setTasks((items) =>
        items.map((t) => (t.origin !== 'WEB' && !t.paused && t.phase === 'TRANSFERRING' ? interrupt(t) : t)),
      );
  }
  // Only the initiating tab owns simulated transfers, even when a copied link is opened.
  const pending = useRef([]);
  useEffect(() => {
    pending.current = [];
  }, [tasks]);
  function queue(list, origin, fault = '') {
    if (!list.length) return;
    const wifi = origin === 'WIFI';
    if (wifi && (!network || session.state !== 'connected'))
      return toast(tr('请重新连接手机', 'Reconnect your phone'));
    if (linkedId) {
      channel.current?.postMessage({ op: 'send', list });
      return true;
    }
    const dest = wifi ? session.target : target;
    let item = batch(
      list,
      origin,
      dest,
      [...tasks, ...pending.current],
      wifi ? session.id : null,
      fault === 'lost' ? 'network' : fault,
    );
    if (fault) item = { ...advance(item, item.duration + 5000), lost: fault === 'lost' };
    else if (!network && origin === 'HTTP') item = interrupt(item);
    pending.current.push(item);
    setTasks((items) => [item, ...items]);
    document.querySelector('.rows')?.scrollTo(0, 0);
    if (filter !== 'all' && filter !== group(item))
      toast(tr('已添加批次，请在全部记录中查看', 'Batch added. See All transfers.'));
    return item;
  }
  useEffect(() => {
    if (linkedId) return;
    let last = Date.now();
    const timer = setInterval(() => {
      const now = Date.now(),
        delta = now - last;
      last = now;
      setTasks((items) => {
        const next = items.map((t) => advance(t, delta));
        return next.some((t, i) => t !== items[i]) ? next : items;
      });
    }, 200);
    return () => clearInterval(timer);
  }, []);
  useEffect(() => {
    if (linkedId || session.state !== 'connecting') return;
    const timer = setTimeout(() => setSession({ ...session, state: 'connected' }), 650);
    return () => clearTimeout(timer);
  }, [session]);
  const owner = useRef();
  owner.current = (msg) => {
    if (!session.id && msg.op === 'join') return;
    if (msg.op === 'join' && session.state === 'waiting') connect();
    if (session.id && msg.op === 'send' && Array.isArray(msg.list)) queue(msg.list, 'WIFI');
    if (
      session.id &&
      msg.op === 'retry' &&
      tasks.some((t) => t.sessionId === session.id && t.id === msg.id && t.errorCode)
    )
      change(msg.id, recover);
    if (session.id && msg.op === 'reselect' && Array.isArray(msg.list)) {
      const t = tasks.find((t) => t.sessionId === session.id && t.id === msg.id && t.errorCode);
      if (t) reselect(t, msg.list);
    }
    if (msg.op === 'online') setNetwork(true);
    channel.current.postMessage({
      op: 'state',
      session,
      tasks: tasks.filter((t) => t.sessionId === channelId),
      network,
      noFolder,
    });
  };
  const channelId = linkedId || session.id || session.previous;
  useEffect(() => {
    if (!channelId || !window.BroadcastChannel) return;
    const bus = new BroadcastChannel('ermao-preview-' + channelId);
    channel.current = bus;
    let timeout;
    if (linkedId) {
      timeout = setTimeout(() => setSession({ state: 'invalid' }), 1800);
      bus.onmessage = ({ data }) => {
        if (data.op === 'state' && !(data.session.state === 'ended' && timeout)) {
          clearTimeout(timeout);
          timeout = null;
          setSession(data.session);
          setTasks(data.tasks);
          online(data.network);
          setNoFolder(data.noFolder);
        }
        if (data.op === 'closed') setSession({ state: 'invalid' });
      };
      bus.postMessage({ op: 'join' });
    } else bus.onmessage = ({ data }) => owner.current(data);
    function closeLink() {
      if (!linkedId) bus.postMessage({ op: 'closed' });
    }
    window.addEventListener('pagehide', closeLink);
    return () => {
      clearTimeout(timeout);
      window.removeEventListener('pagehide', closeLink);
      closeLink();
      bus.close();
      channel.current = null;
    };
  }, [channelId]);
  useEffect(() => {
    if (!linkedId && channel.current) owner.current({ op: 'sync' });
  }, [session, tasks, network, noFolder]);
  useEffect(() => {
    if (!notice) return;
    const timer = setTimeout(() => setNotice(null), 2400);
    return () => clearTimeout(timer);
  }, [notice]);
  useEffect(() => {
    localStorage.setItem('ermao-demo-lang', lang ? 'en' : 'zh');
    document.documentElement.lang = lang ? 'en-US' : 'zh-CN';
    document.title = tr('图书上传中心 · 二毛图书', 'Book uploads · Ermao Books');
  }, [lang]);
  useEffect(() => {
    function search(e) {
      if (!linkedId && !dialog && (e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        open('search');
      }
    }
    window.addEventListener('keydown', search);
    return () => window.removeEventListener('keydown', search);
  }, [dialog]);
  return (
    <Context.Provider
      value={{
        mode,
        setMode,
        target,
        choose,
        page,
        go,
        from,
        enter,
        back,
        method,
        setMethod,
        filter,
        setFilter,
        tasks,
        queue,
        change,
        reselect,
        dialog,
        open,
        close,
        toast,
        session,
        selectWifi,
        connect,
        end,
        invalid,
        network,
        setNetwork,
        noFolder,
        setNoFolder,
        dirFault,
        setDirFault,
        reset,
        setLang,
      }}
    >
      {!linkedId && <Toolbar />}
      <div className={'stage ' + mode + (linkedId ? ' linked' : '')}>
        {!linkedId && <Desktop />}
        {mode !== 'desktop' && <Phone />}
      </div>
      {dialog && <Dialog key={dialog.kind + dialog.id} />}
      {notice && (
        <div className="toast" role="status">
          {notice.message}
        </div>
      )}
    </Context.Provider>
  );
}
const root = createRoot(document.getElementById('app'));
function reset() {
  localStorage.removeItem('ermao-demo-dir');
  localStorage.removeItem('ermao-demo-lang');
  root.render(<App key={newId()} reset={reset} />);
}
root.render(<App reset={reset} />);
