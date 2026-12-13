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

// 배달 미션 (2026-12-06): 시간대 안에 '수락'한 건이 완료되면 1건. 수락 기록이 없으면 같은 금액 콜 시각
test('미션 건수: 수락 시각 기준, 완료는 시간대 밖이어도 됨', () => {
  const f = seoul(2026, 12, 6, 17, 30), M = 60000;
  const ev = (id, ts, type, store, amount, note) => ({ id, ts, type, store, amount: amount == null ? null : amount, note: note || null, lat: null, lng: null, src: 'auto', app: 'baemin' });
  const events = [
    // 17:29 수락 → 17:31 완료: 안 셈
    ev(1, f - 1 * M, 'OFFER', null, 4000, '가게A'), ev(2, f - 1 * M + 2000, 'ACCEPT', null, null, '가게A'),
    ev(3, f + 1 * M, 'ARRIVE', 1, null, 'AAA1'), ev(4, f + 1 * M + 5000, 'PICKUP', 1, null, 'AAA1'), ev(5, f + 1 * M + 9000, 'DELIVER', 1, 4000, 'AAA1'),
    // 수락이 '거절'로 잘못 찍힌 건: 같은 금액 콜(17:40) 기준으로 셈
    ev(6, f + 10 * M, 'OFFER', null, 5540, null), ev(7, f + 10 * M + 3000, 'REJECT', null, null, null),
    ev(8, f + 20 * M, 'ARRIVE', 2, null, 'BBB2'), ev(9, f + 21 * M, 'PICKUP', 2, null, 'BBB2'), ev(10, f + 30 * M, 'DELIVER', 2, 5540, 'BBB2'),
    // 20:29:59 수락 → 21:00 완료: 셈
    ev(11, f + 180 * M - 3000, 'OFFER', null, 6000, '가게C'), ev(12, f + 180 * M - 1000, 'ACCEPT', null, null, '가게C'),
    ev(13, f + 200 * M, 'ARRIVE', 3, null, 'CCC3'), ev(14, f + 201 * M, 'PICKUP', 3, null, 'CCC3'), ev(15, f + 210 * M, 'DELIVER', 3, 6000, 'CCC3')
  ];
  const stores = [{ id: 1, name: '가게A' }, { id: 2, name: '가게B' }, { id: 3, name: '가게C' }];
  page.ctx.__d = { shifts: [], stores, storeMap: Object.fromEntries(stores.map(s => [s.id, s])), km: {}, events };
  const m = { from: f, to: f + 180 * M, tiers: [[2, 32000]], app: 'baemin' };
  page.ctx.__m = m;
  const r = page.json('(() => { const x = missionState(__m, __d, ' + (f + 240 * M) + '); return { n: x.n, got: x.got, phase: x.phase }; })()');
  assert.deepEqual(r, { n: 2, got: 32000, phase: 'end' });
  // 배민 화면 숫자를 미션이 끝난 뒤 봤으면 그 숫자 우선
  page.ctx.__m = Object.assign({}, m, { prog: 1, progTs: f + 200 * M });
  assert.equal(page.run('missionState(__m, __d, ' + (f + 240 * M) + ').got'), 0);
});

test('짝 없는 조리완료(READY)만 있는 건은 빼고 묶는다 (2026-12-14, 지인 12/11 기록)', () => {
  const t0 = seoul(2026, 12, 11, 12, 0);
  page.ctx.__d = { stores: [], events: [
    { id: 1, ts: t0, type: 'ACCEPT', note: '가게A', app: 'baemin' },
    { id: 2, ts: t0 + 60000, type: 'READY', note: '28TO', app: 'baemin' },
    { id: 3, ts: t0 + 120000, type: 'PICKUP', note: 'AB12', app: 'baemin' },
    { id: 4, ts: t0 + 600000, type: 'DELIVER', note: 'AB12', amount: 4000, app: 'baemin' },
  ] };
  const trips = page.run('buildTrips(__d)');
  assert.ok(trips.every(t => t.start != null), '시작 시각 없는 건이 남음');
  assert.ok(trips.some(t => t.deliver && t.deliver.amount === 4000));
});
