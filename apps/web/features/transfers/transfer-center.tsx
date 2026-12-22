'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { useRouter, useSearchParams } from 'next/navigation';
import { QRCodeSVG } from 'qrcode.react';
import { Select } from '../../components/ui/select';
import {
  ArrowDownToLine,
  ArrowLeft,
  ChevronRight,
  CloudUpload,
  Copy,
  FolderOpen,
  FolderPlus,
  Link2,
  Plus,
  Smartphone,
  Wifi,
  WifiOff,
} from 'lucide-react';
import {
  TargetDirectoryPicker,
  type UploadLibrary,
} from '../../components/directory/target-directory-picker';
import {
  isDirectoryInside,
  normalizeDirectoryPath as normalize,
} from '../../components/directory/target-directory-policy';
import { useI18n } from '@/i18n/provider';
import { withBasePath } from '@/lib/base-path';
import { importFormatGroups } from '../imports/public';
import {
  api,
  fromDrop,
  fromInput,
  locationName,
  parseLinks,
  randomKey,
  type Target,
  type Credentials,
  type Grant,
  type Selected,
} from './transport';
import { useTransfers, type Transfers } from './use-transfers';
import { Records, Modal } from './records';
import './transfer.css';

function Picker({ hub, target, phone = false }: { hub: Transfers; target: Target | null; phone?: boolean }) {
  const { t } = useI18n();
  const files = useRef<HTMLInputElement>(null),
    folder = useRef<HTMLInputElement>(null);
  const [formats, show] = useState(false),
    [supported, allow] = useState(false);
  useEffect(() => {
    allow(!!folder.current && 'webkitdirectory' in folder.current);
  }, []);
  function add(items: Selected[]) {
    if (target && items.length) void hub.upload(items, target);
  }
  function choose(input: HTMLInputElement) {
    add(fromInput(input.files));
    input.value = '';
  }
  return (
    <div className="pick">
      <input hidden type="file" multiple ref={files} onChange={(e) => choose(e.target)} />
      <input
        hidden
        type="file"
        multiple
        ref={folder}
        {...{ webkitdirectory: '' }}
        onChange={(e) => choose(e.target)}
      />
      <span
        className="illustration"
        style={{ backgroundImage: 'url(' + withBasePath('/transfer-folder.svg') + ')' }}
      />
      <strong>{phone ? t('选择要发送的图书') : t('拖拽文件或文件夹到这里')}</strong>
      <small>
        {!target
          ? t('请选择保存目录')
          : phone
            ? t('选择后立即发送，可继续添加')
            : t('支持多选，保留文件夹结构')}
      </small>
      <div className="buttons">
        <button className="primary" disabled={!target} onClick={() => files.current?.click()}>
          <Plus />
          {t('选择文件')}
        </button>
        {supported && (
          <button className="secondary" disabled={!target} onClick={() => folder.current?.click()}>
            <FolderPlus />
            {t('选择文件夹')}
          </button>
        )}
      </div>
      {!supported && <small>{t('浏览器不支持选择文件夹，请多选文件。')}</small>}
      <button className="softlink" onClick={() => show(true)}>
        {t('查看支持的文件格式')}
        <ChevronRight />
      </button>
      {formats && (
        <Modal title={t('支持的文件格式')} close={() => show(false)}>
          {importFormatGroups.map((group, i) => (
            <section key={group.id}>
              <h3>{[t('电子书'), t('文档与漫画'), t('有声书'), t('其他音频')][i]}</h3>
              <p>{group.formats.join(' · ')}</p>
            </section>
          ))}
          <p>{t('图片漫画请按文件夹发送。')}</p>
        </Modal>
      )}
    </div>
  );
}

function HttpForm({ hub, target }: { hub: Transfers; target: Target | null }) {
  const { t } = useI18n();
  const [text, set] = useState(''),
    [name, rename] = useState(''),
    [busy, wait] = useState(false);
  const links = parseLinks(text),
    bad = links.filter((l) => l.invalid);
  return (
    <form
      className="http"
      onSubmit={async (e) => {
        e.preventDefault();
        if (!target || busy || bad.length || !links.length) return;
        wait(true);
        const failed: string[] = [];
        await hub.run(
          async (signal) => {
            for (const link of links) {
              try {
                await api('transfers/http', signal, 'POST', {
                  libraryId: target.libraryId,
                  targetDirectory: target.targetDirectory,
                  url: link.url,
                  filename: links.length === 1 && name.trim() ? name.trim() : null,
                  requestId: randomKey(),
                });
              } catch (err) {
                if (signal.aborted) throw err;
                failed.push(link.url);
              }
            }
            return failed;
          },
          (remaining) => {
            set(remaining.join('\n'));
            if (!remaining.length) rename('');
            else hub.setError(t('部分链接创建失败，请检查后重试。'));
          },
        );
        wait(false);
      }}
    >
      <label>
        {t('下载链接')}
        <textarea
          rows={5}
          disabled={busy}
          value={text}
          placeholder={'https://example.com/a.epub\nhttps://example.com/b.pdf'}
          onChange={(e) => {
            set(e.target.value);
            rename('');
          }}
        />
      </label>
      <small>{t('每行一个链接，已识别 {value0} 个', { value0: links.length - bad.length })}</small>
      {bad.map((line) => (
        <p key={line.invalid} className="red">
          {t('第 {value0} 行需要 HTTP 或 HTTPS 链接', { value0: line.invalid })}
        </p>
      ))}
      {links.length === 1 && !bad.length && (
        <label>
          {t('文件名（选填）')}
          <input value={name} placeholder={links[0].name} onChange={(e) => rename(e.target.value)} />
        </label>
      )}
      <button className="primary" disabled={busy || !target || !links.length || !!bad.length}>
        <ArrowDownToLine />
        {t('开始下载')}
      </button>
    </form>
  );
}

function WifiPanel({
  hub,
  grant,
  addresses,
  end,
}: {
  hub: Transfers;
  grant: Grant;
  addresses: string[];
  end: () => void;
}) {
  const { t } = useI18n();
  const [host, choose] = useState(addresses[0] || window.location.hostname);
  const [copied, set] = useState(false);
  const input = useRef<HTMLInputElement>(null);
  const link = new URL(withBasePath('/t'), location.origin);
  link.hostname = host;
  link.hash = grant.token;
  const connected = hub.status?.connected && !hub.offline;
  return (
    <div className="wifi">
      <QRCodeSVG className="qr" value={link.href} marginSize={4} title={t('扫码上传图书')} />
      <strong className={connected ? 'green' : ''}>
        <i />
        {connected ? t('设备已连接') : t('等待设备连接')}
      </strong>
      {connected ? <small>{hub.status?.device}</small> : <small>{t('使用手机浏览器扫码上传图书')}</small>}
      {!!addresses.length && (
        <Select
          ariaLabel={t('传书地址')}
          value={host}
          options={addresses.map((ip) => ({ value: ip, label: ip, translate: false }))}
          onChange={(ip) => {
            choose(ip);
            set(false);
          }}
        />
      )}
      <div className="copy">
        <input
          ref={input}
          aria-label={t('专属链接')}
          value={link.href}
          readOnly
          onFocus={(e) => e.target.select()}
        />
        <button
          className="icon"
          aria-label={t('复制传书链接')}
          onClick={async () => {
            try {
              await navigator.clipboard.writeText(link.href);
              set(true);
            } catch {
              input.current?.select();
              set(document.execCommand('copy'));
            }
          }}
        >
          <Copy />
        </button>
      </div>
      <small role="status">
        {copied ? t('已复制传书链接') : t('持有链接即可上传，结束传书后链接失效。')}
      </small>
      <button className="danger" onClick={end}>
        {t('结束传书')}
      </button>
    </div>
  );
}

function resolve(path: string, libraries: UploadLibrary[]): Target | null {
  if (!path) return null;
  const value = normalize(path);
  const lib = libraries.find((l) => isDirectoryInside(normalize(l.rootPath), value));
  return lib
    ? {
        libraryId: lib.id,
        libraryName: lib.name,
        path,
        targetDirectory: value.slice(normalize(lib.rootPath).length).replace(/^\/+/, ''),
      }
    : null;
}
type OtherLink = { id: string; libraryName: string; targetDirectory: string };
function OtherSessions({ activeId, hub }: { activeId?: string; hub: Transfers }) {
  const { t } = useI18n();
  const [links, set] = useState<OtherLink[]>([]);
  const [revoke, confirm] = useState<OtherLink | null>(null);
  const { setError } = hub;
  useEffect(() => {
    const controller = new AbortController();
    api<OtherLink[]>('transfers/wifi/sessions', controller.signal)
      .then((items) => {
        if (!controller.signal.aborted) set(items.filter((link) => link.id !== activeId));
      })
      .catch((e) => {
        if (!controller.signal.aborted) setError(e.message);
      });
    return () => controller.abort();
  }, [activeId, setError]);
  if (!links.length) return null;
  return (
    <details className="otherSessions">
      <summary>
        {t('其他传书链接')} · {links.length}
      </summary>
      {links.map((link) => (
        <div className="between" key={link.id}>
          <small>
            {locationName(link)} · {link.id.slice(-6)}
          </small>
          <button className="danger" onClick={() => confirm(link)}>
            {t('结束传书')}
          </button>
        </div>
      ))}
      {revoke && (
        <Modal title={t('结束传书？')} close={() => confirm(null)}>
          <p>
            {locationName(revoke)} · {revoke.id.slice(-6)}
          </p>
          <p>{t('已开始的批次会在原目录继续完成。')}</p>
          <footer>
            <button
              className="primary"
              onClick={() =>
                hub.run(
                  (s) => api('transfers/wifi/sessions/' + revoke.id, s, 'DELETE'),
                  () => {
                    set(links.filter((item) => item.id !== revoke.id));
                    confirm(null);
                  },
                )
              }
            >
              {t('确认结束')}
            </button>
          </footer>
        </Modal>
      )}
    </details>
  );
}
const sessionKey = 'ermao-wifi-session';
type Active = Grant & { path: string };

function readSession(): Active | null {
  try {
    const value: unknown = JSON.parse(sessionStorage.getItem(sessionKey) || 'null');
    if (value && typeof value === 'object' &&
      'id' in value && typeof value.id === 'string' && value.id &&
      'token' in value && typeof value.token === 'string' && value.token &&
      'path' in value && typeof value.path === 'string' && value.path) {
      return { id: value.id, token: value.token, path: value.path };
    }
  } catch {
    // A missing or invalid saved grant should never block local uploads.
  }
  return null;
}

export function TransferCenter({ addresses, embedded = false, onUploadingChange }: {
  addresses: string[];
  embedded?: boolean;
  onUploadingChange?: (uploading: boolean) => void;
}) {
  const { t } = useI18n();
  const router = useRouter(),
    params = useSearchParams();
  const home = params.get('from') === 'home',
    query = params.get('library');
  const [restored, setRestored] = useState(false);
  const [libraries, setLibraries] = useState<UploadLibrary[]>([]);
  const [method, methodTo] = useState<'WEB' | 'WIFI' | 'HTTP'>('WEB');
  const [path, setPath] = useState(''),
    [active, setActive] = useState<Active | null>(null);
  const [change, confirm] = useState<string | null>(null),
    [drag, over] = useState(false),
    [creating, setCreating] = useState(false);
  const hub = useTransfers(false, null, active);
  const target = resolve(path, libraries);
  const uploading = creating || hub.drafts.some((draft) => ['TRANSFERRING', 'PUBLISHING'].includes(draft.transferStatus));
  useEffect(() => { onUploadingChange?.(uploading); }, [uploading, onUploadingChange]);
  useEffect(() => {
    setRestored(true);
    const data = readSession();
    if (data) {
      setActive(data);
      setPath(data.path);
      methodTo('WIFI');
    }
  }, []);
  function store(value: Active | null) {
    if (value) sessionStorage.setItem(sessionKey, JSON.stringify(value));
    else sessionStorage.removeItem(sessionKey);
    setActive(value);
  }
  useEffect(() => {
    if (hub.status?.ended && active) {
      sessionStorage.removeItem(sessionKey);
      setActive(null);
    }
  }, [hub.status, active]);
  const sessionRef = useRef(active);
  useEffect(() => {
    sessionRef.current = active;
  }, [active]);
  const choose = useCallback((next: string) => {
    const current = sessionRef.current;
    if (current && next && next !== current.path) {
      confirm(next);
      return;
    }
    if (!current) setPath(next);
  }, []);
  async function start(next: Target) {
    setCreating(true);
    await hub.run(
      (signal) =>
        api<Grant>('transfers/wifi/sessions', signal, 'POST', {
          libraryId: next.libraryId,
          targetDirectory: next.targetDirectory,
          replaceId: active?.id,
        }),
      (grant) => {
        store({ ...grant, path: next.path });
        setPath(next.path);
        confirm(null);
      },
    );
    setCreating(false);
  }
  const ended = () => {
    if (active)
      void hub.run(
        (signal) => api('transfers/wifi/sessions/' + active.id, signal, 'DELETE'),
        () => {
          store(null);
          confirm(null);
        },
      );
  };
  const methods = [
    ['WEB', CloudUpload, t('本机上传')],
    ['WIFI', Wifi, t('WiFi 传书')],
    ['HTTP', Link2, t('链接下载')],
  ] as const;
  const next = change ? resolve(change, libraries) : null;
  return (
    <div
      className={embedded ? "transferHub adminTransfers" : "transferHub"}
      onDragOver={(e) => {
        if (e.dataTransfer.types.includes('Files')) {
          e.preventDefault();
          over(true);
        }
      }}
      onDragLeave={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget as Node | null)) over(false);
      }}
      onDrop={async (e) => {
        e.preventDefault();
        over(false);
        if (!target) {
          hub.setError(t('请选择保存目录'));
          return;
        }
        try {
          await hub.upload(await fromDrop(e.dataTransfer), target);
        } catch {
          hub.setError(t('无法读取文件，请重新选择。'));
        }
      }}
    >
      {drag && (
        <div className="dropHint">
          <CloudUpload />
          {target ? locationName(target) : t('请选择保存目录')}
        </div>
      )}
      {!embedded && <button
        className="back"
        onClick={() => router.push(home ? '/' : '/library' + (query ? '?' + query : ''))}
      >
        <ArrowLeft />
        {home ? t('返回首页') : t('返回图书库')}
      </button>}
      {(!embedded || (active && method !== 'WIFI')) && <div className="heading">
        {!embedded && <h1>{t('图书上传中心')}</h1>}
        {active && method !== 'WIFI' && (
          <button className="online" onClick={() => methodTo('WIFI')}>
            <Wifi />
            {t('WiFi 接收中')}
          </button>
        )}
      </div>}
      {hub.error && (
        <p className="notice" role="alert">
          {hub.error}
        </p>
      )}
      {hub.offline && (
        <button className="danger" onClick={hub.refresh}>
          {t('网络中断，点击重新连接')}
        </button>
      )}
      <div className="workspace">
        <aside>
          {restored && (
            <TargetDirectoryPicker
              initialPath={active?.path}
              className="directoryPicker"
              value={path}
              onChange={choose}
              onLibraries={setLibraries}
              memory="upload"
              label={t('保存位置')}
              requiredMessage={t('请选择保存目录')}
              showRequiredState={!embedded}
              restrictToEnabledLibraries
            />
          )}
          <h3>{t('获取方式')}</h3>
          <div className="methods">
            {methods.map(([id, Icon, label]) => (
              <button
                key={id}
                aria-pressed={id === method}
                onClick={() => {
                  methodTo(id);
                  if (id === 'WIFI' && !active && target && !creating) void start(target);
                }}
              >
                <Icon />
                {label}
              </button>
            ))}
          </div>
          <div hidden={method !== 'WEB'}>
            <Picker target={target} hub={hub} />
          </div>
          <div hidden={method !== 'HTTP'}>
            <HttpForm target={target} hub={hub} />
          </div>
          {method === 'WIFI' &&
            (active ? (
              <WifiPanel
                key={active.id}
                grant={active}
                hub={hub}
                addresses={addresses}
                end={() => confirm('')}
              />
            ) : (
              <div className="wifi">
                <Smartphone />
                <button
                  className="primary"
                  disabled={creating || !target}
                  onClick={() => target && start(target)}
                >
                  {!target ? t('请选择保存目录') : creating ? t('正在连接') : t('开启传书')}
                </button>
              </div>
            ))}
          {method === 'WIFI' && <OtherSessions activeId={active?.id} hub={hub} />}
        </aside>
        <Records hub={hub} />
      </div>
      {change !== null && (
        <Modal title={change ? t('更改接收位置？') : t('结束传书？')} close={() => confirm(null)}>
          {change && <p>{next ? locationName(next) : change}</p>}
          <p>{change ? t('专属链接将更新，手机需要重新扫码。') : t('专属链接将立即失效。')}</p>
          <p>{t('已开始的批次会在原目录继续完成。')}</p>
          {hub.error && <p className="red">{hub.error}</p>}
          <footer>
            <button className="secondary" onClick={() => confirm(null)}>
              {t('取消')}
            </button>
            <button
              className="primary"
              disabled={creating || (!!change && !next)}
              onClick={() => (next ? start(next) : ended())}
            >
              {change ? t('更新链接') : t('确认结束')}
            </button>
          </footer>
        </Modal>
      )}
    </div>
  );
}

export function Sender() {
  const { t } = useI18n();
  const [credentials, set] = useState<Credentials | null>(null);
  useEffect(() => {
    function load() {
      const token = location.hash.slice(1);
      const client = sessionStorage.getItem('wifi-client') || randomKey();
      sessionStorage.setItem('wifi-client', client);
      set({ client, token });
    }
    load();
    window.addEventListener('hashchange', load);
    return () => window.removeEventListener('hashchange', load);
  }, []);
  return <Phone key={credentials?.token} credentials={credentials} />;
}
function Phone({ credentials }: { credentials: Credentials | null }) {
  const { t } = useI18n(),
    hub = useTransfers(true, credentials, null);
  const view = hub.view;
  const ready = !!view && !hub.invalid && !hub.offline && !view.ended;
  const target = view
    ? { libraryId: '', libraryName: view.libraryName, targetDirectory: view.targetDirectory, path: '' }
    : null;
  return (
    <div className="transferHub sender">
      <div className="phone">
        <div className="phoneHead">
          <div className="brand">
            <span style={{ backgroundImage: 'url(' + withBasePath('/icons/icon-192.png') + ')' }} />
            {t('二毛图书')}
          </div>
          <span role="status" className={ready ? 'green' : ''}>
            <i />
            {ready ? t('已连接') : t('未连接')}
          </span>
        </div>
        <div className="phoneBody">
          <h1>{t('WiFi 传书')}</h1>
          {view && (
            <div className="destination">
              <small>{t('上传到')}</small>
              <strong data-i18n-skip="">
                <FolderOpen />
                {locationName(view)}
              </strong>
            </div>
          )}
          {ready ? (
            <Picker hub={hub} target={target} phone />
          ) : (
            <div className="blank">
              <WifiOff />
              <h3>
                {hub.invalid
                  ? view
                    ? t('本次传书已结束')
                    : t('传书链接无效')
                  : hub.offline
                    ? t('网络中断')
                    : view?.ended
                      ? t('本次传书已结束')
                      : t('正在连接二毛图书')}
              </h3>
              {hub.offline ? (
                <button className="primary" onClick={hub.refresh}>
                  {t('重新连接')}
                </button>
              ) : (
                hub.invalid && <small>{t('请重新扫描电脑上的二维码。')}</small>
              )}
            </div>
          )}
          {hub.error && <p className="notice">{hub.error}</p>}
          {view && <Records hub={hub} phone />}
        </div>
      </div>
    </div>
  );
}
