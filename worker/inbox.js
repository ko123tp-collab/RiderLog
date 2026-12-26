// Rider Log inbox (Cloudflare Worker) v2 — 보안 설계: riderlog-data/docs/SECURITY-PLAN.md
// 이 파일에는 비밀값이 없다. 비밀값은 Cloudflare Secrets로만 넣는다.
//
// 환경 변수
//   Secret  GH_TOKEN        riderlog-share 쓰기(Contents RW) — 기존 값 그대로
//   Secret  GH_READ_TOKEN   riderlog-reports 읽기(Contents R)
//   Secret  LINK_SECRET     10분 링크 서명용 무작위 문자열
//   Text    REPO            ko123tp-collab/riderlog-share — 기존 값 그대로
//   Text    REPORTS_REPO    ko123tp-collab/riderlog-reports
//   Text    TRANSITION_UNTIL  예: 2026-12-20 — 이 날 한국 시간 밤 23:59까지(그날 포함) 서명 없는 옛 앱 업로드 허용
//   KV      NONCES          읽기 요청 재전송 방지, AI 음성 사용량(tc:)·카메라 음성(ta:)
//   Secret  TTS_KEY         구글 클라우드 Text-to-Speech API 키 (없으면 /tts는 503, 나머지는 그대로 동작)
//
// riderlog-share 안의 보안 파일 (Worker는 auth/keys.json을 절대 쓰지 않는다)
//   auth/keys.json          {"riders": {"<id>": {"keys": {"<kid>": {"pub": "<SPKI base64>", "status": "active"|"revoked"}}}}}
//                           riders에 있는 id = 마스터가 승인한 라이더
//   auth/pending/<id>.json  키 등록 대기(최대 20개)
//   auth/state/<id>.json    {"lastTs": n} 상태 변경 요청의 마지막 시각

const ID = /^[0-9a-f]{8,40}$/;
const DAY = /^\d{4}-\d{2}-\d{2}$/;
const STAMP = /^\d{8}-\d{6}$/;
const FILE = /^\d{8}\.jsonl\.gz$/;
const B64 = /^[A-Za-z0-9+/=]+$/;
const KID = /^[0-9a-f]{16}$/;
const NONCE = /^[A-Za-z0-9_-]{16,64}$/;

export const LIMITS = {
  uploadBytes: 4 * 1024 * 1024, // 실제 하루 최대 약 0.4MB(2026-12 기준) → 10배 여유
  captureBytes: 4 * 1024 * 1024,
  pairBytes: 4096,
  smallBytes: 2048,
  skewMs: 60 * 1000,
  linkMs: 10 * 60 * 1000,
  nonceTtlSec: 120,
  pendingMax: 20,
};

// AI 음성(구글 Chirp 3 HD, 매달 100만 자까지 무료). 한 사람 몫 = 전체 ÷ 사람 수(최소 10명으로 계산)
// → 사람마다 자기 몫에서 멈추므로 합쳐도 전체를 못 넘는다. 남는 15만 자는 개인용 앱(다른 경로) 몫.
export const TTS = { monthChars: 850000, minRiders: 10, dayCalls: 50, textMax: 300 };

const enc = new TextEncoder();
const dec = new TextDecoder();

// ---------- 작은 도구 ----------
function res(code, msg, extra) {
  return new Response(msg, { status: code, headers: { 'content-type': 'text/plain; charset=utf-8', 'x-rl-time': String(Date.now()), ...(extra || {}) } });
}
function json(code, obj) {
  return new Response(JSON.stringify(obj), { status: code, headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store', 'x-rl-time': String(Date.now()) } });
}
function hex(buf) { return [...new Uint8Array(buf)].map(b => b.toString(16).padStart(2, '0')).join(''); }
function b64(bytes) {
  let bin = '';
  for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
  return btoa(bin);
}
function unb64(s) { const bin = atob(s); const u = new Uint8Array(bin.length); for (let i = 0; i < bin.length; i++) u[i] = bin.charCodeAt(i); return u; }
function b64url(bytes) { return b64(bytes).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, ''); }
function unb64url(s) { s = s.replace(/-/g, '+').replace(/_/g, '/'); while (s.length % 4) s += '='; return unb64(s); }
async function sha256(bytes) { return hex(await crypto.subtle.digest('SHA-256', bytes)); }
function eq(a, b) { // 같은 길이의 문자열을 상수 시간으로 비교
  if (typeof a !== 'string' || typeof b !== 'string' || a.length !== b.length) return false;
  let d = 0; for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i); return d === 0;
}
export async function reportFolder(id) { return (await sha256(enc.encode('riderlog-report:' + id))).slice(0, 20); }
export async function kidOf(spkiB64) { return (await sha256(unb64(spkiB64))).slice(0, 16); }
export function codeOf(kid) { return (kid.slice(0, 4) + '-' + kid.slice(4, 8)).toUpperCase(); }

// Android(Java) 서명은 DER, WebCrypto는 r||s(64바이트)를 받는다.
export function derToRaw(der) {
  let i = 0;
  if (der[i++] !== 0x30) throw new Error('der');
  if (der[i] & 0x80) i += 1 + (der[i] & 0x7f); else i++;
  const part = () => {
    if (der[i++] !== 0x02) throw new Error('der');
    let len = der[i++];
    let v = der.slice(i, i + len); i += len;
    while (v.length > 32 && v[0] === 0) v = v.slice(1);
    if (v.length > 32) throw new Error('der');
    const out = new Uint8Array(32); out.set(v, 32 - v.length); return out;
  };
  const r = part(), s = part();
  const raw = new Uint8Array(64); raw.set(r, 0); raw.set(s, 32); return raw;
}

// ---------- GitHub ----------
async function gh(env, token, repo, path, init) {
  return fetch('https://api.github.com/repos/' + repo + '/contents/' + path, {
    ...init,
    headers: { Authorization: 'Bearer ' + token, 'User-Agent': 'riderlog-inbox', Accept: 'application/vnd.github+json', 'Content-Type': 'application/json', ...((init && init.headers) || {}) },
  });
}
async function readJson(env, path) { // riderlog-share의 JSON 파일과 sha. 없으면 {data:null, sha:null}
  const r = await gh(env, env.GH_TOKEN, env.REPO, path, { method: 'GET' });
  if (r.status === 404) return { data: null, sha: null };
  if (r.status !== 200) throw new Error('github ' + r.status);
  const j = await r.json();
  return { data: JSON.parse(dec.decode(unb64(j.content.replace(/\n/g, '')))), sha: j.sha };
}
async function putRaw(env, path, b64content, message, sha) { // sha를 주면 조건부 쓰기(다른 요청이 먼저 바꿨으면 409)
  if (path.startsWith('auth/keys')) throw new Error('forbidden path');
  const body = { message, content: b64content };
  if (sha) body.sha = sha;
  return gh(env, env.GH_TOKEN, env.REPO, path, { method: 'PUT', body: JSON.stringify(body) });
}
async function put(env, path, b64content, message) { // 기존 v1과 같은 덮어쓰기
  const g = await gh(env, env.GH_TOKEN, env.REPO, path, { method: 'GET' });
  let sha; if (g.status === 200) sha = (await g.json()).sha;
  let r = await putRaw(env, path, b64content, message, sha);
  if (r.status === 409 || r.status === 422) {
    const g2 = await gh(env, env.GH_TOKEN, env.REPO, path, { method: 'GET' });
    if (g2.status === 200) sha = (await g2.json()).sha;
    r = await putRaw(env, path, b64content, message, sha);
  }
  if (r.status !== 200 && r.status !== 201) throw new Error('github ' + r.status);
}
async function profile(env, id, name, app) {
  const p = { id, name: String(name || '').slice(0, 20), last: new Date().toISOString(), app: String(app || '').slice(0, 20) };
  await put(env, 'riders/' + id + '/profile.json', b64(enc.encode(JSON.stringify(p))), 'profile ' + id);
}
async function readReport(env, path) {
  const r = await fetch('https://api.github.com/repos/' + env.REPORTS_REPO + '/contents/' + path, {
    headers: { Authorization: 'Bearer ' + env.GH_READ_TOKEN, 'User-Agent': 'riderlog-inbox', Accept: 'application/vnd.github.raw' },
  });
  if (r.status === 404) return null;
  if (r.status !== 200) throw new Error('github ' + r.status);
  return new Uint8Array(await r.arrayBuffer());
}

// ---------- 전환 기간 ----------
// TRANSITION_UNTIL=YYYY-MM-DD → 그날 한국 시간 23:59:59까지 옛 앱 업로드 허용(그날 포함).
// 형식이 틀리거나 비어 있으면 '끝남'으로 본다(안전한 쪽). GET / 에서 상태를 확인할 수 있다.
export function transitionEnd(env) {
  const d = String(env.TRANSITION_UNTIL || '');
  if (!/^\d{4}-\d{2}-\d{2}$/.test(d)) return null;
  const t = Date.parse(d + 'T00:00:00+09:00');
  return Number.isNaN(t) ? null : t + 86400000;
}

// ---------- 승인 목록 ----------
async function keysFile(env) { // 캐시 없이 매번 읽는다 → 폐기가 바로 반영됨
  const { data } = await readJson(env, 'auth/keys.json');
  return (data && data.riders) || {};
}
function activeKey(riders, id, kid) {
  const r = riders[id]; const k = r && r.keys && r.keys[kid];
  return k && k.status === 'active' ? k : null;
}
function hasActiveKey(riders, id) {
  const r = riders[id]; return !!(r && r.keys && Object.values(r.keys).some(k => k.status === 'active'));
}

// ---------- 서명 ----------
export function canonical(method, url, id, kid, ts, nonce, bodyHash) {
  const q = [...url.searchParams.entries()].sort((a, b) => (a[0] + '=' + a[1]).localeCompare(b[0] + '=' + b[1])).map(([k, v]) => k + '=' + v).join('&');
  return ['RL1', method, url.pathname + (q ? '?' + q : ''), url.host, id, kid, String(ts), nonce, bodyHash].join('\n');
}
async function verifySig(pubB64, msg, sigB64) {
  const key = await crypto.subtle.importKey('spki', unb64(pubB64), { name: 'ECDSA', namedCurve: 'P-256' }, false, ['verify']);
  let raw; try { raw = derToRaw(unb64(sigB64)); } catch (e) { return false; }
  return crypto.subtle.verify({ name: 'ECDSA', hash: 'SHA-256' }, key, raw, enc.encode(msg));
}
// 서명 헤더를 검사한다. pubOverride는 /pair처럼 아직 승인 전인 키를 검증할 때만 쓴다.
async function checkSigned(req, url, env, bodyBytes, riders, pubOverride) {
  const h = req.headers;
  const id = h.get('x-rl-id') || '', kid = h.get('x-rl-kid') || '', tsS = h.get('x-rl-ts') || '', nonce = h.get('x-rl-nonce') || '', sig = h.get('x-rl-sig') || '';
  if (!ID.test(id) || !KID.test(kid) || !/^\d{12,14}$/.test(tsS) || !NONCE.test(nonce) || !B64.test(sig)) return { ok: false, code: 401, why: 'bad auth headers' };
  const ts = Number(tsS);
  if (Math.abs(Date.now() - ts) > LIMITS.skewMs) return { ok: false, code: 401, why: 'stale' };
  let pub;
  if (pubOverride) { if (!eq(await kidOf(pubOverride), kid)) return { ok: false, code: 401, why: 'kid mismatch' }; pub = pubOverride; }
  else { const k = activeKey(riders, id, kid); if (!k) return { ok: false, code: 403, why: 'key not approved' }; pub = k.pub; }
  const msg = canonical(req.method, url, id, kid, ts, nonce, await sha256(bodyBytes));
  if (!(await verifySig(pub, msg, sig))) return { ok: false, code: 401, why: 'bad signature' };
  return { ok: true, id, kid, ts, nonce };
}
// 상태 변경 요청: 기기마다 마지막 ts보다 커야 함(GitHub 조건부 쓰기로 동시 요청도 하나만 통과)
async function bumpState(env, id, ts) {
  for (let i = 0; i < 2; i++) {
    const { data, sha } = await readJson(env, 'auth/state/' + id + '.json');
    if (data && Number(data.lastTs) >= ts) return false;
    const r = await putRaw(env, 'auth/state/' + id + '.json', b64(enc.encode(JSON.stringify({ lastTs: ts }))), 'state ' + id, sha || undefined);
    if (r.status === 200 || r.status === 201) return true;
    if (r.status !== 409 && r.status !== 422) throw new Error('github ' + r.status);
  }
  return false;
}
// 읽기 요청: nonce를 KV에 120초 보관
async function useNonce(env, kid, nonce) {
  const k = 'n:' + kid + ':' + nonce;
  if (await env.NONCES.get(k)) return false;
  await env.NONCES.put(k, '1', { expirationTtl: LIMITS.nonceTtlSec });
  return true;
}

// ---------- AI 음성 ----------
const VOICE = /^ko-KR-Chirp3-HD-[A-Z][a-z]{2,20}$/;
async function googleTts(env, text, name, rate) {
  const audio = { audioEncoding: 'MP3' };
  if (rate !== 1) audio.speakingRate = rate;
  return fetch('https://texttospeech.googleapis.com/v1/text:synthesize', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json; charset=utf-8', 'x-goog-api-key': env.TTS_KEY },
    body: JSON.stringify({ input: { text }, voice: { languageCode: 'ko-KR', name }, audioConfig: audio }),
  });
}
const mp3 = bytes => new Response(bytes, { status: 200, headers: { 'content-type': 'audio/mpeg', 'cache-control': 'no-store', 'x-rl-time': String(Date.now()) } });
// 서명은 부르는 쪽에서 확인함. 본문까지 서명되므로 훔친 요청으로는 같은 문장만 다시 만들 수 있고, 그것도 그 사람 몫에서 깎인다.
async function speak(env, id, riderCount, j) {
  const text = j && typeof j.text === 'string' ? j.text.trim() : '', name = j && j.name, rate = Number(j && j.rate);
  if (!text || text.length > TTS.textMax || !VOICE.test(name || '') || !(rate >= 0.8 && rate <= 1.4)) return res(400, 'bad tts');
  // 카메라 경고는 모두 같은 문장이라 한 번 만든 걸 같이 쓴다
  const shared = text.includes('후면 단속 카메라') ? 'ta:' + (await sha256(enc.encode(name + '|' + rate + '|' + text))) : null;
  if (shared) { const hit = await env.NONCES.get(shared, 'arrayBuffer'); if (hit) return mp3(hit); }
  // 사용량을 먼저 적고 나서 구글에 보낸다(적지 못하면 보내지 않음). 달·날짜는 구글 청구 기준(태평양 시간)에 맞춤
  const day = new Date(Date.now() - 8 * 3600000).toISOString().slice(0, 10);
  const k = 'tc:' + day.slice(0, 7) + ':' + id;
  const u = JSON.parse((await env.NONCES.get(k)) || '{}');
  const chars = (u.c || 0) + text.length, calls = (u.d === day ? u.n : 0) + 1;
  if (chars > Math.floor(TTS.monthChars / Math.max(TTS.minRiders, riderCount)) || calls > TTS.dayCalls) return res(429, 'tts limit');
  await env.NONCES.put(k, JSON.stringify({ c: chars, d: day, n: calls }), { expirationTtl: 40 * 86400 });
  const r = await googleTts(env, text, name, rate);
  if (r.status !== 200) { console.log('tts google', r.status); return res(502, 'tts upstream ' + r.status); }
  const bytes = unb64((await r.json()).audioContent || '');
  if (!bytes.length) return res(502, 'tts empty');
  if (shared) try { await env.NONCES.put(shared, bytes, { expirationTtl: 90 * 86400 }); } catch (e) { /* 저장 못 해도 소리는 보냄 */ }
  return mp3(bytes);
}

// ---------- 대기 기록 ----------
async function recordPending(env, id, info) {
  const path = 'auth/pending/' + id + '.json';
  const cur = await readJson(env, path);
  if (!cur.data) {
    const list = await gh(env, env.GH_TOKEN, env.REPO, 'auth/pending', { method: 'GET' });
    if (list.status === 200 && (await list.json()).length >= LIMITS.pendingMax) return false;
  }
  const now = new Date().toISOString();
  const old = cur.data || {};
  const kid = info.kid || old.kid || null, pub = info.pub || old.pub || null; // 옛 앱 업로드가 등록된 키 정보를 지우지 않게
  const rec = { id, name: String(info.name || old.name || '').slice(0, 20), app: String(info.app || old.app || '').slice(0, 20), kid, pub, code: kid ? codeOf(kid) : null, first: (cur.data && cur.data.first) || now, last: now, count: ((cur.data && cur.data.count) || 0) + 1 };
  const r = await putRaw(env, path, b64(enc.encode(JSON.stringify(rec))), 'pending ' + id, cur.sha || undefined);
  return r.status === 200 || r.status === 201 || r.status === 409 || r.status === 422;
}

// ---------- 링크 ----------
async function hmacKey(env) { return crypto.subtle.importKey('raw', enc.encode(env.LINK_SECRET), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign', 'verify']); }
export async function makeLink(env, payload) {
  const body = b64url(enc.encode(JSON.stringify(payload)));
  const mac = new Uint8Array(await crypto.subtle.sign('HMAC', await hmacKey(env), enc.encode(body)));
  return body + '.' + b64url(mac);
}
async function readLink(env, token) {
  const [body, mac] = String(token).split('.');
  if (!body || !mac || !/^[A-Za-z0-9_-]+$/.test(body + mac)) return null;
  let macBytes; try { macBytes = unb64url(mac); } catch (e) { return null; }
  if (!(await crypto.subtle.verify('HMAC', await hmacKey(env), macBytes, enc.encode(body)))) return null;
  try { return JSON.parse(dec.decode(unb64url(body))); } catch (e) { return null; }
}
function htmlHeaders() {
  return {
    'content-type': 'text/html; charset=utf-8',
    'x-rl-time': String(Date.now()),
    'cache-control': 'no-store, private',
    'referrer-policy': 'no-referrer',
    'x-robots-tag': 'noindex, nofollow',
    'x-content-type-options': 'nosniff',
    'content-security-policy': "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline' https://fonts.googleapis.com; font-src https://fonts.gstatic.com data:; img-src data:; base-uri 'none'; form-action 'none'",
  };
}

// ---------- 업로드 (기존 형식 그대로 저장) ----------
async function storeUpload(env, j) {
  if (!DAY.test(j.day || '') || typeof j.data !== 'object' || !j.data) return res(400, 'bad day/data');
  await put(env, 'riders/' + j.id + '/days/' + j.day + '.json', b64(enc.encode(JSON.stringify(j.data))), 'day ' + j.id + ' ' + j.day);
  await profile(env, j.id, j.name, j.app);
  return res(200, 'ok');
}
async function storeCapture(env, j) {
  const part = +j.part, parts = +j.parts;
  if (!STAMP.test(j.stamp || '') || !FILE.test(j.file || '')) return res(400, 'bad stamp/file');
  if (!(part >= 1 && parts >= 1 && part <= parts && parts <= 200)) return res(400, 'bad part');
  if (typeof j.data !== 'string' || j.data.length > 3000000 || !B64.test(j.data)) return res(400, 'bad data');
  const path = 'riders/' + j.id + '/capture/' + j.stamp + '/' + j.file + '.part' + String(part).padStart(3, '0') + 'of' + String(parts).padStart(3, '0');
  await put(env, path, j.data, 'capture ' + j.id + ' ' + j.file + ' ' + part + '/' + parts);
  return res(200, 'ok');
}

async function readBody(req, max) {
  const cl = Number(req.headers.get('content-length') || '0');
  if (cl > max) return null;
  const buf = new Uint8Array(await req.arrayBuffer());
  return buf.length > max ? null : buf;
}

// ---------- 라우팅 ----------
export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const p = url.pathname;
    try {
      if (req.method === 'GET' && p === '/') { // 배포 후 설정 확인용(비밀값·id 없음)
        const end = transitionEnd(env);
        return res(200, 'Rider Log inbox v2\n' + (end === null ? 'transition: ended or invalid (' + String(env.TRANSITION_UNTIL || 'unset').slice(0, 20) + ')' : 'transition: open until ' + env.TRANSITION_UNTIL + ' 23:59 KST') + '\ntts: ' + (env.TTS_KEY ? 'on' : 'off'));
      }

      // 10분 링크 (서명 헤더 없음, 토큰으로 확인)
      if (req.method === 'GET' && p.startsWith('/v/')) {
        const t = await readLink(env, p.slice(3));
        if (!t || !DAY.test(t.d || '') || !/^[0-9a-f]{20}$/.test(t.h || '') || typeof t.exp !== 'number') return res(404, 'not found');
        if (Date.now() > t.exp) return res(410, '링크가 만료됐어요. 앱에서 다시 열어 주세요.');
        const riders = await keysFile(env);
        let owner = null; // 링크에는 id를 넣지 않는다 → 승인 목록에서 폴더 이름으로 주인을 찾음
        for (const rid of Object.keys(riders)) if ((await reportFolder(rid)) === t.h) owner = rid;
        if (!owner || !activeKey(riders, owner, t.kid)) return res(403, '이 링크는 더 이상 쓸 수 없어요.');
        const html = await readReport(env, 'r/' + t.h + '/' + t.d + '/index.html');
        if (!html) return res(404, 'not found');
        return new Response(html, { status: 200, headers: htmlHeaders() });
      }

      if (req.method !== 'POST' && req.method !== 'GET') return res(405, 'method');
      if (!env.GH_TOKEN || !env.REPO) return res(500, 'not configured');
      const signed = req.headers.has('x-rl-sig');

      // 키 등록 요청: 새 키 자신으로 서명(그 키를 가졌다는 증명). 승인은 마스터가 keys.json에 추가해야 됨
      if (req.method === 'POST' && p === '/pair') {
        const body = await readBody(req, LIMITS.pairBytes); if (!body) return res(413, 'too large');
        let j; try { j = JSON.parse(dec.decode(body)); } catch (e) { return res(400, 'bad json'); }
        if (!j || typeof j.pub !== 'string' || !B64.test(j.pub)) return res(400, 'bad pub');
        const riders = await keysFile(env);
        const a = await checkSigned(req, url, env, body, riders, j.pub);
        if (!a.ok) return res(a.code, a.why);
        if (j.id !== a.id) return res(400, 'id mismatch');
        if (activeKey(riders, a.id, a.kid)) return json(200, { status: 'approved', code: codeOf(a.kid) });
        if (!(await recordPending(env, a.id, { name: j.name, app: j.app, kid: a.kid, pub: j.pub }))) return res(429, 'pending full');
        return json(202, { status: 'pending', code: codeOf(a.kid) });
      }

      // 업로드·화면 기록
      if (req.method === 'POST' && (p === '/upload' || p === '/capture')) {
        const max = p === '/upload' ? LIMITS.uploadBytes : LIMITS.captureBytes;
        const body = await readBody(req, max); if (!body) return res(413, 'too large');
        const riders = await keysFile(env);
        let id;
        if (signed) {
          const a = await checkSigned(req, url, env, body, riders);
          if (!a.ok) return res(a.code, a.why);
          if (!(await bumpState(env, a.id, a.ts))) return res(409, 'replay');
          id = a.id;
        }
        let j; try { j = JSON.parse(dec.decode(body)); } catch (e) { return res(400, 'bad json'); }
        if (!j || !ID.test(j.id || '')) return res(400, 'bad id');
        if (signed && j.id !== id) return res(400, 'id mismatch');
        if (!signed) {
          // 서명 없는 옛 앱: 승인된 라이더이고, 아직 키가 없고, 전환 기간 안일 때만
          if (!riders[j.id]) { await recordPending(env, j.id, { name: j.name, app: j.app }); return res(403, '승인 대기 중이에요'); }
          if (hasActiveKey(riders, j.id)) return res(401, 'signature required');
          const end = transitionEnd(env);
          if (end === null || !(Date.now() < end)) return res(401, 'update required');
        }
        return p === '/upload' ? storeUpload(env, j) : storeCapture(env, j);
      }

      // AI 음성: 승인된 기기만 (서명 필수)
      if (req.method === 'POST' && p === '/tts') {
        if (!env.TTS_KEY) return res(503, 'tts not configured');
        const body = await readBody(req, LIMITS.smallBytes); if (!body) return res(413, 'too large');
        const riders = await keysFile(env);
        const a = await checkSigned(req, url, env, body, riders);
        if (!a.ok) return res(a.code, a.why);
        let j; try { j = JSON.parse(dec.decode(body)); } catch (e) { return res(400, 'bad json'); }
        return speak(env, a.id, Object.keys(riders).length, j);
      }

      // 앱 안 열람·링크 발급·내 상태 (모두 서명 + nonce)
      if (p === '/report/list' || p.startsWith('/report/') || p === '/me') {
        const body = req.method === 'POST' ? await readBody(req, LIMITS.smallBytes) : new Uint8Array(0);
        if (!body) return res(413, 'too large');
        const riders = await keysFile(env);
        const a = await checkSigned(req, url, env, body, riders);
        if (!a.ok) return res(a.code, a.why);
        if (!(await useNonce(env, a.kid, a.nonce))) return res(409, 'replay');
        if (req.method === 'GET' && p === '/me') return json(200, { status: 'approved', code: codeOf(a.kid) });
        const h = await reportFolder(a.id);
        if (req.method === 'GET' && p === '/report/list') {
          const l = await readReport(env, 'r/' + h + '/list.json');
          return l ? new Response(l, { status: 200, headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' } }) : json(200, { reports: [] });
        }
        const m = p.match(/^\/report\/(\d{4}-\d{2}-\d{2})$/);
        if (req.method === 'GET' && m) {
          const html = await readReport(env, 'r/' + h + '/' + m[1] + '/index.html');
          return html ? new Response(html, { status: 200, headers: htmlHeaders() }) : res(404, 'not found');
        }
        if (req.method === 'POST' && p === '/report/link') {
          let j; try { j = JSON.parse(dec.decode(body)); } catch (e) { return res(400, 'bad json'); }
          if (!j || !DAY.test(j.date || '')) return res(400, 'bad date');
          const token = await makeLink(env, { kid: a.kid, h, d: j.date, exp: Date.now() + LIMITS.linkMs });
          return json(200, { url: url.origin + '/v/' + token, expiresInSec: LIMITS.linkMs / 1000 });
        }
      }
      return res(404, 'not found');
    } catch (e) {
      // 로그에는 경로와 오류 종류만 (본문·서명·토큰은 남기지 않음)
      console.log('error', p.startsWith('/v/') ? '/v/*' : p, String((e && e.message) || e).slice(0, 80)); // 링크 토큰은 경로에 있어도 지움
      return res(502, 'upstream error');
    }
  },
};
