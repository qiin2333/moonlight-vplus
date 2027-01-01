"""Summarize Android UI translation gaps and source changes for PR review.

Run from the repository root with python3 scripts/ci/translation_report.py [BASE].
The report is advisory. A change in English wording may not affect every translation.
"""

from collections import defaultdict
import io
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from zipfile import ZipFile


ROOTS = ("app/src/main/res", "app/src/nonRoot/res")
RESOURCE = re.compile(r"app/src/(main|nonRoot)/res/values(?:-([a-z]{2,3}(?:-r[A-Z]{2})?))?/[^/]+\.xml")

# Language-specific jokes and wordplay intentionally fall back to the original.
WORDPLAY = {
    "addpc_page_title", "addpc_page_subtitle", "addpc_address_label", "title_add_pc",
    "game_menu_title", "settings_crown_info_tooltip", "perf_hud_mood_full_moon",
    "toast_save_failed", "feature_guide_step", "feature_guide_crown_body",
    "pcview_guide_host_title", "pcview_guide_scene_body", "sponsor_github_title",
    "sponsor_github_summary", "sponsor_wechat_title", "sponsor_wechat_summary",
}

# These labels, units and formats can have overrides but do not require one.
SHARED = {
    "perf_moon_date_format", "custom_resolution_pixels_format", "jitter_chart_fps",
    "network_quality_card_summary", "perf_hud_drain_per_hour", "settings_search_match_separator",
    "game_menu_card_list_separator", "game_menu_crown_function_title", "category_crown_features",
    "game_menu_crown_function", "hdr_mode_hdr10", "hdr_mode_hlg", "audio_codec_ac3",
    "audio_codec_eac3", "audio_codec_pcm", "game_menu_ok", "dialog_button_ok",
    "controller_diag_group_direction", "start_wheel_item_win", "perf_hud_label_one_percent_low",
    "perf_fps", "perf_rx_fps", "perf_rd_fps", "perf_fg_fps", "iperf_output_retr",
    "keyboard_tab_main_short", "keyboard_tab_nav_short", "keyboard_tab_num_short",
}


def needs_translation(key, text):
    if key in WORDPLAY or key in SHARED:
        return False
    if re.fullmatch(r"crown_key_(mouse_\w+|scroll_\w+|start|guide|back)_short", key):
        return False
    # Remove printf parameters before checking for numeric labels and separators.
    label = re.sub(r"%(?:\d+\$)?(?:\.\d+)?[bdsf%]", "", text).strip()
    return not re.fullmatch(r"[\d%+.,· \-]*|\d+(?:p|K)|Mbps|kbps|ms|nits|FPS|x", label)


def collect(files):
    catalog = defaultdict(dict)
    locales = set()
    for path, data in files:
        match = RESOURCE.fullmatch(path)
        if not match:
            continue
        variant, locale = match.groups()
        if variant == "main" and locale and path.endswith("/strings.xml"):
            locales.add(locale)
        for item in ET.fromstring(data).findall("string"):
            if item.get("translatable") != "false":
                catalog[variant, locale][item.attrib["name"]] = "".join(item.itertext()).strip()
    return catalog, sorted(locales)


def snapshot(ref):
    raw = subprocess.check_output(["git", "archive", "--format=zip", ref, "--", *ROOTS])
    with ZipFile(io.BytesIO(raw)) as archive:
        return collect((p, archive.read(p)) for p in archive.namelist() if RESOURCE.fullmatch(p))[0]


def translations(catalog, variant, locale):
    # Android can use language-only resources for a region, e.g. pt for pt-rBR.
    values = dict(catalog.get((variant, locale.split("-r")[0]), {}))
    values.update(catalog.get((variant, locale), {}))
    return values


def summarize(previous, current, locales):
    gaps, review, backlog = defaultdict(list), defaultdict(list), defaultdict(int)
    for variant in ("main", "nonRoot"):
        source = current.get((variant, None), {})
        previous_source = previous.get((variant, None), {})
        required = {k for k, v in source.items() if needs_translation(k, v)}
        changed = {k for k, v in source.items()
                   if k not in WORDPLAY and k in previous_source and previous_source[k] != v}
        for locale in locales:
            old = translations(previous, variant, locale)
            new = translations(current, variant, locale)
            for key in required | changed:
                if key in required and not new.get(key):
                    if old.get(key) or key not in previous_source or key in changed:
                        gaps[variant, key].append(locale)
                    else:
                        backlog[locale] += 1
                elif key in changed and new.get(key) and old.get(key) == new[key]:
                    review[variant, key].append(locale)
    return gaps, review, backlog


def report(base):
    current, locales = collect(
        (p.as_posix(), p.read_bytes()) for root in ROOTS for p in Path(root).glob("values*/*.xml")
    )
    gaps, review, backlog = summarize(snapshot(base), current, locales)
    print("## Android translations")
    print(f"\nChecked {len(locales)} locale variants. Counts refer to string keys, not individual translations.")
    for title, rows in (("New or changed gaps", gaps), ("Source changed, translation unchanged", review)):
        print(f"\n### {title} ({len(rows)})\n")
        for variant, key in sorted(rows):
            affected = rows[variant, key]
            names = "all locales" if len(affected) == len(locales) else ", ".join(affected)
            print(f"- `{variant}/{key}` ({names})")
    if backlog:
        print("\n<details><summary>Existing gaps by locale</summary>\n")
        for locale, count in sorted(backlog.items()):
            print(f"- {locale}: {count}")
        print("\n</details>")


if __name__ == "__main__":
    report(sys.argv[1] if len(sys.argv) > 1 else "HEAD")
