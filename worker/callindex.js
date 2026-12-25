// 콜지수 수집 Worker (2026-12-25 마스터). 수신함(inbox.js)과 분리된 별도 Worker `riderlog-callindex`.
// - 3분마다(cron */3) 지사 사이트에 마스터 계정으로 로그인해 지사 콜지수·운행 인원 두 숫자만 KV에 쌓는다.
//   기사 이름·개인 실적은 읽어도 저장하지 않는다.
// - 개인용 앱만 READ_KEY로 읽는다: GET /latest, GET /day/YYYY-MM-DD
// 설정(대시보드에서 직접 입력, 채팅·저장소 금지): Secret SITE_ID, SITE_PW, READ_KEY / 변수 SITE_URL / KV 바인딩 DATA
import { login, read } from './callindex-site.js';

export const MIN = 60_000;
const KEEP = 60 * 86400;            // KV 보관 60일(초). 앱이 riderlog-data/index/로 옮겨 둔다
const STALE_LOGIN = 30 * MIN;       // 로그인 실패 뒤 다시 해 보는 간격 — 연속 시도로 계정이 잠기지 않게
const MAX_FAIL = 3;                 // 연속 실패하면 멈춤. 비밀번호를 고친 뒤 POST /retry

/** 근무일(KST 06시 기준) */
export function workDay(ts) {
  return new Date(ts + 9 * 3600_000 - 6 * 3600_000).toISOString().slice(0, 10);
}

/** 이상한 값은 저장하지 않는다 */
export function valid(s) {
  return !!s && Number.isFinite(s.idx) && s.idx >= 0 && s.idx <= 100 && Number.isInteger(s.riders) && s.riders >= 0 && s.riders < 2000;
}

/** 최신 값 + 화살표용 15분 전 값 */
export function latest(rows) {
  if (!rows.length) return null;
  const [ts, idx, riders] = rows[rows.length - 1];
  let prev = null;
  for (const r of rows) if (ts - r[0] >= 12 * MIN && ts - r[0] <= 25 * MIN) prev = r[1];
  return { ts, idx, riders, prev };
}

export async function collect(env, now, site = { login, read }) {
  const auth = (await env.DATA.get('auth', 'json')) || { cookie: null, fails: 0, at: 0 };
  let out = null;
  if (auth.cookie) out = await site.read(env.SITE_URL, auth.cookie);      // 로그인이 풀렸으면 null
  if (!out) {
    if (auth.fails >= MAX_FAIL) return 'stopped';
    if (auth.fails > 0 && now - auth.at < STALE_LOGIN) return 'wait';
    let cookie = null;
    try { cookie = await site.login(env.SITE_URL, env.SITE_ID, env.SITE_PW); } catch (e) { cookie = null; }
    if (cookie) out = await site.read(env.SITE_URL, cookie);
    const ok = !!(cookie && out);
    await env.DATA.put('auth', JSON.stringify({ cookie: ok ? cookie : null, fails: ok ? 0 : auth.fails + 1, at: now }));
    if (!ok) return 'login-failed';
  }
  if (!valid(out)) return 'bad-data';
  const key = 'd:' + workDay(now);
  const rows = (await env.DATA.get(key, 'json')) || [];
  rows.push([now, Math.round(out.idx), out.riders]);
  await env.DATA.put(key, JSON.stringify(rows), { expirationTtl: KEEP });
  return 'ok';
}

async function same(a, b) {
  const h = async (s) => new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(s)));
  const [x, y] = [await h(a), await h(b)];
  let d = 0;
  for (let i = 0; i < x.length; i++) d |= x[i] ^ y[i];
  return d === 0;
}
const json = (o, status = 200) => new Response(JSON.stringify(o), { status, headers: { 'content-type': 'application/json', 'cache-control': 'no-store' } });

export async function handle(req, env, now) {
  const got = (req.headers.get('authorization') || '').replace(/^Bearer /, '');
  if (!env.READ_KEY || env.READ_KEY.length < 20 || !(await same(got, env.READ_KEY))) return json({ error: 'unauthorized' }, 401);
  const p = new URL(req.url).pathname;
  if (req.method === 'GET' && p === '/latest') {
    let rows = (await env.DATA.get('d:' + workDay(now), 'json')) || [];
    if (rows.length < 6) rows = ((await env.DATA.get('d:' + workDay(now - 86400_000), 'json')) || []).concat(rows);
    return json({ latest: latest(rows) });
  }
  const m = p.match(/^\/day\/(\d{4}-\d{2}-\d{2})$/);
  if (req.method === 'GET' && m) return json({ date: m[1], rows: (await env.DATA.get('d:' + m[1], 'json')) || [] });
  if (req.method === 'GET' && p === '/status') {
    const a = (await env.DATA.get('auth', 'json')) || { fails: 0, at: 0 };
    return json({ loggedIn: !!a.cookie, fails: a.fails, at: a.at, stopped: a.fails >= MAX_FAIL });
  }
  if (req.method === 'POST' && p === '/retry') { await env.DATA.delete('auth'); return json({ ok: true }); }
  return json({ error: 'not found' }, 404);
}

export default {
  async scheduled(ev, env) {
    // 로그에는 결과 이름만. 쿠키·비밀번호·응답 본문은 남기지 않는다
    console.log('callindex', await collect(env, Date.now()));
  },
  fetch: (req, env) => handle(req, env, Date.now()),
};
