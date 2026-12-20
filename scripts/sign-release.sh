#!/usr/bin/env bash
set -euo pipefail
umask 077
: "${EYEWEAR_SIGNING:?GitHub Actions に EYEWEAR_SIGNING を登録してください}"
expected=00a8adf55684e2543b5127ea0bf4da77f640c22d760a99ac2acf804351fe00b8
input=app/build/outputs/apk/release/app-release-unsigned.apk
output=dist/Eyewear-Companion.apk
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
secret=$EYEWEAR_SIGNING
unset EYEWEAR_SIGNING
printf '%s\n' "$secret" | tr -d '\r' > "$tmp/bundle"
unset secret
head -n 1 "$tmp/bundle" > "$tmp/password"
tail -n +2 "$tmp/bundle" | base64 --decode > "$tmp/key.p12"
fingerprint=$(keytool -exportcert -alias eyewear -keystore "$tmp/key.p12" -storetype PKCS12 \
  -storepass:file "$tmp/password" | sha256sum | cut -d' ' -f1)
if [[ "$fingerprint" != "$expected" ]]; then
  echo "登録された証明書が想定と違います。配布を中止しました。" >&2
  echo "登録された証明書の SHA-256: ${fingerprint:-（読めませんでした）}" >&2
  exit 1
fi
signer=$(find "$ANDROID_HOME/build-tools" -name apksigner -type f | sort -V | tail -1)
"$signer" sign --ks "$tmp/key.p12" --ks-type PKCS12 --ks-key-alias eyewear \
  --ks-pass "file:$tmp/password" \
  --out "$tmp/release.apk" "$input"
"$signer" verify --verbose --print-certs "$tmp/release.apk" | tee "$tmp/check"
grep -E "certificate SHA-256 digest: $expected$" "$tmp/check"
grep -Fx 'Number of signers: 1' "$tmp/check"
mkdir -p dist
mv "$tmp/release.apk" "$output"
sha256sum "$output"
