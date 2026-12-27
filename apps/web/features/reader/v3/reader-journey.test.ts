import { strict as assert } from 'node:assert';
import { test } from 'node:test';
import type { ReaderPositionReport } from '@shuku/reader-core';
import { ReaderJourney } from './reader-journey';

function report(id: string): ReaderPositionReport {
  return {
    locator: { href: 'volume.xhtml', locations: { fragments: [id] }, text: { highlight: id } },
    presentation: { displayPercent: 40, totalProgression: .4, currentHref: 'volume.xhtml', chapter: null, page: null, playback: null }
  };
}

const origin = report('800');
const other = report('120');
const last = report('121');

test('opening a library note holds the initial page until the reader chooses to continue', async () => {
  const journey = new ReaderJourney(true);
  assert.equal(journey.writable, false);
  await journey.move('consult', origin, async () => true);
  assert.equal(journey.writable, false);
  assert.equal(journey.commit(other), other);
  assert.equal(journey.writable, true);
});

test('nested visits keep the original Locator and a return is never a new read', async () => {
  const journey = new ReaderJourney();
  assert.equal(await journey.move('consult', origin, async () => {
    assert.equal(journey.writable, false);
    assert.equal(journey.commit(other), null);
    return true;
  }), true);
  await journey.move('jump', other, async () => true);
  journey.userMoved();
  assert.equal(journey.writable, false);
  assert.equal(journey.state.origin, origin);
  assert.equal(await journey.move('remote', last, async () => true), false);
  assert.equal(await journey.move('return', last, async target => target === origin), true);
  assert.equal(journey.writable, false);
  assert.equal(journey.state.quickReturn, null);
  journey.userMoved();
  assert.equal(journey.writable, true);
});

test('committing a lookup keeps the destination without offering a second return', async () => {
  const journey = new ReaderJourney();
  await journey.move('consult', origin, async () => true);
  assert.equal(journey.commit(other), other);
  assert.equal(journey.commit(other), null);
  assert.equal(journey.writable, true);
  assert.equal(journey.state.quickReturn, null);
});

test('only a seek or consecutive chapter changes offer a quick return and keep progress writable', async () => {
  const journey = new ReaderJourney();
  await journey.move('chapter', origin, async () => true);
  assert.equal(journey.getSnapshot().quickReturn, null);
  await journey.move('chapter', other, async () => true);
  const offer = journey.getSnapshot().quickReturn;
  assert.equal(offer?.position, origin);
  assert.equal(journey.writable, true);
  await journey.move('seek', last, async () => true);
  journey.dismissReturn(offer);
  assert.equal(journey.getSnapshot().quickReturn?.position, origin);
  journey.dismissReturn(journey.getSnapshot().quickReturn);
  assert.equal(journey.getSnapshot().quickReturn, null);
  journey.userMoved();
  await journey.move('seek', other, async () => true);
  assert.equal(journey.getSnapshot().quickReturn?.position, other);
  assert.equal(journey.writable, true);
  await journey.move('jump', last, async () => true);
  assert.equal(journey.getSnapshot().quickReturn, null);
});

test('manual relocation after a restore failure does not offer the invalid location', async () => {
  const journey = new ReaderJourney();
  journey.restoreFailed(origin, '原来的段落');
  assert.equal(journey.state.excerpt, '原来的段落');
  journey.userMoved();
  await journey.move('jump', other, async () => true);
  assert.equal(journey.writable, false);
  assert.equal(journey.commit(last), last);
  assert.equal(journey.state.quickReturn, null);
  assert.equal(journey.writable, true);
});

test('a failed return does not write a fallback page and closing rejects a late navigation', async () => {
  const journey = new ReaderJourney();
  await journey.move('consult', origin, async () => true);
  await assert.rejects(journey.move('return', other, async () => { throw new Error('missing'); }));
  assert.equal(journey.state.recovery, true);
  assert.equal(journey.state.origin, origin);
  assert.equal(journey.writable, false);
  assert.equal(await journey.move('jump', other, async () => {
    journey.close();
    return true;
  }), false);
  assert.equal(journey.commit(last), null);
  assert.equal(journey.writable, false);
});
