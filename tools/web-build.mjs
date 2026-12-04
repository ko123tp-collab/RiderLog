// web/ 조각을 합쳐 앱이 읽는 화면 파일(app/src/main/assets/index.html) 한 장을 만든다.
// - web/index.html 의 `@@include 경로` 줄을 그 파일 내용으로 그대로 바꿔 넣는다(다른 가공 없음).
// - 화면을 고칠 때는 web/ 를 고치고 이 스크립트를 돌린 뒤, 두 쪽을 같이 커밋한다.
// 사용: node tools/web-build.mjs          → index.html 다시 만들기
//       node tools/web-build.mjs --check  → web/ 과 index.html 이 같은지 확인만 (다르면 실패)
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const WEB = path.join(ROOT, 'web');
export const OUT = path.join(ROOT, 'app', 'src', 'main', 'assets', 'index.html');

export function buildIndex() {
  const shell = fs.readFileSync(path.join(WEB, 'index.html'), 'utf8');
  return shell.replace(/^@@include (\S+)\n/gm, (_, f) => {
    const s = fs.readFileSync(path.join(WEB, f), 'utf8');
    if (!s.endsWith('\n')) throw new Error(`web/${f} 는 줄바꿈으로 끝나야 해요`);
    return s;
  });
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const html = buildIndex();
  if (process.argv.includes('--check')) {
    if (fs.readFileSync(OUT, 'utf8') !== html) {
      console.error('index.html 이 web/ 와 달라요. web/ 를 고친 뒤 node tools/web-build.mjs 를 실행하세요.');
      process.exit(1);
    }
    console.log('index.html = web/ 합친 결과 (같음)');
  } else {
    fs.writeFileSync(OUT, html);
    console.log('만듦: app/src/main/assets/index.html (' + html.split('\n').length + '줄)');
  }
}
