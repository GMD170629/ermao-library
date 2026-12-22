import type { OrganizePolicy as Policy, UpdateOrganizePolicyRequest } from '@/generated/management';
import { adminData, check, count, id, list, record, timestamp } from '@/lib/management-api';

export type OrganizePolicy = Omit<Policy, 'updatedAt'> & { updatedAt: string | null };
const path = '/api/organize/policy';
const date = (value: unknown) => value === null ? null : timestamp(value);

function flag(value: unknown) {
  check(typeof value === 'boolean');
  return value;
}

function parsePolicy(data: unknown): OrganizePolicy {
  record(data);
  const { policy } = data;
  record(policy);
  record(policy.rules);
  const mode = policy.scheduleMode;
  check(mode === 'MANUAL' || mode === 'INTERVAL');
  const priority = list(policy.localMetadataPriority, (value) => {
    check(value === 'SIDECAR_OPF' || value === 'EMBEDDED' || value === 'PATH');
    return value;
  });
  check(priority.length === 3 && new Set(priority).size === priority.length);
  return {
    id: id(policy.id), enabled: flag(policy.enabled), scheduleMode: mode, intervalMinutes: count(policy.intervalMinutes),
    autoRunOnNew: flag(policy.autoRunOnNew), autoRunOnNewSince: date(policy.autoRunOnNewSince),
    rules: { unrecognized: flag(policy.rules.unrecognized), missingMetadata: flag(policy.rules.missingMetadata) },
    writeMetadataToFiles: flag(policy.writeMetadataToFiles), preferLocalMetadata: flag(policy.preferLocalMetadata),
    localMetadataPriority: priority, lastScheduledAt: date(policy.lastScheduledAt),
    nextRunAt: date(policy.nextRunAt), updatedAt: date(policy.updatedAt)
  };
}

export async function fetchPolicy(signal: AbortSignal) {
  return parsePolicy(await adminData(path, signal));
}

export async function savePolicy(policy: OrganizePolicy, signal: AbortSignal) {
  const { enabled, scheduleMode, intervalMinutes, autoRunOnNew, rules, writeMetadataToFiles, preferLocalMetadata, localMetadataPriority } = policy;
  const body: UpdateOrganizePolicyRequest = {
    enabled, scheduleMode, intervalMinutes, autoRunOnNew, rules, writeMetadataToFiles, preferLocalMetadata, localMetadataPriority
  };
  return parsePolicy(await adminData(path, signal, { method: 'PUT', body }));
}

export async function fetchCandidateCount(signal: AbortSignal) {
  const data = await adminData('/api/organize/candidates', signal);
  record(data);
  record(data.candidates);
  return count(data.candidates.total);
}

export async function fetchOpfQueue(signal: AbortSignal) {
  const data = await adminData('/api/metadata/opf-sync/status', signal);
  record(data);
  const { queue } = data;
  record(queue);
  const { utilization } = queue;
  check(typeof utilization === 'number' && Number.isFinite(utilization) && utilization >= 0);
  return { pendingTargets: count(queue.pendingTargets), capacity: count(queue.capacity), utilization };
}
