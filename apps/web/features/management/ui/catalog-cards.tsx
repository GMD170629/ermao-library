'use client';

import { Ellipsis, Files } from 'lucide-react';
import Link from 'next/link';
import { cn } from '@/components/ui/cn';
import { useI18n } from '@/i18n/provider';
import { bookHref, filesHref, type AdminBook } from '../model/admin-catalog';
import { iconButton, metadata } from './catalog-controls';
import type { BookSelection } from './use-book-selection';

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
