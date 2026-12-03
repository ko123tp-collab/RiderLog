// 개인용(P) 화면 스냅샷: 가짜 데이터 + 고정 시각으로 그린 HTML 문자열을 기준선과 비교한다.
// 화면마다 새 환경에서 그린다(앞 화면이 남긴 상태가 섞이지 않게).
import test from 'node:test';
import assert from 'node:assert/strict';
import { makePage, seoul, checkBaseline } from './harness.mjs';

export const SNAP_NOW = seoul(2026, 12, 4, 21, 30);

export const SCREENS = [
  ['home', 'renderHome()'],
  ['money-today', 'st.moneyView="today", renderMoney()'],
  ['money-cal', 'st.moneyView="cal", renderMoney()'],
  ['money-bills', 'st.moneyView="bills", renderMoney()'],
  ['money-hist', 'st.moneyView="hist", renderMoney()'],
  ['settings', 'renderSettings()'],
  ['vault', 'renderVault()'],
  ['adv', 'renderAdv()'],
  ['rec-day', 'st.recView="day", renderRec()'],
  ['rec-period', 'st.recView="period", renderRec()'],
  ['rec-pay', 'st.recView="pay", renderRec()']
];

const draw = (code, share) => makePage({ now: SNAP_NOW, share }).run(code);

test('P 화면은 오류 없이 그려진다', () => {
  for (const [name, code] of SCREENS) {
    const h = draw(code, false);
    assert.ok(h.length > 200, name + ' 화면이 비어 있어요');
    assert.doesNotMatch(h, /화면 오류/, name);
  }
});

test('같은 조건이면 같은 화면이 나온다 (기준선 비교가 의미 있는지)', () => {
  for (const [name, code] of SCREENS) assert.equal(draw(code, false), draw(code, false), name);
});

for (const [name, code] of SCREENS) {
  test('P 화면 기준선: ' + name, () => {
    checkBaseline('personal/screens/' + name + '.html', draw(code, false) + '\n');
  });
}

test('P 시작 화면(render 직후 홈) 기준선', () => {
  checkBaseline('personal/screens/boot-view.html', makePage({ now: SNAP_NOW }).view() + '\n');
});
