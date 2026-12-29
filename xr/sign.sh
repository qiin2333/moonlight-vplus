#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
bt="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?}}/build-tools/36.0.0"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
if [[ -n ${GITHUB_ACTIONS:-} ]]; then
    : "${XR_KEYSTORE_BASE64:?}" "${XR_SIGNING_PASSWORD:?}"
    keys=$tmp
    printf '%s' "$XR_KEYSTORE_BASE64" | base64 -d > "$keys/xr.p12"
    printf '%s' "$XR_SIGNING_PASSWORD" > "$keys/password"
    unset XR_KEYSTORE_BASE64 XR_SIGNING_PASSWORD
else
    keys="$HOME/.android/vplus-xr-signing"
fi
n=$(cat xr/preview-number.txt)
[[ $n =~ ^[1-9][0-9]{0,5}$ ]]
cert=$(cat xr/signing.sha256)
sign_apk() {
    local input=$1 target=$2 package=$3 output=$4
    local name="Moonlight-VPlus-XR-$target-preview.$n.apk"
    "$bt/apksigner" sign --ks "$keys/xr.p12" --ks-key-alias vplus-xr \
        --ks-pass "file:$keys/password" --v4-signing-enabled false \
        --out "$tmp/$name" "output/xr/$input"
    "$bt/apksigner" verify --print-certs "$tmp/$name" > "$tmp/certs"
    grep -Fx "Signer #1 certificate SHA-256 digest: $cert" "$tmp/certs"
    "$bt/aapt" dump badging "$tmp/$name" > "$tmp/info"
    grep -F "package: name='$package' versionCode='$((130000000+n))' versionName='xr-preview.$n'" "$tmp/info"
    mv "$tmp/$name" "output/xr/$name"
    if [[ -n ${GITHUB_OUTPUT:-} ]]; then
        echo "$output=output/xr/$name" >> "$GITHUB_OUTPUT"
    fi
}
sign_apk Moonlight-VPlus-XR-debug.apk Headset com.limelight.xr.vplus_debug headset
sign_apk Moonlight-VPlus-XR-Preview-debug.apk Phone com.limelight.xrpreview.vplus_debug phone
