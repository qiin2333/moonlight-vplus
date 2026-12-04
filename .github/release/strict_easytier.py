#!/usr/bin/env python3
"""Stage the reviewed shared Android EasyTier core and verify packaged bytes."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
from urllib.parse import urlsplit
from urllib.request import build_opener, HTTPRedirectHandler
import zipfile


PIN_PATH = Path(__file__).with_name("strict-easytier-android.json")
LGPL_PATH = PIN_PATH.with_name("strict-easytier-LGPL-3.0.txt")
GPL_PATH = PIN_PATH.with_name("strict-easytier-GPL-3.0.txt")
LIBRARY = "libeasytier_ffi.so"
OBSOLETE_STRICT_LIBRARY = "libeasytier_strict_android_jni.so"
ABI_PATH = f"arm64-v8a/{LIBRARY}"
APK_ENTRY = f"lib/{ABI_PATH}"
STAGED_LIBRARY = f"jniLibs/{ABI_PATH}"
NOTICES = "assets/open_source_notices"
NOTICE_FILE = "strict-easytier.json"
LICENSE_FILE = "strict-easytier-LICENSE.txt"
MAX_LIBRARY_BYTES = 64 * 1024 * 1024


def https_url(value):
    if not isinstance(value, str) or any(character.isspace() for character in value):
        return False
    url = urlsplit(value)
    return url.scheme == "https" and url.hostname and not (url.username or url.password or url.fragment)


class HTTPSOnlyRedirectHandler(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not https_url(newurl):
            raise ValueError("EasyTier artifact redirects require HTTPS")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def read_pin(path=PIN_PATH):
    pin = json.loads(path.read_text(encoding="utf-8"))
    if pin is None:
        return None
    if (
        not isinstance(pin, dict)
        or set(pin) != {"url", "sha256", "source_url", "source_sha256"}
        or not https_url(pin["url"])
        or urlsplit(pin["url"]).path.rsplit("/", 1)[-1] != LIBRARY
        or not https_url(pin["source_url"])
        or any(not isinstance(pin[key], str) or not re.fullmatch(r"[0-9a-f]{64}", pin[key])
               for key in ("sha256", "source_sha256"))
    ):
        raise ValueError("Invalid strict EasyTier Android pin")
    return pin


def validate_library(library, digest):
    if len(library) > MAX_LIBRARY_BYTES or hashlib.sha256(library).hexdigest() != digest:
        raise ValueError("Shared EasyTier FFI size or SHA-256 differs from the reviewed pin")
    if len(library) < 64 or library[:7] != b"\x7fELF\x02\x01\x01" or struct.unpack_from("<HH", library, 16) != (3, 183):
        raise ValueError("Shared EasyTier FFI must be an ARM64 ELF shared library")


def notice_files(pin):
    notice = {
        "id": "strict-easytier",
        "name": "EasyTier (manual VPN and strict direct)",
        "version": pin["source_sha256"],
        "url": pin["source_url"],
        "license": "LGPL-3.0-only",
        "licenseFile": LICENSE_FILE,
    }
    licenses = LGPL_PATH.read_text(encoding="utf-8") + "\n\n" + GPL_PATH.read_text(encoding="utf-8")
    return {
        f"{NOTICES}/{NOTICE_FILE}": json.dumps(notice, ensure_ascii=True).encode("utf-8"),
        f"{NOTICES}/{LICENSE_FILE}": licenses.encode("utf-8"),
    }


def stage(directory, github_env, pin):
    if pin is None:
        return
    opener = build_opener(HTTPSOnlyRedirectHandler())
    with opener.open(pin["url"], timeout=30) as response:
        if not https_url(response.url):
            raise ValueError("Shared EasyTier FFI download requires HTTPS")
        library = response.read(MAX_LIBRARY_BYTES + 1)
    validate_library(library, pin["sha256"])

    source_digest = hashlib.sha256()
    with opener.open(pin["source_url"], timeout=30) as response:
        if not https_url(response.url):
            raise ValueError("EasyTier corresponding source download requires HTTPS")
        while chunk := response.read(1024 * 1024):
            source_digest.update(chunk)
    if source_digest.hexdigest() != pin["source_sha256"]:
        raise ValueError("EasyTier corresponding source SHA-256 differs from the reviewed pin")

    directory = directory.resolve()
    for name, content in notice_files(pin).items():
        notice = directory / name
        notice.parent.mkdir(parents=True, exist_ok=True)
        notice.write_bytes(content)
    destination = directory / STAGED_LIBRARY
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_bytes(library)
    with github_env.open("a", encoding="utf-8") as output:
        output.write(f"ORG_GRADLE_PROJECT_strictEasyTierJniDir={directory}\n")
        output.write(f"ORG_GRADLE_PROJECT_strictEasyTierSha256={pin['sha256']}\n")


def verify_apk(archive, pin):
    if any(name.endswith(f"/{OBSOLETE_STRICT_LIBRARY}") for name in archive.namelist()):
        raise ValueError("APK includes the obsolete separate strict EasyTier JNI")
    entries = [entry for entry in archive.infolist() if entry.filename.endswith(f"/{LIBRARY}")]
    if len(entries) != 1 or entries[0].filename != APK_ENTRY or entries[0].file_size == 0:
        raise ValueError("APK must contain exactly one nonempty EasyTier FFI in arm64-v8a")
    if pin is None:
        if any(f"{NOTICES}/{name}" in archive.namelist() for name in (NOTICE_FILE, LICENSE_FILE)):
            raise ValueError("APK includes strict EasyTier notices without a reviewed pin")
        return
    with archive.open(entries[0]) as library:
        validate_library(library.read(MAX_LIBRARY_BYTES + 1), pin["sha256"])
    for name, content in notice_files(pin).items():
        files = [entry for entry in archive.infolist() if entry.filename == name]
        if len(files) != 1 or files[0].file_size != len(content) or archive.read(files[0]) != content:
            raise ValueError(f"APK strict EasyTier notice is missing or does not match its source pin: {name}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    stage_args = commands.add_parser("stage")
    stage_args.add_argument("directory", type=Path)
    stage_args.add_argument("github_env", type=Path)
    verify_args = commands.add_parser("verify")
    verify_args.add_argument("apk", type=Path)
    args = parser.parse_args()
    try:
        pin = read_pin()
        if args.action == "stage":
            stage(args.directory, args.github_env, pin)
        else:
            with zipfile.ZipFile(args.apk) as apk:
                verify_apk(apk, pin)
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        parser.exit(1, f"ERROR: {error}\n")
