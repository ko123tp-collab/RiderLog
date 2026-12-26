# riderlog-inbox Worker v2 (보안 S1)

배포용(share) 앱의 업로드와 리포트 열람을 받는 Cloudflare Worker입니다.
설계와 단계는 비공개 `riderlog-data/docs/SECURITY-PLAN.md`에 있습니다. 이 폴더에는 비밀값·사용자 id를 넣지 않습니다.

## 하는 일
| 경로 | 누가 | 내용 |
|---|---|---|
| `POST /upload`, `/capture` | 앱 | 기존 v1과 같은 형식으로 riderlog-share에 저장. 서명 요청 또는 (전환 기간 동안) 승인된 id의 옛 앱 요청만 받음 |
| `POST /pair` | 앱 | 기기 키 등록 요청 → 대기 + 확인 코드(XXXX-XXXX) |
| `GET /me`, `/report/list`, `/report/<날짜>` | 앱 | 서명 + 1회용 nonce. 본인 리포트 원본만 비공개 저장소에서 읽어 줌 |
| `POST /report/link` | 앱 | 10분짜리 외부 브라우저 링크 발급 |
| `POST /tts` | 앱 | 승인된 기기의 문장을 구글 Chirp 3 HD 음성(mp3)으로 바꿔 줌. 한 사람 한 달 8만 5천 자(전체 85만 자 ÷ 10명)·하루 50번까지, 넘으면 429 → 앱은 폰 음성 |
| `GET /v/<토큰>` | 브라우저 | 링크가 유효하고 키가 폐기되지 않았을 때만 원본 표시 |

Worker는 `auth/keys.json`(승인 목록)을 **절대 쓰지 않습니다.** 승인·폐기는 사람이 GitHub에서 직접 고칩니다.

## 필요한 설정 (Cloudflare 대시보드에서 입력, 채팅·저장소에 붙여 넣지 않음)
| 이름 | 종류 | 내용 |
|---|---|---|
| `GH_TOKEN` | Secret | 기존 것 유지. 최소 권한: 저장소 **riderlog-share 하나만**, Contents **Read and write** (Metadata Read는 자동) |
| `GH_READ_TOKEN` | Secret | 새로 만듦. 최소 권한: 저장소 **riderlog-reports 하나만**, Contents **Read-only** |
| `LINK_SECRET` | Secret | 긴 무작위 문자열. 바꾸면 발급된 링크가 전부 무효 |
| `REPO` | 변수 | 업로드 저장소 (owner/riderlog-share) |
| `REPORTS_REPO` | 변수 | 리포트 원본 저장소 (owner/riderlog-reports) |
| `TRANSITION_UNTIL` | 변수 | 옛 앱 업로드 허용 마지막 날(YYYY-MM-DD). **그날 한국 시간 23:59까지 포함.** 형식이 틀리면 '끝남'으로 처리 → 배포 후 `GET /`로 확인 |
| `NONCES` | KV 바인딩 | 열람 요청 재사용 방지 (120초 보관), AI 음성 사용량(`tc:`)·카메라 음성(`ta:`) |
| `TTS_KEY` | Secret | 구글 클라우드 API 키. **Cloud Text-to-Speech API만** 허용하도록 제한한 배포용 전용 키. 없으면 음성만 꺼지고 나머지는 그대로. `GET /`의 `tts: on`으로 확인 |

## 배포할 파일
Cloudflare 편집기에는 **`worker/dist/worker.js`** 내용을 붙여 넣는다(`node worker/build.mjs`로 만든 것, 시험용 export를 뺀 같은 코드). `inbox.js`를 고치면 다시 만든다.

## 배포 전 확인 (순서대로)
0. 대시보드 **Deployments**에 지금 버전(v1)이 보이는지 확인하고, v1 코드를 따로 복사해 보관합니다(되돌리기 이중 대비).
1. riderlog-share에 `auth/keys.json`이 있어야 합니다. 승인된 지인 id를 키 없이 넣어 둡니다: `{"riders": {"<id>": {"keys": {}}}}`
2. 자동 시험: `node worker/test/inbox.test.mjs` → 전부 통과
3. 기존 Worker 코드를 따로 보관해 둡니다(되돌리기용).
4. 배포 후 브라우저로 Worker 주소(`/`)를 열어 `transition: open until …`이 맞는지 확인
5. 옛 앱으로 업로드 1회 → riderlog-share에 그날 파일이 갱신되는지 확인

## 되돌리기
1. 대시보드 → Workers & Pages → riderlog-inbox → **Deployments** → v1 버전의 ⋯ → **Rollback**.
2. 그게 안 되면(바인딩 변경 등으로 막힐 수 있음) 보관한 v1 코드를 붙여 넣고 배포.

- 데이터: 저장 형식(`riders/<id>/days`, `profile.json`, `captures`)이 같아서 그대로 이어집니다. v2가 만든 `auth/` 파일은 v1이 읽지 않으니 남겨도 됩니다.
- 설정: v2용으로 추가한 변수·KV는 v1이 쓰지 않아 남겨도 충돌하지 않습니다. `GH_TOKEN`·`REPO`는 바꾸지 않으므로 v1이 그대로 씁니다.
- 되돌리면 인증 없는 v1 상태(보안 구멍)로 돌아가므로 임시 조치로만 씁니다.

## 알려진 한계
- KV는 지역 간 반영이 최대 60초 늦을 수 있어, 열람 요청 재사용 방지는 "거의" 완벽합니다. 업로드는 GitHub 조건부 쓰기로 엄격하게 막습니다.
- 무료 요금제 한도(하루 요청 10만, KV 쓰기 1,000)를 넘으면 요금이 아니라 오류가 납니다.

## 설정 충돌 점검
- Worker 이름·주소는 그대로(`riderlog-inbox`) — 앱에 박힌 주소가 바뀌지 않습니다.
- 기존 이름 `GH_TOKEN`, `REPO`는 v1과 **같은 뜻으로** 씁니다. 새 이름(`GH_READ_TOKEN`, `REPORTS_REPO`, `LINK_SECRET`, `TRANSITION_UNTIL`, `NONCES`)은 v1에 없던 것이라 겹치지 않습니다.
- 새 변수는 코드 교체와 **같이** 넣습니다. 변수만 먼저 넣어도 v1은 무시하지만, 대시보드에서는 그것도 새 버전으로 기록됩니다.
