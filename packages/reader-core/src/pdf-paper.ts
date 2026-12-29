import { READER_PDF_PAPER } from './reader-navigation-policy.generated';
import type { ReaderPreferences, ReaderTheme } from './types';

type Paper = ReaderPreferences['pdf']['paper'];

export function effectivePdfPaper(paper: Paper, theme: ReaderTheme): Exclude<Paper, 'auto'> {
  if (paper !== 'auto') return paper;
  return theme === 'night' || theme === 'black' ? 'dark' : 'original';
}

function inkTable(mode: 'warm' | 'dark') {
  const { ink, paper } = READER_PDF_PAPER[mode];
  const table = new Uint8Array(256 * 3);
  for (let tone = 0; tone < 256; tone++) {
    for (const i of [0, 1, 2] as const) {
      table[tone * 3 + i] = Math.round((ink[i] * (255 - tone) + paper[i] * tone) / 255);
    }
  }
  return table;
}

const tables = { warm: inkTable('warm'), dark: inkTable('dark') };

/** Modify only the painted pixels. The source, selectable text and original margin sample stay intact. */
export function applyPdfPaperRgba(pixels: Uint8ClampedArray, paper: Paper, preserveColors: boolean): void {
  if (paper === 'original' || paper === 'auto') return;
  const table = tables[paper];
  const { neutralChroma, fullChroma } = READER_PDF_PAPER;
  const range = fullChroma - neutralChroma;
  for (let i = 0; i + 3 < pixels.length; i += 4) {
    const r = pixels[i], g = pixels[i + 1], b = pixels[i + 2];
    const chroma = preserveColors ? Math.max(r, g, b) - Math.min(r, g, b) : 0;
    if (chroma >= fullChroma) continue;
    const offset = ((77 * r + 150 * g + 29 * b + 128) >>> 8) * 3;
    if (chroma <= neutralChroma) {
      pixels[i] = table[offset];
      pixels[i + 1] = table[offset + 1];
      pixels[i + 2] = table[offset + 2];
    } else {
      const weight = chroma - neutralChroma;
      for (let c = 0; c < 3; c++) {
        pixels[i + c] = Math.round((pixels[i + c] * weight + table[offset + c] * (range - weight)) / range);
      }
    }
  }
}
