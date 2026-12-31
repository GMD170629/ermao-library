import type { OrganizeJobListItem, OrganizeJobsPayload } from '@/generated/management';
import { adminData, check, count, id, list, optional, record, text, timestamp } from '@/lib/management-api';

const path = '/api/organize/jobs';
const jobPath = (jobId: string) => path + '/' + encodeURIComponent(id(jobId));

function category(value: unknown): OrganizeJobListItem['statusCategory'] {
  check(value === 'SUCCESS' || value === 'FAILED' || value === 'RECOGNIZING' || value === 'WAITING');
  return value;
}

function parseRow(row: unknown): OrganizeJobListItem {
  record(row);
  record(row.book);
  return {
    id: id(row.id), trigger: text(row.trigger), statusCategory: category(row.statusCategory),
    issueCodes: list(row.issueCodes, text), reasonCodes: list(row.reasonCodes, text),
    metadataSources: list(row.metadataSources, text),
    createdAt: timestamp(row.createdAt), updatedAt: timestamp(row.updatedAt),
    book: {
      id: id(row.book.id), title: text(row.book.title), author: text(row.book.author),
      coverUrl: text(row.book.coverUrl)
    }
  };
}

export async function fetchOrganizeJobs(signal: AbortSignal, params: URLSearchParams): Promise<OrganizeJobsPayload> {
  const data = await adminData(path + '?' + params, signal);
  record(data);
  const { statusCounts, providerNames } = data;
  record(statusCounts);
  record(providerNames);
  const jobs = list(data.jobs, parseRow);
  const page = count(data.page);
  const pageSize = count(data.pageSize);
  const total = count(data.total);
  const totalPages = count(data.totalPages);
  check(page >= 1 && page <= totalPages && pageSize > 0 && jobs.length <= Math.min(total, pageSize));
  return {
    jobs, page, pageSize, total, totalPages,
    statusCounts: {
      SUCCESS: count(statusCounts.SUCCESS), FAILED: count(statusCounts.FAILED),
      RECOGNIZING: count(statusCounts.RECOGNIZING), WAITING: count(statusCounts.WAITING)
    },
    providerNames: Object.fromEntries(Object.entries(providerNames).map(([key, value]) => [key, text(value)]))
  };
}

export async function actOnOrganizeJob(signal: AbortSignal, jobId: string, action: 'delete' | 'recognize') {
  const url = jobPath(jobId);
  if (action === 'delete') {
    const data = await adminData(url, signal, { method: 'DELETE' });
    record(data);
    check(data.id === jobId && data.deleted === true);
  } else {
    const data = await adminData(url + '/recognize', signal, { method: 'POST' });
    record(data);
    record(data.job);
    check(data.job.id === jobId);
  }
}

export async function fetchOrganizeJob(signal: AbortSignal, jobId: string) {
  const data = await adminData(jobPath(jobId), signal);
  record(data);
  const job = data.job;
  record(job);
  check(job.id === jobId);
  const book = job.book;
  record(book);
  const seriesIndex = book.seriesIndex ?? null;
  check(seriesIndex === null || (typeof seriesIndex === 'number' && Number.isFinite(seriesIndex)));
  return {
    id: jobId, summary: optional(job.summary), statusCategory: category(job.statusCategory),
    error: optional(job.errorSummary) || optional(job.metadataLookupError), sources: list(job.metadataSources, text),
    updatedAt: job.updatedAt === null ? null : timestamp(job.updatedAt),
    book: {
      id: id(book.id), title: text(book.title), author: optional(book.author ?? null) ?? '',
      description: optional(book.description ?? null) ?? '', tags: list(book.tags ?? [], text),
      seriesName: optional(book.seriesName ?? null), seriesIndex,
      coverUrl: text(book.coverUrl), coverStatus: text(book.coverStatus), gradient: text(book.gradient ?? ''),
      metadataQuality: count(book.metadataQuality), addedAt: book.addedAt == null ? null : timestamp(book.addedAt),
      resources: list(book.resources ?? [], (resource) => {
        record(resource);
        return {
          format: text(resource.format), publishedAt: optional(resource.publishedAt ?? null),
          assets: list(resource.assets, (asset) => {
            record(asset);
            const downloadUrl = text(asset.downloadUrl);
            check(downloadUrl.startsWith('/api/assets/'));
            return { downloadUrl };
          })
        };
      })
    }
  };
}

export type OrganizeJobDetail = Awaited<ReturnType<typeof fetchOrganizeJob>>;
