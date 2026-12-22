/* eslint-disable */
// AUTO-GENERATED from the management FastAPI OpenAPI contract.
// Run pnpm --filter @shuku/web generate:management-api; do not edit by hand.

export type LibraryAdminAddition = {
  id: string;
  title: string | null;
  author: string | null;
  libraryName: string;
  addedAt: string;
};

export type LibraryAdminAsset = {
  id: string;
  canDownload: boolean;
  path: string;
  sizeBytes: number | null;
  role: "PRIMARY" | "TRACK" | "PAGE" | "SIDECAR" | "SUPPLEMENT";
  state: "PENDING" | "READY" | "FAILED";
};

export type LibraryAdminAssets = {
  items: Array<LibraryAdminAsset>;
  hasMore: boolean;
};

export type LibraryAdminBook = {
  id: string;
  title: string;
  author?: string | null;
  gradient?: string;
  coverStatus: string;
  coverUrl: string;
  seriesName?: string | null;
  tags?: Array<string>;
  resourceImportSummary?: ResourceImportSummary;
  statusValue: "UNREAD" | "READING" | "FINISHED";
  lastReadAt?: string | null;
  importedAt?: string | null;
  libraryName: string;
  seriesIndex: number | null;
  formats: Array<string>;
};

export type LibraryAdminBookCount = {
  id: string;
  name: string;
  books: number;
};

export type LibraryAdminCandidate = {
  id: string;
  title: string;
  author: string | null;
  libraryName: string;
  unrecognized: boolean;
  missingMetadata: boolean;
};

export type LibraryAdminCandidates = {
  items: Array<LibraryAdminCandidate>;
  total: number;
};

export type LibraryAdminChange = {
  kind: "added" | "metadata" | "scanned" | "scan_failed";
  id: string;
  libraryName: string;
  at: string;
  title: string | null;
  author: string | null;
};

export type LibraryAdminChanges = {
  items: Array<LibraryAdminChange>;
  hasMore: boolean;
};

export type LibraryAdminCollectionStats = {
  libraries: Array<LibraryAdminBookCount>;
  formats: Array<LibraryAdminFormat>;
  authors: LibraryAdminRanking;
  series: LibraryAdminRanking;
  tags: LibraryAdminRanking;
};

export type LibraryAdminCollectionTrend = {
  previous: number;
  points: Array<LibraryAdminTrendPoint>;
  selected: string | null;
  items: Array<LibraryAdminAddition>;
};

export type LibraryAdminCounts = {
  failed: number;
  review: number;
  unreadable: number;
  author: number;
  cover: number;
};

export type LibraryAdminDisk = {
  totalBytes: number;
  freeBytes: number;
};

export type LibraryAdminDuplicateGroup = {
  key: string;
  books: number;
  members: Array<LibraryAdminDuplicateMember>;
};

export type LibraryAdminDuplicateMember = {
  id: string;
  title: string;
  author: string | null;
  libraryName: string;
  path: string;
};

export type LibraryAdminDuplicates = {
  items: Array<LibraryAdminDuplicateGroup>;
  hasMore: boolean;
};

export type LibraryAdminEdition = {
  id: string;
  title: string;
  author: string | null;
  libraryName: string;
  path: string;
  seriesName: string | null;
  seriesIndex: number | null;
  importedAt: string;
  ready: number;
  resources: Array<LibraryAdminEditionResource>;
};

export type LibraryAdminEditionResource = {
  title: string | null;
  format: string;
  publisher: string | null;
  isbn: string | null;
  published: string | null;
  language: string | null;
  pages: number | null;
};

export type LibraryAdminEditions = {
  items: Array<LibraryAdminEdition>;
  hasMore: boolean;
};

export type LibraryAdminEntry = {
  id: string;
  name: string;
  physicalKind: SourceNodePhysicalKind;
  observedSizeBytes: number | null;
};

export type LibraryAdminField = {
  id: string;
  name: string;
  kind: "TEXT" | "NUMBER" | "DATE" | "BOOLEAN";
  revision: number;
  filled: number;
};

export type LibraryAdminFieldBook = {
  id: string;
  title: string;
  author: string | null;
  libraryName: string;
  value: string | null;
};

export type LibraryAdminFieldBooks = {
  field: LibraryAdminField;
  items: Array<LibraryAdminFieldBook>;
  total: number;
};

export type LibraryAdminFieldResult = {
  id: string;
};

export type LibraryAdminFieldValues = {
  revision: number;
  bookIds: Array<string>;
  value: string | null;
};

export type LibraryAdminFields = {
  items: Array<LibraryAdminField>;
  total: number;
};

export type LibraryAdminFileBatch = {
  total: number | null;
  checked: number;
  textSamples: number;
  nextCursor: string | null;
  items: Array<LibraryAdminFileFinding>;
};

export type LibraryAdminFileCount = {
  band: "xs" | "sm" | "md" | "lg" | "xl";
  minBytes: number;
  files: number;
  sizeBytes: number;
};

export type LibraryAdminFileFinding = {
  bookId: string;
  title: string;
  libraryName: string;
  path: string;
  issue: "missing" | "root" | "unavailable" | "changed" | "empty" | "archive" | "pdf" | "mobi" | "blank" | "encoding";
};

export type LibraryAdminFolder = {
  path: string;
  upId: string | null;
  total: number;
  canMove: boolean;
  items: Array<LibraryAdminEntry>;
};

export type LibraryAdminFormat = {
  format: string;
  count: number;
};

export type LibraryAdminGroup = {
  key: string;
  title: string;
  books: number;
  libraries: number;
  author: string | null;
  authors: number;
};

export type LibraryAdminGroups = {
  items: Array<LibraryAdminGroup>;
  hasMore: boolean;
};

export type LibraryAdminHealthBook = {
  id: string;
  title: string;
  author: string | null;
  libraryName: string;
  issues: Array<"title" | "author" | "cover" | "description" | "tags" | "seriesIndex" | "unreadable" | "failed" | "empty" | "pages" | "audio">;
};

export type LibraryAdminHealthCount = {
  issue: "title" | "author" | "cover" | "description" | "tags" | "seriesIndex" | "unreadable" | "failed" | "empty" | "pages" | "audio";
  count: number;
};

export type LibraryAdminHealthReport = {
  items: Array<LibraryAdminHealthBook>;
  counts: Array<LibraryAdminHealthCount>;
  affected: number;
  total: number;
};

export type LibraryAdminHistory = {
  items: Array<LibraryAdminOperation>;
  total: number;
  actions: Array<string>;
  ownOnly: boolean;
};

export type LibraryAdminIndex = {
  id: string;
  name: string;
  enabled: boolean;
  books: number;
  files: number;
  ready: number;
  pending: number;
  failed: number;
  activeTasks: number;
  scanTaskId: string | null;
  scanState: "QUEUED" | "RUNNING" | "FAILED" | "SUCCEEDED" | null;
  lastScan: string | null;
};

export type LibraryAdminIndexCheck = {
  checked: number;
  staleIds: Array<string>;
  nextAfter: string | null;
};

export type LibraryAdminIndexRepair = {
  libraryId: string;
  bookIds: Array<string>;
};

export type LibraryAdminIndexResult = {
  repaired: number;
};

export type LibraryAdminIndexes = {
  libraries: Array<LibraryAdminIndex>;
};

export type LibraryAdminInventory = {
  users: number;
  libraries: number;
  books: number;
  resources: number;
  shelves: number;
};

export type LibraryAdminIssue = {
  id: string;
  libraryName: string;
  title: string | null;
  at: string;
};

export type LibraryAdminIssues = {
  kind: "import" | "review" | "unreadable" | "author" | "cover";
  items: Array<LibraryAdminIssue>;
  hasMore: boolean;
};

export type LibraryAdminLibraryUsage = {
  id: string;
  name: string;
  files: number;
  sizeBytes: number;
};

export type LibraryAdminMigrationPreview = {
  id: string;
  current: LibraryAdminInventory;
  incoming: LibraryAdminInventory;
  roots: Array<LibraryAdminMigrationRoot>;
};

export type LibraryAdminMigrationRoot = {
  name: string;
  rootPath: string;
  books: number;
  readable: boolean;
};

export type LibraryAdminMove = {
  source: string;
  destination: string;
  id: string;
  libraryId: string;
  libraryName: string;
  createdAtMs: number;
  status: string;
  cancelRequested: boolean;
  errorCode: string | null;
};

export type LibraryAdminMoveConfirmation = {
  libraryId: string;
  planId: string;
};

export type LibraryAdminMovePath = {
  source: string;
  destination: string;
};

export type LibraryAdminMovePreview = {
  planId: string;
  expiresAtMs: number;
  files: number;
  books: number;
  sizeBytes: number;
  directories: Array<string>;
  paths: Array<LibraryAdminMovePath>;
};

export type LibraryAdminMoveRequest = {
  libraryId: string;
  nodeId: string;
  destination: string;
};

export type LibraryAdminMoveResult = {
  operationId: string;
};

export type LibraryAdminMoves = {
  items: Array<LibraryAdminMove>;
  hasMore: boolean;
};

export type LibraryAdminNewField = {
  name: string;
  kind: "TEXT" | "NUMBER" | "DATE" | "BOOLEAN";
};

export type LibraryAdminOperation = {
  id: string;
  action: string;
  summary: string;
  actor: string | null;
  moveId: string | null;
  createdAt: string;
  expiresAt: string | null;
  undoneAt: string | null;
  status: "available" | "undone" | "closed";
};

export type LibraryAdminPublisher = {
  name: string;
  books: number;
  resources: number;
  updatedAt: string;
};

export type LibraryAdminPublisherChange = {
  libraryId?: string | null;
  resourceId?: string | null;
  selection: Array<LibraryAdminPublisherSelection>;
  name: string | null;
};

export type LibraryAdminPublisherResource = {
  id: string;
  bookId: string;
  bookTitle: string | null;
  title: string;
  libraryName: string;
  format: string;
  isbn: string | null;
  updatedAt: string;
};

export type LibraryAdminPublisherResources = {
  items: Array<LibraryAdminPublisherResource>;
  total: number;
};

export type LibraryAdminPublisherResult = {
  updated: number;
};

export type LibraryAdminPublisherSelection = {
  name: string;
  resources: number;
  updatedAt: string;
};

export type LibraryAdminPublishers = {
  items: Array<LibraryAdminPublisher>;
  total: number;
};

export type LibraryAdminRanking = {
  total: number;
  top: Array<LibraryAdminBookCount>;
};

export type LibraryAdminReadingBook = {
  id: string;
  title: string | null;
  author: string | null;
  libraryName: string;
  status: "UNREAD" | "READING" | "FINISHED";
  progressAt: string | null;
  progressPercent: number | null;
};

export type LibraryAdminReadingLibrary = {
  id: string;
  name: string;
  unread: number;
  reading: number;
  finished: number;
};

export type LibraryAdminReadingStats = {
  libraries: Array<LibraryAdminReadingLibrary>;
  items: Array<LibraryAdminReadingBook>;
};

export type LibraryAdminRenameField = {
  revision: number;
  name: string;
};

export type LibraryAdminResource = {
  id: string;
  bookId: string;
  bookTitle: string | null;
  libraryName: string;
  title: string | null;
  format: string;
  path: string;
  enabled: boolean;
  state: "PENDING" | "READY" | "FAILED";
  files: number;
  failedFiles: number;
  sizeBytes: number | null;
};

export type LibraryAdminResources = {
  items: Array<LibraryAdminResource>;
  hasMore: boolean;
};

export type LibraryAdminRun = {
  runId: string;
  queued: number;
};

export type LibraryAdminSelection = {
  bookIds: Array<string>;
};

export type LibraryAdminSourceFile = {
  sourceNodeId: string;
  path: string;
  libraryName: string;
  sizeBytes: number;
  resources: number;
};

export type LibraryAdminSpaceStats = {
  bands: Array<LibraryAdminFileCount>;
  libraries: Array<LibraryAdminLibraryUsage>;
  largestBytes: number;
  items: Array<LibraryAdminSourceFile>;
};

export type LibraryAdminStorage = {
  id: string;
  name: string;
  files: number;
  sizeBytes: number;
  disk: LibraryAdminDisk | null;
};

export type LibraryAdminSummary = {
  id: string;
  name: string;
  enabled: boolean;
  mode: "FLAT" | "VOLUMES";
  books: number;
  added: number;
  formats: Array<LibraryAdminFormat>;
  scanTaskId: string | null;
  lastScan: string | null;
  scanState: "QUEUED" | "RUNNING" | "FAILED" | "SUCCEEDED" | null;
};

export type LibraryAdminTrash = {
  items: Array<LibraryAdminTrashedBook>;
  total: number;
};

export type LibraryAdminTrashRequest = {
  bookIds: Array<string>;
  action: "trash" | "restore";
};

export type LibraryAdminTrashResult = {
  changed: number;
};

export type LibraryAdminTrashedBook = {
  id: string;
  title: string | null;
  author: string | null;
  libraryName: string;
  updatedAt: string;
};

export type LibraryAdminTrendPoint = {
  start: string;
  added: number;
  cumulative: number;
};

export type LibraryAdminVolumeGap = {
  bookId: string | null;
  name: string;
  libraryName: string | null;
  source: "series" | "volumes";
  previous: number;
  following: number;
};

export type LibraryAdminVolumeGaps = {
  items: Array<LibraryAdminVolumeGap>;
  hasMore: boolean;
};

export type LibraryFacetPagePayload = {
  facets: Array<LibraryFacetView>;
  page: number;
  pageSize: number;
  total: number;
  totalPages: number;
};

export type LibraryFacetView = {
  id: string;
  kind: "AUTHOR" | "TAG" | "SERIES";
  name: string;
  normalizedName: string;
  aliases?: Array<string>;
  bookCount: number;
  updatedAt: string;
  editVersion?: string | null;
};

export type MergeLibraryFacetsRequest = {
  kind: "AUTHOR" | "TAG" | "SERIES";
  targetId: string;
  sourceIds: Array<string>;
};

export type MetadataProvider = {
  id: string;
  sourceId: string | null;
  name: string;
  version: string;
  description: string;
  mode: string;
  fields: Array<string>;
  capabilities: Array<string>;
  automaticRateLimit: ProviderAutomaticRateLimit | null;
  configFields: Array<ProviderConfigField>;
  config: {
    [key: string]: string | boolean | number | Array<string> | null | null | undefined;
  };
  configuredSecrets: {
    [key: string]: boolean | null | undefined;
  };
  enabled: boolean;
  priority: number;
  lastTestAt: string | null;
  lastTestStatus: string | null;
  lastError: string | null;
};

export type MetadataProviderOrderItemRequest = {
  providerId: string;
  enabled?: boolean;
};

export type OrganizeJobListBook = {
  id: string;
  title: string;
  author: string;
};

export type OrganizeJobListItem = {
  id: string;
  trigger: string;
  statusCategory: "SUCCESS" | "FAILED" | "RECOGNIZING" | "WAITING";
  issueCodes: Array<string>;
  reasonCodes: Array<string>;
  metadataSources: Array<string>;
  createdAt: string;
  updatedAt: string;
  book: OrganizeJobListBook;
};

export type OrganizeJobsPayload = {
  jobs: Array<OrganizeJobListItem>;
  page: number;
  pageSize: number;
  total: number;
  totalPages: number;
  statusCounts: OrganizeStatusCounts;
  providerNames: {
    [key: string]: string | null | undefined;
  };
};

export type OrganizePolicy = {
  id: string;
  enabled: boolean;
  scheduleMode: "MANUAL" | "INTERVAL";
  intervalMinutes: number;
  autoRunOnNew: boolean;
  autoRunOnNewSince: string | null;
  rules: OrganizeRules;
  writeMetadataToFiles: boolean;
  preferLocalMetadata: boolean;
  localMetadataPriority: Array<"SIDECAR_OPF" | "EMBEDDED" | "PATH">;
  lastScheduledAt: string | null;
  nextRunAt: string | null;
  updatedAt: string;
};

export type OrganizePolicyPayload = {
  policy: OrganizePolicy;
};

export type OrganizeRules = {
  unrecognized: boolean;
  missingMetadata: boolean;
};

export type OrganizeRulesUpdateRequest = {
  unrecognized?: boolean | null;
  missingMetadata?: boolean | null;
};

export type OrganizeStatusCounts = {
  SUCCESS: number;
  FAILED: number;
  RECOGNIZING: number;
  WAITING: number;
};

export type ProviderAutomaticRateLimit = {
  requests: number;
  periodSeconds: number;
};

export type ProviderConfigField = {
  key: string;
  label: string;
  kind: string;
  required: boolean;
  secret: boolean;
  placeholder: string | null;
  help: string | null;
  default: string | boolean | number | Array<string> | null;
};

export type ProviderTestResult = {
  ok: boolean;
  message: string;
};

export type RenameLibraryFacetRequest = {
  name: string;
};

export type ResourceImportSummary = {
  ready?: number;
  pending?: number;
  failed?: number;
  failedFiles?: number;
};

export type SourceNodePhysicalKind = "REGULAR_FILE" | "DIRECTORY" | "SYMLINK" | "OTHER";

export type UpdateMetadataProviderOrderRequest = {
  items: Array<MetadataProviderOrderItemRequest>;
};

export type UpdateMetadataProviderRequest = {
  config?: {
    [key: string]: string | boolean | number | Array<string> | null | null | undefined;
  } | null;
  clearSecrets?: Array<string> | null;
};

export type UpdateOrganizePolicyRequest = {
  enabled?: boolean | null;
  scheduleMode?: string | null;
  intervalMinutes?: number | string | null;
  autoRunOnNew?: boolean | null;
  rules?: OrganizeRulesUpdateRequest | null;
  writeMetadataToFiles?: boolean | null;
  preferLocalMetadata?: boolean | null;
  localMetadataPriority?: Array<string> | null;
};
