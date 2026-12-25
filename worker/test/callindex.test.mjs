import test from 'node:test';
import assert from 'node:assert/strict';
import { collect, handle, latest, workDay, valid, MIN } from '../callindex.js';
const KEY = 'k'.repeat(32);
function env() {
  const m = new Map(); let puts = 0;
  return { SITE_ID: 'i', SITE_PW: 'p', READ_KEY: KEY, m, get puts() { return puts; },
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
  assert.equal(logins, 1); assert.equal(e.puts, 6);
  assert.deepEqual(JSON.parse(e.m.get('d:2026-12-25'))[0], [T, 63, 51]);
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
