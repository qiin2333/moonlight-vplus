# Release workflow

Use `vMAJOR.MINOR.PATCH-beta.N` or `-rc.N` for a pre-release, and
`vMAJOR.MINOR.PATCH` for a stable release. A stable version must be newer than
every published stable or preview version, matching the app's update check.
Stable notes cover changes since the previous stable ancestor; preview notes use
the previous reachable release. The generated notes are a commit-based draft
and should be reviewed for user-facing clarity.

The app compares `versionName` when checking for updates; a higher Android
`versionCode` alone does not make a lower version name an update. For example,
after publishing `v12.16-rc1`, `v12.15.46` cannot be the next stable release;
`v12.16` (also supported without a patch component) or a higher stable version
passes that version check. Choose a new tag instead of moving an existing one.

After recovering any empty release placeholder, CI checks the version and the
reachable changelog baseline before reserving a versionCode or building a signed
APK. Notes generation checks the current release list again before publication.
Tag runs can reuse the successful Android CI master push for the exact commit.
CI checks the lint/test and APK build results and copies the Debug APK into
the tag run. Missing checks or artifacts fall back to a full run. The signed
release build and publication checks still run for each new tag.
For a local check with the proposed tag already present, full history fetched,
and `gh` authenticated, run:

```sh
GITHUB_REPOSITORY=qiin2333/moonlight-vplus \
  python3 .github/release/prepare-release.py preflight v12.16
```

This command reads release metadata and may fetch missing baseline tags; it does
not upload or publish anything and does not need an APK. A failed version check
requires a higher release version; rerunning the same tag cannot fix it.

Release jobs run serially. Each tag and commit reserves a monotonically
increasing Android versionCode in the public `release-versions` branch. The
migration floor is 121531001 (v12.15.31); reserved numbers are not reused even
if a build fails. Retrying a reserved tag uses the same number; if a newer
reservation exists, the older build is rejected even if the newer build failed.
Moving a reserved tag is rejected. Version codes no longer encode version names.
Protect and back up the ledger branch: deleting or resetting it could allow
reserved version codes to be reused, especially if master sync has failed.
The workflow verifies that the remote release tag still points to the checked
out commit before allocation and immediately before publication; repository tag
protection is still needed to prevent a move between those checks.

Before publishing, CI verifies the APK signature, package, version and required
native libraries. The expected certificate fingerprint was verified against the
v12.15.17 and v12.15.31 official APKs. For an intentional key rotation, first
verify the new fingerprint independently and check Android signing lineage and
update compatibility; then update the verifier's pin.

## Reviewed release notes

For a release with edited, user-facing notes, commit its Markdown body to
`.github/release/notes/<tag>.md` before creating the tag. For example,
`.github/release/notes/v12.16.md` supplies the body for `v12.16`. Write the
feature and fix sections there; CI supplies the title, release channel and
baseline context, full change link, APK filename, SHA-256, and feedback link.
An empty notes file fails the release. Tags without a notes file continue to
use the commit-based summary. Both paths enforce the same release checks.

## Mapping archive

Each published build's mapping is compressed into this public repository's
`mapping-archive` branch and uploaded to Crashlytics when configured. The branch
grows over time.
Archives begin with releases built after this workflow change; the Actions
artifact also contains the mapping but expires under the retention policy.

Each `<tag>/<run-id>-<attempt>/` directory contains `mapping.txt.gz` and
`metadata.json`, with the APK and mapping SHA-256 hashes. Match the APK hash
before retrieving the corresponding mapping:

```sh
tag=v12.15.32
build=123456789-1
git fetch origin mapping-archive
git show "FETCH_HEAD:$tag/$build/metadata.json"
git show "FETCH_HEAD:$tag/$build/mapping.txt.gz" | gzip -dc > mapping.txt
```

If archiving fails, publication stops before a Release is created.

The release Action uploads to a draft; CI verifies the remote APK hash before
making it public. A retry after publication downloads and checks the existing
APK and resumes version synchronization without replacing it. Push the tag
and let CI publish the release; do not publish it manually beforehand. Only
published placeholders without assets, notes or a versionCode reservation
can be restored to drafts automatically. If a published release has notes but
no APK, review its history and back up the notes before restoring an empty
draft with its original tag; reuse any verified signed artifact if available.
If a draft already contains a different APK or edited notes, publication
stops for manual review instead of overwriting either. Use the reviewed
notes file above for curated notes. The release job requires write access to
`release-versions`, `mapping-archive`, and `master`.

## EasyTier corresponding source and rebuild

Each APK's source links should identify the VPlus commit and the matching
EasyTier source archive. Start from that exact VPlus tag or commit and fetch
its recorded submodule revisions. The release workflow also pins the public
[Moonlight Audio Haptics SDK](https://github.com/AlkaidLab/moonlight-audio-haptics).

```sh
release_ref=RELEASE_TAG_OR_COMMIT
git clone https://github.com/qiin2333/moonlight-vplus.git
cd moonlight-vplus
git checkout --detach "$release_ref"
git submodule update --init --recursive

haptics_ref=$(awk '$1 == "AUDIO_HAPTICS_SDK_REF:" { print $2; exit }' \
  .github/workflows/android-ci.yml)
mkdir -p .deps
git clone https://github.com/AlkaidLab/moonlight-audio-haptics.git .deps/moonlight-audio-haptics
git -C .deps/moonlight-audio-haptics checkout --detach "$haptics_ref"
export AUDIO_HAPTICS_SDK_DIR="$PWD/.deps/moonlight-audio-haptics"
```

Use JDK 17 and the Android SDK, NDK and CMake packages listed in
[`android-ci.yml`](../workflows/android-ci.yml) at that revision.

When configured, the [Android dependency pin](strict-easytier-android.json)
records the shared `libeasytier_ffi.so` and its source archive with separate
SHA-256 values. A `null` pin makes release staging a no-op. Without the
strict staging properties, Gradle packages the
[bundled legacy FFI](#legacy-easytier-binaries) from `src/legacyEasyTier/jniLibs`.

For the r2 pin, the [dependency release](https://github.com/AlkaidLab/foundation-build-deps/releases/tag/easytier-strict-v1-r2)
includes the patched Rust tree, `Cargo.lock`, both license texts and the build
recipe. For an unchanged rebuild, use `build-android.ps1` from that archive
on Windows with a fresh workspace, NDK `28.2.13676358`, LLVM `21.1.8` and
Rust `1.95.0` with the `aarch64-linux-android` target.

```powershell
./build-android.ps1 -Workspace ./local-easytier-build `
  -NdkRoot "$env:ANDROID_HOME/ndk/28.2.13676358"
```

The script prepares a fresh tree from the pinned upstream and patches. To
build your own changes from the extracted source, use the script's
`$buildEnvironment` and `$cargoArgs` in the modified tree. Preserve the ARM64 target,
`libeasytier_ffi.so` SONAME and the JNI and C exports used by both modes.

### Local build with a replacement library

Point the commands below to your rebuilt ARM64 library and its corresponding
source archive. They stage the FFI and license notices and put the new library
digest into the APK at build time. The debug build uses a separate application
ID and is signed with your local debug key.

```sh
stage=$(mktemp -d)
rebuilt_ffi=/path/to/libeasytier_ffi.so
corresponding_sources=/path/to/strict-easytier-android-source.zip
python3 - "$stage" "$rebuilt_ffi" "$corresponding_sources" <<'PY'
from hashlib import sha256
from pathlib import Path
import sys

sys.path.insert(0, str(Path(".github/release").resolve()))
import strict_easytier as et

stage, library, source = map(Path, sys.argv[1:])
binary = library.read_bytes()
digest = sha256(binary).hexdigest()
et.validate_library(binary, digest)
files = et.notice_files({
    "source_url": source.resolve().as_uri(),
    "source_sha256": sha256(source.read_bytes()).hexdigest(),
})
files[et.STAGED_LIBRARY] = binary
for relative, content in files.items():
    destination = stage / relative
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_bytes(content)
(stage / "ffi.sha256").write_text(digest, encoding="ascii")
PY

./gradlew -PstrictEasyTierJniDir="$stage" \
  -PstrictEasyTierSha256="$(cat "$stage/ffi.sha256")" :app:assembleNonRootDebug
```

For a private Release build, use `:app:assembleNonRootRelease` and set
`KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` for your
own signing key. Use the debug APK for side-by-side testing with an official
install, or install your Release build on a separate test device.

The local staging example records a `file://` source location for private builds.
For distribution, publish the replacement library and its exact corresponding
source archive at public HTTPS URLs. Update all four fields in the Android
dependency pin and run `strict_easytier.py stage` and `verify` as in CI.
Keep the matching source available alongside the APK.

### Legacy EasyTier binaries

The APK also packages `libeasytier_android_jni.so` as the manual VPN's JNI
bridge. [VPlus #335](https://github.com/qiin2333/moonlight-vplus/pull/335)
updated both the bridge and the bundled fallback FFI to v2.6.4. The upstream
references are the [v2.6.4 JNI source and build script](https://github.com/EasyTier/EasyTier/tree/v2.6.4/easytier-contrib/easytier-android-jni)
and the [v2.6.4 FFI source](https://github.com/EasyTier/EasyTier/tree/v2.6.4/easytier-contrib/easytier-ffi).

- JNI bridge SHA-256 `ce6c9e8e7643c30fb2bb28c24e9118cacca31df90c2e6a1aa18fb5d15986de4c`
- Bundled fallback FFI SHA-256 `9be5f96d99e530e1817d86f9ae29645ee4dc7c0c6a156e1bc0c90900ea96d70e`

The exact source revision, local patches and build inputs for these two
prebuilts remain unverified. The r2 source archive corresponds only to the
shared FFI.
