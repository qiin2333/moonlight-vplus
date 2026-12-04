#!/usr/bin/env python3
"""Prepare empty release placeholders and recover already published APKs.

Uses GH_TOKEN and GITHUB_REPOSITORY through the GitHub CLI. Publication never
replaces an asset. Recovery emits JSON so a workflow can resume post-release
steps without rebuilding an already released APK.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile


def api(*args):
    result = subprocess.run(['gh', 'api', *args], stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, check=False)
    if result.returncode:
        raise ValueError(f'GitHub API request failed: {result.stderr.decode(errors="replace").strip()}')
    return result.stdout


def request_json(*args):
    try:
        return json.loads(api(*args))
    except (ValueError, UnicodeDecodeError) as error:
        raise ValueError(f'invalid GitHub API response: {error}') from error


def releases(repo, tag):
    pages = request_json('--paginate', '--slurp', f'repos/{repo}/releases?per_page=100')
    if not isinstance(pages, list) or not all(isinstance(p, list) for p in pages):
        raise ValueError('invalid release list')
    matches = []
    for page in pages:
        for release in page:
            if not isinstance(release, dict) or not isinstance(release.get('draft'), bool):
                raise ValueError('invalid release record')
            if release.get('tag_name') == tag:
                matches.append(release)
    if len(matches) > 1:
        raise ValueError(f'multiple releases found for {tag}; resolve manually')
    # ncipollo/release-action v1.21.0 searches only the default first page
    # (30 releases) when locating an existing draft. Fail closed if it cannot
    # see a draft that the paginated check did find. Check empty published
    # placeholders too, before recovery turns them back into drafts.
    if (matches and (matches[0]['draft'] or matches[0].get('assets') == [])
            and matches[0] not in pages[0][:30]):
        raise ValueError('existing draft is outside the Action\'s first page; resolve it manually')
    return matches[0] if matches else None


def update_empty_release(repo, tag, release, **changes):
    if release.get('assets') != [] or not isinstance(release.get('id'), int):
        raise ValueError('only a release with no attachments can be prepared')
    expected = {key: release.get(key) for key in
                ('id', 'tag_name', 'draft', 'prerelease', 'name', 'body', 'assets')}
    # GitHub has no atomic compare-and-swap update for Releases. Release jobs
    # are serialized, but a manual edit can still race this fresh read and PATCH.
    current = request_json(f'repos/{repo}/releases/{release["id"]}')
    if not isinstance(current, dict) or any(current.get(key) != value for key, value in expected.items()):
        raise ValueError('release changed before preparing an empty draft; review before retrying')
    # GitHub can detach an existing draft from its tag on a metadata-only
    # PATCH (returning an untagged-* name). Always send the verified tag.
    fields = ['--raw-field', f'tag_name={tag}']
    for key, value in changes.items():
        if isinstance(value, bool):
            fields.extend(['--field', f'{key}={str(value).lower()}'])
        else:
            fields.extend(['--raw-field', f'{key}={value}'])
    request_json('--method', 'PATCH', f'repos/{repo}/releases/{release["id"]}', *fields)
    updated = releases(repo, tag)
    expected.update(changes)
    if updated is None or any(updated.get(key) != value for key, value in expected.items()):
        raise ValueError('release changed while preparing an empty draft; review before retrying')
    return updated


def apk_name(tag):
    if not re.fullmatch(r'v[0-9]+\.[0-9]+(?:\.[0-9]+)?(?:-(?:beta\.[0-9]+|beta\.mat\.[0-9]+|rc\.[0-9]+|rc[0-9]+))?', tag):
        raise ValueError(f'invalid release tag: {tag}')
    return f'Moonlight.V+.{tag[1:]}.apk'


def sha(path):
    digest = hashlib.sha256()
    with open(path, 'rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(block)
    return 'sha256:' + digest.hexdigest()


def asset(release, expected_name):
    assets = release.get('assets')
    if not isinstance(assets, list):
        raise ValueError('release assets missing from API response')
    matching = [a for a in assets if isinstance(a, dict) and a.get('name') == expected_name]
    if len(matching) > 1:
        raise ValueError(f'multiple APK assets named {expected_name}')
    return matching[0] if matching else None


def validate_asset(item, digest=None, size=None):
    if not isinstance(item, dict) or item.get('state') != 'uploaded':
        raise ValueError('expected APK is missing or has not finished uploading')
    if not isinstance(item.get('id'), int) or not re.fullmatch(r'sha256:[0-9a-f]{64}', item.get('digest') or ''):
        raise ValueError('APK asset has no valid GitHub SHA256 or ID')
    if not isinstance(item.get('size'), int) or item['size'] <= 0:
        raise ValueError('APK asset has no valid size')
    if digest is not None and (item['digest'] != digest or item['size'] != size):
        raise ValueError('existing APK differs; refusing to overwrite the release asset')


def ensure_unreserved(repo, tag):
    # A previously allocated version may have been distributed before its
    # assets were removed. Never automatically rebuild such a publication.
    ledger = request_json('-H', 'Accept: application/vnd.github.raw+json',
                          f'repos/{repo}/contents/version-codes.json?ref=release-versions')
    if (not isinstance(ledger, dict) or ledger.get('schema') != 1
            or not isinstance(ledger.get('assignments'), dict)):
        raise ValueError('invalid release version ledger; review before retrying')
    if tag in ledger['assignments']:
        raise ValueError('published release has no APK but already reserved a versionCode; review before retrying')


def recover(repo, tag, dest):
    expected_name = apk_name(tag)
    rel = releases(repo, tag)
    if rel is None or rel['draft']:
        print(json.dumps({'published': False}))
        return
    if rel.get('assets') == []:
        if rel.get('prerelease') is not ('-' in tag):
            raise ValueError('empty release channel differs from tag')
        if rel.get('body') is not None and not isinstance(rel['body'], str):
            raise ValueError('invalid release notes')
        ensure_unreserved(repo, tag)
        # Restore the draft before building. Keep any authored notes intact;
        # preflight will add verified APK metadata once the build exists.
        update_empty_release(repo, tag, rel, draft=True)
        print(json.dumps({'published': False}))
        return
    item = asset(rel, expected_name)
    validate_asset(item)
    dest = Path(dest).resolve()
    if not dest.parent.is_dir():
        raise ValueError('recovery destination directory does not exist')
    # Use the GitHub asset API with its octet-stream accept header. Write to a
    # temporary file until both size and digest match; never expose a partial APK.
    with tempfile.NamedTemporaryFile(dir=dest.parent, prefix='.recovered-apk-', delete=False) as f:
        temp = Path(f.name)
        try:
            result = subprocess.run(['gh', 'api', '-H', 'Accept: application/octet-stream',
                                     f'repos/{repo}/releases/assets/{item["id"]}'], stdout=f,
                                    stderr=subprocess.PIPE, check=False)
            f.flush()
            if result.returncode:
                raise ValueError('unable to download published APK: ' + result.stderr.decode(errors='replace').strip())
            if temp.stat().st_size != item['size'] or sha(temp) != item['digest']:
                raise ValueError('downloaded APK does not match GitHub asset size and SHA256')
            os.replace(temp, dest)
        finally:
            temp.unlink(missing_ok=True)
    print(json.dumps({'published': True}))


NOTES_MARKER = '\n\n<!-- moonlight-vplus:release-artifact -->\n'
DOWNLOAD_HEADING = '\n### 📦 下载\n'


def contains_artifact_metadata(body):
    # Do not append a second checksum/download section to authored notes.
    # Match all Markdown heading levels and common checksum spellings.
    return bool(re.search(
        r'(?im)^[ \t]{0,3}#{1,6}[ \t]+(?:sha[- \t]?256\b|checksums?\b|(?:📦[ \t]*)?(?:下载|downloads?\b))',
        body))


def draft_notes(body, generated, has_assets):
    if body == generated:
        return generated
    # Preserve authored notes, but never silently replace a checksum or the
    # metadata of an existing APK. The generated footer is tied to this build.
    _, sep, footer = generated.rpartition(DOWNLOAD_HEADING)
    if not isinstance(body, str) or not sep or '\n### SHA256\n' not in footer:
        raise ValueError('draft release notes differ; review and resolve before retrying')
    metadata = NOTES_MARKER + sep[1:] + footer
    if NOTES_MARKER in body:
        prefix, _, _ = body.partition(NOTES_MARKER)
        if (body.count(NOTES_MARKER) == 1 and body.endswith(metadata)
                and not contains_artifact_metadata(prefix)):
            return body
        raise ValueError('draft APK metadata differs; review and resolve before retrying')
    if has_assets or contains_artifact_metadata(body):
        raise ValueError('draft release notes differ; review and resolve before retrying')
    return body + metadata


def check_draft(repo, tag, apk, notes, prerelease, require_asset):
    expected_name = apk_name(tag)
    apk = Path(apk)
    if apk.name != expected_name or not apk.is_file() or apk.stat().st_size == 0:
        raise ValueError(f'expected a nonempty APK named {expected_name}')
    rel = releases(repo, tag)
    if rel is None:
        if require_asset:
            raise ValueError('draft release was not created')
        print(json.dumps({'needs_upload': True}))
        return
    if not rel['draft']:
        raise ValueError('release is already published; refusing to modify it')
    if rel.get('prerelease') is not prerelease:
        raise ValueError('draft release channel differs')
    notes = Path(notes)
    expected_notes = notes.read_bytes().decode('utf-8')
    assets = rel.get('assets')
    if not isinstance(assets, list):
        raise ValueError('release assets missing from API response')
    if any(not isinstance(item, dict) or item.get('name') != expected_name for item in assets):
        raise ValueError('draft contains unexpected attachments; remove them before publishing')
    item = asset(rel, expected_name)
    if not require_asset:
        body = rel.get('body')
        selected_notes = (draft_notes(body, expected_notes, bool(assets))
                          if body else expected_notes)
        if assets == []:
            changes = {}
            if body != selected_notes:
                changes['body'] = selected_notes
            if not rel.get('name'):
                changes['name'] = f'Moonlight V+ {tag[1:]}'
            if changes:
                rel = update_empty_release(repo, tag, rel, **changes)
        if rel.get('body') != selected_notes:
            raise ValueError('draft release notes differ; review and resolve before retrying')
        if selected_notes != expected_notes:
            notes.write_bytes(selected_notes.encode('utf-8'))
        expected_notes = selected_notes
    if rel.get('body') != expected_notes:
        raise ValueError('draft release notes differ; review and resolve before retrying')
    if item is None:
        if require_asset:
            raise ValueError('draft APK is missing')
        print(json.dumps({'needs_upload': True}))
        return
    validate_asset(item, sha(apk), apk.stat().st_size)
    print(json.dumps({'needs_upload': False}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    recovery = commands.add_parser('recover')
    recovery.add_argument('tag')
    recovery.add_argument('dest')
    for command in ('preflight', 'verify-draft'):
        draft = commands.add_parser(command)
        draft.add_argument('tag')
        draft.add_argument('apk')
        draft.add_argument('notes')
        draft.add_argument('channel', choices=('stable', 'prerelease'))
    args = parser.parse_args()
    repo = os.environ.get('GITHUB_REPOSITORY', '')
    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repo):
        raise ValueError('GITHUB_REPOSITORY must be owner/repository')
    if args.command == 'recover':
        recover(repo, args.tag, args.dest)
    else:
        check_draft(repo, args.tag, args.apk, args.notes, args.channel == 'prerelease',
                    require_asset=args.command == 'verify-draft')


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        print(f'ERROR: {error}', file=sys.stderr)
        sys.exit(1)
