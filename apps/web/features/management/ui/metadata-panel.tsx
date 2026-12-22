'use client';

import { useSearchParams } from 'next/navigation';
import { MetadataProvidersPanel } from '../../organize/public';
import type { MetadataTab } from '../model/admin-catalog';
import { FieldBooks, MetadataFields } from './metadata-fields';
import { MetadataNames, PublisherResources } from './metadata-names';

export function MetadataPanel({ tab }: { tab: MetadataTab }) {
  const params = useSearchParams();
  const library = params.get('libraryId') ?? '';
  const field = params.get('field');
  const publisher = params.get('publisher');
  return <div className="mt-5 min-w-0 space-y-4">
    {tab === 'metadata-sources' ? <MetadataProvidersPanel className="w-full" />
      : tab === 'fields' ? (field ? <FieldBooks key={JSON.stringify([field, library])} fieldId={field} /> : <MetadataFields />)
      : tab === 'publishers' && publisher ? <PublisherResources key={JSON.stringify([publisher, library])} name={publisher} />
      : <MetadataNames key={library} tab={tab} />}
  </div>;
}
