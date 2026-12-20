#!/usr/bin/env bash
# PR では使い捨てのテスト鍵だけで署名経路を検証する。生成物は配布しない。
set -euo pipefail
umask 077
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/app/build/outputs/apk/release"
cp app/build/outputs/apk/release/app-release-unsigned.apk "$tmp/app/build/outputs/apk/release/"
cp scripts/sign-release.sh "$tmp/"
cd "$tmp"
if env -u EYEWEAR_SIGNING bash sign-release.sh 2>/dev/null; then exit 1; fi
keytool -genkeypair -alias eyewear -keyalg RSA -keysize 3072 -validity 2 -dname CN=Test \
  -keystore test.p12 -storetype PKCS12 -storepass sample123
export EYEWEAR_SIGNING
EYEWEAR_SIGNING=$(printf 'sample123\r\n'; base64 -w0 test.p12)
if bash sign-release.sh 2>error; then exit 1; fi
grep -F '証明書が想定と違います' error
test ! -e dist/Eyewear-Companion.apk
digest=$(keytool -exportcert -alias eyewear -keystore test.p12 -storepass sample123 | sha256sum | cut -d' ' -f1)
sed -i "s/^expected=.*/expected=$digest/" sign-release.sh
bash sign-release.sh
test -s dist/Eyewear-Companion.apk
