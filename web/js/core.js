/* ================= 기본 설정 ================= */
const H = 3600e3, DAY = 24 * H;
const CUT_HOUR = 6; // 새벽 6시 이전 기록은 전날 근무로 계산
const LABEL = { OFFER: '콜', ACCEPT: '수락', REJECT: '거절', ARRIVE: '가게 도착', READY: '조리완료', PICKUP: '픽업 완료', DELIVER: '배달 완료', NOTIFY: '콜 알림', LAPSE: '흘림', DISPATCH_ON: '배차 켬', DISPATCH_OFF: '배차 끔', EXP: '실험 안내' };
const HOUR_ORDER = [6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,0,1,2,3,4,5];
const A = window.Android || makeMock();

const st = { dayView: 'trips', trip: null, tab: 'home', day: workDate(Date.now()), mode: 'week', from: null, to: null, month: null, storeQ: '' };

/* ================= 유틸 ================= */
function pad(n) { return String(n).padStart(2, '0'); }
function workDate(ts) { const d = new Date(ts - CUT_HOUR * H); return new Date(d.getFullYear(), d.getMonth(), d.getDate()); }
function dayFrom(d) { return new Date(d.getFullYear(), d.getMonth(), d.getDate(), CUT_HOUR).getTime(); }
function addDays(d, n) { return new Date(d.getFullYear(), d.getMonth(), d.getDate() + n); }
function sameDay(a, b) { return a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate(); }
function key(d) { return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()); }
function parseKey(k) { const p = k.split('-').map(Number); return new Date(p[0], p[1] - 1, p[2]); }
function dLabel(d) { return (d.getMonth() + 1) + '월 ' + d.getDate() + '일 (' + '일월화수목금토'[d.getDay()] + ')'; }
function dShort(d) { return (d.getMonth() + 1) + '/' + d.getDate() + ' ' + '일월화수목금토'[d.getDay()]; }
function clock(ts) { const d = new Date(ts); return pad(d.getHours()) + ':' + pad(d.getMinutes()); }
function won(n) { return n == null ? '-' : Math.round(n).toLocaleString('ko-KR') + '원'; }
function num(n) { return n == null ? '-' : Math.round(n).toLocaleString('ko-KR'); }
function one(x) { return x == null ? '-' : x.toFixed(1); }
function pct(x) { return x == null ? '-' : Math.round(x * 100) + '%'; }
function hm(ms) { const m = Math.max(0, Math.round(ms / 60000)); const h = Math.floor(m / 60); return h ? h + '시간 ' + (m % 60) + '분' : (m % 60) + '분'; }
function hmShort(ms) { const m = Math.round(ms / 60000); return Math.floor(m / 60) + ':' + pad(m % 60); }
function esc(s) { return String(s == null ? '' : s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]); }
function kmf(x) { return x == null ? '-' : (x >= 100 ? Math.round(x) : x.toFixed(1)) + 'km'; }
function stat(k, v, s) { return '<div class="stat"><div class="k">' + k + '</div><div class="v">' + v + '</div>' + (s ? '<div class="s">' + s + '</div>' : '') + '</div>'; }

function load(from, to) {
  const d = JSON.parse(A.getData(String(Math.floor(from)), String(Math.floor(to))));
  d.storeMap = {};
  d.stores.forEach(s => { d.storeMap[s.id] = s; });
  return d;
}
function storeName(data, id) { return id != null && data.storeMap[id] ? data.storeMap[id].name : null; }
function sliceEvents(data, from, to) {
  return { shifts: data.shifts, stores: data.stores, storeMap: data.storeMap, km: data.km, events: data.events.filter(e => e.ts >= from && e.ts < to) };
}

/* ================= 핵심 계산 ================= */
function stats(data, from, to) {
  const now = Date.now();
  let work = 0;
  const hourWork = new Array(24).fill(0);
  for (const s of data.shifts) {
    const a = Math.max(s.start, from), b = Math.min(s.end == null ? now : s.end, to);
    if (b <= a) continue;
    work += b - a;
    // 시간대별 근무 시간 (시계 기준 정각 단위로 쪼갬)
    let t = a;
    while (t < b) {
      const d = new Date(t);
      const next = Math.min(b, new Date(d.getFullYear(), d.getMonth(), d.getDate(), d.getHours() + 1).getTime());
      hourWork[d.getHours()] += next - t;
      t = next;
    }
  }
  const c = { OFFER: 0, ACCEPT: 0, REJECT: 0, ARRIVE: 0, READY: 0, PICKUP: 0, DELIVER: 0 };
  const hours = Array.from({ length: 24 }, () => ({ offer: 0, acc: 0, del: 0 }));
  let income = 0, paid = 0, pend = null;
  const waits = [];
  for (const e of data.events) {
    if (c[e.type] == null) continue;
    c[e.type]++;
    const h = new Date(e.ts).getHours();
    if (e.type === 'ACCEPT' || e.type === 'REJECT') { hours[h].offer++; if (e.type === 'ACCEPT') hours[h].acc++; }
    if (e.type === 'REJECT' && e.note && String(e.note).indexOf('시간초과') >= 0) c.TIMEOUT = (c.TIMEOUT || 0) + 1;
    if (e.type === 'DELIVER') { hours[h].del++; if (e.amount != null) { income += e.amount; paid++; } }
    if (e.type === 'ARRIVE') pend = e;
    if (e.type === 'PICKUP') {
      if (pend && e.ts - pend.ts < H) {
        const w = { store: e.store != null ? e.store : pend.store, ms: e.ts - pend.ts, ts: e.ts };
        waits.push(w);
        e._wait = w.ms;
      }
      pend = null;
    }
  }
  let km = 0;
  if (data.km) for (const k in data.km) { const t = Number(k); if (t >= from && t < to) km += data.km[k] / 1000; }
  const offers = c.ACCEPT + c.REJECT, wh = work / H, ok = wh >= 0.1;
  return {
    work, wh, c, offers, hours, hourWork, waits, income, paid, km,
    unpaid: c.DELIVER - paid,
    acceptRate: offers ? c.ACCEPT / offers : null,
    rejectRate: offers ? c.REJECT / offers : null,
    perHour: ok ? c.DELIVER / wh : null,
    offersPerHour: ok ? offers / wh : null,
    incomePerHour: ok && paid ? income / wh : null,
    avgFare: paid ? income / paid : null,
    avgWait: waits.length ? waits.reduce((a, w) => a + w.ms, 0) / waits.length : null
  };
}

/** 여러 날을 한 번에 불러와 하루씩 계산 */
function daily(startDate, nDays) {
  const from = dayFrom(startDate), to = from + nDays * DAY;
  const data = load(from, to);
  const out = [];
  for (let i = 0; i < nDays; i++) {
    const d = addDays(startDate, i), f = dayFrom(d), t = f + DAY;
    out.push({ date: d, s: stats(sliceEvents(data, f, t), f, t) });
  }
  return { data, days: out };
}

/** 콜 지수: 그날 '근무 1시간당 콜 수'를 지난 28일 평균과 비교 (100 = 평소) */
function callIndex(date, s) {
  if (s.offersPerHour == null || s.wh < 1) return null;
  const past = daily(addDays(date, -28), 28).days.filter(x => x.s.wh >= 1 && x.s.offersPerHour != null);
  if (past.length < 3) return null;
  const avg = past.reduce((a, x) => a + x.s.offersPerHour, 0) / past.length;
  return avg > 0 ? s.offersPerHour / avg * 100 : null;
}
function idxBadge(v) {
  if (v == null) return '<span class="badge b-na">데이터 쌓는 중</span>';
  const cls = v >= 115 ? 'b-hi' : v >= 85 ? 'b-mid' : 'b-lo';
  const t = v >= 115 ? '많음' : v >= 85 ? '보통' : '적음';
  return '<span class="badge ' + cls + '">' + Math.round(v) + ' · ' + t + '</span>';
}

/** 시간대별 막대: 근무 1시간당 콜 수 (근무 15분 미만 시간대는 회색) */
function hourChart(s, title) {
  const vals = HOUR_ORDER.map(h => {
    const w = s.hourWork[h] / H;
    return { h, w, v: w >= 0.25 ? s.hours[h].offer / w : null, raw: s.hours[h].offer, del: s.hours[h].del };
  });
  if (!vals.some(x => x.w > 0)) return '';
  const max = Math.max(1, ...vals.map(x => x.v || 0));
  let html = '<div class="card"><h2>' + title + '</h2><div class="bars">';
  for (const x of vals) {
    const hgt = x.v == null ? (x.w > 0 ? 4 : 0) : Math.max(2, x.v / max * 100);
    html += '<div class="bar"><div class="n">' + (x.v == null ? '' : one(x.v)) + '</div>' +
      '<div class="f' + (x.v == null ? ' low' : '') + '" style="height:' + hgt + '%"></div><div class="h">' + x.h + '</div></div>';
  }
  html += '</div><div class="legend">막대 = 그 시간대에 근무 1시간당 들어온 콜 수(수락+거절). 숫자가 클수록 콜이 많은 시간대예요.</div></div>';
  return html;
}

