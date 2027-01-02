"""Offline checks for Android translation snapshots."""
import re
import xml.etree.ElementTree as ET
from collections import Counter, defaultdict
from pathlib import Path

WORDPLAY = set("""
addpc_page_title addpc_page_subtitle addpc_address_label title_add_pc
game_menu_title settings_crown_info_tooltip perf_hud_mood_full_moon
toast_save_failed feature_guide_step feature_guide_crown_body
pcview_guide_host_title pcview_guide_scene_body sponsor_github_title
sponsor_github_summary sponsor_wechat_title sponsor_wechat_summary
""".split())
SHARED = set("""
easytier_secure_mode_help_button
perf_moon_date_format custom_resolution_pixels_format jitter_chart_fps
network_quality_card_summary perf_hud_drain_per_hour settings_search_match_separator
game_menu_card_list_separator game_menu_crown_function_title category_crown_features
game_menu_crown_function hdr_mode_hdr10 hdr_mode_hlg audio_codec_ac3
audio_codec_eac3 audio_codec_pcm game_menu_ok dialog_button_ok
controller_diag_group_direction start_wheel_item_win perf_hud_label_one_percent_low
perf_fps perf_rx_fps perf_rd_fps perf_fg_fps iperf_output_retr
keyboard_tab_main_short keyboard_tab_nav_short keyboard_tab_num_short osc_layout_names
esc_menu_key_names appview_display_selection_default
""".split())

# Persisted data keys and released aliases from PerformanceTemplateTokens.kt.
PERF = {
    "perf_decoder": ("Decoder", "解码器", "解碼器"),
    "perf_hdr_format": ("HDR Format", "HDR 格式"),
    "perf_resolution": ("Resolution", "分辨率", "解析度"),
    "perf_fps": ("FPS", "帧率", "幀率"),
    "perf_rx_fps": ("Rx",), "perf_rd_fps": ("Rd",), "perf_fg_fps": ("FG",),
    "perf_frame_loss": ("Frame Loss", "Drop Rate", "丢帧率", "丟幀率"),
    "perf_network_rtt": ("Network RTT", "Net Latency", "网络延时", "網路延時"),
    "perf_host_latency": ("Host Latency", "主机延时", "主機延時"),
    "perf_decode_time": ("Decode Time", "解码时间", "解碼時間"),
    "perf_bandwidth": ("Bandwidth", "带宽", "頻寬"),
    "perf_render_latency": ("Render Latency", "渲染延迟", "渲染延遲"),
}
ALIASES = {f"##{alias}##": f"##{canonical}##"
           for canonical, *aliases in PERF.values() for alias in aliases}
FORMAT = re.compile(
    r"%(?:(\d+\$)?([-#+0,(< ]*)\d*(?:\.\d+)?([tT][a-zA-Z]|[bBhHsScCdoxXeEfgGaAn])|(%))"
)
TEMPLATE = re.compile(r"##[^#]+##|HH:MM:SS")
FIXED = re.compile(
    r"(?<![a-zA-Z])(?:Moonlight(?: V\+| PC| macOS Enhanced)?|Foundation Sunshine|"
    r"Sunshine(?: Base)?|Crown|EasyTier|VoidLink|ZakoVDD|new DianLao \(\))(?![a-zA-Z])"
)
LABEL = re.compile(
    r"[\d%+.,· \-]*|\d+(?:p|K)|Mbps|kbps|ms|s|nits|pixels|frames|FPS|x|Hz|dB|[KM]B/s|"
    r"HDR(?:10\+?)?|SDR|HLG|PQ|Dolby Vision|H\.26[45]|HEVC|AV1|P010|EDID|VRR|"
    r"Android(?: TV)?|iOS|HarmonyOS NEXT|Windows|Linux|macOS|GeForce Experience|GFE|"
    r"NVIDIA SHIELD Android TV|root|PCM|Opus|AC3|E-AC3|Atmos|PC|USB(?:/IP)?|IPv[46]|MAC|HTTPS?|TCP|UDP|NAT|VPN|"
    r"QR|PIN|VID/PID|Rx|Rd|FG|RTT|VDD|ABR|AEC|AGC|NS|KEYCODE_\w+|BUTTON_\w+|0x[\da-fA-F]+|"
    r"(?:[A-Z]|F\d+)(?:-(?:[A-Z]|F\d+))+"
)


def format_tokens(text):
    for match in FORMAT.finditer(text):
        index, flags, kind, percent = match.groups()
        if flags and " " in flags:
            # Space is a numeric sign flag. Avoid consuming prose like "20% of" or "50% faster".
            if kind not in "deEfgGaA":
                continue
            if (match.start() and text[match.start() - 1].isdigit()
                    and text[match.end():match.end() + 1].isalpha()):
                continue
        yield match


def required(name, values):
    if name in WORDPLAY or name in SHARED or re.fullmatch(
        r"crown_key_(mouse_\w+|scroll_\w+|start|guide|back)_short", name
    ):
        return False
    for value in values:
        start = 0
        parts = []
        for match in format_tokens(value):
            parts.append(value[start:match.start()])
            start = match.end()
        label = ("".join(parts) + value[start:]).strip()
        if not (LABEL.fullmatch(label) or FIXED.fullmatch(label) or TEMPLATE.search(label)
                or label.startswith("@string/")):
            return True
    return False


def resource_folder(name):
    if name != "values-car":
        return re.fullmatch(r"values(?:-([a-z]{2,3}(?:-r[A-Z]{2})?))?", name)


def read(root, report):
    catalog = defaultdict(dict)
    locales = set()
    for variant in ("main", "nonRoot", "root"):
        res = root / "app" / "src" / variant / "res"
        for folder in sorted(res.glob("values*")):
            match = resource_folder(folder.name)
            if not match or not folder.is_dir():
                continue
            locale = match[1] or "default"
            if variant == "main" and match[1]:
                locales.add(locale)
            for path in sorted(folder.glob("*.xml")):
                try:
                    xml = ET.parse(path).getroot()
                except ET.ParseError as exc:
                    raise ValueError(f"{path}: {exc}") from exc
                if xml.tag != "resources":
                    raise ValueError(f"Expected <resources> in {path}")
                for node in xml:
                    if node.tag not in ("string", "string-array"):
                        continue
                    name = node.get("name")
                    if not name:
                        raise ValueError(f"Unnamed resource in {path}")
                    kind = "string" if node.tag == "string" else "array"
                    key = f"{variant}/{kind}/{name}"
                    items = [node] if kind == "string" else node.findall("item")
                    values = tuple("".join(item.itertext()).strip() for item in items)
                    if locale in catalog[key]:
                        report("duplicate", key, locale)
                    catalog[key][locale] = (values, node.get("translatable") != "false",
                                            node.get("formatted") != "false")
    # values-zh is a partial shared overlay for the two Chinese regions.
    if any(loc.startswith("zh-r") for loc in locales):
        locales.discard("zh")
    if not locales or not any("default" in entries and any(entries["default"][0])
                              for entries in catalog.values()):
        raise ValueError(f"Missing default resources or locales in {root}")
    return catalog, sorted(locales)


def effective(entries, locale):
    entry = entries.get(locale) or entries.get(locale.split("-")[0])
    return entry[0] if entry else None


def resolve(catalog, variant, locale, text):
    """Follow local string references without changing the raw fallback policy."""
    seen = set()
    while match := re.fullmatch(r"@string/([\w.]+)", text):
        if text in seen:
            raise ValueError(f"Cyclic string reference in {variant}/{locale}: {text}")
        seen.add(text)
        suffix = f"/string/{match[1]}"
        main = catalog.get("main" + suffix, {})
        overlay = catalog.get(variant + suffix, {})
        for language in (locale, locale.split("-")[0], "default"):
            entry = overlay.get(language) or main.get(language)
            if entry:
                text = entry[0][0]
                break
        else:
            raise ValueError(f"Unresolved string reference in {variant}/{locale}: {text}")
    return text


def formats(text):
    # Explicit arguments can move. Implicit ones consume arguments in order.
    tokens = Counter()
    implicit = []
    previous = None
    for match in format_tokens(text):
        index, flags, kind, percent = match.groups()
        if percent or kind == "n":
            tokens[None, percent or kind] += 1
            continue
        # Java's relative flag takes precedence over an explicit argument index.
        if "<" in flags:
            index = previous or "invalid"
        elif not index:
            implicit.append(kind)
            index = f"{len(implicit)}$"
        tokens[index, kind] += 1
        previous = index
    return tokens, implicit


def differences(source, target, formatted, chinese):
    if formatted and formats(source) != formats(target):
        yield "format"
    def placeholders(text):
        return Counter(ALIASES.get(t, t) if chinese else t for t in TEMPLATE.findall(text))

    if placeholders(source) != placeholders(target):
        yield "template"
    if source != "DELETE" and "DELETE" in source and not re.search(r"(?<![A-Za-z])DELETE(?![A-Za-z])", target):
        yield "identifier"
    if chinese:
        target = target.replace("王冠", "Crown")
    # Prose can omit a subject. Only flag unambiguous names or spelling changes.
    if FIXED.fullmatch(source) and source not in target:
        yield "fixed"
    elif any(term not in target and term.casefold() in target.casefold()
             for term in FIXED.findall(source)):
        yield "fixed"


def compare_translation(catalog, variant, locale, source, values, formatted):
    if len(values) != len(source):
        yield "array"
        return
    chinese = locale.startswith("zh")
    for original, translated in zip(source, values):
        a = resolve(catalog, variant, "default", original)
        b = resolve(catalog, variant, locale, translated)
        yield from differences(a, b, formatted, chinese)


def scan(current: Path, previous: Path | None = None,
         pending: dict[str, list[str]] | None = None) -> tuple[dict[tuple[str, str], list[str]], int]:
    findings = defaultdict(set)

    def report(issue, key, locale):
        findings[issue, key].add(locale)

    catalog, locales = read(current, report)
    old = read(previous, lambda *_: None)[0] if previous is not None else {}
    for key, entries in catalog.items():
        if "default" not in entries:
            continue
        variant, kind, name = key.split("/")
        if name in WORDPLAY:
            continue
        source, translatable, formatted = entries["default"]
        before = old.get(key, {})
        original = effective(before, "default")
        tokens = PERF.get(name) if kind == "string" else None
        stored = kind == "array" and name.endswith("_values")
        for locale, (values, _, _) in entries.items():
            if tokens:
                # Only the released Simplified Chinese overlay is intentional.
                if (locale == "default" and values != tokens[:1]) or (
                    locale != "default" and (locale != "zh-rCN" or values[0] not in tokens)
                ):
                    report("identifier", key, locale)
            elif not translatable or stored:
                if locale != "default" and (not translatable or values != source):
                    report("identifier", key, locale)
            elif not values or not all(values):
                if source == ("",) and name.startswith(("suffix_", "prefix_")):
                    continue
                report("blank", key, locale)
            elif locale != "default" and not name.startswith("settings_search_alias_"):
                for issue in compare_translation(catalog, variant, locale, source, values, formatted):
                    report(issue, key, locale)

        if tokens or stored or not translatable or not source or not all(source):
            continue
        needed = required(name, source)
        changed = needed and original is not None and original != source
        waiting = (pending or {}).get(key, ())
        for locale in locales:
            target = effective(entries, locale)
            if target is None:
                if needed:
                    report("missing", key, locale)
            elif target and all(target) and (changed or locale in waiting):
                if previous is None or effective(before, locale) == target:
                    report("review", key, locale)
    return {k: sorted(v) for k, v in findings.items()}, len(locales)
