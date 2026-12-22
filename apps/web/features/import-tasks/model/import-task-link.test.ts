import assert from 'node:assert/strict';
import test from 'node:test';
import { filterQuery, readImportFilters } from './import-task-link';

test('task list links keep only valid state, page, size, library and keyword filters', () => {
  const query = new URLSearchParams({
    keyword: '  林间 & 100%  ', state: 'FAILED', pageSize: '20', p: '2',
    libraryId: 'a+b', taskId: 'task', view: 'moves'
  });
  const filters = readImportFilters(query);
  assert.equal(filters.libraryId, 'a+b');
  assert.deepEqual(filterQuery(filters), { keyword: '林间 & 100%', state: 'FAILED', pageSize: 20, p: 2 });
  assert.deepEqual(readImportFilters(new URLSearchParams('state=unknown&p=-10&pageSize=500')), readImportFilters());
  assert.deepEqual(readImportFilters(new URLSearchParams('p=Infinity&pageSize=0&keyword=+')), readImportFilters());
});
