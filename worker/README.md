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
| `GET /v/<토큰>` | 브라우저 | 링크가 유효하고 키가 폐기되지 않았을 때만 원본 표시 |

Worker는 `auth/keys.json`(승인 목록)을 **절대 쓰지 않습니다.** 승인·폐기는 사람이 GitHub에서 직접 고칩니다.

## 필요한 설정 (Cloudflare 대시보드에서 입력, 채팅·저장소에 붙여 넣지 않음)
| 이름 | 종류 | 내용 |
|---|---|---|
| `GH_TOKEN` | Secret | riderlog-share 쓰기 전용 fine-grained 토큰 (기존 것 유지) |
| `GH_READ_TOKEN` | Secret | riderlog-reports 읽기 전용 fine-grained 토큰 |
| `LINK_SECRET` | Secret | 긴 무작위 문자열. 바꾸면 발급된 링크가 전부 무효 |
| `REPO` | 변수 | 업로드 저장소 (owner/riderlog-share) |
| `REPORTS_REPO` | 변수 | 리포트 원본 저장소 (owner/riderlog-reports) |
| `TRANSITION_UNTIL` | 변수 | 옛 앱 업로드 허용 마지막 날(KST, YYYY-MM-DD) |
| `NONCES` | KV 바인딩 | 열람 요청 재사용 방지 (120초 보관) |

## 배포 전 확인 (순서대로)
1. riderlog-share에 `auth/keys.json`이 있어야 합니다. 승인된 지인 id를 키 없이 넣어 둡니다: `{"riders": {"<id>": {"keys": {}}}}`
2. 자동 시험: `node worker/test/inbox.test.mjs` → 전부 통과
3. 기존 Worker 코드를 따로 보관해 둡니다(되돌리기용).
4. 배포 후 옛 앱으로 업로드 1회 → riderlog-share에 그날 파일이 갱신되는지 확인

## 되돌리기
보관해 둔 v1 코드를 다시 붙여 넣고 배포하면 됩니다. 저장 형식이 같아서 데이터는 그대로 이어집니다.

## 알려진 한계
- KV는 지역 간 반영이 최대 60초 늦을 수 있어, 열람 요청 재사용 방지는 "거의" 완벽합니다. 업로드는 GitHub 조건부 쓰기로 엄격하게 막습니다.
- 무료 요금제 한도(하루 요청 10만, KV 쓰기 1,000)를 넘으면 요금이 아니라 오류가 납니다.
