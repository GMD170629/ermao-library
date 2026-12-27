import type { ReaderPreferences } from './types';

type Epub = ReaderPreferences['epub'];
export function markReaderParagraphs(document: Document, typography: Epub['typography'], optimization: Epub['optimization']): void;
export function readerTextStyle(epub: Epub, surface: {
  link?: string;
  fontStack?: string;
}): string;

export function readerPaperPattern(texture: string, dark: boolean): { image: string; size: string };
