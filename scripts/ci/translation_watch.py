"""Daily translation audit. Only a scheduled run may publish to GitHub Issues."""

import argparse
import base64
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import zlib

from translation_scan import resource_folder, scan


TITLE = "[Bug]: Android 多语言资源巡检"
BEGIN = "<!-- moonlight-vplus:translation-watch:v1 -->"
END = "<!-- /moonlight-vplus:translation-watch -->"
STATE = re.compile(r"<!-- translation-state ([0-9a-f]{64}) ([A-Za-z0-9+/=]+) -->")
KINDS = {
    "duplicate": "重复定义", "format": "格式参数", "template": "模板标记",
    "identifier": "固定标识", "blank": "空白文案", "array": "选项数量",
    "fixed": "固定名称待核对", "review": "原文变更待复核", "missing": "缺少翻译",
}


def inputs(root):
    """Compare Git object IDs without opening or parsing resource files."""
    listing = subprocess.check_output(["git", "ls-tree", "-r", "-z", "HEAD"], cwd=root)
    files = {}
    for entry in listing.split(b"\0"):
        if not entry:
            continue
        obj, name = entry.split(b"\t", 1)
        path = name.decode("utf-8", "surrogateescape")
        resource = re.fullmatch(r"app/src/(?:main|nonRoot|root)/res/(values[^/]*)/[^/]+\.xml", path)
        if ((resource and resource_folder(resource[1]))
                or path in {"scripts/ci/translation_scan.py", "scripts/ci/translation_watch.py",
                            ".github/workflows/translation-watch.yml", "docs/localization-guidelines.md"}):
            files[path] = obj
    if not files:
        raise ValueError("Cannot identify translation inputs")
    return files


def api(endpoint, *, method=None, data=None):
    args = ["gh", "api", "repos/" + os.environ["GITHUB_REPOSITORY"] + "/issues" + endpoint]
    if method is None:
        args += ["--paginate", "--slurp"]
    else:
        args += ["--method", method, "--input", "-"]
    payload = json.dumps(data).encode() if data is not None else None
    return json.loads(subprocess.check_output(args, input=payload))


def tracker(pages):
    if not isinstance(pages, list) or not pages or not all(isinstance(page, list) for page in pages):
        raise ValueError("Invalid issue listing; refusing to create a tracking issue")
    matches = []
    for page in pages:
        for issue in page:
            if "pull_request" in issue or issue["user"]["login"] != "github-actions[bot]":
                continue
            body = issue["body"] or ""
            if issue["title"] != TITLE and not any(
                marker in body for marker in (BEGIN, END, "<!-- translation-state")
            ):
                continue
            if body.count(BEGIN) != 1 or body.count(END) != 1:
                raise ValueError("Missing or ambiguous tracking markers; refusing to overwrite the issue")
            region = body.split(BEGIN, 1)[1].split(END, 1)[0]
            match = STATE.search(region)
            if not match or region.count("<!-- translation-state") != 1 or END not in body.split(BEGIN, 1)[1]:
                raise ValueError("Invalid tracking issue state")
            decoder = zlib.decompressobj()
            raw = decoder.decompress(base64.b64decode(match[2], validate=True), 8_000_000)
            if not decoder.eof or decoder.unused_data:
                raise ValueError("Incomplete, oversized or trailing review state")
            pending = json.loads(raw)
            if not isinstance(pending, dict) or not all(
                isinstance(v, list) and all(isinstance(s, str) for s in v) for v in pending.values()
            ):
                raise ValueError("Invalid review state")
            if "- [x] 已核对本批原文变更" in region.lower():
                pending = {}
            matches.append((issue, match[1], pending))
    if len(matches) > 1:
        raise ValueError("Multiple translation tracking issues; resolve duplicates before retrying")
    return matches[0] if matches else (None, None, {})


def rows_for(findings):
    priority = {kind: i for i, kind in enumerate(KINDS)}
    return [
        {"kind": kind, "resource": key, "locales": sorted(languages)}
        for (kind, key), languages in sorted(
            findings.items(), key=lambda pair: (priority[pair[0][0]], pair[0][1])
        )
    ]


def render(rows, count, digest, run_url):
    # Keep outstanding source reviews across unrelated edits without storing any UI text.
    pending = {r["resource"]: r["locales"] for r in rows if r["kind"] == "review"}
    encoded = base64.b64encode(zlib.compress(json.dumps(pending).encode())).decode()
    state = f"<!-- translation-state {digest} {encoded} -->"
    lines = [BEGIN, state, "", f"扫描了 {count} 个语言版本。 [查看本次记录]({run_url})", ""]
    if not rows:
        return "\n".join(lines + ["本次检查未发现待处理项，自动关闭。", END])

    counts = Counter(r["kind"] for r in rows)
    lines += ["按资源键统计，同一键的受影响语言合并显示。", ""]
    lines.extend(f"- {KINDS[k]}：{counts[k]}" for k in KINDS if counts[k])
    if pending:
        lines += ["", "- [ ] 已核对本批原文变更（下一次资源或规则变化时生效）"]
    lines += [
        "", "原文变更和固定名称差异需要人工核对。请保留单位、按键名和项目梗。",
        "完整清单见工作流附件 translation-report。手动运行可重新生成预览。",
        "问题清零后自动关闭。讨论请留在评论区，巡检不会追加评论。",
        "", "| 分类 | 资源 | 语言 |", "| --- | --- | --- |",
    ]
    budget = 62000 - len("\n".join(lines))
    for i, row in enumerate(rows):
        key = row["resource"]
        if not re.fullmatch(r"[a-zA-Z0-9_./-]+", key):
            raise ValueError("Invalid resource identifier")
        line = f"| {KINDS[row['kind']]} | `{key}` | {', '.join(row['locales'])} |"
        if i == 80 or len(line) + 1 > budget:
            lines += ["", f"另有 {len(rows) - i} 项，请查看完整清单。"]
            break
        lines.append(line)
        budget -= len(line) + 1
    return "\n".join(lines + [END])


def plan(issue, previous_digest, rows, count, run_url):
    digest = hashlib.sha256(json.dumps(rows, sort_keys=True).encode()).hexdigest()
    if not issue and not rows:
        return None
    if issue and digest == previous_digest and (rows or issue["state"] == "closed"):
        return None
    block = render(rows, count, digest, run_url)
    if not issue:
        change = ("", "POST", {"title": TITLE, "body": block})
    else:
        before = issue["body"].split(BEGIN, 1)[0]
        after = issue["body"].split(END, 1)[1]
        data = {"body": before + block + after}
        if not rows:
            data.update(state="closed", state_reason="completed")
        elif issue["state"] == "closed":
            data.update(state="open", state_reason="reopened")
        change = (f"/{issue['number']}", "PATCH", data)
    if len(change[2]["body"]) > 65536:
        raise ValueError("Tracking issue too large; preserving previous issue")
    return change


def log(message):
    print(message)
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            print(message, file=summary)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--previous", type=Path)
    parser.add_argument("--publish", action="store_true")
    parser.add_argument("--report", type=Path, default=Path("translation-report.json"))
    args = parser.parse_args()
    issue, previous_digest, pending = None, None, {}
    if args.publish:
        if os.environ.get("GITHUB_EVENT_NAME") != "schedule":
            parser.error("Publication requires a scheduled run")
        if args.previous and inputs(args.previous) == inputs(args.root):
            log("翻译资源和检查规则未变化，跳过扫描。")
            return
        issue, previous_digest, pending = tracker(
            api("?state=all&creator=github-actions%5Bbot%5D&per_page=100")
        )
    findings, count = scan(args.root, args.previous, pending)
    rows = rows_for(findings)
    report = {"locale_count": count, "findings": rows}
    args.report.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    log(f"检查 {count} 个语言版本，发现 {len(rows)} 项。")
    for kind, total in Counter(r["kind"] for r in rows).items():
        log(f"- {KINDS[kind]}：{total}")
    if not args.publish:
        log("仅预览，未修改 Issue。")
        return
    url = "{GITHUB_SERVER_URL}/{GITHUB_REPOSITORY}/actions/runs/{GITHUB_RUN_ID}".format(**os.environ)
    change = plan(issue, previous_digest, rows, count, url)
    if change:
        endpoint, method, data = change
        result = api(endpoint, method=method, data=data)
        log(f"已同步跟踪单 #{result['number']}。")
    else:
        log("无需创建或更新跟踪单。")


if __name__ == "__main__":
    main()
