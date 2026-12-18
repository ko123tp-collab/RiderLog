// 실험 퀘스트 (2026-12-17 명세): 체류 구간(Atlas.dwellShift와 같은 규칙)·에피소드 측정·제외 사유·쪽별 집계.
import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { ROOT } from './harness.mjs';

const CODE = `
import json, os, sys, tempfile
sys.path.insert(0, ${JSON.stringify(path.join(ROOT, 'tools'))})
import analyze as A
at = A.Atlas(${JSON.stringify(path.join(ROOT, 'app/src/main/assets/atlas/atlas.json'))})
ts = lambda h, m, s=0: int(A.datetime(2026, 12, 17, h, m, s, tzinfo=A.KST).timestamp() * 1000)
S3 = (37.475531, 127.011507)   # 서초3동 안쪽 칸
B1 = (37.483616, 126.994527)   # 방배1동 안쪽 칸
def pts(a, b, ll, step=30, drift=0.0):
    out, t, i = [], a, 0
    while t <= b:
        out.append([t, ll[0] + drift * i, ll[1]]); t += step * 1000; i += 1
    return out
def day(events, points, shifts=None):
    frm = A.day_from(A.Date(2026, 12, 17))
    return {'shifts': shifts or [{'id': 1, 'start': ts(10, 0), 'end': ts(14, 0)}], 'events': sorted(events, key=lambda e: e['ts']),
            'points': sorted(points), 'store_map': {1: {'id': 1, 'name': '가짜국밥 서초점', 'lat': S3[0], 'lng': S3[1]}},
            'from': frm, 'to': frm + A.DAY, 'km': {}, 'missions': [], 'store_names': {}}
E = lambda h, m, t, **k: dict({'ts': ts(h, m), 'type': t}, **k)
note = lambda **k: json.dumps(dict({'x': 'exp1'}, **k))

# 1) 체류: 서초3동 30분, 밤 23시 점은 주간(06~22) 밖이라 안 셈
d1 = day([], pts(ts(10, 0), ts(10, 30), S3) + pts(ts(23, 0), ts(23, 30), S3))
iv = A.dwell_intervals(d1, [], at)
dw = {k: sum(b - a for a, b in v) / 60000 for k, v in iv.items()}

# 2) 에피소드: 10:40 완료 → 10:45 외곽 콜사 시작(A) → 10:50 배너(흘림) → 10:55 따름 → 11:00 수락 → 11:20 완료 5,000원
st = ts(10, 45)
evs = [E(10, 5, 'ACCEPT', note='가짜국밥 서초점'), E(10, 10, 'PICKUP', store=1, lat=S3[0], lng=S3[1]),
       E(10, 40, 'DELIVER', amount=4000, lat=B1[0], lng=B1[1]),
       E(10, 45, 'EXP', note=note(k='s', st=st, arm='A', dong='방배1동', out=1, to='서초3동', min=7)),
       E(10, 50, 'NOTIFY', note='+1초'), E(10, 51, 'LAPSE'),
       E(10, 55, 'EXP', note=note(k='f', st=st, ok=1)),
       E(11, 0, 'ACCEPT', note='가짜국밥 서초점'), E(11, 5, 'PICKUP', store=1, lat=S3[0], lng=S3[1]),
       E(11, 20, 'DELIVER', amount=5000, lat=S3[0], lng=S3[1])]
# 10:40~11:00 사이 조금씩 움직임 (같은 자리 20분 정차 아님)
ps = pts(ts(10, 0), ts(10, 39), S3) + pts(ts(10, 40), ts(11, 0), B1, drift=0.0003) + pts(ts(11, 1), ts(11, 30), S3)
d2 = day(evs, ps)
zone = {'dongs': ['서초동', '방배동', '역삼동', '우면동', '양재동']}
starts, follow = A.exp_notes(d2['events'], 'exp1')
ep = A.exp_episode(d2, A.build_trips(d2), starts[0], follow, starts, at, zone)

# 3) 제외: 배차 끄기 / 같은 자리 20분 정차 / 단일 후보
d3 = day(evs + [E(10, 52, 'DISPATCH_OFF')], ps)
s3, f3 = A.exp_notes(d3['events'], 'exp1')
ex_dispatch = A.exp_episode(d3, A.build_trips(d3), s3[0], f3, s3, at, zone)['excluded']
ev4 = [dict(e, ts=ts(11, 10)) if e['type'] == 'ACCEPT' and e['ts'] == ts(11, 0) else e for e in evs]
d4 = day(ev4, pts(ts(10, 0), ts(10, 39), S3) + pts(ts(10, 40), ts(11, 10), B1) + pts(ts(11, 11), ts(11, 30), S3))
s4, f4 = A.exp_notes(d4['events'], 'exp1')
ex_stop = A.exp_episode(d4, A.build_trips(d4), s4[0], f4, s4, at, zone)['excluded']
ex_single = A.exp_episode(d2, A.build_trips(d2), dict(starts[0], arm='-', why='single'), follow, starts, at, zone)['excluded']

# 4) 집계: 마스터 기록 파일로 exp_report → A 1건
tmp = tempfile.mkdtemp()
os.makedirs(os.path.join(tmp, 'days'))
raw = {'shifts': d2['shifts'], 'events': d2['events'], 'points': d2['points'], 'km': {}}
json.dump(raw, open(os.path.join(tmp, 'days', '2026-12-17.json'), 'w'))
json.dump([{'id': 1, 'name': '가짜국밥 서초점', 'lat': S3[0], 'lng': S3[1]}], open(os.path.join(tmp, 'stores.json'), 'w'))
zc = {'zones': {'배민 서초A': dict(zone, platform='baemin', target=0.8)}, 'riders': {'master': '배민 서초A'}}
rep = A.exp_report({'id': 'exp1', 'started': '2026-12-17', 'target': 15, 'zone': '배민 서초A'}, tmp, None, zc, at, A.Date(2026, 12, 17))
# 5) 자정 넘는 시간대 (2026-12-18 야간 실험) + riders 지정이면 권역과 상관없이 그 사람만
hrs = [A._in_hours(h, (20, 4)) for h in (19, 20, 23, 0, 3, 4)] + [A._in_hours(h, (6, 22)) for h in (5, 6, 21, 22)]
rep2 = A.exp_report({'id': 'exp1', 'started': '2026-12-17', 'target': 15, 'zone': '배민 강남A', 'riders': ['master']}, tmp, None, dict(zc, zones=dict(zc['zones'], **{'배민 강남A': dict(zone, platform='baemin', target=0.8)})), at, A.Date(2026, 12, 17))
print(json.dumps({'hrs': hrs, 'prog2': rep2['progress'], 'dw': dw, 'ep': ep, 'ex': [ex_dispatch, ex_stop, ex_single], 'prog': rep['progress'], 'arms': rep['arms']['A']}, ensure_ascii=False))
`;

test('실험 퀘스트: 체류·에피소드 측정·제외·집계', () => {
  const r = spawnSync('python3', ['-I', '-B', '-c', CODE], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
  const o = JSON.parse(r.stdout);
  assert.equal(Math.round(o.dw['서초3동']), 30, '서초3동 체류 30분 (밤 점은 빠짐)');
  const ep = o.ep;
  assert.equal(ep.arm, 'A');
  assert.equal(ep.next_min, 15, '콜사 시작 10:45 → 다음 수락 11:00');
  assert.equal(ep.banners, 1);
  assert.equal(ep.lapses, 1);
  assert.equal(ep.rejects, 0);
  assert.equal(ep.followed, true);
  assert.equal(ep.comparable, true, JSON.stringify(ep.excluded));
  assert.equal(ep.gross60, 5000);
  assert.equal(ep.done60, 1);
  assert.equal(ep.first.pick, '서초3동');
  assert.equal(ep.first.fare, 5000);
  assert.equal(ep.reouter60, false);
  assert.deepEqual(o.ex[0], ['배차 끄기']);
  assert.deepEqual(o.ex[1], ['20분 이상 정차']);
  assert.deepEqual(o.ex[2], ['단일 후보']);
  assert.deepEqual(o.prog, { A: 1, B: 0, target: 15 });
  assert.equal(o.arms.next_min_med, 15);
  assert.equal(o.arms.hourly60, 5000);
  assert.deepEqual(o.hrs, [false, true, true, true, true, false, false, true, true, false], '20-4는 자정을 넘김, 6-22는 그대로');
  assert.deepEqual(o.prog2, { A: 1, B: 0, target: 15 }, 'riders 지정 실험은 zones.json 권역이 달라도 그 사람 기록을 셈');
});
