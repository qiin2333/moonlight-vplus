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
