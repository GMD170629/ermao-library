import { withBasePath } from '@/lib/base-path';
import { parseSaveUploadedFilesResponse } from './save-uploaded-files';

export type Target = { libraryId: string; targetDirectory: string; libraryName: string; path: string };
export type Selected = { file: File; path: string };
export type Result = {
  relativePath: string;
  originalPath: string | null;
  publicationStatus: string;
  sizeBytes: number | null;
  scanTaskId: string | null;
  scanStatus: string | null;
  importStatus: string | null;
  bookIds: string[];
  errorCode: string | null;
};
export type Task = Omit<Target, 'path'> & {
  id: string;
  origin: string;
  displayName: string;
  transferStatus: string;
  fileCount: number;
  totalBytes: number | null;
  transferredBytes: number;
  importStatus: string | null;
  sessionId: string | null;
  errorCode: string | null;
};
export type Detail = Task & { files: Result[]; bookTitles?: Record<string, string> };
export type Grant = { id: string; token: string };
export type Status = {
  ended: boolean;
  connected: boolean;
  device: string | null;
  targetDirectory: string;
  libraryId: string;
};
export type PhoneView = {
  ended: boolean;
  libraryName: string;
  targetDirectory: string;
  items: Task[];
  files: Result[] | null;
};
export type Credentials = { token: string; client: string };
export function randomKey() {
  return Array.from(crypto.getRandomValues(new Uint8Array(24)), (i) => i.toString(16).padStart(2, '0')).join(
    '',
  );
}
export const leaf = (name: string) => name.split('/').at(-1) || name;
export const locationName = (item: { libraryName: string; targetDirectory: string }) =>
  [item.libraryName, item.targetDirectory === '.' ? '' : item.targetDirectory].filter(Boolean).join(' / ');
export function stage(row: Task) {
  if (
    row.errorCode ||
    row.importStatus === 'FAILED' ||
    row.importStatus === 'PARTIAL' ||
    ['CANCELLED', 'FAILED'].includes(row.transferStatus)
  )
    return 'error';
  if (row.importStatus === 'SUCCEEDED') return 'done';
  if (row.transferStatus === 'PUBLISHED') return 'import';
  return 'active';
}
export function parseLinks(text: string) {
  return text.split(/\r?\n/).flatMap((line, index) => {
    const url = line.trim();
    if (!url) return [];
    try {
      const u = new URL(url);
      if (/^https?:$/.test(u.protocol))
        return [{ url, invalid: 0, name: decodeURIComponent(leaf(u.pathname)) }];
    } catch {
      /* Invalid lines are displayed next to the input. */
    }
    return [{ url, invalid: index + 1, name: '' }];
  });
}
export function fromInput(files: FileList | null): Selected[] {
  return Array.from(files ?? [], (file) => ({ file, path: file.webkitRelativePath || file.name }));
}
async function readEntry(entry: FileSystemEntry, path = ''): Promise<Selected[]> {
  if (entry.isFile) {
    const file = await new Promise<File>((resolve, reject) =>
      (entry as FileSystemFileEntry).file(resolve, reject),
    );
    return [{ file, path: path + file.name }];
  }
  const reader = (entry as FileSystemDirectoryEntry).createReader(),
    result: Selected[] = [];
  for (;;) {
    const entries = await new Promise<FileSystemEntry[]>((resolve, reject) =>
      reader.readEntries(resolve, reject),
    );
    if (!entries.length) return result;
    for (const sub of entries) result.push(...(await readEntry(sub, path + entry.name + '/')));
  }
}
export async function fromDrop(data: DataTransfer) {
  const entries = Array.from(data.items, (i) => i.webkitGetAsEntry?.()).filter(
    (e): e is FileSystemEntry => !!e,
  );
  return entries.length
    ? (await Promise.all(entries.map((e) => readEntry(e)))).flat()
    : fromInput(data.files);
}
function headers(c: Credentials) {
  const device = /iPhone|iPad|Android/i.exec(navigator.userAgent)?.[0] || 'Mobile';
  return { 'X-Wifi-Token': c.token, 'X-Wifi-Client': c.client, 'X-Wifi-Device': device };
}
export class ApiFailure extends Error {
  constructor(
    readonly status: number,
    message: string,
    readonly code?: string,
    readonly failed?: { transferId: string; files: string[] },
  ) {
    super(message);
  }
}
export async function api<T>(
  path: string,
  signal: AbortSignal,
  method = 'GET',
  body?: object,
  credentials?: Credentials,
): Promise<T> {
  const res = await fetch('/api/' + path, {
    signal,
    method,
    cache: 'no-store',
    headers: {
      ...(body ? { 'Content-Type': 'application/json' } : {}),
      ...(credentials ? headers(credentials) : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  const value = await res.json();
  if (!res.ok || value?.ok !== true || value.data == null)
    throw new ApiFailure(res.status, value?.error?.message || res.statusText, value?.error?.code);
  return value.data;
}
export function send(
  files: Selected[],
  target: Target,
  credentials: Credentials | null,
  signal: AbortSignal,
  update: (loaded: number) => void,
) {
  const form = new FormData();
  if (!credentials) form.append('targetPath', target.path);
  for (const { file, path } of files) {
    form.append('files', file, file.name);
    form.append('relativePaths', path);
  }
  return new Promise<string>((resolve, reject) => {
    const req = new XMLHttpRequest();
    req.open('POST', withBasePath(credentials ? '/api/wifi/upload' : '/api/books/import'));
    req.responseType = 'json';
    if (credentials) {
      Object.entries(headers(credentials)).forEach(([key, value]) => req.setRequestHeader(key, value));
      req.setRequestHeader('X-Upload-Name', encodeURIComponent(files[0].path.split('/')[0]));
    }
    const abort = () => req.abort();
    if (signal.aborted) {
      reject(signal.reason);
      return;
    }
    signal.addEventListener('abort', abort, { once: true });
    req.onloadend = () => signal.removeEventListener('abort', abort);
    req.upload.onprogress = (e) => {
      if (e.lengthComputable) update(e.loaded / e.total);
    };
    req.onload = () => {
      const payload = req.response;
      const saved = credentials ? null : parseSaveUploadedFilesResponse(payload);
      if (
        payload?.ok &&
        typeof payload.data?.transferId === 'string' &&
        (credentials || saved?.kind === 'saved')
      )
        resolve(payload.data.transferId);
      else
        reject(
          new ApiFailure(
            req.status,
            payload?.error?.message || req.statusText,
            payload?.error?.code,
            payload?.error?.details,
          ),
        );
    };
    req.onerror = () => reject(new ApiFailure(0, ''));
    req.onabort = () => reject(signal.reason);
    req.send(form);
  });
}
