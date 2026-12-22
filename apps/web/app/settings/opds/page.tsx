import { redirect } from 'next/navigation';
import { serviceSettings } from '../../../features/settings/navigation';

export default function Page() {
  redirect(serviceSettings.opds);
}
