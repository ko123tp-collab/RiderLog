// 붙여 넣기용 한 파일: node worker/build-callindex.mjs → worker/dist/callindex.js
import { readFileSync, writeFileSync } from 'node:fs';
const f = (n) => readFileSync(new URL(n, import.meta.url), 'utf8');
const strip = (s) => s.replace(/^export (?!default)(async function|function|const)/gm, '$1').replace(/^import .*\n/gm, '');
const out = '// 자동 생성 — callindex.js·callindex-site.js를 고친 뒤 node worker/build-callindex.mjs\n' + strip(f('./callindex-site.js')) + '\n' + strip(f('./callindex.js'));
if ((out.match(/^export /gm) || []).length !== 1 || /^import /m.test(out)) throw new Error('export default 하나만 남아야 함');
writeFileSync(new URL('./dist/callindex.js', import.meta.url), out);
