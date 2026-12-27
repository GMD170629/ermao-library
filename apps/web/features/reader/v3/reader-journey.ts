import type { ReaderPositionReport } from '@shuku/reader-core';

export type ReaderJump = 'jump' | 'chapter' | 'seek' | 'consult' | 'return' | 'remote';
export type ReaderVisit = Readonly<{
  origin: ReaderPositionReport | null;
  recovery: boolean;
  excerpt?: string;
  quickReturn: { position: ReaderPositionReport } | null;
  pending: boolean;
}>;

/** One instance per open publication. Never derive a destination from a display percentage. */
export class ReaderJourney {
  private snapshot: ReaderVisit = { origin: null, quickReturn: null, recovery: false, pending: false };
  private readonly listeners = new Set<() => void>();
  private hold: boolean;
  private sequence: { origin: ReaderPositionReport; lastJump: number } | null = null;
  private closed = false;

  constructor(openingNote = false) {
    // The initial page can report a location before the requested annotation is available.
    this.hold = openingNote;
  }

  get state() { return this.snapshot; }
  get writable() { return !this.closed && !this.hold && !this.snapshot.pending && !this.snapshot.origin; }
  getSnapshot = () => this.snapshot;
  subscribe = (notify: () => void) => {
    this.listeners.add(notify);
    return () => { this.listeners.delete(notify); };
  };

  private update(change: Partial<ReaderVisit>) {
    this.snapshot = { ...this.snapshot, ...change };
    this.listeners.forEach((listener) => listener());
  }

  restoreFailed = (origin: ReaderPositionReport, excerpt?: string) => {
    this.sequence = null;
    this.update({ origin, excerpt, recovery: true, quickReturn: null });
  };

  userMoved = () => { if (!this.snapshot.pending) { this.hold = false; this.sequence = null; } };

  dismissReturn = (offer: ReaderVisit['quickReturn']) => {
    if (offer && this.snapshot.quickReturn === offer) this.update({ quickReturn: null });
  };

  async move(
    kind: ReaderJump, from: ReaderPositionReport | null,
    navigate: (target?: ReaderPositionReport) => Promise<boolean>
  ) {
    if (this.closed || this.snapshot.pending) return false;
    const prior = this.snapshot;
    if (kind === 'return' && !prior.origin) return false;
    if (!from && kind === 'consult') return false;
    if (prior.origin && kind === 'remote') return false;
    this.update({ pending: true, origin: prior.origin ?? (kind === 'consult' ? from : null) });
    let accepted = false;
    try {
      accepted = await navigate(kind === 'return' ? prior.origin ?? undefined : undefined);
      if (this.closed || !accepted) return false;
      this.hold = kind === 'return' || kind === 'remote';
      let quickReturn: ReaderVisit['quickReturn'] = null;
      if (from && !prior.origin && (kind === 'chapter' || kind === 'seek')) {
        const now = performance.now();
        const previous = this.sequence && now - this.sequence.lastJump < 4000 ? this.sequence.origin : null;
        this.sequence = { origin: previous ?? from, lastJump: now };
        if (previous || kind === 'seek') quickReturn = { position: this.sequence.origin };
      } else this.sequence = null;
      this.update(kind === 'return'
        ? { pending: false, origin: null, recovery: false, excerpt: undefined, quickReturn: null }
        : { pending: false, quickReturn });
      return true;
    } finally {
      if (!this.closed && !accepted) {
        this.hold = true;
        this.update({ ...prior, quickReturn: null, recovery: prior.recovery || kind === 'return' });
      }
    }
  }

  commit(position: ReaderPositionReport | null) {
    const { origin, pending } = this.snapshot;
    if (this.closed || !origin || pending || !position) return null;
    this.hold = false;
    this.update({ origin: null, recovery: false, excerpt: undefined });
    return position;
  }

  open() { this.closed = false; }
  close() { this.closed = true; this.sequence = null; }
}
