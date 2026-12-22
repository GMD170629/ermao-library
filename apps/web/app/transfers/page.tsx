import { TransferCenter } from '../../features/transfers/public';
import { transferAddresses } from '../../lib/transfer-addresses';

export default async function Page() {
  return <TransferCenter addresses={await transferAddresses()} />;
}
