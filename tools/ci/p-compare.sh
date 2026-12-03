#!/usr/bin/env bash
# P(개인용) 지문(매니페스트·클래스·파일 목록)을 main 빌드와 비교해 요약에 남긴다. 참고용이라 실패시키지 않는다.
# 사용: tools/ci/p-compare.sh <PR 지문 폴더> [main 지문 폴더]
set -uo pipefail
pr="$1"; base="${2:-}"
sum="${GITHUB_STEP_SUMMARY:-/dev/stdout}"
for f in personal-manifest.txt personal-classes.txt personal-files.txt; do
  if [ -z "$base" ] || [ ! -f "$base/$f" ]; then echo "- $f: main 지문 없음" >> "$sum"; continue; fi
  if diff -u "$base/$f" "$pr/$f" > "/tmp/$f.diff"; then
    echo "- ✅ P $f: main 과 같음" >> "$sum"
  else
    echo "::warning::P $f 가 main 과 달라요 (참고)"
    { echo "- ⚠️ P $f: main 과 다름 (참고)"; echo '```diff'; head -100 "/tmp/$f.diff"; echo '```'; } >> "$sum"
    cat "/tmp/$f.diff" | head -100
  fi
done
exit 0
