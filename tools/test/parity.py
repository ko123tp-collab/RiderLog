#!/usr/bin/env python3
"""parity.test.mjs 도우미: tools/analyze.py 의 실제 함수로 계산해서 JSON 으로 돌려준다.

입력(stdin JSON):
  {"mode": "trips", "cases": [{"events": [...], "stores": [...], "points": [[ts, lat, lng], ...]}]}
  {"mode": "codes", "inputs": ["1234", ...]}
analyze.py 를 고치지 않고 그대로 불러서 쓴다(복사 금지 — 복사하면 검사 의미가 없어진다).
"""
import importlib.util, json, os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location('analyze', os.path.join(HERE, '..', 'analyze.py'))
an = importlib.util.module_from_spec(spec)
spec.loader.exec_module(an)


def summary(trips, points):
    no = {id(t): t.no for t in trips}
    eid = lambda e: e['id'] if e else None
    out = []
    for t in trips:
        out.append({
            'no': t.no, 'store': t.store, 'code': t.code, 'fare': t.fare, 'estimated': t.estimated,
            'offer': eid(t.offer), 'accept': eid(t.accept), 'arrive': eid(t.arrive), 'ready': eid(t.ready),
            'pickup': eid(t.pickup), 'deliver': eid(t.deliver),
            'start': t.start, 'end': t.end, 'go': t.go,
            'prev': no[id(t.prev)] if t.prev else None, 'via': [no[id(x)] for x in t.via],
            # 화면과 같은 값: 소요 = end - go(완료된 건만), 이동 거리 = pathKm(track, go, end)
            'duration': (t.end - t.go) if t.deliver else None,
            'km': round(an.path_km(points, t.go, t.end), 6),
        })
    return out


def main():
    req = json.load(sys.stdin)
    if req['mode'] == 'codes':
        res = [an.code_of({'note': s}) for s in req['inputs']]
        print(json.dumps({'pattern': an.CODE_RE.pattern, 'results': res}, ensure_ascii=False))
        return
    res = []
    for c in req['cases']:
        # 이벤트 순서는 JS 쪽과 똑같이 받은 그대로 (정렬은 load_day 몫이라 여기선 하지 않음)
        data = {'events': c['events'], 'store_map': {s['id']: s for s in c['stores']}}
        pts = sorted(c.get('points') or [], key=lambda p: p[0])
        res.append(summary(an.build_trips(data), pts))
    print(json.dumps(res, ensure_ascii=False))


if __name__ == '__main__':
    main()
