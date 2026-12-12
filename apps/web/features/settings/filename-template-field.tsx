'use client';

import { useEffect, useState } from 'react';
import { I18nText, useI18n } from '../../i18n/provider';
import { previewFilename, type FilenamePreview } from './api/filename-preview';

const example = '{title}.{subtitle}[{publisher}][{year}]';
const inputClass = 'mt-1.5 block h-11 w-full rounded-xl border border-slate-200 bg-white px-3 font-mono text-sm focus:border-orange-400';

export function FilenameTemplateField({ value, onChange }: { value: string; onChange: (next: string) => void }) {
  const { t } = useI18n();
  const exampleFilename = t('三体.黑暗森林[重庆出版社][2008].epub');
  const [customName, setCustomName] = useState<string | null>(null);
  const name = customName ?? exampleFilename;
  const [directory, setDirectory] = useState(false);
  const [preview, setPreview] = useState<FilenamePreview | 'error' | null>(null);
  useEffect(() => {
    setPreview(null);
    if (!value.trim()) return;
    const controller = new AbortController();
    const timer = window.setTimeout(() => {
      previewFilename(value, name, directory, controller.signal).then(
        result => { if (!controller.signal.aborted) setPreview(result); },
        () => { if (!controller.signal.aborted) setPreview('error'); }
      );
    }, 220);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [value, name, directory]);

  return <fieldset className="min-w-0 space-y-3 text-sm text-slate-700 md:col-span-2">
    <legend className="font-medium"><I18nText>文件名元数据模板</I18nText></legend>
    <input className={inputClass} aria-label={t('文件名元数据模板')} value={value}
      onChange={event => onChange(event.target.value)} placeholder={example} />
    <p className="text-xs leading-5 text-slate-500"><I18nText>留空使用默认识别。模板只补充书内和 OPF 缺少的字段，未匹配时保留原名。更改后下次扫描会更新已有图书。</I18nText></p>
    <button type="button" className="text-left text-orange-700 underline underline-offset-2" onClick={() => onChange(example)}>
      <I18nText>使用示例</I18nText> <code data-i18n-skip>{example}</code>
    </button>
    {value.trim() && <>
      <label className="block"><I18nText>预览文件名或目录名</I18nText>
        <input className={inputClass} placeholder={exampleFilename} value={name} onChange={event => setCustomName(event.target.value)} />
      </label>
      <label className="flex items-center gap-2"><input type="checkbox" checked={directory} onChange={event => setDirectory(event.target.checked)} /><I18nText>按目录名预览</I18nText></label>
      <div role="status" className="rounded-xl bg-white p-3">
        {!preview ? t('正在预览…') : preview === 'error' ? t('预览失败，请重试') :
          preview.status === 'matched' ? <dl className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
            {[[t('标题'), preview.title], [t('副标题'), preview.subtitle], [t('出版社'), preview.publisher], [t('出版年份'), preview.year]].map(([label, field]) =>
              <div key={label}><dt className="text-xs text-slate-500">{label}</dt><dd data-i18n-skip className="mt-1 break-words">{field ?? '—'}</dd></div>)}
          </dl> : preview.status === 'invalid' ? t('请使用示例中的字段，每个字段只写一次，字段之间加分隔符。') : t('未匹配，请检查分隔符和年份。')}
      </div>
    </>}
  </fieldset>;
}
