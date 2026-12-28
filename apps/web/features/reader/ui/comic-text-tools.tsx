'use client';

import { useEffect, useRef, useState } from 'react';
import { useI18n } from '../../../i18n/provider';
import type { Region } from '../v3/adapters/comic-image-region';
import { comicLanguages, openTranslation, recognizeComicText, translateComicText, translationTarget,
  type ComicLanguage } from '../v3/comic-text';

type Selection = { image: () => HTMLImageElement | null; area?: Region };

export function ComicTextTools({ image, area }: Selection) {
  const { locale } = useI18n();
  const [source, setSource] = useState<ComicLanguage>(locale.startsWith('zh') ? 'zh-CN' : 'en');
  const [target, setTarget] = useState(() => translationTarget(source, locale));
  return <SelectionText key={area ? JSON.stringify(area) : 'page'} image={image} area={area} source={source} target={target}
    setSource={setSource} setTarget={setTarget} />;
}

function SelectionText({ image, area, source, target, setSource, setTarget }: Selection & {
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
  const button = 'min-h-11 rounded-xl bg-current/5 px-3 py-1.5 text-sm disabled:opacity-50';
  const select = 'min-h-11 max-w-full rounded-lg border border-current/25 bg-transparent px-2 text-sm';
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

  return <fieldset disabled={busy} className="mx-auto max-w-xl space-y-2" data-comic-text="">
    <div className="flex flex-wrap items-center justify-center gap-2">
      <select className={select} value={source} aria-label={t('原文语言')} onChange={event => {
        const next = event.target.value as ComicLanguage;
        setRead(false);
        setSource(next);
        setTarget(translationTarget(next, locale));
        edit('');
      }}>{options}</select>
      <button className={button + ' shuku-reader-accent-solid'} onClick={() => run('read')}>
        {area ? t('识别选区') : t('识别整页')}
      </button>
    </div>
    {read ? <>
      <textarea value={text} className="block w-full rounded-xl border border-current/25 bg-transparent p-2 text-base"
        rows={3} aria-label={t('识别结果')} onChange={event => edit(event.target.value)} />
      <div className="flex flex-wrap items-center justify-center gap-2">
        <button className={button} disabled={!text.trim()} onClick={() => run('copy')}>{t('复制文字')}</button>
        <select className={select} value={target} aria-label={t('译文语言')} onChange={event => {
          setTarget(event.target.value as ComicLanguage);
          edit(text);
        }}>{options}</select>
        <button className={button + ' shuku-reader-accent-solid'} disabled={!text.trim()} onClick={() => run('translate')}>{t('翻译')}</button>
      </div>
    </> : null}
    {translated && <>
      <p className="select-text whitespace-pre-wrap rounded-xl bg-current/5 p-3" lang={target}>{translated}</p>
      <button className={button} onClick={() => run('copy', translated)}>{t('复制译文')}</button>
    </>}
    {fallback && <>
      <p className="text-sm">{t('本机暂时无法翻译。使用 Google 翻译会在浏览器中打开并发送上方文字。')}</p>
      <button className={button} onClick={() => openTranslation(text, source, target)}>{t('用 Google 翻译打开')}</button>
    </>}
    {note && <p role="status" className="text-center text-sm">{note}</p>}
  </fieldset>;
}
