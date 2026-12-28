export { RESOURCE_DETAIL_LIST_PAGE_SIZE } from './model/resource-detail';
export { assetDownloadUrl, uploadResourceCover, fetchResourceDetail, fetchBook, fetchLibraryResource, mapBookView, mapReadableResourceView } from './api/client';
export { BookMetadataEditor } from './ui/book-metadata-editor';
export {
  BookActionController,
  type BookActionMenuRequest,
  type BookActionTarget
} from './ui/book-action-controller';
export {
  bookReadingStatus,
  resumeResourceForBook,
  type BookReadingStatus
} from './model/book-action-menu';
export { bookContentRanks } from './model/book-contents';
