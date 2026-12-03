// 건별 묶기(buildTrips)와 통계(stats) 기준선: 배민형 가짜 7일치.
// 이 결과가 바뀌면 배민 건별 표시가 바뀐 것이다(PR 4의 '배민 결과 불변' 기준).
import test from 'node:test';
import assert from 'node:assert/strict';
import { makePage, seoul, checkBaseline } from './harness.mjs';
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
