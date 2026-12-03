// 시험용 가짜 데이터. 실제 운행 기록·가게·사용자 정보는 쓰지 않는다.
import { seoul } from './harness.mjs';

const MIN = 60000, H = 3600000;

/** 고정 씨앗 난수 (같은 씨앗이면 항상 같은 값) */
export function rng(seed) {
  let s = seed >>> 0;
  return () => { s = (s * 1664525 + 1013904223) >>> 0; return s / 4294967296; };
}

export const FAKE_STORES = [
  { id: 1, name: '가짜치킨 1호점', lat: 37.50, lng: 127.03 },
  { id: 2, name: '가짜버거 2호점', lat: 37.49, lng: 127.02 },
  { id: 3, name: '가짜분식 3호점', lat: 37.48, lng: 127.04 },
  { id: 4, name: '가짜죽 4호점', lat: 37.47, lng: 127.05 },
  { id: 5, name: '가짜피자 5호점', lat: 37.51, lng: 127.01 }
];

/**
 * 배민형 가짜 7일치 이벤트. 4자리 주문 코드, 묶음(2건 동시), 같은 가게 2건,
 * 완료 코드 오인식, 코드 없는 수동(버튼) 기록, 거절·시간초과를 섞는다.
 */
export function baeminWeek(startY = 2026, startM = 11, startD = 26) {
  const r = rng(20261204);
  const events = [], shifts = [];
  let id = 1, code = 1000;
  const ev = (o) => { const e = Object.assign({ id: id++, lat: null, lng: null, store: null, amount: null, note: null, source: 'auto', addr: null }, o); events.push(e); return e; };
  const nextCode = () => { code += 1 + Math.floor(r() * 7); return String(code).slice(-4); };
  for (let d = 0; d < 7; d++) {
    const start = seoul(startY, startM, startD + d, 18, 0);
    const end = start + 8 * H;
    const sid = shifts.length + 1;
    shifts.push({ id: sid, start, end });
    let t = start + 3 * MIN;
    let k = 0;
    while (t < end - 40 * MIN) {
      k++;
      if (r() < 0.12) { ev({ shift: sid, ts: t, type: 'OFFER', note: '가짜 거절가게' }); t += 20000; ev({ shift: sid, ts: t, type: 'REJECT', note: r() < 0.3 ? '시간초과' : null }); t += 2 * MIN; }
      const bundle = r() < 0.25 ? 2 : 1;
      const orders = [];
      for (let b = 0; b < bundle; b++) {
        const s = FAKE_STORES[(k + b + (b && r() < 0.4 ? 0 : 1)) % FAKE_STORES.length];
        const c = nextCode();
        const manual = r() < 0.06; // 버튼 기록(코드 없음)
        ev({ shift: sid, ts: t, type: 'OFFER', note: s.name + ' · 배민 ' + bundle + '건', amount: 3000 + Math.floor(r() * 8) * 500 });
        t += 15000;
        ev({ shift: sid, ts: t, type: 'ACCEPT', note: s.name + ' · 배민', source: manual ? null : 'auto' });
        orders.push({ s, c, manual });
        t += 30000;
      }
      t += (3 + r() * 5) * MIN;
      for (const o of orders) { ev({ shift: sid, ts: t, type: 'ARRIVE', store: o.s.id, lat: o.s.lat, lng: o.s.lng, note: o.manual ? null : o.c, source: o.manual ? null : 'auto' }); t += (1 + r() * 4) * MIN; }
      for (const o of orders) { ev({ shift: sid, ts: t, type: 'PICKUP', store: o.s.id, lat: o.s.lat, lng: o.s.lng, note: o.manual ? null : o.c, source: o.manual ? null : 'auto' }); t += 40000; }
      for (const o of orders) {
        t += (5 + r() * 8) * MIN;
        const mis = !o.manual && r() < 0.08; // 완료 화면 코드 오인식
        const note = o.manual ? null : mis ? String((Number(o.c) + 1) % 10000).padStart(4, '0') : o.c;
        ev({ shift: sid, ts: t, type: 'DELIVER', lat: o.s.lat + 0.004, lng: o.s.lng + 0.004, note, amount: r() < 0.92 ? 3000 + Math.floor(r() * 9) * 500 : null, source: o.manual ? null : 'auto' });
      }
      t += (2 + r() * 9) * MIN;
    }
  }
  const storeMap = {};
  FAKE_STORES.forEach(s => { storeMap[s.id] = s; });
  return { shifts, events, stores: FAKE_STORES, storeMap, km: {} };
}

/** buildTrips 결과를 비교하기 쉬운 평범한 값으로 */
export function tripSummary(trips) {
  const no = new Map(trips.map(t => [t, t.no]));
  const id = e => (e ? e.id : null);
  return trips.map(t => ({
    no: t.no, store: t.store, code: t.code, fare: t.fare,
    offer: id(t.offer), accept: id(t.accept), arrive: id(t.arrive), ready: id(t.ready), pickup: id(t.pickup), deliver: id(t.deliver),
    start: t.start, end: t.end, go: t.go, prev: t.prev ? no.get(t.prev) : null, via: t.via.map(x => no.get(x))
  }));
}
