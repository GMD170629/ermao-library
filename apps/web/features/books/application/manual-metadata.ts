import { fetchMetadataProviders } from '../../organize/public';

export async function manualMetadataProviders(signal: AbortSignal) {
  const { providers } = await fetchMetadataProviders(signal);
  // The AI provider runs title and author analysis even for a manual query.
  return providers.filter((provider) => provider.id !== 'ai');
}
