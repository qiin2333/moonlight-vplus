#!/usr/bin/env python3
"""Build the fixed #923 experiment; no product flavors or release signing."""

import argparse
import copy
import difflib
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import xml.etree.ElementTree as ET
import zipfile

BASE = "57c58dabeb98065fede4c21f186d241bc95b05d3"
PR929 = "354fe62b6a941bf72c5f846c70ff634dcf0717c1"
AUDIO_SDK = "b3f97c3bb7500ea7b1985aea568e5c7b40308d3b"
MANIFEST = "app/src/main/AndroidManifest.xml"
UI = "app/src/main/java/com/limelight/utils/UiHelper.kt"
DISPLAY = "app/src/main/java/com/limelight/DisplayModeManager.kt"
PROBE = "app/src/main/java/com/limelight/utils/HonorRefreshProbe.kt"
GAME_XML = "app/src/main/res/xml/game_mode_config.xml"
ANDROID = "{http://schemas.android.com/apk/res/android}"
VARIANTS = (
    ("A", True, True, False), ("B", False, True, False),
    ("C", True, True, True), ("D", False, True, True),
    ("E", True, False, False), ("F", False, False, False),
    ("G", True, False, True), ("H", False, False, True),
)
MODE_LINE = "                    Build.VERSION.SDK_INT < Build.VERSION_CODES.S || UiHelper.isColorOS() ||\n"
HONOR_HELPER = """    fun isHonorDevice(): Boolean {
        return arrayOf(Build.MANUFACTURER, Build.BRAND).any { name ->
            name.equals("honor", ignoreCase = true) || name.equals("hihonor", ignoreCase = true)
        }
    }

"""
GAME_METADATA = """        <meta-data
            android:name="android.game_mode_config"
            android:resource="@xml/game_mode_config" />
"""
UI_TAIL = """                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    fun showDecoderCrashDialog"""


def run(repo, *args, capture=True):
    return subprocess.run(args, cwd=repo, check=True, text=True,
                          stdout=subprocess.PIPE if capture else None).stdout


def replace_once(text, old, new):
    if text.count(old) != 1:
        raise RuntimeError(f"Expected exactly one fixed-source anchor: {old[:100]!r}")
    return text.replace(old, new, 1)


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def write_json(path, value):
    write(path, json.dumps(value, ensure_ascii=False, indent=2) + "\n")


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def sources(base, probe, game, metadata, preferred):
    result = dict(base)
    if not game:
        for attribute in ('isGame="true"', 'appCategory="game"'):
            result[MANIFEST] = replace_once(
                result[MANIFEST], f"        android:{attribute}\n", "")
    if not metadata:
        result[MANIFEST] = replace_once(result[MANIFEST], GAME_METADATA, "")
    if preferred:
        result[DISPLAY] = replace_once(
            result[DISPLAY], MODE_LINE, MODE_LINE + "                    UiHelper.isHonorDevice() ||\n")
        result[UI] = replace_once(result[UI], "    fun getDeviceRefreshRate",
                                  HONOR_HELPER + "    fun getDeviceRefreshRate")
    result[UI] = replace_once(result[UI], UI_TAIL, UI_TAIL.replace(
        "        }\n    }", "        }\n\n        HonorRefreshProbe.apply(activity)\n    }"))
    result[PROBE] = probe
    return result


def source_diff(base, prepared):
    return "".join("".join(difflib.unified_diff(
        base.get(path, "").splitlines(keepends=True),
        text.splitlines(keepends=True),
        fromfile=f"a/{path}" if path in base else "/dev/null",
        tofile=f"b/{path}")) for path, text in prepared.items())


def xml_check(xml, game, metadata):
    root = ET.fromstring(xml)
    app = root.find("application")
    sdk = root.find("uses-sdk")
    if app is None or sdk is None:
        raise RuntimeError("APK manifest lacks application or uses-sdk")
    expected = {"package": "com.limelight.vplus_debug",
                ANDROID + "versionName": "12.16", ANDROID + "versionCode": "121531007"}
    if any(root.get(key) != value for key, value in expected.items()):
        raise RuntimeError("Unexpected APK package/version")
    if sdk.get(ANDROID + "minSdkVersion") != "22" or sdk.get(ANDROID + "targetSdkVersion") != "35":
        raise RuntimeError("Unexpected APK SDK versions")
    if app.get(ANDROID + "debuggable") != "true":
        raise RuntimeError("Diagnostic APK must be debuggable")
    if game:
        if app.get(ANDROID + "isGame") != "true" or app.get(ANDROID + "appCategory") not in ("game", "0"):
            raise RuntimeError("Game attributes missing from G=on APK")
    elif ANDROID + "isGame" in app.attrib or ANDROID + "appCategory" in app.attrib:
        raise RuntimeError("Game attributes remain in G=off APK")
    configs = [item for item in app.findall("meta-data")
               if item.get(ANDROID + "name") == "android.game_mode_config"]
    if len(configs) != int(metadata) or any(ANDROID + "resource" not in item.attrib for item in configs):
        raise RuntimeError("Wrong game_mode_config metadata state")
    legacy = [item for item in app.findall("meta-data")
              if item.get(ANDROID + "name") == "com.android.graphics.intervention.wm.allowDownscale"]
    if len(legacy) != 1 or legacy[0].get(ANDROID + "value") != "false":
        raise RuntimeError("Legacy downscaling protection changed")
    activities = [item for item in app.findall("activity")
                  if item.get(ANDROID + "name") in (".Game", "com.limelight.Game")]
    if len(activities) != 1 or any(activities[0].get(ANDROID + name) != "true"
                                 for name in ("preferMinimalPostProcessing", "supportsPictureInPicture")):
        raise RuntimeError("Streaming ALLM/PiP declarations changed")
    if not any(item.get(ANDROID + "name") == "android.intent.category.LEANBACK_LAUNCHER"
               for item in app.iter("category")):
        raise RuntimeError("TV launcher entry missing")

    # Outside the two experimental manifest knobs, all final manifests must agree.
    normalized = copy.deepcopy(root)
    normalized_app = normalized.find("application")
    for attribute in ("isGame", "appCategory"):
        normalized_app.attrib.pop(ANDROID + attribute, None)
    for item in list(normalized_app):
        if item.tag == "meta-data" and item.get(ANDROID + "name") == "android.game_mode_config":
            normalized_app.remove(item)
    for item in normalized.iter():
        if item.text is not None and not item.text.strip():
            item.text = None
        if item.tail is not None and not item.tail.strip():
            item.tail = None
    return ET.canonicalize(ET.tostring(normalized, encoding="unicode"))


def verify(repo, apk, evidence, variant, analyzer, signer):
    _, game, metadata, _ = variant
    manifest = run(repo, analyzer, "manifest", "print", str(apk))
    write(evidence / "manifest.xml", manifest)
    canonical = xml_check(manifest, game, metadata)
    config = run(repo, analyzer, "resources", "xml", "--file", "/res/xml/game_mode_config.xml", str(apk))
    write(evidence / "game_mode_config.xml", config)
    config_root = ET.fromstring(config)
    if config_root.tag != "game-mode-config" or any(
        config_root.get(ANDROID + name) != "false" for name in (
            "supportsBatteryGameMode", "supportsPerformanceGameMode",
            "allowGameDownscaling", "allowGameFpsOverride")):
        raise RuntimeError("game_mode_config XML changed")
    signature = run(repo, signer, "verify", "--verbose", "--print-certs", str(apk))
    write(evidence / "signature.txt", signature)
    certificates = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$",
                              signature, re.MULTILINE)
    if len(certificates) != 1:
        raise RuntimeError("Expected exactly one APK signer")
    with zipfile.ZipFile(apk) as archive:
        if archive.testzip() is not None:
            raise RuntimeError("APK ZIP integrity check failed")
        for abi in ("arm64-v8a", "armeabi-v7a"):
            for library in ("libpyrowave-shared.so", "libmoonlight_usbip.so",
                            "libc++_shared.so", "libmoonlight-core.so"):
                if archive.getinfo(f"lib/{abi}/{library}").file_size <= 0:
                    raise RuntimeError(f"Empty native library: {abi}/{library}")
    return canonical, certificates[0].lower()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--prepare-only", action="store_true",
                        help="Write eight source snapshots/diffs without SDK, building, or editing product files")
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[2]
    output = args.output.resolve()
    if output.exists() and any(output.iterdir()):
        raise RuntimeError("Use an empty output directory to avoid mixing diagnostic runs")
    changed = run(repo, "git", "diff", "--name-only", BASE, "--", ".",
                  ":!scripts/honor923", ":!.github/workflows/honor-923-diagnostics.yml").strip()
    if changed:
        raise RuntimeError(f"Product tree differs from pinned base:\n{changed}")
    if (repo / PROBE).exists():
        raise RuntimeError("Refusing to overwrite an existing diagnostic probe in product sources")
    base = {path: run(repo, "git", "show", f"{BASE}:{path}") for path in (MANIFEST, UI, DISPLAY)}
    probe = (repo / "scripts/honor923/HonorRefreshProbe.kt").read_text(encoding="utf-8")
    evidence_root = output / "evidence"
    for name in ("README.md", "collect.py", "HonorRefreshProbe.kt"):
        source = repo / "scripts/honor923" / name
        write(evidence_root / name, source.read_text(encoding="utf-8"))
    write(evidence_root / "probe.diff", source_diff(base, sources(base, probe, True, True, False)))
    provenance = {
        "source_base": BASE, "preferred_mode_patch": PR929, "audio_haptics_sdk": AUDIO_SDK,
        "harness_commit": run(repo, "git", "rev-parse", "HEAD").strip(),
        "run_id": os.getenv("GITHUB_RUN_ID"), "run_attempt": os.getenv("GITHUB_RUN_ATTEMPT"),
        "probe_default": "off", "probe_sha256": digest(repo / "scripts/honor923/HonorRefreshProbe.kt"),
        "package": "com.limelight.vplus_debug", "version_name": "12.16", "version_code": 121531007,
    }
    write_json(evidence_root / "provenance.json", provenance)
    prepared = {}
    rows = []
    for variant in VARIANTS:
        letter, game, metadata, preferred = variant
        name = f"{letter}-G{'on' if game else 'off'}-M{'on' if metadata else 'off'}-P{'on' if preferred else 'off'}"
        files = sources(base, probe, game, metadata, preferred)
        prepared[letter] = files
        write(evidence_root / letter / "source.diff", source_diff(base, files))
        if args.prepare_only:
            for path, text in files.items():
                write(output / "prepared" / letter / path, text)
            write(output / "prepared" / letter / GAME_XML, run(repo, "git", "show", f"{BASE}:{GAME_XML}"))
        rows.append({"variant": letter, "G_game_attributes": game, "M_game_metadata": metadata,
                     "P_preferred_mode": preferred, "apk": name + ".apk", "built": False})
    write_json(evidence_root / "variants.json", rows)
    if args.prepare_only:
        print(f"Prepared eight independent source snapshots in {output / 'prepared'}; product tree unchanged.")
        return

    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "")
    analyzer = shutil.which("apkanalyzer") or str(sdk / "cmdline-tools/latest/bin/apkanalyzer")
    signer = str(sdk / "build-tools/36.0.0/apksigner")
    if not Path(analyzer).is_file() or not Path(signer).is_file():
        raise RuntimeError("Android SDK apkanalyzer and build-tools 36.0.0 apksigner are required")
    audio_dir = os.environ.get("AUDIO_HAPTICS_SDK_DIR")
    if not audio_dir or run(Path(audio_dir), "git", "rev-parse", "HEAD").strip() != AUDIO_SDK:
        raise RuntimeError("Audio haptics SDK checkout does not match pinned commit")
    if (repo / "local.properties").exists() or (repo / "app/google-services.json").exists():
        raise RuntimeError("Diagnostic builds require a clean CI environment without local configuration")
    reference_manifest = reference_certificate = None
    hashes = []
    try:
        # Only two Kotlin/R8 states: reuse manifest/native/task outputs within each.
        for index in (0, 1, 4, 5, 2, 3, 6, 7):
            variant, row = VARIANTS[index], rows[index]
            letter = variant[0]
            print(f"::group::Build {row['apk']}", flush=True)
            for path, text in prepared[letter].items():
                write(repo / path, text)
            run(repo, "bash", "gradlew", ":app:assembleNonRootDebug", "--stacktrace", capture=False)
            apks = list((repo / "app/build/outputs/apk/nonRoot/debug").glob("*.apk"))
            if len(apks) != 1:
                raise RuntimeError(f"Expected one Debug APK, found {len(apks)}")
            target = output / "packages" / letter / row["apk"]
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(apks[0], target)
            canonical, certificate = verify(
                repo, target, evidence_root / letter, variant, analyzer, signer)
            if reference_manifest is None:
                reference_manifest, reference_certificate = canonical, certificate
            if canonical != reference_manifest or certificate != reference_certificate:
                raise RuntimeError("Unexpected manifest or signing identity difference between variants")
            row.update({"built": True, "sha256": digest(target), "certificate_sha256": certificate,
                        "size_bytes": target.stat().st_size, **provenance})
            write_json(target.parent / "variant.json", row)
            write_json(evidence_root / letter / "variant.json", row)
            hashes.append(f"{row['sha256']}  {row['apk']}\n")
            write(evidence_root / "SHA256SUMS", "".join(hashes))
            write_json(evidence_root / "variants.json", rows)
            print("::endgroup::", flush=True)
    finally:
        for path, text in base.items():
            write(repo / path, text)
        (repo / PROBE).unlink(missing_ok=True)
    print(f"Verified eight APKs with certificate SHA-256 {reference_certificate}", flush=True)


if __name__ == "__main__":
    main()
