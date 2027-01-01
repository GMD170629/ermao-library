'use client';

import {
  READER_SETTINGS_CATALOG, readerPaper, readerPaperPattern, activeReaderTheme, removeReaderFont, removeReaderTheme, saveReaderTheme, selectReaderTheme,
  type ReaderCustomTheme, type ReaderLocalFont, type ReaderPersonalization
} from '@shuku/reader-core';
import { Check, Copy, ImagePlus, Layers, Palette, Pencil, Plus, Trash2, Type, X } from 'lucide-react';
import { useEffect, useMemo, useRef, useState, type ChangeEvent } from 'react';
import { ReaderActionSheet, ReaderConfirmation } from './reader-action-sheet';
import { DetailLink, ReaderSettingLabel, ReaderSlider, ReaderTextInput } from './reader-control-primitives';
import { Select } from '@/components/ui/select';
import { useI18n } from '../../../i18n/provider';
import { readerStyleAssets } from '../../../lib/reader/v5-storage';
import type { ReaderSettings } from '../reader-shell';
import { isDarkReaderTheme, readerThemeSurfaces } from '../reader-theme';
import { resolveEpubStyle } from '../v3/adapters/epub-font';
import { readerSettingsToPreferences } from '../v3/presentation';

type StyleProps = { userId: string; settings: ReaderSettings; change: (value: Partial<ReaderSettings>) => void };
const compactButton = 'flex min-h-11 min-w-11 shrink-0 items-center justify-center gap-1 rounded-xl text-sm hover:bg-current/5 disabled:opacity-45';
const line = 'shuku-reader-control-border flex min-w-0 items-center gap-1 border-b py-1';
const builtIns = READER_SETTINGS_CATALOG.optionGroups.READER_FONT_FAMILY_OPTIONS;
const newId = () => Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, '0')).join('');

function takeFile(event: ChangeEvent<HTMLInputElement>) {
  const file = event.target.files?.[0];
  event.target.value = '';
  return file;
}

function FontEditor({ userId, settings, change }: StyleProps) {
  const { t } = useI18n();
  const { personal } = settings;
  const [editing, setEditing] = useState<ReaderLocalFont | null>(null);
  const [deleting, setDeleting] = useState<ReaderLocalFont | null>(null);
  const [missing, setMissing] = useState<string[]>([]);
  const [error, setError] = useState('');
  const [family, setFamily] = useState('');
  const input = useRef<HTMLInputElement>(null);
  const restoring = useRef<ReaderLocalFont | null>(null);
  const importTarget = useRef<'chineseFont' | 'latinFont'>('chineseFont');
  const latest = useRef(personal);
  latest.current = personal;
  useEffect(() => {
    const controller = new AbortController();
    const preview = document.createElement('style');
    document.head.append(preview);
    void resolveEpubStyle(readerSettingsToPreferences(settings), userId, {
      signal: controller.signal, fontSet: document.fonts, FontFace, document,
      createObjectURL: (blob) => URL.createObjectURL(blob), revokeObjectURL: (url) => URL.revokeObjectURL(url)
    }).then((font) => {
      if (controller.signal.aborted) { font.release?.(); return; }
      controller.signal.addEventListener('abort', () => font.release?.(), { once: true });
      preview.textContent = (font.localFaces ?? '') + (font.embedded
        ? '@font-face{font-family:"' + font.embedded.family + '";src:url("' + font.embedded.url + '")}' : '');
      setFamily(font.stack);
    }).catch(() => { if (!controller.signal.aborted) setError(t('暂时无法预览字体')); });
    void Promise.all(personal.fonts.map(async ({ id }) => await readerStyleAssets.read(userId, id) ? '' : id)).then((ids) => {
      if (!controller.signal.aborted) setMissing(ids.filter(Boolean));
    }).catch(() => { if (!controller.signal.aborted) setError(t('无法读取本机字体，请重试')); });
    return () => { controller.abort(); preview.remove(); };
  }, [userId, settings, personal.fonts, t]);

  async function add(file: File) {
    const previous = restoring.current;
    const target = importTarget.current;
    const id = previous?.id ?? newId();
    setError('');
    try {
      await new FontFace('Shuku Import', await file.arrayBuffer()).load();
      await readerStyleAssets.save(userId, id, file);
      const next = latest.current;
      const font = previous ?? { id, name: file.name.replace(/\.[^.]+$/, '') || file.name };
      change({ personal: { ...next, fonts: [...next.fonts.filter((f) => f.id !== id), font],
        [target]: previous ? next[target] : id } });
    } catch { setError(t('无法导入字体，请检查文件和本机存储空间')); }
  }
  function pick(font: ReaderLocalFont | null) {
    restoring.current = font;
    input.current?.click();
  }
  function chooser(field: 'chineseFont' | 'latinFont', label: string) {
    const defaults = field === 'chineseFont'
      ? builtIns.map(({ value, label }) => ({ value, label: t(label['zh-CN']) }))
      : [
          { value: '', label: t('跟随正文') },
          { value: 'serif', label: t('衬线体') },
          { value: 'sans-serif', label: t('无衬线体') },
          { value: 'monospace', label: t('等宽体') }
        ];
    return <div className="reader-setting-row">
      <ReaderSettingLabel icon={Type}>{label}</ReaderSettingLabel>
      <Select<string> tone="reader" ariaLabel={label} className="ml-auto w-3/5"
        value={field === 'chineseFont' ? personal.chineseFont || settings.fontFamily : personal.latinFont}
        options={[
          ...defaults,
          ...personal.fonts.map((font) => ({ value: font.id, label: font.name, translate: false })),
          { value: ':import', label: t('导入本地字体') }
        ]}
        onChange={(value) => {
          if (value === ':import') {
            importTarget.current = field;
            pick(null);
            return;
          }
          const builtin = field === 'chineseFont' && builtIns.find((option) => option.value === value);
          if (builtin) change({ fontFamily: builtin.value, personal: { ...personal, chineseFont: '' } });
          else change({ personal: { ...personal, [field]: value } });
        }} />
    </div>;
  }
  return <div className="space-y-2 pb-1">
    <div className="shuku-reader-control-border rounded-xl border p-3 text-base leading-relaxed"
      style={{ fontFamily: family, fontWeight: settings.fontWeight }}>
      {t('林间的光落在书页上。')}<br />The light falls across the page. 123
    </div>
    <div className="reader-setting-group">
      {chooser('chineseFont', t('正文字体'))}
      {chooser('latinFont', t('英文字体'))}
    </div>
    {personal.fonts.map((font) => editing?.id === font.id
      ? <form key={font.id} className={line} onSubmit={(event) => {
        event.preventDefault();
        if (!editing.name.trim()) return;
        change({ personal: { ...personal, fonts: personal.fonts.map((f) => f.id === font.id ? { ...f, name: editing.name.trim() } : f) } });
        setEditing(null);
      }}>
        <ReaderTextInput className="flex-1" aria-label={t('字体名称')} value={editing.name}
          onChange={(event) => setEditing({ ...editing, name: event.target.value })} />
        <button type="button" className={compactButton} onClick={() => setEditing(null)}>{t('取消')}</button>
        <button className={compactButton} type="submit" disabled={!editing.name.trim()}>{t('保存')}</button>
      </form>
      : <div className={line} key={font.id}>
        <div className="min-w-0 flex-1">
          <div className="truncate">{font.name}</div>
          {missing.includes(font.id) && <button type="button" className={compactButton} onClick={() => pick(font)}>{t('字体缺失，重新选择文件')}</button>}
        </div>
        <button type="button" className={compactButton} onClick={() => setEditing(font)} aria-label={t('重命名字体')}><Pencil size={16} /></button>
        <button type="button" className={compactButton} aria-label={t('删除字体')} onClick={() => setDeleting(font)}><Trash2 size={16} /></button>
      </div>)}
    {deleting && <ReaderConfirmation title={t('删除字体')} parent={t('字体')} label={t('删除')}
      message={t('从本机删除“{name}”？', { name: deleting.name })} close={() => setDeleting(null)}
      confirm={() => {
        setDeleting(null);
        void readerStyleAssets.remove(userId, deleting.id).then(() => change({ personal: removeReaderFont(latest.current, deleting.id) }))
          .catch(() => setError(t('删除失败，请重试')));
      }}/>}
    <input hidden ref={input} type="file" accept=".ttf,.otf,.woff,.woff2,.ttc,font/*" aria-label={t('选择字体文件')}
      onChange={(e) => { const file = takeFile(e); if (file) void add(file); }} />
    {error && <p role="alert">{error}</p>}
  </div>;
}

type ColorKey = 'color' | 'background' | 'link' | 'panel' | 'panelText' | 'accent';

function wheelColor(hue: number, saturation: number, light: number) {
  return '#' + [5, 3, 1].map((channel) => {
    const k = (channel + hue / 60) % 6;
    return Math.round(255 * light * (1 - saturation * Math.max(0, Math.min(k, 4 - k, 1)))).toString(16).padStart(2, '0');
  }).join('');
}

function ColorWheel({ value, change }: { value: string; change: (hex: string) => void }) {
  const { t } = useI18n();
  const [hsv, setHsv] = useState(() => {
    const [r, g, b] = [1, 3, 5].map((offset) => parseInt(value.slice(offset, offset + 2), 16) / 255) as [number, number, number];
    const v = Math.max(r, g, b);
    const range = v - Math.min(r, g, b);
    const sector = !range ? 0 : v === r ? (g - b) / range : v === g ? (b - r) / range + 2 : (r - g) / range + 4;
    return { h: (sector * 60 + 360) % 360, s: v ? range / v : 0, v };
  });
  const { h, s, v } = hsv;
  function update(h: number, s: number, v: number) {
    setHsv({ h, s, v });
    change(wheelColor(h, s, v));
  }
  function pick(event: React.PointerEvent<HTMLDivElement>) {
    const rect = event.currentTarget.getBoundingClientRect();
    const x = event.clientX - rect.left - rect.width / 2;
    const y = event.clientY - rect.top - rect.height / 2;
    update((Math.atan2(y, x) * 180 / Math.PI + 360) % 360, Math.min(1, Math.hypot(x, y) * 2 / rect.width), v || 1);
  }
  return <div className="mx-auto flex w-48 flex-col items-center gap-3 py-2">
    <div role="slider" aria-label={t('色相')} aria-valuemin={0} aria-valuemax={360} aria-valuenow={Math.round(h)} tabIndex={0}
      className="relative aspect-square w-full touch-none rounded-full"
      style={{ background: 'radial-gradient(circle closest-side, white, transparent), conic-gradient(from 90deg, red, yellow, lime, cyan, blue, magenta, red)' }}
      onPointerDown={(e) => { e.currentTarget.setPointerCapture(e.pointerId); pick(e); }}
      onPointerMove={(e) => { if (e.currentTarget.hasPointerCapture(e.pointerId)) pick(e); }}
      onKeyDown={(e) => {
        if (!e.key.startsWith('Arrow')) return;
        e.preventDefault();
        const hue = e.key === 'ArrowRight' ? 5 : e.key === 'ArrowLeft' ? -5 : 0;
        const saturation = e.key === 'ArrowUp' ? .05 : e.key === 'ArrowDown' ? -.05 : 0;
        update((h + hue + 360) % 360, Math.max(0, Math.min(1, s + saturation)), v || 1);
      }}>
      <span className="pointer-events-none absolute size-4 -translate-x-1/2 -translate-y-1/2 rounded-full border-2 border-white ring-1 ring-black/60"
        style={{ left: (50 + 50 * s * Math.cos(h * Math.PI / 180)) + '%', top: (50 + 50 * s * Math.sin(h * Math.PI / 180)) + '%' }} />
    </div>
    <ReaderSlider aria-label={t('明度')} min={0} max={1} step={0.001} value={v}
      onChange={(e) => update(h, s, Number(e.target.value))} className="h-8 w-full"
      track={'linear-gradient(to right,black,' + wheelColor(h, s, 1) + ')'} />
  </div>;
}

type PaperValue = NonNullable<ReaderPersonalization['paper']>;

function PaperChoices({ value, dark, followImage, onChoose, onImport, onRemove, parent }: {
  parent: string; value: PaperValue; dark: boolean; followImage?: boolean; onChoose: (id: PaperValue) => void;
  onImport?: () => void; onRemove?: () => void;
}) {
  const { t } = useI18n();
  const [open, setOpen] = useState(false);
  const names: Record<PaperValue, string> = {
    theme: followImage ? t('主题背景图') : t('跟随主题'), image: t('背景图片'), none: t('纯色'),
    paper: t('纸纹'), linen: t('布纹'), grid: t('方格'), lines: t('横线'), dots: t('点阵'),
    mist: t('远山'), dusk: t('晚霞'), aurora: t('极光')
  };
  function group(ids: PaperValue[]) {
    return <div className="grid gap-2" style={{ gridTemplateColumns: 'repeat(' + Math.min(3, ids.length) + ', minmax(0,1fr))' }}>
      {ids.map((id) => {
        const active = id === value;
        const pattern = readerPaperPattern(id, dark);
        const plain = id === 'theme' || id === 'image';
        return <button key={id} type="button" aria-pressed={active} onClick={() => { onChoose(id); setOpen(false); }}
          style={{ backgroundColor: 'var(--shuku-reading-paper)', backgroundImage: pattern.image, backgroundSize: pattern.size,
            color: 'var(--shuku-paper-text)', borderColor: active ? 'var(--shuku-reader-accent)' : undefined }}
          className={'shuku-reader-control-border relative rounded-xl border px-2 text-sm ' + (plain ? 'min-h-11' : 'min-h-[52px]')}>
          {names[id]}{active && <Check className="shuku-reader-accent-text absolute right-1 top-1 size-[var(--visual-component-reader-controls-setting-check-size)]" />}
        </button>;
      })}
    </div>;
  }
  return <>
    <DetailLink icon={Layers} title={t('纸张与背景')} summary={names[value]} open={() => setOpen(true)}/>
    {open && <ReaderActionSheet kind="paper" title={t('纸张与背景')} parent={parent} close={() => setOpen(false)}>
      <div data-pwa-scroll="true" className="min-h-0 space-y-3 overflow-auto overscroll-contain p-4">
        {onImport && group(onRemove ? ['theme', 'image'] : ['theme'])}
        <h3 className="text-sm opacity-75">{t('纸张纹理')}</h3>
        {group(['none', 'paper', 'linen', 'grid', 'lines', 'dots'])}
        <h3 className="text-sm opacity-75">{t('背景')}</h3>
        {group(['mist', 'dusk', 'aurora'])}
        {onImport && <div className="reader-action-row">
          <button type="button" onClick={() => { setOpen(false); onImport(); }}><ImagePlus/>{t('从相册选择')}</button>
          {onRemove && <button type="button" data-destructive onClick={onRemove}><Trash2/>{t('移除背景图片')}</button>}
        </div>}
      </div>
    </ReaderActionSheet>}
  </>;
}

export function PaperLayer({ texture, dark, image }: { texture: string; dark: boolean; image?: string }) {
  const pattern = readerPaperPattern(texture, dark);
  return <div aria-hidden="true" className="pointer-events-none absolute inset-0 bg-center" data-reader-paper={image ? 'image' : texture}
    style={{ backgroundImage: image ? 'url("' + image + '")' : pattern.image, backgroundSize: image ? 'cover' : pattern.size,
      opacity: image ? 0.24 : 1 }} />;
}

async function softenPaper(file: Blob) {
  const bitmap = await createImageBitmap(file);
  try {
    const scale = Math.min(1, 48 / Math.min(bitmap.width, bitmap.height));
    const canvas = document.createElement('canvas');
    canvas.width = Math.max(1, Math.floor(bitmap.width * scale));
    canvas.height = Math.max(1, Math.floor(bitmap.height * scale));
    const context = canvas.getContext('2d');
    if (!context) throw new Error('Canvas unavailable');
    context.imageSmoothingQuality = 'high';
    context.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    return canvas.toDataURL();
  } finally { bitmap.close(); }
}

export function useReaderPaperBackdrop(settings: ReaderSettings | null, userId: string,
  { background, color, accent }: { background: string; color: string; accent: string }, assetRevision = 0) {
  const { image, texture } = settings ? readerPaper(settings.personal, settings.theme) : { image: '', texture: 'none' };
  const dark = settings ? isDarkReaderTheme(settings.theme) : false;
  const [photo, setPhoto] = useState<{ id: string; userId: string; src: string }>();
  useEffect(() => {
    if (!image) return;
    let current = true;
    void readerStyleAssets.read(userId, image).then(async (file) => {
      if (!current || !file) return;
      const src = await softenPaper(file);
      if (current) setPhoto({ id: image, userId, src });
    }).catch(() => { if (current) setPhoto(undefined); });
    return () => { current = false; };
  }, [image, userId, assetRevision]);
  const src = photo?.id === image && photo.userId === userId ? photo.src : undefined;
  return useMemo(() => ({ texture, dark, image: src, background, color, accent }),
    [texture, dark, src, background, color, accent]);
}

function themePreviewBorder(background: string) {
  const linear = (offset: number) => {
    const channel = parseInt(background.slice(offset, offset + 2), 16) / 255;
    return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4;
  };
  const luminance = 0.2126 * linear(1) + 0.7152 * linear(3) + 0.0722 * linear(5);
  return luminance > 0.18 ? 'rgb(0 0 0 / 60%)' : 'rgb(255 255 255 / 60%)';
}

export function ThemeEditor({ userId, settings, change, customizable, chooseDefault, inUse }: StyleProps & {
  inUse?: (id: string) => boolean;
  customizable: boolean; chooseDefault: (value: ReaderSettings['theme']) => void
}) {
  const { t } = useI18n();
  const { personal, theme } = settings;
  const selected = customizable ? activeReaderTheme(personal, theme) : null;
  const [menu, setMenu] = useState<ReaderCustomTheme | null>(null);
  const [deleting, setDeleting] = useState(false);
  const press = useRef<ReturnType<typeof setTimeout> | null>(null);
  const held = useRef(false);
  const row = useRef<HTMLDivElement>(null);
  function cancelPress() {
    if (press.current !== null) clearTimeout(press.current);
    press.current = null;
  }
  useEffect(() => cancelPress, []);
  const [draft, setDraft] = useState<ReaderCustomTheme | null>(null);
  const [picking, setPicking] = useState<ColorKey | null>(null);
  const [image, setImage] = useState<File | null>(null);
  const [preview, setPreview] = useState('');
  const draftImage = useRef<HTMLInputElement>(null);
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  useEffect(() => {
    let current = true;
    const id = draft?.backgroundId;
    const load = image ? Promise.resolve(image) : id ? readerStyleAssets.read(userId, id) : Promise.resolve(null);
    void load.then(async (blob) => {
      if (!current) return;
      const src = blob ? await softenPaper(blob) : '';
      if (!current) return;
      setPreview(src);
      if (id && !blob) setError(t('背景图片缺失，可以重新选择'));
    }).catch(() => { if (current) setError(t('无法读取背景图片')); });
    return () => { current = false; };
  }, [userId, draft?.backgroundId, image, t]);

  useEffect(() => {
    if (draft) return;
    const strip = row.current;
    const button = strip?.querySelector<HTMLButtonElement>('button[aria-pressed="true"]');
    if (!strip || !button) return;
    const bounds = strip.getBoundingClientRect();
    const target = button.getBoundingClientRect();
    if (target.left < bounds.left) strip.scrollLeft += target.left - bounds.left;
    if (target.right > bounds.right) strip.scrollLeft += target.right - bounds.right;
  }, [draft, selected?.id, theme]);
  function edit(theme: ReaderCustomTheme | null) {
    setMenu(null);
    setPicking(null);
    setDraft(theme);
    setImage(null);
    setError('');
  }
  function create() {
    const { background, color, link } = readerThemeSurfaces[theme];
    edit({ id: newId(), name: '', base: theme, background, color, link, texture: 'none', backgroundId: '' });
  }
  async function apply(next: ReaderPersonalization, previous: ReaderCustomTheme | undefined, active?: ReaderCustomTheme) {
    if (active) change({ personal: next, theme: active.base, themeMode: 'manual' });
    else change({ personal: next });
    edit(null);
    const id = previous?.backgroundId;
    if (id && id !== next.paperImage && !inUse?.(id) && !next.themes.some((entry) => entry.backgroundId === id)) await readerStyleAssets.remove(userId, id);
  }
  async function save() {
    if (!draft?.name.trim()) return;
    setSaving(true);
    try {
      const updated = { ...draft, name: draft.name.trim() };
      if (image) {
        updated.backgroundId = newId();
        await readerStyleAssets.save(userId, updated.backgroundId, image);
      }
      const previous = personal.themes.find((entry) => entry.id === updated.id);
      await apply(saveReaderTheme(personal, updated), previous, updated);
    } catch { setError(t('主题保存失败，请检查本机存储空间')); }
    finally { setSaving(false); }
  }
  function color(key: ColorKey, title: string) {
    if (!draft) return null;
    const value = draft[key] || readerThemeSurfaces[draft.base][key];
    return <button type="button" aria-label={title} aria-expanded={picking === key}
      onClick={() => setPicking(picking === key ? null : key)}
      className="flex min-h-11 items-center gap-1.5 text-xs">
      <span className="size-[var(--visual-component-reader-controls-theme-swatch-size)] shrink-0 rounded-full border border-current/20" style={{ backgroundColor: value }} />{title}
    </button>;
  }
  const defaults: ReaderCustomTheme[] = READER_SETTINGS_CATALOG.optionGroups.READER_THEME_OPTIONS.map((option) => {
    const { background, color, link } = readerThemeSurfaces[option.value];
    return { id: option.value, name: t(option.label['zh-CN']), base: option.value,
      background, color, link, texture: 'none', backgroundId: '' };
  });
  const entries = customizable ? [...defaults, ...personal.themes] : defaults;
  const editable = menu && personal.themes.some((entry) => entry.id === menu.id);
  const draftTitle = draft && personal.themes.some((item) => item.id === draft.id) ? t('编辑主题') : t('新建主题');
  return <>
    {draft && <ReaderActionSheet kind="theme" title={draftTitle}
      parent={t('外观')} close={() => { if (!saving) edit(null); }}>
      <form data-pwa-scroll="true" className="min-h-0 space-y-2 overflow-auto overscroll-contain p-4 sm:p-5" onSubmit={(event) => { event.preventDefault(); void save(); }}>
        <div className="relative isolate overflow-hidden rounded-xl border-2 p-4 text-base leading-relaxed"
          style={{ color: draft.color, backgroundColor: draft.background, borderColor: themePreviewBorder(draft.background) }}>
          <PaperLayer texture={draft.texture} dark={isDarkReaderTheme(draft.base)} image={preview} />
          <span className="relative">{t('这是一段测试主题的文本')}</span>
        </div>
        <div className="flex min-h-9 items-center justify-around rounded-xl text-xs" style={{
          background: draft.panel || readerThemeSurfaces[draft.base].panel, color: draft.panelText || readerThemeSurfaces[draft.base].panelText
        }}>
          <span>{t('目录')}</span><span style={{ color: draft.accent || readerThemeSurfaces[draft.base].accent }}>{t('外观')}</span><span>{t('设置')}</span>
        </div>
        <ReaderTextInput className="w-full" aria-label={t('主题名称')} placeholder={t('主题名称')} value={draft.name}
          onChange={(e) => setDraft({ ...draft, name: e.target.value })} />
        <div className="grid grid-cols-3 gap-x-1">
          {color('color', t('正文'))}{color('background', t('背景'))}{color('link', t('链接'))}
          {color('panel', t('面板'))}{color('panelText', t('面板文字'))}{color('accent', t('强调色'))}
        </div>
        {picking && <ColorWheel key={picking} value={draft[picking] || readerThemeSurfaces[draft.base][picking]}
          change={(value) => setDraft({ ...draft, [picking]: value })} />}
        <div className="flex flex-wrap gap-2">
          <Select<'day' | 'night'> tone="reader" className="flex-1" ariaLabel={t('主题明暗')}
            value={isDarkReaderTheme(draft.base) ? 'night' : 'day'}
            options={[{ value: 'day', label: t('日间主题') }, { value: 'night', label: t('夜间主题') }]}
            onChange={(base) => setDraft({ ...draft, base })} />
          <div className="reader-setting-group w-full">
            <PaperChoices parent={draftTitle} value={image || draft.backgroundId ? 'image' : draft.texture} dark={isDarkReaderTheme(draft.base)}
              onChoose={(id) => {
                if (id === 'image' || id === 'theme') return;
                setDraft({ ...draft, texture: id, backgroundId: '' });
                setImage(null);
              }} />
          </div>
        </div>
        <input hidden type="file" ref={draftImage} accept="image/*" aria-label={t('选择背景图片')} onChange={(event) => {
          const file = takeFile(event);
          if (file) void createImageBitmap(file).then((bitmap) => {
            bitmap.close();
            setImage(file);
            setDraft({ ...draft, texture: 'none' });
            setError('');
          }).catch(() => setError(t('无法打开图片，请换一张')));
        }} />
        <div className="reader-action-row">
          <button type="button" onClick={() => draftImage.current?.click()}><ImagePlus/>{t('背景图片')}</button>
          {(image || draft.backgroundId) && <button type="button" data-destructive
            onClick={() => { setImage(null); setDraft({ ...draft, backgroundId: '' }); }}><Trash2/>{t('移除背景图片')}</button>}
        </div>
        <div className="reader-action-row">
          <button type="button" onClick={() => edit(null)}><X/>{t('取消')}</button>
          <button type="submit" disabled={saving || !draft.name.trim()}><Check/>{t('保存')}</button>
        </div>
        {error && <p role="alert">{error}</p>}
      </form>
    </ReaderActionSheet>}
    <div className="reader-setting-row">
      <ReaderSettingLabel icon={Palette} className="shrink-0">{t('主题')}</ReaderSettingLabel>
      <div className="-mr-2 ml-auto flex min-w-0 items-center">
        <div ref={row} role="group" aria-label={t('主题')}
          className="reader-theme-swatches flex min-w-0 items-center overflow-x-auto overscroll-x-contain [scrollbar-width:none]">
          {entries.map((entry, index) => {
            const active = (selected?.id ?? theme) === entry.id;
            return <button key={entry.id} type="button" title={entry.name} aria-label={entry.name}
              aria-pressed={active} aria-haspopup={customizable ? 'true' : undefined}
              className="relative flex h-11 w-11 shrink-0 select-none items-center justify-center rounded-full"
              style={{ WebkitTouchCallout: 'none' }}
              onPointerDown={(event) => {
                cancelPress();
                held.current = false;
                if (!customizable || event.button !== 0) return;
                press.current = setTimeout(() => { held.current = true; setMenu(entry); }, 500);
              }}
              onPointerUp={cancelPress} onPointerCancel={cancelPress} onPointerLeave={cancelPress}
              onContextMenu={(event) => {
                if (!customizable) return;
                event.preventDefault();
                cancelPress();
                setMenu(entry);
              }}
              onClick={(event) => {
                if (held.current && event.detail) { held.current = false; return; }
                setMenu(null);
                if (index < defaults.length) chooseDefault(entry.base);
                else change({ personal: selectReaderTheme(personal, entry.base, entry.id), theme: entry.base, themeMode: 'manual' });
              }}>
              <span className="relative grid size-[var(--visual-component-reader-controls-theme-swatch-size)] place-items-center rounded-full border border-black/15"
                style={{ backgroundColor: entry.background, color: entry.color, borderColor: active ? 'var(--shuku-reader-accent)' : undefined }}>
                {index >= defaults.length && <span className={active ? 'sr-only' : 'text-xs'}>{Array.from(entry.name.trim())[0]}</span>}
                {active && <Check className="size-[var(--visual-component-reader-controls-setting-check-size)]" strokeWidth={2.2}/>}
              </span>
            </button>;
          })}
        </div>
        {customizable && <button type="button" className={compactButton} aria-label={t('新建主题')} onClick={(event) => {
          event.currentTarget.focus({ preventScroll: true });
          create();
        }}><Plus size={16} /></button>}
      </div>
    </div>
    {menu && <div className="shuku-reader-control-border flex flex-wrap items-center gap-1 rounded-xl border px-2" onKeyDown={(event) => {
      if (event.key === 'Escape' && !deleting) { event.stopPropagation(); setMenu(null); }
    }}>
      <span className="min-w-0 flex-1 truncate text-xs">{menu.name}</span>
      {editable && <button className={compactButton} type="button" aria-label={t('编辑主题')} onClick={() => edit(menu)}><Pencil size={16} /></button>}
      <button className={compactButton} type="button" aria-label={t('复制主题')} onClick={() => edit({ ...menu, id: newId(), name: t('{name} 副本', { name: menu.name }) })}><Copy size={16} /></button>
      {editable && <button className={compactButton} type="button" aria-label={t('删除主题')} onClick={() => setDeleting(true)}><Trash2 size={16} /></button>}
      {deleting && <ReaderConfirmation title={t('删除主题')} parent={t('外观')} label={t('删除')}
        message={t('从本机删除“{name}”？', { name: menu.name })} close={() => setDeleting(false)}
        confirm={() => {
          setDeleting(false);
          void apply(removeReaderTheme(personal, menu), menu).catch(() => setError(t('删除失败，请重试')));
        }}/>}
      <button type="button" className={compactButton} aria-label={t('取消')} onClick={() => setMenu(null)}><X size={16} /></button>
    </div>}
    {!draft && error && <p role="alert" className="px-3 py-2 text-sm">{error}</p>}
  </>;
}

export function ReaderPaperSelector({ settings, userId, change, inUse }: StyleProps & { inUse?: (id: string) => boolean }) {
  const { t } = useI18n();
  const { personal, theme } = settings;
  const input = useRef<HTMLInputElement>(null);
  const [error, setError] = useState('');
  async function setPaper(paper: ReaderPersonalization['paper'], file?: File) {
    try {
      const previous = personal.paperImage;
      let paperImage = previous;
      if (file) {
        const bitmap = await createImageBitmap(file);
        bitmap.close();
        paperImage = newId();
        await readerStyleAssets.save(userId, paperImage, file);
      } else if (!paper) {
        paperImage = '';
        paper = personal.paper === 'image' ? 'theme' : personal.paper;
      }
      change({ personal: { ...personal, paper, paperImage } });
      setError('');
      if (previous && previous !== paperImage && !inUse?.(previous) && !personal.themes.some((entry) => entry.backgroundId === previous)) {
        await readerStyleAssets.remove(userId, previous);
      }
    } catch { setError(t('无法打开图片，请换一张')); }
  }
  return <>
    <PaperChoices parent={t('外观')} value={personal.paper ?? 'theme'} dark={isDarkReaderTheme(theme)}
      followImage={Boolean(activeReaderTheme(personal, theme)?.backgroundId)}
      onChoose={(id) => void setPaper(id)} onImport={() => input.current?.click()}
      onRemove={personal.paperImage ? () => void setPaper(undefined) : undefined}/>
    <input hidden type="file" ref={input} accept="image/*" onChange={(event) => {
      const file = takeFile(event);
      if (file) void setPaper('image', file);
    }}/>
    {error && <p role="alert" className="px-3 py-2 text-sm">{error}</p>}
  </>;
}

export function ReaderStyleLibrary({ title, disabled, description, ...props }: StyleProps & {
  title: string; disabled?: boolean; description?: string;
}) {
  const [expanded, setExpanded] = useState(false);
  const { personal } = props.settings;
  const { t } = useI18n();
  const builtin = builtIns.find((option) => option.value === props.settings.fontFamily);
  const current = personal.fonts.find((f) => f.id === personal.chineseFont)?.name
    ?? (builtin && t(builtin.label['zh-CN']));
  return <>
    <DetailLink icon={Type} title={title} disabled={disabled} description={description} summary={current} open={() => setExpanded(true)}/>
    {expanded && <ReaderActionSheet kind="font" title={title} parent={t('外观')} close={() => setExpanded(false)}>
      <div data-pwa-scroll="true" className="min-h-0 overflow-auto overscroll-contain p-4 text-sm sm:p-5">
        <FontEditor {...props}/>
      </div>
    </ReaderActionSheet>}
  </>;
}
