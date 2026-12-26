/* ================= 가계부: 계산 ================= */
/* MONEY-ENGINE-START */
const POTS = {
  fixed: { app: '카카오페이', name: '고정비', icon: '💳' },
  living: { app: '네이버페이', name: '생활비', icon: '🛒' },
  off: { app: '당근페이', name: '휴무 용돈', icon: '🥕' },
  cash: { app: '현금', name: '저축', icon: '💵' }
};
const FEE_PER = 77;
const SPEND_CATS = ['배달음식', '편의점', '카페', '식당', '마트', '쇼핑', '교통·충전', '게임·구독', '생활·병원', '기타'];
const WD = '일월화수목금토';

function mIsOff(M, k) {
  if (M.off && M.off[k] != null) return M.off[k] === 1;
  return (M.settings.offWeekdays || []).indexOf(parseKey(k).getDay()) >= 0;
}
function billHits(b, d) {
  if (b.cycle === 'month') { const last = new Date(d.getFullYear(), d.getMonth() + 1, 0).getDate(); return d.getDate() === Math.min(b.day || 1, last); }
  if (b.cycle === 'week') return d.getDay() === b.day;
  if (b.cycle === 'once') return b.date === key(d);
  return false;
}
function dayDiff(a, b) { return Math.round((parseKey(a) - parseKey(b)) / DAY); }
/** 매달 금액이 바뀌는 항목: 가장 최근에 확인한 금액 (없으면 기본 금액) */
function lastAmount(M, b) {
  let best = null;
  for (const o of (M.overs || [])) if (o.bill === b.id && o.amount != null && (!best || o.due > best.due)) best = o;
  for (const p of (M.paid || [])) if (p.bill === b.id && p.amount != null && (!best || p.due > best.due)) best = p;
  return best ? best.amount : b.amount;
}
/** from~to 사이 고정비 회차. 이번 회차만 바꾼 금액·날짜를 반영 (due = 원래 날짜, date = 실제 낼 날짜) */
function billOcc(M, from, to) {
  const ov = {};
  for (const o of (M.overs || [])) ov[o.bill + '|' + o.due] = o;
  const out = [], fk = key(from), tk = key(to);
  for (let d = addDays(from, -21); d <= addDays(to, 21); d = addDays(d, 1)) {
    const k = key(d);
    for (const b of M.bills) {
      if (b.paused || !billHits(b, d)) continue;
      const o = ov[b.id + '|' + k];
      const date = o && o.newDue ? o.newDue : k;
      if (date < fk || date > tk) continue;
      const fixedAmt = o && o.amount != null;
      out.push({ b, due: k, date, amount: fixedAmt ? o.amount : (b.variable ? lastAmount(M, b) : b.amount), over: !!o, moved: date !== k, needAmt: !!b.variable && !fixedAmt });
    }
  }
  return out;
}
/** 내부 대출: 빌려준 금고로 들어오는 돈이 오래된 대출부터 갚는 걸로 계산 */
function loanState(M) {
  const loans = (M.loans || []).map(l => Object.assign({}, l, { back: 0 })).sort((a, b) => a.ts - b.ts);
  for (const f of (M.inflow || [])) {
    if (/^대출|잔액 맞춤/.test(f.note || '')) continue;
    let amt = f.amount;
    for (const l of loans) {
      if (amt <= 0) break;
      if (l.from !== f.pot || l.ts > f.ts || l.back >= l.amount) continue;
      const a = Math.min(amt, l.amount - l.back);
      l.back += a; amt -= a;
    }
  }
  const owed = { fixed: 0, living: 0, off: 0, cash: 0 };
  for (const l of loans) { l.left = l.amount - l.back; owed[l.from] += l.left; }
  return { loans, open: loans.filter(l => l.left > 0), owed };
}
/** 한 주 = 수요일 ~ 화요일 (배민 정산 주 기준) */
function wkStart(d) { return addDays(d, -((d.getDay() + 4) % 7)); }
function cycleText(b) {
  if (b.cycle === 'month') return '매월 ' + b.day + '일';
  if (b.cycle === 'week') return '매주 ' + WD[b.day] + '요일';
  if (b.cycle === 'once') { const d = parseKey(b.date); return (d.getMonth() + 1) + '/' + d.getDate() + ' 한 번'; }
  return '';
}
/** (예전 저축 퀘스트 자리) 이제 저축은 '안정선 위 흑자 → 현금'으로 대체. 다른 코드가 읽는 모양만 유지 */
function saveQuest(M, today) {
  return { stage: 0, streak: 0, up: 0, target: 0, got: 0, done: true, off: mIsOff(M, key(today)), next: 0, maxed: true, bonus: false, bonusUntil: '', weekN: 0, hist: {} };
}
function potOffM(M, k) { return ((M.settings && M.settings.potOff) || []).indexOf(k) >= 0; }
/** 12/5 분배 기준 설정 (없으면 기본값): 안정선, 비상 휴무 일수·그날 쓰는 돈, 고정비 쿠션 일수 */
function mSet(M) {
  const s = M.settings || {}, n = (v, d) => (v != null && v !== '' && !isNaN(+v) ? +v : d);
  return { stableLine: n(s.stableLine, 110000), emgDays: n(s.emgDays, 3), emgSpend: n(s.emgSpend, 20000), cushionWork: n(s.cushionWork, 4) };
}
/** 꺼 둔 금고(생활비·휴무 용돈)는 옮기지 않고 통장에 남기니, 근무일마다 고정 몫으로 보스에 더함 */
function planExtra(M) {
  const s = M.settings; let x = 0;
  if (potOffM(M, 'living')) x += s.living;
  if (potOffM(M, 'off')) { const wk = (s.offWeekdays || []).length; x += wk ? Math.round(s.offBase * wk / Math.max(1, 7 - wk)) : 0; }
  return x;
}
/** 오늘 보스: 고정비 평평한 몫(60일 중 가장 빠듯한 마감 기준, 비상 휴무 뺀 근무일) + 생활비 + 휴무 용돈 + 근무비 (안정선으로 깎지 않음, 12/7) */
function bossOf(M, P) {
  const need = P.T + M.settings.workSpend + (P.extra || 0) + P.immediate.fixed;
  // 12/7 마스터 결정: 안정선(10만)은 바닥. 필요한 돈이 적은 날도 안정선만큼 벌어 고정비 쿠션을 쌓아 두고,
  // 그 쿠션이 나중에 몰리는 고정비를 미리 막아 보스가 안정선 위로 튀지 않게 함. 필요한 돈이 더 크면 그대로(깎지 않음).
  return Math.ceil(Math.max(need, mSet(M).stableLine) / 1000) * 1000;
}
/**
 * 앞으로 나갈 돈(고정비·매일 생활비·휴무 용돈)을 금고 잔액으로 가까운 것부터 채우고,
 * 모자란 돈을 '그날 전까지 남은 근무일'로 나눠 근무일 하루 목표(T)를 구한다.
 * 오늘 번 돈은 다음 날 들어오므로 마감일 전날까지의 근무일만 센다.
 */
function mPlan(M, today, horizon) {
  today = today || workDate(Date.now()); horizon = horizon || 60;
  const s = M.settings, paid = {};
  for (const p of M.paid) paid[p.bill + '|' + p.due] = p;
  const quest = saveQuest(M, today);
  const occ = [], tk0 = key(today);
  for (const x of billOcc(M, addDays(today, -7), addDays(today, horizon))) {
    const i = dayDiff(x.date, tk0), pd = paid[x.b.id + '|' + x.due];
    if (i < 0 && (pd || x.date < M.start)) continue;
    occ.push({ kind: 'bill', id: x.b.id, name: x.b.name, amount: pd && pd.amount != null ? pd.amount : x.amount, due: x.due, date: x.date, i, pot: 'fixed', paid: !!pd, over: x.over, moved: x.moved, needAmt: x.needAmt && !pd && i <= 7 });
  }
  for (let i = 0; i <= horizon; i++) {
    const d = addDays(today, i), k = key(d);
    {
      // 생활비는 근무한 날 하루당 (휴무일 몫까지 감안한 금액이라 휴무일엔 따로 안 잡음)
      if (!mIsOff(M, k) && !potOffM(M, 'living')) occ.push({ kind: 'living', name: '생활비', amount: s.living, due: k, i, pot: 'living' });
      if (mIsOff(M, k) && !potOffM(M, 'off')) {
        const bonus = quest.bonus && k <= quest.bonusUntil;
        occ.push({ kind: 'off', name: '휴무 용돈', amount: bonus ? s.offBonus : s.offBase, bonus, due: k, i, pot: 'off' });
      }
    }
  }
  occ.sort((a, b) => a.i - b.i);
  const L = loanState(M);
  const wd = [];
  let w = 0;
  for (let i = 0; i <= horizon + 1; i++) { wd[i] = w; if (!mIsOff(M, key(addDays(today, i)))) w++; }
  // 12/5 마스터 결정: 근무비·고정비가 최우선, 생활비·휴무 용돈은 줄여도 되는 돈.
  // 고정비만 '마감까지 필요한 돈 ÷ 그 전 근무일'의 가장 빠듯한 값(평평한 몫)으로 잡고,
  // 근무일은 비상 휴무(한 달 emgDays 일)만큼 덜 센다 → 갑자기 쉬어도 보스가 튀지 않음.
  const MS = mSet(M), emgDays = MS.emgDays, emgSpend = MS.emgSpend;
  const perMonth = Math.max(1, wd[horizon + 1] * 30 / (horizon + 1));
  const kE = Math.max(0.5, 1 - emgDays / perMonth);
  const wdAll = Math.max(1, wd[horizon + 1] * kE);
  // 고정비 쿠션(12/8 마스터 결정): 고정비 하루 몫 × cushionWork 일을 고정비 금고 안에 따로 묶어 둠.
  // 쿠션은 고정비 납부 계산에 안 씀 → 평소엔 안 줄어듦. 쉬어서 정산이 비면 그만큼 쿠션이 대신 메우고(보스 그대로),
  // 줄어든 쿠션은 보스를 넘긴 돈·안정선 차액으로 다시 채움.
  // 쿠션 = 고정비 금고 − '지금부터 하루 평균 몫(rS)만 모아도 모든 마감을 맞추려면 지금 있어야 할 돈'.
  const fx = occ.filter(o => o.pot === 'fixed' && !o.paid);   // 지난 마감인데 '냈어요'를 안 누른 것도 금고 돈을 먼저 쓰므로 포함
  // 하루 평균 몫 rS: 반복 고정비(매월·매주)의 한 달 평균 ÷ 한 달 근무일(비상 휴무 뺀). 60일 창에 들고 나는 항목 때문에 흔들리지 않게.
  let perMon = 0;
  for (const b of M.bills) if (!b.paused) perMon += b.cycle === 'month' ? (b.variable ? lastAmount(M, b) : b.amount) : b.cycle === 'week' ? b.amount * 52 / 12 : 0;
  const rS = perMon / Math.max(1, perMonth * kE);
  let cumA = 0, needNow = 0;
  for (const o of fx) {
    cumA += o.amount;
    const wdj = o.i <= 0 ? 0 : wd[o.i] * kE;   // 7일 안팎 구분 없이 같은 기준(쿠션이 하루 사이 출렁이지 않게)
    needNow = Math.max(needNow, cumA - rS * wdj);
  }
  const fixedPot = Math.max(0, (M.pots && M.pots.fixed) || 0);
  const cushTarget = Math.round(rS * MS.cushionWork);
  const cushHave = Math.max(0, Math.min(cushTarget, fixedPot - needNow));
  const left = {};
  for (const p in POTS) left[p] = Math.max(0, (M.pots && M.pots[p]) || 0);
  left.fixed = Math.max(0, fixedPot - cushHave);
  for (const o of occ) {
    if (o.paid) { o.covered = o.amount; o.short = 0; continue; }
    const c = Math.min(left[o.pot], o.amount);
    left[o.pot] -= c; o.covered = c; o.short = o.amount - c;
  }
  const immediate = { fixed: 0, living: 0, off: 0 }, rate = { fixed: 0, living: 0, off: 0 };
  let cumF = 0, offShort = 0, offShort14 = 0, cushion = 0, bind = null, big = null;
  for (const o of occ) {
    o.wd = o.i <= 0 ? 0 : wd[o.i];
    if (o.short <= 0) continue;
    if (o.i < 0) { o.late = true; continue; } // 지난 건 '냈나요?'로만 물어보고 목표에는 안 넣음
    if (o.pot === 'off') { offShort += o.short; if (o.i <= 14) offShort14 += o.short; continue; }
    if (o.pot !== 'fixed') continue; // 생활비는 근무일마다 같은 몫(아래)
    if (o.wd === 0) { immediate.fixed += o.short; o.now = true; continue; }
    cumF += o.short;
    if (!big || o.short > big.short) big = o;
    // 일주일 안의 마감은 실제 근무일로 (몰린 주에 비상 휴무 여유까지 얹으면 압박만 커짐, 12/5)
    const k = o.i <= 7 ? 1 : kE, r = cumF / (o.wd * k);
    if (r > rate.fixed) { rate.fixed = r; bind = { due: o.due, name: big.name, need: cumF, wd: o.wd, wdE: Math.round(o.wd * k * 10) / 10 }; }
  }
  cushion = Math.max(0, cushTarget - cushHave);
  rate.living = potOffM(M, 'living') ? 0 : s.living;
  // 휴무 용돈: 앞으로 휴무일 몫을 고르게 + 비상 휴무 날 쓸 돈 (한 달 emgDays × emgSpend)
  rate.off = potOffM(M, 'off') ? 0 : offShort / wdAll + emgDays * emgSpend / Math.max(1, perMonth - emgDays);
  // 저축(현금)에서 빌린 돈은 일주일 안에 갚는 걸 목표로
  rate.cash = L.owed.cash > 0 ? L.owed.cash / Math.max(1, wd[Math.min(7, horizon)]) : 0;
  // 안정선(12/7 마스터 결정): 보스는 실제로 벌어야 할 돈 그대로. 안정선은 넘을 때 이유를 알려 주는 알림선일 뿐 깎지 않음.
  // 덜 번 날은 정산 나누기(makeMoves)가 고정비부터 채우고 생활비·휴무 용돈을 덜 채움.
  const cut = { off: 0, living: 0 };
  const over = rate.fixed + rate.living + rate.off + rate.cash + s.workSpend + planExtra(M) + immediate.fixed - MS.stableLine;
  const T = rate.fixed + rate.living + rate.off + rate.cash;
  // 이번 달 전체 기준 (참고용)
  const m0 = new Date(today.getFullYear(), today.getMonth(), 1), mDays = new Date(today.getFullYear(), today.getMonth() + 1, 0).getDate();
  let mBills = 0, mOff = 0;
  for (const x of billOcc(M, m0, addDays(m0, mDays - 1))) mBills += x.amount;
  for (let i = 0; i < mDays; i++) if (mIsOff(M, key(addDays(m0, i)))) mOff++;
  const mWork = mDays - mOff;
  const mTotal = mBills + s.living * mWork + s.offBase * mOff + s.workSpend * mWork;
  return {
    occ, immediate, rate, T, quest, wd, loans: L, today, bind, extra: planExtra(M), cut, over: Math.max(0, over),
    cushion: { work: MS.cushionWork, target: cushTarget, have: cushHave, short: cushion, need: needNow }, offNeed: offShort14 + emgSpend, emg: { days: emgDays, spend: emgSpend, k: kE },
    month: { days: mDays, work: mWork, off: mOff, bills: mBills, total: mTotal, perDay: mWork ? mTotal / mWork : null }
  };
}
/**
 * 정산이 들어왔을 때 금고별로 옮길 금액.
 * 1) 빌린 돈 갚기 → 2) 번 날의 보스 몫만큼은 '마감이 가까운 것부터' 금고에 채움 → 3) 보스를 넘겨 번 돈은 전부 저축.
 * 이렇게 해야 보스만큼 벌면 다음 날 보스가 그대로(또는 마감을 넘기면 내려감) 유지돼요.
 */
function makeMoves(M, P, amount, nDays, freeBefore) {
  const ws = M.settings.workSpend, ex = P.extra != null ? P.extra : planExtra(M);
  const perKeep = ws + ex;
  // 이번 입금이 며칠치 근무인지: 익일정산이라 보통 1일. 모르면 금액으로 어림
  const daily = Math.max(20000, P.T + perKeep);
  const n = nDays > 0 ? Math.min(3, nDays) : Math.max(1, Math.round(amount / daily));
  // 근무 중 쓸 돈(n일치, 꺼 둔 금고 몫 포함)은 통장에 남겨 둠. 이미 남아 있는 돈이 있으면 모자란 만큼만
  const keep = freeBefore != null ? Math.max(0, Math.min(perKeep * n, perKeep * n - freeBefore)) : perKeep * n;
  let left = Math.max(0, amount - keep);
  const out = [];
  const owed = P.loans ? P.loans.owed : { fixed: 0, living: 0, off: 0, cash: 0 };
  const put = (pot, a, exact) => {
    a = Math.min(left, exact ? a : Math.ceil(a / 1000) * 1000);
    if (a < 1000) return 0;
    const m = out.find(x => x.pot === pot);
    if (m) m.amount += a; else out.push({ pot, amount: a, done: 0 });
    left -= a; return a;
  };
  // 12/8 마스터 결정: '돈을 번 날'의 보스 목록대로 나눈다. 입금된 날 계획을 새로 짜서 나누면
  // 그 사이 마감이 '오늘 낼 돈'으로 바뀌며 고정비 몫이 커져, 보스만큼 벌어도 생활비·휴무 용돈이 0이 되던 문제.
  // 번 날 = 입금 전날부터 거꾸로 근무일 n개 (휴무일은 건너뜀). 그날 계획은 지금 금고 잔액으로 다시 계산.
  const plans = [];
  if (P.today) for (let d = addDays(P.today, -1), g = 0; plans.length < n && g < 14; d = addDays(d, -1), g++) if (!mIsOff(M, key(d))) plans.push(mPlan(M, d));
  while (plans.length < n) plans.push(P);
  const sum = f => plans.reduce((a, PY) => a + f(PY), 0);
  const won = a => Math.ceil(a / 1000) * 1000;
  // 1) 고정비: 번 날 보스의 고정비 몫(그날 마감분 + 평평한 몫). 덜 번 날에도 이건 먼저 지킴
  let f0 = put('fixed', sum(PY => won(PY.immediate.fixed + PY.rate.fixed)));
  // 오늘 마감인 고정비가 그보다 크면 먼저 확보 (보통은 번 날 몫 안에 들어 있음)
  if (P.immediate.fixed > f0) f0 += put('fixed', P.immediate.fixed - f0);
  // 2) 생활비 → 3) 휴무 용돈(2주치까지) → 4) 저축에서 빌린 돈 갚기. 덜 번 날은 뒤에서부터(빌린 돈 → 휴무 용돈 → 생활비) 덜 채워짐
  put('living', sum(PY => won(PY.rate.living)));
  const offAmt = sum(PY => won(PY.rate.off));
  put('off', Math.min(offAmt, P.offNeed != null ? won(P.offNeed) : offAmt));
  if (owed.cash > 0) put('cash', Math.min(owed.cash, sum(PY => won(PY.rate.cash))));
  // 5) 남은 돈은 고정비 쿠션(갑자기 cushionWork 일 쉬어도 버틸 만큼)이 찰 때까지 고정비로
  if (P.cushion) put('fixed', P.cushion.short);
  // 6) 그래도 남은 돈 → 저축 (장비비: 5천 원 + 1만 원 미만 자투리, 상한까지)
  if (left >= 1000) {
    const pots = M.pots || {};
    const G = (pots.pkgear || 0) + (pots.gear || 0) + (pots.atmgear || 0);
    const room = Math.max(0, (M.settings.gearCap || 300000) - G);
    const amt = Math.floor(left / 1000) * 1000;
    let gear = 0;
    if (room > 0) {
      const base = Math.min(5000, amt);
      gear = Math.min(room, base + ((amt - base) % 10000));
    }
    if (amt >= 1000) { out.push({ pot: M.settings.saveMode === 'pot' ? 'cash' : 'park', amount: amt, done: 0, save: 1, gear }); left -= amt; }
  }
  if (left >= 1000) put('fixed', left);
  return out;
}
/** 고정비 마감 점검: 가장 빠듯한 마감과 정산마다 넣어야 할 금액 */
function fixedSchedule(M, P, pendingFixed) {
  let cum = 0, tot = 0, cov = 0, worst = null, extra = pendingFixed || 0;
  for (const o of P.occ) {
    if (o.pot !== 'fixed' || o.paid || o.i < 0) continue;
    tot += o.amount; cov += o.covered || 0; cum += o.short;
    if (o.short <= 0) continue;
    const need = Math.max(0, cum - extra), per = need / Math.max(1, o.wd);
    if (!worst || per > worst.per) worst = { o, cum, tot, cov, pend: Math.min(extra, cum), need, per, wd: o.wd };
  }
  return worst;
}
/** 입금 처리 방식에 따른 옮기기 계획 (null = 계획 없음) */
/** 이 입금 직전에 새마을금고에 있던 '진짜 쓸 수 있는 돈' (안 옮긴 돈·논외·현금 인출 대기는 뺌). 모르면 null */
function mgFreeBefore(M, t) {
  if (t.balance == null) return null;
  let held = 0;
  for (const p of (M.plans || [])) if (p.tx !== t.id) for (const m of p.moves) if (!m.done) held += m.amount;
  let pass = 0;
  for (const x of M.txs.filter(y => y.ts < t.ts && t.ts - y.ts <= 2 * DAY).sort((a, b) => a.ts - b.ts || a.id - b.id)) {
    if (x.target === 'in:pass' || /^env:/.test(x.target || '')) pass += x.amount;
    else if (x.target === 'out:pass') pass = Math.max(0, pass - x.amount);
  }
  held += pass + Math.max(0, (M.pots && M.pots.atm) || 0);
  return Math.max(0, t.balance - t.amount - held);
}
/** 정산 입금이 며칠치 근무인지: 지난 정산 입금일부터 이번 입금 전날까지의 근무일 수 (모르면 0) */
function depositDays(M, t) {
  let prev = null;
  for (const x of M.txs) if (x.kind === 'in' && x.target === 'income' && x.ts < t.ts && x.id !== t.id && (!prev || x.ts > prev.ts)) prev = x;
  if (!prev) return 0;
  const d1 = workDate(prev.ts), d2 = workDate(t.ts);
  let n = 0;
  for (let d = d1; d < d2; d = addDays(d, 1)) if (!mIsOff(M, key(d))) n++;
  return n;
}
/* ===== 예상 보스 (2026-12-11): 아직 안 옮긴 나눠 담기 + 입금 안 된 지난 근무일 실수령을 평소대로 나눠 담았다고 친 금고 ===== */
/** 금고만 바꾼 얕은 사본 (실제 M은 건드리지 않음) */
function mWithPots(M, pots) { return Object.assign({}, M, { pots: Object.assign({}, M.pots || {}, pots), paid: (M.paid || []).slice(), off: Object.assign({}, M.off || {}) }); }
/** 옮기기 목록을 금고 사본에 더함. 저축(save)은 금고 밖(보스 계산 밖)이라 뺌 */
function addMoves(pots, moves) {
  for (const m of moves || []) if (!m.save && POTS[m.pot]) pots[m.pot] = (pots[m.pot] || 0) + m.amount;
}
/** 입금 안 된 지난 근무일: 마지막 정산 입금의 근무일 ~ 어제 (depositDays 와 같은 기준, 06:00 전 근무분은 그날 오후 입금) */
function unsettledDays(M, today, fee) {
  let prev = null;
  for (const x of M.txs || []) if (x.kind === 'in' && x.target === 'income' && (!prev || x.ts > prev.ts)) prev = x;
  const tk = key(today);
  let from = prev ? workDate(prev.ts) : addDays(today, -1);
  if (dayDiff(tk, key(from)) > 7) from = addDays(today, -7);
  const out = [];
  for (let d = from; key(d) < tk; d = addDays(d, 1)) {
    const f = dayFrom(d), data = load(f, f + DAY), s = stats(data, f, f + DAY);
    // 미션·프로모션은 금요일 지급이라 뺌 — 배달 실수령만
    const net = Math.round(netOf(s.income, feeCount(data.events), fee));
    if (net > 0) out.push({ k: key(d), net });
  }
  return out;
}
function expectedPots(M, today, pendingMoves, unsettled, fee) {
  today = today || workDate(Date.now());
  const pots = {};
  for (const p in POTS) pots[p] = Math.max(0, (M.pots && M.pots[p]) || 0);
  if (!pendingMoves) { pendingMoves = []; for (const p of (M.plans || [])) for (const m of p.moves) if (!m.done) pendingMoves.push(m); }
  addMoves(pots, pendingMoves);
  const rawPots = Object.assign({}, pots);
  const un = unsettled || unsettledDays(M, today, fee || feeInfo(M));
  // 근무일마다 하루치 입금처럼 그다음 날 나눠 담았다고 침 (오래된 날부터)
  for (const u of un) {
    const MS = mWithPots(M, pots), d1 = addDays(parseKey(u.k), 1);
    addMoves(pots, makeMoves(MS, mPlan(MS, d1), u.net, 1, null));
  }
  return { pots, rawPots, unsettled: { days: un.map(u => u.k), list: un, net: un.reduce((a, u) => a + u.net, 0) } };
}
/**
 * 보스 예상표 (시뮬레이션, 저장 안 함): 하루씩 굴림.
 * 그날 보스 → 그날 마감 고정비 '낸 것'으로 → 근무일 생활비·휴무일 휴무 용돈 씀 → 다음 날 아침 전날 보스만큼 번 돈을 나눠 담음.
 * simOff: { 'YYYY-MM-DD': 1 } 예상 휴무.
 */
function bossForecast(M, today, simOff, days, start) {
  today = today || workDate(Date.now()); days = days || 30;
  const E = start || expectedPots(M, today);
  const MS = mWithPots(M, E.pots);
  for (const k in (simOff || {})) if (simOff[k]) MS.off[k] = 1;
  const s = MS.settings, out = [];
  let prevEarn = 0;
  for (let i = 0; i < days; i++) {
    const d = addDays(today, i), k = key(d);
    if (prevEarn > 0) addMoves(MS.pots, makeMoves(MS, mPlan(MS, d), prevEarn, 1, null));
    const P = mPlan(MS, d), off = mIsOff(MS, k);
    const boss = off ? 0 : bossOf(MS, P);
    const bills = P.occ.filter(o => o.kind === 'bill' && o.i === 0 && !o.paid);
    out.push({ k, boss, off, sim: !!(simOff && simOff[k]) && !mIsOff(M, k), bills: bills.map(o => ({ name: o.name, amount: o.amount })) });
    for (const o of bills) { MS.pots.fixed = Math.max(0, (MS.pots.fixed || 0) - o.amount); MS.paid.push({ bill: o.id, due: o.due, amount: o.amount }); }
    if (!off && !potOffM(MS, 'living')) MS.pots.living = Math.max(0, (MS.pots.living || 0) - s.living);
    if (off && !potOffM(MS, 'off')) MS.pots.off = Math.max(0, (MS.pots.off || 0) - s.offBase);
    prevEarn = boss;
  }
  return out;
}
function inMoves(M, P, t) {
  const g = t.target || '';
  if (g === 'income' || g === 'in:split') return makeMoves(M, P, t.amount, g === 'income' ? depositDays(M, t) : 0, mgFreeBefore(M, t));
  const m = /^in:(fixed|living|off|cash)$/.exec(g);
  if (m) return [{ pot: m[1], amount: t.amount, done: 0 }];
  const r = /^in:repay:(\d+)$/.exec(g);
  if (r && P.loans) { const l = P.loans.loans.find(x => x.id === +r[1]); if (l) return [{ pot: l.from, amount: Math.min(t.amount, Math.max(0, l.left) || t.amount), done: 0 }]; }
  return null;
}
function spendBy(M, from, to) {
  const cats = {};
  let total = 0;
  for (const t of M.txs) {
    if (t.kind !== 'out' || !t.target || t.target.indexOf('cat:') !== 0 || t.ts < from || t.ts >= to) continue;
    const c = t.target.slice(4);
    cats[c] = (cats[c] || 0) + t.amount; total += t.amount;
  }
  return { total, list: Object.keys(cats).map(k => [k, cats[k]]).sort((a, b) => b[1] - a[1]) };
}
/* MONEY-ENGINE-END */

/* ================= 가계부: 화면 ================= */
/* 77원 대상 완료 건수: 배민 + 업데이트 전 기록(앱 미확인). 쿠팡은 0원 */
function feeCount(evs) { let n = 0; for (const e of evs || []) if (e.type === 'DELIVER' && (!e.app || e.app === 'baemin')) n++; return n; }
function unknownCount(evs) { let n = 0; for (const e of evs || []) if (e.type === 'DELIVER' && !e.app) n++; return n; }
function netOfEvents(gross, evs, fee) { return netOf(gross, feeCount(evs), fee || curFee()); }
function curFee() { try { return (st.mc || moneyCtx()).fee; } catch (e) { return { rate: 0.04, avgFare: 3500 }; } }
/* 금액 표시 기준: legacy(지금처럼: 홈 실수령, 기록은 앱 금액) / net(모두 실수령) / gross(모두 앱 금액) */
function dispMode() { return mSettings().display || 'legacy'; }
/* 기록 화면의 수입·평균 단가·시급 (계산은 stats 그대로, 실수령이면 같은 비율로 환산) */
function recMoney(s, evs) {
  if (dispMode() !== 'net' || !(s.income > 0)) return { income: s.income, avg: s.avgFare, hourly: s.incomePerHour };
  const k = netOfEvents(s.income, evs) / s.income;
  return { income: Math.round(s.income * k), avg: s.avgFare != null ? Math.round(s.avgFare * k) : s.avgFare, hourly: s.incomePerHour != null ? Math.round(s.incomePerHour * k) : s.incomePerHour };
}
function feeInfo(M) {
  if (st._fee && Date.now() - st._fee.t < 60000) return st._fee;
  const S = M.settings || {};
  const today0 = workDate(Date.now()), f00 = dayFrom(addDays(today0, -14)), t00 = dayFrom(today0);
  const avgFare = stats(load(f00, t00), f00, t00).avgFare || 3500;
  // 처음 한 번: 지금까지 방식 그대로 계산해서 고정값으로 저장 (업데이트 순간 보스·저축 계획이 그대로)
  let fz = S.feeFrozen;
  if (!fz) {
    const old = feeLegacy(M);
    fz = { rate: old.rate, learned: old.learned, at: Date.now() };
    S.feeFrozen = fz;
    if (A.moneySettings) A.moneySettings(JSON.stringify({ feeFrozen: fz }));
  }
  // 이후 학습: 그날 완료가 모두 배달 앱이 확인된 근무일만 (식: 1 − (입금 + 77 × 배민 건수) / 배달료합)
  const rs = [];
  const incs = M.txs.filter(t => t.kind === 'in' && t.target === 'income' && /익일/.test(t.party));
  for (const t of incs) {
    if (rs.length >= 10) break;
    const f = dayFrom(addDays(workDate(t.ts), -1));
    const data = load(f, f + DAY);
    const dl = data.events.filter(e => e.type === 'DELIVER');
    if (!dl.length || dl.some(e => !e.app)) continue;
    const s = stats(data, f, f + DAY);
    if (s.income > 0 && s.unpaid === 0) {
      const r = 1 - (t.amount + FEE_PER * feeCount(dl)) / s.income;
      if (r >= 0 && r <= 0.2) rs.push(r);
    }
  }
  return (st._fee = rs.length ? { t: Date.now(), rate: rs.reduce((a, b) => a + b, 0) / rs.length, learned: rs.length, avgFare }
    : { t: Date.now(), rate: fz.rate, learned: fz.learned, frozen: true, avgFare });
}
/* 업데이트 전 방식 (고정값을 처음 만들 때 한 번만 씀) */
function feeLegacy(M) {
  const rs = [];
  const incs = M.txs.filter(t => t.kind === 'in' && t.target === 'income' && /익일/.test(t.party)).slice(0, 10);
  for (const t of incs) {
    const f = dayFrom(addDays(workDate(t.ts), -1));
    const s = stats(load(f, f + DAY), f, f + DAY);
    if (s.income > 0 && s.unpaid === 0 && s.c.DELIVER > 0) {
      const r = 1 - (t.amount + FEE_PER * s.c.DELIVER) / s.income;
      if (r >= 0 && r <= 0.2) rs.push(r);
    }
  }
  return { rate: rs.length ? rs.reduce((a, b) => a + b, 0) / rs.length : 0.04, learned: rs.length };
}
function grossFor(net, fee) { const k = 1 - fee.rate - FEE_PER / fee.avgFare; return net / (k > 0.5 ? k : 0.9); }
function netOf(gross, n, fee) { return Math.max(0, gross * (1 - fee.rate) - FEE_PER * n); }

function moneyCtx(again) {
  const M = JSON.parse(A.moneyState());
  applyPotLabels(M.settings || {});
  const today = workDate(Date.now()), tk = key(today);
  const P = mPlan(M, today);
  // 새로 들어온 정산(이틀 안)은 옮기기 계획을 한 번 만들어 둠
  if (!again) {
    const planned = new Set(M.planned || []);
    let made = false;
    for (const t of M.txs) {
      if (t.kind !== 'in' || planned.has(t.id) || t.status === 'ask' || Date.now() - t.ts > 6 * DAY) continue;
      const mv = inMoves(M, P, t);
      if (mv) { A.moneySavePlan(String(t.id), JSON.stringify(mv)); made = true; }
    }
    // 생활비 계산 방식이 바뀐 뒤 한 번: 아직 하나도 안 옮긴 최근 계획은 새 방식으로 다시 계산
    try {
      if (!localStorage.getItem('planV3') && A.moneyReplan) {
        localStorage.setItem('planV3', '1');
        for (const p of (M.plans || [])) {
          const t = M.txs.find(x => x.id === p.tx);
          if (!t || p.moves.some(m => m.done) || Date.now() - t.ts > 6 * DAY) continue;
          const mv = inMoves(M, P, t);
          if (mv) { A.moneyReplan(String(t.id), JSON.stringify(mv)); made = true; }
        }
      }
    } catch (e) {}
    if (made) return moneyCtx(true);
  }
  const fee = feeInfo(M);
  const pending = [];
  for (const p of (M.plans || [])) p.moves.forEach((m, i) => { if (!m.done) pending.push({ tx: p.tx, i, pot: m.pot, amount: m.amount, save: m.save ? 1 : 0 }); });
  const pendingSum = pending.reduce((a, m) => a + m.amount, 0);
  const bank = M.bank ? M.bank.balance : null;
  // '바로 나갈 돈'으로 받은 금액 중 아직 안 나간 것
  let passHeld = 0;
  // 이틀 넘게 남은 자투리는 내 돈으로 봄
  // 시간 순서대로: 논외로 받은 돈보다 먼저 나간 '논외 출금'(예: 혼자 처리한 결제)은 받은 돈을 깎지 않음
  for (const t of M.txs.filter(x => Date.now() - x.ts <= 2 * DAY).sort((x, y) => x.ts - y.ts || x.id - y.id)) {
    if (t.target === 'in:pass' || /^env:/.test(t.target || '')) passHeld += t.amount;
    else if (t.target === 'out:pass') passHeld = Math.max(0, passHeld - t.amount);
  }
  // 파킹에서 꺼내 현금 인출 대기 중인 돈도 쓸 수 있는 돈이 아님
  passHeld += Math.max(0, (M.pots && M.pots.atm) || 0);
  const f = dayFrom(today);
  const sdData = load(f, f + DAY), sd = stats(sdData, f, f + DAY);
  const mission = missionToday(sdData, f, tk);
  const work = !mIsOff(M, tk);
  const workHold = work ? 0 : M.settings.workSpend;
  const G = goalCfg(M);
  const manual = G.type === 'money' && G.money.mode === 'manual';
  // 직접 정한 목표(실수령 기준)는 화면 목표에만 쓰고, 나눠 담기·저축 계획(mPlan)은 그대로
  const SP = appInfo().share ? sharePlan(M, today) : null;
  // 예상 보스(12/11, 개인용): 안 옮긴 나눠 담기 + 입금 안 된 지난 근무일 실수령을 평소대로 나눠 담았다고 친 금고로 계산
  let PE = P, EP = null, bossRaw = null, unsettled = null;
  if (!SP) {
    EP = expectedPots(M, today, pending, null, fee);
    const ME = mWithPots(M, EP.pots);
    PE = mPlan(ME, today);
    if (EP.unsettled.days.length) {
      unsettled = EP.unsettled;
      const MR = mWithPots(M, EP.rawPots);
      if (work && !manual) bossRaw = bossOf(MR, mPlan(MR, today));
    }
  }
  const boss = !work ? 0 : manual ? Math.ceil((+G.money.amount || 0) / 1000) * 1000 : SP ? SP.boss : bossOf(mWithPots(M, EP.pots), PE);
  const goal = work ? boss + P.quest.target : 0;

  // 보스·목표·게이지는 모두 실수령 기준 (3.3%·고용보험·건당 77원 뺀 돈)
  const bossG = work ? boss : 0, goalG = work ? goal : 0;
  // 보스 구성 (대략): 금고별 필요 속도 비율로 나눔
  const parts = [];
  if (work && manual) parts.push(['직접 정한 목표', boss]);
  else if (work && SP) SP.parts.forEach(x => parts.push(x));
  else if (work) {
    const R = PE.rate, sumR = R.fixed + R.living + R.off + R.cash, k = 1;
    const add = (label, net) => { if (net > 0) parts.push([label, Math.round(net * k / 1000) * 1000]); };
    if (sumR > 0) { add('고정비 모으기', PE.T * R.fixed / sumR + PE.immediate.fixed); add('생활비', PE.T * R.living / sumR); add('휴무 용돈·비상 휴무', PE.T * R.off / sumR); add('빌린 저축 갚기', PE.T * R.cash / sumR); }
    else add('오늘 낼 고정비', PE.immediate.fixed);
    add('근무 중 지출', M.settings.workSpend);
    add('꺼 둔 금고 몫 (통장에 둠)', PE.extra || 0);
    const diff = bossG - parts.reduce((a, x) => a + x[1], 0);
    if (diff >= 1000) parts.push(['고정비 쿠션 쌓기 (안정선까지)', diff]);
    else if (parts.length) parts[0][1] += diff;
  }
  // 필수선 (약한 날 모드): 고정비 + 생활비만
  const essG = work ? Math.min(bossG, parts.filter(x => x[0] === '고정비 모으기' || x[0] === '생활비' || x[0] === '오늘 낼 고정비').reduce((a, x) => a + x[1], 0)) : 0;
  const weakDays = M.settings.weakDays || [];
  const weak = work && weakDays.indexOf(tk) >= 0;
  const mon = key(wkStart(today));
  const weakUsed = weakDays.filter(k => k >= mon && k !== tk).length;
  const bossEff = weak ? essG : bossG, goalEff = weak ? essG : goalG;
  if (A.moneySetBoss) A.moneySetBoss(JSON.stringify({ day: tk, boss, goal, rate: fee.rate, bossG, goalG, essG, weak, work, mode: G.type, countTarget: G.type === 'count' ? G.count.daily : 0, timeTarget: G.type === 'time' ? G.time.daily : 0 }));
  let spent = 0;
  for (const t of M.txs) if (t.kind === 'out' && t.target.indexOf('cat:') === 0 && key(workDate(t.ts)) === tk) spent += t.amount;
  return {
    M, P, fee, today, tk, pending, pendingSum, passHeld, bank, workHold,
    // 휴무일엔 다음 근무일 근무비를 남겨 두고 남는 돈만 '오늘 써도 되는 돈'
    free: bank == null ? null : (bank - pendingSum - passHeld < 0 ? bank - pendingSum - passHeld : Math.max(0, bank - pendingSum - passHeld - workHold)),
    sd, netToday: netOf(sd.income, feeCount(sdData.events), fee), boss, goal, bossG, goalG, essG, weak, weakUsed, bossEff, goalEff, parts, bind: PE.bind, bossExp: boss, bossRaw, unsettled, PE, EP, gross: netOf(sd.income, feeCount(sdData.events), fee) + mission.net, mission, appGross: sd.income, work, spent,
    G, SP, n: sd.c.DELIVER, countT: G.type === 'count' && work ? G.count.daily : 0, timeT: G.type === 'time' && work ? G.time.daily : 0,
    rank: rankState(M, tk), hours: sd.work / H, sprint: M.sprint && M.sprint.day === tk && Date.now() < M.sprint.end ? M.sprint : null,
    ask: M.txs.filter(t => t.status === 'ask')
  };
}
const TIERS = [[0, '브론즈', '🥉'], [3, '실버', '🥈'], [7, '골드', '🥇'], [15, '다이아', '💎'], [30, '마스터', '👑']];
/** 랭크: 보스를 잡으면 +1점, 놓치면 한 단계만 내려감. 약한 날 필수선은 연속 기록만 유지 */
function rankState(M, tk) {
  const log = M.bossLog || {}, days = Object.keys(log).sort();
  const tierOf = p => { let i = 0; TIERS.forEach((t, j) => { if (p >= t[0]) i = j; }); return i; };
  let pts = 0, streak = 0, best = 0, kills = 0;
  for (const k of days) {
    const e = log[k], g = e.gross || 0;
    if (e.tm > 0) { // 시간 목표인 날: 탄 시간으로 판정. 계약 퇴근(ct)은 연속 기록만 지키고 점수는 그대로
      if (k > tk) continue;
      if ((e.tms || 0) >= e.tm * 60000) { pts++; kills++; streak++; best = Math.max(best, streak); }
      else if (!(k === tk || e.on || e.ct)) { streak = 0; const t = tierOf(pts); pts = t > 0 ? TIERS[t - 1][0] : 0; }
      continue;
    }
    if (!(e.g > 0)) continue;
    if (k === tk && g < e.g) continue; // 오늘은 아직 진행 중
    if (k > tk) continue;
    if (g >= e.g) { if (!e.w) { pts++; kills++; } streak++; best = Math.max(best, streak); }
    else { streak = 0; const t = tierOf(pts); pts = t > 0 ? TIERS[t - 1][0] : 0; }
  }
  const t = tierOf(pts);
  return { pts, streak, best, kills, tier: t, name: TIERS[t][1], icon: TIERS[t][2], toNext: TIERS[t + 1] ? TIERS[t + 1][0] - pts : null, nextName: TIERS[t + 1] ? TIERS[t + 1][1] : null, floor: TIERS[t][0], ceil: TIERS[t + 1] ? TIERS[t + 1][0] : null };
}
function weekRaid(C) {
  const mon = wkStart(C.today);
  let target = 0, earned = 0, leftDays = 0;
  for (let i = 0; i < 7; i++) {
    const d = addDays(mon, i), k = key(d);
    if (k < C.tk) { const e = (C.M.bossLog || {})[k]; if (e && e.g > 0) { target += e.g; earned += e.gross || 0; } }
    else if (!mIsOff(C.M, k)) { target += C.bossEff; leftDays++; if (k === C.tk) earned += C.gross; }
  }
  const left = Math.max(0, target - earned);
  return { target, earned, leftDays, left, perDay: leftDays ? left / leftDays : 0, mon };
}
function paceEta(C, left) {
  const g = C.gross - ((C.mission && C.mission.net) || 0); // 속도는 배달비만 (미션 보상 제외)
  if (left <= 0 || C.hours < 0.25 || g <= 0) return '';
  const m = Math.round(left / (g / C.hours) * 60);
  return m >= 60 ? Math.floor(m / 60) + '시간 ' + (m % 60) + '분' : m + '분';
}
function toggleWeak() {
  const C = st.mc, ks = (C.M.settings.weakDays || []).filter(k => k >= key(addDays(C.today, -14)));
  const i = ks.indexOf(C.tk);
  if (i >= 0) ks.splice(i, 1);
  else {
    if (C.weakUsed >= 2) { alert('약한 날 모드는 한 주에 두 번까지예요. 이번 주는 다 썼어요.'); return false; }
    ks.push(C.tk);
  }
  A.moneySettings(JSON.stringify({ weakDays: ks }));
  return true;
}
function startSprint() {
  const C = st.mc;
  const g = C.gross - ((C.mission && C.mission.net) || 0);
  const pace = C.hours >= 0.25 && g > 0 ? g / C.hours : 16000;
  const target = Math.max(5000, Math.round(pace * 0.5 / 1000) * 1000);
  if (A.moneySprint) A.moneySprint(String(target), '30');
  st.gate = false;
  if (st.gatePaused || (!A.isRunning() && pausedInfo())) { st.gatePaused = false; resumeShift(); }
  alert('30분 스프린트 시작! ' + num(target) + '원 벌면 성공이에요. 상단 알림에서 남은 시간이 보여요.');
  render();
}
function gateSheet() {
  let C; try { C = moneyCtx(); st.mc = C; } catch (e) { st.gate = false; return ''; }
  const hp = C.bossEff - C.gross, eta = paceEta(C, hp);
  const wd7 = Math.max(1, (C.P.wd[8] || 1) - 1);
  const canWeak = !C.weak && C.weakUsed < 2 && C.essG < C.bossG;
  let h = '<div class="msheet" onclick="if(event.target===this){st.gate=false;render()}"><div class="in"><div style="font-size:40px;text-align:center">⚔️</div><b style="font-size:19px;display:block;text-align:center">보스가 아직 살아 있어요</b>' +
    '<div style="text-align:center;margin:10px 0 4px"><span class="muted">남은 체력</span><div style="font-size:30px;font-weight:900;color:var(--bad)">' + num(hp) + '원</div>' + (eta ? '<div class="muted">지금 페이스면 약 <b>' + eta + '</b></div>' : '') + '</div>' +
    '<div class="card" style="background:var(--card2);box-shadow:none;margin:12px 0"><div class="muted" style="font-size:13px">지금 퇴근하면 모자란 돈은 앞으로 근무일 목표에 얹혀요.<br>일주일 동안 하루 약 <b style="color:var(--ink)">+' + num(Math.ceil(hp / wd7 / 1000) * 1000) + '원</b>씩 · 연속 처치 ' + C.rank.streak + '일이 끊기고 랭크가 한 단계 내려가요.</div></div>';
  h += '<button class="big" onclick="startSprint()">⏱ 딱 30분만 더 (스프린트)</button>';
  if (canWeak) {
    if (C.gross >= C.essG) h += '<button class="btn" style="width:100%;margin-top:10px;padding:14px;white-space:normal;line-height:1.4" onclick="if(toggleWeak()){quitNow()}">🛡️ 약한 날 모드로 퇴근 (필수선 ' + num(C.essG) + '원 달성 · 연속 기록 유지)</button>';
    else h += '<button class="btn" style="width:100%;margin-top:10px;padding:14px;white-space:normal;line-height:1.4" onclick="if(toggleWeak()){st.gate=false;render()}">🛡️ 약한 날 모드 켜기 (필수선 ' + num(C.essG) + '원까지 ' + num(C.essG - C.gross) + '원 남음)</button>';
  }
  if (!st.gatePaused) h += '<button class="btn" style="width:100%;margin-top:10px;padding:14px" onclick="pauseShift()">⏸ 일시 정지 (업데이트·밥·휴식)</button>';
  h += '<div class="row" style="margin-top:10px"><button class="btn" style="flex:1" onclick="st.gate=false;st.gatePaused=false;render()">' + (st.gatePaused ? '닫기' : '계속 달리기') + '</button><button class="btn" style="flex:1;color:var(--bad)" onclick="quitNow()">그래도 퇴근</button></div>' +
    '<div class="muted" style="font-size:12px;margin-top:10px;text-align:center">약한 날 모드는 한 주에 두 번까지 · 이번 주 ' + C.weakUsed + '번 사용</div></div></div>';
  return h;
}
function bossCard(C) {
  const B = C.bossEff, G = C.goalEff, g = C.gross;
  const killed = g >= B, all = g >= G;
  const ph = killed ? 4 : Math.min(3, Math.floor(g * 3 / Math.max(1, B)) + 1);
  let h = '<div class="card"><div class="row between"><h2 style="margin:0">⚔️ 오늘의 보스' + (C.weak ? ' <span class="dd soon">약한 날</span>' : '') + '</h2>' +
    (all && G > B ? '<span class="badge b-hi">🔥 버닝 타임</span>' : killed ? '<span class="badge b-hi">처치!</span>' : '<span class="badge b-na">' + ph + '페이즈 · HP ' + num(B - g) + '원</span>') + '</div>' +
    '<div class="muted" style="font-size:12px;margin-top:4px">실수령 기준 (3.3%·고용보험·건당 77원 뺀 돈) · 배민 앱엔 지금 ' + num(C.appGross) + '원</div>';
  // 페이즈 3칸
  h += '<div class="row" style="gap:6px;margin-top:12px">';
  for (let i = 1; i <= 3; i++) {
    const lo = B * (i - 1) / 3, hi = B * i / 3, f = Math.max(0, Math.min(1, (g - lo) / (hi - lo)));
    h += '<div style="flex:1"><div class="mbar" style="margin-top:0;height:14px"><i class="' + (f >= 1 ? 'goal' : '') + '" style="width:' + (f * 100).toFixed(0) + '%"></i></div><div class="muted" style="font-size:11px;margin-top:4px;text-align:center">' + (f >= 1 ? '✅ ' : '') + i + '페이즈 · ' + num(Math.round(hi / 1000) * 1000) + '</div></div>';
  }
  h += '</div>';
  h += '<div class="row" style="margin-top:12px;gap:16px"><div><div class="muted" style="font-size:12px">' + (C.weak ? '필수선' : '본전') + '</div><div style="font-size:19px;font-weight:900;white-space:nowrap">' + num(B) + '원</div></div>' + (G > B ? '<div><div class="muted" style="font-size:12px">+ 저축 퀘스트</div><div style="font-size:19px;font-weight:900;color:var(--ok);white-space:nowrap">' + num(G) + '원</div></div>' : '') + '<div style="margin-left:auto;text-align:right"><div class="muted" style="font-size:12px">지금</div><div style="font-size:19px;font-weight:900;color:var(--acc);white-space:nowrap">' + num(g) + '원</div></div></div>';
  const eta = paceEta(C, (killed ? G : B) - g);
  h += '<div class="muted" style="font-size:12px;margin-top:6px">' + C.sd.c.DELIVER + '건' + (C.hours >= 0.25 && g > 0 ? ' · 시간당 ' + num(Math.round(g / C.hours / 100) * 100) + '원' : '') + (eta ? ' · ' + (killed ? '저축까지' : '처치까지') + ' 약 ' + eta : '') + '</div>';
  if (all && G > B) h += '<div class="card" style="background:color-mix(in srgb, var(--acc) 12%, transparent);box-shadow:none;margin:10px 0 0;padding:12px"><b>🔥 추가 수익 +' + num(g - G) + '원</b><div class="muted" style="font-size:12px">보상 금고에 30% +' + num(Math.floor((g - G) * 3 / 10 / 100) * 100) + '원 적립 중. 지금부터는 전부 보너스예요!</div></div>';
  else if (killed) h += '<div class="muted" style="font-size:12px;margin-top:6px;color:var(--ok);font-weight:700">보스를 넘겨 번 ' + num(g - B) + '원은 전부 저축 몫이에요. 지금 버는 돈은 다 마스터 돈이에요!</div>';
  if (C.sprint) h += (g - C.sprint.base >= C.sprint.target ? '<div style="margin-top:8px;font-weight:800;color:var(--ok)">✅ 스프린트 성공! +2,000 XP (' + num(g - C.sprint.base) + '원)</div>' : '<div class="warn" style="margin-top:8px;font-weight:800">⏱ 스프린트 ' + Math.max(1, Math.ceil((C.sprint.end - Date.now()) / 60000)) + '분 남음 · ' + num(Math.max(0, g - C.sprint.base)) + ' / ' + num(C.sprint.target) + '원</div>');
  h += '<div style="margin-top:10px">' + C.parts.map(x => '<div class="row between" style="padding:3px 0"><span class="muted" style="font-size:13px">' + x[0] + '</span><b style="font-size:13px">' + num(x[1]) + '원</b></div>').join('') + (C.weak ? '<div class="muted" style="font-size:12px">약한 날이라 필수선 ' + num(C.essG) + '원(고정비+생활비)만 깨면 연속 기록이 유지돼요</div>' : '') + '</div>';
  h += '<div class="row" style="margin-top:12px">' + (!killed ? '<button class="btn" style="flex:1" onclick="startSprint()">⏱ 30분 스프린트</button>' : '') +
    (C.weak ? '<button class="btn" style="flex:1" onclick="toggleWeak();render()">약한 날 모드 끄기</button>' : (!killed && C.essG < C.bossG ? '<button class="btn" style="flex:1" onclick="if(confirm(\'오늘은 필수선 ' + num(C.essG) + '원만 목표로 할까요? (한 주 2번까지, 이번 주 ' + C.weakUsed + '번 사용)\')){toggleWeak();render()}">🛡️ 약한 날 모드</button>' : '')) + '</div>';
  h += '<div class="muted" style="font-size:11px;margin-top:8px">실수령 기준 본전 ' + num(C.boss) + '원 · 차감률 ' + (C.fee.rate * 100).toFixed(1) + '%' + (C.fee.learned ? ' (실제 입금 ' + C.fee.learned + '번으로 계산)' : ' (기본값)') + ' + 건당 77원</div></div>';
  return h;
}
function rankCard(C) {
  const r = C.rank;
  const p = r.ceil ? (r.pts - r.floor) / (r.ceil - r.floor) * 100 : 100;
  return '<div class="card"><div class="row between"><h2 style="margin:0">' + r.icon + ' ' + r.name + ' 랭크</h2><span class="reward">🔥 연속 ' + r.streak + '일</span></div>' +
    '<div class="mbar"><i class="goal" style="width:' + p.toFixed(0) + '%"></i></div>' +
    '<div class="muted" style="font-size:12px;margin-top:6px">' + (r.nextName ? '보스 ' + r.toNext + '번 더 잡으면 ' + r.nextName + ' 승급' : '최고 랭크예요!') + ' · 지금까지 처치 ' + r.kills + '번 · 최장 연속 ' + r.best + '일<br>놓친 날엔 한 단계만 내려가요. 처치 +5,000 XP · 스프린트 성공 +2,000 XP</div></div>';
}
function weekCard(C) {
  const w = weekRaid(C);
  const p = Math.min(100, w.earned / Math.max(1, w.target) * 100);
  const ahead = w.leftDays && w.perDay < C.bossEff;
  // 보너스 휴무권: 이번 주(수~화) 목표를 미리 다 채웠으면 남은 근무일 하루를 쉬어도 계산상 괜찮음
  let bonusOff = '';
  if (w.left <= 0) {
    try { if (A.gameGrant) A.gameGrant('raid', key(w.mon)); } catch (e) {}
    for (let i = 1; i < 7; i++) {
      const d = addDays(C.today, i), k = key(d);
      if (d > addDays(w.mon, 6)) break;
      if (!mIsOff(C.M, k)) { bonusOff = '<button class="btn pri" style="width:100%;margin-top:10px" onclick="if(confirm(\'' + (d.getMonth() + 1) + '/' + d.getDate() + '(' + WD[d.getDay()] + ')을 휴무로 바꿀까요? 이번 주 목표를 이미 채워서 쉬어도 괜찮아요.\')){A.moneyOff(\'' + k + '\',\'off\');render()}">🎟️ 보너스 휴무권 · ' + (d.getMonth() + 1) + '/' + d.getDate() + '(' + WD[d.getDay()] + ') 쉬기</button>'; break; }
    }
  }
  return '<div class="card"><div class="row between"><h2 style="margin:0">🗓️ 주간 레이드</h2><b>' + num(w.earned) + ' / ' + num(w.target) + '원</b></div><div class="mbar"><i class="' + (p >= 100 ? 'goal' : '') + '" style="width:' + p.toFixed(0) + '%"></i></div>' +
    '<div class="muted" style="font-size:12px;margin-top:6px">' + (w.left <= 0 ? '이번 주 목표 달성! 🎉' : '남은 근무 ' + w.leftDays + '일 · 하루 평균 <b style="color:' + (ahead ? 'var(--ok)' : 'var(--warn)') + '">' + num(Math.ceil(w.perDay / 1000) * 1000) + '원</b>이면 주간 클리어' + (ahead ? ' (앞서는 중)' : ' (밀리는 중)')) + '</div>' + bonusOff + '</div>';
}
function ddText(o) { return o.i < 0 ? (-o.i) + '일 지남' : o.i === 0 ? '오늘' : 'D-' + o.i; }
function ddCls(o) { return o.paid ? 'ok' : o.i < 0 ? 'late' : o.i <= 3 ? 'soon' : ''; }
function tgtText(t, M) {
  if (!t) return '-';
  if (t === 'income') return '배달 정산';
  if (t === 'etcin' || t === 'in:free') return '내 돈 (자유롭게)';
  if (t === 'in:split') return '정산처럼 나눠 담기';
  if (t === 'in:pass' || t === 'out:pass') return '바로 나갈 돈 (논외)';
  if (t === 'in:mix') return '나눠서 처리';
  if (/^in:(fixed|living|off|cash)$/.test(t)) return POTS[t.slice(3)].app + '에 통째로';
  if (t.indexOf('in:repay:') === 0) return '빚 갚기';
  const p = t.split(':');
  if (p[0] === 'pot') return POTS[p[1]] ? POTS[p[1]].app + '로 옮김' : t;
  if (p[0] === 'potback') return POTS[p[1]] ? POTS[p[1]].app + '에서 되돌림' : t;
  if (t === 'void') return '취소된 결제 (논외)';
  if (t === 'pot:park') return '🅿️ 파킹통장으로 옮김';
  if (t === 'parkout') return '🅿️ 파킹통장에서 꺼냄 (현금 인출 대기)';
  if (t === 'atmout') return '🏧 현금으로 뽑아 봉투에';
  if (t === 'env:gear') return '🧰 장비 봉투에서 꺼냄';
  if (t === 'env:emg') return '🛡️ 비상금에서 꺼냄';
  if (t === 'env:wish') return '🎁 위시 몫에서 꺼냄';
  if (p[0] === 'potloan') return POTS[p[1]] ? POTS[p[1]].app + '에서 빌려 옴' : t;
  if (p[0] === 'cat') return p[1];
  if (p[0] === 'bill') { const b = M.bills.find(x => x.id === +p[1]); return (b ? b.name : '고정비') + ' 납부'; }
  return t;
}
function mWhen(ts) { const d = new Date(ts); return (d.getMonth() + 1) + '/' + d.getDate() + ' ' + clock(ts); }

function renderMoney() {
  if (!A.moneyState) return '<div class="card empty">앱을 업데이트하면 가계부를 쓸 수 있어요</div>';
  const SH = appInfo().share;
  const tabs = SH ? [['goal', '목표'], ['cal', '달력'], ['bills', '고정비']] : [['today', '오늘'], ['cal', '달력'], ['bills', '고정비'], ['hist', '내역'], ['goal', '목표']];
  const v = tabs.some(t => t[0] === st.moneyView) ? st.moneyView : tabs[0][0];
  let h = '<div class="seg">' + tabs.map(m => '<button class="' + (v === m[0] ? 'on' : '') + '" onclick="st.moneyView=\'' + m[0] + '\';render()">' + m[1] + '</button>').join('') + '</div>';
  const C = moneyCtx();
  st.mc = C;
  if (!SH && A.moneyListener && !A.moneyListener()) {
    h += '<div class="card update"><b>은행 알림 읽기를 켜 주세요</b><div class="muted" style="margin:4px 0 10px">' + mgName() + ' 입출금 알림만 읽어서 자동으로 기록해요. 목록에서 <b>Rider Log · 은행 알림</b>을 켜면 돼요. 회색으로 막혀 있으면 앱 정보 → 오른쪽 위 ⋮ → <b>제한된 설정 허용</b> 후 다시 켜 주세요.</div>' +
      '<div class="row"><button class="btn pri" onclick="A.moneyOpenListener()">켜러 가기</button><button class="btn" onclick="A.openAppInfo()">앱 정보</button></div></div>';
  }
  h += v === 'cal' ? moneyCal(C) : v === 'bills' ? moneyBills(C) : v === 'hist' ? moneyHist(C) : v === 'goal' ? moneyGoal(C) : moneyToday(C);
  if (st.assign != null) h += assignSheet(C);
  if (st.bill) h += billSheet(C);
  if (st.xfer) h += xferSheet(C);
  if (st.mix) h += mixSheet(C);
  return h;
}

/* ===== 지인용 보스 (A 방식): 고정비 회차를 창 안의 근무일 수로 똑같이 나눔 ===== */
function shareDays(M, a, b) { let n = 0; for (let d = parseKey(a); key(d) <= b; d = addDays(d, 1)) if (!mIsOff(M, key(d))) n++; return n; }
function sharePlan(M, today) {
  const tk = key(today), meta = (M.settings && M.settings.billMeta) || {};
  const occ = billOcc(M, addDays(today, -120), addDays(today, 120));
  const paid = new Set((M.paid || []).map(p => p.bill + '|' + p.due));
  const byBill = {};
  for (const o of occ) (byBill[o.b.id] = byBill[o.b.id] || []).push(o);
  const parts = [], zero = [], overdue = [], unknown = [];
  let sum = 0, calcSave = null;
  for (const id in byBill) {
    const list = byBill[id].sort((a, b) => a.date < b.date ? -1 : 1), b = list[0].b, m = meta[id] || {};
    for (let i = 0; i < list.length; i++) {
      const o = list[i], isPaid = paid.has(b.id + '|' + o.due);
      let start;
      if (b.cycle === 'once') {
        if (m.created) start = m.created;
        else {
          // 등록일 미확인: 계산 시작일(이 버전 첫 실행 근무일)부터. 등록일과는 따로 기록
          if (o.date < tk) { if (!isPaid) overdue.push(o); continue; }
          const cf = m.calcFrom || (calcSave = calcSave || {}, calcSave[id] = { calcFrom: tk, createdUnknown: true }, tk);
          start = cf; unknown.push({ b, calcFrom: cf });
        }
      } else {
        const prev = list[i - 1];
        if (!prev) continue; // 직전 회차가 범위 밖 (120일 전) → 오늘과 무관
        start = key(addDays(parseKey(prev.date), 1));
        if (m.created && m.created > prev.date) start = m.created; // 새로 만든 고정비의 첫 회차
      }
      if (o.date < tk) { if (!isPaid && o.date >= key(addDays(today, -40)) && !(list[i + 1] && list[i + 1].date < tk)) overdue.push(o); continue; } // 가장 최근 지난 회차만
      if (tk < start || tk > o.date || isPaid) continue;
      const n = shareDays(M, start, o.date);
      if (!n) { zero.push(o); continue; }
      sum += o.amount / n;
      parts.push([o.b.name, Math.round(o.amount / n)]);
    }
  }
  if (calcSave && A.moneySettings) A.moneySettings(JSON.stringify({ billMeta: Object.assign({}, meta, calcSave) }));
  const off = mIsOff(M, tk);
  return { boss: off ? 0 : Math.ceil(sum / 1000) * 1000, parts: off ? [] : parts, zero, overdue, unknown };
}
