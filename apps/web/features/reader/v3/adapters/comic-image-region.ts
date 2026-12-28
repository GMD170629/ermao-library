import type { ComicSlice } from './comic-model';

export type Region = { left: number; top: number; right: number; bottom: number };
const whole = { left: 0, top: 0, right: 1, bottom: 1 };
const detected = new WeakMap<HTMLImageElement, Region>();

/** Keep the first non-blank line, plus one pixel of the downsampled border. See ComicPageRegion in KMP. */
export function detectComicMargins(gray: Uint8Array, width: number, height: number): Region {
  if (width < 1 || height < 1 || gray.length !== width * height) return whole;
  const margin = (length: number, lines: number, start: number, along: number, across: number) => {
    const first = gray[start];
    if (first >= 14 && first <= 241) return 0;
    for (let line = 0, offset = start; line < lines; line++, offset += across) {
      for (let index = 0, cursor = offset; index < length; index++, cursor += along) {
        if (first < 14 ? gray[cursor] >= 14 : gray[cursor] <= 241) return Math.max(0, line - 1);
      }
    }
    return 0;
  };
  const left = margin(height, width, 0, width, 1);
  const right = width - margin(height, width, width - 1, width, -1);
  const top = margin(width, height, 0, 1, width);
  const bottom = height - margin(width, height, gray.length - width, 1, -width);
  return right <= left || bottom <= top ? whole : {
    left: left / width, top: top / height, right: right / width, bottom: bottom / height
  };
}

function samplePage(image: HTMLImageElement) {
  const canvas = image.ownerDocument.createElement('canvas');
  const width = canvas.width = Math.min(512, image.naturalWidth);
  const height = canvas.height = Math.min(512, image.naturalHeight);
  const context = canvas.getContext('2d', { willReadFrequently: true });
  if (!context) return null;
  context.fillStyle = '#fff';
  context.fillRect(0, 0, width, height);
  context.drawImage(image, 0, 0, width, height);
  let data: Uint8ClampedArray;
  try { data = context.getImageData(0, 0, width, height).data; }
  catch { return null; }
  const gray = new Uint8Array(width * height);
  for (let index = 0, byte = 0; index < gray.length; index++, byte += 4) {
    gray[index] = Math.round((data[byte] * 299 + data[byte + 1] * 587 + data[byte + 2] * 114) / 1000);
  }
  return { gray, width, height };
}

function measure(image: HTMLImageElement): Region {
  const cached = detected.get(image);
  if (cached) return cached;
  const sample = samplePage(image);
  const region = sample ? detectComicMargins(sample.gray, sample.width, sample.height) : whole;
  detected.set(image, region);
  return region;
}

export function comicPanels(image: HTMLImageElement, rtl: boolean) {
  const sample = samplePage(image);
  return sample ? detectComicPanels(sample.gray, sample.width, sample.height, rtl) : [whole];
}

/** See ComicPanels.kt and the shared examples in comic-panels-v1.json. */
export function detectComicPanels(gray: Uint8Array, width: number, height: number, rtl: boolean): Region[] {
  if (width < 1 || height < 1 || gray.length !== width * height) return [whole];
  const black = [0, width - 1, gray.length - width, gray.length - 1].filter(i => gray[i] < 14).length >= 3;
  const bands = (start: number, end: number, from: number, to: number, rows: boolean) => {
    const extent = rows ? height : width;
    const gap = Math.max(2, Math.floor(extent / 128));
    const minSpan = Math.max(3, Math.floor(extent / 20));
    const result: [number, number][] = [];
    let first = -1;
    let last = -1;
    for (let line = start; line < end; line++) {
      let ink = 0;
      for (let cross = from; cross < to; cross++) {
        const value = gray[rows ? line * width + cross : cross * width + line];
        if (black ? value >= 14 : value <= 241) ink++;
        if (ink > (to - from) / 100) break;
      }
      if (ink <= (to - from) / 100) continue;
      if (first < 0) first = line;
      if (line - last - 1 >= gap && last - first + 1 >= minSpan) {
        result.push([first, last + 1]);
        first = line;
      }
      last = line;
    }
    if (first < 0) return result;
    if (last - first + 1 < minSpan && result.length) first = result.pop()![0];
    result.push([first, last + 1]);
    return result;
  };
  const panels: Region[] = [];
  function visit(left: number, top: number, right: number, bottom: number) {
    const rows = bands(top, bottom, left, right, true);
    if (rows.length > 1) {
      for (const [y1, y2] of rows) visit(left, y1, right, y2);
      return;
    }
    const [y1, y2] = rows[0] ?? [top, bottom];
    const columns = bands(left, right, y1, y2, false);
    if (columns.length > 1) {
      for (const [x1, x2] of rtl ? columns.reverse() : columns) visit(x1, y1, x2, y2);
      return;
    }
    const [x1, x2] = columns[0] ?? [left, right];
    panels.push({
      left: Math.max(0, x1 - 1) / width, top: Math.max(0, y1 - 1) / height,
      right: Math.min(width, x2 + 1) / width, bottom: Math.min(height, y2 + 1) / height
    });
  }
  visit(0, 0, width, height);
  return panels.length > 1 ? panels : [whole];
}

export function comicSliceRegion(area: Region, side: ComicSlice): Region {
  if (side === 'left') return area.left < 0.5 ? { ...area, right: Math.min(area.right, 0.5) } : { ...whole, right: 0.5 };
  if (side === 'right') return area.right > 0.5 ? { ...area, left: Math.max(area.left, 0.5) } : { ...whole, left: 0.5 };
  return area;
}

/** Keep a single original img so toggling trim and switching halves never needs a second image endpoint. */
export function applyComicRegion(
  slot: HTMLElement, image: HTMLImageElement, trim: boolean, side: ComicSlice, continuous = false, original = false
) {
  if (!image.naturalWidth || !image.naturalHeight) return;
  const { left, top, right, bottom } = comicSliceRegion(trim ? measure(image) : whole, side);
  const width = right - left;
  const height = bottom - top;
  slot.dataset.comicSlice = side;
  if (width === 1 && height === 1) {
    if (slot.dataset.comicRegion) {
      delete slot.dataset.comicRegion;
      Object.assign(slot.style, { aspectRatio: '', containerType: '', overflow: continuous ? 'visible' : 'hidden' });
      Object.assign(image.style, { position: '', clipPath: '', left: '', top: '', transform: '' });
    }
    return;
  }
  const aspect = image.naturalWidth / image.naturalHeight;
  slot.dataset.comicRegion = [left, top, right, bottom].join(',');
  slot.style.overflow = 'hidden';
  if (continuous) slot.style.aspectRatio = String(aspect * width / height);
  else slot.style.containerType = 'size';
  const limits = [`${100 / width}cqw`, `${100 * aspect / height}cqh`];
  if (original) limits.push(`${image.naturalWidth}px`);
  Object.assign(image.style, {
    position: 'absolute', left: '50%', top: '50%', maxWidth: 'none', maxHeight: 'none', height: 'auto',
    width: continuous ? `${100 / width}%` : `min(${limits.join(', ')})`,
    clipPath: `inset(${top * 100}% ${(1 - right) * 100}% ${(1 - bottom) * 100}% ${left * 100}%)`,
    transform: `translate(${-(left + right) * 50}%, ${-(top + bottom) * 50}%)`
  });
}
