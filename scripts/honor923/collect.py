#!/usr/bin/env python3
"""Local, read-only Honor #923 captures; explicit ui-on/ui-off toggle the test probe."""

import argparse
import datetime as dt
import json
import math
import re
import subprocess
import sys
import time
from pathlib import Path


PACKAGE = "com.limelight.vplus_debug"
MARKER = "files/honor923-ui-120"
TIMEOUT_SECONDS = 20
ERROR_LINE = re.compile(
    r"(?im)^\s*(?:error:|adb: error:|run-as:|service:|dumpsys:|"
    r"can't find service|cannot find service|service\s+\S+\s+does not exist|"
    r"unable to find package|no process found for|"
    r"permission denied|exception occurred while executing|"
    r"java\.lang\.(?:SecurityException|IllegalArgumentException)|"
    r"unknown command|usage:)"
)
WINDOW_HEADER = re.compile(r"^(\s*)Window #\d+\b")
FOCUS_LINE = re.compile(
    r"\b(?:mCurrentFocus|mFocusedApp|mLastFocus|mTopFocusedDisplayId|"
    r"mInputMethodTarget|mInputMethodWindow|mImeLayeringTarget|mImeInputTarget|"
    r"mImeControlTarget|mObscuringWindow|mTopFullscreenOpaqueWindowState)\b"
)


def utc_now():
    return dt.datetime.now(dt.timezone.utc).isoformat(timespec="milliseconds")


def as_text(value):
    if isinstance(value, bytes):
        return value.decode("utf-8", errors="replace")
    return value or ""


def run_adb(args, command, accepted=(0,)):
    argv = [args.adb]
    if args.serial:
        argv += ["-s", args.serial]
    argv += list(command)
    started = time.monotonic()
    result = {"command": argv, "started_utc": utc_now()}
    try:
        completed = subprocess.run(
            argv, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            timeout=TIMEOUT_SECONDS, encoding="utf-8", errors="replace",
            shell=False,
        )
        result.update(
            returncode=completed.returncode, stdout=completed.stdout,
            stderr=completed.stderr,
        )
        result["ok"] = completed.returncode in accepted
        output = completed.stdout + "\n" + completed.stderr
        if ERROR_LINE.search(output) or re.search(r"\bParcel\(\s*(?:Error|NULL)\b", output):
            result["ok"] = False
            result["error"] = "The command reported an error in its output."
        elif not result["ok"]:
            result["error"] = "Unexpected command exit status."
    except subprocess.TimeoutExpired as error:
        result.update(
            ok=False, returncode=None, stdout=as_text(error.stdout),
            stderr=as_text(error.stderr),
            error="Command timed out after {} seconds.".format(TIMEOUT_SECONDS),
        )
    except OSError as error:
        result.update(
            ok=False, returncode=None, stdout="", stderr="", error=str(error),
        )
    result["elapsed_seconds"] = round(time.monotonic() - started, 3)
    return result


def filter_windows(output):
    """Keep this package's window blocks and focused/IME pointers, not other windows."""
    lines = output.splitlines()
    starts = [(index, len(match.group(1))) for index, line in enumerate(lines)
              for match in [WINDOW_HEADER.match(line)] if match]
    selected = []
    for number, (start, indent) in enumerate(starts):
        end = starts[number + 1][0] if number + 1 < len(starts) else len(lines)
        for index in range(start + 1, end):
            line = lines[index]
            if line.strip() and len(line) - len(line.lstrip()) <= indent:
                end = index
                break
        block = lines[start:end]
        if any(PACKAGE in line for line in block):
            selected.extend(block)
            selected.append("")
    focused = [line for line in lines if FOCUS_LINE.search(line)]
    result = ["Filtered window dump: test-package blocks and focus/IME pointers only."]
    note = None
    if not starts:
        note = "Window block format was not recognized; only matching lines were retained."
        result.append("PARTIAL: " + note)
        selected = [line for line in lines if PACKAGE in line]
    elif not selected:
        result.append("No window block for the test package was present.")
    return "\n".join(result + [""] + selected + ["Focus/IME pointers:"] + focused) + "\n", note


def save_result(directory, name, result):
    record = dict(result)
    stdout = record.pop("stdout")
    stderr = record.pop("stderr")
    if name == "windows":
        stdout, note = filter_windows(stdout)
        record["filtered"] = "test-package window blocks and focus/IME pointers"
        if note:
            record["partial"] = True
            record["note"] = note
    elif name == "ui_probe_log":
        stdout = "\n".join(line for line in stdout.splitlines() if "HONOR923_UI" in line)
        if stdout:
            stdout += "\n"
        record["filtered"] = "HONOR923_UI lines only; log buffer was not cleared"
    elif name == "app_type":
        record["note"] = "Raw vendor transaction reply; not decoded as an AppType value."

    suffix = ".txt" if record["ok"] else ".error.txt"
    filename = name + suffix
    text = stdout
    if not record["ok"]:
        text = "COMMAND FAILED - do not treat this as a valid sample.\n" + text
        text += "\nERROR: " + record.get("error", "Unknown failure") + "\n"
    if stderr:
        text += "\nSTDERR:\n" + stderr
    (directory / filename).write_text(text, encoding="utf-8")
    record["file"] = filename
    return record


def snapshot_commands():
    return [
        ("device_clock", ["shell", "date", "+%Y-%m-%dT%H:%M:%S%z"]),
        ("app_type", ["shell", "service", "call", "IAwareCMSService", "25", "s16", PACKAGE]),
        ("display", ["shell", "dumpsys", "display"]),
        ("surfaceflinger_scheduler", ["shell", "dumpsys", "SurfaceFlinger", "--scheduler"]),
        ("windows", ["shell", "dumpsys", "window", "windows"]),
        ("package", ["shell", "dumpsys", "package", PACKAGE]),
        ("ui_framestats", ["shell", "dumpsys", "gfxinfo", PACKAGE, "framestats"]),
        ("model", ["shell", "getprop", "ro.product.model"]),
        ("firmware", ["shell", "getprop", "ro.build.display.id"]),
        ("build_fingerprint", ["shell", "getprop", "ro.build.fingerprint"]),
        ("android_release", ["shell", "getprop", "ro.build.version.release"]),
        ("android_sdk", ["shell", "getprop", "ro.build.version.sdk"]),
        ("honor_refresh_setting", ["shell", "settings", "get", "system", "hw_screen_freq"]),
        ("peak_refresh_setting", ["shell", "settings", "get", "system", "peak_refresh_rate"]),
        ("min_refresh_setting", ["shell", "settings", "get", "system", "min_refresh_rate"]),
        ("battery_saver", ["shell", "settings", "get", "global", "low_power"]),
        ("battery", ["shell", "dumpsys", "battery"]),
        ("thermal", ["shell", "dumpsys", "thermalservice"]),
        ("ui_marker", ["shell", "run-as", PACKAGE, "test", "-f", MARKER]),
        ("ui_probe_log", ["shell", "logcat", "-d", "-v", "threadtime", "-e", "HONOR923_UI"]),
    ]


def capture(args):
    safe_label = re.sub(r"[^A-Za-z0-9._-]+", "-", args.label).strip(".-")[:80] or "capture"
    stamp = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
    directory = Path(args.output).expanduser().resolve() / (stamp + "_" + safe_label)
    directory.mkdir(parents=True, exist_ok=False)
    report = {
        "label": args.label, "package": PACKAGE, "started_utc": utc_now(),
        "requested_interval_seconds": args.seconds, "serial": args.serial,
        "read_only": True, "snapshots": [],
        "notes": [
            "No data is uploaded, no app is launched, and no counters or logs are reset.",
            "Snapshots contain sequential commands, not one atomic device snapshot.",
            "A successful command exit is not proof of a particular refresh rate or AppType.",
            "HONOR923_UI log lines may predate this capture; compare their device timestamps.",
            "Focused window pointers may identify other apps; unrelated window blocks are omitted.",
        ],
    }
    interrupted = False
    try:
        connected = run_adb(args, ["get-state"])
        if connected["ok"] and connected["stdout"].strip() != "device":
            connected.update(ok=False, error="ADB did not report a connected device.")
        report["device_check"] = save_result(directory, "device_check", connected)
        if not connected["ok"]:
            print("ADB device check failed; see {}".format(directory), file=sys.stderr)
            return 2

        print("Saving locally to {}".format(directory), flush=True)
        print("Keep the same UI interaction or stream active; this tool will not switch apps.", flush=True)
        first_started = time.monotonic()
        phases = ["single"] if args.seconds == 0 else ["start", "end"]
        for phase in phases:
            if phase == "end":
                remaining = args.seconds - (time.monotonic() - first_started)
                if remaining > 0:
                    print("Waiting {:.1f}s for the ending snapshot...".format(remaining), flush=True)
                    time.sleep(remaining)
            sample_dir = directory / phase
            sample_dir.mkdir()
            sample = {"phase": phase, "started_utc": utc_now(), "commands": []}
            report["snapshots"].append(sample)
            print("Collecting {} snapshot...".format(phase), flush=True)
            for name, command in snapshot_commands():
                result = run_adb(args, command, accepted=(0, 1) if name == "ui_marker" else (0,))
                if name == "ui_marker" and result["ok"]:
                    result["marker_present"] = result["returncode"] == 0
                    result["stdout"] = "ON\n" if result["marker_present"] else "OFF\n"
                sample["commands"].append(save_result(sample_dir, name, result))
                if not result["ok"]:
                    print("  FAILED: {} (saved as .error.txt)".format(name), file=sys.stderr)
            sample["finished_utc"] = utc_now()
    except KeyboardInterrupt:
        interrupted = True
        report["interrupted"] = True
        print("\nCapture interrupted; partial files are retained.", file=sys.stderr)
    finally:
        report["finished_utc"] = utc_now()
        (directory / "capture.json").write_text(
            json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8",
        )
    failed = sum(not command["ok"] for sample in report["snapshots"] for command in sample["commands"])
    print("Saved {} snapshot(s); {} command failure(s). Review capture.json.".format(
        len(report["snapshots"]), failed,
    ))
    return 130 if interrupted else (1 if failed else 0)


def require_success(args, command, accepted=(0,)):
    result = run_adb(args, command, accepted=accepted)
    if not result["ok"]:
        print("Command failed: {}".format(json.dumps(result["command"])), file=sys.stderr)
        print(result.get("error", "") + "\n" + result["stdout"] + result["stderr"], file=sys.stderr)
        return None
    return result


def toggle_ui(args):
    enabled = args.action == "ui-on"
    if not require_success(args, ["get-state"]):
        return 2
    if enabled:
        if not require_success(args, ["shell", "run-as", PACKAGE, "mkdir", "-p", "files"]):
            return 2
        command = ["shell", "run-as", PACKAGE, "touch", MARKER]
    else:
        command = ["shell", "run-as", PACKAGE, "rm", "-f", MARKER]
    if not require_success(args, command):
        return 2
    checked = require_success(args, ["shell", "run-as", PACKAGE, "test", "-f", MARKER], accepted=(0, 1))
    if checked is None or (checked["returncode"] == 0) != enabled:
        print("Marker state could not be confirmed; the app was not force-stopped.", file=sys.stderr)
        return 2
    if not require_success(args, ["shell", "am", "force-stop", PACKAGE]):
        print("Marker changed, but force-stop failed; an existing window may keep its old request.", file=sys.stderr)
        return 2
    print("UI probe {} confirmed. {} has been force-stopped.".format("ON" if enabled else "OFF", PACKAGE))
    print("Reopen the test app manually. Check HONOR923_UI logs; REQUESTED does not mean the display accepted it.")
    if not enabled:
        print("Use ui-off before starting each A-H package condition; marker files survive overwrite installs.")
    return 0


def nonnegative_seconds(value):
    number = float(value)
    if not math.isfinite(number) or number < 0:
        raise argparse.ArgumentTypeError("seconds must be a finite, nonnegative number")
    return number


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--adb", default="adb", help="ADB executable name or path")
    common.add_argument("--serial", help="ADB device serial when more than one device is connected")
    actions = parser.add_subparsers(dest="action", required=True)
    collect = actions.add_parser("capture", parents=[common], help="read-only device snapshots")
    collect.add_argument("label", help="experiment and activity label, such as A-pc-scroll or A-stream")
    collect.add_argument("--seconds", type=nonnegative_seconds, default=30,
                         help="minimum start-to-end snapshot interval; 0 captures once (default: 30)")
    collect.add_argument("--output", default="honor923-captures", help="local output parent directory")
    actions.add_parser("ui-on", parents=[common], help="enable the test UI probe and force-stop the test app")
    actions.add_parser("ui-off", parents=[common], help="disable the test UI probe and force-stop the test app")
    args = parser.parse_args()
    return capture(args) if args.action == "capture" else toggle_ui(args)


if __name__ == "__main__":
    sys.exit(main())
