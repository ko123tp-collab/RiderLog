// Worker v2 자동 시험: 가짜 GitHub(Contents API)와 가짜 KV로 실제 네트워크 없이 돌린다.
// 실행: node worker/test/inbox.test.mjs
import worker, { LIMITS, TTS, canonical, reportFolder, kidOf, codeOf } from '../inbox.js';

const enc = new TextEncoder();
const HOST = 'https://riderlog-inbox.example.workers.dev';
const SHARE = 'owner/riderlog-share', REPORTS = 'owner/riderlog-reports';
const A = 'aaaaaaaaaaaaaaaaaaaa'; // 승인된 지인(키 아직 없음)
const B = 'bbbbbbbbbbbbbbbbbbbb'; // 승인된 지인
const X = 'cccccccccccccccccccc'; // 미승인
let results = [];
const ok = (name, cond, extra) => { results.push([cond, name]); if (!cond) console.log('  FAIL', name, extra ?? ''); };

// ---------- 가짜 GitHub ----------
const store = new Map(); // key: repo|path → {content(bytes), sha}
let shaN = 0;
const putFile = (repo, path, bytes) => store.set(repo + '|' + path, { content: bytes, sha: 'sha' + (++shaN) });
const getText = (repo, path) => { const f = store.get(repo + '|' + path); return f ? new TextDecoder().decode(f.content) : null; };
const b64 = u => Buffer.from(u).toString('base64');
const google = { calls: [], status: 200 };
globalThis.fetch = async (url, init = {}) => {
  if (String(url).startsWith('https://texttospeech.googleapis.com/')) {
    google.calls.push({ url: String(url), headers: init.headers, body: JSON.parse(init.body) });
    return google.status === 200 ? Response.json({ audioContent: b64(enc.encode('MP3!')) }) : new Response('secret detail', { status: google.status });
  }
  const m = String(url).match(/^https:\/\/api\.github\.com\/repos\/([^/]+\/[^/]+)\/contents\/(.*)$/);
  if (!m) throw new Error('unexpected fetch ' + url);
  const [, repo, path] = m; const k = repo + '|' + path; const method = init.method || 'GET';
  const auth = (init.headers || {}).Authorization;
  if (repo === REPORTS && auth !== 'Bearer READ') return new Response('no', { status: 403 });
  if (repo === SHARE && auth !== 'Bearer WRITE') return new Response('no', { status: 403 });
  if (method === 'GET') {
    if (path === 'auth/pending') { const n = [...store.keys()].filter(x => x.startsWith(SHARE + '|auth/pending/')).length; return n ? Response.json(new Array(n).fill({})) : new Response('', { status: 404 }); }
    const f = store.get(k); if (!f) return new Response('', { status: 404 });
    if ((init.headers || {}).Accept === 'application/vnd.github.raw') return new Response(f.content, { status: 200 });
    return Response.json({ sha: f.sha, content: b64(f.content) });
  }
  if (method === 'PUT') {
    if (repo !== SHARE) return new Response('no', { status: 403 });
    const body = JSON.parse(init.body); const f = store.get(k);
    if (f && body.sha !== f.sha) return new Response('conflict', { status: 409 });
    if (!f && body.sha) return new Response('conflict', { status: 409 });
    if (f === undefined && body.sha === undefined && store.has(k)) return new Response('exists', { status: 422 });
    putFile(repo, path, Buffer.from(body.content, 'base64')); return new Response('{}', { status: f ? 200 : 201 });
  }
  return new Response('', { status: 405 });
};
// ---------- 가짜 KV ----------
const kv = new Map();
const env = { GH_TOKEN: 'WRITE', GH_READ_TOKEN: 'READ', REPO: SHARE, REPORTS_REPO: REPORTS, LINK_SECRET: 'test-secret-xyz', TRANSITION_UNTIL: '2099-01-01',
  NONCES: { get: async k => kv.get(k) ?? null, put: async (k, v) => { kv.set(k, v); } } };
const call = (req, e = env) => worker.fetch(req, e);

// ---------- 폰 흉내: Keystore 키 + DER 서명 ----------
const subtle = globalThis.crypto.subtle;
function rawToDer(raw) {
  const int = b => { let i = 0; while (i < b.length - 1 && b[i] === 0) i++; b = b.slice(i); if (b[0] & 0x80) b = Uint8Array.from([0, ...b]); return [0x02, b.length, ...b]; };
  const body = [...int(raw.slice(0, 32)), ...int(raw.slice(32))]; return Uint8Array.from([0x30, body.length, ...body]);
}
async function device(id) {
  const kp = await subtle.generateKey({ name: 'ECDSA', namedCurve: 'P-256' }, true, ['sign', 'verify']);
  const pub = b64(new Uint8Array(await subtle.exportKey('spki', kp.publicKey)));
  return { id, kp, pub, kid: await kidOf(pub) };
}
async function signed(dev, method, path, bodyObj, opt = {}) {
  const url = new URL(HOST + path);
  const body = bodyObj === undefined ? new Uint8Array(0) : enc.encode(typeof bodyObj === 'string' ? bodyObj : JSON.stringify(bodyObj));
  const ts = opt.ts ?? Date.now(); const nonce = opt.nonce ?? Buffer.from(crypto.getRandomValues(new Uint8Array(16))).toString('base64url');
  const bh = Buffer.from(await subtle.digest('SHA-256', opt.signBody ?? body)).toString('hex');
  const msg = canonical(opt.signMethod ?? method, opt.signUrl ? new URL(opt.signUrl) : url, dev.id, dev.kid, ts, nonce, bh);
  const raw = new Uint8Array(await subtle.sign({ name: 'ECDSA', hash: 'SHA-256' }, dev.kp.privateKey, enc.encode(msg)));
  const headers = { 'x-rl-id': dev.id, 'x-rl-kid': dev.kid, 'x-rl-ts': String(ts), 'x-rl-nonce': nonce, 'x-rl-sig': b64(rawToDer(raw)) };
  return new Request(url, { method, headers, body: method === 'GET' ? undefined : body });
}
const upload = (id, day = '2026-12-04', extra = {}) => ({ id, name: 'nick', day, app: '1.0.90', gps: false, data: { shifts: [], events: [], km: {} }, ...extra });
const plain = (path, obj) => new Request(HOST + path, { method: 'POST', body: JSON.stringify(obj) });
const approve = (dev, status = 'active') => {
  const cur = JSON.parse(getText(SHARE, 'auth/keys.json'));
  cur.riders[dev.id] = cur.riders[dev.id] || { keys: {} };
  cur.riders[dev.id].keys[dev.kid] = { pub: dev.pub, status };
  putFile(SHARE, 'auth/keys.json', enc.encode(JSON.stringify(cur)));
};

// ---------- 시작 상태: 승인 목록에 두 지인(키 없음) ----------
putFile(SHARE, 'auth/keys.json', enc.encode(JSON.stringify({ riders: { [A]: { keys: {} }, [B]: { keys: {} } } })));
const hA = await reportFolder(A);
putFile(REPORTS, `r/${hA}/list.json`, enc.encode('{"reports":[{"date":"2026-12-03","title":"t","url":"2026-12-03/"}]}'));
putFile(REPORTS, `r/${hA}/2026-12-03/index.html`, enc.encode('<!doctype html><title>A report</title>'));
putFile(REPORTS, `r/${await reportFolder(B)}/2026-12-03/index.html`, enc.encode('<!doctype html><title>B report</title>'));

console.log('1. 옛 앱(서명 없음) 호환');
let r = await call(plain('/upload', upload(A)));
ok('승인된 지인의 옛 앱 업로드 → 200', r.status === 200);
ok('저장 형식이 v1과 같음(days 파일 내용)', getText(SHARE, `riders/${A}/days/2026-12-04.json`) === JSON.stringify(upload(A).data));
ok('profile.json 형식 유지(id,name,last,app)', Object.keys(JSON.parse(getText(SHARE, `riders/${A}/profile.json`))).join() === 'id,name,last,app');
r = await call(plain('/upload', upload(A)), { ...env, TRANSITION_UNTIL: '2020-01-01' });
ok('전환 기간이 끝나면 옛 앱 업로드 거절 → 401', r.status === 401);
r = await call(plain('/upload', upload(X)));
ok('미승인 id 업로드 → 403', r.status === 403);
ok('미승인 id 데이터는 저장 안 함', getText(SHARE, `riders/${X}/days/2026-12-04.json`) === null);
ok('미승인 id는 대기 기록만', !!getText(SHARE, `auth/pending/${X}.json`));
r = await call(plain('/capture', { id: A, name: 'n', stamp: '20261204-010203', file: '20261204.jsonl.gz', part: 1, parts: 1, data: 'AAAA' }));
ok('승인된 지인의 옛 앱 화면 기록 보내기 → 200', r.status === 200);

console.log('1-1. 전환 기간 경계(한국 시간)');
{ const realNow = Date.now; const at = iso => () => Date.parse(iso);
  const e = { ...env, TRANSITION_UNTIL: '2026-12-18' };
  Date.now = at('2026-12-18T23:59:00+09:00'); r = await call(plain('/upload', upload(B)), e); ok('마지막 날 밤 23:59 KST → 허용', r.status === 200);
  Date.now = at('2026-12-19T00:00:01+09:00'); r = await call(plain('/upload', upload(B)), e); ok('다음 날 00:00 KST 직후 → 거절', r.status === 401);
  Date.now = at('2026-12-18T15:30:00Z'); r = await call(plain('/upload', upload(B)), e); ok('UTC로는 18일 15:30(=KST 19일 00:30) → 거절', r.status === 401);
  Date.now = realNow;
  for (const bad of ['2026/12/18', '12-18', '', '2026-13-45']) { r = await call(plain('/upload', upload(B)), { ...env, TRANSITION_UNTIL: bad }); ok(`형식 오류 "${bad}" → 끝난 것으로 처리`, r.status === 401); }
  r = await call(new Request(HOST + '/'), e); ok('GET / 에서 전환 상태 확인 가능', (await r.text()).includes('open until 2026-12-18 23:59 KST'));
  r = await call(new Request(HOST + '/'), { ...env, TRANSITION_UNTIL: '2026/12/18' }); ok('GET / 에서 형식 오류도 보임', (await r.text()).includes('invalid'));
}

console.log('2. 페어링(기기 등록)');
const dA = await device(A), dX = await device(X), dEvil = await device(A);
r = await call(await signed(dA, 'POST', '/pair', { id: A, name: 'nick', app: '1.0.90', pub: dA.pub }));
let jr = await r.json();
ok('새 키 등록 요청 → 202 대기', r.status === 202 && jr.status === 'pending');
ok('확인 코드가 키에서 계산됨', jr.code === codeOf(dA.kid) && /^[0-9A-F]{4}-[0-9A-F]{4}$/.test(jr.code));
r = await call(await signed(dX, 'POST', '/pair', { id: X, name: 'x', app: '1.0.90', pub: dX.pub }));
ok('미승인 id도 등록 요청은 대기로 받음 → 202', r.status === 202);
await call(plain('/upload', upload(X)));
ok('그 뒤 옛 방식 업로드가 와도 대기 중인 키 정보가 지워지지 않음', JSON.parse(getText(SHARE, `auth/pending/${X}.json`)).kid === dX.kid);
r = await call(await signed(dA, 'GET', '/me'));
ok('승인 전 기기의 열람 시도 → 403', r.status === 403);
r = await call(await signed(dA, 'POST', '/upload', upload(A)));
ok('승인 전 기기의 서명 업로드 → 403', r.status === 403);
r = await call(await signed(dEvil, 'POST', '/pair', { id: A, name: 'x', app: 'x', pub: dA.pub }));
ok('남의 공개키를 자기 서명으로 등록 시도 → 거절', r.status === 401);
approve(dA);
r = await call(await signed(dA, 'GET', '/me'));
ok('승인 후 /me → 200', r.status === 200);

console.log('3. 서명 업로드 · 재전송 · 변조');
let req = await signed(dA, 'POST', '/upload', upload(A, '2026-12-05'));
const replayCopy = req.clone();
r = await call(req); ok('서명 업로드 → 200', r.status === 200, await r.clone().text());
r = await call(replayCopy); ok('같은 요청 재전송 → 409', r.status === 409);
r = await call(await signed(dA, 'POST', '/upload', upload(A, '2026-12-06'), { ts: Date.now() - 1000 }));
ok('이전 시각의 새 요청 → 409(단조 증가)', r.status === 409);
r = await call(await signed(dA, 'POST', '/upload', upload(A, '2026-12-06'), { signBody: enc.encode(JSON.stringify(upload(A, '2026-12-07'))) }));
ok('본문 변조 → 401', r.status === 401);
r = await call(await signed(dA, 'POST', '/upload', upload(A), { signUrl: HOST + '/capture' }));
ok('경로 변조 → 401', r.status === 401);
r = await call(await signed(dA, 'POST', '/upload', upload(A), { signMethod: 'PUT' }));
ok('메서드 변조 → 401', r.status === 401);
r = await call(await signed(dA, 'POST', '/upload', upload(A), { signUrl: 'https://other.example/upload' }));
ok('호스트 변조 → 401', r.status === 401);
r = await call(await signed(dA, 'POST', '/upload', upload(A), { ts: Date.now() - 5 * 60 * 1000 }));
ok('5분 지난 요청 → 401', r.status === 401);
r = await call(await signed(dA, 'POST', '/upload', upload(B)));
ok('다른 라이더 이름으로 업로드 → 거절', r.status === 400 || r.status === 403);
r = await call(plain('/upload', upload(A)));
ok('키가 승인된 뒤에는 서명 없는 업로드 거절 → 401', r.status === 401);
r = await call(await signed(dA, 'POST', '/upload', upload(A, '2026-12-09', { data: { shifts: [], events: [], km: {}, points: 'p'.repeat(3 * 1024 * 1024) } })));
ok('3MB짜리 긴 근무 기록 → 200(예전 2MB 제한이면 거절됐을 크기)', r.status === 200);
r = await call(await signed(dA, 'POST', '/upload', 'x'.repeat(LIMITS.uploadBytes + 1)));
ok('4MB 초과 → 413', r.status === 413);

console.log('4. 앱 안 열람');
req = await signed(dA, 'GET', '/report/list'); const listReplay = req.clone();
r = await call(req); ok('리포트 목록 → 200', r.status === 200 && (await r.text()).includes('2026-12-03'));
r = await call(listReplay); ok('목록 요청 재전송(같은 nonce) → 409', r.status === 409);
r = await call(await signed(dA, 'GET', '/report/2026-12-03'));
const html = await r.text();
ok('본인 리포트 원본 → 200', r.status === 200 && html.includes('A report'));
ok('남의 리포트는 볼 수 없음(본인 폴더만)', !html.includes('B report'));
ok('캐시 금지 헤더', (r.headers.get('cache-control') || '').includes('no-store'));
r = await call(await signed(dX, 'GET', '/report/list'));
ok('미승인 기기 목록 요청 → 403', r.status === 403);

console.log('5. 10분 링크');
r = await call(await signed(dA, 'POST', '/report/link', { date: '2026-12-03' }));
jr = await r.json(); const link = new URL(jr.url);
ok('링크 발급 → 200, 10분', r.status === 200 && jr.expiresInSec === 600);
const tokenBody = Buffer.from(link.pathname.slice(3).split('.')[0], 'base64url').toString();
ok('링크 안에 라이더 id가 없음', !tokenBody.includes(A));
r = await call(new Request(link)); ok('링크 열기 → 200 원본', r.status === 200 && (await r.text()).includes('A report'));
ok('링크 응답 보안 헤더(CSP·noindex·no-referrer)', !!r.headers.get('content-security-policy') && r.headers.get('x-robots-tag').includes('noindex') && r.headers.get('referrer-policy') === 'no-referrer');
const tampered = new URL(link); tampered.pathname = tampered.pathname.slice(0, -2) + (tampered.pathname.endsWith('AA') ? 'BB' : 'AA');
r = await call(new Request(tampered)); ok('링크 변조 → 404', r.status === 404);
const realNow = Date.now; Date.now = () => realNow() + 11 * 60 * 1000;
r = await call(new Request(link)); ok('10분 지난 링크 → 410', r.status === 410);
Date.now = realNow;
r = await call(new Request(link), { ...env, LINK_SECRET: 'rotated' }); ok('LINK_SECRET을 바꾸면 기존 링크 무효 → 404', r.status === 404);

console.log('6. 키 폐기');
approve(dA, 'revoked');
r = await call(new Request(link)); ok('폐기 후 유효기간 남은 링크 → 403', r.status === 403);
r = await call(await signed(dA, 'GET', '/report/list')); ok('폐기 후 열람 → 403', r.status === 403);
r = await call(await signed(dA, 'POST', '/upload', upload(A, '2026-12-08'))); ok('폐기 후 업로드 → 403', r.status === 403);
const dA2 = await device(A);
r = await call(await signed(dA2, 'POST', '/pair', { id: A, name: 'n', app: 'v', pub: dA2.pub }));
ok('같은 id로 새 키 재발급 요청 → 202', r.status === 202);
approve(dA2);
r = await call(await signed(dA2, 'GET', '/report/list')); ok('재발급 키 승인 후 열람 → 200', r.status === 200);

console.log('7. 대기 목록 남용 방지 · 쓰기 금지 파일');
for (let i = 0; i < 25; i++) await call(plain('/upload', upload((i + 10).toString(16).padStart(20, 'd'))));
const pendingCount = [...store.keys()].filter(k => k.startsWith(SHARE + '|auth/pending/')).length;
ok(`대기 기록 최대 ${LIMITS.pendingMax}개`, pendingCount <= LIMITS.pendingMax, pendingCount);
ok('Worker가 auth/keys.json을 쓰지 않음(내용 변화 없음)', JSON.parse(getText(SHARE, 'auth/keys.json')).riders[A].keys[dA2.kid].status === 'active');
r = await call(new Request(HOST + '/v/garbage')); ok('엉터리 링크 → 404', r.status === 404);

console.log('7-2. AI 음성(/tts)');
{ const tenv = { ...env, TTS_KEY: 'G-KEY' }, name = 'ko-KR-Chirp3-HD-Aoede';
  const say = (text, o = {}) => ({ text, name, rate: 1.05, ...o });
  r = await call(await signed(dA2, 'POST', '/tts', say('안녕하세요'))); ok('키를 안 넣었으면 503', r.status === 503);
  r = await call(new Request(HOST + '/'), tenv); ok('첫 화면에 tts 상태만(키 없음)', (t => t.includes('tts: on') && !t.includes('G-KEY'))(await r.text()));
  r = await call(plain('/tts', say('안녕하세요')), tenv); ok('서명 없으면 거절', r.status === 401);
  const bad = await device(X); r = await call(await signed(bad, 'POST', '/tts', say('안녕하세요')), tenv); ok('미승인 기기 거절', r.status === 403);
  ok('거절된 요청은 구글에 안 감', google.calls.length === 0);
  r = await call(await signed(dA2, 'POST', '/tts', say('안녕하세요')), tenv);
  ok('승인된 기기는 mp3', r.status === 200 && r.headers.get('content-type') === 'audio/mpeg' && (await r.text()) === 'MP3!');
  ok('키는 헤더로만, 속도 전달', !google.calls[0].url.includes('G-KEY') && google.calls[0].headers['x-goog-api-key'] === 'G-KEY' && google.calls[0].body.audioConfig.speakingRate === 1.05);
  for (const b of [say(''), say('가'.repeat(301)), say('가', { name: 'en-US-Studio-O' }), say('가', { rate: 9 })]) { r = await call(await signed(dA2, 'POST', '/tts', b), tenv); ok('잘못된 값 → 400', r.status === 400); }
  const cam = '전방 50킬로, 후면 단속 카메라입니다.'; let n = google.calls.length;
  for (let i = 0; i < 2; i++) { r = await call(await signed(dA2, 'POST', '/tts', say(cam)), tenv); ok('카메라 문장 ' + (i + 1), r.status === 200 && (await r.text()) === 'MP3!'); }
  ok('카메라 문장은 한 번만 만듦', google.calls.length === n + 1);
  google.status = 403; r = await call(await signed(dA2, 'POST', '/tts', say('오류')), tenv); ok('구글 오류 내용은 숨김', r.status === 502 && !(await r.text()).includes('secret')); google.status = 200;
  const key = [...kv.keys()].find(k => k.startsWith('tc:')), u = JSON.parse(kv.get(key));
  ok('사용 글자 수 기록', u.c === 5 + cam.length + 2 && u.n === 3, u);
  const cap = Math.floor(TTS.monthChars / TTS.minRiders);
  n = google.calls.length;
  kv.set(key, JSON.stringify({ ...u, c: cap - 2 })); r = await call(await signed(dA2, 'POST', '/tts', say('세글자')), tenv); ok('한 달 몫을 넘으면 429', r.status === 429);
  kv.set(key, JSON.stringify({ ...u, c: 0, n: TTS.dayCalls })); r = await call(await signed(dA2, 'POST', '/tts', say('세글자')), tenv); ok('하루 횟수를 넘으면 429', r.status === 429);
  ok('막힌 요청은 구글에 안 감', google.calls.length === n);
  ok('다 합쳐도 무료 100만 자 안', TTS.monthChars < 1e6 - 100000);
}

console.log('8. 배포 파일(dist/worker.js)');
{ const dist = (await import('../dist/worker.js')).default;
  const src = (await import('node:fs')).readFileSync(new URL('../dist/worker.js', import.meta.url), 'utf8');
  ok('배포 파일은 export default 하나만', (src.match(/^export /gm) || []).length === 1);
  r = await dist.fetch(new Request(HOST + '/'), env); ok('배포 파일도 같은 응답', r.status === 200 && (await r.text()).includes('inbox v2'));
  r = await dist.fetch(plain('/upload', upload(X)), env); ok('배포 파일도 미승인 거절', r.status === 403);
  const s2 = (await import('node:fs')).readFileSync(new URL('../inbox.js', import.meta.url), 'utf8');
  ok('배포 파일이 최신 inbox.js에서 만들어짐', src.includes(s2.slice(s2.indexOf('export default'))));
}

const pass = results.filter(x => x[0]).length;
console.log(`\n결과: ${pass}/${results.length} 통과`);
process.exit(pass === results.length ? 0 : 1);
