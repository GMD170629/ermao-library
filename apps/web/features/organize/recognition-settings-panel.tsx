'use client';

import { ArrowDown, ArrowUp, Clock3, Save, Sparkles } from 'lucide-react';
import { useEffect, useState } from 'react';
import { SettingsLoader } from '@/components/ui/settings-loader';
import { Button } from '../../components/ui/button';
import { useToast } from '../../components/ui/feedback';
import { Select } from '../../components/ui/select';
import { useI18n } from '../../i18n/provider';
import { I18nText } from '@/i18n/provider';

import { fetchCandidateCount, fetchOpfQueue, fetchPolicy, savePolicy, type OrganizePolicy } from './api/recognition';

export type { OrganizePolicy } from './api/recognition';
type LocalMetadataSource = OrganizePolicy['localMetadataPriority'][number];

function Toggle({ checked, onChange, label, disabled = false }: { checked: boolean; onChange: (value: boolean) => void; label: string; disabled?: boolean }) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      disabled={disabled}
      onClick={() => onChange(!checked)}
      className={`relative h-7 w-12 shrink-0 rounded-full transition ${checked ? 'bg-[#FF5530]' : 'bg-[#D9D5CF]'} disabled:cursor-not-allowed disabled:opacity-50`}
    >
      <span className={`absolute top-1 h-5 w-5 rounded-full bg-white shadow-sm transition ${checked ? 'left-6' : 'left-1'}`} />
    </button>
  );
}

function settingRow(title: string, description: string, control: React.ReactNode) {
  return (
    <div className="flex items-start justify-between gap-5 border-b border-[#EEEAE5] py-5 last:border-b-0">
      <div className="min-w-0"><div className="text-sm font-semibold text-[#302D29]">{title}</div><p className="mt-1 text-sm leading-6 text-[#7B756E]">{description}</p></div>
      {control}
    </div>
  );
}

type RecognitionProps = {
  compact?: boolean;
  onSaved?: (policy: OrganizePolicy) => void;
  loadCandidateCount?: (signal: AbortSignal) => Promise<number>;
};

export function RecognitionSettingsPanel(props: RecognitionProps) {
  return <SettingsLoader load={fetchPolicy} message="读取识别设置失败">
    {(policy, signal) => <RecognitionEditor {...props} initial={policy} signal={signal} />}
  </SettingsLoader>;
}

function RecognitionEditor({ initial, signal, compact = false, onSaved, loadCandidateCount = fetchCandidateCount }:
  RecognitionProps & { initial: OrganizePolicy; signal: AbortSignal }) {
  const { locale, t: i18nAttribute } = useI18n();
  const toast = useToast();
  const [policy, setPolicy] = useState(initial);
  const [revision, refresh] = useState(0);
  const [candidateCount, setCandidateCount] = useState<number | null>();
  const [opfQueue, setOpfQueue] = useState<Awaited<ReturnType<typeof fetchOpfQueue>>>();
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    const controller = new AbortController();
    const request = controller.signal;
    void loadCandidateCount(request).then((total) => {
      if (!request.aborted) setCandidateCount(total);
    }).catch(() => { if (!request.aborted) setCandidateCount(null); });
    void fetchOpfQueue(request).then((queue) => {
      if (!request.aborted) setOpfQueue(queue);
    }).catch(() => { if (!request.aborted) setOpfQueue(undefined); });
    return () => controller.abort();
  }, [loadCandidateCount, revision]);

  async function save() {
    setSaving(true);
    try {
      const saved = await savePolicy(policy, signal);
      if (signal.aborted) return;
      setPolicy(saved);
      setCandidateCount(undefined);
      refresh((value) => value + 1);
      onSaved?.(saved);
      toast.success('识别设置已保存');
    } catch {
      if (!signal.aborted) toast.error('保存识别设置失败', '请稍后重试');
    } finally {
      if (!signal.aborted) setSaving(false);
    }
  }

  const cardClass = compact ? '' : 'max-w-4xl rounded-[26px] border border-[#E2DDD7] bg-white p-5 shadow-sm shadow-stone-900/[0.03] sm:p-6';
  const intervalOptions = [15, 30, 60, 180, 360, 720, 1440].map((value) => ({
    value: String(value),
    label: value < 60
      ? i18nAttribute('{value0} 分钟', { value0: value })
      : value === 60
        ? i18nAttribute('每小时')
        : value === 1440
          ? i18nAttribute('每天')
          : i18nAttribute('每 {value0} 小时', { value0: value / 60 }),
    translate: false
  }));
  const sourceLabels: Record<LocalMetadataSource, string> = {
    SIDECAR_OPF: i18nAttribute('OPF 文件'),
    EMBEDDED: i18nAttribute('文件内部元数据'),
    PATH: i18nAttribute('文件路径')
  };
  function moveSource(index: number, offset: -1 | 1) {
    const target = index + offset;
    if (target < 0 || target >= policy.localMetadataPriority.length) return;
    const next = [...policy.localMetadataPriority];
    [next[index], next[target]] = [next[target], next[index]];
    setPolicy({ ...policy, localMetadataPriority: next });
  }
  return (
    <fieldset disabled={saving} className={'min-w-0 ' + cardClass}>
      {!compact ? (
        <div className="flex items-start gap-3">
          <span className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl bg-[#FFF0EA] text-[#DD4729]"><Sparkles size={19} /></span>
          <div><h3 className="text-lg font-semibold text-[#292724]"><I18nText>元数据识别策略</I18nText></h3><p className="mt-1 text-sm leading-6 text-[#77716A]"><I18nText>控制哪些读物进入整理队列，以及识别任务何时执行。</I18nText></p></div>
        </div>
      ) : null}
      <div className={compact ? '' : 'mt-5'}>
        {settingRow(i18nAttribute('定时执行识别'), i18nAttribute('按固定间隔检查书库，将符合识别范围的图书加入队列。'), <Toggle checked={policy.enabled && policy.scheduleMode === 'INTERVAL'} disabled={saving} label={i18nAttribute("定时执行识别")} onChange={(checked) => setPolicy({ ...policy, enabled: checked, scheduleMode: checked ? 'INTERVAL' : 'MANUAL' })} />)}
        {policy.enabled && policy.scheduleMode === 'INTERVAL' ? settingRow(i18nAttribute('执行间隔'), i18nAttribute('建议至少 30 分钟，避免对外部数据源产生过密请求。'), <Select value={String(policy.intervalMinutes)} options={intervalOptions} disabled={saving} ariaLabel={i18nAttribute("识别任务执行间隔")} onChange={(value) => setPolicy({ ...policy, intervalMinutes: Number(value) })} className="min-w-36" triggerClassName="!border-[#DCD7D1] !text-[#393632]" />) : null}
        {settingRow(i18nAttribute('新增后自动执行'), i18nAttribute('仅处理开启此设置之后新增的读物，历史书库不会被一次性加入。'), <Toggle checked={policy.autoRunOnNew} disabled={saving} label={i18nAttribute("新增后自动执行")} onChange={(autoRunOnNew) => setPolicy({ ...policy, autoRunOnNew })} />)}
        {settingRow(i18nAttribute('元数据变化自动保存到旁车 OPF'), i18nAttribute('开启后，仅观察之后发生的图书和资源元数据变化；异步生成 OPF 和独立封面，源图书资产始终保持不变。关闭后不再新增任务，已排队任务会继续完成。'), <Toggle checked={policy.writeMetadataToFiles} disabled={saving} label={i18nAttribute('元数据变化自动保存到旁车 OPF')} onChange={(writeMetadataToFiles) => setPolicy({ ...policy, writeMetadataToFiles })} />)}
        {policy.writeMetadataToFiles && opfQueue ? settingRow(i18nAttribute('OPF 保存队列'), i18nAttribute('当前待处理 {value0} / {value1} 个目标；达到容量时，新变更仍会保存到书库，但该批 OPF 任务会被丢弃并记录系统警告。', { value0: opfQueue.pendingTargets, value1: opfQueue.capacity }), <span className="shrink-0 text-sm font-semibold text-[#625D57]">{Math.round(opfQueue.utilization * 100)}%</span>) : null}
        {settingRow(i18nAttribute('本地元数据优先'), i18nAttribute('开启后其他字段仅补缺；AI 可纠正未保护的标题和作者。手动应用以勾选字段为准。'), <Toggle checked={policy.preferLocalMetadata} disabled={saving} label={i18nAttribute('本地元数据优先')} onChange={(preferLocalMetadata) => setPolicy({ ...policy, preferLocalMetadata })} />)}
      </div>

      <div className="mt-5 rounded-2xl border border-[#E8E3DD] p-4">
        <div className="text-sm font-semibold text-[#3B3834]"><I18nText>本地元数据识别顺序</I18nText></div>
        <p className="mt-1 text-sm leading-6 text-[#7B756E]"><I18nText>按字段从上到下选择；高优先级来源缺少字段时，才由下一来源补充。</I18nText></p>
        <ol className="mt-3 space-y-2">
          {policy.localMetadataPriority.map((source, index) => (
            <li key={source} className="flex items-center gap-1 rounded-xl bg-[#F8F6F3] px-1 py-2 sm:gap-3 sm:px-3">
              <span className="flex h-6 w-6 items-center justify-center rounded-full bg-white text-xs font-semibold text-[#7B756E]">{index + 1}</span>
              <span className="min-w-0 flex-1 text-sm font-medium text-[#3B3834]">{sourceLabels[source]}</span>
              <Button variant="ghost" className="!min-h-9 !px-2" icon={ArrowUp} disabled={saving || index === 0} aria-label={i18nAttribute('上移{value0}', { value0: sourceLabels[source] })} onClick={() => moveSource(index, -1)} />
              <Button variant="ghost" className="!min-h-9 !px-2" icon={ArrowDown} disabled={saving || index === policy.localMetadataPriority.length - 1} aria-label={i18nAttribute('下移{value0}', { value0: sourceLabels[source] })} onClick={() => moveSource(index, 1)} />
            </li>
          ))}
        </ol>
      </div>

      <div className="mt-5 rounded-2xl bg-[#F8F6F3] p-4">
        <div className="flex items-center gap-2 text-sm font-semibold text-[#3B3834]"><Clock3 size={16} className="text-[#DB4D2D]" /><I18nText>识别范围</I18nText></div>
        <div className="mt-4 grid gap-3 sm:grid-cols-2">
          <label className="flex items-center gap-3 text-sm text-[#625D57]"><input type="checkbox" checked={policy.rules.unrecognized} onChange={(event) => setPolicy({ ...policy, rules: { ...policy.rules, unrecognized: event.target.checked } })} className="h-4 w-4 accent-[#FF5530]" /><I18nText>尚未识别的读物</I18nText></label>
          <label className="flex items-center gap-3 text-sm text-[#625D57]"><input type="checkbox" checked={policy.rules.missingMetadata} onChange={(event) => setPolicy({ ...policy, rules: { ...policy.rules, missingMetadata: event.target.checked } })} className="h-4 w-4 accent-[#FF5530]" /><I18nText>缺少作者或封面</I18nText></label>
        </div>
      </div>

      <div className="mt-5 flex flex-col gap-3 rounded-2xl border border-[#F1D8CF] bg-[#FFF8F5] px-4 py-3 text-sm text-[#8A4C3C] sm:flex-row sm:items-center sm:justify-between">
        <span>{candidateCount === null ? i18nAttribute('暂时无法获取推荐数量') :
          candidateCount === undefined ? i18nAttribute('正在统计推荐图书') :
            i18nAttribute('按已保存的规则，有 {count} 本图书可加入整理队列。', { count: candidateCount })}</span>
        {policy.nextRunAt ? <span className="text-xs"><I18nText>下次执行：</I18nText>{new Date(policy.nextRunAt).toLocaleString(locale)}</span> : null}
      </div>
      <div className="mt-6 flex flex-wrap justify-end gap-3">
        <Button icon={Save} loading={saving} loadingText={i18nAttribute("保存中")} onClick={() => void save()}><I18nText>保存设置</I18nText></Button>
      </div>
    </fieldset>
  );
}
