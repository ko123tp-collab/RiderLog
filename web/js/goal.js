/* ===== 목표 (금액 자동 / 금액 직접 / 건수 / 시간) + 주간 프로모션 ===== */
const TIME_DEF = 480, TIME_MIN = 60, TIME_MAX = 960; // 하루 목표 시간(분): 기본 8시간, 30분 단위
function goalCfg(M) {
  const g = (M.settings && M.settings.goal) || {};
  return { type: g.type === 'count' || g.type === 'time' ? g.type : 'money', money: Object.assign({ mode: 'auto', amount: 0 }, g.money || {}), count: Object.assign({ daily: 0 }, g.count || {}), time: Object.assign({ daily: TIME_DEF }, g.time || {}), promo: g.promo || null };
}
function setGoal(patch) {
  const G = goalCfg({ settings: mSettings() });
  const n = Object.assign({}, G, patch);
  for (const k of ['money', 'count', 'time']) if (patch[k]) n[k] = Object.assign({}, G[k], patch[k]);
  setMoney({ goal: n });
}
function askNum(msg, cur, min, max) {
  const v = prompt(msg, cur == null ? '' : String(cur));
  if (v == null) return null;
  const n = Math.round(Number(String(v).replace(/[^0-9]/g, '')));
  return isFinite(n) && n >= min && n <= max ? n : (alert(min + ' ~ ' + num(max) + ' 사이로 넣어 주세요'), null);
}
/* ===== 시간 목표 · 금액 가리기 (2026-12-26). 탄 시간·판정은 앱(TimeGoal.kt)이 세고 화면은 보여 주기만 함 ===== */
function tmState() { try { return A.timeState ? JSON.parse(A.timeState()) : {}; } catch (e) { return {}; } }
function moneyHidden() { return !!tmState().hidden; }
function tmDur(min) { const h = Math.floor(min / 60), m = min % 60; return h ? h + '시간' + (m ? ' ' + m + '분' : '') : m + '분'; }
function setHideMoney(on) { if (A.timeHide) A.timeHide(!!on); render(); }
function timeStep(d) { const c = goalCfg({ settings: mSettings() }).time.daily; setGoal({ time: { daily: Math.max(TIME_MIN, Math.min(TIME_MAX, c + d)) } }); }
/* 운행 시작을 누르면 고르는 창 (시간 목표만, 일시 정지 뒤 다시 시작할 땐 안 뜸) */
function startSheet() {
  const last = !!tmState().hide;
  const b = (on, t, s) => '<button class="btn' + (last === on ? ' pri' : '') + '" style="width:100%;margin-top:10px;padding:16px;text-align:left;white-space:normal;line-height:1.5" onclick="startWith(' + on + ')"><b style="font-size:16px">' + t + '</b><br><span style="font-size:12px;opacity:.8">' + s + '</span></button>';
  return '<div class="msheet" onclick="if(event.target===this){st.startAsk=false;render()}"><div class="in"><b style="font-size:19px">오늘은 어떻게 달릴까요?</b>' +
    b(false, '👀 금액 보고 시작', '번 돈·건수·시급이 상단바와 홈에 보여요') + b(true, '🙈 금액 가리고 시작', '남은 시간만 보여요. 퇴근하면 다시 다 보여요') +
    '<div class="muted" style="font-size:12px;margin-top:10px;text-align:center">운행 중에도 홈 화면에서 언제든 바꿀 수 있어요</div></div></div>';
}
function startWith(hide) { st.startAsk = false; if (A.timeHide) A.timeHide(!!hide); startShift(true); render(); }
function hideBtn(T) {
  if (!T.active) return '';
  return '<button class="btn" style="width:100%;margin-top:8px" onclick="setHideMoney(' + !T.hide + ')">' + (T.hide ? '👀 금액 보기' : '🙈 금액 가리기') + '</button>';
}
function timeBar(T) {
  const p = Math.min(100, T.done / Math.max(1, T.target * 60000) * 100), left = Math.ceil(T.left / 60000);
  return '<div class="mbar"><i class="' + (T.win ? 'goal' : '') + '" style="width:' + p.toFixed(1) + '%"></i></div><div class="muted" style="font-size:12px;margin-top:6px">' +
    (T.win ? '오늘 할 일 끝! · ' + tmDur(Math.floor(T.done / 60000)) + ' 탔어요' : tmDur(Math.floor(T.done / 60000)) + ' 탐 · <b>' + tmDur(left) + ' 남음</b>' + (T.active && !T.paused ? ' · ' + clock(Date.now() + T.left) + ' 퇴근 예상' : '')) + '</div>' +
    (!T.win && T.phrase && T.active ? '<div style="font-size:13px;font-weight:700;margin-top:6px">' + esc(T.phrase) + '</div>' : '');
}
/* 최근 2주 시급(실수령)으로 본 목표 시간의 예상 수입: 정하는 화면에만 보여 줌 */
function timeIncome(C, min) {
  const f = dayFrom(addDays(C.today, -14)), t = dayFrom(C.today), d = load(f, t), s = stats(d, f, t), h = s.work / H;
  if (h < 5) return null;
  return Math.round(netOf(s.income, feeCount(d.events), C.fee) / h * (min / 60) / 1000) * 1000;
}
/* 건수 보스 예상 처치 시각: 최근 90분 운행 속도, 30분 미만이면 오늘 전체 속도 */
function countEta(C) {
  const left = C.countT - C.n;
  if (left <= 0) return '';
  const now = Date.now(), f = dayFrom(workDate(now)), data = load(f, now + 1);
  const run = (a, b) => data.shifts.reduce((s, x) => s + Math.max(0, Math.min(b, x.end || now) - Math.max(a, x.start)), 0);
  const r90 = run(now - 90 * 60000, now), n90 = data.events.filter(e => e.type === 'DELIVER' && e.ts >= now - 90 * 60000).length;
  const rate = r90 >= 30 * 60000 ? n90 / (r90 / H) : (run(f, now) > 0 ? C.n / (run(f, now) / H) : 0);
  if (!(rate > 0)) return '';
  const d = new Date(now + left / rate * H);
  return ' · 약 ' + pad(d.getHours()) + ':' + pad(d.getMinutes()) + ' 예상';
}
/** 예상 보스(12/11): 입금 안 된 근무일이 있으면 '정산이 안 들어오면 ○○원' 보조 줄 */
function unsettledText(C) {
  if (!C || C.bossRaw == null || !C.unsettled || C.countT || C.timeT) return '';
  const ds = C.unsettled.days.map(k => { const d = parseKey(k); return (d.getMonth() + 1) + '월 ' + d.getDate() + '일'; });
  return '정산(' + ds.join('·') + '분 ' + num(C.unsettled.net) + '원)이 안 들어오면 ' + num(C.bossRaw) + '원';
}
function unsettledLine(C, mt) { const t = unsettledText(C); return t ? '<div class="muted" style="font-size:11px;margin-top:' + (mt == null ? 4 : mt) + 'px">' + t + '</div>' : ''; }
function moneyGoal(C) {
  const G = C.G, cur = G.type === 'count' || G.type === 'time' ? G.type : G.money.mode === 'manual' ? 'manual' : 'auto';
  let h = '<div class="card"><h2>목표 방식</h2><div class="seg" style="margin:0">' +
    [['auto', '금액 자동'], ['manual', '금액 직접'], ['count', '건수'], ['time', '시간']].map(m => '<button class="' + (cur === m[0] ? 'on' : '') + '" onclick="setGoal(' +
      (m[0] === 'count' || m[0] === 'time' ? '{type:\'' + m[0] + '\'}' : '{type:\'money\',money:{mode:\'' + m[0] + '\'}}') + ')">' + m[1] + '</button>').join('') + '</div>';
  if (cur === 'auto') h += '<div class="muted" style="font-size:12px;margin-top:8px">고정비·생활비로 하루 보스를 자동으로 정해요 (지금까지 방식).</div>';
  if (cur === 'manual') h += item('하루 목표 (실수령 기준)', G.money.amount ? num(G.money.amount) + '원' : '아직 안 정했어요', '<button class="btn" onclick="const n=askNum(\'하루 목표 금액 (실수령 기준, 원)\',' + (+G.money.amount || 0) + ',1000,2000000);if(n!=null)setGoal({money:{amount:n}})">바꾸기</button>') +
    '<div class="muted" style="font-size:12px">정산 나눠 담기·저축 계획은 지금처럼 고정비 기준으로 계산해요.</div>';
  if (cur === 'count') h += item('하루 목표 건수', G.count.daily ? G.count.daily + '건' : '아직 안 정했어요', '<button class="btn" onclick="const n=askNum(\'하루 목표 건수 (1~200)\',' + (G.count.daily || 'null') + ',1,200);if(n!=null)setGoal({count:{daily:n}})">바꾸기</button>');
  if (cur === 'time') {
    const m = G.time.daily; let inc = null; try { inc = timeIncome(C, m); } catch (e) {}
    h += item('하루 목표 시간', tmDur(m), '<div class="row" style="gap:6px"><button class="btn" onclick="timeStep(-30)">−30분</button><button class="btn" onclick="timeStep(30)">+30분</button></div>') +
      (inc != null ? '<div class="muted" style="font-size:12px;margin-top:6px">최근 2주 시급이면 ' + tmDur(m) + '에 약 <b>' + num(inc) + '원</b>' + (C.work && C.bossG > 0 ? ' · 오늘 필요한 돈 ' + num(C.bossG) + '원' : '') + '</div>' : '') +
      '<div class="muted" style="font-size:12px;margin-top:6px;line-height:1.6">실제로 운행한 시간만 세요(일시 정지 제외). 밤을 넘겨 오전 6시가 지나도 퇴근할 때까지 이어지고, 못 채운 시간은 다음 날로 넘어가지 않아요.' + (appInfo().share ? '' : ' 고정비·정산 나눠 담기는 지금처럼 계산해요.') + '</div>';
  }
  h += '</div>';
  // 오늘 진행
  h += '<div class="card"><h2>오늘 진행</h2>';
  if (!C.work) h += '<div class="muted">오늘은 휴무일이에요.</div>';
  else if (cur === 'count') h += C.countT ? '<div class="mbar"><i class="' + (C.n >= C.countT ? 'goal' : '') + '" style="width:' + Math.min(100, C.n / C.countT * 100).toFixed(1) + '%"></i></div><div class="muted" style="font-size:12px;margin-top:6px">' + C.n + '건 / ' + C.countT + '건' + (C.n >= C.countT ? ' · 처치!' : ' · 보스까지 ' + (C.countT - C.n) + '건' + countEta(C)) + '</div>' : '<div class="muted">목표 건수를 정해 주세요.</div>';
  else if (cur === 'time') { const T = tmState(); h += T.target ? timeBar(T) : '<div class="muted">목표 시간을 정하면 여기 보여요.</div>'; }
  else h += '<div class="mbar"><i class="' + (C.gross >= C.bossG ? 'goal' : '') + '" style="width:' + Math.min(100, C.gross / Math.max(1, C.bossG) * 100).toFixed(1) + '%"></i></div><div class="muted" style="font-size:12px;margin-top:6px">' + num(Math.round(C.gross)) + '원 / ' + num(C.bossG) + '원 (실수령)</div>' + unsettledLine(C);
  h += '</div>';
  if (C.SP) {
    for (const o of C.SP.overdue) h += '<div class="card update"><b>' + esc(o.b.name) + ' 마감이 지났어요. 냈나요?</b><div class="row" style="margin-top:8px"><button class="btn pri" onclick="A.moneyBillPaid(\'' + o.b.id + '\',\'' + o.due + '\',false);render()">냈어요</button></div></div>';
    for (const o of C.SP.zero) h += '<div class="card"><span class="warn">근무일이 없어 목표에 넣지 못했어요: ' + esc(o.b.name) + '</span></div>';
    const nx = billOcc(C.M, C.today, addDays(C.today, 60)).filter(o => !(C.M.paid || []).some(p => p.bill === o.b.id && p.due === o.due)).sort((a, b) => a.date < b.date ? -1 : 1)[0];
    h += '<div class="card"><h2>다음 고정비</h2>' + (nx ? '<b>' + esc(nx.b.name) + '</b> · ' + dShort(parseKey(nx.date)) + ' · ' + won(nx.amount) : '<div class="muted">등록된 고정비가 없어요</div>') + '</div>';
  }
  return h + missionCard(C) + promoCard(C);
}
/* 주간 프로모션: 주 = 수요일 06:00 ~ 다음 수요일 06:00 직전 */
/* 플랫폼별 값(by[플랫폼])과 공통 값(platform, workDays). 예전(한 벌) 설정은 선택돼 있던 플랫폼 몫으로 옮김 */
const PROMO_OWN = ['weekTarget', 'payFrom', 'perCall', 'adjust', 'paid'];
function promoNorm(raw) {
  if (!raw) return null;
  const pl = raw.platform || 'baemin', by = Object.assign({}, raw.by);
  if (!raw.by) { const o = {}; for (const k of PROMO_OWN) if (raw[k] !== undefined) o[k] = raw[k]; by[pl] = o; }
  return { platform: pl, workDays: raw.workDays || {}, by };
}
function promoView(raw) {
  const n = promoNorm(raw);
  return n && Object.assign({ weekTarget: null, payFrom: 1, perCall: 0 }, n.by[n.platform] || {}, { platform: n.platform, workDays: n.workDays });
}
function promoState(M, now) {
  const p = promoView(goalCfg(M).promo);
  if (!p) return null;
  const wf = dayFrom(wkStart(workDate(now))), wk = key(wkStart(workDate(now)));
  const evs = load(wf, wf + 7 * DAY).events.filter(e => e.type === 'DELIVER');
  const mine = e => e.app && (p.platform === 'all' || e.app === p.platform);
  let count = evs.filter(mine).length, adjusted = null;
  if (p.adjust && p.adjust.week === wk) { count = p.adjust.count + evs.filter(e => mine(e) && e.ts > p.adjust.ts).length; adjusted = p.adjust; }
  const unknown = evs.filter(e => !e.app).length;
  const target = p.weekTarget || null, R = target ? Math.max(0, target - count) : null;
  // 남은 근무일: 오늘(운행 중이거나 아직 시작 전이면)부터 화요일까지 휴무 아닌 날
  let D = 0;
  const today = workDate(now), tf = dayFrom(today);
  const todayData = load(tf, tf + DAY);
  const endedToday = todayData.shifts.length > 0 && !A.isRunning();
  for (let i = 0; i < 7; i++) {
    const d = addDays(wkStart(today), i);
    if (d < today || (key(d) === key(today) && endedToday)) continue;
    if (!mIsOff(M, key(d))) D++;
  }
  const manualD = p.workDays && p.workDays[wk] != null ? p.workDays[wk] : null;
  if (manualD != null) D = manualD;
  const E = Math.max(0, count - ((p.payFrom || 1) - 1)), est = E * (p.perCall || 0);
  const paid = p.paid && p.paid[wk] != null ? p.paid[wk] : null;
  return { p, wk, count, unknown, adjusted, target, R, D, manualD: manualD != null, daily: R != null && D > 0 ? Math.ceil(R / D) : null, est,
    status: paid != null ? 'paid' : target && count < target ? 'pending' : 'est', paid };
}
function setPromo(patch) {
  const n = promoNorm(goalCfg({ settings: mSettings() }).promo) || { platform: 'baemin', workDays: {}, by: {} };
  if (patch.platform) n.platform = patch.platform;
  if (patch.workDays) n.workDays = patch.workDays;
  const own = {}; for (const k of PROMO_OWN) if (k in patch) own[k] = patch[k];
  n.by = Object.assign({}, n.by, { [n.platform]: Object.assign({}, n.by[n.platform], own) });
  setGoal({ promo: n });
}
function promoCard(C) {
  const s = promoState(C.M, Date.now());
  let h = '<div class="card"><div class="row between"><h2 style="margin:0">주간 프로모션</h2>' + (s ? '<button class="btn" onclick="if(confirm(\'프로모션 설정을 지울까요?\'))setGoal({promo:null})">끄기</button>' : '') + '</div>';
  if (!s) return h + '<div class="muted" style="margin:6px 0 10px">주 단위(수요일 06시 기준) 건수 프로모션을 따로 추적해요. 예상 금액은 수입·보스에 더하지 않아요.</div><button class="btn pri" onclick="setPromo({})">설정하기</button></div>';
  const p = s.p, pl = { baemin: '배민', coupang: '쿠팡이츠', all: '전체' };
  h += '<div class="seg" style="margin:8px 0">' + Object.keys(pl).map(k => '<button class="' + (p.platform === k ? 'on' : '') + '" onclick="setPromo({platform:\'' + k + '\'})">' + pl[k] + '</button>').join('') + '</div>';
  h += item('주간 달성 기준', s.target ? s.target + '건' : '기준 없음', '<button class="btn" onclick="const v=prompt(\'주간 달성 기준 건수 (없으면 비워 두기)\',\'' + (s.target || '') + '\');if(v!=null){const n=Math.round(+v.replace(/[^0-9]/g,\'\'));setPromo({weekTarget:n>=1?n:null})}">바꾸기</button>');
  h += item('지급 시작', p.payFrom + '번째부터 · 건당 ' + num(p.perCall || 0) + '원', '<button class="btn" onclick="const a=askNum(\'몇 번째 건부터 지급되나요?\',' + p.payFrom + ',1,10000);if(a==null)return;const b=askNum(\'건당 추가 금액(원)\',' + (p.perCall || 0) + ',0,100000);if(b!=null)setPromo({payFrom:a,perCall:b})">바꾸기</button>');
  h += '<div class="grid" style="margin-top:8px">' + stat('이번 주', s.count + '건', s.unknown ? '미확인 ' + s.unknown + '건 별도' : '') +
    stat('남은 건수', s.R == null ? '-' : s.R ? s.R + '건' : '목표 달성') + stat('하루 평균', s.daily != null ? s.daily + '건' : s.R ? '남은 근무일 없음' : '-', '남은 근무일 ' + s.D + '일' + (s.manualD ? ' (직접 지정)' : '')) + '</div>';
  if (s.adjusted) h += '<div class="muted" style="font-size:12px;margin-top:6px">배달 앱 기준 ' + s.adjusted.count + '건으로 맞춤(' + clock(s.adjusted.ts) + ')</div>';
  h += '<div class="muted" style="margin-top:8px">' + (s.status === 'paid' ? '지급됨 <b>' + num(s.paid) + '원</b> · ' : '') +
    (s.status === 'pending' ? '<span style="color:var(--mute)">미확정 · 목표 달성 시 예상 ' + num(s.est) + '원</span>' : '예상 ' + num(s.est) + '원') + '</div>';
  h += '<div class="row" style="gap:6px;margin-top:10px;flex-wrap:wrap">' +
    '<button class="btn" onclick="const n=askNum(\'배달 앱에 보이는 이번 주 건수\',' + s.count + ',0,10000);if(n!=null)setPromo({adjust:{week:\'' + s.wk + '\',count:n,ts:Date.now()}})">건수 맞추기</button>' +
    '<button class="btn" onclick="const n=askNum(\'이번 주 남은 근무일 (직접 지정)\',' + s.D + ',0,7);if(n!=null){const w=Object.assign({},(goalCfg({settings:mSettings()}).promo||{}).workDays);w[\'' + s.wk + '\']=n;setPromo({workDays:w})}">근무일 지정</button>' +
    '<button class="btn" onclick="const n=askNum(\'실제 지급액(원)\',' + (s.paid || 'null') + ',0,10000000);if(n!=null){const w=Object.assign({},(promoView(goalCfg({settings:mSettings()}).promo)||{}).paid);w[\'' + s.wk + '\']=n;setPromo({paid:w})}">지급액 입력</button></div>';
  return h + '</div>';
}
/* ===== 배달 미션 (2026-12-06): 시간대 안에 '수락'한 건이 완료되면 1건 (완료 시각은 상관없음).
   보상은 보스·모험의 탑에만 더한다. 수입 합계·시급·정산표엔 넣지 않음. 실수령으로 볼 때는 3.3%만 뗌 ===== */
const MISSION_TAX = 0.033;
function missionList() { try { return A.missions ? JSON.parse(A.missions()) || [] : []; } catch (e) { return []; } }
function missionShow(g) { return dispMode() === 'gross' ? g : Math.round(g * (1 - MISSION_TAX)); }
/** 그 건의 수락 시각. 수락 기록이 없으면 60분 안의 같은 금액 콜, 그것도 없으면 첫 기록 시각 */
function missionAcceptTs(t, evs) {
  if (t.accept) return t.accept.ts;
  const s0 = t.start, fare = t.deliver ? t.deliver.amount : null;
  let at = null;
  if (fare != null) for (const e of evs) { if (e.ts > s0) break; if (e.type === 'OFFER' && e.amount === fare && s0 - e.ts < 3600000) at = e.ts; }
  return at != null ? at : s0;
}
function missionCount(m, data, trips) {
  let n = 0;
  for (const t of trips || buildTrips(data)) {
    if (!t.deliver) continue;
    if (m.app && t.deliver.app && t.deliver.app !== m.app) continue;
    const at = missionAcceptTs(t, data.events);
    if (at >= m.from && at < m.to) n++;
  }
  return n;
}
/** 배민 화면 숫자가 있으면 우선 (미션이 끝난 뒤 본 숫자면 그대로, 진행 중이면 기록으로 센 것과 큰 쪽) */
function missionState(m, data, now, trips) {
  const own = missionCount(m, data, trips), off = m.prog != null ? +m.prog : null;
  const n = off == null ? own : (m.progTs >= m.to ? off : Math.max(off, own));
  const tiers = (m.tiers || []).slice().sort((a, b) => a[0] - b[0]);
  let got = 0;
  for (const t of tiers) if (n >= t[0]) got = Math.max(got, t[1]);
  return { m, n, own, off, got, tiers, next: tiers.find(t => n < t[0]) || null, phase: now < m.from ? 'wait' : now < m.to ? 'run' : 'end' };
}
function missionsOfDay(data, f, now) {
  const ms = missionList().filter(m => m.from >= f && m.from < f + DAY).sort((a, b) => a.from - b.from);
  if (!ms.length) return [];
  const trips = buildTrips(data);
  return ms.map(m => missionState(m, data, now, trips));
}
/** 오늘 미션 합계 (moneyCtx에서 부름). 앱(Kotlin) 탑·알림바도 같은 값을 쓰도록 넘김 */
function missionToday(data, f, tk) {
  const list = missionsOfDay(data, f, Date.now());
  const gross = list.reduce((a, x) => a + x.got, 0);
  try { if (A.missionBonus) A.missionBonus(tk, String(gross)); } catch (e) {}
  return { list, gross, net: Math.round(gross * (1 - MISSION_TAX)) };
}
function missionRow(x, edit) {
  const m = x.m, top = x.tiers.length ? x.tiers[x.tiers.length - 1][0] : 0;
  const lab = (m.app === 'coupang' ? '쿠팡이츠' : '배민') + ' · ' + clock(m.from) + '~' + clock(m.to);
  const state = x.got && !x.next ? '달성 +' + num(missionShow(x.got)) + '원' : x.phase === 'wait' ? '시작 전' : x.phase === 'end' ? (x.got ? '+' + num(missionShow(x.got)) + '원' : '미달성') : x.next ? (x.next[0] - x.n) + '건 남음' + (x.got ? ' · 지금 +' + num(missionShow(x.got)) + '원' : '') : '';
  return '<div style="margin-top:10px"><div class="row between"><b>' + lab + '</b><span>' + state + '</span></div>' +
    '<div class="mbar" style="margin-top:6px"><i class="' + (x.got && !x.next ? 'goal' : '') + '" style="width:' + Math.min(100, top ? x.n / top * 100 : 0).toFixed(1) + '%"></i></div>' +
    '<div class="muted" style="font-size:12px;margin-top:4px">' + x.n + ' / ' + top + '건 · ' + x.tiers.map(t => t[0] + '건 ' + num(missionShow(t[1])) + '원').join(' · ') +
    (x.off != null ? ' · 배민 화면 ' + x.off + '건' : '') + (m.src === 'manual' ? ' · 직접 입력' : '') +
    (edit ? ' · <a onclick="missionDel(\'' + esc(m.id) + '\')">지우기</a>' : '') + '</div></div>';
}
function missionCard(C) {
  const ms = (C.mission && C.mission.list) || [];
  let h = '<div class="card"><div class="row between"><h2 style="margin:0">🎯 배달 미션</h2><button class="btn" onclick="missionAdd()">직접 추가</button></div>' +
    '<div class="muted" style="font-size:12px;margin:6px 0 4px;line-height:1.6">배민 화면의 \'진행 배달미션\'이 한 번 보이면 자동으로 들어와요. 시간대 안에 수락한 건이 완료되면 1건이에요(완료는 시간대가 끝난 뒤여도 돼요). 보상은 보스·모험의 탑에만 더하고 수입·시급엔 넣지 않아요.</div>';
  if (!ms.length) h += '<div class="muted" style="margin-top:6px">오늘은 미션이 없어요.</div>';
  for (const x of ms) h += missionRow(x, true);
  return h + '</div>';
}
function missionLine(data) {
  const now = Date.now();
  const ms = missionsOfDay(data, dayFrom(workDate(now)), now).filter(x => x.phase !== 'wait' || x.m.from - now < 3 * H);
  if (!ms.length) return '';
  const hide = moneyHidden();
  return '<div class="muted" style="font-size:12px;margin-top:6px">🎯 ' + ms.map(x => {
    const top = x.tiers.length ? x.tiers[x.tiers.length - 1] : [0, 0];
    if (hide) return '미션 ' + x.n + '/' + top[0] + '건 (' + clock(x.m.from) + '~' + clock(x.m.to) + ')' + (x.got && !x.next ? ' · 완료!' : '');
    return '미션 ' + x.n + '/' + top[0] + '건 (' + clock(x.m.from) + '~' + clock(x.m.to) + ')' + (x.got ? ' · +' + num(missionShow(x.got)) + '원 보스 반영' : x.phase === 'end' ? ' · 미달성' : ' · 달성 시 +' + num(missionShow(top[1])) + '원');
  }).join(' · ') + '</div>';
}
function missionAdd() {
  const app = confirm('배민 미션인가요?\n(쿠팡이츠 미션이면 취소)') ? 'baemin' : 'coupang';
  const t1 = prompt('시작 시각 (예: 17:30)', '17:30'); if (t1 == null) return;
  const t2 = prompt('끝 시각 (예: 20:30)', '20:30'); if (t2 == null) return;
  const n = askNum('완료해야 하는 건수', 13, 1, 300); if (n == null) return;
  const w = askNum('추가 지급 금액 (원, 배달 앱에 보이는 금액)', 30000, 100, 2000000); if (w == null) return;
  const d = workDate(Date.now());
  const at = s => { const m = /^\s*(\d{1,2})\s*[:시.]?\s*(\d{2})?/.exec(s); if (!m || +m[1] > 24) return null; const x = new Date(d.getFullYear(), d.getMonth(), d.getDate(), +m[1], +(m[2] || 0)).getTime(); return +m[1] < CUT_HOUR ? x + DAY : x; };
  const from = at(t1); let to = at(t2);
  if (from == null || to == null) { alert('시각은 17:30처럼 적어 주세요.'); return; }
  if (to <= from) to += DAY;
  A.missionSave(JSON.stringify({ app, from, to, tiers: [[n, w]] }));
  st.mc = null; render();
}
function missionDel(id) { if (confirm('이 미션을 지울까요?')) { A.missionDelete(id); st.mc = null; render(); } }
function moneyToday(C) {
  const { M, P } = C;
  const s = M.settings;
  let h = '<div class="card game"><div style="position:relative;z-index:1"><div style="font-size:12px;opacity:.7">오늘 써도 되는 돈 · ' + mgName() + '</div>';
  if (C.bank == null) h += '<div class="mbig">-</div><div style="font-size:12px;opacity:.7;margin-top:4px">' + mgName() + ' 알림이 한 번 오면 잔액이 잡혀요</div>';
  else {
    h += '<div class="mbig" style="' + (C.free < 0 ? 'color:#FF8A8A' : '') + '">' + (C.free < 0 ? '−' + num(-C.free) : num(C.free)) + '원</div>' +
      '<div style="font-size:12px;opacity:.7;margin-top:4px">잔액 ' + num(C.bank) + '원' + (C.pendingSum ? ' − 아직 안 옮긴 돈 ' + num(C.pendingSum) + '원' : '') + (C.passHeld ? ' − 바로 나갈 돈 ' + num(C.passHeld) + '원' : '') + (C.workHold ? ' − 내일 근무비 ' + num(C.workHold) + '원' : '') + ' · ' + mWhen(M.bank.ts) + ' 기준</div>';
  }
  if (C.work) {
    const p = Math.min(100, C.spent / Math.max(1, s.workSpend) * 100);
    h += '<div style="display:flex;justify-content:space-between;font-size:12px;margin-top:14px;opacity:.85"><span>오늘 쓴 돈</span><span>' + num(C.spent) + ' / ' + num(s.workSpend) + '원</span></div><div class="mbar"><i class="' + (C.spent > s.workSpend ? '' : 'ok') + '" style="width:' + p.toFixed(0) + '%;' + (C.spent > s.workSpend ? 'background:#F05252' : '') + '"></i></div>';
  }
  h += '</div></div>';

  // 흑자 저축 안내 (축하 + 옮기기)
  h += saveCelebrate(C);
  if (!C.work) {
    h += '<div class="card"><h2 style="margin:0 0 6px">🌙 오늘은 휴무</h2><div class="muted">' + POTS.off.app + ' 휴무 용돈 <b>' + num(M.pots.off) + '원</b>은 마음껏 써도 되는 돈이에요.' + (P.quest.bonus ? ' 이번 주 저축 퀘스트를 다 깨서 보너스 용돈이에요!' : '') + '</div></div>';
  }

  // 고정비 마감 점검
  try {
    const pf = C.pending.filter(m => m.pot === 'fixed').reduce((a, m) => a + m.amount, 0);
    const w = fixedSchedule(M, P, pf);
    if (w && w.need > 0) {
      const o = w.o, d = parseKey(o.due);
      const tight = w.wd <= 0 || w.per > 0.8 * Math.max(1, P.T);
      h += '<div class="card' + (tight ? ' update' : '') + '"><div class="row between"><b>📅 고정비 마감 점검</b><span class="muted" style="font-size:12px">' + (d.getMonth() + 1) + '/' + d.getDate() + ' ' + esc(o.name) + '까지</span></div>' +
        '<div style="margin-top:6px;font-size:14px">' + (d.getMonth() + 1) + '/' + d.getDate() + '까지 나갈 고정비 <b>' + num(w.tot) + '원</b>' + (w.cov ? ' · ' + POTS.fixed.app + '에 <b>' + num(w.cov) + '원</b> 있음' : '') + (w.pend ? ' · 옮길 예정 <b>' + num(w.pend) + '원</b>' : '') + ' → <b style="color:var(--bad)">' + num(w.need) + '원</b> 모자라요.</div>' +
        '<div class="muted" style="font-size:12px;margin-top:4px">' + (w.wd > 0 ? '그 전에 남은 근무일 ' + w.wd + '일 → 정산마다 고정비에 <b>' + num(Math.ceil(w.per / 1000) * 1000) + '원</b>씩 넣어야 해요. 나눠 담기 금액과 보스에 이미 반영돼 있어요.' : '마감이 오늘이에요. 다른 금고에서 빌려서라도 먼저 막는 걸 권해요.') + '</div></div>';
    }
  } catch (e) {}

  // 나눠 담기
  const pendShow = C.pending.filter(m => !m.save);
  if (pendShow.length) {
    h += '<div class="card"><h2>📥 정산 나눠 담기</h2><div class="muted" style="font-size:12px;margin:-6px 0 4px">' + mgName() + '에서 이 금액 그대로 옮기면 알림으로 자동 체크돼요</div>';
    const skip = [];
    if (!pendShow.some(m => m.pot === 'living') && !potOffM(M, 'living')) skip.push('생활비');
    if (!pendShow.some(m => m.pot === 'off') && !potOffM(M, 'off')) skip.push('휴무 용돈');
    if (skip.length && pendShow.some(m => m.pot === 'fixed')) h += '<div class="muted" style="font-size:12px;margin:0 0 4px">고정비를 먼저 채우느라 이번엔 ' + skip.join('·') + '를 건너뛰었어요.</div>';
    for (const m of pendShow) {
      const pt = POTS[m.pot];
      h += '<div class="mrow"><div class="mic">' + pt.icon + '</div><div style="flex:1"><div class="t">' + pt.app + '</div><div class="s">' + pt.name + ' 금고</div></div><div class="mamt">' + num(m.amount) + '원</div><button class="btn" onclick="moveDone(' + m.tx + ',' + m.i + ')">옮겼어요</button></div>';
    }
    h += '</div>';
  }

  // 확인 필요
  if (C.ask.length) {
    h += '<div class="card"><h2>❓ 확인 필요 ' + C.ask.length + '건</h2>';
    for (const t of C.ask.slice(0, 6)) h += txRow(t, M);
    h += '</div>';
  }

  h += checkCard(C);
  const need = P.occ.filter(o => o.needAmt);
  for (const o of need) h += '<div class="card update" onclick="openBill(' + o.id + ',\'' + o.due + '\')" style="cursor:pointer"><div class="row between"><div><b>이번 ' + esc(o.name) + ' 얼마예요?</b><div class="muted">' + parseKey(o.date).getDate() + '일에 나가요 · 지금은 지난번 금액 ' + num(o.amount) + '원으로 계산 중</div></div><button class="btn pri">입력</button></div></div>';

  // 현금 저축
  h += saveCard(C);

  // 금고
  h += '<div class="card"><h2>🏦 금고</h2>';
  for (const p in POTS) {
    const pt = POTS[p];
    h += '<div class="mrow" onclick="potMenu(\'' + p + '\')" style="cursor:pointer"><div class="mic">' + pt.icon + '</div><div style="flex:1"><div class="t">' + pt.app + '</div><div class="s">' + pt.name + (p === 'living' || p === 'off' ? ' · 눌러서 실제 잔액 맞추기' : '') + '</div></div><div class="mamt" style="' + (M.pots[p] < 0 ? 'color:var(--bad)' : '') + '">' + num(M.pots[p]) + '원</div></div>';
  }
  if (Object.keys(POTS).some(p => M.pots[p] < 0)) h += '<div class="warn" style="font-size:12px;margin-top:6px">마이너스인 금고가 있어요. 실제 잔액을 눌러 맞추거나, 다른 금고에서 빌린 걸로 기록해 주세요.</div>';
  if ((M.pots.living || 0) >= 500000) {
    const mv = Math.floor(((M.pots.living || 0) - 200000) / 10000) * 10000;
    h += '<div class="card update" style="margin-top:10px"><b>🛒 생활비가 ' + num(M.pots.living) + '원 쌓였어요</b><div class="muted" style="font-size:12px;margin:4px 0 8px">열흘치(20만 원)만 남기고 ' + num(mv) + '원을 다른 금고로 나눠 옮기면 돈이 놀지 않아요.</div><div class="row"><button class="btn" style="flex:1" onclick="st.xfer={from:\'living\',to:\'cash\',amount:\'' + mv + '\'};render()">💵 저축으로</button><button class="btn" style="flex:1" onclick="st.xfer={from:\'living\',to:\'fixed\',amount:\'' + mv + '\'};render()">💳 고정비로</button></div></div>';
  }
  h += '<div class="row" style="margin-top:10px"><button class="btn" style="flex:1" onclick="st.xfer={from:\'living\',to:\'fixed\',amount:\'\'};render()">⇄ 금고끼리 옮기기 · 빌리기</button></div>' +
    '<div class="muted" style="font-size:12px;margin-top:8px">금고를 누르면 실제 잔액에 맞추거나 넣고 뺄 수 있어요.</div></div>';
  h += loanCard(C);

  // 다가오는 지출
  const up = P.occ.filter(o => o.kind === 'bill' && o.i <= 14).slice(0, 12);
  h += '<div class="card"><h2>📅 다가오는 고정비</h2><div class="muted" style="font-size:12px;margin:-6px 0 2px">누르면 이번 회차 금액·날짜를 고치거나 납부할 수 있어요</div>';
  for (const o of up) {
    const pc = Math.min(100, o.covered / o.amount * 100);
    h += '<div class="mrow" style="cursor:pointer" onclick="openBill(' + o.id + ',\'' + o.due + '\')"><span class="dd ' + ddCls(o) + '">' + (o.paid ? '냄' : ddText(o)) + '</span><div style="flex:1;min-width:0"><div class="row between"><span class="t">' + esc(o.name) + (o.needAmt ? ' <span class="dd soon">금액 확인</span>' : o.over ? ' <span class="dd">이번만 변경</span>' : '') + '</span><span class="mamt">' + num(o.amount) + '원</span></div>' +
      (o.paid ? '<div class="s">납부 완료</div>' : '<div class="thin"><i class="' + (pc >= 100 ? 'full' : '') + '" style="width:' + pc.toFixed(0) + '%"></i></div><div class="s">' + (o.short ? '모은 돈 ' + num(o.covered) + '원 · ' + num(o.short) + '원 더 필요' + (o.wd ? ' (근무 ' + o.wd + '일 남음)' : '') : '다 모였어요') + '</div>') + '</div>' +
      (o.paid ? '' : '<button class="btn" onclick="event.stopPropagation();openBill(' + o.id + ',\'' + o.due + '\',1)">납부</button>') + '</div>';
  }
  if (!up.length) h += '<div class="empty">2주 안에 나갈 고정비가 없어요</div>';
  h += '</div>';

  // 한 달 기준
  const mo = P.month;
  h += '<div class="card"><h2>📊 이번 달 기준</h2><div class="grid two">' +
    stat('근무일 하루 목표', won(C.work ? C.bossG : bossOf(M, P)), C.bind ? '실수령 · ' + (parseKey(C.bind.due).getMonth() + 1) + '/' + parseKey(C.bind.due).getDate() + ' ' + esc(C.bind.name) + ' 등까지 균등' : '실수령 기준') + stat('한 달 평균', won(mo.perDay ? Math.ceil(mo.perDay / 1000) * 1000 : null), '근무 ' + mo.work + '일 · 휴무 ' + mo.off + '일') + '</div>' + (C.work ? unsettledLine(C) : '') +
    '<div class="muted" style="font-size:12px;margin-top:8px">고정비 ' + num(mo.bills) + ' + 생활비 ' + num(M.settings.living * mo.days) + ' + 휴무 용돈 ' + num(M.settings.offBase * mo.off) + ' + 근무 중 지출 ' + num(M.settings.workSpend * mo.work) + ' = <b>' + num(mo.total) + '원</b> (실수령) → 근무일 평균이에요. 배민 앱에는 이보다 약 ' + Math.round((1 / Math.max(0.5, 1 - C.fee.rate - 77 / C.fee.avgFare) - 1) * 100) + '% 더 찍혀야 해요</div></div>';
  return h;
}

function txRow(t, M) {
  const ask = t.status === 'ask';
  return '<div class="mrow" onclick="st.assign=' + t.id + ';st.asRemember=null;render()" style="cursor:pointer"><div class="mic">' + (t.kind === 'in' ? '⬇️' : '⬆️') + '</div><div style="flex:1;min-width:0"><div class="t" style="white-space:nowrap;overflow:hidden;text-overflow:ellipsis">' + esc(t.party || (t.kind === 'in' ? '입금' : '출금')) + '</div><div class="s">' + mWhen(t.ts) + ' · ' + (ask ? '<span style="color:var(--warn);font-weight:800">' + (t.target && t.target !== 'cat:기타' && t.target !== 'etcin' ? tgtText(t.target, M) + '? ' : '') + '눌러서 분류</span>' : esc(tgtText(t.target, M))) + '</div></div>' +
    '<div class="mamt" style="color:' + (t.kind === 'in' ? 'var(--ok)' : 'var(--ink)') + '">' + (t.kind === 'in' ? '+' : '−') + num(t.amount) + '</div></div>';
}

function assignSheet(C) {
  const t = C.M.txs.find(x => x.id === st.assign);
  if (!t) { st.assign = null; return ''; }
  const opt = (target, label) => '<button class="' + (t.target === target && t.status === 'ask' ? 'sug' : '') + '" onclick="doAssign(' + t.id + ',\'' + target + '\')">' + label + '</button>';
  let h = '<div class="msheet" onclick="if(event.target===this){st.assign=null;render()}"><div class="in"><div class="row between"><b style="font-size:17px">' + esc(t.party || '거래') + '</b><b style="font-size:17px">' + (t.kind === 'in' ? '+' : '−') + num(t.amount) + '원</b></div><div class="muted">' + mWhen(t.ts) + ' · 지금: ' + esc(tgtText(t.target, C.M)) + (t.status === 'ask' ? ' (확인 전)' : '') + '</div>';
  if (t.kind === 'in') {
    h += '<div class="sec" style="margin-left:0">어떻게 쓸까요?</div><div class="opts">' + opt('in:free', '🙂 내 돈 (자유롭게)') + opt('in:split', '📥 정산처럼 나눠 담기') + opt('in:pass', '↪️ 바로 나갈 돈 (논외)') + '<button onclick="openMix(' + t.id + ')">✂️ 나눠서…</button>' + opt('income', '🛵 배달 정산') + '</div>';
    h += '<div class="sec" style="margin-left:0">한 금고에 통째로</div><div class="opts">' + Object.keys(POTS).map(p => opt('in:' + p, POTS[p].icon + ' ' + POTS[p].name)).join('') + '</div>';
    const open = C.P.loans ? C.P.loans.open : [];
    if (open.length) h += '<div class="sec" style="margin-left:0">빚 갚기</div><div class="opts">' + open.map(l => opt('in:repay:' + l.id, POTS[l.from].icon + ' ' + POTS[l.from].app + '에 ' + num(Math.min(l.left, t.amount)) + '원')).join('') + '</div>';
    h += '<div class="sec" style="margin-left:0">봉투·파킹에서 꺼낸 돈 (곧 쓸 돈이라 쓸 수 있는 돈에 안 섞여요)</div><div class="opts">' + opt('env:gear', '🧰 장비 봉투에서') + opt('env:emg', '🛡️ 비상금에서') + opt('env:wish', '🎁 위시 몫에서') + opt('parkout', '🅿️ 파킹통장에서 (현금으로 뽑을 돈)') + '</div>';
    h += '<div class="sec" style="margin-left:0">금고에서 ' + mgName() + '로 빌려 옴 (다음 정산 때 먼저 갚음)</div><div class="opts">' + Object.keys(POTS).map(p => opt('potloan:' + p, POTS[p].icon + ' ' + POTS[p].app + '에서 빌림')).join('') + '</div>';
    h += '<div class="sec" style="margin-left:0">금고에서 ' + mgName() + '로 되돌린 돈 (안 갚아도 됨)</div><div class="opts">' + Object.keys(POTS).map(p => opt('potback:' + p, POTS[p].icon + ' ' + POTS[p].app)).join('') + '</div>';
  } else {
    h += '<div class="sec" style="margin-left:0">금고로 옮김</div><div class="opts">' + Object.keys(POTS).map(p => opt('pot:' + p, POTS[p].icon + ' ' + POTS[p].app)).join('') + opt('pot:park', '🅿️ 파킹통장') + opt('atmout', '🏧 현금으로 뽑아 봉투에') + '</div>';
    const bills = C.P.occ.filter(o => o.kind === 'bill' && o.i >= -7 && o.i <= 10 && (!o.paid || C.M.paid.some(p => p.tx === t.id && p.bill === o.id && p.due === o.due)));
    if (bills.length) h += '<div class="sec" style="margin-left:0">고정비 냄</div><div class="opts">' + bills.map(o => opt('bill:' + o.id + ':' + o.due, esc(o.name) + ' (' + parseKey(o.due).getDate() + '일)')).join('') + '</div>';
    h += '<div class="sec" style="margin-left:0">지출</div><div class="opts">' + SPEND_CATS.map(c => opt('cat:' + c, c)).join('') + opt('out:pass', '↪️ 맡은 돈 내보냄 (논외)') + '</div>';
  }
  h += '<label class="row" style="gap:8px;font-size:14px;font-weight:700"><input type="checkbox" id="asRemember" ' + (remDefault(t) ? 'checked' : '') + ' onchange="st.asRemember=this.checked"> 다음에도 "' + esc((t.party || '').slice(0, 16)) + '"는 이걸로</label>' +
    '<div class="muted" style="font-size:12px;margin-top:6px">금고 옮기기는 체크해도 확인을 한 번 더 물어봐요 (같은 이름으로 결제할 수도 있어서).</div>' +
    '<button class="btn" style="width:100%;margin-top:14px" onclick="st.assign=null;render()">닫기</button></div></div>';
  return h;
}
function remDefault(t) { return st.asRemember == null ? !/카카오페이|네이버페이|당근|토스|ATM|CD/i.test(t.party || '') : st.asRemember; }
function openMix(id) { st.assign = null; st.mix = { id, free: '', fixed: '', living: '', off: '', cash: '' }; render(); }
function mixSheet(C) {
  const x = st.mix, t = C.M.txs.find(y => y.id === x.id);
  if (!t) { st.mix = null; return ''; }
  const used = ['free', 'fixed', 'living', 'off', 'cash'].reduce((a, k) => a + (Number(x[k]) || 0), 0);
  const left = t.amount - used;
  const row = (k, label) => '<div class="row" style="margin-bottom:8px"><span style="width:118px;flex:none;font-weight:700;font-size:14px">' + label + '</span><input type="number" inputmode="numeric" value="' + esc(x[k]) + '" oninput="st.mix.' + k + '=this.value;document.getElementById(\'mixLeft\').textContent=mixLeftText()"></div>';
  return '<div class="msheet" onclick="if(event.target===this){st.mix=null;render()}"><div class="in"><div class="row between"><b style="font-size:18px">' + esc(t.party || '입금') + '</b><b style="font-size:18px">+' + num(t.amount) + '원</b></div><div class="muted" style="margin-bottom:12px">금액을 나눠서 정해요. 남는 돈은 내 돈으로 둬요.</div>' +
    row('fixed', '💳 고정비') + row('living', '🛒 생활비') + row('off', '🥕 휴무 용돈') + row('cash', '💵 저축') + row('free', '🙂 내 돈') +
    '<div class="muted" id="mixLeft" style="font-weight:700;margin:4px 0 10px">' + mixLeftText() + '</div>' +
    '<button class="big" onclick="saveMix()">저장</button><button class="btn" style="width:100%;margin-top:10px" onclick="st.mix=null;render()">닫기</button></div></div>';
}
function mixLeftText() {
  const x = st.mix, t = st.mc.M.txs.find(y => y.id === x.id);
  const used = ['free', 'fixed', 'living', 'off', 'cash'].reduce((a, k) => a + (Number(x[k]) || 0), 0);
  const left = t.amount - used;
  return left >= 0 ? '남은 ' + num(left) + '원 → 내 돈' : num(-left) + '원 넘었어요';
}
function saveMix() {
  const x = st.mix, t = st.mc.M.txs.find(y => y.id === x.id);
  const mv = [];
  let used = 0;
  for (const p of ['fixed', 'living', 'off', 'cash']) { const n = Math.round(Number(x[p]) || 0); if (n > 0) { mv.push({ pot: p, amount: n, done: 0 }); used += n; } }
  used += Number(x.free) || 0;
  if (used > t.amount) { alert('입금액보다 많아요'); return; }
  A.moneyAssign(String(t.id), 'in:mix', false);
  A.moneyReplan(String(t.id), JSON.stringify(mv));
  st.mix = null; render();
}
function doAssign(id, target) {
  const t = st.mc.M.txs.find(x => x.id === id);
  const rem = (t ? remDefault(t) : false) && target.indexOf('bill:') !== 0;
  st.asRemember = null;
  A.moneyAssign(String(id), target, rem && target.indexOf('pot:') !== 0 && target.indexOf('potback:') !== 0 && target.indexOf('potloan:') !== 0 && target.indexOf('in:repay') !== 0);
  if (t && t.kind === 'in' && A.moneyReplan) {
    const nt = Object.assign({}, t, { target });
    A.moneyReplan(String(id), JSON.stringify(inMoves(st.mc.M, st.mc.P, nt) || []));
  }
  st.assign = null; render();
}
function moveDone(tx, i) { A.moneyMoveDone(String(tx), String(i)); render(); }
function cashIn(def) {
  const v = prompt('현금 금고에 넣은 금액 (원)', String(def));
  if (v == null) return;
  const n = Number(String(v).replace(/[^0-9]/g, ''));
  if (n > 0) { A.moneyPot('cash', String(n), '저축 퀘스트'); render(); }
}
function billToggle(id, due, paid) {
  if (paid) { if (confirm('낸 걸로 체크한 걸 취소할까요?')) A.moneyBillUnpaid(String(id), due); }
  else {
    const fromPot = confirm(POTS.fixed.app + '(고정비 금고)에서 냈나요?\n\n확인 = ' + POTS.fixed.app + '에서 냄 (금고에서 빠짐)\n취소 = 다른 데서 냄 (체크만)');
    A.moneyBillPaid(String(id), due, fromPot);
  }
  render();
}
function potMenu(p) {
  const pt = POTS[p], M = st.mc.M;
  const use = p === 'living' || p === 'off';
  const v = prompt(pt.icon + ' ' + pt.app + ' (' + pt.name + ')\n지금 기록: ' + num(M.pots[p]) + '원\n\n' + (use ? '· 쓴 돈: -금액 (예: -15000)\n  ' + mgName() + '로 옮겨서 결제할 땐 옮길 금액 그대로 적으면, 그 입금은 묻지 않고 \'바로 나갈 돈\'으로 처리해요\n' : '· 빼기: -금액 (예: -5000)\n') + '· 넣기: +금액 (예: +10000)\n· 실제 잔액에 맞추기: 숫자만 (예: 52000)', '');
  if (v == null || !v.trim()) return;
  const s = v.replace(/[,\s원]/g, '');
  const n = Number(s.replace(/^[+-]/, ''));
  if (!(n >= 0)) return;
  if (s[0] === '+') A.moneyPot(p, String(n), '직접 넣음');
  else if (s[0] === '-') { if (use && A.moneyPotUse) A.moneyPotUse(p, String(n)); else A.moneyPot(p, String(-n), '직접 뺌'); }
  else A.moneyPotSet(p, String(n));
  render();
}

/* ----- 고정비 회차: 이번만 수정 · 납부 · 모자라면 빌리기 ----- */
function payNext(id) {
  const o = st.mc.P.occ.find(x => x.kind === 'bill' && x.id === id && !x.paid);
  if (!o) { alert('5주 안에 낼 회차가 없어요'); return; }
  openBill(id, o.due, 1);
}
function openBill(id, due, pay) {
  const M = st.mc.M, b = M.bills.find(x => x.id === id);
  if (!b) return;
  const o = st.mc.P.occ.find(x => x.kind === 'bill' && x.id === id && x.due === due);
  const amt = o ? o.amount : b.amount;
  st.bill = { id, due, date: o ? o.date : due, amount: String(amt), pay: String(amt), source: 'fixed', focusPay: !!pay };
  render();
  if (pay) setTimeout(() => { const e = document.getElementById('bsPay'); if (e) e.scrollIntoView({ block: 'center' }); }, 60);
}
function billSheet(C) {
  const { M } = C, sb = st.bill, b = M.bills.find(x => x.id === sb.id);
  if (!b) { st.bill = null; return ''; }
  const o = C.P.occ.find(x => x.kind === 'bill' && x.id === sb.id && x.due === sb.due) || {};
  const paid = M.paid.find(p => p.bill === sb.id && p.due === sb.due);
  const dd = parseKey(sb.due);
  let h = '<div class="msheet" onclick="if(event.target===this){st.bill=null;render()}"><div class="in">';
  h += '<div class="row between"><b style="font-size:18px">' + esc(b.name) + '</b><span class="muted">' + cycleText(b) + '</span></div>';
  h += '<div class="muted" style="margin-bottom:12px">' + (dd.getMonth() + 1) + '월 ' + dd.getDate() + '일 회차' + (o.over ? ' · 이번만 바꾼 값 적용 중' : '') + '</div>';
  if (paid) {
    h += '<div class="card" style="background:var(--card2);box-shadow:none"><b>✅ 납부 완료</b><div class="muted">' + num(paid.amount != null ? paid.amount : o.amount) + '원 · ' + ({ fixed: '카카오페이', living: '네이버페이', off: '당근페이', cash: '현금', mg: '' + mgName() + '' }[paid.source] || '기록') + '에서 · ' + mWhen(paid.ts) + '</div>' +
      '<button class="btn" style="margin-top:10px" onclick="if(confirm(\'납부를 취소할까요? 금고에서 뺀 돈도 되돌려요.\')){A.moneyBillUnpaid(\'' + sb.id + '\',\'' + sb.due + '\');st.bill=null;render()}">납부 취소</button></div>';
  }
  // 금액·날짜 수정
  h += '<div class="sec" style="margin-left:0">금액 · 날짜 바꾸기</div>' +
    '<div class="row"><div class="fld" style="flex:1"><label>금액 (원)</label><input type="number" inputmode="numeric" value="' + esc(sb.amount) + '" oninput="st.bill.amount=this.value"></div>' +
    '<div class="fld" style="flex:1"><label>낼 날짜</label><input type="date" value="' + esc(sb.date) + '" onchange="st.bill.date=this.value"></div></div>' +
    '<div class="row"><button class="btn" style="flex:1" onclick="billOver(0)">이번만</button><button class="btn" style="flex:1" onclick="billOver(1)">앞으로 계속</button>' + (o.over ? '<button class="btn" onclick="A.moneyBillOverClear(\'' + sb.id + '\',\'' + sb.due + '\');st.bill=null;render()">원래대로</button>' : '') + '</div>';
  if (!paid) {
    const src = sb.source, amt = Number(String(sb.pay).replace(/[^0-9]/g, '')) || 0;
    h += '<div class="sec" style="margin-left:0" id="bsPay">납부</div><div class="fld"><label>낸 금액 (원)</label><input type="number" inputmode="numeric" value="' + esc(sb.pay) + '" oninput="st.bill.pay=this.value" onchange="render()"></div>' +
      '<div class="fld"><label>어디서 냈나요? (돈이 실제로 나간 곳)</label><div class="opts" style="margin:2px 0 0">' +
      [['fixed', '💳 ' + POTS.fixed.app], ['mg', '🏦 ' + mgName()], ['living', '🛒 ' + POTS.living.app], ['off', '🥕 ' + POTS.off.app], ['cash', '💵 ' + POTS.cash.app]].map(x => '<button class="' + (src === x[0] ? 'sug' : '') + '" onclick="st.bill.source=\'' + x[0] + '\';render()">' + x[1] + '</button>').join('') + '</div></div>';
    const bal = src === 'mg' ? null : (M.pots[src] || 0);
    if (bal != null && amt > bal) {
      const lack = amt - bal;
      const lenders = Object.keys(POTS).filter(p => p !== src && (M.pots[p] || 0) > 0);
      h += '<div class="card update" style="margin:4px 0 10px"><b>' + POTS[src].app + ' 기록이 ' + num(lack) + '원 모자라요</b><div class="muted" style="font-size:12px;margin:4px 0 8px">다른 금고에서 빌려서 내면 갚을 돈으로 남고, 다음 정산 때 먼저 갚게 돼요. 실제로 그 돈을 옮겼거나 그 금고 돈으로 냈을 때 눌러 주세요.</div>' +
        (lenders.length ? '<div class="opts" style="margin:0">' + lenders.map(p => '<button onclick="payBorrow(\'' + p + '\',' + lack + ')">' + POTS[p].icon + ' ' + POTS[p].app + '에서 ' + num(Math.min(lack, M.pots[p])) + '원 빌려서 납부</button>').join('') + '</div>' : '<div class="muted">빌릴 수 있는 금고가 없어요. ' + mgName() + '에서 냈다면 위에서 ' + mgName() + '를 골라 주세요.</div>') + '</div>';
    }
    h += '<button class="big" style="margin-top:6px" onclick="payBill()">' + num(amt) + '원 납부 기록</button>';
  }
  h += '<button class="btn" style="width:100%;margin-top:12px" onclick="st.bill=null;render()">닫기</button></div></div>';
  return h;
}
function billOver(forever) {
  const sb = st.bill, M = st.mc.M, b = M.bills.find(x => x.id === sb.id);
  const amount = Number(String(sb.amount).replace(/[^0-9]/g, ''));
  if (!amount) { alert('금액을 넣어 주세요'); return; }
  if (forever) {
    const d = parseKey(sb.date);
    const o = { id: b.id, name: b.name, amount, cycle: b.cycle, paused: b.paused, variable: b.variable, day: b.day, date: b.date };
    if (b.cycle === 'month') o.day = d.getDate();
    else if (b.cycle === 'week') o.day = d.getDay();
    else o.date = sb.date;
    if (!confirm(b.name + '을(를) 앞으로 계속 ' + num(amount) + '원, ' + cycleText(o) + '로 바꿀까요?')) return;
    A.moneyBillSave(JSON.stringify(o));
    A.moneyBillOverClear(String(b.id), sb.due);
  } else {
    A.moneyBillOver(String(b.id), sb.due, String(amount), sb.date);
  }
  st.bill = null; render();
}
function payBill(skipWarn) {
  const sb = st.bill, amt = Number(String(sb.pay).replace(/[^0-9]/g, ''));
  if (!amt) { alert('금액을 넣어 주세요'); return; }
  if (!skipWarn && sb.source !== 'mg') {
    const bal = JSON.parse(A.moneyState()).pots[sb.source] || 0;
    if (amt > bal && !confirm(POTS[sb.source].app + ' 기록은 ' + num(bal) + '원인데 ' + num(amt) + '원을 내면 ' + num(amt - bal) + '원 마이너스가 돼요.\n\n실제로 ' + POTS[sb.source].app + '에서 낸 게 맞나요? ' + mgName() + '에서 냈다면 취소 후 ' + mgName() + '를 골라 주세요.')) return;
  }
  A.moneyBillPay(String(sb.id), sb.due, sb.source, String(amt));
  st.bill = null; render();
}
function payBorrow(from, lack) {
  const sb = st.bill, M = st.mc.M, b = M.bills.find(x => x.id === sb.id);
  const a = Math.min(lack, M.pots[from] || 0);
  A.moneyLoan(from, sb.source, String(a), b.name + ' 납부');
  payBill();
}
function loanCard(C) {
  const L = C.P.loans;
  if (!L || !L.open.length) return '';
  let h = '<div class="card"><div class="row between"><h2 style="margin:0">🧾 갚을 돈</h2><b style="color:var(--bad)">' + num(L.open.reduce((a, l) => a + l.left, 0)) + '원</b></div><div class="muted" style="font-size:12px;margin:4px 0 2px">빌려준 금고로 돈이 들어오면 자동으로 갚아져요. 고정비·생활비·휴무 용돈 금고는 정산 나눠 담기 몫으로 채워지며 갚아지고, 저축에서 빌린 돈은 휴무 용돈 다음 순서로 갚아요.</div>';
  for (const l of L.open) {
    const f = POTS[l.from], t = POTS[l.to] || { app: '' + mgName() + '', icon: '🏦' }, mg = !POTS[l.to];
    h += '<div class="mrow"><div class="mic">' + f.icon + '</div><div style="flex:1;min-width:0"><div class="t">' + f.app + '에 갚을 돈</div><div class="s">' + t.app + '로 빌림 · ' + esc(l.note) + ' · ' + mWhen(l.ts) + '</div><div class="thin"><i style="width:' + (l.back / l.amount * 100).toFixed(0) + '%"></i></div></div><div style="text-align:right"><div class="mamt">' + num(l.left) + '원</div><div class="s">/ ' + num(l.amount) + '</div></div></div>' +
      (mg ? '<div class="muted" style="font-size:12px;padding-bottom:8px">다음 정산이 들어오면 나눠 담기에서 이 금고 몫으로 채워지며 갚아져요.</div>' : '') + '<div class="row" style="justify-content:flex-end;padding-bottom:8px">' + (mg ? '' : '<button class="btn" onclick="repay(' + l.id + ')">' + t.app + ' 돈으로 바로 갚기</button>') + '<button class="btn" onclick="if(confirm(\'이 빚 기록을 지울까요? (금고 잔액은 그대로)\')){A.moneyLoanDelete(\'' + l.id + '\');render()}">✕</button></div>';
  }
  return h + '</div>';
}
function repay(id) {
  const l = st.mc.P.loans.open.find(x => x.id === id);
  if (!l) return;
  const v = prompt(POTS[l.to].app + ' → ' + POTS[l.from].app + ' 갚을 금액 (실제로 옮긴 금액)', String(Math.min(l.left, Math.max(0, st.mc.M.pots[l.to] || 0)) || l.left));
  const n = Number(String(v || '').replace(/[^0-9]/g, ''));
  if (n > 0) { A.moneyTransfer(l.to, l.from, String(n), '상환'); render(); }
}
function xferSheet(C) {
  const x = st.xfer, M = C.M;
  const chips = (k) => '<div class="opts" style="margin:2px 0 10px">' + Object.keys(POTS).map(p => '<button class="' + (x[k] === p ? 'sug' : '') + '" onclick="st.xfer.' + k + '=\'' + p + '\';render()">' + POTS[p].icon + ' ' + POTS[p].app + ' <span class="muted">' + num(M.pots[p]) + '</span></button>').join('') + '</div>';
  return '<div class="msheet" onclick="if(event.target===this){st.xfer=null;render()}"><div class="in"><b style="font-size:18px">금고끼리 옮기기</b><div class="muted" style="margin-bottom:10px">실제로 돈을 옮긴 그대로 기록해야 앱이랑 계좌가 맞아요.</div>' +
    '<div class="fld"><label>보내는 금고</label></div>' + chips('from') + '<div class="fld"><label>받는 금고</label></div>' + chips('to') +
    '<div class="fld"><label>금액 (원)</label><input type="number" inputmode="numeric" value="' + esc(x.amount) + '" oninput="st.xfer.amount=this.value"></div>' +
    '<div class="row"><button class="btn" style="flex:1" onclick="doXfer(0)">그냥 옮기기</button><button class="btn pri" style="flex:1" onclick="doXfer(1)">빌리기 (갚을 돈)</button></div>' +
    '<div class="muted" style="font-size:12px;margin-top:8px">빌리기를 고르면 \'' + POTS[x.from].app + '에 갚을 돈\'으로 남아요.</div>' +
    '<button class="btn" style="width:100%;margin-top:12px" onclick="st.xfer=null;render()">닫기</button></div></div>';
}
function doXfer(loan) {
  const x = st.xfer, n = Number(String(x.amount).replace(/[^0-9]/g, ''));
  if (x.from === x.to) { alert('보내는 금고와 받는 금고가 같아요'); return; }
  if (!n) { alert('금액을 넣어 주세요'); return; }
  if (loan) { const note = prompt('어디에 쓰려고 빌렸나요? (메모)', '') || '빌림'; A.moneyLoan(x.from, x.to, String(n), note); }
  else A.moneyTransfer(x.from, x.to, String(n), '금고끼리 옮김');
  st.xfer = null; render();
}
/* ----- 주간 잔액 점검 ----- */
function checkCard(C) {
  const M = C.M, last = M.lastCheck || '';
  const since = last ? dayDiff(C.tk, last) : 99;
  let skip = ''; try { skip = localStorage.getItem('checkSkip') || ''; } catch (e) {}
  const due = st.checkOpen || (skip !== C.tk && (!last || (since >= 6 && C.today.getDay() === 0) || since >= 10));
  if (!due) return '';
  let h = '<div class="card update"><div class="row between"><b>🔍 주간 잔액 점검</b><span class="reward">+2,000 XP</span></div><div class="muted" style="font-size:12px;margin:4px 0 10px">각 앱의 실제 잔액을 넣으면 앱 기록을 맞추고 차이를 알려 줘요. 모르는 칸은 비워 두세요.</div>';
  for (const p in POTS) h += '<div class="row" style="margin-bottom:8px"><span style="width:118px;flex:none;white-space:nowrap;font-weight:700;font-size:14px">' + POTS[p].icon + ' ' + POTS[p].app + '</span><input type="number" inputmode="numeric" id="ck_' + p + '" placeholder="기록 ' + num(M.pots[p]) + '"></div>';
  h += '<div class="row"><button class="btn pri" style="flex:1" onclick="doCheck()">점검 완료</button>' + '<button class="btn" onclick="st.checkOpen=false;try{localStorage.setItem(\'checkSkip\',\'' + C.tk + '\')}catch(e){};render()">다음에</button>' + '</div></div>';
  return h;
}
function doCheck() {
  const M = st.mc.M, lines = [];
  for (const p in POTS) {
    const e = document.getElementById('ck_' + p);
    if (!e || e.value.trim() === '') continue;
    const n = Number(e.value.replace(/[^0-9]/g, ''));
    const d = n - (M.pots[p] || 0);
    lines.push(POTS[p].app + ': ' + (d === 0 ? '딱 맞아요' : (d > 0 ? '+' : '−') + num(Math.abs(d)) + '원 차이 → 맞춤'));
    if (d !== 0) A.moneyPotSet(p, String(n));
  }
  A.moneyCheckDone(); st.checkOpen = false;
  alert((lines.length ? lines.join('\n') : '입력한 잔액이 없어요') + '\n\n점검 완료! +2,000 XP');
  render();
}
function moneyCal(C) {
  const { M } = C;
  const today = C.today;
  if (!st.mMonth) st.mMonth = new Date(today.getFullYear(), today.getMonth(), 1);
  const m = st.mMonth, days = new Date(m.getFullYear(), m.getMonth() + 1, 0).getDate();
  const isThis = m.getFullYear() === today.getFullYear() && m.getMonth() === today.getMonth();
  let h = '<div class="card"><div class="row between"><h2 style="margin:0">고정 휴무 요일</h2><span class="muted" style="font-size:12px">매주 쉬는 날</span></div><div class="wdsel" style="margin-top:10px">' +
    [0, 1, 2, 3, 4, 5, 6].map(d => '<button class="' + ((M.settings.offWeekdays || []).indexOf(d) >= 0 ? 'on' : '') + '" onclick="toggleWd(' + d + ')">' + WD[d] + '</button>').join('') + '</div></div>';
  let work = 0, off = 0;
  for (let i = 1; i <= days; i++) { if (mIsOff(M, key(new Date(m.getFullYear(), m.getMonth(), i)))) off++; else work++; }
  h += '<div class="card"><div class="datenav" style="margin-top:0"><button onclick="calMove(-1)">◀</button><b>' + m.getFullYear() + '년 ' + (m.getMonth() + 1) + '월</b><button onclick="calMove(1)">▶</button></div>';
  const monthOcc = billOcc(M, m, new Date(m.getFullYear(), m.getMonth(), days));
  h += '<div class="cal">' + [...WD].map(w => '<div class="w">' + w + '</div>').join('');
  for (let i = 0; i < m.getDay(); i++) h += '<div class="c pad"></div>';
  for (let i = 1; i <= days; i++) {
    const d = new Date(m.getFullYear(), m.getMonth(), i), k = key(d), o = mIsOff(M, k);
    const bills = monthOcc.filter(x => x.date === k).map(x => x.b);
    h += '<div class="c' + (o ? ' off' : '') + (k === C.tk ? ' today' : '') + (d < today ? ' past' : '') + '" onclick="toggleOff(\'' + k + '\')"><div class="n">' + i + '</div>' +
      bills.slice(0, 2).map(b => '<div class="b">' + esc(b.name.length > 4 ? b.name.slice(0, 4) : b.name) + '</div>').join('') + (bills.length > 2 ? '<div class="b">+' + (bills.length - 2) + '</div>' : '') + '</div>';
  }
  h += '</div><div class="muted" style="font-size:12px;margin-top:10px">날짜를 누르면 휴무 ↔ 근무가 바뀌고 목표 금액이 바로 다시 계산돼요. 비·눈 오는 날도 눌러서 빼 주세요.</div></div>';
  h += '<div class="card"><div class="grid">' + stat('근무일', work + '일') + stat('휴무일', off + '일') + stat('하루 목표', won(C.work ? C.bossG : Math.ceil((C.P.T + M.settings.workSpend) / 1000) * 1000), '실수령 기준') + '</div>' + unsettledLine(C, 8) + '</div>';
  if (!appInfo().share) h += forecastCard(C);
  return h;
}
function calMove(n) { st.mMonth = new Date(st.mMonth.getFullYear(), st.mMonth.getMonth() + n, 1); render(); }
function toggleOff(k) {
  const M = st.mc.M;
  const now = mIsOff(M, k), weekly = (M.settings.offWeekdays || []).indexOf(parseKey(k).getDay()) >= 0;
  const next = !now;
  A.moneyOff(k, next === weekly ? 'auto' : (next ? 'off' : 'work'));
  render();
}
function toggleWd(d) {
  const cur = (st.mc.M.settings.offWeekdays || []).slice();
  const i = cur.indexOf(d);
  if (i >= 0) cur.splice(i, 1); else cur.push(d);
  A.moneySettings(JSON.stringify({ offWeekdays: cur }));
  render();
}

/* ===== 보스 예상표 (12/11): 오늘부터 30일, 매일 보스만큼 번다고 가정한 시뮬레이션. 예상 휴무(st.simOff)는 저장 안 함 ===== */
function forecastCard(C) {
  if (!st.simOff) st.simOff = {};
  // 같은 조건(예상 휴무·금고·고정비·휴무·설정)이면 계산을 다시 하지 않음 (저가폰 탭 끊김 방지)
  const sk = C.tk + '|' + Object.keys(st.simOff).sort().join(',') + '|' + JSON.stringify([C.EP && C.EP.pots, C.M.bills, (C.M.paid || []).length, C.M.overs, C.M.off, C.M.settings]);
  if (!st._fc || st._fc.k !== sk) st._fc = { k: sk, list: bossForecast(C.M, C.today, st.simOff, 30, C.EP || undefined) };
  const L = st._fc.list, nSim = Object.keys(st.simOff).length;
  let h = '<div class="card"><div class="row between"><h2 style="margin:0">🔮 보스 예상표</h2><span class="muted" style="font-size:12px">예상 휴무 ' + nSim + '일' + (nSim ? ' · <a href="javascript:void 0" onclick="resetSimOff()">초기화</a>' : '') + '</span></div>';
  h += '<div class="cal fc" style="margin-top:10px">' + [...WD].map(w => '<div class="w">' + w + '</div>').join('');
  for (let i = 0; i < C.today.getDay(); i++) h += '<div class="c pad"></div>';
  let top = null;
  L.forEach((x, i) => {
    const d = parseKey(x.k), realOff = x.off && !x.sim;
    if (!top || x.boss > top.boss) top = x;
    h += '<div class="c' + (realOff ? ' off' : '') + (x.sim ? ' sim' : '') + (i === 0 ? ' today' : '') + '" onclick="toggleSimOff(\'' + x.k + '\')"><div class="n">' + (i === 0 || d.getDate() === 1 ? (d.getMonth() + 1) + '/' : '') + d.getDate() + '</div>' +
      '<div class="bv">' + (x.off ? (x.sim ? '예상 휴무' : '휴무') : (Math.round(x.boss / 1000) / 10) + '만') + '</div>' +
      (x.bills.length ? '<div class="b">💳' + (x.bills.length > 1 ? x.bills.length : '') + '</div>' : '') + '</div>';
  });
  h += '</div><div class="muted" style="font-size:12px;margin-top:10px;line-height:1.6">날짜를 누르면 예상 휴무 ↔ 근무가 바뀌고 30일 보스가 바로 다시 계산돼요. 💳 = 고정비 마감.<br>근무일마다 보스만큼 벌고, 다음 날 평소대로 나눠 담는다고 가정했어요. 여기서 고른 휴무는 저장되지 않아요.' +
    (top && top.boss > 0 ? '<br>30일 중 가장 높은 보스: <b>' + num(top.boss) + '원</b> (' + (parseKey(top.k).getMonth() + 1) + '/' + parseKey(top.k).getDate() + ')' : '') + '</div></div>';
  return h;
}
function toggleSimOff(k) {
  if (!st.simOff) st.simOff = {};
  const M = st.mc && st.mc.M;
  if (st.simOff[k]) delete st.simOff[k];
  else if (M && mIsOff(M, k)) { alert('진짜 휴무예요. 바꾸려면 위 달력에서 눌러 주세요.'); return; }
  else st.simOff[k] = 1;
  render();
}
function resetSimOff() { st.simOff = {}; render(); }

function moneyBills(C) {
  const { M } = C;
  const e = st.billEdit;
  let h = '';
  const monthly = b => b.cycle === 'month' ? b.amount : b.cycle === 'week' ? b.amount * 52 / 12 : 0;
  const total = M.bills.filter(b => !b.paused).reduce((a, b) => a + monthly(b), 0);
  h += '<div class="card"><div class="row between"><h2 style="margin:0">고정비 ' + M.bills.length + '개</h2><span class="muted" style="font-size:13px">월 약 <b style="color:var(--ink)">' + num(total) + '원</b></span></div>';
  for (const b of M.bills) {
    h += '<div class="mrow"><div style="flex:1;min-width:0;' + (b.paused ? 'opacity:.45' : '') + '"><div class="t">' + esc(b.name) + (b.paused ? ' <span class="badge b-na" style="font-size:10px">멈춤</span>' : '') + '</div><div class="s">' + cycleText(b) + (b.cycle === 'week' ? ' · 월 약 ' + num(monthly(b)) + '원' : '') + (b.variable ? ' · 매달 금액 다름' : '') + '</div></div><div class="mamt" style="' + (b.paused ? 'opacity:.45' : '') + '">' + num(b.amount) + '원</div>' +
      '<label class="sw" title="켜기/멈춤"><input type="checkbox" ' + (b.paused ? '' : 'checked') + ' onchange="A.moneyBillPause(\'' + b.id + '\',!this.checked);render()"><span></span></label>' +
      '<button class="btn" style="padding:8px 10px" onclick="st.billEdit=' + b.id + ';render();setTimeout(()=>document.getElementById(\'bf\').scrollIntoView({behavior:\'smooth\'}),50)">수정</button>' +
      (b.paused ? '' : appInfo().share ? shareBillBtns(C, b) : '<button class="btn pri" style="padding:8px 10px" onclick="payNext(' + b.id + ')">납부</button>') + '</div>' +
      (appInfo().share ? shareBillNote(C, b) : '');
  }
  h += '<div class="muted" style="font-size:12px;margin-top:6px">스위치를 끄면 계산에서 빠져요 (다시 시작할 때 켜면 돼요).</div></div>';

  const b = e ? M.bills.find(x => x.id === e) : null;
  const f = st.billForm = st.billForm && st.billForm._for === (e || 0) ? st.billForm : (b ? { _for: b.id, name: b.name, amount: b.amount, cycle: b.cycle, day: b.day, date: b.date, variable: !!b.variable } : { _for: 0, name: '', amount: '', cycle: 'once', day: 1, date: key(addDays(C.today, 7)), variable: false });
  h += '<div class="card" id="bf"><h2>' + (b ? '고정비 수정' : '+ 나갈 돈 추가') + '</h2>' +
    '<div class="fld"><label>이름</label><input type="text" id="bfName" value="' + esc(f.name) + '" placeholder="예: 친구 축의금, 오토바이 보험" oninput="st.billForm.name=this.value"></div>' +
    '<div class="fld"><label>금액 (원)</label><input type="number" inputmode="numeric" id="bfAmt" value="' + esc(f.amount) + '" oninput="st.billForm.amount=this.value"></div>' +
    '<div class="fld"><label>언제</label><div class="seg" style="margin:0">' + [['once', '한 번'], ['month', '매월'], ['week', '매주']].map(c => '<button class="' + (f.cycle === c[0] ? 'on' : '') + '" onclick="st.billForm.cycle=\'' + c[0] + '\';if(\'' + c[0] + '\'===\'week\'&&st.billForm.day>6)st.billForm.day=4;render()">' + c[1] + '</button>').join('') + '</div></div>';
  if (f.cycle === 'once') h += '<div class="fld"><label>날짜</label><input type="date" value="' + esc(f.date || key(C.today)) + '" onchange="st.billForm.date=this.value"></div>';
  else if (f.cycle === 'month') h += '<div class="fld"><label>매월 며칠</label><input type="number" inputmode="numeric" min="1" max="31" value="' + esc(f.day || 1) + '" oninput="st.billForm.day=Number(this.value)"></div>';
  else h += '<div class="fld"><label>무슨 요일</label><div class="wdsel">' + [0, 1, 2, 3, 4, 5, 6].map(d => '<button class="' + (f.day === d ? 'on' : '') + '" onclick="st.billForm.day=' + d + ';render()">' + WD[d] + '</button>').join('') + '</div></div>';
  if (f.cycle !== 'once') h += '<label class="row" style="gap:8px;font-size:14px;font-weight:700;margin:4px 0 8px"><input type="checkbox" ' + (f.variable ? 'checked' : '') + ' onchange="st.billForm.variable=this.checked"> 매달 금액이 달라요 (관리비처럼)</label>';
  h += '<div class="row" style="margin-top:6px"><button class="btn pri" style="flex:1" onclick="billSave()">' + (b ? '저장' : '추가') + '</button>' + (b ? '<button class="btn" onclick="billDel(' + b.id + ')" style="color:var(--bad)">삭제</button><button class="btn" onclick="st.billEdit=null;st.billForm=null;render()">취소</button>' : '') + '</div>' +
    '<div class="muted" style="font-size:12px;margin-top:8px">여기서 고치면 <b>앞으로 계속</b> 바뀌어요. 이번 한 번만 다르면 오늘 탭의 다가오는 고정비에서 그 항목을 눌러 주세요.<br>\'한 번\'은 일주일 뒤 몇만 원처럼 잊기 쉬운 돈이에요. 넣어 두면 D-day까지 근무일로 나눠서 목표에 들어가요.</div></div>';

  if (appInfo().share) return h;
  const s = M.settings;
  h += '<div class="sec">기준 금액</div><div class="card list" style="padding-top:4px;padding-bottom:4px">';
  const row = (k, t, d) => item(t, d, '<button class="btn" onclick="setNum(\'' + k + '\',\'' + t + '\')">' + num(s[k]) + '원</button>');
  h += row('living', '생활비 (근무일 하루 몫)', '근무한 날 정산이 들어올 때마다 이만큼씩 생활비 금고에 모아 두고 생필품·장보기에 써요. 휴무일엔 안 잡혀요. 자동으로 빠지지 않아요. 가끔 실제 잔액을 맞춰 주세요. 50만 원 넘게 쌓이면 나눠 옮기기를 권해요.');
  h += row('workSpend', '근무 중 지출 (하루)', '일하면서 ' + mgName() + '로 쓰는 돈 (김밥 한 줄 같은 거). 오늘 쓴 돈 막대의 기준이에요.');
  h += row('offBase', '휴무 용돈 (기본)', '휴무일마다 휴무 용돈 금고에 담아 두고 마음껏 쓰는 돈.');
  h += row('gearCap', '장비비 상한', '장비비가 이 금액까지 차면 그다음 흑자는 전부 저축으로 가요.');
  const MS = mSet(M), rowM = (k, t, d, u) => item(t, d, '<button class="btn" onclick="setNum(\'' + k + '\',\'' + t + '\',\'' + u + '\')">' + num(MS[k]) + u + '</button>');
  h += rowM('stableLine', '안정선 (하루 목표 바닥)', '필요한 돈이 이보다 적은 날도 이만큼은 목표로 잡고 남는 몫을 고정비 쿠션으로 쌓아요. 쿠션이 몰리는 고정비를 미리 막아 목표가 이 위로 잘 안 튀게 해요. 필요한 돈이 더 크면 깎지 않아요.', '원');
  h += rowM('emgDays', '비상 휴무 (한 달)', '날씨·컨디션·급한 일로 갑자기 쉴 수 있는 날. 미리 빼고 계산해서 쉬어도 목표가 튀지 않아요.', '일');
  h += rowM('emgSpend', '비상 휴무 날 쓰는 돈', '갑자기 쉰 날 쓸 돈. 휴무 용돈 금고에 같이 모아 둬요.', '원');
  h += rowM('cushionWork', '고정비 쿠션', '갑자기 이만큼 쉬어도 목표가 튀지 않게, 고정비 하루 몫 × 이 일수를 고정비 통장에 따로 묶어 둬요. 평소엔 고정비 내는 데 안 쓰고, 쉬어서 정산이 빈 만큼만 메운 뒤 보스를 넘겨 번 돈으로 다시 채워요. 쿠션이 다 차면 그다음부터 저축해요.', '일치');
  h += '</div>';
  return h;
}
/* 지인용 고정비: '냈어요' 체크만 (금고 없음) */
function shareBillBtns(C, b) {
  const o = C.P.occ.find(x => x.kind === 'bill' && x.id === b.id && !x.paid);
  const last = (C.M.paid || []).filter(p => p.bill === b.id).sort((x, y) => y.ts - x.ts)[0];
  return (o ? '<button class="btn pri" style="padding:8px 10px" onclick="if(confirm(\'' + esc(b.name) + ' ' + o.due + ' 회차를 냈나요?\')){A.moneyBillPaid(\'' + b.id + '\',\'' + o.due + '\',false);render()}">냈어요</button>' : '') +
    (last ? '<button class="btn" style="padding:8px 10px" onclick="if(confirm(\'' + last.due + ' 회차 냈어요를 취소할까요?\')){A.moneyBillUnpaid(\'' + b.id + '\',\'' + last.due + '\');render()}">취소</button>' : '');
}
function shareBillNote(C, b) {
  const meta = (C.M.settings.billMeta || {})[b.id] || {};
  if (b.cycle !== 'once' || meta.created || !meta.calcFrom) return '';
  return '<div class="muted" style="font-size:12px;margin:-4px 0 8px">등록일 미확인 · ' + dShort(parseKey(meta.calcFrom)) + '부터 목표에 나눠 넣는 중 <button class="btn" style="padding:4px 8px" onclick="billCreated(' + b.id + ')">시작일 직접 정하기</button></div>';
}
function billCreated(id) {
  const v = prompt('이 고정비를 언제부터 모으기 시작할까요? (예: 2026-12-01)', key(workDate(Date.now())));
  if (!v || !/^\d{4}-\d{2}-\d{2}$/.test(v.trim())) return;
  const meta = Object.assign({}, mSettings().billMeta || {});
  meta[id] = { created: v.trim() };
  setMoney({ billMeta: meta });
}
function billSave() {
  const f = st.billForm;
  const amount = Number(String(f.amount).replace(/[^0-9]/g, ''));
  if (!f.name.trim() || !amount) { alert('이름과 금액을 넣어 주세요'); return; }
  const o = { id: st.billEdit || 0, name: f.name.trim(), amount, cycle: f.cycle, day: f.cycle === 'once' ? null : Number(f.day) || 1, date: f.cycle === 'once' ? f.date : null };
  if (o.cycle === 'month') o.day = Math.min(31, Math.max(1, o.day));
  const cur = st.billEdit ? st.mc.M.bills.find(x => x.id === st.billEdit) : null;
  o.paused = cur ? cur.paused : false;
  o.variable = o.cycle !== 'once' && !!f.variable;
  const before = new Set(st.mc.M.bills.map(x => x.id));
  const r = A.moneyBillSave(JSON.stringify(o));
  if (!o.id) {
    // 새로 만든 고정비: 등록일 기록 (수정할 때는 안 바꿈)
    let nid = +r;
    if (!nid) try { nid = (JSON.parse(A.moneyState()).bills.find(x => !before.has(x.id)) || {}).id; } catch (e) {}
    if (nid) { const meta = Object.assign({}, mSettings().billMeta || {}); meta[nid] = { created: key(workDate(Date.now())) }; A.moneySettings(JSON.stringify({ billMeta: meta })); }
  }
  st.billEdit = null; st.billForm = null; render();
}
function billDel(id) { if (confirm('이 고정비를 지울까요?')) { A.moneyBillDelete(String(id)); st.billEdit = null; st.billForm = null; render(); } }
function setNum(k, t, u) {
  const cur = st.mc.M.settings[k] != null ? st.mc.M.settings[k] : (mSet(st.mc.M)[k] != null ? mSet(st.mc.M)[k] : '');
  const v = prompt(t + ' (' + (u || '원') + ')', String(cur));
  if (v == null) return;
  const n = Number(String(v).replace(/[^0-9]/g, ''));
  if (n >= 0 && String(v).trim() !== '') { const o = {}; o[k] = n; A.moneySettings(JSON.stringify(o)); render(); }
}
function setSteps() {
  const s = st.mc.M.settings;
  const v = prompt('단계 금액을 쉼표로 (예: 5000,10000,15000,20000,30000)', (s.saveSteps || []).join(','));
  if (v == null) return;
  const arr = v.split(/[,\s]+/).map(x => Number(x.replace(/[^0-9]/g, ''))).filter(x => x > 0);
  const up = Number(prompt('몇 일 연속 성공하면 단계를 올릴까요?', String(s.streakUp || 5)));
  if (arr.length) { A.moneySettings(JSON.stringify({ saveSteps: arr, streakUp: up > 0 ? up : 5 })); render(); }
}

function moneyHist(C) {
  const { M } = C;
  const mode = st.histMode || 'week';
  const today = C.today;
  const from = mode === 'week' ? dayFrom(wkStart(today)) : mode === 'month' ? dayFrom(new Date(today.getFullYear(), today.getMonth(), 1)) : dayFrom(today);
  const sp = spendBy(M, from, dayFrom(today) + DAY);
  let h = '<div class="seg">' + [['today', '오늘'], ['week', '이번 주'], ['month', '이번 달']].map(m => '<button class="' + (mode === m[0] ? 'on' : '') + '" onclick="st.histMode=\'' + m[0] + '\';render()">' + m[1] + '</button>').join('') + '</div>';
  h += '<div class="card"><div class="row between"><h2 style="margin:0">💸 돈 새는 곳</h2><b>' + num(sp.total) + '원</b></div><div class="muted" style="font-size:12px;margin:4px 0 8px">' + mgName() + '에서 나간 지출만 (금고로 옮긴 돈·고정비 제외)</div>';
  const max = sp.list.length ? sp.list[0][1] : 1;
  for (const [c, v] of sp.list) h += '<div class="catbar"><span class="nm">' + esc(c) + '</span><span class="tr"><i style="width:' + (v / max * 100).toFixed(0) + '%"></i></span><span class="v">' + num(v) + '원</span></div>';
  if (!sp.list.length) h += '<div class="empty">아직 지출 기록이 없어요</div>';
  h += '</div>';
  const list = M.txs.filter(t => t.ts >= from).slice(0, 60);
  h += '<div class="card"><h2>거래 내역</h2>';
  for (const t of list) h += txRow(t, M);
  if (!list.length) h += '<div class="empty">' + mgName() + ' 알림이 오면 여기 쌓여요</div>';
  h += '</div>';
  const logs = M.potLog.slice(0, 25);
  h += '<div class="card"><h2>금고 기록</h2>';
  for (const l of logs) {
    const pt = POTS[l.pot] || { icon: '•', app: l.pot };
    h += '<div class="mrow"><div class="mic">' + pt.icon + '</div><div style="flex:1;min-width:0"><div class="t">' + esc(l.note || pt.app) + '</div><div class="s">' + pt.app + ' · ' + mWhen(l.ts) + '</div></div><div class="mamt" style="color:' + (l.amount > 0 ? 'var(--ok)' : 'var(--bad)') + '">' + (l.amount > 0 ? '+' : '') + num(l.amount) + '</div>' +
      (l.tx == null && /직접|저축 퀘스트|잔액 맞춤/.test(l.note) ? '<button class="btn" style="padding:6px 9px" onclick="if(confirm(\'이 기록을 지울까요?\')){A.moneyPotLogDelete(\'' + l.id + '\');render()}">✕</button>' : '') + '</div>';
  }
  if (!logs.length) h += '<div class="empty">아직 없어요</div>';
  h += '</div>';
  h += '<div class="card list" style="padding-top:4px;padding-bottom:4px">' + item('잔액 점검', '금고 4개의 실제 잔액을 넣어 앱 기록과 맞춰요. 일요일마다 자동으로 떠요.', '<button class="btn" onclick="st.checkOpen=true;st.moneyView=\'today\';render();window.scrollTo(0,0)">열기</button>') + item('알림 직접 넣기', '알림을 놓쳤으면 ' + mgName() + ' 알림 문구를 붙여 넣어 기록해요.', '<button class="btn" onclick="manualIngest()">넣기</button>') + '</div>';
  return h;
}
function manualIngest() {
  const v = prompt('알림 문구 붙여넣기\n예: [출금] 5,900원 9003-****-5 잔액 33,359원 11/28 23:56 씨유서초청동점', '');
  if (!v) return;
  const r = A.moneyIngest(v);
  alert(r === 'ok' ? '기록했어요' : r === 'dup' ? '이미 있는 거래예요' : '형식을 못 읽었어요');
  render();
}

/* ---------- 저축: 파킹통장 → 현금 봉투, 비상금·위시, 장비비 ---------- */
const SAVE_MARKS = [100000, 300000, 500000, 1000000, 1500000, 2000000, 3000000, 5000000];
const EMG_GOAL1 = 1000000, EMG_GOAL = 5250000, WISH_RATE = 0.2, WISH_WAIT = 7 * DAY, WISH_ADV = 50000;
function saveStats(M) {
  const log = (M.saveLog || []).slice().sort((a, b) => a.ts - b.ts);
  let earned = 0, streak = 0, best = 0, days = 0;
  for (const x of log) {
    if (x.k === 'spent') continue;
    if (x.ok) { earned += x.a; streak++; days++; best = Math.max(best, streak); }
    else streak = 0;
  }
  const pots = M.pots || {};
  const parkSave = Math.max(0, (pots.park || 0) - (pots.pkgear || 0)), atmSave = Math.max(0, (pots.atm || 0) - (pots.atmgear || 0));
  const now = parkSave + (pots.cash || 0) + atmSave;
  const gearNow = (pots.pkgear || 0) + (pots.gear || 0) + (pots.atmgear || 0);
  const W = M.wish || {};
  // 비상금 몫보다 더 꺼내 쓴 돈은 위시 몫에서 빠짐 (남은 돈과 맞게)
  const emgShare = Math.round(earned * (1 - WISH_RATE)), emgOver = Math.max(0, (M.emgSpent || 0) - emgShare);
  const wishBal = Math.round(earned * WISH_RATE) - (W.spent || 0) - emgOver;
  const emg = Math.max(0, emgShare - (M.emgSpent || 0));
  // 최근 7일 하루 평균 위시 적립
  const wk = log.filter(x => x.ok && x.k !== 'spent' && Date.now() - x.ts <= 7 * DAY).reduce((a, x) => a + x.a, 0);
  const next = SAVE_MARKS.find(v => v > earned) || (Math.floor(earned / 1000000) + 1) * 1000000;
  const prev = SAVE_MARKS.filter(v => v <= earned).pop() || 0;
  return { log, earned, total: earned, now, parkSave, atmSave, cash: pots.cash || 0, gearNow, wishBal, emg, wishDaily: wk * WISH_RATE / 7, streak, best, days, next, prev, W };
}
function stableState(C) {
  const M = C.M, M2 = Object.assign({}, M, { pots: Object.assign({}, M.pots) });
  for (const m of C.pending) M2.pots[m.pot] = (M2.pots[m.pot] || 0) + m.amount;
  return { boss: bossOf(M2, mPlan(M2, C.today)), filling: false, gap: 0 };
}
function saveCelebrate(C) {
  const sv = C.pending.filter(m => m.save);
  let h = '';
  if (sv.length) {
    const S = saveStats(C.M);
    for (const m of sv) {
      const pl = (C.M.plans || []).find(p => p.tx === m.tx), mv = pl ? pl.moves[m.i] : {};
      const g = mv.gear || 0, sa = m.amount - g;
      const mark = SAVE_MARKS.find(v => S.earned < v && S.earned + sa >= v);
      h += '<div class="card game"><div style="position:relative;z-index:1"><div style="font-size:13px;opacity:.85">🎉 축하해요, 마스터!</div>' +
        '<div style="font-size:22px;font-weight:900;margin-top:4px">오늘은 ' + num(sa) + '원을 저축할 수 있어요</div>' +
        '<div style="font-size:12px;opacity:.8;margin-top:6px;line-height:1.6">쓸 거 다 쓰고 보스를 넘겨 번 돈이에요.<br>' +
        '<b>' + (C.M.settings.saveMode === 'park' ? '파킹통장(' + esc(C.M.settings.parkName || '') + ')' : esc(POTS.cash.app)) + '(으)로 ' + num(m.amount) + '원</b>을 보내 주세요' + (g ? ' (저축 ' + num(sa) + ' + 🧰 장비비 ' + num(g) + ')' : '') + '. 보내면 알림으로 자동 체크돼요.</div>' +
        (S.streak ? '<div style="margin-top:8px;font-weight:800">🔥 ' + S.streak + '번 연속 저축 중 → 이번이 ' + (S.streak + 1) + '번째!</div>' : '<div style="margin-top:8px;font-weight:800">🔥 오늘부터 연속 저축 시작!</div>') +
        (mark ? '<div style="margin-top:4px;font-weight:800">🏅 이번에 넣으면 모은 돈 ' + num(mark) + '원 돌파예요!</div>' : '') +
        '<div class="row" style="margin-top:12px"><button class="btn pri" style="flex:1" onclick="moveDone(' + m.tx + ',' + m.i + ')">✅ 보냈어요</button><button class="btn" onclick="saveSkip(' + m.tx + ',' + m.i + ',' + m.amount + ')">나중에</button></div></div></div>';
    }
  }
  h += atmCard(C);
  return h;
}
/** 파킹에서 꺼냈는데 아직 현금 인출이 안 잡힘 */
function atmCard(C) {
  const M = C.M, atm = (M.pots && M.pots.atm) || 0;
  if (atm < 1000) return '';
  const last = M.txs.filter(t => t.target === 'parkout').sort((a, b) => b.ts - a.ts)[0];
  const old = last ? Date.now() - last.ts : 0;
  return '<div class="card update"><b>🏧 현금으로 뽑을 돈 ' + num(atm) + '원</b>' +
    '<div class="muted" style="font-size:12px;margin-top:4px;line-height:1.6">' + (old > 3 * H ? '파킹통장에서 꺼낸 지 ' + Math.floor(old / H) + '시간이 지났어요. 아직 현금으로 안 뽑으셨어요?' : '파킹통장에서 꺼낸 돈이에요. ATM에서 뽑으면 알림으로 봉투에 자동으로 넣어 드려요.') + '</div>' +
    (old > 3 * H ? '<div class="row" style="margin-top:10px"><button class="btn pri" style="flex:1" onclick="if(A.moneyAtmDone){A.moneyAtmDone(\'' + atm + '\');render()}">💵 뽑아서 봉투에 넣었어요</button><button class="btn" onclick="if(confirm(\'파킹에서 꺼낸 ' + num(atm) + '원을 다른 데 쓰셨어요? 비상금에서 쓴 걸로 기록돼요.\')&&A.moneyAtmSpent){A.moneyAtmSpent();render()}">다른 데 썼어요</button></div>' : '') + '</div>';
}
function saveSkip(tx, i, amt) {
  if (!confirm('이번 ' + num(amt) + '원 저축을 건너뛸까요?\n연속 저축이 끊기고, 이 돈은 ' + mgName() + '에 그대로 남아요.')) return;
  if (A.moneyMoveSkip) A.moneyMoveSkip(String(tx), String(i));
  render();
}
function wishSave(W) { if (A.moneySetWish) A.moneySetWish(JSON.stringify(W)); st.mc = null; }
function wishAdd() {
  const name = prompt('사고 싶은 것 (예: 에어프라이어 20L)'); if (!name) return;
  const price = Math.round(Number(String(prompt('가격 (원)', '') || '').replace(/[^0-9]/g, '')));
  if (!price) return;
  const W = Object.assign({ items: [], spent: 0 }, st.mc.M.wish || {}); W.items = (W.items || []).concat([{ id: Date.now(), name: name.slice(0, 30), price, ts: Date.now() }]);
  wishSave(W); render();
}
function wishBuy(id, adv) {
  const M = st.mc.M, W = Object.assign({ items: [], spent: 0 }, M.wish || {}), it = (W.items || []).find(x => x.id === id); if (!it) return;
  const S = saveStats(M), mk = key(new Date()).slice(0, 7);
  if (adv && !confirm('위시 몫 ' + num(Math.max(0, S.wishBal)) + '원 + 앞당기기 ' + num(it.price - Math.max(0, S.wishBal)) + '원으로 살까요?\n앞당긴 돈은 다음 위시 몫에서 자동으로 갚아져요. 이번 달 앞당기기는 이걸로 끝이에요.')) return;
  if (!adv && !confirm(it.name + ' ' + num(it.price) + '원, 위시 몫으로 샀어요?')) return;
  W.spent = (W.spent || 0) + it.price; it.bought = Date.now(); if (adv) W.adv = mk;
  wishSave(W);
  if (confirm('저축 봉투 현금으로 바로 냈어요?\n(통장에 넣어서 결제했으면 \'취소\' → 그 입금을 "🎁 위시 몫에서 꺼냄"으로 골라 주세요)') && A.moneyEnvSpend) A.moneyEnvSpend('cash', String(it.price), '위시: ' + it.name);
  render();
}
function wishDel(id) {
  const W = Object.assign({ items: [] }, st.mc.M.wish || {}); W.items = (W.items || []).filter(x => x.id !== id); wishSave(W); render();
}
function gearSpend() {
  const v = Math.round(Number(String(prompt('장비 봉투 현금으로 쓴 금액 (원)', '') || '').replace(/[^0-9]/g, ''))); if (!v) return;
  const n = prompt('뭘 샀어요? (예: 겨울 토시)', '') || '장비';
  if (A.moneyEnvSpend) A.moneyEnvSpend('gear', String(v), '장비: ' + n); st.mc = null; render();
}
function saveCard(C) {
  const M = C.M, S = saveStats(M), stb = stableState(C);
  // 게이지는 '지금 모인 돈' 기준(꺼내 쓰면 바로 줄어듦). 누적·연속 기록은 글자로 따로 보여 줌
  const nNext = SAVE_MARKS.find(v => v > S.now) || (Math.floor(S.now / 1000000) + 1) * 1000000;
  const nPrev = SAVE_MARKS.filter(v => v <= S.now).pop() || 0;
  const p = Math.min(100, (S.now - nPrev) / Math.max(1, nNext - nPrev) * 100);
  let h = '<div class="card"><div class="row between"><h2 style="margin:0">💵 저축</h2><span class="reward">🔥 연속 ' + S.streak + '번</span></div>' +
    '<div style="font-size:28px;font-weight:900;margin-top:6px">' + num(S.now) + '원 <small style="font-size:13px;font-weight:600;opacity:.6">지금 모인 돈</small></div>' +
    '<div class="muted" style="font-size:12px">' + (M.settings.saveMode === 'park' ? '🅿️ 파킹통장 ' + num(S.parkSave) + ' · 💵 봉투 ' + num(S.cash) : '💵 ' + esc(POTS.cash.app) + ' ' + num(S.cash)) + (S.atmSave ? ' · 🏧 인출 대기 ' + num(S.atmSave) : '') + '</div>' +
    '<div class="mbar"><i class="goal" style="width:' + p.toFixed(0) + '%"></i></div>' +
    '<div class="muted" style="font-size:12px;margin-top:6px">다음 목표 ' + num(nNext) + '원까지 ' + num(Math.max(0, nNext - S.now)) + '원 · 지금까지 저축한 돈(누적) ' + num(S.earned) + '원 · 저축한 날 ' + S.days + '번 · 최고 연속 ' + S.best + '번</div>';
  // 비상금
  const eg = S.emg < EMG_GOAL1 ? EMG_GOAL1 : EMG_GOAL, ep = Math.min(100, S.emg / eg * 100);
  h += '<div style="margin-top:12px"><div class="row between"><b style="font-size:14px">🛡️ 비상금 (80%)</b><b style="font-size:14px">' + num(S.emg) + ' / ' + num(eg) + '원</b></div><div class="mbar"><i class="goal" style="width:' + ep.toFixed(0) + '%"></i></div>' +
    '<div class="muted" style="font-size:11px;margin-top:4px">' + (S.emg < EMG_GOAL1 ? '1차 목표 100만 원 (흔한 비상사태 대비) → 최종 525만 원 (3개월치)' : S.emg < EMG_GOAL ? '1차 목표 달성! 최종 525만 원 (3개월치)까지' : '3개월치 완성! 🎉') + ' · 일을 못 함, 바이크 고장·사고, 병원비, 급한 이사만</div></div>';
  h += '<div class="muted" style="font-size:12px;margin-top:10px;color:var(--ok);font-weight:700">✅ 보스를 넘겨 번 돈은 다음 날 저축으로 안내해 드려요.</div>';
  const recent = S.log.slice(-5).reverse();
  if (recent.length) h += '<div style="margin-top:10px">' + recent.map(x => '<div class="row between" style="padding:3px 0"><span class="muted" style="font-size:13px">' + (parseKey(x.d).getMonth() + 1) + '/' + parseKey(x.d).getDate() + (x.k === 'spent' ? ' 꺼내 씀' : x.ok ? ' 저축' : ' 건너뜀') + '</span><b style="font-size:13px;color:' + (x.ok ? 'var(--ok)' : 'var(--mut, #999)') + '">' + (x.ok ? '+' + num(x.a) : num(Math.abs(x.a))) + '원' + (x.g > 0 ? ' <small style="opacity:.6">+장비 ' + num(x.g) + '</small>' : '') + '</b></div>').join('') + '</div>';
  h += '</div>';
  // 위시리스트
  const W = S.W, items = (W.items || []).filter(x => !x.bought), mk = key(new Date()).slice(0, 7), advOk = W.adv !== mk;
  h += '<div class="card"><div class="row between"><h2 style="margin:0">🎁 위시리스트</h2><b style="font-size:14px;color:' + (S.wishBal < 0 ? '#FF8A8A' : 'inherit') + '">위시 몫 ' + (S.wishBal < 0 ? '−' : '') + num(Math.abs(S.wishBal)) + '원</b></div>' +
    '<div class="muted" style="font-size:12px;margin-top:4px">저축의 20%가 위시 몫으로 쌓여요. 적은 지 7일 지나도 갖고 싶으면 살 수 있어요.' + (advOk ? ' 이번 달 앞당기기(5만 원) 남아 있어요.' : ' 이번 달 앞당기기는 썼어요.') + '</div>';
  for (const it of items) {
    const waited = Date.now() - it.ts, wl = Math.max(0, Math.ceil((WISH_WAIT - waited) / DAY));
    const have = Math.max(0, S.wishBal), pc = Math.min(100, have / it.price * 100), need = Math.max(0, it.price - have);
    const eta = need <= 0 ? 0 : (S.wishDaily > 0 ? Math.ceil(need / S.wishDaily) : null);
    const canBuy = wl === 0 && need === 0, canAdv = wl === 0 && need > 0 && need <= WISH_ADV && advOk;
    h += '<div style="margin-top:12px"><div class="row between"><b style="font-size:14px">' + esc(it.name) + '</b><b style="font-size:14px">' + num(it.price) + '원</b></div>' +
      '<div class="mbar"><i class="goal" style="width:' + pc.toFixed(0) + '%"></i></div>' +
      '<div class="muted" style="font-size:12px;margin-top:4px">' + num(have) + ' / ' + num(it.price) + '원 · ' + (need > 0 ? (eta != null ? '약 ' + eta + '일 남음' : '저축이 쌓이면 남은 날짜가 보여요') : '모였어요!') + ' · ' + (wl > 0 ? '⏳ 대기 ' + wl + '일 남음' : '⏳ 7일 대기 통과 ✅') + '</div>' +
      '<div class="row" style="margin-top:6px;gap:6px">' + (canBuy ? '<button class="btn pri" style="flex:1" onclick="wishBuy(' + it.id + ',false)">🎁 샀어요</button>' : '') + (canAdv ? '<button class="btn pri" style="flex:1" onclick="wishBuy(' + it.id + ',true)">⏩ 앞당겨서 사기</button>' : '') + '<button class="btn" onclick="if(confirm(\'' + esc(it.name).replace(/'/g, '') + ' 위시를 지울까요?\'))wishDel(' + it.id + ')">지우기</button></div></div>';
  }
  h += '<button class="btn" style="width:100%;margin-top:12px" onclick="wishAdd()">＋ 사고 싶은 것 적기</button></div>';
  // 장비비
  const cap = M.settings.gearCap || 300000, gp = Math.min(100, S.gearNow / cap * 100);
  h += '<div class="card"><div class="row between"><h2 style="margin:0">🧰 장비비</h2><b style="font-size:14px">' + num(S.gearNow) + ' / ' + num(cap) + '원</b></div><div class="mbar"><i class="goal" style="width:' + gp.toFixed(0) + '%"></i></div>' +
    '<div class="muted" style="font-size:12px;margin-top:6px">' + (M.settings.saveMode === 'park' ? '🅿️ 파킹 ' + num((M.pots.pkgear) || 0) + ' · 🧰 봉투 ' + num((M.pots.gear) || 0) : '💵 ' + esc(POTS.cash.app) + ' 안에 함께 있어요') + ' · 흑자 나는 날 5천 원 + 자투리씩, ' + num(cap) + '원이 차면 멈추고 전부 저축으로 가요. 일하는 데 쓰는 장비와 바이크 소모품만!</div>' +
    '<button class="btn" style="width:100%;margin-top:10px" onclick="gearSpend()">🧰 장비 봉투 현금으로 샀어요</button></div>';
  return h;
}
/** 모험 탭: 보스 조작 (스프린트·약한 날 모드) */
function bossCtl(C) {
  if (!C.work || C.timeT) return ''; // 시간 목표에는 스프린트·약한 날(금액) 조작이 없음
  const g = C.gross, killed = g >= C.bossEff;
  const btns = (!killed ? '<button class="btn" style="flex:1" onclick="startSprint()">⏱ 30분 스프린트</button>' : '') +
    (C.weak ? '<button class="btn" style="flex:1" onclick="toggleWeak();render()">약한 날 모드 끄기</button>' : (!killed && C.essG < C.bossG && C.weakUsed < 2 ? '<button class="btn" style="flex:1" onclick="if(confirm(\'오늘은 필수선 ' + num(C.essG) + '원만 목표로 할까요? (한 주 2번까지, 이번 주 ' + C.weakUsed + '번 사용)\')){toggleWeak();render()}">🛡️ 약한 날 모드</button>' : ''));
  let h = '';
  if (C.sprint) h += (g - C.sprint.base >= C.sprint.target ? '<div style="font-weight:800;color:var(--ok)">✅ 스프린트 성공! +2,000 XP (' + num(g - C.sprint.base) + '원)</div>' : '<div class="warn" style="font-weight:800">⏱ 스프린트 진행 중 · ' + num(Math.max(0, g - C.sprint.base)) + ' / ' + num(C.sprint.target) + '원</div>');
  if (C.bind && !C.weak) { const bd = parseKey(C.bind.due); h += '<div class="muted" style="font-size:12px;margin-top:6px;line-height:1.6">📐 계산 근거: <b>' + (bd.getMonth() + 1) + '/' + bd.getDate() + ' ' + esc(C.bind.name) + ' 등</b>까지 더 필요한 고정비 ' + num(Math.round(C.bind.need / 1000) * 1000) + '원 ÷ 그 전 근무일 ' + C.bind.wd + '일' + (C.bind.wdE != null && C.bind.wdE !== C.bind.wd ? '(비상 휴무 한 달 ' + mSet(C.M).emgDays + '일을 빼고 ' + C.bind.wdE + '일로 셈)' : '') + ' + 생활비·휴무 용돈 + 근무비. 앞으로 60일 중 가장 빠듯한 마감 기준이라, 보스만큼 벌면 이 금액이 그대로 이어지고 마감을 넘기면 내려가요.' + (C.P.over > 0 ? ' 가까운 고정비가 몰려서 안정선 ' + num(mSet(C.M).stableLine) + '원보다 ' + num(Math.ceil(C.P.over / 1000) * 1000) + '원 높아요. 쿠션이 쌓이면 이런 날이 줄어요.' : ' 안정선 ' + num(mSet(C.M).stableLine) + '원까지 남는 몫은 고정비 쿠션으로 쌓아 나중에 몰리는 고정비를 미리 막아요.') + '</div>'; }
  if (C.weak) h += '<div class="muted" style="font-size:12px;margin-top:4px">🛡️ 약한 날 모드: 오늘 목표는 필수선 ' + num(C.essG) + '원이에요.</div>';
  if (C.bossRaw != null && !C.weak) h += unsettledLine(C, 6);
  if (!btns && !h) return '';
  return '<div class="card">' + h + (btns ? '<div class="row" style="margin-top:' + (h ? 10 : 0) + 'px">' + btns + '</div>' : '') + '</div>';
}
/** 홈 화면 요약 카드 */
function moneyHomeCard() {
  if (!A.moneyState) return '';
  let C;
  try { C = moneyCtx(); st.mc = C; } catch (e) { return ''; }
  const next = C.P.occ.find(o => o.kind === 'bill' && !o.paid && o.i >= 0);
  const B = C.bossEff, G = C.goalEff, g = C.gross;
  if (C.timeT) {
    const T = tmState();
    return '<div class="card" onclick="setTab(\'money\')" style="cursor:pointer"><div class="row between"><h2 style="margin:0">🗼 오늘의 목표 ' + tmDur(T.target || C.timeT) + '</h2><span class="reward">' + C.rank.icon + ' ' + C.rank.name + ' · 🔥' + C.rank.streak + '</span></div>' + (T.target ? timeBar(T) : '') +
      (appInfo().share ? '' : '<div class="grid two" style="margin-top:10px">' + stat('써도 되는 돈', C.free == null ? '-' : won(C.free)) + stat(next ? esc(next.name) + ' ' + ddText(next) : '다음 고정비', next ? won(next.amount) : '-', next ? (next.short ? num(next.short) + '원 모자람' : '다 모임') : '') + '</div>') + '</div>';
  }
  if (C.countT) {
    // 건수 모드: 화면은 건수 보스 (금액 보스 계산은 안에서 계속 돎)
    const T = C.countT, n = C.n;
    return '<div class="card" onclick="setTab(\'money\')" style="cursor:pointer"><h2 style="margin:0">⚔️ 오늘의 보스 ' + T + '건</h2>' +
      '<div class="mbar"><i class="' + (n >= T ? 'goal' : '') + '" style="width:' + Math.min(100, n / T * 100).toFixed(1) + '%"></i></div><div class="muted" style="font-size:12px;margin-top:6px">' +
      (n >= T ? '처치! 오늘 ' + n + '건' : '보스까지 ' + (T - n) + '건 · 지금 ' + n + '건' + countEta(C)) + '</div>' +
      (appInfo().share ? '' : '<div class="grid two" style="margin-top:10px">' + stat('써도 되는 돈', C.free == null ? '-' : won(C.free)) + stat(next ? esc(next.name) + ' ' + ddText(next) : '다음 고정비', next ? won(next.amount) : '-', next ? (next.short ? num(next.short) + '원 모자람' : '다 모임') : '') + '</div>') + '</div>';
  }
  let h = '<div class="card" onclick="setTab(\'money\')" style="cursor:pointer"><div class="row between"><h2 style="margin:0">' + (C.work ? '⚔️ 오늘의 보스 ' + num(B) + '원' + (C.weak ? ' (약한 날)' : '') : '🌙 오늘은 휴무') + '</h2><span class="reward">' + C.rank.icon + ' ' + C.rank.name + ' · 🔥' + C.rank.streak + '</span></div>';
  if (C.work) {
    const p = Math.min(100, g / Math.max(1, G) * 100), mark = B / Math.max(1, G) * 100;
    const ph = g >= B ? 0 : Math.min(3, Math.floor(g * 3 / Math.max(1, B)) + 1);
    h += '<div class="mbar"><i class="' + (g >= B ? 'goal' : '') + '" style="width:' + p.toFixed(1) + '%"></i><b style="left:' + mark.toFixed(1) + '%"></b></div><div class="muted" style="font-size:12px;margin-top:6px">지금 ' + num(g) + '원 · ' +
      (g >= G && G > B ? '🔥 버닝 타임! 추가 수익 +' + num(g - G) + '원' : g >= B ? (appInfo().share ? '처치! 보너스 +' : '처치! 내일 저축 예정 약 +') + num(g - B) + '원' : ph + '페이즈 · 처치까지 ' + num(B - g) + '원') + '</div>' + (C.weak ? '' : unsettledLine(C));
  }
  if (appInfo().share) return h + '<div class="muted" style="font-size:12px;margin-top:8px">다음 고정비: ' + (next ? esc(next.name) + ' ' + ddText(next) + ' · ' + won(next.amount) : '없음') + '</div></div>';
  h += '<div class="grid two" style="margin-top:10px">' + stat('써도 되는 돈', C.free == null ? '-' : won(C.free)) +
    stat(next ? esc(next.name) + ' ' + ddText(next) : '다음 고정비', next ? won(next.amount) : '-', next ? (next.short ? num(next.short) + '원 모자람' : '다 모임') : '') + '</div>';
  const svp = C.pending.filter(m => m.save);
  if (svp.length) h += '<div style="margin-top:8px;font-weight:800;color:var(--ok)">🎉 오늘 현금 ' + num(svp.reduce((x, m) => x + m.amount, 0)) + '원 저축할 수 있어요! 눌러서 확인 ›</div>';
  const pn = C.pending.filter(m => !m.save).length;
  if (pn || C.ask.length) h += '<div class="warn" style="margin-top:8px;font-weight:700">' + [pn ? '나눠 담을 돈 ' + pn + '건' : '', C.ask.length ? '확인 필요 ' + C.ask.length + '건' : ''].filter(Boolean).join(' · ') + '</div>';
  return h + '</div>';
}

