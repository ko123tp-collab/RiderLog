// 순수 계산 함수 시험: 근무일·주간 경계, 실수령, 보스 식.
import test from 'node:test';
import assert from 'node:assert/strict';
import { makePage, seoul } from './harness.mjs';

const page = makePage({ now: seoul(2026, 12, 4, 21, 30) });
const wkKey = ts => page.run('key(wkStart(workDate(' + ts + ')))');
const weekFrom = ts => page.run('dayFrom(wkStart(workDate(' + ts + ')))');

test('근무일은 새벽 6시에 넘어간다', () => {
  assert.equal(page.run('key(workDate(' + seoul(2026, 12, 4, 5, 59, 59) + '))'), '2026-12-03');
  assert.equal(page.run('key(workDate(' + seoul(2026, 12, 4, 6, 0, 0) + '))'), '2026-12-04');
  assert.equal(page.run('key(workDate(' + seoul(2026, 12, 4, 23, 59) + '))'), '2026-12-04');
  assert.equal(page.run('key(workDate(' + seoul(2026, 12, 5, 0, 30) + '))'), '2026-12-04');
});

// 명세 §2.8.1 표: 주 = 수요일 06:00 ~ 다음 수요일 06:00 직전
test('주간 경계 (수요일 06시)', () => {
  const rows = [
    [seoul(2026, 12, 2, 5, 59, 59), '2026-11-25'],
    [seoul(2026, 12, 2, 6, 0, 0), '2026-12-02'],
    [seoul(2026, 12, 8, 23, 30), '2026-12-02'],
    [seoul(2026, 12, 9, 5, 59, 59), '2026-12-02'],
    [seoul(2026, 12, 9, 6, 0, 0), '2026-12-09']
  ];
  for (const [ts, k] of rows) assert.equal(wkKey(ts), k, new Date(ts).toString());
  assert.equal(weekFrom(seoul(2026, 12, 2, 6, 0, 0)), seoul(2026, 12, 2, 6, 0, 0));
  assert.equal(weekFrom(seoul(2026, 12, 9, 5, 59, 59)), seoul(2026, 12, 2, 6, 0, 0));
});

test('실수령 식 netOf: 차감률과 건당 77원', () => {
  assert.equal(page.run('FEE_PER'), 77);
  assert.equal(page.run('netOf(100000, 20, { rate: 0.04 })'), 100000 * 0.96 - 77 * 20);
  assert.equal(page.run('netOf(0, 3, { rate: 0.04 })'), 0); // 음수가 되지 않음
});

test('보스 식 bossOf: 1,000원 단위 올림', () => {
  const M = '{ settings: { workSpend: 20000 } }';
  assert.equal(page.run('bossOf(' + M + ', { T: 100001, extra: 0, immediate: { fixed: 0 } })'), 121000);
  assert.equal(page.run('bossOf(' + M + ', { T: 100000, extra: 5000, immediate: { fixed: 1000 } })'), 126000);
});

test('기록 저장소 업데이트를 미루면 홈에 안내 카드 (PR 2)', () => {
  const p = makePage({ now: seoul(2026, 12, 4, 21, 30), before: c => { c._dbBlocked = 'no_space'; } });
  assert.match(p.run('renderHome()'), /기록 저장소를 업데이트하지 못했어요/);
  assert.match(p.run('renderHome()'), /저장 공간이 부족/);
  assert.doesNotMatch(page.run('renderHome()'), /기록 저장소를 업데이트하지 못했어요/);
});
