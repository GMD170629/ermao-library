import assert from 'node:assert/strict';
import test from 'node:test';
import { parseLinks, stage, type Task } from './transport';
import { isDirectoryInside } from '../../components/directory/target-directory-policy';

const item: Task = {
  origin: 'WEB',
  id: 'id',
  libraryId: 'library',
  libraryName: 'books',
  targetDirectory: 'nested',
  sessionId: null,
  fileCount: 1,
  displayName: 'book.txt',
  transferStatus: 'PUBLISHED',
  importStatus: null,
  errorCode: null,
  totalBytes: 24,
  transferredBytes: 24,
};

test('publication and import are separate; failed batches do not appear complete', () => {
  assert.equal(stage(item), 'import');
  assert.equal(stage({ ...item, importStatus: 'SUCCEEDED' }), 'done');
  assert.equal(stage({ ...item, errorCode: 'SCAN_REGISTRATION_FAILED' }), 'error');
  assert.equal(stage({ ...item, importStatus: 'PARTIAL' }), 'error');
  assert.equal(stage({ ...item, transferStatus: 'PAUSED' }), 'active');
});
test('each protocol error keeps its original line number', () => {
  const links = parseLinks(
    'https://example.com/file%20one.pdf\n\nftp://example.com/x\nhttp://example.com/b.epub',
  );
  assert.equal(links.length, 3);
  assert.equal(links[0].name, 'file one.pdf');
  assert.equal(links[1].invalid, 3);
  assert.equal(links[2].invalid, 0);
});
test('directory policy accepts children on either host without matching sibling prefixes', () => {
  assert.ok(isDirectoryInside('C:\\books', 'C:\\books\\nested'));
  assert.ok(isDirectoryInside('/books', '/books/nested'));
  assert.ok(!isDirectoryInside('C:\\books', 'C:\\books-copy'));
});
