# Rider Log — 개발과 배포

## 빌드
- `.github/workflows/build.yml`: **main push 에만** 실행(정식 릴리스). Java 17, Gradle 8.9로 `assemblePersonalDebug assembleShareDebug`.
- `.github/workflows/test.yml`: Pull Request 에서 실행. `node --test "tools/test/*.test.mjs"`(TZ=Asia/Seoul), Kotlin 단위 시험(`app/src/test`, Robolectric), P·S 빌드, P 지문(매니페스트·클래스·파일 목록)을 main 빌드와 비교(참고).
- 로컬 화면·계산 시험: `TZ=Asia/Seoul node --test "tools/test/*.test.mjs"` (기준선 갱신은 `UPDATE_BASELINE=1`). `parity.test.mjs`는 `python3`·`java`가 필요하다(GitHub 러너엔 기본 설치).
- 서명 키는 저장소에 없다. Secrets `KEYSTORE_B64`, `KEYSTORE_PASSWORD`에서 빌드 때만 꺼낸다. 지우면 다음 업데이트 때 재설치가 필요하다.
- 버전: `versionCode = GITHUB_RUN_NUMBER`, `versionName = 1.0.<run>`.
- 결과: 이 저장소 Releases에 `build-N`(개인용 `RiderLog-N.apk`)과 `share-N`(배포용, prerelease).
- **문서만 바꾼 커밋은 `[skip ci]`** 를 메시지에 넣어 빌드를 건너뛴다.

## 사용자에게 배포
1. 이 저장소 Release에서 APK 두 개를 받는다.
2. `riderlog-app`(공개 배포 저장소, 2026-12-04 S6로 `riderlog-download`에서 옮김)의 `apk/RiderLog.apk`(배포용), `apk/RiderLog-personal.apk`(개인용)를 교체하고 `apk/version.txt`에 run 번호를 적는다.
3. 같은 커밋에서 `notes.json`에 패치노트를 추가한다(`for`: all / personal / share).
4. `riderlog-app`의 `release.yml`이 `version.txt` 변경을 보고 `build-N` Release를 만든다(make_latest).
5. 두 앱은 `riderlog-app`의 최신 Release에서 자기 `APK_NAME` 파일을 찾아 업데이트한다.

**개인용만 바뀌었을 때:** 이 저장소 `build-N` Release의 `RiderLog-N.apk`(API: `releases/assets/<id>`, `Accept: application/octet-stream`)를 `apk/RiderLog-personal.apk`로 바꾸고 `apk/personal-version.txt`에 N, `notes.json`에 `"for": "personal"`. `release-personal.yml`이 개인용 파일만 붙인 `build-N`을 만든다 → 배포용 앱은 업데이트로 보지 않는다. `apk/version.txt`·`RiderLog.apk`는 건드리지 않고, 두 txt를 한 커밋에서 바꾸지 않는다. 새 지인 다운로드 버튼은 Pages의 `apk/RiderLog.apk`를 직접 가리킨다.

## 미리보기와 확인
- 화면은 `web/`에서 고치고 `node tools/web-build.mjs`로 `app/src/main/assets/index.html` 한 장을 다시 만든다(외부 도구 없음, 두 쪽 같이 커밋, `--check`는 확인만). 앱·시험은 지금처럼 이 한 장을 읽는다.
- `app/src/main/assets/index.html`을 브라우저로 열면 가짜 데이터로 화면을 볼 수 있다(`mockAtlas()`, `mockMoney()`).
- 실제 기기 확인은 마스터 폰에서 한다. Play 프로텍트가 막으면 검사를 잠깐 끄고 설치.
- 계산을 바꿨다면 `riderlog-data/정산/*.csv`(앱이 만든 값)와 숫자가 같은지 확인한다.

## 새 기능을 넣을 때
1. `docs/FEATURES.md`에 줄을 먼저 정한다(P/S 여부, 들어갈 파일).
2. 배포용과 다르면 `BuildConfig.SHARE` / `appInfo().share` 조건 한 곳으로 가른다.
3. 새 계산은 `ARCHITECTURE.md` "계산 기준"에 있는지 먼저 본다.
4. Bridge 함수를 추가하면 브라우저 미리보기용 가짜 응답도 같이 넣는다.
5. 끝나면 CLAUDE.md "끝낼 때" 순서대로.

## 비밀값
- GitHub 토큰: 개인용 앱 설정에만(코드에 없음). 수신함 토큰: Cloudflare Worker Secret `GH_TOKEN`.
- 콜지수 Worker(`riderlog-callindex`): Secret `SITE_ID`·`SITE_PW`·`READ_KEY`, 변수 `SITE_URL`, KV 바인딩 `DATA`, Cron. 코드는 `node worker/build-callindex.mjs` → `worker/dist/callindex.js`를 편집기에 붙여 넣는다. 시험 `node --test worker/test/*.test.mjs`(CI에는 없음).
- 구글 TTS 키: 개인용은 앱 설정에만, 배포용은 수신함 Worker Secret `TTS_KEY`에만(Text-to-Speech API만 허용한 별도 키). 켜졌는지는 Worker 첫 화면 `tts: on`. 네이버 지도 Client ID는 도메인 제한용 공개값이라 코드에 있다.
- 이 저장소는 공개다. 위 값들을 코드·로그·커밋·문서에 넣지 않는다.
