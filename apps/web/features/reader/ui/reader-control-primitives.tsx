'use client';

import { useId } from 'react';
import { ChevronRight, type LucideIcon } from 'lucide-react';
import type { ComponentProps, CSSProperties, MouseEvent, ReactNode } from 'react';
import { cn } from '../../../components/ui/cn';

export function ReaderTextInput({ className, ...props }: ComponentProps<'input'>) {
  return <input {...props} type="text" className={cn(
    'shuku-reader-control-border min-h-11 min-w-0 appearance-none rounded-xl border bg-transparent px-3 focus-visible:outline-[var(--shuku-reader-accent)]',
    className
  )} />;
}

type ReaderSliderProps = Omit<ComponentProps<'input'>, 'type' | 'min' | 'max' | 'value'> & {
  min: number;
  max: number;
  value: number;
  track?: string;
};

export function ReaderSlider({ min, max, value, track, className, ...props }: ReaderSliderProps) {
  const filled = max > min ? Math.max(0, Math.min(100, (value - min) * 100 / (max - min))) : 0;
  return <input {...props} type="range" min={min} max={max} value={value}
    className={cn('shuku-reader-slider cursor-pointer disabled:cursor-not-allowed disabled:opacity-50', className)}
    style={{ '--reader-slider-fill': filled + '%', '--reader-slider-track': track } as CSSProperties} />;
}

type ReaderControlNavButtonProps = {
  icon: LucideIcon;
  label: string;
  ariaLabel?: string;
  active?: boolean;
  selected?: boolean;
  expanded?: boolean;
  panelTrigger?: string;
  disabled?: boolean;
  layout?: 'dock' | 'navigation';
  onClick: (event: MouseEvent<HTMLButtonElement>) => void;
  dark: boolean;
  className?: string;
};

export function ReaderControlNavButton({ icon: Icon, label, ariaLabel, active = false, selected = false, expanded, panelTrigger, disabled = false, layout = 'navigation', onClick, dark, className }: ReaderControlNavButtonProps) {
  return (
    <button
      type="button"
      aria-label={ariaLabel ?? label}
      aria-pressed={active || undefined}
      aria-expanded={expanded}
      aria-controls={expanded ? 'reader-panel' : undefined}
      data-reader-panel-trigger={panelTrigger}
      disabled={disabled}
      onClick={onClick}
      className={cn(
        'group flex min-w-0 flex-1 rounded-2xl font-medium transition active:scale-[0.97] disabled:pointer-events-none disabled:opacity-35',
        layout === 'dock' ? 'p-1.5 text-[11px] md:w-[4.75rem] md:flex-none' : 'p-1 text-xs',
        selected || active ? 'shuku-reader-accent-text' : '',
        className
      )}
    >
      <span
        data-reader-dock-surface="true"
        data-reader-dock-selection-surface={selected ? 'true' : undefined}
        className={cn(
          'flex h-full min-w-0 w-full flex-col items-center justify-center gap-1 transition-colors',
          layout === 'dock' ? 'rounded-[0.95rem]' : 'rounded-2xl',
          selected
            ? 'shuku-reader-accent-selected'
            : dark ? 'group-hover:bg-white/10' : 'group-hover:bg-stone-900/5'
        )}
      >
        <Icon size={layout === 'dock' ? 19 : 20} strokeWidth={1.8} fill={active ? 'currentColor' : 'none'} />
        <span className="max-w-full text-balance leading-tight max-[380px]:text-[11px]">{label}</span>
      </span>
    </button>
  );
}

type ReaderQuickActionButtonProps = {
  label: string;
  ariaLabel?: string;
  selected?: boolean;
  expanded?: boolean;
  panelTrigger?: string;
  onClick: (event: MouseEvent<HTMLButtonElement>) => void;
  dark: boolean;
  children: ReactNode;
};

export function ReaderQuickActionButton({ label, ariaLabel, selected = false, expanded, panelTrigger, onClick, dark, children }: ReaderQuickActionButtonProps) {
  return (
    <button
      type="button"
      aria-label={ariaLabel ?? label}
      aria-expanded={expanded}
      aria-controls={expanded ? 'reader-panel' : undefined}
      data-reader-panel-trigger={panelTrigger}
      onClick={onClick}
      className={cn(
        'flex min-h-[4.5rem] min-w-0 flex-col items-center justify-center gap-1 rounded-2xl border px-1 text-xs font-medium transition active:scale-[0.97]',
        selected
          ? 'shuku-reader-accent-selected border-current/20'
          : dark ? 'shuku-reader-control-border bg-white/[0.045] hover:bg-white/[0.09]' : 'shuku-reader-control-border bg-white/55 hover:bg-white/80'
      )}
    >
      {children}
      <span className="max-w-full truncate">{label}</span>
    </button>
  );
}

type ReaderSegmentedControlProps<T extends string> = {
  ariaLabel: string;
  ariaDescribedBy?: string;
  value: T;
  options: ReadonlyArray<{ value: T; label: string; icon?: LucideIcon; ariaLabel?: string; disabled?: boolean }>;
  onChange: (value: T) => void;
  dark: boolean;
  disabled?: boolean;
  className?: string;
  behavior?: 'choice' | 'tabs';
};

export function ReaderSegmentedControl<T extends string>({ ariaLabel, ariaDescribedBy, value, options, onChange, dark, disabled = false, className, behavior = 'choice' }: ReaderSegmentedControlProps<T>) {
  return (
    <div
      role={behavior === 'tabs' ? 'tablist' : 'group'}
      aria-label={ariaLabel}
      aria-describedby={ariaDescribedBy}
      aria-disabled={disabled}
      className={cn('reader-setting-segments', disabled && 'opacity-60', className)}
      onKeyDown={behavior === 'tabs' ? (event) => {
        if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
        const tabs = Array.from(event.currentTarget.querySelectorAll<HTMLButtonElement>('[role="tab"]:enabled'));
        if (!tabs.length) return;
        event.preventDefault();
        event.stopPropagation();
        const index = tabs.indexOf(document.activeElement as HTMLButtonElement);
        const next = event.key === 'Home' ? 0 : event.key === 'End' ? tabs.length - 1
          : (index + (event.key === 'ArrowRight' ? 1 : -1) + tabs.length) % tabs.length;
        tabs[next].focus({ preventScroll: true });
        tabs[next].click();
      } : undefined}
    >
      {options.map((option) => {
        const Icon = option.icon;
        const selected = value === option.value;
        const tone = selected
          ? dark ? 'shuku-reader-accent-selected shadow-sm' : 'shuku-reader-accent-text bg-white shadow-sm'
          : dark ? 'opacity-65 hover:bg-white/[0.07] hover:opacity-100' : 'opacity-70 hover:bg-white/55 hover:opacity-100';
        return (
          <button
            key={option.value}
            type="button"
            role={behavior === 'tabs' ? 'tab' : undefined}
            aria-label={option.ariaLabel ?? option.label}
            aria-pressed={behavior === 'choice' ? selected : undefined}
            aria-selected={behavior === 'tabs' ? selected : undefined}
            tabIndex={behavior === 'tabs' && !selected ? -1 : undefined}
            disabled={disabled || option.disabled}
            onClick={() => onChange(option.value)}
            className={cn(
              'transition active:scale-[0.97] disabled:pointer-events-none motion-reduce:transition-none',
              !disabled && option.disabled && 'opacity-35'
            )}
          >
            <span className={cn('gap-1', tone)}>
              {Icon ? <Icon aria-hidden="true" className="shrink-0" size={15} strokeWidth={1.8} /> : null}
              <span className="min-w-0 text-balance">{option.label}</span>
            </span>
          </button>
        );
      })}
    </div>
  );
}

export function ReaderSettingLabel({ icon: Icon, children, className }: {
  icon: LucideIcon; children: ReactNode; className?: string;
}) {
  return <span className={cn('reader-setting-label', className)}>
    <Icon aria-hidden="true" strokeWidth={1.75}/><span className="min-w-0">{children}</span>
  </span>;
}

export function DetailLink({ icon, title, summary, description, open, disabled }: {
  icon: LucideIcon; title: string; summary?: string; description?: string; open: () => void; disabled?: boolean;
}) {
  const valueId = useId();
  const hintId = useId();
  const describedBy = [summary && valueId, description && hintId].filter(Boolean).join(' ');
  return <button type="button" className="reader-setting-row hover:bg-current/5 active:bg-current/10 disabled:opacity-50"
    disabled={disabled} aria-label={title} aria-haspopup="dialog" aria-describedby={describedBy || undefined}
    onClick={(event) => { event.currentTarget.focus({ preventScroll: true }); open(); }}>
    <ReaderSettingLabel icon={icon} className="flex-1">{title}
      {description && <span id={hintId} className="mt-0.5 block text-xs opacity-75">{description}</span>}
    </ReaderSettingLabel>
    {summary && <span id={valueId} data-i18n-skip className="reader-setting-value max-w-[48%] truncate opacity-70">{summary}</span>}
    <ChevronRight aria-hidden="true" className="-ml-1 size-[var(--visual-component-reader-controls-setting-chevron-size)] shrink-0 opacity-45"/>
  </button>;
}

export function ReaderToggleRow({ icon, label, description, checked, disabled = false, onChange }: {
  icon: LucideIcon;
  label: string;
  description?: string;
  checked: boolean;
  disabled?: boolean;
  onChange: (checked: boolean) => void;
}) {
  const descriptionId = useId();
  return (
    <label className={cn('reader-setting-row', disabled ? 'opacity-50' : 'cursor-pointer hover:bg-current/5')}>
      <ReaderSettingLabel icon={icon} className="flex-1">{label}
        {description && <span id={descriptionId} className="mt-0.5 block text-xs leading-4 opacity-75">{description}</span>}
      </ReaderSettingLabel>
      <input type="checkbox" aria-label={label} className="peer sr-only" checked={checked} disabled={disabled}
        aria-describedby={description ? descriptionId : undefined} onChange={(event) => onChange(event.target.checked)} />
      <span data-reader-toggle-control="true" aria-hidden="true"
        className={cn('reader-setting-switch transition-colors peer-focus-visible:ring-2 motion-reduce:transition-none', checked && 'shuku-reader-accent-toggle')}>
        <span data-reader-toggle-knob="true" className="rounded-full bg-white shadow-sm transition-transform motion-reduce:transition-none" />
      </span>
    </label>
  );
}
