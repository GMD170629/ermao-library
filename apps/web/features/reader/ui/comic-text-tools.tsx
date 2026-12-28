'use client';

import { ArrowRight, Copy, ExternalLink, Languages, ScanText, X } from 'lucide-react';

import { useEffect, useRef, useState } from 'react';
import { useI18n } from '../../../i18n/provider';
import type { Region } from '../v3/adapters/comic-image-region';
import { comicLanguages, openTranslation, recognizeComicText, translateComicText, translationTarget,
  type ComicLanguage } from '../v3/comic-text';

type Selection = { image: () => HTMLImageElement | null; area?: Region; clear: () => void };

export function ComicTextTools({ image, area, clear }: Selection) {
  const { locale } = useI18n();
  const [source, setSource] = useState<ComicLanguage>(locale.startsWith('zh') ? 'zh-CN' : 'en');
  const [target, setTarget] = useState(() => translationTarget(source, locale));
  return <SelectionText key={area ? JSON.stringify(area) : 'page'} image={image} area={area} clear={clear} source={source} target={target}
    setSource={setSource} setTarget={setTarget} />;
}

function SelectionText({ image, area, clear, source, target, setSource, setTarget }: Selection & {
  source: ComicLanguage; target: ComicLanguage;
  setSource: (tag: ComicLanguage) => void; setTarget: (tag: ComicLanguage) => void;
}) {
  const { t, locale } = useI18n();
  const [read, setRead] = useState(false);
  const [text, setText] = useState('');
  const [translated, setTranslated] = useState('');
  const [fallback, setFallback] = useState(false);
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState('');
  const active = useRef<AbortController | null>(null);
  const names = { 'zh-CN': t('简体中文'), 'zh-TW': t('繁体中文'), ja: t('日语'), ko: t('韩语'), en: t('英语') };
  const select = 'shuku-reader-accent-text block w-full cursor-pointer bg-transparent text-center text-sm font-medium';
  const options = comicLanguages.map(tag => <option className="bg-white text-black" key={tag} value={tag}>{names[tag]}</option>);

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
        const page = image();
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
  return <fieldset disabled={busy} className="mx-auto min-w-0 max-w-xl space-y-3" data-comic-text="">
    {!read && <div className="flex min-h-11 items-center justify-center">
      {area ? <div className="reader-action-row"><button onClick={clear}><X/>{t('清除选区')}</button></div>
        : <p className="text-center text-sm opacity-75">{t('在图片上框选文字，或直接识别整页。')}</p>}
    </div>}
    <div className="reader-setting-group flex items-center gap-2 p-2 text-center">
      <label className="min-w-0 flex-1">
        <span className="text-xs opacity-70">{t('原文语言')}</span>
        <select className={select} value={source} aria-label={t('原文语言')} onChange={event => {
          const next = event.target.value as ComicLanguage;
          setRead(false);
          setSource(next);
          setTarget(translationTarget(next, locale));
          edit('');
        }}>{options}</select>
      </label>
      <ArrowRight aria-hidden size={18} className="opacity-60"/>
      <label className="min-w-0 flex-1">
        <span className="text-xs opacity-70">{t('译文语言')}</span>
        <select className={select} value={target} aria-label={t('译文语言')} onChange={event => {
          setTarget(event.target.value as ComicLanguage);
          edit(text);
        }}>{options}</select>
      </label>
    </div>
    {read && <label className="reader-setting-group block p-3">
      <span className="text-xs opacity-70">{t('识别结果')}</span>
      <textarea value={text} className="mt-1 block w-full bg-transparent text-base"
        rows={3} aria-label={t('识别结果')} onChange={event => edit(event.target.value)} />
    </label>}
    {read && <div className="reader-action-row">
      {area && <button onClick={clear}><X/>{t('清除选区')}</button>}
      {hasText && <button onClick={() => run('read')}><ScanText/>{recognize}</button>}
      <button disabled={!hasText} onClick={() => run('copy')}><Copy/>{t('复制文字')}</button>
    </div>}
    <button className="shuku-reader-accent-solid flex min-h-12 w-full items-center justify-center gap-2 rounded-xl font-medium disabled:opacity-50"
      onClick={() => run(hasText ? 'translate' : 'read')}>
      {hasText ? <><Languages size={18}/>{t('翻译')}</> : <><ScanText size={18}/>{recognize}</>}
    </button>
    {translated && <div className="reader-setting-group space-y-2 p-3">
      <p className="select-text whitespace-pre-wrap break-words" lang={target}>{translated}</p>
      <div className="reader-action-row"><button onClick={() => run('copy', translated)}><Copy/>{t('复制译文')}</button></div>
    </div>}
    {fallback && <>
      <p className="text-sm">{t('本机暂时无法翻译。使用 Google 翻译会在浏览器中打开并发送上方文字。')}</p>
      <div className="reader-action-row"><button onClick={() => openTranslation(text, source, target)}><ExternalLink/>{t('用 Google 翻译打开')}</button></div>
    </>}
    {note && <p role="status" className="text-center text-sm">{note}</p>}
  </fieldset>;
}
