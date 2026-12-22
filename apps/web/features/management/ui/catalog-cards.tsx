'use client';

import { Ellipsis, Files } from 'lucide-react';
import Link from 'next/link';
import { Cover } from '@/components/book/cover';
import { cn } from '@/components/ui/cn';
import { useI18n } from '@/i18n/provider';
import { bookHref, filesHref, type AdminBook } from '../model/admin-catalog';
import { iconButton, metadata } from './catalog-controls';
import type { BookSelection } from './catalog-panel';

export type BookListProps = {
  books: AdminBook[];
  selection: BookSelection;
  openMenu: (book: AdminBook, anchor: HTMLElement) => void;
};

export function BookCheckbox({ book, selection }: { book: AdminBook; selection: BookSelection }) {
  const { t } = useI18n();
  return (
    <label className="flex size-10 shrink-0 cursor-pointer items-center justify-center">
      <input type="checkbox" aria-label={t('选择《{title}》', { title: book.title })}
        checked={selection.selected.has(book.id)} onChange={() => selection.toggle([book])}
        className="size-[17px] cursor-pointer rounded accent-[var(--visual-color-app-action-accent)]" />
    </label>
  );
}

export function BookMenu({ book, openMenu }: Pick<BookListProps, 'openMenu'> & { book: AdminBook }) {
  const { t } = useI18n();
  return (
    <button type="button" className={iconButton} aria-label={t('管理《{title}》', { title: book.title })}
      title={t('更多操作')} aria-haspopup="menu" onClick={(event) => openMenu(book, event.currentTarget)}>
      <Ellipsis size={19} />
    </button>
  );
}

export function BookFormats({ book }: { book: AdminBook }) {
  const { t, formatNumber } = useI18n();
  const summary = book.resourceImportSummary;
  const failed = summary.failed > 0 || (summary.failedFiles ?? 0) > 0;
  const count = summary.ready > 1 ? t('{count} 个资源', { count: formatNumber(summary.ready) }) : '';
  return (
    <Link prefetch={false} href={filesHref(book.id)} title={t('文件与资源')}
      aria-label={t('查看《{title}》的文件与资源', { title: book.title })}
      className={cn('inline-flex min-h-8 max-w-full items-center gap-1 text-xs hover:underline',
        failed ? 'text-red-700' : 'text-[#655E57] hover:text-[#BC3D21]')}>
      <Files size={14} className="shrink-0" />
      <span className="truncate" data-i18n-skip>
        {[book.formats.join(' / '), count, failed ? t('有异常') : summary.pending ? t('处理中') : ''].filter(Boolean).join(' · ') || t('暂无可读资源')}
      </span>
    </Link>
  );
}

const paperColors = ['#F1E4D2', '#E6E9DA', '#DFE7EC', '#F2DDD4', '#EAE1DF', '#E1EBE5'];

function BookCover({ book, priority }: { book: AdminBook; priority: boolean }) {
  if (book.coverUrl) return <Cover book={book} priority={priority} className="aspect-[2/3] w-full !rounded-xl bg-[#F6F3EF] ring-1 ring-black/[0.05]" />;
  const color = paperColors[book.title.charCodeAt(0) % paperColors.length];
  return (
    <div aria-hidden="true" data-i18n-skip style={{ backgroundColor: color }}
      className="relative flex aspect-[2/3] w-full flex-col overflow-hidden rounded-xl border border-black/[0.04] px-[13%] pb-[13%] pt-[32%] text-[#4D4841]">
      <span className="absolute inset-y-0 left-[5%] border-l border-black/[0.08]" />
      <span className="line-clamp-3 break-words font-serif text-[1.15rem] font-semibold leading-snug tracking-wide">{book.title}</span>
      <span className="mt-3 w-6 border-t border-current opacity-50" />
      <span className="mt-auto truncate text-xs">{book.author}</span>
    </div>
  );
}

export function BookGallery({ books, selection, openMenu }: BookListProps) {
  const { t } = useI18n();
  return (
    <ul className="grid grid-cols-2 gap-x-4 gap-y-5 sm:grid-cols-3 sm:gap-x-6 md:grid-cols-4 xl:grid-cols-5 2xl:grid-cols-6">
      {books.map((book, i) => (
        <li key={book.id} className="relative min-w-0">
          <div className={cn('relative rounded-2xl transition', selection.selected.has(book.id) && 'ring-2 ring-[var(--visual-color-app-action-accent)] ring-offset-2')}>
            <Link prefetch={false} href={bookHref(book.id)} aria-label={book.title} data-i18n-skip
              className="block rounded-2xl transition hover:opacity-85 focus-visible:ring-2 focus-visible:ring-[var(--visual-color-app-focus-ring)]">
              <BookCover book={book} priority={i < 5} />
            </Link>
            <div className="absolute left-1.5 top-1.5 flex size-8 items-center justify-center rounded-xl bg-white/90 shadow-sm">
              <BookCheckbox book={book} selection={selection} />
            </div>
          </div>
          <div className="mt-2 flex min-w-0 items-center justify-between gap-1">
            <Link prefetch={false} href={bookHref(book.id)} title={book.title} data-i18n-skip
              className="truncate text-[15px] font-semibold text-[#302D29] hover:text-[#BC3D21]">{book.title}</Link>
            <div className="-mr-2"><BookMenu book={book} openMenu={openMenu} /></div>
          </div>
          <div className={metadata + ' truncate'} data-i18n-skip title={book.author ?? undefined}>
            {book.author || t('未知作者')} · {book.libraryName}
          </div>
          <BookFormats book={book} />
        </li>
      ))}
    </ul>
  );
}

export function BulkBookList({ books, selection, openMenu }: BookListProps) {
  const { t } = useI18n();
  return (
    <ul className="divide-y divide-[#F0ECE7]">
      {books.map((book) => (
        <li key={book.id} className={cn('flex items-center gap-2.5 py-2.5 pl-1 pr-2 text-sm sm:pr-4', selection.selected.has(book.id) && 'bg-[#FFF7F3]')}>
          <BookCheckbox book={book} selection={selection} />
          <div className="min-w-0 flex-1">
            <Link prefetch={false} data-i18n-skip href={bookHref(book.id)}
              className="block truncate font-medium hover:text-[#BC3D21]">{book.title}</Link>
            <div className={metadata + ' truncate'} data-i18n-skip>{book.author || t('未知作者')} · {book.libraryName}</div>
          </div>
          <div className="hidden max-w-[30%] sm:block"><BookFormats book={book} /></div>
          <BookMenu book={book} openMenu={openMenu} />
        </li>
      ))}
    </ul>
  );
}
