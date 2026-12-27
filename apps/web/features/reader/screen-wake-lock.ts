export type ScreenWakeLockSentinel = { release: () => Promise<void>; addEventListener?: (event: 'release', listener: () => void, options?: AddEventListenerOptions) => void };

export type ScreenWakeLockPort = {
  request: (type: 'screen') => Promise<ScreenWakeLockSentinel>;
};

export function readerWakeLockPort(navigatorValue: Navigator): ScreenWakeLockPort | null {
  const candidate = navigatorValue as Navigator & { wakeLock?: ScreenWakeLockPort };
  return typeof candidate.wakeLock?.request === 'function' ? candidate.wakeLock : null;
}

export function createScreenWakeLockController(documentValue: Document, port: ScreenWakeLockPort) {
  let sentinel: ScreenWakeLockSentinel | null = null;
  let stopped = false;
  let acquiring = false;

  const release = async () => {
    const active = sentinel;
    sentinel = null;
    if (active) await active.release().catch(() => undefined);
  };
  const acquire = async () => {
    if (stopped || documentValue.visibilityState !== 'visible' || sentinel || acquiring) return;
    acquiring = true;
    try {
      const next = await port.request('screen').catch(() => null);
      if (!next) return;
      if (stopped || documentValue.visibilityState !== 'visible') {
        await next.release().catch(() => undefined);
        return;
      }
      sentinel = next;
      next.addEventListener?.('release', () => {
        if (sentinel === next) sentinel = null;
      }, { once: true });
    } finally { acquiring = false; }
  };
  const visibilityChanged = () => {
    if (documentValue.visibilityState === 'visible') void acquire();
    else void release();
  };

  return {
    start() {
      stopped = false;
      documentValue.addEventListener('visibilitychange', visibilityChanged);
      void acquire();
    },
    stop() {
      stopped = true;
      documentValue.removeEventListener('visibilitychange', visibilityChanged);
      void release();
    }
  };
}
