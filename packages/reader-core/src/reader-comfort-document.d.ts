export function readerAutoScroll(doc: Document, command: 'start' | 'stop' | 'status', speed: number, horizontal: boolean, rtl: boolean): 'running' | 'idle' | 'paused' | 'boundary';
export function readerIllustration(doc: Document, x: number, y: number): string;
