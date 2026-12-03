// 배포용 한 파일 만들기: node worker/build.mjs → worker/dist/worker.js
// 시험용으로 내보낸 함수(export const/function)는 Cloudflare가 '진입점'으로 오해할 수 있어
// 배포본에서는 export 표시만 지우고 default 하나만 남긴다. 코드 내용은 같다.
import { readFileSync, writeFileSync } from 'node:fs';
const src = readFileSync(new URL('./inbox.js', import.meta.url), 'utf8');
const out = src.replace(/^export (?!default)(async function|function|const)/gm, '$1');
const exports = out.match(/^export /gm) || [];
if (exports.length !== 1) throw new Error('export default 하나만 남아야 함: ' + exports.length);
writeFileSync(new URL('./dist/worker.js', import.meta.url), '// 자동 생성 파일 — 고치지 말고 inbox.js를 고친 뒤 node worker/build.mjs\n' + out);
console.log('worker/dist/worker.js', out.length, 'bytes, export default 1개');
