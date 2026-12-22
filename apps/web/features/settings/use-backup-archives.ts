'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { useConfirm, useToast } from '@/components/ui/feedback';
import { useI18n } from '@/i18n/provider';
import * as backupsApi from './api/backups-client';
import type { BackupItem } from './api/backups-client';

export const restoreConfirmation = 'RESTORE';

export async function restoreArchive(backup: BackupItem, confirmText: string, signal: AbortSignal, saveCurrent = false) {
  if (backup.compatibility.status !== 'compatible' || confirmText !== restoreConfirmation) {
    throw new backupsApi.BackupApiError('无法恢复，请确认版本和确认文本', 'Check compatibility and the confirmation text');
  }
  if (saveCurrent) await backupsApi.createBackup(signal);
  signal.throwIfAborted();
  await backupsApi.restoreBackup(backup.id, signal);
}

export function useBackupArchives(active = true) {
  const { t: i18nAttribute, locale } = useI18n();
  const [loading, setLoading] = useState(active);
  const [backups, setBackups] = useState<BackupItem[]>([]);
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const [backupBusy, setBackupBusy] = useState('');
  const backupUploadInput = useRef<HTMLInputElement>(null);
  const backupListRequest = useRef<AbortController | null>(null);
  const backupActionRequest = useRef<AbortController | null>(null);
  useEffect(() => () => {
    backupListRequest.current?.abort();
    backupActionRequest.current?.abort();
  }, []);
  const confirm = useConfirm();
  const toast = useToast();

  const loadBackups = useCallback(async () => {
    setLoading(true);
    setError('');
    backupListRequest.current?.abort();
    const controller = new AbortController();
    backupListRequest.current = controller;
    try {
      const backups = await backupsApi.loadBackups(controller.signal);
      if (!controller.signal.aborted) setBackups(backups);
    } catch (error) {
      if (!controller.signal.aborted) {
        setBackups([]);
        setError(backupsApi.backupErrorMessage(error, locale));
      }
    } finally {
      if (!controller.signal.aborted) setLoading(false);
    }
  }, [locale]);

  useEffect(() => {
    if (active) void loadBackups();
    return () => backupListRequest.current?.abort();
  }, [active, loadBackups]);

  async function runBackupAction(key: string, operation: (signal: AbortSignal) => Promise<string>) {
    if (backupActionRequest.current) return;
    const controller = new AbortController();
    backupActionRequest.current = controller;
    setError('');
    setMessage('');
    setBackupBusy(key);
    try {
      const result = await operation(controller.signal);
      if (controller.signal.aborted) return;
      setMessage(result);
      toast.success(result);
      if (!key.startsWith('restore:')) await loadBackups();
    } catch (error) {
      if (!controller.signal.aborted) {
        const reason = backupsApi.backupErrorMessage(error, locale);
        setError(reason);
        toast.error(i18nAttribute('备份操作未完成'), reason);
      }
    } finally {
      if (!controller.signal.aborted) setBackupBusy('');
      if (backupActionRequest.current === controller) backupActionRequest.current = null;
    }
  }

  async function createBackup(onCreated?: (item: BackupItem) => void) {
    await runBackupAction('create', async (signal) => {
      const backup = await backupsApi.createBackup(signal);
      if (!signal.aborted) onCreated?.(backup);
      return i18nAttribute('备份已创建');
    });
  }

  async function uploadBackup(file: File, onUploaded?: (item: BackupItem) => void) {
    await runBackupAction('upload', async (signal) => {
      const backup = await backupsApi.uploadBackup(file, signal);
      if (!signal.aborted) onUploaded?.(backup);
      return i18nAttribute('备份已上传：{filename}', { filename: backup.filename });
    });
  }

  function downloadBackup(backup: BackupItem) {
    window.location.href = backupsApi.backupDownloadUrl(backup.id);
  }

  async function restoreBackup(backup: BackupItem) {
    if (backup.compatibility.status !== 'compatible' || backupActionRequest.current) return;
    const first = await confirm({
      title: '恢复备份',
      description: '恢复将覆盖所有书库、用户账号、系统设置和阅读数据，原始读物文件会保留。是否继续？',
      confirmLabel: '继续恢复',
      tone: 'danger'
    });
    if (!first) return;
    const confirmText = window.prompt(i18nAttribute('二次确认：请输入 RESTORE 恢复备份 {value0}', { value0: backup.filename }));
    if (confirmText !== restoreConfirmation) {
      setError('恢复已取消：确认文本不匹配');
      toast.info('恢复已取消', '确认文本不匹配');
      return;
    }
    await runBackupAction(`restore:${backup.id}`, async (signal) => {
      await restoreArchive(backup, confirmText, signal);
      return i18nAttribute('备份已恢复，原始读物文件未被删除');
    });
  }

  async function deleteBackup(backup: BackupItem) {
    const confirmed = await confirm({
      title: '删除备份',
      description: `删除备份 ${backup.filename}？`,
      confirmLabel: '删除',
      tone: 'danger'
    });
    if (!confirmed) return;
    await runBackupAction(`delete:${backup.id}`, async (signal) => {
      await backupsApi.deleteBackup(backup.id, signal);
      return i18nAttribute('备份已删除');
    });
  }

  return {
    backups, loading, message, error, backupBusy, backupUploadInput, loadBackups,
    createBackup, uploadBackup, downloadBackup, restoreBackup, deleteBackup
  };
}
