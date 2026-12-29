import type { Page } from '@playwright/test';
import type { NoteChange } from '../../features/reader/v3/notebook';
import { READER_SAFETY_BUDGETS } from '@shuku/reader-core';
import { adminSession } from './admin-session';

/** Chromium prints real selectable text and a large white margin on each physical page. */
export async function pdfSample(page: Page) {
  await page.setContent(`<style>
    @page { size: 600px 800px; margin: 0 }
    body { margin: 0; font: 18px/1.5 sans-serif }
    article { box-sizing: border-box; height: 800px; padding: 80px 120px; break-after: page }
    section { border: 1px solid; padding: 16px; height: 580px }
  </style>` + [1, 2, 3, 4].map(n =>
    `<article><section><h3>Chapter ${n}</h3><p>Sample page ${n}. This page has wide margins. Test selection, bookmarks and navigation.</p><p>Keep the text aligned with the same place on the page on phones and tablets.</p></section></article>`
  ).join(''));
  return page.pdf({ preferCSSPageSize: true });
}

/**
 * Short covers, tall text, a grayscale raster and a colored chart. Keep page 81's
 * content in a separate range so a real pdf.js read can fail independently.
 */
export function mixedPdfSample(imageOnlyPage?: number, columns = false) {
  const count = 96;
  const deferredPage = 81;
  const chunk = READER_SAFETY_BUDGETS.pdfRangeChunkBytes;
  const deferredByte = 4 * chunk + 1024;
  const offsets: number[] = [0];
  let pdf = '%PDF-1.4\n';
  function object(id: number, content: string) {
    offsets[id] = pdf.length;
    pdf += id + ' 0 obj\n' + content + '\nendobj\n';
  }
  const pages = Array.from({ length: count }, (_, i) => i + 1);
  object(1, '<< /Type /Catalog /Pages 2 0 R >>');
  object(2, '<< /Type /Pages /Count ' + count + ' /Kids [' + pages.map(n => n + 4 + ' 0 R').join(' ') + '] >>');
  object(3, '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>');
  const scan = '0000ffff0000ffff'.repeat(4) + '>';
  object(4, '<< /Type /XObject /Subtype /Image /Width 8 /Height 4 /ColorSpace /DeviceGray /BitsPerComponent 8 ' +
    '/Filter /ASCIIHexDecode /Length ' + scan.length + ' >>\nstream\n' + scan + '\nendstream');
  const streams: string[] = [];
  for (const n of pages) {
    const height = columns ? 900 : n === 1 || n === count ? 160 : n % 3 === 0 ? 340 : n % 3 === 1 ? 1200 : 900;
    object(n + 4, '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 ' + height + '] ' +
      '/Resources << /Font << /F1 3 0 R >> /XObject << /Scan 4 0 R >> >> /Contents ' + (n + count + 4) + ' 0 R >>');
    const baseline = height - 140;
    const body = [
      'BT /F1 22 Tf 36 ' + (height - 50) + ' Td (Chapter ' + n + ') Tj ET',
      'q 80 0 0 40 40 ' + baseline + ' cm /Scan Do Q',
      'q 0.1 0.5 0.9 rg 155 ' + baseline + ' 90 40 re f Q',
      'q 0.96 0.94 0.92 rg 266 ' + baseline + ' 98 40 re f Q',
      'BT /F1 12 Tf 276 ' + (baseline + 8) + ' Td (Paper) Tj ET'
    ];
    for (let y = baseline - 42; y > 32; y -= 32) {
      body.push('BT /F1 14 Tf 40 ' + y + ' Td (Reading line ' + (baseline - y) + ' on page ' + n + '.) Tj ET');
    }
    streams[n] = columns ? [
      body[0],
      ...['First.', 'Third.', 'Second.', 'Fourth.'].map((word, i) =>
        'BT /F1 16 Tf ' + (i % 2 ? 254 : 36) + ' ' + (i < 2 ? 720 : 648) + ' Td (' + word + ') Tj ET'),
      'BT /F1 12 Tf 180 20 Td (Page ' + n + ') Tj ET'
    ].join('\n') : body.filter((line) => n !== imageOnlyPage || !line.startsWith('BT ')).join('\n');
  }
  function writeStream(n: number) {
    object(n + count + 4, '<< /Length ' + streams[n].length + ' >>\nstream\n' + streams[n] + '\nendstream');
  }
  for (const n of pages) if (n !== deferredPage) writeStream(n);
  pdf = pdf.padEnd(deferredByte, ' ');
  writeStream(deferredPage);
  pdf = pdf.padEnd(8 * chunk, ' ');
  const xref = pdf.length;
  pdf += 'xref\n0 ' + offsets.length + '\n0000000000 65535 f \n';
  for (const offset of offsets.slice(1)) pdf += String(offset).padStart(10, '0') + ' 00000 n \n';
  pdf += 'trailer\n<< /Root 1 0 R /Size ' + offsets.length + ' >>\nstartxref\n' + xref + '\n%%EOF\n';
  return { bytes: Buffer.from(pdf, 'ascii'), count, deferredByte, deferredPage };
}

export async function installPdfReader(
  page: Page, bytes: Buffer, savedPage: number | null | 'new' | 'cleared' = 2, locale = 'zh-CN', outline = true,
  pageCount = 4
) {
  await adminSession(page, locale);
  // Manual completion deletes the progress snapshot while keeping the displayed status.
  const complete = savedPage === 'cleared';
  const resource = {
    id: 'pdf-resource', bookId: 'pdf-book', title: 'Handbook', format: 'PDF', readerType: 'pdf',
    pageCount, chapterCount: outline ? 2 : 0, sortOrder: 0, progress: complete ? 100 : 0, resourceCompleted: complete
  };
  const position = {
    locator: { href: 'publication.pdf', type: 'application/pdf', locations: { position: 2, progression: 0 } },
    presentation: { displayPercent: 100 / (pageCount - 1), totalProgression: 1 / (pageCount - 1), currentHref: 'publication.pdf',
      chapter: null, page: { number: 2, total: pageCount }, playback: null }
  };
  let snapshot = savedPage === 'new' || complete ? null : {
    schemaVersion: 5, revision: 1, clientId: 'android-test', mutationId: '5b736a29-dd65-4394-8ed4-88f00e988712',
    capturedAtEpochMillis: Date.now() - 1000, receivedAtEpochMillis: Date.now(),
    position: { ...position, locator: { ...position.locator, locations: savedPage === null
      ? { progression: 0 } : { progression: 0, position: savedPage } } }
  };
  const state = {
    bookmarks: [{ id: 'pdf:position:1', label: 'Field notes', createdAt: '2026-09-01T00:00:00Z', position }],
    assetRevision: '"pdf-original-v1"',
    assetRequests: [] as string[],
    ranges: [] as [number, number][],
    failNextRangeAt: null as number | null,
    bookmarkWrites: 0,
    modifiedMillis: 123456,
    noteChanges: [] as NoteChange[],
    writes: [] as unknown[]
  };
  await page.route('**/api/reader/v5/resources/pdf-resource/**', async route => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    const reply = (data: unknown) => route.fulfill({ json: { ok: true, data } });
    if (path.endsWith('/bootstrap')) return reply({
      schemaVersion: 5, userId: 'user', readerType: 'pdf', sourceFormat: 'pdf',
      book: { id: resource.bookId, title: resource.title }, resource, availableResources: [resource],
      resourceUrl: '/api/reader/v5/resources/pdf-resource/publication',
      assets: [{ id: 'pdf-original', role: 'PRIMARY', resourceId: resource.id, sourceNodeId: 'source',
        title: resource.title, mimeType: 'application/pdf', sizeBytes: bytes.length, url: '/api/assets/pdf-original' }],
      units: outline ? [{ id: 'a', index: 0, title: 'Introduction', href: '#page=1' },
        { id: 'b', index: 1, title: 'Reference Notes', href: '#page=4' }] : [],
      capabilities: { canGoNext: true, canGoPrevious: true, canJumpToProgress: true,
        canJumpToIndex: true, canZoom: true, canSelectText: true, supportsPagination: true },
      progressSnapshot: snapshot, progressPercent: snapshot?.position.presentation.displayPercent ?? resource.progress
    });
    if (path.endsWith('/annotations')) {
      if (request.method() === 'PUT') {
        const change: NoteChange = { ...request.postDataJSON(), revision: state.noteChanges.length + 1 };
        state.noteChanges.push(change);
        return reply({ items: [change] });
      }
      const after = Number(new URL(request.url()).searchParams.get('after'));
      return reply({ items: state.noteChanges.filter(item => item.revision > after) });
    }
    if (path.endsWith('/bookmarks')) {
      if (request.method() === 'PUT') {
        state.bookmarkWrites++;
        state.bookmarks = request.postDataJSON().bookmarks;
      }
      return reply({ bookmarks: state.bookmarks });
    }
    if (path.endsWith('/progress')) {
      if (request.method() === 'GET') return reply({ schemaVersion: 5, progressSnapshot: snapshot });
      const body = request.postDataJSON();
      state.writes.push(body);
      const revision = (snapshot?.revision ?? 0) + 1;
      snapshot = { ...snapshot, ...body, revision, receivedAtEpochMillis: Date.now() };
      return reply({ acceptedMutationId: body.mutationId, acceptedRevision: revision, currentSnapshot: snapshot });
    }
    return route.fallback();
  });
  await page.route('**/api/assets/pdf-original', async route => {
    const request = route.request();
    state.assetRequests.push(request.method());
    const headers = { 'Content-Type': 'application/pdf', 'Accept-Ranges': 'bytes',
      'Content-Length': String(bytes.length), ETag: state.assetRevision,
      'X-Asset-Version': bytes.length + ':' + state.modifiedMillis };
    if (request.method() === 'HEAD') return route.fulfill({ headers });
    const range = /^bytes=(\d+)-(\d+)$/.exec(request.headers().range ?? '');
    if (!range) return route.fulfill({ status: 416 });
    const start = Number(range[1]);
    const end = Number(range[2]);
    state.ranges.push([start, end]);
    if (state.failNextRangeAt !== null && start <= state.failNextRangeAt && end >= state.failNextRangeAt) {
      state.failNextRangeAt = null;
      return route.abort('failed');
    }
    return route.fulfill({ status: 206, headers: {
      ...headers, 'Content-Range': `bytes ${start}-${end}/${bytes.length}`, 'Content-Length': String(end - start + 1)
    }, body: bytes.subarray(start, end + 1) });
  });
  return state;
}
