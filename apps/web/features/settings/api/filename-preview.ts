import { withBasePath } from '../../../lib/base-path';

export type FilenamePreview =
  | { status: 'invalid' | 'unmatched' }
  | { status: 'matched'; title: string | null; subtitle: string | null; publisher: string | null; year: string | null };

function text(value: unknown): string | null {
  if (value === null || typeof value === 'string') return value;
  throw new Error('INVALID_FILENAME_PREVIEW');
}

export async function previewFilename(template: string, name: string, directory: boolean, signal: AbortSignal): Promise<FilenamePreview> {
  const response = await fetch(withBasePath('/api/libraries/filename-preview'), {
    method: 'POST', signal, headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ template, name, directory })
  });
  const envelope: unknown = await response.json();
  if (!response.ok || !envelope || typeof envelope !== 'object' || !('ok' in envelope) ||
      envelope.ok !== true || !('data' in envelope) || !envelope.data || typeof envelope.data !== 'object') {
    throw new Error('INVALID_FILENAME_PREVIEW');
  }
  const data = envelope.data as Record<string, unknown>;
  if (data.status === 'unmatched' || data.status === 'invalid') return { status: data.status };
  if (data.status !== 'matched') throw new Error('INVALID_FILENAME_PREVIEW');
  return { status: data.status, title: text(data.title), subtitle: text(data.subtitle), publisher: text(data.publisher), year: text(data.year) };
}
