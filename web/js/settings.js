/* ================= 화면: 홈 ================= */
const CHEV = '<svg class="i chev" viewBox="0 0 24 24"><path d="m6 9 6 6 6-6"/></svg>';
function camSummary() {
  if (!A.getCameras) return '';
  const cams = JSON.parse(A.getCameras()), need = cams.filter(c => !c.confirmed).length;
  return (A.getCamAlert() ? '알림 켜짐' : '알림 꺼짐') + ' · 확인된 ' + (cams.length - need) + '곳' + (need ? ' · <span class="warn">위치 확인 필요 ' + need + '곳</span>' : '');
}
function captureCard(inSettings) {
  if (!A.captureStatus) return '';
  const c = JSON.parse(A.captureStatus());
  const anyOn = c.apps.some(a => a.on);
  const ready = c.enabled && anyOn && c.on;
  const open = inSettings || localStorage.getItem('capOpen') === '1';
  const summary = ready ? '<span class="badge b-hi">기록 중 · ' + num(c.count) + '개</span>' : '<span class="badge b-na">' + (!c.enabled ? '권한 필요' : !anyOn ? '앱 선택 필요' : '꺼짐') + '</span>';
  let h = inSettings ? '<div class="card"><div class="row between"><b>배달 화면 자동 인식</b>' + summary + '</div>' : '<div class="card"><div class="fold' + (open ? ' open' : '') + '" onclick="toggleCap()"><h2 style="margin:0">배달 화면 자동 인식</h2><div class="row">' + summary + CHEV + '</div></div>';
  if (!open) return h + '</div>';
  h += '<div class="muted" style="margin:10px 0 4px">운행 중에 고른 배달 앱의 화면 글자를 기록해요. 이 기록으로 수락·픽업·전달을 자동 인식하게 만들어요.</div>';
  h += '<div class="step"><span class="no' + (c.enabled ? ' done' : '') + '">' + (c.enabled ? '✓' : '1') + '</span><div style="flex:1"><div class="row between"><b>접근성 권한</b>' +
    (c.enabled ? '' : '<button class="btn pri" onclick="A.openAccessibilitySettings()">켜기</button>') + '</div>' +
    (c.enabled ? '' : '<div class="muted" style="margin-top:6px">설치된 앱 → \'Rider Log · 화면 읽기\'를 켜세요. 회색으로 막혀 있으면 <a href="#" onclick="A.openAppInfo();return false">앱 정보</a> → ⋮ → \'제한된 설정 허용\'을 먼저 누르세요.</div>') + '</div></div>';
  h += '<div class="step"><span class="no' + (anyOn ? ' done' : '') + '">' + (anyOn ? '✓' : '2') + '</span><div style="flex:1"><b>기록할 배달 앱</b>';
  if (!c.apps.length && c.hasBaemin === undefined) h += '<div class="muted" style="margin-top:6px">배민커넥트나 쿠팡이츠 배달 파트너를 한 번 열었다 오면 여기에 나타나요.</div>';
  for (const a of c.apps) {
    h += '<label class="row between" style="padding:8px 0 0"><span>' + esc(a.label || a.pkg) + '<span class="muted" style="display:block;font-size:12px">' + (a.auto ? '✅ 자동 인식돼요' : '🛠️ 화면 기록만 돼요 (자동 인식 준비 중)') + '</span></span><span class="sw"><input type="checkbox" ' + (a.on ? 'checked' : '') +
      ' onchange="A.setCaptureApp(\'' + esc(a.pkg) + '\',this.checked);render()"><span></span></span></label>';
  }
  if (c.hasBaemin === false && !c.apps.some(a => a.auto)) h += '<div class="row between" style="padding:8px 0 0;opacity:.5"><span>배민커넥트<span class="muted" style="display:block;font-size:12px">설치 안 됨 · 설치하면 여기서 켤 수 있어요</span></span></div>';
  if (c.hasCoupang === false && !c.apps.some(a => !a.auto)) h += '<div class="row between" style="padding:8px 0 0;opacity:.5"><span>쿠팡이츠 배달 파트너<span class="muted" style="display:block;font-size:12px">설치 안 됨 · 설치하면 여기서 켤 수 있어요</span></span></div>';
  h += '</div></div>';
  h += '<div class="step"><span class="no' + (c.on ? ' done' : '') + '">' + (c.on ? '✓' : '3') + '</span><div style="flex:1"><div class="row between"><b>화면 기록</b><label class="sw"><input type="checkbox" ' + (c.on ? 'checked' : '') + (anyOn && c.enabled ? '' : ' disabled') +
    ' onchange="A.setCaptureOn(this.checked);render()"><span></span></label></div></div></div>';
  h += '<div class="step" style="align-items:center"><span class="no">≡</span><div style="flex:1" class="row between"><span class="muted">' + num(c.count) + '개 · ' + (c.bytes / 1048576).toFixed(1) + 'MB</span>' +
    '<span class="row"><button class="btn" onclick="event.stopPropagation();if(confirm(\'화면 기록을 모두 지울까요?\')){A.clearCapture();render()}">지우기</button>' +
    '<button class="btn pri" onclick="A.exportCapture()">내보내기</button></span></div></div>';
  h += '<div class="muted" style="font-size:12px">전화번호·주소로 보이는 글자는 저장 전에 가려져요. 운행 중이 아닐 때와 고르지 않은 앱은 기록하지 않아요.</div>';
  h += capUploadBox(c);
  h += '</div>';
  return h;
}
function toggleCap() { localStorage.setItem('capOpen', localStorage.getItem('capOpen') === '1' ? '0' : '1'); render(); }

/* ================= 화면: 후면 단속 카메라 ================= */
let camMap = null, camMarkers = {}, camSel = null, camAddMode = false, camDirMode = null, camMoveMode = null;
/** 두 좌표 사이 진행 방향(°) */
function camBearing(la1, ln1, la2, ln2) {
  const r = Math.PI / 180, y = Math.sin((ln2 - ln1) * r) * Math.cos(la2 * r),
    x = Math.cos(la1 * r) * Math.sin(la2 * r) - Math.sin(la1 * r) * Math.cos(la2 * r) * Math.cos((ln2 - ln1) * r);
  return (Math.atan2(y, x) / r + 360) % 360;
}
/** la,lng 에서 deg 방향으로 m 미터 간 좌표 */
function camDest(la, ln, deg, m) {
  const r = Math.PI / 180, R = 6378137, d = m / R, b = deg * r, la1 = la * r, ln1 = ln * r,
    la2 = Math.asin(Math.sin(la1) * Math.cos(d) + Math.cos(la1) * Math.sin(d) * Math.cos(b)),
    ln2 = ln1 + Math.atan2(Math.sin(b) * Math.sin(d) * Math.cos(la1), Math.cos(d) - Math.sin(la1) * Math.sin(la2));
  return [la2 / r, ln2 / r];
}
function drawCamArrow(c) {
  const e = camDest(c.lat, c.lng, c.dir, 35);
  new naver.maps.Polyline({ map: camMap, path: [LL(c.lat, c.lng), LL(e[0], e[1])], strokeColor: '#16A34A', strokeWeight: 5, strokeOpacity: 0.9 });
  new naver.maps.Marker({ map: camMap, position: LL(e[0], e[1]), icon: dotIcon('#16A34A', 12), clickable: false });
}
function renderCams() {
  const cams = JSON.parse(A.getCameras());
  const need = cams.filter(c => !c.confirmed).length;
  const on = A.getCamAlert();
  let h = '<div class="card list" style="padding-top:4px;padding-bottom:4px">';
  h += item('후면 카메라 음성 알림', '카메라가 있는 길가 쪽으로 가까이 지나갈 때 "전방 50킬로, 후면 단속 카메라입니다", 지나가면 \'띠링\'. 제한속도를 3km 넘게 넘고 있으면 "속도를 줄이세요"를 붙이고, 카메라를 지나갈 때까지 줄이지 않으면 경고음이 계속 울려요.', '<label class="sw"><input type="checkbox" ' + (on ? 'checked' : '') + ' onchange="A.setCamAlert(this.checked)"><span></span></label>');
  h += item('미리 듣기', '', '<span class="row"><button class="btn" onclick="A.testVoice()">음성</button><button class="btn" onclick="A.testOverBeep&&A.testOverBeep()">과속음</button><button class="btn" onclick="A.testChime()">띠링</button></span>');
  h += '</div>';
  if (need) h += '<div class="card update"><b>위치 확인이 필요한 카메라 ' + need + '곳</b><div class="muted" style="margin-top:4px">드림라이더 캡처를 보고 위치를 대략 잡아 둔 거예요. <b style="color:#F59E0B">주황색</b> 카메라를 정확한 자리로 끌어다 놓으면 <b style="color:#E11D2E">빨간색</b>(확인됨)이 되고, 그때부터 알림이 울려요. 위치가 맞으면 눌러서 \'위치 맞음\'을 누르세요.</div></div>';
  const centers = cams.filter(c => c.confirmed && c.center);
  if (centers.length) h += '<div class="card update"><b>위치가 도로 중앙 같은 카메라 ' + centers.length + '곳</b><div class="muted" style="margin-top:4px">양방향 모두 비슷한 거리로 지나가서 방향을 못 가렸어요. 그래서 지금은 양쪽 다 울려요. 시간 날 때 <b>단속하는 쪽 길가</b>로 끌어 옮기면 반대편에선 안 울려요. (왕복 2차로처럼 좁은 길이면 그대로 둬도 돼요)</div><div class="muted" style="margin-top:6px">' + centers.map(c => esc(c.name)).join(' · ') + '</div></div>';
  h += '<div class="card" style="padding:10px"><div class="row between" style="margin-bottom:8px"><button class="btn" onclick="camLocate()">내 위치</button><button id="camAddBtn" class="btn' + (camAddMode ? ' pri' : '') + '" onclick="camToggleAdd()">' + (camAddMode ? '지도에서 위치를 누르세요' : '+ 카메라 추가') + '</button></div>' +
    '<div id="cammap" style="height:58vh;border-radius:12px;display:grid;place-items:center;color:var(--sub);font-size:13px">지도 불러오는 중…</div><div id="camsheet"></div></div>';
  h += '<div class="card"><h2>목록</h2>';
  for (const c of cams) {
    h += '<div class="store" onclick="camFocus(' + c.id + ')"><div><div class="nm">' + esc(c.name) + '</div><div class="muted">제한 ' + (c.speed || '?') + 'km · ' + (c.confirmed ? '<span style="color:var(--ok)">확인됨</span>' : '<span class="warn">확인 필요</span>') + ' · ' + camDirText(c) + '</div></div><svg class="i" viewBox="0 0 24 24" style="width:18px;height:18px;color:var(--faint)"><path d="m9 6 6 6-6 6"/></svg></div>';
  }
  h += '</div>';
  setTimeout(drawCamMap, 0);
  return h;
}
const DIRS = ['북', '북동', '동', '남동', '남', '남서', '서', '북서'];
function camDirText(c) {
  if (c.fixedDir && c.dir != null) return '<span style="color:var(--ok)">단속 방향 지정됨 · ' + DIRS[Math.round(c.dir / 45) % 8] + '쪽으로 갈 때만 알림</span>';
  if (c.dir != null) return '<span style="color:var(--ok)">' + DIRS[Math.round(c.dir / 45) % 8] + '쪽으로 갈 때만 알림</span>';
  if (c.center) return '<span class="warn">도로 중앙 같아요 · 양방향 알림</span>';
  if (c.passes) return '방향 학습 중 (' + c.passes + '번 지나감' + (c.both ? '' : ', 반대 방향 기록 필요') + ')';
  return '방향 학습 전 · 길가 가까이 지날 때만 알림';
}
function drawCamMap() {
  const box = document.getElementById('cammap');
  if (!box) return;
  loadNaver(() => {
    const cams = JSON.parse(A.getCameras());
    const center = camMap ? camMap.getCenter() : LL(37.4955, 127.0300);
    const zoom = camMap ? camMap.getZoom() : 13;
    camMap = new naver.maps.Map('cammap', { center, zoom, scaleControl: false, mapDataControl: false });
    camMarkers = {};
    for (const c of cams) {
      const m = new naver.maps.Marker({ map: camMap, position: LL(c.lat, c.lng), icon: camIcon(c, camSel === c.id), draggable: camMoveMode === c.id });
      naver.maps.Event.addListener(m, 'click', () => { if (camDirMode == null) camSelect(c.id); });
      naver.maps.Event.addListener(m, 'dragend', () => {
        if (camMoveMode !== c.id) return;
        const p = m.getPosition();
        A.updateCamera(String(c.id), JSON.stringify({ lat: p.lat(), lng: p.lng(), confirmed: true }));
        camMoveMode = null; camSel = c.id; render();
      });
      camMarkers[c.id] = m;
    }
    naver.maps.Event.addListener(camMap, 'click', e => {
      if (camDirMode != null) {
        const c = JSON.parse(A.getCameras()).find(x => x.id === camDirMode);
        if (c) A.setCamDir(String(camDirMode), String(Math.round(camBearing(c.lat, c.lng, e.coord.lat(), e.coord.lng()))));
        camSel = camDirMode; camDirMode = null; render(); return;
      }
      if (!camAddMode) { camSel = null; document.getElementById('camsheet').innerHTML = ''; return; }
      const id = A.addCamera(String(e.coord.lat()), String(e.coord.lng()), '50');
      camAddMode = false; camSel = Number(id); render();
    });
    const loc = A.lastLocation ? A.lastLocation() : '';
    if (loc) { const p = JSON.parse(loc); new naver.maps.Marker({ map: camMap, position: LL(p[0], p[1]), icon: dotIcon('#2563EB', 16), clickable: false }); }
    const selCam = cams.find(c => c.id === camSel);
    if (selCam && selCam.dir != null) drawCamArrow(selCam);
    if (camSel != null) camSelect(camSel);
  }, why => mapFail(box, why));
}
function camLocate() {
  const loc = A.lastLocation ? A.lastLocation() : '';
  if (!loc || !camMap) return alert('내 위치를 아직 모르겠어요. 운행을 한 번 시작하면 위치가 잡혀요.');
  const p = JSON.parse(loc); camMap.setCenter(LL(p[0], p[1])); camMap.setZoom(16);
}
function camToggleAdd() { camAddMode = !camAddMode; const b = document.getElementById('camAddBtn'); if (b) { b.className = 'btn' + (camAddMode ? ' pri' : ''); b.textContent = camAddMode ? '지도에서 위치를 누르세요' : '+ 카메라 추가'; } }
function camFocus(id) { camSel = id; window.scrollTo({ top: 0, behavior: 'smooth' }); camSelect(id, true); }
function camSelect(id, center) {
  const c = JSON.parse(A.getCameras()).find(x => x.id === id);
  if (!c || !camMap) return;
  camSel = id;
  Object.entries(camMarkers).forEach(([k, m]) => { const cc = JSON.parse(A.getCameras()).find(x => x.id === Number(k)); if (cc) m.setIcon(camIcon(cc, Number(k) === id)); });
  if (center) { camMap.setCenter(LL(c.lat, c.lng)); camMap.setZoom(17); }
  document.getElementById('camsheet').innerHTML = '<div style="padding:12px 2px 2px"><div class="row between"><b>' + esc(c.name) + '</b>' + (c.confirmed ? '<span class="badge b-hi">확인됨</span>' : '<span class="badge" style="background:#F59E0B22;color:#F59E0B">확인 필요</span>') + '</div>' +
    '<div class="muted" style="margin:6px 0 4px">위치·방향은 아래 버튼으로 바꿔요. 실수로 안 옮겨지게 평소엔 잠겨 있어요.</div>' +
    '<div class="muted" style="margin:0 0 10px;font-size:12px">' + camDirText(c) + '</div>' +
    '<div class="seg" style="margin-bottom:10px">' + [30, 40, 50, 60].map(v => '<button class="' + (c.speed === v ? 'on' : '') + '" onclick="camSet(' + id + ',{speed:' + v + '})">' + v + 'km</button>').join('') + '</div>' +
    '<div class="row" style="flex-wrap:wrap">' + (c.confirmed ? '' : '<button class="btn pri" onclick="camSet(' + id + ',{confirmed:true})">위치 맞음</button>') +
    '<button class="btn" onclick="camMove(' + id + ')">위치 옮기기</button>' +
    '<button class="btn" onclick="camDir(' + id + ')">방향 지정</button>' +
    (c.fixedDir ? '<button class="btn" onclick="camClearDir(' + id + ')">자동 학습으로</button>' : '') +
    '<button class="btn" onclick="camRename(' + id + ')">이름 변경</button><button class="btn" style="color:var(--bad)" onclick="camDel(' + id + ')">삭제</button></div></div>';
}
function camSet(id, o) { A.updateCamera(String(id), JSON.stringify(o)); render(); }
function camRename(id) { const c = JSON.parse(A.getCameras()).find(x => x.id === id); const v = prompt('카메라 이름', c ? c.name : ''); if (v && v.trim()) camSet(id, { name: v.trim() }); }
function camDel(id) { if (confirm('이 카메라를 삭제할까요?')) { A.deleteCamera(String(id)); camSel = null; render(); } }
function camMove(id) { camMoveMode = id; camDirMode = null; const m = camMarkers[id]; if (m && m.setDraggable) m.setDraggable(true); const s = document.getElementById('camsheet'); if (s) s.innerHTML = '<div style="padding:12px 2px"><b>위치 옮기기</b><div class="muted" style="margin:6px 0">지도에서 마커를 끌어 정확한 자리에 놓으세요. 놓으면 저장돼요.</div><button class="btn" onclick="camCancelMove(' + id + ')">취소</button></div>'; }
function camCancelMove(id) { camMoveMode = null; const m = camMarkers[id]; if (m && m.setDraggable) m.setDraggable(false); camSelect(id); }
function camDir(id) { camDirMode = id; camMoveMode = null; const s = document.getElementById('camsheet'); if (s) s.innerHTML = '<div style="padding:12px 2px"><b>방향 지정</b><div class="muted" style="margin:6px 0">차가 가는(단속당하는) 쪽 도로를 지도에서 한 번 누르세요. 그 방향으로 갈 때만 알림이 울려요.</div><button class="btn" onclick="camDirMode=null;render()">취소</button></div>'; }
function camClearDir(id) { A.clearCamDir(String(id)); render(); }

/* ================= 화면: 설정 ================= */
function item(title, desc, right) {
  return '<div class="item"><div style="flex:1"><div class="tt">' + title + '</div>' + (desc ? '<div class="ds">' + desc + '</div>' : '') + '</div>' + (right || '') + '</div>';
}
/* ---------- 기본 설정 (배포용: 처음 실행 때도 이걸로) ---------- */
function appInfo() { try { return A.appInfo ? JSON.parse(A.appInfo()) : { share: false }; } catch (e) { return { share: false }; } }
function mSettings() { try { return JSON.parse(A.moneyState()).settings || {}; } catch (e) { return {}; } }
function mgName() { try { const S = (st.mc && st.mc.M && st.mc.M.settings) || {}; return S.bankName || (appInfo().share ? '통장' : '새마을금고'); } catch (e) { return '새마을금고'; } }
const POT_ICONS = ['🎯', '✈️', '🎁', '🏍️', '🎮', '📚', '💊', '🐾', '🧧'];
/** 설정의 금고 이름·꺼 둔 금고·목적 금고를 POTS 에 반영 */
function applyPotLabels(S) {
  const apps = S.potApps || {};
  for (const k of ['fixed', 'living', 'off', 'cash']) if (apps[k]) POTS[k].app = apps[k];
  for (const k of Object.keys(POTS)) if (/^x\d$/.test(k)) delete POTS[k];
  for (const x of (S.extraPots || [])) if (/^x[1-9]$/.test(x.id)) POTS[x.id] = { app: x.app || x.name, name: x.name || '목적 금고', icon: x.icon || '🎯', extra: true };
}
function potOff(S, k) { return (S.potOff || []).indexOf(k) >= 0; }
function setMoney(patch) { if (A.moneySettings) A.moneySettings(JSON.stringify(patch)); st.mc = null; render(); }
/* 소리 스위치: 음성 비서와 따로 켜고 끄는 단속카메라 경고·게임 효과음 */
function soundItems() {
  const cam = A.getCamAlert ? A.getCamAlert() : true;
  const gc = A.getGameChime ? A.getGameChime() : true;
  const sw = (on, fn) => '<label class="sw"><input type="checkbox" ' + (on ? 'checked' : '') + ' onchange="' + fn + '(this.checked);render()"><span></span></label>';
  return item('🚨 단속카메라 경고', '카메라에 다가가면 음성, 과속이면 줄일 때까지 경고음, 지나가면 \'띠링\'. 음성 비서를 꺼도 따로 켜 둘 수 있어요.',
      '<div class="row" style="gap:6px"><button class="btn" onclick="A.testVoice&&A.testVoice()">들어보기</button>' + sw(cam, 'A.setCamAlert') + '</div>') +
    item('🎮 게임 효과음', '퀘스트·레벨·보스 달성 때 \'띠링\'.', '<div class="row" style="gap:6px"><button class="btn" onclick="A.testChime&&A.testChime()">들어보기</button>' + sw(gc, 'setGameChime') + '</div>');
}
/* 배포용: AI 목소리(서버를 거침, 키 입력 없음) */
function serverVoiceItem() {
  if (!A.voiceState) return '';
  const v = JSON.parse(A.voiceState());
  if (!v.server) return '';
  const note = !v.ready ? '기록 공유를 켜고 승인을 받으면 나와요. 그 전에는 폰 기본 목소리로 말해요.'
    : v.on ? '카메라 경고와 목표 안내를 자연스러운 목소리로 말해요. 인터넷이 안 되면 폰 기본 목소리로 말해요. 읽을 문장만 서버와 구글로 보내요.'
    : '꺼짐 · 폰 기본 목소리로 말해요.';
  return item('🗣️ AI 목소리', note, '<div class="row" style="gap:6px">' + (v.ready && v.on ? '<button class="btn" onclick="serverVoiceTest()">들어보기</button>' : '') +
    (v.ready ? '<label class="sw"><input type="checkbox" ' + (v.on ? 'checked' : '') + ' onchange="A.voiceSet(JSON.stringify({on:this.checked}));render()"><span></span></label>' : '') + '</div>');
}
function serverVoiceTest() {
  const v = JSON.parse(A.voiceState());
  st.voicePending = null; st.serverTest = 1;
  A.voicePreview(v.name, String(v.rate), '전방 50킬로, 후면 단속 카메라입니다.');
}
function setGameChime(on) { if (A.setGameChime) A.setGameChime(on); else window._gc = on; }
function basicCard() {
  if (!A.moneyState) return '';
  const S = mSettings(), info = appInfo();
  let home = {}; try { home = JSON.parse(A.getHome ? A.getHome() : '{}'); } catch (e) {}
  const sp = A.speakOn ? A.speakOn() : true;
  let h = '<div class="sec">기본 설정</div><div class="card list" style="padding-top:4px;padding-bottom:4px">';
  h += item('🏠 집 위치', home.lat ? '설정됨 · ' + home.lat.toFixed(4) + ', ' + home.lng.toFixed(4) + ' (집 근처 20분 계약 등에 써요)' : '아직 안 정했어요. 정하면 집 근처 기능이 켜져요.',
    '<div class="row" style="gap:6px"><button class="btn" onclick="homeHere()">지금 위치</button><button class="btn" onclick="homePick()">지도</button></div>');
  if (!info.share) h += item('🏦 주거래 통장 이름', '정산이 들어오는 통장 (화면에 보이는 이름): ' + esc(S.bankName || '통장'), '<button class="btn" onclick="const v=prompt(\'통장 이름 (예: 국민은행, 토스뱅크)\',\'' + esc(S.bankName || '') + '\');if(v)setMoney({bankName:v.slice(0,12)})">바꾸기</button>');
  h += item('🎙️ 음성 비서', '운행 중 목표·콜사·퇴근을 말로 알려 줘요.', '<label class="sw"><input type="checkbox" ' + (sp ? 'checked' : '') + ' onchange="A.setSpeakOn&&A.setSpeakOn(this.checked);render()"><span></span></label>');
  h += soundItems() + (info.share ? serverVoiceItem() : '');
  h += '</div>';
  if (info.share) return h; // 지인용: 집 위치·소리만 (금고·통장·저축 방식 없음)
  // 금고
  const apps = Object.assign({ fixed: '금고1', living: '금고2', off: '금고3', cash: '금고4' }, S.potApps || {});
  const roles = [['fixed', '💳', '고정비', '월세·보험처럼 정해진 돈을 모아 둬요 (끌 수 없어요)', false], ['living', '🛒', '생활비', '장보기·생필품 돈', true], ['off', '🥕', '휴무 용돈', '쉬는 날 마음 편히 쓸 돈', true], ['cash', '💵', '저축', '흑자를 모으는 곳 (끌 수 없어요)', false]];
  h += '<div class="sec">금고 (돈을 나눠 두는 곳)</div><div class="card list" style="padding-top:4px;padding-bottom:4px">';
  h += '<div class="muted" style="font-size:12px;padding:8px 0">금고마다 돈이 실제로 있는 곳 이름을 적어 두세요 (예: 카카오페이, 토스 모으기, 현금 봉투). 정산이 들어오면 앱이 금고마다 얼마씩 옮기라고 알려 줘요.</div>';
  for (const r of roles) {
    const off = potOff(S, r[0]);
    h += item(r[1] + ' ' + esc(apps[r[0]]) + ' <small class="muted">· ' + r[2] + '</small>', r[3] + (off ? ' · <b>꺼짐</b>' : ''),
      '<div class="row" style="gap:6px"><button class="btn" onclick="potRename(\'' + r[0] + '\')">이름</button>' + (r[4] ? '<button class="btn" onclick="potToggle(\'' + r[0] + '\')">' + (off ? '켜기' : '끄기') + '</button>' : '') + '</div>');
  }
  for (const x of (S.extraPots || [])) h += item((x.icon || '🎯') + ' ' + esc(x.app || x.name) + ' <small class="muted">· ' + esc(x.name || '목적 금고') + '</small>', '직접 만든 목적 금고 (자동으로 나눠 담지는 않아요)', '<div class="row" style="gap:6px"><button class="btn" onclick="extraEdit(\'' + x.id + '\')">이름</button><button class="btn" onclick="extraDel(\'' + x.id + '\')">삭제</button></div>');
  h += '<button class="btn" style="width:100%;margin:8px 0" onclick="extraAdd()">＋ 목적 금고 추가 (여행비·장비 등)</button>';
  h += '</div>';
  // 저축 방식
  const park = S.saveMode === 'park';
  h += '<div class="sec">저축 방식</div><div class="card list" style="padding-top:4px;padding-bottom:4px">';
  h += '<div style="padding:10px 0"><div class="seg" style="margin:0"><button class="' + (!park ? 'on' : '') + '" onclick="setMoney({saveMode:\'pot\'})">저축 금고로 옮기기</button><button class="' + (park ? 'on' : '') + '" onclick="parkSetup()">파킹통장 → 현금 봉투</button></div>' +
    '<div class="muted" style="font-size:12px;margin-top:8px">' + (park ? '흑자를 파킹통장(' + esc(S.parkName || '-') + ')으로 보냈다가, 꺼내서 현금으로 뽑으면 봉투에 넣은 걸로 기록해요.' : '흑자를 ' + esc(apps.cash) + '(으)로 옮기라고 알려 줘요. 제일 간단한 방식이에요.') + '</div></div>';
  h += '</div>';
  if (info.share && !S.setupDone) h += '<button class="btn pri" style="width:100%;margin:4px 0 14px" onclick="setMoney({setupDone:true});setTab(\'home\')">✅ 기본 설정 끝</button>';
  return h;
}
function potRename(k) {
  const S = mSettings(), apps = Object.assign({ fixed: '금고1', living: '금고2', off: '금고3', cash: '금고4' }, S.potApps || {});
  const v = prompt('이 금고는 실제로 어디에 있나요? (예: 카카오페이, 토스 모으기, 현금 봉투)', apps[k] || ''); if (!v) return;
  apps[k] = v.slice(0, 12); setMoney({ potApps: apps });
}
function potToggle(k) {
  const S = mSettings(), a = (S.potOff || []).slice(), i = a.indexOf(k);
  if (i >= 0) a.splice(i, 1); else { if (!confirm((POTS[k] ? POTS[k].name : k) + ' 금고를 끌까요?\n끄면 그 몫은 옮기지 않고 ' + (S.bankName || '통장') + '에 그대로 둬요.')) return; a.push(k); }
  setMoney({ potOff: a });
}
function extraAdd() {
  const S = mSettings(), list = (S.extraPots || []).slice();
  const used = list.map(x => x.id), id = ['x1', 'x2', 'x3', 'x4', 'x5', 'x6', 'x7', 'x8', 'x9'].find(x => used.indexOf(x) < 0);
  if (!id) return alert('목적 금고는 9개까지 만들 수 있어요');
  const name = prompt('무슨 돈을 모으는 금고예요? (예: 여행비, 바이크 정비)'); if (!name) return;
  const app = prompt('돈이 실제로 있는 곳 (예: 토스 모으기, 현금 봉투)', '') || name;
  list.push({ id, name: name.slice(0, 12), app: app.slice(0, 12), icon: POT_ICONS[list.length % POT_ICONS.length] });
  setMoney({ extraPots: list });
}
function extraEdit(id) {
  const S = mSettings(), list = (S.extraPots || []).slice(), x = list.find(y => y.id === id); if (!x) return;
  const name = prompt('무슨 돈을 모으는 금고예요?', x.name || ''); if (!name) return;
  x.name = name.slice(0, 12); x.app = (prompt('돈이 실제로 있는 곳', x.app || '') || x.app || name).slice(0, 12);
  setMoney({ extraPots: list });
}
function extraDel(id) {
  const C = moneyCtx(), b = (C.M.pots && C.M.pots[id]) || 0;
  if (b !== 0 && !confirm('이 금고 기록에 ' + num(b) + '원이 남아 있어요. 그래도 지울까요?\n(기록만 지워져요. 실제 돈은 직접 옮겨 주세요)')) return;
  if (b === 0 && !confirm('이 목적 금고를 지울까요?')) return;
  const S = mSettings(); setMoney({ extraPots: (S.extraPots || []).filter(x => x.id !== id) });
}
function parkSetup() {
  const S = mSettings();
  const v = prompt('파킹통장(저축용 통장)이 알림에 찍히는 이름을 적어 주세요.\n예: ' + mgName() + ' "MG더드림박스", 다른 은행은 그 통장 이름', S.parkName || ''); if (!v) return;
  setMoney({ saveMode: 'park', parkName: v.trim().slice(0, 20) });
}
function myLoc() { try { const v = JSON.parse((A.lastLocation && A.lastLocation()) || 'null'); if (Array.isArray(v)) return { lat: v[0], lng: v[1], acc: v[2] }; return v || {}; } catch (e) { return {}; } }
function homeHere() {
  const l = myLoc();
  if (!l.lat) return alert('지금 위치를 아직 못 잡았어요. 위치(GPS)를 켜고 잠깐 뒤에 다시 눌러 주세요.\n또는 "지도"로 직접 골라 주세요.');
  if (!confirm('지금 위치를 집으로 할까요?')) return;
  A.setHome(String(l.lat), String(l.lng)); render();
}
function homePick() {
  let home = {}; try { home = JSON.parse(A.getHome ? A.getHome() : '{}'); } catch (e) {}
  const l = myLoc();
  const c0 = home.lat ? home : l.lat ? l : { lat: 37.5665, lng: 126.978 };
  const box = document.createElement('div');
  box.className = 'msheet'; box.innerHTML = '<div class="in"><b style="font-size:17px">🏠 집 위치 고르기</b><div class="muted" style="font-size:12px;margin:4px 0 8px">지도를 눌러서 집 위치에 핀을 꽂아 주세요.</div><div id="homemap" style="height:55vh;border-radius:12px"></div><div class="row" style="margin-top:10px;gap:8px"><button class="btn pri" style="flex:1" id="homeok">저장</button><button class="btn" id="homeno">닫기</button></div></div>';
  document.body.appendChild(box);
  let pick = home.lat ? { lat: home.lat, lng: home.lng } : null;
  box.querySelector('#homeno').onclick = () => box.remove();
  box.querySelector('#homeok').onclick = () => { if (!pick) return alert('지도를 눌러서 위치를 골라 주세요'); A.setHome(String(pick.lat), String(pick.lng)); box.remove(); render(); };
  loadNaver(() => {
    const map = new naver.maps.Map('homemap', { center: LL(c0.lat, c0.lng), zoom: 15 });
    let mk = pick ? new naver.maps.Marker({ map, position: LL(pick.lat, pick.lng) }) : null;
    naver.maps.Event.addListener(map, 'click', e => { pick = { lat: e.coord.y, lng: e.coord.x }; if (mk) mk.setPosition(e.coord); else mk = new naver.maps.Marker({ map, position: e.coord }); });
  }, why => mapFail(document.getElementById('homemap'), why));
}



/* ----- 인식 개선용 화면 기록 보내기 (배포용) ----- */
function capUploadBox(c) {
  if (!appInfo().share || !A.captureUploadInfo) return '';
  let I = {}; try { I = JSON.parse(A.captureUploadInfo()); } catch (e) {}
  c = c || {};
  let h = '<div style="margin-top:12px;padding-top:12px;border-top:1px solid var(--line)"><b>📤 인식 개선용 화면 기록 보내기</b>' +
    '<div class="muted" style="font-size:12px;margin:4px 0 8px;line-height:1.6">쌓인 화면 기록을 앱을 만든 사람에게 보내면, 자동 인식이 잘 안 되는 부분(쿠팡이츠 인식, 내 폰에서 놓치는 화면 등)을 고치는 데 써요. 보낸 기록은 폰에서 지워져요.</div>';
  const n = I.files || 0;
  if (I.busy) h += '<div class="muted">보내는 중이에요…</div>';
  else h += '<div class="row between"><span class="muted" style="font-size:13px">' + (n ? '보낼 기록 ' + n + '일치 · ' + num(I.lines || 0) + '개 · ' + ((I.bytes || 0) / 1048576).toFixed(1) + 'MB' : '아직 보낼 기록이 없어요') + '</span>' +
    '<button class="btn' + (n ? ' pri' : '') + '" ' + (n ? '' : 'disabled style="opacity:.45" ') + 'onclick="event.stopPropagation();capUpload(' + n + ',' + (I.lines || 0) + ')">보내기</button></div>';
  if (!n && !I.busy) {
    const miss = [];
    if (!c.enabled) miss.push('접근성 권한이 꺼져 있어요');
    if (!(c.apps || []).some(a => a.on)) miss.push('기록할 배달 앱이 하나도 켜져 있지 않아요');
    if (!c.on) miss.push('화면 기록 스위치가 꺼져 있어요');
    if (!c.running) miss.push('운행 중일 때만 기록이 쌓여요');
    else if ((c.count || 0) > 0) miss.push('오늘 기록은 운행을 마친 뒤에 보낼 수 있어요');
    h += '<div class="muted" style="font-size:12px;margin-top:6px;line-height:1.6">' + (miss.length ? '기록이 쌓이려면: ' + miss.map(esc).join(' · ') : '운행하면서 기록이 쌓이면 여기서 보낼 수 있어요.') + '</div>';
  }
  if (I.last) h += '<div class="muted" style="font-size:12px;margin-top:6px">마지막: ' + esc(I.last) + '</div>';
  return h + (n ? '<div class="muted" style="font-size:11px;margin-top:6px">운행 중에는 오늘 기록은 빼고 보내요.</div>' : '') + '</div>';
}
function capUpload(files, lines) {
  const ok = confirm('[화면 기록 보내기]\n\n' + files + '일치, 화면 ' + lines.toLocaleString('ko-KR') + '개를 앱을 만든 사람에게 보내요.\n\n들어 있는 것: 배달 앱(배민커넥트·쿠팡이츠) 화면에 보이던 글자와 버튼 구조, 시각\n이미 가려진 것: 전화번호, 주소로 보이는 글자\n\n자동 인식을 고치는 데만 쓰고, 보낸 기록은 폰에서 지워져요.\n보낼까요?');
  if (!ok) return;
  A.captureUpload(); setTimeout(render, 500);
}
/* ----- 패치노트 ----- */
const NOTES_URL = 'https://ko123tp-collab.github.io/riderlog-app/notes.json';
function loadNotes() {
  if (st.notesLoading) return; st.notesLoading = 1;
  fetch(NOTES_URL + '?t=' + Date.now(), { cache: 'no-store' }).then(r => r.json()).then(j => { st.notes = j.versions || []; checkNotesPopup(); if (st.tab === 'home' || st.tab === 'settings') render(); }).catch(() => { st.notesLoading = 0; });
}
function notesFor(from, to) {
  if (!st.notes) return [];
  const aud = appInfo().share ? 'share' : 'personal';
  const ok = f => !f || f === 'all' || f === aud;
  return st.notes.filter(v => v.v > from && v.v <= to && ok(v.for))
    .map(v => ({ v: v.v, date: v.date, items: (v.items || []).filter(i => ok(i.for)) })).filter(v => v.items.length).sort((a, b) => b.v - a.v);
}
const NOTE_T = { new: '새로 생긴 것', change: '바뀐 것', fix: '고친 것' };
function notesHtml(list, small) {
  return list.map(v => {
    let h = '<div style="margin-top:' + (small ? 8 : 14) + 'px"><div class="row between"><b style="font-size:' + (small ? 13 : 15) + 'px">v1.0.' + v.v + '</b><span class="muted" style="font-size:12px">' + esc(v.date || '') + '</span></div>';
    for (const t of ['new', 'change', 'fix']) {
      const it = v.items.filter(i => (i.t || 'change') === t); if (!it.length) continue;
      h += '<div class="muted" style="font-size:12px;margin-top:6px;font-weight:700">' + NOTE_T[t] + '</div><ul style="margin:4px 0 0;padding-left:18px;font-size:' + (small ? 12.5 : 13.5) + 'px;line-height:1.6">' + it.map(i => '<li>' + esc(i.text) + '</li>').join('') + '</ul>';
    }
    return h + '</div>';
  }).join('');
}
function notesSeen() { try { return +(localStorage.getItem('notesSeen') || 0); } catch (e) { return 0; } }
function setNotesSeen(v) { try { localStorage.setItem('notesSeen', String(v)); } catch (e) {} }
function checkNotesPopup() {
  const info = appInfo(), cur = +info.version || 0; if (!cur || !st.notes) return;
  let seen = notesSeen();
  if (!seen) {
    if (info.fresh) { setNotesSeen(cur); return; }
    // 이 기능 전에 설치한 사람: 설치한 날 이후 바뀐 내용을 보여 줌
    const day = info.installed ? key(workDate(+info.installed)) : '';
    const before = st.notes.filter(v => day && v.date && v.date < day).map(v => v.v);
    seen = before.length ? Math.max(...before) : cur - 1;
  }
  if (cur <= seen) return;
  const list = notesFor(seen, cur);
  if (!list.length) { setNotesSeen(cur); return; }
  st.notesPop = list;
}
function notesPopup() {
  if (!st.notesPop) return '';
  return '<div class="msheet" onclick="if(event.target===this)closeNotesPopup()"><div class="in" style="max-height:80vh;overflow:auto"><div style="font-size:34px;text-align:center">🎉</div><b style="font-size:18px;display:block;text-align:center">v1.0.' + st.notesPop[0].v + '(으)로 업데이트됐어요</b><div class="muted" style="text-align:center;font-size:13px">이번에 바뀐 내용이에요</div>' +
    notesHtml(st.notesPop) + '<button class="btn pri" style="width:100%;margin-top:16px" onclick="closeNotesPopup()">확인</button></div></div>';
}
function closeNotesPopup() { setNotesSeen(+appInfo().version || 0); st.notesPop = null; render(); }
function notesSheet() {
  const list = notesFor(0, 1e9);
  return '<div class="msheet" onclick="if(event.target===this){st.notesAll=0;render()}"><div class="in" style="max-height:85vh;overflow:auto"><b style="font-size:18px">📜 패치노트</b>' +
    (list.length ? notesHtml(list) : '<div class="muted" style="margin-top:10px">패치노트를 불러오지 못했어요. 인터넷 연결을 확인해 주세요.</div>') +
    '<button class="btn" style="width:100%;margin-top:16px" onclick="st.notesAll=0;render()">닫기</button></div></div>';
}
/* ----- 내 리포트 (배포용) ----- */
function repInfo() { if (!A.reportInfo) return null; try { return JSON.parse(A.reportInfo()); } catch (e) { return null; } }
function repMD(d) { const x = parseKey(d); return (x.getMonth() + 1) + '/' + x.getDate(); }
function reportTopCard() {
  const R = repInfo(); if (!R || !R.available || !R.list.length) return '';
  const r = R.list[0]; if (r.date <= (R.seen || '')) return '';
  return '<div class="card update" onclick="openReport(0)" style="cursor:pointer"><div class="row between"><div><b>📊 새 리포트가 왔어요!</b><div class="muted" style="font-size:13px;margin-top:2px">' + repMD(r.date) + ' 운행 리포트' + (r.title ? ' · ' + esc(r.title) : '') + '</div></div><button class="btn pri" onclick="event.stopPropagation();openReport(0)">보기</button></div></div>';
}
function reportBottom() {
  const R = repInfo(); if (!R || !R.available || !R.list.length) return '';
  return '<div class="card" onclick="st.repList=1;render()" style="cursor:pointer"><div class="row between"><b>📁 지난 리포트 보기</b>' + CHEV + '</div><div class="muted" style="font-size:12px;margin-top:4px">매일 아침 어제 운행을 분석해서 보내 드려요 · ' + R.list.length + '개</div></div>';
}
function reportListSheet() {
  const R = repInfo(); if (!R) return '';
  let h = '<div class="msheet" onclick="if(event.target===this){st.repList=0;render()}"><div class="in"><div class="row between"><b style="font-size:18px">📁 내 리포트</b><button class="btn" onclick="A.reportFetch&&A.reportFetch()">새로고침</button></div><div class="list" style="margin-top:8px">';
  R.list.forEach((r, i) => { h += item('📊 ' + repMD(r.date) + ' 운행 리포트' + (r.date > (R.seen || '') ? ' <span class="badge b-hi">새</span>' : ''), esc(r.title || ''), '<button class="btn" onclick="openReport(' + i + ')">열기</button>'); });
  return h + '</div><button class="btn" style="width:100%;margin-top:12px" onclick="st.repList=0;render()">닫기</button></div></div>';
}
function openReport(i) {
  const R = repInfo(); if (!R || !R.list[i]) return;
  const r = R.list[i];
  if (A.reportSeen && r.date > (R.seen || '')) A.reportSeen(r.date);
  st.repList = 0; st.repOpen = r; render();
}
function openLatestReport() {
  const R = repInfo(); if (R && R.list.length) return openReport(0);
  if (A.reportFetch) { A.reportFetch(); setTimeout(() => { const R2 = repInfo(); if (R2 && R2.list.length) openReport(0); }, 2500); }
}
function reportView() {
  const r = st.repOpen; if (!r) return '';
  const fr = r.url.indexOf('/__freport/') > 0; // 지인 리포트 사본: 비공개라 브라우저로 안 엶
  return '<div class="rview"><div class="rvbar" style="display:flex;flex-direction:row;align-items:center;gap:8px;padding:10px 12px;border-bottom:1px solid var(--line)"><button class="btn" onclick="st.repOpen=null;render()">← 닫기</button><b style="flex:1;font-size:15px">' + (r.alias ? esc(r.alias) + ' · ' : '') + repMD(r.date) + ' 운행 리포트</b>' + (fr ? '' : '<button class="btn" onclick="' + (r.url.indexOf('/__report/') > 0 ? 'A.openReportLink&&A.openReportLink(\'' + esc(r.date) + '\')' : 'A.openExternal&&A.openExternal(\'' + esc(r.url) + '\')') + '">브라우저</button>') + '</div><iframe src="' + esc(r.url) + '" title="운행 리포트"></iframe></div>';
}
/* ----- 지인 리포트 사본 (개인용): 지인에게 보낸 리포트가 잘 갔는지 확인 ----- */
function frAll() { if (!A.freportInfo) return null; try { return JSON.parse(A.freportInfo()); } catch (e) { return null; } }
/* 지인 리포트 목록에서 마스터 브리핑(rider 'master', 2026-12-18)은 뺌 — 홈 '내 브리핑' 카드가 따로 보여 줌 */
/* 옛 목록(rider 없이 저장된 것)도 주소 끝 /master.html로 알아봄 */
function isMB(r) { return r.rider === 'master' || /\/master\.html$/.test(r.url || ''); }
function frInfo() { const R = frAll(); if (!R) return null; return Object.assign({}, R, { list: (R.list || []).filter(r => !isMB(r)) }); }
function mbInfo() { const R = frAll(); if (!R) return null; return { available: R.available, list: (R.list || []).filter(isMB) }; }
function mbSeen() { try { return localStorage.getItem('myBriefSeen') || ''; } catch (e) { return ''; } }
/* ----- 내 브리핑 (개인용, 2026-12-18): 07:27 브리핑의 웹 페이지 — 홈 맨 위 ----- */
function myBriefCard() {
  const R = mbInfo(); if (!R || !R.list.length) return '';
  const r = R.list[0], fresh = r.date > mbSeen();
  return '<div class="card' + (fresh ? ' update' : '') + '" onclick="openMyBrief(0)" style="cursor:pointer"><div class="row between"><div><b>📊 ' + (fresh ? '오늘 브리핑이 왔어요!' : '내 브리핑') + '</b><div class="muted" style="font-size:13px;margin-top:2px">' + repMD(r.date) + (r.title ? ' · ' + esc(r.title) : '') + '</div></div><button class="btn' + (fresh ? ' pri' : '') + '" onclick="event.stopPropagation();openMyBrief(0)">보기</button></div>' +
    (R.list.length > 1 ? '<div class="muted" style="font-size:12px;margin-top:8px" onclick="event.stopPropagation();st.mbList=1;render()">📁 지난 브리핑 ' + R.list.length + '개 ›</div>' : '') + '</div>';
}
function openMyBrief(i) {
  const R = mbInfo(); if (!R || !R.list[i]) return;
  const r = R.list[i];
  try { if (r.date > mbSeen()) localStorage.setItem('myBriefSeen', r.date); } catch (e) {}
  st.mbList = 0; st.repOpen = Object.assign({}, r, { alias: '내 브리핑' }); render();
}
function myBriefListSheet() {
  const R = mbInfo(); if (!R) return '';
  let h = '<div class="msheet" onclick="if(event.target===this){st.mbList=0;render()}"><div class="in"><div class="row between"><b style="font-size:18px">📁 지난 브리핑</b><button class="btn" onclick="A.freportFetch&&A.freportFetch()">새로고침</button></div><div class="list" style="margin-top:8px">';
  R.list.forEach((r, i) => { h += item('📊 ' + repMD(r.date) + ' 브리핑', esc(r.title || ''), '<button class="btn" onclick="openMyBrief(' + i + ')">열기</button>'); });
  return h + '</div><button class="btn" style="width:100%;margin-top:12px" onclick="st.mbList=0;render()">닫기</button></div></div>';
}
function freportTopCard() {
  const R = frInfo(); if (!R || !R.available || !R.list.length) return '';
  const d = R.list[0].date; if (d <= (R.seen || '')) return '';
  const names = R.list.filter(r => r.date === d).map(r => esc(r.alias || '지인')).join(' · ');
  return '<div class="card" onclick="openFRList()" style="cursor:pointer"><div class="row between"><div><b>👥 지인 리포트가 나갔어요</b><div class="muted" style="font-size:13px;margin-top:2px">' + repMD(d) + ' · ' + names + '</div></div><button class="btn" onclick="event.stopPropagation();openFRList()">보기</button></div></div>';
}
function freportBottom() {
  const R = frInfo(); if (!R || !R.available || !R.list.length) return '';
  return '<div class="card" onclick="openFRList()" style="cursor:pointer"><div class="row between"><b>👥 지인 리포트</b>' + CHEV + '</div><div class="muted" style="font-size:12px;margin-top:4px">지인들에게 보낸 데일리 리포트 · ' + R.list.length + '개</div></div>';
}
function openFRList() { const R = frInfo(); if (R && R.list.length && A.freportSeen) A.freportSeen(R.list[0].date); st.frList = 1; render(); }
function freportListSheet() {
  const R = frInfo(); if (!R) return '';
  let h = '<div class="msheet" onclick="if(event.target===this){st.frList=0;render()}"><div class="in"><div class="row between"><b style="font-size:18px">👥 지인 리포트</b><button class="btn" onclick="A.freportFetch&&A.freportFetch()">새로고침</button></div><div class="list" style="margin-top:8px">';
  if (!R.list.length) h += '<div class="muted" style="padding:12px 0">아직 사본이 없어요. 아침 7시 23분 리포트부터 여기에 쌓여요.</div>';
  R.list.forEach((r, i) => { h += item('📊 ' + repMD(r.date) + ' ' + esc(r.alias || '지인'), esc(r.title || ''), '<button class="btn" onclick="openFReport(' + i + ')">열기</button>'); });
  return h + '</div><button class="btn" style="width:100%;margin-top:12px" onclick="st.frList=0;render()">닫기</button></div></div>';
}
function openFReport(i) { const R = frInfo(); if (!R || !R.list[i]) return; st.frList = 0; st.repOpen = R.list[i]; render(); }
/** 배포용: 기록 공유 (동의해야 켜짐) */
function shareCard() {
  if (!A.getShare) return '';
  let S = {}; try { S = JSON.parse(A.getShare()); } catch (e) {}
  let h = '<div class="sec">기록 공유</div><div class="card list" style="padding-top:4px;padding-bottom:4px">';
  if (!S.on) {
    h += '<div style="padding:10px 0;font-size:13px;line-height:1.7">이 앱을 준 사람에게 <b>배달 기록을 보내 주는</b> 기능이에요. 지금은 <b>꺼져 있어서 아무것도 안 보내요.</b><br>켜려면 아래 버튼을 눌러 내용을 확인하고 동의해 주세요.</div>';
    h += '<button class="btn pri" style="width:100%;margin:4px 0 10px" onclick="shareConsent()">기록 공유 켜기</button>';
  } else {
    const t = S.last ? new Date(S.last).toLocaleString('ko-KR', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' }) : '-';
    h += item('📤 공유 중 · ' + esc(S.name || '-'), '마지막: ' + t + (S.status ? ' · ' + esc(S.status) : ''), '<button class="btn" onclick="A.shareNow();setTimeout(render,4000)">지금 보내기</button>');
    if (S.keyCode) h += item('🔐 기기 확인 코드 ' + esc(S.keyCode), S.keyState === 'approved' ? '승인 완료 · 리포트를 안전한 주소로 받아요' : '승인 대기 중 · 따로 하실 일은 없어요', '');
    h += item('📍 이동 경로(GPS)', S.gps ? '보내는 중 (언제든 끌 수 있어요)' : '안 보내요', '<label class="sw"><input type="checkbox" ' + (S.gps ? 'checked' : '') + ' onchange="shareGps(this.checked)"><span></span></label>');
    { const R = repInfo(); if (R) h += item('🔔 리포트 알림', '매일 아침 8시, 어제 운행 리포트가 오면 알려 드려요', '<label class="sw"><input type="checkbox" ' + (R.notify ? 'checked' : '') + ' onchange="A.setReportNotify(this.checked)"><span></span></label>'); }
    h += item('보내는 것', '운행 시간, 배달 건별 시각·단가·가게, 시간대별 주행 거리', '');
    h += item('안 보내는 것', '고객 주소, 메모, 가계부·은행 알림, 화면 기록 원본', '');
    h += '<button class="btn" style="width:100%;margin:8px 0" onclick="shareOff()">기록 공유 끄기</button>';
  }
  return h + '</div>';
}
function shareConsent() {
  const name = prompt('받는 사람이 알아볼 이름(별명)을 적어 주세요', ''); if (!name || !name.trim()) return;
  const ok = confirm('[기록 공유 동의]\n\n보내는 것:\n· 운행 시작·끝 시간\n· 배달 건별 시각, 종류(수락·픽업·완료), 단가, 가게 이름\n· 시간대별 주행 거리\n\n안 보내는 것:\n· 고객 주소, 메모\n· 가계부·은행 알림\n· 화면 기록 원본\n\n운행을 끝낼 때 자동으로 보내요. 설정에서 언제든 끌 수 있어요.\n동의할까요?');
  if (!ok) return;
  const gps = confirm('[이동 경로(GPS) 추가 동의]\n\n운행 중 이동 경로와 배달 위치 좌표도 같이 보낼까요?\n(동선 분석에 쓰여요. "취소"를 누르면 경로 없이 보내요)');
  A.setShare(true, name.trim(), gps); A.shareNow(); render();
}
function shareGps(on) {
  let S = {}; try { S = JSON.parse(A.getShare()); } catch (e) {}
  if (on && !confirm('운행 중 이동 경로와 배달 위치 좌표도 같이 보낼까요?')) return render();
  A.setShare(true, S.name || '', on); render();
}
function shareOff() {
  if (!confirm('기록 공유를 끌까요? 끄면 앞으로 아무것도 보내지 않아요.')) return;
  let S = {}; try { S = JSON.parse(A.getShare()); } catch (e) {}
  A.setShare(false, S.name || '', false); render();
}
/** 배포용 처음 실행: 홈 맨 위 안내 */
/** 배포용 처음 실행: 권한 안내 (필수: 정확한 위치, 알림(Android 13 이상), 배달 화면 자동 인식) */
function permState() { try { return A.permState ? JSON.parse(A.permState()) : null; } catch (e) { return null; } }
const PERM_NEED = [['location', '📍 정확한 위치', '운행 기록·주행 거리·가게 위치가 안 남아요', 'A.askPerms()'],
  ['notif', '🔔 알림', '운행 중 상태 알림과 보스·리포트 알림이 안 와요', 'A.askPerms()'],
  ['a11y', '🤖 배달 화면 자동 인식', '콜·픽업·완료가 자동으로 기록되지 않아요', 'A.openAccessibilitySettings()']];
function permMissing(p) { return PERM_NEED.filter(x => !(x[0] === 'notif' && !p.notifNeeded) && !p[x[0]]); }
function setupCard() {
  if (!A.moneyState || !appInfo().share) return '';
  const S = mSettings(), p = permState();
  if (S.setupDone) {
    // 이미 끝낸 사람: 필수 권한이 꺼지면 작은 경고만
    const miss = p ? permMissing(p) : [];
    return miss.length ? '<div class="card" onclick="setTab(\'settings\')" style="cursor:pointer"><b class="warn">' + miss.map(x => x[1].replace(/^\S+ /, '')).join(', ') + ' 권한이 꺼져 있어요</b></div>' : '';
  }
  let h = '<div class="card update"><b>👋 반가워요, 마스터!</b><div class="muted" style="font-size:12px;margin:6px 0 10px;line-height:1.6">아래 권한을 허용하면 배달 기록이 자동으로 쌓여요. 쉬는 요일은 목표 → 달력에서 정할 수 있어요.</div>';
  if (p) {
    for (const x of PERM_NEED) {
      if (x[0] === 'notif' && !p.notifNeeded) continue;
      h += item(x[1] + ' <small class="muted">필수</small>', p[x[0]] ? '<span style="color:var(--ok)">허용됨</span>' : x[2], p[x[0]] ? '' : '<button class="btn pri" onclick="' + x[3] + '">허용하러 가기</button>');
      if (x[0] === 'a11y' && !p.a11y && p.restrictedLikely) h += '<div class="muted" style="font-size:12px;margin:-2px 0 8px">회색으로 막혀 있으면: 앱 정보 → 오른쪽 위 ⋮ → 제한된 설정 허용 <button class="btn" style="padding:4px 8px" onclick="A.openAppInfo()">앱 정보</button></div>';
    }
    h += item('🔋 배터리 최적화 제외 <small class="muted">선택</small>', p.battery ? '허용됨' : '운행 중 기록이 끊기지 않게 해 줘요', p.battery ? '' : '<button class="btn" onclick="A.openBatterySettings()">열기</button>');
  }
  h += '<div class="row" style="margin-top:10px"><button class="btn" style="flex:1" onclick="setTab(\'settings\')">집 위치·소리 설정</button><button class="btn pri" style="flex:1" onclick="setupLater()">나중에 하기</button></div></div>';
  return h;
}
/* 지인용 가계부 기록 정리 안내 (지금은 앱에서 꺼 둠: ShareCleanup.ENABLED) */
function cleanupCard() {
  if (!appInfo().share || !A.shareCleanupState) return '';
  let s; try { s = JSON.parse(A.shareCleanupState()); } catch (e) { return ''; }
  if (!s.enabled || s.done || !s.ready) return '';
  return '<div class="card update"><b>가계부 기능이 정리됐어요</b><div class="muted" style="font-size:12px;margin:6px 0 10px;line-height:1.6">이번 버전부터 Rider Log는 배달 기록과 목표 달성에 집중해요. 그래서 은행 알림으로 기록하던 가계부 기능(거래 내역, 금고, 저축, 위시리스트, 장비비, 보상 금고, 배달권)을 없애고, 기기에 남아 있던 관련 기록도 지울게요.<br><b>고정비, 납부 기록, 휴무 요일과 날짜별 휴무는 그대로 남아요.</b> 목표 계산에 계속 쓰여요.<br>서버에 있는 배달 기록에는 영향이 없어요. 은행 알림 접근 권한도 더 이상 필요 없어요.</div>' +
    '<button class="btn pri" style="width:100%" onclick="const r=A.shareCleanupRun();if(r!==\'ok\'&&r!==\'done\')alert(\'정리하지 못했어요. 다음에 다시 안내할게요.\');render()">확인</button></div>';
}
function setupLater() {
  const p = permState(), miss = p ? permMissing(p) : [];
  if (miss.length) { alert('다음 권한이 없으면 앱이 정상적으로 동작하지 않아요:\n\n' + miss.map(x => '· ' + x[1].replace(/^\S+ /, '') + ': ' + x[2]).join('\n')); return; }
  setMoney({ setupDone: true });
}
/* 기록 저장소(rider.db) 버전·업데이트 전 백업 (진단용) */
function dbInfo() { try { return JSON.parse(A.dbInfo ? A.dbInfo() : '{}'); } catch (e) { return {}; } }
function dbInfoText() {
  const d = dbInfo();
  if (!d.version) return '정보 없음';
  const b = (d.backups || []).map(x => esc(x.name) + ' (' + (x.size / 1048576).toFixed(1) + 'MB)').join(', ');
  return 'v' + d.version + (b ? ' · 업데이트 전 백업: ' + b : '') + (d.blocked ? ' · <span class="warn">업데이트 미룸</span>' : '');
}
function dbBlockedCard() {
  const d = dbInfo();
  if (!d.blocked) return '';
  return '<div class="card update"><b>기록 저장소를 업데이트하지 못했어요</b><div class="muted" style="margin-top:4px">' +
    (d.blocked === 'no_space' ? '휴대폰 저장 공간이 부족해서 업데이트 전 백업을 만들 수 없었어요. 공간을 조금 비우고 앱을 다시 열어 주세요.' : '앱을 다시 열어 주세요. 다시 시도해요.') +
    ' 그동안 기록은 지금처럼 계속 저장돼요.</div></div>';
}
function renderSettings() {
  const mode = A.getTheme ? A.getTheme() : 'system';
  let h = basicCard() + '<div class="sec">화면</div><div class="card list" style="padding-top:6px;padding-bottom:6px">';
  h += '<div style="padding:10px 0"><div class="tt" style="font-weight:700;margin-bottom:8px">테마</div><div class="seg" style="margin:0">' +
    [['system', '시스템'], ['light', '라이트'], ['dark', '다크']].map(m => '<button class="' + (mode === m[0] ? 'on' : '') + '" onclick="setThemeMode(\'' + m[0] + '\')">' + m[1] + '</button>').join('') + '</div></div>';
  const dmode = dispMode();
  h += '<div style="padding:10px 0"><div class="tt" style="font-weight:700;margin-bottom:8px">금액 표시 기준</div><div class="seg" style="margin:0">' +
    [['legacy', '지금처럼'], ['net', '모두 실수령'], ['gross', '모두 앱 금액']].map(m => '<button class="' + (dmode === m[0] ? 'on' : '') + '" onclick="setMoney({display:\'' + m[0] + '\'})">' + m[1] + '</button>').join('') +
    '</div><div class="muted" style="font-size:12px;margin-top:6px">지금처럼: 홈은 실수령, 기록은 배달 앱 금액(세전)</div></div>';
  h += '</div>';
  h += '<div class="sec">운행</div><div class="card list" style="padding-top:4px;padding-bottom:4px">';
  if (A.zones) {   // 내 권역 (2026-12-09): 이번 주 권 내 수락률 계산용
    const zs = JSON.parse(A.zones()), cur = A.getZone();
    h += '<div style="padding:10px 0"><div class="tt" style="font-weight:700;margin-bottom:4px">내 권역</div><div class="ds" style="margin-bottom:8px">이번 주 권 내 수락률을 운행 화면·알림줄에 보여 줄 때 써요. 픽업지·도착지가 둘 다 이 권역 안인 콜만 수락률에 들어가요.</div><div class="seg" style="margin:0;flex-wrap:wrap">' +
      zs.concat(['']).map(z => '<button class="' + (cur === z ? 'on' : '') + '" onclick="A.setZone(\'' + z + '\');render()">' + (z ? esc(z) : '안 씀') + '</button>').join('') + '</div></div>';
  }
  h += item('후면 단속 카메라', camSummary(), '<button class="btn" onclick="setTab(\'cams\')">열기</button>');
  h += item('배터리 최적화 제외', '삼성 폰은 이걸 해야 운행 중 기록이 끊기지 않아요.', '<button class="btn" onclick="A.openBatterySettings()">열기</button>');
  h += '</div>';
  if (!appInfo().share) h += voiceCard() + secCard(); // 배포용(S): 운행 비서 없음, AI 목소리는 기본 설정의 스위치(서버 경유)
  h += '<div class="sec">배달 화면 자동 인식 · 화면 기록</div>' + captureCard(true);
  h += (appInfo().share ? shareCard() : syncCard()) + callIndexCard();
  h += '<div class="sec">데이터</div><div class="card list" style="padding-top:4px;padding-bottom:4px">';
  h += item('전체 데이터 내보내기', '운행·배달 기록 전체를 파일로 저장해요. 백업이나 분석에 쓰세요.', '<button class="btn" onclick="A.exportAll()">저장</button>');
  h += item('근무일 기준', '새벽 6시 전 기록은 전날 근무로 계산해요.', '');
  h += item('기록 저장소', dbInfoText(), '');
  h += '</div>';
  h += '<div class="sec">앱 정보</div><div class="card list" style="padding-top:4px;padding-bottom:4px">';
  const u = st.update;
  const ustat = !u ? '' : u.checking ? '확인 중…' : u.error ? '확인 실패 (인터넷 확인)' : u.available ? 'v' + u.latest + ' 업데이트 가능' : '최신 버전이에요';
  h += item('📜 패치노트', '버전마다 무엇이 바뀌었는지 볼 수 있어요', '<button class="btn" onclick="st.notesAll=1;loadNotes();render()">보기</button>');
  h += item('Rider Log v' + (A.version ? A.version() : '-'), ustat,
    (u && u.available) ? '<button class="btn pri" onclick="A.installUpdate()">업데이트</button>' : '<button class="btn" onclick="st.update={checking:true};render();A.checkUpdate&&A.checkUpdate()">확인</button>');
  h += '</div>';
  return h;
}
/* ----- AI 음성 (구글 클라우드 TTS · Chirp 3 HD) ----- */
const VOICES = ['Aoede', 'Kore', 'Leda', 'Zephyr', 'Despina', 'Sulafat', 'Achernar', 'Autonoe', 'Callirrhoe', 'Erinome', 'Gacrux', 'Laomedeia', 'Pulcherrima', 'Vindemiatrix'];
/* ----- 운행 비서 ----- */
function secCard() {
  if (!A.secState) return '';
  const s = JSON.parse(A.secState());
  const lv = [['0', '끄기'], ['1', '조용히'], ['2', '보통'], ['3', '수다쟁이']];
  let h = '<div class="card"><div class="row between"><b>🙋‍♀️ 운행 비서</b><button class="btn" onclick="A.secPreview()">🔊 들어보기</button></div>' +
    '<div class="muted" style="font-size:12px;margin:4px 0 10px">조리 대기, 콜 없는 시간, 2만 원 단위 달성, 보스 직전, 오래 달렸을 때 등 상황에 맞춰 말을 걸어요. 응원·위로는 <b>멈춰 있을 때만</b> 말하고(신호 대기, 가게 앞), 후면 카메라 경고는 그대로 바로 나와요.</div>' +
    '<div class="seg" style="margin:0 0 10px">' + lv.map(x => '<button class="' + (String(s.level) === x[0] ? 'on' : '') + '" onclick="A.secLevel(\'' + x[0] + '\');render()">' + x[1] + '</button>').join('') + '</div>' +
    '<div class="muted" style="font-size:12px">조용히: 20분에 한 번쯤, 꼭 필요한 말만 · 보통: 8분 간격 · 수다쟁이: 4분 간격 (금액 달성·보스 소식은 간격과 상관없이 1분 뒤면 말해요)</div>' +
    '<div class="row between" style="margin-top:10px"><span class="muted" style="font-size:12px">오늘 맞춤 대사: ' + (s.daily ? '<b style="color:var(--ok)">' + s.daily + '개</b>' : '없음 (기본 대사 400여 개 사용)') + (s.dailyStatus ? '<br>' + esc(s.dailyStatus) : '') + '</span><button class="btn" onclick="A.secFetch();setTimeout(render,2500)">다시 받기</button></div>' +
    '<div class="muted" style="font-size:12px;margin-top:8px">운행 중 상단 알림의 <b>🔊 지금 상황</b> 버튼을 누르면 지금 번 돈, 보스까지 남은 돈, 예상 시간을 바로 읽어 줘요.</div></div>';
  return h;
}
function voiceCard() {
  if (!A.voiceState) return '';
  const v = JSON.parse(A.voiceState());
  const cur = (v.name || '').replace('ko-KR-Chirp3-HD-', '');
  let h = '<div class="sec">음성 안내</div><div class="card">';
  h += '<div class="row between"><div><b>AI 음성 (구글 Chirp 3 HD)</b><div class="muted" style="font-size:12px">' + (v.hasKey ? (v.on ? '켜짐 · 키 ' + esc(v.keyHint) + ' · 저장된 문장 ' + v.cached + '개' : '꺼짐 · 폰 기본 음성 사용') : 'API 키를 넣으면 자연스러운 목소리로 바뀌어요') + '</div></div>' +
    (v.hasKey ? '<label class="sw"><input type="checkbox" ' + (v.on ? 'checked' : '') + ' onchange="A.voiceSet(JSON.stringify({on:this.checked}));render()"><span></span></label>' : '') + '</div>';
  h += '<div class="fld" style="margin-top:12px"><label>API 키</label><div class="row"><input type="password" id="vKey" placeholder="' + (v.hasKey ? '새 키로 바꿀 때만 입력' : 'AIza로 시작하는 키') + '" style="flex:1"><button class="btn pri" onclick="voiceSaveKey()">저장</button></div></div>';
  if (v.err) h += '<div class="warn" style="font-size:12px;margin-bottom:8px">마지막 오류: ' + esc(v.err) + '</div>';
  if (v.hasKey) {
    h += '<div class="fld"><label>목소리 (누르면 들려주고 그 목소리로 바뀌어요)</label><div class="opts" style="margin:2px 0 0">' +
      VOICES.map(n => '<button class="' + (cur === n ? 'sug' : '') + '" onclick="voicePick(\'' + n + '\')">' + (cur === n ? '✓ ' : '▶ ') + n + '</button>').join('') + '</div></div>';
    h += '<div class="fld"><label>말하는 속도</label><div class="seg" style="margin:0">' + [[0.95, '느리게'], [1.05, '보통'], [1.15, '조금 빠르게'], [1.25, '빠르게']].map(r => '<button class="' + (Math.abs(v.rate - r[0]) < 0.01 ? 'on' : '') + '" onclick="A.voiceSet(JSON.stringify({rate:' + r[0] + '}));voiceTest()">' + r[1] + '</button>').join('') + '</div></div>';
    h += '<div class="row"><button class="btn" style="flex:1" onclick="voiceTest()">🔊 지금 목소리로 들어보기</button><button class="btn" onclick="if(confirm(\'저장된 음성을 지울까요? (다시 받아요)\')){A.voiceClearCache();render()}">캐시 비우기</button></div>';
    h += '<div class="muted" style="font-size:12px;margin-top:8px" id="vMsg">' + (st.voiceMsg || '한 번 들은 문장은 폰에 저장돼서 다음부터는 인터넷 없이 바로 나와요. 인터넷이 안 되면 폰 기본 음성으로 대신 말해요.') + '</div>';
  }
  return h + '</div>';
}
function voiceSaveKey() {
  const k = (document.getElementById('vKey').value || '').trim();
  if (!k) { alert('키를 붙여 넣어 주세요'); return; }
  A.voiceSet(JSON.stringify({ key: k, on: true }));
  st.voiceMsg = '키 저장! 목소리를 눌러서 들어보세요.';
  render();
  voiceTest();
}
function voicePick(n) {
  const v = JSON.parse(A.voiceState());
  st.voicePending = 'ko-KR-Chirp3-HD-' + n;
  st.voiceMsg = n + ' 목소리 불러오는 중…'; const m = document.getElementById('vMsg'); if (m) m.textContent = st.voiceMsg;
  A.voicePreview(st.voicePending, String(v.rate), '오늘의 보스를 잡았어요! 지금부터 버는 돈은 저축이에요.');
}
function voiceTest() {
  const v = JSON.parse(A.voiceState());
  st.voicePending = null;
  st.voiceMsg = '불러오는 중…'; const m = document.getElementById('vMsg'); if (m) m.textContent = st.voiceMsg;
  A.voicePreview(v.name, String(v.rate), '전방에 후면단속 카메라가 있습니다. 2페이즈 돌파! 이제 마지막 페이즈예요.');
}
window.voiceResult = function (r) {
  if (st.serverTest) { st.serverTest = 0; if (r !== 'ok') alert('지금은 AI 목소리를 받지 못했어요. 당분간 폰 기본 목소리로 말해요.'); return; }
  if (r === 'ok') {
    if (st.voicePending) { A.voiceSet(JSON.stringify({ name: st.voicePending })); st.voiceMsg = '✓ ' + st.voicePending.replace('ko-KR-Chirp3-HD-', '') + ' 목소리로 바꿨어요.'; st.voicePending = null; }
    else st.voiceMsg = '✓ 재생 중';
  } else { st.voiceMsg = '실패: ' + r.slice(4) + ' (폰 기본 음성으로 대신 말해요)'; st.voicePending = null; }
  if (st.tab === 'settings') render();
};
function syncCard() {
  if (!A.getSync) return '';
  const y = JSON.parse(A.getSync());
  const on = y.hasToken && y.repo;
  let h = '<div class="sec">서버 자동 저장</div><div class="card">';
  h += '<div class="row between"><b>GitHub 비공개 저장소</b>' + (on ? '<span class="badge ' + (y.ok ? 'b-hi' : y.last ? 'b-lo' : 'b-na') + '">' + (y.ok ? '연결됨' : y.last ? '오류' : '대기') + '</span>' : '<span class="badge b-na">설정 필요</span>') + '</div>';
  h += '<div class="muted" style="margin:6px 0 10px">운행 중 15분마다, 운행 종료 때, 카메라를 고칠 때 자동으로 올라가요. 내보내기를 안 해도 Claude가 바로 볼 수 있어요.</div>';
  h += '<input type="text" id="syRepo" placeholder="아이디/저장소" value="' + esc(y.repo || '') + '" style="margin-bottom:8px">';
  h += '<input type="text" id="syTok" placeholder="' + (y.hasToken ? '토큰 저장됨 (바꿀 때만 입력)' : '토큰 붙여넣기 (github_pat_…)') + '" autocomplete="off" style="margin-bottom:10px;-webkit-text-security:disc">';
  h += '<div class="row between"><span class="muted" style="font-size:12px">' + (y.last ? '마지막: ' + new Date(y.last).toLocaleString('ko-KR', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' }) + ' · ' + esc(y.status) : '아직 동기화 안 함') + '</span>' +
    '<span class="row"><button class="btn" onclick="saveSync()">저장</button><button class="btn pri" onclick="A.syncNow()">지금 올리기</button></span></div>';
  return h + '</div>';
}
function saveSync() {
  A.setSync(document.getElementById('syRepo').value, document.getElementById('syTok').value);
  render();
}
/* 지사 콜지수: 수집 서버 주소·읽기 키 */
function callIndexCard() {
  if (!A.callIndexState) return '';
  const c = JSON.parse(A.callIndexState()), on = c.url && c.hasKey;
  return '<div class="sec">지사 콜지수</div><div class="card"><div class="row between"><b>서초A 콜지수</b><span class="badge ' + (on ? 'b-hi' : 'b-na') + '">' + (on ? '켜짐' : '설정 필요') + '</span></div>' +
    '<div class="muted" style="margin:6px 0 10px">운행 중에 상단바 아이콘이 콜지수 숫자로 바뀌고, 알림을 내리면 운행 인원도 보여요. 10분 넘게 새 숫자가 없으면 –로 보여요.' + (appInfo().share && !on ? ' 주소와 키는 앱을 준 사람에게 받아서 넣어 주세요.' : '') + '</div>' +
    '<input type="text" id="ciUrl" placeholder="수집 서버 주소 (https://…)" value="' + esc(c.url || '') + '" style="margin-bottom:8px">' +
    '<input type="text" id="ciKey" placeholder="' + (c.hasKey ? '읽기 키 저장됨 (바꿀 때만 입력)' : '읽기 키 붙여넣기') + '" autocomplete="off" style="margin-bottom:10px;-webkit-text-security:disc">' +
    '<div class="row between"><span class="muted" style="font-size:12px">' + esc(st.ciMsg || '') + '</span><button class="btn" onclick="saveCallIndex()">저장</button></div></div>';
}
function saveCallIndex() {
  st.ciMsg = A.callIndexSet(document.getElementById('ciUrl').value, document.getElementById('ciKey').value) ? '✓ 저장했어요' : 'https:// 로 시작하는 주소만 쓸 수 있어요';
  render();
}
function applyThemeClass() {
  const mode = A.getTheme ? A.getTheme() : 'system';
  const dark = mode === 'dark' || (mode === 'system' && (A.systemDark ? A.systemDark() : matchMedia('(prefers-color-scheme: dark)').matches));
  document.documentElement.classList.toggle('dark', dark);
}
function setThemeMode(m) { if (A.setTheme) A.setTheme(m); applyThemeClass(); render(); }
function startShift(go) {
  let C = null; try { C = moneyCtx(); } catch (e) {}
  if (!go && C && C.G.type === 'time' && A.timeHide) { st.startAsk = true; render(); return; } // 시간 목표: 금액을 볼지 먼저 고름
  try { localStorage.removeItem('paused'); } catch (e) {}
  A.startShift(); setTimeout(render, 900);
}
/* 일시 정지: 기록은 멈추지만 오늘 운행이 끝난 건 아님 (저지선 안 뜸) */
function pausedInfo() {
  try { const p = JSON.parse(localStorage.getItem('paused') || 'null'); if (p && (p.day === key(workDate(Date.now())) || (Date.now() - p.ts < 3 * H && tmState().paused))) return p; } catch (e) {}
  return null;
}
function pauseShift() {
  try { localStorage.setItem('paused', JSON.stringify({ day: key(workDate(Date.now())), ts: Date.now() })); } catch (e) {}
  st.gate = false; if (A.pauseShift) A.pauseShift(); else A.endShift(); setTimeout(render, 700);
}
function resumeShift() { try { localStorage.removeItem('paused'); } catch (e) {} startShift(true); }
/* 시간 목표의 퇴근 확인 문구 (막지 않고 한 번만 물음) */
function timeEndText(T, free) {
  if (T.win) return '오늘 할 일을 다 하셨어요. 푹 쉬세요!\n\n운행을 종료할까요?';
  if (free) return '20분 계약을 끝까지 지키셨어요. 오늘은 계약 퇴근으로 적고, 연속 기록은 그대로예요.\n\n운행을 종료할까요?';
  return '목표까지 ' + tmDur(Math.ceil(T.left / 60000)) + ' 남았어요. 남은 시간은 내일로 넘어가지 않아요.\n지금 퇴근하면 오늘은 미달성으로 적혀요.\n\n운행을 종료할까요?';
}
function finishPaused() {
  let C = null;
  try { if (A.moneyState) { C = moneyCtx(); st.mc = C; } } catch (e) {}
  const T = tmState();
  if (T.target) {
    let free = false; try { free = !!JSON.parse(A.advState()).contractLeave; } catch (e) {}
    if (!confirm(timeEndText(T, free))) return;
  }
  if (A.timeFinish) A.timeFinish();
  if (T.target) { try { localStorage.removeItem('paused'); } catch (e) {} render(); return; }
  if (C && C.work && C.bossEff > 0 && C.gross < C.bossEff) { st.gate = true; st.gatePaused = true; render(); return; }
  try { localStorage.removeItem('paused'); } catch (e) {}
  render();
}
function quitNow() {
  try { localStorage.removeItem('paused'); } catch (e) {}
  const wasPaused = st.gatePaused; st.gate = false; st.gatePaused = false;
  if (!wasPaused && A.isRunning()) A.endShift();
  setTimeout(render, 700);
}
function endShift() {
  let C = null;
  try { if (A.moneyState) { C = moneyCtx(); st.mc = C; } } catch (e) {}
  let adv = null; try { adv = A.advState ? JSON.parse(A.advState()) : null; } catch (e) {}
  const T = tmState();
  if (T.target) { if (confirm(timeEndText(T, adv && adv.contractLeave))) { A.endShift(); setTimeout(render, 700); } return; }
  if (adv && adv.freeLeave) { if (confirm('20분 계약을 지키셨어요. 오늘은 정당한 퇴근이에요.\n\n운행을 종료할까요?')) { A.endShift(); setTimeout(render, 700); } return; }
  if (C && C.work && C.bossEff > 0 && C.gross < C.bossEff) { st.gate = true; render(); return; }
  if (confirm('운행을 종료할까요?')) { A.endShift(); setTimeout(render, 700); }
}

