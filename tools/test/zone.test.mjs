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
