import { OfflineReaderShelf } from '../../features/reader/reader-page';
import { SavedComicList } from '../../features/reader/public';
import { WifiOff } from 'lucide-react';
import { withBasePath } from '../../lib/base-path';
import { I18nText } from '@/i18n/provider';

export default function OfflinePage() {
  return (
    <main
      className="flex min-h-[100dvh] items-center justify-center bg-slate-950 px-6 py-12 text-slate-100"
      style={{
        paddingTop: 'max(3rem, env(safe-area-inset-top))',
        paddingBottom: 'max(3rem, env(safe-area-inset-bottom))'
      }}
    >
      <section className="w-full max-w-md text-center">
        <div className="mx-auto flex h-14 w-14 items-center justify-center rounded-2xl bg-white/10 text-blue-200">
          <WifiOff size={26} />
        </div>
        <h1 className="mt-6 text-2xl font-semibold"><I18nText>当前网络不可用</I18nText></h1>
        <OfflineReaderShelf />
        <p className="mt-2 text-sm leading-7 text-slate-300"><I18nText>阅读、看漫画与听书进度会暂存在本地，网络恢复后自动同步</I18nText></p>
        <SavedComicList />
        <div className="mt-7 flex flex-col gap-3">
          <a href={withBasePath('/')} className="flex min-h-11 items-center justify-center rounded-2xl bg-white px-4 text-sm font-semibold text-slate-950 transition active:scale-[0.99]">
            <I18nText>返回首页</I18nText></a>
          <a href={withBasePath('/offline')} className="flex min-h-11 items-center justify-center rounded-2xl border border-white/15 px-4 text-sm font-semibold text-slate-100 transition active:scale-[0.99]">
            <I18nText>重新检测网络</I18nText></a>
        </div>
      </section>
    </main>
  );
}
