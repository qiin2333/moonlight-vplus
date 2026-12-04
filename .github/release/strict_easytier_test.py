import hashlib
import io
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from strict_easytier import APK_ENTRY, OBSOLETE_STRICT_LIBRARY, STAGED_LIBRARY, notice_files, read_pin, stage, verify_apk


# Binary fixture only for checking the release packaging contract.
ARM64_FIXTURE = b"\x7fELF\x02\x01\x01" + bytes(9) + struct.pack("<HH", 3, 183) + bytes(44)
PIN = {
    "url": "https://example.invalid/libeasytier_ffi.so",
    "sha256": hashlib.sha256(ARM64_FIXTURE).hexdigest(),
    "source_url": "https://example.invalid/strict-android-source.zip",
    "source_sha256": hashlib.sha256(b"source archive fixture").hexdigest(),
}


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

            def response(content):
                stream = io.BytesIO(content)
                stream.url = PIN["url"]
                return stream

            with patch("strict_easytier.urlopen", return_value=response(ARM64_FIXTURE + b"wrong")):
                with self.assertRaises(ValueError):
                    stage(staged, github_env, PIN)
            self.assertFalse(staged.exists())
            self.assertFalse(github_env.exists())

            with patch("strict_easytier.urlopen", return_value=response(ARM64_FIXTURE)):
                stage(staged, github_env, PIN)
            self.assertEqual(ARM64_FIXTURE, (staged / STAGED_LIBRARY).read_bytes())
            for name, content in notice_files(PIN).items():
                self.assertEqual(content, (staged / name).read_bytes())
            self.assertIn(f"strictEasyTierSha256={PIN['sha256']}", github_env.read_text(encoding="utf-8"))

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
