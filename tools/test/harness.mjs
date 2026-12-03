// index.html 화면 스크립트를 Node vm 안에서 실행하는 시험용 하네스.
// - 실제 앱 코드는 고치지 않고, 브라우저 미리보기용 가짜 응답(makeMock)을 그대로 쓴다.
// - 시각은 고정값으로 막고, 타이머·네트워크는 실행하지 않는다.
// - 진짜 기록·실제 휴대폰 데이터는 쓰지 않는다(전부 가짜 데이터).
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

export const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
export const INDEX = path.join(ROOT, 'app', 'src', 'main', 'assets', 'index.html');

if (process.env.TZ !== 'Asia/Seoul') {
  // 시간대가 다르면 근무일(06시 기준) 계산이 달라지므로 시험을 멈춘다.
  throw new Error('시험은 TZ=Asia/Seoul 로 실행해야 해요 (예: TZ=Asia/Seoul node --test tools/test)');
}

let SCRIPT_CACHE = null;
export function pageScript() {
  if (SCRIPT_CACHE) return SCRIPT_CACHE;
  const html = fs.readFileSync(INDEX, 'utf8');
  const a = html.indexOf('<script>');
  const b = html.lastIndexOf('</script>');
  if (a < 0 || b < 0 || html.indexOf('<script>', a + 1) >= 0) throw new Error('index.html 스크립트 구역을 찾지 못했어요');
  SCRIPT_CACHE = new vm.Script(html.slice(a + '<script>'.length, b), { filename: 'index.html' });
  return SCRIPT_CACHE;
}

function fakeElement(tag) {
  const cls = new Set();
  return {
    tagName: String(tag || 'DIV').toUpperCase(), innerHTML: '', textContent: '', className: '', value: '', style: {}, dataset: {},
    classList: { add: c => cls.add(c), remove: c => cls.delete(c), contains: c => cls.has(c), toggle: (c, on) => { const v = on === undefined ? !cls.has(c) : !!on; if (v) cls.add(c); else cls.delete(c); return v; } },
    addEventListener() {}, removeEventListener() {}, appendChild(x) { return x; }, remove() {}, setAttribute() {}, getAttribute() { return null; },
    querySelector() { return null; }, querySelectorAll() { return []; }, closest() { return null; }, focus() {}, scrollIntoView() {},
    getBoundingClientRect() { return { left: 0, top: 0, width: 360, height: 640 }; }, getContext() { return null; }
  };
}

/**
 * 고정 시각으로 화면 스크립트를 한 번 실행한 새 환경을 만든다.
 * @param {object} o
 * @param {number} o.now        고정 시각(ms)
 * @param {boolean} [o.share]   true면 지인용(S) 미리보기 (기본 false = 개인용 P)
 * @param {object|string} [o.mm] 가짜 가계부(window._mm)를 이것으로 바꿔 실행
 * @param {(ctx)=>void} [o.before] 스크립트 실행 전에 window 에 값을 넣을 때
 */
export function makePage({ now, share = false, mm = null, before } = {}) {
  if (typeof now !== 'number') throw new Error('now(고정 시각)가 필요해요');
  const RealDate = Date;
  class FixedDate extends RealDate {
    constructor(...a) { if (a.length === 0) super(now); else super(...a); }
    static now() { return now; }
  }
  const els = {};
  const store = new Map();
  const document = {
    getElementById: id => els[id] || (els[id] = fakeElement('div')),
    createElement: t => fakeElement(t),
    querySelectorAll: () => [], querySelector: () => null,
    body: fakeElement('body'), head: fakeElement('head'), documentElement: fakeElement('html'),
    activeElement: null, addEventListener() {}
  };
  const ctx = {
    console, Date: FixedDate, Math, JSON, Intl, Promise, Set, Map, Array, Object, String, Number, Boolean, RegExp, Error, Symbol,
    parseInt, parseFloat, isNaN, isFinite, encodeURIComponent, decodeURIComponent,
    document,
    location: { protocol: 'file:', href: 'file:///android_asset/index.html' },
    localStorage: { getItem: k => (store.has(k) ? store.get(k) : null), setItem: (k, v) => store.set(k, String(v)), removeItem: k => store.delete(k), clear: () => store.clear() },
    matchMedia: () => ({ matches: false, addEventListener() {} }),
    fetch: () => Promise.reject(new Error('시험 환경에서는 네트워크를 쓰지 않아요')),
    setTimeout: () => 0, clearTimeout() {}, setInterval: () => 0, clearInterval() {},
    requestAnimationFrame: () => 0, scrollTo() {}, alert() {}, confirm: () => false, prompt: () => null,
    navigator: { userAgent: 'node-test', vibrate() {} }
  };
  ctx.window = ctx;
  ctx.globalThis = ctx;
  ctx._share = !!share;
  vm.createContext(ctx);
  // 가짜 가계부를 바꿔 끼울 때: mockMoney()는 window._mm 이 있으면 그것을 쓴다
  if (mm != null) { ctx.__mmJson = typeof mm === 'string' ? mm : JSON.stringify(mm); vm.runInContext('window._mm = JSON.parse(__mmJson)', ctx); }
  if (before) before(ctx);
  pageScript().runInContext(ctx);
  const page = {
    ctx,
    /** 화면 스크립트 안에서 식을 실행한다 (const/let 전역도 보임) */
    run(code) { return vm.runInContext(code, ctx); },
    /** 값을 JSON 으로 꺼낸다 (vm 바깥과 객체 원형이 달라서 비교용으로 정리) */
    json(code) { return JSON.parse(vm.runInContext('JSON.stringify(' + code + ')', ctx)); },
    view() { return els.view ? els.view.innerHTML : ''; }
  };
  return page;
}

/** 2026-12-04 같은 서울 시각을 ms 로 */
export function seoul(y, m, d, hh = 0, mm = 0, ss = 0) { return new Date(y, m - 1, d, hh, mm, ss).getTime(); }

/** 기준선 파일 비교. UPDATE_BASELINE=1 이면 새로 쓴다. */
export function checkBaseline(rel, actual) {
  const file = path.join(ROOT, 'tools', 'test', 'baseline', rel);
  const text = typeof actual === 'string' ? actual : JSON.stringify(actual, null, 1) + '\n';
  if (process.env.UPDATE_BASELINE === '1') {
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, text);
    return { updated: true };
  }
  if (!fs.existsSync(file)) throw new Error('기준선 파일이 없어요: ' + rel + ' (UPDATE_BASELINE=1 로 처음 한 번 만들기)');
  const expected = fs.readFileSync(file, 'utf8');
  if (expected !== text) {
    const e = expected.split('\n'), a = text.split('\n');
    let i = 0; while (i < e.length && e[i] === a[i]) i++;
    throw new Error('기준선과 달라요: ' + rel + ' (' + (i + 1) + '번째 줄)\n  기준선: ' + String(e[i]).slice(0, 300) + '\n  지금  : ' + String(a[i]).slice(0, 300));
  }
  return { updated: false };
}
