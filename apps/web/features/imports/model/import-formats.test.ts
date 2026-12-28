import { translateMessage } from '../../../i18n/messages';
import assert from 'node:assert/strict';
import test from 'node:test';
import {
  allImportExtensions,
  commonAudiobookExtensions,
  compatibilityAudiobookExtensions,
  importFailureMessage,
  importFileInputAccept
} from './import-formats';

test('exposes every audiobook extension through upload and preferences', () => {
  const audiobookExtensions = [
    ...commonAudiobookExtensions,
    ...compatibilityAudiobookExtensions
  ];
  assert.equal(new Set(allImportExtensions).size, allImportExtensions.length);
  assert.equal(new Set(audiobookExtensions).size, audiobookExtensions.length);
  assert.ok(audiobookExtensions.includes('.flac'));
  assert.ok(audiobookExtensions.includes('.opus'));
  assert.ok(audiobookExtensions.includes('.wma'));
  assert.ok(audiobookExtensions.includes('.xma'));
  assert.ok(audiobookExtensions.every((extension) => importFileInputAccept.includes(extension)));
});

test('does not admit generic video or DRM containers', () => {
  const supported: readonly string[] = allImportExtensions;
  for (const extension of ['.mp4', '.webm', '.mkv', '.rm', '.3gp', '.aa', '.aax', '.aaxc', '.m4p']) {
    assert.equal(supported.includes(extension), false);
  }
});

test('exposes the unified reader formats including comic archive aliases', () => {
  const supported: readonly string[] = allImportExtensions;
  for (const extension of ['.epub', '.mobi', '.azw', '.azw3', '.prc', '.txt', '.fb2', '.cbz', '.zip', '.cbr', '.rar', '.cb7', '.7z', '.pdf']) {
    assert.equal(supported.includes(extension), true);
  }
  assert.equal(supported.includes('.image-dir'), false);
});


test('the shared file-size import error has Chinese and English copy', () => {
  const message = importFailureMessage('IMPORT_FILE_TOO_LARGE');
  assert.equal(translateMessage('zh-CN', message), '单个文件不能超过 2 GiB（2,147,483,648 字节）');
  assert.equal(translateMessage('en-US', message), 'Each file must be no larger than 2 GiB (2,147,483,648 bytes).');
  assert.equal(importFailureMessage('an authored filename.txt'), 'an authored filename.txt');
});
