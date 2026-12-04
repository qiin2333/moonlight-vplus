#!/usr/bin/env bash
set -euo pipefail
script_dir=$(cd "$(dirname "$0")" && pwd)
script="$script_dir/publish-release.py"
tmp=$(mktemp -d "${TMPDIR:-/tmp}/release-publish-test.XXXXXX")
trap 'rm -rf "$tmp"' EXIT
mkdir "$tmp/bin"
cat > "$tmp/bin/gh" <<'SH'
#!/usr/bin/env bash
set -euo pipefail
if [ "${FAIL_GH:-0}" = 1 ]; then
  echo 'API unavailable' >&2
  exit 1
fi
case "$*" in
  *'/contents/version-codes.json?ref=release-versions'*) cat "$MOCK_LEDGER" ;;
  *'/releases/assets/'*) cat "$MOCK_APK" ;;
  *'/releases?per_page=100'*) cat "$MOCK_RELEASES" ;;
  *'--method PATCH '*)
    printf 'PATCH\n' >> "$MOCK_PATCHES"
    if [ "${FAIL_PATCH:-0}" = 1 ]; then
      echo 'Release update failed' >&2
      exit 1
    fi
    python3 - "$@" <<'PY'
import json, os, sys
path = os.environ['MOCK_RELEASES']
with open(path) as f: pages = json.load(f)
release = pages[0][0]
args = sys.argv[1:]
assert f'repos/owner/repo/releases/{release["id"]}' in args
if os.environ.get('IGNORE_PATCH') != '1':
    # Model the observed GitHub API behavior for a metadata-only draft PATCH.
    # Omitting tag_name may detach the draft even though the Git ref exists.
    if not any(arg.startswith('tag_name=') for arg in args):
        release['tag_name'] = 'untagged-test'
    for index, arg in enumerate(args):
        if arg in ('--field', '--raw-field'):
            key, value = args[index + 1].split('=', 1)
            release[key] = json.loads(value) if arg == '--field' else value
    if os.environ.get('ASSET_ON_PATCH') == '1':
        release['assets'].append({'id': 3, 'name': 'unexpected.apk'})
    with open(path, 'w') as f: json.dump(pages, f)
print(json.dumps(release))
PY
    ;;
  *'repos/owner/repo/releases/1')
    python3 - <<'PY'
import json, os
path = os.environ['MOCK_RELEASES']
with open(path) as f: pages = json.load(f)
release = pages[0][0]
change = os.environ.get('CHANGE_BEFORE_PATCH')
if change == 'body':
    release['body'] = 'Notes edited by maintainer'
elif change == 'assets':
    release['assets'].append({'id': 3, 'name': 'manual-upload.apk'})
if change:
    with open(path, 'w') as f: json.dump(pages, f)
print(json.dumps(release))
PY
    ;;
  *) echo 'unexpected GitHub operation' >&2; exit 1 ;;
esac
SH
chmod +x "$tmp/bin/gh"
export PATH="$tmp/bin:$PATH" GITHUB_REPOSITORY=owner/repo
export MOCK_RELEASES="$tmp/releases.json"
export MOCK_PATCHES="$tmp/patches.log"
export MOCK_LEDGER="$tmp/ledger.json"
printf '{"schema":1,"assignments":{}}' > "$MOCK_LEDGER"
: > "$MOCK_PATCHES"
export MOCK_APK="$tmp/Moonlight.V+.12.15.32-beta.1.apk"
printf 'a published APK\n' > "$MOCK_APK"
printf 'release notes\n' > "$tmp/notes.md"
asset_digest=$(python3 - "$MOCK_APK" <<'PY'
import hashlib,sys
with open(sys.argv[1], 'rb') as f: print(hashlib.sha256(f.read()).hexdigest())
PY
)
export asset_digest
write_release() {
  STATE="$1" ASSET="$2" python3 - "$MOCK_RELEASES" "$MOCK_APK" "$tmp/notes.md" <<'PY'
import json,os,sys
state, include = os.environ['STATE'], os.environ['ASSET']
release = {'id': 1, 'name': 'Custom release title', 'tag_name': 'v12.15.32-beta.1', 'draft': state == 'draft',
           'prerelease': True, 'body': open(sys.argv[3]).read(), 'assets': []}
if include == 'yes':
    release['assets'].append({'id': 2, 'name': os.path.basename(sys.argv[2]),
      'state': 'uploaded', 'size': os.path.getsize(sys.argv[2]),
      'digest': 'sha256:' + os.environ['asset_digest']})
with open(sys.argv[1], 'w') as f: json.dump([[release]], f)
PY
}
expect_failure() {
  if "$@" > /dev/null 2>&1; then
    echo "ERROR: expected failure: $*" >&2
    exit 1
  fi
}
edit_release() {
  python3 - "$MOCK_RELEASES" "$1" <<'PY'
import json, sys
path, fields = sys.argv[1:]
with open(path) as f: pages = json.load(f)
pages[0][0].update(json.loads(fields))
with open(path, 'w') as f: json.dump(pages, f)
PY
}
expect_unchanged_failure() {
  cp "$MOCK_RELEASES" "$tmp/before.json"
  expect_failure "$@"
  cmp "$tmp/before.json" "$MOCK_RELEASES"
}
add_extra_asset() {
  python3 - "$MOCK_RELEASES" <<'PY'
import json, sys
path = sys.argv[1]
with open(path) as f: releases = json.load(f)
releases[0][0]['assets'].append({'id': 3, 'name': 'mapping.txt', 'state': 'uploaded'})
with open(path, 'w') as f: json.dump(releases, f)
PY
}
# New or empty draft permits upload, but cannot be finalized without the APK.
printf '[[]]' > "$MOCK_RELEASES"
[ "$(python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk")" = '{"published": false}' ]
[ "$(python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease)" = '{"needs_upload": true}' ]
expect_failure python3 "$script" verify-draft v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
write_release draft no
[ "$(python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease)" = '{"needs_upload": true}' ]
expect_failure python3 "$script" verify-draft v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
# Manually published empty releases return to drafts before notes generation.
write_release published no
edit_release '{"name":"", "body":""}'
[ "$(python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk")" = '{"published": false}' ]
python3 - "$MOCK_RELEASES" <<'PY'
import json, sys
with open(sys.argv[1]) as f: release = json.load(f)[0][0]
assert release['draft'] is True and release['body'] == '' and release['assets'] == []
PY
# A restart after conversion resumes the same draft and fills the empty metadata.
[ "$(python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk")" = '{"published": false}' ]
expect_unchanged_failure python3 "$script" verify-draft v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
[ "$(python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease)" = '{"needs_upload": true}' ]
python3 - "$MOCK_RELEASES" "$tmp/notes.md" <<'PY'
import json, sys
with open(sys.argv[1]) as f: release = json.load(f)[0][0]
assert release['draft'] is True and release['assets'] == []
assert release['name'] == 'Moonlight V+ 12.15.32-beta.1'
assert release['body'] == open(sys.argv[2]).read()
PY
[ "$(python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease)" = '{"needs_upload": true}' ]
write_release published no
edit_release '{"body":null}'
[ "$(python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk")" = '{"published": false}' ]
python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease >/dev/null
python3 - "$MOCK_RELEASES" <<'PY'
import json, sys
with open(sys.argv[1]) as f: assert json.load(f)[0][0]['name'] == 'Custom release title'
PY
# Cover the failing rc tag spelling and the stable channel as well as beta tags.
for tag in v12.16-rc1 v12.16; do
  write_release published no
  prerelease=true
  if [ "$tag" = v12.16 ]; then prerelease=false; fi
  edit_release "{\"tag_name\":\"$tag\", \"body\":\"\", \"prerelease\":$prerelease}"
  [ "$(python3 "$script" recover "$tag" "$tmp/recovered.apk")" = '{"published": false}' ]
done
# Published placeholders with authored notes may return to drafts only if
# the version ledger confirms no previous versionCode reservation.
write_release published no
printf '{"schema":1,"assignments":{"v12.15.32-beta.1":{"versionCode":121531002}}}' > "$MOCK_LEDGER"
expect_unchanged_failure python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk"
# Removing notes must not bypass the reservation guard either.
edit_release '{"body":""}'
expect_unchanged_failure python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk"
printf '{"schema":0,"assignments":{}}' > "$MOCK_LEDGER"
expect_unchanged_failure python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk"
printf '{"schema":1,"assignments":{}}' > "$MOCK_LEDGER"
edit_release '{"body":"Custom notes\r\n第二行\r\n"}'
[ "$(python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk")" = '{"published": false}' ]
python3 - "$MOCK_RELEASES" <<'PY'
import json, sys
with open(sys.argv[1]) as f: release = json.load(f)[0][0]
assert release['draft'] is True and release['assets'] == []
assert release['body'] == 'Custom notes\r\n第二行\r\n'
assert release['name'] == 'Custom release title'
PY
# Keep authored notes and add only the current build's generated footer.
printf 'Generated notes\n\n### 📦 下载\n- APK file\n\n### SHA256\n\n```text\n%s  %s\n```\n' "$asset_digest" "$(basename "$MOCK_APK")" > "$tmp/generated.md"
cp "$tmp/generated.md" "$tmp/adopted.md"
[ "$(python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/adopted.md" prerelease)" = '{"needs_upload": true}' ]
python3 - "$MOCK_RELEASES" "$tmp/adopted.md" "$tmp/generated.md" <<'PY'
import json, sys
from pathlib import Path
with open(sys.argv[1]) as f: release = json.load(f)[0][0]
notes = Path(sys.argv[2]).read_bytes().decode()
footer = Path(sys.argv[3]).read_text().split('\n### 📦 下载\n', 1)[1]
assert notes == 'Custom notes\r\n第二行\r\n\n\n<!-- moonlight-vplus:release-artifact -->\n### 📦 下载\n' + footer
assert release['body'] == notes and release['name'] == 'Custom release title'
PY
# Retrying before or after upload preserves notes byte-for-byte and never patches again.
cp "$MOCK_PATCHES" "$tmp/before-patches.log"
cp "$tmp/generated.md" "$tmp/retry.md"
[ "$(python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/retry.md" prerelease)" = '{"needs_upload": true}' ]
cmp "$tmp/adopted.md" "$tmp/retry.md"
cmp "$tmp/before-patches.log" "$MOCK_PATCHES"
write_release draft yes
python3 - "$MOCK_RELEASES" "$tmp/adopted.md" <<'PY'
import json, sys
from pathlib import Path
path, notes = sys.argv[1:]
with open(path) as f: pages = json.load(f)
pages[0][0]['body'] = Path(notes).read_bytes().decode()
with open(path, 'w') as f: json.dump(pages, f)
PY
cp "$tmp/generated.md" "$tmp/retry.md"
[ "$(python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/retry.md" prerelease)" = '{"needs_upload": false}' ]
python3 "$script" verify-draft v12.15.32-beta.1 "$MOCK_APK" "$tmp/retry.md" prerelease >/dev/null
cmp "$tmp/adopted.md" "$tmp/retry.md"
cmp "$tmp/before-patches.log" "$MOCK_PATCHES"
sed 's/- APK file/- Different APK file/' "$tmp/generated.md" > "$tmp/mismatched.md"
expect_unchanged_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/mismatched.md" prerelease
# Existing attachments with unmarked edited notes and stale checksums are not adopted.
write_release draft yes
expect_unchanged_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/generated.md" prerelease
write_release draft no
# A conflicting heading at any Markdown level or in the prefix of a marked
# footer must fail closed, even if the existing APK/footer itself is valid.
for heading in '# SHA256' '## SHA-256' '### sha256' '#### Checksums' '##### 📦 下载' '###### Downloads'; do
  HEADING="$heading" python3 - "$MOCK_RELEASES" <<'PY'
import json, os, sys
path = sys.argv[1]
with open(path) as f: pages = json.load(f)
pages[0][0]['body'] = 'Custom notes\n' + os.environ['HEADING'] + '\nold checksum\n'
with open(path, 'w') as f: json.dump(pages, f)
PY
  expect_unchanged_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/generated.md" prerelease
done
for include in no yes; do
  write_release draft "$include"
  python3 - "$MOCK_RELEASES" "$tmp/adopted.md" <<'PY'
import json, sys
from pathlib import Path
path, notes = sys.argv[1:]
with open(path) as f: pages = json.load(f)
pages[0][0]['body'] = '## SHA256\nold checksum\n' + Path(notes).read_bytes().decode()
with open(path, 'w') as f: json.dump(pages, f)
PY
  expect_unchanged_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/generated.md" prerelease
done
# Empty placeholders in the wrong channel stay untouched.
write_release published no
edit_release '{"body":"", "prerelease":false}'
expect_unchanged_failure python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk"
edit_release '{"draft":true}'
expect_unchanged_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
# Failed or ignored updates must stop, rather than reporting a usable draft.
edit_release '{"draft":false, "prerelease":true}'
expect_unchanged_failure env FAIL_PATCH=1 python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk"
expect_unchanged_failure env IGNORE_PATCH=1 python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk"
expect_failure env ASSET_ON_PATCH=1 python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk"
write_release draft no
edit_release '{"body":""}'
expect_unchanged_failure env FAIL_PATCH=1 python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
expect_unchanged_failure env IGNORE_PATCH=1 python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
# Edits after the list response must be detected before any PATCH is sent.
for state in published draft; do
  for change in body assets; do
    write_release "$state" no
    edit_release '{"body":""}'
    cp "$MOCK_PATCHES" "$tmp/before-patches.log"
    if [ "$state" = published ]; then
      expect_failure env CHANGE_BEFORE_PATCH="$change" python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk"
    else
      expect_failure env CHANGE_BEFORE_PATCH="$change" python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
    fi
    cmp "$tmp/before-patches.log" "$MOCK_PATCHES"
    python3 - "$MOCK_RELEASES" "$state" "$change" <<'PY'
import json, sys
with open(sys.argv[1]) as f: release = json.load(f)[0][0]
assert release['draft'] is (sys.argv[2] == 'draft')
assert release['name'] == 'Custom release title'
if sys.argv[3] == 'body':
    assert release['body'] == 'Notes edited by maintainer' and release['assets'] == []
else:
    assert release['body'] == '' and release['assets'] == [{'id': 3, 'name': 'manual-upload.apk'}]
PY
  done
done
# A retry may reuse an identical draft asset, never replace different bytes.
write_release draft yes
[ "$(python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease)" = '{"needs_upload": false}' ]
python3 "$script" verify-draft v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease >/dev/null
# Extra attachments must not be published, whether or not the APK is present.
add_extra_asset
expect_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
expect_failure python3 "$script" verify-draft v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
write_release draft no
add_extra_asset
expect_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
expect_failure python3 "$script" verify-draft v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
write_release draft yes
printf 'different APK\n' >> "$MOCK_APK"
expect_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
expect_failure python3 "$script" verify-draft v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
printf 'a published APK\n' > "$MOCK_APK"
printf 'changed notes\n' > "$tmp/other-notes.md"
expect_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/other-notes.md" prerelease
expect_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" stable
# A published release with any attachments is never modified.
write_release published no
edit_release '{"body":""}'
add_extra_asset
expect_unchanged_failure python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk"
# Recovery of a published APK downloads and verifies the original bytes.
write_release published yes
add_extra_asset # Historical published releases may still include mapping.txt.
expect_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
[ "$(python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk")" = '{"published": true}' ]
cmp "$MOCK_APK" "$tmp/recovered.apk"
printf 'tampered APK\n' > "$MOCK_APK"
expect_failure python3 "$script" recover v12.15.32-beta.1 "$tmp/bad.apk"
[ ! -e "$tmp/bad.apk" ]
expect_failure env FAIL_GH=1 python3 "$script" recover v12.15.32-beta.1 "$tmp/error.apk"
# Do not let the Action create a duplicate when it cannot see an old draft.
write_release draft no
python3 - "$MOCK_RELEASES" <<'PY'
import json,sys
p=sys.argv[1]
with open(p) as f: pages=json.load(f)
pages[0][0:0] = [{'tag_name': 'v0.%s' % i, 'draft': False} for i in range(30)]
with open(p,'w') as f: json.dump(pages,f)
PY
expect_failure python3 "$script" preflight v12.15.32-beta.1 "$MOCK_APK" "$tmp/notes.md" prerelease
python3 - "$MOCK_RELEASES" <<'PY'
import json, sys
path = sys.argv[1]
with open(path) as f: pages = json.load(f)
pages[0][-1].update(draft=False, body='')
with open(path, 'w') as f: json.dump(pages, f)
PY
expect_unchanged_failure python3 "$script" recover v12.15.32-beta.1 "$tmp/recovered.apk"
echo 'publish-release tests passed'
