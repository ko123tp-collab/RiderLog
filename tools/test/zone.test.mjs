// 권역·권 내 수락률 (2026-12-07). 판정 규칙: 픽업지·도착지 중 하나라도 권역 밖이면 권 외, 배민 마트·편의점 콜은 제외.
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { ROOT } from './harness.mjs';

const CODE = `
import json, sys
sys.path.insert(0, ${JSON.stringify(path.join(ROOT, 'tools'))})
import analyze as A
Z = {'dongs': ['역삼동', '논현동'], 'target': 0.8}
G = {'gu': ['강남구'], 'target': 0.9}
P = lambda d, g=None: {'dong': d, 'gu': g, 'out': False}
o = lambda dec, pick, drop, ex=False: {'decision': dec, 'pick': pick, 'drop': drop, 'exempt': ex}
c = A.zone_counts([o('ACCEPT', P('역삼동'), P('논현동')), o('REJECT', P('역삼동'), P('대치동')),
                   o('REJECT', P('서초동'), P('역삼동')), o('REJECT', None, P('논현동')),
                   o('REJECT', P('역삼동'), A.OUTSIDE), o('REJECT', P('논현동'), P('논현동'), True),
                   o(None, P('역삼동'), P('역삼동')), o('CANCEL', P('역삼동'), P('논현동'))], Z, 'baemin')
r = A.zone_rate(dict(c, in_accept=9, in_reject=1, in_cancel=0), 0.8)
# 00:00~05:59(KST) 콜은 수락률에서 빠짐 (2026-12-09): 12/9 01:30 거절, 05:59 수락, 06:00 거절
ts = lambda h, m: int(A.datetime(2026, 12, 9, h, m, tzinfo=A.KST).timestamp() * 1000)
nt = A.zone_counts([dict(o('REJECT', P('역삼동'), P('논현동')), ts=ts(1, 30)), dict(o('ACCEPT', P('역삼동'), P('역삼동')), ts=ts(5, 59)),
                    dict(o('REJECT', P('역삼동'), P('논현동')), ts=ts(6, 0))], Z, 'baemin')
ntc = A.zone_counts([dict(o('REJECT', P('역삼동'), P('논현동')), ts=ts(1, 30))], Z, 'coupang')
r2 = A.zone_rate(dict(c, in_accept=9, in_reject=0, in_cancel=1), 0.8)
print(json.dumps({'c': c, 'r': r, 'r2': r2, 'nt': [nt['night_free'], nt['in_accept'], nt['in_reject']], 'ntc': [ntc['night_free'], ntc['in_reject']],
  'gu': A.zone_class(P('대치동', '강남구'), P('서초동', '서초구'), G),
  'legal': [A.legal_dong('역삼1동'), A.legal_dong('반포본동'), A.legal_dong('양재2동')],
  'br': [(A.branch_place(s) or {}).get('dong') for s in ['버거킹 양재점', '이삭토스트 대치역점', '엽떡 강남역점', 'BHC 강남논현점', '터프커피']],
  'ex': [bool(A.EXEMPT_RE.search(s)) for s in ['B마트 강남논현', 'GS25 역삼점', 'CU 논현점', '이마트24', '마라탕']]}, ensure_ascii=False))
`;

test('권역 판정·권 내 수락률', () => {
  const r = spawnSync('python3', ['-I', '-B', '-c', CODE], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
  const j = JSON.parse(r.stdout);
  assert.deepEqual(j.c, { in_accept: 1, in_reject: 0, in_cancel: 1, out_accept: 0, out_reject: 3, out_cancel: 0,
    exempt_accept: 0, exempt_reject: 1, exempt_cancel: 0, unknown_accept: 0, unknown_reject: 1, unknown_cancel: 0, no_decision: 1, night_free: 0 });
  assert.deepEqual(j.nt, [2, 0, 1]);           // 새벽 2건은 빼고, 06:00 거절만 셈
  assert.deepEqual(j.ntc, [0, 1]);             // 쿠팡은 확인 전이라 새벽도 셈
  assert.equal(j.r.rate, 90);
  assert.equal(j.r.spare_rejects, 1);          // 수락 9건이면 거절 2건까지 80% → 1건 더
  assert.deepEqual([j.r2.rate, j.r2.spare_rejects], [90, 1]);   // 취소도 거절처럼 셈
  assert.equal(j.gu, 'out');
  assert.deepEqual(j.legal, ['역삼동', '반포동', '양재동']);
  assert.deepEqual(j.br, ['양재동', '대치동', null, '논현동', null]);
  assert.deepEqual(j.ex, [true, true, true, true, false]);
});

// 흘림 (2026-12-09 v113, v115): 흘림은 권 내 수락률에 안 들어가고, 흘림마다 다음 배너·다음 확인 콜을 붙여 '확인한 뒤'와 비교.
// '늦게 봄'(남은 3초 미만에 처음 봄)은 흘림 수엔 넣고 비교에선 뺌. 배차 끈 구간은 빈손에서 뺌
const LAPSE = `
import json, sys
sys.path.insert(0, ${JSON.stringify(path.join(ROOT, 'tools'))})
import analyze as A
t0 = int(A.datetime(2026, 12, 9, 20, 0, tzinfo=A.KST).timestamp() * 1000)
E = lambda dt, ty, note=None, amount=None: {'id': dt, 'ts': t0 + dt, 'type': ty, 'note': note, 'amount': amount}
evs = [E(0, 'NOTIFY', '+2초', 1), E(38000, 'LAPSE', None, 1), E(100000, 'NOTIFY', '+1초', 1),
       E(105000, 'OFFER', '가짜국수 · 배민1건 #대기5초 #34초', 4000), E(107000, 'REJECT', '가짜국수 · 거절'),
       E(150000, 'NOTIFY', '+38초', 1), E(152000, 'LAPSE', '늦게 봄', 1),
       E(200000, 'NOTIFY', '추정', 1), E(240000, 'LAPSE', None, 1),
       E(300000, 'DISPATCH_OFF'), E(900000, 'DISPATCH_ON')]
data = {'events': evs, 'store_map': {}, 'shifts': [{'start': t0, 'end': t0 + 3600000}], 'points': [], 'missions': [], 'km': {}}
atlas = A.Atlas(${JSON.stringify(path.join(ROOT, 'app/src/main/assets/atlas/atlas.json'))})
offers = A.offer_places(data, atlas)
c = A.zone_counts(offers, {'dongs': ['역삼동'], 'target': 0.8}, 'baemin')
rows = A.dispatch_rows(data, atlas, None, {}, [])
lr, cr = A.lapse_rows(data, atlas, rows, True)
sm = A.lapse_summary(lr, cr)
mk = A.market(data, A.build_trips(data), atlas, t0 + 3600000, 'baemin')
print(json.dumps({'offers': len(offers), 'counted': sum(v for k, v in c.items() if k != 'night_free'),
  'lapse': [(r['next_banner_s'], r['est'], r['late'], r['next'] and r['next']['fare'], r['state']) for r in lr],
  'confirm': [(r['next_banner_s'], r['next_fare']) for r in cr], 'all': sm['all'], 'ok': A.lapse_ok(data),
  'hour': [(h['free_min'], h['off_min']) for h in mk['hours']]}, ensure_ascii=False))
`;

test('흘림은 수락률 밖·흘림별 다음 콜·배차 끔 제외', () => {
  const r = spawnSync('python3', ['-I', '-B', '-c', LAPSE], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
  const j = JSON.parse(r.stdout);
  assert.equal(j.offers, 1);                    // 콜 제안만 — 흘림 2건은 안 들어감
  assert.equal(j.counted, 1);
  assert.equal(j.ok, true);
  // 두 번째는 늦게 봄(그 뒤 200초 배너까지 48초), 세 번째는 그 뒤 배너 없음·추정
  assert.deepEqual(j.lapse, [[61, false, false, 4000, '빈손'], [48, false, true, null, '빈손'], [null, true, false, null, '빈손']]);
  assert.deepEqual(j.confirm, [[7, null]]);     // 확인한 뒤 다음 배너(150초 NOTIFY − 38초 = 112초)까지 7초
  assert.equal(j.all.lapse, 3);
  assert.equal(j.all.lapse_late, 1);
  assert.equal(j.all.lapse_est, 1);
  assert.equal(j.all.after_lapse_next_s_med, 61); // 늦게 봄(48초)은 비교에서 빠짐
  assert.deepEqual(j.hour, [[50, 10]]);         // 60분 중 배차 끈 10분은 빈손에서 뺌
});

// 상태는 '콜이 온 순간' 기준 (2026-12-09 v116, 마스터: 배너가 떠 있는 동안 완료를 눌러도 배정된 콜은 안 바뀜)
const ARRIVAL = `
import json, sys
sys.path.insert(0, ${JSON.stringify(path.join(ROOT, 'tools'))})
import analyze as A
t0 = int(A.datetime(2026, 12, 9, 20, 0, tzinfo=A.KST).timestamp() * 1000)
E = lambda dt, ty, note=None, amount=None, store=None: {'id': dt, 'ts': t0 + dt, 'type': ty, 'note': note, 'amount': amount, 'store': store}
evs = [E(0, 'ACCEPT', None, 4000, 1), E(120000, 'PICKUP', None, None, 1),
       E(300000, 'NOTIFY', '+2초', 1), E(310000, 'DELIVER', None, 4000, 1),
       E(313000, 'OFFER', '가짜국수 · 배민1건 #대기13초 #18초', 5000, 2),      # 콜은 291초에 뜸(전달 중), 연 건 완료 3초 뒤
       E(900000, 'NOTIFY', '+5초', 2), E(930000, 'LAPSE', None, 2)]           # 흘린 콜은 895초에 뜸
data = {'events': evs, 'store_map': {1: {'id': 1, 'name': '가짜치킨'}}, 'shifts': [{'start': t0, 'end': t0 + 3600000}], 'points': [], 'missions': [], 'km': {}}
atlas = A.Atlas(${JSON.stringify(path.join(ROOT, 'app/src/main/assets/atlas/atlas.json'))})
rows = A.dispatch_rows(data, atlas, None, {}, [])
lr, cr = A.lapse_rows(data, atlas, rows, True)
sm = A.lapse_summary(lr, cr)
print(json.dumps({'r': [(r['state'], r['carrying'], r['state_open'], r['arrive_s']) for r in rows],
  'l': [(r['arrive_time'], r['n']) for r in lr], 'orders': sm['all']['lapse_orders'],
  's': [A.state_at(evs, A.build_trips(data), t0 + b + d)[0] for b in (310000, 120000) for d in (20000, 21000)]}, ensure_ascii=False))
`;

test('상태는 콜이 온 순간 기준·흘림 배너 건수 합', () => {
  const r = spawnSync('python3', ['-I', '-B', '-c', ARRIVAL], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
  const j = JSON.parse(r.stdout);
  assert.deepEqual(j.r, [['전달 가는 중', 1, '완료 직후', 22]]); // 카드 남은 18초 → 22초 전에 뜬 콜, 연 건 완료 3초 뒤(20초 안 = 완료 직후)
  assert.deepEqual(j.l, [['20:14:55', 2]]);                        // NOTIFY 900초 − 5초
  assert.equal(j.orders, 2);
  assert.deepEqual(j.s, ['완료 직후', '빈손', '픽업 직후', '전달 가는 중']); // 완료·픽업 뒤 20초 안 / 21초
});
