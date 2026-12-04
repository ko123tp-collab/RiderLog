// 앱이 읽는 index.html 이 web/ 조각을 합친 결과와 똑같은지 확인한다.
// 실패하면: index.html 을 직접 고쳤거나, web/ 를 고치고 node tools/web-build.mjs 를 안 돌린 것.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { buildIndex, OUT } from '../web-build.mjs';

test('index.html = web/ 합친 결과', () => {
  assert.ok(fs.readFileSync(OUT, 'utf8') === buildIndex(),
    'index.html 이 web/ 와 달라요. web/ 를 고친 뒤 node tools/web-build.mjs 를 실행하세요 (index.html 직접 수정 금지).');
});
