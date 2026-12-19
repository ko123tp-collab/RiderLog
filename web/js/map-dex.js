/* ================= 지도 (탐험 · 수익) ================= */
let ATLAS = null;
function atlas() { if (!ATLAS) ATLAS = JSON.parse(A.getAtlas()); return ATLAS; }
const BANDS = [['all', '전체'], ['lunch', '점심 11–14'], ['dinner', '저녁 17–21'], ['night', '밤 21–24'], ['late', '심야 0–6']];
const MIN_H = 3; // 머문 시간 3시간 미만 동네는 회색 (12/11, 예전엔 콜 5건)
function dongStatus(d, now) {
  if (!d.visited) return ['미탐험', 'b-na'];
  if (d.last && now - d.last > 30 * DAY) return ['활동 감소', 'b-na'];
  if (d.pct >= 100) return ['탐험 완료', 'b-hi'];
  if (d.bases > 0) return ['거점 확보', 'b-mid'];
  return d.pct >= 30 ? ['탐험 중', 'b-mid'] : ['발견', 'b-lo'];
}
// 머문 시급 (12/11): dwell[시간대] = [머문 ms, 배달료 합, 콜 수, 배달료 있는 콜 수, 최고 단가]
function bandVal(d, band) { const a = (d.dwell && d.dwell[band || 'all']) || [0, 0, 0, 0, 0]; return { ms: a[0], fare: a[1], n: a[2], fareN: a[3], max: a[4], h: a[0] / H, avg: a[3] ? a[1] / a[3] : null, hourly: a[0] > 0 ? a[1] / (a[0] / H) : null }; }
function hoursText(ms) { return (ms / H).toFixed(1) + '시간'; }
function metricOf(d, band, metric) { const b = bandVal(d, band); return metric === 'avg' ? b.avg : metric === 'n' ? b.n : b.hourly; }
function metricText(v, metric) { return v == null ? '-' : metric === 'n' ? num(v) + '건' : won(v); }
/* ---------- 지도: 꿀존 (2026-12-18) — 지도 탭 첫 화면. 지금 요일·시각의 꿀존, 거리까지 따진 추천(★) ---------- */
function honeyData() {
  try {
    const raw = JSON.parse((A.honeyJson && A.honeyJson()) || '{}'), ps = raw.platforms || {};
    const pf = ps.baemin ? 'baemin' : Object.keys(ps)[0];
    return pf ? { raw, pf, m: ps[pf] } : { raw };
  } catch (e) { return {}; }
}
function honeyKey(dow, h) { return dow + '-' + String(h).padStart(2, '0'); }
function honeyNow() { const d = new Date(); return { dow: (d.getDay() + 6) % 7, h: d.getHours() }; }
function honeyRank(spots, me) {
  // 가는 시간(직선×1.3, 시속 18km) + 평소 대기 → 가장 짧은 곳이 ★
  return spots.map((s, i) => {
    const dm = me && me.lat ? geoDist(me.lat, me.lng, s.lat, s.lng) : null;
    const go = dm == null ? null : dm * 1.3 / 300;   // 분 (300m/분)
    return Object.assign({}, s, { i, dm, go, cost: go == null ? s.wait : go + s.wait });
  });
}
function geoDist(a, b, c, d) { const R = 6371000, r = Math.PI / 180, x = Math.sin((c - a) * r / 2), y = Math.sin((d - b) * r / 2); return 2 * R * Math.asin(Math.sqrt(x * x + Math.cos(a * r) * Math.cos(c * r) * y * y)); }
const CONF = { high: '확신 높음', mid: '확신 중간', low: '확신 낮음' };
function renderHoney() {
  const H = honeyData(), now = honeyNow();
  if (st.honeyH == null) st.honeyH = now.h;
  const h0 = st.honeyH, dow = now.dow;
  let h = '<div class="chipsel" style="overflow-x:auto;white-space:nowrap">';
  for (let k = -2; k <= 6; k++) { const hh = (now.h + k + 24) % 24; h += '<button class="' + (hh === h0 ? 'on' : '') + '" onclick="st.honeyH=' + hh + ';render()">' + (k === 0 ? '지금 ' : '') + hh + '시</button>'; }
  h += '</div>';
  if (!H.m) {
    return h + '<div class="card"><b>🍯 꿀존을 아직 못 받았어요</b><div class="muted" style="margin-top:6px;font-size:13px">매일 오전 6시에 새로 계산해요. 인터넷이 연결되면 받아 와요.</div><button class="btn" style="margin-top:10px" onclick="A.playbookRefresh&&A.playbookRefresh();setTimeout(render,3000)">지금 받아 오기</button></div>';
  }
  const spots = (H.m.spots || {})[honeyKey(dow, h0)] || [];
  const me = myLoc(), R = honeyRank(spots, me);
  const best = R.length ? R.reduce((a, b) => (b.cost < a.cost ? b : a)) : null;
  const hg = H.m.heat || null;
  st.honeyDraw = { spots: R, best: best && best.i, me, heat: hg && hg.grid ? { grid: hg.grid, cells: (hg.slots || {})[honeyKey(dow, h0)] || [] } : null };
  h += '<div class="card" style="padding:10px"><div id="honeymap" style="height:52vh;border-radius:12px;display:grid;place-items:center;color:var(--sub);font-size:13px">지도 불러오는 중…</div></div>';
  if (!spots.length) h += '<div class="card muted">이 시각은 기록이 거의 없어 꿀존을 못 만들었어요.</div>';
  R.forEach(s => {
    const star = best && s.i === best.i;
    h += '<div class="card" style="padding:12px 14px;' + (star ? 'border:2px solid var(--or)' : '') + '" onclick="honeyFocus(' + s.i + ')"><div class="row between"><b>' + (star ? '★ ' : '') + (s.i + 1) + '. ' + esc(s.label) + '</b><span class="muted" style="font-size:12px">' + esc(s.dong || '') + '</span></div>' +
      '<div class="muted" style="font-size:13px;margin-top:4px">평소 다음 콜까지 <b style="color:var(--ink)">' + Math.round(s.wait) + '분</b>' + (s.dm != null ? ' · 여기서 ' + (s.dm / 1000).toFixed(1) + 'km(약 ' + Math.max(1, Math.round(s.go)) + '분)' : '') + ' · ' + CONF[s.conf] + '</div>' +
      (s.stores && s.stores.length ? '<div class="muted" style="font-size:12px;margin-top:3px">' + s.stores.map(esc).join(' · ') + '</div>' : '') + '</div>';
  });
  const hit = H.m.hit || {};
  h += '<div class="legend" style="margin:4px 4px 12px">' + (best ? '★ = 가는 시간까지 따져 가장 빨리 콜 받을 것 같은 곳. ' : '') + (hg && hg.grid ? '색 = 그 시각 콜이 빨리 꽂히는 범위(진할수록 빠름, 한 칸 약 150m). ' : '원 = 반경 약 400m. ') + '1~5번은 그 시각 반경 1km 안 가게들이 콜을 낼 기대값 순서예요(요일·시각·최근일수록·뒷콜 붙는 콜일수록 크게, 마트 제외, Rider Log 사용자 기록 합산).' +
    (hit.in_wait && hit.out_wait ? ' 최근 30일 꿀존 안에서 빈손이면 평균 ' + hit.in_wait + '분, 밖이면 ' + hit.out_wait + '분 만에 콜을 받았어요.' : '') +
    (H.raw.generated ? ' · ' + esc(H.raw.generated.slice(5, 16).replace('T', ' ')) + ' 계산' : '') + (H.raw.note ? '<br>' + esc(H.raw.note) : '') + '</div>';
  h += '<button class="btn" style="margin:0 4px 14px" onclick="A.playbookRefresh&&A.playbookRefresh();setTimeout(render,3000)">🔄 꿀존 새로 받기</button>';
  setTimeout(drawHoney, 0);
  return h;
}
let honeyMapObj = null;
function honeyFocus(i) { const s = (st.honeyDraw || {}).spots && st.honeyDraw.spots[i]; if (s && honeyMapObj) { honeyMapObj.setCenter(LL(s.lat, s.lng)); honeyMapObj.setZoom(15); } }
function drawHoney() {
  const box = document.getElementById('honeymap'), D = st.honeyDraw; if (!box || !D) return;
  loadNaver(() => {
    box.innerHTML = '';
    const c = D.spots.length ? D.spots[D.best != null ? D.best : 0] : { lat: 37.497, lng: 127.03 };
    const map = honeyMapObj = new naver.maps.Map(box, { center: LL(c.lat, c.lng), zoom: 14, scaleControl: false, mapDataControl: false });
    // 색칠 지도(2026-12-19): 칸(약 150m)마다 단계 3·2·1을 진하게→연하게. 옛 honey.json(heat 없음)은 원
    if (D.heat) {
      const g = D.heat.grid, OP = [0, 0.14, 0.26, 0.42];
      D.heat.cells.forEach(([r, c, lv]) => {
        const la = g[0] + r * g[2], ln = g[1] + c * g[3];
        new naver.maps.Rectangle({ map, bounds: new naver.maps.LatLngBounds(LL(la - g[2] / 2, ln - g[3] / 2), LL(la + g[2] / 2, ln + g[3] / 2)), strokeWeight: 0, fillColor: '#FF7A2A', fillOpacity: OP[lv] || 0 });
      });
    }
    D.spots.forEach(s => {
      const star = s.i === D.best, a = Math.max(0.12, s.rel / 100 * 0.35);
      if (!D.heat) new naver.maps.Circle({ map, center: LL(s.lat, s.lng), radius: 400, strokeColor: '#FF7A2A', strokeWeight: star ? 3 : 1.5, strokeOpacity: 0.9, fillColor: '#FF7A2A', fillOpacity: a });
      new naver.maps.Marker({ map, position: LL(s.lat, s.lng), icon: { content: '<div style="transform:translate(-50%,-50%);width:28px;height:28px;border-radius:50%;background:' + (star ? '#E8590C' : '#FF7A2A') + ';color:#fff;font:900 14px sans-serif;display:grid;place-items:center;border:2px solid #fff;box-shadow:0 1px 4px rgba(0,0,0,.3)">' + (star ? '★' : s.i + 1) + '</div>', anchor: new naver.maps.Point(0, 0) } });
    });
    if (D.me && D.me.lat) new naver.maps.Marker({ map, position: LL(D.me.lat, D.me.lng), icon: { content: '<div style="transform:translate(-50%,-50%);width:14px;height:14px;border-radius:50%;background:#2563EB;border:3px solid #fff;box-shadow:0 0 0 2px rgba(37,99,235,.35)"></div>', anchor: new naver.maps.Point(0, 0) } });
  }, why => mapFail(box, why));
}
function renderMap() {
  const v = st.mapView || 'honey';
  let h = '<div class="seg">' + [['honey', '🍯 꿀존'], ['explore', '탐험'], ['money', '수익'], ['route', '하루 동선']].map(m => '<button class="' + (v === m[0] ? 'on' : '') + '" onclick="st.mapView=\'' + m[0] + '\';render()">' + m[1] + '</button>').join('') + '</div>';
  if (v === 'route') return h + renderRoute();
  if (v === 'honey') return h + renderHoney();
  const R = JSON.parse(A.getRegions()); st.regions = R;
  if (v === 'money') {
    const band = st.mapBand || 'all', metric = st.mapMetric || 'hourly';
    h += '<div class="chipsel">' + BANDS.map(b => '<button class="' + (band === b[0] ? 'on' : '') + '" onclick="st.mapBand=\'' + b[0] + '\';render()">' + b[1] + '</button>').join('') + '</div>';
    h += '<div class="seg" style="margin-top:8px">' + [['hourly', '시간당 수익'], ['avg', '평균 단가'], ['n', '콜 수']].map(m => '<button class="' + (metric === m[0] ? 'on' : '') + '" onclick="st.mapMetric=\'' + m[0] + '\';render()">' + m[1] + '</button>').join('') + '</div>';
  }
  h += '<div class="card" style="padding:10px"><div id="atlasmap" style="height:56vh;border-radius:12px;display:grid;place-items:center;color:var(--sub);font-size:13px">지도 불러오는 중…</div><div id="atlassheet"></div>';
  h += v === 'money'
    ? '<div class="legend" style="margin-top:8px">색이 진할수록 그 동네에 머물며 돌 때 돈이 됐어요. 시간당 수익 = 그 동네(경계 밖 150m까지)에 머문 시간 동안 그 안에서 잡은 콜의 배달료(앱 금액) ÷ 머문 시간. 콜을 기다린 시간도 들어가고, 다른 동네에서 잡아 온 콜을 배달하는 시간은 빠져요. 머문 시간이 ' + MIN_H + '시간 안 되는 동네는 회색이에요.</div></div>'
    : '<div class="legend" style="margin-top:8px">안개가 걷힌 곳이 다녀간 곳이에요 (한 칸 약 150m). <b style="color:#FF7A2A">주황 테두리</b>는 5일 이상 다닌 거점, 흐린 칸은 30일 넘게 안 간 곳이에요.</div></div>';
  h += v === 'money' ? moneyList(R) : exploreList(R);
  setTimeout(drawAtlas, 0);
  return h;
}
/* ---------- 지도: 하루 동선 (시간대별 색) ---------- */
// 17시부터 한 시간씩: 파랑 → 초록 → 노랑 → 주황 → 빨강 → 분홍 → 보라 → 갈색 → 회색 → 검정 (낮 근무도 같은 순서로 돌아감)
const HOUR_COLORS = ['#1D4ED8', '#0891B2', '#059669', '#65A30D', '#CA8A04', '#EA580C', '#DC2626', '#DB2777', '#9333EA', '#92400E', '#64748B', '#0F172A'];
function hourColor(h) { return HOUR_COLORS[((h - 17) % 12 + 12) % 12]; }
function routeDay() {
  if (!st.routeDay) {
    // 오늘 기록이 없으면 가장 최근 근무일
    let d = workDate(Date.now());
    for (let i = 0; i < 14; i++) { const f = dayFrom(d); if (load(f, f + DAY).shifts.some(x => x.start < f + DAY && (x.end == null || x.end > f))) break; d = addDays(d, -1); }
    st.routeDay = d;
  }
  return st.routeDay;
}
function moveRouteDay(n) { const nd = addDays(routeDay(), n); if (dayFrom(nd) <= Date.now()) { st.routeDay = nd; render(); } }
function renderRoute() {
  const d = routeDay(), isToday = sameDay(d, workDate(Date.now()));
  let h = '<div class="datenav"><button onclick="moveRouteDay(-1)">◀</button><b>' + dLabel(d) + '</b><button onclick="moveRouteDay(1)" ' + (isToday ? 'disabled style="opacity:.3"' : '') + '>▶</button></div>';
  h += '<div class="card" style="padding:10px;position:relative"><div id="routemap" style="height:62vh;border-radius:12px;display:grid;place-items:center;color:var(--sub);font-size:13px">지도 불러오는 중…</div><div id="routelegend"></div></div>';
  h += '<button class="btn pri" style="width:100%;margin:0 0 10px" onclick="openReplay()">▶ 타임라인 재생</button>';
  h += '<div class="legend" style="margin:0 4px 12px">선 색이 그 시간대예요 (왼쪽 위 표를 누르면 접혀요). 점은 배달 완료 위치, 누르면 시간과 가게가 보여요. 5분 넘게 기록이 끊긴 곳은 선을 잇지 않아요.</div>';
  setTimeout(drawRoute, 0);
  return h;
}
function drawRoute() {
  const box = document.getElementById('routemap'), lg = document.getElementById('routelegend');
  if (!box) return;
  const d = routeDay(), f = dayFrom(d), t = f + DAY;
  const track = JSON.parse(A.getTrack(String(f), String(t)));
  const data = load(f, t);
  const dels = data.events.filter(e => e.type === 'DELIVER' && e.lat != null);
  if (!track.length && !dels.length) { box.textContent = '이날은 GPS 기록이 없어요'; return; }
  // 시간(시계 기준 1시간)별로 선을 나눔. 기록이 5분 넘게 끊기거나 2km 넘게 튀면 끊음
  const segs = [];
  let cur = null, last = null;
  for (const p of track) {
    const hr = new Date(p[0]).getHours();
    const brk = !last || p[0] - last[0] > 5 * 60000 || hav(last[1], last[2], p[1], p[2]) > 2000;
    if (!cur || cur.hr !== hr || brk) {
      cur = { hr, pts: [] };
      if (last && !brk) cur.pts.push(last); // 시간이 바뀔 때는 이어 그림
      segs.push(cur);
    }
    cur.pts.push(p); last = p;
  }
  const hours = [];
  for (const sg of segs) if (hours.indexOf(sg.hr) < 0) hours.push(sg.hr);
  for (const e of dels) { const hr = new Date(e.ts).getHours(); if (hours.indexOf(hr) < 0) hours.push(hr); }
  hours.sort((a, b) => ((a - 6 + 24) % 24) - ((b - 6 + 24) % 24));
  const cnt = {}; for (const e of dels) { const hr = new Date(e.ts).getHours(); cnt[hr] = (cnt[hr] || 0) + 1; }
  loadNaver(() => {
    box.innerHTML = '';
    const map = new naver.maps.Map(box, { zoom: 13, center: track.length ? LL(track[0][1], track[0][2]) : LL(dels[0].lat, dels[0].lng), scaleControl: false, mapDataControl: false });
    const bounds = new naver.maps.LatLngBounds();
    for (const sg of segs) {
      if (sg.pts.length < 2) continue;
      const path = sg.pts.map(p => LL(p[1], p[2]));
      new naver.maps.Polyline({ map, path, strokeColor: hourColor(sg.hr), strokeWeight: 5, strokeOpacity: .9, strokeLineCap: 'round', strokeLineJoin: 'round' });
      path.forEach(p => bounds.extend(p));
    }
    for (const e of dels) {
      const c = hourColor(new Date(e.ts).getHours());
      const m = new naver.maps.Marker({ map, position: LL(e.lat, e.lng), icon: { content: '<div style="width:12px;height:12px;border-radius:50%;background:' + c + ';border:2px solid #fff;box-shadow:0 1px 4px rgba(0,0,0,.4)"></div>', anchor: new naver.maps.Point(8, 8) } });
      const info = new naver.maps.InfoWindow({ content: '<div style="padding:8px 10px;font-size:13px;color:#111">' + clock(e.ts) + ' 배달 완료' + (storeName(data, e.store) ? '<br><b>' + esc(storeName(data, e.store)) + '</b>' : '') + (e.amount != null ? '<br>' + won(e.amount) : '') + '</div>', borderWidth: 0 });
      naver.maps.Event.addListener(m, 'click', () => info.getMap() ? info.close() : info.open(map, m));
      bounds.extend(LL(e.lat, e.lng));
    }
    map.fitBounds(bounds, { top: 40, right: 30, bottom: 30, left: 30 });
  }, why => mapFail(box, why));
  if (lg) {
    lg.innerHTML = '<div onclick="this.classList.toggle(\'fold\')" class="rlegend" style="position:absolute;top:18px;left:18px;z-index:5;background:rgba(255,255,255,.92);color:#111827;border-radius:10px;padding:7px 9px;font-size:11px;line-height:1.55;max-height:46vh;overflow:auto;box-shadow:0 2px 8px rgba(0,0,0,.3)">' +
      '<div style="font-weight:800;margin-bottom:2px">🕒 시간대</div><div class="rl-body">' +
      hours.map(hr => '<div style="display:flex;align-items:center;gap:6px;white-space:nowrap"><i style="display:inline-block;width:16px;height:4px;border-radius:2px;background:' + hourColor(hr) + '"></i>' + pad(hr) + '~' + pad((hr + 1) % 24) + '시' + (cnt[hr] ? ' <span style="opacity:.7">' + cnt[hr] + '건</span>' : '') + '</div>').join('') + '</div></div>';
  }
}
/* ---------- 지도: 타임라인 재생 + 영상 저장 (v130) ---------- */
// 그날 모든 운행을 하나로 이어 붙여(운행 사이·일시정지는 건너뜀) 1배속 = 약 1분에 다시 보여 줌.
// 카운터 N = buildTrips 건 전부(취소·회수·B마트 포함). 완료 건은 배달 완료 시각, 취소(픽업·완료 없음)는 마지막 기록 시각에 +1.
const RP_BASE = 60000, RP_GAP = 180000;
const RP_COL = { pick: ['#FFB020', '#1F2937'], drop: ['#22C7A9', '#fff'], recall: ['#8B5CF6', '#fff'], cancel: ['#9CA3AF', '#fff'] };
/** 운행 구간 (하루 안으로 자르고, 겹치면 합침) */
function rpSegs(shifts, from, to, now) {
  const a = (shifts || []).map(s => [Math.max(s.start, from), Math.min(s.end == null ? now : s.end, to)]).filter(x => x[1] > x[0]).sort((x, y) => x[0] - y[0]);
  const out = [];
  for (const x of a) { const l = out[out.length - 1]; if (l && x[0] <= l[1]) l[1] = Math.max(l[1], x[1]); else out.push([x[0], x[1]]); }
  return out;
}
/** 실제 시각 → 재생 시각(운행 시간만 더한 ms). 운행 밖 시각은 가까운 다음 운행 시작으로 */
function rpPlayOf(segs, ts) {
  let acc = 0;
  for (const s of segs) { if (ts < s[0]) return acc; if (ts <= s[1]) return acc + ts - s[0]; acc += s[1] - s[0]; }
  return acc;
}
function rpRealOf(segs, p) {
  let acc = 0;
  for (const s of segs) { const len = s[1] - s[0]; if (p <= acc + len) return s[0] + (p - acc); acc += len; }
  return segs.length ? segs[segs.length - 1][1] : 0;
}
/** 시각 오름차순 배열에서 v 이하인 마지막 칸 */
function rpLE(arr, v, f) { let lo = 0, hi = arr.length - 1, r = -1; while (lo <= hi) { const m = (lo + hi) >> 1; if (f(arr[m]) <= v) { r = m; lo = m + 1; } else hi = m - 1; } return r; }
/** GPS 정리: 운행 구간 안 점만, 혼자 튄 점(앞뒤로 시속 144km 넘게 뛰었다 돌아옴)은 버림, 3분 넘게 끊기면 선을 나눔, 누적 거리 */
function rpTrack(track, segs) {
  const inSeg = p => segs.some(s => p[0] >= s[0] - 60000 && p[0] <= s[1] + 60000);
  const raw = track.filter(inSeg);
  const sp = (a, b) => { const dt = (b[0] - a[0]) / 1000; return dt > 0 ? hav(a[1], a[2], b[1], b[2]) / dt : Infinity; };
  const ok = [];
  for (let i = 0; i < raw.length; i++) {
    const p = raw[i], a = ok[ok.length - 1], b = raw[i + 1];
    if (a && p[0] <= a[0]) continue;
    if (a && sp(a, p) > 40 && hav(a[1], a[2], p[1], p[2]) > 60 && p[0] - a[0] <= RP_GAP && (!b || sp(a, b) <= 40 || sp(p, b) > 40)) continue;
    ok.push(p);
  }
  // 누적 거리: 주행 거리(kmJson)처럼 20m 넘게 움직였을 때만, 끊기면 다시 시작
  let m = 0, anc = null, chunk = 0, minD = 8;
  const cum = ok.map((p, i) => {
    if (i && p[0] - ok[i - 1][0] > RP_GAP) { anc = null; chunk++; }
    if (!anc) anc = p; else { const d = hav(anc[1], anc[2], p[1], p[2]); if (d >= 20) { m += d; anc = p; } }
    return [m, chunk];
  });
  // 간략화: 앞에 남긴 점에서 minD 넘게 떨어진 점만 (긴 날은 기준을 키워 5천 점 안쪽으로)
  let pts;
  for (;;) {
    pts = []; let last = null, lc = -1;
    ok.forEach((p, i) => {
      const c = cum[i][1], end = i === ok.length - 1 || cum[i + 1][1] !== c;
      if (c !== lc || end || hav(last[1], last[2], p[1], p[2]) >= minD) { pts.push({ ts: p[0], lat: p[1], lng: p[2], m: cum[i][0], c }); last = p; lc = c; }
    });
    if (pts.length <= 5000 || minD > 200) break;
    minD *= 1.6;
  }
  return { pts, meters: m };
}
function rpNear(pts, ts) {
  if (!pts.length) return null;
  const i = rpLE(pts, ts, x => x.ts);
  const a = pts[Math.max(0, i)], b = pts[Math.min(pts.length - 1, i + 1)];
  return Math.abs(a.ts - ts) <= Math.abs(b.ts - ts) ? a : b;
}
/** 재생 계획: 순수 계산 (화면·지도 없이 시험 가능) */
function replayPlan(data, track, from, to, now) {
  now = now == null ? Date.now() : now;
  let segs = rpSegs(data.shifts, from, to, now);
  if (!segs.length) {
    // 운행 기록이 없는 옛날: 기록·GPS 처음~끝을 한 구간으로
    const ts = data.events.map(e => e.ts).concat(track.map(p => p[0])).filter(t => t >= from && t < to);
    if (ts.length) segs = [[Math.min(...ts), Math.max(...ts)]];
  }
  const total = segs.reduce((a, s) => a + s[1] - s[0], 0);
  const T = rpTrack(track, segs), pts = T.pts;
  const s = stats(data, from, to);
  const km = s.km > 0 ? s.km : T.meters / 1000;
  const scale = T.meters > 0 ? km / (T.meters / 1000) : 0;
  pts.forEach(p => { p.km = p.m / 1000 * scale; p.p = rpPlayOf(segs, p.ts); });
  const pos = (evs, ts) => {
    for (const e of evs) if (e && e.lat != null && e.lng != null) return { lat: e.lat, lng: e.lng, est: false };
    const p = rpNear(pts, ts); return p ? { lat: p.lat, lng: p.lng, est: true } : null;
  };
  const items = [];
  let no = 0;
  for (const t of buildTrips(data)) {
    const cancel = !t.pickup && !t.deliver;
    if (cancel && now - t.end < H) continue; // 아직 진행 중일 수 있음
    const notes = [t.accept, t.offer].map(e => (e && e.note) || '').join(' ');
    const it = { kind: /#회수/.test(notes) ? 'recall' : 'normal', bmart: /#B마트|B마트|비마트/.test(notes + ' ' + (t.store || '')), cancel, store: t.store || null };
    if (!cancel) it.no = ++no;
    const pk = t.pickup || t.arrive;
    if (pk) { const q = pos([t.pickup, t.arrive], pk.ts); if (q) it.pick = Object.assign({ ts: pk.ts, p: rpPlayOf(segs, pk.ts) }, q); }
    if (t.deliver) { const q = pos([t.deliver], t.deliver.ts); if (q) it.drop = Object.assign({ ts: t.deliver.ts, p: rpPlayOf(segs, t.deliver.ts) }, q); }
    if (cancel) { const q = pos([t.arrive, t.accept], t.end); if (q) it.cx = Object.assign({ ts: t.end, p: rpPlayOf(segs, t.end) }, q); }
    it.countTs = t.deliver ? t.deliver.ts : t.end;
    it.go = t.go; it.endTs = t.deliver ? t.deliver.ts : t.end; // 건 구도용 (v137)
    it.countP = rpPlayOf(segs, it.countTs);
    items.push(it);
  }
  const counts = items.map(x => x.countP).sort((a, b) => a - b);
  return { segs, total, first: segs.length ? segs[0][0] : null, last: segs.length ? segs[segs.length - 1][1] : null, pts, items, counts, N: items.length, km, warp: rpWarpOf(pts, total) };
}
/** 멈춘 시간 줄이기 (v133): 움직인 구간(초속 1.5m 넘게)은 그대로, 멈춘 구간·GPS가 빈 구간은 4%만 써서 화면이 끊김 없이 움직이게.
 *  숫자(건수·거리·경과 시간)는 그대로 실제 운행 시각(p) 기준이라, 멈춘 구간에서는 경과 시간이 빨리 넘어감 */
const RP_STILL = 0.04;
function rpWarpOf(pts, total) {
  if (!pts.length || !total) return null;
  const ps = [0], ws = [0];
  let w = 0, lastP = 0;
  for (let i = 0; i < pts.length; i++) {
    const q = pts[i]; if (q.p <= lastP) continue;
    const a = i ? pts[i - 1] : null;
    let move = false;
    if (a && a.c === q.c && q.ts > a.ts && a.p >= lastP - 1) move = hav(a.lat, a.lng, q.lat, q.lng) / ((q.ts - a.ts) / 1000) > 1.5;
    w += (q.p - lastP) * (move ? 1 : RP_STILL); ps.push(q.p); ws.push(w); lastP = q.p;
  }
  if (total > lastP) { w += (total - lastP) * RP_STILL; ps.push(total); ws.push(w); }
  return w > 0 ? { ps, ws: ws.map(x => x / w) } : null;
}
/** 재생 시각 p → 화면 진행 비율 f(0~1), 그 반대 */
function rpWarp(plan, p) {
  const W = plan.warp; if (!W) return plan.total ? Math.max(0, Math.min(1, p / plan.total)) : 0;
  const i = Math.max(0, Math.min(W.ps.length - 2, rpLE(W.ps, p, x => x)));
  const a = W.ps[i], b = W.ps[i + 1]; return Math.max(0, Math.min(1, W.ws[i] + (W.ws[i + 1] - W.ws[i]) * (b > a ? Math.max(0, Math.min(1, (p - a) / (b - a))) : 0)));
}
function rpUnwarp(plan, f) {
  const W = plan.warp; if (!W) return f * plan.total;
  const i = Math.max(0, Math.min(W.ws.length - 2, rpLE(W.ws, f, x => x)));
  const a = W.ws[i], b = W.ws[i + 1]; return W.ps[i] + (W.ps[i + 1] - W.ps[i]) * (b > a ? Math.max(0, Math.min(1, (f - a) / (b - a))) : 0);
}
/** 재생 시각 p 에서의 숫자: 건수·누적 거리·경과 시간 */
function rpAt(plan, p) {
  const n = rpLE(plan.counts, p, x => x) + 1;
  const i = rpLE(plan.pts, p, x => x.p);
  let km = 0;
  if (i >= 0) {
    const a = plan.pts[i], b = plan.pts[i + 1];
    km = a.km + (b && b.c === a.c && b.p > a.p ? (b.km - a.km) * Math.min(1, (p - a.p) / (b.p - a.p)) : 0);
  }
  if (p >= plan.total) km = plan.km;
  return { n, km, elapsed: Math.min(p, plan.total) };
}

/* 카메라 (v132, v137 건 기준): 배달 한 건씩 그 건이 다 보이게 구도를 잡고, 콜 없이 이동할 땐 동 단위로 따라감. 재생 화면과 영상이 같은 계산을 씀 */
const RP_ZMIN = 14, RP_ZMAX = 16, RP_OUTRO = 2800, RP_OUTRO_ALL = 1500;
// 건 구도 확대 범위: 짧은 건도 골목 수준(17)까진 안 들어가고, 먼 건도 구 전체(13) 밖으로는 안 빠짐. 콜 없이 이동할 땐 동 단위(15)
const RP_LEGMIN = 13, RP_LEGMAX = 16.5, RP_IDLEZ = 15;
function rpMpp(mpp15, z) { return mpp15 * Math.pow(2, 15 - z); }
/** 위경도 묶음이 화면(W×H css px, 위쪽 UI만큼 뺀 칸)에 들어가는 확대 단계(소수) */
function rpFitZoom(box, lat, W, H, mpp15) {
  const mx = Math.max(60, (box.e - box.w) * 111320 * Math.cos(lat * Math.PI / 180)), my = Math.max(60, (box.n - box.s) * 110540);
  return 15 + Math.min(Math.log2(mpp15 * W / mx), Math.log2(mpp15 * H / my));
}
function rpBox(list) {
  const b = { n: -90, s: 90, e: -180, w: 180 };
  for (const q of list) { if (q.lat > b.n) b.n = q.lat; if (q.lat < b.s) b.s = q.lat; if (q.lng > b.e) b.e = q.lng; if (q.lng < b.w) b.w = q.lng; }
  return b;
}
/** 화면 중심을 위쪽 UI(배너·건수 박스)만큼 내려서, 보이는 칸 가운데에 오게 */
const RP_TOPUI = 150;
function rpShift(lat, z, mpp15) { return lat + (RP_TOPUI / 2) * rpMpp(mpp15, z) / 110540; }
/** 카메라 길: 재생 시각 400칸마다 중심·확대. 확대 단계는 정수로 머물다 짧게 바뀜(바뀌는 순간만 소수) */
function rpCamTrack(plan, W, H, mpp15) {
  mpp15 = mpp15 || 156543.03 * Math.cos(37.5 * Math.PI / 180) / Math.pow(2, 15);
  const pts = plan.pts, all = pts.map(p => ({ lat: p.lat, lng: p.lng }));
  plan.items.forEach(it => ['pick', 'drop', 'cx'].forEach(k => { if (it[k]) all.push(it[k]); }));
  const availW = W * 0.8, availH = (H - RP_TOPUI) * 0.74;
  let over;
  if (all.length) {
    const b = rpBox(all), lat = (b.n + b.s) / 2;
    // 지도를 앱이 직접 그려서 소수 확대도 그대로 씀 (v134)
    const z = Math.max(10, Math.min(RP_ZMAX, rpFitZoom(b, lat, W * 0.88, (H - RP_TOPUI) * 0.82, mpp15)));
    over = { lat: rpShift(lat, z, mpp15), lng: (b.e + b.w) / 2, z };
  } else over = { lat: 37.497, lng: 127.027, z: 14 };
  const K = 800, S = [];
  if (!pts.length || !plan.total) return { over, S: [], mpp15, K };
  // 건 기준 구도 (v137): 배달 한 건(시작~배달 완료)의 경로·가게·전달지가 다 들어오게. 시간이 겹치는 건(묶음)은 하나로 묶음
  const legs = [];
  plan.items.filter(it => !it.cancel && it.go != null && it.endTs != null && it.endTs > it.go).sort((a, b) => a.go - b.go).forEach(it => {
    const l = legs[legs.length - 1];
    if (l && it.go < l.b) { l.b = Math.max(l.b, it.endTs); l.its.push(it); } else legs.push({ a: it.go, b: it.endTs, its: [it] });
  });
  legs.forEach(l => {
    const i0 = Math.max(0, rpLE(pts, l.a, x => x.ts)), i1 = Math.max(i0, rpLE(pts, l.b, x => x.ts));
    const list = pts.slice(i0, i1 + 1).map(q => ({ lat: q.lat, lng: q.lng }));
    l.its.forEach(it => ['pick', 'drop'].forEach(k => { if (it[k]) list.push(it[k]); }));
    const b = rpBox(list), lat = (b.n + b.s) / 2;
    l.z = Math.max(RP_LEGMIN, Math.min(RP_LEGMAX, rpFitZoom(b, lat, availW, availH, mpp15)));
    l.lat = lat; l.lng = (b.e + b.w) / 2;
  });
  for (let k = 0; k <= K; k++) {
    const p = rpUnwarp(plan, k / K), real = rpRealOf(plan.segs, p);
    const c = Math.max(0, rpLE(pts, real, x => x.ts)), cur = pts[c];
    const l = legs.find(x => real >= x.a && real <= x.b);
    if (l) S.push({ p, lat: l.lat, lng: l.lng, z: l.z, cl: cur.lat, cg: cur.lng, leg: 1 });
    else S.push({ p, lat: cur.lat, lng: cur.lng, z: RP_IDLEZ, cl: cur.lat, cg: cur.lng, leg: 0 }); // 콜 없이 이동: 동 단위로 따라감
  }
  // 건이 바뀔 때 약 0.5초(1%) 동안 부드럽게 옮겨 감: 상자 평균 두 번
  const box = (src, w) => src.map((_, k) => { let s = 0, n = 0; for (let j = k - w; j <= k + w; j++) { s += src[Math.max(0, Math.min(src.length - 1, j))]; n++; } return s / n; });
  for (const key of ['lat', 'lng', 'z']) { const v = box(box(S.map(s => s[key]), 2), 2); S.forEach((s, k) => { s[key] = v[k]; }); }
  // 따라가는 구간은 빨간 점이 화면 가장자리 밖으로 나가지 않게 중심을 당김, 위쪽 UI만큼 내림
  S.forEach(s => {
    if (!s.leg) { const m = rpMpp(mpp15, s.z), hx = W * 0.3 * m / (111320 * Math.cos(s.cl * Math.PI / 180)), hy = (H - RP_TOPUI) * 0.25 * m / 110540;
      s.lat = Math.max(s.cl - hy, Math.min(s.cl + hy, s.lat)); s.lng = Math.max(s.cg - hx, Math.min(s.cg + hx, s.lng)); }
    s.lat = rpShift(s.lat, s.z, mpp15);
  });
  return { over, S, mpp15, K };
}
/** 카메라: 화면 진행 비율 fr(0~1)에서 */
function rpCamAt(cam, fr) {
  const S = cam.S; if (!S.length) return cam.over;
  const f = Math.max(0, Math.min(cam.K, fr * cam.K)), k = Math.floor(f), r = f - k, a = S[k], b = S[Math.min(cam.K, k + 1)];
  return { lat: a.lat + (b.lat - a.lat) * r, lng: a.lng + (b.lng - a.lng) * r, z: a.z + (b.z - a.z) * r };
}
function rpEase(x) { x = Math.max(0, Math.min(1, x)); return x < 0.5 ? 2 * x * x : 1 - Math.pow(-2 * x + 2, 2) / 2; }
function rpMix(a, b, r) { return { lat: a.lat + (b.lat - a.lat) * r, lng: a.lng + (b.lng - a.lng) * r, z: a.z + (b.z - a.z) * r }; }
/** 영상 시간 t(ms) → 재생 시각 p와 카메라. 따라가기: 첫 위치에서 바로 재생(시작 연출은 v133에서 뺌) → 끝나면 0.8초 동안 전체로 빠짐 → 2초 멈춤.
 *  재생 구간은 멈춘 시간을 줄인 진행 비율(rpWarp)로 움직임 */
function rpTL(speed, view) { const f = view !== 'all'; return { I: 0, D: RP_BASE / speed, O: f ? RP_OUTRO : RP_OUTRO_ALL }; }
function rpFrameAt(plan, cam, speed, view, t) {
  const L = rpTL(speed, view), tot = L.I + L.D + L.O;
  t = Math.max(0, Math.min(tot, t));
  const follow = view !== 'all' && cam && cam.S.length;
  if (t < L.I + L.D) { const f = (t - L.I) / L.D; return { p: rpUnwarp(plan, f), f, cam: follow ? rpCamAt(cam, f) : cam && cam.over, phase: 'play' }; }
  const o = t - L.I - L.D;
  return { p: plan.total, f: 1, cam: follow ? rpMix(rpCamAt(cam, 1), cam.over, rpEase(o / 800)) : cam && cam.over, phase: 'outro' };
}

let RP = null;
function rpToast(msg) {
  let t = document.getElementById('rptoast');
  if (!t) { t = document.createElement('div'); t.id = 'rptoast'; document.body.appendChild(t); }
  t.textContent = msg; t.className = 'show';
  clearTimeout(t._h); t._h = setTimeout(() => { t.className = ''; }, 3000);
}
function rpSoundOn() { try { return localStorage.getItem('rpSound') !== '0'; } catch (e) { return true; } }
function rpViewPref() { try { return localStorage.getItem('rpView') === 'all' ? 'all' : 'follow'; } catch (e) { return 'follow'; } }
function rpEvents(plan) {
  const evs = [];
  plan.items.forEach(it => { if (it.pick) evs.push({ p: it.pick.p, k: 'pick', it }); if (it.drop) evs.push({ p: it.drop.p, k: 'drop', it }); if (it.cx) evs.push({ p: it.cx.p, k: 'cancel', it }); });
  evs.sort((a, b) => a.p - b.p || (a.k === 'drop' ? -1 : 1));
  return evs;
}
/** 재생 화면 HTML (재생 화면과 영상이 같은 모양) */
function rpBuild(d, plan, video) {
  const ov = document.createElement('div'); ov.id = 'rpwrap';
  if (video) ov.className = 'recmode';
  const tot = '<b class="amb">' + hm(plan.total) + '</b>';
  // 지도: V월드 배경지도 조각을 앱이 캔버스에 직접 그림 (v134). 배지·현재 위치는 그 위 층(#rplayer)
  ov.innerHTML = '<div id="rpmap"><canvas id="rpcv"></canvas><div id="rplayer"></div><div class="rpattr">국토교통부 V월드</div><div class="rpprep" id="rpprep" style="display:none"></div></div>' +
    '<div class="rptap" onclick="rpTap()"></div>' +
    '<div class="rpban">' + dLabel(d) + ' · ' + clock(plan.first) + ' ~ ' + clock(plan.last) + ' · ' + tot + '</div>' +
    '<div class="rpbox"><div class="rpbig" id="rpn">0/' + plan.N + '건</div><div class="rpsmall" id="rpsub">0km · 0분</div></div>' +
    (video ? '' :
      '<button class="rpplay" id="rpplay" onclick="rpToggle()" aria-label="재생"></button>' +
      '<button class="rpround rpclose" onclick="closeReplay()" aria-label="닫기">✕</button>' +
      '<div class="rpmenu" id="rpmenu"><div class="lbl">재생 속도</div><div class="rpseg" id="rpspd">' +
      [0.5, 1, 2].map(x => '<button data-s="' + x + '" onclick="rpSpeed(' + x + ')">' + (x === 1 ? '1배' : x) + '</button>').join('') + '</div>' +
      '<button class="it" id="rpvw" onclick="rpViewToggle()"></button>' +
      '<button class="it" id="rpmt" onclick="rpMapType()"></button>' +
      '<button class="it" id="rpsnd" onclick="rpSound()"></button>' +
      '<button class="it" onclick="rpRestart()">↺ 처음부터</button>' +
      '<button class="it rec" onclick="rpRecord()">● 영상 저장</button><div class="rplast" id="rplast"></div></div>' +
      '<div class="rpmk">🎬 영상 만드는 중이에요<br><small>다 되면 알림으로 알려 드려요. 그동안 다른 앱을 써도 돼요</small></div>' +
      '<button class="rpround rpfab" id="rpfab" onclick="rpMenu()" aria-label="메뉴"></button>' +
      '<div class="rpbar"><i id="rpbar"></i></div>');
  document.body.appendChild(ov);
  document.body.classList.add('rpopen');
}
function openReplay() {
  if (appInfo().share) {
    let S = {}; try { S = JSON.parse(A.getShare ? A.getShare() : '{}'); } catch (e) {}
    if (!(S.on && S.gps)) return rpToast('GPS 기록이 없어요');
  }
  const d = routeDay(), f = dayFrom(d), t = f + DAY;
  let plan;
  try { plan = replayPlan(load(f, t), JSON.parse(A.getTrack(String(f), String(t))), f, t, Date.now()); } catch (e) { return rpToast('재생을 준비하지 못했어요'); }
  if (!plan.total) return rpToast('이날은 운행 기록이 없어요');
  closeReplay();
  RP = { d, f, plan, t: 0, p: 0, speed: 1, view: rpViewPref(), mtype: rpTypePref(), playing: false, menu: false, sound: rpSoundOn(), cam: null, lastT: 0, ev: 0, marks: [], live: [], lines: [], ui: {}, evs: rpEvents(plan) };
  rpBuild(d, plan, false);
  rpUi();
  rpMap();
  RP.raf = requestAnimationFrame(rpTick);
}
function closeReplay() {
  if (!RP) return;
  cancelAnimationFrame(RP.raf);
  RP_Q.length = 0;
  const ov = document.getElementById('rpwrap'); if (ov) ov.remove();
  document.body.classList.remove('rpopen');
  RP = null;
}
function rpLen(R) { const L = rpTL(R.speed, R.view); return L.I + L.D + L.O; }
function rpUi() {
  const R = RP; if (!R) return;
  const ov = document.getElementById('rpwrap'); if (!ov) return;
  ov.classList.toggle('playing', R.playing);
  ov.classList.toggle('menuopen', !!R.menu);
  ov.classList.toggle('making', rpMaking);
  const ll = document.getElementById('rplast'); if (ll) { let t = ''; try { t = localStorage.getItem('rpLastVid') || ''; } catch (e) {} ll.textContent = t ? '지난 영상: ' + t : ''; }
  const pl = document.getElementById('rpplay'); if (pl) pl.innerHTML = R.t >= rpLen(R) && !R.playing ? '<b class="re">↺</b>' : '<b class="tri"></b>';
  const fb = document.getElementById('rpfab'); if (fb) fb.innerHTML = R.menu ? '✕' : '<span class="rpburger"><span></span><span></span><span></span></span>';
  document.querySelectorAll('#rpspd button').forEach(b => b.classList.toggle('on', +b.dataset.s === R.speed));
  const sn = document.getElementById('rpsnd'); if (sn) sn.textContent = R.sound ? '🔊 소리 켬' : '🔇 무음';
  const vw = document.getElementById('rpvw'); if (vw) vw.textContent = R.view === 'all' ? '🗺 전체 보기 켬' : '🗺 전체 보기 끔 (따라가기)';
  const mt = document.getElementById('rpmt'); if (mt) mt.textContent = '🎨 지도: ' + (RP_LAYERS[R.mtype] || RP_LAYERS.Base)[2];
}
function rpToggle() {
  const R = RP; if (!R) return;
  if (rpMaking) return rpToast('영상을 다 만든 뒤에 재생할 수 있어요');
  if (!R.playing && R.t >= rpLen(R)) rpReset();
  R.playing = !R.playing; R.lastT = 0; R.menu = false; rpUi();
}
/* 재생 중 화면을 톡: 일시정지 (지도는 재생 중 고정, 멈추면 움직일 수 있음) */
function rpTap() {
  const R = RP; if (!R) return;
  if (R.menu) { R.menu = false; rpUi(); return; }
  if (R.playing) { R.playing = false; rpUi(); }
}
function rpMenu() { if (!RP) return; RP.menu = !RP.menu; rpUi(); }
function rpRestart() { const R = RP; if (!R) return; if (rpMaking) return rpToast('영상을 다 만든 뒤에 재생할 수 있어요'); rpReset(); R.playing = true; R.lastT = 0; R.menu = false; rpUi(); }
/** 속도·보기를 바꿔도 지금 재생 위치(p)는 그대로 */
function rpRetime(R, fn) {
  const L0 = rpTL(R.speed, R.view), ph = R.t < L0.I ? 0 : R.t < L0.I + L0.D ? 1 : 2;
  fn();
  const L = rpTL(R.speed, R.view);
  R.t = ph === 0 ? Math.min(R.t, L.I) : ph === 1 ? L.I + rpWarp(R.plan, R.p) * L.D : L.I + L.D + Math.min(R.t - L0.I - L0.D, L.O);
}
function rpSpeed(x) { const R = RP; if (!R) return; rpRetime(R, () => { R.speed = x; }); rpUi(); }
function rpViewToggle() {
  const R = RP; if (!R) return;
  rpRetime(R, () => { R.view = R.view === 'all' ? 'follow' : 'all'; });
  try { localStorage.setItem('rpView', R.view); } catch (e) {}
  rpUi(); rpPrefetch(R); rpRedraw(true);
}
function rpMapType() {
  const R = RP; if (!R) return;
  const ks = Object.keys(RP_LAYERS); R.mtype = ks[(ks.indexOf(R.mtype) + 1) % ks.length];
  try { localStorage.setItem('rpMapType', R.mtype); } catch (e) {}
  rpUi(); rpPrefetch(R); rpRedraw(true);
}
function rpSound() { if (!RP) return; RP.sound = !RP.sound; try { localStorage.setItem('rpSound', RP.sound ? '1' : '0'); } catch (e) {} rpUi(); }
/* 화면 크기가 바뀌면 지도 크기·카메라를 다시 맞춤 */
function rpResize() {
  const R = RP; if (!R || !R.cv) return;
  rpCanvasSize(R);
  R.cam = rpCamTrack(R.plan, R.W, R.H);
  rpRedraw(true);
}
if (window.addEventListener) window.addEventListener('resize', () => { if (RP && !RP.video) setTimeout(rpResize, 120); });
function rpCue(k) {
  const R = RP; if (!R || !R.sound) return;
  if (R.video) { R.cues.push([Math.round(R.t), k]); return; }
  if (A.replayCue) try { A.replayCue(k); } catch (e) {}
}
function rpBadge(it, k, label) {
  const c = it.cancel ? RP_COL.cancel : it.kind === 'recall' ? RP_COL.recall : RP_COL[k];
  const txt = it.cancel ? '✕' : it.no + (label ? ' ' + (k === 'pick' ? '픽업' : '전달') : '');
  return '<div class="' + (label ? 'rpl' : 'rpb') + '" style="background:' + c[0] + ';color:' + c[1] + '">' + txt + (k === 'pick' && it.bmart ? '<i>B</i>' : '') + '</div>';
}
/* 지도 (v134): V월드 배경지도(WMTS) 조각을 받아 캔버스에 직접 그림.
 * 새 조각이 아직 없으면 한 단계 위(더 넓은) 조각을 늘려 그려서 빈 칸 깜빡임이 없음. 받은 조각은 앱이 켜져 있는 동안 메모리에만 둠.
 * 출처 표시(국토교통부 V월드)는 화면·영상 오른쪽 아래에 항상 */
const RP_KEY = '40F2B135-3BB0-443D-ADC0-895C5E62AD95';
// V월드 조각 주소의 지도 이름: 회색 = white (v135, gray는 없는 이름이라 오류가 났음)
const RP_LAYERS = { Base: ['Base', 'png', '일반', '#EEF0EA'], gray: ['white', 'png', '회색', '#E9ECEF'], midnight: ['midnight', 'png', '야간', '#1B2533'] };
// 기본은 일반 지도 (v136 마스터 결정, 회색은 메뉴에서)
function rpTypePref() { try { const t = localStorage.getItem('rpMapType'); return RP_LAYERS[t] ? t : 'Base'; } catch (e) { return 'Base'; } }
function rpTileUrl(type, z, x, y) { const L = RP_LAYERS[type] || RP_LAYERS.Base; return 'https://api.vworld.kr/req/wmts/1.0.0/' + RP_KEY + '/' + L[0] + '/' + z + '/' + y + '/' + x + '.' + L[1]; }
/** 위경도 → 웹 메르카토르 0~1 */
function rpMerc(lat, lng) { const s = Math.sin(Math.max(-85, Math.min(85, lat)) * Math.PI / 180); return [(lng + 180) / 360, 0.5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)]; }
/* 조각 저장소(메모리)와 받기 줄: 지금 화면에 필요한 조각이 먼저, 동시에 10개까지 */
const RP_TILES = new Map(), RP_Q = [];
let rpInFlight = 0;
function rpTileGet(type, z, x, y) { const t = RP_TILES.get(type + '/' + z + '/' + x + '/' + y); if (t) t.used = Date.now(); return t; }
function rpTileWant(type, z, x, y, urgent) {
  const k = type + '/' + z + '/' + x + '/' + y;
  let t = RP_TILES.get(k);
  if (t) { if (urgent && t.queued) { const i = RP_Q.indexOf(t); if (i > 0) { RP_Q.splice(i, 1); RP_Q.unshift(t); } } return t; }
  t = { k, type, z, x, y, ok: false, err: false, queued: true, used: Date.now(), img: null };
  RP_TILES.set(k, t);
  if (urgent) RP_Q.unshift(t); else RP_Q.push(t);
  rpPump();
  // 메모리: 2,000장 넘으면 오래 안 쓴 것부터 버림
  if (RP_TILES.size > 2000) { const arr = [...RP_TILES.values()].filter(v => !v.queued).sort((a, b) => a.used - b.used); for (let i = 0; i < 300 && i < arr.length; i++) RP_TILES.delete(arr[i].k); }
  return t;
}
function rpPump() {
  while (rpInFlight < 10 && RP_Q.length) {
    const t = RP_Q.shift(); t.queued = false; rpInFlight++;
    const img = new Image();
    const end = ok => { rpInFlight--; t.ok = ok; t.err = !ok; if (ok) t.img = img; const R = RP; if (R && R.pf && R.pf.keys && R.pf.keys.has(t.k)) R.pf.done++; rpPump(); if (R && !R.video && !R.playing) rpDraw(R); };
    img.onload = () => end(true); img.onerror = () => end(false);
    img.src = rpTileUrl(t.type, t.z, t.x, t.y);
  }
}
function rpCanvasSize(R) {
  const box = document.getElementById('rpmap'); if (!box || !R.cv) return;
  R.W = box.clientWidth || 400; R.H = box.clientHeight || 800; R.dpr = Math.min(3, window.devicePixelRatio || 1);
  R.cv.width = Math.round(R.W * R.dpr); R.cv.height = Math.round(R.H * R.dpr);
  R.cv.style.width = R.W + 'px'; R.cv.style.height = R.H + 'px';
}
function rpMap() {
  const R = RP; if (!R) return;
  const P = R.plan;
  R.cv = document.getElementById('rpcv'); R.cx = R.cv && R.cv.getContext ? R.cv.getContext('2d') : null;
  if (!R.cx) { R.cv = null; return; }
  R.layer = document.getElementById('rplayer');
  rpCanvasSize(R);
  P.wm = P.pts.map(q => rpMerc(q.lat, q.lng));
  R.cam = rpCamTrack(P, R.W, R.H);
  if (!P.pts.length && !P.items.some(it => it.pick || it.drop || it.cx)) { const m = document.createElement('div'); m.className = 'rpmsg float'; m.textContent = '이날은 GPS 기록이 없어요'; document.getElementById('rpmap').appendChild(m); }
  // 끊긴 구간마다 선 하나
  R.lines = []; let cur = null;
  P.pts.forEach((p, i) => { if (!cur || cur.c !== p.c) { cur = { c: p.c, i0: i, i1: i }; R.lines.push(cur); } cur.i1 = i; });
  R.cur = P.pts.length ? rpMark(R, P.pts[0], '<div class="rpc"></div>', 300) : null;
  if (!R.video) rpGestures(R);
  rpPrefetch(R);
  rpRedraw(true);
}
/** 지도 위 배지 (DOM): 그릴 때마다 화면 좌표로 옮김 */
function rpMark(R, q, html, z) {
  const el = document.createElement('div'); el.className = 'rpm'; el.style.zIndex = z; el.innerHTML = html;
  if (R.layer) R.layer.appendChild(el);
  const m = { el, w: rpMerc(q.lat, q.lng) };
  if (z < 300) R.marks.push(m);
  return m;
}
/** 화면 v(중심·확대)에서 보이는 조각 범위 */
function rpTilesFor(v, W, H) {
  const zt = Math.max(6, Math.min(19, Math.round(v.z))), n = Math.pow(2, zt), ws = 256 * Math.pow(2, v.z), c = rpMerc(v.lat, v.lng);
  return { zt, n, ws, c, x0: Math.floor((c[0] - W / 2 / ws) * n), x1: Math.floor((c[0] + W / 2 / ws) * n), y0: Math.floor((c[1] - H / 2 / ws) * n), y1: Math.floor((c[1] + H / 2 / ws) * n) };
}
/** 재생 화면을 열 때: 카메라가 지나갈 자리의 조각을 미리 받음 (진행률 표시) */
function rpPrefetch(R) {
  if (!R.cv) return;
  const views = R.view === 'all' || !R.cam.S.length ? [R.cam.over] : [R.cam.over].concat(R.cam.S.filter((_, k) => k % 2 === 0));
  const keys = new Set(), list = [];
  for (const v of views) {
    const T = rpTilesFor(v, R.W, R.H);
    for (let x = T.x0; x <= T.x1; x++) for (let y = T.y0; y <= T.y1; y++) {
      if (x < 0 || y < 0 || x >= T.n || y >= T.n) continue;
      const k = R.mtype + '/' + T.zt + '/' + x + '/' + y;
      if (!keys.has(k)) { keys.add(k); list.push([T.zt, x, y]); }
    }
  }
  R.pf = { keys, total: keys.size, done: 0 };
  for (const [z, x, y] of list) { const t = rpTileWant(R.mtype, z, x, y, false); if (t.ok || t.err) R.pf.done++; }
}
/** 멈춘 상태에서 손가락으로 지도 옮기기·두 손가락 확대 */
function rpGestures(R) {
  const el = R.cv, pts = new Map(); let base = null;
  const snap = () => { const a = [...pts.values()]; base = { v: Object.assign({}, R.vw), a: a.map(p => p.slice()), d: a.length > 1 ? Math.hypot(a[0][0] - a[1][0], a[0][1] - a[1][1]) : 0 }; };
  el.addEventListener('pointerdown', e => { if (R.playing) return; el.setPointerCapture(e.pointerId); pts.set(e.pointerId, [e.clientX, e.clientY]); snap(); });
  el.addEventListener('pointermove', e => {
    if (R.playing || !pts.has(e.pointerId) || !base || !R.vw) return;
    pts.set(e.pointerId, [e.clientX, e.clientY]);
    const a = [...pts.values()], v = Object.assign({}, base.v);
    if (a.length > 1 && base.d > 0) v.z = Math.max(10, Math.min(18, base.v.z + Math.log2(Math.hypot(a[0][0] - a[1][0], a[0][1] - a[1][1]) / base.d)));
    const ws = 256 * Math.pow(2, v.z), c = rpMerc(base.v.lat, base.v.lng);
    const nx = c[0] - (a[0][0] - base.a[0][0]) / ws, ny = c[1] - (a[0][1] - base.a[0][1]) / ws;
    const lat = Math.atan(Math.sinh(Math.PI * (1 - 2 * ny))) * 180 / Math.PI;
    R.vw = { lat, lng: nx * 360 - 180, z: v.z }; R.manual = true; rpDraw(R);
  });
  const up = e => { pts.delete(e.pointerId); if (pts.size) snap(); else base = null; };
  el.addEventListener('pointerup', up); el.addEventListener('pointercancel', up);
}
/** 한 장면 그리기: 지도 조각 → 지나온 경로 → 최근 구간 → 배지·현재 위치 자리 */
function rpDraw(R) {
  const ctx = R.cx, v = R.vw; if (!ctx || !v) return;
  const W = R.W, H = R.H, P = R.plan, L = RP_LAYERS[R.mtype] || RP_LAYERS.Base;
  ctx.setTransform(R.dpr, 0, 0, R.dpr, 0, 0);
  ctx.fillStyle = L[3]; ctx.fillRect(0, 0, W, H);
  const T = rpTilesFor(v, W, H), ts = T.ws / T.n;
  const px = w => [(w[0] - T.c[0]) * T.ws + W / 2, (w[1] - T.c[1]) * T.ws + H / 2];
  let need = 0;
  for (let x = T.x0; x <= T.x1; x++) for (let y = T.y0; y <= T.y1; y++) {
    if (x < 0 || y < 0 || x >= T.n || y >= T.n) continue;
    const sx = (x / T.n - T.c[0]) * T.ws + W / 2, sy = (y / T.n - T.c[1]) * T.ws + H / 2;
    const t = rpTileWant(R.mtype, T.zt, x, y, true);
    if (t.ok) { ctx.drawImage(t.img, sx, sy, ts + 0.5, ts + 0.5); continue; }
    if (!t.err) need++;
    // 아직 없으면 위 단계(더 넓은 조각)를 잘라 늘려 그림
    for (let d = 1; d <= 4; d++) {
      const pt = rpTileGet(R.mtype, T.zt - d, x >> d, y >> d);
      if (pt && pt.ok) { const k = 1 << d, s = 256 / k; ctx.drawImage(pt.img, (x - ((x >> d) << d)) * s, (y - ((y >> d) << d)) * s, s, s, sx, sy, ts + 0.5, ts + 0.5); break; }
    }
  }
  R.need = need;
  // 경로
  const pts = P.pts, wm = P.wm || [];
  const i = pts.length ? rpLE(pts, R.p, x => x.p) : -1;
  let tail = null;
  if (i >= 0) {
    const a = pts[i], b = pts[i + 1];
    if (b && b.c === a.c && b.p > a.p) { const f = Math.min(1, (R.p - a.p) / (b.p - a.p)); tail = [wm[i][0] + (wm[i + 1][0] - wm[i][0]) * f, wm[i][1] + (wm[i + 1][1] - wm[i][1]) * f]; }
    else tail = wm[i];
  }
  ctx.lineCap = 'round'; ctx.lineJoin = 'round';
  const stroke = (from, to, color, w) => {
    if (to < from) return;
    ctx.beginPath(); let q = px(wm[from]); ctx.moveTo(q[0], q[1]);
    for (let k = from + 1; k <= to; k++) { q = px(wm[k]); ctx.lineTo(q[0], q[1]); }
    if (to === i && tail) { q = px(tail); ctx.lineTo(q[0], q[1]); }
    ctx.strokeStyle = color; ctx.lineWidth = w; ctx.stroke();
  };
  if (i >= 0) {
    for (const Ln of R.lines) { if (i < Ln.i0) break; stroke(Ln.i0, Math.min(i, Ln.i1), '#3B82F6', 5); }
    const real = rpRealOf(P.segs, R.p), win = Math.max(3 * 60000, P.total / 60);
    let j0 = Math.max(0, rpLE(pts, real - win, x => x.ts) + 1);
    while (j0 < i && pts[j0].c !== pts[i].c) j0++;
    if (j0 <= i) stroke(j0, i, '#7DB4FF', 6);
  }
  // 배지·현재 위치
  const place = (m, w) => { const q = px(w); m.el.style.transform = 'translate(' + q[0].toFixed(1) + 'px,' + q[1].toFixed(1) + 'px)'; };
  for (const m of R.marks) place(m, m.w);
  if (!R.video) rpPrepUi(R);
  if (R.cur) { R.cur.el.style.display = i >= 0 ? '' : 'none'; if (i >= 0) place(R.cur, tail); }
}
/** 미리 받기 진행률 (다 받으면 숨김) */
function rpPrepUi(R) {
  const e = document.getElementById('rpprep'); if (!e || !R.pf) return;
  const pf = R.pf, left = pf.done < pf.total;
  const txt = left ? '지도 준비 중 ' + Math.floor(pf.done / Math.max(1, pf.total) * 100) + '%' : '';
  if (e.textContent !== txt) { e.textContent = txt; e.style.display = left ? '' : 'none'; }
}
function rpTick(ts) {
  const R = RP; if (!R) return;
  const dt = R.lastT ? Math.min(100, ts - R.lastT) : 0; R.lastT = ts;
  let ended = false;
  if (R.playing) { R.t = Math.min(rpLen(R), R.t + dt); if (R.t >= rpLen(R)) { R.playing = false; ended = true; } }
  rpRedraw(false);
  if (ended) rpUi();
  R.raf = requestAnimationFrame(rpTick);
}
/** 처음으로: 선·배지·라벨을 지도에서 떼어 내고 새로 그림 (v132: 빈 경로로 바꾸는 방식은 네이버 지도가 무시해서 옛 동선이 남았음) */
function rpReset() {
  const R = RP; if (!R) return;
  R.t = 0; R.p = 0; R.ev = 0; R.live = []; R.started = false; R.endCued = false;
  R.marks.forEach(m => m.el.remove()); R.marks = [];
  R.plan.items.forEach(it => { delete it._pick; delete it._drop; delete it._cancel; });
  R.manual = null; rpRedraw(true);
}
function rpRedraw(force) {
  const R = RP; if (!R) return;
  const P = R.plan, F = rpFrameAt(P, R.cam, R.speed, R.view, R.t);
  R.p = F.p;
  if (!R.started && R.t > 0) { R.started = true; rpCue('start'); }
  if (!R.endCued && F.phase === 'outro') { R.endCued = true; rpCue('end'); }
  const a = rpAt(P, R.p);
  const nT = a.n + '/' + P.N + '건', sT = kmf(a.km) + ' · ' + hm(a.elapsed);
  if (R.ui.n !== nT) { R.ui.n = nT; const e = document.getElementById('rpn'); if (e) e.textContent = nT; }
  if (R.ui.s !== sT) { R.ui.s = sT; const e = document.getElementById('rpsub'); if (e) e.textContent = sT; }
  const bar = document.getElementById('rpbar'); if (bar) bar.style.width = (R.t / rpLen(R) * 100).toFixed(1) + '%';
  // 픽업·전달·취소 배지 (지도가 없어도 소리·순서는 진행)
  while (R.ev < R.evs.length && R.evs[R.ev].p <= R.p && (F.phase !== 'intro')) {
    const x = R.evs[R.ev++], it = x.it, q = x.k === 'cancel' ? it.cx : it[x.k];
    rpCue(x.k);
    if (!R.cv) continue;
    const m = rpMark(R, q, rpBadge(it, x.k === 'cancel' ? 'pick' : x.k, x.k !== 'cancel'), 100 + R.marks.length);
    it['_' + x.k] = m;
    if (x.k !== 'cancel') R.live.push({ it, k: x.k, m, at: F.f });
    if (x.k === 'drop' && it._pick) it._pick.el.innerHTML = rpBadge(it, 'pick', false);
  }
  if (!R.cv) return;
  // 진행 중 라벨: 픽업은 전달 전까지, 전달은 잠깐(재생 길이의 3%)
  R.live = R.live.filter(L => {
    const off = L.k === 'pick' ? (!L.it.drop || L.it._drop != null) : F.f - L.at > 0.03;
    if (off) { if (!(L.k === 'pick' && L.it._drop)) L.m.el.innerHTML = rpBadge(L.it, L.k, false); return false; }
    return true;
  });
  // 카메라: 재생 중·영상·처음 그릴 때 (멈춘 뒤 손으로 옮긴 지도는 그대로 둠)
  if (R.playing) R.manual = null;
  if (R.video || R.playing || !R.manual) R.vw = F.cam;
  rpDraw(R);
}
/* 영상 저장 (v135): 장면별 계산(카메라·숫자·배지·경로 위치)은 여기서 한 번에 뽑고, 그리기·압축은 앱(Kotlin ReplayVideoService)이 직접 함.
 * 계산은 재생 화면과 같은 함수(rpFrameAt·rpAt·rpWarp)를 써서 화면과 영상이 같게 움직임 */
const RPV_W = 405, RPV_H = 720, RPV_FPS = 30;
function rpRecord() {
  const R = RP; if (!R) return;
  if (!A.replayVideo) return rpToast('이 버전에서는 영상 저장을 쓸 수 없어요');
  const sec = Math.round(rpLen(R) / 1000);
  if (!confirm('[영상 저장]\n\n' + R.speed + '배속 · ' + (R.view === 'all' ? '전체 보기' : '따라가기') + ' · ' + (R.sound ? '소리 있음' : '무음') + ' · 약 ' + sec + '초짜리 세로 영상을 만들어 갤러리에 저장해요.\n\n그동안 다른 앱을 써도 돼요. 다 되면 알림으로 알려 드려요.')) return;
  R.menu = false; rpUi();
  let sc; try { sc = JSON.stringify(rpvScript(R, RPV_FPS)); } catch (e) { return rpToast('영상을 준비하지 못했어요'); }
  const r = A.replayVideo(JSON.stringify({ date: key(R.d), sound: R.sound }), sc);
  // 영상 만드는 동안은 재생을 멈추고 지도 조각을 비워 메모리를 비켜 줌 (v137: 재생하면서 만들면 앱이 꺼졌음)
  if (r === 'ok') { rpMaking = true; R.playing = false; RP_Q.length = 0; RP_TILES.clear(); rpUi(); rpRedraw(true); }
  rpToast({ busy: '이미 영상을 만들고 있어요', space: '저장 공간이 부족해요 (300MB 이상 비워 주세요)', perm: '갤러리 저장 권한을 허용한 뒤 다시 눌러 주세요', fail: '영상 만들기를 시작하지 못했어요' }[r] || '영상 만드는 중이에요. 다 되면 알림으로 알려 드려요');
}
let rpMaking = false;
window.onReplayVideo = function (o) {
  if (!o) return;
  if (o.state === 'saved' || o.state === 'fail' || o.state === 'cancel') {
    rpMaking = false;
    // 걸린 시간 줄 "(총 n초 · …)"을 메뉴에 남겨 둠
    const m = o.state === 'saved' && /\((총 [^)]*)\)/.exec(o.msg || '');
    if (m) try { localStorage.setItem('rpLastVid', m[1]); } catch (e) {}
    if (RP) rpUi();
  }
  if (o.msg) rpToast(o.msg);
};
/** 영상 대본: 장면마다 카메라(메르카토르 x·y, 확대)·경로 끝(i, 끝 비율)·최근 구간 시작·숫자 글자, 배지 목록(나타나는 장면·라벨이 꺼지는 장면), 효과음 */
function rpvScript(R, fps) {
  const P = R.plan, cam = rpCamTrack(P, RPV_W, RPV_H), len = rpLen(R), n = Math.floor(len * fps / 1000) + 1;
  const pts = P.pts, wm = pts.map(q => rpMerc(q.lat, q.lng)), r6 = x => Math.round(x * 1e7) / 1e7;
  const fr = { cx: [], cy: [], z: [], i: [], tf: [], j0: [], n: [], s: [] }, marks = [], cues = [], live = [], pickOf = new Map();
  let ev = 0, endc = false;
  const evs = rpEvents(P);
  for (let k = 0; k < n; k++) {
    const t = k * 1000 / fps, F = rpFrameAt(P, cam, R.speed, R.view, t), p = F.p;
    if (k === 1) cues.push([Math.round(t), 'start']);
    if (!endc && F.phase === 'outro') { endc = true; cues.push([Math.round(t), 'end']); }
    while (ev < evs.length && evs[ev].p <= p) {
      const x = evs[ev++], it = x.it, q = x.k === 'cancel' ? it.cx : it[x.k];
      cues.push([Math.round(t), x.k]);
      const c = it.cancel ? RP_COL.cancel : it.kind === 'recall' ? RP_COL.recall : RP_COL[x.k === 'cancel' ? 'pick' : x.k];
      const w = rpMerc(q.lat, q.lng);
      const m = { x: r6(w[0]), y: r6(w[1]), t: it.cancel ? '✕' : String(it.no), l: x.k === 'drop' ? '전달' : '픽업', bg: c[0], fg: c[1], b: x.k === 'pick' && it.bmart ? 1 : 0, a: k, u: k };
      marks.push(m);
      if (x.k === 'pick') { if (it.drop) { m.u = -1; pickOf.set(it, m); } }
      if (x.k === 'drop') { const pm = pickOf.get(it); if (pm) pm.u = k; m.u = -1; live.push({ m, at: F.f }); }
    }
    for (let j = live.length - 1; j >= 0; j--) if (F.f - live[j].at > 0.03) { live[j].m.u = k; live.splice(j, 1); }
    const v = F.cam || cam.over, c = rpMerc(v.lat, v.lng);
    fr.cx.push(r6(c[0])); fr.cy.push(r6(c[1])); fr.z.push(Math.round(v.z * 1000) / 1000);
    const i = pts.length ? rpLE(pts, p, x => x.p) : -1;
    let tf = 0;
    if (i >= 0) { const a = pts[i], b = pts[i + 1]; if (b && b.c === a.c && b.p > a.p) tf = Math.round(Math.min(1, (p - a.p) / (b.p - a.p)) * 1000) / 1000; }
    let j0 = -1;
    if (i >= 0) { const real = rpRealOf(P.segs, p), win = Math.max(3 * 60000, P.total / 60); j0 = Math.max(0, rpLE(pts, real - win, x => x.ts) + 1); while (j0 < i && pts[j0].c !== pts[i].c) j0++; }
    fr.i.push(i); fr.tf.push(tf); fr.j0.push(j0);
    const a2 = rpAt(P, p); fr.n.push(a2.n + '/' + P.N + '건'); fr.s.push(kmf(a2.km) + ' · ' + hm(a2.elapsed));
  }
  const L = RP_LAYERS[R.mtype] || RP_LAYERS.Base;
  return {
    fps, w: RPV_W, h: RPV_H, frames: n, layer: L[0], ext: L[1], bgc: L[3], key: RP_KEY, attr: '국토교통부 V월드',
    banA: dLabel(R.d) + ' · ' + clock(P.first) + ' ~ ' + clock(P.last) + ' · ', banB: hm(P.total),
    pts: wm.map(w => [r6(w[0]), r6(w[1])]), c: pts.map(q => q.c), fr, marks, cues
  };
}
function exploreList(R) {
  const now = R.now, ds = R.dongs;
  const done = ds.filter(d => d.pct >= 100).length, vis = ds.reduce((a, d) => a + d.visited, 0), tot = ds.reduce((a, d) => a + d.cells, 0);
  let h = '<div class="card"><div class="grid">' + stat('탐험 완료', done + ' / ' + ds.length + '동') + stat('밝힌 칸', num(vis)) + stat('전체 대비', Math.round(vis / tot * 100) + '%') + '</div></div>';
  h += '<div class="card"><h2>가까운 목표</h2>';
  const near = ds.filter(d => d.pct < 100 && d.visited > 0).sort((a, b) => b.pct - a.pct).slice(0, 3);
  h += near.length ? near.map(d => dongRow(d, now)).join('') : '<div class="empty">운행하면서 동네를 밝혀 보세요</div>';
  return h + '<div class="muted" style="font-size:12px;margin-top:8px">동네별 전체 목록은 도감 → 지역에 있어요.</div></div>';
}
function dongRow(d, now) {
  const s = dongStatus(d, now);
  return '<div class="store" onclick="focusDong(' + d.i + ')"><div style="flex:1;min-width:0"><div class="row between"><b>' + esc(d.name) + '</b><span class="badge ' + s[1] + '">' + s[0] + '</span></div>' +
    '<div class="qbar"><i style="width:' + Math.min(100, d.pct).toFixed(0) + '%"></i></div><div class="muted" style="font-size:11px;margin-top:3px">' + Math.floor(d.pct) + '% · ' + d.visited + '칸' + (d.bases ? ' · 거점 ' + d.bases : '') + '</div></div></div>';
}
function moneyList(R) {
  const band = st.mapBand || 'all', metric = st.mapMetric || 'hourly';
  const rows = R.dongs.map(d => ({ d, b: bandVal(d, band), v: metricOf(d, band, metric) })).filter(x => x.b.ms > 0);
  rows.sort((a, b) => (b.b.h >= MIN_H) - (a.b.h >= MIN_H) || (b.v || 0) - (a.v || 0));
  let h = '<div class="card"><h2>동네 순위 · ' + BANDS.find(b => b[0] === band)[1] + '</h2>';
  if (!rows.length) h += '<div class="empty">이 시간대 배달 기록이 아직 없어요</div>';
  h += '<table><tr><th>동네</th><th>머문 시간</th><th>콜</th><th>시간당</th></tr>';
  for (const x of rows) {
    const low = x.b.h < MIN_H;
    h += '<tr class="click' + (low ? ' lown' : '') + '" onclick="focusDong(' + x.d.i + ')"><td>' + esc(x.d.name) + '</td><td>' + hoursText(x.b.ms) + '</td><td>' + x.b.n + '</td><td>' + (x.b.hourly ? num(x.b.hourly) : '-') + '</td></tr>';
  }
  return h + '</table><div class="muted" style="font-size:12px;margin-top:8px">회색 줄은 머문 시간이 ' + MIN_H + '시간이 안 돼서 아직 믿기 어려운 동네예요. 경계에서 돈 시간은 양쪽 동네에 다 들어가요.</div></div>';
}
let atlasMap = null, atlasInfo = null;
function cellBounds(a, cell) { const r = Math.floor(cell / a.cols), c = cell % a.cols; return [a.lat0 + r * a.dlat, a.lng0 + c * a.dlng]; }
function fogUrl(a, M) {
  const S = 6, cv = document.createElement('canvas'); cv.width = a.cols * S; cv.height = a.rows * S;
  const g = cv.getContext('2d'), vis = {};
  M.cells.forEach(x => { vis[x[0]] = x; });
  for (let r = 0; r < a.rows; r++) for (let c = 0; c < a.cols; c++) {
    const inside = a.grid[r][c] !== '.', x = vis[r * a.cols + c], y = (a.rows - 1 - r) * S;
    if (x) {
      const stale = M.now - x[2] > 30 * DAY;
      if (stale) { g.fillStyle = 'rgba(15,20,30,.28)'; g.fillRect(c * S, y, S, S); }
      if (x[1] >= 5) { g.strokeStyle = 'rgba(255,122,42,.9)'; g.lineWidth = 1; g.strokeRect(c * S + .5, y + .5, S - 1, S - 1); }
      continue;
    }
    g.fillStyle = inside ? 'rgba(15,20,30,.62)' : 'rgba(15,20,30,.38)'; g.fillRect(c * S, y, S, S);
  }
  return cv.toDataURL();
}
function heatColor(t) { // 0..1 → 연한 주황 → 진한 빨강
  const a = [255, 214, 170], b = [220, 38, 38], m = x => Math.round(a[x] + (b[x] - a[x]) * t);
  return 'rgb(' + m(0) + ',' + m(1) + ',' + m(2) + ')';
}
function drawAtlas() {
  const box = document.getElementById('atlasmap'); if (!box) return;
  const a = atlas(), R = st.regions, money = (st.mapView || 'explore') === 'money';
  loadNaver(() => {
    box.innerHTML = '';
    const center = atlasMap ? atlasMap.getCenter() : LL(37.49, 127.04), zoom = atlasMap ? atlasMap.getZoom() : 12;
    const map = atlasMap = new naver.maps.Map(box, { center, zoom, scaleControl: false, mapDataControl: false });
    const bounds = new naver.maps.LatLngBounds(LL(a.lat0, a.lng0), LL(a.lat0 + a.rows * a.dlat, a.lng0 + a.cols * a.dlng));
    if (!money) {
      new naver.maps.GroundOverlay(fogUrl(a, JSON.parse(A.getMap())), bounds, { map, opacity: 1, clickable: false });
    }
    const band = st.mapBand || 'all', metric = st.mapMetric || 'hourly';
    const vals = R.dongs.map(d => bandVal(d, band).h >= MIN_H ? metricOf(d, band, metric) : null).filter(v => v != null);
    const lo = Math.min.apply(null, vals), hi = Math.max.apply(null, vals);
    a.dongs.forEach((dg, i) => {
      const d = R.dongs[i], paths = dg.polys.map(p => p.map(q => LL(q[0], q[1])));
      let fill = 'transparent', op = 0;
      if (money) {
        const bv = bandVal(d, band), v = metricOf(d, band, metric);
        if (bv.h >= MIN_H && v != null) { fill = heatColor(hi > lo ? (v - lo) / (hi - lo) : 1); op = 0.55; } else { fill = '#94A3B8'; op = bv.ms ? 0.25 : 0.08; }
      }
      const pg = new naver.maps.Polygon({ map, paths, strokeColor: money ? '#ffffff' : '#FF7A2A', strokeOpacity: money ? 0.9 : 0.55, strokeWeight: money ? 1.5 : 1, fillColor: fill, fillOpacity: op, clickable: true });
      naver.maps.Event.addListener(pg, 'click', () => showDong(i));
      if (money && bandVal(d, band).h >= MIN_H) {
        new naver.maps.Marker({ map, position: LL(dg.center[0], dg.center[1]), clickable: false, icon: { content: '<div style="transform:translate(-50%,-50%);font:800 11px sans-serif;color:#111;text-shadow:0 0 3px #fff,0 0 3px #fff;white-space:nowrap;text-align:center">' + esc(dg.name.replace(/동$/, '')) + '<br>' + esc(metricText(metricOf(d, band, metric), metric).replace('원', '')) + '</div>', anchor: new naver.maps.Point(0, 0) } });
      }
    });
    if (st.focusDong != null) { const dg = a.dongs[st.focusDong]; map.setCenter(LL(dg.center[0], dg.center[1])); map.setZoom(14); showDong(st.focusDong); st.focusDong = null; }
  }, why => mapFail(box, why));
}
function showDong(i) {
  const band = st.mapBand || 'all', d = st.regions.dongs[i], s = dongStatus(d, st.regions.now), b = bandVal(d, band);
  const el = document.getElementById('atlassheet'); if (!el) return;
  el.innerHTML = '<div style="padding:12px 2px 2px"><div class="row between"><b style="font-size:16px">' + esc(d.gu) + ' ' + esc(d.name) + '</b><span class="badge ' + s[1] + '">' + s[0] + '</span></div>' +
    '<div class="grid" style="margin-top:10px">' + stat('탐험', Math.floor(d.pct) + '%', d.visited + '/' + d.cells + '칸') + stat('머문 시간', hoursText(b.ms), '콜 ' + b.n + '건' + (b.h < MIN_H ? ' · 참고' : '')) + stat('시간당', b.hourly ? won(b.hourly) : '-', b.avg ? '평균 ' + won(b.avg) : '') + '</div>' + offerCard(d, band) + '</div>';
}
// 여기 있을 때 뜬 콜의 도착지: [도착 동, 수락, 거절, 결정 없음, 표시(1 권 외 · 2 수락률 제외 · 3 도착 모름)]
function offerCard(d, band) {
  const rows = (d.offers && d.offers[band]) || [];
  if (!rows.length) return '';
  const SHOW = 6, tot = r => r[1] + r[2] + r[3];
  const line = r => {
    const name = r[4] === 2 ? 'B마트·편의점' : r[4] === 3 ? '도착 모름' : r[0];
    const p = [esc(name)];
    if (r[1]) p.push('수락 ' + r[1]); if (r[2]) p.push('거절 ' + r[2]); if (r[3]) p.push('결정 없음 ' + r[3]);
    if (r[4] === 1) p.push('<span class="muted">권 외</span>'); if (r[4] === 2) p.push('<span class="muted">수락률 제외</span>');
    return '<div style="padding:3px 0">' + p.join(' · ') + '</div>';
  };
  const rest = rows.slice(SHOW).reduce((a, r) => a + tot(r), 0);
  return '<div style="margin-top:10px;font-size:13px"><b>여기 있을 때 뜬 콜 (도착지)</b>' + rows.slice(0, SHOW).map(line).join('') +
    (rest ? '<div class="muted" style="padding:3px 0">그 외 ' + rest + '건</div>' : '') +
    (st.regions.zone ? '<div class="muted" style="font-size:11px;margin-top:4px">권 외 표시는 지금 권역(' + esc(st.regions.zone) + ') 기준이에요.</div>' : '') + '</div>';
}
function focusDong(i) { st.focusDong = i; if (st.tab !== 'map') setTab('map'); else drawAtlas(); window.scrollTo({ top: 0, behavior: 'smooth' }); }

/* ================= 화면: 도감 ================= */
function renderDexTab() {
  const v = st.dexView || 'stores';
  let h = '<div class="seg">' + [['stores', '가게'], ['regions', '지역'], ['records', '기록'], ['playbook', '공략집'], ['achieve', '업적']].map(m => '<button class="' + (v === m[0] ? 'on' : '') + '" onclick="st.dexView=\'' + m[0] + '\';render()">' + m[1] + '</button>').join('') + '</div>';
  return h + ({ stores: dexStores, regions: dexRegions, records: dexRecords, playbook: dexPlaybook, achieve: dexAchieve }[v] || dexStores)();
}
/* 공략집 (2026-12-17): 규칙 단위로 쌓이는 검증 결과. riderlog-data insights/playbook.json을 브리핑이 갱신, 앱은 읽기만 */
const PB_COL = { '가설': 'var(--sub)', '실험 중': 'var(--acc)', '확인됨': 'var(--ok)', '틀림': '#E5484D', '판단 불가': '#B7791F' };
function dexPlaybook() {
  let v = {}; try { v = JSON.parse(A.getPlaybook ? A.getPlaybook() : '{}'); } catch (e) {}
  const pb = v.playbook, items = (pb && pb.items) || [], ex = v.exp;
  const cnt = s => items.filter(x => x.status === s).length;
  let h = '<div class="card game"><div style="position:relative;z-index:1"><div style="font-size:12px;opacity:.7">📘 공략집' + (pb && pb.updated ? ' · ' + esc(pb.updated) + ' 갱신' : '') + '</div>' +
    '<div style="font-size:30px;font-weight:900;letter-spacing:-1px">확인된 규칙 ' + cnt('확인됨') + '개</div>' +
    '<div style="font-size:12px;opacity:.75;margin-top:4px">실험 중 ' + cnt('실험 중') + ' · 가설 ' + cnt('가설') + ' · 틀림 ' + cnt('틀림') + ' · 판단 불가 ' + cnt('판단 불가') + '</div></div></div>';
  if (!items.length) return h + '<div class="card"><div class="empty">공략집을 받아 오는 중이에요</div><button class="btn" onclick="A.playbookRefresh&&A.playbookRefresh();setTimeout(render,3000)">다시 받기</button></div>';
  const order = ['확인됨', '실험 중', '틀림', '판단 불가', '가설'];
  const sorted = items.slice().sort((a, b) => order.indexOf(a.status) - order.indexOf(b.status));
  h += '<div class="card">';
  for (const x of sorted) {
    const c = x.cond || {}, cond = [c.time, c.place].filter(Boolean).join(' · ');
    h += '<div class="quest" style="align-items:flex-start"><div style="flex:1;min-width:0"><div class="row between" style="gap:8px;align-items:flex-start"><b style="font-size:14px">' + esc(x.rule) + '</b>' +
      '<span class="reward" style="color:' + (PB_COL[x.status] || 'var(--sub)') + '">' + esc(x.status) + '</span></div>' +
      (cond ? '<div class="muted" style="font-size:12px;margin-top:4px">조건 · ' + esc(cond) + '</div>' : '') +
      (x.evidence ? '<div style="font-size:12px;margin-top:4px">근거 · ' + esc(x.evidence) + '</div>' : '') +
      '<div class="muted" style="font-size:11px;margin-top:4px">출처 · ' + esc(x.source || '-') + (x.progress ? ' · A ' + x.progress.A + ' · B ' + x.progress.B + ' / 목표 각 ' + (x.progress.target || 15) : '') + '</div>';
    if (ex && x.exp && x.exp === ex.id) {
      h += '<div style="font-size:12px;margin-top:6px;padding:8px 10px;background:var(--card2);border-radius:10px"><b>이번 실험의 외곽</b> (' + esc(ex.started) + ' 계산, 실험 끝까지 고정)<br>' + esc((ex.outer || []).join(', ') || '-') +
        '<div class="muted" style="margin-top:4px">안쪽: ' + esc((ex.inner || []).join(', ') || '-') + '</div></div>';
    }
    h += '</div></div>';
  }
  return h + '</div><div class="muted" style="font-size:12px;margin:0 4px 12px">쪽마다 비교할 수 있는 기록이 15번 모이면 판정해요. 차이가 작거나 지표끼리 엇갈리면 \'판단 불가\'로 솔직하게 둬요.</div>';
}
function dexStores() {
  const list = JSON.parse(A.getStoreDex()); st.storeList = list;
  const rank = dexRank(list.length), steps = [10, 30, 100, 300, 1000], next = steps.find(x => x > list.length);
  const visits = list.reduce((a, x) => a + x.visits, 0);
  let h = '<div class="card game"><div style="position:relative;z-index:1"><div style="font-size:12px;opacity:.7">📖 가게 도감 · ' + rank[1] + '</div><div style="font-size:30px;font-weight:900;letter-spacing:-1px">' + list.length + '곳 수집</div>' +
    '<div style="font-size:12px;opacity:.7;margin-top:4px">누적 방문 ' + num(visits) + '회 · ' + (next ? '다음 칭호까지 ' + (next - list.length) + '곳' : '최고 칭호!') + ' · 3회 실버 · 10회 골드 · 30회 다이아</div></div></div>';
  if (list.length >= 3) {
    const top = list.slice().sort((a, b) => b.visits - a.visits).slice(0, 10);
    h += '<div class="card"><h2>🏆 자주 가는 가게 TOP ' + top.length + '</h2>' + top.map((x, i) => '<div class="store" onclick="storeMenu(' + x.id + ')"><span><b style="color:var(--acc);margin-right:8px">' + (i + 1) + '</b>' + esc(x.name) + '</span><span class="muted">' + x.visits + '회</span></div>').join('') + '</div>';
  }
  const sort = st.storeSort || 'visits', q = (st.storeQ || '').trim();
  h += '<div class="card"><input type="text" placeholder="가게 이름 검색" value="' + esc(st.storeQ || '') + '" oninput="st.storeQ=this.value;clearTimeout(window._sq);window._sq=setTimeout(render,400)">' +
    '<div class="seg" style="margin:10px 0 0">' + [['visits', '방문순'], ['fare', '수익순'], ['recent', '최근순'], ['wait', '대기 긴 순']].map(m => '<button class="' + (sort === m[0] ? 'on' : '') + '" onclick="st.storeSort=\'' + m[0] + '\';render()">' + m[1] + '</button>').join('') + '</div></div>';
  let rows = q ? list.filter(x => x.name.indexOf(q) >= 0) : list.slice();
  const key = { visits: x => x.visits, fare: x => x.fareSum || 0, recent: x => x.last, wait: x => x.wait || 0 }[sort];
  rows.sort((a, b) => key(b) - key(a));
  h += '<div class="card"><div class="dex">';
  for (const x of rows) {
    const t = dexTier(x.visits), avg = x.fareN ? x.fareSum / x.fareN : null;
    h += '<div class="dexc" onclick="storeMenu(' + x.id + ')"><div class="row between"><div class="nm" style="flex:1">' + esc(x.name) + '</div><span class="tier ' + t[0] + '" style="margin:0">' + t[1] + '</span></div>' +
      '<div class="muted" style="font-size:12px;margin-top:3px">' + (x.dong ? esc(x.dong) + ' · ' : '') + x.visits + '회 방문 · ' + mdShort(x.first) + ' 첫 방문' + (x.last !== x.first && mdShort(x.last) !== mdShort(x.first) ? ' · ' + mdShort(x.last) + ' 마지막' : '') + '</div>' +
      '<div class="dexs"><div><span>총 배달료</span><b>' + (x.fareSum ? won(x.fareSum) : '-') + '</b></div>' +
      '<div><span>평균 · 최고</span><b>' + (avg ? num(avg) + (x.fareMax && x.fareMax !== Math.round(avg) ? ' · ' + num(x.fareMax) : '') : '-') + '</b></div>' +
      '<div><span>평균 대기</span><b>' + (x.wait ? one(x.wait / 60000) + '분' : '-') + '</b></div></div></div>';
  }
  if (!rows.length) h += '<div class="empty">' + (q ? '검색 결과가 없어요' : '배달하면서 가게를 방문하면 여기에 모여요') + '</div>';
  return h + '</div><div class="muted" style="font-size:12px;margin-top:10px">가게를 누르면 이름을 바꾸거나, 같은 가게가 둘로 나뉘었을 때 합칠 수 있어요.</div></div>';
}
function mdShort(ts) { const d = new Date(ts); return (d.getMonth() + 1) + '/' + d.getDate(); }
function storeMenu(id) {
  const list = st.storeList || JSON.parse(A.getStoreDex());
  const x = list.find(s => s.id === id); if (!x) return;
  const others = list.filter(s => s.id !== id).sort((a, b) => a.name.localeCompare(b.name, 'ko'));
  const m = document.createElement('div'); m.className = 'modal';
  m.innerHTML = '<div class="box sheet"><div style="font-size:18px;font-weight:900">' + esc(x.name) + '</div>' +
    '<div class="muted" style="margin:4px 0 14px">' + x.visits + '회 방문 · ' + new Date(x.first).toLocaleDateString('ko-KR') + ' 첫 방문</div>' +
    '<button class="btn" style="width:100%" id="smRename">이름 바꾸기</button>' +
    (others.length ? '<div style="margin-top:14px;font-weight:700">다른 가게와 합치기</div><select id="smInto" style="width:100%;margin-top:8px;padding:10px;border-radius:10px;font-size:15px">' + others.map(o => '<option value="' + o.id + '">' + esc(o.name) + ' (' + o.visits + '회)</option>').join('') + '</select>' +
      '<button class="btn" style="width:100%;margin-top:8px" id="smMerge">이 가게 기록을 위 가게로 합치기</button>' : '') +
    '<button class="btn pri" style="width:100%;margin-top:14px" id="smClose">닫기</button></div>';
  m.onclick = e => { if (e.target === m) m.remove(); };
  document.body.appendChild(m);
  m.querySelector('#smClose').onclick = () => m.remove();
  m.querySelector('#smRename').onclick = () => { const v = prompt('가게 이름', x.name); if (v && v.trim()) { A.renameStore(String(id), v.trim()); m.remove(); render(); } };
  const mg = m.querySelector('#smMerge');
  if (mg) mg.onclick = () => { const into = Number(m.querySelector('#smInto').value), o = others.find(s => s.id === into); if (confirm('\'' + x.name + '\' 기록을 \'' + o.name + '\'(으)로 합칠까요? 되돌릴 수 없어요.')) { A.mergeStores(String(id), String(into)); m.remove(); render(); } };
}
function dexRegions() {
  const R = JSON.parse(A.getRegions()); st.regions = R;
  const now = R.now, done = R.dongs.filter(d => d.pct >= 100).length;
  let h = '<div class="card game"><div style="position:relative;z-index:1"><div style="font-size:12px;opacity:.7">🗺️ 지역 도감 · 강남·서초 ' + R.dongs.length + '개 동</div><div style="font-size:30px;font-weight:900;letter-spacing:-1px">' + done + '곳 탐험 완료</div>' +
    '<div style="font-size:12px;opacity:.7;margin-top:4px">발견 ' + R.dongs.filter(d => d.visited).length + '곳 · 거점 확보 ' + R.dongs.filter(d => d.bases).length + '곳</div></div></div>';
  for (const gu of ['강남구', '서초구']) {
    const ds = R.dongs.filter(d => d.gu === gu).sort((a, b) => b.pct - a.pct || a.name.localeCompare(b.name, 'ko'));
    h += '<div class="card"><h2>' + gu + '</h2>' + ds.map(d => {
      const b = bandVal(d, 'all'); return dongRow(d, now).replace('</div></div></div>', (b.n ? ' · 콜 ' + b.n + '건 · 평균 ' + (b.avg ? num(b.avg) + '원' : '-') + (b.h >= MIN_H && b.hourly ? ' · 시간당 ' + num(b.hourly) + '원' : '') : '') + '</div></div></div>');
    }).join('') + '</div>';
  }
  return h + '<div class="muted" style="margin:0 4px 12px;font-size:12px">탐험률은 동 면적의 일정 비율(산·공원이 많은 동은 낮게 잡음)을 밝히면 100%가 돼요. 동을 누르면 지도에서 보여 줘요.</div>';
}
function dexRecords() {
  const r = JSON.parse(A.getRecords());
  const tcard = (icon, title, t, main) => '<div class="card rec"><div class="ri">' + icon + '</div><div style="flex:1;min-width:0"><div class="muted" style="font-size:12px">' + title + '</div>' +
    (t ? '<div style="font-size:20px;font-weight:900">' + main(t) + '</div><div class="muted" style="font-size:12px">' + new Date(t.ts).toLocaleDateString('ko-KR') + ' ' + clock(t.ts) + (t.store ? ' · ' + esc(t.store) : '') + '</div>' : '<div class="muted">아직 기록이 없어요</div>') + '</div></div>';
  const dcard = (icon, title, x, main) => '<div class="card rec"' + (x ? ' onclick="goDay(\'' + key(workDate(x.day + 7 * H)) + '\')"' : '') + '><div class="ri">' + icon + '</div><div style="flex:1;min-width:0"><div class="muted" style="font-size:12px">' + title + '</div>' +
    (x ? '<div style="font-size:20px;font-weight:900">' + main(x) + '</div><div class="muted" style="font-size:12px">' + dLabel(workDate(x.day + 7 * H)) + ' · ' + x.count + '건 · ' + won(x.income) + ' · ' + hmShort(x.work) + '</div>' : '<div class="muted">아직 기록이 없어요</div>') + '</div></div>';
  let h = '<div class="sec">배달 한 건</div>';
  h += tcard('🛣️', '최장거리 배달', r.longest, t => (t.dist / 1000).toFixed(1) + 'km');
  h += tcard('💎', '최고 단가 배달', r.topFare, t => won(t.fare));
  h += tcard('⚡', '가장 빨리 끝낸 배달 (수락→완료, 500m 이상)', r.fastest, t => mins(t.ms));
  h += '<div class="sec">하루</div>';
  h += dcard('💰', '하루 최고 매출', r.bestIncome, x => won(x.value));
  h += dcard('📦', '하루 최다 배달', r.bestCount, x => x.value + '건');
  h += dcard('🏅', '가장 효율적인 근무일 (3시간 이상, 시급)', r.bestHourly, x => won(x.value) + '/시간');
  h += dcard('🏪', '하루 최다 가게', r.mostStores, x => x.value + '곳');
  h += dcard('⏱️', '가장 길게 일한 날', r.longestShift, x => hm(x.value));
  return h;
}
function dexAchieve() {
  const p = JSON.parse(A.getProfile()), b = p.bonus;
  let h = '<div class="sec">라이더 능력치</div>';
  for (const s of STATS) {
    const x = p.stats[s[0]], span = x.next != null ? x.next - x.prev : 1, prog = x.next != null ? Math.min(1, (x.value - x.prev) / span) : 1;
    const val = s[0] === 'merchant' ? won(x.value) : num(x.value);
    h += '<div class="card"><div class="row between"><div><b style="font-size:16px">' + s[1] + ' ' + s[2] + ' Lv ' + x.level + '</b><div class="muted" style="font-size:12px">' + s[3] + ' · ' + val + '</div></div><span class="reward">' + s[4] + '</span></div>' +
      '<div class="qbar"><i style="width:' + (prog * 100).toFixed(0) + '%"></i></div><div class="muted" style="font-size:11px;margin-top:3px">' + (x.next != null ? '다음 레벨까지 ' + (s[0] === 'merchant' ? won(x.next - x.value) : num(x.next - x.value)) : '최고 레벨') + '</div></div>';
  }
  h += '<div class="sec">보너스 경험치</div><div class="card"><div class="grid two">' +
    stat('🧭 탐험', num(b.explore), '새 가게 2,000 · 새 칸 50') + stat('🗺️ 모험', num(b.adventure), '4km 이상 배달 1,000') +
    stat('🛡️ 안전', num(b.safety), '카메라 구간 준수 200') + stat('🏆 업적', num(b.achieve), '업적 하나당 10,000') + '</div>' +
    '<div class="muted" style="margin-top:10px;font-size:12px">탐험·모험·안전 경험치는 하루 ' + num(b.cap) + '까지만 쌓여요 (오늘 ' + num(b.today) + '). 일부러 빈 차로 돌아다니는 게 손해가 되도록, 배달 수입이 레벨의 대부분을 차지하게 했어요.</div></div>';
  h += '<div class="sec">업적</div><div class="card">';
  for (const m of b.milestones) {
    h += '<div class="store"><span>' + (m.done ? '✅ ' : '⬜ ') + esc(m.title) + '</span><span class="muted">' + (m.done ? '+10,000 XP' : num(m.value) + ' / ' + num(m.goal)) + '</span></div>';
  }
  return h + '</div>';
}

