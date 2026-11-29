#!/usr/bin/env bash
# Sign outside Gradle so the build job never receives the signing credentials.
set -euo pipefail

: "${ANDROID_HOME:?}"
: "${ANDROID_KEYSTORE_PATH:?}"
: "${ANDROID_KEYSTORE_PASSWORD:?}"
unsigned_apk=${1:?unsigned APK path}
signed_apk=${2:?signed APK path}
build_tools="$ANDROID_HOME/build-tools/36.0.0"

mkdir -p "$(dirname "$signed_apk")"
aligned_apk=$(mktemp)
trap 'rm -f "$aligned_apk"' EXIT
"$build_tools/zipalign" -P 16 -f 4 "$unsigned_apk" "$aligned_apk"
"$build_tools/apksigner" sign --ks "$ANDROID_KEYSTORE_PATH" \
    --ks-key-alias beryf-reader-release --ks-pass env:ANDROID_KEYSTORE_PASSWORD \
    --key-pass env:ANDROID_KEYSTORE_PASSWORD --v4-signing-enabled false \
    --out "$signed_apk" "$aligned_apk"
"$build_tools/apksigner" verify --verbose --print-certs "$signed_apk"
"$build_tools/zipalign" -P 16 -c 4 "$signed_apk"
