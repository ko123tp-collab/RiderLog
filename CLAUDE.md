# Rider Log — Claude 작업 지침

이 저장소는 **공개**다. 토큰·키·비밀번호·사용자 id·실제 운행 데이터·개인 설정은 절대 넣지 않는다.
운영 정보(사용자 목록, 예약 작업, 리포트 프롬프트)는 비공개 `riderlog-data` 저장소에 있다.

## 먼저 읽을 것 (필요한 것만)
- 새 대화 시작: `docs/TODO.md`의 "진행 중 / 인수인계"만 읽는다.
- 화면·문구 수정: `docs/FEATURES.md`에서 해당 기능 줄 → 거기 적힌 파일의 그 구역만 연다.
- 데이터·계산·업로드: `docs/ARCHITECTURE.md`의 "데이터 흐름", "계산 기준".
- 빌드·배포: `docs/DEVELOPMENT.md`.
- 왜 이렇게 만들었는지: `docs/DECISIONS.md`.
- 리포트·지인 데이터·예약 작업: `riderlog-data/docs/OPERATIONS.md` (비공개).
- `app/src/main/assets/index.html`(약 3,200줄)은 통째로 읽지 않는다. `grep -n "/\* =====" `로 구역을 찾고 그 구역만 읽는다.

## 지켜야 할 것
- 수정 전에 범위를 한 줄로 적는다: 바꿀 파일, 바꾸지 않을 파일.
- 관련 없는 파일, 서식, 이름은 건드리지 않는다.
- 데이터 형식(`rider.db` 스키마, 업로드되는 `days/*.json`, `money.json`)은 바꾸지 않는다. 바꿔야 하면 멈추고 마스터에게 묻는다.
- 개인용(personal)과 배포용(share)의 차이는 `BuildConfig.SHARE`(Kotlin) / `appInfo().share`(JS)로만 가른다. 같은 기능을 두 벌 만들지 않는다.
- 같은 계산을 새로 만들지 않는다. 기준은 `docs/ARCHITECTURE.md`의 "계산 기준"과 그 원본 함수(`stats()`, `buildTrips()`)를 따른다.
- 기존 기능을 지우거나 동작을 바꾸려면 마스터 승인을 먼저 받는다.
- 인식기(`Recognizer.kt`, `CoupangRecognizer.kt`), `TrackingService.kt`, `Db.kt`는 그 작업이 목적일 때만 건드린다.
- 문서만 바꾸는 커밋은 메시지에 `[skip ci]`를 붙인다 (푸시마다 APK 빌드가 돌기 때문).

## 끝낼 때 (매번)
1. 확인: 빌드가 되는지(Actions), 바꾼 화면이 열리는지, 계산을 바꿨다면 테스트 결과.
2. `docs/CHANGELOG.md`에 한 줄. 사용자에게 보이는 변화면 `riderlog-download/notes.json`도 (패치노트는 "마스터" 호칭 없이 존댓말, 작은 수정까지 전부).
3. 구조·데이터·계산 기준이 바뀌었으면 해당 docs를 고친다. 문서와 코드가 다르면 코드가 맞고, 문서를 고친다.
4. `docs/TODO.md`의 "진행 중 / 인수인계"를 5줄 이내로 새로 쓴다: 한 일 · 확인한 것 · 못 한 것 · 다음에 할 것 · 주의할 것.

## 말투
- 마스터에게는 존댓말, "마스터" 호칭, 딱딱하지 않게.
- 앱 안의 패치노트·안내 문구는 호칭 없이 존댓말.
