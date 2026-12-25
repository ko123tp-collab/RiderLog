import test from 'node:test';
import assert from 'node:assert/strict';
import { collect, tick, handle, latest, workDay, valid, MIN } from '../callindex.js';
import { login, read, branchDone } from '../callindex-site.js';
const KEY = 'k'.repeat(32);
function env() {
  const m = new Map(); let puts = 0;
  return { SITE_URL: 'https://s.test', SITE_ID: 'i', SITE_PW: 'p', READ_KEY: KEY, m, get puts() { return puts; },
    DATA: { get: async (k) => (m.has(k) ? JSON.parse(m.get(k)) : null), put: async (k, v) => { puts++; m.set(k, v); }, delete: async (k) => { m.delete(k); } } };
}
const T = Date.parse('2026-12-25T21:00:00+09:00');
const req = (p, k = KEY, method = 'GET') => new Request('https://x' + p, { method, headers: { authorization: 'Bearer ' + k } });

test('근무일은 06시에 바뀐다', () => {
  assert.equal(workDay(Date.parse('2026-12-26T05:59:00+09:00')), '2026-12-25');
  assert.equal(workDay(Date.parse('2026-12-26T06:00:00+09:00')), '2026-12-26');
});
test('로그인은 한 번, 저장은 표본마다 한 번', async () => {
  const e = env(); let logins = 0;
  const site = { login: async () => { logins++; return 'c'; }, read: async () => ({ idx: 63.4, riders: 51, name: '개인정보' }) };
  for (let i = 0; i < 5; i++) assert.equal(await collect(e, T + i * 3 * MIN, site), 'ok');
  assert.equal(logins, 1); assert.equal(e.puts, 7);
  assert.deepEqual(JSON.parse(e.m.get('d:2026-12-25'))[0], [T, 63, 51, null]);
  assert.ok(![...e.m.values()].join().includes('개인정보'));
});
test('로그인이 풀리면 다시 로그인', async () => {
  const e = env(); let good = 'a';
  const site = { login: async () => good, read: async (u, c) => (c === good ? { idx: 50, riders: 10 } : null) };
  await collect(e, T, site); good = 'b';
  assert.equal(await collect(e, T + 3 * MIN, site), 'ok');
});
test('실패하면 30분 간격, 3번이면 멈추고 retry로 풀림', async () => {
  const e = env(); let n = 0; const site = { login: async () => { n++; return null; }, read: async () => null };
  for (let i = 0; i < 100; i++) await collect(e, T + i * 3 * MIN, site);
  assert.equal(n, 3); assert.equal(await collect(e, T + 9e8, site), 'stopped');
  assert.equal((await handle(req('/retry', KEY, 'POST'), e, T)).status, 200);
  await collect(e, T + 9e8, site); assert.equal(n, 4);
});
test('사이트 장애는 비밀번호 실패로 세지 않고, 로그인 뒤 읽기가 실패해도 토큰은 남는다', async () => {
  const e = env(); let n = 0;
  assert.equal(await collect(e, T, { login: async () => { n++; return 't'; }, read: async () => { throw new Error('x'); } }), 'site-error');
  assert.equal(JSON.parse(e.m.get('auth')).token, 't');
  for (let i = 0; i < 20; i++) await collect(e, T + i * MIN, { login: async () => { n++; return 't'; }, read: async () => ({}) });
  assert.equal(n, 1);
  const e2 = env(); let k = 0;
  for (let i = 0; i < 100; i++) await collect(e2, T + i * 3 * MIN, { login: async () => { k++; return 't'; }, read: async () => null });
  assert.equal(k, 3);
});
test('사이트 요청 모양과 응답 해석 (가짜 서버)', async () => {
  const real = globalThis.fetch; const seen = []; let ci = { state: 'ready', score: 63, sourceAt: 1000, serverNow: 31_000 }, st = 200, live = true, run = 51;
  globalThis.fetch = async (u, o) => { seen.push([u.pathname + u.search, o.method || 'GET', o.headers, o.body]);
    if (u.pathname === '/api/login') return Response.json(JSON.parse(o.body).password === 'p' ? { ok: true, token: 'tok' } : { ok: false, message: 'x' });
    return Response.json({ ok: true, data: u.pathname === '/api/call-index' ? ci : { user: {}, center: { liveReady: live, summary: { runCount: run }, peakSlots: [{ completed: 800 }, { completed: '445' }], riders: [{ name: '홍길동', slaOutComplete: 3 }, { slaOutComplete: null }] } } }, { status: st }); };
  try {
    const S = 'https://site.test';
    assert.equal(await login(S, 'i', 'p'), 'tok'); assert.equal(await login(S, 'i', 'no'), null);
    assert.deepEqual(JSON.parse(seen[0][3]), { loginId: 'i', password: 'p' });
    assert.deepEqual(await read(S, 'tok'), { idx: 63, riders: 51, done: 1248 }); assert.equal(seen[2][2].authorization, 'Bearer tok');
    ci = { ...ci, serverNow: 999_000 }; assert.match((await read(S, 'tok')).why, /오래된 값 17분/);
    ci = { state: 'ready', score: '63' }; run = '51'; assert.deepEqual(await read(S, 'tok'), { idx: 63, riders: 51, done: 1248 });
    ci = { state: 'waiting' }; run = null; assert.equal((await read(S, 'tok')).why, '콜지수 상태 waiting, 점수 없음, 인원 없음');
    st = 401; assert.equal(await read(S, 'tok'), null);
    st = 503; await assert.rejects(read(S, 'tok'));
  } finally { globalThis.fetch = real; }
});
test('첫 화면은 숫자 없이 상태만', async () => {
  const e = env(); await collect(e, T, { login: async () => 't', read: async () => ({ idx: 63, riders: 51 }) });
  const s = await (await handle(req('/', 'no'), e, T)).text(); assert.match(s, /정상/); assert.ok(!/63|51/.test(s));
});
test('이상한 값은 버린다', () => {
  assert.ok(!valid({ idx: NaN, riders: 3 })); assert.ok(!valid({ idx: 101, riders: 3 })); assert.ok(!valid({ idx: 5 })); assert.ok(valid({ idx: 0, riders: 0 }));
});
test('키 없이는 못 읽고, 최신값엔 15분 전 값이 붙는다', async () => {
  const e = env(); e.m.set('d:2026-12-25', JSON.stringify([0, 3, 6, 9, 12, 15, 18].map((x) => [T + x * MIN, 40 + x, 50])));
  assert.equal((await handle(req('/latest', 'no'), e, T)).status, 401);
  e.READ_KEY = ''; assert.equal((await handle(req('/latest', ''), e, T)).status, 401); e.READ_KEY = KEY;
  const j = await (await handle(req('/latest'), e, T + 18 * MIN)).json();
  assert.deepEqual(j.latest, { ts: T + 18 * MIN, idx: 58, riders: 50, prev: 46 });
  assert.equal(latest([]), null);
  assert.equal((await (await handle(req('/day/2026-12-25'), e, T)).json()).rows.length, 7);
});
test('알람이 1분이어도 3분에 한 번만 저장', async () => {
  const e = env(); const site = { login: async () => 't', read: async () => ({ idx: 50, riders: 9 }) };
  for (let i = 0; i < 1440; i++) await tick(e, T + i * MIN, site);
  assert.ok(e.puts > 470 && e.puts < 490, String(e.puts));
});
test('알람이 안 돌아도 물어보면 바로 가져오고, 연달아 열어도 1분에 한 번', async () => {
  const e = env(); let n = 0; const site = { login: async () => 't', read: async () => { n++; return { idx: 63, riders: 51 }; } }; const T2 = T + 30 * 86400_000;
  assert.match(await (await handle(req('/'), e, T2, site)).text(), /정상/);
  const seen = n; await handle(req('/'), e, T2 + 1000, site); assert.equal(n, seen);
  const j = await (await handle(req('/latest'), e, T2 + 5 * MIN, site)).json(); assert.equal(j.latest.idx, 63); assert.equal(j.latest.ts, T2 + 5 * MIN);
  const bad = { login: async () => { throw new Error('login 503'); } };
  assert.match(await (await handle(req('/'), env(), T2 + 60 * MIN, bad)).text(), /연결하지 못했어요 \(login 503\)/);
  const e3 = env(); e3.SITE_PW = ''; assert.match(await (await handle(req('/'), e3, T2, site)).text(), /빠진 값이 있어요: SITE_PW$/);
  const e4 = env(); assert.equal(await collect(e4, T2, { login: async () => 't', read: async () => ({ why: '인원 없음' }) }), 'no-data');
  assert.match(await (await handle(req('/'), e4, T2 + 200 * MIN, { login: async () => 't', read: async () => ({ why: '인원 없음' }) })).text(), /\(인원 없음\)/);
});
test('지사 누적 완료: 반쪽 합계는 쓰지 않는다', async () => {
  assert.equal(branchDone({ peaks: { morning: 1, afternoon: 2, evening: 3, night: 4 }, riders: [{ slaOutComplete: 5 }] }), 15);
  assert.equal(branchDone({ peakSlots: [{ value: 7 }], riders: [] }), 7);
  assert.equal(branchDone({ peakSlots: [{ completed: 7 }] }), null);
  assert.equal(branchDone({ peakSlots: [{ completed: null }], riders: [] }), null);
  assert.equal(branchDone({ peakSlots: [{ completed: 7 }], riders: [{ name: 'a' }] }), null);
  assert.equal(branchDone({}), null);
  const e = env(); const T3 = T + 90 * 86400_000;
  await handle(req('/'), e, T3, { login: async () => 't', read: async () => ({ idx: 63, riders: 51, done: 1248 }) });
  const j = await (await handle(req('/day/' + workDay(T3)), e, T3)).json(); assert.deepEqual(j.rows, [[T3, 63, 51, 1248]]);
});
