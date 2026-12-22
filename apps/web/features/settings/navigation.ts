export const librarySettings = {
  folders: '/settings/library',
  scan: '/settings/library?tab=scan',
  preferences: '/settings/library?tab=preferences',
  fields: '/settings/library?tab=fields'
};

export const serviceSettings = {
  opds: '/settings/services',
  smtp: '/settings/services?tab=smtp',
  mcp: '/settings/services?tab=mcp'
};

export const recognitionSettings = {
  recognition: '/settings/recognition',
  providers: '/settings/recognition?tab=providers'
};

export function scanSettingsHref(libraryId: string) {
  const params = new URLSearchParams({ from: 'index' });
  if (libraryId) params.set('libraryId', libraryId);
  return librarySettings.scan + '&' + params.toString();
}

export function fieldDefinitionsHref(search: string, page = 1) {
  const params = new URLSearchParams();
  if (search) params.set('search', search);
  if (page > 1) params.set('p', String(page));
  return librarySettings.fields + (params.size ? '&' + params.toString() : '');
}
