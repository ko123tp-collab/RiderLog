// 콜지수 수집 Worker (2026-12-25 마스터). 수신함(inbox.js)과 분리된 별도 Worker `riderlog-callindex`.
// - 3분마다(cron */3) 지사 사이트에 마스터 계정으로 로그인해 지사 콜지수·운행 인원·누적 완료 세 숫자만 KV에 쌓는다.
//   한 줄 = [시각 ms, 지수, 인원, 그 근무일 지사 누적 완료(못 읽으면 null)]. 12/25 초반 줄은 3칸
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

async function sample(env, now, site) {
  const url = env.SITE_URL;
  const auth = (await env.DATA.get('auth', 'json')) || { token: null, fails: 0, at: 0 };
  let out = auth.token ? await site.read(url, auth.token) : null;   // null = 로그인이 풀림
  if (!out) {
    if (auth.fails >= MAX_FAIL) return 'stopped';
    if (auth.fails > 0 && now - auth.at < STALE_LOGIN) return 'wait';
    const token = await site.login(url, env.SITE_ID, env.SITE_PW);
    await env.DATA.put('auth', JSON.stringify({ token, fails: token ? 0 : auth.fails + 1, at: now }));
    if (!token) return 'login-failed';
    out = await site.read(url, token);
    if (!out) {                                                      // 새 토큰도 거절 — 로그인 반복 방지
      await env.DATA.put('auth', JSON.stringify({ token: null, fails: auth.fails + 1, at: now }));
      return 'login-failed';
    }
  }
  if (!valid(out)) return 'no-data|' + (out.why || '범위 밖 값');
  const key = 'd:' + workDay(now);
  const rows = (await env.DATA.get(key, 'json')) || [];
  const done = Number.isInteger(out.done) ? out.done : null;
  rows.push([now, Math.round(out.idx), out.riders, done]);
  await env.DATA.put(key, JSON.stringify(rows), { expirationTtl: KEEP });
  return done === null ? 'ok|지사 완료 건수는 못 읽음' : 'ok';
}

export async function collect(env, now, site = { login, read }) {
  let result, why = '';
  try { [result, why = ''] = (await sample(env, now, site)).split('|'); } catch (e) {
    result = 'site-error';
    why = /^(login|read) [\d ]+$/.test(e.message) ? e.message : e.name;   // 상태 번호나 오류 종류만(본문·계정 정보 금지)
  }
  // 결과가 바뀔 때만 저장(무료 KV 쓰기 한도 아끼기)
  const old = await env.DATA.get('state', 'json');
  if (!old || old.result !== result || (old.why || '') !== why) await env.DATA.put('state', JSON.stringify({ result, why, since: now }));
  return result;
}

async function recent(env, now, ms) {
  const rows = (await env.DATA.get('d:' + workDay(now), 'json')) || [];
  return rows.length > 0 && now - rows[rows.length - 1][0] < ms;
}
/** 알람: 간격을 1분으로 둬도 3분에 한 번만 저장(무료 KV 쓰기 하루 1,000번) */
export async function tick(env, now, site) {
  return (await recent(env, now, 2.5 * MIN)) ? 'skip' : collect(env, now, site);
}
/** 알람이 안 돌 때 대비: 누가 물어봤는데 최근 숫자가 없으면 그 자리에서 가져온다. 최대 1분에 한 번 */
let lastPull = -Infinity;
export async function pull(env, now, site) {
  if (now - lastPull < MIN || (await recent(env, now, 4.5 * MIN))) return;
  lastPull = now;
  await collect(env, now, site);
}

const SAY = { ok: '정상: 콜지수·인원·지사 완료 건수를 모으고 있어요', 'no-data': '로그인은 됐지만 사이트가 지금 숫자를 안 줘요(집계 중·점검)', 'login-failed': '아이디나 비밀번호를 사이트가 거절했어요', wait: '로그인 실패 뒤 30분 쉬는 중', stopped: '로그인 3번 실패로 멈췄어요', 'site-error': '사이트에 연결하지 못했어요' };

async function same(a, b) {
  const h = async (s) => new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(s)));
  const [x, y] = [await h(a), await h(b)];
  let d = 0;
  for (let i = 0; i < x.length; i++) d |= x[i] ^ y[i];
  return d === 0;
}
const json = (o, status = 200) => new Response(JSON.stringify(o), { status, headers: { 'content-type': 'application/json', 'cache-control': 'no-store' } });

export async function handle(req, env, now, site) {
  // 첫 화면: 숫자·계정 정보 없이 상태만(설치 확인용)
  if (req.method === 'GET' && new URL(req.url).pathname === '/') {
    const miss = ['SITE_URL', 'SITE_ID', 'SITE_PW', 'READ_KEY'].filter((k) => !env[k]);
    if (!miss.length) await pull(env, now, site);
    const st = await env.DATA.get('state', 'json');
    const text = miss.length ? '설정에 빠진 값이 있어요: ' + miss.join(', ')
      : st ? (SAY[st.result] || st.result) + (st.why ? ' (' + st.why + ')' : '') + ' · v5' : '아직 한 번도 안 돌았어요. 1분 뒤에 새로고침하세요 · v5';
    return new Response(text, { headers: { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store' } });
  }
  const got = (req.headers.get('authorization') || '').replace(/^Bearer /, '');
  if (!env.READ_KEY || env.READ_KEY.length < 20 || !(await same(got, env.READ_KEY))) return json({ error: 'unauthorized' }, 401);
  const p = new URL(req.url).pathname;
  if (req.method === 'GET' && p === '/latest') {
    await pull(env, now, site);
    let rows = (await env.DATA.get('d:' + workDay(now), 'json')) || [];
    if (rows.length < 6) rows = ((await env.DATA.get('d:' + workDay(now - 86400_000), 'json')) || []).concat(rows);
    return json({ latest: latest(rows) });
  }
  const m = p.match(/^\/day\/(\d{4}-\d{2}-\d{2})$/);
  if (req.method === 'GET' && m) return json({ date: m[1], rows: (await env.DATA.get('d:' + m[1], 'json')) || [] });
  if (req.method === 'POST' && p === '/retry') { await env.DATA.delete('auth'); return json({ ok: true }); }
  return json({ error: 'not found' }, 404);
}

export default {
  async scheduled(ev, env) {
    // 로그에는 결과 이름만. 쿠키·비밀번호·응답 본문은 남기지 않는다
    console.log('callindex', await tick(env, Date.now()));
  },
  fetch: (req, env) => handle(req, env, Date.now()),
};
