import { adminData, check, count, list, record, text } from '@/lib/management-api';

export function request(path: string, signal: AbortSignal, params: Record<string, string> | URLSearchParams = {}) {
  const query = new URLSearchParams(params);
  for (const [name, value] of Array.from(query)) {
    if (!value) query.delete(name);
  }
  return adminData(`/api/management/library/${path}${query.size ? `?${query}` : ''}`, signal);
}

export function resourceFormats(value: unknown) {
  return list(value, (entry) => {
    record(entry);
    return { format: text(entry.format), count: count(entry.count) };
  });
}

export function pageOf<T>(data: unknown, parse: (row: unknown) => T) {
  record(data);
  check(typeof data.hasMore === 'boolean');
  return { items: list(data.items, parse), hasMore: data.hasMore };
}
