// 타임라인 재생(v130) 계산: 운행 이어 붙이기·건너뛰기, 카운터, 경과 시간, 누적 거리, 좌표 추정, 빈 날.
// 가짜 데이터만 쓴다.
import test from 'node:test';
import assert from 'node:assert/strict';
import { makePage, seoul } from './harness.mjs';
import { baeminWeek } from './fixtures.mjs';

const MIN = 60000, H = 3600000, DAY = 24 * H;
const page = makePage({ now: seoul(2026, 12, 16, 12, 0) });

/** 하루를 두 운행으로 쪼갠 가짜 날: 운행 사이 40분 쉼 + 취소·회수·B마트 + 좌표 없는 옛 기록 + 튄 GPS 점 */
function sampleDay() {
  const d = baeminWeek();
  const s0 = d.shifts[0];
  const from = seoul(2026, 11, 26, 6, 0), to = from + DAY;
  const brkA = s0.start + 3 * H, brkB = brkA + 40 * MIN;
  const shifts = [{ id: 1, start: s0.start, end: brkA }, { id: 2, start: brkB, end: s0.end }];
  let events = d.events.filter(e => e.ts >= from && e.ts < to && !(e.ts > brkA && e.ts < brkB));
  let id = 90000;
  const ev = o => Object.assign({ id: id++, lat: null, lng: null, store: null, amount: null, note: null, source: 'auto', addr: null }, o);
  const t0 = s0.start + 90 * 1000;
  // 취소: 수락만 있고 픽업·완료 없음 (가게 도착까지는 함)
  events.push(ev({ ts: t0, type: 'ACCEPT', note: '가짜취소가게 · 배민' }));
  events.push(ev({ ts: t0 + 60000, type: 'ARRIVE', note: '가짜취소가게' }));
  // 옛 기록: 좌표 없는 픽업·완료 (GPS에서 추정해야 함)
  for (const e of events) if (e.type === 'DELIVER' || e.type === 'PICKUP' || e.type === 'ARRIVE') { if (e.id % 5 === 0) { e.lat = null; e.lng = null; } }
  events.sort((a, b) => a.ts - b.ts);
  // 회수·B마트 표시 (첫 두 수락)
  const acc = events.filter(e => e.type === 'ACCEPT' && e.note && e.note.indexOf('가짜취소') < 0);
  acc[1].note += ' #회수'; acc[2].note += ' #B마트';
  // GPS: 운행 중 10초마다, 쉬는 동안·운행 밖은 없음. 중간에 혼자 튄 점 하나
  const track = [];
  for (const s of shifts) for (let t = s.start; t <= s.end; t += 10000) {
    const k = (t - s0.start) / 10000;
    track.push([t, 37.48 + 0.02 * Math.sin(k / 50), 127.02 + 0.02 * Math.cos(k / 70)]);
  }
  const spike = Math.floor(track.length / 3);
  track[spike] = [track[spike][0], 37.9, 127.9];
  // 주행 거리(시간대 버킷)는 GPS로 대충 만든 값 — 최종 누적 거리는 이 합과 같아야 함
  const km = { [String(s0.start - s0.start % H)]: 51234 };
  return { data: { shifts, events, stores: d.stores, storeMap: d.storeMap, km }, track, from, to, brkA, brkB, s0 };
}

function plan(x) {
  page.ctx.__x = x;
  return page.json('(() => { const p = replayPlan(__x.data, __x.track, __x.from, __x.to, ' + seoul(2026, 12, 16, 12, 0) + '); return p; })()');
}

test('여러 운행이 하루로 이어지고 운행 사이는 건너뜀', () => {
  const x = sampleDay(), p = plan(x);
  assert.equal(p.segs.length, 2);
  assert.equal(p.total, (x.brkA - x.s0.start) + (x.s0.end - x.brkB));
  assert.equal(p.first, x.s0.start); assert.equal(p.last, x.s0.end);
  // 쉬는 동안의 시각은 재생 시각이 늘지 않음
  page.ctx.__segs = p.segs;
  const a = page.run('rpPlayOf(__segs, ' + x.brkA + ')'), b = page.run('rpPlayOf(__segs, ' + (x.brkA + 20 * MIN) + ')'), c = page.run('rpPlayOf(__segs, ' + x.brkB + ')');
  assert.equal(a, b); assert.equal(b, c);
  assert.equal(page.run('rpRealOf(__segs, ' + (a + 1000) + ')'), x.brkB + 1000);
});

test('카운터: N = 모든 건(취소·회수·B마트 포함), 끝 값 = N, 취소는 취소 시각에 +1', () => {
  const x = sampleDay(), p = plan(x);
  page.ctx.__x = x;
  const trips = page.json('buildTrips(__x.data).length');
  assert.equal(p.N, trips);
  page.ctx.__p = p;
  assert.equal(page.json('rpAt(__p, __p.total).n'), p.N);
  assert.equal(page.json('rpAt(__p, 0).n'), 0);
  const cx = p.items.filter(i => i.cancel);
  assert.ok(cx.length >= 1, '취소 건이 있어야 함');
  const t0 = x.s0.start + 90 * 1000;
  const mine = cx.find(i => i.countTs === t0 + 60000);
  assert.ok(mine, '취소는 마지막 기록(가게 도착) 시각에 셈');
  assert.ok(p.items.some(i => i.kind === 'recall'), '회수 구분');
  assert.ok(p.items.some(i => i.bmart), 'B마트 구분');
  // 완료 건은 배달 완료 시각
  const done = p.items.filter(i => !i.cancel && i.drop);
  assert.ok(done.every(i => i.countTs === i.drop.ts));
  // 취소 건엔 번호가 없고, 나머지는 1부터 차례로
  const nos = p.items.filter(i => !i.cancel).map(i => i.no);
  assert.deepEqual(nos, nos.map((_, k) => k + 1));
});

test('경과 시간 끝 값 = 실제 운행 시간 합, 누적 거리 끝 값 = 그날 주행 거리', () => {
  const x = sampleDay(), p = plan(x);
  page.ctx.__p = p; page.ctx.__x = x;
  const a = page.json('rpAt(__p, __p.total)');
  const work = page.json('stats(__x.data, __x.from, __x.to).work');
  assert.equal(a.elapsed, work);
  assert.ok(Math.abs(a.km - 51.234) < 1e-9, '누적 거리 ' + a.km);
  // 중간값은 단조 증가, 쉬는 구간 앞뒤로 튀지 않음
  let prev = -1, prevKm = -1;
  for (let q = 0; q <= p.total; q += p.total / 400) { const v = page.json('rpAt(__p, ' + q + ')'); assert.ok(v.km >= prevKm - 1e-9 && v.elapsed >= prev); prev = v.elapsed; prevKm = v.km; }
});

test('튄 GPS 점은 빠지고, 좌표 없는 옛 기록은 가장 가까운 GPS 점에 찍힘', () => {
  const x = sampleDay(), p = plan(x);
  assert.ok(p.pts.every(q => q.lat < 37.6 && q.lng < 127.5), '튄 점이 남아 있음');
  const est = p.items.flatMap(i => [i.pick, i.drop, i.cx]).filter(q => q && q.est);
  assert.ok(est.length > 0, '추정 좌표가 있어야 함');
  for (const q of est) {
    const near = x.track.filter(t => t[1] < 37.6).reduce((a, t) => Math.abs(t[0] - q.ts) < Math.abs(a[0] - q.ts) ? t : a);
    assert.ok(Math.abs(near[1] - q.lat) < 0.002 && Math.abs(near[2] - q.lng) < 0.002, '추정 위치가 그 시각 GPS와 멀어요');
  }
});

test('재생 길이: 1배속 약 1분, 0.5배 약 2분, 2배 약 30초 (하루 길이와 무관)', () => {
  const x = sampleDay(), p = plan(x);
  const RP_BASE = page.run('RP_BASE');
  for (const [sp, sec] of [[0.5, 120], [1, 60], [2, 30]]) {
    const rate = sp * p.total / RP_BASE; // 재생 ms / 실제 ms
    assert.equal(Math.round(p.total / rate / 1000), sec);
  }
});

test('GPS 0개·주문 0건인 날도 죽지 않음', () => {
  const x = sampleDay();
  const noGps = plan(Object.assign({}, x, { track: [] }));
  assert.equal(noGps.pts.length, 0); assert.ok(noGps.total > 0);
  page.ctx.__p = noGps; assert.equal(page.json('rpAt(__p, __p.total / 2)').km, 0);
  const empty = plan({ data: { shifts: x.data.shifts, events: [], stores: [], storeMap: {}, km: {} }, track: x.track, from: x.from, to: x.to });
  assert.equal(empty.N, 0); assert.ok(empty.total > 0);
  const none = plan({ data: { shifts: [], events: [], stores: [], storeMap: {}, km: {} }, track: [], from: x.from, to: x.to });
  assert.equal(none.total, 0); assert.equal(none.N, 0);
});

test('지인용 GPS 미동의: 재생 버튼은 안내만', () => {
  const sp = makePage({ now: seoul(2026, 12, 16, 12, 0), share: true });
  sp.run('window.__msg = null; rpToast = m => { window.__msg = m; }; openReplay()');
  assert.equal(sp.run('window.__msg'), 'GPS 기록이 없어요');
  assert.equal(sp.run('RP'), null);
});

test('개인용 미리보기: 재생 화면이 열리고 닫힘', () => {
  const pp = makePage({ now: seoul(2026, 12, 16, 12, 0) });
  pp.run('window.__msg = null; rpToast = m => { window.__msg = m; }; st.routeDay = null; openReplay()');
  assert.ok(pp.run('RP !== null') || pp.run('window.__msg') === '이날은 운행 기록이 없어요');
  pp.run('rpSpeed(2); rpToggle(); rpTick(16); rpTick(40); closeReplay()');
  assert.equal(pp.run('RP'), null);
  assert.ok(pp.run("renderMap.toString().length > 0"));
  pp.run("st.tab = 'map'; st.mapView = 'route'");
  assert.ok(pp.run('renderRoute()').indexOf('타임라인 재생') >= 0);
});

test('v132 카메라: 따라가기는 동 단위(14~16단계), 처음·끝 연출, 길이', () => {
  const x = sampleDay(), p = plan(x);
  page.ctx.__p = p;
  const cam = page.json('(() => { const c = rpCamTrack(__p, 412, 880); window.__cam = c; return { over: c.over, n: c.S.length, zmin: Math.min(...c.S.map(s => s.z)), zmax: Math.max(...c.S.map(s => s.z)) }; })()');
  assert.equal(cam.n, 801);
  assert.ok(cam.zmin >= 13 - 1e-9 && cam.zmax <= 16.5 + 1e-9, cam.zmin + '~' + cam.zmax);
  assert.ok(cam.over.z <= cam.zmax, '전체 보기가 가장 당긴 구도보다 넓어야 함');
  // 1배속 따라가기 = 60초 + 끝 연출 2.8초 (시작 연출은 v133에서 뺌)
  assert.equal(page.run('(() => { const L = rpTL(1, "follow"); return L.I + L.D + L.O; })()'), 62800);
  assert.equal(page.run('(() => { const L = rpTL(2, "all"); return L.I + L.D + L.O; })()'), 31500);
  const fr = t => page.json('rpFrameAt(__p, window.__cam, 1, "follow", ' + t + ')');
  assert.equal(fr(0).p, 0); assert.ok(fr(0).cam.z >= 14, '처음부터 따라가기');
  assert.equal(fr(0).phase, 'play'); assert.equal(fr(62800).p, p.total);
  assert.equal(fr(62800).cam.z, cam.over.z);
  let prev = -1;
  for (let t = 0; t <= 62800; t += 500) { const f = fr(t); assert.ok(f.p >= prev); prev = f.p; assert.ok(f.cam.z >= Math.min(13, cam.over.z) - 1e-9 && f.cam.z <= 16.5 + 1e-9); }
  // 전체 보기는 카메라가 안 움직임
  const a = page.json('rpFrameAt(__p, window.__cam, 1, "all", 10000).cam'), b = page.json('rpFrameAt(__p, window.__cam, 1, "all", 40000).cam');
  assert.deepEqual(a, b);
});

test('v135 영상 대본: 장면 수·마지막 카운터 N/N·배지·효과음', () => {
  const x = sampleDay();
  page.ctx.__x = x;
  const sc = page.json('(() => { const plan = replayPlan(__x.data, __x.track, __x.from, __x.to, ' + seoul(2026, 12, 16, 12, 0) + '); const R = { d: new Date(2026, 10, 26), plan, speed: 2, view: "follow", mtype: "gray" }; return rpvScript(R, 30); })()');
  assert.equal(sc.frames, Math.floor((30000 + 2800) * 30 / 1000) + 1);
  for (const k of ['cx', 'cy', 'z', 'i', 'tf', 'j0', 'n', 's']) assert.equal(sc.fr[k].length, sc.frames, k);
  const N = sc.marks.length ? sc.fr.n[sc.frames - 1] : '';
  assert.match(N, /^(\d+)\/\1건$/);
  assert.equal(sc.layer, 'white');
  assert.equal(sc.cues[0][1], 'start'); assert.equal(sc.cues[sc.cues.length - 1][1], 'end');
  // 전달 배지 라벨은 언젠가 꺼지고, 배지는 장면 순서대로 나타남
  assert.ok(sc.marks.every((m, i) => i === 0 || m.a >= sc.marks[i - 1].a));
  assert.ok(sc.marks.filter(m => m.l === '전달').every(m => m.u > m.a || m.u === -1));
  assert.equal(sc.pts.length, sc.c.length);
});

test('v133 멈춘 시간 줄이기: 움직인 구간이 화면 시간 대부분, 숫자 끝 값은 그대로', () => {
  const x = sampleDay();
  // 운행 중간에 20분 멈춤 (같은 자리 GPS)
  const s1 = x.data.shifts[0], st0 = s1.start + 60 * MIN, st1 = st0 + 20 * MIN;
  // 멈췄다가 같은 자리에서 다시 출발 (멈춘 뒤는 20분 늦게 같은 길을 감)
  const pos = t => { const k = (t - x.s0.start) / 10000; return [t, 37.48 + 0.02 * Math.sin(k / 50), 127.02 + 0.02 * Math.cos(k / 70)]; };
  x.track = x.track.map(t => t[0] <= st0 || t[0] > s1.end ? t : t[0] < st1 ? pos(st0).map((v, i) => i ? v : t[0]) : pos(t[0] - 20 * MIN).map((v, i) => i ? v : t[0]));
  const p = plan(x);
  page.ctx.__p = p;
  assert.ok(p.warp, 'warp 계산');
  const a = page.run('rpWarp(__p, rpPlayOf(__p.segs, ' + (st0 + 60000) + '))'), b = page.run('rpWarp(__p, rpPlayOf(__p.segs, ' + (st1 - 60000) + '))');
  assert.ok(b - a < 0.01, '20분 멈춘 구간이 화면의 1% 미만: ' + (b - a));
  // 왕복 변환
  for (const f of [0, 0.13, 0.5, 0.87, 1]) assert.ok(Math.abs(page.run('rpWarp(__p, rpUnwarp(__p, ' + f + '))') - f) < 1e-6);
  assert.equal(page.run('rpUnwarp(__p, 1)'), p.total);
});

test('v134 V월드 지도: 조각 주소·좌표 변환', () => {
  assert.equal(page.run("rpTileUrl('gray', 15, 27955, 12692)"), 'https://api.vworld.kr/req/wmts/1.0.0/40F2B135-3BB0-443D-ADC0-895C5E62AD95/white/15/12692/27955.png');
  const w = page.json('rpMerc(37.4979, 127.0276)');
  // 강남역 근처: 15단계 조각 번호
  assert.equal(Math.floor(w[0] * 32768), 27946); assert.equal(Math.floor(w[1] * 32768), 12697);
});

test('v137 건 기준 구도: 짧은 건은 확대, 긴 건은 축소, 건 안에서는 카메라가 거의 그대로', () => {
  const x = sampleDay(), p = plan(x);
  page.ctx.__p = p;
  const r = page.json(`(() => {
    const c = rpCamTrack(__p, 412, 880), out = [];
    for (const it of __p.items.filter(i => !i.cancel && i.pick && i.drop)) {
      const f0 = rpWarp(__p, rpPlayOf(__p.segs, it.go)), f1 = rpWarp(__p, rpPlayOf(__p.segs, it.endTs));
      const mid = rpCamAt(c, (f0 + f1) / 2), q = rpCamAt(c, f0 + (f1 - f0) * 0.6);
      const seg = __p.pts.filter(q => q.ts >= it.go && q.ts <= it.endTs).concat([it.pick, it.drop]);
      const b = rpBox(seg), d = Math.max(hav(b.s, b.w, b.n, b.w), hav(b.s, b.w, b.s, b.e));
      out.push({ d, z: mid.z, move: hav(mid.lat, mid.lng, q.lat, q.lng) });
    }
    return out;
  })()`);
  assert.ok(r.length > 5);
  const sorted = r.slice().sort((a, b) => a.d - b.d), q = Math.max(1, Math.floor(r.length / 4));
  const avg = a => a.reduce((s, o) => s + o.z, 0) / a.length;
  assert.ok(avg(sorted.slice(0, q)) > avg(sorted.slice(-q)), '짧게 움직인 건이 길게 움직인 건보다 더 확대: ' + avg(sorted.slice(0, q)) + ' vs ' + avg(sorted.slice(-q)));
  assert.ok(r.filter(o => o.move < 30).length >= r.length * 0.6, '건 안에서 카메라가 대부분 고정');
});
