import { withBasePath } from '../../../lib/base-path';
import type { Region } from './adapters/comic-image-region';

export const comicLanguages = ['zh-CN', 'zh-TW', 'ja', 'ko', 'en'] as const;
export type ComicLanguage = typeof comicLanguages[number];

export function translationTarget(source: ComicLanguage, locale: string): ComicLanguage {
  const chinese = locale.startsWith('zh');
  if (chinese) return source.startsWith('zh') ? 'en' : 'zh-CN';
  return source === 'en' ? 'zh-CN' : 'en';
}

const data = { 'zh-CN': 'chi_sim', 'zh-TW': 'chi_tra', ja: 'jpn', ko: 'kor', en: 'eng' };

export async function recognizeComicText(image: HTMLImageElement, region: Region | undefined, source: ComicLanguage, signal: AbortSignal) {
  // Both reader routes render on the server. Keep Tesseract's Node worker out of their standalone traces.
  const ocr = typeof window === 'undefined' ? null : await import('tesseract.js');
  if (!ocr) throw new Error('OCR_BROWSER_REQUIRED');
  const { createWorker, OEM, PSM } = ocr;
  signal.throwIfAborted();
  const area = region ?? { left: 0, right: 1, top: 0, bottom: 1 };
  const x = Math.floor(area.left * image.naturalWidth);
  const y = Math.floor(area.top * image.naturalHeight);
  const width = Math.ceil(area.right * image.naturalWidth) - x;
  const height = Math.ceil(area.bottom * image.naturalHeight) - y;
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const context = canvas.getContext('2d');
  if (!context || !width || !height) throw new Error('COMIC_EMPTY_PAGE');
  context.fillStyle = '#fff';
  context.fillRect(0, 0, width, height);
  context.drawImage(image, x, y, width, height, 0, 0, width, height);
  const vertical = source === 'ja' && height > width;
  const root = new URL(withBasePath('/vendor/reader-ocr/v7'), document.baseURI).href;
  const worker = await createWorker(vertical ? 'jpn_vert' : data[source], OEM.LSTM_ONLY, {
    workerPath: root + '/worker.min.js', langPath: root, corePath: root, workerBlobURL: false,
    // The caller handles rejected jobs, including failed language loads.
    errorHandler: () => undefined
  });
  const cancel = () => { void worker.terminate(); };
  signal.addEventListener('abort', cancel, { once: true });
  try {
    signal.throwIfAborted();
    await worker.setParameters({ tessedit_pageseg_mode: vertical ? PSM.SINGLE_BLOCK_VERT_TEXT : PSM.SINGLE_BLOCK });
    signal.throwIfAborted();
    const result = await worker.recognize(canvas);
    signal.throwIfAborted();
    return result.data.text.trim();
  } finally {
    signal.removeEventListener('abort', cancel);
    await worker.terminate();
    canvas.width = canvas.height = 0;
  }
}

type LocalTranslator = {
  translate: (text: string, options: { signal: AbortSignal }) => Promise<string>;
  destroy: () => void;
};
type TranslationPair = { sourceLanguage: string; targetLanguage: string };
type BrowserTranslation = {
  availability: (pair: TranslationPair) => Promise<string>;
  create: (pair: TranslationPair & { signal: AbortSignal }) => Promise<LocalTranslator>;
};

export async function translateComicText(text: string, from: ComicLanguage, to: ComicLanguage, signal: AbortSignal) {
  if (from === to) return text;
  const api = (window as Window & { Translator?: BrowserTranslation }).Translator;
  const pair = { sourceLanguage: from, targetLanguage: to };
  if (!api || await api.availability(pair) === 'unavailable') return null;
  signal.throwIfAborted();
  const translator = await api.create({ ...pair, signal });
  try {
    return await translator.translate(text, { signal });
  } finally {
    translator.destroy();
  }
}

export function openTranslation(text: string, source: ComicLanguage, target: ComicLanguage) {
  const url = new URL('https://translate.google.com/');
  url.search = new URLSearchParams({ sl: source, tl: target, text, op: 'translate' }).toString();
  window.open(url, '_blank', 'noopener,noreferrer');
}
