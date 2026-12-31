import assert from 'node:assert/strict';
import test from 'node:test';
import example from '../../../../../packages/reader-contracts/fixtures/reader-annotations-v1.json';
import searches from '../../../../../packages/reader-contracts/fixtures/reader-text-search-v1.json';
import {
  changedMarkAppearance, changeNote, groupLibraryNotes, markAppearance, noteExport, receiveNotes, resolveNote,
  restyleNote, visibleNotes, type NoteChange, type Notebook
} from './notebook';
import { textMatcher } from './text-search';

const initial: Notebook = { bookId: 'b', resourceId: 'r', title: 'Book', entries: [], history: [], cursor: 0 };
const remote = { ...example, revision: 1 } as NoteChange;
const base = receiveNotes(initial, [remote], true);
const edited = changeNote(base, remote.id, { ...remote.value!, body: 'My comment' }, 'mine');

test('quick changes preserve the same passage, comment and the most recent color and line style', () => {
  const { id } = remote;
  const now = remote.value!.updatedAt;
  const green = restyleNote(edited, id, { color: 'green' }, 'color', now + 1);
  const wavy = restyleNote(green, id, { style: 'wavy' }, 'style', now + 2);
  assert.deepEqual(visibleNotes(wavy), [
    { ...remote.value, id, body: 'My comment', color: 'green', style: 'wavy', updatedAt: now + 2 }
  ]);
  assert.deepEqual(changedMarkAppearance(green, wavy, id), { color: 'green', style: 'wavy' });
  assert.equal(changedMarkAppearance(base, edited, id), undefined);
  const removed = changeNote(wavy, id, null, 'delete');
  assert.equal(changedMarkAppearance(wavy, removed, id), undefined);
  assert.equal(restyleNote(removed, id, { color: 'pink' }, 'stale', now + 3), removed);
});

test('new marks use a validated pair of preferences or the initial yellow highlight', () => {
  const expected = { color: 'yellow', style: 'highlight' };
  assert.deepEqual(markAppearance(undefined), expected);
  assert.deepEqual(markAppearance({ color: 'pink', style: 'unknown' }), expected);
  assert.deepEqual(markAppearance({ color: 'unknown', style: 'wavy' }), expected);
  assert.deepEqual(markAppearance({ key: [], color: 'pink', style: 'wavy' }), { color: 'pink', style: 'wavy' });
  assert.deepEqual(changedMarkAppearance(initial, changeNote(initial, remote.id, remote.value, 'new'), remote.id), expected);
});

test('library groups use book IDs, local calendar days and all tags', () => {
  const note = { ...visibleNotes(base)[0]!, bookId: 'first', resourceId: 'r', title: 'Book', tags: ['A', 'B'] };
  const notes = [note, { ...note, id: 'new', bookId: 'other', tags: [] }];
  assert.ok(noteExport([note], 'Notes', true).includes('## Book · ' + note.chapter));
  assert.equal(groupLibraryNotes(notes, 'books', () => 'Today').length, 2);
  assert.deepEqual(groupLibraryNotes(notes, 'topics', () => 'Today').map((group) => group.key), ['A', 'B', '']);
  assert.equal(groupLibraryNotes(notes, 'timeline', () => 'Today')[0]?.notes.length, 2);
});

test('common literal searches return original, selectable text', () => {
  for (const { source, keyword, hits, exact = false, caseSensitive = false } of searches) {
    const matches = textMatcher({ keyword, exact, caseSensitive });
    assert.deepEqual(Array.from(matches(source), (hit) => hit.quote), hits);
  }
});

test('separate color and comment edits merge and a PUT cannot move the pull cursor', () => {
  const other: NoteChange = { ...remote, mutationId: 'color', revision: 3, value: { ...remote.value!, color: 'blue' } };
  const pending = receiveNotes(edited, [other], false);
  const note = visibleNotes(pending)[0]!;
  assert.equal(note.color, 'blue');
  assert.equal(note.body, 'My comment');
  assert.equal(pending.cursor, 1);
  const ack = { ...pending.entries[0]!.pending!, revision: 4 };
  const saved = receiveNotes(pending, [other, ack], true);
  assert.equal(saved.cursor, 4);
  assert.equal(saved.entries[0]!.pending, undefined);
  assert.ok(noteExport([note], 'Book', true).includes('> ' + note.quote));
  assert.ok(noteExport([note], 'Book', false).includes('#乡愁'));
});

test('a concurrent deletion never resurrects a note, the offline text can be kept separately', () => {
  const deleted = receiveNotes(edited, [{ ...remote, mutationId: 'gone', value: null, revision: 2 }], true);
  assert.ok(deleted.entries[0]?.conflict);
  const copy = resolveNote(deleted, remote.id, 'copy', 'save');
  assert.deepEqual(visibleNotes(copy).map((row) => row.id), ['copy']);
  assert.deepEqual(visibleNotes(resolveNote(deleted, remote.id, null, 'discard')), []);
});

test('simultaneous edits to the same comment preserve both versions until resolved', () => {
  const conflicting = receiveNotes(edited, [{
    ...remote, value: { ...remote.value!, body: 'Other comment' }, mutationId: 'other', revision: 8
  }], true);
  assert.ok(conflicting.entries[0]?.conflict);
  assert.equal(visibleNotes(resolveNote(conflicting, remote.id, null, 'discard'))[0]?.body, 'Other comment');
  assert.equal(visibleNotes(resolveNote(conflicting, remote.id, 'copy', 'save')).length, 2);
});

test('edits made during a PUT rebase on the acknowledgement', () => {
  const first = changeNote(initial, remote.id, remote.value, remote.mutationId);
  first.entries[0]!.sent = remote.mutationId;
  const next = changeNote(first, remote.id, { ...remote.value!, body: 'Draft' }, 'next');
  const ack = receiveNotes(next, [remote], false);
  assert.equal(ack.entries[0]?.pending?.revision, 1);
  assert.equal(visibleNotes(ack)[0]?.body, 'Draft');
});

test('a stale editor cannot replace a newer note or restore a remote deletion', () => {
  const current = receiveNotes(base, [{ ...remote, revision: 2, mutationId: 'other', value: { ...remote.value!, body: 'Revised' } }], true);
  assert.equal(changeNote(current, remote.id, remote.value, 'mine', remote.value!), current);
  assert.equal(changeNote(current, remote.id, null, 'delete', remote.value!), current);
  const deleted = receiveNotes(current, [{ ...remote, value: null, revision: 3, mutationId: 'deleted' }], true);
  assert.equal(changeNote(deleted, remote.id, remote.value, 'mine', remote.value!), deleted);
});
