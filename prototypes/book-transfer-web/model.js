// Preview-only projections. Keep file contents and remote URLs out of the transport.
export const mb = 1024 * 1024;
export const leaf = (p) => p.split('/').at(-1);
export const parent = (p) => p.split('/').slice(0, -1).join('/');
export const ext = (p) => leaf(p).toLowerCase().split('.').at(-1);
export const title = (p) => leaf(p).replace(/\.[^.]+$/, '');
export const formats = FORMATS;
const audio = new Set(formats.slice(2).flatMap((g) => g.formats));
const recognized = new Set(formats.flatMap((g) => g.formats));
const picture = /\.(jpe?g|png|webp|avif|gif|bmp)$/i;
export const folderSupport = 'webkitdirectory' in document.createElement('input');
export const library = {
  我的图书: { 新增图书: {}, 小说: { 科幻: {}, 网络收集: {} }, 历史人文: {} },
  漫画: { 连载: { 海贼王: {} }, 完结: {} },
  有声书: { 中文: { 科幻: {} }, 外语: {} },
};
export function destination(path) {
  const [libraryId, ...parts] = path.split('/');
  return { libraryId, directory: parts.join('/') };
}
export const homePath = '我的图书/新增图书';
export const nodeAt = (path) => (path ? path.split('/').reduce((n, k) => n?.[k], library) : library);
export const lastPath = () =>
  nodeAt(localStorage.getItem('ermao-demo-dir'))
    ? localStorage.getItem('ermao-demo-dir') || homePath
    : homePath;
export const file = (relativePath, size = mb) => ({ relativePath, size: Math.round(size) });
export const samples = [
  [file('三体全集.epub', 12.6 * mb)],
  [
    '银河帝国',
    '机器人短篇集',
    '沙丘',
    '球状闪电',
    '时间移民',
    '你一生的故事',
    '月亮与六便士',
    '禅与摩托车维修艺术',
    '看不见的城市',
    '局外人',
    '活着',
    '边城',
  ].map((n, i) => file('电子书合集/' + n + '.epub', mb * (2 + i / 3))),
  Array.from({ length: 196 }, (_, i) =>
    file('海贼王 第01卷/' + String(i + 1).padStart(3, '0') + '.jpg', 0.62 * mb),
  ),
  Array.from({ length: 36 }, (_, i) =>
    file('三体 · 有声书/第' + String(i + 1).padStart(2, '0') + '集.mp3', 9 * mb),
  ),
  [file('小说/上卷/序章.epub'), file('小说/下卷/序章.epub'), file('小说/下卷/尾声.epub')],
];
export const newId = () => crypto.randomUUID();
export const total = (files) => files.reduce((n, f) => n + f.size, 0);
export const phases = ['TRANSFERRING', 'PUBLISHING', 'SCANNING', 'IMPORTING', 'SUCCEEDED'];
export const group = (t) =>
  t.errorCode || t.phase === 'CANCELLED'
    ? 'error'
    : t.phase === 'SUCCEEDED'
      ? 'done'
      : ['SCANNING', 'IMPORTING'].includes(t.phase)
        ? 'import'
        : 'active';
export function results(t) {
  const books = new Map();
  for (const f of t.files) {
    if (f.importStatus !== 'SUCCEEDED') continue;
    const path = f.publishedPath;
    const folder = parent(path);
    const key = f.bookIds[0];
    if (!books.has(key))
      books.set(key, {
        id: key,
        name: folder === f.groupPath ? leaf(folder) : title(path),
        format: folder !== f.groupPath ? ext(path).toUpperCase() : picture.test(path) ? 'COMIC' : 'AUDIO',
        files: [],
      });
    books.get(key).files.push(f);
  }
  return [...books.values()];
}
function unique(path, used) {
  let name = path;
  const dot = path.lastIndexOf('.');
  const cut = dot > path.lastIndexOf('/') ? dot : path.length;
  for (let i = 1; used.has(name); i++) name = path.slice(0, cut) + '-' + i + path.slice(cut);
  used.add(name);
  return name;
}
export function batch(list, origin, target, others = [], sessionId = null, fault = '', duration = 9000) {
  const used = new Set(
    others
      .filter((t) => t.target === target && t.phase !== 'CANCELLED')
      .flatMap((t) => t.files.map((f) => f.publishedPath)),
  );
  const files = list.map(({ relativePath, size }) => ({
    id: newId(),
    relativePath,
    size,
    directory: false,
    scanTaskId: null,
    scanStatus: null,
    bookIds: [],
    publishedPath: unique(relativePath, used),
    errorCode: size > MAX_BYTES ? 'large' : null,
    publicationStatus: 'TRANSFERRING',
    importStatus: null,
  }));
  const roots = new Set(files.map((f) => f.relativePath.split('/')[0]));
  const name = roots.size === 1 ? [...roots][0] : leaf(files[0].relativePath);
  const item = {
    id: newId(),
    origin,
    target,
    ...destination(target),
    sessionId,
    files,
    displayName: name,
    multi: roots.size > 1,
    totalBytes: total(files),
    duration,
    elapsed: 0,
    phase: 'TRANSFERRING',
    fault,
    paused: false,
    created: Date.now(),
  };
  return project(item);
}
function project(t) {
  const p = Math.min(1, t.elapsed / t.duration);
  const step = phases.indexOf(t.phase);
  return {
    ...t,
    transferredBytes: Math.round(t.totalBytes * p),
    progress: p,
    transferStatus: t.paused ? 'PAUSED' : step >= 2 ? 'PUBLISHED' : t.phase,
  };
}
const recognizedFile = (f) =>
  recognized.has('.' + ext(f.relativePath)) || (parent(f.relativePath) && picture.test(f.relativePath));
export function advance(t, delta) {
  if (t.paused || t.errorCode || ['CANCELLED', 'SUCCEEDED'].includes(t.phase)) return t;
  const elapsed = t.elapsed + delta;
  const d = t.duration;
  const fail = {
    network: d * 0.48,
    save: d + 700,
    scan: d + 2300,
    parse: d + 4200,
    unknown: d + 4200,
    partial: d + 4200,
  }[t.fault];
  if (fail && elapsed >= fail && ['network', 'save'].includes(t.fault)) {
    return project({
      ...t,
      elapsed: fail,
      phase: 'FAILED',
      errorCode: t.fault,
      files: t.files.map((f) =>
        f.importStatus === 'SUCCEEDED'
          ? f
          : { ...f, errorCode: f.errorCode || t.fault, publicationStatus: 'FAILED' },
      ),
    });
  }
  const phase =
    elapsed < d
      ? 'TRANSFERRING'
      : elapsed < d + 1400
        ? 'PUBLISHING'
        : elapsed < d + 3100
          ? 'SCANNING'
          : elapsed < d + 4900
            ? 'IMPORTING'
            : 'SUCCEEDED';
  if (phase === t.phase && (!fail || elapsed < fail)) return project({ ...t, elapsed });
  const failed = fail && elapsed >= fail;
  const final = phase === 'SUCCEEDED' || failed;
  const scanId = phases.indexOf(phase) >= 2 && t.fault !== 'scan' ? t.scanId || newId() : null;
  const files = t.files.map((f, i) => {
    if (f.importStatus === 'SUCCEEDED') return f;
    if (f.errorCode === 'large') return { ...f, publicationStatus: 'FAILED' };
    const error = failed
      ? t.fault === 'partial'
        ? i === t.files.length - 1
          ? 'parse'
          : null
        : t.fault
      : null;
    const errorCode = final && !error && !recognizedFile(f) ? 'unknown' : error;
    const publicationStatus =
      phase === 'TRANSFERRING' ? 'TRANSFERRING' : phase === 'PUBLISHING' ? 'PUBLISHING' : 'PUBLISHED';
    const importStatus = final
      ? errorCode
        ? 'FAILED'
        : 'SUCCEEDED'
      : phase === 'IMPORTING'
        ? 'RUNNING'
        : phase === 'SCANNING'
          ? 'QUEUED'
          : null;
    const folder = parent(f.publishedPath);
    const groupPath =
      folder && (picture.test(f.publishedPath) || audio.has('.' + ext(f.publishedPath)))
        ? folder
        : f.publishedPath;
    const bookIds = importStatus === 'SUCCEEDED' ? [t.id + ':' + groupPath] : [];
    const scanStatus = !scanId ? null : final ? 'SUCCEEDED' : phase === 'SCANNING' ? 'QUEUED' : 'RUNNING';
    return {
      ...f,
      groupPath,
      publicationStatus,
      importStatus,
      errorCode,
      scanTaskId: scanId,
      scanStatus,
      bookIds,
    };
  });
  const bad = files.filter((f) => f.errorCode);
  const errorCode = final && bad.length ? (bad.length === files.length ? bad[0].errorCode : 'partial') : null;
  return project({
    ...t,
    scanId,
    files,
    elapsed,
    phase: errorCode
      ? files.some((f) => f.publicationStatus === 'PUBLISHED')
        ? 'PUBLISHED'
        : 'FAILED'
      : phase,
    errorCode,
  });
}
export function recover(t) {
  const resend = ['network', 'save', 'large'].includes(t.errorCode) || t.phase === 'CANCELLED';
  const elapsed = resend ? (t.errorCode === 'save' ? t.duration : 0) : t.duration + 1400;
  const phase = resend ? (elapsed ? 'PUBLISHING' : 'TRANSFERRING') : 'SCANNING';
  const scanId = resend ? null : newId();
  return project({
    ...t,
    scanId,
    phase,
    elapsed,
    paused: false,
    fault: null,
    errorCode: null,
    files: t.files.map((f) =>
      f.importStatus === 'SUCCEEDED'
        ? f
        : {
            ...f,
            scanTaskId: scanId,
            scanStatus: scanId ? 'QUEUED' : null,
            errorCode: null,
            importStatus: resend ? null : 'QUEUED',
            publicationStatus: resend ? 'PENDING' : 'PUBLISHED',
          },
    ),
  });
}
export function seed() {
  function demo(files, origin, target, status, progress = 0) {
    const t = batch(files, origin, target, [], null, status, 65000);
    return advance(t, status === 'run' ? progress * t.duration : t.duration + 5300);
  }
  return [
    demo([file('宇宙的琴弦.pdf', 86.2 * mb)], 'HTTP', '我的图书/小说', 'run', 0.38),
    demo(samples[2], 'WIFI', '漫画/连载', 'done'),
    demo([file('人类简史.epub', 12.8 * mb)], 'WEB', homePath, 'done'),
    demo([file('设计中的设计.pdf', 37.5 * mb)], 'HTTP', homePath, 'parse'),
    demo(samples[3], 'WEB', '有声书/中文', 'done'),
    demo([file('小王子.epub', 3.2 * mb)], 'WIFI', homePath, 'done'),
    demo(samples[1], 'WEB', '我的图书/小说', 'done'),
  ];
}

export function fromInput(files) {
  return Array.from(files, (f) => file(f.webkitRelativePath || f.name, f.size));
}
async function readEntry(entry, path = '') {
  if (entry.isFile) {
    const f = await new Promise((ok, no) => entry.file(ok, no));
    return [file(path + f.name, f.size)];
  }
  const reader = entry.createReader(),
    out = [];
  for (;;) {
    const children = await new Promise((ok, no) => reader.readEntries(ok, no));
    if (!children.length) return out;
    for (const child of children) out.push(...(await readEntry(child, path + entry.name + '/')));
  }
}
export async function fromDrop(data) {
  const entries = Array.from(data.items, (i) => i.webkitGetAsEntry?.()).filter(Boolean);
  if (!entries.length) return fromInput(data.files);
  return (await Promise.all(entries.map((e) => readEntry(e)))).flat();
}
export function parseLinks(text) {
  return text
    .split(/\r?\n/)
    .map((line, i) => {
      const url = line.trim();
      if (!url) return null;
      try {
        const u = new URL(url);
        if (['http:', 'https:'].includes(u.protocol))
          return { name: decodeURIComponent(leaf(u.pathname)) || 'download.epub', url };
      } catch {
        /* shown inline */
      }
      return { invalid: i + 1, url };
    })
    .filter(Boolean);
}
export function interrupt(t) {
  return project({
    ...t,
    phase: 'FAILED',
    errorCode: 'network',
    files: t.files.map((f) => ({ ...f, errorCode: 'network', publicationStatus: 'FAILED' })),
  });
}
