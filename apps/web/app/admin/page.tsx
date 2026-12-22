import { LibraryAdminPage } from '../../features/management/public';
import { transferAddresses } from '../../lib/transfer-addresses';

export default async function Page({ searchParams }: { searchParams: Promise<{ page?: string }> }) {
  const addresses = (await searchParams).page === 'import' ? await transferAddresses() : [];
  return <LibraryAdminPage addresses={addresses} />;
}
