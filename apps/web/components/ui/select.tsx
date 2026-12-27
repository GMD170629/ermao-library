'use client';

import { Check, ChevronDown } from 'lucide-react';
import type { KeyboardEvent as ReactKeyboardEvent } from 'react';
import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useI18n } from '../../i18n/provider';
import { cn } from './cn';

export type SelectOption = {
  value: string;
  label: string;
  disabled?: boolean;
  group?: string;
  translate?: boolean;
};

type SelectProps<TValue extends string> = {
  value: TValue;
  options: SelectOption[];
  onChange: (value: TValue) => void;
  placeholder?: string;
  ariaLabel?: string;
  className?: string;
  triggerClassName?: string;
  menuClassName?: string;
  size?: 'sm' | 'md';
  tone?: 'light' | 'blue' | 'dark' | 'setup' | 'reader';
  align?: 'left' | 'right';
  disabled?: boolean;
  menuWidth?: number;
};

const triggerTone = {
  reader: 'shuku-reader-control-border bg-transparent text-inherit hover:bg-current/5 focus-visible:outline-2 focus-visible:outline-[var(--shuku-reader-accent)]',
  light: 'border-[var(--visual-color-app-divider-strong)] bg-[var(--visual-color-app-surface)] text-[var(--visual-color-app-text-primary)] hover:border-[var(--visual-color-app-focus-ring)] hover:bg-[var(--visual-color-app-accent-softer)]',
  blue: 'border-[var(--visual-color-app-focus-ring)] bg-[var(--visual-color-app-surface)] text-[var(--visual-color-app-text-primary)] hover:border-[var(--visual-color-app-focus-ring)] hover:bg-[var(--visual-color-app-accent-softer)]',
  dark: 'border-slate-700 bg-slate-900 text-slate-100 hover:border-slate-500 hover:bg-slate-800',
  setup: 'border-[#B08B6E]/55 bg-[#E8DCC7] text-[#606C38] hover:border-[#C66B3D] hover:bg-[#F2E8D5]/70'
};

const menuTone = {
  reader: 'shuku-reader-control-border bg-[var(--visual-reader-surface)] text-[color:var(--visual-reader-text-primary)] shadow-xl',
  light: 'border-[var(--visual-color-app-divider-strong)] bg-[var(--visual-color-app-surface-raised)] text-[var(--visual-color-app-text-primary)] shadow-xl shadow-stone-200/60',
  blue: 'border-[var(--visual-color-app-focus-ring)] bg-[var(--visual-color-app-surface-raised)] text-[var(--visual-color-app-text-primary)] shadow-xl shadow-orange-100/60',
  dark: 'border-slate-700 bg-slate-900 text-slate-100 shadow-xl shadow-black/30',
  setup: 'border-[#B08B6E]/45 bg-[#E8DCC7] text-[#606C38] shadow-xl shadow-[#606C38]/15'
};

const optionTone = {
  reader: {
    active: 'shuku-reader-accent-selected',
    idle: 'hover:bg-current/5',
    selected: 'shuku-reader-accent-text'
  },
  light: {
    active: 'bg-[var(--visual-color-app-accent-soft)] text-[var(--visual-color-app-brand-accent)]',
    idle: 'text-[var(--visual-color-app-text-secondary)] hover:bg-[var(--visual-color-app-navigation)]',
    selected: 'text-[var(--visual-color-app-brand-accent)]'
  },
  blue: {
    active: 'bg-[var(--visual-color-app-accent-soft)] text-[var(--visual-color-app-brand-accent)]',
    idle: 'text-[var(--visual-color-app-text-secondary)] hover:bg-[var(--visual-color-app-accent-softer)]',
    selected: 'text-[var(--visual-color-app-brand-accent)]'
  },
  dark: {
    active: 'bg-slate-800 text-white',
    idle: 'text-slate-300 hover:bg-slate-800',
    selected: 'text-blue-300'
  },
  setup: {
    active: 'bg-[#C66B3D]/15 text-[#9E4D29]',
    idle: 'text-[#606C38] hover:bg-[#F2E8D5]/80',
    selected: 'text-[#9E4D29]'
  }
};

const groupTone = {
  reader: 'bg-[var(--visual-reader-surface)] text-[color:var(--visual-reader-text-primary)]',
  light: 'bg-[color:color-mix(in_srgb,var(--visual-color-app-surface-raised)_95%,transparent)] text-[var(--visual-color-app-text-tertiary)]',
  blue: 'bg-[color:color-mix(in_srgb,var(--visual-color-app-surface-raised)_95%,transparent)] text-[var(--visual-color-app-text-tertiary)]',
  dark: 'bg-slate-900/95 text-slate-500',
  setup: 'bg-[#E8DCC7]/95 text-[#606C38]/65'
};

type MenuPosition = {
  portalTarget: HTMLElement;
  left: number;
  top: number;
  width: number;
  maxHeight: number;
};

export function Select<TValue extends string>({
  value,
  options,
  onChange,
  placeholder = '请选择',
  ariaLabel,
  className,
  triggerClassName,
  menuClassName,
  size = 'md',
  tone = 'light',
  align = 'left',
  disabled = false,
  menuWidth
}: SelectProps<TValue>) {
  const { t } = useI18n();
  const [open, setOpen] = useState(false);
  const [activeIndex, setActiveIndex] = useState(0);
  const [menuPosition, setMenuPosition] = useState<MenuPosition | null>(null);
  const rootRef = useRef<HTMLDivElement>(null);
  const buttonRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const listboxId = useId();
  const selectedIndex = useMemo(() => options.findIndex((option) => option.value === value), [options, value]);
  const selected = selectedIndex >= 0 ? options[selectedIndex] : null;
  const enabledOptions = options.filter((option) => !option.disabled);

  useEffect(() => {
    if (open) setActiveIndex(selectedIndex >= 0 ? selectedIndex : Math.max(0, options.findIndex((option) => !option.disabled)));
  }, [open, options, selectedIndex]);

  useEffect(() => {
    if (!open) return;
    function closeOnOutside(event: MouseEvent) {
      const target = event.target as Node;
      if (!rootRef.current?.contains(target) && !menuRef.current?.contains(target)) setOpen(false);
    }
    function closeOnEscape(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        event.preventDefault();
        setOpen(false);
        buttonRef.current?.focus();
      }
    }
    document.addEventListener('mousedown', closeOnOutside);
    document.addEventListener('keydown', closeOnEscape);
    return () => {
      document.removeEventListener('mousedown', closeOnOutside);
      document.removeEventListener('keydown', closeOnEscape);
    };
  }, [open]);

  useEffect(() => {
    if (!open) {
      setMenuPosition(null);
      return;
    }
    function positionMenu() {
      const trigger = buttonRef.current;
      if (!trigger) return;
      const rect = trigger.getBoundingClientRect();
      const viewportPadding = 12;
      const gap = 8;
      const width = Math.min(menuWidth ?? rect.width, window.innerWidth - viewportPadding * 2);
      const desiredHeight = Math.min(288, options.length * 40 + new Set(options.map((option) => option.group).filter(Boolean)).size * 28 + 12);
      const availableBelow = window.innerHeight - rect.bottom - gap - viewportPadding;
      const availableAbove = rect.top - gap - viewportPadding;
      const openUpwards = availableBelow < Math.min(desiredHeight, 176) && availableAbove > availableBelow;
      const maxHeight = Math.max(112, Math.min(desiredHeight, openUpwards ? availableAbove : availableBelow));
      const renderedHeight = Math.min(desiredHeight, maxHeight);
      const preferredLeft = align === 'right' ? rect.right - width : rect.left;
      const left = Math.max(viewportPadding, Math.min(preferredLeft, window.innerWidth - width - viewportPadding));
      const top = openUpwards ? Math.max(viewportPadding, rect.top - gap - renderedHeight) : rect.bottom + gap;
      // Keep menus inside the modal top layer and its interactive subtree.
      const portalTarget = trigger.closest<HTMLElement>('dialog[open], [data-select-portal]');
      setMenuPosition({ left, top, width, maxHeight, portalTarget: portalTarget ?? document.body });
    }
    positionMenu();
    window.addEventListener('resize', positionMenu);
    window.addEventListener('scroll', positionMenu, true);
    return () => {
      window.removeEventListener('resize', positionMenu);
      window.removeEventListener('scroll', positionMenu, true);
    };
  }, [align, menuWidth, open, options]);

  function moveActive(direction: 1 | -1) {
    if (enabledOptions.length === 0) return;
    const currentEnabledIndex = enabledOptions.findIndex((option) => option.value === options[activeIndex]?.value);
    const nextEnabled = enabledOptions[(currentEnabledIndex + direction + enabledOptions.length) % enabledOptions.length];
    setActiveIndex(options.findIndex((option) => option.value === nextEnabled.value));
  }

  function commit(nextValue: string) {
    const option = options.find((item) => item.value === nextValue);
    if (!option || option.disabled) return;
    onChange(nextValue as TValue);
    setOpen(false);
    buttonRef.current?.focus();
  }

  function onKeyDown(event: ReactKeyboardEvent<HTMLButtonElement>) {
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault();
      if (!open) {
        setOpen(true);
        return;
      }
      moveActive(event.key === 'ArrowDown' ? 1 : -1);
    }
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      if (!open) {
        setOpen(true);
        return;
      }
      commit(options[activeIndex]?.value);
    }
  }

  return (
    <div ref={rootRef} className={cn('relative inline-flex', tone === 'reader' ? 'min-w-0' : 'min-w-[132px]', className)}>
      <button
        ref={buttonRef}
        type="button"
        disabled={disabled}
        aria-haspopup="listbox"
        aria-expanded={open}
        aria-controls={listboxId}
        aria-label={ariaLabel ? t(ariaLabel) : undefined}
        onClick={() => setOpen((next) => !next)}
        onKeyDown={onKeyDown}
        className={cn(
          'inline-flex w-full items-center justify-between gap-3 rounded-[12px] border font-medium outline-none transition focus:border-[var(--visual-color-app-focus-ring)] focus:ring-4 focus:ring-[var(--visual-color-app-focus-ring)] disabled:cursor-not-allowed disabled:opacity-50',
          size === 'sm' ? 'h-9 px-3 text-xs' : 'h-11 px-4 text-sm',
          triggerTone[tone],
          triggerClassName
        )}
      >
        <span data-i18n-skip={selected?.translate === false ? '' : undefined} className="truncate">
          {selected ? (selected.translate === false ? selected.label : t(selected.label)) : t(placeholder)}
        </span>
        <ChevronDown size={16} className={cn('shrink-0 transition', open && 'rotate-180')} />
      </button>
      {open && menuPosition ? createPortal(
        <div
          ref={menuRef}
          id={listboxId}
          role="listbox"
          tabIndex={-1}
          style={{
            left: menuPosition.left,
            top: menuPosition.top,
            width: menuPosition.width,
            maxHeight: menuPosition.maxHeight
          }}
          className={cn(
            'fixed z-[120] overflow-auto overscroll-contain rounded-2xl border p-1.5',
            menuTone[tone],
            menuClassName
          )}
        >
          {options.map((option, index) => {
            const isSelected = option.value === value;
            const isActive = index === activeIndex;
            return (
              <div key={option.value}>
                {option.group && option.group !== options[index - 1]?.group ? (
                  <div className={cn('sticky top-0 z-10 px-3 pb-1 pt-2 text-[11px] font-semibold tracking-[0.08em]', groupTone[tone])}>{t(option.group)}</div>
                ) : null}
                <button
                  type="button"
                  role="option"
                  aria-selected={isSelected}
                  disabled={option.disabled}
                  onMouseMove={() => setActiveIndex(index)}
                  onClick={() => commit(option.value)}
                  className={cn(
                    'flex w-full items-center justify-between gap-3 rounded-xl px-3 py-2 text-left text-sm outline-none transition disabled:cursor-not-allowed disabled:opacity-40',
                    isActive ? optionTone[tone].active : optionTone[tone].idle,
                    isSelected && optionTone[tone].selected
                  )}
                >
                  <span data-i18n-skip={option.translate === false ? '' : undefined} className="truncate">
                    {option.translate === false ? option.label : t(option.label)}
                  </span>
                  {isSelected ? <Check size={15} className="shrink-0" /> : <span className="h-[15px] w-[15px] shrink-0" />}
                </button>
              </div>
            );
          })}
        </div>
      , menuPosition.portalTarget) : null}
    </div>
  );
}
