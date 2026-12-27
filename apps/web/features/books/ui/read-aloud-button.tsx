'use client';

import { Headphones } from 'lucide-react';
import { useRouter } from 'next/navigation';
import { Button } from '../../../components/ui/button';
import { useI18n } from '../../../i18n/provider';
import { currentUserId } from '../../../lib/user-preferences';
import { readerSpeech } from '../../reader/public';

export function ReadAloudButton({ resourceId }: { resourceId: string }) {
  const router = useRouter();
  const { t } = useI18n();
  return <Button variant="secondary" icon={Headphones} className="!min-h-11 shrink-0"
    onClick={() => router.push(readerSpeech.requestFromDetail(currentUserId(), resourceId))}>
    {t('朗读')}
  </Button>;
}
