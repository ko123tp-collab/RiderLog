// 시간 목표 · 금액 가리기 (2026-12-26): 가짜 데이터로 화면과 랭크 판정만 본다 (시간 세기는 TimeGoalTest.kt)
import test from 'node:test';
import assert from 'node:assert/strict';
import { makePage, seoul } from './harness.mjs';

const NOW = seoul(2026, 12, 4, 21, 30);
const page = () => { const p = makePage({ now: NOW }); p.run("setGoal({ type: 'time' })"); return p; };

test('기본 8시간, 30분 단위로 바뀌고 1~16시간 안에서만', () => {
  const p = page();
  assert.equal(p.json('goalCfg({ settings: mSettings() }).time.daily'), 480);
  p.run('timeStep(30)');
  assert.equal(p.json('moneyCtx().timeT'), 510);
  p.run('for (let i = 0; i < 40; i++) timeStep(-30)');
  assert.equal(p.json('moneyCtx().timeT'), 60);
});

test('금액 보스 계산은 시간 목표로 바꿔도 그대로', () => {
  assert.equal(page().json('moneyCtx().bossG'), makePage({ now: NOW }).json('moneyCtx().bossG'));
});

test('가리면 홈·모험 화면에 오늘 금액·건수가 없고, 풀면 다시 나온다', () => {
  const p = page();
  const inc = p.run('(() => { const f = dayFrom(workDate(Date.now())), d = load(f, f + DAY); return num(stats(d, f, f + DAY).income); })()');
  assert.ok(p.run('renderHome()').includes(inc));
  p.run('setHideMoney(true)');
  const h = p.run('renderHome()');
  assert.ok(!h.includes(inc));
  assert.doesNotMatch(h, /오늘 완료|시간당|이번 주 누적|보스 반영|배민 앱 [0-9]/);
  assert.match(h, /남음/); assert.match(h, /금액 보기/); assert.match(h, /권 내 수락률/);
  assert.doesNotMatch(p.run('renderAdv()'), /주간 레이드/);
  p.run('setHideMoney(false)');
  assert.ok(p.run('renderHome()').includes(inc));
});

test('운행 시작을 누르면 고르는 창, 다시 시작할 땐 안 뜸', () => {
  const p = page();
  p.run('startShift()');
  assert.equal(p.json('!!st.startAsk'), true);
  assert.match(p.run('startSheet()'), /금액 보고 시작[\s\S]*금액 가리고 시작/);
  p.run('st.startAsk = false; resumeShift()');
  assert.equal(p.json('!!st.startAsk'), false);
  const q = makePage({ now: NOW }); q.run('startShift()');
  assert.equal(q.json('!!st.startAsk'), false); // 다른 목표 방식은 지금처럼 바로 시작
});

test('랭크: 시간을 채우면 처치, 계약 퇴근은 연속만 유지, 못 채우면 끊김', () => {
  const p = page();
  const r = log => p.json('rankState(' + JSON.stringify({ bossLog: log }) + ', "2026-12-04")');
  const win = { g: 100000, gross: 1, tm: 480, tms: 480 * 60000 }, ct = { g: 100000, gross: 1, tm: 480, tms: 300 * 60000, ct: true }, miss = { g: 100000, gross: 999999, tm: 480, tms: 300 * 60000 };
  let x = r({ '2026-12-01': win, '2026-12-02': ct, '2026-12-03': win });
  assert.deepEqual([x.streak, x.pts, x.kills], [2, 2, 2]);
  x = r({ '2026-12-01': win, '2026-12-02': miss });
  assert.equal(x.streak, 0); // 돈을 많이 벌었어도 시간으로 판정
  x = r({ '2026-12-02': win, '2026-12-03': Object.assign({ on: true }, miss), '2026-12-04': miss });
  assert.equal(x.streak, 1); // 6시를 넘긴 근무 중·오늘은 아직 판정 전
  x = r({ '2026-12-01': { g: 100000, gross: 120000 }, '2026-12-02': { g: 100000, gross: 90000 }, '2026-12-03': { g: 100000, gross: 100000 } });
  assert.deepEqual([x.streak, x.kills], [1, 2]); // 옛 금액 기록은 그대로
});
