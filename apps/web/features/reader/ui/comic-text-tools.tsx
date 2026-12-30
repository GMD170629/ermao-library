'use client';

import { ArrowRight, Copy, ExternalLink, Languages, ScanText, X } from 'lucide-react';

import { useEffect, useRef, useState, type PointerEvent } from 'react';
import { Select } from '../../../components/ui/select';
import { ComicAuxiliaryImage } from './comic-auxiliary-image';
import type { ComicRequest } from '../v3/comic-request';
import { useI18n } from '../../../i18n/provider';
import type { Region } from '../v3/adapters/comic-image-region';
import { comicLanguages, openTranslation, recognizeComicText, translateComicText, translationTarget,
  type ComicLanguage } from '../v3/comic-text';

type Selection = { image: () => HTMLImageElement | null; area?: Region; clear: () => void; selected?: never }
  | { selected: string; image?: never; area?: never; clear?: never };

function pagePoint(event: PointerEvent<HTMLElement>) {
  const bounds = event.currentTarget.getBoundingClientRect();
  const bounded = (value: number) => Math.min(1, Math.max(0, value));
  return { x: bounded((event.clientX - bounds.left) / bounds.width), y: bounded((event.clientY - bounds.top) / bounds.height) };
}

/** Both readers map the pointer into the exact bitmap passed to the on-device recognizer. */
export function PageTextTools({ src, pageName, request }: { src: string; pageName: string; request?: ComicRequest }) {
  const content = useRef<HTMLDivElement>(null);
  const start = useRef<{ x: number; y: number; id: number } | null>(null);
  const [area, setArea] = useState<Region>();
  const [draft, setDraft] = useState<Region>();
  const selection = draft ?? area;
  function dragRegion(event: PointerEvent<HTMLElement>) {
    const a = start.current;
    if (!a || a.id !== event.pointerId) return;
    const b = pagePoint(event);
    if (a.x === b.x || a.y === b.y) return;
    return { left: Math.min(a.x, b.x), top: Math.min(a.y, b.y), right: Math.max(a.x, b.x), bottom: Math.max(a.y, b.y) };
  }
  return <div ref={content} className="space-y-3">
    <div className="reader-setting-group mx-auto max-w-xl p-2">
      <div className="relative mx-auto w-fit touch-none cursor-crosshair select-none"
        onPointerDown={(event) => {
          if (!event.isPrimary) return;
          event.currentTarget.setPointerCapture(event.pointerId);
          start.current = { ...pagePoint(event), id: event.pointerId };
        }}
        onPointerMove={event => {
          if (start.current?.id === event.pointerId) setDraft(dragRegion(event));
        }}
        onPointerUp={event => {
          const region = dragRegion(event);
          if (region) setArea(region);
        }}
        onLostPointerCapture={event => {
          if (start.current?.id !== event.pointerId) return;
          start.current = null;
          setDraft(undefined);
        }}>
        <ComicAuxiliaryImage request={request} src={src} alt={pageName} unoptimized width={1024} height={1440} draggable={false}
          className="pointer-events-none block h-auto max-h-[40dvh] w-auto max-w-full" />
        {selection ? <div data-comic-selection="" className="pointer-events-none absolute border-2 border-amber-500 bg-amber-400/15"
          style={{ left: selection.left * 100 + '%', top: selection.top * 100 + '%', width: (selection.right - selection.left) * 100 + '%', height: (selection.bottom - selection.top) * 100 + '%' }} /> : null}
      </div>
    </div>
    <PageTextActions area={area} clear={() => setArea(undefined)}
      image={() => content.current?.querySelector('img') ?? null} />
  </div>;
}

export function PageTextActions(input: Selection) {
  const { locale } = useI18n();
  const [source, setSource] = useState<ComicLanguage>(() => {
    if (input.selected) {
      if (/[\u3040-\u30ff]/.test(input.selected)) return 'ja';
      if (/[\uac00-\ud7af]/.test(input.selected)) return 'ko';
      if (/\p{Script=Han}/u.test(input.selected)) return 'zh-CN';
      if (/[a-z]/i.test(input.selected)) return 'en';
    }
    return locale.startsWith('zh') ? 'zh-CN' : 'en';
  });
  const [target, setTarget] = useState(() => translationTarget(source, locale));
  return <SelectionText key={input.area ? JSON.stringify(input.area) : 'page'} {...input} source={source} target={target}
    setSource={setSource} setTarget={setTarget} />;
}

function SelectionText({ image, area, clear, selected, source, target, setSource, setTarget }: Selection & {
  source: ComicLanguage; target: ComicLanguage;
  setSource: (tag: ComicLanguage) => void; setTarget: (tag: ComicLanguage) => void;
}) {
  const { t, locale } = useI18n();
  const [read, setRead] = useState(selected !== undefined);
  const [text, setText] = useState(selected ?? '');
  const [translated, setTranslated] = useState('');
  const [fallback, setFallback] = useState(false);
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState('');
  const active = useRef<AbortController | null>(null);
  const names = { 'zh-CN': t('简体中文'), 'zh-TW': t('繁体中文'), ja: t('日语'), ko: t('韩语'), en: t('英语') };
  const options = comicLanguages.map(value => ({ value, label: names[value], translate: false }));
  const trigger = 'shuku-reader-accent-text justify-center gap-1 border-0 px-1 text-sm';

  useEffect(() => () => active.current?.abort(), []);
  function edit(value: string) {
    setText(value);
    setTranslated('');
    setNote('');
    setFallback(false);
  }
  async function run(action: 'read' | 'translate' | 'copy', value = text) {
    active.current?.abort();
    const controller = active.current = new AbortController();
    const { signal } = controller;
    setBusy(true);
    try {
      if (action === 'read') {
        const page = image?.();
        if (!page?.naturalWidth) throw new Error('COMIC_EMPTY_PAGE');
        setNote(t('正在识别文字…'));
        const result = await recognizeComicText(page, area, source, signal);
        if (signal.aborted) return;
        setRead(true);
        edit(result);
        if (!result) setNote(t('没有识别到文字，请调整选框或原文语言。'));
      } else if (action === 'copy') {
        await navigator.clipboard.writeText(value);
        if (!signal.aborted) setNote(t('已复制文字'));
      } else {
        setNote(t('正在翻译，首次使用可能需要下载语言包。'));
        const result = await translateComicText(value, source, target, signal);
        if (signal.aborted) return;
        setNote('');
        setTranslated(result ?? '');
        setFallback(!result);
      }
    } catch {
      if (signal.aborted) return;
      if (action === 'translate') { setFallback(true); setNote(''); }
      else if (action === 'copy') setNote(t('无法访问剪贴板，请选中文字后复制。'));
      else setNote(t('文字识别失败，请检查语言包或重新框选。'));
    } finally {
      if (!signal.aborted) setBusy(false);
    }
  }

  const recognize = area ? t('识别选区') : t('识别整页');
  const hasText = Boolean(text.trim());
  const textLabel = image ? t('识别结果') : t('选中的文字');
  return <fieldset disabled={busy} className="mx-auto min-w-0 max-w-xl space-y-3" data-comic-text="">
    {!read && <div className="flex min-h-11 items-center justify-center">
      {area ? <div className="reader-action-row"><button onClick={clear}><X/>{t('清除选区')}</button></div>
        : <p className="text-center text-sm opacity-75">{t('在图片上框选文字，或直接识别整页。')}</p>}
    </div>}
    <div className="reader-setting-group flex items-center gap-2 p-2 text-center">
      <div className="min-w-0 flex-1">
        <span className="text-xs opacity-70">{t('原文语言')}</span>
        <Select<ComicLanguage> className="w-full" triggerClassName={trigger} tone="reader" size="sm" menuWidth={160}
          options={options} value={source} ariaLabel={t('原文语言')} onChange={next => {
          setRead(selected !== undefined);
          setSource(next);
          setTarget(translationTarget(next, locale));
          edit(selected !== undefined ? text : '');
        }}/>
      </div>
      <ArrowRight aria-hidden size={18} className="opacity-60"/>
      <div className="min-w-0 flex-1">
        <span className="text-xs opacity-70">{t('译文语言')}</span>
        <Select<ComicLanguage> className="w-full" triggerClassName={trigger} tone="reader" size="sm" menuWidth={160}
          options={options} value={target} ariaLabel={t('译文语言')} onChange={next => {
          setTarget(next);
          edit(text);
        }}/>
      </div>
    </div>
    {read && <label className="reader-setting-group block p-3">
      <span className="text-xs opacity-70">{textLabel}</span>
      <textarea value={text} className="mt-1 block w-full bg-transparent text-base"
        rows={3} aria-label={textLabel} onChange={event => edit(event.target.value)} />
    </label>}
    {read && <div className="reader-action-row">
      {area && <button onClick={clear}><X/>{t('清除选区')}</button>}
      {image && hasText && <button onClick={() => run('read')}><ScanText/>{recognize}</button>}
      <button disabled={!hasText} onClick={() => run('copy')}><Copy/>{t('复制文字')}</button>
    </div>}
    <button disabled={!image && !hasText} className="shuku-reader-accent-solid flex min-h-12 w-full items-center justify-center gap-2 rounded-xl font-medium disabled:opacity-50"
      onClick={() => run(hasText ? 'translate' : 'read')}>
      {!image || hasText ? <><Languages size={18}/>{t('翻译')}</> : <><ScanText size={18}/>{recognize}</>}
    </button>
    {translated && <div className="reader-setting-group space-y-2 p-3">
      <p className="select-text whitespace-pre-wrap break-words" lang={target}>{translated}</p>
      <div className="reader-action-row"><button onClick={() => run('copy', translated)}><Copy/>{t('复制译文')}</button></div>
    </div>}
    {fallback && <>
      <p className="text-sm">{t('本机暂时无法翻译。使用 Google 翻译会在浏览器中打开并发送上方文字。')}</p>
      <div className="reader-action-row"><button onClick={() => openTranslation(text, source, target)}><ExternalLink/>{t('用 Google 翻译打开')}</button></div>
    </>}
    {!image && <div className="space-y-2">
      <p className="text-sm opacity-75">{t('在维基词典查词会打开外部网页，并发送上方文字。')}</p>
      <div className="reader-action-row"><button type="button" disabled={!hasText} onClick={() => {
        const url = new URL(locale.startsWith('zh')
          ? 'https://zh.wiktionary.org/wiki/Special:Search' : 'https://en.wiktionary.org/wiki/Special:Search');
        url.searchParams.set('search', text.trim());
        window.open(url, '_blank', 'noopener,noreferrer');
      }}><ExternalLink/>{t('在维基词典查词')}</button></div>
    </div>}
    {note && <p role="status" className="text-center text-sm">{note}</p>}
  </fieldset>;
}
