#!/usr/bin/env bash
# 개인용(P) APK 의 '지문'을 만든다: 최종 매니페스트, 클래스 목록, 파일 목록.
# 빌드 번호(versionCode/versionName)처럼 빌드마다 달라지는 값은 <run> 으로 바꿔서 비교할 수 있게 한다.
# 사용: tools/ci/p-fingerprint.sh <apk 경로> <출력 폴더>
set -euo pipefail

apk="$1"
out="$2"
: "${ANDROID_HOME:?ANDROID_HOME 이 필요해요}"
bt="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
mkdir -p "$out"

# 1) 설치될 때 실제로 쓰이는 매니페스트 (APK 안의 것)
"$bt/aapt2" dump xmltree --file AndroidManifest.xml "$apk" \
  | sed -E '/:version(Code|Name)\(/ s/=.*/=<run>/' > "$out/personal-manifest.txt"

# 2) 클래스 목록 (dex 안의 모든 클래스 이름)
tmp="$(mktemp -d)"
unzip -q -o "$apk" 'classes*.dex' -d "$tmp"
for f in "$tmp"/classes*.dex; do "$bt/dexdump" "$f"; done \
  | sed -n "s/^  Class descriptor  : '\(.*\)'\$/\1/p" | LC_ALL=C sort -u > "$out/personal-classes.txt"
rm -rf "$tmp"

# 3) APK 안 파일 목록 (서명 파일 제외)
unzip -Z1 "$apk" | grep -v '^META-INF/' | LC_ALL=C sort > "$out/personal-files.txt"

test -s "$out/personal-manifest.txt"
test -s "$out/personal-classes.txt"
echo "지문 만듦: $out ($(wc -l < "$out/personal-classes.txt") 클래스)"
