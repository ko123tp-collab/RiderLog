// 주문 짝 맞추기 일치 검사 (2026-12-04 마스터 승인 D안)
// - 앱 buildTrips()(JS)와 analyze.py build_trips()(Python)가 같은 기록을 같은 주문에 붙이는지 건별로 비교한다.
//   비교 항목: 어느 기록이 어느 건에 붙었는지(콜·수락·도착·조리완료·픽업·완료), 가게, 주문번호, 배달료·추정 여부,
//   시작·끝·이동 시작(go), 앞 배달(prev), 묶음(via), 소요 시간(end-go), 이동 거리(pathKm).
// - 주문번호 규칙: JS·Kotlin(Db.kt)·Python 세 곳의 정규식 문자열이 같은지 + 같은 입력의 실제 파싱 결과가 같은지.
// 불일치가 나오면 한쪽을 고치지 말고 마스터에게 먼저 보고한다.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { makePage, seoul, ROOT, INDEX } from './harness.mjs';
import { baeminWeek, rng } from './fixtures.mjs';

const MIN = 60000, H = 3600000;
const page = makePage({ now: seoul(2026, 12, 4, 12, 0) });
const plain = (x) => JSON.parse(JSON.stringify(x));

function py(req) {
  const r = spawnSync('python3', ['-I', '-B', path.join(ROOT, 'tools', 'test', 'parity.py')], { input: JSON.stringify(req), encoding: 'utf8' });
  if (r.error || r.status !== 0) throw new Error('python3 실행 실패: ' + (r.error ? r.error.message : r.stderr));
  return JSON.parse(r.stdout);
}

/** JS 쪽 결과를 parity.py summary() 와 같은 모양으로 */
function jsTrips(c) {
  page.ctx.__c = { events: c.events, stores: c.stores, storeMap: Object.fromEntries(c.stores.map(s => [s.id, s])), shifts: [], km: {} };
  page.ctx.__track = c.points;
  return plain(page.run(`(() => {
    const trips = buildTrips(__c);
    const no = new Map(trips.map(t => [t, t.no]));
    const id = e => (e ? e.id : null);
    return trips.map(t => ({
      no: t.no, store: t.store, code: t.code, fare: t.fare, estimated: t.estimated,
      offer: id(t.offer), accept: id(t.accept), arrive: id(t.arrive), ready: id(t.ready), pickup: id(t.pickup), deliver: id(t.deliver),
      start: t.start, end: t.end, go: t.go, prev: t.prev ? no.get(t.prev) : null, via: t.via.map(x => no.get(x)),
      duration: t.deliver ? t.end - t.go : null,
      km: Math.round(pathKm(__track, t.go, t.end) * 1e6) / 1e6
    }));
  })()`));
}

/** 가짜 GPS: 30초마다 조금씩 이동, 가끔 20m 미만 흔들림·2km 넘는 튐(둘 다 거리에서 빠져야 함) */
function fakeTrack(from, to, seed) {
  const r = rng(seed), pts = [];
  let lat = 37.495, lng = 127.03;
  for (let t = from; t <= to; t += 30000) {
    const k = r();
    if (k < 0.03) pts.push([t, lat + 0.03, lng]);            // 튐(약 3.3km) — 다음 점은 원래 자리
    else if (k < 0.15) pts.push([t, lat + 0.00005, lng]);     // 흔들림(약 5m)
    else { lat += (r() - 0.5) * 0.004; lng += (r() - 0.5) * 0.004; pts.push([t, lat, lng]); }
  }
  return pts;
}

function compare(cases, label) {
  const js = cases.map(jsTrips);
  const pyr = py({ mode: 'trips', cases });
  assert.equal(pyr.length, js.length);
  let n = 0;
  for (let i = 0; i < js.length; i++) {
    assert.equal(pyr[i].length, js[i].length, `${label} #${i}: 건 수가 달라요 (JS ${js[i].length}, Python ${pyr[i].length})`);
    for (let j = 0; j < js[i].length; j++) {
      assert.deepEqual(pyr[i][j], js[i][j], `${label} #${i} 건 ${j + 1}: JS와 Python 결과가 달라요`);
      n++;
    }
  }
  return n;
}

test('매칭 일치: 배민형 가짜 7일 (운행마다, GPS 포함)', () => {
  const d = baeminWeek();
  const cases = d.shifts.map((s, i) => {
    const from = s.start - H, to = s.end + H;
    return { events: d.events.filter(e => e.ts >= from && e.ts < to), stores: d.stores, points: fakeTrack(s.start, s.end, 777 + i) };
  });
  const n = compare(cases, '배민 7일');
  assert.ok(n > 100, '비교한 건 수: ' + n);
});

test('매칭 일치: 쿠팡 묶음·번호 오인식·3시간 방치·짝 없는 기록', () => {
  const T = seoul(2026, 12, 4, 19, 0), m = MIN;
  const stores = [{ id: 1, name: '가게A', lat: 37.5, lng: 127 }, { id: 2, name: '가게B', lat: 37.49, lng: 127.01 }, { id: 3, name: '가게C', lat: 37.48, lng: 127.02 }];
  let id = 1;
  const ev = (o) => Object.assign({ id: id++, shift: 1, lat: null, lng: null, store: null, amount: null, note: null, addr: null }, o);
  const cases = [];
  // 1) 쿠팡 묶음 수락 + 완료 순서 뒤바뀜 + 추정 금액 + 묶음 메모로만 생기는 건
  cases.push([
    ev({ ts: T, type: 'ACCEPT', note: '가게A · 쿠팡 2건 · 묶음:가게A|가게B' }),
    ev({ ts: T + 5 * m, type: 'ARRIVE', store: 1, note: '111111' }),
    ev({ ts: T + 6 * m, type: 'ARRIVE', store: 2, note: '222222' }),
    ev({ ts: T + 7 * m, type: 'PICKUP', store: 1, note: '111111' }),
    ev({ ts: T + 8 * m, type: 'PICKUP', store: 2, note: '222222' }),
    ev({ ts: T + 15 * m, type: 'DELIVER', store: 2, amount: 3000, note: '222222' }),
    ev({ ts: T + 20 * m, type: 'DELIVER', store: 1, amount: 2500, note: '111111 · 추정' }),
    ev({ ts: T + 25 * m, type: 'DELIVER', amount: 2000, note: '333333' }) // 아무 데도 안 맞는 6자리
  ]);
  // 2) 배민: 완료 번호 오인식(가장 오래 들고 있던 건은 그 번호로 뒤에 따로 완료됨 → 그다음 건으로), 같은 가게 2건,
  //    조리완료, 콜 화면 금액 대체, 콜 화면과 수락 간격(75초 = 묶임 / 120초 = 안 묶임)
  cases.push([
    ev({ ts: T, type: 'OFFER', note: '가게A · 배민 2건', amount: 4500 }),
    ev({ ts: T + 10000, type: 'ACCEPT', note: '가게A · 배민' }),
    ev({ ts: T + 20000, type: 'OFFER', note: '가게A · 배민', amount: 3500 }),
    ev({ ts: T + 30000, type: 'ACCEPT', note: '가게A · 배민' }),
    ev({ ts: T + 4 * m, type: 'ARRIVE', store: 1, note: 'C3D4' }),
    ev({ ts: T + 5 * m, type: 'PICKUP', store: 1, note: 'C3D4' }),   // 가장 먼저 들고 있던 건
    ev({ ts: T + 6 * m, type: 'ARRIVE', store: 1, note: 'A1B2' }),
    ev({ ts: T + 7 * m, type: 'READY', store: 1, note: 'A1B2' }),
    ev({ ts: T + 8 * m, type: 'PICKUP', store: 1, note: 'A1B2' }),
    ev({ ts: T + 15 * m, type: 'DELIVER', note: 'ZZ99' }),          // 오인식 → C3D4는 뒤에 따로 완료되니 A1B2로
    ev({ ts: T + 20 * m, type: 'DELIVER', note: 'C3D4' }),          // 금액 없음 → 콜 화면 금액
    ev({ ts: T + 22 * m, type: 'OFFER', note: '가게C · 배민', amount: 5000 }),
    ev({ ts: T + 22 * m + 75000, type: 'ACCEPT', note: '가게C · 배민' }),   // 75초 → 콜 화면과 묶임
    ev({ ts: T + 30 * m, type: 'OFFER', note: '가게B · 배민', amount: 6000 }),
    ev({ ts: T + 32 * m, type: 'ACCEPT', note: '가게B · 배민' }),           // 120초 → 안 묶임
    ev({ ts: T + 33 * m, type: 'OFFER', note: '가게B · 배민', amount: 3000 }),
    ev({ ts: T + 34 * m, type: 'REJECT' })
  ]);
  // 3) 3시간 방치된 건, 수락 없는 도착·픽업, 열린 건 없이 완료, 앞 배달 들고 가던 중 수락(go·via)
  cases.push([
    ev({ ts: T, type: 'ACCEPT', note: '가게A · 배민' }),
    ev({ ts: T + 2 * m, type: 'ARRIVE', store: 1, note: 'AAAA' }),           // 이 건은 3시간 넘게 진행 없음
    ev({ ts: T + 4 * H, type: 'ARRIVE', store: 2, note: 'BBB1' }),           // 수락 없이 도착
    ev({ ts: T + 4 * H + 3 * m, type: 'PICKUP', store: 2, note: 'BBB1' }),
    ev({ ts: T + 4 * H + 5 * m, type: 'ACCEPT', note: '가게C · 배민' }),     // 들고 가던 중 수락
    ev({ ts: T + 4 * H + 12 * m, type: 'DELIVER', amount: 3000, note: 'BBB1' }),
    ev({ ts: T + 4 * H + 18 * m, type: 'ARRIVE', store: 3, note: 'CCC2' }),
    ev({ ts: T + 4 * H + 20 * m, type: 'PICKUP', store: 3, note: 'CCC2' }),
    ev({ ts: T + 4 * H + 30 * m, type: 'DELIVER', amount: 4000, note: 'CCC2' }),
    ev({ ts: T + 4 * H + 40 * m, type: 'DELIVER', amount: 2500 }),             // 열린 건 없이 완료(버튼)
    ev({ ts: T + 4 * H + 45 * m, type: 'PICKUP', store: 1 })                   // 짝 없는 픽업
  ]);
  // 4) 2시간 반 멈췄다가 이어진 건(3시간 안 → 같은 건), 3시간 반 멈춘 건(닫힘 → 새 건)
  cases.push([
    ev({ ts: T, type: 'ACCEPT', note: '가게A · 배민' }),
    ev({ ts: T + 2 * m, type: 'ARRIVE', store: 1 }),
    ev({ ts: T + 2 * m + 150 * m, type: 'PICKUP', store: 1 }),             // 2.5시간 뒤 → 이어짐
    ev({ ts: T + 2 * m + 160 * m, type: 'DELIVER', amount: 3000 }),
    ev({ ts: T + 3 * H, type: 'ACCEPT', note: '가게B · 배민' }),
    ev({ ts: T + 3 * H + 2 * m, type: 'ARRIVE', store: 2 }),
    ev({ ts: T + 3 * H + 2 * m + 210 * m, type: 'PICKUP', store: 2 }),     // 3.5시간 뒤 → 닫힌 뒤라 새 건
    ev({ ts: T + 3 * H + 2 * m + 220 * m, type: 'DELIVER', amount: 3500 })
  ]);
  // 5) 같은 가게 2건 중 번호 없는 완료 → 픽업해서 들고 있던 건(뒤에 수락한 건)이 먼저
  cases.push([
    ev({ ts: T, type: 'ACCEPT', note: '가게A · 배민' }),
    ev({ ts: T + 20000, type: 'ACCEPT', note: '가게A · 배민' }),
    ev({ ts: T + 4 * m, type: 'ARRIVE', store: 1, note: 'X1X1' }),
    ev({ ts: T + 6 * m, type: 'PICKUP', store: 1, note: 'Y2Y2' }),
    ev({ ts: T + 14 * m, type: 'DELIVER', store: 1, amount: 3000 })
  ]);
  // 6) 묶음 경계: 앞 건 완료와 다음 건 픽업이 같은 시각이면 묶음(via)이 아님
  cases.push([
    ev({ ts: T, type: 'ACCEPT', note: '가게A · 배민' }),
    ev({ ts: T + 30000, type: 'ACCEPT', note: '가게B · 배민' }),
    ev({ ts: T + 4 * m, type: 'ARRIVE', store: 1, note: 'P1P1' }),
    ev({ ts: T + 5 * m, type: 'PICKUP', store: 1, note: 'P1P1' }),
    ev({ ts: T + 8 * m, type: 'ARRIVE', store: 2, note: 'Q2Q2' }),
    ev({ ts: T + 12 * m, type: 'DELIVER', amount: 3000, note: 'P1P1' }),
    ev({ ts: T + 12 * m, type: 'PICKUP', store: 2, note: 'Q2Q2' }),
    ev({ ts: T + 20 * m, type: 'DELIVER', amount: 3500, note: 'Q2Q2' })
  ]);
  // 7) 쿠팡 6자리: 같은 번호가 이미 붙은 건이 같은 가게 번호 없는 건보다 먼저
  cases.push([
    ev({ ts: T, type: 'ACCEPT', note: '가게A · 쿠팡' }),
    ev({ ts: T + 3 * m, type: 'ARRIVE', store: 1, note: '111111' }),
    ev({ ts: T + 4 * m, type: 'ACCEPT', note: '가게A · 쿠팡' }),
    ev({ ts: T + 6 * m, type: 'PICKUP', store: 1, note: '111111' }),
    ev({ ts: T + 7 * m, type: 'PICKUP', store: 1, note: '222222' }),
    ev({ ts: T + 15 * m, type: 'DELIVER', amount: 2800, note: '222222' }),
    ev({ ts: T + 18 * m, type: 'DELIVER', amount: 3100, note: '111111' })
  ]);
  // 8) 들고 가던 두 건이 같은 시각에 끝남 → 나중 건이 '앞 배달'
  cases.push([
    ev({ ts: T - 10 * m, type: 'ACCEPT', note: '가게A · 배민' }),
    ev({ ts: T - 8 * m, type: 'ARRIVE', store: 1, note: 'X1X1' }),
    ev({ ts: T - 7 * m, type: 'PICKUP', store: 1, note: 'X1X1' }),
    ev({ ts: T - 6 * m, type: 'ACCEPT', note: '가게B · 배민' }),
    ev({ ts: T - 4 * m, type: 'ARRIVE', store: 2, note: 'Y1Y1' }),
    ev({ ts: T - 3 * m, type: 'PICKUP', store: 2, note: 'Y1Y1' }),
    ev({ ts: T, type: 'ACCEPT', note: '가게C · 배민' }),
    ev({ ts: T + 10 * m, type: 'DELIVER', amount: 3000, note: 'X1X1' }),
    ev({ ts: T + 10 * m, type: 'DELIVER', amount: 3000, note: 'Y1Y1' }),
    ev({ ts: T + 15 * m, type: 'ARRIVE', store: 3, note: 'Z1Z1' }),
    ev({ ts: T + 17 * m, type: 'PICKUP', store: 3, note: 'Z1Z1' }),
    ev({ ts: T + 25 * m, type: 'DELIVER', amount: 4000, note: 'Z1Z1' })
  ]);
  const built = cases.map((events, i) => ({ events, stores, points: fakeTrack(T - H, T + 8 * H, 4242 + i) }));
  compare(built, '특수 상황');
});

/* ---------- 주문번호 규칙 ---------- */
const CODE_INPUTS = [
  '1234', '0000', 'ABCD', 'A1B2', 'abcd', '12ab', '123', '12345', '1234567',
  '123456', 'ABCDEF', 'A1B2C3', 'ZZZZZ9', '000000',
  '1234 · 추정', '123456 · 추정', 'ABCDEF · 추정', '1234 · 추정 ', ' 1234', '1234 ', '1234·추정', '1234 · 배민',
  '가게A · 배민', '가게A · 쿠팡 2건 · 묶음:가게A|가게B', '시간초과', 'safe', ''
];

function jsCodeFn() {
  // 앱 buildTrips() 안의 실제 code 함수 줄을 그대로 꺼내 실행한다(복사본 아님).
  const html = fs.readFileSync(INDEX, 'utf8');
  const line = html.split('\n').find(l => l.includes('const code = e =>'));
  assert.ok(line, 'index.html 에서 주문번호 함수(code)를 찾지 못했어요');
  const fn = page.run('(() => { ' + line + ' return code; })()');
  const src = /\/(\^.+\$)\//.exec(line)[1];
  return { fn, src };
}

function kotlinPattern() {
  const kt = fs.readFileSync(path.join(ROOT, 'app', 'src', 'main', 'java', 'com', 'rider', 'log', 'Db.kt'), 'utf8');
  const m = /private val codeRe = Regex\("((?:[^"\\]|\\.)*)"\)/.exec(kt);
  assert.ok(m, 'Db.kt 에서 codeRe 를 찾지 못했어요');
  // Kotlin 문자열 → 실제 패턴 (\\ → \)
  const pat = m[1].replace(/\\(.)/g, '$1');
  // Java 흉내가 Kotlin 과 같으려면 호출 방식도 같아야 한다: find() 후 1번 그룹
  assert.match(kt, /fun orderCode\(note: String\?\): String\? = note\?\.let \{ codeRe\.find\(it\)\?\.groupValues\?\.get\(1\) \}/, 'Db.orderCode() 호출 방식이 바뀌었어요 — OrderCode.java 도 맞춰야 해요');
  return pat;
}

test('주문번호 규칙: 세 곳의 정규식 문자열이 같다', () => {
  const js = jsCodeFn().src;
  const kt = kotlinPattern();
  const p = py({ mode: 'codes', inputs: [] }).pattern;
  assert.equal(kt, js, 'Kotlin(Db.kt)과 JS(index.html) 주문번호 규칙이 달라요');
  assert.equal(p, js, 'Python(analyze.py)과 JS(index.html) 주문번호 규칙이 달라요');
});

test('주문번호 규칙: 같은 입력을 세 곳이 똑같이 읽는다', () => {
  const { fn } = jsCodeFn();
  const js = CODE_INPUTS.map(s => fn({ note: s }));
  const p = py({ mode: 'codes', inputs: CODE_INPUTS }).results;
  const r = spawnSync('java', [path.join(ROOT, 'tools', 'test', 'OrderCode.java')], { input: [kotlinPattern(), ...CODE_INPUTS].join('\n') + '\n', encoding: 'utf8' });
  if (r.error || r.status !== 0) throw new Error('java 실행 실패: ' + (r.error ? r.error.message : r.stderr));
  const kt = r.stdout.split('\n').slice(0, CODE_INPUTS.length).map(x => (x === '<null>' ? null : x));
  CODE_INPUTS.forEach((s, i) => {
    assert.equal(p[i], js[i], `"${s}": Python ${p[i]} / JS ${js[i]}`);
    assert.equal(kt[i], js[i], `"${s}": Kotlin ${kt[i]} / JS ${js[i]}`);
  });
  // 기대값 몇 개를 못 박아 둔다(세 곳이 같이 바뀌어도 알아채도록)
  const want = { '1234': '1234', 'ABCD': 'ABCD', '123456': '123456', 'ABCDEF': null, '1234 · 추정': '1234', '12345': null, 'abcd': null, ' 1234': null, '': null };
  for (const [k, v] of Object.entries(want)) assert.equal(js[CODE_INPUTS.indexOf(k)], v, `"${k}" 기대값 ${v}`);
  // 값이 없을 때(null): 세 곳 모두 "번호 없음"
  assert.equal(fn({ note: null }), null);
});
