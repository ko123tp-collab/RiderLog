// 건별 묶기(buildTrips)와 통계(stats) 기준선: 배민형 가짜 7일치.
// 이 결과가 바뀌면 배민 건별 표시가 바뀐 것이다(PR 4의 '배민 결과 불변' 기준).
import test from 'node:test';
import assert from 'node:assert/strict';
import { makePage, seoul, checkBaseline } from './harness.mjs';
const H = 3600000;
import { baeminWeek, tripSummary } from './fixtures.mjs';

const page = makePage({ now: seoul(2026, 12, 4, 12, 0) });
const data = baeminWeek();

test('가짜 데이터가 항상 같게 만들어진다', () => {
  assert.deepEqual(baeminWeek(), data);
  assert.ok(data.events.length > 300, '이벤트 수: ' + data.events.length);
});

test('buildTrips 기준선 (배민형 7일)', () => {
  page.ctx.__data = data;
  const out = [];
  for (const s of data.shifts) {
    const from = s.start - 3600000, to = s.end + 3600000;
    page.ctx.__from = from; page.ctx.__to = to;
    const trips = page.run('buildTrips(sliceEvents(__data, __from, __to))');
    out.push({ day: page.run('key(workDate(' + s.start + '))'), trips: tripSummary(trips) });
  }
  checkBaseline('personal/trips-baemin-week.json', out);
});

test('stats 기준선 (배민형 7일, 하루씩)', () => {
  page.ctx.__data = data;
  const out = [];
  for (const s of data.shifts) {
    const f = page.run('dayFrom(workDate(' + s.start + '))');
    const r = page.json('(() => { const x = stats(sliceEvents(__data, ' + f + ', ' + (f + 86400000) + '), ' + f + ', ' + (f + 86400000) + '); delete x.waits; return x; })()');
    out.push(Object.assign({ day: page.run('key(workDate(' + s.start + '))') }, r));
  }
  checkBaseline('personal/stats-baemin-week.json', out);
});

// 쿠팡 6자리: 묶음 수락, 완료 순서 뒤바뀜, 번호 없는 완료, 추정 금액 (PR 3·4)
test('쿠팡 6자리 번호로 건을 묶는다', () => {
  const T = seoul(2026, 12, 4, 12, 0), m = 60000;
  let id = 1;
  const ev = (o) => Object.assign({ id: id++, shift: 1, lat: null, lng: null, store: null, amount: null, note: null, src: 'auto', addr: null, app: 'coupang' }, o);
  const stores = [{ id: 1, name: '가게A', lat: 37.5, lng: 127 }, { id: 2, name: '가게B', lat: 37.5, lng: 127 }];
  const events = [
    ev({ ts: T, type: 'ACCEPT', note: '가게A · 쿠팡 2건 · 묶음:가게A|가게B' }),
    ev({ ts: T + 5 * m, type: 'ARRIVE', store: 1, note: '111111' }),
    ev({ ts: T + 6 * m, type: 'ARRIVE', store: 2, note: '222222' }),
    ev({ ts: T + 7 * m, type: 'PICKUP', store: 1, note: '111111' }),
    ev({ ts: T + 8 * m, type: 'PICKUP', store: 2, note: '222222' }),
    ev({ ts: T + 15 * m, type: 'DELIVER', store: 2, amount: 3000, note: '222222' }),
    ev({ ts: T + 20 * m, type: 'DELIVER', store: 1, amount: 2500, note: '111111 · 추정' })
  ];
  const data = { shifts: [{ id: 1, start: T - m, end: T + H }], events, stores, storeMap: { 1: stores[0], 2: stores[1] }, km: {} };
  page.ctx.__c = data;
  const r = page.json('buildTrips(__c).map(t => ({ store: t.store, code: t.code, fare: t.fare, est: t.estimated, accept: t.accept ? t.accept.id : null, arrive: t.arrive && t.arrive.id, deliver: t.deliver && t.deliver.id }))');
  assert.deepEqual(r, [
    { store: '가게A', code: '111111', fare: 2500, est: true, accept: 1, arrive: 2, deliver: 7 },
    { store: '가게B', code: '222222', fare: 3000, est: false, accept: 1, arrive: 3, deliver: 6 }
  ]);
});
