/* ================= 배달 건별 묶기 ================= */
function buildTrips(data) {
  const trips = [], open = [];
  // 주문번호: 배민 4자리, 쿠팡 6자리(숫자 포함), "<번호> · 추정"(쿠팡 내수입 차액을 나눈 금액)
  const code = e => { const m = e.note && /^([A-Z0-9]{4}|(?=[0-9A-Z]*\d)[0-9A-Z]{6})(?: · 추정)?$/.exec(e.note); return m ? m[1] : null; };
  const bundles = []; // 쿠팡 묶음 콜: 같은 묶음 가게로 생기는 건의 이동 시작(accept)을 채우는 데만 씀
  const nameOf = e => storeName(data, e.store) || ((e.type === 'ACCEPT' || e.type === 'OFFER') && e.note ? String(e.note).split(' · ')[0] : null);
  let lastOffer = null;
  const evs = data.events;
  // 뒤에 이 코드로 완료가 또 나오는지 (코드 오인식 보정용)
  const laterDeliver = (i, c) => { for (let j = i + 1; j < evs.length; j++) if (evs[j].type === 'DELIVER' && code(evs[j]) === c) return true; return false; };
  for (let ei = 0; ei < evs.length; ei++) {
    const e = evs[ei];
    if (e.type === 'OFFER') { lastOffer = e; continue; }
    if (e.type === 'REJECT') { lastOffer = null; continue; }
    if (e.type === 'ACCEPT') {
      const off = lastOffer && e.ts - lastOffer.ts < 90000 ? lastOffer : null;
      const t = { accept: e, offer: off, store: nameOf(e) || (off ? nameOf(off) : null), code: null };
      const bm = e.note && / · 묶음:(.+)$/.exec(e.note);
      if (bm) bundles.push({ accept: e, stores: bm[1].split('|'), used: [t.store] });
      trips.push(t); open.push(t); lastOffer = null; continue;
    }
    if (['ARRIVE', 'READY', 'PICKUP', 'DELIVER'].indexOf(e.type) < 0) continue;
    const k = e.type.toLowerCase(), c = code(e), nm = nameOf(e);
    // 3시간 넘게 진행이 없는 건은 끝난 걸로 봄 (밤새 안 닫혀서 나중 기록이 엉뚱하게 붙는 걸 막음)
    for (let oi = open.length - 1; oi >= 0; oi--) { const x = open[oi], lt = Math.max(...['accept', 'arrive', 'ready', 'pickup'].map(q => x[q] ? x[q].ts : 0)); if (lt && e.ts - lt > 3 * H) open.splice(oi, 1); }
    // 같은 가게 이름이면 코드가 달라도(완료 화면 코드 오인식) 그 가게 건으로: 픽업해서 들고 있던 건이 우선
    const sameStore = nm ? open.filter(x => !x[k] && x.store === nm) : [];
    if (c && c.length === 6) {
      // 쿠팡 6자리: 같은 번호 → 같은 가게의 번호 없는 건(수락) → 새 건. 다른 번호의 건에는 붙이지 않는다(연쇄 밀림 방지)
      let t = open.find(x => x.code === c) || sameStore.find(x => !x.code);
      if (!t) {
        t = { store: nm, code: null }; trips.push(t); open.push(t);
        const b = nm && bundles.find(x => x.stores.indexOf(nm) >= 0 && x.used.indexOf(nm) < 0 && e.ts - x.accept.ts < 3 * H);
        if (b) { t.accept = b.accept; b.used.push(nm); }
      }
      t[k] = e; if (!t.code) t.code = c; if (!t.store && nm) t.store = nm;
      if (e.type === 'DELIVER') open.splice(open.indexOf(t), 1);
      continue;
    }
    let t = (c && open.find(x => x.code === c)) ||
      (k === 'deliver' && sameStore.find(x => x.pickup)) ||
      sameStore.find(x => !x.code || !c) ||
      open.find(x => !x[k] && (!x.code || !c));
    // 완료 코드가 잘못 읽힌 경우: 픽업해서 들고 있던 주문 중 가장 오래된 것 (그 코드로 나중에 완료가 따로 안 나오면)
    if (!t && e.type === 'DELIVER') t = open.filter(x => x.pickup && !x.deliver && !(x.code && laterDeliver(ei, x.code))).sort((a, b) => a.pickup.ts - b.pickup.ts)[0];
    if (!t) { t = { store: nm, code: null }; trips.push(t); open.push(t); }
    t[k] = e; if (c && !t.code) t.code = c; if (!t.store && nm) t.store = nm;
    if (e.type === 'DELIVER') open.splice(open.indexOf(t), 1);
  }
  // 조리완료(READY)만 있고 수락·도착·픽업·완료가 없는 건(짝을 못 찾은 조리완료)은 빼낸다 — 시작 시각이 없어 계산이 깨짐
  for (let i = trips.length - 1; i >= 0; i--) { const t = trips[i]; if (!(t.accept || t.arrive || t.pickup || t.deliver)) trips.splice(i, 1); }
  trips.forEach((t, i) => {
    t.no = i + 1;
    t.start = (t.accept || t.arrive || t.pickup || t.deliver).ts;
    t.end = (t.deliver || t.pickup || t.arrive || t.accept).ts;
    t.fare = t.deliver && t.deliver.amount != null ? t.deliver.amount : (t.offer ? t.offer.amount : null);
    t.estimated = !!(t.deliver && t.deliver.note && / · 추정$/.test(t.deliver.note));
    t.pickAddr = (t.arrive && t.arrive.addr) || (t.pickup && t.pickup.addr) || null;
    t.dropAddr = (t.deliver && t.deliver.addr) || (t.accept && t.accept.addr) || (t.offer && t.offer.addr) || null;
  });
  // 앞 배달을 들고 가는 중에 수락한 건: 그 앞 배달을 마친 뒤부터가 이 건의 이동
  trips.forEach(t => {
    t.go = t.start; t.prev = null; t.via = [];
    const reach = (t.arrive || t.pickup || t.deliver || t.accept).ts;
    for (const x of trips) {
      if (x === t || !x.deliver) continue;
      const dt = x.deliver.ts;
      if (dt > t.start && dt <= reach && dt >= t.go) { t.go = dt; t.prev = x; }
      if (t.pickup && t.deliver && dt > t.pickup.ts && dt < t.deliver.ts) t.via.push(x);
    }
  });
  return trips;
}
/* 건의 배달 앱 표시 (업데이트 후 기록만, 미확인이면 표시 없음) */
function tripApp(t) {
  const e = [t.deliver, t.pickup, t.arrive, t.accept].find(x => x && x.app);
  return e ? ' <span class="muted" style="font-size:11px;font-weight:400">' + (e.app === 'coupang' ? '쿠팡' : '배민') + '</span>' : '';
}
function hav(a, b, c, d) { const R = 6371000, r = Math.PI / 180, x = Math.sin((c - a) * r / 2), y = Math.sin((d - b) * r / 2); return 2 * R * Math.asin(Math.sqrt(x * x + Math.cos(a * r) * Math.cos(c * r) * y * y)); }
function pathKm(track, from, to) {
  let m = 0, last = null;
  for (const p of track) { if (p[0] < from || p[0] > to) continue; if (!last) { last = p; continue; } const d = hav(last[1], last[2], p[1], p[2]); if (d >= 20 && d < 2000) { m += d; last = p; } }
  return m / 1000;
}
function mins(ms) { if (ms == null || ms < 0) return '-'; const s = Math.round(ms / 1000); return s < 60 ? s + '초' : Math.floor(s / 60) + '분' + (s % 60 ? ' ' + (s % 60) + '초' : ''); }
function clockS(ts) { const d = new Date(ts); return pad(d.getHours()) + ':' + pad(d.getMinutes()) + ':' + pad(d.getSeconds()); }

/* ================= 화면: 일별 ================= */
function renderDay() {
  const d = st.day, f = dayFrom(d), t = f + DAY;
  const data = load(f, t);
  const s = stats(data, f, t);
  const idx = callIndex(d, s);
  const isToday = sameDay(d, workDate(Date.now()));
  let h = '<div class="datenav"><button onclick="moveDay(-1)">◀</button><b>' + dLabel(d) + '</b><button onclick="moveDay(1)" ' + (isToday ? 'disabled style="opacity:.3"' : '') + '>▶</button></div>';
  if (!data.events.length && s.work === 0) return h + '<div class="card empty">이날은 기록이 없어요</div>';
  h += '<div class="card"><div class="row between"><h2 style="margin:0">콜 지수</h2>' + idxBadge(idx) + '</div>' +
    '<div class="muted" style="margin-top:6px">근무 1시간당 콜 ' + one(s.offersPerHour) + '개 · 100이 지난 4주 평균이에요.</div></div>';
  h += '<div class="card"><div class="grid">' +
    stat('근무', hmShort(s.work)) + stat('완료', s.c.DELIVER + '건') + stat('시간당', one(s.perHour) + '건') +
    (rm => stat('수입', won(rm.income)) + stat('평균 단가', won(rm.avg)) + stat('시급', won(rm.hourly)))(recMoney(s, data.events)) +
    stat('콜 수', s.offers + '개') + stat('수락률', pct(s.acceptRate)) + stat('주행', kmf(s.km)) +
    '</div>' + (s.unpaid > 0 ? '<div class="warn" style="margin-top:8px">금액이 안 적힌 배달이 ' + s.unpaid + '건 있어요. 아래 기록에서 배달 완료를 눌러 입력하세요.</div>' : '') +
    (s.avgWait != null ? '<div class="muted" style="margin-top:8px">평균 조리 대기 ' + one(s.avgWait / 60000) + '분 (가게 도착 → 픽업 완료)</div>' : '') +
    '</div>';
  if (st.trip != null) return renderTrip(data, f, t);
  const hc = hourChart(s, '시간대별 콜');
  h += '<div class="seg">' + [['trips', '배달별'], ['all', '전체 순서']].map(m => '<button class="' + (st.dayView === m[0] ? 'on' : '') + '" onclick="st.dayView=\'' + m[0] + '\';render()">' + m[1] + '</button>').join('') + '</div>';
  if (st.dayView === 'trips') {
    const trips = buildTrips(data);
    const track = trips.length ? JSON.parse(A.getTrack(String(f), String(t))) : [];
    h += '<div class="card"><h2>배달 ' + trips.length + '건</h2>';
    if (!trips.length) h += '<div class="empty">배달 기록이 없어요</div>';
    trips.forEach((tr, i) => {
      const km = pathKm(track, tr.go, tr.end);
      h += '<div class="store" onclick="openTrip(' + i + ')"><div style="flex:1;min-width:0"><div class="row between"><b>#' + tr.no + ' · ' + clock(tr.start) + ' ' + esc(tr.store || '가게 미확인') + tripApp(tr) + '</b><b>' + (tr.fare != null ? won(tr.fare) + (tr.estimated ? ' <span class="muted" style="font-size:11px;font-weight:400">나눠 추정</span>' : '') : '') + '</b></div>' +
        '<div class="muted" style="white-space:nowrap;overflow:hidden;text-overflow:ellipsis">→ ' + esc(tr.dropAddr || '전달지 주소 없음') + '</div>' +
        '<div class="muted" style="font-size:12px">' + (tr.deliver ? mins(tr.end - tr.go) : '진행 중') + (km > 0 ? ' · ' + km.toFixed(1) + 'km' : '') + (tr.arrive && tr.pickup ? ' · 가게 대기 ' + mins(tr.pickup.ts - tr.arrive.ts) : '') + '</div></div>' +
        '<svg class="i" viewBox="0 0 24 24" style="width:18px;height:18px;color:var(--faint);flex:none"><path d="m9 6 6 6-6 6"/></svg></div>';
    });
    h += '</div>';
    return h + hc;
  }
  h += '<div class="card"><div class="row between"><h2 style="margin:0">하루 이동 경로</h2><button class="btn" onclick="showMap()">지도 보기</button></div><div id="mapbox"></div></div>';
  h += '<div class="card"><h2>기록 순서</h2><ul class="tl">';
  for (const e of data.events.filter(x => x.type !== 'CAMPASS')) {
    const name = storeName(data, e.store);
    let detail = name ? esc(name) : '';
    let meta = '';
    if (!detail && e.note && (e.type === 'OFFER' || e.type === 'ACCEPT' || e.type === 'REJECT')) detail = esc(e.note);
    if (e.type === 'OFFER' && e.amount != null) meta = won(e.amount);
    if (e.type === 'PICKUP' && e._wait != null) meta = '대기 ' + one(e._wait / 60000) + '분';
    if (e.type === 'DELIVER') meta = e.amount != null ? won(e.amount) : '<span class="warn">금액 입력</span>';
    h += '<li onclick="tapEvent(' + e.id + ',\'' + e.type + '\',' + (e.amount == null ? 'null' : e.amount) + ')">' +
      '<span class="t">' + clock(e.ts) + '</span><span class="tag ' + e.type + '">' + (LABEL[e.type] || e.type) + '</span>' +
      '<span class="d">' + detail + (e.addr ? '<div class="muted" style="font-size:12px;font-weight:400">' + esc(e.addr) + '</div>' : '') + '</span><span class="m">' + meta + '</span></li>';
  }
  h += '</ul><div class="muted" style="margin-top:8px">배달 앱 화면에서 자동으로 기록돼요. 배달 완료를 누르면 금액 수정, 다른 기록을 누르면 삭제할 수 있어요.</div></div>';
  return h + hc;
}
function openTrip(i) { st.tripScroll = window.scrollY || 0; st.trip = i; render(); window.scrollTo(0, 0); }
function closeTrip() { st.trip = null; render(); window.scrollTo(0, st.tripScroll || 0); }
function renderTrip(data, f, t) {
  const trips = buildTrips(data);
  const tr = trips[st.trip];
  if (!tr) { st.trip = null; return renderDay(); }
  let h = '<div class="datenav tripnav"><button onclick="closeTrip()">◀</button><b>#' + tr.no + ' · ' + esc(tr.store || '가게 미확인') + '</b><span style="width:42px"></span></div>';
  h += '<div class="card" style="padding:10px"><div id="tripmap" style="height:300px;border-radius:12px;display:grid;place-items:center;color:var(--sub);font-size:13px">지도 불러오는 중…</div></div>';
  h += '<div class="card"><h2>주소</h2>' +
    '<div class="store"><div><div class="muted" style="font-size:12px">출발 · 가게</div><div class="nm">' + esc(tr.store || '-') + '</div><div class="muted">' + esc(tr.pickAddr || '주소 없음') + '</div></div></div>' +
    '<div class="store"><div><div class="muted" style="font-size:12px">도착 · 전달지</div><div class="nm">' + esc(tr.dropAddr || '주소 없음') + '</div></div></div>' +
    '<div class="muted" style="font-size:12px;margin-top:8px">전달지 주소는 오배달 확인용으로 폰에만 7일 보관되고 서버에는 올라가지 않아요.</div></div>';
  const row = (k, e, extra) => e ? '<tr><td>' + k + '</td><td>' + clockS(e.ts) + '</td><td>' + (extra || '') + '</td></tr>' : '';
  h += '<div class="card"><h2>진행</h2><table class="steps">' +
    row('콜', tr.offer, tr.offer && tr.offer.amount != null ? won(tr.offer.amount) : '') +
    row('수락', tr.accept, tr.offer && tr.accept ? '콜 후 ' + mins(tr.accept.ts - tr.offer.ts) : '') +
    row('조리완료', tr.ready, '') +
    (tr.prev ? '<tr><td>앞 배달 끝</td><td>' + clockS(tr.go) + '</td><td>#' + tr.prev.no + ' ' + esc(tr.prev.store || '') + ' 완료 후 출발</td></tr>' : '') +
    row('가게 도착', tr.arrive, tr.prev && tr.arrive ? '출발 후 ' + mins(tr.arrive.ts - tr.go) : tr.accept && tr.arrive ? '수락 후 ' + mins(tr.arrive.ts - tr.accept.ts) : '') +
    row('픽업', tr.pickup, tr.arrive && tr.pickup ? '대기 ' + mins(tr.pickup.ts - tr.arrive.ts) : '') +
    row('배달 완료', tr.deliver, tr.pickup && tr.deliver ? '이동 ' + mins(tr.deliver.ts - tr.pickup.ts) : '') +
    '</table>' + (tr.via.length ? '<div class="muted" style="font-size:12px;margin-top:6px">🛍️ 묶음: 가는 길에 ' + tr.via.map(x => '#' + x.no + ' ' + esc(x.store || '')).join(', ') + ' 먼저 배달 (' + tr.via.map(x => clock(x.deliver.ts)).join(', ') + ')</div>' : '');
  const track = JSON.parse(A.getTrack(String(tr.go - 30000), String(tr.end + 30000)));
  const km = pathKm(track, tr.go, tr.end);
  h += '<div class="grid" style="margin-top:12px">' + stat('배달료', tr.fare != null ? won(tr.fare) : '-') + stat('총 소요', tr.deliver ? mins(tr.end - tr.go) : '진행 중') + stat('이동', km > 0 ? km.toFixed(1) + 'km' : '-') + '</div></div>';
  setTimeout(() => drawTripMap(tr, track), 0);
  return h;
}
function drawTripMap(tr, track) {
  const box = document.getElementById('tripmap');
  if (!box) return;
  const pts = track.map(p => [p[1], p[2]]);
  const pick = [tr.arrive, tr.pickup].find(e => e && e.lat != null);
  const drop = tr.deliver && tr.deliver.lat != null ? tr.deliver : null;
  if (!pts.length && !pick && !drop) { box.textContent = 'GPS 기록이 없어요'; return; }
  loadNaver(() => {
    box.innerHTML = '';
    const map = new naver.maps.Map(box, { zoom: 15, center: pick ? LL(pick.lat, pick.lng) : LL(pts[0][0], pts[0][1]), scaleControl: false, mapDataControl: false });
    const bounds = new naver.maps.LatLngBounds();
    if (pts.length) { const path = pts.map(p => LL(p[0], p[1])); new naver.maps.Polyline({ map, path, strokeColor: '#F2611D', strokeWeight: 5, strokeOpacity: .9, strokeLineCap: 'round', strokeLineJoin: 'round' }); path.forEach(p => bounds.extend(p)); }
    const pin = (e, label, color) => { const p = LL(e.lat, e.lng); bounds.extend(p); new naver.maps.Marker({ map, position: p, icon: { content: '<div style="background:' + color + ';color:#fff;font:800 12px sans-serif;padding:5px 8px;border-radius:10px;border:2px solid #fff;box-shadow:0 2px 6px rgba(0,0,0,.3);white-space:nowrap">' + label + '</div>', anchor: new naver.maps.Point(20, 30) } }); };
    if (pick) pin(pick, '출발 · 가게', '#2563EB');
    if (drop) pin(drop, '도착 · 전달지', '#F2611D');
    for (const x of (tr.via || [])) if (x.deliver && x.deliver.lat != null) pin(x.deliver, '들름 · #' + x.no, '#6B7280');
    map.fitBounds(bounds, { top: 50, right: 40, bottom: 30, left: 40 });
  }, why => mapFail(box, why));
}
function moveDay(n) { st.trip = null; const nd = addDays(st.day, n); if (dayFrom(nd) <= Date.now()) { st.day = nd; render(); } }
function tapEvent(id, type, amount) {
  if (type === 'DELIVER') {
    const v = prompt('배달 금액 (원)', amount == null ? '' : String(amount));
    if (v !== null) { A.setAmount(String(id), v); render(); }
  } else if (confirm('이 기록(' + LABEL[type] + ')을 삭제할까요?')) {
    A.deleteEvent(String(id)); render();
  }
}

/* ================= 네이버 지도 ================= */
const NCP_KEY = '96863tzj8d';
let naverState = 'idle', naverWait = [];
function loadNaver(cb, fail) {
  if (window.naver && window.naver.maps && naverState === 'ok') return cb();
  naverWait.push([cb, fail]);
  if (naverState === 'loading') return;
  naverState = 'loading';
  const done = (ok, why) => { naverState = ok ? 'ok' : 'idle'; const w = naverWait; naverWait = []; w.forEach(x => ok ? x[0]() : x[1](why)); };
  const tryLoad = (param, next) => {
    window.navermap_authFailure = () => { if (next) { delete window.naver; next(); } else done(false, 'auth'); };
    const sc = document.createElement('script');
    sc.src = 'https://oapi.map.naver.com/openapi/v3/maps.js?' + param + '=' + NCP_KEY;
    sc.onload = () => setTimeout(() => { if (naverState === 'loading' && window.naver && naver.maps) done(true); }, 300);
    sc.onerror = () => done(false, 'net');
    document.head.appendChild(sc);
  };
  tryLoad('ncpKeyId', () => tryLoad('ncpClientId', null));
}
function mapFail(box, why) {
  box.innerHTML = '<div class="muted" style="margin-top:8px">' + (why === 'auth' ? '네이버 지도 인증에 실패했어요. 네이버 클라우드에 Web 서비스 URL(https://ko123tp-collab.github.io)이 등록돼 있는지 확인해 주세요.' : '지도를 불러오지 못했어요 (인터넷 연결 확인)') + '</div>';
}
function LL(lat, lng) { return new naver.maps.LatLng(lat, lng); }
function dotIcon(color, size) {
  size = size || 14;
  return { content: '<div style="width:' + size + 'px;height:' + size + 'px;border-radius:50%;background:' + color + ';border:2px solid #fff;box-shadow:0 1px 3px rgba(0,0,0,.35)"></div>', anchor: new naver.maps.Point(size / 2 + 2, size / 2 + 2) };
}
function camIcon(c, sel) {
  const col = c.confirmed ? '#E11D2E' : '#F59E0B';
  const sz = sel ? 40 : 32;
  return { content: '<div style="width:' + sz + 'px;height:' + sz + 'px;border-radius:50%;background:#fff;border:' + (sel ? 5 : 4) + 'px solid ' + col + ';display:grid;place-items:center;font:800 ' + (sel ? 14 : 12) + 'px sans-serif;color:#111;box-shadow:0 2px 6px rgba(0,0,0,.3)">' + (c.speed || '?') + '</div>', anchor: new naver.maps.Point(sz / 2, sz / 2) };
}
function showMap() {
  const box = document.getElementById('mapbox');
  box.innerHTML = '<div class="muted" style="margin-top:8px">지도 불러오는 중…</div>';
  const f = dayFrom(st.day), t = f + DAY;
  const track = JSON.parse(A.getTrack(String(f), String(t)));
  const data = load(f, t);
  if (!track.length && !data.events.some(e => e.lat != null)) { box.innerHTML = '<div class="muted" style="margin-top:8px">GPS 기록이 없어요</div>'; return; }
  loadNaver(() => {
    box.innerHTML = '<div id="map"></div>';
    const map = new naver.maps.Map('map', { zoom: 14, center: track.length ? LL(track[0][1], track[0][2]) : LL(37.497, 127.027), scaleControl: false, mapDataControl: false });
    const bounds = new naver.maps.LatLngBounds();
    let any = false;
    if (track.length) {
      const path = track.map(p => LL(p[1], p[2]));
      new naver.maps.Polyline({ map, path, strokeColor: '#F2611D', strokeWeight: 4, strokeOpacity: 0.85, strokeLineCap: 'round', strokeLineJoin: 'round' });
      path.forEach(p => bounds.extend(p)); any = true;
    }
    const color = { ARRIVE: '#2563EB', PICKUP: '#7C3AED', DELIVER: '#F2611D' };
    for (const e of data.events) {
      if (e.lat == null || !color[e.type]) continue;
      const m = new naver.maps.Marker({ map, position: LL(e.lat, e.lng), icon: dotIcon(color[e.type]) });
      const info = new naver.maps.InfoWindow({ content: '<div style="padding:8px 10px;font-size:13px">' + clock(e.ts) + ' ' + LABEL[e.type] + (storeName(data, e.store) ? '<br><b>' + esc(storeName(data, e.store)) + '</b>' : '') + '</div>', borderWidth: 0, disableAnchor: false });
      naver.maps.Event.addListener(m, 'click', () => info.getMap() ? info.close() : info.open(map, m));
      bounds.extend(LL(e.lat, e.lng)); any = true;
    }
    if (any) map.fitBounds(bounds, { top: 30, right: 30, bottom: 30, left: 30 });
  }, why => mapFail(box, why));
}

/* ================= 화면: 기간 ================= */
function periodRange() {
  const today = workDate(Date.now());
  if (st.mode === 'week') return [wkStart(today), today];
  if (st.mode === 'month') return [new Date(today.getFullYear(), today.getMonth(), 1), today];
  if (!st.from) { st.from = key(addDays(today, -13)); st.to = key(today); }
  return [parseKey(st.from), parseKey(st.to)];
}
function renderPeriod() {
  const [a, b] = periodRange();
  const n = Math.max(1, Math.round((b - a) / DAY) + 1);
  let h = '<div class="seg">' + [['week', '이번 주'], ['month', '이번 달'], ['custom', '기간 지정']].map(m =>
    '<button class="' + (st.mode === m[0] ? 'on' : '') + '" onclick="st.mode=\'' + m[0] + '\';render()">' + m[1] + '</button>').join('') + '</div>';
  if (st.mode === 'custom') {
    h += '<div class="card"><div class="row"><input type="date" value="' + st.from + '" onchange="st.from=this.value;render()"><span>~</span><input type="date" value="' + st.to + '" onchange="st.to=this.value;render()"></div></div>';
  }
  if (n > 400 || b < a) return h + '<div class="card empty">기간을 다시 골라 주세요</div>';
  const r = daily(a, n);
  const f = dayFrom(a), t = f + n * DAY;
  const s = stats(r.data, f, t);
  const worked = r.days.filter(x => x.s.work > 0);
  h += '<div class="card"><h2>' + dShort(a) + ' ~ ' + dShort(b) + '</h2><div class="grid">' +
    stat('근무일', worked.length + '일') + stat('총 근무', hmShort(s.work)) + stat('완료', s.c.DELIVER + '건') +
    stat('시간당', one(s.perHour) + '건') + (rm => stat('수입', won(rm.income)) + stat('시급', won(rm.hourly)))(recMoney(s, r.data.events)) +
    stat('콜 수', s.offers + '개') + stat('수락률', pct(s.acceptRate)) + stat('주행', kmf(s.km)) +
    '</div></div>';
  h += hourChart(s, '콜 많은 시간대 (근무 1시간당 콜)');
  if (!worked.length) return h + '<div class="card empty">이 기간에는 기록이 없어요</div>';
  const avgOph = worked.filter(x => x.s.offersPerHour != null).reduce((acc, x, _, arr) => acc + x.s.offersPerHour / arr.length, 0);
  h += '<div class="card"><h2>일별</h2><table><tr><th>날짜</th><th>근무</th><th>완료</th><th>시간당</th><th>km</th><th>콜 지수</th></tr>';
  for (const x of worked) {
    const idx = x.s.offersPerHour != null && avgOph > 0 ? Math.round(x.s.offersPerHour / avgOph * 100) : '-';
    h += '<tr class="click" onclick="goDay(\'' + key(x.date) + '\')"><td>' + dShort(x.date) + '</td><td>' + hmShort(x.s.work) + '</td><td>' + x.s.c.DELIVER +
      '</td><td>' + one(x.s.perHour) + '</td><td>' + (x.s.km ? Math.round(x.s.km) : '-') + '</td><td>' + idx + '</td></tr>';
  }
  h += '</table><div class="muted" style="margin-top:8px">여기서 콜 지수는 이 기간 평균을 100으로 본 값이에요. 날짜를 누르면 그날 상세로 가요.</div></div>';
  return h;
}
function goDay(k) {
  st.dayBack = st.tab === 'rec' && (st.recView === 'period' || st.recView === 'pay') ? { recView: st.recView, mode: st.mode, from: st.from, to: st.to, month: st.month, y: window.scrollY || 0 } : null;
  st.trip = null; st.day = parseKey(k); st.recView = 'day'; setTab('rec');
}

/* ================= 화면: 정산 ================= */
function renderPay() {
  const today = workDate(Date.now());
  if (!st.month) st.month = new Date(today.getFullYear(), today.getMonth(), 1);
  const m = st.month;
  const last = new Date(m.getFullYear(), m.getMonth() + 1, 0);
  const end = last > today ? today : last;
  const n = Math.max(0, Math.round((end - m) / DAY) + 1);
  const isThis = m.getFullYear() === today.getFullYear() && m.getMonth() === today.getMonth();
  let h = '<div class="datenav"><button onclick="moveMonth(-1)">◀</button><b>' + m.getFullYear() + '년 ' + (m.getMonth() + 1) + '월 정산</b><button onclick="moveMonth(1)" ' + (isThis ? 'disabled style="opacity:.3"' : '') + '>▶</button></div>';
  if (n === 0) return h + '<div class="card empty">기록이 없어요</div>';
  const r = daily(m, n);
  const f = dayFrom(m), t = f + n * DAY;
  const s = stats(r.data, f, t);
  const worked = r.days.filter(x => x.s.work > 0 || x.s.c.DELIVER > 0);
  h += '<div class="card"><div class="grid">' +
    (rm => stat('총 수입', won(rm.income)) + stat('완료', s.c.DELIVER + '건') + stat('평균 단가', won(rm.avg)) +
    stat('근무', hmShort(s.work)) + stat('시급', won(rm.hourly)))(recMoney(s, r.data.events)) + stat('주행', kmf(s.km)) +
    '</div>' + (s.unpaid > 0 ? '<div class="warn" style="margin-top:8px">금액 미입력 ' + s.unpaid + '건 — 일별 화면에서 입력하면 정확해져요.</div>' : '') + '</div>';
  if (!worked.length) return h + '<div class="card empty">이 달에는 기록이 없어요</div>';
  const dm = dispMode(), lab = dm === 'net' ? '(실수령)' : dm === 'gross' ? '(앱 금액)' : '';
  h += '<div class="card"><table><tr><th>날짜</th><th>건수</th><th>수입' + lab + '</th><th>평균단가</th><th>근무</th><th>시급</th></tr>';
  for (const x of worked) {
    const xf = dayFrom(x.date), rm = recMoney(x.s, r.data.events.filter(e => e.ts >= xf && e.ts < xf + DAY));
    h += '<tr class="click" onclick="goDay(\'' + key(x.date) + '\')"><td>' + dShort(x.date) + '</td><td>' + x.s.c.DELIVER + (x.s.unpaid > 0 ? '<span class="warn">*</span>' : '') +
      '</td><td>' + num(rm.income) + '</td><td>' + num(rm.avg) + '</td><td>' + hmShort(x.s.work) + '</td><td>' + num(rm.hourly) + '</td></tr>';
  }
  const rt = recMoney(s, r.data.events);
  h += '<tr class="total"><td>합계</td><td>' + s.c.DELIVER + '</td><td>' + num(rt.income) + '</td><td>' + num(rt.avg) + '</td><td>' + hmShort(s.work) + '</td><td>' + num(rt.hourly) + '</td></tr>';
  h += '</table><div class="muted" style="margin-top:8px">* 표시는 금액이 안 적힌 배달이 있는 날이에요.</div></div>';
  return h;
}
function moveMonth(n) { st.month = new Date(st.month.getFullYear(), st.month.getMonth() + n, 1); render(); }

/* ================= 화면: 가게 ================= */
function renameStore(id) {
  const data = load(0, 1);
  const cur = data.storeMap[id] ? data.storeMap[id].name : '';
  const v = prompt('가게 이름', cur);
  if (v && v.trim()) { A.renameStore(String(id), v.trim()); render(); }
}

