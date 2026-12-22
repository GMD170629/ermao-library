import { networkInterfaces } from 'node:os';
import { headers } from 'next/headers';

export async function transferAddresses() {
  const host = (await headers()).get('host')?.split(':')[0];
  return host === 'localhost' || host === '127.0.0.1'
      ? Object.values(networkInterfaces()).flatMap(
          (entries) => entries?.filter((e) => e.family === 'IPv4' && !e.internal).map((e) => e.address) ?? [],
        )
      : [];
}
