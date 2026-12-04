# Rider Log — 구조

## 1. 앱 내부
- **Android 네이티브(Kotlin) + WebView 한 장.** `MainActivity`가 `assets/index.html`을 `https://ko123tp-collab.github.io/` 기준 주소로 띄운다(네이버 지도 인증 도메인 때문).
- **Bridge:** `MainActivity.Bridge`가 `@JavascriptInterface` 함수 약 117개를 `Android`라는 이름으로 노출. JS에서는 별칭 `A`로 부른다(`A.getData()`, `A.moneyState()` …).
- **화면(JS):** 전역 함수 + 상태 객체 `st` 하나. `setTab()` → `render()`가 탭별 `renderXxx()`를 부른다. 앱 밖(브라우저)에서 열면 `mockAtlas()`·`mockMoney()` 가짜 데이터로 미리보기.
- **저장:** 폰 SQLite `rider.db`(버전 4): `shifts`, `stores`, `events`, `points`, `cameras`. 가계부·게임·설정은 SharedPreferences.
- **자동 인식:** `ScreenReaderService`(접근성)가 고른 배달 앱 화면을 읽어 `Recognizer`(배민) / `CoupangRecognizer`(쿠팡)에 넘기고, 결과는 `TrackingService`가 `events`에 기록.

## 2. 두 가지 빌드 (같은 코드)
| | 개인용 personal | 배포용 share |
| --- | --- | --- |
| 패키지 | `com.rider.log` | `io.github.ko123tp.riderlog` |
| 업로드 | `Sync.kt` → GitHub API 직접 (폰에 저장한 토큰) → 비공개 `riderlog-data` | `Share.kt` → Cloudflare Worker 수신함 → 비공개 `riderlog-share` (앱에 토큰 없음) |
| 리포트 | Claude 앱 알림(브리핑) | `Report.kt`: 매일 8시 `list.json` 확인 → 알림 → 앱 안에서 열기 |
| 분기 | `BuildConfig.SHARE == false` | `BuildConfig.SHARE == true`, JS는 `appInfo().share` |

## 3. 데이터 흐름
1. 운행 중: 인식 이벤트 + GPS 5초 → `rider.db`.
2. 업로드
   - 개인용 `Sync.run()`: 근무일(06:00 기준)마다 `days/YYYY-MM-DD.json`(events·shifts·points·km, 고객 주소 제거), `정산/YYYY-MM.csv`, `stores.json`, `money.json`, `game.json`, `cameras.json`, `capture/*.jsonl.gz`. 내용 해시가 바뀐 파일만, 이틀 넘은 날은 다시 만들지 않음.
   - 배포용 `Share.run()`: 최근 3일 중 바뀐 날만 `POST /upload {id, name, day, app, gps, data}`. GPS는 따로 동의했을 때만. 화면 기록은 `CaptureUpload`로 `/capture`에 1.5MB 조각.
   - 수신함(Worker, 코드 사본 `riderlog-download/tools/inbox.js.txt`): `riders/<id>/days/<day>.json`, `riders/<id>/profile.json`, `riders/<id>/capture/...`에 저장.
3. 아침 분석(Claude 예약 작업, 비공개 저장소 `riderlog-data/docs/OPERATIONS.md` 참고)
   - 07:23 지인 리포트 → `riderlog-download/r/<해시>/<날짜>/index.html` + `list.json` (GitHub Pages)
   - 07:27 마스터 브리핑(숫자는 `tools/analyze.py` JSON, 실패하면 원본 직접 계산) → Claude 앱 푸시 + `riderlog-data/lines/<오늘>.json`(맞춤 대사)
4. 앱이 받는 것: 개인용 `Secretary.fetchDaily()`가 `lines/<오늘>.json`, 배포용 `Report.fetch()`가 `list.json`.
5. 앱 업데이트: `MainActivity`가 `riderlog-download`의 최신 Release에서 `BuildConfig.APK_NAME` 파일을 찾음.

## 4. 계산 기준 (모든 곳이 이 기준을 따른다)
원본 구현: `index.html`의 `stats()`·`buildTrips()`, Kotlin `Sync.dayRow()`(정산 CSV).
| 항목 | 기준 | 원본 |
| --- | --- | --- |
| 근무일 | 06:00 KST부터 24시간. 18:00~다음 날 02:00 운행은 앞 날짜 | `Sync.run()`, `Share.run()` |
| 근무시간 | shift 시작~끝의 합(끝이 없으면 지금까지) | `stats()`, `dayRow()` |
| **콜 수** | **ACCEPT + REJECT**. OFFER(콜 제안 화면) 수와 섞지 않는다 | `stats().offers`, CSV `콜수` |
| 수입 | DELIVER amount 합. 금액 없는 완료는 "금액 미입력"으로 따로 셈 | `stats()`, CSV |
| 시급 | 수입 ÷ 근무시간(0.1시간 미만이면 계산 안 함) | `stats()` |
| 주행 거리 | `km`(시간대 시작 ts → 미터) 합 | `stats()`, CSV |
| 주문 짝 맞추기 | 코드 일치 → 같은 가게(픽업해 들고 있던 건 우선) → 코드 없는 열린 건. 완료 코드가 틀리면 들고 있던 건 중 가장 오래된 것. 3시간 진행 없으면 닫음. OFFER→ACCEPT는 90초 이내 | `buildTrips()` |
| 이동 시작 | 앞 배달을 들고 가던 중 수락한 건은 앞 배달 완료 시각부터 | `buildTrips()`의 `go` |
| 묶음 | 픽업~완료 사이에 다른 건이 완료되면 묶음 (`via`) | `buildTrips()` |
| 조리 대기 | ARRIVE → 다음 PICKUP, **1시간 미만만**. 1시간 넘으면 정상 값으로 쓰지 않고 "이상 기록"으로 따로 표시. 리포트는 같은 초(0초) 건도 제외 | `stats().waits` + 리포트 규칙 |
| 빈 시간 | 들고 있는 주문이 없을 때 완료→다음 수락 15분 이상. 6분 이상 멈춤은 휴식일 수 있음 | 리포트 규칙 |
| 인식 구멍 | GPS는 움직이는데 이벤트가 30분 넘게 없음 → 부분 기록 | 리포트 규칙 |
| 유효 근무일 | 부분 기록 아님 **그리고** 운행 2시간 이상. 비교 기준선(14일 평균 등)은 유효 근무일만 | 리포트 규칙 |
| 동네 | `assets/atlas/atlas.json` 격자(150m, 강남·서초 40개 행정동)로 좌표 → 동 | `Atlas.kt` |
| 실수령 | 3.3%, 고용보험, 건당 77원을 뺀 돈. 보스·목표·게이지·홈 수입 | `index.html` `FEE_PER` 부근 |
| 플랫폼 | 그날 OFFER amount가 대부분 비면 쿠팡이츠, 아니면 배민 | 리포트 규칙 |
| 시급 원인 분해 | 근무시간 = 처리 시간(주문 시작~끝 구간의 합집합, 묶음 겹침 한 번) + 빈손 시간(나머지, 휴식 포함). 완료 1건당 빈손·처리 분과 단가를 기준(14일 유효일 합산 / 지난주 같은 요일)과 비교해 "그 항목만 기준이었다면" 시급과의 차이(원)로 순위. 항목 합 ≠ 전체 차이(나머지는 `residual_won`) | `tools/analyze.py` `diagnosis` |

앱 기준과 다르게 계산해야 할 일이 생기면 새 기준을 만들지 말고 차이와 이유를 먼저 보고한다.

## 5. 알려진 중복 (의도적으로 남겨 둠)
- 주문 짝 맞추기: JS `buildTrips()`와 Kotlin `Atlas.kt`(도감·경험치용)가 따로 있다. 게임에 영향이 있어 통합하지 않는다.
- 하루 성적: JS `stats()`와 Kotlin `Sync.dayRow()`. CSV는 분석 스크립트의 대조 기준으로 쓴다.
