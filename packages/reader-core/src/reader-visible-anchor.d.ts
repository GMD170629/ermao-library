interface ReaderAnchorElement { node: Element; index: number }
export function readerAnchorElements(document: Document, fragments: readonly string[]): ReaderAnchorElement[];
export function visibleReaderAnchor(document: Document, items: ReaderAnchorElement[], requested?: string): number;
export function readerLocatorAnchorExists(document: Document | null | undefined, fragments: readonly string[], selector: unknown): boolean;
