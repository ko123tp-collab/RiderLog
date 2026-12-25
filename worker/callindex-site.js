// 지사 사이트에 맞닿는 부분만 모은 파일. 사이트가 바뀌면 여기만 고친다.
// 사이트 화면이 쓰는 것과 같은 요청 3개(로그인·콜지수·현황)만 보낸다.
const call = (url, path, init = {}) => fetch(new URL(path, url), {
  ...init, redirect: 'manual', signal: AbortSignal.timeout(12_000),
  headers: { 'content-type': 'application/json', 'x-nurion-platform': 'baemin', ...(init.headers || {}) },
});

/** 토큰을 돌려준다. 아이디·비밀번호를 거절당하면 null, 서버·통신 문제면 예외(비밀번호 실패로 세지 않음) */
export async function login(url, id, pw) {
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
export function branchDone(d) {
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
export async function read(url, token) {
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
