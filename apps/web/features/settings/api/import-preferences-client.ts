export const importPreferenceSettingKeys = {
  allowedExtensions: 'import.allowedExtensions',
  ignorePatterns: 'import.ignorePatterns'
} as const;

export type ImportPreferenceValues = {
  [importPreferenceSettingKeys.allowedExtensions]: string[];
  [importPreferenceSettingKeys.ignorePatterns]: string;
};

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function errorMessage(payload: unknown, fallback: string): string {
  if (!isRecord(payload) || !isRecord(payload.error) || typeof payload.error.message !== 'string') {
    return fallback;
  }
  return payload.error.message;
}

export async function loadImportPreferenceSettings(signal?: AbortSignal): Promise<Record<string, unknown>> {
  const response = await fetch('/api/system-settings', { signal });
  const payload: unknown = await response.json();
  if (!response.ok || !isRecord(payload) || payload.ok !== true) {
    throw new Error(errorMessage(payload, '读取导入偏好失败'));
  }
  if (!isRecord(payload.data) || !isRecord(payload.data.settings)) {
    throw new Error('读取导入偏好失败');
  }
  const settings = payload.data.settings;
  const extensions = settings[importPreferenceSettingKeys.allowedExtensions];
  const patterns = settings[importPreferenceSettingKeys.ignorePatterns];
  if ((extensions !== undefined && (!Array.isArray(extensions) || !extensions.every((value) => typeof value === 'string'))) ||
      (patterns !== undefined && typeof patterns !== 'string')) {
    throw new Error('读取导入偏好失败');
  }
  return settings;
}

export async function saveImportPreferenceSettings(settings: ImportPreferenceValues, signal?: AbortSignal): Promise<void> {
  const response = await fetch('/api/system-settings', {
    method: 'PUT', signal,
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ settings })
  });
  const payload: unknown = await response.json();
  if (!response.ok || !isRecord(payload) || payload.ok !== true) {
    throw new Error(errorMessage(payload, '保存导入偏好失败'));
  }
}
