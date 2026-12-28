import assert from 'node:assert/strict';
import test from 'node:test';
import {
  READER_FORMAT_CAPABILITIES,
  parseSupportedReaderSourceFormat,
  readerFormatCapability
} from '@shuku/reader-core';

test('reader format registry is the single supported visual format matrix', () => {
  assert.deepEqual(
    READER_FORMAT_CAPABILITIES.map((entry) => entry.sourceFormat),
    ['epub', 'mobi', 'azw', 'azw3', 'prc', 'txt', 'fb2', 'cbz', 'zip', 'cbr', 'rar', 'cb7', '7z', 'image_dir', 'pdf']
  );
  assert.equal(readerFormatCapability('txt').readerKind, 'reflowable');
  for (const format of ['epub', 'mobi', 'azw', 'azw3', 'prc', 'txt', 'fb2'] as const) {
    assert.equal(readerFormatCapability(format).deliveryMode, 'DOWNLOAD_ORIGINAL');
  }
  assert.equal(readerFormatCapability('cbz').readerKind, 'comic');
  assert.equal(readerFormatCapability('cbz').deliveryMode, 'STREAM');
  assert.equal(readerFormatCapability('pdf').readerKind, 'pdf');
  assert.equal(readerFormatCapability('pdf').deliveryMode, 'STREAM');
});

test('format parsing is case insensitive and includes comic archive aliases', () => {
  assert.equal(parseSupportedReaderSourceFormat(' TXT '), 'txt');
  assert.equal(parseSupportedReaderSourceFormat('CBZ'), 'cbz');
  assert.equal(parseSupportedReaderSourceFormat('ZIP'), 'zip');
  assert.equal(parseSupportedReaderSourceFormat('cbr'), 'cbr');
  assert.equal(parseSupportedReaderSourceFormat('rar'), 'rar');
  for (const format of ['7z', 'cb7'] as const) {
    assert.equal(parseSupportedReaderSourceFormat(format.toUpperCase()), format);
    assert.equal(readerFormatCapability(format).readerKind, 'comic');
    assert.equal(readerFormatCapability(format).deliveryMode, 'STREAM');
  }
  assert.equal(parseSupportedReaderSourceFormat('FB2'), 'fb2');
  assert.equal(parseSupportedReaderSourceFormat('IMAGE_DIR'), 'image_dir');
  for (const value of ['', null]) {
    assert.equal(parseSupportedReaderSourceFormat(value), null);
  }
});
