'use client';

import { ArrowUpRight, FolderSync } from 'lucide-react';
import dynamic from 'next/dynamic';
import Link from 'next/link';
import { useSearchParams } from 'next/navigation';
import { useState } from 'react';
import { useI18n } from '@/i18n/provider';
import { librarySettings } from '../../settings/navigation';
import { catalogHref, type ImportTab } from '../model/admin-catalog';
import { actionLink, panel, subtle } from './admin-controls';
import { ImportFolders } from './import-folders';
import { IndexPanel } from './maintenance-index';
import { OrganizeSelection } from './import-organize';

const TransferCenter = dynamic(() => import('../../transfers/public').then((m) => m.TransferCenter));

export function ImportPanel({ tab, addresses }: { tab: ImportTab; addresses: string[] }) {
  const { t } = useI18n();
  const libraryId = useSearchParams().get('libraryId') ?? '';
  const [uploading, setUploading] = useState(false);
  return <div className="mt-5 min-w-0 space-y-4">
    {(tab === 'import' || uploading) && <div hidden={tab !== 'import'} className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-x-5 gap-y-1">
        <p className={subtle}>{t('选择书库中的保存位置，传输完成后会自动导入。')}</p>
        <div className="flex flex-wrap gap-x-4">
          <Link className={actionLink + ' min-h-10'} href={librarySettings.folders} target="_blank" rel="noopener">
            {t('管理书库来源')}<ArrowUpRight size={15} />
          </Link>
          <Link className={actionLink + ' min-h-10'} href={librarySettings.preferences} target="_blank" rel="noopener">
            {t('导入偏好')}<ArrowUpRight size={15} />
          </Link>
          <Link className={actionLink + ' min-h-10'} href={catalogHref('folders', { libraryId })}>
            <FolderSync size={16} />{t('扫描已有目录')}
          </Link>
        </div>
      </div>
      <div className={panel + ' p-3 sm:p-5'}>
        <TransferCenter embedded addresses={addresses} onUploadingChange={setUploading} />
      </div>
    </div>}
    {uploading && <p role="status" className={subtle}>{t('文件正在上传，请保持当前管理页面打开。')}</p>}
    {tab === 'folders' && <ImportFolders />}
    {tab === 'organize' && <OrganizeSelection />}
    {tab === 'index' && <IndexPanel key={libraryId} libraryId={libraryId} />}
  </div>;
}
