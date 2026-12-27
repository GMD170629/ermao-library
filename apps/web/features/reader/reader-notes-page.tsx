'use client';

import { useAppSession } from '@/components/layout/app-session-context';
import { useI18n } from '@/i18n/provider';
import { LibraryNotes } from './ui/reader-notes';
import { notebookScope } from './v3/browser-notebook';

export function ReaderNotesPage() {
  const { t } = useI18n();
  const session = useAppSession();
  const scope = session?.user?.id && notebookScope(session.user.id, session.authorization?.authzVersion);
  return <section className="mx-auto flex w-full max-w-3xl flex-col gap-4 text-[var(--visual-color-app-text-primary)] [--shuku-reader-accent:var(--visual-color-app-action-accent)] [--shuku-reader-control-border:var(--visual-color-app-divider-strong)]">
    <h1 className="text-3xl font-semibold tracking-tight sm:text-[44px]">{t('阅读笔记')}</h1>
    {scope && <LibraryNotes key={scope} scope={scope}/>}
  </section>;
}
