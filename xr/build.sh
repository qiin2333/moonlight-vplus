#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p output/xr
case "${1:-all}" in
    all) targets=(preview headset) ;;
    preview|headset) targets=("$1") ;;
    *) echo "Usage: $0 [all|preview|headset] [Gradle options...]" >&2; exit 2 ;;
esac
if (( $# )); then shift; fi
# Each configuration has the same task names. Isolate Gradle output cleanup.
for target in "${targets[@]}"; do
    if [[ $target == preview ]]; then
        dir=xr-preview-app
        cache=xr-preview
        name=Moonlight-VPlus-XR-Preview
        preview=true
    else
        dir=xr-app
        cache=xr-headset
        name=Moonlight-VPlus-XR
        preview=false
    fi
    bash gradlew --project-cache-dir ".gradle/$cache" "$@" -PvplusXr=true -PvplusXrPreview="$preview" :app:assembleNonRootDebug
    cp "build/$dir/outputs/apk/nonRoot/debug/app-nonRoot-debug.apk" "output/xr/$name-debug.apk"
done
