// 지인용(S) 보스 A 방식: 고정비 회차를 창 안 근무일 수로 똑같이 나눔 (명세 2.6.2)
import test from 'node:test';
import assert from 'node:assert/strict';
import { makePage, seoul } from './harness.mjs';

const NOW = seoul(2026, 12, 4, 21, 30);
const bill = (id, name, amount, cycle, day, date) => ({ id, name, amount, cycle, day: day ?? null, date: date ?? null, paused: false, variable: false });

function plan(edit) {
  const M = makePage({ now: NOW, share: true }).json('window._mm');
  M.settings.offWeekdays = []; M.off = {}; M.paid = []; M.overs = [];
  M.bills = [bill(1, '월세', 300000, 'month', 10), bill(2, '주간', 70000, 'week', 3), bill(4, '일회A', 100000, 'once', null, '2026-12-20'), bill(5, '일회B', 110000, 'once', null, '2026-12-14')];
  M.settings.billMeta = { 4: { created: '2026-12-01' } };
  if (edit) edit(M);
  const p = makePage({ now: NOW, share: true, mm: M });
  return { r: p.json('sharePlan(JSON.parse(A.moneyState()), workDate(Date.now()))'), p };
}

test('회차별 하루 몫의 합 (월 30일창 1만 + 주 7일창 1만 + 등록일 있는 일회 20일창 5천 + 등록일 미확인 일회 11일창 1만)', () => {
  const { r, p } = plan();
  assert.equal(r.boss, 35000);
  assert.deepEqual(r.unknown.map(x => x.calcFrom), ['2026-12-04']);
  assert.deepEqual(p.json('JSON.parse(A.moneyState()).settings.billMeta[5]'), { calcFrom: '2026-12-04', createdUnknown: true });
  assert.equal(p.json('moneyCtx().boss'), 35000);
});

test('낸 회차는 빠지고, 마감 지난 미납은 다시 안 넣고 카드로', () => {
  const { r } = plan(M => { M.paid.push({ bill: 2, due: '2026-12-09', ts: NOW, tx: null }); M.bills.push(bill(6, '지난달', 50000, 'month', 1)); });
  const od = r.overdue.map(o => o.b.name + ' ' + o.due);
  assert.ok(od.includes('지난달 2026-12-01'));
  assert.ok(!od.some(x => x.startsWith('주간 2026-11')));  // 지난 회차는 가장 최근 것만
  // 지난달(12/1 미납)은 다시 안 넣고, 다음 회차(12/2~1/1, 31일) 몫 50000/31 만 들어감
  assert.equal(r.boss, Math.ceil((10000 + 5000 + 10000 + 50000 / 31) / 1000) * 1000);
});

test('휴무일은 0, 근무일 0일 창은 빼고 경고, 고정비 없으면 0', () => {
  assert.equal(plan(M => { M.off['2026-12-04'] = 1; }).r.boss, 0);
  const z = plan(M => { M.settings.offWeekdays = [0, 1, 2, 3, 4, 5, 6]; });
  assert.ok(z.r.zero.length > 0);
  assert.equal(z.r.boss, 0);
  assert.equal(plan(M => { M.bills = []; }).r.boss, 0);
});

test('휴무를 늘리면 같은 창의 하루 몫이 커진다', () => {
  const a = plan(M => { M.bills = [bill(2, '주간', 70000, 'week', 3)]; }).r.boss;
  const b = plan(M => { M.bills = [bill(2, '주간', 70000, 'week', 3)]; M.off['2026-12-05'] = 1; }).r.boss;
  assert.equal(a, 10000);
  assert.equal(b, Math.ceil(70000 / 6 / 1000) * 1000);
});
