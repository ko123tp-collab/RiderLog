#!/usr/bin/env bash
# P(개인용) 지문을 저장소의 기준선과 비교한다.
#  - 기준선(tools/test/baseline/personal-*.txt)과 다르면 실패 → 의도한 변경이면 PR 에 바뀐 줄을 적고 기준선 갱신
#  - main 빌드와의 차이는 참고로 요약에 적는다(실패시키지 않음)
# 사용: tools/ci/p-compare.sh <PR 지문 폴더> [main 지문 폴더]
set -uo pipefail

pr="$1"
base="${2:-}"
bl="tools/test/baseline"
sum="${GITHUB_STEP_SUMMARY:-/dev/stdout}"
fail=0

for f in personal-manifest.txt personal-classes.txt personal-files.txt; do
  if [ ! -f "$bl/$f" ]; then
    echo "::error::기준선 파일이 없어요: $bl/$f (아래 로그의 FP 줄 = main 빌드 지문. 확인 후 기준선으로 넣기)"
    # 로그에서 그대로 꺼낼 수 있게 main 빌드(없으면 PR 빌드) 지문을 한 줄씩 찍는다
    src="$pr/$f"; [ -n "$base" ] && [ -f "$base/$f" ] && src="$base/$f"
    sed "s|^|FP:$f:|" "$src"
    if [ -n "$base" ] && [ -f "$base/$f" ]; then diff -q "$base/$f" "$pr/$f" >/dev/null && echo "FPSAME:$f" || echo "FPDIFF:$f"; fi
    fail=1
    continue
  fi
  if ! diff -u "$bl/$f" "$pr/$f" > "/tmp/$f.diff"; then
    echo "::error::P $f 가 기준선과 달라요"
    { echo "### ❌ P $f 기준선과 다름"; echo '```diff'; head -200 "/tmp/$f.diff"; echo '```'; } >> "$sum"
    fail=1
  else
    echo "### ✅ P $f 기준선과 같음" >> "$sum"
  fi
  if [ -n "$base" ] && [ -f "$base/$f" ]; then
    if diff -u "$base/$f" "$pr/$f" > "/tmp/$f.base.diff"; then
      echo "- main 빌드와도 같음" >> "$sum"
    else
      { echo "- main 빌드와 차이(참고):"; echo '```diff'; head -100 "/tmp/$f.base.diff"; echo '```'; } >> "$sum"
    fi
  fi
done
exit $fail
