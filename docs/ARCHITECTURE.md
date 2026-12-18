# Rider Log — 구조

## 1. 앱 내부
- **Android 네이티브(Kotlin) + WebView 한 장.** `MainActivity`가 `assets/index.html`(`web/` 조각을 `tools/web-build.mjs`로 합친 한 장)을 `https://ko123tp-collab.github.io/` 기준 주소로 띄운다(네이버 지도 인증 도메인 때문).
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
   - 개인용 `Sync.run()`: 근무일(06:00 기준)마다 `days/YYYY-MM-DD.json`(events·shifts·points·km, 그날 미션이 있으면 `missions`(2026-12-06), 고객 주소 제거), `정산/YYYY-MM.csv`, `stores.json`, `money.json`, `game.json`, `cameras.json`, `capture/*.jsonl.gz`. 내용 해시가 바뀐 파일만, 이틀 넘은 날은 다시 만들지 않음.
   - 배포용 `Share.run()`: 최근 3일 중 바뀐 날만 `POST /upload {id, name, day, app, gps, data}`. `data`에 그날 미션(`missions`)과 건수 프로모션 설정(`promo`, 목표 탭 값, 안 했으면 null — 1.0.103부터). GPS는 따로 동의했을 때만. 보내는 항목(`Share.clean`, v125): 이벤트 시각·종류·가게 번호·금액·앱, 콜은 가게 이름·도착 동·구·표시, 수락·거절은 가게 이름(+시간초과), 도착·픽업·완료는 주문번호, 쿠팡 콜은 '쿠팡 N건·Xkm·할증'. 고객 주소·건물은 안 보냄. GPS는 하루 최대 약 2만 점(`trackJson`, 개인용도 같음). v125 첫 실행 때 첫 운행 날부터(최대 90일) 한 번 다시 보냄. 화면 기록은 `CaptureUpload`로 `/capture`에 1.5MB 조각.
   - 수신함(Worker, 코드 사본 `riderlog-app/tools/inbox.js.txt`): `riders/<id>/days/<day>.json`, `riders/<id>/profile.json`, `riders/<id>/capture/...`에 저장.
3. 아침 분석(Claude 예약 작업, 비공개 저장소 `riderlog-data/docs/OPERATIONS.md` 참고)
   - 07:23 지인 리포트 → 숫자는 `tools/analyze.py`, 페이지는 `tools/report/render.py`(모양 `template.html` + 예약 작업이 쓰는 문장 `text.json`) → 비공개 `riderlog-reports/r/<해시>/<날짜>/index.html` + `list.json` (앱은 보안 수신함으로 읽음, 공개 게시는 12/4 S5로 중단)
   - 07:27 마스터 브리핑(숫자는 `tools/analyze.py` JSON, 실패하면 원본 직접 계산) → Claude 앱 푸시 + `riderlog-data/lines/<오늘>.json`(맞춤 대사) + `suggest/<오늘>.json`(오늘의 제안 하나, 다음 날 `--suggest`로 판정)
4. 앱이 받는 것: 개인용 `Secretary.fetchDaily()`가 `lines/<오늘>.json`, 배포용 `Report.fetch()`가 `list.json`.
5. 앱 업데이트: `MainActivity`가 `riderlog-app`의 최신 Release에서 `BuildConfig.APK_NAME` 파일을 찾음.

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
| 주문 짝 맞추기 | 코드 일치 → 같은 가게(픽업해 들고 있던 건 우선) → 코드 없는 열린 건. 완료 코드가 틀리면 들고 있던 건 중 가장 오래된 것. 3시간 진행 없으면 닫음. OFFER→ACCEPT는 90초 이내 | `buildTrips()` (Python 사본 같음, 도감·경험치는 별도 — 5장) |
| 이동 시작 | 앞 배달을 들고 가던 중 수락한 건은 앞 배달 완료 시각부터 | `buildTrips()`의 `go` |
| 묶음 | 픽업~완료 사이에 다른 건이 완료되면 묶음 (`via`) | `buildTrips()` |
| 조리 대기 | ARRIVE → 다음 PICKUP, **1시간 미만만**. 1시간 넘으면 정상 값으로 쓰지 않고 "이상 기록"으로 따로 표시. 리포트는 같은 초(0초) 건도 제외 | `stats().waits` + 리포트 규칙 |
| 빈 시간 | 들고 있는 주문이 없을 때 완료→다음 수락 15분 이상. 6분 이상 멈춤은 휴식일 수 있음 | 리포트 규칙 |
| 인식 구멍 | GPS는 움직이는데 이벤트가 30분 넘게 없음 → 부분 기록 | 리포트 규칙 |
| 유효 근무일 | 부분 기록 아님 **그리고** 운행 2시간 이상. 비교 기준선(14일 평균 등)은 유효 근무일만 | 리포트 규칙 |
| 동네 | `assets/atlas/atlas.json` 격자(150m, 강남·서초 40개 행정동 + 행정동이 따로 없는 법정동 6개(우면·자곡·율현·신원·염곡·원지) = 46개, `ver` 3)로 좌표 → 동 | `Atlas.kt` |
| 실수령 | 3.3%, 고용보험, 건당 77원을 뺀 돈. 보스·목표·게이지·홈 수입 | `web/js/money.js` `FEE_PER` 부근 |
| 정산 나누기·고정비 쿠션 (P, 12/8) | 입금은 번 날(입금 전날부터 근무일 n개) `mPlan` 몫대로: 근무비 남김 → 고정비(그날 마감분 + 평평한 몫) → 생활비 → 휴무 용돈(2주치까지) → 저축 대출 → 쿠션 → 저축. 쿠션 = clamp(고정비 금고 − needNow, 0, rS × cushionWork), rS = 반복 고정비 월평균 ÷ (한 달 근무일 × kE), needNow = max(누적 미납 고정비 − rS × 근무일 × kE). 쿠션은 고정비 납부 계산에서 뺌 | `web/js/money.js` `mPlan()`, `makeMoves()` |
| 시장 지표 (analyze v3) | 콜의 추이는 시장 숫자로: 시간대별 빈손 비율(근무 중 들고 있는 게 없는 시간), 빈손이 된 뒤 다음 일 시작까지(중앙값, 90분 넘으면 쉼으로 제외), 빈손 1시간당 콜 제안(빈손 15분 미만이면 없음), 제안 단가(배민만). 동네는 빈손이 시작된 곳(마지막 완료 위치). 배민·쿠팡은 합치지 않음. 배차 끔~켬 구간(켬이 없으면 운행 끝까지)은 빈손·대기 표본에서 뺌(`off_min`, v7) | `market()`, `baseline.market_hours` |
| 구간 분석 (analyze v4) | 버튼이 아니라 GPS로 한 건을 ①가게까지(출발점→가게 반경 100m 도착) ②가게(세움→다시 출발) ③고객지까지(→완료 지점 반경 80m) ④전달(도착→완료)로 나눔. 가게 방문은 도착·픽업 버튼과 가장 잘 겹치는 방문. 완료를 달리면서 눌렀으면(앞뒤 30초 150m 이상 이동) 픽업 뒤 마지막으로 1분 넘게 멈춘 곳을 고객지로. 가게 도착을 그 가게 평소보다 5분(최소 8분) 넘게 늦게 누르면 '늦게 누름'. 평소 = 같은 사람 지난 60일: 가게·전달은 같은 플랫폼, 이동은 직선거리 구간별(묶음 ③ 제외). 달리는 중 = 5km/h 이상. 우회율(실제 경로÷직선)은 동네마다 평소 값이 5번 이상 쌓이면 그 동네 값과 비교(`detour_expected`) | `leg_rows()`, `usual_legs()`, `legs_report()` |
| 도착 건물 (analyze v4+) | 배민 콜 화면 전달지에서 건물·단지 이름만 뽑음(번지·동·호수 버림, 띄어쓰기·끝 '아파트' 뺌). 콜 제안마다 90초 안 수락/거절, 거절했으면 다음 수락까지 분. `legs.by_building`: 건물별 간 건의 ④전달 시간(지난 60일 중앙값·오늘), 받은/거절한 콜 수, 거절 뒤 다음 수락까지. `legs.rejects`: 오늘 거절 목록. 전달지가 없는 기록(지인 앱)은 비어 있음 | `dest_building()`, `offer_decisions()`, `building_report()` |
| 그날 번 돈 (analyze `earnings`) | 배달료 + 달성한 미션 보상 + 건수 프로모션. 미션·프로모션 지급일 = 수요일~화요일 근무분을 다음 금요일(배민·쿠팡 같음). 건수 프로모션은 앱 `promoState()`와 같은 설정(플랫폼별 `payFrom`번째부터 건당 `perCall`, `weekTarget` 미달이면 미확정, `adjust` 반영)으로 그 주 수요일부터 셈, 그날 몫 = 그날 완료 중 지급 시작 건수 이후. 앱 표시가 없는 옛 기록은 그 플랫폼으로 셈. 설정은 마스터 `money.json`, 지인은 하루 기록의 `promo`(없으면 앱이 아직 안 보냄). 리포트 첫 KPI만 이 합계, 시급·건당·시간대 수입은 배달료만 | `earnings()`, `promo_day()`, `payday()` |
| 시간대 수입 (분석·리포트) | 한 건의 배달비를 수락→완료 구간에 비례해 시간대에 나눔(`income_alloc`, `rate_alloc`). 추정 수락은 가게 도착 20분 전보다 앞서지 않게, 구간은 최대 90분. 근무 20분 미만 시간은 시급 없음(`short`). 하루 합계·앱 수입·보스·정산은 완료 기준 그대로 | `work_span()`, `market()` |
| 배달 미션 | 미션 시간대 안에 **수락**한 건이 완료되면 1건(완료 시각 무관). 수락 기록이 없으면 60분 안 같은 금액 OFFER, 없으면 건 시작. 배민 화면 진행 숫자가 있으면 우선(끝난 뒤 본 숫자는 그대로, 진행 중엔 큰 쪽). 보상은 보스·탑(`Money.dayBoss`)에만, 수입·시급·CSV 제외. 실수령 3.3%만 | `missionState()`, `Missions.kt` |
| 플랫폼 | 그날 OFFER amount가 대부분 비면 쿠팡이츠, 아니면 배민 | 리포트 규칙 |
| 배차 연구 (`dispatch`, 12/8) | 콜마다 **들어온 순간** 상태(v9~: 카드 남은 초·`#대기N초`·NOTIFY `+N초`로 도착 시각 역산 `offer_arrival`/`lapse_arrival`, 연 순간 `state_open`은 참고; 빈손·완료 직후 20초·픽업 직후 20초(v11, `JUST_S`)·가게 가는 중·가게에서 대기·전달 가는 중), 여는 방식(`#바로` / 배너 `#대기N초`), 표시(조리완료·할증·묶음), 권 내외, 도착 동네 실질 시급(5건 이상), 결정, 다음 미션까지 분. 표: 상태별·여는 방식별·미션 30분 전·조리완료·할증. 배너 `NOTIFY`(메모 `+N초` = '[신규]' 알림 뒤 N초 만에 봄, 없음 = 배민 보던 중 뜸, `추정` = 돌아와 봤는데 알림 없음, v115~)·흘림 `LAPSE`(콜 끝 시각, 메모 `늦게 봄` = 남은 3초 미만에 처음 봄, 수락률 제외) 수. v7~10 `lapse`: 흘림별 행(들어온 순간 상태·동네, `state_end`·`n`·늦게 봄·다음 배너까지·다음 확인 콜), 상태별 흘린 뒤 vs 확인한 뒤(`lapse_late` 제외), `lapse_est`(추정 콜), `lapse_orders`(흘린 배너 N건 합). v8에서 게이지 오차 삭제. 오늘 + 최근 15일 | `tools/analyze.py` `dispatch_report` |
| 권 내 수락률 (`zone`) | 권역(비공개 `riderlog-data/config/zones.json`, 법정동 또는 구) 안에서 픽업·도착이 둘 다인 콜만 셈. 하나라도 밖이면 권 외, 배민 B마트·편의점·마트 제외, 모르면 unknown. **배민(v124·analyze, 12/11 배민 화면 공식): 1 − 권 내 거절·취소 ÷ (완료 + 권 내 거절·취소)** — 결정 기록 없는 카드(v125)는 그 가게 배달이 있으면 수락, 60분 지나면 거절, 90초 안 같은 카드는 한 번(지인 기록은 2분 안 결정·수락 없는 배달이 있으면 안 셈), 앱도 묶음 1건 — 완료는 권 외·묶음 주문 포함 전부, B마트·00~06시 완료 제외(`zone_done`), 거절 여유 = 완료 × 0.25 − 권 내 거절·취소. 쿠팡은 수락 ÷ (수락 + 거절 + 취소 의심). 취소 의심 = 수락했는데 픽업·완료 없음. 배민은 00:00~05:59 콜 제외(`night_free`, 12/9). 콜 결정은 같은 가게의 수락·거절을 2분 안에서 짝. **묶음 콜(v12, `zone_units`)은 콜 하나** — 한 곳이라도 권 외면 묶음 전체 권 외, 모두 권 내면 권 내, 모르는 곳이 섞이면 unknown(수락률에서 뺌, A안). 주간 = 수요일 근무일부터. 앱 `AcceptRate.kt`도 실시간 계산(운행 화면·알림줄, 권역은 앱 설정)하고 v125부터 묶음도 콜 하나(리포트와 같은 규칙). 픽업은 수락 건 GPS → 가게 좌표(v12: 마스터 `stores.json`·모든 지인이 그때까지 간 가게를 이름으로 공유, `pool_store_names`) → 지점명(예 '양재점', 강남역·선릉은 후보 동 여러 개 — 모두 권 안일 때만 권 내). 콜이 뜬 순간 내 위치로 추정은 안 씀(오차 큼). 도착은 수락 건 GPS → 콜 메모 '(○○동)'·지인 앱 `drop` | `tools/analyze.py` `offer_places`·`zone_units`·`zone_counts`·`zone_rate`·`pool_store_names` |
| 실질 시급 (`values`) | 완료 건마다 배달료 ÷ (수락→완료 `work_span` + 끝난 뒤 다음 일까지 빈손, 묶음 중간 완료는 0, 운행 끝·90분 넘는 쉼은 제외). 도착 동네별 중앙값, 지난 60일 마스터·지인·배민·쿠팡·낮·밤 합산(건수 구분 표시) | `tools/analyze.py` `trip_values`·`value_table` |
| 시급 원인 분해 | 근무시간 = 처리 시간(주문 시작~끝 구간의 합집합, 묶음 겹침 한 번) + 빈손 시간(나머지, 휴식 포함). 완료 1건당 빈손·처리 분과 단가를 기준(14일 유효일 합산 / 지난주 같은 요일)과 비교해 "그 항목만 기준이었다면" 시급과의 차이(원)로 순위. 항목 합 ≠ 전체 차이(나머지는 `residual_won`) | `tools/analyze.py` `diagnosis` |

| 실험 퀘스트 (`--exp-init`/`--exp-report`, 12/17) | 외곽 콜사 = 운행 중·손 빔·마지막 완료(또는 다시 켠 운행 시작) 뒤 5분 무수락, 그때 동이 외곽. 외곽/안쪽 = 서초A 동 + 맞닿고 기록에 나온 동, 최근 28일 06~22시 마스터(12/11~)+벤리붕이, 체류(Atlas.dwellShift 규칙) 3% 미만 또는 배너 밀도(배너 있는 날만) 중앙값 60% 미만이면 외곽, 실험 동안 고정. 에피소드 끝 = 다음 수락, 60분 = 수락부터 세전 완료 합. 12/18~ 실험 파일마다 `rule.hours`(자정 넘김 가능)·`area`(동네 범위 권역)·`riders`(참여자) — exp2 마스터 야간 20-4시·강남A·마스터만 | `Experiment.kt`, `analyze.py` 실험 구역 |

| 콜 흐름 `flow` (v13, 12/18) | 콜 간격 = 수락→다음 수락(start·end 포함), over = 2시간대 본인 28일 p75 초과(end 제외). 갈 만한 콜 = accepted + rejected_other. 데드엔드 = 도착 법정동 내린 뒤 5분+ 빈손 20%↑(주간/야간, 모든 사람 60일). wait_map = 2시간대×행정동 빈손 분÷수락 | `analyze.py` 콜 흐름 구역 |
| 꿀존 `--honey` (12/18) | 셀 150m, 점수 = Σ픽업 가중×커널(0.4km 1 → 1km 0.1). 가중 = 시각(1/.5/.15) × 요일(1/.6/.3) × 0.5^(경과일/14) × (데드엔드행 0.5). 상위 5곳(600m 떨어짐), wait = (500m 빈손 분 + 사전값×2)/(수락 + 2). 앱 추천 = 직선×1.3÷속도 + wait 최소 | `analyze.py` 꿀존 구역, `Honey.kt`, `web/js/map-dex.js` |

앱 기준과 다르게 계산해야 할 일이 생기면 새 기준을 만들지 말고 차이와 이유를 먼저 보고한다.

## 5. 알려진 중복 (의도적으로 남겨 둠)
### 주문 짝 맞추기는 세 곳 (2026-12-04 검토, 통합 안 함)
| 위치 | 쓰는 곳 | 관계 |
| --- | --- | --- |
| JS `index.html` `buildTrips()` | 일별 탭 배달별·배달 상세 (저장 안 함) | **원본** |
| Python `tools/analyze.py` `build_trips()` | 브리핑·`diagnosis`·`stats/` | JS를 그대로 옮긴 사본. **JS와 결과가 같아야 함** |
| Kotlin `Atlas.kt` `rebuildShift()` | 폰 `trips` 표 → 도감·지도·능력치·장거리 경험치·업적 | 목적이 다른 별도 계산. 옛 규칙 + V2(`matchV2From` 뒤 운행) |

- **JS ↔ Python**: `tools/test/parity.test.mjs`가 같은 가짜 기록으로 건별 비교(붙은 기록·가게·번호·배달료·추정·시작/끝/이동 시작·앞 배달·묶음·소요 시간·이동 거리). 한쪽을 고치면 다른 쪽도 같이 고친다. 검사가 실패하면 임의로 맞추지 말고 마스터에게 먼저 보고.
- **주문번호 규칙**(배민 4자리 / 쿠팡 6자리 / `· 추정`): JS `buildTrips()`의 `code`, Kotlin `Db.orderCode()`, Python `CODE_RE` 세 곳. 같은 검사가 문자열과 실제 읽은 결과(같은 입력 27개)를 비교한다. Kotlin은 같은 정규식 엔진(java.util.regex)으로 `tools/test/OrderCode.java`가 흉내 낸다 — `orderCode()` 호출 방식이 바뀌면 검사가 알려 준다.
- **Kotlin은 동결**: 옛 규칙(v2=false)은 절대 바꾸지 않는다. 기록 수정·가게 합치기 때 과거 운행을 전부 다시 계산하므로 바꾸면 과거 경험치·업적·레벨이 바로 달라진다. V2를 바꾸는 것도 마스터 승인 후, 새 버전 표시를 두고 그 뒤 운행부터만.
- **JS와 Kotlin은 일부러 다르다**(맞추지 않는다):

| | JS (화면 분석) | Kotlin (도감·경험치) |
| --- | --- | --- |
| 한 건 | 수락 하나 = 한 건(완료 없으면 "진행 중") | 완료 1번 = 1행 |
| 범위 | 근무일 | 운행(shift)마다 |
| 연결 | 수락에 가게 이름·90초 안 콜 화면·조리완료까지 | 수락은 시각만, 콜 화면·조리완료 안 씀 |
| 번호 오인식 | 들고 있던 가장 오래된 건(뒤에 그 번호 완료가 나오면 제외) | 옛: 번호 안 봄 / V2: 안 맞으면 빈 행 |
| 3시간 진행 없음 | 닫음 | 규칙 없음(운행 끝에 버려짐) |
| 배달료 | 완료 금액, 없으면 콜 화면 금액 | 완료 금액만 |
| 거리 | 이동 시작(`go`)~완료 = 가게 가는 길 포함 | 옛: 픽업(없으면 수락)~완료 / V2: max(픽업·수락, 앞 완료)~완료 |
| 소요 | 완료 − 이동 시작 | `cycle_ms` = 앞 완료 → 이번 완료(최대 60분) |

- **장거리 경험치 기준은 픽업 뒤 거리 그대로**(2026-12-04 마스터 결정). 가게까지 가는 거리를 따로 보여 주는 건 나중에 별도 지표로 검토(경험치 기준은 안 바꿈).
- 수익 지도의 동네 시간당은 v123부터 `cycle_ms`(가게 기준)가 아니라 **머문 구간**(`Atlas.dwellShift`: 동네 ±1칸에 머문 시간 ÷ 그 안에서 잡은 콜 배달료, 5분 끊김·10분 미만 버림·밖에서 물고 온 콜 들고 있는 시간 제외)으로 센다. `trips`는 읽기만.
- 짝 맞추기와 상관없는 것: 기본 경험치(1원=1XP), 상인 능력치(수입), "배달 N건" 업적은 완료 기록을 그대로 센다.

- 하루 성적: JS `stats()`와 Kotlin `Sync.dayRow()`. CSV는 분석 스크립트의 대조 기준으로 쓴다.
