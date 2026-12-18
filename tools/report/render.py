#!/usr/bin/env python3
"""지인 데일리 리포트 페이지 만들기 (템플릿화, 2026-12-04).

숫자·그래프는 analyze.py 결과(JSON)와 그날 기록에서 이 스크립트가 만들고,
예약 작업(Claude)은 문장만 text.json으로 쓴다. 페이지 모양은 template.html 하나.

사용:
  python3 tools/report/render.py --analysis A.json --day <share>/riders/<id>/days/D.json \
      --text T.json --out index.html

text.json (모든 문장은 일반 글자. **굵게** 만 쓸 수 있고, 나머지는 전부 이스케이프됨):
  {"key": "핵심 한 문장", "summary": "요약 문단",
   "hours":  {"h2": "...", "items": ["..."]},
   "zones":  {"h2": "...", "note": "..."},
   "trips":  {"h2": "...", "items": ["..."]},
   "idle":   {"h2": "...", "items": ["..."]},
   "dispatch": {"h2": "...", "items": ["..."]},                 # 선택: 콜이 온 상황별 표(자동)에 붙일 말
   "exp":    {"h2": "...", "items": ["..."], "note": "..."},     # 선택: 이번 주 실험(실험 퀘스트·공략집 변화, 2026-12-17)
   "extra":  [{"h2": "...", "items": ["..."], "note": "..."}],   # 선택: 그날 더 할 말
   "flow":   {"h2": "...", "items": ["..."]},                   # 콜 흐름(2026-12-18): 콜 간격 띠·2시간대 표(자동)에 붙일 말
   "gaps":   [{"h2": "...", "items": ["..."]}],                # 안 꽂힌 구간 해부(구간마다 왜·뜬 콜·그때 대안)
   "good":   {"h2": "...", "items": ["..."]},                  # 잘 꽂힌 구간
   "map":    {"h2": "...", "items": ["..."], "blocks": ["20-22", ...], "note": "..."},  # 콜사 대응표(자동 표의 시간대)
   "hide":   ["trips", "idle", "zones", "dispatch"],           # 선택: 옛 자동 섹션 숨기기
   "title":  "...",                                            # 선택: 머리 제목(기본 '마스터의 M월 D일 운행 리포트가 도착했어요')
   "verdict": [{"h2": "...", "items": ["..."], "note": "..."}],   # 선 결론: KPI 바로 아래(그날 분석, 형식 자유)
   "map" 에 "honey_h2"·"honey_note" — 꿀존 지도(자동, flow.honey) 제목·덧붙일 말
   "record": {"items": ["..." 또는 {"text": "...", "sub": ["..."]}], "question": "..."},
   "footer": "..."}
없는 섹션은 빠진다. 배달 기록이 없는 날(인식 안 됨)은 시간대 주행 그래프와 기록 참고만 나온다.
"""
import argparse, html, json, math, re
from datetime import date as Date
from pathlib import Path

HERE = Path(__file__).resolve().parent

# 권역 중심(가게 좌표를 가장 가까운 권역에 붙임, 1.3km 넘게 떨어지면 행정동 이름). 위치도용 대략 좌표.
ZONES = {
    '교대·서초역': (37.4925, 127.0145), '남부터미널': (37.4855, 127.0150), '강남역·뱅뱅': (37.4925, 127.0300),
    '양재 북쪽·서초구청': (37.4846, 127.0310), '도곡': (37.4843, 127.0430), '역삼역': (37.5005, 127.0360),
    '선릉·역삼2동': (37.5045, 127.0480), '대치': (37.4945, 127.0625), '논현·차병원': (37.5080, 127.0370),
    '신논현': (37.5045, 127.0250), '압구정·압구정로데오': (37.5255, 127.0350), '신사': (37.5165, 127.0200),
    '청담': (37.5215, 127.0520), '학동': (37.5145, 127.0315), '강남구청': (37.5172, 127.0413),
    '삼성역': (37.5089, 127.0631), '방배': (37.4815, 126.9975), '반포·고터': (37.5045, 127.0050),
    '개포': (37.4790, 127.0540),
}
NEAR_KM = 1.3
PLATFORM = {'baemin': ('배민 앱 기준', '콜 제안'), 'coupang': ('쿠팡 앱 기준', '주문 제안')}
WD = '월화수목금토일'


def km(a, b):
    dy = (a[0] - b[0]) * 111.0
    dx = (a[1] - b[1]) * 111.0 * math.cos(math.radians(a[0]))
    return math.hypot(dx, dy)


def mins(t):
    """'HH:MM[:SS]' → 근무일 기준 분(새벽 0~5시는 +24시간)."""
    if not t:
        return None
    p = [int(x) for x in t.split(':')]
    m = p[0] * 60 + p[1] + (p[2] if len(p) > 2 else 0) / 60
    return m + 1440 if p[0] < 6 else m


def hm(t):
    return t[:5] if t else ''


def fmt_won(n):
    return f'{round(n):,}원'


def man(n):
    """208000 → '20만 8천 원' 같은 말 대신 표 숫자는 쉼표로. KPI는 쉼표 원."""
    return fmt_won(n)


def rich(s):
    """일반 글자 → 이스케이프 후 **굵게**만 <b>로."""
    s = html.escape(str(s), quote=True)
    return re.sub(r'\*\*(.+?)\*\*', r'<b>\1</b>', s)


SENT_RE = re.compile(r'(?<=[요다죠]\.)\s+|(?<=[요다]\))\s+|(?<=[요다]!)\s+')


def sents(s):
    """문장마다 한 줄 (폰에서 읽기 쉽게, 2026-12-07)."""
    parts = [x for x in SENT_RE.split(str(s or '').strip()) if x.strip()]
    return ''.join(f'<span class="s">{rich(x)}</span>' for x in parts)


def card(s):
    """'**핵심** 나머지' → 제목 줄 + 문장별 본문. 굵은 머리가 없으면 본문만."""
    s = str(s or '').strip()
    m = re.match(r'^\*\*(.+?)\*\*\s*[:：·,]?\s*(.*)$', s, re.S)
    if m and m.group(2):
        rest = m.group(2)
        # '**18시(시급 3만 원)**는 …' 처럼 조사가 붙은 경우는 그대로 본문에 둠
        if re.match(r'^(은|는|이|가|을|를|도|의|에|에서|와|과|로|으로|이라|라|부터|까지|만)(?=[\s,.·)]|$)', rest):
            return f'<div class="cb">{sents(s)}</div>'
        return f'<div class="ch">{rich(m.group(1))}</div><div class="cb">{sents(rest)}</div>'
    return f'<div class="cb">{sents(s)}</div>'


def ul(items):
    out = []
    for it in items or []:
        if isinstance(it, dict):
            sub = ''.join(f'<li>{rich(x)}</li>' for x in it.get('sub', []))
            out.append(f'<li>{card(it.get("text", ""))}' + (f'<ul class="sub">{sub}</ul>' if sub else '') + '</li>')
        else:
            out.append(f'<li>{card(it)}</li>')
    return f'<ul class="cards">{"".join(out)}</ul>' if out else ''


def zone_of(lat, lng, fallback):
    if lat is None or lng is None:
        return fallback or '기타'
    best = min(ZONES.items(), key=lambda z: km((lat, lng), z[1]))
    return best[0] if km((lat, lng), best[1]) <= NEAR_KM else (fallback or best[0])


def build_data(a, day):
    plat = a.get('platform') or 'baemin'
    q = a.get('quality') or {}
    gaps = [(mins(g['from']), mins(g['to'])) for g in q.get('gaps', [])]

    # 시간대(1시간): slots30 합치기 + km_by_hour
    hours, order = {}, []
    for s in a.get('slots30', []):
        h = int(s['slot'][:2])
        if h not in hours:
            hours[h] = {'h': h, 'n': 0, 'won': 0, 'offers': 0, 'km': 0.0}
            order.append(h)
        hours[h]['n'] += s.get('deliver', 0)
        hours[h]['won'] += s.get('income', 0)
        hours[h]['offers'] += s.get('offers_screen', 0)
    for k in a.get('km_by_hour', []):
        h = int(k['hour'][:2])
        if h not in hours:
            hours[h] = {'h': h, 'n': 0, 'won': 0, 'offers': 0, 'km': 0.0}
            order.append(h)
        hours[h]['km'] = round(k['km'], 1)
    # 수입은 일한 시간(수락→완료)만큼 시간대에 나눈 값으로 (2026-12-07). 완료 시각 기준이면 앞 시간에 받은 건이 뒤 시간에 몰려 보임
    for mh in (a.get('market') or {}).get('hours', []):
        h = int(mh['hour'][:2])
        if h in hours:
            hours[h]['won'] = mh['income_alloc']
    order.sort(key=lambda h: h + 24 if h < 6 else h)
    hl = [hours[h] for h in order]
    for h in hl:
        h['km'] = round(h['km'], 1)
        if h['n'] == 0 and h['offers'] == 0 and h['km'] > 0:
            h['off'] = True  # 움직였는데 배달 화면 인식이 없음

    # 가게 좌표
    pos = {}
    for s in day.get('stores', []):
        if s.get('lat') is not None and s.get('lng') is not None:
            pos.setdefault(s.get('name'), (s['lat'], s['lng']))

    trips = [t for t in a.get('trips', []) if t.get('done')]
    zones, segs = {}, []
    for t in trips:
        if not t.get('store'):
            continue
        p = pos.get(t['store'])
        z = zone_of(p[0] if p else None, p[1] if p else None, t.get('pickup_dong'))
        zz = zones.setdefault(z, {'z': z, 'n': 0, 'won': 0})
        zz['n'] += 1
        zz['won'] += t.get('fare') or 0
        if t.get('deliver_min') is not None:
            segs.append({'s': t['store'], 't': hm(t.get('arrive') or t.get('pickup')),
                         'w': t.get('wait_min') or 0.0, 'r': t['deliver_min'], 'won': t.get('fare') or 0,
                         'z': z, '_k': mins(t.get('arrive') or t.get('pickup'))})
    segs.sort(key=lambda s: s['_k'] or 0)
    for s in segs:
        s.pop('_k')
    zl = sorted(zones.values(), key=lambda z: (-z['n'], -z['won']))
    used = {z['z'] for z in zl if z['z'] in ZONES}
    zonepos = {}
    for name, c in ZONES.items():
        if name in used or any(km(c, ZONES[u]) <= 1.6 for u in used):
            zonepos[name] = list(c)

    # 빈손 시간: 들고 있는 게 없을 때 완료 → 다음 가게 도착 (인식 꺼짐 구간·1시간 넘는 쉼은 뺌)
    # 가게 도착부터 완료까지는 '손에 든(또는 가게에서 기다리는) 주문이 있는' 시간. 수락만 해 둔 건은 빈손으로 본다
    held = [(mins(t.get('arrive') or t.get('pickup')), mins(t['deliver']))
            for t in trips if t.get('deliver') and (t.get('arrive') or t.get('pickup'))]
    # 다음 가게 접촉 = 다음 건의 가게 도착(없으면 픽업). 같은 가게 연속 픽업도 여기서 잡힘
    arrives = sorted(m for m in (mins(t.get('arrive') or t.get('pickup')) for t in trips) if m is not None)
    delivers = [m for m in (mins(t.get('deliver')) for t in trips) if m is not None]
    idle = []
    for t in sorted(trips, key=lambda t: mins(t.get('deliver')) or 0):
        d = mins(t.get('deliver'))
        if d is None or any(s is not None and e is not None and s <= d < e for s, e in held):
            continue
        nxt = next((x for x in arrives if x > d), None)
        if nxt is None:
            continue
        m = nxt - d
        if any(d < x < nxt for x in delivers):  # 그 사이에 다른 완료가 있으면 아직 들고 있던 것(픽업 인식 누락)
            continue
        if m < 1 or m > 60 or any(g0 is not None and g1 is not None and g0 < nxt and d < g1 for g0, g1 in gaps):
            continue
        idle.append({'t': hm(t['deliver']), 'm': round(m, 1), 'z': t.get('drop_dong') or ''})
    seen, uniq = set(), []
    for i in idle:  # 같은 시각 완료(묶음) 중복 제거
        if i['t'] not in seen:
            seen.add(i['t'])
            uniq.append(i)
    return {'hours': hl, 'zones': zl, 'zonepos': zonepos, 'segs': segs, 'idle': uniq,
            'offerWord': PLATFORM.get(plat, PLATFORM['baemin'])[1]}


def lapse_tbl(lp, e):
    """흘림 행 (2026-12-09 v113, 배민·새 앱 기록 날만): 상황별 흘림 수, 흘린 뒤 다음 콜까지·단가 vs 같은 상황에서 확인한 뒤"""
    if not lp or not lp.get('by_state'):
        return ''

    def sec(v):
        return '–' if v is None else (f'{v}초' if v < 60 else f'{v // 60}분 {v % 60}초')

    def won(v):
        return '–' if v is None else f'{v:,}원'
    a = lp.get('all') or {}
    est = f' (그중 {a["lapse_late"]}번은 거의 끝날 때 봐서 판단할 시간이 없었어요)' if a.get('lapse_late') else ''
    rows = ''.join(f"<tr><td>{e(r['k'])}</td><td>{e(r['lapse'])}</td><td>{sec(r['after_lapse_next_s_med'])}</td><td>{won(r['after_lapse_next_fare_avg'])}</td>"
                   f"<td>{sec(r['after_confirm_next_s_med'])}</td><td>{won(r['after_confirm_next_fare_avg'])}</td></tr>" for r in lp['by_state'])
    orders = f' 흘린 배너에 보인 건수를 합치면 {e(a["lapse_orders"])}건이에요.' if (a.get('lapse_orders') or 0) > (a.get('lapse') or 0) else ''
    return (f'<p class="lead">흘린 콜은 {e(a.get("lapse"))}번이에요{est}.{orders} 상황은 콜이 들어온 순간 기준이에요. 흘린 뒤 다음 콜이 오기까지와 그다음 콜 단가를, 같은 상황에서 콜을 확인한 뒤와 나란히 놓았어요.</p>'
            '<table><thead><tr><th>그때 상태</th><th>흘림</th><th>흘린 뒤 다음 콜까지</th><th>그 콜 단가</th><th>확인한 뒤 다음 콜까지</th><th>그 콜 단가</th></tr></thead>'
            f'<tbody>{rows}</tbody></table>')


def flow_strip(f, sh):
    """콜 간격 띠: 운행 시간축 위에 수락→다음 수락 구간. 안 꽂힌 구간은 주황(진하게), 나머지 회색."""
    gs = [g for g in f.get('gaps') or [] if g.get('from') and g.get('to')]
    if not gs:
        return ''
    t0 = min(mins(g['from']) for g in gs)
    t1 = max(mins(g['to']) for g in gs)
    if t1 <= t0:
        return ''
    W, H, L, R = 1000, 150, 14, 14
    step = 1 if t1 - t0 <= 480 else 2
    X = lambda m: L + (W - L - R) * (m - t0) / (t1 - t0)
    out = []
    h = math.ceil(t0 / 60)
    while h * 60 <= t1:
        x = X(h * 60)
        if h % step == 0:
            out.append(f'<line x1="{x:.1f}" x2="{x:.1f}" y1="14" y2="96" stroke="var(--grid)"/>'
                       f'<text x="{x:.1f}" y="128" text-anchor="middle" font-size="26" fill="var(--sub)">{h % 24}시</text>')
        h += 1
    for g in gs:
        a, b = mins(g['from']), mins(g['to'])
        over = g.get('over')
        col = 'var(--or)' if over else ('var(--grid)' if g.get('kind') in ('end', 'start') else 'var(--bar2)')
        tip = f"{hm(g['from'])}~{hm(g['to'])} · {g['min']:.0f}분" + (f" (기준 {g['thr_min']:.0f}분)" if g.get('thr_min') else '')
        out.append(f'<rect x="{X(a):.1f}" y="{18 if over else 36}" width="{max(X(b) - X(a) - 2, 2):.1f}" height="{74 if over else 38}" rx="4" fill="{col}">'
                   f'<title>{html.escape(tip)}</title></rect>')
    return (f'<div style="margin:14px 0 6px"><svg viewBox="0 0 {W} {H}" style="width:100%;height:auto;display:block" role="img" aria-label="콜 간격 띠">{"".join(out)}</svg></div>'
            '<div class="legend"><span><i style="background:var(--or)"></i>안 꽂힌 구간(그 시간대 평소 4번 중 1번보다 긺)</span>'
            '<span><i style="background:var(--bar2)"></i>수락→다음 수락</span></div>')


def flow_blocks(f):
    """2시간대별: 오늘 콜 간격 중앙값 vs 평소, 갈 만한 콜, 거른 콜(데드엔드·드문 곳·마트)"""
    by = {}
    for g in f.get('gaps') or []:
        if g.get('kind') == 'between':
            by.setdefault(g['block'], []).append(g['min'])
    oc = {}
    for x in f.get('offers_by_hour') or []:
        h = int(x['hour'][:2])
        k = '%02d-%02d' % (h // 2 * 2, h // 2 * 2 + 2)
        o = oc.setdefault(k, {})
        for kk, vv in x.items():
            if isinstance(vv, int):
                o[kk] = o.get(kk, 0) + vv
    keys = sorted(set(by) | set(oc), key=lambda k: (int(k[:2]) - 6) % 24)
    rows = ''
    for k in keys:
        v = sorted(by.get(k, []))
        med = v[len(v) // 2] if v else None
        th = (f.get('thr') or {}).get(k) or {}
        o = oc.get(k, {})
        junk = o.get('deadend', 0) + o.get('rare', 0) + o.get('mart', 0) + o.get('out_grid', 0)
        over = sum(1 for g in f.get('gaps') or [] if g.get('block') == k and g.get('over'))
        rows += (f'<tr><td>{k.replace("-", "~")}시</td><td>{"–" if med is None else f"{med:.0f}분"}</td>'
                 f'<td>{"–" if th.get("med") is None else f"{th["med"]:.0f}분"}</td><td>{over}번</td>'
                 f'<td>{o.get("good", 0)}개</td><td>{junk}개</td></tr>')
    return ('<div style="overflow-x:auto"><table><thead><tr><th>시간대</th><th>콜 간격<br>(오늘)</th><th>평소</th><th>안 꽂힘</th><th>갈 만한 콜</th>'
            '<th>거른 콜</th></tr></thead><tbody>' + rows + '</tbody></table></div>'
            '<p class="lead" style="font-size:13px">거른 콜 = 데드엔드행·거의 아무도 안 가는 곳·마트·격자 밖</p>')


def flow_gap_table(f):
    gs = sorted([g for g in f.get('gaps') or [] if g.get('over')], key=lambda g: -(g.get('excess_min') or 0))[:6]
    if not gs:
        return ''
    rows = ''
    for g in gs:
        alt = ((g.get('alternatives') or {}).get('nearby') or [])
        a1 = f"{alt[0]['dong']} {alt[0]['dist_km']}km · 평소 {alt[0]['exp_wait_min']:.0f}분" if alt else '–'
        rows += (f'<tr><td>{hm(g["from"])}~{hm(g["to"])}</td><td>{g["min"]:.0f}분<br><small>기준 {g["thr_min"]:.0f}</small></td>'
                 f'<td>{html.escape(g.get("empty_dong") or "들고 있던 중")}</td><td>{html.escape(a1)}</td></tr>')
    return ('<details><summary>안 꽂힌 구간 표로 보기</summary><table><thead><tr><th>시각</th><th>간격</th><th>빈손 시작</th><th>그때 대안 1순위</th></tr></thead><tbody>'
            + rows + '</tbody></table></details>')


def flow_map(f, blocks):
    wm = f.get('wait_map') or {}
    keys = blocks or sorted(wm, key=lambda k: (int(k[:2]) - 6) % 24)
    rows = ''
    for k in keys:
        v = [r for r in wm.get(k, []) if r.get('exp_wait_min') is not None and r.get('accepts', 0) >= 2]
        if not v:
            body = '<span style="color:var(--sub)">기록 거의 없음</span>'
        else:
            body = ' · '.join(f"<b>{html.escape(r['dong'])}</b> {r['exp_wait_min']:.0f}분<small style=\"color:var(--sub)\"> ({r['accepts']}번)</small>" for r in v[:3])
            slow = [r for r in v if r['exp_wait_min'] >= 10][-2:]
            if slow:
                body += '<br><small style="color:var(--sub)">오래 비는 곳: ' + ' · '.join(f"{html.escape(r['dong'])} {r['exp_wait_min']:.0f}분" for r in slow) + '</small>'
        rows += (f'<div style="display:grid;grid-template-columns:74px 1fr;gap:10px;padding:10px 0;border-top:1px solid var(--grid)">'
                 f'<b>{k.replace("-", "~")}시</b><div>{body}</div></div>')
    de = f.get('deadend') or {}
    chips = ' · '.join(f"<b>{html.escape(r['dong'])}</b> {r['empty_after_pct']}%<small> ({r['n']}번{'' if r['status'] == 'dead' else ', 경향'})</small>"
                       for r in de.get('dongs') or [] if r['status'] in ('dead', 'lean'))
    return (f'<div style="margin-top:8px">{rows}</div>'
            + f'<div class="note"><b>데드엔드</b> (내려 준 뒤 5분 넘게 빈 비율 20% 이상): {chips or "없음"}</div>')


# 꿀존 지도 (2026-12-18): 시간대별 픽업 가게 점 + 가장 몰린 곳(꿀존) 최대 3곳. 지도 타일 없이 동 경계(Atlas 격자)와 역 이름만.
STATIONS = {'강남역': (37.4979, 127.0276), '역삼역': (37.5007, 127.0365), '선릉역': (37.5045, 127.0490), '삼성역': (37.5089, 127.0631),
            '교대역': (37.4934, 127.0140), '서초역': (37.4918, 127.0076), '양재역': (37.4846, 127.0342), '한티역': (37.4962, 127.0529),
            '도곡역': (37.4909, 127.0554), '매봉역': (37.4870, 127.0468), '신논현역': (37.5046, 127.0253), '논현역': (37.5110, 127.0216),
            '학동역': (37.5143, 127.0317), '강남구청역': (37.5171, 127.0412), '압구정로데오역': (37.5274, 127.0405), '신사역': (37.5164, 127.0203),
            '고속터미널역': (37.5049, 127.0049), '남부터미널역': (37.4850, 127.0162), '대치역': (37.4945, 127.0634), '청담역': (37.5193, 127.0537),
            '방배역': (37.4815, 126.9975), '내방역': (37.4877, 126.9935), '양재시민의숲역': (37.4703, 127.0383)}
ATLAS = HERE.parent.parent / 'app' / 'src' / 'main' / 'assets' / 'atlas' / 'atlas.json'


def honey_map(f, blocks):
    hn = f.get('honey') or {}
    keys = [k for k in (blocks or sorted(hn, key=lambda k: (int(k[:2]) - 6) % 24)) if (hn.get(k) or {}).get('spots')]
    if not keys:
        return ''
    pts = [p for k in keys for p in hn[k]['pts']]
    la0, la1 = min(p[0] for p in pts), max(p[0] for p in pts)
    lo0, lo1 = min(p[1] for p in pts), max(p[1] for p in pts)
    # 너무 멀리 튄 점 때문에 지도가 작아지지 않게 5~95% 범위로
    sl, so = sorted(p[0] for p in pts), sorted(p[1] for p in pts)
    q = lambda v, r: v[min(len(v) - 1, max(0, int(len(v) * r)))]
    la0, la1, lo0, lo1 = q(sl, .03) - .006, q(sl, .97) + .006, q(so, .03) - .007, q(so, .97) + .007
    W = 1000
    kx = math.cos(math.radians((la0 + la1) / 2))
    H = int(W * (la1 - la0) / ((lo1 - lo0) * kx))
    X = lambda v: (v - lo0) / (lo1 - lo0) * W
    Y = lambda v: (la1 - v) / (la1 - la0) * H
    g = []
    try:
        A = json.loads(ATLAS.read_text(encoding='utf-8'))
        G, rows, cols = A['grid'], A['rows'], A['cols']
        lat0, lng0, dla, dln = A['lat0'], A['lng0'], A['dlat'], A['dlng']
        seg = []
        for r in range(rows):
            for c in range(cols):
                ch = G[r][c]
                la, ln = lat0 + r * dla, lng0 + c * dln
                if not (la0 - dla <= la <= la1 and lo0 - dln <= ln <= lo1):
                    continue
                if c + 1 < cols and G[r][c + 1] != ch:
                    seg.append(f'M{X(ln + dln):.0f} {Y(la):.0f}V{Y(la + dla):.0f}')
                if r + 1 < rows and G[r + 1][c] != ch:
                    seg.append(f'M{X(ln):.0f} {Y(la + dla):.0f}H{X(ln + dln):.0f}')
        g.append(f'<path d="{"".join(seg)}" stroke="var(--grid)" stroke-width="2" fill="none"/>')
        for d in A['dongs']:
            la, ln = d['center']
            if la0 < la < la1 and lo0 < ln < lo1:
                g.append(f'<text x="{X(ln):.0f}" y="{Y(la):.0f}" text-anchor="middle" font-size="27" fill="var(--sub)" opacity=".7">{html.escape(d["name"])}</text>')
    except Exception:
        pass
    for nm, (la, ln) in STATIONS.items():
        if la0 < la < la1 and lo0 < ln < lo1:
            g.append(f'<rect x="{X(ln) - 7:.0f}" y="{Y(la) - 7:.0f}" width="14" height="14" rx="3" fill="var(--ink)" opacity=".6"/>'
                     f'<text x="{X(ln) + 12:.0f}" y="{Y(la) + 9:.0f}" font-size="27" font-weight="800" fill="var(--ink)" opacity=".7">{nm.replace("역", "") if len(nm) > 5 else nm}</text>')
    r300 = 300 / 111000 / (la1 - la0) * H
    layers, legends, tabs = [], [], []
    for i, k in enumerate(keys):
        h = hn[k]
        el = [f'<circle cx="{X(p[1]):.0f}" cy="{Y(p[0]):.0f}" r="7" fill="var(--bar)" opacity=".4"/>' for p in h['pts']]
        lg = []
        for j, sp in enumerate(h['spots']):
            x, y = X(sp['lng']), Y(sp['lat'])
            el.append(f'<circle cx="{x:.0f}" cy="{y:.0f}" r="{r300:.0f}" fill="var(--or)" fill-opacity="{.32 - j * .08:.2f}" stroke="var(--or)" stroke-width="3"/>'
                      f'<circle cx="{x:.0f}" cy="{y:.0f}" r="26" fill="var(--or)" stroke="#fff" stroke-width="3"/><text x="{x:.0f}" y="{y + 11:.0f}" text-anchor="middle" font-size="32" font-weight="900" fill="#fff">{j + 1}</text>')
            st2 = sorted(STATIONS.items(), key=lambda kv: km(kv[1], (sp['lat'], sp['lng'])))[:2]
            d = km(st2[0][1], (sp['lat'], sp['lng']))
            where = f"{st2[0][0]} 근처" if d < 0.45 else f"{st2[0][0]}·{st2[1][0]} 사이"
            lg.append(f'<div class="strat-i"><b>{j + 1}. {html.escape(where)}</b> <small>({html.escape(sp.get("dong") or "")})</small> · 그 시간 픽업의 <b>{sp["pct"]}%</b> ({sp["n"]}건)'
                      f'<br><small style="color:var(--sub)">{html.escape(" · ".join(sp.get("stores") or []))}</small></div>')
        layers.append(f'<g class="hz" data-k="{k}" style="display:{"inline" if i == 0 else "none"}">{"".join(el)}</g>')
        legends.append(f'<div class="hzl" data-k="{k}" style="display:{"block" if i == 0 else "none"}">'
                       f'<div style="color:var(--sub);font-size:13px;margin:4px 0">{k.replace("-", "~")}시 · 픽업 {h["n"]}건 기준</div>{"".join(lg)}</div>')
        tabs.append(f'<button class="hzb" data-k="{k}" style="border:0;border-radius:99px;padding:7px 12px;font-weight:800;font-size:14px;'
                    f'background:{"var(--or)" if i == 0 else "var(--card)"};color:{"#fff" if i == 0 else "var(--ink)"}">{k.replace("-", "~")}시</button>')
    js = ("<script>(function(){var bs=document.querySelectorAll('.hzb');bs.forEach(function(b){b.addEventListener('click',function(){var k=b.dataset.k;"
          "document.querySelectorAll('.hz').forEach(function(g){g.style.display=g.dataset.k===k?'inline':'none'});"
          "document.querySelectorAll('.hzl').forEach(function(g){g.style.display=g.dataset.k===k?'block':'none'});"
          "bs.forEach(function(x){var on=x===b;x.style.background=on?'var(--or)':'var(--card)';x.style.color=on?'#fff':'var(--ink)'})})})})();</script>")
    return (f'<div style="display:flex;flex-wrap:wrap;gap:6px;margin:10px 0">{"".join(tabs)}</div>'
            f'<div style="background:var(--card);border-radius:14px;overflow:hidden"><svg viewBox="0 0 {W} {H}" style="width:100%;height:auto;display:block" role="img" aria-label="꿀존 지도">'
            f'{"".join(g)}{"".join(layers)}</svg></div>'
            f'<div style="margin-top:10px;display:grid;gap:8px">{"".join(legends)}</div>'
            '<p class="lead" style="font-size:13px;margin-top:8px">점 = 그 시간대에 받은 콜의 픽업 가게(Rider Log 사용자 60일 합산, 마트 제외). 주황 원 = 반경 300m에 가장 몰린 곳. 지도는 위치 관계만 보여 주는 약도예요(역 위치는 대략).</p>'
            + js)


def render(a, day, text):
    D = build_data(a, day)
    s = a.get('summary') or {}
    q = a.get('quality') or {}
    plat_label = PLATFORM.get(a.get('platform') or 'baemin', PLATFORM['baemin'])[0]
    d = Date.fromisoformat(a['date'])
    sh = a.get('shifts') or []
    span = ''
    if sh:
        st, en = sh[0]['start'], sh[-1].get('end') or ''
        span = f' · {hm(st)} ~ {"다음 날 " if en and int(en[:2]) < 6 else ""}{hm(en)} 운행'
    n = s.get('deliver', 0) or 0

    kp, tip = [], None
    if n:
        gap_min = sum(g['min'] for g in q.get('gaps', []))
        wage = f'시급'
        if gap_min >= 10 and s.get('work_h'):
            alt = s['income'] / max(s['work_h'] - gap_min / 60, 0.1)
            wage = f'시급 (인식 꺼짐 {round(gap_min)}분 빼면 {fmt_won(round(alt, -2))})'
        # 그날 번 돈 (2026-12-07 마스터 결정): 큰 숫자는 배달료 + 미션 + 건수 프로모션 합계, 아래 작게 나눠서 + 지급일.
        # 시급·건당·km당은 지금처럼 배달료만(미션·프로모션은 수~화 근무분을 다음 금요일에 따로 지급)
        E = a.get('earnings') or {}
        inc = s.get('income', 0)
        bonus = E.get('mission') or 0
        pr = E.get('promo') or {}
        pamt = pr.get('amount', 0) if pr.get('status') in ('earned', 'pending') else 0
        first = (fmt_won(inc), f'수입 ({plat_label})')
        # 건수 프로모션을 계산할 수 없는 날은 첫 칸 아래에 바로 안내(2026-12-07 마스터: 맨 아래에 묻히면 안 보임)
        tip = {'not_set': '건수 프로모션이 아직 설정돼 있지 않아요. 앱 **목표 탭 → 주간 프로모션**에서 설정해 주시면, 내일 리포트부터 프로모션까지 합쳐서 지급일과 함께 계산해 드려요.',
               'none_app': '건수 프로모션도 같이 계산해 드릴 수 있어요. 앱을 **최신 버전으로 업데이트**한 뒤 **목표 탭 → 주간 프로모션**에서 설정해 주세요. 그다음 리포트부터 프로모션까지 합쳐 드려요.'}.get(pr.get('status'))
        if bonus or pamt:
            parts = [f'배달 {fmt_won(inc)}'] + ([f'미션 {fmt_won(bonus)}'] if bonus else []) + \
                    ([f'프로모션 {fmt_won(pamt)}' + (' (주간 기준 달성 시)' if pr.get('status') == 'pending' else '')] if pamt else [])
            what = '·'.join(x for x, y in (('미션', bonus), ('프로모션', pamt)) if y)
            first = (fmt_won(E.get('total', inc + bonus)), f'번 돈 합계 ({plat_label})',
                     [' + '.join(parts) + (f' · {what} {E["payday_label"]} 지급 예정' if E.get('payday_label') else '')])
            wage = wage.replace('시급', '시급 (배달만)', 1)
        kp = [first,
              (f'{n}건', f'완료 · 건당 {fmt_won(s.get("avg_fare", 0))}'),
              (fmt_won(round(s.get('income_per_h', 0), -2)), wage),
              (f'{s.get("deliver_per_h", 0):.1f}건', '시간당 완료'),
              (f'{s.get("km", 0):.1f}km', f'주행 · km당 {fmt_won(s.get("income_per_km", 0))}')]
    else:
        wh = s.get('work_min', 0) or 0
        kp = [(f'{int(wh // 60)}시간 {int(wh % 60)}분', '운행 시간'), (f'{s.get("km", 0):.1f}km', '주행 거리')]
    notice = f'<div class="notice"><span class="ic">⚙️</span><div>{rich(tip)}</div></div>' if n and tip else ''
    kpis = ''.join(f'<div class="kpi"><div class="v">{x[0]}</div><div class="k">{html.escape(x[1])}</div>'
                   + ''.join(f'<div class="k sub">{html.escape(t)}</div>' for t in (x[2] if len(x) > 2 else [])) + '</div>' for x in kp)

    b = [f'''<header class="band hero"><div class="wrap">
  <div class="date">{d.year}년 {d.month}월 {d.day}일 {WD[d.weekday()]}요일{span}</div>
  <h1>{rich(text.get("title") or f"마스터의 {d.month}월 {d.day}일 운행 리포트가 도착했어요")}</h1>
  <p class="key">{rich(text.get("key", ""))}</p>
  <p class="sum">{sents(text.get("summary", ""))}</p>
  <div class="kpis">{kpis}</div>
  {notice}
</div></header>''']

    def sec(inner):
        b.append(f'<section class="band"><div class="wrap">{inner}</div></section>')

    # 선 결론 (2026-12-18 마스터): KPI 바로 아래, 그날 분석으로 자유롭게 — 잘한 판단·아쉬운 판단·개선할 것·좋은 습관
    for x in text.get('verdict') or []:
        sec(f'<h2>{rich(x.get("h2", ""))}</h2>{ul(x.get("items"))}' + (f'<div class="note">{rich(x["note"])}</div>' if x.get('note') else ''))
    if text.get('verdict'):
        b.append('<section class="band"><div class="wrap"><h2 style="font-size:17px;color:var(--sub)">👇 여기부터는 위 판단의 근거예요</h2></div></section>')

    fl = a.get('flow') or {}
    if fl and not fl.get('error') and (text.get('flow') or text.get('gaps')):
        t = text.get('flow') or {}
        sec(f'''<h2>{rich(t.get("h2", "⏱️ 콜 흐름"))}</h2>
  <p class="lead">콜 간격 = 수락부터 다음 수락까지(배달 가는 동안 새 콜이 안 꽂힌 시간·출근 직후·빈손 복귀 포함). 주황은 그 시간대 평소 4번 중 1번보다 길었던 구간이에요.</p>
  {flow_strip(fl, a.get("shifts"))}
  {ul(t.get("items"))}
  <details><summary>2시간대별로 보기</summary>{flow_blocks(fl)}</details>''')
        for x in text.get('gaps') or []:
            sec(f'<h2>{rich(x.get("h2", "🔍 안 꽂힌 구간"))}</h2>{ul(x.get("items"))}' + (f'<div class="note">{rich(x["note"])}</div>' if x.get('note') else ''))
        if text.get('gaps'):
            b[-1] = b[-1].replace('</div></section>', flow_gap_table(fl) + '</div></section>')
        x = text.get('good')
        if x:
            sec(f'<h2>{rich(x.get("h2", "✅ 잘 꽂힌 구간"))}</h2>{ul(x.get("items"))}')
        x = text.get('map')
        if x is not None:
            hm_ = honey_map(fl, x.get("blocks")) if x.get("honey_map") else ''   # 꿀존은 앱 지도 탭으로 옮김(2026-12-18), 필요할 때만
            if hm_:
                sec(f'<h2>{rich(x.get("honey_h2") or "🍯 시간대별 꿀존")}</h2><p class="lead">그 시간대에 콜(픽업 가게)이 가장 몰렸던 곳이에요. 시간대를 눌러 보세요.</p>{hm_}' +
                    (f'<div class="note">{rich(x["honey_note"])}</div>' if x.get('honey_note') else ''))
            sec(f'''<h2>{rich(x.get("h2", "🧭 콜사 대응표"))}</h2>
  <p class="lead">그 시간대에 그 동네에서 손이 비어 있을 때, 갈 만한 콜이 꽂히기까지 평소 몇 분 걸렸나예요(Rider Log 사용자 기록 합산, 괄호는 표본).</p>
  {flow_map(fl, x.get("blocks"))}{ul(x.get("items"))}''' + (f'<div class="note">{rich(x["note"])}</div>' if x.get('note') else ''))
    hide = set(text.get('hide') or [])

    t = text.get('hours') or {}
    lead = (f'시간대별 수입이에요(배달에 걸린 시간만큼 나눠서 셈). 막대 위 숫자는 그 시간에 완료한 건수예요. 막대에 손가락을 대면 {D["offerWord"]} 수와 주행 거리도 보여요.'
            if n else '시간대별 주행 거리예요. 배달 화면이 인식되지 않아 건수와 수입은 비어 있어요.')
    sec(f'''<h2>{rich(t.get("h2", "시간대별로 보면"))}</h2>
  <p class="lead">{rich(t.get("lead", lead))}</p>
  <div class="fig" id="hourFig"><svg id="hourSvg" role="img" aria-label="시간대별 막대 그래프"></svg></div>
  {ul(t.get("items"))}
  <details><summary>표로 보기</summary><table id="hourTbl"><thead><tr><th>시간</th><th>완료</th><th>수입</th><th>{D["offerWord"]}</th><th>주행</th></tr></thead><tbody></tbody></table></details>''')

    if D['zones'] and 'zones' not in hide:
        t = text.get('zones') or {}
        b.append(f'''<section class="band"><div class="wrap grid2">
  <div>
    <h2>{rich(t.get("h2", "권역별로 보면"))}</h2>
    <p class="lead">가게 위치로 나눈 권역이에요(추정). 동그라미 크기가 픽업 건수예요. 실제 지도가 아니라 위치 관계만 보여 드려요.</p>
    <div class="fig map" id="mapFig"><svg id="mapSvg" role="img" aria-label="권역별 픽업 건수 위치도"></svg></div>
  </div>
  <div>
    <h2 style="font-size:20px;margin-top:6px">권역별 픽업</h2>
    <div class="rows" id="zoneRows"></div>
    {f'<div class="note">{rich(t["note"])}</div>' if t.get("note") else ''}
  </div>
</div></section>''')

    if D['segs'] and 'trips' not in hide:
        t = text.get('trips') or {}
        avg = sum(x['r'] for x in D['segs']) / len(D['segs'])
        sec(f'''<h2>{rich(t.get("h2", "한 건 한 건"))}</h2>
  <p class="lead">건마다 가게 도착부터 전달까지 걸린 시간이에요. 픽업 → 전달 평균은 <b>{avg:.1f}분</b>이에요.</p>
  <div class="legend"><span><i style="background:var(--bar2)"></i>가게에서 기다린 시간</span><span><i style="background:var(--bar)"></i>픽업 → 전달</span></div>
  <div class="tl" id="tl"></div>
  {ul(t.get("items"))}''')

    if D['idle'] and 'idle' not in hide:
        t = text.get('idle') or {}
        avg = sum(x['m'] for x in D['idle']) / len(D['idle'])
        sec(f'''<h2>{rich(t.get("h2", f"빈손 시간은 평균 {avg:.1f}분"))}</h2>
  <p class="lead">배달을 다 끝내고 다음 가게에 도착하기까지 걸린 시간이에요(평균 {avg:.1f}분). 9분 이상인 구간을 진하게 표시했어요.</p>
  <div class="fig" id="idleFig" style="min-height:260px"><svg id="idleSvg" role="img" aria-label="빈손 시간 막대 그래프"></svg></div>
  {ul(t.get("items"))}''')

    # 배차 연구 표 (2026-12-08): 앱 1.0.111부터 콜 표시가 붙은 날, 표시 붙은 콜이 3건 이상이면 자동으로
    dsp = (a.get('dispatch') or {}).get('today') or {}
    if (dsp.get('tagged') or 0) >= 3 and dsp.get('by_state') and 'dispatch' not in hide:
        t = text.get('dispatch') or {}
        e = lambda v, suf='': '–' if v is None else html.escape(str(v)) + suf
        rows = ''.join(f"<tr><td>{e(r['k'])}</td><td>{e(r['n'])}</td><td>{e(r['accept_pct'], '%')}</td><td>{e(r['out_zone_pct'], '%')}</td>"
                       f"<td>{e(r['ready_pct'], '%')}</td><td>{e(r['bundle_pct'], '%')}</td></tr>" for r in dsp['by_state'])
        bn = dsp.get('banner') or {}
        sec(f'''<h2>{rich(t.get("h2", "콜이 온 상황별"))}</h2>
  <p class="lead">{D["offerWord"]}이 왔을 때 마스터가 어떤 상태였는지로 나눠 봤어요. 조리완료는 음식이 이미 다 돼 있던 콜(떠돌던 콜일 가능성), 권 밖은 수락률에 안 들어가는 콜이에요.
  알림 배너 {e(bn.get("notify"))}번 중 흘린 것 {e(bn.get("lapse"))}번, 열어 본 것 {e(bn.get("opened"))}번이에요.</p>
  <table><thead><tr><th>그때 상태</th><th>콜</th><th>수락</th><th>권 밖</th><th>조리완료</th><th>묶음</th></tr></thead><tbody>{rows}</tbody></table>
  {lapse_tbl(dsp.get("lapse"), e)}
  {ul(t.get("items"))}''')

    x = text.get('exp')
    if x and (x.get('items') or x.get('note')):
        sec(f'<h2>{rich(x.get("h2") or "🧪 이번 주 실험")}</h2>{ul(x.get("items"))}' + (f'<div class="note">{rich(x["note"])}</div>' if x.get('note') else ''))

    for x in text.get('extra') or []:
        sec(f'<h2>{rich(x.get("h2", ""))}</h2>{ul(x.get("items"))}' + (f'<div class="note">{rich(x["note"])}</div>' if x.get('note') else ''))

    # '내일 바로 써 볼 것'은 2026-12-18 마스터 결정으로 뺌(선 결론이 맨 위에 감)

    r = text.get('record') or {}
    if r.get('items') or r.get('question'):
        sec('<h2>기록 관련 참고</h2>' + ul(r.get('items')) +
            (f'<div class="note"><b>궁금한 것 하나:</b> {rich(r["question"])}</div>' if r.get('question') else ''))

    foot = text.get('footer') or 'Rider Log 기록 공유로 만든 리포트 · 권역은 가게 위치로 추정했어요.'
    b.append(f'<footer class="band foot"><div class="wrap">\n  {rich(foot)}\n</div></footer>')

    tpl = (HERE / 'template.html').read_text(encoding='utf-8')
    data = json.dumps(D, ensure_ascii=False).replace('</', '<\\/')
    return (tpl.replace('@@TITLE@@', f'{d.month}/{d.day} 운행 리포트')
               .replace('@@BODY@@', '\n\n'.join(b))
               .replace('@@DATA@@', data))


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument('--analysis', required=True)
    ap.add_argument('--day', required=True)
    ap.add_argument('--text', required=True)
    ap.add_argument('--out', required=True)
    o = ap.parse_args()
    a = json.loads(Path(o.analysis).read_text(encoding='utf-8'))
    day = json.loads(Path(o.day).read_text(encoding='utf-8'))
    text = json.loads(Path(o.text).read_text(encoding='utf-8'))
    Path(o.out).write_text(render(a, day, text), encoding='utf-8')
    print('만듦:', o.out)


if __name__ == '__main__':
    main()
