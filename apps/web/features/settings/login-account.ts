/** Count Unicode code points after the same normalization as the API. */
export function exceedsAccountLimit(value: string, original?: string): boolean {
  const normalized = value.trim().toLowerCase();
  return normalized !== original && Array.from(normalized).length > 16;
}
