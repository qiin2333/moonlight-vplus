"""Run XR host tests and check isolation of the requested nonRootDebug builds."""
import hashlib
import json
from pathlib import Path
import re
import shlex
import subprocess
import tempfile
import argparse
import zipfile

ROOT = Path(__file__).resolve().parents[1]
XR = ROOT / "xr"
APK = "outputs/apk/nonRoot/debug/app-nonRoot-debug.apk"


def verify_apk(path, spatial, preview=False):
    with zipfile.ZipFile(path) as apk:
        names = apk.namelist()
        manifest = apk.read("AndroidManifest.xml")
        # Android's binary string pool supports either UTF-8 or UTF-16LE.
        def contains(name):
            return any(name.encode(enc) in manifest for enc in ("utf-8", "utf-16le"))

        package = "com.limelight.xr.vplus_debug" if spatial else "com.limelight.vplus_debug"
        if preview:
            package = "com.limelight.xrpreview.vplus_debug"
        assert contains(package), path
        assert contains("com.limelight.SpatialGame") == spatial
        assert contains("com.limelight.xr.stream.SpatialStreamService") == spatial
        assert contains(":xr_screen") == spatial
        assert contains("org.khronos.openxr.runtime_broker") == spatial
        assert "lib/arm64-v8a/libmoonlight-core.so" in names
        for name in ("android.hardware.vr.headtracking",
                     "org.khronos.openxr.permission.OPENXR", "com.oculus.intent.category.VR",
                     "pvr.app.type",
                     "com.oculus.feature.PASSTHROUGH", "oculus.software.handtracking",
                     "pvr.software.handtracking", "com.oculus.permission.HAND_TRACKING"):
            assert contains(name) == (spatial and not preview), (path, name)
        for lib in ("libopenxr_loader.so", "libvplus_xr.so", "libtensorflowlite_jni.so"):
            found = [n for n in names if n.endswith("/" + lib)]
            assert found == (["lib/arm64-v8a/" + lib] if spatial else []), found
        model = "assets/zipdepth_256_int8dr.tflite"
        assert (model in names) == spatial
        if spatial:
            assert apk.getinfo(model).compress_type == zipfile.ZIP_STORED
            assert hashlib.sha256(apk.read(model)).hexdigest() == "f372bfabb6629d81990fd017a9f57d57b2495aa7edc143caa39f9bc90340afaf"
            for notice in ("zipdepth", "litert"):
                assert f"assets/licenses/{notice}_LICENSE.txt" in names
        classes = [apk.read(name) for name in names if re.fullmatch(r"classes\d*\.dex", name)]
        assert any(b"Lcom/limelight/xr/stream/SpatialStreamService;" in dex for dex in classes) == spatial
        if not spatial:
            assert all(b":xr_screen" not in dex for dex in classes)
        assert any(b"Lcom/limelight/SpatialGame;" in dex for dex in classes) == spatial
        if spatial:
            binary = apk.read("lib/arm64-v8a/libvplus_xr.so")
            if preview:
                assert b"previewInput" in binary
                assert any(b"previewInput" in dex for dex in classes)
                assert any(b"Lcom/limelight/xr/ui/PhonePreview;" in dex for dex in classes)
                assert "assets/test.mp4" not in names
            for method in ("createScreen", "textureName", "submit", "destroyScreen"):
                assert ("Java_com_limelight_SpatialGame_" + method).encode() in binary
                assert any(method.encode() in dex for dex in classes)
            for name in (b"drawSpatialLayer", b"spatialMouse", b"depthExchange", b"headMotion", b"latchVideo", b"sideFrame"):
                assert name in binary and any(name in dex for dex in classes)
            assert "lib/arm64-v8a/libc++_shared.so" in names
    print("Verified", path)


def openxr_headers():
    # More than one CMake configuration may remain after a Gradle cache refresh.
    files = (XR / ".cxx/Debug").glob("*/arm64-v8a/compile_commands.json")
    for commands in sorted(files, key=lambda f: f.stat().st_mtime, reverse=True):
        first = json.loads(commands.read_text())[0]
        for arg in first.get("arguments") or shlex.split(first["command"]):
            if (Path(arg) / "openxr/openxr.h").is_file():
                return arg
    raise SystemExit("Build XR first or specify --openxr-include with the OpenXR headers directory")


def test_renderer(include):
    with tempfile.TemporaryDirectory() as tmp:
        tests = sorted((XR / "src/test").glob("*Test.cpp"))
        if not tests:
            raise SystemExit("No XR tests found")
        for test in tests:
            exe = Path(tmp) / test.stem
            subprocess.run(["c++", "-std=c++17", "-I", include, test, "-o", exe], check=True)
            subprocess.run([exe], check=True)
        source = (XR / "src/main/cpp/Screen.cpp").read_text()
        vertex, fragment = re.findall(r'R"\((#version .*?)\)"', source, re.S)
        vert, frag = Path(tmp) / "video.vert", Path(tmp) / "video.frag"
        vert.write_text(vertex)
        frag.write_text(fragment)
        subprocess.run(["glslangValidator", "-l", vert, frag], check=True)
        phone = (XR / "src/main/cpp/PhoneDisplay.h").read_text()
        vertex, fragment = re.findall(r'R"\((#version .*?)\)"', phone, re.S)
        vert.write_text(vertex)
        frag.write_text(fragment)
        subprocess.run(["glslangValidator", "-l", vert, frag], check=True)
        stereo = (XR / "src/main/cpp/StereoShaders.h").read_text()
        vertex, thumb, warp = re.findall(r'R"\((#version .*?)\)"', stereo, re.S)
        vert.write_text(vertex)
        lights = (XR / "src/main/cpp/LightShaders.h").read_text()
        collect, spread = re.findall(r'R"\((#version .*?)\)"', lights, re.S)
        for program in (thumb, warp, collect, spread):
            frag.write_text(program)
            subprocess.run(["glslangValidator", "-l", vert, frag], check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--openxr-include", type=Path, help="Directory containing openxr/openxr.h")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--renderer-only", action="store_true", help="Run C++ and shader tests without APKs")
    modes.add_argument("--preview", action="store_true", help="Also check phone preview")
    args = parser.parse_args()
    test_renderer(args.openxr_include or openxr_headers())
    if args.renderer_only:
        raise SystemExit(0)
    if args.preview:
        verify_apk(ROOT / "output/xr/Moonlight-VPlus-XR-Preview-debug.apk", True, preview=True)
    verify_apk(ROOT / "output/xr/Moonlight-VPlus-XR-debug.apk", True)
    verify_apk(ROOT / "app/build" / APK, False)
