/* ================= 게임 ================= */
const QICON = {"DELIVERIES": "📦", "INCOME": "💰", "NEW_STORES": "🆕", "DISTINCT": "🏪", "REPEAT": "🔁", "BUNDLE": "🛍️", "COMBO": "🔥", "BREAK": "🔋", "PEAK": "🌆", "LATE": "🌙", "KM": "🛵", "CELLS": "🗺️", "READY": "🍱", "RARE": "💎", "AREA": "📍", "CAMSAFE": "🛡️"};
/* ================= 사냥 게임 ================= */
const RPG_BASE = (location.protocol.indexOf('http') === 0 ? '' : 'https://ko123tp-collab.github.io') + '/__rpg/';
function loadScript(src) { return new Promise((ok, no) => { const s = document.createElement('script'); s.src = src; s.onload = ok; s.onerror = () => no(new Error(src)); document.head.appendChild(s); }); }
async function loadRpgCode() {
  if (!window.RPG) await loadScript(RPG_BASE + 'core.js');
  if (!window.RPGAPP) await loadScript(RPG_BASE + 'engine.js');
}
async function loadRpgArt() {
  if (typeof SPR === 'undefined') await loadScript(RPG_BASE + 'sprites.js');
  if (typeof BGS === 'undefined') await loadScript(RPG_BASE + 'bgs.js');
}
function renderRpg() {
  setTimeout(mountRpg, 0);
  return '<div id="rpgRoot"><div class="card"><div class="muted">사냥터 불러오는 중…</div></div></div>';
}
async function mountRpg() {
  const el = document.getElementById('rpgRoot'); if (!el || st.tab !== 'rpg') return;
  let a = { ok: false, sync: false };
  try { a = JSON.parse(A.rpgAssets()); } catch (e) {}
  if (!a.ok) { el.innerHTML = rpgDownloadCard(a); return; }
  try { await loadRpgCode(); await loadRpgArt(); }
  catch (e) { el.innerHTML = '<div class="card warn">게임 파일을 여는 중 문제가 생겼어요: ' + esc(e.message) + '</div>' + rpgDownloadCard(a); return; }
  if (st.tab !== 'rpg' || !document.getElementById('rpgRoot')) return;
  RPGAPP.mount(el);
}
function rpgDownloadCard(a) {
  return '<div class="card"><h2>사냥터 준비</h2><div style="font-size:14px;line-height:1.6">캐릭터·배경·소리 파일(약 2.7MB)을 한 번만 받으면 돼요. 유료 에셋이라 공개 앱 파일에는 넣지 않고, 연결해 둔 비공개 기록 저장소에서 받아 와요.</div>' +
    (a.sync ? '<button class="btn pri" id="rpgDl" style="width:100%;margin-top:14px" onclick="rpgDownload()">게임 파일 받기</button>' :
      '<div class="warn" style="margin-top:12px;font-size:13px">설정 → 기록 자동 업로드를 먼저 연결해 주세요.</div><button class="btn" style="width:100%;margin-top:10px" onclick="setTab(\'settings\')">설정으로 가기</button>') +
    '<div class="muted" id="rpgDlMsg" style="font-size:12px;margin-top:10px"></div></div>';
}
function rpgDownload() {
  const b = document.getElementById('rpgDl'); if (b) { b.disabled = true; b.textContent = '받는 중…'; }
  A.rpgDownload();
}
window.onRpgAssets = function (r) {
  if (r.ok) { if (st.tab === 'rpg') render(); return; }
  const b = document.getElementById('rpgDl'); if (b) { b.disabled = false; b.textContent = '다시 받기'; }
  const m = document.getElementById('rpgDlMsg'); if (m) m.textContent = r.err || '받지 못했어요';
};
window.onAppPause = function () { if (window.RPGAPP && st.tab === 'rpg') RPGAPP.pause(); };
function levelUpCheck(g) {
  let seen = Number(localStorage.getItem('lvSeen') || 0);
  if (!seen) { localStorage.setItem('lvSeen', g.level); return; }
  if (g.level > seen) {
    localStorage.setItem('lvSeen', g.level);
    setTimeout(() => {
      const m = document.createElement('div'); m.className = 'modal';
      m.innerHTML = '<div class="box"><div style="font-weight:800;letter-spacing:3px;opacity:.8">LEVEL UP</div><div class="big-lv">Lv ' + g.level + '</div><div style="font-size:18px;font-weight:800;margin-top:6px">' + esc(g.title) + '</div>' +
        (g.level % 10 === 0 && !appInfo().share ? '<div style="margin-top:14px;color:#FFC27A;font-weight:800">🍔 배달권 획득!</div>' : '') + '<div style="margin-top:18px;opacity:.6;font-size:13px">눌러서 닫기</div></div>';
      m.onclick = () => m.remove(); document.body.appendChild(m);
    }, 300);
  }
}
function useTicket(id) { if (confirm('배달권을 한 장 쓸까요? 한 장에 3만 원까지예요. 맛있게 드세요!')) { A.useTicket(String(id)); st.game = null; render(); } }
/* ----- 배달권: 이번 주(수~화) 배달 결제 찾기 ----- */
function dlvSkipped() { try { return JSON.parse(localStorage.getItem('dlvSkip') || '[]'); } catch (e) { return []; } }
function deliveryInfo(g) {
  let M = null; try { M = (st.mc && st.mc.M) || JSON.parse(A.moneyState()); } catch (e) { return null; }
  const wk = parseKey(g.week || key(wkStart(workDate(Date.now())))).getTime();
  const dl = (M.txs || []).filter(t => t.kind === 'out' && t.target === 'cat:배달음식');
  const week = dl.filter(t => t.ts >= wk);
  const linked = new Set(g.tickets.filter(t => t.tx).map(t => t.tx));
  const skip = new Set(dlvSkipped());
  const ask = dl.filter(t => Date.now() - t.ts < 2 * DAY && !linked.has(t.id) && !skip.has(t.id));
  return { week, ask, sum: week.reduce((a, t) => a + t.amount, 0), withTicket: week.filter(t => linked.has(t.id)).length };
}
function deliveryCard(g) {
  if (appInfo().share) return '';
  const info = deliveryInfo(g); if (!info || !info.ask.length) return '';
  const t = info.ask[0], free = g.tickets.filter(x => !x.used);
  const over = Math.max(0, t.amount - (g.ticketLimit || 30000));
  return '<div class="card update"><div class="row between"><b>🍔 배달 결제를 찾았어요</b><span class="muted" style="font-size:12px">배달권 ' + free.length + '장</span></div>' +
    '<div style="margin:6px 0 10px;font-size:14px">' + esc(t.party || '배달') + ' · <b>' + num(t.amount) + '원</b> · ' + mWhen(t.ts) + (over ? '<div class="muted" style="font-size:12px">3만 원 넘는 ' + num(over) + '원은 생활비에서 쓴 걸로 볼게요</div>' : '') + '</div>' +
    '<div class="row">' + (free.length ? '<button class="btn pri" style="flex:1" onclick="A.useTicketFor(\'' + free[free.length - 1].id + '\',\'' + t.id + '\');st.game=null;render()">🎟️ 배달권 1장 쓰기</button>' : '<span class="muted" style="flex:1;font-size:12px">배달권이 없어요. 이번 주 배달 횟수에만 기록할게요.</span>') +
    '<button class="btn" onclick="try{const a=dlvSkipped();a.push(' + t.id + ');localStorage.setItem(\'dlvSkip\',JSON.stringify(a.slice(-50)))}catch(e){};render()">' + (free.length ? '이번엔 그냥' : '확인') + '</button></div></div>';
}
function dexTier(v) { return v >= 30 ? ['t4', '다이아'] : v >= 10 ? ['t3', '골드'] : v >= 3 ? ['t2', '실버'] : ['t1', '브론즈']; }
function dexRank(n) { const r = [[1000, '전설의 도감'], [300, '강남·서초 백과사전'], [100, '미식 지도 제작자'], [30, '맛집 탐험가'], [10, '수집가 입문'], [0, '빈 도감']]; return r.find(x => n >= x[0]); }
/* ================= 모험 기록 ================= */
const GCOL = { S: '#F5A524', A: 'var(--ok)', B: 'var(--acc)', C: 'var(--muted)' };
function renderAdv() {
  let a; try { a = JSON.parse(A.advState()); } catch (e) { return '<div class="card"><div class="muted">모험 기록을 불러오지 못했어요</div></div>'; }
  const t = a.tower, L = a.life || {};
  let h = '';
  // 탑
  h += '<div class="card game"><div style="position:relative;z-index:1">';
  if (t.floors) {
    const top = t.gross >= t.boss;
    const cu = t.count ? '건' : '원';
    h += '<div style="font-size:12px;opacity:.75">🗼 오늘의 탑 · ' + (t.count ? '한 층 5건 (건수 목표)' : '한 층 1만 원 (실수령 기준)') + '</div>' +
      '<div style="font-size:34px;font-weight:900;letter-spacing:-1px">' + (top ? '👑 꼭대기' : t.cur + ' <small style="font-size:18px;opacity:.7">/ ' + t.floors + '층</small>') + (t.sky ? ' <small style="font-size:16px">☁️ 하늘 ' + t.sky + '층</small>' : '') + '</div>' +
      '<div style="font-size:13px;opacity:.85;margin-top:2px">' + (top ? (t.count ? '오늘 목표 건수 달성! 지금부터는 하늘층이에요' : (appInfo().share ? '오늘 보스 처치! 지금부터는 하늘층(보너스)이에요' : '오늘 보스 처치! 지금부터는 하늘층(저축·보너스)이에요')) : '다음 층까지 <b>' + num(t.toNext) + cu + '</b> · 꼭대기까지 ' + num(t.boss - t.gross) + cu) + '</div>';
    h += '<div class="tower">';
    // 아래층부터 위로 (각 줄은 왼쪽→오른쪽으로 올라감)
    for (let r = Math.ceil(t.floors / 5) - 1; r >= 0; r--) for (let c = 0; c < 5; c++) {
      const f = r * 5 + c + 1;
      if (f > t.floors) { h += '<i style="visibility:hidden"></i>'; continue; }
      const done = f <= t.cur, cp = f === t.cp1 || f === t.cp2, now = f === t.cur + 1 && !top;
      h += '<i class="' + (done ? 'on' : '') + (now ? ' now' : '') + '">' + (f === t.floors ? '👑' : cp ? '⛳' : '<small style="opacity:.6">' + f + '</small>') + '</i>';
    }
    h += '</div><div style="font-size:11px;opacity:.7;margin-top:6px">⛳ 체크포인트 ' + t.cp1 + '층 · ' + t.cp2 + '층 — 여기까지 오르면 그만큼은 오늘 확보</div>';
  } else h += '<div style="font-size:12px;opacity:.75">🗼 오늘의 탑</div><div style="font-size:22px;font-weight:900;margin-top:4px">오늘은 탑이 없어요</div><div style="font-size:13px;opacity:.8">휴무일이거나 아직 오늘 목표가 안 잡혔어요. 번 만큼 다 보너스예요!</div>';
  h += '</div></div>';
  // 보스 조작 · 랭크 · 주간 레이드 (돈 탭에서 옮겨 옴)
  try { const C = moneyCtx(); st.mc = C; if (C.work) h += bossCtl(C) + rankCard(C); h += weekCard(C); } catch (e) {}
  // 콜사 · 계약
  const ct = a.contract || {};
  if (a.idle >= 0 || ct.leftMs != null) {
    const g = Math.min(100, Math.max(0, a.idle) / 30 * 100);
    h += '<div class="card"><div class="row between"><b>🔋 콜사 게이지</b><span class="muted">' + Math.max(0, a.idle) + '분째</span></div><div class="mbar"><i class="' + (g >= 50 ? 'goal' : 'ok') + '" style="width:' + g.toFixed(0) + '%"></i></div>' +
      '<div class="muted" style="font-size:12px;margin-top:6px">' + (a.idle >= 15 ? '게이지 충전됨! 다음 콜을 잡으면 <b>콜사 돌파</b>예요.' : '15분 넘게 버티고 콜을 잡으면 콜사 돌파 기록이 쌓여요.') + '</div>' +
      (ct.leftMs != null ? '<div class="card update" style="margin:10px 0 0;padding:10px"><b>🤝 20분 계약 진행 중</b><div class="muted" style="font-size:12px">남은 시간 ' + Math.ceil(ct.leftMs / 60000) + '분 · 콜 오면 승리, 안 오면 정당한 퇴근</div></div>' : '') + '</div>';
  }
  // 오늘 요약
  h += '<div class="card"><h2>오늘의 모험</h2><div class="grid">' +
    stat('지금 콤보', (a.combo || 0) + '콤보', '오늘 최고 ' + (a.bestCombo || 0)) + stat('콜사 돌파', (a.breaks || 0) + '번', a.maxDrought ? '최장 ' + a.maxDrought + '분' : '15분 넘게 버티고 잡기') +
    stat('20분 계약', ct.won ? '승리 🎉' : ct.over ? '정당한 퇴근' : (ct.count ? '진행' : '없음'), '집 1.5km 안 · 하루 2번') + '</div>';
  if (a.grades && a.grades.length) {
    h += '<div style="font-weight:800;margin:14px 0 6px">⏱️ 시간 성적표</div><div class="row" style="flex-wrap:wrap;gap:6px">' +
      a.grades.map(x => '<span class="gchip"><b style="color:' + GCOL[x.g] + '">' + x.g + '</b> ' + x.h + '시 · ' + num(dispMode() === 'net' ? Math.round(netOf(x.amt, x.n, curFee())) : x.amt) + '원 · ' + x.n + '건</span>').join('') + '</div>' +
      '<div class="muted" style="font-size:11px;margin-top:6px">S 2만 5천 이상 · A 1만 8천 · B 1만 2천 · C 그 아래 (40분 넘게 운행한 시간만)</div>';
  } else h += '<div class="muted" style="font-size:12px;margin-top:10px">⏱️ 시간 성적표는 운행 중 정각마다 지난 한 시간을 S·A·B·C로 매겨요.</div>';
  h += '</div>';
  // 오늘의 미션 (퀘스트)
  try {
    const g = st.game || JSON.parse(A.getGame());
    h += '<div class="card"><div class="row between"><h2 style="margin:0">📋 오늘의 미션</h2><span class="muted" style="font-size:12px">완료 시 +3,000 XP</span></div>';
    for (const q of g.quests) {
      const p = Math.min(1, q.progress / q.target);
      h += '<div class="quest' + (q.done ? ' done' : '') + '"><div class="qicon">' + (q.done ? '✅' : (QICON[q.kind] || '⭐')) + '</div><div style="flex:1;min-width:0"><b style="font-size:14px">' + esc(q.title) + '</b><div class="qbar"><i style="width:' + (p * 100).toFixed(0) + '%"></i></div><div class="muted" style="font-size:11px;margin-top:3px">' + (q.kind === 'INCOME' ? num(Math.min(q.progress, q.target)) + ' / ' + num(q.target) + '원' : Math.min(q.progress, q.target) + ' / ' + q.target) + '</div></div></div>';
    }
    h += '</div>';
  } catch (e) {}
  // 연속 기록
  try {
    const C = st.mc || moneyCtx(), r = C.rank;
    h += '<div class="card"><div class="row between"><b>🔥 연속 기록</b><b>' + r.streak + '일</b></div><div class="muted" style="font-size:12px;margin-top:4px">보스를 잡은 근무일이 이어진 날 수예요 (휴무일은 안 끊겨요) · 최고 ' + r.best + '일 · 지금까지 처치 ' + r.kills + '번</div></div>';
  } catch (e) {}
  // 칭호
  const got = a.titles.filter(x => x.got), lock = a.titles.filter(x => !x.got);
  h += '<div class="card"><div class="row between"><h2 style="margin:0">🏅 칭호</h2><span class="muted">' + got.length + ' / ' + a.titles.length + '</span></div>';
  for (const x of got) h += '<div class="quest done"><div class="qicon">🏅</div><div style="flex:1"><b>' + esc(x.name) + '</b><div class="muted" style="font-size:12px">' + esc(x.desc) + '</div></div></div>';
  for (const x of lock) h += '<div class="quest" style="opacity:.75"><div class="qicon">🔒</div><div style="flex:1"><b>' + esc(x.name) + '</b><div class="muted" style="font-size:12px">' + esc(x.desc) + '</div><div class="qbar"><i style="width:' + (x.cur / x.target * 100).toFixed(0) + '%"></i></div><div class="muted" style="font-size:11px;margin-top:3px">' + x.cur + ' / ' + x.target + '</div></div></div>';
  h += '</div>';
  // 평생 기록
  h += '<div class="card"><h2>📈 평생 기록</h2><div class="grid">' +
    stat('오른 층', num(L.floors || 0) + '층', '탑 완주 ' + (L.towers || 0) + '번') + stat('하늘층', num(L.sky || 0) + '층', '보스 위로 더 번 만큼') + stat('콜사 돌파', (L.breaks || 0) + '번', L.maxDrought ? '최장 ' + L.maxDrought + '분' : '') +
    stat('계약 승리', (L.contractWins || 0) + '번', '집 앞 역전') + stat('최고 콤보', (L.bestCombo || 0) + '콤보', '') + stat('S 성적', (L.gradeS || 0) + '번', L.bestHour ? '최고 한 시간 ' + num(L.bestHour) + '원' : '') +
    stat('하루 최다', (L.bestCount || 0) + '건', '') + '</div></div>';
  // 보상
  if (!appInfo().share) h += '<div class="card" onclick="setTab(\'vault\')" style="cursor:pointer"><div class="row between"><b>🍔 배달권</b>' + CHEV + '</div><div class="muted" style="font-size:12px;margin-top:4px">한 장에 3만 원까지 마음 편히 시켜 먹는 권리예요.</div></div>';
  return h;
}
