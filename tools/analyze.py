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
import argparse, bisect, json, math, os, re, sys, time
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
        self.gus = {d['name']: d.get('gu') for d in a['dongs']}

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

    # 조리완료(READY)만 있고 수락·도착·픽업·완료가 없는 건(짝을 못 찾은 조리완료)은 빼낸다 — JS buildTrips와 같게
    trips[:] = [t for t in trips if t.accept or t.arrive or t.pickup or t.deliver]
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


_POOL = {}


def share_store_names(share_dir, d):
    """riderlog-share 모든 지인이 d까지 간 가게 이름 → 좌표. 지인 하루 기록엔 그날 간 가게만 있어서 (2026-12-11).
    가게 id는 폰마다 달라 store_map에 섞지 않고 이름으로만 씀"""
    root = os.path.join(share_dir, 'riders')
    if share_dir not in _POOL:
        files = []
        for rid in sorted(os.listdir(root)) if os.path.isdir(root) else []:
            dd = os.path.join(root, rid, 'days')
            for f in sorted(os.listdir(dd)) if os.path.isdir(dd) else []:
                if f.endswith('.json'):
                    st = (read_json(os.path.join(dd, f)) or {}).get('stores') or []
                    files.append((f[:-5], {x['name']: (x['lat'], x['lng']) for x in st
                                           if x.get('name') and x.get('lat') is not None}))
        _POOL[share_dir] = files
    out = {}
    for day, m in _POOL[share_dir]:
        if day <= d.isoformat():
            for k, v in m.items():
                out.setdefault(k, v)
    return out


def pool_store_names(src, d):
    """가게 위치 공유 (2026-12-11 마스터): 마스터·지인 누구든 한 번 간 가게는 모두의 거절 콜 판정에 씀.
    지인 → 그 지인이 다른 날 간 가게 + 다른 지인 + 마스터 stores.json, 마스터 → --pool-share 지인들"""
    out = {}
    shares = ([src['dir']] if src['kind'] != 'master' else []) + list(src.get('pool_share') or [])
    for sd in shares:
        for k, v in share_store_names(sd, d).items():
            out.setdefault(k, v)
    for x in src.get('pool_master') or []:
        if x.get('name') and x.get('lat') is not None:
            out.setdefault(x['name'], (x['lat'], x['lng']))
    return out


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
    extra = {'promo': raw['promo']} if 'promo' in raw else {}
    return {**extra, 'shifts': raw.get('shifts', []), 'events': evs, 'km': raw.get('km') or {},
            'points': sorted(raw.get('points') or [], key=lambda p: p[0]),
            'store_map': {s['id']: s for s in stores}, 'from': frm, 'to': to, 'missions': missions,
            'store_names': pool_store_names(src, d)}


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


def dispatch_off_spans(evs, shifts):
    """배차 끔 → 켬 구간 (2026-12-09 v113). 켬이 없으면 그 운행 끝까지만"""
    out = []
    for i, e in enumerate(evs):
        if e['type'] != 'DISPATCH_OFF' or (out and e['ts'] < out[-1][1]):
            continue
        sh = next(((x, y) for x, y in shifts if x <= e['ts'] < y), None)
        if sh is None:
            continue
        end = next((x['ts'] for x in evs[i + 1:] if x['type'] == 'DISPATCH_ON'), sh[1])
        out.append((e['ts'], min(end, sh[1])))
    return out


def minus_spans(a, b, spans):
    """[a, b)에서 spans를 뺀 조각들"""
    out = []
    cur = a
    for p, q in sorted(spans):
        if q <= cur or p >= b:
            continue
        if p > cur:
            out.append((cur, p))
        cur = max(cur, q)
    if cur < b:
        out.append((cur, b))
    return out


def market(data, trips, atlas, now, platform):
    evs = data['events']
    shifts = [(x['start'], now if x.get('end') is None else x['end']) for x in data['shifts']]
    offs = dispatch_off_spans(evs, shifts)   # 배차 끈 시간은 빈손·대기 표본에서 뺌 (콜이 안 오는 게 당연한 시간)
    done = [t for t in trips if t.deliver]
    spans = [(t,) + work_span(t, evs) for t in done]
    hours = {}

    def hk(k):
        return hours.setdefault(k, {'hour': k, 'work_min': 0.0, 'free_min': 0.0, 'off_min': 0.0, 'offers': 0, 'fares': [],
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
    def add_free(a, b):
        for p0, q0 in minus_spans(a, b, offs):
            split_hours(p0, q0, lambda k, p, q: hk(k).__setitem__('free_min', hk(k)['free_min'] + (q - p) / 60000))
    for x, y in shifts:
        cur = x
        for a, b in busy:
            if b <= cur or a >= y:
                continue
            if a > cur:
                add_free(cur, min(a, y))
            cur = max(cur, b)
        if cur < y:
            add_free(cur, y)
    for p0, q0 in offs:
        split_hours(p0, q0, lambda k, p, q: hk(k).__setitem__('off_min', hk(k)['off_min'] + (q - p) / 60000))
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
        if any(p < f1 and f0 < q for p, q in offs):   # 그사이 배차를 껐으면 대기 표본 아님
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
            'free_min': round(fm, 1), 'off_min': round(h['off_min'], 1), 'free_pct': round(fm / wm * 100) if wm >= 1 else None,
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


# ---------- 구간 분석 (2026-12-07): 한 건을 ①가게까지 ②가게 ③고객지까지 ④전달로 나눔 ----------
# 버튼 시각 대신 GPS로 실제 도착·출발을 잡고(버튼을 늦게 누른 건 보정), 각 구간을 '평소의 나'와 비교한다.
# 가게 안까지 걸어가는 시간(지하·고층·건물 안)은 가게마다 다르니 가게별 '버튼 늦음' 평소 값을 쌓아 둔다.
# 이동 중 속도·정차 비율은 도로 사정 지표 — 플랫폼과 무관하니 사람끼리 비교할 수 있다.
STORE_R = 100       # 가게 반경(m). 강남 빌딩 숲 GPS 오차 감안
CUST_R = 80         # 고객지 반경(m)
VISIT_GAP_MS = 90000  # 반경 밖으로 이만큼 안 나갔다 오면 같은 방문
MOVE_KMH = 5        # 이보다 빠르면 '달리는 중'
LATE_MS = 5 * 60000  # 평소보다 이만큼 늦게 누르면 '늦게 누름'
LEG_HIST_DAYS = 60  # 가게별 평소 값·기대 시간에 쓰는 지난 기간
KM_BANDS = (0.5, 1.0, 1.5, 2.0, 3.0)


def _pts(points, a, b):
    lo = bisect.bisect_left(points, [a])
    hi = bisect.bisect_right(points, [b, 999, 999])
    return points[lo:hi]


def visits(points, lat, lng, a, b, r):
    """[a,b] 동안 (lat,lng) 반경 r 안에 들어와 있던 구간들 [(처음, 마지막)]"""
    out = []
    for p in _pts(points, a, b):
        if hav(lat, lng, p[1], p[2]) <= r:
            if out and p[0] - out[-1][1] <= VISIT_GAP_MS:
                out[-1][1] = p[0]
            else:
                out.append([p[0], p[0]])
    return out


def pick_visit(vs, ref_a, ref_b):
    """버튼(ref_a~ref_b)과 가장 잘 맞는 방문: 겹치는 것 → 버튼 직전 마지막 → 첫 방문"""
    if not vs:
        return None
    if ref_a is not None:
        hit = [v for v in vs if v[0] - 60000 <= ref_b and v[1] + 60000 >= ref_a]
        if hit:
            return max(hit, key=lambda v: v[1] - v[0])
        before = [v for v in vs if v[1] < ref_a]
        if before:
            return before[-1]
    return vs[0]


def move_stats(points, a, b):
    """[a,b] 이동: 걸린 분, 달린 분, 실제 경로 km, 달리는 중 평균 속도, 정차 비율"""
    ps = _pts(points, a, b)
    run_ms, km = 0, 0.0
    for p, q in zip(ps, ps[1:]):
        dt = q[0] - p[0]
        if dt <= 0 or dt > 60000:
            continue
        d = hav(p[1], p[2], q[1], q[2])
        if d / dt * 3600 >= MOVE_KMH:   # m/ms*3600 = km/h
            run_ms += dt
            km += d / 1000
    tot = b - a
    return {'min': mins(tot), 'run_min': mins(run_ms), 'path_km': round(km, 2),
            'run_kmh': round(km / (run_ms / H), 1) if run_ms >= 60000 else None,
            'stop_pct': round((1 - run_ms / tot) * 100) if tot >= 60000 else None}


def pos_at(points, ts):
    ps = _pts(points, ts - 120000, ts + 120000)
    if not ps:
        return None
    p = min(ps, key=lambda p: abs(p[0] - ts))
    return p[1], p[2]


def moving_at(points, ts):
    """ts 앞뒤 30초에 150m 넘게 움직였으면 달리는 중(=그 자리에서 누른 게 아님)"""
    ps = _pts(points, ts - 30000, ts + 30000)
    return len(ps) >= 2 and hav(ps[0][1], ps[0][2], ps[-1][1], ps[-1][2]) > 150


def km_band(km):
    for i, x in enumerate(KM_BANDS):
        if km < x:
            return i
    return len(KM_BANDS)


def leg_rows(data, trips, atlas):
    """건마다 GPS 구간. 버튼 시각은 '늦게 누름' 판정과 조리 대기 계산에만 쓴다."""
    pts = [list(p[:3]) for p in data['points']]
    out = []
    for t in trips:
        if not t.deliver:
            continue
        row = {'no': t.no, 'store': t.store, 'bundle': bool(t.via) or any(t in x.via for x in trips),
               'est_accept': t.accept is None, 'gps': False,
               'building': dest_building(t.offer.get('note')) if t.offer else None}
        slat, slng = None, None
        s = next((x for x in data['store_map'].values() if x.get('name') == t.store), None)
        if s and s.get('lat') is not None:
            slat, slng = s['lat'], s['lng']
        elif t.pickup and t.pickup.get('lat') is not None and not moving_at(pts, t.pickup['ts']):
            slat, slng = t.pickup['lat'], t.pickup['lng']
        D = t.deliver['ts']
        btn_a = t.arrive['ts'] if t.arrive else None
        btn_p = t.pickup['ts'] if t.pickup else None
        sv = None
        if slat is not None:
            vs = visits(pts, slat, slng, t.go - 60000, D, STORE_R)
            sv = pick_visit(vs, btn_a or btn_p, btn_p or btn_a)
        # 고객지: 완료를 누른 자리. 달리면서 눌렀으면(늦게 누름) 픽업 뒤 마지막으로 1분 넘게 멈춘 곳
        clat, clng = t.deliver.get('lat'), t.deliver.get('lng')
        late_d = clat is not None and moving_at(pts, D)
        cv = None
        a0 = sv[1] if sv else (btn_p or t.go)
        if late_d:
            stops = []
            for p in _pts(pts, a0, D):
                if stops and hav(stops[-1][2], stops[-1][3], p[1], p[2]) <= 50:
                    stops[-1][1] = p[0]
                else:
                    stops.append([p[0], p[0], p[1], p[2]])
            stops = [x for x in stops if x[1] - x[0] >= 60000]
            if stops:
                cv = stops[-1][:2]
        elif clat is not None:
            vs = visits(pts, clat, clng, a0, D + 60000, CUST_R)
            before = [v for v in vs if v[0] <= D]
            cv = before[-1] if before else None
        if not (sv and cv and sv[1] < cv[0]):
            out.append(row)
            continue
        row['gps'] = True
        g_arr, g_dep, c_arr = sv[0], sv[1], cv[0]
        start = max(t.go, g_arr - 3 * H) if t.go < g_arr else None
        row.update({
            'store_dong': atlas.dong(slat, slng), 'drop_dong': atlas.dong(*(pos_at(pts, c_arr) or (None, None))),
            'g_arrive': clock(g_arr), 'g_leave': clock(g_dep), 'g_drop': clock(c_arr),
            # ② 가게: 오토바이를 세운 때 → 다시 출발한 때 (걸어 들어감·조리 대기·나옴 포함)
            'store_min': mins(g_dep - g_arr),
            # ④ 전달: 고객지 도착 → 완료(누른 시각, 늦게 눌렀으면 멈춘 곳을 떠난 때)
            'handoff_min': mins((cv[1] if late_d else D) - c_arr),
            'late': [],
        })
        if btn_a is not None:
            row['arrive_lag_min'] = mins(btn_a - g_arr)   # +: 세우고 나서 누름(걸어 들어간 시간 포함)
        if btn_p is not None:
            row['pickup_lag_min'] = mins(g_dep - btn_p)   # +: 누르고 나서 출발(걸어 나온 시간 포함)
            if btn_p - g_dep > 2 * 60000:
                row['late'].append('pickup')
        if late_d:
            row['late'].append('deliver')
        if btn_a is not None and btn_p is not None and 0 < btn_p - btn_a < H:
            row['wait_btn_min'] = mins(btn_p - btn_a)
        # ① 가게까지: 출발점(수락 또는 직전 완료) → 가게 도착. 직선거리는 출발 위치에서 가게까지
        if start is not None and not row['est_accept']:
            m = move_stats(pts, start, g_arr)
            p0 = pos_at(pts, start)
            m['line_km'] = round(hav(p0[0], p0[1], slat, slng) / 1000, 2) if p0 else None
            row['to_store'] = m
        # ③ 고객지까지 (묶음이면 다른 집을 들른 시간이 섞임 → 평소 비교에서 뺌)
        m = move_stats(pts, g_dep, c_arr)
        cp = pos_at(pts, c_arr)
        m['line_km'] = round(hav(slat, slng, cp[0], cp[1]) / 1000, 2) if cp else None
        row['to_drop'] = m
        out.append(row)
    return out


def _med(v):
    v = sorted(x for x in v if x is not None)
    return v[len(v) // 2] if v else None


def leg_history(src, d, atlas, now, hint, days=LEG_HIST_DAYS):
    """지난 기록에서 구간 행을 모음 (같은 사람). 가게·전달은 플랫폼별로 나눠 쓰고, 이동은 합쳐 씀."""
    rows, offers = [], []
    for i in range(1, days + 1):
        dd = d - timedelta(days=i)
        data = load_day(src, dd)
        if data is None:
            continue
        offers += offer_decisions(data)
        if not data['points']:
            continue
        pf = platform_of(data, hint)
        for r in leg_rows(data, build_trips(data), atlas):
            if r['gps']:
                r['platform'] = pf
                r['date'] = dd.isoformat()
                rows.append(r)
    return rows, offers


def usual_legs(hist, platform):
    """평소 값: 가게별 버튼 늦음·가게 시간, 거리 구간별 이동 시간, 전달 시간, 달리는 속도·정차 비율"""
    same = [r for r in hist if r['platform'] == platform]
    st = {}
    for r in same:
        g = st.setdefault(r['store'], {'arrive_lag': [], 'store': [], 'wait': []})
        g['arrive_lag'].append(r.get('arrive_lag_min'))
        g['store'].append(r['store_min'])
        g['wait'].append(r.get('wait_btn_min'))
    stores = {k: {'n': len(v['store']), 'arrive_lag_med': _med(v['arrive_lag']),
                  'store_med': _med(v['store']), 'wait_med': _med(v['wait'])} for k, v in st.items()}
    band = {}
    for r in hist:
        for k in ('to_store', 'to_drop'):
            m = r.get(k)
            if not m or m.get('line_km') is None or (k == 'to_drop' and r['bundle']):
                continue
            band.setdefault(k, {}).setdefault(km_band(m['line_km']), []).append(m['min'])
    run = [r[k] for r in hist for k in ('to_store', 'to_drop') if r.get(k) and not (k == 'to_drop' and r['bundle'])]
    detour = [m['path_km'] / m['line_km'] for m in run if m.get('line_km') and m['line_km'] >= 0.3]
    # 동네별 평소 우회율(일방통행·유턴 많은 동네는 원래 돌아감). 도착 동네 기준, 5번 이상 쌓인 곳만
    dd = {}
    for r in hist:
        for k, dg in (('to_store', r.get('store_dong')), ('to_drop', r.get('drop_dong'))):
            m = r.get(k)
            if dg and m and m.get('line_km') and m['line_km'] >= 0.3 and not (k == 'to_drop' and r['bundle']):
                dd.setdefault(dg, []).append(m['path_km'] / m['line_km'])
    return {'n': len(hist), 'days': len({r['date'] for r in hist}), 'stores': stores,
            'band_min': {k: {b: (_med(v), len(v)) for b, v in bs.items()} for k, bs in band.items()},
            'handoff_med': _med(r['handoff_min'] for r in same if not r['late']),
            'store_med': _med(r['store_min'] for r in same),
            'arrive_lag_med': _med(r.get('arrive_lag_min') for r in hist),
            'run_kmh': _med(m['run_kmh'] for m in run), 'stop_pct': _med(m['stop_pct'] for m in run),
            'detour': round(_med(detour), 2) if detour else None,
            'detour_by_dong': {k: round(_med(v), 2) for k, v in dd.items() if len(v) >= 5}}


def legs_report(rows, usual, data):
    """오늘 구간 vs 평소. 차이(분)를 가게·전달·이동(가게까지/고객지까지)으로 나눠 합산."""
    pts = data['points']
    late = []
    cats = {k: {'n': 0, 'actual': 0.0, 'expected': 0.0} for k in ('to_store', 'store', 'to_drop', 'handoff')}
    enough = usual and usual['days'] >= 3

    def add(k, a, e):
        if a is None or e is None:
            return
        c = cats[k]
        c['n'] += 1; c['actual'] += a; c['expected'] += e

    for r in rows:
        if not r['gps']:
            continue
        us = usual['stores'].get(r['store']) if usual else None
        # 가게 도착을 평소(그 가게 평소, 없으면 내 평소)보다 5분 넘게 늦게 누름 → 늦게 누름
        lag0 = (us and us['arrive_lag_med'] if us and us['n'] >= 2 else None)
        if lag0 is None and usual:
            lag0 = usual['arrive_lag_med']
        if r.get('arrive_lag_min') is not None and r['arrive_lag_min'] * 60000 > max((lag0 or 0) * 60000 + LATE_MS, 8 * 60000):
            r['late'].insert(0, 'arrive')
        if r['late']:
            late.append({'no': r['no'], 'store': r['store'], 'what': r['late']})
        if not enough:
            continue
        add('store', r['store_min'], us['store_med'] if us and us['n'] >= 2 else usual['store_med'])
        add('handoff', r['handoff_min'] if not ('deliver' in r['late']) else None, usual['handoff_med'])
        for k in ('to_store', 'to_drop'):
            m = r.get(k)
            if not m or m.get('line_km') is None or (k == 'to_drop' and r['bundle']):
                continue
            bm = usual['band_min'].get(k, {}).get(km_band(m['line_km']))
            if bm and bm[1] >= 3:
                add(k, m['min'], bm[0])
    names = {'to_store': '① 가게까지 이동', 'store': '② 가게(세움→출발)', 'to_drop': '③ 고객지까지 이동(묶음 제외)', 'handoff': '④ 전달(도착→완료)'}
    parts = []
    for k, c in cats.items():
        if c['n']:
            parts.append({'leg': names[k], 'n': c['n'], 'avg_min': round(c['actual'] / c['n'], 1),
                          'usual_min': round(c['expected'] / c['n'], 1),
                          'diff_per_trip_min': round((c['actual'] - c['expected']) / c['n'], 1),
                          'diff_total_min': round(c['actual'] - c['expected'], 1)})
    run, exp_d = [], []
    for r in rows:
        if not r['gps']:
            continue
        for k, dg in (('to_store', r.get('store_dong')), ('to_drop', r.get('drop_dong'))):
            m = r.get(k)
            if not m or (k == 'to_drop' and r['bundle']):
                continue
            run.append(m)
            if usual and m.get('line_km') and m['line_km'] >= 0.3:
                e = usual['detour_by_dong'].get(dg, usual['detour'])
                if e:
                    exp_d.append(e)
    detour = [m['path_km'] / m['line_km'] for m in run if m.get('line_km') and m['line_km'] >= 0.3]
    today_move = {'run_kmh': _med(m['run_kmh'] for m in run), 'stop_pct': _med(m['stop_pct'] for m in run),
                  'detour': round(_med(detour), 2) if detour else None, 'n': len(run),
                  # 오늘 간 동네들의 평소 우회율(동네 값이 5번 이상 쌓였으면 그 값, 아니면 내 전체 평소) — detour와 비교
                  'detour_expected': round(_med(exp_d), 2) if exp_d else None,
                  'detour_dong_basis': sum(1 for r in rows if r['gps'] and usual and (r.get('drop_dong') in usual['detour_by_dong'] or r.get('store_dong') in usual['detour_by_dong']))}
    # 도로: 시간대별 달리는 속도·정차 비율 (가게까지·고객지까지 이동만. 묶음 ③은 다른 집 들른 시간이 섞여 뺌)
    road = {}
    for r in rows:
        for k in ('to_store', 'to_drop'):
            m = r.get(k)
            if not m or not r['gps'] or (k == 'to_drop' and r['bundle']):
                continue
            hk_ = (r['g_arrive'] if k == 'to_store' else r['g_drop'])[:2] + ':00'
            g = road.setdefault(hk_, {'run_min': 0.0, 'min': 0.0, 'km': 0.0, 'n': 0})
            g['run_min'] += m['run_min']; g['min'] += m['min']; g['km'] += m['path_km']; g['n'] += 1
    road_h = [{'hour': k, 'n': g['n'], 'run_kmh': round(g['km'] / (g['run_min'] / 60), 1) if g['run_min'] >= 3 else None,
               'stop_pct': round((1 - g['run_min'] / g['min']) * 100) if g['min'] >= 3 else None}
              for k, g in sorted(road.items(), key=lambda kv: (int(kv[0][:2]) < 6, kv[0]))]
    gps_n = sum(1 for r in rows if r['gps'])
    return {
        'gps_trips': gps_n, 'trips': len(rows),
        'usual_days': usual['days'] if usual else 0,
        'note': None if enough else '평소 값이 쌓이는 중(GPS 구간이 있는 날 3일 이상부터 비교)',
        'vs_usual': parts if enough else None,
        'move': {'today': today_move,
                 'usual': {k: usual[k] for k in ('run_kmh', 'stop_pct', 'detour')} if usual else None},
        'road_by_hour': road_h,
        'late_press': late,
        'by_store': [{'store': k, **v} for k, v in sorted((usual or {}).get('stores', {}).items(), key=lambda kv: -kv[1]['n'])
                     if v['n'] >= 3 and v['arrive_lag_med'] is not None and v['arrive_lag_med'] >= 2][:10],
        'rows': [{k: v for k, v in r.items() if k not in ('platform', 'date')} for r in rows],
    }


# ---------- 도착 건물 (2026-12-07): 콜 화면 전달지의 건물·단지 이름만 (동·호수·번지는 버림) ----------
# 큰 단지(걸어 들어감·지하주차장 헤맴)의 실제 전달 시간을 재고, 그런 콜을 받았을 때·거절했을 때를 비교하려고.
def dest_building(note):
    m = re.search(r'전달지, (.+)$', note or '')
    if not m:
        return None
    a = re.sub(r'\s*\*{2,}.*$', '', m.group(1)).strip()
    m = re.match(r'^서울\s+\S+구\s+\S+\s+[\d-]+\s*(.*)$', a)
    if not m:
        return None
    r = re.sub(r'\s*[\dA-Z가-힣]*\d+동.*$', '', m.group(1))
    r = re.sub(r'\s*\d+호.*$', '', r).strip()
    return re.sub(r'\s+|아파트$', '', r) or None


def offer_decisions(data):
    """콜 제안마다 (시각, 가게, 건물, 결정). 결정 = 90초 안 수락/거절, 없으면 None"""
    evs = data['events']
    out = []
    for i, e in enumerate(evs):
        if e['type'] != 'OFFER':
            continue
        b = dest_building(e.get('note'))
        dec = None
        for x in evs[i + 1:]:
            if x['ts'] - e['ts'] > 90000 or x['type'] == 'OFFER':
                break
            if x['type'] in ('ACCEPT', 'REJECT'):
                dec = x['type']; dts = x['ts']; break
        # 거절했으면 다음 수락까지 걸린 분(거절 뒤 콜이 얼마나 빨리 다시 붙었나)
        after = None
        if dec == 'REJECT':
            nxt = next((x['ts'] for x in evs if x['type'] == 'ACCEPT' and x['ts'] > dts), None)
            after = mins(nxt - dts) if nxt and nxt - dts < 2 * H else None
        out.append({'ts': e['ts'], 'store': str(e.get('note') or '').split(' · ')[0], 'building': b,
                    'decision': dec, 'after_reject_min': after})
    return out


def building_report(today_rows, hist_rows, today_offers, hist_offers):
    """건물별: 간 건의 전달(④) 시간 평소·오늘, 받은/거절한 콜 수. 이름 있는 건물만, 오늘 나온 곳 + 두 번 이상 간 곳"""
    g = {}

    def gb(b):
        return g.setdefault(b, {'building': b, 'trips': [], 'today_trips': [], 'offers': 0, 'rejected': 0, 'after': [],
                                'accepted': 0, 'today_offers': 0, 'today_rejected': 0})
    for r in hist_rows:
        if r.get('building') and r.get('gps') and 'deliver' not in r.get('late', []):
            gb(r['building'])['trips'].append(r['handoff_min'])
    for r in today_rows:
        if r.get('building') and r.get('gps') and 'deliver' not in r.get('late', []):
            gb(r['building'])['today_trips'].append(r['handoff_min'])
    for o in hist_offers:
        if o['building']:
            x = gb(o['building']); x['offers'] += 1
            x['rejected'] += o['decision'] == 'REJECT'; x['accepted'] += o['decision'] == 'ACCEPT'
            if o['after_reject_min'] is not None:
                x['after'].append(o['after_reject_min'])
    for o in today_offers:
        if o['building']:
            x = gb(o['building']); x['today_offers'] += 1; x['today_rejected'] += o['decision'] == 'REJECT'
            if o['after_reject_min'] is not None:
                x['after'].append(o['after_reject_min'])
    out = []
    for b, x in g.items():
        if not (x['today_trips'] or x['today_offers'] or len(x['trips']) >= 2):
            continue
        out.append({'building': b, 'n': len(x['trips']), 'handoff_med': _med(x['trips']),
                    'today_handoff': x['today_trips'], 'offers_60d': x['offers'], 'rejected_60d': x['rejected'],
                    'accepted_60d': x['accepted'], 'today_offers': x['today_offers'], 'today_rejected': x['today_rejected'],
                    'after_reject_med': _med(x['after']), 'after_reject_n': len(x['after'])})
    out.sort(key=lambda x: (-(x['n'] + len(x['today_handoff'])), x['building']))
    return out


# ---------- 그날 번 돈 (2026-12-07): 배달료 + 미션 + 건수 프로모션, 지급일 ----------
# 미션·건수 프로모션은 배민·쿠팡 모두 수요일~화요일 근무분을 그다음 금요일에 지급(마스터 설명).
# 시급·건당·시간대 수입은 지금처럼 배달료만 — 여기 합계는 '그날 번 돈' 표시용.
def week_start(d):
    return d - timedelta(days=(d.weekday() - 2) % 7)   # 수요일


def payday(d):
    return week_start(d) + timedelta(days=9)          # 수 + 9일 = 다음 주 금요일


def promo_view(raw):
    """앱 promoView()와 같게: 선택된 플랫폼 몫 + 기본값"""
    if not raw:
        return None
    pl = raw.get('platform') or 'baemin'
    by = raw.get('by')
    if by is None:
        by = {pl: {k: raw[k] for k in ('weekTarget', 'payFrom', 'perCall', 'adjust', 'paid') if k in raw}}
    v = {'weekTarget': None, 'payFrom': 1, 'perCall': 0}
    v.update(by.get(pl) or {})
    v['platform'] = pl
    return v


def promo_day(src, d, data, platform, raw, has_key):
    """그날 건수 프로모션. status: none_app(앱이 설정을 안 보냄) / not_set / other_platform / pending(주간 기준 미달) / earned"""
    if not has_key:
        return {'status': 'none_app'}
    p = promo_view(raw)
    if not p or not p.get('perCall'):
        return {'status': 'not_set'}
    if p['platform'] not in ('all', platform):
        return {'status': 'other_platform', 'platform': p['platform']}
    ws = week_start(d)

    def mine(e):
        a = e.get('app')
        # 앱 표시가 없는 옛 기록(v88 전)은 그 플랫폼 것으로 셈
        return a is None or p['platform'] == 'all' or a == p['platform']
    if src['kind'] == 'share':
        mine = lambda e: True  # 지인 기록엔 앱 표시가 없음(한 플랫폼)
    before = today = 0
    adj = p.get('adjust') if (p.get('adjust') or {}).get('week') == ws.isoformat() else None
    for i in range((d - ws).days + 1):
        dd = ws + timedelta(days=i)
        x = data if dd == d else load_day(src, dd)
        if x is None:
            continue
        for e in x['events']:
            if e['type'] != 'DELIVER' or not mine(e):
                continue
            if adj and e['ts'] <= adj['ts']:
                continue
            if dd == d:
                today += 1
            else:
                before += 1
    if adj:
        if adj['ts'] < day_from(d):
            before += adj['count']
        else:
            before, today = adj['count'], today
    pf = int(p.get('payFrom') or 1)
    elig = lambda n: max(0, n - (pf - 1))
    n_today = elig(before + today) - elig(before)
    amount = n_today * int(p['perCall'])
    week = before + today
    target = p.get('weekTarget')
    status = 'pending' if target and week < target else 'earned'
    if not amount and week < pf:
        status = 'not_yet'   # 아직 지급 시작 건수 전
    out = {'status': status, 'amount': amount, 'count_today': n_today,
           'week_count': week, 'pay_from': pf, 'per_call': int(p['perCall']), 'week_target': target,
           'to_pay_from': max(0, pf - week)}
    return out


def earnings(src, d, data, summary, missions, platform):
    money = read_json(os.path.join(src['dir'], 'money.json')) if src['kind'] == 'master' else None
    if src['kind'] == 'master':
        raw = ((money or {}).get('settings') or {}).get('goal', {}).get('promo')
        has_key = money is not None
    else:
        has_key = 'promo' in data
        raw = data.get('promo')
    pr = promo_day(src, d, data, platform, raw, has_key)
    bonus = sum((m.get('bonus') or 0) for m in (missions or []) if m.get('achieved'))
    promo_amt = pr.get('amount', 0) if pr['status'] == 'earned' else 0
    pd = payday(d)
    return {'delivery': summary['income'], 'mission': bonus, 'promo': pr,
            'total': summary['income'] + bonus + promo_amt,
            'promo_pending_amount': pr.get('amount', 0) if pr['status'] == 'pending' else 0,
            'payday': pd.isoformat(), 'payday_label': f'{pd.month}/{pd.day}({"월화수목금토일"[pd.weekday()]})',
            'week': [week_start(d).isoformat(), (week_start(d) + timedelta(days=6)).isoformat()]}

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


# ---------- 권역·권 내 수락률·콜 값 (2026-12-07) ----------
# 배민·쿠팡 수락률은 '권 내 콜'만 센다: 픽업지나 도착지 중 하나라도 권역 밖이면 권 외(거절해도 안 깎임).
# 배민은 B마트·이마트·편의점·마트 콜도 수락률에서 빠진다. 기간은 주간(week_start, 수요일 근무일부터).
# 권역 정의와 누가 어느 권역인지는 비공개 riderlog-data/config/zones.json.
ADDR_LIKE_RE = re.compile(r'\*{3,}|^서울\s+\S+구\s')   # 가게 이름 자리에 주소가 들어온 경우(회수 콜)
RECALL_SHOP_RE = re.compile(r'전달지,\s*([^#]+?)\s*(?:#|$)')   # 옛 회수 콜 메모: '…, 전달지, 가게 이름 #표시'
EXEMPT_RE = re.compile(r'B마트|비마트|배민스토어|이마트|세븐일레븐|GS25|GS더프레시|지에스25|(^|\s)CU(\s|$)|씨유|미니스톱|홈플러스|롯데마트|마트')
ADDR_DONG_RE = re.compile(r'\(([가-힣0-9]+동)\)')
ADDR_GU_RE = re.compile(r'서울\s+(\S+구)\s')
OUTSIDE = {'dong': None, 'gu': None, 'out': True}   # GPS는 있는데 강남·서초 격자 밖


def legal_dong(name):
    """행정동 → 법정동 이름 (역삼1동 → 역삼동, 반포본동 → 반포동). 권역표는 법정동 이름."""
    return re.sub(r'(\d+|본)동$', '동', name) if name else None


# 가게 이름의 지점명으로 픽업 동을 짐작 (좌표를 모르는 거절 콜용). 강남역·선릉처럼 경계에 걸친 이름은 후보 동 여러 개
# — 후보가 모두 권 안이면 권 내, 모두 밖이면 권 외, 섞이면 판정 못 함 (2026-12-11, 서초A의 '강남역점'은 역삼·서초 둘 다 권 안)
BRANCH_DONG = {'양재': '양재동', '대치': '대치동', '한티': '대치동', '역삼': '역삼동', '논현': '논현동', '압구정': '압구정동',
               '청담': '청담동', '삼성': '삼성동', '신사': '신사동', '도곡': '도곡동', '개포': '개포동', '서초': '서초동',
               '방배': '방배동', '반포': '반포동', '잠원': '잠원동', '우면': '우면동', '일원': '일원동', '수서': '수서동',
               '교대': '서초동', '서초교대': '서초동', '교대사거리': '서초동', '교대역': '서초동', '삼성서초사옥': '서초동',
               '양재SKDT': '양재동', '양재DT': '양재동', '강남역': ['역삼동', '서초동'], '선릉': ['역삼동', '대치동', '삼성동']}
BRANCH_RE = re.compile(r'(?:강남|서울)?(' + '|'.join(sorted(BRANCH_DONG, key=len, reverse=True)) +
                       r')(?:\d*동)?(?:역)?(?:본|직영|\d+호)?점(?:\s|$)')


def branch_place(store):
    m = BRANCH_RE.search(store or '')
    if not m:
        return None
    v = BRANCH_DONG[m.group(1)]
    if isinstance(v, list):
        return {'dong': None, 'dongs': v, 'gu': None, 'out': False, 'by': 'name'}
    return {'dong': v, 'gu': None, 'out': False, 'by': 'name'}


def place_gps(atlas, lat, lng):
    if lat is None or lng is None:
        return None
    dg = atlas.dong(lat, lng)
    return {'dong': legal_dong(dg), 'gu': atlas.gus.get(dg), 'out': False} if dg else OUTSIDE


def in_zone(pl, zone):
    """True/False, 모르면 None"""
    if pl is None:
        return None
    if pl.get('out'):
        return False
    if zone.get('dongs') and pl.get('dongs'):
        hit = [x in zone['dongs'] for x in pl['dongs']]
        return True if all(hit) else (False if not any(hit) else None)
    if zone.get('dongs') and pl.get('dong'):
        return pl['dong'] in zone['dongs']
    if zone.get('gu') and pl.get('gu'):
        return pl['gu'] in zone['gu']
    return None


def zone_class(pick, drop, zone):
    a, b = in_zone(pick, zone), in_zone(drop, zone)
    if a is False or b is False:
        return 'out'
    if a and b:
        return 'in'
    return 'unknown'


def offer_places(data, atlas):
    """콜 제안마다 픽업지·도착지·결정·제외 가게. 수락한 건은 실제 GPS(가게 도착·픽업, 완료)를 우선."""
    by_offer = {}
    trips = build_trips(data)
    for t in trips:
        if t.offer is not None:
            by_offer[id(t.offer)] = t
    names = {}
    for s in data['store_map'].values():
        if s.get('name') and s.get('lat') is not None:
            names.setdefault(s['name'], (s['lat'], s['lng']))
    # 지인 기록은 그날 간 가게만 올라오므로, 지인들이 다른 날 간 가게 위치도 씀 (2026-12-11)
    for k, v in (data.get('store_names') or {}).items():
        names.setdefault(k, v)
    evs = data['events']
    out = []
    used = set()
    last_ts = max([x['ts'] for x in evs] or [0])

    def nm(x):
        return store_name(data, x.get('store')) or x.get('shop') or (str(x.get('note') or '').split(' · ')[0] or None)
    for i, e in enumerate(evs):
        if e['type'] != 'OFFER':
            continue
        # 결정: 같은 가게의 수락·거절이 2분 안 (묶음 콜은 가게마다 따로 — 앱 AcceptRate.kt와 같은 규칙, 2026-12-09)
        dec = None
        en = nm(e)
        for j in range(i + 1, len(evs)):
            x = evs[j]
            if x['ts'] - e['ts'] > 120000:
                break
            if x['type'] in ('ACCEPT', 'REJECT') and j not in used and (nm(x) is None or en is None or nm(x) == en):
                dec = x['type']; used.add(j); break
        note = str(e.get('note') or '')
        # 지인 앱(1.0.104~)은 메모 대신 shop(가게 이름)·drop(도착 동)·dropGu만 보냄
        store = store_name(data, e.get('store')) or e.get('shop') or (note.split(' · ')[0] if note else None)
        # 지인 앱(1.0.105~)은 콜 카드 맨 위 글자가 '배민배달'이 아닌 B마트 콜이면 메모에 전달지가 안 붙어
        # 가게·도착 동을 통째로 못 보냄 → 표시(tags)만 있고 가게·도착이 다 비면 B마트로 봄 (2026-12-11,
        # 벤리붕이 12/10 화면 기록: 빈 콜 11건 전부 'B마트 서초교대'). 수락률에선 판정 못 함과 똑같이 빠짐
        if store is None and not e.get('drop') and not note and e.get('tags'):
            store = 'B마트(추정)'
        # 콜 종류 (2026-12-11 마스터): B마트·배민스토어는 수락률 제외. 회수 콜(오배달·주소 오류 때 고객지 → 가게)은
        # 픽업지 자리에 고객 주소가 떠서 가게 이름 대신 주소가 들어옴. 앱이 #B마트·#배민스토어·#회수 표시를 붙이면 그걸 씀
        kinds = set(e.get('tags') or []) | set(TAG_RE.findall(note))
        if '배민스토어' in note.split(' #')[0] or '배민스토어' in kinds or 'B마트' in kinds:
            store = store if store and EXEMPT_RE.search(store) else (('배민스토어' if '배민스토어' in kinds or '배민스토어' in note else 'B마트') + (' ' + store if store else ''))
        recall = '회수' in kinds or bool(store and ADDR_LIKE_RE.search(store))
        place_name = store
        if recall:
            # 회수 콜도 수락률에 들어감(2026-12-11 마스터 결정): 권 내·외는 보통 콜처럼 두 곳(고객지·가게) 중 한 곳이라도 권 외면 권 외.
            # 앱(12/11~)은 가게 = 전달지의 가게 이름, 도착 = 고객 주소 쪽 동. 옛 기록은 가게 자리에 주소 → 메모의 '전달지, ' 뒤가 가게
            shop = store if store and not ADDR_LIKE_RE.search(store) else None
            if shop is None:
                m = RECALL_SHOP_RE.search(note)
                if m and m.group(1) != '?' and not ADDR_LIKE_RE.search(m.group(1)) and not ADDR_DONG_RE.search(m.group(1)):
                    shop = m.group(1).strip()
            store = ('회수' if '회수' in kinds else '회수(추정)') + (' ' + shop if shop else '')
            place_name = shop
        pick = drop = None
        t = by_offer.get(id(e))
        if t is not None:
            pe = t.arrive or t.pickup
            if pe is not None:
                pick = place_gps(atlas, *loc(data, pe))
            if t.deliver is not None:
                drop = place_gps(atlas, *loc(data, t.deliver))
        if pick is None and place_name and place_name in names:
            pick = place_gps(atlas, *names[place_name])
        if pick is None:
            pick = branch_place(place_name)
        if drop is None and e.get('drop'):
            drop = {'dong': e['drop'], 'gu': e.get('dropGu'), 'out': False}
        if drop is None:
            m = ADDR_DONG_RE.search(note)
            if m:
                g = ADDR_GU_RE.search(note)
                drop = {'dong': m.group(1), 'gu': g.group(1) if g else None, 'out': False}
        # 결정 기록이 없는 콜 (2026-12-11 마스터: 카드를 열고 수락·거절 없이 사라지면 배민은 거절로 셈 — '결정 없음'은 없음).
        # 앱 AcceptRate와 같은 규칙: 같은 가게 카드가 90초 안에 또 뜬 건 같은 콜(dup, 안 셈) / 그 콜로 간 배달이 있으면 수락(기록 누락) /
        # 인식기가 수락 확인을 기다리는 60분이 지났으면 거절 / 안 지났으면 결정 대기(None)
        inferred = None
        if dec is None:
            if en and any(p['type'] == 'OFFER' and nm(p) == en and 0 < e['ts'] - p['ts'] <= 90000 for p in evs[max(0, i - 30):i]):
                continue
            near = any(x['type'] in ('ACCEPT', 'REJECT') and 0 <= x['ts'] - e['ts'] <= 120000 for x in evs[i + 1:i + 40])
            orphan = any(o.accept is None and o.offer is None and (o.arrive or o.pickup) and 0 < (o.arrive or o.pickup)['ts'] - e['ts'] <= 20 * 60000
                         for o in trips)
            if t is not None and (t.arrive or t.pickup or t.deliver):
                dec, inferred = 'ACCEPT', 'accept_missed'
            elif near or orphan:
                # 2분 안에 결정 기록이 있는데 다른 카드에 짝지어졌거나(지인 기록은 결정에 가게 이름이 없어 짝이 모호),
                # 수락 기록 없는 배달이 20분 안에 시작됨 → 어느 쪽인지 몰라 안 셈
                pass
            elif last_ts - e['ts'] > 3600000:
                dec, inferred = 'REJECT', 'no_record'
        # 수락했는데 완료가 없으면 취소 의심(취소도 수락률에 들어감, 2026-12-07). 인식 누락일 수도 있음
        if dec == 'ACCEPT' and t is not None and t.deliver is None and t.pickup is None:
            dec = 'CANCEL'
        out.append({'ts': e['ts'], 'store': store, 'decision': dec, 'app': e.get('app'), 'inferred': inferred,
                    'bundle': bool(offer_tags(e).get('bundle_n')) or '배민묶음' in note,
                    'exempt': bool(store and EXEMPT_RE.search(store)), 'pick': pick, 'drop': drop})
    # 묶음 카드는 같은 묶음의 다른 카드에 실제 결정이 있으면 그걸 따름 (추정을 버림 — zone_units가 묶음 하나로 합칠 때 실제 결정이 쓰이게)
    for o in out:
        if o['inferred'] and o['bundle'] and any(x is not o and x['bundle'] and x['decision'] and not x['inferred'] and abs(x['ts'] - o['ts']) <= 2000 for x in out):
            o['decision'] = o['inferred'] = None
    return out


def zone_units(offers, zone, platform):
    """수락률 단위. 묶음 콜(같은 순간에 뜬 #묶음N 카드들)은 콜 하나로 합침 — 한 곳이라도 권 외면 묶음 전체 권 외,
    모두 권 내면 권 내, 나머지는 판정 못 함(처음 보는 가게는 빼는 A안, 2026-12-11 마스터). 결정은 카드 중 하나에 붙은 것"""
    units = []
    for o in offers:
        cl = 'exempt' if (platform == 'baemin' and o['exempt']) else zone_class(o['pick'], o['drop'], zone)
        u = units[-1] if units else None
        if o.get('bundle') and u is not None and u.get('bundle') and abs((o.get('ts') or 0) - (u['ts'] or 0)) <= 2000:
            u['parts'].append(cl)
            u['stores'].append(o.get('store'))
            if u['decision'] is None or (u['decision'] == 'CANCEL' and o['decision'] == 'ACCEPT'):
                u['decision'] = o['decision'] or u['decision']
            continue
        units.append({'ts': o.get('ts'), 'bundle': bool(o.get('bundle')), 'decision': o['decision'], 'parts': [cl],
                      'stores': [o.get('store')], 'pick': o['pick'], 'drop': o['drop']})
    for u in units:
        p = u['parts']
        u['class'] = 'out' if 'out' in p else 'in' if all(x == 'in' for x in p) else \
            'exempt' if 'exempt' in p and all(x in ('in', 'exempt') for x in p) else 'unknown'
        u['store'] = ' + '.join(x or '?' for x in u['stores'])
    return units


def zone_counts(offers, zone, platform):
    c = {'in_accept': 0, 'in_reject': 0, 'in_cancel': 0, 'out_accept': 0, 'out_reject': 0, 'out_cancel': 0,
         'exempt_accept': 0, 'exempt_reject': 0, 'exempt_cancel': 0,
         'unknown_accept': 0, 'unknown_reject': 0, 'unknown_cancel': 0, 'no_decision': 0, 'night_free': 0}
    for o in zone_units(offers, zone, platform):
        if o['decision'] is None:
            c['no_decision'] += 1; continue
        # 00:00~05:59:59(KST) 콜은 수락률에 안 들어감 (배민, 2026-12-09 마스터. 쿠팡은 확인 전이라 그대로 셈)
        if platform == 'baemin' and o.get('ts') is not None and kst(o['ts']).hour < 6:
            c['night_free'] += 1; continue
        c[o['class'] + {'ACCEPT': '_accept', 'REJECT': '_reject', 'CANCEL': '_cancel'}[o['decision']]] += 1
    return c


BMART_RE = re.compile(r'B마트|비마트')


def zone_done(data, platform):
    """배민 수락률 분모의 완료 수 (2026-12-11 배민 화면으로 확인): 푸드·스토어 완료 전부(권 외 완료·묶음 안 주문 하나하나 포함).
    B마트 완료와 시간외(00:00~05:59) 완료는 빠짐"""
    n = 0
    for e in data['events']:
        if e['type'] != 'DELIVER' or (e.get('app') and e['app'] != platform):
            continue
        if platform == 'baemin' and (kst(e['ts']).hour < 6 or BMART_RE.search(store_name(data, e.get('store')) or '')):
            continue
        n += 1
    return n


def zone_rate(c, target, done=None):
    """done(완료 수)을 주면 배민 공식: 거절률 = 권 내 거절·취소 ÷ (완료 + 권 내 거절·취소) (2026-12-11 배민 '거절률' 화면).
    거절 여유 = 완료 × (1−목표)/목표 − 권 내 거절·취소. done이 없으면(쿠팡, 공식 확인 전) 권 내 수락 ÷ 권 내 결정"""
    if done is not None:
        R = c['in_reject'] + c['in_cancel']
        R2 = R + c['unknown_reject'] + c['unknown_cancel']
        return {'done': done, 'rate': round((1 - R / (done + R)) * 100, 1) if done + R else None, 'target': round(target * 100),
                'spare_rejects': math.floor(done * (1 - target) / target + 1e-9) - R,
                'rate_if_unknown_in': round((1 - R2 / (done + R2)) * 100, 1) if done + R2 else None}
    # 취소(의심)는 수락률에서 '안 받은 것'으로 셈
    n = c['in_accept'] + c['in_reject'] + c['in_cancel']
    r = {'rate': round(c['in_accept'] / n * 100, 1) if n else None, 'target': round(target * 100)}
    # 지금까지 권 내 수락 수로 몇 번 더 거절해도 목표 이상인지 (앞으로 받을 콜은 셈하지 않음)
    r['spare_rejects'] = math.floor(c['in_accept'] * (1 - target) / target + 1e-9) - c['in_reject'] - c['in_cancel'] if n else None
    # 판정 못 한 콜이 모두 권 내였다면 (가장 나쁜 경우)
    w = n + c['unknown_accept'] + c['unknown_reject'] + c['unknown_cancel']
    r['rate_if_unknown_in'] = round((c['in_accept'] + c['unknown_accept']) / w * 100, 1) if w else None
    return r


def zone_report(src, d, data, atlas, now, zcfg, who, platform):
    zname = (zcfg.get('riders') or {}).get(who)
    zone = (zcfg.get('zones') or {}).get(zname) if zname else None
    if not zone:
        return None
    target = zone.get('target') or (0.9 if platform == 'coupang' else 0.8)
    today = offer_places(data, atlas) if data is not None else []
    week = []
    bm = platform == 'baemin'
    tdone = zone_done(data, platform) if bm and data is not None else (0 if bm else None)
    wdone = 0 if bm else None
    ws = week_start(d)
    dd = ws
    while dd <= d:
        x = data if dd == d else load_day(src, dd)
        if x is not None:
            week += today if dd == d else offer_places(x, atlas)
            if bm:
                wdone += zone_done(x, platform)
        dd += timedelta(days=1)
    tc, wc = zone_counts(today, zone, platform), zone_counts(week, zone, platform)

    def row(o):
        pn = lambda p: None if p is None else ('격자 밖' if p.get('out') else p.get('dong') or '/'.join(p.get('dongs') or []) or p.get('gu'))
        return {'time': clock(o['ts']), 'store': o['store'], 'class': o['class'], 'pick': pn(o['pick']), 'drop': pn(o['drop']),
                **({'bundle': o['parts']} if o['bundle'] else {})}
    tu = zone_units(today, zone, platform)
    return {'zone': zname, 'platform': platform, 'week_from': ws.isoformat(),
            'today': {**tc, **zone_rate(tc, target, tdone)}, 'week': {**wc, **zone_rate(wc, target, wdone)},
            'rejects_today': [row(o) for o in tu if o['decision'] == 'REJECT'],
            'cancels_today': [row(o) for o in tu if o['decision'] == 'CANCEL'],
            'note': '배민 수락률 = 1 − 권 내 거절·취소 ÷ (완료 + 권 내 거절·취소) — 분모는 완료(done: 권 외 완료·묶음 주문 하나하나 포함, B마트·00~06시 완료 제외), 거절은 권 내만(2026-12-11 배민 화면으로 확인). spare_rejects = 완료×0.25 − 권 내 거절·취소. 쿠팡은 공식 확인 전이라 권 내 수락 ÷ 권 내 결정. 거절 판정은 권 내 콜만(배민은 B마트·배민스토어·편의점·마트 제외, 회수 콜은 포함 — 고객지·가게 중 한 곳이라도 권 외면 권 외), 배민은 00:00~05:59 콜은 빼고(night_free), 취소도 안 받은 것으로 셈. cancel = 수락했는데 가게 픽업·완료가 없는 건(취소 의심, 인식 누락일 수도). unknown = 픽업지·도착지를 몰라 판정 못 함(수락률에서 뺌). 묶음 콜은 콜 하나로, 한 곳이라도 권 외면 묶음 전체 권 외(bundle = 카드별 판정). 픽업지는 실제 간 GPS → 마스터·지인 누구든 간 가게 위치 → 지점명(내 위치 추정은 오차가 커서 안 씀, 2026-12-11)'}


# ---------- 배차 연구 (2026-12-08) ----------
# 콜이 온 순간의 상태·여는 방식(바로 / 배너에서 흘리다 열기)·콜 표시(조리완료·할증·묶음)·결정을 콜마다 붙이고,
# 상태별·여는 방식별·미션 직전 표로 묶는다. 표시(#…)는 앱 1.0.111부터(그 전 날은 조리완료만 메모 글자로).
TAG_RE = re.compile(r'#(바로|대기\d+초|조리완료|할증:\S+|묶음\d+|\d+초|B마트|배민스토어|회수)(?=\s|$)')


def offer_tags(e):
    tags = list(e.get('tags') or []) or TAG_RE.findall(str(e.get('note') or ''))
    note = str(e.get('note') or '')
    r = {'open': None, 'wait_s': None, 'ready': None, 'surge': None, 'bundle_n': None, 'sec': None, 'tagged': bool(tags)}
    for t in tags:
        if t == '바로':
            r['open'] = 'direct'
        elif t.startswith('대기'):
            r['open'] = 'banner'; r['wait_s'] = int(re.sub(r'\D', '', t) or 0)
        elif t == '조리완료':
            r['ready'] = True
        elif t.startswith('할증:'):
            r['surge'] = t[3:]
        elif t.startswith('묶음'):
            r['bundle_n'] = int(re.sub(r'\D', '', t) or 0) or None
        elif t.endswith('초'):
            r['sec'] = int(t[:-1])
    if r['ready'] is None and '픽업지' in note:   # 옛 기록: 메모에 카드 글자가 통째로 있음
        r['ready'] = '조리완료' in note
    if tags and r['ready'] is None:
        r['ready'] = False
    return r


JUST_S = 20   # 완료 직후·픽업 직후 = 버튼 누른 뒤 20초 안 (2026-12-09 마스터: 완료 2분·픽업 90초 → 20초)


def state_at(evs, trips, ts):
    """콜이 온 순간 상태: 빈손 / 완료 직후 / 픽업 직후 / 가게 가는 중 / 가게에서 대기 / 전달 가는 중"""
    carrying = sum(1 for t in trips if (t.accept or t.arrive or t.pickup) is not None
                   and min(x['ts'] for x in (t.accept, t.arrive, t.pickup) if x is not None) <= ts
                   and (t.deliver is None or t.deliver['ts'] > ts))
    last = None
    for x in evs:
        if x['ts'] >= ts:
            break
        if x['type'] in ('ACCEPT', 'ARRIVE', 'READY', 'PICKUP', 'DELIVER'):
            last = x
    ago = (ts - last['ts']) / 1000 if last else None
    if carrying == 0:
        # 완료 직후 = 완료를 누른 뒤 20초 안 (2026-12-09 마스터: 완료를 누르면 그 상태를 기준으로 콜이 들어옴,
        # 버튼 직후 콜은 누르기 전·후 어느 상태 기준 배정인지 애매한 구간). 그 뒤는 빈손. 픽업 직후도 같은 20초
        st = '완료 직후' if last and last['type'] == 'DELIVER' and ago <= JUST_S else '빈손'
    elif last and last['type'] == 'PICKUP' and ago <= JUST_S:
        st = '픽업 직후'
    elif last and last['type'] in ('ARRIVE', 'READY'):
        st = '가게에서 대기'
    elif last and last['type'] == 'ACCEPT':
        st = '가게 가는 중'
    else:
        st = '전달 가는 중'
    return st, carrying


def notify_before(evs, ts, span=2 * 40000):
    """ts 앞(포함) span 안의 마지막 배너 NOTIFY"""
    return next((x for x in reversed(evs) if x['type'] == 'NOTIFY' and ts - span <= x['ts'] <= ts), None)


def notify_lag_ms(nt):
    """NOTIFY 메모 '+N초' = 콜이 뜬 뒤 N초 만에 배너를 봄 (1.0.115~ '[신규]' 알림 기준). 없으면 0"""
    m = NOTIFY_RE.match(str(nt.get('note') or '')) if nt else None
    return int(m.group(1)) * 1000 if m else 0


def offer_arrival(evs, e, tg):
    """콜이 실제로 뜬 시각 (2026-12-09 마스터: 분석 기준은 '콜이 온 순간'의 상태 — 배너가 떠 있는 동안 완료를 눌러도 배정된 콜은 안 바뀜).
    카드 남은 초가 있으면 콜 시계(40초)로 거꾸로, 없으면 #대기N초 + 배너 NOTIFY '+N초', 둘 다 없으면 카드를 연 시각"""
    if tg.get('sec') is not None and 0 <= tg['sec'] <= OFFER_WINDOW_MS // 1000:
        return e['ts'] - (OFFER_WINDOW_MS - tg['sec'] * 1000)
    if tg.get('wait_s') is not None:
        seen = e['ts'] - tg['wait_s'] * 1000
        return seen - notify_lag_ms(notify_before(evs, seen + 1000))
    return e['ts']


def lapse_arrival(evs, e):
    """흘린 콜이 뜬 시각: 그 콜의 배너 NOTIFY(처음 본 시각) − '+N초'. NOTIFY가 없으면 콜 끝(LAPSE) − 40초"""
    nt = notify_before(evs, e['ts'])
    return nt['ts'] - notify_lag_ms(nt) if nt else e['ts'] - OFFER_WINDOW_MS


def _rate_tbl(rows, key):
    g = {}
    for r in rows:
        k = key(r)
        if k is not None:
            g.setdefault(k, []).append(r)
    out = []
    for k, v in g.items():
        dec = [r for r in v if r['decision'] in ('ACCEPT', 'REJECT', 'CANCEL')]
        fares = [r['fare'] for r in v if r['fare']]
        vals = [r['drop_value'] for r in v if r['drop_value']]
        known_b = [r for r in v if r['bundle_n'] is not None or r['tagged']]
        known_r = [r for r in v if r['ready'] is not None]
        zc = [r for r in v if r['zone'] in ('in', 'out')]
        out.append({'k': k, 'n': len(v),
                    'accept_pct': round(sum(1 for r in dec if r['decision'] == 'ACCEPT') / len(dec) * 100) if dec else None,
                    'fare_avg': round(sum(fares) / len(fares)) if fares else None,
                    'bundle_pct': round(sum(1 for r in known_b if r['bundle_n']) / len(known_b) * 100) if known_b else None,
                    'ready_pct': round(sum(1 for r in known_r if r['ready']) / len(known_r) * 100) if known_r else None,
                    'out_zone_pct': round(sum(1 for r in zc if r['zone'] == 'out') / len(zc) * 100) if zc else None,
                    'drop_value_med': round(_med(vals)) if vals else None})
    out.sort(key=lambda x: -x['n'])
    return out


def dispatch_rows(data, atlas, zone, dvals, missions):
    """콜마다 한 줄 (배차 연구)"""
    evs = data['events']
    trips = build_trips(data)
    plist = offer_places(data, atlas)
    places = {o['ts']: o for o in plist}
    # 묶음 콜은 카드마다가 아니라 묶음 전체로 권 내·외 (2026-12-11)
    ucls = {u['ts']: u['class'] for u in zone_units(plist, zone, 'coupang') if u['bundle']} if zone else {}
    starts = sorted({m['from_ts'] for m in (missions or []) if m.get('from_ts')})
    rows = []
    for e in evs:
        if e['type'] != 'OFFER':
            continue
        o = places.get(e['ts']) or {}
        tg = offer_tags(e)
        arr = offer_arrival(evs, e, tg)
        st, car = state_at(evs, trips, arr)          # 콜이 온 순간 (분석 기준)
        st_open = state_at(evs, trips, e['ts'])[0]   # 카드를 연 순간 (참고)
        drop = o.get('drop')
        dong = None if drop is None else ('격자 밖' if drop.get('out') else drop.get('dong'))
        zc = None
        if zone and o:
            zc = ucls.get(e['ts']) or zone_class(o.get('pick'), drop, zone)
        nxt = next((x for x in starts if x >= e['ts']), None)
        rows.append({'ts': e['ts'], 'time': clock(e['ts']), 'store': o.get('store'), 'fare': e.get('amount'),
                     'state': st, 'carrying': car, 'state_open': st_open, 'arrive_s': round((e['ts'] - arr) / 1000),
                     **tg, 'zone': zc, 'drop': dong,
                     'drop_value': (dvals or {}).get(dong), 'decision': o.get('decision'),
                     'min_to_mission': round((nxt - e['ts']) / 60000) if nxt else None})
    return rows


def dispatch_summary(rows, data):
    evs = data['events']
    notify = [e for e in evs if e['type'] == 'NOTIFY']
    lapse = [e for e in evs if e['type'] == 'LAPSE']
    tagged = [r for r in rows if r['tagged']]
    banner = [r for r in tagged if r['open'] == 'banner']

    def wait_band(r):
        if not r['tagged']:
            return None
        if r['open'] == 'direct':
            return '바로 뜸'
        w = r['wait_s'] or 0   # '흘림'은 안 연 콜에만 쓰는 말 (2026-12-09) — 연 콜은 '확인'
        return '배너 보고 30초 안 확인' if w < 30 else '배너 보고 30초 이상 확인'

    def mission_band(r):
        m = r['min_to_mission']
        return None if m is None else ('미션 30분 전 안' if m <= 30 else '미션 30분 전 밖')
    return {
        'offers': len(rows), 'tagged': len(tagged),
        'banner': {'notify': len(notify), 'lapse': len(lapse), 'opened': len(banner),
                   'open_wait_med': _med(r['wait_s'] for r in banner)},
        'dispatch_toggles': [{'time': clock(e['ts']), 'on': e['type'] == 'DISPATCH_ON'} for e in evs if e['type'] in ('DISPATCH_ON', 'DISPATCH_OFF')],
        'by_state': _rate_tbl(rows, lambda r: r['state']),
        'by_open': _rate_tbl(rows, wait_band),
        'by_mission': _rate_tbl(rows, mission_band),
        'by_ready': _rate_tbl(rows, lambda r: None if r['ready'] is None else ('조리완료 표시' if r['ready'] else '조리 중')),
        'by_surge': _rate_tbl([r for r in tagged], lambda r: r['surge'] or '할증 없음'),
    }


# ---------- 흘림 분석 (2026-12-09 v113, v115 '[신규]' 알림 기준) ----------
# 흘림 = 배민 앱에서 배너를 보고도 콜이 끝날 때까지 안 누른 것(LAPSE, 앱이 콜 끝 시각으로 기록).
# LAPSE 메모 '늦게 봄' = 처음 봤을 때 남은 시간 3초 미만(사실상 판단 불가) → 흘림 수엔 넣고 흘린 뒤 비교에선 뺌.
# NOTIFY 메모 '+N초' = '[신규]' 알림 뒤 N초 만에 봄(v115~, v113~114는 게이지 측정 실패로 늘 비어 있음), 없음 = 배민 보던 중 뜸,
# '추정' = 다른 화면에서 돌아와 봤는데 알림이 없음.
# 흘림마다 그때 상태·위치·다음 배너까지·다음에 확인한 콜을 붙이고, 같은 상태에서 '확인한 뒤 다음 배너까지'와 비교한다.
# 흘린 콜을 받았을 때의 결과는 관측할 수 없으니 해석은 경향까지만.
NOTIFY_RE = re.compile(r'^\+(\d+)초$')
OLD_LAPSE_RE = re.compile(r'^\d+초$')   # v111~112 옛 흘림 메모(흘린 초)
LATE = '늦게 봄'
OFFER_WINDOW_MS = 40000


def lapse_ok(data):
    """새 판정(1.0.113~) 기록이 있는 날인가: 옛 'N초' 꼴이 아닌 LAPSE, 또는 NOTIFY 메모('+N초'·'추정')"""
    evs = data['events']
    return (any(e['type'] == 'LAPSE' and not OLD_LAPSE_RE.match(str(e.get('note') or '')) for e in evs)
            or any(e['type'] == 'NOTIFY' and (NOTIFY_RE.match(str(e.get('note') or '')) or e.get('note') == '추정') for e in evs))


def lapse_note_ok(data):
    """NOTIFY 메모('+N초'·'추정')가 들어 있는 기록인가 (지인 앱 1.0.116~)"""
    return any(e['type'] == 'NOTIFY' and e.get('note') for e in data['events'])


def call_arrivals(evs):
    """콜이 온 시각: 배너(NOTIFY 처음 본 시각 − '+N초'('[신규]' 알림 기준)) + 배너 없이 바로 뜬 콜(OFFER #바로)"""
    out = set()
    for e in evs:
        if e['type'] == 'NOTIFY':
            m = NOTIFY_RE.match(str(e.get('note') or ''))
            out.add(e['ts'] - (int(m.group(1)) * 1000 if m else 0))
        elif e['type'] == 'OFFER' and offer_tags(e)['open'] == 'direct':
            out.add(e['ts'])
    return sorted(out)


def lapse_rows(data, atlas, rows, master):
    """흘림마다 한 줄 + 비교용 '확인한 콜' 줄. rows = dispatch_rows (확인한 콜, 묶음은 가게마다)"""
    evs = data['events']
    trips = build_trips(data)
    shifts = [(x['start'], x['end'] if x.get('end') is not None else max([e['ts'] for e in evs] or [x['start']]) + 1)
              for x in data['shifts']]
    offs = dispatch_off_spans(evs, shifts)
    arr = call_arrivals(evs)
    calls = {}
    for r in rows:   # 묶음은 같은 시각 카드들 → 콜 하나
        calls.setdefault(r['ts'], []).append(r)
    cts = sorted(calls)

    def nxt_arrival(ts, strict):
        sh = next(((x, y) for x, y in shifts if x <= ts < y), None)
        a = next((x for x in arr if (x > ts if strict else x >= ts)), None)
        if a is None or sh is None or a >= sh[1] or any(p < a and ts < q for p, q in offs):
            return None   # 운행이 끝났거나 그사이 배차를 껐으면 비교 안 함
        return round((a - ts) / 1000)

    def nxt_call(ts):
        t = next((x for x in cts if x > ts), None)
        if t is None:
            return None
        v = calls[t]
        fares = [r['fare'] for r in v if r['fare']]
        return {'time': clock(t), 'min_after': round((t - ts) / 60000, 1), 'fare': sum(fares) if fares else None,
                'bundle_n': v[0]['bundle_n'], 'ready': v[0]['ready'], 'zone': v[0]['zone'],
                'decision': 'ACCEPT' if any(r['decision'] == 'ACCEPT' for r in v) else v[0]['decision'],
                'stores': [r['store'] for r in v]}
    lr = []
    for e in evs:
        if e['type'] != 'LAPSE':
            continue
        t_arr = lapse_arrival(evs, e)
        st, car = state_at(evs, trips, t_arr)   # 콜이 온 순간 (분석 기준)
        p = pos_at(data.get('points') or [], t_arr)
        lat, lng = p if p else loc(data, e)
        dong = atlas.dong(lat, lng) if lat is not None else None
        nt = notify_before(evs, e['ts'])
        # 추정 = 다른 화면에서 돌아와 봤는데 '[신규]' 알림이 없던 콜 (지인은 앱 1.0.116부터 메모가 옴)
        est = None if nt is None or not (master or lapse_note_ok(data)) else nt.get('note') == '추정'
        lr.append({'ts': e['ts'], 'time': clock(e['ts']), 'arrive_time': clock(t_arr), 'state': st, 'carrying': car,
                   'state_end': state_at(evs, trips, e['ts'])[0], 'dong': dong, 'est': est, 'n': e.get('amount') or 1,
                   'late': e.get('note') == LATE,
                   'next_banner_s': nxt_arrival(e['ts'], False), 'next': nxt_call(e['ts'])})
    cr = []
    for t in cts:
        v = calls[t]
        n = nxt_call(t)
        cr.append({'ts': t, 'state': v[0]['state'], 'next_banner_s': nxt_arrival(t, True), 'next_fare': n['fare'] if n else None})
    return lr, cr


def lapse_summary(lr, cr):
    """상태별: 흘림 횟수(늦게 봄·추정 건수 따로) · 흘린 뒤 다음 배너까지 · 다음 확인 콜 단가 vs 같은 상태에서 확인한 뒤.
    '늦게 봄'(남은 3초 미만에 처음 봄)은 흘림 수엔 넣고 흘린 뒤 비교에선 뺀다"""
    def avg(v):
        v = [x for x in v if x is not None]
        return round(sum(v) / len(v)) if v else None

    def block(L, C):
        K = [r for r in L if not r.get('late')]
        return {'lapse': len(L), 'lapse_orders': sum(r.get('n') or 1 for r in L), 'lapse_late': sum(1 for r in L if r.get('late')),
                'lapse_est': sum(1 for r in L if r['est']) if any(r['est'] is not None for r in L) else None,
                'after_lapse_next_s_med': _med(r['next_banner_s'] for r in K if r['next_banner_s'] is not None),
                'after_lapse_next_fare_avg': avg(r['next']['fare'] for r in K if r['next']),
                'confirm_n': len(C),
                'after_confirm_next_s_med': _med(r['next_banner_s'] for r in C if r['next_banner_s'] is not None),
                'after_confirm_next_fare_avg': avg(r['next_fare'] for r in C)}
    states = sorted({r['state'] for r in lr}, key=lambda k: -sum(1 for r in lr if r['state'] == k))
    return {'all': block(lr, cr),
            'by_state': [dict(k=k, **block([r for r in lr if r['state'] == k], [r for r in cr if r['state'] == k])) for k in states]}


def dispatch_report(src, d, data, atlas, now, zone, values, hint, days=LEG_HIST_DAYS):
    dvals = {x['drop_dong']: x['eff_rate_med'] for x in (values or {}).get('by_drop_dong', []) if x['n'] >= 5}
    master = src['kind'] == 'master'

    def miss(x, dd):
        return [{'from_ts': m['from']} for m in (x.get('missions') or []) if isinstance(m.get('from'), (int, float))]

    def lapses(x, rows):
        """배민·새 판정(1.0.113~) 날만. 그 전 날·쿠팡(배너 인식 없음)은 None (리포트에서 흘림 행 생략)"""
        return lapse_rows(x, atlas, rows, master) if lapse_ok(x) and platform_of(x, hint) == 'baemin' else None
    today = dispatch_rows(data, atlas, zone, dvals, miss(data, d)) if data is not None else []
    tl = lapses(data, today) if data is not None else None
    hist = list(today)
    hl, hc = list(tl[0]) if tl else [], list(tl[1]) if tl else []
    for i in range(1, days + 1):
        dd = d - timedelta(days=i)
        x = load_day(src, dd)
        if x is not None:
            r = dispatch_rows(x, atlas, zone, dvals, miss(x, dd))
            hist += r
            lx = lapses(x, r)
            if lx:
                hl += lx[0]; hc += lx[1]
    td = dispatch_summary(today, data) if data is not None else None
    if td is not None:
        td['lapse'] = None if tl is None else {**lapse_summary(*tl),
                                                'rows': [{k: v for k, v in r.items() if k != 'ts'} for r in tl[0]]}
    hs = dispatch_summary(hist, {'events': []})
    hs['lapse'] = lapse_summary(hl, hc) if hl or hc else None
    out = {'today': td,
           'hist': hs,
           'rows': [{k: r[k] for k in ('time', 'store', 'fare', 'state', 'carrying', 'state_open', 'arrive_s', 'open', 'wait_s', 'ready', 'surge',
                                       'bundle_n', 'sec', 'zone', 'drop', 'drop_value', 'decision', 'min_to_mission')} for r in today],
           'note': '배차 연구: 콜이 온 순간 상태(빈손·완료 직후(완료 뒤 20초 안)·픽업 직후(픽업 뒤 20초 안)·가게 가는 중·가게에서 대기·전달 가는 중)와 여는 방식(바로 뜸 / 배너 보고 30초 안·이상 확인), '
                   '콜 표시(조리완료=음식이 이미 다 돼 떠돌던 콜일 가능성, 할증, 묶음)·권 내외·도착 동네 실질 시급(drop_value, 표본 5건 이상)·결정. '
                   'hist = 오늘 포함 최근 ' + str(days + 1) + '일. 표시(#)는 앱 1.0.111부터라 그 전 날은 여는 방식·묶음·할증이 비어 있음. '
                   '12/7 근무일까지는 배민 묶음 콜이 인식 안 돼 그 전 콜 수·수락이 적게 잡힘. 흘림(LAPSE)은 수락률에 안 들어감. '
                   'lapse(앱 1.0.113~ 날만, 그 전은 null): 흘림 = 배너를 보고도 콜이 끝날 때까지 안 누름(본 적 없는 배너는 기록 안 함). '
                   '콜 시작 = 배민 보던 중이면 배너를 처음 본 시각, 다른 화면이었으면 배민 \'[신규]\' 알림 시각(1.0.115~). '
                   '상태(state)는 모두 **콜이 온 순간** 기준(카드 남은 초·#대기N초·NOTIFY \'+N초\'로 거꾸로 계산, v9) — 콜 rows의 state_open = 카드를 연 순간, arrive_s = 콜이 뜬 뒤 연 데까지 초. '
                   '흘림 rows의 arrive_time·dong도 콜이 온 순간, state_end = 콜 끝 순간(참고), n = 배너의 \'N건\'. lapse = 흘림 횟수, lapse_orders = 흘린 배너에 보인 건수 합(놓친 주문 수라고 단정하지 말 것). '
                   'by_state마다 흘림 수·늦게 봄(lapse_late: 남은 3초 미만에 처음 봐 사실상 판단 불가, 흘린 뒤 비교에서 뺌)·'
                   '추정(lapse_est: 다른 화면에서 돌아와 봤는데 알림이 없어 처음 본 시각으로 판정, 마스터만)·흘린 뒤 다음 배너까지 중앙값(초)·다음 확인 콜 단가 vs '
                   '같은 상태에서 확인한 뒤 다음 배너까지·다음 콜 단가. 배차 끈 구간·운행 끝을 넘는 건 비교에서 뺌. '
                   '흘린 콜을 받았을 때의 결과는 알 수 없으니 단정하지 말 것.'}
    return out


def trip_values(data, atlas, now, who, platform, d):
    """완료한 건마다 '실질 시급' 재료: 배달료, 매달린 시간(수락→완료), 끝난 뒤 다음 일까지 대기.
    실질 시급 = 배달료 ÷ (매달린 시간 + 끝난 뒤 빈손 대기). 묶음 중간 완료는 대기 0."""
    evs = data['events']
    shifts = [(x['start'], now if x.get('end') is None else x['end']) for x in data['shifts']]
    done = [t for t in build_trips(data) if t.deliver]
    spans = sorted(((t,) + work_span(t, evs) for t in done), key=lambda z: z[1])
    busy = []
    for _, a, b, _e in spans:
        if busy and a <= busy[-1][1]:
            busy[-1][1] = max(busy[-1][1], b)
        else:
            busy.append([a, b])
    out = []
    for t, a, b, est in spans:
        wait = 0.0
        blk = next((i for i, x in enumerate(busy) if x[0] <= b <= x[1]), None)
        if blk is not None and busy[blk][1] == b:
            if blk + 1 < len(busy) and any(x <= b and busy[blk + 1][0] <= y for x, y in shifts) \
                    and busy[blk + 1][0] - b <= WAIT_CAP_MS:
                wait = (busy[blk + 1][0] - b) / 60000
            else:
                wait = None   # 운행 끝·긴 쉼 → 대기 모름
        pe = t.arrive or t.pickup
        out.append({'who': who, 'platform': platform, 'date': d.isoformat(), 'hour': kst(b).hour,
                    'pick': place_gps(atlas, *loc(data, pe)) if pe else None,
                    'drop': place_gps(atlas, *loc(data, t.deliver)),
                    'fare': t.fare, 'busy_min': round((b - a) / 60000, 1), 'wait_min': None if wait is None else round(wait, 1),
                    'est': est})
    return out


def night(h):
    return h >= 21 or h < 6


def value_table(rows, zone=None, min_n=3):
    """도착 동네별 실질 시급. 마스터·지인, 배민·쿠팡, 낮·밤을 모두 합치고 몇 건씩인지 같이 적는다."""
    ok = [r for r in rows if r['fare'] and r['wait_min'] is not None and r['drop']]
    allv = [r['fare'] * 60 / max(r['busy_min'] + r['wait_min'], 1) for r in ok]
    g = {}
    for r in ok:
        k = '격자 밖' if r['drop'].get('out') else r['drop']['dong']
        g.setdefault(k, []).append(r)
    out = []
    for k, v in g.items():
        if len(v) < min_n:
            continue
        rate = [r['fare'] * 60 / max(r['busy_min'] + r['wait_min'], 1) for r in v]
        ws = [r['wait_min'] for r in v]
        out.append({'drop_dong': k, 'n': len(v),
                    'n_by': {w: sum(1 for r in v if (r['who'] == 'master') == (w == 'master')) for w in ('master', 'friends')},
                    'n_night': sum(1 for r in v if night(r['hour'])), 'n_coupang': sum(1 for r in v if r['platform'] == 'coupang'),
                    'in_zone': in_zone(v[0]['drop'], zone) if zone else None,
                    'fare_med': _med(r['fare'] for r in v), 'busy_med': _med(r['busy_min'] for r in v),
                    'wait_after_avg': round(sum(ws) / len(ws), 1),
                    'empty_after_pct': round(sum(1 for w in ws if w >= 5) / len(ws) * 100), 'eff_rate_med': round(_med(rate))})
    out.sort(key=lambda x: x['eff_rate_med'])
    return {'all_med': round(_med(allv)) if allv else None, 'all_n': len(allv), 'by_drop_dong': out,
            'note': '실질 시급 = 배달료 ÷ (수락→완료 + 끝난 뒤 다음 일까지 빈손). 낮은 순. 마스터·지인·배민·쿠팡·낮·밤 합침. '
                    'empty_after_pct = 그 동네에서 끝낸 뒤 5분 넘게 빈손이었던 비율(완료 전에 다음 콜이 붙으면 대기 0)'}


def pooled_values(src, d, atlas, now, hint, zcfg, share_dir, days=LEG_HIST_DAYS):
    rows = []
    for i in range(0, days + 1):
        dd = d - timedelta(days=i)
        x = load_day(src, dd)
        if x is not None:
            rows += trip_values(x, atlas, now, 'master' if src['kind'] == 'master' else src['rider'], platform_of(x, hint), dd)
    if share_dir:
        for rid in (zcfg.get('riders') or {}):
            if rid == 'master' or (src['kind'] == 'share' and rid == src.get('rider')):
                continue
            s2 = {'kind': 'share', 'dir': share_dir, 'rider': rid}
            for i in range(0, days + 1):
                dd = d - timedelta(days=i)
                x = load_day(s2, dd)
                if x is not None:
                    rows += [dict(r, who='friend') for r in trip_values(x, atlas, now, rid, platform_of(x, None), dd)]
    if src['kind'] == 'share' and src.get('master_dir'):
        ms = {'kind': 'master', 'dir': src['master_dir'], 'stores': read_json(os.path.join(src['master_dir'], 'stores.json')) or []}
        for i in range(0, days + 1):
            dd = d - timedelta(days=i)
            x = load_day(ms, dd)
            if x is not None:
                rows += [dict(r, who='friend') for r in trip_values(x, atlas, now, 'owner', platform_of(x, 'baemin'), dd)]
    if src['kind'] == 'share':
        for r in rows:
            if r['who'] == src['rider']:
                r['who'] = 'master'   # n_by의 'master' = 리포트 받는 본인
    return rows


# ---------- 콜 흐름 (2026-12-18 마스터 회의) ----------
# 마스터 기준: 콜사 = 수락 → 다음 수락 간격(배달 가는 동안 안 꽂힌 시간·출근 직후·빈손 복귀 포함).
# 2시간대마다 본인 최근 28일 간격의 상위 25%(p75)를 넘으면 '평소보다 안 꽂힌 구간'.
# 갈 만한 콜 = 받은 콜 + 거른 이유가 데드엔드·마트·격자 밖이 아닌 콜. 데드엔드 = 내린 뒤 5분 넘게 빈손 20% 이상.
FLOW_HIST_DAYS = 28           # 콜 간격 기준(본인)
FLOW_MAP_DAYS = 60            # 대기 지도(본인 + 같은 플랫폼 지인)
FLOW_GAP_CAP_MIN = 90          # 이보다 긴 간격은 쉼·퇴근으로 보고 기준에서 뺌
DEAD_PCT, DEAD_N, LEAN_N = 20, 10, 4
WAITMAP_MIN_EMPTY = 10         # 대기 지도: 그 동·시간대 빈손 10분 이상만


def block2(h):
    a = h // 2 * 2
    return '%02d-%02d' % (a, a + 2)


def night_h(h):
    return h >= 18 or h < 6


def _shift_spans(data, now):
    return [(x['start'], now if x.get('end') is None else x['end']) for x in data['shifts']]


def _busy_spans(data):
    evs = data['events']
    sp = sorted(work_span(t, evs)[:2] for t in build_trips(data) if t.deliver)
    out = []
    for a, b in sp:
        if out and a <= out[-1][1]:
            out[-1][1] = max(out[-1][1], b)
        else:
            out.append([a, b])
    return [tuple(x) for x in out]


def _empty_spans(data, now):
    shifts = _shift_spans(data, now)
    off = dispatch_off_spans(data['events'], shifts)
    busy = _busy_spans(data)
    out = []
    for a, b in shifts:
        out += minus_spans(a, b, busy + off)
    return out


def _accepts(data):
    return sorted(e['ts'] for e in data['events'] if e['type'] == 'ACCEPT')


def _pos_at(points, ts):
    best = None
    for p in points:
        if abs(p[0] - ts) <= 180000 and (best is None or abs(p[0] - ts) < abs(best[0] - ts)):
            best = p
    return (best[1], best[2]) if best else (None, None)


def _gaps_of(data, now):
    """[(시작, 끝, 종류)] 종류 start(출근→첫 수락)·between·end(마지막 수락→운행 끝, 다음 콜 없음)"""
    out = []
    acc = _accepts(data)
    for a, b in _shift_spans(data, now):
        xs = [t for t in acc if a <= t <= b]
        if not xs:
            out.append((a, b, 'none'))
            continue
        out.append((a, xs[0], 'start'))
        out += [(x, y, 'between') for x, y in zip(xs, xs[1:])]
        out.append((xs[-1], b, 'end'))
    return out


def flow_history(src, d, atlas, now, others=(), days=FLOW_HIST_DAYS, map_days=FLOW_MAP_DAYS):
    """최근 기록(오늘 제외)으로 2시간대별 콜 간격 기준(본인만)과 빈손 대기 지도(본인 + others = 같은 플랫폼 지인)"""
    gaps, emp, acc, cen = {}, {}, {}, {}
    picks = {}
    ndays = 0
    jobs = [(src, i) for i in range(1, map_days + 1)] + [(o, i) for o in others for i in range(1, map_days + 1)]
    for sx, i in jobs:
        dd = d - timedelta(days=i)
        x = load_day(sx, dd)
        if x is None or not x['shifts']:
            continue
        own = sx is src
        if own and i <= days:
            ndays += 1
            for a, b, k in _gaps_of(x, now):
                if k == 'between' and (b - a) / 60000 < FLOW_GAP_CAP_MIN:
                    gaps.setdefault(block2(kst(a).hour), []).append((b - a) / 60000)
        pts = x.get('points') or []
        es = _empty_spans(x, now)
        for a, b in es:
            prev = None
            for p in pts:
                if p[0] < a or p[0] > b:
                    continue
                if prev is not None:
                    dt = min(p[0] - prev[0], 120000) / 60000
                    dg = atlas.dong(prev[1], prev[2])
                    if dg:
                        k = (block2(kst(prev[0]).hour), dg)
                        emp[k] = emp.get(k, 0) + dt
                        c = cen.setdefault(dg, [0.0, 0.0, 0])
                        c[0] += prev[1]; c[1] += prev[2]; c[2] += 1
                prev = p
        # 꿀존(2026-12-18): 시간대별 픽업 가게 위치(수락 시각 기준) — 누구 기록이든
        byname = {v['name']: (v['lat'], v['lng']) for v in x['store_map'].values() if v.get('name') and v.get('lat') is not None}
        for tr in build_trips(x):
            if not tr.deliver:
                continue
            a0 = work_span(tr, x['events'])[0]
            nm = tr.store if isinstance(tr.store, str) else store_name(x, tr.store)
            ll = byname.get(nm) or (x.get('store_names') or {}).get(nm)
            if ll:
                la, ln = ll[0], ll[1]
            else:
                pe = tr.arrive or tr.pickup
                la, ln = loc(x, pe) if pe else (None, None)
            if nm and (EXEMPT_RE.search(nm) or nm in ('배달료', '미확인')):
                continue      # 마트·B마트는 거르는 콜이라 꿀존에서 뺌
            if la is not None:
                picks.setdefault(block2(kst(a0).hour), []).append((la, ln, nm))
        for t in _accepts(x):
            if any(a - 1000 <= t <= b + 60000 for a, b in es):
                la, ln = _pos_at(pts, t)
                dg = atlas.dong(la, ln)
                if dg:
                    k = (block2(kst(t).hour), dg)
                    acc[k] = acc.get(k, 0) + 1
    thr = {}
    allg = sorted(g for v in gaps.values() for g in v)
    for blk, v in gaps.items():
        v = sorted(v)
        use = v if len(v) >= 8 else allg
        thr[blk] = {'n': len(v), 'med': round(_med(v), 1), 'p75': round(use[int(len(use) * .75)], 1) if use else None,
                    'fallback': len(v) < 8}
    wmap = {}
    for (blk, dg), m in emp.items():
        if m < WAITMAP_MIN_EMPTY:
            continue
        n = acc.get((blk, dg), 0)
        c = cen.get(dg)
        wmap.setdefault(blk, []).append({'dong': dg, 'empty_min': round(m), 'accepts': n,
                                         'exp_wait_min': round(m / n, 1) if n else None,
                                         'lat': round(c[0] / c[2], 5) if c else None, 'lng': round(c[1] / c[2], 5) if c else None})
    for v in wmap.values():
        v.sort(key=lambda r: (r['exp_wait_min'] is None, r['exp_wait_min'] or 0))
    return {'honey': honey_spots(picks, atlas), 'days': ndays, 'all_p75': round(allg[int(len(allg) * .75)], 1) if allg else None, 'thr': thr, 'wait_map': wmap}


HONEY_CELL = (0.0009, 0.00113)   # 약 100m
HONEY_R = 3                       # 반경 3칸(약 300m) 안 픽업 수
HONEY_SEP_M = 700                 # 꿀존끼리 최소 거리


def honey_spots(picks, atlas):
    """2시간대마다 픽업 가게가 가장 몰린 지점(꿀존) 최대 3곳 + 점들. 누구 기록이든 합침."""
    out = {}
    for blk, pts in picks.items():
        if len(pts) < 5:
            continue
        cells = {}
        for la, ln, nm in pts:
            k = (int(la / HONEY_CELL[0]), int(ln / HONEY_CELL[1]))
            cells[k] = cells.get(k, 0) + 1
        score = {}
        for (r, c), n in cells.items():
            for dr in range(-HONEY_R, HONEY_R + 1):
                for dc in range(-HONEY_R, HONEY_R + 1):
                    if dr * dr + dc * dc <= HONEY_R * HONEY_R + 1:
                        k = (r + dr, c + dc)
                        score[k] = score.get(k, 0) + n
        spots = []
        for k, sc in sorted(score.items(), key=lambda x: -x[1]):
            if len(spots) >= 3 or sc < 3:
                break
            cla, cln = (k[0] + .5) * HONEY_CELL[0], (k[1] + .5) * HONEY_CELL[1]
            if any(hav(cla, cln, sp['lat'], sp['lng']) < HONEY_SEP_M for sp in spots):
                continue
            near = [p for p in pts if hav(cla, cln, p[0], p[1]) <= 350]
            if len(near) < 3:
                continue
            mla = sum(p[0] for p in near) / len(near)
            mln = sum(p[1] for p in near) / len(near)
            names = {}
            for p in near:
                if p[2]:
                    names[p[2]] = names.get(p[2], 0) + 1
            spots.append({'lat': round(mla, 5), 'lng': round(mln, 5), 'n': len(near), 'pct': round(len(near) / len(pts) * 100),
                          'dong': atlas.dong(mla, mln), 'stores': [k2 for k2, _ in sorted(names.items(), key=lambda x: -x[1])[:4]]})
        out[blk] = {'n': len(pts), 'spots': spots, 'pts': [[round(p[0], 4), round(p[1], 4)] for p in pts[:500]]}
    return out


def deadend_table(rows, kind):
    """도착 동네(법정동)별 내린 뒤 5분 넘게 빈손 비율. kind = night/day — 그 시간대 기록이 LEAN_N 미만이면 전체로"""
    ok = [r for r in rows if r['wait_min'] is not None and r['drop'] and not r['drop'].get('out')]
    def tab(rs):
        g = {}
        for r in rs:
            g.setdefault(r['drop']['dong'], []).append(r['wait_min'])
        return g
    sub = tab([r for r in ok if night_h(r['hour']) == (kind == 'night')])
    alls = tab(ok)
    allw = [r['wait_min'] for r in ok]
    out = []
    for dg in sorted(set(alls)):
        ws, basis = sub.get(dg, []), kind
        if len(ws) < LEAN_N:
            ws, basis = alls[dg], 'all'
        if len(ws) < LEAN_N:
            continue
        pct = round(sum(1 for w in ws if w >= 5) / len(ws) * 100)
        st = ('dead' if len(ws) >= DEAD_N else 'lean') if pct >= DEAD_PCT else 'ok'
        out.append({'dong': dg, 'n': len(ws), 'basis': basis, 'empty_after_pct': pct,
                    'wait_after_avg': round(sum(ws) / len(ws), 1), 'status': st})
    out.sort(key=lambda r: -r['empty_after_pct'])
    return {'kind': kind, 'base_pct': round(sum(1 for w in allw if w >= 5) / len(allw) * 100) if allw else None,
            'rule': '내린 뒤 5분 넘게 빈손 %d%% 이상 = 데드엔드(%d건 이상 dead, %d~%d건 lean)' % (DEAD_PCT, DEAD_N, LEAN_N, DEAD_N - 1),
            'dongs': out}


def _offer_class(o, dead, known):
    if o['decision'] == 'ACCEPT':
        return 'accepted'
    if o['exempt']:
        return 'mart'
    dr = o.get('drop')
    if dr and dr.get('out'):
        return 'out_grid'
    if dr and dr.get('dong') in dead:
        return 'deadend'
    if dr and dr.get('dong') and dr['dong'] not in known:
        return 'rare'      # 모두 합쳐 60일에 4번도 안 간 곳(사당·남현 등) — 아무도 안 가서 도는 콜
    if o['decision'] in (None, 'NO_DECISION') and o.get('inferred') is None:
        return 'no_decision'
    return 'rejected_other'


def flow_others(src, zcfg, share_dir, platform):
    """대기 지도에 합칠 다른 사람 기록 — 동네·시간대 시장은 누가 타든 같으니 승인된 사람 전부(2026-12-18 마스터: 플랫폼·사람 안 나눔).
    지인 리포트면 마스터 기록도. 콜 간격 기준(p75)은 실력 차이가 있어 본인 것만 씀(flow_history)."""
    out = []
    for rid in ((zcfg or {}).get('riders') or {}):
        if rid == 'master' or not share_dir or (src['kind'] == 'share' and rid == src.get('rider')):
            continue
        out.append({'kind': 'share', 'dir': share_dir, 'rider': rid})
    if src['kind'] == 'share' and src.get('master_dir'):
        out.append({'kind': 'master', 'dir': src['master_dir'],
                    'stores': read_json(os.path.join(src['master_dir'], 'stores.json')) or []})
    return out


def drop_wait_by_block(rows):
    """2시간대 × 도착 법정동: 내린 뒤 다음 일까지 평균 분, 5분 넘게 빈손 %"""
    g = {}
    for r in rows:
        if r['wait_min'] is None or not r['drop'] or r['drop'].get('out'):
            continue
        g.setdefault((block2(r['hour']), r['drop']['dong']), []).append(r['wait_min'])
    out = {}
    for (blk, dg), ws in g.items():
        if len(ws) < 3:
            continue
        out.setdefault(blk, []).append({'dong': dg, 'n': len(ws), 'wait_avg': round(sum(ws) / len(ws), 1),
                                        'empty_after_pct': round(sum(1 for w in ws if w >= 5) / len(ws) * 100)})
    for v in out.values():
        v.sort(key=lambda r: -r['empty_after_pct'])
    return out


BRANCH_ZONE = '배민 서초A'   # 콜지수를 모으는 지사의 권역


def branch_index(src, d):
    """근무일 d 의 지사 콜지수 index 행 [[ts, 지수, 인원, 지사 누적완료|null], …]
    마스터와, 권역이 같은 배민 지인(src['branch_dir'], 2026-12-26)만. 없으면 None"""
    base = src.get('dir') if src.get('kind') == 'master' else src.get('branch_dir')
    if not base:
        return None
    o = read_json(os.path.join(base, 'index', d.isoformat() + '.json'))
    if not o:
        return None
    rows = o.get('rows') if isinstance(o, dict) else o
    return rows or None


def _branch_window(rows, a, b, pad=1200000):
    """[a,b] 창의 지사 지표: 평균 지수·인원, 1명당 시간당 완료(±20분 창의 누적완료 양의 증가분 ÷ 인원 ÷ 시간). 인원으로 신뢰도(rel)."""
    sel = [r for r in rows if a <= r[0] <= b]
    if not sel:
        return None
    riders = round(sum(r[2] for r in sel) / len(sel), 1)
    win = [r for r in rows if a - pad <= r[0] <= b + pad and len(r) > 3 and r[3] is not None]
    inc = sum(max(0, win[i][3] - win[i - 1][3]) for i in range(1, len(win)))
    span_h = (win[-1][0] - win[0][0]) / 3600000 if len(win) >= 2 else 0
    done_ph = round(inc / riders / span_h, 2) if (riders and span_h > 0) else None
    return {'idx': round(sum(r[1] for r in sel) / len(sel)), 'riders': riders,
            'done_per_rider_h': done_ph,
            'rel': 'high' if riders >= 20 else 'mid' if riders >= 10 else 'low'}


def flow_report(src, d, data, atlas, now, value_rows, others=()):
    shifts = _shift_spans(data, now)
    hours = [kst(t).hour for a, b in shifts for t in range(a, b, 600000)]
    kind = 'night' if hours and sum(1 for h in hours if night_h(h)) * 2 >= len(hours) else 'day'
    hist = flow_history(src, d, atlas, now, others)
    de = deadend_table(value_rows or [], kind)
    dead = {r['dong'] for r in de['dongs'] if r['status'] in ('dead', 'lean')}
    known = {r['dong'] for r in de['dongs']}
    offers = offer_places(data, atlas)
    for o in offers:
        o['cls'] = _offer_class(o, dead, known)
    pts = data.get('points') or []
    es = _empty_spans(data, now)
    trips = [t for t in build_trips(data) if t.deliver]
    brows = branch_index(src, d)
    gaps = []
    for a, b, k in _gaps_of(data, now):
        if (b - a) < 60000:
            continue
        blk = block2(kst(a).hour)
        th = (hist['thr'].get(blk) or {}).get('p75') or hist['all_p75']
        mins = round((b - a) / 60000, 1)
        empty = sum(max(0, min(b, y) - max(a, x)) for x, y in es) / 60000
        drops = [{'time': clock(t.deliver['ts']), 'dong': (atlas.dong(*loc(data, t.deliver)) or '격자 밖')}
                 for t in trips if a <= t.deliver['ts'] <= b]
        e0 = next((max(a, x) for x, y in es if y > a and x < b), None)
        la, ln = _pos_at(pts, e0) if e0 else (None, None)
        path, km = [], 0.0
        prev = None
        for p in pts:
            if p[0] < (e0 or b) or p[0] > b:
                continue
            dg = atlas.dong(p[1], p[2])
            if dg and (not path or path[-1] != dg):
                path.append(dg)
            if prev is not None:
                m = hav(prev[1], prev[2], p[1], p[2])
                if 20 <= m <= 2000:
                    km += m / 1000
            prev = p
        offs = [o for o in offers if a < o['ts'] <= b + 1000]
        cnt = {}
        for o in offs:
            cnt[o['cls']] = cnt.get(o['cls'], 0) + 1
        g = {'from': clock(a), 'to': clock(b), 'kind': k, 'min': mins, 'block': blk, 'thr_min': th,
             'over': bool(th and mins > th and k != 'end'), 'excess_min': round(mins - th, 1) if th else None,
             'empty_min': round(empty, 1), 'drops': drops,
             'empty_from': clock(e0) if e0 else None, 'empty_dong': atlas.dong(la, ln) if la else None,
             'empty_path': path[:8], 'empty_km': round(km, 1), 'offers': cnt,
             'filtered': [{'time': clock(o['ts']), 'store': o['store'], 'drop': (o.get('drop') or {}).get('dong'), 'cls': o['cls']}
                          for o in offs if o['cls'] not in ('accepted',)]}
        if g['over'] and la is not None:
            alt = []
            for r in hist['wait_map'].get(blk, []):
                if r['lat'] is None:
                    continue
                dist = hav(la, ln, r['lat'], r['lng']) / 1000
                if dist <= 4 and r['accepts'] >= 2:
                    alt.append(dict(r, dist_km=round(dist, 1)))
            alt.sort(key=lambda r: r['exp_wait_min'])
            here = next((r for r in hist['wait_map'].get(blk, []) if r['dong'] == g['empty_dong']), None)
            g['alternatives'] = {'here': here, 'nearby': alt[:5]}
        if brows:
            bw = _branch_window(brows, a, b)
            if bw:
                g['branch'] = bw
        gaps.append(g)
    byh = {}
    for o in offers:
        h = hour_key(o['ts'])
        x = byh.setdefault(h, {'hour': h, 'offers': 0})
        x['offers'] += 1
        x[o['cls']] = x.get(o['cls'], 0) + 1
    for x in byh.values():
        x['good'] = x.get('accepted', 0) + x.get('rejected_other', 0)
    bt = [g['min'] for g in gaps if g['kind'] == 'between']
    return {'kind': kind, 'hist_days': hist['days'],
            'thr': hist['thr'], 'gap_med_today': round(_med(bt), 1) if bt else None,
            'gaps': gaps, 'over_n': sum(1 for g in gaps if g['over']),
            'over_min': round(sum(g['min'] for g in gaps if g['over']), 1),
            'offers_by_hour': sorted(byh.values(), key=lambda x: x['hour']),
            'deadend': de, 'wait_map': hist['wait_map'], 'honey': hist['honey'], 'drop_wait': drop_wait_by_block(value_rows or []),
            'branch_day': _branch_window(brows, shifts[0][0], shifts[-1][1]) if (brows and shifts) else None,
            'note': '콜사 = 수락→다음 수락(출근 직후 start·마지막 수락 뒤 end 포함). over = 그 2시간대 본인 최근 28일 간격 p75 초과(end 제외). '
                    'branch(구간)·branch_day(하루) = 지사 콜지수 index(마스터·같은 권역 배민 지인): idx 평균 콜지수(진행 배달÷인원×50), riders 평균 운행 인원, done_per_rider_h 지사 1명당 시간당 완료(시장 처리율), rel 신뢰도(high ≥20명·mid 10~19·low <10명 — low면 지수 말고 인원·done_per_rider_h로). 없으면 null. '
                    'offers cls: accepted 받음, rejected_other 갈 만했는데 거름, deadend 데드엔드행, rare 모두 합쳐 거의 안 가는 곳(사당·남현 등), mart 마트·B마트, out_grid 격자 밖, no_decision 결정 없음. '
                    'good = accepted + rejected_other. wait_map = 그 시간대 그 동(행정동)에서 손이 비어 있을 때 갈 만한 콜(=받은 콜)까지 평균 분 = 빈손 분 ÷ 수락 수(최근 60일, 승인된 모든 사람 합산 — 배민·쿠팡 포함). '
                    'deadend·drop_wait도 모든 사람 합산(60일). thr(콜 간격 기준)만 본인 28일. '
                    'honey = 2시간대별 꿀존: 받은 콜의 픽업 가게 위치(모든 사람 60일)가 반경 300m에 가장 몰린 곳 최대 3곳(n 픽업 수, pct 그 시간대 전체 중 비율, stores 대표 가게) + pts 점.'}


# ---------- 어제 제안 확인 (2026-12-07) ----------
# 브리핑이 남긴 suggest/<근무일>.json {"type":"drought_move","hours":[1,2],"to":["논현동"],"min_idle":15}
# 또는 {"type":"avoid","drop":["대치동"]} 을 다음 근무일 기록으로 자동 판정한다.
def check_suggestion(sg, data, atlas, now):
    if not sg or data is None:
        return None
    trips = build_trips(data)
    if sg.get('type') == 'drought_move':
        hrs = set(sg.get('hours') or [])
        to = set(sg.get('to') or [])
        cases = []
        for g in idle_gaps(data, trips, atlas, now):
            if g['min'] < (sg.get('min_idle') or 15) or g['until'] != 'accept':
                continue
            h = int(g['from'][:2])
            if hrs and h not in hrs:
                continue
            went = legal_dong(g['next_dong']) in to if g['next_dong'] else None
            cases.append({'from': g['from'], 'min': g['min'], 'dong': legal_dong(g['dong']),
                          'next_dong': legal_dong(g['next_dong']), 'moved_km': g['moved_km'], 'followed': went})
        st = '조건 안 생김' if not cases else '판정'
        return {'suggestion': sg, 'status': st, 'cases': cases}
    if sg.get('type') == 'avoid':
        drop = set(sg.get('drop') or [])
        hit = [o for o in offer_places(data, atlas) if o['drop'] and o['drop'].get('dong') in drop and o['decision']]
        return {'suggestion': sg, 'status': '판정' if hit else '조건 안 생김',
                'cases': [{'time': clock(o['ts']), 'store': o['store'], 'drop': o['drop'].get('dong'), 'decision': o['decision']}
                          for o in hit]}
    return {'suggestion': sg, 'status': '모르는 형식'}


# ---------- 수익 분해 (2026-12-26): 효율≠수익. 기존 summary·earnings 숫자를 모아 보여주기만 함 ----------
def income_breakdown(summary, earn):
    s = summary or {}
    wh = s.get('work_h') or 0
    total = (earn or {}).get('total')
    return {
        'deliver_per_h': s.get('deliver_per_h'),    # 시간당 완료 (효율 지표)
        'avg_fare': s.get('avg_fare'),              # 건당 배달료 단가
        'income_per_h': s.get('income_per_h'),      # 배달료 시급
        'income_per_km': s.get('income_per_km'),    # 이동거리당 배달료
        'take_home': total,                         # 프로모션·미션 포함 실수령(earnings.total)
        'take_home_per_h': round(total / wh) if (total is not None and wh >= 0.1) else None,
        'note': '효율(deliver_per_h)과 수익(income_per_h·take_home_per_h)은 따로 움직일 수 있어 한 지표만 밀지 말 것. '
                'take_home = 배달료+미션+건수 프로모션(earnings.total). 빈손 총 분은 flow.over_min. 모두 기존 숫자 재사용(새 계산 아님).'}


# ---------- 이상 징후·가설 후보 (2026-12-26): AI가 먼저 '못 보던 것'을 짚게. flow에서만 뽑음, 사실 아닌 후보 ----------
def candidate_flags(flow):
    if not flow or flow.get('error'):
        return []
    out = []
    gaps = [g for g in flow.get('gaps') or [] if g.get('over') and g.get('excess_min')]
    gaps.sort(key=lambda g: g.get('excess_min') or 0, reverse=True)
    for g in gaps[:2]:
        where = g.get('empty_dong') or ((g.get('drops') or [{}])[-1].get('dong'))
        out.append({'kind': 'long_gap', 'when': g.get('from'), 'where': where,
                    'detail': '그 2시간대 평소 기준보다 %s분 더 안 꽂힘' % g.get('excess_min'),
                    'ask': '이 시간대·자리가 반복해서 약한지 확인 필요', 'branch': g.get('branch')})
    drop_cnt = {}
    for g in flow.get('gaps') or []:
        for dr in g.get('drops') or []:
            if dr.get('dong'):
                drop_cnt[dr['dong']] = drop_cnt.get(dr['dong'], 0) + 1
    for r in (flow.get('deadend') or {}).get('dongs') or []:
        if r.get('status') == 'dead' and drop_cnt.get(r.get('dong'), 0) >= 2:
            out.append({'kind': 'deadend_repeat', 'where': r['dong'],
                        'detail': '데드엔드(내린 뒤 빈손 %s%%·%s번)인데 어제 %s번 착지' % (r.get('empty_after_pct'), r.get('n'), drop_cnt[r['dong']]),
                        'ask': '특정 시간대에 그 동행 콜을 거를 수 있는지 후보(기준 쌓이면)'})
    return out[:3]


# ---------- 실험 퀘스트 (2026-12-17 명세 '실험 퀘스트 · 공략집') ----------
# 외곽/안쪽 자동 분류와 실험 에피소드 집계. 앱(Experiment.kt)은 외곽 콜사가 시작될 때 'EXP' 기록(배정·목적지)만 남기고,
# 나머지 측정(배너·흘림·거절·다음 콜·60분 수입·다시 외곽 콜사·제외 사유)은 여기서 원본 기록으로 계산한다.
EXP_DAYS = 28                 # 분류 기준 기간 (분류를 만드는 날 전 28일)
EXP_HOURS = (6, 22)           # 주간 06:00~22:00
EXP_DWELL_PCT = 0.03          # 체류 시간이 전체의 3% 미만 → 외곽(잘 안 간 곳)
EXP_DENSITY_PCT = 0.6         # 콜 밀도가 대상 동 중앙값의 60% 미만 → 외곽(콜이 잘 안 뜬 곳)
EXP_DENSITY_MIN_MS = 30 * 60_000  # 배너 기록이 있는 날 체류가 이보다 짧으면 밀도는 판단 안 함(3% 규칙만)
EXP_TARGET = 15               # 쪽마다 비교 가능한 에피소드
EXP_ZONE = '배민 서초A'
EXP_STOP_MS = 20 * 60_000     # 같은 자리 20분 이상 정차 = 식사·휴식
EXP_STOP_M = 100
EXP_AFTER_MS = 60 * 60_000    # 수락 후 60분
# 마스터가 이 권역을 탄 첫 근무일 (2026-12-11 강남A 야간 → 서초A 주간). 그 전 기록은 다른 권역이라 분류에 안 씀
MASTER_ZONE_FROM = {'배민 서초A': '2026-12-11'}
DWELL_GAP_MS = 5 * 60_000     # Atlas.kt DWELL_GAP
DWELL_MIN_MS = 10 * 60_000    # Atlas.kt DWELL_MIN


def exp_sources(data_dir, share_dir, zcfg, zone_name=EXP_ZONE, riders=None):
    """실험 참여자: zones.json riders에서 그 권역인 사람 (마스터 + 지인). [(who, src, 첫 근무일 또는 None)]
    riders(실험 파일의 'riders')가 있으면 그 사람만 — 권역 첫 근무일 제한 없이(시간대 hours로 거름, 2026-12-18 야간 실험)"""
    out = []
    for who, zn in (zcfg.get('riders') or {}).items():
        if riders is not None:
            if who not in riders:
                continue
        elif zn != zone_name:
            continue
        if who == 'master':
            if data_dir:
                out.append(('master', {'kind': 'master', 'dir': data_dir, 'stores': read_json(os.path.join(data_dir, 'stores.json')) or [],
                                       'pool_share': [share_dir] if share_dir else []}, None if riders is not None else MASTER_ZONE_FROM.get(zone_name)))
        elif share_dir and os.path.isdir(os.path.join(share_dir, 'riders', who)):
            ms = read_json(os.path.join(data_dir, 'stores.json')) if data_dir else None
            out.append((who, {'kind': 'share', 'dir': share_dir, 'rider': who, 'pool_master': ms or []}, None))
    return out


def _grid_rc(atlas, lat, lng):
    if lat is None or lng is None:
        return None
    r = math.floor((lat - atlas.lat0) / atlas.dlat)
    c = math.floor((lng - atlas.lng0) / atlas.dlng)
    if r < 0 or r >= atlas.rows or c < 0 or c >= atlas.cols:
        return None
    return r, c


def _cell_dong(atlas, r, c):
    ch = atlas.grid[r][c]
    return None if ch == '.' else atlas.names[ord(ch) - 48]


def _near_dongs(atlas, rc, cache):
    """Atlas.nearDongs: 칸에서 가로·세로·대각선 1칸 안에 걸친 동 (경계 밖 약 150m까지)"""
    if rc not in cache:
        r, c = rc
        s = set()
        for dr in (-1, 0, 1):
            for dc in (-1, 0, 1):
                rr, cc = r + dr, c + dc
                if 0 <= rr < atlas.rows and 0 <= cc < atlas.cols:
                    k = _cell_dong(atlas, rr, cc)
                    if k:
                        s.add(k)
        cache[rc] = s
    return cache[rc]


def _hour_kst(ts):
    return kst(ts).hour


def _in_hours(h, hours):
    """시(h)가 [시작, 끝) 안인가. 끝이 시작보다 작으면 자정을 넘는 구간(야간 20~4 = 20시~새벽 4시)"""
    a, b = hours
    return a <= h < b if a < b else (h >= a or h < b)


def dwell_intervals(data, trips, atlas, hours=EXP_HOURS, cache=None):
    """Atlas.dwellShift(머문 시급)와 같은 체류 구간 규칙으로 동별 '머문 시간' 구간 [[a, z], ...] (hours 안만).
    그 동(+경계 밖 1칸) 근처 점이 5분 넘게 끊기면 새 구간, 10분 미만 구간은 버림, 안에서 잡은 콜은 완료까지 늘림,
    밖에서 잡은 콜만 들고 있는 때는 뺌."""
    cache = {} if cache is None else cache
    dt = []
    for t in trips:
        if t.deliver is None:
            continue
        caught = next((x['ts'] for x in (t.pickup, t.arrive, t.accept) if x is not None), None)
        hold = t.accept['ts'] if t.accept is not None else caught
        dt.append((t.deliver['ts'], caught, hold))
    out = {}
    for sh in data['shifts']:
        a0 = sh.get('start')
        z0 = sh.get('end') or data['to']
        if a0 is None:
            continue
        segs, cur = {}, {}
        for p in _pts(data['points'], a0, z0):
            rc = _grid_rc(atlas, p[1], p[2])
            if rc is None:
                continue
            for k in _near_dongs(atlas, rc, cache):
                c = cur.get(k)
                if c is None or p[0] - c[1] > DWELL_GAP_MS:
                    if c is not None and c[1] - c[0] >= DWELL_MIN_MS:
                        segs.setdefault(k, []).append(c)
                    cur[k] = [p[0], p[0]]
                else:
                    c[1] = p[0]
        for k, c in cur.items():
            if c[1] - c[0] >= DWELL_MIN_MS:
                segs.setdefault(k, []).append(c)
        for k, ss in segs.items():
            inside, ext = set(), []
            for sg in ss:
                end = sg[1]
                for i, (dv, caught, hold) in enumerate(dt):
                    if caught is None or caught < sg[0] or caught > sg[1] or i in inside:
                        continue
                    inside.add(i)
                    end = max(end, dv)
                ext.append((sg[0], end))
            in_hold = [(min(h, dv), dv) for i, (dv, c, h) in enumerate(dt) if i in inside and h is not None]
            out_hold = [(min(h, dv), dv) for i, (dv, c, h) in enumerate(dt) if i not in inside and h is not None]
            bs = set()
            for e0, e1 in ext:
                bs.add(e0); bs.add(e1)
                h = (e0 // H + 1) * H
                while h < e1:
                    bs.add(h); h += H
            for e0, e1 in in_hold + out_hold:
                bs.add(e0); bs.add(e1)
            b = sorted(bs)
            cover = lambda lst, x, y: any(u <= x and y <= v for u, v in lst)
            for x, y in zip(b, b[1:]):
                if not cover(ext, x, y):
                    continue
                if cover(out_hold, x, y) and not cover(in_hold, x, y):
                    continue
                if not _in_hours(_hour_kst(x), hours):
                    continue
                lst = out.setdefault(k, [])
                if lst and lst[-1][1] == x:
                    lst[-1][1] = y
                else:
                    lst.append([x, y])
    return out


def _in_iv(ivs, ts):
    return any(a <= ts < b for a, b in ivs)


def exp_init(exp_id, name, start, data_dir, share_dir, zcfg, atlas, now=None, hours=EXP_HOURS, area=None, riders=None):
    """실험 시작 때 한 번: 외곽/안쪽 분류 + 목적지 후보(안쪽 동 격자 중 픽업 시작이 있었던 곳).
    결과는 그 실험이 끝날 때까지 고정 (riderlog-data exp/current.json)."""
    now = now or int(time.time() * 1000)
    # area = 외곽/안쪽을 나눌 동네 범위로 쓸 권역(기본 = 수락률 권역 EXP_ZONE). 야간은 소속(서초A)과 실제로 타는 곳(강남)이 달라 따로 줌
    zone = (zcfg.get('zones') or {})[area or EXP_ZONE]
    srcs = exp_sources(data_dir, share_dir, zcfg, riders=riders)
    days = [start - timedelta(days=i) for i in range(EXP_DAYS, 0, -1)]
    dwell, bdwell, banners, seen, cache = {}, {}, {}, set(), {}
    picks, labels, used_days = {}, {}, {}
    for who, src, frm in srcs:
        n = 0
        for d in days:
            if frm and d.isoformat() < frm:
                continue
            data = load_day(src, d)
            if data is None:
                continue
            n += 1
            trips = build_trips(data)
            ivs = dwell_intervals(data, trips, atlas, hours=hours, cache=cache)
            has_banner = any(e['type'] == 'NOTIFY' for e in data['events'])
            arr = call_arrivals(data['events']) if has_banner else []
            for k, lst in ivs.items():
                ms = sum(b - a for a, b in lst)
                dwell[k] = dwell.get(k, 0) + ms
                if has_banner:
                    bdwell[k] = bdwell.get(k, 0) + ms
                    banners[k] = banners.get(k, 0) + sum(1 for t in arr if _in_iv(lst, t))
            for p in data['points']:
                if _in_hours(_hour_kst(p[0]), hours):
                    dg = atlas.dong(p[1], p[2])
                    if dg:
                        seen.add(dg)
            for t in trips:
                ev = t.pickup or t.arrive
                if ev is None:
                    continue
                h = _hour_kst(ev['ts'])
                if not _in_hours(h, hours):
                    continue
                rc = _grid_rc(atlas, *loc(data, ev))
                if rc is None:
                    continue
                c = picks.setdefault(rc, {'wd': [0] * 24, 'we': [0] * 24})
                c['we' if kst(ev['ts']).weekday() >= 5 else 'wd'][h] += 1
                if t.store:
                    lb = labels.setdefault(rc, {})
                    lb[t.store] = lb.get(t.store, 0) + 1
        used_days[who] = n
    # 대상 범위: 권역 동 + 권역에 맞닿은 동 중 두 사람 기록에 한 번이라도 나온 동
    zone_dongs = {nm for nm in atlas.names if legal_dong(nm) in (zone.get('dongs') or [])}
    adj = set()
    for r in range(atlas.rows):
        for c in range(atlas.cols):
            k = _cell_dong(atlas, r, c)
            if k in zone_dongs:
                adj |= _near_dongs(atlas, (r, c), cache)
    target = sorted(zone_dongs | {k for k in adj - zone_dongs if k in seen or dwell.get(k)})
    total = sum(dwell.get(k, 0) for k in target)
    dens = {k: banners.get(k, 0) / (bdwell[k] / H) for k in target if bdwell.get(k, 0) >= EXP_DENSITY_MIN_MS}
    med = _med(dens.values())
    dongs = {}
    for k in target:
        why = []
        if total <= 0 or dwell.get(k, 0) < EXP_DWELL_PCT * total:
            why.append('잘 안 간 곳')
        if med and k in dens and dens[k] < EXP_DENSITY_PCT * med:
            why.append('콜이 잘 안 뜬 곳')
        dongs[k] = {'outer': bool(why), 'why': why, 'dwell_h': round(dwell.get(k, 0) / H, 1),
                    'dwell_pct': round(dwell.get(k, 0) / total * 100, 1) if total else 0,
                    'density': round(dens[k], 1) if k in dens else None}
    cand = []
    for (r, c), cnt in sorted(picks.items()):
        k = _cell_dong(atlas, r, c)
        if not k or k not in dongs or dongs[k]['outer']:
            continue
        lb = labels.get((r, c)) or {}
        cand.append({'lat': round(atlas.lat0 + (r + 0.5) * atlas.dlat, 6), 'lng': round(atlas.lng0 + (c + 0.5) * atlas.dlng, 6),
                     'dong': k, 'label': max(lb, key=lb.get) if lb else None, 'wd': cnt['wd'], 'we': cnt['we']})
    out = {'id': exp_id, 'name': name, 'started': start.isoformat(), 'target': EXP_TARGET, 'zone': EXP_ZONE,
            'arms': {'A': '가장 가까운 안쪽', 'B': '콜이 가장 많았던 안쪽'},
            'rule': {'days': EXP_DAYS, 'hours': list(hours), 'dwell_pct': EXP_DWELL_PCT, 'density_pct': EXP_DENSITY_PCT,
                     'move_max_min': 10, 'start_after_min': 5},
            'basis': {'from': days[0].isoformat(), 'to': days[-1].isoformat(), 'days_used': used_days,
                      'total_dwell_h': round(total / H, 1), 'density_median': round(med, 1) if med else None},
            'dongs': dongs, 'outer': sorted(k for k, v in dongs.items() if v['outer']),
            'inner': sorted(k for k, v in dongs.items() if not v['outer']), 'cand': cand,
            'generated': datetime.now(KST).isoformat(timespec='seconds')}
    if area:
        out['area'] = area
    if riders is not None:
        out['riders'] = list(riders)
    return out


def exp_notes(evs, exp_id):
    """EXP 기록 메모(JSON) → (시작들, 따름 판정 {시작 ms: ok})"""
    starts, follow = [], {}
    for e in evs:
        if e['type'] != 'EXP':
            continue
        try:
            n = json.loads(e.get('note') or '{}')
        except ValueError:
            continue
        if n.get('x') != exp_id:
            continue
        if n.get('k') == 's':
            starts.append(dict(n, ts=e['ts'], st=n.get('st') or e['ts']))
        elif n.get('k') == 'f':
            follow[n.get('st')] = bool(n.get('ok'))
    return starts, follow


def _stopped_long(points, a, b):
    """[a,b] 안에 같은 자리(100m) 20분 이상 머문 적이 있나"""
    ps = _pts(points, a, b)
    j = 0
    for i in range(len(ps)):
        j = max(j, i)
        while j + 1 < len(ps) and hav(ps[i][1], ps[i][2], ps[j + 1][1], ps[j + 1][2]) <= EXP_STOP_M:
            j += 1
        if ps[j][0] - ps[i][0] >= EXP_STOP_MS:
            return True
    return False


def exp_episode(data, trips, n, follow, starts, atlas, zone):
    st = n['st']
    acc = next((e for e in data['events'] if e['type'] == 'ACCEPT' and e['ts'] > st), None)
    end = acc['ts'] if acc else None
    stop = end if end is not None else data['to']
    evs = [e for e in data['events'] if st <= e['ts'] < stop]
    excl = []
    if n.get('arm') not in ('A', 'B'):
        excl.append({'single': '단일 후보', 'none': '후보 없음'}.get(n.get('why'), '배정 없음'))
    if end is None:
        excl.append('다음 콜 없음')
    if any(e['type'] == 'DISPATCH_OFF' for e in evs):
        excl.append('배차 끄기')
    sh = next((s for s in data['shifts'] if s.get('start') is not None and s['start'] <= st and (s.get('end') is None or st < s['end'])), None)
    if sh is None or (sh.get('end') is not None and sh['end'] < stop):
        excl.append('일시정지·운행 종료')
    if _stopped_long(data['points'], st, stop):
        excl.append('20분 이상 정차')
    arr = [t for t in call_arrivals(data['events']) if st <= t < stop]
    ep = {'time': clock(st), 'st': st, 'dong': n.get('dong'), 'outer': bool(n.get('out')), 'arm': n.get('arm'),
          'to': n.get('to'), 'to_min': n.get('min'), 'followed': follow.get(st),
          'banners': len(arr), 'lapses': sum(1 for e in evs if e['type'] == 'LAPSE'),
          'rejects': sum(1 for e in evs if e['type'] == 'REJECT'), 'missed': None,
          'next_min': mins(end - st) if end is not None else None, 'excluded': excl, 'comparable': not excl}
    if acc is not None:
        t = next((t for t in trips if t.accept is acc), None)
        if t is not None:
            pk = loc(data, t.pickup or t.arrive)
            dv = loc(data, t.deliver)
            pp, dp = place_gps(atlas, *pk), place_gps(atlas, *dv)
            ep['first'] = {'pick': atlas.dong(*pk), 'drop': atlas.dong(*dv),
                           'out_zone': (zone_class(pp, dp, zone) == 'out') if zone else None,
                           'fare': t.deliver.get('amount') if t.deliver else None}
        dl = [e for e in data['events'] if e['type'] == 'DELIVER' and end <= e['ts'] < end + EXP_AFTER_MS]
        ep['gross60'] = sum(e.get('amount') or 0 for e in dl)
        ep['done60'] = len(dl)
        ep['reouter60'] = any(o['st'] != st and o.get('out') and end < o['st'] <= end + EXP_AFTER_MS for o in starts)
    return ep


def exp_report(exp, data_dir, share_dir, zcfg, atlas, until):
    """실험 시작일부터 until(근무일)까지 참여자 모두의 에피소드와 쪽별 집계"""
    zone = (zcfg.get('zones') or {}).get(exp.get('zone') or EXP_ZONE)
    start = Date.fromisoformat(exp['started'])
    eps = []
    for who, src, frm in exp_sources(data_dir, share_dir, zcfg, exp.get('zone') or EXP_ZONE, exp.get('riders')):
        d = start
        while d <= until:
            data = load_day(src, d)
            if data is not None:
                starts, follow = exp_notes(data['events'], exp['id'])
                if starts:
                    trips = build_trips(data)
                    for n in starts:
                        eps.append(dict(exp_episode(data, trips, n, follow, starts, atlas, zone), who=who, date=d.isoformat()))
            d += timedelta(days=1)
    arms = {}
    for a in ('A', 'B'):
        xs = [e for e in eps if e['arm'] == a and e['comparable']]
        arms[a] = {'n': len(xs), 'next_min_med': _med(e['next_min'] for e in xs),
                   'hourly60': round(sum(e.get('gross60', 0) for e in xs) / len(xs)) if xs else None,
                   'done60': round(sum(e.get('done60', 0) for e in xs) / len(xs), 2) if xs else None,
                   'reouter_pct': round(sum(1 for e in xs if e.get('reouter60')) / len(xs) * 100) if xs else None,
                   'follow_pct': round(sum(1 for e in xs if e['followed']) / len(xs) * 100) if xs else None,
                   'out_zone_first_pct': round(sum(1 for e in xs if (e.get('first') or {}).get('out_zone')) / len(xs) * 100) if xs else None}
    by_day = {}
    for e in eps:
        k = (e['date'], e['who'])
        b = by_day.setdefault(k, {'date': e['date'], 'who': e['who'], 'episodes': 0, 'A': 0, 'B': 0, 'followed': 0, 'excluded': 0})
        b['episodes'] += 1
        if e['arm'] in ('A', 'B'):
            b[e['arm']] += 1
        b['followed'] += 1 if e['followed'] else 0
        b['excluded'] += 0 if e['comparable'] else 1
    ready = all(arms[a]['n'] >= exp.get('target', EXP_TARGET) for a in ('A', 'B'))
    return {'version': 1, 'exp': {k: exp.get(k) for k in ('id', 'name', 'started', 'target', 'arms')}, 'until': until.isoformat(),
            'progress': {'A': arms['A']['n'], 'B': arms['B']['n'], 'target': exp.get('target', EXP_TARGET)},
            'ready': ready, 'arms': arms, 'by_day': sorted(by_day.values(), key=lambda x: (x['date'], x['who'])),
            'episodes': eps, 'generated': datetime.now(KST).isoformat(timespec='seconds')}


# ---------- 꿀존 모델 (2026-12-18 마스터 회의) ----------
# 꿀존 점수 = 그 자리에서 반경 ~1km 안 가게들이 '지금 요일·시각'에 콜을 낼 기대값.
# 빈손일 때 꽂힌 콜의 가게 거리: 중앙 0.4km · 90% 약 1km(12/18 실측) → 커널 0.4km까지 1, 1km에서 0.1, 그 밖 0.
# 가중치: 시각(같은 시 1, ±1 0.5, ±2 0.15) × 요일(같은 요일 1, 같은 평일/주말 0.6, 나머지 0.3)
#        × 최근(반감기 HONEY_HALF일) × 콜의 질(도착지가 데드엔드면 0.5). 마트 제외. 배민·쿠팡 따로.
# 기대 대기 = 그 자리 500m 안에서 빈손이던 분 ÷ 그때 꽂힌 콜(같은 가중치, 시간대 평균으로 당겨 줌).
HONEY_DAYS = 90
HONEY_HALF = 14
HONEY_GRID = (0.00135, 0.0017)    # 약 150m
HONEY_SPOTS = 5
HONEY_HEAT_N = 80       # 색칠 지도: 시각마다 점수 상위 80칸까지 실측 섞어 계산 (2026-12-19)
HONEY_HEAT_LV = (12, 36)    # 그 시각 실측 섞은 콜 빈도 순위 1~12칸 = 3단계, 13~36 = 2단계, 37~80 = 1단계, 나머지 0
# (빈도 비율로 자르면 상위 80칸이 전부 가장 빠른 칸의 40% 넘게 나와서(12/19 시험) 색이 다 진해짐 → 순위로 자름. 12칸 ≈ 0.25km²)
HONEY_PRIOR_MIN = 10   # 실측 10분어치 = 추정 (20 → 10: 가 봤는데 안 꽂힌 자리가 더 빨리 밀려나게)
STATIONS = {'강남역': (37.4979, 127.0276), '역삼역': (37.5007, 127.0365), '선릉역': (37.5045, 127.0490), '삼성역': (37.5089, 127.0631),
            '교대역': (37.4934, 127.0140), '서초역': (37.4918, 127.0076), '양재역': (37.4846, 127.0342), '한티역': (37.4962, 127.0529),
            '도곡역': (37.4909, 127.0554), '매봉역': (37.4870, 127.0468), '신논현역': (37.5046, 127.0253), '논현역': (37.5110, 127.0216),
            '학동역': (37.5143, 127.0317), '강남구청역': (37.5171, 127.0412), '압구정로데오역': (37.5274, 127.0405), '신사역': (37.5164, 127.0203),
            '고속터미널역': (37.5049, 127.0049), '남부터미널역': (37.4850, 127.0162), '대치역': (37.4945, 127.0634), '청담역': (37.5193, 127.0537),
            '방배역': (37.4815, 126.9975), '내방역': (37.4877, 126.9935), '양재시민의숲역': (37.4703, 127.0383), '압구정역': (37.5270, 127.0284),
            '잠원역': (37.5128, 127.0112), '신반포역': (37.5034, 126.9957), '사평역': (37.5044, 127.0151), '언주역': (37.5073, 127.0340),
            '선정릉역': (37.5103, 127.0435), '삼성중앙역': (37.5129, 127.0530), '봉은사역': (37.5143, 127.0602), '개포동역': (37.4893, 127.0662)}


def near_station(la, ln, max_m=600):
    """가장 가까운 역이 max_m 안이면 '○○역 근처', 아니면 None (꿀존 길찾기 후보 이름, 2026-12-19 마스터: 역 → 동·가게)"""
    nm, (a, b) = min(STATIONS.items(), key=lambda kv: hav(la, ln, kv[1][0], kv[1][1]))
    return f"{nm} 근처" if hav(la, ln, a, b) <= max_m else None


HONEY_BLOB_LINK = 2.2        # 같은 단계 칸끼리 2칸(약 300m) 안이면 한 덩어리
HONEY_CONF_MIN = (10, 30)    # 덩어리 실측 빈손 분(가장 많은 칸) 10분 이상 보통 · 30분 이상 높음. 2단계는 최대 보통


def honey_blobs(hl, cells_info, picks_h, atlas, la0, ln0):
    """꿀존 길찾기 후보(2026-12-19): 시각마다 3단계·2단계 칸을 덩어리로 묶고 이름·대표 가게·확신도.
    hl = [[행, 열, 단계]], cells_info[(행, 열)] = (위도, 경도, 실측 빈손 분). 반환 (덩어리 목록, 칸별 덩어리 번호)"""
    blobs, bid = [], {}
    for lv in (3, 2):
        idx = [(r_, c_) for r_, c_, l2 in hl if l2 == lv]
        left = set(idx)
        while left:
            seed = left.pop()
            comp, stack = [seed], [seed]
            while stack:
                a = stack.pop()
                for b in list(left):
                    if ((a[0] - b[0]) ** 2 + (a[1] - b[1]) ** 2) ** 0.5 <= HONEY_BLOB_LINK:
                        left.discard(b)
                        comp.append(b)
                        stack.append(b)
            la = sum(cells_info[k][0] for k in comp) / len(comp)
            ln = sum(cells_info[k][1] for k in comp) / len(comp)
            em = max(cells_info[k][2] for k in comp)
            conf = 2 if em >= HONEY_CONF_MIN[1] else (1 if em >= HONEY_CONF_MIN[0] else 0)
            if lv < 3:
                conf = min(conf, 1)
            store, best = None, 0.0
            for pk_name, pla, pln, w in picks_h:
                if pk_name and any(hav(pla, pln, cells_info[k][0], cells_info[k][1]) <= 200 for k in comp):
                    if w > best:
                        best, store = w, pk_name
            dg = atlas.dong(la, ln)
            st_ = near_station(la, ln)
            name = st_ or dg or (store + ' 근처' if store else '꿀존')
            for k in comp:
                bid[k] = len(blobs)
            blobs.append({'lv': lv, 'name': name, 'dong': dg, 'store': store, 'conf': conf, 'n': len(comp)})
    return blobs, bid


def place_label(la, ln):
    st2 = sorted(STATIONS.items(), key=lambda kv: hav(la, ln, kv[1][0], kv[1][1]))[:2]
    d = hav(la, ln, st2[0][1][0], st2[0][1][1])
    return f"{st2[0][0]} 근처" if d < 450 else f"{st2[0][0]}·{st2[1][0]} 사이"


def _kern(m, r50=400.0, r90=1000.0):
    """콜 반경 커널: r50까지 1 → r90에서 0.1 → r90×1.15 넘으면 0 (시간대별 r50·r90은 실측)"""
    if m <= r50:
        return 1.0
    if m <= r90:
        return 0.1 + 0.9 * (r90 - m) / max(r90 - r50, 1)
    return 0.1 * max(0.0, 1 - (m - r90) / (r90 * 0.15)) if m <= r90 * 1.15 else 0.0


def _w_hour(dh):
    dh = min(dh % 24, 24 - dh % 24)
    return (1.0, 0.5, 0.15)[dh] if dh <= 2 else 0.0


def _w_dow(a, b):
    if a == b:
        return 1.0
    return 0.6 if (a >= 5) == (b >= 5) else 0.3


# ---------- 날 종류: 공휴일·연휴 (2026-12-26 마스터: 공휴일을 주말과 따로, 연휴·명절도 세분화해 판단) ----------
# 공휴일 표(대체·선거일 포함). 임시공휴일 등은 <data>/config/holidays.json {"YYYY-MM-DD": "이름"}로 더함(값 null = 뺌).
KR_HOLIDAYS = {
    '2025-01-01': '신정연휴', '2025-01-27': '임시공휴일', '2025-01-28': '설날 전날', '2025-01-29': '설날', '2025-01-30': '설날 다음날',
    '2025-03-01': '삼일절', '2025-03-03': '삼일절 대체 휴일', '2025-05-05': '부처님오신날', '2025-05-06': '부처님오신날 대체 휴일',
    '2025-06-03': '대통령 선거일', '2025-06-06': '현충일', '2025-08-15': '광복절', '2025-10-03': '개천절', '2025-10-05': '추석 전날',
    '2025-10-06': '추석', '2025-10-07': '추석 다음날', '2025-10-08': '추석 대체 휴일', '2025-10-09': '한글날', '2025-12-25': '기독탄신일',
    '2026-01-01': '신정연휴', '2026-02-16': '설날 전날', '2026-02-17': '설날', '2026-02-18': '설날 다음날', '2026-03-01': '삼일절',
    '2026-03-02': '삼일절 대체 휴일', '2026-05-01': '노동절', '2026-05-05': '어린이날', '2026-05-24': '부처님오신날', '2026-05-25': '부처님오신날 대체 휴일',
    '2026-06-03': '지방선거일', '2026-06-06': '현충일', '2026-07-17': '제헌절', '2026-08-15': '광복절', '2026-08-17': '광복절 대체 휴일',
    '2026-09-24': '추석 전날', '2026-09-25': '추석', '2026-09-26': '추석 다음날', '2026-10-03': '개천절', '2026-10-05': '개천절 대체 휴일',
    '2026-10-09': '한글날', '2026-12-25': '기독탄신일', '2027-01-01': '신정연휴', '2027-02-06': '설날 전날', '2027-02-07': '설날',
    '2027-02-08': '설날 다음날', '2027-02-09': '설날 대체 휴일', '2027-03-01': '삼일절', '2027-05-01': '노동절', '2027-05-03': '노동절 대체 휴일',
    '2027-05-05': '어린이날', '2027-05-13': '부처님오신날', '2027-06-06': '현충일', '2027-07-17': '제헌절', '2027-07-19': '제헌절 대체 휴일',
    '2027-08-15': '광복절', '2027-08-16': '광복절 대체 휴일', '2027-09-14': '추석 전날', '2027-09-15': '추석', '2027-09-16': '추석 다음날',
    '2027-10-03': '개천절', '2027-10-04': '개천절 대체 휴일', '2027-10-09': '한글날', '2027-10-11': '한글날 대체 휴일', '2027-12-25': '기독탄신일',
    '2027-12-27': '기독탄신일 대체 휴일', '2028-01-01': '신정연휴', '2028-01-26': '설날 전날', '2028-01-27': '설날', '2028-01-28': '설날 다음날',
    '2028-03-01': '삼일절', '2028-04-12': '국회의원 선거일', '2028-05-01': '노동절', '2028-05-02': '부처님오신날', '2028-05-05': '어린이날',
    '2028-06-06': '현충일', '2028-07-17': '제헌절', '2028-08-15': '광복절', '2028-10-02': '추석 전날', '2028-10-03': '개천절',
    '2028-10-04': '추석 다음날', '2028-10-05': '추석 대체 휴일', '2028-10-09': '한글날', '2028-12-25': '기독탄신일',
}
DAY_LABEL = {'wd': '평일', 'we': '주말', 'hol': '공휴일', 'long': '연휴', 'myeong': '명절 연휴',
             'eve': '쉬는 날 전날', 'bridge': '징검다리 평일', 'post': '연휴 다음 날'}
POS_LABEL = {'first': '첫날', 'mid': '중간', 'last': '마지막 날'}
_OFF = ('we', 'hol', 'long', 'myeong')
# 서로 다른 날 종류끼리 닮은 정도(같은 종류는 _w_day 안에서 따로). 표에 없으면 쉬는 날↔일하는 날 0.3, 일하는 날끼리 0.5.
DAY_SIM = {frozenset(k.split('|')): v for k, v in {
    'we|hol': 0.6, 'we|long': 0.6, 'hol|long': 0.7, 'long|myeong': 0.6, 'hol|myeong': 0.5, 'we|myeong': 0.4,
    'wd|eve': 0.6, 'wd|bridge': 0.5, 'wd|post': 0.6, 'eve|bridge': 0.5, 'eve|post': 0.4, 'bridge|post': 0.5,
    'eve|we': 0.4, 'eve|hol': 0.4, 'eve|long': 0.4, 'bridge|we': 0.4, 'bridge|hol': 0.4, 'bridge|long': 0.4}.items()}
_DAY_CACHE = {}


def load_holidays(data_dir):
    """<data>/config/holidays.json이 있으면 공휴일 표에 더하거나 뺌"""
    x = read_json(os.path.join(data_dir, 'config', 'holidays.json')) if data_dir else None
    if isinstance(x, dict):
        for k, v in x.items():
            if v:
                KR_HOLIDAYS[k] = str(v)
            else:
                KR_HOLIDAYS.pop(k, None)
        _DAY_CACHE.clear()


def _is_off(d):
    return d.weekday() >= 5 or d.isoformat() in KR_HOLIDAYS


def _off_run(d):
    a = b = d
    while _is_off(a - timedelta(days=1)):
        a -= timedelta(days=1)
    while _is_off(b + timedelta(days=1)):
        b += timedelta(days=1)
    # 주말에 겹친 공휴일(대체 없음, 예: 토요일 현충일)은 그냥 주말로 봄. 설·추석은 주말이어도 명절.
    names = []
    for i in range((b - a).days + 1):
        x = a + timedelta(days=i)
        n = KR_HOLIDAYS.get(x.isoformat())
        if n and (x.weekday() < 5 or '설날' in n or '추석' in n):
            names.append(n)
    return a, b, names


def day_kind(d):
    """날짜 → (요일, 종류, 연휴 안 위치). 종류: wd 평일 · we 주말 · hol 공휴일(연휴 아님) · long 연휴(공휴일 낀 3일+) ·
    myeong 명절 연휴(설·추석) · eve 공휴일·연휴 전날 · bridge 징검다리 평일 · post 연휴 다음 날(3일+ 연휴 뒤 첫 근무일)"""
    if d in _DAY_CACHE:
        return _DAY_CACHE[d]
    pos = None
    if _is_off(d):
        a, b, names = _off_run(d)
        if any('설날' in n or '추석' in n for n in names):
            cls = 'myeong'
        elif names and (b - a).days >= 2:
            cls = 'long'
        elif d.isoformat() in KR_HOLIDAYS and d.weekday() < 5:
            cls = 'hol'
        else:
            cls = 'we'
        if cls in ('long', 'myeong'):
            pos = 'first' if d == a else ('last' if d == b else 'mid')
    else:
        pv, nx = d - timedelta(days=1), d + timedelta(days=1)
        prv = _off_run(pv) if _is_off(pv) else None
        nxt = _off_run(nx) if _is_off(nx) else None
        if prv and nxt and (prv[2] or nxt[2]):
            cls = 'bridge'
        elif nxt and nxt[2]:
            cls = 'eve'
        elif prv and prv[2] and (prv[1] - prv[0]).days >= 2:
            cls = 'post'
        else:
            cls = 'wd'
    _DAY_CACHE[d] = (d.weekday(), cls, pos)
    return _DAY_CACHE[d]


def day_label(k):
    return DAY_LABEL[k[1]] + (' ' + POS_LABEL[k[2]] if k[2] else '')


def _w_day(t, r):
    """목표 날(t)과 기록 날(r)의 닮은 정도. 평일·주말끼리만 있으면 옛 요일 가중(_w_dow)과 같음."""
    if t[1] == r[1]:
        if t[1] in ('wd', 'we'):
            return _w_dow(t[0], r[0])
        if t[1] in ('long', 'myeong'):
            return 1.0 if t[2] == r[2] else 0.8
        return 1.0 if t[0] == r[0] else (0.9 if t[1] == 'hol' else 0.85)
    v = DAY_SIM.get(frozenset((t[1], r[1])))
    if v is None:
        v = 0.5 if (t[1] in _OFF) == (r[1] in _OFF) else 0.3
    return v + 0.1 if t[0] == r[0] and v >= 0.4 else v     # 종류가 달라도 같은 요일이면 조금 더 (연휴 토요일 ↔ 보통 토요일 0.7)


OFFER_W = {'accepted': 1.0, 'other': 0.7}   # 받은 콜 1, 거절·결정 없음 콜도 '그 가게에서 콜이 나왔다'는 근거 0.7 (2026-12-18)
DEDUP_MS = 10 * 60000                         # 같은 가게 10분 안 콜은 한 콜이 돈 것으로 봄(사람 상관없이)


# 멈춤/이동 (2026-12-18 마스터: 꿀존에 세워 두고 기다리면 콜이 덜 꽂히는 손해가 꿀존 탓으로 잡히면 안 됨)
# 직전 90초 동안 40m 미만으로 움직였으면 멈춤. GPS가 30초 넘게 비면 판정 안 함(None).
STOP_WIN_MS = 90000
STOP_M = 40
STOP_PSEUDO = 5          # 멈춤 계수: 양쪽에 수락 5번어치를 더해 1(차이 없음) 쪽으로 당김


def _stopped(pts, pts_ts, t):
    i = bisect.bisect_right(pts_ts, t) - 1
    j = bisect.bisect_right(pts_ts, t - STOP_WIN_MS) - 1
    if i < 0 or j < 0 or t - pts_ts[i] > 30000 or (t - STOP_WIN_MS) - pts_ts[j] > 30000:
        return None
    return hav(pts[i][1], pts[i][2], pts[j][1], pts[j][2]) < STOP_M


def _el_bucket(ms):
    m = ms / 60000
    return 0 if m < 3 else (1 if m < 10 else 2)


# 배달 가는 중 = 목적지에서 기다리는 것 (2026-12-19 마스터): 배민은 갈 데가 1건만 남았을 때 다음 콜을 그 배달지 근처에서 붙임
# (12/19 검증: 남은 거리 1km 넘을 때 뜬 콜의 가게 80%가 지금 위치보다 목적지에 가까움, 목적지→가게 중앙 540m ≈ 빈손 570m).
# 2건 이상 남았거나 들를 가게가 남았으면 콜이 안 붙음(691분에 1건) → 그 구간은 안 셈. 가게 가는 중·가게 대기도 안 셈.
# 완료까지 많이 남았을수록 덜 붙어서(10분 넘게 남으면 36분에 1건) 남은 시간 칸마다 '빈손 이동 1분'과 맞춘 배수만큼만 셈.
CARRY_MAX_TRIP_MS = 60 * 60000      # 픽업→완료 1시간 넘는 건은 기록 오류로 보고 그 구간 안 셈
CARRY_DEFAULT = {0: 0.8, 1: 0.8, 2: 0.25}   # 배수를 못 잴 때(옛 honey.json 채점) 쓰는 값 — 12/19 마스터 16일 실측 근처
CARRY_PSEUDO = 5                    # 칸마다 수락 5번어치만큼 전체 배수 쪽으로 당김

# 권 밖 도착 콜 (2026-12-19 마스터): 강남·서초 밖(사당·남현·잠실·과천 등)으로 가는 콜은 우리가 안 타니 '콜이 있다'는 근거에서 뺌.
# 수락했어도 뺌. 강남·서초 안 외곽(개포·반포·방배·내곡·우면)은 그대로(데드엔드 0.5·드문 곳 0.3 가중은 데이터가 정함).
GANGSEO_GU = ('강남구', '서초구')
GANGSEO_LEGAL = {'역삼동', '개포동', '청담동', '삼성동', '대치동', '신사동', '논현동', '압구정동', '세곡동', '자곡동', '율현동',
                 '일원동', '수서동', '도곡동', '방배동', '양재동', '우면동', '원지동', '잠원동', '반포동', '서초동', '내곡동',
                 '염곡동', '신원동'}


def _carry_bucket(left_ms):
    m = left_ms / 60000
    return 0 if m < 5 else (1 if m < 10 else 2)


def drop_out_area(dr):
    """offer_places의 drop → 강남·서초 밖이면 True, 모르면 False"""
    if not dr:
        return False
    if dr.get('out'):
        return True
    if dr.get('gu'):
        return dr['gu'] not in GANGSEO_GU
    dg = legal_dong(dr.get('dong'))
    return bool(dg) and dg not in GANGSEO_LEGAL


def honey_day_parts(x, atlas, now):
    """꿀존용 하루 조각: 빈손 구간, 마지막 1건 배달 구간(목적지·끝 시각), 권 밖 콜의 수락 시각(빼기)"""
    trips = [t for t in build_trips(x) if t.deliver]
    shifts = _shift_spans(x, now)
    off = dispatch_off_spans(x['events'], shifts)
    es = _empty_spans(x, now)
    out_acc = set()
    drop_ll = {}
    for t in trips:
        dl = loc(x, t.deliver)
        drop_ll[id(t)] = dl
        if dl and dl[0] is not None and atlas.dong(*dl) is None and t.accept is not None:
            out_acc.add(t.accept['ts'])
    cuts = set()
    for t in trips:
        for e in (t.accept, t.arrive, t.pickup, t.deliver):
            if e is not None:
                cuts.add(e['ts'])
    cuts = sorted(cuts)
    legs = []
    for s0, s1 in zip(cuts, cuts[1:]):
        mid = (s0 + s1) / 2
        if not any(a <= mid < b for a, b in shifts):
            continue
        car = [c for c in trips if c.pickup and c.pickup['ts'] <= mid < c.deliver['ts']]
        pre = [c for c in trips if (c.accept or c.arrive or c.pickup or c.deliver)['ts'] <= mid
               and (c.pickup is None or c.pickup['ts'] > mid) and c.deliver['ts'] > mid]
        if len(car) != 1 or pre:
            continue
        c = car[0]
        if c.deliver['ts'] - c.pickup['ts'] > CARRY_MAX_TRIP_MS:
            continue
        dl = drop_ll[id(c)]
        if not dl or dl[0] is None or atlas.dong(*dl) is None:
            continue          # 목적지 모름 / 강남·서초 밖
        for a, b in minus_spans(s0, s1, off):
            legs.append((a, b, dl[0], dl[1], c.deliver['ts']))
    return es, legs, out_acc


def carry_samples(legs, accs, out_acc):
    """마지막 1건 배달 구간 → 1분 점 (목적지 위도, 경도, 시각, 남은 시간 칸) + 그 사이 수락 (같은 꼴)"""
    E, AC, used = [], [], set()
    for a, b, la, ln, end in legs:
        t = a
        while t < b:
            E.append((la, ln, t, _carry_bucket(end - t)))
            t += 60000
        for t2 in accs:
            if a < t2 <= b + 1000 and t2 not in out_acc and t2 not in used:
                AC.append((la, ln, t2, _carry_bucket(end - t2)))
                used.add(t2)
    return E, AC, used


def carry_factor(E, AC, CE, CA):
    """배달 가는 중 1분 = 빈손 이동 몇 분어치인가: 남은 시간 칸마다 같은 시각끼리 수락 빈도 비교(맨텔-헨젤), 전체값으로 당김, 0.05~1"""
    def tally(rows, idx):
        d = {}
        for r in rows:
            k = (kst(r[2]).hour,) + ((r[3],) if idx else ())
            d[k] = d.get(k, 0) + 1
        return d
    em = tally([e for e in E if not (len(e) > 3 and e[3])], False)
    ea = tally([a for a in AC if not (len(a) > 3 and a[3])], False)
    cm, ca = tally(CE, True), tally(CA, True)

    def mh(bucket):
        num = den = 0.0
        for (h, b), m1 in cm.items():
            if bucket is not None and b != bucket:
                continue
            m0 = em.get((h,), 0)
            if not m0:
                continue
            tt = m0 + m1
            num += ca.get((h, b), 0) * m0 / tt
            den += ea.get((h,), 0) * m1 / tt
        return num, den
    n, dn = mh(None)
    pool = (n + 1) / (dn + 2) if dn else 0.5
    out = {}
    for b in (0, 1, 2):
        n2, d2 = mh(b)
        f = (n2 + CARRY_PSEUDO * pool) / (d2 + CARRY_PSEUDO) if d2 + CARRY_PSEUDO else pool
        out[b] = round(min(1.0, max(0.05, f)), 2)
    return {'factor': out, 'pool': round(pool, 2), 'min': len(CE), 'acc': len(CA),
            'by_left': {str(b): {'min': sum(1 for e in CE if e[3] == b), 'acc': sum(1 for a in CA if a[3] == b)} for b in (0, 1, 2)}}


def stop_factor(E, AC):
    """멈춰 있을 때 갈 만한 콜(수락)이 이동 중보다 몇 배 꽂히나. 같은 시각·같은 500m 칸·같은 빈손 경과끼리만 비교(맨텔-헨젤).
    E 빈손 1분 표본, AC 빈손 수락. 반환 {'factor': 꿀존 계산에 쓰는 값(0.4~1), 'raw': 당기기 전 값, 비교에 쓴 멈춤/이동 분·수락}"""
    st = {}

    def key(la, ln, ts, eb):
        return (kst(ts).hour, round(la / 0.0045), round(ln / 0.0057), eb)
    for e in E:
        if len(e) < 5 or e[3] is None:
            continue
        v = st.setdefault(key(e[0], e[1], e[2], e[4]), [[0, 0], [0, 0]])
        v[0 if e[3] else 1][0] += 1
    for a in AC:
        if len(a) < 5 or a[3] is None:
            continue
        v = st.get(key(a[0], a[1], a[2], a[4]))
        if v:
            v[0 if a[3] else 1][1] += 1
    num = den = 0.0
    tot = [0, 0, 0, 0]
    for (sm, sa), (mm, ma) in st.values():
        if sm and mm:
            tt = sm + mm
            num += sa * mm / tt
            den += ma * sm / tt
            tot = [tot[0] + sm, tot[1] + sa, tot[2] + mm, tot[3] + ma]
    raw = num / den if den else None
    f = (num + STOP_PSEUDO * 0.5) / (den + STOP_PSEUDO * 0.5)
    return {'factor': round(min(1.0, max(0.4, f)), 2), 'raw': round(raw, 2) if raw is not None else None,
            'stop_min': tot[0], 'stop_acc': tot[1], 'move_min': tot[2], 'move_acc': tot[3]}


def honey_collect(srcs, d, atlas, now, days=HONEY_DAYS):
    """플랫폼별: 콜 근거(받은 콜 + 거절·결정 없음 콜 제안, 가게 위치) + 빈손 표본(1분 점) + 빈손 수락(위치·가게까지 거리)"""
    out = {}
    master_names = {}
    for sx, hint in srcs:
        if sx['kind'] == 'master':
            for v in sx.get('stores') or []:
                if v.get('name') and v.get('lat') is not None:
                    master_names[v['name']] = (v['lat'], v['lng'])
    for sx, hint in srcs:
        for i in range(0, days):
            dd = d - timedelta(days=i)
            x = load_day(sx, dd)
            if x is None or not x['shifts']:
                continue
            pf = platform_of(x, hint)
            P = out.setdefault(pf, {'picks': [], 'empty': [], 'acc': [], 'rows': [], 'dist': [], 'carry': [], 'carry_acc': []})
            P['rows'] += trip_values(x, atlas, now, 'any', pf, dd)
            names = dict(master_names)
            names.update(x.get('store_names') or {})
            names.update({v['name']: (v['lat'], v['lng']) for v in x['store_map'].values() if v.get('name') and v.get('lat') is not None})
            pts = x.get('points') or []
            closed = all(s2.get('end') for s2 in x['shifts'])
            es, legs, out_acc = honey_day_parts(x, atlas, now)
            if not closed:
                es, legs = [], []
            seen = []
            for tr in build_trips(x):
                if not tr.deliver:
                    continue
                nm = tr.store if isinstance(tr.store, str) else store_name(x, tr.store)
                if nm and (EXEMPT_RE.search(nm) or nm in ('배달료', '미확인')):
                    continue
                ll = names.get(nm)
                if not ll:
                    pe = tr.arrive or tr.pickup
                    ll = loc(x, pe) if pe else None
                if not ll or ll[0] is None:
                    continue
                a0 = work_span(tr, x['events'])[0]
                dl = loc(x, tr.deliver)
                if tr.accept is not None and tr.accept['ts'] in out_acc:
                    seen.append((nm, a0))      # 권 밖 도착 콜: 수락했어도 근거에서 뺌 (같은 콜의 제안도 다시 안 셈)
                    continue
                P['picks'].append({'la': ll[0], 'ln': ll[1], 'ts': a0, 'w': OFFER_W['accepted'], 'name': nm,
                                   'drop': legal_dong(atlas.dong(*dl)) if dl and dl[0] is not None else None})
                seen.append((nm, a0))
                # 빈손일 때 꽂힌 콜: 라이더 위치 → 가게 거리 (시간대별 콜 반경)
                if any(a - 1000 <= a0 <= b + 60000 for a, b in es):
                    la, ln = _pos_at(pts, a0)
                    if la is not None:
                        P['dist'].append((kst(a0).hour, hav(la, ln, ll[0], ll[1])))
            # 콜 제안(거절·결정 없음): 그 가게에서 그 시각 콜이 나왔다는 근거
            try:
                offs = offer_places(x, atlas)
            except Exception:
                offs = []
            for o in offs:
                if o['decision'] == 'ACCEPT' or o['exempt'] or not o.get('store'):
                    continue
                ll = names.get(o['store'])
                if not ll:
                    continue
                if any(nm == o['store'] and abs(t - o['ts']) <= DEDUP_MS for nm, t in seen):
                    continue
                dr = o.get('drop') or {}
                if drop_out_area(dr):
                    continue                    # 권 밖 도착 콜 = 없는 콜 (2026-12-19 마스터)
                P['picks'].append({'la': ll[0], 'ln': ll[1], 'ts': o['ts'], 'w': OFFER_W['other'], 'name': o['store'],
                                   'drop': None if dr.get('out') else dr.get('dong')})
                seen.append((o['store'], o['ts']))
            pts_ts = [pt[0] for pt in pts]
            for a, b in es:
                last = None
                for pt in pts:
                    if pt[0] < a or pt[0] > b:
                        continue
                    if last is None or pt[0] - last >= 60000:
                        P['empty'].append((pt[1], pt[2], pt[0], _stopped(pts, pts_ts, pt[0]), _el_bucket(pt[0] - a)))
                        last = pt[0]
            accs = _accepts(x)
            ce, ca, used = carry_samples(legs, accs, out_acc)
            P['carry'] += ce
            P['carry_acc'] += ca
            for t in accs:
                if t in used or t in out_acc:
                    continue
                sp = next(((a, b) for a, b in es if a - 1000 <= t <= b + 60000), None)
                if sp:
                    la, ln = _pos_at(pts, t)
                    if la is not None:
                        P['acc'].append((la, ln, t, _stopped(pts, pts_ts, t - 5000), _el_bucket(t - sp[0])))
    # 다른 사람 기록에서 같은 콜이 또 잡히면(같은 가게 10분 안) 한 번만
    for P in out.values():
        P['picks'].sort(key=lambda r: r['ts'])
        keep, last = [], {}
        for r in P['picks']:
            k = r['name']
            if k and k in last and r['ts'] - last[k]['ts'] <= DEDUP_MS:
                if r['w'] > last[k]['w']:
                    last[k]['w'] = r['w']
                continue
            keep.append(r)
            if k:
                last[k] = r
        P['picks'] = keep
    return out


def radius_by_hour(dist):
    """시간대별 콜 반경: 그 시각 ±2시간(가중) 빈손 수락 거리의 50%·90% 지점. 표본 15 미만이면 전체값."""
    allv = sorted(m for _, m in dist)
    q = lambda v, r: v[min(len(v) - 1, int(len(v) * r))]
    g50, g90 = (q(allv, .5), q(allv, .9)) if len(allv) >= 15 else (400.0, 1000.0)
    out = {}
    for h in range(24):
        v = sorted(m for hh, m in dist if _w_hour(h - hh) >= .5)
        if len(v) >= 15:
            r50, r90 = q(v, .5), q(v, .9)
        else:
            r50, r90 = g50, g90
        out[h] = (max(250.0, min(r50, 700.0)), max(700.0, min(r90, 1600.0)))
    return out


def _kst_hd(ts):
    k = kst(ts)
    return k.hour, k.weekday()


def _kst_hk(ts):
    """(시, 날 종류). 날 종류는 근무일(KST − 6시간) 기준 — 성탄 새벽 1시도 성탄 밤으로 봄. 요일은 달력 그대로."""
    k = kst(ts)
    dk = day_kind((k - timedelta(hours=6)).date())
    return k.hour, (k.weekday(), dk[1], dk[2])


def honey_targets(cut):
    """꿀존 칸 '요일-시'의 요일 → 그 요일에 해당하는 날(기준일부터 7일 안)의 날 종류
    (0~5시 칸은 근무일 기준이라 전날의 날 종류, 요일은 그대로)"""
    base = (datetime.fromtimestamp(cut / 1000, KST) - timedelta(hours=6)).date()
    out = {}
    for dw in range(7):
        dd = base + timedelta(days=(dw - base.weekday()) % 7)
        for night in (False, True):
            k = day_kind(dd - timedelta(days=1) if night else dd)
            out[(dw, night)] = (dw, k[1], k[2])
    return out


def honey_model(P, atlas, half=HONEY_HALF, rscale=1.0, now=None, cutoff_days=0.0, prior_min=HONEY_PRIOR_MIN, evaluate=False):
    """꿀존 모델.
    점수 = Σ 콜 근거(받은 콜 1 · 거절·결정 없음 0.7) × 시각·요일·최근·콜의 질 가중 × 반경 커널(시간대별 실측 반경 × rscale).
    점수 → 예상 콜 빈도로 바꾸고(시간대마다 실제 빈손 분·수락으로 보정), 그 자리 500m 안 실측(빈손 분·수락)과 섞음(감마-푸아송: 실측 prior_min분어치 = 추정).
    cutoff_days > 0이면 그보다 최근 기록은 학습에서 빼고(evaluate면 그 기간으로 채점)."""
    now = now or int(time.time() * 1000)
    cut = now - cutoff_days * 86400000
    picks = [p for p in P['picks'] if p['ts'] < cut]
    if len(picks) < 20:
        return None
    E = [e for e in P['empty'] if e[2] < cut]
    AC = [a for a in P['acc'] if a[2] < cut]
    CE = [e for e in P.get('carry', []) if e[2] < cut]
    CA = [a for a in P.get('carry_acc', []) if a[2] < cut]
    rows = [r for r in P['rows'] if r['date'] < datetime.fromtimestamp(cut / 1000, KST).date().isoformat()]
    dn, dd_ = deadend_table(rows, 'night'), deadend_table(rows, 'day')
    dead = {'night': {r['dong'] for r in dn['dongs'] if r['status'] != 'ok'}, 'day': {r['dong'] for r in dd_['dongs'] if r['status'] != 'ok'}}
    known = {r['dong'] for r in dn['dongs'] + dd_['dongs']}
    rad = radius_by_hour([dm for dm in P['dist']])
    rad = {h: (a * rscale, b * rscale) for h, (a, b) in rad.items()}
    for pk in picks:
        pk['h'], pk['dow'] = _kst_hk(pk['ts'])
        q = 1.0
        if pk['drop'] in dead['night' if night_h(pk['h']) else 'day']:
            q = 0.5
        elif pk['drop'] and pk['drop'] not in known:
            q = 0.3          # 거의 아무도 안 가는 곳(사당·남현 등)
        pk['wq'] = pk['w'] * q * 0.5 ** (((cut - pk['ts']) / 86400000) / half)
    la_s = sorted(p['la'] for p in picks)
    ln_s = sorted(p['ln'] for p in picks)
    qq = lambda v, r: v[min(len(v) - 1, int(len(v) * r))]
    la0, la1, ln0, ln1 = qq(la_s, .02) - .004, qq(la_s, .98) + .004, qq(ln_s, .02) - .005, qq(ln_s, .98) + .005
    cells = []
    la = la0
    while la <= la1:
        ln = ln0
        while ln <= ln1:
            if atlas.dong(la, ln):
                cells.append((la, ln))
            ln += HONEY_GRID[1]
        la += HONEY_GRID[0]
    if not cells:
        return None
    near = []      # 픽업마다 1.9km 안 칸 (칸 번호, 거리m)
    for pk in picks:
        lst = []
        for ci, (cla, cln) in enumerate(cells):
            if abs(cla - pk['la']) > 0.018 or abs(cln - pk['ln']) > 0.022:
                continue
            m = hav(cla, cln, pk['la'], pk['ln'])
            if m <= 1900:
                lst.append((ci, m))
        near.append(lst)

    def cell_of(la_, ln_):
        r = round((la_ - la0) / HONEY_GRID[0])
        c = round((ln_ - ln0) / HONEY_GRID[1])
        best, bd = None, 1e9
        for ci, (cla, cln) in enumerate(cells):
            if abs(cla - (la0 + r * HONEY_GRID[0])) < HONEY_GRID[0] * 1.6 and abs(cln - (ln0 + c * HONEY_GRID[1])) < HONEY_GRID[1] * 1.6:
                dd2 = hav(la_, ln_, cla, cln)
                if dd2 < bd:
                    best, bd = ci, dd2
        return best

    Ec = [(e, cell_of(e[0], e[1])) + _kst_hk(e[2]) for e in E]
    Ac = [(a, cell_of(a[0], a[1])) + _kst_hk(a[2]) for a in AC]

    def tw(ts):
        return 0.5 ** (((cut - ts) / 86400000) / half)

    # 멈춘 빈손 1분 = 이동 중 빈손 rho분어치 (꿀존 대기 시간은 '돌면서 기다릴 때' 기준)
    sf = stop_factor(E, AC)
    rho = sf['factor']
    cf = carry_factor(E, AC, CE, CA)
    cfac = cf['factor']
    CEc = [(e,) + _kst_hk(e[2]) for e in CE]
    CAc = [(a,) + _kst_hk(a[2]) for a in CA]

    def ew(e):
        return rho if len(e) > 3 and e[3] else 1.0

    TK = honey_targets(cut)
    slots = {}
    for dow in range(7):
        for h in range(24):
            tk = TK[(dow, h < 6)]
            r50, r90 = rad[h]
            sc = [0.0] * len(cells)
            for i2, pk in enumerate(picks):
                w = _w_hour(h - pk['h'])
                if not w:
                    continue
                w *= _w_day(tk, pk['dow']) * pk['wq']
                for ci, m in near[i2]:
                    kv = _kern(m, r50, r90)
                    if kv:
                        sc[ci] += w * kv
            # 점수 → 분당 콜 빈도: 그 시각 빈손 분이 놓였던 칸의 점수 합 대비 실제 수락 수
            se, sa = 0.0, 0.0
            for e, ci, hh, dw in Ec:
                w = _w_hour(h - hh)
                if w and ci is not None:
                    se += w * _w_day(tk, dw) * tw(e[2]) * ew(e) * sc[ci]
            for a, ci, hh, dw in Ac:
                w = _w_hour(h - hh)
                if w:
                    sa += w * _w_day(tk, dw) * tw(a[2])
            slots[(dow, h)] = (sc, se, sa)
    # 보정 계수(시간대마다, 표본이 적으면 전체값으로 당김)
    tot_se = sum(v[1] for v in slots.values())
    tot_sa = sum(v[2] for v in slots.values())
    k_all = tot_sa / tot_se if tot_se > 0 else None
    heat, heat_blobs = {}, {}
    out, ev = {}, {'ll': 0.0, 'n': 0, 'in_min': 0.0, 'in_acc': 0, 'out_min': 0.0, 'out_acc': 0,
                   'split': {z + '_' + m2: [0, 0] for z in ('in', 'out') for m2 in ('stop', 'move')}}
    for (dow, h), (sc, se, sa) in slots.items():
        if k_all is None:
            break
        tk = TK[(dow, h < 6)]
        k = (sa + 3) / (se + 3 / k_all) if se > 0 else k_all   # 그 시각 보정 계수, 수락 3번어치만큼 전체값으로 당김
        order = sorted(range(len(cells)), key=lambda c: -sc[c])[:HONEY_HEAT_N]
        cand = []
        for ci in order:
            if sc[ci] <= 0:
                break
            cla, cln = cells[ci]
            em = ac = 0.0
            for e, cj, hh, dw in Ec:
                w = _w_hour(h - hh)
                if w and abs(e[0] - cla) < 0.0055 and abs(e[1] - cln) < 0.007 and hav(e[0], e[1], cla, cln) <= 500:
                    em += w * _w_day(tk, dw) * tw(e[2]) * ew(e)
            for a, cj, hh, dw in Ac:
                w = _w_hour(h - hh)
                if w and abs(a[0] - cla) < 0.0055 and abs(a[1] - cln) < 0.007 and hav(a[0], a[1], cla, cln) <= 500:
                    ac += w * _w_day(tk, dw) * tw(a[2])
            # 배달 가는 중(마지막 1건) = 목적지에서 기다린 것: 남은 시간 칸 배수만큼의 분 + 그 사이 꽂힌 콜 (2026-12-19)
            for e, hh, dw in CEc:
                w = _w_hour(h - hh)
                if w and abs(e[0] - cla) < 0.0055 and abs(e[1] - cln) < 0.007 and hav(e[0], e[1], cla, cln) <= 500:
                    em += w * _w_day(tk, dw) * tw(e[2]) * cfac[e[3]]
            for a, hh, dw in CAc:
                w = _w_hour(h - hh)
                if w and abs(a[0] - cla) < 0.0055 and abs(a[1] - cln) < 0.007 and hav(a[0], a[1], cla, cln) <= 500:
                    ac += w * _w_day(tk, dw) * tw(a[2])
            lam_pred = max(k * sc[ci], 1e-4)               # 분당
            lam = (ac + lam_pred * prior_min) / (em + prior_min)
            cand.append((lam, ci, em, ac, lam_pred))
        cand.sort(key=lambda r: -r[0])
        # 색칠 지도(2026-12-19 마스터: 동그라미 대신 범위를 색칠): 그 시각 가장 빠른 칸 대비 단계
        if cand:
            hl, info = [], {}
            for rk, (lam, ci, em, ac, lam_pred) in enumerate(cand):
                lv = 3 if rk < HONEY_HEAT_LV[0] else 2 if rk < HONEY_HEAT_LV[1] else 1
                cla, cln = cells[ci]
                rc = (round((cla - la0) / HONEY_GRID[0]), round((cln - ln0) / HONEY_GRID[1]))
                hl.append([rc[0], rc[1], lv])
                info[rc] = (cla, cln, em)
            # 길찾기 후보 덩어리 (칸 4번째 값 = 덩어리 번호, 1단계는 -1; 옛 앱은 앞 3개만 읽음)
            ph = [(pk['name'], pk['la'], pk['ln'], _w_hour(h - pk['h']) * _w_day(tk, pk['dow']) * pk['wq'])
                  for pk in picks if _w_hour(h - pk['h'])]
            bl, bid = honey_blobs(hl, info, ph, atlas, la0, ln0)
            for c3 in hl:
                c3.append(bid.get((c3[0], c3[1]), -1))
            key_ = '%d-%02d' % (dow, h)
            heat[key_] = hl
            heat_blobs[key_] = bl
        spots = []
        for lam, ci, em, ac, lam_pred in cand:
            if len(spots) >= HONEY_SPOTS:
                break
            cla, cln = cells[ci]
            if any(hav(cla, cln, s2['lat'], s2['lng']) < 600 for s2 in spots):
                continue
            names = {}
            for i2, pk in enumerate(picks):
                if pk['name'] and _w_hour(h - pk['h']) and hav(cla, cln, pk['la'], pk['ln']) <= rad[h][0] + 50:
                    names[pk['name']] = names.get(pk['name'], 0) + _w_hour(h - pk['h']) * pk['wq']
            spots.append({'lat': round(cla, 5), 'lng': round(cln, 5), 'score': round(sc[ci], 2), 'label': place_label(cla, cln),
                          'dong': atlas.dong(cla, cln), 'wait': round(min(1 / lam, 60), 1), 'wait_stop': round(min(1 / (lam * rho), 60), 1),
                          'wait_pred': round(min(1 / lam_pred, 60), 1),
                          'obs_min': round(em, 1), 'obs_acc': round(ac, 1),
                          'conf': 'high' if em >= 40 else ('mid' if em >= 12 or sc[ci] >= 8 else 'low'),
                          'stores': [k2 for k2, _ in sorted(names.items(), key=lambda kv: -kv[1])[:3]]})
        top = spots[0]['wait'] if spots else 1
        for s2 in spots:
            s2['rel'] = round(top / s2['wait'] * 100) if s2['wait'] else 100
        out['%d-%02d' % (dow, h)] = spots
        if evaluate:
            # 채점: 학습에 안 쓴 최근 기록 — 빈손 1분마다 그 칸 예상 빈도 λ로 푸아송 로그우도, 꿀존(1~3번) 안/밖 대기
            for e in P['empty']:
                if e[2] < cut:
                    continue
                hh, dw = _kst_hd(e[2])
                if hh != h or dw != dow:
                    continue
                ci = cell_of(e[0], e[1])
                lam = max(k * sc[ci], 1e-4) if ci is not None else 1e-4
                got = any(a[2] >= e[2] and a[2] < e[2] + 60000 and hav(a[0], a[1], e[0], e[1]) < 300 for a in P['acc'])
                ev['ll'] += (math.log(1 - math.exp(-lam)) if got else -lam)
                ev['n'] += 1
                inz = any(hav(e[0], e[1], s2['lat'], s2['lng']) <= 400 for s2 in spots[:3])
                ev['in_min' if inz else 'out_min'] += 1
                if got:
                    ev['in_acc' if inz else 'out_acc'] += 1
                if len(e) > 3 and e[3] is not None:
                    sv = ev['split'][('in' if inz else 'out') + ('_stop' if e[3] else '_move')]
                    sv[0] += 1
                    sv[1] += 1 if got else 0
    return {'picks': len(picks), 'empty_min': len(E), 'accepts': len(AC), 'radius': {h: [round(a), round(b)] for h, (a, b) in rad.items()},
            'deadend': {'night': sorted(dead['night']), 'day': sorted(dead['day'])}, 'stopmove': sf, 'carry': cf, 'spots': out,
            'heat': {'grid': [round(la0, 6), round(ln0, 6), HONEY_GRID[0], HONEY_GRID[1]], 'slots': heat, 'blobs': heat_blobs},
            'eval': ev if evaluate else None}


# 반경은 실측 콜 반경 그대로 고정(2026-12-18 마스터: 넓히면 다 맞는 게 당연, 꿀존은 점점 좁아져야 의미).
# 자동 조정은 반감기만. 안 맞는 자리는 실측 섞기로 순위가 내려가며 도태됨.
HONEY_GRIDSEARCH = [(hl, 1.0) for hl in (7, 14, 28, 56)]


def honey_srcs(a):
    srcs = []
    if a.data:
        srcs.append(({'kind': 'master', 'dir': a.data, 'stores': read_json(os.path.join(a.data, 'stores.json')) or []}, 'baemin'))
    if a.share:
        zc = read_json(a.zones) if a.zones else {}
        for rid in ((zc or {}).get('riders') or {}):
            if rid != 'master':
                srcs.append(({'kind': 'share', 'dir': a.share, 'rider': rid}, None))
    return srcs


def honey_main(a):
    d = Date.fromisoformat(a.date) if a.date else (datetime.now(KST) - timedelta(hours=6)).date()
    now = a.now or int(time.time() * 1000)
    res = honey_compute(honey_srcs(a), d, Atlas(a.atlas), now, a, datetime.now(KST).isoformat(timespec='seconds'))
    s2 = json.dumps(res, ensure_ascii=False, separators=(',', ':'))
    if a.out:
        open(a.out, 'w', encoding='utf-8').write(s2)
    else:
        print(s2)


def honey_compute(srcs, d, atlas, now, a, generated):
    load_holidays(getattr(a, 'data', None))
    P = honey_collect(srcs, d, atlas, now)
    # days: 칸 '요일-시'의 요일이 이번 주 어느 날·어떤 날 종류로 계산됐나 (2026-12-26 공휴일·연휴 구분)
    days = {}
    for i in range(7):
        dd = d + timedelta(days=i)
        k = day_kind(dd)
        days[str(dd.weekday())] = {'date': dd.isoformat(), 'kind': k[1], 'pos': k[2], 'label': day_label(k),
                                   'holiday': KR_HOLIDAYS.get(dd.isoformat())}
    res = {'version': 4, 'generated': generated, 'base_date': d.isoformat(),
           'note': '', 'days': days, 'platforms': {}}
    for pf, X in P.items():
        # 스스로 맞추기(2026-12-18): 최근 7일을 빼고 만든 꿀존으로 그 7일을 채점 → 성적이 가장 좋은 반감기·반경 배율로 전체 계산
        tune = []
        if not a.honey_half_fixed:
            for hl, rs in HONEY_GRIDSEARCH:
                m = honey_model(X, atlas, hl, rs, now, cutoff_days=7, evaluate=True)
                if m and m['eval']['n'] >= 30:
                    e = m['eval']
                    tune.append({'half': hl, 'rscale': rs, 'll_per_min': round(e['ll'] / e['n'], 4), 'n': e['n'],
                                 'in_wait': round(e['in_min'] / e['in_acc'], 1) if e['in_acc'] else None,
                                 'out_wait': round(e['out_min'] / e['out_acc'], 1) if e['out_acc'] else None,
                                 'split': {k2: {'min': v[0], 'acc': v[1], 'wait': round(v[0] / v[1], 1) if v[1] else None}
                                           for k2, v in e['split'].items()}})
        if tune:
            best = max(tune, key=lambda t: t['ll_per_min'])
            hl, rs = best['half'], best['rscale']
        else:
            hl, rs, best = a.honey_half, 1.0, None
        m = honey_model(X, atlas, hl, rs, now)
        if not m:
            continue
        m.pop('eval', None)
        m['params'] = {'half_life_days': hl, 'radius_scale': rs, 'offer_weight': OFFER_W['other'], 'prior_min': HONEY_PRIOR_MIN,
                       'stop_factor': m['stopmove']['factor']}
        m['tuning'] = {'holdout_days': 7, 'best': best, 'tried': tune}
        # 앱 지도 아래 '최근 30일 꿀존 안/밖' 문구는 같은 데이터로 매긴 점수라 부풀려짐 → 숨김(채점은 tuning, 06시 note로 정직하게)
        m['hit'] = None
        res['platforms'][pf] = m
    return res


# 꿀존 성적표 (2026-12-18 마스터): 그날 앱에 실제로 떴던 꿀존(그날 아침 06시 honey.json)으로 그날 운행을 채점해 하루씩 쌓음.
# 7일 holdout(tuning)은 매일 같은 날을 겹쳐 세고 다시 계산한 꿀존으로 매겨서, 2주 판정은 이 성적표로 한다.
GRADE_IN_M = 400          # 꿀존 1~3번 반경 안 = 꿀존 안 (holdout 채점과 같음)
GRADE_TOP = 3
GRADE_WINDOW = 14         # 누적 요약 기간(근무일 기준 최근 14일)


def honey_grade_day(srcs, d, honey, now, gen=None, atlas=None):
    """근무일 d의 빈손 1분·빈손 수락을 플랫폼별로 꿀존 안/밖 × 멈춤/이동으로 셈. 반환 {pf: {in_move: [분, 수락], ...}}
    (v4, 2026-12-19) 배달 가는 중(마지막 1건)은 목적지 자리에서 '이동 중'으로 셈 — 분은 honey.json의 남은 시간 배수만큼, 그 사이 수락은 1건씩.
    in_carry·out_carry = 그중 배달 가는 중 몫 [배수 곱한 분, 수락, 실제 분]. 권 밖 도착 콜의 수락은 안 셈."""
    out = {}
    for sx, hint in srcs:
        x = load_day(sx, d)
        if x is None or not x['shifts']:
            continue
        if gen and min(s3['start'] for s3 in x['shifts']) < gen:
            continue
        pf = platform_of(x, hint)
        P = ((honey or {}).get('platforms') or {}).get(pf) or {}
        spots = P.get('spots') or {}
        if not spots:
            continue
        cfac = {int(k): v for k, v in ((P.get('carry') or {}).get('factor') or {}).items()} or CARRY_DEFAULT
        G = out.setdefault(pf, {k: [0, 0] for k in ('in_move', 'in_stop', 'out_move', 'out_stop')})
        G.setdefault('in_carry', [0, 0, 0])
        G.setdefault('out_carry', [0, 0, 0])
        G.setdefault('riders', 0)
        G['riders'] += 1
        pts = x.get('points') or []
        if not pts:
            continue
        pts_ts = [p[0] for p in pts]
        if atlas is not None:
            es, legs, out_acc = honey_day_parts(x, atlas, now)
        else:
            es, legs, out_acc = _empty_spans(x, now), [], set()

        def zone(la, ln, ts):
            h, dw = _kst_hd(ts)
            sp = (spots.get('%d-%02d' % (dw, h)) or [])[:GRADE_TOP]
            return 'in' if any(hav(la, ln, s['lat'], s['lng']) <= GRADE_IN_M for s in sp) else 'out'

        # 색칠 단계 채점(2026-12-19): 그때 서 있던 칸의 단계(0~3)별 이동 중 분·수락. 단계가 높을수록 빨리 꽂혀야 꿀존이 맞는 것
        hg = (P.get('heat') or {})
        hgrid, hslots = hg.get('grid'), hg.get('slots') or {}
        hmap = {}
        G.setdefault('lv', {str(k): [0, 0] for k in range(4)})

        def level(la, ln, ts):
            if not hgrid:
                return None
            h, dw = _kst_hd(ts)
            k = '%d-%02d' % (dw, h)
            if k not in hmap:
                hmap[k] = {(c4[0], c4[1]): c4[2] for c4 in hslots.get(k) or []}
            return hmap[k].get((round((la - hgrid[0]) / hgrid[2]), round((ln - hgrid[1]) / hgrid[3])), 0)

        def lv_add(la, ln, ts, m, c):
            lv = level(la, ln, ts)
            if lv is not None:
                v = G['lv'][str(lv)]
                v[0] = round(v[0] + m, 2)
                v[1] += c

        for a, b in es:
            last = None
            for p in pts:
                if p[0] < a or p[0] > b:
                    continue
                if last is None or p[0] - last >= 60000:
                    last = p[0]
                    st = _stopped(pts, pts_ts, p[0])
                    if st is None:
                        continue
                    G[zone(p[1], p[2], p[0]) + ('_stop' if st else '_move')][0] += 1
                    if not st:
                        lv_add(p[1], p[2], p[0], 1, 0)
        accs = _accepts(x)
        ce, ca, used = carry_samples(legs, accs, out_acc)
        for e in ce:
            z = zone(e[0], e[1], e[2])
            f = cfac.get(e[3], CARRY_DEFAULT[e[3]])
            G[z + '_move'][0] = round(G[z + '_move'][0] + f, 2)
            G[z + '_carry'][0] = round(G[z + '_carry'][0] + f, 2)
            G[z + '_carry'][2] += 1
            lv_add(e[0], e[1], e[2], f, 0)
        for e in ca:
            z = zone(e[0], e[1], e[2])
            G[z + '_move'][1] += 1
            G[z + '_carry'][1] += 1
            lv_add(e[0], e[1], e[2], 0, 1)
        for t in accs:
            if t in used or t in out_acc or not any(a - 1000 <= t <= b + 60000 for a, b in es):
                continue
            la, ln = _pos_at(pts, t)
            st = _stopped(pts, pts_ts, t - 5000)
            if la is None or st is None:
                continue
            G[zone(la, ln, t) + ('_stop' if st else '_move')][1] += 1
            if not st:
                lv_add(la, ln, t, 0, 1)
    return out


def honey_ledger_summary(led):
    """누적(최근 14근무일): 이동 중끼리 안/밖 대기(분 ÷ 수락)가 판정 기준"""
    recent = led['days'][-GRADE_WINDOW:]
    summ = {}
    keys = ('in_move', 'in_stop', 'out_move', 'out_stop', 'in_carry', 'out_carry')
    for r in recent:
        for pf, g in (r.get('platforms') or {}).items():
            S = summ.setdefault(pf, {k: [0, 0] for k in keys})
            S.setdefault('days', 0)
            S.setdefault('sim_days', 0)
            S['days'] += 1
            S['sim_days'] += 1 if r.get('sim') else 0
            for k in keys:
                if k in g:
                    S[k][0] += g[k][0]
                    S[k][1] += g[k][1]
            for lk, v in (g.get('lv') or {}).items():
                L = S.setdefault('lv', {}).setdefault(lk, [0, 0])
                L[0] += v[0]
                L[1] += v[1]
    for S in summ.values():
        for k in keys:
            m, c = S[k]
            S[k] = {'min': round(m, 1), 'acc': c, 'wait': round(m / c, 1) if c else None}
        S['lv'] = {lk: {'min': round(m, 1), 'acc': c, 'wait': round(m / c, 1) if c else None}
                   for lk, (m, c) in sorted((S.get('lv') or {}).items())}
    led['summary'] = {'window_days': GRADE_WINDOW, 'from': recent[0]['date'] if recent else None, 'platforms': summ,
                      'rule': '판정은 색칠 단계(lv 3 = 그 시각 콜 빈도 순위 1~12칸, 2 = 13~36, 1 = 37~80, 0 = 나머지, 칸 150m)별 이동 중 대기 — 단계가 높을수록 짧아야 꿀존이 맞음(2026-12-19~). 참고: in_move vs out_move (꿀존 1~3번 400m 안/밖, 이동 중 빈손 분 + 배달 가는 중(마지막 1건, 목적지 자리, '
                              '남은 시간 배수) 분 ÷ 그 사이 수락). in_carry·out_carry = 그중 배달 가는 중 몫. sim_days = 지난 기록을 '
                              '그날 06시로 되돌려 만든 꿀존으로 채점한 날(2026-12-19 다시 채점)'}
    return led


def honey_grade_main(a):
    d = Date.fromisoformat(a.date) if a.date else (datetime.now(KST) - timedelta(hours=6)).date() - timedelta(days=1)
    now = a.now or int(time.time() * 1000)
    srcs = []
    if a.data:
        srcs.append(({'kind': 'master', 'dir': a.data, 'stores': read_json(os.path.join(a.data, 'stores.json')) or []}, 'baemin'))
    if a.share:
        zc = read_json(a.zones) if a.zones else {}
        for rid in ((zc or {}).get('riders') or {}):
            if rid != 'master':
                srcs.append(({'kind': 'share', 'dir': a.share, 'rider': rid}, None))
    honey = read_json(a.honey_grade)
    if not honey:
        sys.exit('analyze.py: 채점할 꿀존 파일이 없어요: ' + a.honey_grade)
    # 그날 운행이 시작된 뒤에 만든 꿀존이면 그 사람의 그날은 '떴던 꿀존'이 아니라서 채점 안 함(사람별)
    try:
        gen = int(datetime.fromisoformat(honey.get('generated')).timestamp() * 1000)
    except Exception:
        gen = None
    day = honey_grade_day(srcs, d, honey, now, gen, Atlas(a.atlas))
    if not day:
        print(json.dumps({'date': d.isoformat(), 'skipped': '채점할 운행 없음(또는 모두 꿀존이 운행 시작 뒤에 만들어짐)',
                          'honey_generated': honey.get('generated')}, ensure_ascii=False))
        return
    led = (read_json(a.honey_ledger) if a.honey_ledger else None) or {'version': 1, 'days': []}
    led['days'] = [r for r in led['days'] if r.get('date') != d.isoformat()]
    led['days'].append({'date': d.isoformat(), 'honey_generated': honey.get('generated'), 'platforms': day})
    led['days'].sort(key=lambda r: r['date'])
    honey_ledger_summary(led)
    s2 = json.dumps(led, ensure_ascii=False, indent=1)
    if a.honey_ledger:
        open(a.honey_ledger, 'w', encoding='utf-8').write(s2)
    print(json.dumps({'date': d.isoformat(), 'day': day, 'summary': led['summary']}, ensure_ascii=False))


def honey_backfill_main(a):
    """지난 근무일 다시 채점 (2026-12-19 마스터): 근무일 D마다 D 06:00으로 되돌려 그 전날까지 기록만으로 꿀존을 만들고,
    그 꿀존으로 D를 채점해 성적표에 sim 표시로 넣음. 실제로 앱에 떴던 꿀존으로 매긴 날(sim 아님)은 덮지 않음."""
    d0 = Date.fromisoformat(a.honey_backfill)
    d1 = Date.fromisoformat(a.date) if a.date else (datetime.now(KST) - timedelta(hours=6)).date() - timedelta(days=1)
    atlas = Atlas(a.atlas)
    srcs = honey_srcs(a)
    now_real = a.now or int(time.time() * 1000)
    led = (read_json(a.honey_ledger) if a.honey_ledger else None) or {'version': 1, 'days': []}
    real = {r['date'] for r in led['days'] if not r.get('sim')}
    dd = d0
    while dd <= d1:
        if dd.isoformat() in real or not any(load_day(sx, dd) for sx, _ in srcs):
            dd += timedelta(days=1)
            continue
        at = datetime(dd.year, dd.month, dd.day, 6, 0, tzinfo=KST)
        now0 = int(at.timestamp() * 1000)
        honey = honey_compute(srcs, dd - timedelta(days=1), atlas, now0, a, at.isoformat(timespec='seconds'))
        day = honey_grade_day(srcs, dd, honey, now_real, now0, atlas) if honey['platforms'] else {}
        led['days'] = [r for r in led['days'] if r.get('date') != dd.isoformat()]
        if day:
            led['days'].append({'date': dd.isoformat(), 'honey_generated': honey['generated'], 'sim': True, 'platforms': day,
                                'sim_params': {pf: {'half': (m.get('params') or {}).get('half_life_days'),
                                                    'carry': (m.get('carry') or {}).get('factor'), 'picks': m.get('picks')}
                                               for pf, m in honey['platforms'].items()}})
        print(dd.isoformat(), 'ok' if day else 'skip(꿀존 없음/운행 없음)', file=sys.stderr)
        dd += timedelta(days=1)
    led['days'].sort(key=lambda r: r['date'])
    led['version'] = 2
    honey_ledger_summary(led)
    s2 = json.dumps(led, ensure_ascii=False, indent=1)
    if a.honey_ledger:
        open(a.honey_ledger, 'w', encoding='utf-8').write(s2)
    print(json.dumps(led['summary'], ensure_ascii=False))


def exp_main(a):
    atlas = Atlas(a.atlas)
    zp = a.zones or (os.path.join(a.data, 'config', 'zones.json') if a.data else None)
    zcfg = read_json(zp) if zp else None
    if not zcfg:
        sys.exit('analyze.py: --zones(zones.json)가 필요해요')
    if a.exp_init:
        start = Date.fromisoformat(a.date) if a.date else datetime.now(KST).date()
        hrs = tuple(int(x) for x in a.exp_hours.split('-')) if a.exp_hours else EXP_HOURS
        rid = [x for x in a.exp_riders.split(',') if x] if a.exp_riders else None
        out = exp_init(a.exp_init, a.exp_name or a.exp_init, start, a.data, a.share, zcfg, atlas,
                       hours=hrs, area=a.exp_area, riders=rid)
    else:
        exp = read_json(a.exp_report)
        if not exp:
            sys.exit('analyze.py: 실험 파일이 없어요: ' + a.exp_report)
        until = Date.fromisoformat(a.date) if a.date else (datetime.now(KST) - timedelta(hours=CUT_HOUR)).date() - timedelta(days=1)
        out = exp_report(exp, a.data, a.share, zcfg, atlas, until)
    txt = json.dumps(out, ensure_ascii=False, indent=1)
    if a.out:
        with open(a.out, 'w', encoding='utf-8') as f:
            f.write(txt)
    else:
        sys.stdout.write(txt + '\n')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--date', help='근무일 (실험 모드: --exp-init 시작일 / --exp-report 마지막 근무일)')
    ap.add_argument('--data', help='riderlog-data 폴더 (마스터)')
    ap.add_argument('--share', help='riderlog-share 폴더 (지인)')
    ap.add_argument('--rider')
    ap.add_argument('--platform', choices=['baemin', 'coupang'], help='OFFER가 없을 때 쓸 플랫폼')
    ap.add_argument('--atlas', default=os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                                    '..', 'app', 'src', 'main', 'assets', 'atlas', 'atlas.json'))
    ap.add_argument('--now', type=int, help='끝 안 난 운행의 기준 시각(ms). 기본은 지금')
    ap.add_argument('--out')
    ap.add_argument('--zones', help='권역 설정 zones.json (마스터는 기본 <data>/config/zones.json)')
    ap.add_argument('--master-stores', help='지인 분석에 쓸 마스터 stores.json (가게 위치 공유). 없으면 --zones 옆 riderlog-data에서 찾음')
    ap.add_argument('--pool-share', help='실질 시급 표에 합칠 riderlog-share 폴더 (zones.json riders의 지인)')
    ap.add_argument('--suggest', help='어제 브리핑이 남긴 제안 JSON (suggest/<전 근무일>.json) — 이 날 기록으로 판정')
    ap.add_argument('--exp-init', help='실험 퀘스트: 외곽 분류·목적지 후보를 만들 실험 id (--data·--share·--zones, --date = 시작일)')
    ap.add_argument('--exp-name', help='--exp-init 실험 이름')
    ap.add_argument('--exp-hours', help='--exp-init 시간대 "시작-끝" (기본 6-22, 자정 넘김 가능: 20-4)')
    ap.add_argument('--exp-area', help='--exp-init 외곽/안쪽을 나눌 동네 범위 권역 이름 (기본 = 배민 서초A)')
    ap.add_argument('--exp-riders', help='--exp-init 참여자 id를 쉼표로 (master 포함). 주면 zones.json 권역 대신 이 사람만')
    ap.add_argument('--honey', action='store_true', help='꿀존 모델: --data(마스터)·--share·--zones로 요일×시각별 꿀존 JSON (honey/honey.json)')
    ap.add_argument('--honey-half', type=float, default=HONEY_HALF, help='꿀존 최근 가중 반감기(일) — --honey-half-fixed일 때만 씀')
    ap.add_argument('--honey-half-fixed', action='store_true', help='꿀존 스스로 맞추기(최근 7일 채점) 끄고 --honey-half 그대로')
    ap.add_argument('--honey-grade', help='꿀존 성적표: 그날 떴던 honey.json 경로로 --date 근무일(기본 어제) 운행 채점 (--data·--share·--zones)')
    ap.add_argument('--honey-backfill', help='꿀존 성적표 다시 채점: 이 날짜부터 --date(기본 어제)까지, 날마다 그날 06시로 되돌린 꿀존으로 (--honey-ledger)')
    ap.add_argument('--honey-ledger', help='--honey-grade 결과를 쌓을 성적표 파일 (honey/grade.json, 같은 날은 덮어씀)')
    ap.add_argument('--exp-report', help='실험 퀘스트: exp/current.json 경로 → 시작일부터 --date까지 에피소드 집계')
    a = ap.parse_args()
    if a.honey_backfill:
        return honey_backfill_main(a)
    if a.honey_grade:
        return honey_grade_main(a)
    if a.honey:
        return honey_main(a)
    if a.exp_init or a.exp_report:
        return exp_main(a)
    if not a.date:
        ap.error('--date 가 필요해요')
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
    # 가게 위치 공유 (2026-12-11): 마스터는 --pool-share 지인들 가게, 지인은 마스터 stores.json(--master-stores, 없으면 --zones 옆 저장소)
    if src['kind'] == 'master':
        src['pool_share'] = [a.pool_share] if a.pool_share else []
    else:
        ms = a.master_stores or (os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(a.zones))), 'stores.json') if a.zones else None)
        src['pool_master'] = (read_json(ms) or []) if ms and os.path.exists(ms) else []
        # 시장 정보(데드엔드·대기 지도·실질 시급 표)는 누구 기록이든 합침 (2026-12-18 마스터): 지인 리포트에도 마스터 기록
        md = os.path.dirname(ms) if ms else None
        if md and os.path.isdir(os.path.join(md, 'days')):
            src['master_dir'] = md
    # 저장소를 못 받았을 때 "기록 없음"으로 오해하지 않게 폴더가 없으면 실패로 끝낸다
    base = os.path.join(a.data, 'days') if a.data else os.path.join(a.share, 'riders', a.rider)
    if not os.path.isdir(base):
        sys.exit('analyze.py: 폴더가 없어요: ' + base)
    day, data = analyze_day(src, d, atlas, now, hint)
    base = baseline(src, d, atlas, now, hint)
    bsum, same_b = base.pop('_bsum'), base.pop('_same')
    out = {'version': 14, 'who': who, 'generated': datetime.now(KST).isoformat(timespec='seconds'),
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
    if data is not None and data['points']:
        hist, hist_offers = leg_history(src, d, atlas, now, hint)
        rows = leg_rows(data, build_trips(data), atlas)
        out['legs'] = legs_report(rows, usual_legs(hist, day['platform']) if hist else None, data)
        tof = offer_decisions(data)
        out['legs']['by_building'] = building_report(rows, hist, tof, hist_offers)
        out['legs']['handoff_usual'] = _med(r['handoff_min'] for r in hist if not r['late']) if hist else None
        rj = [o for o in tof if o['decision'] == 'REJECT']
        out['legs']['rejects'] = {'n': len(rj), 'after_reject_med': _med(o['after_reject_min'] for o in rj),
                                  'list': [{'time': clock(o['ts']), 'store': o['store'], 'building': o['building'],
                                            'after_reject_min': o['after_reject_min']} for o in rj]}
    if data is not None and day['summary']['deliver']:
        out['earnings'] = earnings(src, d, data, day['summary'], day.get('missions'), day['platform'])
    zp = a.zones or (os.path.join(a.data, 'config', 'zones.json') if a.data else None)
    zcfg = read_json(zp) if zp else None
    if zcfg:
        pf = day.get('platform') or hint
        zr = zone_report(src, d, data, atlas, now, zcfg, who, pf)
        if zr:
            out['zone'] = zr
        zn = (zcfg.get('zones') or {}).get((zcfg.get('riders') or {}).get(who) or '')
        vrows = pooled_values(src, d, atlas, now, hint, zcfg, a.pool_share)
        out['values'] = value_table(vrows, zn)
        # 지사 콜지수는 그 지사 권역에서 배민을 탄 지인에게만 (쿠팡·다른 권역엔 안 맞는 숫자)
        if src['kind'] == 'share' and pf == 'baemin' and (zcfg.get('riders') or {}).get(who) == BRANCH_ZONE:
            src['branch_dir'] = src.get('master_dir')
        try:
            out['flow'] = flow_report(src, d, data, atlas, now, vrows,
                                      flow_others(src, zcfg, a.pool_share or (a.share if src['kind'] == 'share' else None), day.get('platform') or hint))
        except Exception as ex:   # 새 분석이 깨져도 나머지 브리핑은 나가게
            out['flow'] = {'error': str(ex)[:200]}
    # 배차 연구 (2026-12-08): 마스터는 기본, 지인은 --zones가 있을 때(권 내외 판정)
    try:
        zn2 = (zcfg.get('zones') or {}).get((zcfg.get('riders') or {}).get(who) or '') if zcfg else None
        out['dispatch'] = dispatch_report(src, d, data, atlas, now, zn2, out.get('values'), hint)
    except Exception as ex:   # 연구용 표가 실패해도 나머지 분석은 그대로
        out['dispatch'] = {'error': str(ex)[:200]}
    if data is not None and day['summary']['deliver']:
        out['income'] = income_breakdown(day['summary'], out.get('earnings'))   # 효율≠수익 (2026-12-26)
        try:
            out['flags'] = candidate_flags(out.get('flow'))                     # 이상 징후·가설 후보
        except Exception as ex:
            out['flags'] = {'error': str(ex)[:200]}
    if a.suggest:
        out['suggest_check'] = check_suggestion(read_json(a.suggest), data, atlas, now)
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
