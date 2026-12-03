# Rider Log

배달 라이더용 운행 기록 안드로이드 앱. 배민커넥트·쿠팡이츠 배달 파트너 화면을 자동 인식해 콜·픽업·완료를 기록하고,
기록·지도·도감·가계부·운행 비서로 보여 준다.

- 설치: https://ko123tp-collab.github.io/riderlog-download/
- 구조와 계산 기준: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- 기능 목록: [docs/FEATURES.md](docs/FEATURES.md)
- 빌드와 배포: [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)
- 작업 지침(Claude): [CLAUDE.md](CLAUDE.md)

## 기록은 어디에 저장되나요
기록은 먼저 **폰 안**(SQLite `rider.db`)에 저장되고, 앱 종류에 따라 아래처럼 **GitHub 비공개 저장소로 업로드**된다.

| 앱 | 업로드 경로 | 저장 위치 | 올라가는 것 |
| --- | --- | --- | --- |
| 개인용 `com.rider.log` | 앱 → GitHub API 직접(폰 설정에 넣은 토큰) | 비공개 `riderlog-data` | 근무일별 운행·배달 기록과 GPS 경로, 정산표, 가게 목록, 가계부, 게임 상태, 카메라 목록, 최근 이틀 화면 기록(전화번호·주소 가림). 배달 기록의 고객 주소는 지우고 올림 |
| 배포용 `io.github.ko123tp.riderlog` | 앱 → Cloudflare Worker 수신함 → GitHub | 비공개 `riderlog-share` | **기록 공유에 동의한 경우에만** 운행 시간, 배달 건별 시각·종류·단가·가게, 시간대별 주행 거리. GPS 경로는 따로 동의했을 때만. 고객 주소·가계부·화면 기록 원본은 보내지 않음 |

배포용 앱에는 GitHub 토큰이 없다. 매일 아침 분석 리포트가 만들어지는 과정은 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) "데이터 흐름" 참고.

푸시하면 GitHub Actions가 개인용·배포용 APK를 빌드한다. 서명 키는 저장소에 없고 Actions Secrets에만 있다.
