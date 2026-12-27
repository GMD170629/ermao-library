import { AlignCenter, AlignLeft, Check, Download, Share2 } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import cards from '../../../../../packages/reader-contracts/reader-quote-cards.json';
import { useI18n } from '@/i18n/provider';
import { withBasePath } from '@/lib/base-path';
import { download, paintQuote, quoteFile, type CardOptions, type PagePaper, type QuoteImage } from '../v3/note-sharing';
import { ReaderActionSheet } from './reader-action-sheet';
import { readerAction } from './reader-lookup';
import { PaperLayer } from './reader-style-library';

const artUrl = withBasePath('/images/reader-quote-art-v1.jpg');

function QuotePreview({ page, text, options, rendered }: {
  page: PagePaper; text: QuoteImage; options: CardOptions; rendered: (file: File | null) => void;
}) {
  const { t } = useI18n();
  const canvas = useRef<HTMLCanvasElement>(null);
  const filename = options.source ? text.filename : t('书摘图片');
  useEffect(() => {
    const target = canvas.current;
    if (!target) return;
    let live = true;
    const src = options.paper === null ? page.image : artUrl;
    const art = src ? new Image() : null;
    if (art && src) art.src = src;
    void (art?.decode() ?? Promise.resolve()).then(async () => {
      if (!live) return;
      paintQuote(target, art, text, options, page);
      const file = await quoteFile(target, filename);
      if (live) rendered(file);
    }).catch(() => { if (live) rendered(null); });
    return () => { live = false; };
  }, [options, text, rendered, filename, page]);

  return <div data-pwa-scroll="true" className="min-h-40 overflow-y-auto sm:landscape:flex-1 overscroll-contain rounded-xl bg-current/5 p-3">
    <canvas ref={canvas} role="img" aria-label={t('书摘预览') + ' · ' + text.quote}
      className="mx-auto block h-auto w-full rounded-sm shadow-md"
      style={{ maxWidth: 'min(360px, max(160px, calc((93dvh - var(--quote-controls, 344px)) * 0.8)))' }}/>
  </div>;
}

export function QuoteDesigner({ page, text, close, parent }: { parent?: string; page: PagePaper; text: QuoteImage; close: () => void }) {
  const { t } = useI18n();
  const body = useRef<HTMLDivElement>(null);
  const [options, set] = useState<CardOptions>({ paper: null, size: cards.sizes[1], centered: false, source: true });
  const [file, ready] = useState<File | null>();
  const [error, report] = useState('');
  const [sharing, setSharing] = useState(false);
  const papers = [
    { name: t('当前'), index: null },
    ...[t('山岚'), t('落霞'), t('星夜'), t('秋枝')].map((name, index) => ({ name, index }))
  ];
  const sizes = [t('小'), t('中'), t('大')];
  const canShare = typeof navigator.share === 'function' && typeof navigator.canShare === 'function'
    && (!file || navigator.canShare({ files: [file] }));
  function update(change: Partial<CardOptions>) {
    ready(undefined);
    report('');
    set({ ...options, ...change });
  }
  async function share() {
    if (!file || sharing) return;
    setSharing(true);
    report('');
    try { await navigator.share({ files: [file] }); }
    catch (reason) {
      if (body.current && !(reason instanceof DOMException && reason.name === 'AbortError')) {
        report(t('分享失败，请重试或保存图片'));
      }
    } finally { if (body.current) setSharing(false); }
  }
  const option = (on: boolean) => readerAction + ' !px-1.5 ' + (on ? 'shuku-reader-accent-selected font-semibold' : '');
  return <ReaderActionSheet kind="quote" title={t('书摘图片')} parent={parent} close={close}>
    <div ref={body} data-pwa-scroll="true" className="flex min-h-0 flex-col overflow-auto overscroll-contain p-4">
      <div className="flex min-h-0 flex-col gap-2 sm:landscape:flex-row sm:landscape:gap-4 sm:landscape:[--quote-controls:104px]">
        {file === null ? <div className="py-4 text-center text-sm" role="alert">{t('图片生成失败，请重试')}
          <button className={readerAction} onClick={() => update({})}>{t('重试')}</button>
        </div> : <QuotePreview page={page} text={text} options={options} rendered={ready}/>}
        <div data-pwa-scroll="true" className="flex shrink-0 flex-col justify-center gap-2 sm:landscape:w-[50%] sm:landscape:overflow-y-auto sm:landscape:justify-start sm:landscape:self-center sm:landscape:max-h-[calc(93dvh-92px)]">
          <div role="group" aria-label={t('背景')} className="grid grid-cols-5 gap-2">
            {papers.map(({ name, index }) => <button key={name} type="button" aria-pressed={options.paper === index}
              className="flex flex-col items-center gap-1 rounded-lg py-1 text-xs" onClick={() => update({ paper: index })}>
              <span className="relative flex aspect-[2.14] w-full items-center justify-center overflow-hidden rounded-md border border-current/10"
                style={{ backgroundColor: page.background, outline: options.paper === index ? '2px solid currentColor' : '', outlineOffset: 1 }}>
                {index === null ? <>
                  <PaperLayer {...page}/>
                  <span className="relative font-serif" aria-hidden="true" style={{ color: page.color }}>Aa</span>
                </> : <span className="absolute inset-0" style={{ backgroundImage: 'url("' + artUrl + '")',
                  backgroundPosition: 'center ' + index * 100 / (cards.papers.length - 1) + '%',
                  backgroundSize: '100% ' + cards.papers.length * 100 + '%' }}/>}
                {options.paper === index && <Check size={16} className="absolute bottom-1 right-1 rounded-full bg-black/70 p-0.5 text-white"/>}
              </span>{name}
            </button>)}
          </div>
          <div className="flex flex-wrap items-center justify-between gap-x-1">
            <div role="group" aria-label={t('字号')} className="flex rounded-xl bg-current/5">
              {cards.sizes.map((size, index) => <button key={size} type="button" aria-label={sizes[index]} title={sizes[index]}
                aria-pressed={options.size === size} className={option(options.size === size)} onClick={() => update({ size })}>
                <span style={{ fontSize: 13 + index * 3 }}>A</span></button>)}
            </div>
            <button type="button" className={option(options.centered)} aria-label={t('居中')} title={t('居中')}
              aria-pressed={options.centered} onClick={() => update({ centered: !options.centered })}>
              {options.centered ? <AlignCenter size={19}/> : <AlignLeft size={19}/>}
            </button>
            <label className="flex min-h-11 cursor-pointer items-center gap-1.5 text-sm">
              <input type="checkbox" className="size-4 accent-[var(--shuku-reader-accent)]" checked={options.source} onChange={(e) => update({ source: e.target.checked })}/>{t('显示出处')}
            </label>
          </div>
          {error && <p role="alert" className="text-sm">{error}</p>}
          <div className="reader-action-row">
            <button type="button"
              disabled={!file || sharing} onClick={() => {
                if (!file) return;
                try { download(file, file.name); } catch { report(t('图片保存失败，请重试')); }
              }}><Download/>{t('保存图片')}</button>
            {canShare && <button type="button" disabled={!file || sharing}
              onClick={() => void share()}><Share2/>{t('分享图片')}</button>}
          </div>
        </div>
      </div>
    </div>
  </ReaderActionSheet>;
}
