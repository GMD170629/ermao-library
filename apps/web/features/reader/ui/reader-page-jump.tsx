'use client';

import { ArrowRight } from 'lucide-react';
import { useId, useState } from 'react';
import { useI18n } from '../../../i18n/provider';
import { requestedPageNumber } from '../v3/direct-page-target';

type PageJumpProps = {
  current: number;
  total: number;
  jump: (page: number) => Promise<boolean>;
  close: () => void;
  compact?: boolean;
};

/** Page numbers in the field are one-based. Each engine adapts at the command boundary. */
export function ReaderPageJump({ current, total, jump, close, compact = false }: PageJumpProps) {
  const { t, formatNumber } = useI18n();
  const [value, setValue] = useState(String(current));
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const noticeId = useId();
  const limit = formatNumber(total);
  return (
    <form className={compact ? 'mb-2 flex flex-wrap items-center gap-2' : 'space-y-4'} onSubmit={async (event) => {
      event.preventDefault();
      const form = event.currentTarget;
      if (busy) return;
      const page = requestedPageNumber(value.trim(), total);
      if (page === null) return setNotice(t('请输入 1 到 {value0} 之间的页码', { value0: limit }));
      if (page === current) return close();
      setBusy(true);
      const accepted = await jump(page);
      if (!form.isConnected) return;
      setBusy(false);
      if (accepted) close();
      else setNotice(t('无法打开这一页，请重试。'));
    }}>
      <label className={compact ? 'flex min-w-0 flex-1 items-center gap-2 text-sm' : 'block min-w-0 flex-1 text-sm'}>
        <span className="shrink-0">{t('页码（1–{value0}）', { value0: limit })}</span>
        <input className={(compact ? 'min-h-11 min-w-0 flex-1' : 'mt-2 min-h-12 w-full') +
          ' rounded-xl border border-current/25 bg-transparent px-3 text-base tabular-nums'}
          inputMode="numeric" disabled={busy} aria-describedby={notice ? noticeId : undefined}
          value={value} onFocus={(event) => event.currentTarget.select()}
          onChange={(event) => { setValue(event.target.value); setNotice(''); }} />
      </label>
      <div className="reader-action-row">
        <button type="submit" className="min-w-20" disabled={busy}><ArrowRight/>{t('跳转')}</button>
      </div>
      {notice && <p id={noticeId} role="status" className="w-full text-sm">{notice}</p>}
    </form>
  );
}
