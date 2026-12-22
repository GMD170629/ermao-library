'use client';

import type { CatalogTab } from '../model/admin-catalog';
import { useBookSelection } from './use-book-selection';
import { CatalogBooks } from './catalog-books';
import { EditionsPanel } from './editions-panel';
import { TrashPanel } from './maintenance-trash';
import { ResourcesPanel } from './resources-panel';

export function CatalogPanel({ tab }: { tab: CatalogTab }) {
  const selection = useBookSelection();
  return (
    <div className="mt-5 min-w-0 space-y-4">
      {tab === 'editions' ? <EditionsPanel selection={selection} /> :
        tab === 'resources' ? <ResourcesPanel /> :
        tab === 'trash' ? <TrashPanel /> :
          <CatalogBooks tab={tab} selection={selection} />}
    </div>
  );
}
