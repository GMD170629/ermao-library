import { networkInterfaces } from 'node:os';
import { headers } from 'next/headers';
import { TransferCenter } from '../../features/transfers/transfer-center';

export default async function Page() {
  const host = (await headers()).get('host')?.split(':')[0];
  const addresses =
    host === 'localhost' || host === '127.0.0.1'
      ? Object.values(networkInterfaces()).flatMap(
          (entries) => entries?.filter((e) => e.family === 'IPv4' && !e.internal).map((e) => e.address) ?? [],
        )
      : [];
  return <TransferCenter addresses={addresses} />;
}
