#!/usr/bin/env python3
"""Rider Log 하루 분석 → JSON.

예약 작업(브리핑·지인 리포트)이 매번 새로 짜던 반복 계산을 한곳에 모은다.
계산 기준은 docs/ARCHITECTURE.md "계산 기준"과 앱 원본 함수를 그대로 따른다:
  summary  = index.html stats()  (정산 CSV = Sync.dayRow 와 같은 값)
  trips    = index.html buildTrips()
  동네      = assets/atlas/atlas.json 격자 (Atlas.kt 와 같은 방식)

사용:
  마스터: analyze.py --date 2026-12-03 --data <riderlog-data>
  지인:   analyze.py --date 2026-12-02 --share <riderlog-share> --rider <id>
  [--out 파일]  (없으면 stdout)  [--platform baemin|coupang]  [--atlas 경로]
"""
import argparse, json, math, os, re, sys, time
from datetime import date as Date, datetime, timedelta, timezone

KST = timezone(timedelta(hours=9))
H = 3600_000
DAY = 24 * H
CUT_HOUR = 6
COUNTED = ('OFFER', 'ACCEPT', 'REJECT', 'ARRIVE', 'READY', 'PICKUP', 'DELIVER')
CODE_RE = re.compile(r'^([A-Z0-9]{4}|(?=[0-9A-Z]*\d)[0-9A-Z]{6})(?: · 추정)?$')
GAP_MS = 30 * 60_000      # 인식 구멍: 이벤트 없이 30분 넘게
GAP_MOVE_KM = 1.0         # 그동안 GPS가 이만큼 움직였으면 "움직이는데 기록 없음"
IDLE_MS = 15 * 60_000     # 빈 시간
STOP_MS = 6 * 60_000      # 이만큼 멈춰 있으면 휴식일 수 있음
STOP_M = 50


# ---------- 시간 ----------
def kst(ts):
    return datetime.fromtimestamp(ts / 1000, KST)

def clock(ts):
    return None if ts is None else kst(ts).strftime('%H:%M:%S')

def day_from(d):
    return int(datetime(d.year, d.month, d.day, CUT_HOUR, tzinfo=KST).timestamp() * 1000)

def mins(ms):
    return None if ms is None else round(ms / 60000, 1)


# ---------- 동네 (Atlas.kt Grid) ----------
class Atlas:
    def __init__(self, path):
        a = json.load(open(path, encoding='utf-8'))
        self.lat0, self.lng0, self.dlat, self.dlng = a['lat0'], a['lng0'], a['dlat'], a['dlng']
        self.rows, self.cols, self.grid = a['rows'], a['cols'], a['grid']
        self.names = [d['name'] for d in a['dongs']]

    def dong(self, lat, lng):
        if lat is None or lng is None:
            return None
        r = math.floor((lat - self.lat0) / self.dlat)
        c = math.floor((lng - self.lng0) / self.dlng)
        if r < 0 or r >= self.rows or c < 0 or c >= self.cols:
            return None
        ch = self.grid[r][c]
        return None if ch == '.' else self.names[ord(ch) - 48]


def hav(a, b, c, d):
    R, r = 6371000, math.pi / 180
    x, y = math.sin((c - a) * r / 2), math.sin((d - b) * r / 2)
    return 2 * R * math.asin(math.sqrt(x * x + math.cos(a * r) * math.cos(c * r) * y * y))

def path_km(points, frm, to):
    """index.html pathKm(): 20m~2km 사이 점프만 더함"""
    m, last = 0.0, None
    for p in points:
        if p[0] < frm or p[0] > to:
            continue
        if last is None:
            last = p; continue
        d = hav(last[1], last[2], p[1], p[2])
        if 20 <= d < 2000:
            m += d; last = p
    return m / 1000


# ---------- stats() ----------
def stats(data, frm, to, now):
    work = 0
    for s in data['shifts']:
        a = max(s['start'], frm)
        b = min(now if s.get('end') is None else s['end'], to)
        if b > a:
            work += b - a
    c = {k: 0 for k in COUNTED}
    timeout = 0
    income = paid = 0
    pend = None
    waits = []
    for e in data['events']:
        t = e['type']
        if t not in c:
            continue
        c[t] += 1
        if t == 'REJECT' and e.get('note') and '시간초과' in str(e['note']):
            timeout += 1
        if t == 'DELIVER' and e.get('amount') is not None:
            income += e['amount']; paid += 1
        if t == 'ARRIVE':
            pend = e
        if t == 'PICKUP':
            if pend and e['ts'] - pend['ts'] < H:
                st = e['store'] if e.get('store') is not None else pend.get('store')
                waits.append({'store': store_name(data, st), 'ms': e['ts'] - pend['ts'], 'ts': e['ts']})
            pend = None
    km = sum(v for k, v in (data.get('km') or {}).items() if frm <= int(k) < to) / 1000
    calls = c['ACCEPT'] + c['REJECT']
    wh = work / H
    ok = wh >= 0.1
    return {
        'work_min': mins(work), 'work_h': round(wh, 3),
        'deliver': c['DELIVER'], 'income': income, 'paid': paid, 'unpaid': c['DELIVER'] - paid,
        'offers_screen': c['OFFER'],          # OFFER(콜 제안 화면) 수
        'calls': calls,                       # 콜 수 = 수락 + 거절 (정산 CSV 콜수)
        'accept': c['ACCEPT'], 'reject': c['REJECT'], 'timeout_reject': timeout,
        'arrive': c['ARRIVE'], 'ready': c['READY'], 'pickup': c['PICKUP'],
        'km': round(km, 2),
        'accept_rate': round(c['ACCEPT'] / calls, 3) if calls else None,
        'deliver_per_h': round(c['DELIVER'] / wh, 2) if ok else None,
        'calls_per_h': round(calls / wh, 2) if ok else None,
        'offers_screen_per_h': round(c['OFFER'] / wh, 2) if ok else None,
        'income_per_h': round(income / wh) if ok and paid else None,
        'avg_fare': round(income / paid) if paid else None,
        'income_per_km': round(income / km) if km else None,
        # 조리 대기(요약): 앱 stats() 기준 = 가게 도착 → 바로 다음 픽업, 1시간 미만
        'avg_wait_min': mins(sum(w['ms'] for w in waits) / len(waits)) if waits else None,
        'wait_n': len(waits),
    }


def store_name(data, sid):
    if sid is None:
        return None
    s = data['store_map'].get(sid)
    return s['name'] if s else None


# ---------- buildTrips() ----------
class Trip:
    __slots__ = ('accept', 'offer', 'arrive', 'ready', 'pickup', 'deliver', 'store', 'code',
                 'no', 'start', 'end', 'fare', 'estimated', 'go', 'prev', 'via')

    def __init__(self, store=None, code=None):
        for k in self.__slots__:
            setattr(self, k, None)
        self.store, self.code = store, code

    def get(self, k):
        return getattr(self, k)


def code_of(e):
    n = e.get('note')
    if not n or not isinstance(n, str):
        return None
    m = CODE_RE.match(n)
    return m.group(1) if m else None


def build_trips(data):
    trips, opn, bundles = [], [], []
    evs = data['events']

    def name_of(e):
        nm = store_name(data, e.get('store'))
        if nm:
            return nm
        if e['type'] in ('ACCEPT', 'OFFER') and e.get('note'):
            return str(e['note']).split(' · ')[0]
        return None

    def later_deliver(i, c):
        return any(evs[j]['type'] == 'DELIVER' and code_of(evs[j]) == c for j in range(i + 1, len(evs)))

    def remove(t):
        for i, x in enumerate(opn):
            if x is t:
                del opn[i]; return

    last_offer = None
    for ei, e in enumerate(evs):
        t_ = e['type']
        if t_ == 'OFFER':
            last_offer = e; continue
        if t_ == 'REJECT':
            last_offer = None; continue
        if t_ == 'ACCEPT':
            off = last_offer if last_offer and e['ts'] - last_offer['ts'] < 90000 else None
            t = Trip(name_of(e) or (name_of(off) if off else None))
            t.accept, t.offer = e, off
            bm = re.search(r' · 묶음:(.+)$', e['note']) if e.get('note') else None
            if bm:
                bundles.append({'accept': e, 'stores': bm.group(1).split('|'), 'used': [t.store]})
            trips.append(t); opn.append(t); last_offer = None
            continue
        if t_ not in ('ARRIVE', 'READY', 'PICKUP', 'DELIVER'):
            continue
        k, c, nm = t_.lower(), code_of(e), name_of(e)
        for oi in range(len(opn) - 1, -1, -1):
            x = opn[oi]
            lt = max((x.get(q)['ts'] if x.get(q) else 0) for q in ('accept', 'arrive', 'ready', 'pickup'))
            if lt and e['ts'] - lt > 3 * H:
                del opn[oi]
        same = [x for x in opn if not x.get(k) and x.store == nm] if nm else []
        if c and len(c) == 6:
            t = next((x for x in opn if x.code == c), None) or next((x for x in same if not x.code), None)
            if not t:
                t = Trip(nm); trips.append(t); opn.append(t)
                b = next((b for b in bundles if nm and nm in b['stores'] and nm not in b['used']
                          and e['ts'] - b['accept']['ts'] < 3 * H), None) if nm else None
                if b:
                    t.accept = b['accept']; b['used'].append(nm)
            setattr(t, k, e)
            if not t.code: t.code = c
            if not t.store and nm: t.store = nm
            if t_ == 'DELIVER': remove(t)
            continue
        t = ((next((x for x in opn if x.code == c), None) if c else None)
             or (next((x for x in same if x.pickup), None) if k == 'deliver' else None)
             or next((x for x in same if not x.code or not c), None)
             or next((x for x in opn if not x.get(k) and (not x.code or not c)), None))
        if not t and t_ == 'DELIVER':
            held = [x for x in opn if x.pickup and not x.deliver and not (x.code and later_deliver(ei, x.code))]
            held.sort(key=lambda x: x.pickup['ts'])
            t = held[0] if held else None
        if not t:
            t = Trip(nm); trips.append(t); opn.append(t)
        setattr(t, k, e)
        if c and not t.code: t.code = c
        if not t.store and nm: t.store = nm
        if t_ == 'DELIVER': remove(t)

    for i, t in enumerate(trips):
        t.no = i + 1
        t.start = (t.accept or t.arrive or t.pickup or t.deliver)['ts']
        t.end = (t.deliver or t.pickup or t.arrive or t.accept)['ts']
        if t.deliver and t.deliver.get('amount') is not None:
            t.fare = t.deliver['amount']
        else:
            t.fare = t.offer.get('amount') if t.offer else None
        t.estimated = bool(t.deliver and t.deliver.get('note') and re.search(r' · 추정$', str(t.deliver['note'])))
    for t in trips:
        t.go, t.prev, t.via = t.start, None, []
        reach = (t.arrive or t.pickup or t.deliver or t.accept)['ts']
        for x in trips:
            if x is t or not x.deliver:
                continue
            dt = x.deliver['ts']
            if t.start < dt <= reach and dt >= t.go:
                t.go, t.prev = dt, x
            if t.pickup and t.deliver and t.pickup['ts'] < dt < t.deliver['ts']:
                t.via.append(x)
    return trips


# ---------- 데이터 읽기 ----------
def read_json(p):
    try:
        with open(p, encoding='utf-8-sig') as f:
            return json.load(f)
    except FileNotFoundError:
        return None


def load_day(src, d):
    """근무일 하나. 없으면 None. 앱 load()+sliceEvents()와 같게 이벤트는 근무일 안만."""
    key = d.isoformat()
    if src['kind'] == 'master':
        raw = read_json(os.path.join(src['dir'], 'days', key + '.json'))
        stores = src['stores']
    else:
        raw = read_json(os.path.join(src['dir'], 'riders', src['rider'], 'days', key + '.json'))
        stores = (raw or {}).get('stores') or []
    if raw is None:
        return None
    # 미션: 하루 기록의 missions(앱 2026-12-06~), 없으면 손으로 넣은 missions/<날짜>.json
    missions = raw.get('missions')
    if not missions:
        side = os.path.join(src['dir'], 'missions', key + '.json') if src['kind'] == 'master' else \
            os.path.join(src['dir'], 'riders', src['rider'], 'missions', key + '.json')
        missions = read_json(side) or []
    frm = day_from(d)
    to = frm + DAY
    evs = [e for e in raw.get('events', []) if frm <= e['ts'] < to]
    evs.sort(key=lambda e: (e['ts'], e.get('id', 0)))
    return {'shifts': raw.get('shifts', []), 'events': evs, 'km': raw.get('km') or {},
            'points': sorted(raw.get('points') or [], key=lambda p: p[0]),
            'store_map': {s['id']: s for s in stores}, 'from': frm, 'to': to, 'missions': missions}


def platform_of(data, hint):
    offers = [e for e in data['events'] if e['type'] == 'OFFER']
    if offers:
        empty = sum(1 for e in offers if e.get('amount') is None)
        return 'coupang' if empty > len(offers) / 2 else 'baemin'
    return hint or 'unknown'


# ---------- 데이터 품질 ----------
def quality(data, work_ms, now, missing_status=None):
    if data is None:
        return {'status': missing_status or '없음', 'gaps': [], 'valid': False}
    ends = [(s['start'], now if s.get('end') is None else s['end']) for s in data['shifts']]
    anchors = sorted(e['ts'] for e in data['events'] if e['type'] in COUNTED)
    gaps = []
    for a, b in ends:
        marks = [a] + [t for t in anchors if a <= t <= b] + [b]
        for p, q in zip(marks, marks[1:]):
            if q - p > GAP_MS:
                km = path_km(data['points'], p, q)
                if km >= GAP_MOVE_KM:
                    gaps.append({'from': clock(p), 'to': clock(q), 'min': mins(q - p), 'km': round(km, 2)})
    if not data['shifts']:
        status = '운행 없음'
    elif not anchors:
        status = '인식 안 됨' if data['points'] else '이벤트 없음'
    elif gaps:
        status = '부분 기록'
    else:
        status = '정상'
    c = lambda t: sum(1 for e in data['events'] if e['type'] == t)
    accept_low = c('DELIVER') > 0 and c('ACCEPT') < c('DELIVER') / 2
    # 유효 근무일(기준선에 넣는 날): 정상 + 2시간 이상 + 수락 기록이 완료의 절반 이상
    return {'status': status, 'gaps': gaps, 'accept_low': accept_low,
            'valid': status == '정상' and work_ms >= 2 * H and not accept_low}


# ---------- 30분 칸 ----------
def slots30(data, atlas, now):
    frm = data['from']
    rows = {}

    def row(ts):
        i = int((ts - frm) // (30 * 60_000))
        if i not in rows:
            rows[i] = {'slot': kst(frm + i * 30 * 60_000).strftime('%H:%M'), 'work_min': 0.0,
                       'offers_screen': 0, 'calls': 0, 'accept': 0, 'reject': 0,
                       'deliver': 0, 'income': 0, '_dong': {}}
        return rows[i]

    for s in data['shifts']:
        a, b = max(s['start'], frm), min(now if s.get('end') is None else s['end'], data['to'])
        t = a
        while t < b:
            nxt = min(b, frm + (int((t - frm) // 1800000) + 1) * 1800000)
            row(t)['work_min'] += (nxt - t) / 60000
            t = nxt
    for e in data['events']:
        t = e['type']
        if t not in COUNTED:
            continue
        r = row(e['ts'])
        if t == 'OFFER': r['offers_screen'] += 1
        if t in ('ACCEPT', 'REJECT'): r['calls'] += 1; r['accept' if t == 'ACCEPT' else 'reject'] += 1
        if t == 'DELIVER':
            r['deliver'] += 1
            if e.get('amount') is not None: r['income'] += e['amount']
    for p in data['points']:
        if data['from'] <= p[0] < data['to']:
            dn = atlas.dong(p[1], p[2])
            if dn:
                d = row(p[0])['_dong']; d[dn] = d.get(dn, 0) + 1
    out = []
    for i in sorted(rows):
        r = rows[i]
        dg = r.pop('_dong')
        r['dong'] = max(dg, key=dg.get) if dg else None
        r['work_min'] = round(r['work_min'], 1)
        if r['work_min'] or r['calls'] or r['deliver'] or r['offers_screen']:
            out.append(r)
    return out


def km_by_hour(data):
    return [{'hour': kst(int(k)).strftime('%H:00'), 'km': round(v / 1000, 2)}
            for k, v in sorted(data['km'].items(), key=lambda kv: int(kv[0]))
            if data['from'] <= int(k) < data['to']]


# ---------- 건별 / 빈 시간 / 동네 ----------
def loc(data, e):
    if e is None:
        return None, None
    if e.get('lat') is not None:
        return e['lat'], e['lng']
    s = data['store_map'].get(e.get('store'))
    return (s.get('lat'), s.get('lng')) if s else (None, None)


def trip_rows(data, trips, atlas):
    out = []
    for t in trips:
        pe = t.arrive or t.pickup
        wait = None
        if t.arrive and t.pickup:
            wait = t.pickup['ts'] - t.arrive['ts']
        out.append({
            'no': t.no, 'store': t.store,
            'pickup_dong': atlas.dong(*loc(data, pe)) if pe else None,
            'drop_dong': atlas.dong(*loc(data, t.deliver)) if t.deliver else None,
            'accept': clock(t.accept and t.accept['ts']), 'go': clock(t.go),
            'arrive': clock(t.arrive and t.arrive['ts']), 'pickup': clock(t.pickup and t.pickup['ts']),
            'deliver': clock(t.deliver and t.deliver['ts']),
            'to_store_min': mins(t.arrive['ts'] - t.go) if t.arrive and t.accept else None,
            # 조리 대기(건별): 그 주문의 가게 도착 → 그 주문의 픽업. 0초·1시간 이상은 정상 값에서 뺌
            'wait_min': mins(wait) if wait is not None and 0 < wait < H else None,
            'wait_odd': wait is not None and not (0 < wait < H),
            'deliver_min': mins(t.deliver['ts'] - t.pickup['ts']) if t.pickup and t.deliver else None,
            'fare': t.fare, 'estimated': t.estimated,
            'bundle_with': [x.no for x in t.via], 'after': t.prev.no if t.prev else None,
            'done': t.deliver is not None,
        })
    return out


def stopped_max(points, frm, to):
    best, anc = 0, None
    for p in points:
        if p[0] < frm or p[0] > to:
            continue
        if anc is None or hav(anc[1], anc[2], p[1], p[2]) > STOP_M:
            anc = p
        best = max(best, p[0] - anc[0])
    return best


def idle_gaps(data, trips, atlas, now):
    """완료 시점에 들고 있는 주문이 없으면 → 다음 수락까지 (근무 중일 때만)"""
    accepts = sorted(e['ts'] for e in data['events'] if e['type'] == 'ACCEPT')
    shifts = [(s['start'], now if s.get('end') is None else s['end']) for s in data['shifts']]
    out = []
    for t in trips:
        if not t.deliver:
            continue
        T = t.deliver['ts']
        if any(x is not t and x.start < T and (x.deliver is None or x.deliver['ts'] > T) and x.end > T for x in trips):
            continue
        sh = next(((a, b) for a, b in shifts if a <= T <= b), None)
        if not sh:
            continue
        # 다음 수락까지. 수락 인식이 빠져 다음 건이 먼저 시작되면 그 건 시작(가게 도착 등)까지만
        nxt = next((a for a in accepts if a > T), None)
        nxt_trip = min((x.start for x in trips if x.start > T), default=None)
        end, until = sh[1], 'shift_end'
        if nxt_trip is not None and nxt_trip <= end:
            end, until = nxt_trip, 'next_trip'
        if nxt is not None and nxt <= end:
            end, until = nxt, 'accept'
        acc = next((e for e in data['events'] if e['type'] == 'ACCEPT' and e['ts'] == end), None)
        out.append({'from': clock(T), 'to': clock(end), 'min': mins(end - T), 'until': until,
                    'dong': atlas.dong(*loc(data, t.deliver)),
                    'next_dong': atlas.dong(*loc(data, acc)) if acc else None,
                    'moved_km': round(path_km(data['points'], T, end), 2),
                    'stop_max_min': mins(stopped_max(data['points'], T, end))})
    return out


def group_waits(trows):
    g = {}
    for r in trows:
        if r['store'] and r['wait_min'] is not None:
            g.setdefault(r['store'], []).append(r['wait_min'])
    return sorted(({'store': k, 'n': len(v), 'avg_min': round(sum(v) / len(v), 1), 'max_min': max(v)}
                   for k, v in g.items()), key=lambda x: -x['avg_min'])


def dong_table(trows, idles):
    g = {}
    for r in trows:
        if r['pickup_dong']:
            g.setdefault(r['pickup_dong'], {'dong': r['pickup_dong'], 'pickups': 0, 'drops': 0, '_next': []})['pickups'] += 1
        if r['drop_dong']:
            g.setdefault(r['drop_dong'], {'dong': r['drop_dong'], 'pickups': 0, 'drops': 0, '_next': []})['drops'] += 1
    for i in idles:
        if i['dong'] and i['until'] == 'accept':
            g.setdefault(i['dong'], {'dong': i['dong'], 'pickups': 0, 'drops': 0, '_next': []})['_next'].append(i['min'])
    out = []
    for v in g.values():
        n = v.pop('_next')
        v['next_call_n'] = len(n)
        v['next_call_avg_min'] = round(sum(n) / len(n), 1) if n else None
        out.append(v)
    return sorted(out, key=lambda x: -(x['pickups'] + x['drops']))




# ---------- 배달 미션 (앱 missionState()와 같은 규칙) ----------
def mission_accept(t, evs):
    """그 건의 수락 시각과 근거. 수락 기록 → 60분 안 같은 금액 콜 → 건 시작"""
    if t.accept:
        return t.accept['ts'], 'accept'
    fare = t.deliver.get('amount') if t.deliver else None
    at = None
    if fare is not None:
        for e in evs:
            if e['ts'] > t.start:
                break
            if e['type'] == 'OFFER' and e.get('amount') == fare and t.start - e['ts'] < H:
                at = e['ts']
    return (at, 'fare') if at is not None else (t.start, 'start')


def mission_analysis(data, trips, atlas, now):
    """미션마다: 셈한 건, 달성 여부·시각, 30분 흐름, 시간대 안 빈손·거절, 못 깬 이유 단서"""
    out = []
    evs = data['events']
    shifts = [(x['start'], now if x.get('end') is None else x['end']) for x in data['shifts']]
    done = [t for t in trips if t.deliver]
    acc = {id(t): mission_accept(t, evs) for t in done}
    for m in sorted(data.get('missions') or [], key=lambda m: m.get('from', 0)):
        a, b = m.get('from'), m.get('to')
        if not a or not b or b <= a:
            continue
        tiers = sorted([tuple(x) for x in (m.get('tiers') or []) if len(x) == 2], key=lambda x: x[0])
        top = tiers[-1] if tiers else (0, 0)
        counted = sorted((t for t in done if a <= acc[id(t)][0] < b), key=lambda t: t.deliver['ts'])
        own = len(counted)
        off = m.get('prog')
        n = own if off is None else (off if (m.get('progTs') or 0) >= b else max(off, own))
        got = max([w for k, w in tiers if n >= k] or [0])
        need = top[0]
        achieved_at = clock(counted[need - 1].deliver['ts']) if need and own >= need else None
        work = sum(max(0, min(y, b) - max(x, a)) for x, y in shifts)
        # 바쁜 시간(건 시작~완료의 합집합)을 시간대 안에서 빼면 빈손
        busy, cur = 0, None
        for x, y in sorted((max(t.start, a), min(t.deliver['ts'], b)) for t in done if t.start < b and t.deliver['ts'] > a):
            if cur and x <= cur[1]:
                cur[1] = max(cur[1], y)
            else:
                if cur:
                    busy += cur[1] - cur[0]
                cur = [x, y]
        if cur:
            busy += cur[1] - cur[0]
        idle = max(0, work - busy)
        slots = []
        k = a
        while k < b:
            e = min(k + 30 * 60000, b)
            slots.append({'from': clock(k), 'to': clock(e),
                          'offers': sum(1 for x in evs if x['type'] == 'OFFER' and k <= x['ts'] < e),
                          'rejects': sum(1 for x in evs if x['type'] == 'REJECT' and k <= x['ts'] < e),
                          'accepted': sum(1 for t in done if k <= acc[id(t)][0] < e),
                          'counted_total': sum(1 for t in counted if acc[id(t)][0] < e)})
            k = e
        hrs = (b - a) / H
        pre = [t for t in done if a - 15 * 60000 <= acc[id(t)][0] < a]
        out.append({
            'app': m.get('app'), 'from': clock(a), 'to': clock(b), 'tiers': [list(x) for x in tiers],
            'src': m.get('src'), 'official': off, 'official_seen': clock(m.get('progTs')) if m.get('progTs') else None,
            'count': n, 'count_own': own, 'need': need, 'achieved': bool(got), 'bonus': got,
            'achieved_at': achieved_at, 'short': max(0, need - n),
            'need_per_h': round(need / hrs, 1) if hrs else None,
            'did_per_h': round(own / (work / H), 1) if work >= 10 * 60000 else None,
            'worked_min': mins(work), 'window_min': mins(b - a), 'idle_min': mins(idle),
            'after_end': sum(1 for t in counted if t.deliver['ts'] > b),
            'pre_window': [{'store': t.store, 'accept': clock(acc[id(t)][0])} for t in pre],
            'basis': {k2: sum(1 for t in counted if acc[id(t)][1] == k2) for k2 in ('accept', 'fare', 'start')},
            'trips': [{'no': t.no, 'store': t.store, 'accept': clock(acc[id(t)][0]), 'deliver': clock(t.deliver['ts']),
                       'basis': acc[id(t)][1], 'pickup_dong': atlas.dong(*loc(data, t.arrive or t.pickup)) if (t.arrive or t.pickup) else None}
                      for t in counted],
            'slots30': slots,
        })
    return out



# ---------- 시장 지표 (2026-12-07): 콜이 언제·어디서 얼마나 빨리 붙었나 ----------
# 시간당 수입은 시장과 사람 행동(묶음·쉼·이동)이 섞인 숫자라, 콜의 추이는 빈손 시간과
# '빈손이 된 뒤 다음 일까지 걸린 시간'으로 본다. 수입은 일한 시간(수락→완료)만큼 시간대에 나눠 '내 효율'로만.
# 배민·쿠팡은 가게·손님이 달라 합치지 않는다(platform 같이 기록).
EST_BEFORE_MS = 20 * 60000   # 추정한 수락 시각은 가게 도착(없으면 픽업·완료) 20분 전보다 앞서지 않게
SPAN_CAP_MS = 90 * 60000     # 수락→완료가 90분을 넘으면 마지막 90분에만 나눔(방치·오인식 기록 대비)
WAIT_CAP_MS = 90 * 60000     # 빈손→다음 일이 90분 넘으면 쉼으로 보고 대기 표본에서 뺌


def work_span(t, evs):
    """그 건에 매달린 시간 (시작, 끝, 수락 추정 여부)"""
    a, basis = mission_accept(t, evs)
    end = t.deliver['ts']
    if basis != 'accept':
        first = (t.arrive or t.pickup or t.deliver)['ts']
        a = max(a, first - EST_BEFORE_MS)
    a = max(a, end - SPAN_CAP_MS)
    return min(a, end), end, basis != 'accept'


def hour_key(ts):
    return kst(ts).strftime('%H:00')


def split_hours(a, b, fn):
    k = a
    while k < b:
        e = min(b, (k // H + 1) * H)
        fn(hour_key(k), k, e)
        k = e


def market(data, trips, atlas, now, platform):
    evs = data['events']
    shifts = [(x['start'], now if x.get('end') is None else x['end']) for x in data['shifts']]
    done = [t for t in trips if t.deliver]
    spans = [(t,) + work_span(t, evs) for t in done]
    hours = {}

    def hk(k):
        return hours.setdefault(k, {'hour': k, 'work_min': 0.0, 'free_min': 0.0, 'offers': 0, 'fares': [],
                                    'waits': [], 'income_alloc': 0.0, 'deliver_alloc': 0.0, 'deliver_done': 0,
                                    'est_income': 0.0})
    for x, y in shifts:
        split_hours(x, y, lambda k, a, b: hk(k).__setitem__('work_min', hk(k)['work_min'] + (b - a) / 60000))
    # 바쁜 시간(어느 건이든 들고 있거나 가게로 가는 중)의 합집합 → 근무 중 나머지가 빈손
    busy = []
    for _, a, b, _e in sorted(spans, key=lambda z: z[1]):
        if busy and a <= busy[-1][1]:
            busy[-1][1] = max(busy[-1][1], b)
        else:
            busy.append([a, b])
    for x, y in shifts:
        cur = x
        for a, b in busy:
            if b <= cur or a >= y:
                continue
            if a > cur:
                split_hours(cur, min(a, y), lambda k, p, q: hk(k).__setitem__('free_min', hk(k)['free_min'] + (q - p) / 60000))
            cur = max(cur, b)
        if cur < y:
            split_hours(cur, y, lambda k, p, q: hk(k).__setitem__('free_min', hk(k)['free_min'] + (q - p) / 60000))
    for e in evs:
        if e['type'] == 'OFFER' and any(x <= e['ts'] < y for x, y in shifts):
            h = hk(hour_key(e['ts']))
            h['offers'] += 1
            if platform == 'baemin' and e.get('amount'):
                h['fares'].append(e['amount'])
    for t, a, b, est in spans:
        fare = t.deliver.get('amount') or 0
        hk(hour_key(b))['deliver_done'] += 1
        L = max(b - a, 1)

        def give(k, p, q):
            w = (q - p) / L
            h = hk(k)
            h['income_alloc'] += fare * w
            h['deliver_alloc'] += w
            if est:
                h['est_income'] += fare * w
        if b > a:
            split_hours(a, b, give)
        else:
            give(hour_key(b), b - 1, b)
    # 빈손이 된 순간 → 다음 일 시작 (같은 운행 안에서만). 시간대·동네는 빈손이 시작된 곳
    dongs = {}
    ends = {}
    for t, a, b, _e in spans:
        ends.setdefault(b, t)
    for i in range(len(busy) - 1):
        f0, f1 = busy[i][1], busy[i + 1][0]
        if not any(x <= f0 and f1 <= y for x, y in shifts) or f1 - f0 > WAIT_CAP_MS:
            continue
        w = round((f1 - f0) / 60000, 1)
        hk(hour_key(f0))['waits'].append(w)
        t = ends.get(f0)
        dg = atlas.dong(*loc(data, t.deliver)) if t else None
        if dg:
            dd = dongs.setdefault(dg, {'dong': dg, 'waits': [], 'hours': {}})
            dd['waits'].append(w)
            dd['hours'].setdefault(hour_key(f0)[:2], []).append(w)
    out_h = []
    for k in sorted(hours, key=lambda k: (int(k[:2]) < 6, k)):
        h = hours[k]
        wm, fm = h['work_min'], h['free_min']
        if wm < 1 and not h['deliver_done']:
            continue
        ws = sorted(h['waits'])
        out_h.append({
            'hour': k, 'work_min': round(wm, 1), 'short': wm < 20,
            'free_min': round(fm, 1), 'free_pct': round(fm / wm * 100) if wm >= 1 else None,
            'offers': h['offers'], 'offers_per_free_h': round(h['offers'] / (fm / 60), 1) if fm >= 15 else None,
            'fare_avg': round(sum(h['fares']) / len(h['fares'])) if h['fares'] else None,
            'wait_next_med': ws[len(ws) // 2] if ws else None, 'wait_n': len(ws), 'waits': ws,
            'income_alloc': round(h['income_alloc']), 'deliver_alloc': round(h['deliver_alloc'], 1),
            'deliver_done': h['deliver_done'],
            'rate_alloc': round(h['income_alloc'] / (wm / 60)) if wm >= 20 else None,
            'est_pct': round(h['est_income'] / h['income_alloc'] * 100) if h['income_alloc'] else 0,
        })
    out_d = []
    for dd in sorted(dongs.values(), key=lambda d: -len(d['waits'])):
        ws = sorted(dd['waits'])
        out_d.append({'dong': dd['dong'], 'wait_n': len(ws), 'wait_next_med': ws[len(ws) // 2],
                      'wait_next_avg': round(sum(ws) / len(ws), 1),
                      'by_hour': {h: v for h, v in sorted(dd['hours'].items())}})
    return {'platform': platform, 'hours': out_h, 'by_dong': out_d}

# ---------- 하루 ----------
def analyze_day(src, d, atlas, now, hint, deep=True):
    data = load_day(src, d)
    if data is None:
        miss = '없음'
        if src['kind'] == 'share' and src.get('last') is not None and src['last'] < day_from(d) + DAY:
            miss = '미수집'
        return {'date': d.isoformat(), 'quality': quality(None, 0, now, miss)}, None
    s = stats(data, data['from'], data['to'], now)
    q = quality(data, s['work_min'] * 60000, now)
    out = {'date': d.isoformat(), 'weekday': '월화수목금토일'[d.weekday()],
           'platform': platform_of(data, hint), 'quality': q, 'summary': s}
    if deep:
        trips = build_trips(data)
        trows = trip_rows(data, trips, atlas)
        idles = idle_gaps(data, trips, atlas, now)
        out['shifts'] = [{'start': clock(x['start']), 'end': clock(x.get('end'))} for x in data['shifts']]
        out['slots30'] = slots30(data, atlas, now)
        out['km_by_hour'] = km_by_hour(data)
        out['trips'] = trows
        out['bundle_n'] = sum(1 for r in trows if r['bundle_with'])
        out['idle'] = [i for i in idles if i['min'] >= IDLE_MS / 60000]
        out['waits_by_store'] = group_waits(trows)
        out['dongs'] = dong_table(trows, idles)
        out['market'] = market(data, trips, atlas, now, out['platform'])
        if data.get('missions'):
            data['platform'] = out['platform']
            out['missions'] = mission_analysis(data, trips, atlas, now)
    return out, data


def budget(data, trips, s, now):
    """시간 장부: 근무 시간 = 들고 있는 시간(주문 처리, 묶음은 겹친 만큼 한 번만) + 빈손 시간(쉰 시간 포함)"""
    shifts = [(x['start'], now if x.get('end') is None else x['end']) for x in data['shifts']]
    iv = []
    for t in trips:
        for a, b in shifts:
            lo, hi = max(t.start, a), min(t.end, b)
            if hi > lo:
                iv.append((lo, hi))
    busy, cur = 0, None
    for lo, hi in sorted(iv):
        if cur and lo <= cur[1]:
            cur[1] = max(cur[1], hi)
        else:
            if cur:
                busy += cur[1] - cur[0]
            cur = [lo, hi]
    if cur:
        busy += cur[1] - cur[0]
    parts = {'to_store': [], 'wait': [], 'deliver': []}
    for t in trips:
        if t.arrive and t.accept:
            parts['to_store'].append(t.arrive['ts'] - t.go)
        if t.arrive and t.pickup and 0 < t.pickup['ts'] - t.arrive['ts'] < H:
            parts['wait'].append(t.pickup['ts'] - t.arrive['ts'])
        if t.pickup and t.deliver:
            parts['deliver'].append(t.deliver['ts'] - t.pickup['ts'])
    return {'work_min': s['work_min'], 'busy_min': mins(busy), 'empty_min': round(s['work_min'] - mins(busy), 1),
            'deliver': s['deliver'], 'paid': s['paid'], 'income': s['income'],
            'offers_screen': s['offers_screen'], 'n_parts': {k: len(v) for k, v in parts.items()},
            'sum_parts': {k: mins(sum(v)) for k, v in parts.items()}}


def add_budget(a, b):
    out = dict(a)
    for k in ('work_min', 'busy_min', 'empty_min', 'deliver', 'paid', 'income', 'offers_screen'):
        out[k] = a[k] + b[k]
    out['n_parts'] = {k: a['n_parts'][k] + b['n_parts'][k] for k in a['n_parts']}
    out['sum_parts'] = {k: a['sum_parts'][k] + b['sum_parts'][k] for k in a['sum_parts']}
    return out


def rates(b):
    """장부 → 비교용 비율. 완료 1건당 분(빈손/처리), 시간당 수입, 단가"""
    dn = b['deliver'] or 0
    r = {'income_per_h': round(b['income'] / (b['work_min'] / 60)) if b['work_min'] else None,
         'deliver_per_h': round(dn / (b['work_min'] / 60), 2) if b['work_min'] else None,
         'offers_screen_per_h': round(b['offers_screen'] / (b['work_min'] / 60), 2) if b['work_min'] else None,
         'avg_fare': round(b['income'] / b['paid']) if b['paid'] else None,
         'empty_min_per_deliver': round(b['empty_min'] / dn, 2) if dn else None,
         'busy_min_per_deliver': round(b['busy_min'] / dn, 2) if dn else None}
    for k, n in b['n_parts'].items():
        r[k + '_avg_min'] = round(b['sum_parts'][k] / n, 2) if n else None
    return r


def diagnose(today, base, label):
    """오늘과 기준의 시급 차이를 항목별로 나눔.
    effect_won = '그 항목만 기준 수준이었다면 시급이 얼마였을지'와 실제 시급의 차이(+면 오늘 그 항목이 시급을 올림).
    항목끼리 서로 영향을 줘서 합이 정확히 total_diff와 같지는 않음(residual로 표시)."""
    t, b = rates(today), rates(base)
    if not (t['income_per_h'] and b['income_per_h'] and t['empty_min_per_deliver'] is not None
            and b['empty_min_per_deliver'] is not None and t['avg_fare'] and b['avg_fare']):
        return {'label': label, 'today': t, 'base': b, 'effects': None, 'note': '비교할 수 없음(완료·수입 부족)'}
    fare_ratio = today['income'] / today['deliver']  # 완료 1건당 수입(금액 미입력 포함)

    def iph(empty, busy, fare):
        return 60 / (empty + busy) * fare

    e0, u0 = t['empty_min_per_deliver'], t['busy_min_per_deliver']
    e1, u1 = b['empty_min_per_deliver'], b['busy_min_per_deliver']
    f1 = fare_ratio * b['avg_fare'] / t['avg_fare']
    actual = iph(e0, u0, fare_ratio)
    eff = [
        {'item': '빈손 시간(완료 1건당, 콜 기다림·이동·휴식 포함)', 'today': e0, 'base': e1, 'unit': '분',
         'effect_won': round(actual - iph(e1, u0, fare_ratio))},
        {'item': '주문 처리 시간(완료 1건당, 가게까지+조리 대기+배달, 묶음 겹침은 한 번만)', 'today': u0, 'base': u1, 'unit': '분',
         'effect_won': round(actual - iph(e0, u1, fare_ratio))},
        {'item': '건당 단가', 'today': t['avg_fare'], 'base': b['avg_fare'], 'unit': '원',
         'effect_won': round(actual - iph(e0, u0, f1))},
    ]
    eff.sort(key=lambda x: x['effect_won'])
    total = t['income_per_h'] - b['income_per_h']
    parts = []
    for k, nm in (('to_store', '가게까지'), ('wait', '조리 대기'), ('deliver', '배달 이동')):
        a, c = t.get(k + '_avg_min'), b.get(k + '_avg_min')
        parts.append({'item': nm, 'today': a, 'base': c, 'diff_min': round(a - c, 2) if a is not None and c is not None else None})
    op = None
    if t['offers_screen_per_h'] is not None and b['offers_screen_per_h']:
        op = round((t['offers_screen_per_h'] / b['offers_screen_per_h'] - 1) * 100)
    return {'label': label, 'base_days': base.get('days'), 'total_diff_won': total,
            'effects': eff, 'residual_won': total - sum(x['effect_won'] for x in eff),
            'busy_parts_avg_min': parts, 'offers_screen_per_h_pct': op, 'today': t, 'base': b}


def baseline(src, d, atlas, now, hint):
    days, agg, slots, mkt = [], {}, {}, {}
    bsum, same_b = None, None
    for i in range(1, 15):
        dd = d - timedelta(days=i)
        r, data = analyze_day(src, dd, atlas, now, hint, deep=False)
        if data is None:
            continue
        s = r['summary']
        days.append({'date': r['date'], 'weekday': r['weekday'], 'status': r['quality']['status'],
                     'valid': r['quality']['valid'], 'work_min': s['work_min'], 'deliver': s['deliver'],
                     'income': s['income'], 'income_per_h': s['income_per_h'], 'deliver_per_h': s['deliver_per_h'],
                     'calls_per_h': s['calls_per_h'], 'offers_screen_per_h': s['offers_screen_per_h'],
                     'avg_fare': s['avg_fare'], 'km': s['km']})
        if i == 7 or r['quality']['valid']:
            bd = budget(data, build_trips(data), s, now)
            if i == 7:
                same_b = dict(bd, valid=r['quality']['valid'], date=r['date'])
            if r['quality']['valid']:
                bsum = bd if bsum is None else add_budget(bsum, bd)
                bsum['days'] = bsum.get('days', 0) + 1
        if not r['quality']['valid']:
            continue
        for k in ('work_min', 'deliver', 'income', 'calls', 'offers_screen', 'km', 'paid'):
            agg[k] = agg.get(k, 0) + s[k]
        # 시장 지표 누적(같은 사람·같은 플랫폼의 최근 유효일): 시간대별 빈손 비율·다음 콜 대기
        if r.get('platform') == hint or hint is None:
            for mh in market(data, build_trips(data), atlas, now, r.get('platform'))['hours']:
                m = mkt.setdefault(mh['hour'], {'days': 0, 'work_min': 0.0, 'free_min': 0.0, 'offers': 0, 'waits': []})
                m['days'] += 1
                m['work_min'] += mh['work_min']
                m['free_min'] += mh['free_min']
                m['offers'] += mh['offers']
                m['waits'] += mh['waits']
        for sl in slots30(data, atlas, now):
            a = slots.setdefault(sl['slot'], {'days': 0, 'work_min': 0, 'offers_screen': 0, 'calls': 0, 'deliver': 0, 'income': 0})
            a['days'] += 1
            for k in ('work_min', 'offers_screen', 'calls', 'deliver', 'income'):
                a[k] += sl[k]
    valid = [x for x in days if x['valid']]
    avg = None
    if valid:
        wh = agg['work_min'] / 60
        avg = {'days': len(valid),
               'deliver_per_h': round(agg['deliver'] / wh, 2), 'calls_per_h': round(agg['calls'] / wh, 2),
               'offers_screen_per_h': round(agg['offers_screen'] / wh, 2), 'income_per_h': round(agg['income'] / wh),
               'avg_fare': round(agg['income'] / agg['paid']) if agg['paid'] else None,
               'income_per_km': round(agg['income'] / agg['km']) if agg['km'] else None}
    per_slot = []
    for k in sorted(slots, key=lambda k: (int(k[:2]) - CUT_HOUR) % 24 * 60 + int(k[3:])):
        a = slots[k]
        h = a['work_min'] / 60
        per_slot.append({'slot': k, 'days': a['days'], 'work_min': round(a['work_min'], 1),
                         'offers_screen_per_h': round(a['offers_screen'] / h, 2) if h >= 0.1 else None,
                         'calls_per_h': round(a['calls'] / h, 2) if h >= 0.1 else None,
                         'deliver_per_h': round(a['deliver'] / h, 2) if h >= 0.1 else None,
                         'income_per_h': round(a['income'] / h) if h >= 0.1 else None})
    same = (d - timedelta(days=7)).isoformat()
    return {'range': [(d - timedelta(days=14)).isoformat(), (d - timedelta(days=1)).isoformat()],
            'valid_days': len(valid), 'avg': avg, 'same_weekday': next((x for x in days if x['date'] == same), None),
            'days': days, 'slots30': per_slot, '_bsum': bsum, '_same': same_b,
            'market_hours': [{'hour': k, 'days': m['days'], 'free_pct': round(m['free_min'] / m['work_min'] * 100) if m['work_min'] >= 1 else None,
                              'offers_per_free_h': round(m['offers'] / (m['free_min'] / 60), 1) if m['free_min'] >= 15 else None,
                              'wait_next_med': sorted(m['waits'])[len(m['waits']) // 2] if m['waits'] else None, 'wait_n': len(m['waits'])}
                             for k, m in sorted(mkt.items(), key=lambda kv: (int(kv[0][:2]) < 6, kv[0]))]}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--date', required=True)
    ap.add_argument('--data', help='riderlog-data 폴더 (마스터)')
    ap.add_argument('--share', help='riderlog-share 폴더 (지인)')
    ap.add_argument('--rider')
    ap.add_argument('--platform', choices=['baemin', 'coupang'], help='OFFER가 없을 때 쓸 플랫폼')
    ap.add_argument('--atlas', default=os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                                    '..', 'app', 'src', 'main', 'assets', 'atlas', 'atlas.json'))
    ap.add_argument('--now', type=int, help='끝 안 난 운행의 기준 시각(ms). 기본은 지금')
    ap.add_argument('--out')
    a = ap.parse_args()
    d = Date.fromisoformat(a.date)
    now = a.now or int(time.time() * 1000)
    atlas = Atlas(a.atlas)
    if a.data:
        src = {'kind': 'master', 'dir': a.data, 'stores': read_json(os.path.join(a.data, 'stores.json')) or []}
        who = 'master'
        hint = a.platform or 'baemin'
    elif a.share and a.rider:
        prof = read_json(os.path.join(a.share, 'riders', a.rider, 'profile.json')) or {}
        last = None
        if prof.get('last'):
            last = int(datetime.fromisoformat(prof['last'].replace('Z', '+00:00')).timestamp() * 1000)
        src = {'kind': 'share', 'dir': a.share, 'rider': a.rider, 'last': last}
        who = a.rider
        hint = a.platform
    else:
        ap.error('--data 또는 --share/--rider 가 필요해요')
    # 저장소를 못 받았을 때 "기록 없음"으로 오해하지 않게 폴더가 없으면 실패로 끝낸다
    base = os.path.join(a.data, 'days') if a.data else os.path.join(a.share, 'riders', a.rider)
    if not os.path.isdir(base):
        sys.exit('analyze.py: 폴더가 없어요: ' + base)
    day, data = analyze_day(src, d, atlas, now, hint)
    base = baseline(src, d, atlas, now, hint)
    bsum, same_b = base.pop('_bsum'), base.pop('_same')
    out = {'version': 3, 'who': who, 'generated': datetime.now(KST).isoformat(timespec='seconds'),
           **day, 'baseline': base}
    if data is not None and day['summary']['deliver']:
        tb = budget(data, build_trips(data), day['summary'], now)
        diag = {'today_valid': day['quality']['valid']}
        diag['vs_avg'] = diagnose(tb, bsum, '최근 14일 유효일 평균') if bsum else None
        if same_b and same_b['deliver']:
            diag['vs_same_weekday'] = diagnose(tb, same_b, '지난주 같은 요일 ' + same_b['date'])
            diag['vs_same_weekday']['base_valid'] = same_b['valid']
        else:
            diag['vs_same_weekday'] = None
        out['diagnosis'] = diag
    if src['kind'] == 'share':
        out['app_version'] = prof.get('app')
    txt = json.dumps(out, ensure_ascii=False, indent=1)
    if a.out:
        with open(a.out, 'w', encoding='utf-8') as f:
            f.write(txt)
    else:
        sys.stdout.write(txt + '\n')


if __name__ == '__main__':
    main()
