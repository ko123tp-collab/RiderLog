// 개인용(P) 돈 계산 기준선: 가짜 가계부 3종 × 날짜 5개.
// mPlan · bossOf · moneyCtx 의 주요 값과 정산 나눠 담기(inMoves) 결과를 기록해 두고,
// 이후 PR 에서 P 계산이 바뀌지 않았는지 비교한다.
import test from 'node:test';
import assert from 'node:assert/strict';
import { makePage, seoul, checkBaseline } from './harness.mjs';

const DATES = [
  ['fri-night', seoul(2026, 12, 4, 21, 30)],   // 평일 운행 중
  ['mon-off', seoul(2026, 12, 7, 14, 0)],      // 월요일 = 가짜 가계부의 휴무 요일
  ['before-6', seoul(2026, 12, 9, 5, 30)],     // 새벽 6시 전 (전날 근무일)
  ['xmas', seoul(2026, 12, 25, 19, 0)],
  ['month-end', seoul(2026, 12, 31, 22, 0)]
];

const LEDGERS = {
  // 미리보기 기본 가계부 그대로
  plain: M => M,
  // 고정비가 며칠 안에 몰린 경우 (월세 마감 임박 + 일회성 큰 지출)
  crowded: (M, now) => {
    const d = new Date(now - 6 * 3600000);
    const day = n => { const x = new Date(d.getFullYear(), d.getMonth(), d.getDate() + n); return x; };
    const k = x => x.getFullYear() + '-' + String(x.getMonth() + 1).padStart(2, '0') + '-' + String(x.getDate()).padStart(2, '0');
    M.bills.push({ id: 11, name: '가짜 카드값', amount: 380000, cycle: 'month', day: day(1).getDate(), date: null, paused: false });
    M.bills.push({ id: 12, name: '가짜 보험', amount: 120000, cycle: 'month', day: day(2).getDate(), date: null, paused: false });
    M.bills.push({ id: 13, name: '가짜 수리비', amount: 250000, cycle: 'once', day: null, date: k(day(3)), paused: false });
    return M;
  },
  // 저축 금고에서 빌린 돈이 있는 경우
  loan: (M, now) => {
    M.loans.push({ id: 1, ts: now - 3 * 86400000, from: 'cash', to: 'fixed', amount: 150000, note: '가짜 대출' });
    M.potLog.unshift({ id: 50, ts: now - 3 * 86400000, pot: 'cash', amount: -150000, note: '대출 · 가짜 대출', tx: null });
    M.potLog.unshift({ id: 51, ts: now - 3 * 86400000, pot: 'fixed', amount: 150000, note: '대출 · 가짜 대출', tx: null });
    return M;
  }
};

const PICK = `(() => {
  const C = moneyCtx();
  const P = C.P;
  const ins = C.M.txs.filter(t => t.kind === 'in').map(t => ({ tx: t.id, target: t.target, moves: inMoves(C.M, P, t) }));
  return {
    tk: C.tk, work: C.work, boss: C.boss, goal: C.goal, bossG: C.bossG, goalG: C.goalG, essG: C.essG,
    free: C.free, pendingSum: C.pendingSum, passHeld: C.passHeld, workHold: C.workHold,
    netToday: C.netToday, appGross: C.appGross, fee: { rate: C.fee.rate, learned: C.fee.learned },
    parts: C.parts, bind: C.bind,
    P: { T: P.T, immediate: P.immediate, rate: P.rate, extra: P.extra, quest: P.quest, month: P.month,
         occ: P.occ.map(o => ({ kind: o.kind, name: o.name, amount: o.amount, due: o.due, i: o.i, covered: o.covered, short: o.short, wd: o.wd, late: !!o.late, now: !!o.now })) },
    bossOf: bossOf(C.M, P),
    inMoves: ins,
    plans: C.M.plans
  };
})()`;

function run(ledger, now) {
  const base = makePage({ now }).json('window._mm');
  const M = LEDGERS[ledger](base, now);
  return makePage({ now, mm: M }).json(PICK);
}

for (const ledger of Object.keys(LEDGERS)) {
  test('P 돈 계산 기준선: ' + ledger, () => {
    const out = {};
    for (const [name, now] of DATES) out[name] = run(ledger, now);
    checkBaseline('personal/money-' + ledger + '.json', out);
  });
}

test('돈 계산은 같은 조건이면 같은 결과', () => {
  assert.deepEqual(run('crowded', DATES[0][1]), run('crowded', DATES[0][1]));
});

test('휴무일에는 보스가 0', () => {
  const r = run('plain', DATES[1][1]);
  assert.equal(r.work, false);
  assert.equal(r.boss, 0);
});

test('목표 직접 입력: 화면 보스만 바뀌고 나눠 담기·저축 계획은 그대로 (PR 7)', () => {
  const now = DATES[0][1];
  const auto = run('plain', now);
  const base = makePage({ now }).json('window._mm');
  base.settings.goal = { type: 'money', money: { mode: 'manual', amount: 123400 } };
  const r = makePage({ now, mm: base }).json(PICK);
  assert.equal(r.boss, 124000);
  assert.deepEqual(r.parts, [['직접 정한 목표', 124000]]);
  assert.deepEqual(r.inMoves, auto.inMoves);
  assert.deepEqual(r.P, auto.P);
});

test('주간 프로모션: 건수·남은 건수·예상 금액, 미확인 분리, 수입에 안 더함 (PR 11)', () => {
  const now = seoul(2026, 12, 4, 21, 30);
  const base = makePage({ now }).json('window._mm');
  base.settings.goal = { type: 'money', promo: { platform: 'all', weekTarget: 250, payFrom: 101, perCall: 1500 } };
  const p = makePage({ now, mm: base });
  const s = p.json('promoState(JSON.parse(A.moneyState()), Date.now())');
  assert.equal(s.wk, '2026-12-02');
  assert.equal(s.count, 0);            // 가짜 기록은 모두 업데이트 전(앱 미확인)
  assert.ok(s.unknown > 0);
  assert.equal(s.R, 250);
  assert.equal(s.est, 0);
  assert.equal(s.status, 'pending');
  const s2 = p.json('(() => { const M = JSON.parse(A.moneyState()); M.settings.goal.promo.adjust = { week: "2026-12-02", count: 172, ts: Date.now() }; return promoState(M, Date.now()); })()');
  assert.equal(s2.count, 172);
  assert.equal(s2.R, 78);
  assert.equal(s2.est, 72 * 1500);
  assert.equal(p.json('moneyCtx().boss'), run('plain', now).boss);
});

test('정산 나누기: 고정비 하루 몫이 먼저, 보스는 안정선으로 깎지 않음(12/7), 덜 번 날은 생활비·휴무 용돈이 덜 채워짐', () => {
  const now = seoul(2026, 12, 4, 21, 30);
  const base = makePage({ now }).json('window._mm');
  const pick = `(() => { const C = moneyCtx(), P = C.P; return { rate: P.rate, cut: P.cut, imm: P.immediate.fixed, mv: makeMoves(C.M, P, 400000, 1, 0) }; })()`;
  // 안정선을 아주 높게: 줄이는 것 없음, 고정비 → 생활비 → 휴무 용돈 순서
  base.settings.stableLine = 9999999;
  const a = makePage({ now, mm: base }).json(pick);
  assert.equal(a.cut.off, 0); assert.equal(a.cut.living, 0);
  assert.equal(a.mv[0].pot, 'fixed');
  assert.ok(a.mv[0].amount >= Math.ceil((a.imm + a.rate.fixed) / 1000) * 1000);
  assert.equal(a.rate.living, base.settings.living);
  // 안정선을 아주 낮게 해도 보스 구성은 그대로 (12/7: 안정선은 알림선)
  base.settings.stableLine = 1000;
  const b = makePage({ now, mm: base }).json(pick);
  assert.equal(b.cut.off, 0); assert.equal(b.cut.living, 0);
  assert.equal(b.rate.living, a.rate.living); assert.equal(Math.round(b.rate.off), Math.round(a.rate.off));
  // 덜 번 날: 근무비 + 고정비 몫만 들어오면 생활비·휴무 용돈엔 안 감
  const low = 20000 + Math.ceil((a.imm + a.rate.fixed) / 1000) * 1000;
  const d = makePage({ now, mm: base }).json(`(() => { const C = moneyCtx(); return makeMoves(C.M, C.P, ${low}, 1, 0); })()`);
  assert.equal(d[0].pot, 'fixed');
  assert.ok(!d.some(m => m.pot === 'living' || m.pot === 'off'));
  // 비상 휴무를 늘리면 고정비 하루 몫이 줄지 않음 (일주일 안 마감은 실제 근무일 그대로)
  base.settings.stableLine = 9999999; base.settings.emgDays = 8;
  const c = makePage({ now, mm: base }).json(pick);
  assert.ok(c.rate.fixed >= a.rate.fixed);
});

test('보스 바닥 = 안정선(기본 11만), 남는 몫은 고정비 쿠션(고정비 하루 몫 × 4일)까지 → 그다음 저축 (12/7)', () => {
  const now = seoul(2026, 12, 4, 21, 30);
  const base = makePage({ now }).json('window._mm');
  base.bills = base.bills.map(b => Object.assign(b, { paused: true }));   // 고정비 없음 → 필요한 돈이 바닥보다 작음
  const r = makePage({ now, mm: base }).json(`(() => { const C = moneyCtx(), P = C.P; return { boss: C.boss, parts: C.parts, cush: P.cushion, mv: makeMoves(C.M, P, 110000, 1, 0) }; })()`);
  assert.equal(r.boss, 110000);
  assert.ok(r.parts.some(p => /쿠션/.test(p[0])));
  assert.equal(r.cush.target, 0);                  // 고정비가 없으면 쿠션 목표도 0
  assert.ok(r.mv.some(m => m.save));               // 남는 몫은 저축으로
  base.settings.stableLine = 50000;
  const s = makePage({ now, mm: base }).json('moneyCtx().boss');
  assert.ok(s < 110000);
});

test('정산은 번 날 보스 목록대로 나눔: 보스만큼 벌면 생활비·휴무 용돈까지 채워지고, 덜 번 날은 휴무 용돈 → 생활비 순으로 줄임 (12/8)', () => {
  const now = seoul(2026, 12, 4, 15, 0);   // 12/3(목) 근무분이 12/4(금) 오후에 들어옴
  const base = makePage({ now }).json('window._mm');
  // 입금 날이 마감인 고정비 (번 날엔 하루 몫에 녹아 있다가, 입금 날엔 '오늘 낼 돈'이 됨)
  base.bills.push({ id: 91, name: '가짜 범칙금', amount: 90000, cycle: 'once', day: null, date: '2026-12-04', paused: false });
  const r = makePage({ now, mm: base }).json(`(() => {
    const C = moneyCtx(), M = C.M, PY = mPlan(M, addDays(C.P.today, -1)), won = a => Math.ceil(a / 1000) * 1000;
    const need = { fixed: won(PY.immediate.fixed + PY.rate.fixed), living: won(PY.rate.living), off: won(PY.rate.off) };
    const all = M.settings.workSpend + need.fixed + need.living + need.off;
    return { need, imm: C.P.immediate.fixed, full: makeMoves(M, C.P, all, 1, 0), short: makeMoves(M, C.P, all - need.off - 5000, 1, 0) };
  })()`);
  const got = (mv, pot) => (mv.find(m => m.pot === pot) || { amount: 0 }).amount;
  assert.ok(r.imm > 0);                              // 입금 날엔 범칙금이 '오늘 낼 돈'
  assert.ok(r.need.fixed >= r.imm);                  // 번 날 고정비 몫 안에 오늘 마감분이 들어 있음
  assert.equal(got(r.full, 'fixed'), r.need.fixed);
  assert.equal(got(r.full, 'living'), r.need.living);
  assert.equal(got(r.full, 'off'), r.need.off);
  // 휴무 용돈만큼 + 5천 원 덜 벌면: 고정비 그대로, 휴무 용돈 0, 생활비 5천 원 덜
  assert.equal(got(r.short, 'fixed'), r.need.fixed);
  assert.equal(got(r.short, 'off'), 0);
  assert.equal(got(r.short, 'living'), r.need.living - 5000);
});

test('고정비 쿠션은 따로 묶어 둠: 고정비 계산에 안 쓰고, 정산이 비면(쉰 날) 쿠션이 메워 고정비 몫이 그대로 (12/8)', () => {
  const now = seoul(2026, 12, 10, 15, 0);
  const base = makePage({ now }).json('window._mm');
  const at = fixed => {
    const M = JSON.parse(JSON.stringify(base));
    M.potLog.unshift({ id: 900, ts: now - 3600000, pot: 'fixed', amount: fixed - ((makePage({ now, mm: base }).json('moneyCtx().M.pots.fixed')) || 0), note: '시험', tx: null });
    return makePage({ now, mm: M }).json('(() => { const P = moneyCtx().P; return { rate: P.rate.fixed, cush: P.cushion }; })()');
  };
  const z = at(0);
  assert.ok(z.cush.target > 40000);
  const half = Math.round(z.cush.need + z.cush.target / 2);
  const a = at(half), b = at(half - 20000), full = at(Math.round(z.cush.need + z.cush.target));
  assert.ok(Math.abs(a.cush.have - z.cush.target / 2) < 2);        // 일정에 필요한 돈을 넘는 만큼이 쿠션
  assert.ok(Math.abs(b.cush.have - (a.cush.have - 20000)) < 2);   // 2만 원 빈 만큼 쿠션이 줄고
  assert.ok(Math.abs(b.rate - a.rate) < 1);                       // 고정비 하루 몫은 그대로
  assert.ok(Math.abs(full.rate - a.rate) < 1);                    // 쿠션이 차 있어도 고정비 몫을 깎는 데 안 씀
  assert.ok(Math.abs(full.cush.short) < 2);
});

test('예상 보스(12/11): 입금 안 된 어제 실수령을 나눠 담았다고 침 → 예상 ≤ 정산 빠진 보스, 입금되면 보조 값 없음', () => {
  const now = seoul(2026, 12, 4, 9, 0);   // 12/3 근무분이 아직 입금 전
  const base = makePage({ now }).json('window._mm');
  const pick = '(() => { const C = moneyCtx(); return { boss: C.boss, raw: C.bossRaw, un: C.unsettled, txt: unsettledText(C) }; })()';
  const a = makePage({ now, mm: base }).json(pick);
  assert.deepEqual(a.un.days, ['2026-12-03']);
  assert.ok(a.un.net > 0);
  assert.ok(a.raw != null && a.boss <= a.raw);
  assert.match(a.txt, /12월 3일분 .*원\)이 안 들어오면/);
  // 오늘 오후 정산이 들어온 뒤: 입금 안 된 날이 없어 보조 값도 없음
  const b0 = JSON.parse(JSON.stringify(base));
  b0.txs.unshift({ id: 990, ts: seoul(2026, 12, 4, 14, 0), kind: 'in', party: '배민 익일정산', amount: a.un.net, target: 'income', status: 'done', balance: null });
  const b = makePage({ now: seoul(2026, 12, 4, 15, 0), mm: b0 }).json(pick);
  assert.equal(b.un, null);
  assert.equal(b.raw, null);
  assert.equal(b.txt, '');
});

test('예상 보스: 입금 안 된 근무일이 없으면(어제 미근무) 예상 금고 = 정산 빠진 금고', () => {
  const now = seoul(2026, 12, 4, 9, 0);
  const r = makePage({ now }).json('(() => { const C = moneyCtx(); const E = expectedPots(C.M, C.today, null, []); return { E, boss: bossOf(mWithPots(C.M, E.pots), mPlan(mWithPots(C.M, E.pots), C.today)), raw: bossOf(mWithPots(C.M, E.rawPots), mPlan(mWithPots(C.M, E.rawPots), C.today)) }; })()');
  assert.deepEqual(r.E.pots, r.E.rawPots);
  assert.equal(r.boss, r.raw);
});

test('보스 예상표(12/11): 첫날 = 오늘 예상 보스, 휴무일 0, 예상 휴무를 넣으면 그 뒤 보스가 같거나 오름, 실제 M은 그대로', () => {
  const now = seoul(2026, 12, 4, 9, 0);
  const r = makePage({ now }).json(`(() => {
    const C = moneyCtx(), before = JSON.stringify(C.M);
    const a = bossForecast(C.M, C.today, {}, 30);
    const pick = a.filter(x => !x.off)[3].k;
    const b = bossForecast(C.M, C.today, { [pick]: 1 }, 30);
    return { boss: C.boss, a, b, pick, same: before === JSON.stringify(C.M) };
  })()`);
  assert.equal(r.a.length, 30);
  assert.equal(r.a[0].boss, r.boss);
  for (const x of r.a) if (x.off) assert.equal(x.boss, 0);
  const i = r.b.findIndex(x => x.k === r.pick);
  assert.equal(r.b[i].boss, 0); assert.ok(r.b[i].sim);
  // 60일 창 안의 근무일이 줄어 앞날 보스도 같거나 오를 수 있음
  for (let j = 0; j < 30; j++) if (j !== i) if (!r.a[j].off) assert.ok(r.b[j].boss >= r.a[j].boss, r.a[j].k + ' ' + r.b[j].boss + ' < ' + r.a[j].boss);
  assert.ok(r.same);
});
