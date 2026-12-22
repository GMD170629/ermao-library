'use client';

import { useSearchParams } from 'next/navigation';
import { ImportTasksPage } from '../../features/import-tasks/import-tasks-page';

export default function Page() {
  const taskId = useSearchParams().get('taskId') || undefined;
  return <ImportTasksPage key={taskId} taskId={taskId} />;
}
