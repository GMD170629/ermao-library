import type { ReaderSettings } from '../reader-shell';

/** Preserve the original image and its geometry. Filter only page pixels. */
export function comicImageFilter(settings: ReaderSettings, id: string) {
  const filters: string[] = [];
  if (settings.comicWhiteBalance || settings.comicSharpen || settings.comicDescreen) filters.push(`url(#${id})`);
  if (settings.comicBrightness !== 100) filters.push(`brightness(${settings.comicBrightness}%)`);
  if (settings.comicContrast !== 100) filters.push(`contrast(${settings.comicContrast}%)`);
  return filters.join(' ') || 'none';
}

export function ComicImageFilters({ settings, id }: { settings: ReaderSettings; id: string }) {
  return (
    <svg width="0" height="0" className="pointer-events-none absolute" aria-hidden="true">
      <defs>
        <filter id={id} colorInterpolationFilters="sRGB" x="0" y="0" width="100%" height="100%">
          {settings.comicWhiteBalance && <feColorMatrix type="matrix" values="1 0 0 0 0  0 1.03 0 0 0  0 0 1.16 0 0  0 0 0 1 0" />}
          {settings.comicDescreen && <feConvolveMatrix order="3" kernelMatrix="1 2 1 2 4 2 1 2 1" divisor="16" preserveAlpha />}
          {settings.comicSharpen && <feConvolveMatrix order="3" kernelMatrix="0 -1 0 -1 8 -1 0 -1 0" divisor="4" preserveAlpha />}
        </filter>
      </defs>
    </svg>
  );
}
