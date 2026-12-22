'use client';

import { useState } from 'react';
import { useToast } from '@/components/ui/feedback';
import { selectionLimit, toggleSelection, type CatalogTab, type SelectedBook, type Selection } from '../model/admin-catalog';
import { CatalogBooks } from './catalog-books';
import { EditionsPanel } from './editions-panel';
import { ResourcesPanel } from './resources-panel';

export type BookSelection = {
  selected: Selection;
  toggle: (books: SelectedBook[]) => void;
  clear: () => void;
  update: (book: Pick<SelectedBook, 'id' | 'title' | 'author'>) => void;
  remove: (id: string) => void;
};

export function CatalogPanel({ tab }: { tab: CatalogTab }) {
  const [selected, setSelected] = useState<Selection>(() => new Map());
  const toast = useToast();

  function toggle(books: SelectedBook[]) {
    const next = toggleSelection(selected, books);
    if (next === selected) {
      toast.error('每次最多选择 500 本图书');
      return;
    }
    setSelected(next);
  }

  function update(book: Pick<SelectedBook, 'id' | 'title' | 'author'>) {
    setSelected((current) => {
      const item = current.get(book.id);
      if (!item) return current;
      return new Map(current).set(item.id, { ...item, title: book.title, author: book.author });
    });
  }

  function remove(id: string) {
    setSelected((current) => {
      if (!current.has(id)) return current;
      const next = new Map(current);
      next.delete(id);
      return next;
    });
  }

  return (
    <div className="mt-5 min-w-0 space-y-4">
      {tab === 'editions' ? <EditionsPanel selected={selected} /> :
        tab === 'resources' ? <ResourcesPanel /> :
          <CatalogBooks tab={tab} selection={{ selected, toggle, remove, update, clear: () => setSelected(new Map()) }} />}
    </div>
  );
}
