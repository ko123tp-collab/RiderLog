/* ================= 캐릭터 카드 (홈) ================= */
const STATS = [
  ['explorer', '🧭', '탐험가', '새로 밝힌 칸 + 가게 수', '사냥 골드 +2%/레벨'],
  ['veteran', '🛠️', '숙련자', '배달한 근무일 수', '사냥 공격력 +2%/레벨'],
  ['merchant', '💼', '상인', '누적 수입', '강화 비용 -1%/레벨'],
  ['adventurer', '🗺️', '모험가', '다녀간 동네 × 10 + 장거리 배달', '치명타 피해 +3%p/레벨']
];
function gameCard() {
  if (!A.getGame) return '';
  const g = JSON.parse(A.getGame());
  st.game = g;
  const pctx = Math.min(100, g.cur / g.need * 100);
  const unused = g.tickets.filter(t => !t.used).length;
  let h = '<div class="card game"><div class="row" style="gap:14px;position:relative;z-index:1"><div class="lvbadge"><div><small>Lv</small><b>' + g.level + '</b></div></div>' +
    '<div style="flex:1;min-width:0"><div style="font-size:12px;opacity:.7">' + esc(g.title) + '</div><div style="font-size:18px;font-weight:900;letter-spacing:-.5px">레벨 ' + g.level + '</div>' +
    '<div class="xpbar"><i style="width:' + pctx.toFixed(1) + '%"></i></div><div style="font-size:11px;opacity:.7;margin-top:5px">다음 레벨까지 ' + num(g.need - g.cur) + ' XP</div></div></div>';
  if (g.stats) {
    h += '<div class="statrow" onclick="st.dexView=\'achieve\';setTab(\'dex\')">' + STATS.map(s => '<div><span>' + s[1] + '</span><b>' + (g.stats[s[0]] ? g.stats[s[0]].level : 0) + '</b><small>' + s[2] + '</small></div>').join('') + '</div>';
  }
  h += '<div class="chips"><button class="chip" onclick="setTab(\'adv\')"><div class="k">🗼 모험 기록</div><div class="v">' + esc(advChipText()) + '</div></button>' +
    (appInfo().share ? '' : '<button class="chip" onclick="setTab(\'vault\')"><div class="k">🍔 배달권</div><div class="v">' + unused + ' / ' + (g.ticketMax || 5) + '장</div></button>') + '</div></div>';
  h = deliveryCard(g) + h;
  h += expQuestCard(g);
  levelUpCheck(g);
  return h;
}
/* 실험 퀘스트 (2026-12-17, 일일 퀘스트 대체): 실험 이름 · A/B 기록 수 / 목표 · 오늘 참여 · 판정 상태.
   어느 쪽이 나은지(결과 숫자)는 판정 전까지 보여 주지 않음 — 중간 결과를 보고 행동이 쏠리지 않게 */
function expQuestCard(g) {
  const e = g && g.exp;
  let h = '<div class="card" onclick="st.dexView=\'playbook\';setTab(\'dex\')"><div class="row between" style="margin-bottom:2px"><h2 style="margin:0">🧪 실험 퀘스트</h2>' +
    '<span class="reward">' + esc(e && e.ready ? e.status : '준비 중') + '</span></div>';
  if (!e || !e.ready) return h + '<div class="empty">실험을 준비하고 있어요</div></div>';
  const t = e.target || 15, bar = n => '<div class="qbar"><i style="width:' + Math.min(100, n / t * 100).toFixed(0) + '%"></i></div>';
  h += '<div style="font-weight:800;font-size:14px;margin:6px 0 2px">' + esc(e.name) + '</div>' +
    '<div class="row" style="gap:10px;margin-top:10px"><div style="flex:1"><b style="font-size:13px">A · 가까운 안쪽 ' + e.A + '</b>' + bar(e.A) + '</div>' +
    '<div style="flex:1"><b style="font-size:13px">B · 콜 많던 안쪽 ' + e.B + '</b>' + bar(e.B) + '</div></div>' +
    '<div class="muted" style="font-size:11px;margin-top:4px">비교할 수 있는 기록 / 목표 각 ' + t + '번' + (e.updated ? ' · ' + esc(e.updated) + ' 집계' : '') + '</div>' +
    '<div class="row between" style="margin-top:10px;font-size:13px"><span>오늘 참여 <b>' + e.today + '번</b>' + (e.todayFollowed ? ' · 따름 ' + e.todayFollowed + '번' : '') + '</span>' +
    '<span class="muted" style="font-size:11px">기록 +1천 · 따르면 +2천 · 판정 +3만 XP</span></div></div>';
  return h;
}
function advChipText() {
  try { const a = JSON.parse(A.advState()), t = a.tower; return t.floors ? t.cur + ' / ' + t.floors + '층' + (t.sky ? ' · 하늘 ' + t.sky : '') : '칭호 ' + a.titles.filter(x => x.got).length + '개'; } catch (e) { return '열어 보기'; }
}
function rpgStageText() {
  let raw = ''; try { raw = A.rpgLoad ? A.rpgLoad() : ''; } catch (e) {}
  const sm = raw && window.RPGAPP ? RPGAPP.summary(raw) : null;
  return sm ? sm.label + ' ' + sm.biome : (raw ? '이어 하기' : '시작하기');
}

/* 이번 주 권 내 수락률 (2026-12-09): 건수 프로모션 조건(배민 80%)이라 운행 화면에 늘 보이게. 계산은 앱(AcceptRate.kt) */
function accLine(hide) { // hide = 금액 가리기: 이번 주 완료 건수가 든 줄은 뺌
  let j; try { j = JSON.parse(A.acceptLive ? A.acceptLive() : '{}'); } catch (e) { return ''; }
  if (!j || !('zone' in j)) return '';
  const small = t => '<div class="muted" style="font-size:12px;margin-top:8px">' + t + '</div>';
  if (!j.zone) return '<div class="muted" style="font-size:12px;margin-top:8px" onclick="setTab(\'settings\')">설정 → 내 권역을 고르면 이번 주 권 내 수락률이 여기 보여요 ›</div>';
  if (j.rate == null) return small('이번 주 권 내 수락률 · 아직 권 내 콜 결정이 없어요 (' + esc(j.zone) + ')');
  const t = j.target / 100, n = j.inAccept + j.inReject + j.inCancel, bad = j.rate < j.target, bm = j.done != null;
  // 배민(2026-12-11): 분모가 완료라 완료가 늘수록 거절 여유가 생김 → 목표까지는 '완료 N건 더'
  const need = !bad ? 0 : bm ? Math.ceil((j.inReject + j.inCancel) * t / (1 - t) - j.done - 1e-9) : Math.ceil((t * n - j.inAccept) / (1 - t) - 1e-9);
  const msg = bad ? (bm ? '목표까지 거절 없이 완료 ' + need + '건 더 필요' : '목표까지 권 내 콜 ' + need + '번 연속 수락 필요') : '앞으로 권 내 콜 ' + j.spare + '번 더 거절해도 ' + j.target + '% 유지';
  return '<div style="margin-top:12px;padding:10px 12px;border-radius:12px;background:var(--card2)">' +
    '<div class="row between"><b>이번 주 권 내 수락률</b><b style="font-size:22px;color:var(' + (bad ? '--bad' : '--ok') + ')">' + j.rate + '%</b></div>' +
    '<div style="font-size:13px;margin-top:4px">' + msg + '</div>' +
    (hide ? '' : '<div class="muted" style="font-size:11px;margin-top:4px">목표 ' + j.target + '% · ' + (bm ? '완료 ' + j.done + ' · 권 내 거절 ' : '수락 ' + j.inAccept + ' · 거절 ') + j.inReject + (j.inCancel ? ' · 취소 의심 ' + j.inCancel : '') +
    ' · 수요일 06시부터 · 권 밖·마트' + (j.nightFree != null && /배민/.test(j.zone) ? '·새벽 0~6시' : '') + ' 콜 제외' + (j.unknown ? ' · 판정 못 한 콜 ' + j.unknown : '') + (j.waiting ? ' · 결정 대기 ' + j.waiting : '') + '</div>') + '</div>';
}

/* ================= 화면: 홈 ================= */
function renderHome() {
  const running = A.isRunning();
  const startTs = Number(A.shiftStart() || 0);
  const today = workDate(Date.now()), f = dayFrom(today);
  const data = load(f, f + DAY);
  const s = stats(data, f, f + DAY);
  let h = dbBlockedCard();
  h = cleanupCard() + setupCard() + reportTopCard() + myBriefCard() + freportTopCard() + h;
  const u = st.update;
  if (u && u.available) {
    h += '<div class="card update"><div class="row between"><div><b>새 버전이 있어요</b><div class="muted">v' + u.current + ' → v' + u.latest + (running ? ' · 일시 정지 후 업데이트하세요' : '') + '</div></div>' +
      (running ? '' : '<button class="btn pri" onclick="A.installUpdate()">업데이트</button>') + '</div></div>';
    const pre = notesFor(+u.current || 0, +u.latest || 0);
    if (pre.length) h += '<div class="card" style="margin-top:-4px"><b style="font-size:13px">이번 업데이트에서 바뀌는 것</b>' + notesHtml(pre, 1) + '</div>';
  }
  h += '<div class="card">';
  const pz = pausedInfo(), T = tmState(), hide = !!T.hidden;
  if (running) h += '<div class="row between" style="margin-bottom:12px"><div><div class="muted">운행 중 · ' + clock(startTs) + ' 시작</div><div style="font-size:26px;font-weight:800;letter-spacing:-0.8px">' + hm(Date.now() - startTs) + '</div></div></div>' +
    '<div class="row"><button class="big" style="flex:1;background:var(--card2);color:var(--ink);border:1px solid var(--line)" onclick="pauseShift()">⏸ 일시 정지</button><button class="big stop" style="flex:1" onclick="endShift()">운행 종료</button></div>';
  else if (pz) h += '<div class="muted" style="margin-bottom:10px">⏸ 일시 정지 중 · ' + hm(Date.now() - pz.ts) + '째 · 업데이트나 휴식 후 이어서 하세요</div><button class="big" onclick="resumeShift()">▶ 다시 시작</button>' +
    '<button class="btn" style="width:100%;margin-top:8px" onclick="finishPaused()">오늘 운행 끝내기</button>';
  else h += '<button class="big" onclick="startShift()">운행 시작</button>';
  if ((running || pz) && goalCfg({ settings: mSettings() }).type === 'time') h += hideBtn(T);
  let netNow = null; try { const C0 = st.mc || moneyCtx(); netNow = netOf(s.income, feeCount(data.events), C0.fee); } catch (e) {}
  const unk = unknownCount(data.events), info = unk ? ' <span onclick="alert(\'이 금액에는 업데이트 전 계산 방식이 쓰였어요. 플랫폼을 확인해서 계산한 값이 아니에요. (미확인 ' + unk + '건)\')">ⓘ</span>' : '';
  let promoLine = '';
  try { promoLine += missionLine(data); } catch (e) {}
  try { const ps = promoState(JSON.parse(A.moneyState()), Date.now()); if (ps && !hide) promoLine += '<div class="muted" style="font-size:12px;margin-top:6px">이번 주 누적 ' + ps.count + '건' + (ps.target ? ' / 목표 ' + ps.target + '건' : '') + (ps.unknown ? ' (미확인 ' + ps.unknown + '건 별도)' : '') + '</div>'; } catch (e) {}
  if (hide) h += '<div class="grid two" style="margin-top:12px">' + stat('근무', hmShort(s.work)) + stat('금액·건수', '🙈', '퇴근하면 다 보여요') + '</div>' + promoLine + accLine(true) +
    '<div class="muted" style="margin-top:8px;font-size:12px">주행 ' + kmf(s.km) + '</div></div>';
  else h += '<div class="grid" style="margin-top:12px">' + stat('오늘 완료', s.c.DELIVER + '건') +
    (dispMode() === 'gross' ? stat('앱 금액', won(s.income), netNow != null ? '실수령 ' + num(Math.round(netNow)) : '')
      : stat('실수령', won(netNow != null ? Math.round(netNow) : s.income) + info, netNow != null ? '배민 앱 ' + num(s.income) : '')) + stat('근무', hmShort(s.work)) + '</div>' + promoLine +
    accLine() +
    '<div class="muted" style="margin-top:8px;font-size:12px" onclick="st.recView=\'day\';st.day=workDate(Date.now());setTab(\'rec\')">시간당 ' + one(s.perHour) + '건 · 주행 ' + kmf(s.km) + ' · 자세히 ›</div></div>';
  h += moneyHomeCard();
  h += gameCard();
  h += setupHint();
  h += reportBottom() + freportBottom();
  return h;
}
/* 자동 인식이 꺼져 있을 때만 홈에 짧게 알림 */
function setupHint() {
  if (!A.captureStatus) return '';
  const c = JSON.parse(A.captureStatus());
  if (c.enabled && c.on && c.apps.some(a => a.on)) return '';
  return '<div class="card" onclick="setTab(\'settings\')" style="cursor:pointer"><div class="row between"><div><b>자동 인식이 꺼져 있어요</b><div class="muted">설정에서 켜면 콜·픽업·완료가 저절로 기록돼요</div></div><svg class="i" viewBox="0 0 24 24" style="color:var(--faint)"><path d="m9 6 6 6-6 6"/></svg></div></div>';
}

/* ================= 화면: 기록 (일별 · 기간 · 정산) ================= */
function renderRec() {
  const v = st.recView || 'day';
  let h = '<div class="seg">' + [['day', '일별'], ['period', '기간'], ['pay', '정산']].map(m => '<button class="' + (v === m[0] ? 'on' : '') + '" onclick="st.trip=null;st.recView=\'' + m[0] + '\';render()">' + m[1] + '</button>').join('') + '</div>';
  return h + (v === 'period' ? renderPeriod() : v === 'pay' ? renderPay() : renderDay());
}

/* ================= 화면: 보상 금고 ================= */
function renderVault() {
  const g = st.game || JSON.parse(A.getGame());
  const unused = g.tickets.filter(t => !t.used);
  const nextLv = Math.ceil((g.level + 1) / 10) * 10;
  let h = '';
  const di = deliveryInfo(g);
  h += '<div class="card"><div class="row between"><h2 style="margin:0">🍔 배달권 ' + unused.length + ' / ' + (g.ticketMax || 5) + '장</h2>' + (di ? '<span class="muted" style="font-size:12px">이번 주 배달 ' + di.week.length + '번 · ' + num(di.sum) + '원</span>' : '') + '</div>';
  h += '<div class="muted" style="margin:6px 0 8px;font-size:12px;line-height:1.6">한 장에 3만 원까지 마음 편히 시켜 먹는 권리예요. 최대 5장까지 모여요.<br>· 매주 수요일 기본 1장<br>· 이번 주 보스 처치 3일 · 주간 레이드 달성 · 미션 올클리어 3번 · 콜사 돌파 5번 · 20분 계약 승리 → 각각 +1장<br>· 10레벨마다 1장 (다음 Lv ' + nextLv + ') · 한 달 퀘스트 60개 (' + g.monthDone + '/60)<br>배달 결제(쿠팡이츠·배민·요기요)가 ' + mgName() + '에서 나가면 홈에서 \'배달권 쓸까요?\'를 물어봐요.</div>';
  for (const t of g.tickets) {
    h += '<div class="store"><div><div class="nm">' + esc(t.source) + '</div><div class="muted">' + new Date(t.ts).toLocaleDateString('ko-KR') + (t.used ? ' · ' + new Date(t.used).toLocaleDateString('ko-KR') + ' 사용' : '') + '</div></div>' +
      (t.used ? '<span class="badge b-na">사용함</span>' : '<button class="btn pri" onclick="useTicket(' + t.id + ')">사용</button>') + '</div>';
  }
  if (!g.tickets.length) h += '<div class="empty">아직 없어요. 이번 주 목표를 깨면 생겨요.</div>';
  return h + '</div>';
}
function vaultSpend() {
  const v = prompt('얼마를 쓸까요? (원)', '');
  if (v == null) return;
  const n = Number(String(v).replace(/[^0-9]/g, ''));
  if (!n) return;
  const memo = prompt('어디에 썼나요? (메모, 비워도 돼요)', '') || '사용';
  A.vaultSpend(String(n), memo); st.game = null; render();
}
function vaultReset() { if (confirm('금고 잔액을 0원으로 만들까요? (내역은 남아요)')) { A.vaultSpend('0', '초기화'); st.game = null; render(); } }

