// 자동 생성 — callindex.js·callindex-site.js를 고친 뒤 node worker/build-callindex.mjs
// 지사 사이트에 맞닿는 부분만 모은 파일. 사이트가 바뀌면 여기만 고친다.
// 사이트 화면이 쓰는 것과 같은 요청 3개(로그인·콜지수·현황)만 보낸다.
const call = (url, path, init = {}) => fetch(new URL(path, url), {
  ...init, redirect: 'manual', signal: AbortSignal.timeout(12_000),
  headers: { 'content-type': 'application/json', 'x-nurion-platform': 'baemin', ...(init.headers || {}) },
});

/** 토큰을 돌려준다. 아이디·비밀번호를 거절당하면 null, 서버·통신 문제면 예외(비밀번호 실패로 세지 않음) */
async function login(url, id, pw) {
  const r = await call(url, '/api/login', { method: 'POST', body: JSON.stringify({ loginId: id, password: pw }) });
  if (r.status >= 500 || (r.status >= 300 && r.status < 400)) throw new Error('login ' + r.status);
  const j = await r.json();              // JSON이 아니면(차단 페이지 등) 예외
  return j && j.ok && typeof j.token === 'string' && j.token ? j.token : null;
}

// 사이트 화면과 같은 기준: 숫자가 글자("51")로 와도 받는다. 비었으면 NaN
const num = (v) => (v === null || v === undefined || v === '' ? NaN : Number(v));

/**
 * 그 근무일(06시~) 지사 전체 누적 완료 = 피크 칸 완료 합 + 기사별 시간외(24~09시) 합. 사이트 화면과 같은 칸을 쓴다.
 * 합계만 돌려주고 기사 이름·개인 건수는 남기지 않는다. 한쪽이라도 못 읽으면 null(반쪽 합계를 맞는 값처럼 쓰지 않게)
 */
function branchDone(d) {
  const list = Array.isArray(d.peakSlots) ? d.peakSlots : Array.isArray(d.peaks) ? d.peaks : null;
  const slots = list ? list.map((x) => num(x.completed ?? x.value))
    : d.peaks && typeof d.peaks === 'object' ? ['morning', 'afternoon', 'evening', 'night'].map((k) => num(d.peaks[k])) : [];
  if (!slots.length || !Array.isArray(d.riders)) return null;
  const out = d.riders.map((r) => num(r && r.slaOutComplete)).filter(Number.isFinite);
  if (d.riders.length && !out.length) return null;
  const sum = [...slots, ...out].reduce((a, b) => a + b, 0);
  return Number.isFinite(sum) && sum >= 0 ? Math.round(sum) : null;
}

/** {idx, riders, done}. 로그인이 풀렸으면(401) null. 못 쓰는 값이면 {why} — 이유는 형식만 적고 내용은 적지 않는다 */
async function read(url, token) {
  const headers = { authorization: 'Bearer ' + token };
  const [a, b] = await Promise.all([call(url, '/api/call-index?summary=1', { headers }), call(url, '/api/dashboard', { headers })]);
  if (a.status === 401 || b.status === 401) return null;
  if (!a.ok || !b.ok) throw new Error('read ' + a.status + ' ' + b.status);
  const c = (await a.json()).data || {}, d = ((await b.json()).data || {}).center || {};   // 인원은 data.center 안에 있다
  const at = num(c.sourceAt), srv = num(c.serverNow);
  const age = (Number.isFinite(srv) ? srv : Date.now()) - at;
  const idx = num(c.score), riders = num(d.summary && d.summary.runCount);
  const why = [];
  if (c.enabled === false) why.push('콜지수 꺼짐');
  if (c.state !== 'ready') why.push('콜지수 상태 ' + (/^[a-z]{1,20}$/.test(c.state) ? c.state : typeof c.state));
  if (!Number.isFinite(idx)) why.push('점수 없음');
  if (Number.isFinite(age) && age > 180_000) why.push('오래된 값 ' + Math.round(age / 60_000) + '분');
  if (d.liveReady === false) why.push('인원 집계 중');
  if (!Number.isFinite(riders)) why.push(d.summary ? '인원 없음' : '현황 자료 없음');
  return why.length ? { why: why.join(', ') } : { idx, riders, done: branchDone(d) };
}

// 콜지수 수집 Worker (2026-12-25 마스터). 수신함(inbox.js)과 분리된 별도 Worker `riderlog-callindex`.
// - 3분마다(cron */3) 지사 사이트에 마스터 계정으로 로그인해 지사 콜지수·운행 인원·누적 완료 세 숫자만 KV에 쌓는다.
//   한 줄 = [시각 ms, 지수, 인원, 그 근무일 지사 누적 완료(못 읽으면 null)]. 12/25 초반 줄은 3칸
//   기사 이름·개인 실적은 읽어도 저장하지 않는다.
// - 개인용 앱만 READ_KEY로 읽는다: GET /latest, GET /day/YYYY-MM-DD
// 설정(대시보드에서 직접 입력, 채팅·저장소 금지): Secret SITE_ID, SITE_PW, READ_KEY / 변수 SITE_URL / KV 바인딩 DATA

const MIN = 60_000;
const KEEP = 60 * 86400;            // KV 보관 60일(초). 앱이 riderlog-data/index/로 옮겨 둔다
const STALE_LOGIN = 30 * MIN;       // 로그인 실패 뒤 다시 해 보는 간격 — 연속 시도로 계정이 잠기지 않게
const MAX_FAIL = 3;                 // 연속 실패하면 멈춤. 비밀번호를 고친 뒤 POST /retry

/** 근무일(KST 06시 기준) */
function workDay(ts) {
  return new Date(ts + 9 * 3600_000 - 6 * 3600_000).toISOString().slice(0, 10);
}

/** 이상한 값은 저장하지 않는다 */
function valid(s) {
  return !!s && Number.isFinite(s.idx) && s.idx >= 0 && s.idx <= 100 && Number.isInteger(s.riders) && s.riders >= 0 && s.riders < 2000;
}

/** 최신 값 + 화살표용 15분 전 값 */
function latest(rows) {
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

async function collect(env, now, site = { login, read }) {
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
async function tick(env, now, site) {
  return (await recent(env, now, 2.5 * MIN)) ? 'skip' : collect(env, now, site);
}
/** 알람이 안 돌 때 대비: 누가 물어봤는데 최근 숫자가 없으면 그 자리에서 가져온다. 최대 1분에 한 번 */
let lastPull = -Infinity;
async function pull(env, now, site) {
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

async function handle(req, env, now, site) {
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
