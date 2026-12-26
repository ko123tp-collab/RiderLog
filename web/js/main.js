/* ================= 공통 ================= */
/* 뒤로가기: 탭 이동 기록(navStack) + window.goBack() — MainActivity.onBackPressed()가 부름 */
const navStack = [];
window.navGen = 0;
function setTab(t, back) {
  if (t === 'rpg') t = 'adv';
  if (t !== st.tab) {
    window.navGen++; st.dayBack = null;
    if (!back && navStack[navStack.length - 1] !== st.tab) { navStack.push(st.tab); if (navStack.length > 20) navStack.shift(); }
  }
  if (t === 'map' && t !== st.tab) { st.honeyH = null; st.mapView = 'honey'; } // 지도 탭을 열면 지금 시각 꿀존부터 (2026-12-18)
  if (t !== 'rec') st.trip = null; if (t === 'home') st.game = null; st.tab = t; render(); window.scrollTo(0, 0);
}
window.goBack = function () {
  try {
    // 0. 타임라인 재생: 메뉴가 열려 있으면 메뉴만, 아니면 재생 화면을 닫음
    if (RP) { if (RP.menu) { RP.menu = false; rpUi(); } else closeReplay(); return true; }
    // 1. 팝업·시트: JS가 직접 붙인 것 → 리포트 화면 → 상태값 시트 (맨 위부터 하나만)
    const own = [...document.body.children].filter(x => x.matches('.msheet, .modal'));
    if (own.length) {
      const m = own[own.length - 1], c = m.querySelector('#homeno, #smClose');
      if (c) c.click(); else m.remove();
      return true;
    }
    if (st.repOpen) { st.repOpen = null; render(); return true; }
    if (st.notesPop) { closeNotesPopup(); return true; }
    if (st.notesAll) { st.notesAll = 0; render(); return true; }
    if (st.repList) { st.repList = 0; render(); return true; }
    if (st.frList) { st.frList = 0; render(); return true; }
    if (st.mbList) { st.mbList = 0; render(); return true; }
    if (st.startAsk) { st.startAsk = false; render(); return true; }
    if (st.gate) { st.gate = false; render(); return true; }
    if (st.tab === 'money') {
      if (st.mix) { st.mix = null; render(); return true; }
      if (st.xfer) { st.xfer = null; render(); return true; }
      if (st.bill) { st.bill = null; render(); return true; }
      if (st.assign != null) { st.assign = null; render(); return true; }
    }
    // 2. 화면 안 상세
    if (st.tab === 'rec' && st.trip != null) { closeTrip(); return true; }
    if (st.tab === 'cams') { if (navStack[navStack.length - 1] === 'settings') navStack.pop(); setTab('settings', true); return true; }
    if (st.tab === 'money' && st.billEdit) { st.billEdit = null; st.billForm = null; render(); return true; }
    // 3. 기간·정산 표 → 날짜로 들어온 경우
    if (st.tab === 'rec' && st.recView === 'day' && st.dayBack) {
      const b = st.dayBack; st.dayBack = null;
      st.recView = b.recView; st.mode = b.mode; st.from = b.from; st.to = b.to; st.month = b.month;
      render(); window.scrollTo(0, b.y || 0); return true;
    }
    // 4. 직전 탭
    while (navStack.length) { const t = navStack.pop(); if (t !== st.tab) { setTab(t, true); return true; } }
    // 5. 홈으로
    if (st.tab !== 'home') { setTab('home', true); return true; }
  } catch (e) {}
  // 6. 홈에서 갈 곳 없음 → 안드로이드가 '두 번 누르기'
  return false;
};
function render() {
  applyThemeClass();
  const running = A.isRunning();
  const pill = document.getElementById('status');
  pill.className = 'pill' + (running ? ' on' : '');
  pill.innerHTML = '<span class="dot"></span>' + (running ? '운행 중' : '대기');
  document.querySelectorAll('nav button').forEach(b => b.classList.toggle('on', b.dataset.tab === st.tab));
  document.getElementById('setbtn').classList.toggle('on', st.tab === 'settings' || st.tab === 'cams');
  if (st.tab === 'vault' && appInfo().share) st.tab = 'home';
  { const mb = document.querySelector('nav button[data-tab="money"]'); if (mb && mb.lastChild) mb.lastChild.textContent = appInfo().share ? '목표' : '돈'; }
  const fn = { home: renderHome, money: renderMoney, rec: renderRec, map: renderMap, dex: renderDexTab, settings: renderSettings, cams: renderCams, vault: renderVault, adv: renderAdv, rpg: renderAdv }[st.tab] || renderHome;
  try {
    document.getElementById('view').innerHTML = fn() + (st.startAsk ? startSheet() : '') + (st.gate ? gateSheet() : '') + (st.repList ? reportListSheet() : '') + (st.frList ? freportListSheet() : '') + (st.mbList ? myBriefListSheet() : '') + (st.notesAll ? notesSheet() : '') + (!st.repOpen && st.notesPop ? notesPopup() : '');
  } catch (e) {
    document.getElementById('view').innerHTML = '<div class="card warn">화면 오류: ' + esc(e.message) + '</div>';
  }
  renderReportView();
}
/* 리포트 보기는 #view 밖 따로 두고, 연 리포트가 바뀔 때만 다시 그림.
   (#view 안에 있으면 홈 30초 갱신·업데이트 확인 등 render()마다 iframe이 새로 만들어져 페이지가 처음부터 다시 열렸음) */
function renderReportView() {
  let ov = document.getElementById('rvwrap');
  if (!ov) { ov = document.createElement('div'); ov.id = 'rvwrap'; document.body.appendChild(ov); }
  const k = st.repOpen ? st.repOpen.url : '';
  if (ov.dataset.k === k) return;
  ov.dataset.k = k;
  try { ov.innerHTML = k ? reportView() : ''; } catch (e) { ov.innerHTML = ''; }
}
window.refresh = function () {
  if (st.tab === 'rpg') { if (window.RPGAPP && document.getElementById('rpgCv')) RPGAPP.resume(); else render(); return; }
  if (st.tab === 'cams' || st.tab === 'map' || (st.tab === 'rec' && st.trip != null)) return;
  if (st.startAsk || st.gate || st.repOpen || st.notesPop || st.notesAll) return;
  if (st.tab === 'settings' && document.activeElement && document.activeElement.tagName === 'INPUT') return;
  if (st.tab === 'dex' && document.activeElement && document.activeElement.tagName === 'INPUT') return;
  if (st.tab === 'money' && (st.assign != null || st.bill || st.xfer || st.mix || (document.activeElement && document.activeElement.tagName === 'INPUT'))) return;
  render();
};
window.onUpdateInfo = function (info) { st.update = info; if (st.tab === 'home' || st.tab === 'settings') render(); };
if (A.checkUpdate) A.checkUpdate();
if (A.rpgLoad) loadRpgCode().then(() => { if (st.tab === 'home') render(); }).catch(() => {});
document.getElementById('nav').addEventListener('click', e => { const b = e.target.closest('button'); if (b) setTab(b.dataset.tab); });
setInterval(() => { if (st.tab === 'home' && !st.repOpen && !st.startAsk) render(); }, 30000);
render();
loadNotes();
