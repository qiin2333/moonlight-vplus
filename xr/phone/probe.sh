#!/usr/bin/env bash
# Build XR first. Supply the exact serial of an authorized ARM64 Android test device.
set -euo pipefail
cd "$(dirname "$0")/../.."
serial=${1:?adb serial required}
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
tools=$sdk/build-tools/36.0.0
jar=$sdk/platforms/android-35/android.jar
classes=build/xr-app/tmp/kotlin-classes/nonRootDebug
dir=$(mktemp -d)
app=com.vplus.xrprobe.p5
device=(adb -s "$serial")
installed=false
cleanup() {
    if "$installed"; then "${device[@]}" uninstall "$app"; fi
    rm -rf "$dir"
}
trap cleanup EXIT
"${device[@]}" get-state
if "${device[@]}" shell pm path "$app" | grep -q package:; then
    echo "An existing probe is installed, refusing to replace it." >&2
    exit 1
fi
mkdir -p "$dir"/{lib/arm64-v8a,classes,assets} output/xr/phone
python3 - "$dir" <<'PY'
import json, re, shlex, sys
from pathlib import Path
out=Path(sys.argv[1])
cpp=Path("xr/src/main/cpp/Screen.cpp").read_text()
vertex,fragment=re.findall(r'R"\((#version .*?)\)"',cpp,re.S)
(out/"VideoSource.h").write_text(f'constexpr auto vertex=R"({vertex})";\nconstexpr auto fragment=R"({fragment})";')
commands=max(Path("xr/.cxx/Debug").glob("*/arm64-v8a/compile_commands.json"),key=lambda p:p.stat().st_mtime)
args=shlex.split(json.loads(commands.read_text())[0]["command"])
compiler=next(a for a in args if a.endswith("clang++"))
target=next(a for a in args if a.startswith("--target="))
(out/"compiler").write_text(compiler+"\n"+target+"\n")
PY
compiler=$(head -1 "$dir/compiler")
"$compiler" "$(tail -1 "$dir/compiler")" -std=c++17 -O2 -static-libstdc++ -shared -fPIC -I"$dir" -Ixr/src/main/cpp xr/phone/Probe.cpp -o "$dir/lib/arm64-v8a/libprobe.so" -lGLESv3 -lEGL
"$JAVA_HOME/bin/javac" -classpath "$jar:$classes" -d "$dir/classes" xr/phone/Probe.java
"$tools/d8" --min-api 29 --lib "$jar" --output "$dir" "$dir/classes/com/vplus/xrprobe/p5/"*.class "$classes"/com/limelight/xr/ui/Spatial{Layers,Scenes}*.class ~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.2.21/*/kotlin-stdlib-2.2.21.jar
ffmpeg -loglevel error -f lavfi -i testsrc2=size=1920x1080:rate=60 -frames:v 420 -c:v libx264 -preset ultrafast -tune zerolatency -b:v 12M -an "$dir/assets/test.mp4"
"$tools/aapt2" link -I "$jar" --manifest xr/phone/AndroidManifest.xml -A "$dir/assets" -0 mp4 -o "$dir/probe.apk"
(cd "$dir" && zip -q probe.apk classes.dex lib/arm64-v8a/libprobe.so)
"$tools/apksigner" sign --ks ~/.android/debug.keystore --ks-pass pass:android "$dir/probe.apk"
"${device[@]}" install --no-incremental "$dir/probe.apk"
cp "$dir/probe.apk" output/xr/phone/VPlus-P5-PhoneProbe.apk
installed=true
"${device[@]}" shell am start -W -n "$app/.Probe"
for i in {1..100}; do
    sleep 1
    if "${device[@]}" shell run-as "$app" test -s files/report.txt; then
        "${device[@]}" exec-out run-as "$app" cat files/report.txt | tee output/xr/phone/report.txt
        grep -q 'PASS 400 frames' output/xr/phone/report.txt
        "${device[@]}" exec-out run-as "$app" cat files/phone.png >output/xr/phone/phone.png
        exit 0
    fi
done
echo "No probe report" >&2
exit 1
