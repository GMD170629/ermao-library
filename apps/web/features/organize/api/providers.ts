import type {
  MetadataProvider, ProviderConfigField, ProviderTestResult, UpdateMetadataProviderOrderRequest, UpdateMetadataProviderRequest
} from '@/generated/management';
import { adminData, check, count, id, list, optional, record, text, timestamp } from '@/lib/management-api';

type ProviderOption = Pick<MetadataProvider, 'id' | 'name' | 'enabled' | 'priority' | 'mode'>;
export type Provider = Omit<MetadataProvider, 'sourceId' | 'capabilities' | 'configFields'> & {
  configFields: Omit<ProviderConfigField, 'default'>[];
};

export function missingProviderFields(provider: Provider, config = provider.config, cleared: string[] = []) {
  return provider.configFields.filter((field) =>
    field.required && !String(config[field.key] ?? '').trim() &&
    !(field.secret && provider.configuredSecrets[field.key] && !cleared.includes(field.key))
  );
}

function option(row: unknown, brief = false): ProviderOption {
  record(row);
  check(typeof row.enabled === 'boolean');
  return {
    id: id(row.id), name: id(row.name), enabled: row.enabled,
    // The compact list used by manual recognition can omit its sort key.
    priority: brief && row.priority === undefined ? Number.MAX_SAFE_INTEGER : count(row.priority),
    mode: row.mode === undefined ? '' : text(row.mode)
  };
}

function configValue(value: unknown) {
  if (value === null || typeof value === 'string' || typeof value === 'boolean') return value;
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  return list(value, text);
}

function parseProvider(row: unknown): Provider {
  record(row);
  const configFields = list(row.configFields, (item) => {
    record(item);
    const { required, secret } = item;
    check(typeof required === 'boolean' && typeof secret === 'boolean');
    return {
      key: id(item.key), kind: id(item.kind), label: id(item.label), required, secret,
      help: optional(item.help ?? null), placeholder: optional(item.placeholder ?? null)
    };
  });
  record(row.config);
  record(row.configuredSecrets);
  const secrets = new Set(configFields.filter((field) => field.secret).map((field) => field.key));
  const config = Object.fromEntries(Object.entries(row.config)
    .filter(([key]) => !secrets.has(key)).map(([key, value]) => [key, configValue(value)]));
  const configuredSecrets = Object.fromEntries(Object.entries(row.configuredSecrets).map(([key, value]) => {
    check(typeof value === 'boolean');
    return [key, value];
  }));
  let automaticRateLimit = null;
  if (row.automaticRateLimit !== null) {
    record(row.automaticRateLimit);
    const { requests, periodSeconds } = row.automaticRateLimit;
    check(count(requests) > 0 && typeof periodSeconds === 'number' && Number.isFinite(periodSeconds) && periodSeconds > 0);
    automaticRateLimit = { requests: count(requests), periodSeconds };
  }
  return {
    ...option(row), version: text(row.version), description: text(row.description), fields: list(row.fields ?? [], text),
    configFields, config, configuredSecrets, automaticRateLimit,
    lastTestAt: row.lastTestAt === null ? null : timestamp(row.lastTestAt),
    lastTestStatus: optional(row.lastTestStatus), lastError: optional(row.lastError)
  };
}

async function providerList<T extends ProviderOption>(
  parse: (row: unknown) => T, signal?: AbortSignal, order?: UpdateMetadataProviderOrderRequest
) {
  const data = order
    ? await adminData('/api/metadata/provider-order', signal, { method: 'PUT', body: order })
    : await adminData('/api/metadata/providers', signal);
  record(data);
  const providers = list(data.providers, parse);
  check(new Set(providers.map((item) => item.id)).size === providers.length);
  return providers.sort((left, right) => left.priority - right.priority || left.name.localeCompare(right.name));
}

export async function fetchMetadataProviders(signal?: AbortSignal) {
  return { providers: await providerList((row) => option(row, true), signal) };
}

export function fetchProviderSettings(signal: AbortSignal) {
  return providerList(parseProvider, signal);
}

export function saveProviderOrder(providers: Provider[], signal: AbortSignal) {
  return providerList(parseProvider, signal, { items: providers.map(({ id, enabled }) => ({ providerId: id, enabled })) });
}

export async function saveProvider(
  providerId: string, body: UpdateMetadataProviderRequest, signal: AbortSignal
) {
  const data = await adminData(`/api/metadata/providers/${encodeURIComponent(providerId)}`, signal, { method: 'PATCH', body });
  record(data);
  const provider = parseProvider(data.provider);
  check(provider.id === providerId);
  return provider;
}

export async function testProvider(providerId: string, signal: AbortSignal): Promise<{ provider: Provider; result: ProviderTestResult }> {
  const data = await adminData(`/api/metadata/providers/${encodeURIComponent(providerId)}/test`, signal, { method: 'POST' });
  record(data);
  const provider = parseProvider(data.provider);
  record(data.result);
  const { ok, message } = data.result;
  check(provider.id === providerId && typeof ok === 'boolean');
  return { provider, result: { ok, message: text(message) } };
}
