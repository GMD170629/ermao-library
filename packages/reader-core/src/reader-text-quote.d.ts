interface ReaderTextQuote { selector: string; offset: number; highlight: string; before: string; after: string }
export function readerElementVisible(element: Element): boolean | null;
export function readerVisibleTextStart(doc: Document | null): { selector: string; offset: number; node: Node; block: Element } | null;
export function readerSelectedQuote(doc: Document): ReaderTextQuote | null;
export function readerBookmarkQuote(doc: Document | null): ReaderTextQuote | null;
