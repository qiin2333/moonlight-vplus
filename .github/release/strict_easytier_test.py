from email.message import Message
import hashlib
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.request import BaseHandler, build_opener
from urllib.response import addinfourl
import zipfile

from strict_easytier import APK_ENTRY, OBSOLETE_STRICT_LIBRARY, STAGED_LIBRARY, notice_files, read_pin, stage, verify_apk


# Binary fixture only for checking the release packaging contract.
ARM64_FIXTURE = b"\x7fELF\x02\x01\x01" + bytes(9) + struct.pack("<HH", 3, 183) + bytes(44)
SOURCE_FIXTURE = b"source archive fixture"
PIN = {
    "url": "https://example.invalid/libeasytier_ffi.so",
    "sha256": hashlib.sha256(ARM64_FIXTURE).hexdigest(),
    "source_url": "https://example.invalid/strict-android-source.zip",
    "source_sha256": hashlib.sha256(SOURCE_FIXTURE).hexdigest(),
}


def response(url, content, location=None):
    headers = Message()
    if location is not None:
        headers["Location"] = location
    stream = addinfourl(io.BytesIO(content), headers, url, code=302 if location is not None else 200)
    stream.msg = "Found" if location is not None else "OK"
    return stream


class FakeDownloads(BaseHandler):
    def __init__(self, responses):
        self.responses = responses
        self.requested = []

    def default_open(self, request):
        url = request.full_url
        self.requested.append(url)
        return self.responses[url]

    def opener(self, redirects):
        return build_opener(redirects, self)


class StrictEasyTierPackagingTest(unittest.TestCase):
    def test_pin_is_optional_and_must_use_https_and_full_digest(self):
        with tempfile.TemporaryDirectory() as directory:
            manifest = Path(directory) / "pin.json"
            for pin in (None, PIN):
                manifest.write_text(json.dumps(pin), encoding="utf-8")
                self.assertEqual(pin, read_pin(manifest))
            for pin in (
                {**PIN, "sha256": "0"},
                {**PIN, "url": "http://example.invalid/libeasytier_ffi.so"},
                {**PIN, "url": "https://example.invalid/libeasytier_ffi.so\n"},
                {**PIN, "url": f"https://example.invalid/{OBSOLETE_STRICT_LIBRARY}"},
                {**PIN, "source_url": "http://example.invalid/source.zip"},
                {**PIN, "unrecognized": True},
            ):
                manifest.write_text(json.dumps(pin), encoding="utf-8")
                with self.assertRaises(ValueError):
                    read_pin(manifest)

    def test_staging_only_exposes_verified_bytes_to_gradle(self):
        with tempfile.TemporaryDirectory() as directory:
            staged = Path(directory) / "jni"
            github_env = Path(directory) / "env"
            stage(staged, github_env, None)
            self.assertFalse(staged.exists())
            self.assertFalse(github_env.exists())

            wrong_library = response(PIN["url"], ARM64_FIXTURE + b"wrong")
            with patch("strict_easytier.build_opener") as opener:
                opener.return_value.open.return_value = wrong_library
                with self.assertRaises(ValueError):
                    stage(staged, github_env, PIN)
            self.assertFalse(staged.exists())
            self.assertFalse(github_env.exists())

            cdn_library = "https://downloads.example.invalid/libeasytier_ffi.so"
            cdn_source = "https://downloads.example.invalid/source.zip"
            downloads = FakeDownloads({
                PIN["url"]: response(PIN["url"], b"", cdn_library),
                PIN["source_url"]: response(PIN["source_url"], b"", cdn_source),
                cdn_library: response(cdn_library, ARM64_FIXTURE),
                cdn_source: response(cdn_source, SOURCE_FIXTURE),
            })
            with patch("strict_easytier.build_opener", side_effect=downloads.opener):
                stage(staged, github_env, PIN)
            self.assertEqual(downloads.requested, [PIN["url"], cdn_library, PIN["source_url"], cdn_source])
            self.assertEqual(ARM64_FIXTURE, (staged / STAGED_LIBRARY).read_bytes())
            for name, content in notice_files(PIN).items():
                self.assertEqual(content, (staged / name).read_bytes())
            self.assertIn(f"strictEasyTierSha256={PIN['sha256']}", github_env.read_text(encoding="utf-8"))

    def test_staging_rejects_unverified_corresponding_source(self):
        for source, error, message in (
            (HTTPError(PIN["source_url"], 404, "Not Found", None, None), OSError, "404"),
            (response(PIN["source_url"], b"wrong"), ValueError, "source SHA-256"),
            (response("http://example.invalid/source.zip", SOURCE_FIXTURE), ValueError, "source download requires HTTPS"),
        ):
            with self.subTest(message=message), tempfile.TemporaryDirectory() as directory:
                staged = Path(directory) / "jni"
                github_env = Path(directory) / "env"
                library = response(PIN["url"], ARM64_FIXTURE)
                with patch("strict_easytier.build_opener") as opener:
                    opener.return_value.open.side_effect = (library, source)
                    with self.assertRaisesRegex(error, message):
                        stage(staged, github_env, PIN)
                self.assertFalse(staged.exists())
                self.assertFalse(github_env.exists())

    def test_staging_blocks_insecure_redirect_before_requesting_it(self):
        secure_hop = "https://redirect.example.invalid/artifact"
        insecure_hop = "http://redirect.example.invalid/artifact"
        cdn = "https://downloads.example.invalid/artifact"
        for key, content in (("url", ARM64_FIXTURE), ("source_url", SOURCE_FIXTURE)):
            with self.subTest(artifact=key), tempfile.TemporaryDirectory() as directory:
                staged = Path(directory) / "jni"
                github_env = Path(directory) / "env"
                downloads = FakeDownloads({
                    PIN["url"]: response(PIN["url"], ARM64_FIXTURE),
                    PIN["source_url"]: response(PIN["source_url"], SOURCE_FIXTURE),
                    PIN[key]: response(PIN[key], b"", secure_hop),
                    secure_hop: response(secure_hop, b"", insecure_hop),
                    insecure_hop: response(insecure_hop, b"", cdn),
                    cdn: response(cdn, content),
                })
                with patch("strict_easytier.build_opener", side_effect=downloads.opener):
                    with self.assertRaisesRegex(ValueError, "artifact redirects require HTTPS"):
                        stage(staged, github_env, PIN)
                self.assertEqual(downloads.requested[-1], secure_hop)
                self.assertNotIn(insecure_hop, downloads.requested)
                self.assertFalse(staged.exists())
                self.assertFalse(github_env.exists())

    def test_apk_packs_only_the_selected_ffi_provider(self):
        def verify(entries, pin):
            output = io.BytesIO()
            with zipfile.ZipFile(output, "w") as archive:
                for name, content in entries:
                    archive.writestr(name, content)
            with zipfile.ZipFile(output) as archive:
                verify_apk(archive, pin)

        correct = (APK_ENTRY, ARM64_FIXTURE)
        stock = (APK_ENTRY, ARM64_FIXTURE + b"stock library fixture")
        obsolete = (f"lib/arm64-v8a/{OBSOLETE_STRICT_LIBRARY}", ARM64_FIXTURE)
        wrong_abi = (APK_ENTRY.replace("arm64-v8a", "armeabi-v7a"), ARM64_FIXTURE)
        notices = list(notice_files(PIN).items())
        verify([stock], None)
        verify([correct, *notices], PIN)
        for entries, pin in (
            ([], None),
            ([wrong_abi], None),
            ([stock, *notices], None),
            ([stock, obsolete], None),
            ([(APK_ENTRY, b"")], None),
            ([], PIN),
            ([correct], PIN),
            ([stock, *notices], PIN),
            ([correct, obsolete, *notices], PIN),
            ([correct, *notices], {**PIN, "source_url": "https://example.invalid/other-source.zip"}),
            ([wrong_abi], PIN),
            ([correct, wrong_abi], PIN),
            ([(APK_ENTRY, b"modified")], PIN),
            ([(APK_ENTRY, b"modified")], {**PIN, "sha256": hashlib.sha256(b"modified").hexdigest()}),
        ):
            with self.assertRaises(ValueError):
                verify(entries, pin)


if __name__ == "__main__":
    unittest.main()
