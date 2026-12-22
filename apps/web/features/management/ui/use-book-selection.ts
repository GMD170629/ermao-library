'use client';

import { useState } from 'react';
import { useToast } from '@/components/ui/feedback';
import { selectionLimit, toggleSelection, type SelectedBook, type Selection } from '../model/admin-catalog';

export type BookSelection = {
  selected: Selection;
  toggle: (books: SelectedBook[]) => void;
  clear: () => void;
  update: (book: Pick<SelectedBook, 'id' | 'title' | 'author'>) => void;
  remove: (...ids: string[]) => void;
};

export function useBookSelection(): BookSelection {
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

  function remove(...ids: string[]) {
    setSelected((current) => {
      if (!ids.some((id) => current.has(id))) return current;
      const next = new Map(current);
      for (const id of ids) next.delete(id);
      return next;
    });
  }

  return { selected, toggle, remove, update, clear: () => setSelected(new Map()) };
}
