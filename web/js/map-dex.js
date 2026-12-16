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
function renderMap() {
  const v = st.mapView || 'explore';
  let h = '<div class="seg">' + [['explore', '탐험'], ['money', '수익'], ['route', '하루 동선']].map(m => '<button class="' + (v === m[0] ? 'on' : '') + '" onclick="st.mapView=\'' + m[0] + '\';render()">' + m[1] + '</button>').join('') + '</div>';
  if (v === 'route') return h + renderRoute();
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
    it.countP = rpPlayOf(segs, it.countTs);
    items.push(it);
  }
  const counts = items.map(x => x.countP).sort((a, b) => a - b);
  return { segs, total, first: segs.length ? segs[0][0] : null, last: segs.length ? segs[segs.length - 1][1] : null, pts, items, counts, N: items.length, km };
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

let RP = null;
function rpToast(msg) {
  let t = document.getElementById('rptoast');
  if (!t) { t = document.createElement('div'); t.id = 'rptoast'; document.body.appendChild(t); }
  t.textContent = msg; t.className = 'show';
  clearTimeout(t._h); t._h = setTimeout(() => { t.className = ''; }, 3000);
}
function rpSoundOn() { try { return localStorage.getItem('rpSound') !== '0'; } catch (e) { return true; } }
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
  RP = { d, plan, p: 0, speed: 1, playing: false, rec: 0, menu: false, sound: rpSoundOn(), map: null, lastT: 0, ev: 0, marks: [], live: [], cues: [], markT: 0, ui: {} };
  // 지나가며 찍을 일: 픽업·전달·취소 (재생 시각 순)
  const evs = [];
  plan.items.forEach(it => { if (it.pick) evs.push({ p: it.pick.p, k: 'pick', it }); if (it.drop) evs.push({ p: it.drop.p, k: 'drop', it }); if (it.cx) evs.push({ p: it.cx.p, k: 'cancel', it }); });
  evs.sort((a, b) => a.p - b.p || (a.k === 'drop' ? -1 : 1));
  RP.evs = evs;
  const ov = document.createElement('div'); ov.id = 'rpwrap';
  const tot = '<b class="amb">' + hm(plan.total) + '</b>';
  // 지도가 화면 전체, 그 위에 배너·건수 박스·가운데 재생 버튼·오른쪽 아래 메뉴 (v131, 드림라이더 방식)
  // 지도는 #rpmapin(가로·세로 100%)에 그림: 네이버 지도가 상자 위치 방식을 바꿔도 크기가 0이 되지 않게
  ov.innerHTML = '<div id="rpmap"><div id="rpmapin"><div class="rpmsg">지도 불러오는 중…</div></div></div>' +
    '<div class="rptap" onclick="rpTap()"></div>' +
    '<div class="rpban">' + dLabel(d) + ' · ' + clock(plan.first) + ' ~ ' + clock(plan.last) + ' · ' + tot + '</div>' +
    '<div class="rpbox"><div class="rpbig" id="rpn">0/' + plan.N + '건</div><div class="rpsmall" id="rpsub">0km · 0분</div></div>' +
    '<button class="rpplay" id="rpplay" onclick="rpToggle()" aria-label="재생"></button>' +
    '<button class="rpround rpclose" onclick="closeReplay()" aria-label="닫기">✕</button>' +
    '<div class="rpmenu" id="rpmenu"><div class="lbl">재생 속도</div><div class="rpseg" id="rpspd">' +
    [0.5, 1, 2].map(x => '<button data-s="' + x + '" onclick="rpSpeed(' + x + ')">' + (x === 1 ? '1배' : x) + '</button>').join('') + '</div>' +
    '<button class="it" id="rpsnd" onclick="rpSound()"></button>' +
    '<button class="it" onclick="rpRestart()">↺ 처음부터</button>' +
    '<button class="it rec" onclick="rpRecord()">● 영상 저장</button></div>' +
    '<button class="rpround rpfab" id="rpfab" onclick="rpMenu()" aria-label="메뉴"></button>' +
    '<div class="rpbar"><i id="rpbar"></i></div>';
  document.body.appendChild(ov);
  document.body.classList.add('rpopen');
  rpUi();
  loadNaver(() => rpMap(), why => { const b = document.getElementById('rpmapin'); if (b) mapFail(b, why); });
  RP.raf = requestAnimationFrame(rpTick);
}
function closeReplay() {
  if (!RP) return;
  if (RP.rec && A.replayRecStop) A.replayRecStop(false, '[]');
  cancelAnimationFrame(RP.raf);
  try { if (RP.map) RP.map.destroy(); } catch (e) {}
  const ov = document.getElementById('rpwrap'); if (ov) ov.remove();
  document.body.classList.remove('rpopen');
  RP = null;
}
function rpUi() {
  const R = RP; if (!R) return;
  const ov = document.getElementById('rpwrap'); if (!ov) return;
  ov.classList.toggle('recmode', !!R.rec);
  ov.classList.toggle('playing', R.playing);
  ov.classList.toggle('menuopen', !!R.menu && !R.rec);
  const pl = document.getElementById('rpplay'); if (pl) pl.innerHTML = R.p >= R.plan.total && !R.playing ? '<b class="re">↺</b>' : '<b class="tri"></b>';
  const fb = document.getElementById('rpfab'); if (fb) fb.innerHTML = R.menu ? '✕' : '<span class="rpburger"><span></span><span></span><span></span></span>';
  document.querySelectorAll('#rpspd button').forEach(b => b.classList.toggle('on', +b.dataset.s === R.speed));
  const sn = document.getElementById('rpsnd'); if (sn) sn.textContent = R.sound ? '🔊 소리 켬' : '🔇 무음';
}
function rpToggle() {
  const R = RP; if (!R || R.rec) return;
  if (!R.playing && R.p >= R.plan.total) rpReset();
  R.playing = !R.playing; R.lastT = 0; R.menu = false; rpUi();
}
/* 재생 중 화면을 톡: 일시정지 (지도는 재생 중 고정, 멈추면 움직일 수 있음) */
function rpTap() {
  const R = RP; if (!R || R.rec) return;
  if (R.menu) { R.menu = false; rpUi(); return; }
  if (R.playing) { R.playing = false; rpUi(); }
}
function rpMenu() { if (!RP || RP.rec) return; RP.menu = !RP.menu; rpUi(); }
function rpRestart() { const R = RP; if (!R || R.rec) return; rpReset(); R.playing = true; R.lastT = 0; R.menu = false; rpUi(); }
function rpSpeed(x) { if (!RP || RP.rec) return; RP.speed = x; rpUi(); }
function rpSound() { if (!RP || RP.rec) return; RP.sound = !RP.sound; try { localStorage.setItem('rpSound', RP.sound ? '1' : '0'); } catch (e) {} rpUi(); }
/* 화면 크기가 바뀌면(녹화 때 상태바를 숨김 등) 지도 크기·범위를 다시 맞춤 */
function rpResize() {
  const R = RP; if (!R || !R.map) return;
  const box = document.getElementById('rpmapin'); if (!box) return;
  try { R.map.setSize(new naver.maps.Size(box.clientWidth, box.clientHeight)); } catch (e) {}
  rpFit();
}
function rpFit() {
  const R = RP; if (!R || !R.map || !R.bounds) return;
  R.map.fitBounds(R.bounds, { top: 140, right: 36, bottom: 90, left: 36 });
}
if (window.addEventListener) window.addEventListener('resize', () => { if (RP) setTimeout(rpResize, 120); });
function rpCue(k) {
  const R = RP; if (!R || !R.sound) return;
  if (R.rec === 2) R.cues.push([Math.round(performance.now() - R.markT), k]);
  if (A.replayCue) try { A.replayCue(k); } catch (e) {}
}
/* 지도 */
function rpIcon(html) { return { content: '<div class="rpm">' + html + '</div>', anchor: new naver.maps.Point(0, 0) }; }
function rpBadge(it, k, label) {
  const c = it.cancel ? RP_COL.cancel : it.kind === 'recall' ? RP_COL.recall : RP_COL[k];
  const txt = it.cancel ? '✕' : it.no + (label ? ' ' + (k === 'pick' ? '픽업' : '전달') : '');
  return '<div class="' + (label ? 'rpl' : 'rpb') + '" style="background:' + c[0] + ';color:' + c[1] + '">' + txt + (k === 'pick' && it.bmart ? '<i>B</i>' : '') + '</div>';
}
function rpMap() {
  const R = RP, box = document.getElementById('rpmapin'); if (!R || !box) return;
  const P = R.plan;
  const ll = P.pts.map(p => LL(p.lat, p.lng));
  P.items.forEach(it => ['pick', 'drop', 'cx'].forEach(k => { if (it[k]) ll.push(LL(it[k].lat, it[k].lng)); }));
  box.innerHTML = '';
  const map = new naver.maps.Map(box, { zoom: 14, center: ll.length ? ll[0] : LL(37.497, 127.027), scaleControl: false, mapDataControl: false });
  R.map = map;
  if (ll.length) { const b = new naver.maps.LatLngBounds(); ll.forEach(x => b.extend(x)); R.bounds = b; rpFit(); setTimeout(rpResize, 300); }
  else { const m = document.createElement('div'); m.className = 'rpmsg float'; m.textContent = '이날은 GPS 기록이 없어요'; box.appendChild(m); }
  // 끊긴 구간마다 선 하나
  R.lines = []; let cur = null;
  P.pts.forEach((p, i) => { if (!cur || cur.c !== p.c) { cur = { c: p.c, i0: i, i1: i, done: false, poly: null }; R.lines.push(cur); } cur.i1 = i; });
  R.lines.forEach(L => { L.poly = new naver.maps.Polyline({ map, path: [], strokeColor: '#3B82F6', strokeWeight: 5, strokeOpacity: .95, strokeLineCap: 'round', strokeLineJoin: 'round' }); });
  R.recent = new naver.maps.Polyline({ map, path: [], strokeColor: '#7DB4FF', strokeWeight: 6, strokeOpacity: 1, strokeLineCap: 'round', strokeLineJoin: 'round', zIndex: 5 });
  R.cur = P.pts.length ? new naver.maps.Marker({ map, position: ll[0], icon: rpIcon('<div class="rpc"></div>'), zIndex: 300 }) : null;
  rpRedraw(true);
}
function rpTick(ts) {
  const R = RP; if (!R) return;
  const dt = R.lastT ? Math.min(100, ts - R.lastT) : 0; R.lastT = ts;
  let ended = false;
  if (R.playing) {
    R.p = Math.min(R.plan.total, R.p + dt * R.speed * R.plan.total / RP_BASE);
    if (R.p >= R.plan.total) { R.playing = false; ended = true; }
  }
  rpRedraw(false);
  if (ended) rpEnded();
  R.raf = requestAnimationFrame(rpTick);
}
function rpReset() {
  const R = RP; if (!R) return;
  R.p = 0; R.ev = 0; R.live = [];
  R.marks.forEach(m => m.setMap(null)); R.marks = [];
  R.plan.items.forEach(it => { delete it._pick; delete it._drop; delete it._cancel; });
  if (R.lines) R.lines.forEach(L => { L.done = false; L.poly.setPath([]); });
  R.lastDraw = -1; rpRedraw(true);
}
function rpRedraw(force) {
  const R = RP; if (!R) return;
  const P = R.plan, a = rpAt(P, R.p);
  const nT = a.n + '/' + P.N + '건', sT = kmf(a.km) + ' · ' + hm(a.elapsed);
  if (R.ui.n !== nT) { R.ui.n = nT; const e = document.getElementById('rpn'); if (e) e.textContent = nT; }
  if (R.ui.s !== sT) { R.ui.s = sT; const e = document.getElementById('rpsub'); if (e) e.textContent = sT; }
  const bar = document.getElementById('rpbar'); if (bar) bar.style.width = (P.total ? R.p / P.total * 100 : 0).toFixed(1) + '%';
  // 픽업·전달·취소 배지 (지도가 없어도 소리·순서는 진행)
  while (R.ev < R.evs.length && R.evs[R.ev].p <= R.p) {
    const x = R.evs[R.ev++], it = x.it, q = x.k === 'cancel' ? it.cx : it[x.k];
    rpCue(x.k);
    if (!R.map) continue;
    const m = new naver.maps.Marker({ map: R.map, position: LL(q.lat, q.lng), icon: rpIcon(rpBadge(it, x.k === 'cancel' ? 'pick' : x.k, x.k !== 'cancel')), zIndex: 100 + R.marks.length });
    R.marks.push(m); it['_' + x.k] = m;
    if (x.k !== 'cancel') R.live.push({ it, k: x.k, m, at: R.p });
    if (x.k === 'drop' && it._pick) it._pick.setIcon(rpIcon(rpBadge(it, 'pick', false)));
  }
  if (!R.map) return;
  // 진행 중 라벨: 픽업은 전달 전까지, 전달은 잠깐(재생 길이의 3%)
  R.live = R.live.filter(L => {
    const off = L.k === 'pick' ? (!L.it.drop || L.it._drop != null) : R.p - L.at > P.total * 0.03;
    if (off) { if (!(L.k === 'pick' && L.it._drop)) L.m.setIcon(rpIcon(rpBadge(L.it, L.k, false))); return false; }
    return true;
  });
  // 경로: 0.07초마다만 다시 그림 (저사양 폰)
  const now = performance.now();
  if (!force && R.lastDraw > 0 && now - R.lastDraw < 70) return;
  R.lastDraw = now;
  const pts = P.pts; if (!pts.length) return;
  const i = rpLE(pts, R.p, x => x.p);
  const real = rpRealOf(P.segs, R.p);
  for (const L of R.lines) {
    if (L.done) continue;
    if (i >= L.i1) { L.poly.setPath(pts.slice(L.i0, L.i1 + 1).map(p => LL(p.lat, p.lng))); L.done = true; continue; }
    if (i < L.i0) { L.poly.setPath([]); continue; }
    const path = pts.slice(L.i0, i + 1).map(p => LL(p.lat, p.lng));
    const b = pts[i + 1];
    if (b && b.c === pts[i].c && b.p > pts[i].p) { const f = Math.min(1, (R.p - pts[i].p) / (b.p - pts[i].p)); path.push(LL(pts[i].lat + (b.lat - pts[i].lat) * f, pts[i].lng + (b.lng - pts[i].lng) * f)); }
    L.poly.setPath(path);
  }
  // 가장 최근 구간 (실제 시간 3분 또는 재생 1초어치)
  const win = Math.max(3 * 60000, P.total / 60);
  const j0 = Math.max(0, rpLE(pts, real - win, x => x.ts) + 1), rc = [];
  if (i >= 0) for (let k = j0; k <= i; k++) if (pts[k].c === pts[i].c) rc.push(LL(pts[k].lat, pts[k].lng));
  R.recent.setPath(rc.length > 1 ? rc : []);
  if (R.cur && i >= 0) R.cur.setPosition(LL(pts[i].lat, pts[i].lng));
}
function rpEnded() {
  const R = RP; if (!R) return;
  rpCue('end'); rpRedraw(true); rpUi();
  if (R.rec === 2) setTimeout(() => { if (RP === R && R.rec === 2 && A.replayRecStop) A.replayRecStop(true, JSON.stringify(R.cues)); }, 1800);
}
/* 영상 저장: 안드로이드 화면 녹화(MediaProjection) — 동의 → 녹화 시작(state:start) → 처음부터 끝까지 자동 재생 → 저장·공유 */
function rpRecord() {
  const R = RP; if (!R || R.rec) return;
  if (!A.replayRecStart) return rpToast('이 버전에서는 영상 저장을 쓸 수 없어요');
  const sec = Math.round(RP_BASE / R.speed / 1000) + 3;
  if (!confirm('[영상 저장]\n\n곧 화면 녹화 동의 창이 떠요. 안드로이드 14 이상이면 \'Rider Log 앱만\'(단일 앱)을 골라 주세요. 알림·상태바가 찍히지 않아요.\n\n녹화가 시작되면 처음부터 끝까지 ' + R.speed + '배속으로 자동 재생돼요 (약 ' + sec + '초, ' + (R.sound ? '소리 있음' : '무음') + ').\n멈추려면 뒤로가기나 알림의 [중지]를 누르세요.')) return;
  R.rec = 1; R.playing = false; R.menu = false; rpReset(); rpUi();
  A.replayRecStart(JSON.stringify({ date: key(R.d), sound: R.sound }));
}
window.onReplayRec = function (o) {
  const R = RP;
  if (!R) { if (o && o.state === 'start' && A.replayRecStop) A.replayRecStop(false, '[]'); return; }
  const s = o && o.state;
  if (s === 'start') {
    R.rec = 2; R.cues = []; rpReset(); rpUi();
    R.markT = performance.now(); if (A.replayRecMark) A.replayRecMark();
    setTimeout(() => { if (RP === R && R.rec === 2) { R.playing = true; R.lastT = 0; rpCue('start'); rpUi(); } }, 800);
    return;
  }
  if (s === 'saving') rpToast('영상 만드는 중이에요…');
  if (s === 'saved') rpToast('갤러리에 저장했어요');
  if (s === 'cancel' || s === 'denied' || s === 'fail' || s === 'saving') {
    if (s !== 'saving') R.playing = false;
    R.rec = 0; rpUi();
    if (o.msg) rpToast(o.msg);
  }
};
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
  let h = '<div class="seg">' + [['stores', '가게'], ['regions', '지역'], ['records', '기록'], ['achieve', '업적']].map(m => '<button class="' + (v === m[0] ? 'on' : '') + '" onclick="st.dexView=\'' + m[0] + '\';render()">' + m[1] + '</button>').join('') + '</div>';
  return h + ({ stores: dexStores, regions: dexRegions, records: dexRecords, achieve: dexAchieve }[v])();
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

