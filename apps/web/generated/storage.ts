/* eslint-disable */
// AUTO-GENERATED from the storage FastAPI OpenAPI contract.
// Run pnpm --filter @shuku/web generate:storage-api; do not edit by hand.

export type CategoryUsage = {
  id: "program" | "database" | "images" | "cache" | "logs" | "updates" | "uploads" | "other";
  sizeBytes: number;
  clearable: boolean;
};

export type UsagePayload = {
  root: string;
  sampledAt: string;
  categories: Array<CategoryUsage>;
};
