/* ================= 브라우저 미리보기용 가짜 데이터 ================= */
function mockAtlas() {
  if (window._mockAtlas) return window._mockAtlas;
  const a = JSON.parse(window._atlasStr || '{"dongs":[],"grid":[],"rows":0,"cols":0}'); let seed = 3; const r = () => { seed = (seed * 9301 + 49297) % 233280; return seed / 233280; };
  const now = Date.now(), cells = [];
  for (let i = 0; i < a.rows; i++) for (let j = 0; j < a.cols; j++) { const dr = i - 45, dc = j - 50; if (dr * dr + dc * dc < 260 && r() < 0.7) cells.push([i * a.cols + j, Math.floor(r() * 9) + 1, now - r() * 50 * 864e5, Math.floor(r() * 4)]); }
  const dongs = a.dongs.map((d, i) => { const vis = Math.floor(d.cells * r() * 0.8), n = Math.floor(r() * 40), ms = n * (25 + r() * 15) * 6e4, fare = n * (3800 + r() * 2500); const b = [n, fare, n, ms, 9000]; return { i, name: d.name, gu: d.gu, cells: d.cells, visited: vis, pct: Math.min(100, vis / (d.cells * d.target) * 100), bases: Math.floor(vis / 8), last: now - r() * 40 * 864e5, drops: Math.floor(n * 1.1), bands: { all: b, lunch: b.map(x => x / 4), dinner: b.map(x => x / 2), night: b.map(x => x / 4), late: [0, 0, 0, 0, 0] }, dwell: (() => { const w = [n * 14 * 6e4, fare, n, n, 9000]; return { all: w, lunch: w.map(x => x / 4), dinner: w.map(x => x / 2), night: w.map(x => x / 4), late: [0, 0, 0, 0, 0] }; })(), offers: (() => { const o = n ? [['서초동', n, 3, 1, 0], ['반포동', 0, Math.ceil(n / 3), 0, 1], ['방배동', 1, Math.ceil(n / 4), 0, 1], ['#ex', 0, 2, 0, 2], ['우면동', 0, 2, 1, 1], ['#unk', 1, 0, 0, 3], ['양재동', 2, 0, 0, 0], ['잠원동', 0, 1, 0, 1]] : []; return { all: o, lunch: o.slice(0, 3), dinner: o, night: o.slice(0, 2), late: [] }; })() }; });
  const names = ['양재동김밥', '교촌치킨 역삼점', '본죽 도곡점', '버거킹 강남역점', 'BBQ 대치점', '홍콩반점 역삼점', '이름 없음 1'];
  const stores = names.map((n, i) => ({ id: i + 1, name: n, visits: [34, 12, 7, 4, 3, 2, 1][i], first: now - (60 - i * 5) * 864e5, last: now - i * 864e5, dong: a.dongs[i] ? a.dongs[i].name : null, trips: 10, fareSum: 52000 - i * 5000, fareN: 10, fareMax: 8000 - i * 300, wait: (3 + i) * 60000 }));
  const day = { day: new Date(new Date().getFullYear(), new Date().getMonth(), new Date().getDate() - 3, 6).getTime(), value: 214000, income: 214000, count: 41, work: 8.2 * 36e5 };
  const records = { longest: { ts: now - 5e8, fare: 7200, dist: 6800, store: '교촌치킨 역삼점', ms: 2.1e6 }, topFare: { ts: now - 3e8, fare: 9800, dist: 4100, store: 'BBQ 대치점', ms: 1.8e6 }, fastest: { ts: now - 2e8, fare: 3500, dist: 900, store: '양재동김밥', ms: 7.5e5 }, bestIncome: day, bestCount: Object.assign({}, day, { value: 41 }), bestHourly: Object.assign({}, day, { value: 26100 }), mostStores: Object.assign({}, day, { value: 23 }), longestShift: Object.assign({}, day, { value: 9.5 * 36e5 }) };
  const st4 = { explorer: { value: 412, level: 6, next: 500, prev: 370 }, veteran: { value: 23, level: 7, next: 28, prev: 21 }, merchant: { value: 3120000, level: 6, next: 3400000, prev: 2400000 }, adventurer: { value: 214, level: 6, next: 280, prev: 210 } };
  const ms = [['가게 10곳 등록', 1, 1], ['가게 30곳 등록', 1, 0], ['동네 1곳 탐험 완료', 1, 1], ['배달 100건 완료', 1, 1], ['배달 300건 완료', 0, 0]].map(x => ({ title: x[0], done: !!x[2], value: 42, goal: 100 }));
  return (window._mockAtlas = { map: JSON.stringify({ cells, now }), regions: JSON.stringify({ dongs, now, zone: '배민 강남A' }), stores: JSON.stringify(stores), records: JSON.stringify(records), profile: JSON.stringify({ stats: st4, bonus: { explore: 38200, adventure: 9000, safety: 2400, achieve: 30000, total: 79600, today: 4300, cap: 12000, milestones: ms } }) });
}
/* 가계부 미리보기용 (실제 앱에서는 Money.kt 가 처리) */
function mockMoney() {
  const now = Date.now(), dk = ts => key(workDate(ts));
  const M = window._mm || (window._mm = {
    settings: { living: 20000, workSpend: 20000, offBase: 30000, offBonus: 50000, offWeekdays: [1], stable: 110000, gearCap: 300000, potApps: { fixed: '카카오페이', living: '네이버페이', off: '당근페이', cash: '현금' }, bankName: '새마을금고', saveMode: 'park', parkName: '더드림박스', setupDone: true, potOff: [], extraPots: [] },
    start: key(addDays(workDate(now), -6)),
    bills: [[1, '월세', 450000, 'month', 10], [2, '통신비', 55000, 'month', 15], [3, '관리비', 90000, 'month', 25], [4, '보험', 40000, 'month', 26], [5, '바이크 렌트', 120000, 'week', 4], [6, '구독', 13900, 'month', 3, true]].map(b => ({ id: b[0], name: b[1], amount: b[2], cycle: b[3], day: b[4], date: null, paused: !!b[5] })),
    paid: [], off: {}, overs: [], loans: [], lastCheck: '', sprint: {},
    bossLog: (() => { const o = {}; [[-5, 140000, 152000], [-4, 135000, 160000], [-3, 150000, 151000], [-2, 145000, 120000], [-1, 140000, 141000]].forEach(x => { o[key(addDays(workDate(now), x[0]))] = { g: x[1], G: x[1] + 5000, e: 100000, w: false, gross: x[2] }; }); return o; })(),
    txs: [
      { id: 3, ts: now - 2 * H, kind: 'out', amount: 5900, balance: 33359, party: '씨유서초청동점', target: 'cat:편의점', status: 'auto' },
      { id: 2, ts: now - 5 * H, kind: 'out', amount: 12000, balance: 39259, party: '카카오페이', target: 'cat:기타', status: 'ask' },
      { id: 1, ts: now - 9 * H, kind: 'in', amount: 98500, balance: 51259, party: '디비 익일', target: 'income', status: 'auto' },
      { id: 4, ts: now - 1 * H, kind: 'in', amount: 100000, balance: 133359, party: '김민수', target: 'in:free', status: 'ask' }
    ],
    potLog: [{ id: 1, ts: now - 30 * H, pot: 'fixed', amount: 60000, note: '' + mgName() + '에서 옮김', tx: null }, { id: 2, ts: now - 28 * H, pot: 'cash', amount: 5000, note: '저축 퀘스트', tx: null }],
    plans: [], planned: [], bank: { balance: 33359, ts: now - 2 * H }
  });
  const pots = () => { const o = { fixed: 0, living: 0, off: 0, cash: 0, park: 0, pkgear: 0, gear: 0, atm: 0, atmgear: 0 }; for (const l of M.potLog) o[l.pot] = (o[l.pot] || 0) + l.amount; return o; };
  let lid = 100;
  const addPot = (pot, amount, note, tx) => M.potLog.unshift({ id: ++lid, ts: Date.now(), pot, amount, note, tx: tx == null ? null : tx });
  return {
    moneyState: () => { const o = M.loans.length ? Math.min(...M.loans.map(l => l.ts)) : Infinity; return JSON.stringify(Object.assign({}, M, { pots: pots(), inflow: M.potLog.filter(l => l.amount > 0 && l.ts >= o).slice().reverse() })); },
    moneyBillPay: (id, due, src, a) => { const b = M.bills.find(x => x.id === +id); M.paid.push({ bill: +id, due, ts: Date.now(), tx: null, amount: +a, source: src }); if (src !== 'mg') addPot(src, -a, b.name + ' 납부'); },
    moneyBillOver: (id, due, a, nd) => { M.overs = M.overs.filter(o => !(o.bill === +id && o.due === due)); M.overs.push({ bill: +id, due, amount: +a, newDue: nd !== due ? nd : null }); },
    moneyBillOverClear: (id, due) => { M.overs = M.overs.filter(o => !(o.bill === +id && o.due === due)); },
    moneyTransfer: (f, t, a, n) => { addPot(f, -a, n); addPot(t, +a, n); },
    moneyLoan: (f, t, a, n) => { M.loans.push({ id: M.loans.length + 1, ts: Date.now(), from: f, to: t, amount: +a, note: n }); addPot(f, -a, '대출 · ' + n); addPot(t, +a, '대출 · ' + n); },
    moneyLoanDelete: id => { M.loans = M.loans.filter(l => l.id !== +id); },
    moneyReplan: (tx, j) => { M.plans = M.plans.filter(p => p.tx !== +tx); if (M.planned.indexOf(+tx) < 0) M.planned.push(+tx); M.plans.push({ tx: +tx, moves: JSON.parse(j) }); },
    moneyCheckDone: () => { M.lastCheck = key(workDate(Date.now())); },
    moneyListener: () => !window._mmNoListener, moneyOpenListener: () => {},
    moneySettings: j => Object.assign(M.settings, JSON.parse(j)),
    moneyBillSave: j => { const o = JSON.parse(j); if (o.id) Object.assign(M.bills.find(b => b.id === o.id), o); else { o.id = M.bills.length + 1; M.bills.push(o); } return String(o.id); },
    moneyBillDelete: id => { M.bills = M.bills.filter(b => b.id !== +id); },
    moneyBillPause: (id, p) => { M.bills.find(b => b.id === +id).paused = p; },
    moneyBillPaid: (id, due, fromPot) => { const b = M.bills.find(x => x.id === +id); M.paid.push({ bill: +id, due, ts: Date.now(), tx: null }); if (fromPot) addPot('fixed', -b.amount, b.name + ' 납부'); },
    moneyBillUnpaid: (id, due) => { M.paid = M.paid.filter(p => !(p.bill === +id && p.due === due)); },
    moneyOff: (k, s) => { if (s === 'auto') delete M.off[k]; else M.off[k] = s === 'off' ? 1 : 0; },
    moneyPot: (p, a, n) => addPot(p, +a, n), moneyPotSet: (p, b) => { const d = +b - pots()[p]; if (d) addPot(p, d, '잔액 맞춤'); },
    moneyPotLogDelete: id => { M.potLog = M.potLog.filter(l => l.id !== +id); },
    moneyAssign: (id, t) => { const x = M.txs.find(y => y.id === +id); x.target = t; x.status = 'ok'; M.potLog = M.potLog.filter(l => l.tx !== x.id); if (t.indexOf('pot:') === 0) addPot(t.slice(4), x.amount, '' + mgName() + '에서 옮김', x.id); },
    moneySavePlan: (tx, j) => { if (M.planned.indexOf(+tx) < 0) { M.planned.push(+tx); M.plans.push({ tx: +tx, moves: JSON.parse(j) }); } },
    moneyMoveDone: (tx, i) => { const p = M.plans.find(x => x.tx === +tx); const m = p.moves[+i]; m.done = 2; addPot(m.pot, m.amount, '직접 옮김 체크'); if (m.save) { if (m.gear) addPot('pkgear', m.gear, ''); M.saveLog = M.saveLog || []; M.saveLog.push({ d: key(workDate(Date.now())), a: m.amount - (m.gear || 0), g: m.gear || 0, ok: true, ts: Date.now() }); } },
    appInfo: () => JSON.stringify({ share: !!window._share, pkg: 'demo', version: 1 }),
    getHome: () => JSON.stringify(window._home || {}),
    acceptLive: () => JSON.stringify({ zone: '배민 강남A', target: 80, rate: 85.7, spare: 3, done: 36, inAccept: 32, inReject: 6, inCancel: 0, outAccept: 9, outReject: 14, unknown: 3, exempt: 2, nightFree: 11, waiting: 0, todayDone: 18, workMin: 260, perHour: 4.2 }),
    zones: () => JSON.stringify(['배민 강남A', '배민 서초A']),
    getZone: () => '배민 강남A',
    setZone: () => {},
    setHome: (a, b) => { window._home = { lat: +a, lng: +b }; },
    speakOn: () => window._spk !== false,
    setSpeakOn: (v) => { window._spk = v; },
    moneyAtmDone: (a) => { const o = pots(); const g = o.atm > 0 ? Math.min(o.atmgear, Math.round(+a * o.atmgear / o.atm)) : 0; addPot('atm', -a, '현금으로 뽑음'); if (g) { addPot('atmgear', -g, ''); addPot('gear', g, ''); } addPot('cash', +a - g, '저축 봉투'); },
    moneyAtmSpent: () => { const o = pots(); addPot('atm', -o.atm, ''); addPot('atmgear', -o.atmgear, ''); M.emgSpent = (M.emgSpent || 0) + o.atm - o.atmgear; },
    moneyEnvSpend: (pot, a, n) => addPot(pot, -a, n),
    moneySetWish: (j) => { M.wish = JSON.parse(j); },
    moneyMoveSkip: (tx, i) => { const p = M.plans.find(x => x.tx === +tx); const m = p.moves[+i]; m.done = 3; if (m.save) { M.saveLog = M.saveLog || []; M.saveLog.push({ d: key(workDate(Date.now())), a: m.amount, ok: false, ts: Date.now() }); } },
    voiceState: () => JSON.stringify({ hasKey: !!window._vk, keyHint: 'AIza…x9Qk', on: true, name: window._vn || 'ko-KR-Chirp3-HD-Aoede', rate: 1.05, err: '', cached: 8 }),
    voiceSet: j => { const o = JSON.parse(j); if (o.key) window._vk = o.key; if (o.name) window._vn = o.name; }, voiceClearCache: () => {},
    voicePreview: () => setTimeout(() => window.voiceResult('ok'), 200),
    advState: () => JSON.stringify({ tower: { boss: 150000, goal: 160000, gross: 73500, floors: 15, cur: 7, cp1: 5, cp2: 10, sky: 0, toNext: 6500 }, grades: [{ h: 18, amt: 26400, n: 4, g: 'S' }, { h: 19, amt: 17200, n: 3, g: 'B' }], combo: 3, bestCombo: 6, breaks: 1, maxDrought: 21, idle: 17, contract: { count: 1, won: false, over: false, leftMs: 640000 }, freeLeave: false, life: { floors: 48, towers: 2, sky: 3, breaks: 4, maxDrought: 27, contractWins: 1, bestCombo: 8, gradeS: 2, bestHour: 31200, bestCount: 27, days: 6 }, titles: [{ id: 'brk1', name: '콜사 생존자', desc: '콜사 15분 넘게 버티고 다음 콜 잡기', got: true, cur: 1, target: 1 }, { id: 'brk10', name: '콜사 사냥꾼', desc: '콜사 돌파 10번 · 비서 특별 응원 해금', got: false, cur: 4, target: 10 }] }),
    secState: () => JSON.stringify({ level: window._sl == null ? 2 : window._sl, daily: 86, dailyStatus: '2026-11-29 맞춤 대사 받음' }), secLevel: v => { window._sl = +v; }, secPreview: () => {}, secFetch: () => {}, pauseShift: () => {},
    missions: () => JSON.stringify(window._missions || (window._missions = (() => { const f = dayFrom(workDate(Date.now())); return [{ id: 'baemin|m1', app: 'baemin', from: f + 11.5 * H, to: f + 14.5 * H, tiers: [[13, 32000]], src: 'auto', prog: 4, progTs: Date.now() }]; })())),
    missionSave: j => { const o = JSON.parse(j); o.id = o.app + '|' + o.from + '|' + o.to; o.src = 'manual'; window._missions = JSON.parse(A.missions()).concat([o]); },
    missionDelete: id => { window._missions = JSON.parse(A.missions()).filter(m => m.id !== id); },
    missionBonus: () => {},
    moneySetBoss: () => {}, moneyIngest: () => 'fail', moneySprint: (t, m) => { M.sprint = { day: key(workDate(Date.now())), start: Date.now(), end: Date.now() + m * 60000, base: 53000, target: +t }; }
  };
}
function makeMock() {
  const stores = [
    { id: 1, name: '교촌치킨 역삼점', lat: 37.5005, lng: 127.0365 },
    { id: 2, name: '버거킹 강남역점', lat: 37.4979, lng: 127.0276 },
    { id: 3, name: '이름 없음 1', lat: 37.4915, lng: 127.0450 },
    { id: 4, name: '본죽 도곡점', lat: 37.4880, lng: 127.0530 }
  ];
  const shifts = [], events = [], points = [];
  let eid = 1, seed = 7;
  const rnd = () => { seed = (seed * 9301 + 49297) % 233280; return seed / 233280; };
  const base = workDate(Date.now());
  for (let d = 40; d >= 0; d--) {
    if (rnd() < 0.15) continue;
    const day = addDays(base, -d);
    const start = new Date(day.getFullYear(), day.getMonth(), day.getDate(), 18).getTime();
    const end = d === 0 ? null : start + (7 + rnd() * 3) * H;
    const sid = shifts.length + 1;
    shifts.push({ id: sid, start, end });
    let t = start + 5 * 60000;
    const stop = end || Date.now();
    while (t < stop - 20 * 60000) {
      const hr = new Date(t).getHours();
      const busy = hr >= 18 && hr <= 21 ? 1 : hr <= 23 && hr >= 22 ? 0.7 : 0.35;
      if (rnd() < 0.15) { events.push({ id: eid++, shift: sid, ts: t, type: 'REJECT', lat: null, lng: null, store: null, amount: null }); t += 2 * 60000; }
      events.push({ id: eid++, shift: sid, ts: t, type: 'ACCEPT', lat: null, lng: null, store: null, amount: null });
      const s = stores[Math.floor(rnd() * stores.length)];
      t += (3 + rnd() * 5) * 60000;
      events.push({ id: eid++, shift: sid, ts: t, type: 'ARRIVE', lat: s.lat, lng: s.lng, store: s.id, amount: null });
      t += (1 + rnd() * (s.id === 2 ? 14 : 6)) * 60000;
      events.push({ id: eid++, shift: sid, ts: t, type: 'PICKUP', lat: s.lat, lng: s.lng, store: s.id, amount: null });
      t += (6 + rnd() * 8) * 60000;
      events.push({ id: eid++, shift: sid, ts: t, type: 'DELIVER', lat: s.lat + 0.004, lng: s.lng + 0.004, store: null, amount: rnd() < 0.9 ? 3000 + Math.round(rnd() * 8) * 500 : null });
      t += (2 + rnd() * 10 / busy) * 60000;
    }
  }
  return Object.assign(mockMoney(), {
    isRunning: () => shifts.some(s => s.end == null),
    shiftStart: () => String((shifts.find(s => s.end == null) || {}).start || ''),
    startShift: () => shifts.push({ id: shifts.length + 1, start: Date.now(), end: null }),
    endShift: () => shifts.forEach(s => { if (s.end == null) s.end = Date.now(); }),
    timeHide: v => { window._hide = !!v; }, timeFinish: () => {},
    timeState: () => {
      const g = goalCfg({ settings: window._mm.settings }), active = shifts.some(s => s.end == null), o = { active, paused: false, hide: !!window._hide, hidden: !!window._hide && active && g.type === 'time' };
      if (g.type !== 'time') return JSON.stringify(o);
      const f = dayFrom(workDate(Date.now())), done = shifts.filter(s => s.start >= f && s.start < f + DAY).reduce((a, s) => a + (s.end || Date.now()) - s.start, 0), left = Math.max(0, g.time.daily * 60000 - done);
      return JSON.stringify(Object.assign(o, { day: key(workDate(Date.now())), target: g.time.daily, done, left, win: !left }, left ? { phrase: '🎬 영화 한 편 보고 조금 더' } : {}));
    },
    getData: (f, t) => JSON.stringify({ shifts: shifts.filter(s => s.start < +t && (s.end == null || s.end > +f)), events: events.filter(e => e.ts >= +f && e.ts < +t), stores }),
    getTrack: () => '[]',
    replayCue: () => {}, replayVideo: () => 'ok',
    renameStore: (id, n) => { const s = stores.find(x => x.id === +id); if (s) s.name = n; },
    setAmount: (id, v) => { const e = events.find(x => x.id === +id); if (e) e.amount = parseInt(String(v).replace(/\D/g, '')) || null; },
    deleteEvent: id => { const i = events.findIndex(x => x.id === +id); if (i >= 0) events.splice(i, 1); },
    exportAll: () => alert('미리보기에서는 내보내기가 없어요'),
    openBatterySettings: () => alert('미리보기'),
    captureStatus: () => JSON.stringify({ enabled: true, on: true, count: 1284, bytes: 3456789, apps: [{ pkg: 'com.woowahan.bros', label: '배민커넥트', on: true }] }),
    getAtlas: () => window._atlasStr || '{"dongs":[],"grid":[],"rows":0,"cols":0}', getMap: () => mockAtlas().map, getRegions: () => mockAtlas().regions, getStoreDex: () => mockAtlas().stores, getRecords: () => mockAtlas().records, getProfile: () => mockAtlas().profile, mergeStores: () => {}, vaultSpend: (a, n) => { window._vlog = window._vlog || []; window._vlog.unshift({ ts: Date.now(), amount: -Number(a), note: n }); },
    rpgLoad: () => localStorage.getItem('mockRpg') || '', rpgSave: j => localStorage.setItem('mockRpg', j), rpgAssets: () => JSON.stringify({ ok: true, sync: true }), rpgDownload: () => {},
    rpgInputs: since => { const t = Date.now(); const ds = events.filter(e => e.type === 'DELIVER' && e.amount); const xp = ds.reduce((a, e) => a + e.amount, 0); return JSON.stringify({ shifts: shifts.filter(x => !x.end || x.end > +since).map(x => [x.start, x.end]), xpBefore: ds.filter(e => e.ts < +since).reduce((a, e) => a + e.amount, 0), xpEvents: ds.filter(e => e.ts >= +since).map(e => [e.ts, e.amount]), bp: Math.floor(xp / 100), xp: xp, running: !shifts[shifts.length - 1].end, now: t }); },
    version: () => '3', getPlaybook: () => JSON.stringify({ playbook: { updated: '2026-12-17', current: 'exp1', items: [{ id: 'h1', rule: '외곽에서 콜사가 나면 버티기보다 안쪽으로 이동하는 게 낫다', status: '가설', cond: { time: '주간', place: '서초A 외곽' }, evidence: '판정 대상 아님 — 기본 운영 원칙', source: '라이더 체감', exp: null }, { id: 'h2', rule: '외곽 콜사 때 가까운 안쪽보다 콜 많던 안쪽이 낫다', status: '실험 중', cond: { time: '주간', place: '서초A 외곽' }, evidence: '아직 판단 불가, 현재 A 3회 · B 2회', source: '데이터 발견', exp: 'exp1', progress: { A: 3, B: 2, target: 15 } }] }, exp: { id: 'exp1', name: '외곽 콜사 때, 안쪽 어디로 가는 게 나은가', started: '2026-12-17', outer: ['방배1동', '우면동'], inner: ['서초3동', '역삼1동'] } }), playbookRefresh: () => {}, getGame: () => JSON.stringify({ xp: 512340, level: 10, cur: 44340, need: 92000, title: '골목대장', exp: { ready: true, id: 'exp1', name: '외곽 콜사 때, 안쪽 어디로 가는 게 나은가', target: 15, A: 3, B: 2, status: '실험 중', updated: '2026-12-17', today: 1, todayFollowed: 1 }, quests: [{ title: '처음 가 보는 가게 3곳 방문', progress: 1, target: 3, done: false, kind: 'NEW_STORES' }, { title: '저녁 피크(18~21시)에 6건 완료', progress: 6, target: 6, done: true, kind: 'PEAK' }, { title: '오늘의 탐방: 방배동 들르기', progress: 0, target: 1, done: false, kind: 'AREA' }], vault: { total: 15000, paid: 6000, pending: 9000 }, questsDone: 5, monthDone: 5, tickets: [{ id: 1, ts: Date.now(), source: '레벨 10 달성', used: null }], explore: { visited: 214, total: 1428, today: 6 }, dex: 37, stats: JSON.parse(mockAtlas().profile).stats, vaultLog: (window._vlog || []).concat([{ ts: Date.now() - 864e5, amount: 3000, note: '저녁 피크(18~21시)에 6건 완료' }]) }), getCells: () => JSON.stringify({ lat0: 37.445, lng0: 126.975, dlat: 0.002695, dlng: 0.003396, rows: 34, cols: 42, cells: [[10, 12, 0], [10, 13, 1]] }), getDex: () => JSON.stringify([{ id: 1, name: '양재동김밥', visits: 12, first: Date.now() - 9e8, last: Date.now() }, { id: 2, name: '교촌치킨 역삼점', visits: 4, first: Date.now() - 5e8, last: Date.now() }, { id: 3, name: '본죽 도곡점', visits: 1, first: Date.now(), last: Date.now() }]), vaultWithdraw: () => {}, useTicket: () => {}, getSync: () => JSON.stringify({ repo: 'ko123tp-collab/riderlog-data', hasToken: true, last: Date.now(), status: '3개 파일 업로드', ok: true }), setSync: () => {}, callIndexState: () => JSON.stringify({ url: '', hasKey: false }), callIndexSet: () => true, syncNow: () => {}, getCameras: () => JSON.stringify(window._cams || (window._cams = [{ id: 1, name: '강남대로 양재역 남쪽', lat: 37.48, lng: 127.0357, speed: 50, confirmed: true, passes: 5, dir: 182, both: true }, { id: 2, name: '반포역', lat: 37.508, lng: 127.0104, speed: 50, confirmed: true, passes: 3, center: true, both: true }, { id: 3, name: '서이초등학교 서쪽', lat: 37.4915, lng: 127.0247, speed: 30, confirmed: true, passes: 2, both: false }, { id: 4, name: '써밋옆', lat: 37.5024, lng: 127.0236, speed: 30, confirmed: true }])), getCamAlert: () => true, setCamAlert: () => {}, permState: () => JSON.stringify(window._perm || { location: true, notif: true, notifNeeded: true, a11y: false, overlay: false, battery: false, sdk: 34, restrictedLikely: true }), askPerms: () => {}, openOverlaySettings: () => {}, dbInfo: () => JSON.stringify({ version: 5, blocked: window._dbBlocked || null, backups: [{ name: 'rider.db.v4.202612040610.bak', size: 3145728 }] }), getGameChime: () => window._gc !== false, setGameChime: v => { window._gc = v; }, testVoice: () => {}, testChime: () => {}, testOverBeep: () => {}, lastLocation: () => '', updateCamera: (id, j) => { const c = window._cams.find(x => x.id === +id); Object.assign(c, JSON.parse(j)); }, addCamera: () => '3', deleteCamera: () => {}, getTheme: () => (window._mt || 'system'), setTheme: m => { window._mt = m; }, systemDark: () => false, getOverlay: () => false, setOverlay: () => {}, checkUpdate: () => setTimeout(() => window.onUpdateInfo({ current: 3, latest: 4, available: true }), 50), installUpdate: () => {},
    setCaptureOn: () => {}, setCaptureApp: () => {}, openAccessibilitySettings: () => {}, openAppInfo: () => {}, exportCapture: () => {}, clearCapture: () => {}
  });
}
