import cards from '../../../../../packages/reader-contracts/reader-quote-cards.json';
import { noteExport, type LibraryNote, type ReaderNote } from './notebook';

export async function copyText(value: string) {
  if (navigator.clipboard?.writeText) return navigator.clipboard.writeText(value);
  const field = document.createElement('textarea');
  field.value = value;
  field.style.cssText = 'position:fixed;opacity:0;pointer-events:none';
  (document.querySelector('dialog[open]') ?? document.body).append(field);
  try {
    field.select();
    if (!document.execCommand('copy')) throw new Error('COPY_FAILED');
  } finally { field.remove(); }
}

export function download(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = filename;
  try { link.click(); }
  finally { window.setTimeout(() => URL.revokeObjectURL(url), 1000); }
}

export function exportNotes(notes: (ReaderNote | LibraryNote)[], title: string, markdown: boolean) {
  const type = markdown ? 'text/markdown' : 'text/plain';
  download(new Blob([noteExport(notes, title, markdown)], { type: type + ';charset=UTF-8' }), title + (markdown ? '.md' : '.txt'));
}

export type QuoteImage = { quote: string; title: string; author: string; filename: string };
export type CardOptions = { paper: number | null; size: number; centered: boolean; source: boolean };

export type PagePaper = {
  background: string; color: string; accent: string; image?: string; texture: string; dark: boolean;
};

// Draw the reader's soft photo or paper in logical page units, independently of display density.
function paintPagePaper(ctx: CanvasRenderingContext2D, page: PagePaper, photo: HTMLImageElement | null) {
  const { width, height } = ctx.canvas;
  ctx.save();
  if (photo) {
    const scale = Math.max(width / photo.width, height / photo.height);
    const w = photo.width * scale, h = photo.height * scale;
    ctx.globalAlpha = 0.24;
    ctx.drawImage(photo, (width - w) / 2, (height - h) / 2, w, h);
  } else if (page.texture !== 'none') {
    const { texture } = page;
    const w = 360, h = height * w / width;
    ctx.scale(width / w, width / w);
    ctx.fillStyle = page.dark ? '#fff' : '#38260c';
    if (texture === 'grid' || texture === 'lines' || texture === 'linen') {
      const step = texture === 'linen' ? 5 : 24;
      ctx.globalAlpha = texture === 'linen' ? 0.13 : 0.105;
      if (texture !== 'lines') for (let x = 0; x < w; x += step) ctx.fillRect(x, 0, 1, h);
      ctx.globalAlpha = 0.105;
      for (let y = 0; y < h; y += step) ctx.fillRect(0, y, w, 1);
    } else if (texture === 'paper' || texture === 'dots') {
      const dots = texture === 'dots' ? [[15, 15, 1, 0.24]] : [[7, 9, 0.65, 0.18], [11, 13, 0.6, 0.12], [17, 11, 1, 0.09]];
      for (const [dx, dy, r, alpha] of dots) {
        ctx.globalAlpha = alpha;
        for (let y = dy / 2; y < h; y += dy) for (let x = dx / 2; x < w; x += dx) {
          ctx.beginPath();
          ctx.arc(x, y, r, 0, 2 * Math.PI);
          ctx.fill();
        }
      }
    } else if (['mist', 'dusk', 'aurora'].includes(texture)) {
      const tint = texture === 'mist' ? '#438c86' : texture === 'dusk' ? '#e47b55' : '#5767e5';
      const wash = ctx.createLinearGradient(0, 0, w, h);
      wash.addColorStop(0, tint + '3b');
      wash.addColorStop(0.5, tint + '00');
      wash.addColorStop(1, tint + '3d');
      ctx.fillStyle = wash;
      ctx.fillRect(0, 0, w, h);
      if (texture === 'mist') {
        ctx.fillStyle = tint + '2e';
        for (const [x, y] of [[0.18, 1.205], [0.96, 1.01]]) {
          ctx.beginPath();
          ctx.ellipse(w * x, h * y, w * 0.6, h * 0.4, 0, 0, 2 * Math.PI);
          ctx.fill();
        }
      } else {
        const dusk = texture === 'dusk';
        const x = w * (dusk ? 0.78 : 0.18), y = h * 0.22;
        const glow = ctx.createRadialGradient(x, y, 0, x, y, Math.hypot(Math.max(x, w - x), h - y) * (dusk ? 0.4 : 0.65));
        glow.addColorStop(0, dusk ? '#ffb5447d' : '#1dcfac70');
        glow.addColorStop(1, 'transparent');
        ctx.fillStyle = glow;
        ctx.fillRect(0, 0, w, h);
      }
    }
  }
  ctx.restore();
}

// Use the same raster for preview, download and the platform share sheet.
export function paintQuote(canvas: HTMLCanvasElement, art: HTMLImageElement | null, text: QuoteImage, options: CardOptions, page: PagePaper) {
  // Every render is read back as PNG. Keep the same raster path when switching papers.
  const ctx = canvas.getContext('2d', { willReadFrequently: true });
  if (!ctx) throw new Error('CANVAS_UNAVAILABLE');
  const { width, inset, minHeight } = cards;
  const artHeight = options.paper === null ? 0 : cards.artHeight;
  const theme = options.paper === null
    ? { paper: page.background, ink: page.color, accent: page.accent }
    : cards.papers[options.paper];
  const available = width - 2 * inset;
  const body = options.size + 'px "Shuku Songti", "Songti SC", SimSun, Georgia, serif';
  const title = '500 38px "Songti SC", SimSun, Georgia, serif';
  const caption = '30px system-ui, sans-serif';
  const wrap = (value: string, font: string) => {
    ctx.font = font;
    const lines: string[] = [];
    const segments = new Intl.Segmenter(undefined, { granularity: 'grapheme' });
    for (const paragraph of value.split(/\r?\n/u)) {
      let line = '';
      for (const { segment } of segments.segment(paragraph)) {
        if (line && ctx.measureText(line + segment).width > available && !/^[，。！？；：、）”』》,.!?]/u.test(segment)) {
          const boundary = line.lastIndexOf(' ');
          if (/[\p{Script=Latin}\d]/u.test(segment) && boundary > 0 && /[\p{Script=Latin}\d]$/u.test(line)) {
            lines.push(line.slice(0, boundary));
            line = line.slice(boundary + 1);
          } else {
            lines.push(line);
            line = '';
          }
        }
        line += segment;
      }
      lines.push(line);
    }
    return lines;
  };
  const content = wrap(text.quote, body);
  const book = options.source ? wrap(text.title, title) : [];
  const credits = options.source && text.author ? wrap(text.author, caption) : [];
  const leading = Math.round(options.size * 1.72);
  const group = 118 + content.length * leading + (options.source ? 112 + book.length * 62 + credits.length * 48 : 0);
  canvas.width = width;
  canvas.height = Math.max(minHeight, group + 176 + artHeight);
  ctx.fillStyle = theme.paper;
  ctx.fillRect(0, 0, width, canvas.height);
  const artTop = canvas.height - artHeight;
  if (options.paper === null) {
    paintPagePaper(ctx, page, art);
  } else if (art) {
    ctx.drawImage(art, 0, artHeight * options.paper, width, artHeight, 0, artTop, width, artHeight);
    const fade = ctx.createLinearGradient(0, artTop, 0, artTop + 56);
    fade.addColorStop(0, theme.paper);
    fade.addColorStop(1, theme.paper + '00');
    ctx.fillStyle = fade;
    ctx.fillRect(0, artTop, width, 56);
  }
  const x = options.centered ? width / 2 : inset;
  let y = Math.round((artTop - group) / 2);
  ctx.fillStyle = theme.accent;
  for (const dx of [0, 46]) {
    ctx.save();
    ctx.translate(x + dx - (options.centered ? 42 : 0), y);
    ctx.fill(new Path2D('M38 0Q3 13 0 45C-2 76 38 79 38 53Q37 38 20 37Q21 20 42 8Z'));
    ctx.restore();
  }
  ctx.textAlign = options.centered ? 'center' : 'left';
  ctx.textBaseline = 'middle';
  function draw(lines: string[], font: string, color: string, step: number) {
    if (!ctx) return;
    ctx.font = font;
    ctx.fillStyle = color;
    for (const line of lines) {
      ctx.fillText(line, x, y + step / 2);
      y += step;
    }
  }
  y += 118;
  draw(content, body, theme.ink, leading);
  if (options.source) {
    ctx.fillStyle = theme.accent;
    ctx.fillRect(x - (options.centered ? 36 : 0), y + 50, 72, 4);
    y += 112;
    draw(book, title, theme.ink, 62);
    draw(credits, caption, theme.accent, 48);
  }
}

export function quoteFile(canvas: HTMLCanvasElement, title: string): Promise<File> {
  return new Promise((resolve, reject) => canvas.toBlob((blob) => {
    if (!blob) { reject(new Error('CANVAS_UNAVAILABLE')); return; }
    resolve(new File([blob], title + '.png', { type: 'image/png' }));
  }, 'image/png'));
}
