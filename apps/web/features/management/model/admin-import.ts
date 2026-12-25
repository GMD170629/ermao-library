import { catalogHref } from './admin-catalog';

export const pageSize = 20;
export function taskHref(taskId: string | null, libraryId = '', query?: {
  keyword?: string; state?: string; pageSize?: number; p?: number;
}) {
  return catalogHref('tasks', { taskId: taskId || undefined, libraryId, ...query });
}

export const moveLabels = {
  QUEUED: '等待移动',
  PREPARING: '正在移动',
  FILES_PUBLISHED: '文件已移动',
  INDEX_UPDATED: '正在更新索引',
  COMPLETED: '移动完成',
  PARTIAL: '部分完成',
  FAILED: '移动失败',
  CANCELLED: '已取消',
  RECOVERY_REQUIRED: '需要人工核查'
} as const;

export function moving(status: string) {
  return ['QUEUED', 'PREPARING', 'FILES_PUBLISHED', 'INDEX_UPDATED'].includes(status);
}

export function moveProblem(code: string) {
  switch (code) {
    case 'DESTINATION_EXISTS':
    case 'DESTINATION_COLLISION':
    case 'PORTABLE_NAME_COLLISION':
    case 'OVERLAPPING_TARGETS':
      return '存在同名文件或目录，请更换目标名称。';
    case 'SOURCE_DESTINATION_OVERLAP': return '目标不能与原路径相同，也不能选在原目录内部。';
    case 'INVALID_RELATIVE_PATH':
    case 'PATH_TOO_LONG':
    case 'PATH_TOO_DEEP':
    case 'RESERVED_OPERATION_PATH':
    case 'INVALID_FILE_NAME':
      return '请使用书库内的相对路径，检查名称和路径长度。';
    case 'EXTENSION_CHANGE': return '改名时请保留原文件扩展名。';
    case 'DESTINATION_INDEX_CHANGED':
    case 'DESTINATION_PARENT_NOT_INDEXED':
      return '目标目录与索引不一致，请先扫描书库并刷新。';
    case 'COMPLETE_BOOK_UNIT_REQUIRED':
    case 'COMPLETE_RESOURCE_UNIT_REQUIRED':
      return '该操作会改变图书或分卷的归属，请选择完整图书目录或其他位置。';
    case 'SHARED_SIDECAR_REQUIRES_DIRECTORY_MOVE':
    case 'SIDECAR_COVER_REQUIRES_DIRECTORY_MOVE':
    case 'SHARED_COVER_REQUIRES_DIRECTORY_MOVE':
    case 'AMBIGUOUS_SIDECAR':
      return '关联文件可能与其他图书共用，请检查并移动完整目录。';
    case 'DIRECTORY_NOT_WRITABLE':
    case 'READ_ONLY_FILESYSTEM':
      return '目录不可写，请检查书库挂载和写入权限。';
    case 'MOVE_PLAN_REQUIRES_REFRESH':
    case 'PLAN_EXPIRED':
    case 'SOURCE_CHANGED':
    case 'DESTINATION_CHANGED':
    case 'SOURCE_INDEX_CHANGED':
      return '移动未完成，请检查原文件和目标目录。';
    case 'RESOURCE_NOT_FOUND':
    case 'AUTHORIZATION_REVOKED':
      return '书库、文件或任务已不可用，请检查访问权限。';
    case 'INVENTORY_LIMIT': return '本次移动的文件过多或体积过大，请缩小范围。';
    case 'SPECIAL_FILE_UNSUPPORTED':
    case 'NESTED_MOUNT_UNSUPPORTED':
    case 'HARDLINK_MOVE_UNSUPPORTED':
      return '包含链接、特殊文件或其他挂载点，无法安全移动。';
    default: return '无法移动，请检查文件、关联资源和目录权限。';
  }
}
