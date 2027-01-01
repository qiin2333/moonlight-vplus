import tempfile
import unittest
from pathlib import Path

if __package__:
    from .translation_scan import scan
else:
    from translation_scan import scan


def strings(**items):
    return "".join(f'<string name="{k}">{v}</string>' for k, v in items.items())


def array(name, *items):
    body = "".join(f"<item>{item}</item>" for item in items)
    return f'<string-array name="{name}">{body}</string-array>'


class ScanTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.now = Path(temp.name) / "now"
        self.old = Path(temp.name) / "old"

    def put(self, locale, body, variant="main", file="strings.xml", root=None):
        folder = "values" + ("-" + locale if locale else "")
        path = (root or self.now) / "app/src" / variant / "res" / folder / file
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f"<resources>{body}</resources>", encoding="utf-8")

    def test_discovery_and_fallback(self):
        self.put("", strings(x="Home"))
        self.put("pt", strings(x="Casa"))
        self.put("pt-rBR", "")
        self.put("zh", strings(x="主页"), file="common.xml")
        self.put("zh-rCN", "")
        self.put("zh-rTW", strings(x=" "))
        self.put("eo", "", file="extra.xml")
        for other in ("night", "land", "v31", "car"):
            self.put(other, "")
        self.put("", strings(y="Help"), "nonRoot")
        self.put("pt", strings(y="Ajuda"), "nonRoot")
        self.put("", strings(z="Menu"), "root")
        self.assertEqual(scan(self.now), ({
            ("missing", "main/string/x"): ["eo"],
            ("blank", "main/string/x"): ["zh-rTW"],
            ("missing", "nonRoot/string/y"): ["eo", "zh-rCN", "zh-rTW"],
            ("missing", "root/string/z"): ["eo", "pt", "pt-rBR", "zh-rCN", "zh-rTW"],
        }, 5))

    def test_merge_duplicate_and_untranslatable(self):
        for locale in ("", "de"):
            self.put(locale, strings(a="Hello", b="World"))
            self.put(locale, strings(a="Hello") +
                     '<string name="id" translatable="false">abc</string>', file="more.xml")
        self.assertEqual(scan(self.now)[0], {
            ("duplicate", "main/string/a"): ["de", "default"],
            ("identifier", "main/string/id"): ["de"],
        })

    def test_formats(self):
        self.put("", strings(a="%1$s %2$.2f%%", b="%s %d", c="%1$d", d="%1$s",
                             e="%d%%", f="%1$s %1$s", g="20% of all", h="%1$.1f MP",
                             i="<b>%s</b> &amp; %%s", j="%%%d") +
                 '<string name="percent" formatted="false">50%faster</string>')
        self.put("de", strings(a="%2$.2f%% %1$s", b="%d %s", c="%d", d="%1$d",
                               e="%d%", f="%1$s", g="20% von allen", h="%1$.0f 万像素",
                               i="%s %%s", j="%%%s", percent="50%"))
        self.assertEqual(scan(self.now)[0], {
            ("format", "main/string/" + k): ["de"] for k in "bcdefj"
        })

    def test_space_flag_and_literal_percentages(self):
        self.put("", strings(a="Value: % d", b="%1$ 8.2f", c="% 05d", d="% 6.1E",
                             e="20% of all", f="50% faster", g="10% discount",
                             h="%1$ d %2$ f", i="100% sure"))
        self.put("eo", strings(a="Valoro", b="Valoro", c="Valoro", d="Valoro",
                               e="20%", f="50%", g="10%", h="%2$f %1$d", i="100%"))
        self.assertEqual(scan(self.now)[0], {
            ("format", "main/string/" + k): ["eo"] for k in "abcd"
        })

    def test_reference_formats(self):
        self.put("", strings(number="Count: %1$d", text="Text: %1$s", alias="@string/number"))
        self.put("eo", strings(number="Nombro: %1$d", text="Teksto: %1$s", alias="Nombro: %1$d"))
        self.assertEqual(scan(self.now)[0], {})
        self.put("eo", strings(number="Nombro: %1$d", text="Teksto: %1$s", alias="@string/text"))
        self.assertEqual(scan(self.now)[0], {("format", "main/string/alias"): ["eo"]})

    def test_array_reference_fallback(self):
        self.put("", strings(value="Count: %d", other="Text: %s"))
        self.put("pt", strings(value="Número: %d", other="Texto: %s", link="@string/value"))
        self.put("pt-rBR", "")
        self.put("", array("choices", "@string/value", "@string/other"), "nonRoot")
        self.put("pt-rBR", array("choices", "@string/link", "Texto: %s"), "nonRoot")
        self.assertNotIn(("format", "nonRoot/array/choices"), scan(self.now)[0])
        self.put("pt-rBR", strings(link="@string/other"))
        self.assertEqual(scan(self.now)[0]["format", "nonRoot/array/choices"], ["pt-rBR"])

    def test_invalid_reference_chain(self):
        self.put("", strings(label="Count: %d"))
        for reference in ("@string/label", "@string/absent"):
            self.put("eo", strings(label=reference))
            with self.assertRaises(ValueError):
                scan(self.now)

    def test_relative_format_arguments(self):
        self.put("", strings(a="%1$s %2$s", b="%1$s %1$s", c="%1$s", d="%s %s"))
        self.put("eo", strings(a="%1$s %2$&lt;s", b="%1$s %&lt;s",
                               c="%1$&lt;s", d="%s %&lt;s"))
        self.assertEqual(scan(self.now)[0], {
            ("format", "main/string/" + k): ["eo"] for k in "acd"
        })

    def test_android_label(self):
        self.put("", strings(platform="Android", description="Android settings",
                             tv="Android TV", apple="iOS", desktop="Windows", os="HarmonyOS NEXT"))
        self.put("eo", "")
        self.assertEqual(scan(self.now)[0], {("missing", "main/string/description"): ["eo"]})

    def test_arrays(self):
        self.put("", array("choices", "A", "B") + array("settings_search_alias_misc", "one")
                 + array("mode_values", "auto") + array("osc_layout_names", "Xbox")
                 + array("titles", "One", "Two") + array("options", "Title"))
        self.put("eo", array("choices", "A") + array("settings_search_alias_misc", "x", "y")
                 + array("titles", "Unu", " "))
        self.assertEqual(scan(self.now)[0], {
            ("array", "main/array/choices"): ["eo"],
            ("blank", "main/array/titles"): ["eo"],
            ("missing", "main/array/options"): ["eo"],
        })

    def test_intentional_fallback(self):
        self.put("", strings(addpc_page_title="new DianLao ()", feature_guide_step="Step",
                             appview_display_selection_default="Default", unit="%1$d frames",
                             size="pixels", dialog_button_ok="OK", number="1080p",
                             easytier_secure_mode_help_button="?",
                             key="KEYCODE_A", template="Time: HH:MM:SS", hud="##FPS##"))
        self.put("fr", "")
        self.assertEqual(scan(self.now), ({}, 1))

    def test_fixed_names_and_confirmation(self):
        self.put("", strings(a="Crown", b="Moonlight V+", c="Enable EasyTier",
                             d="Type DELETE", button="DELETE", e="new DianLao ()"))
        self.put("zh-rCN", strings(a="王冠", b="月光", c="启用 Easytier",
                                  d="输入删除", button="删除", e="new DianLao()"))
        self.assertEqual(scan(self.now)[0], {
            ("fixed", "main/string/b"): ["zh-rCN"],
            ("fixed", "main/string/c"): ["zh-rCN"],
            ("identifier", "main/string/d"): ["zh-rCN"],
            ("fixed", "main/string/e"): ["zh-rCN"],
        })

    def test_templates(self):
        self.put("", strings(a="##FPS## HH:MM:SS", b="##Drop Rate## ##Net Latency##",
                             c="##FPS## ##FPS##", d="##Bandwidth##"))
        self.put("zh-rCN", strings(a="##FPS##", b="##网络延时## ##丢帧率##",
                                  c="##FPS##", d="##速度##"))
        self.assertEqual(scan(self.now)[0], {
            ("template", "main/string/" + k): ["zh-rCN"] for k in "acd"
        })

    def test_persisted_keys(self):
        for root in (self.old, self.now):
            self.put("", strings(perf_decoder="Decoder", perf_frame_loss="Frame Loss",
                                 perf_host_latency="Host Latency", perf_bandwidth="Bandwidth"), root=root)
            self.put("zh-rCN", strings(perf_decoder="解码器", perf_frame_loss="丢帧率"), root=root)
            self.put("fr", "" if root == self.old else strings(perf_bandwidth="Bandwidth"), root=root)
            self.put("de", strings(perf_decoder="解码时间"), root=root)
        self.assertEqual(scan(self.now)[0], scan(self.now, self.old)[0])
        self.assertEqual(scan(self.now, self.old)[0], {
            ("identifier", "main/string/perf_decoder"): ["de"],
            ("identifier", "main/string/perf_bandwidth"): ["fr"],
        })

    def test_review_lifecycle(self):
        self.put("", strings(a="Old", b="Text", c="Gone", d="  Same ", e="Text"), root=self.old)
        self.put("", strings(a="New", b="Text", d="Same", e="Text"))
        self.put("pt", strings(a="Um", b="Dois", c="Três", d="D", e="E"), root=self.old)
        self.put("pt", strings(a=" Um ", b="Novo", d="D", e="E"))
        self.put("pt-rBR", strings(a="Outro"))
        pending = {"main/string/" + k: ["pt", "ja"] for k in "bce"}
        self.assertEqual(scan(self.now, self.old, pending)[0], {
            ("review", "main/string/a"): ["pt"],
            ("review", "main/string/e"): ["pt"],
        })
        self.assertEqual(scan(self.now, pending=pending)[0], {
            ("review", "main/string/b"): ["pt"],
            ("review", "main/string/e"): ["pt"],
        })
        self.assertEqual(scan(self.now)[0], {})

    def test_invalid_snapshots(self):
        self.put("", strings(a="Text"))
        with self.assertRaises(ValueError):
            scan(self.now)
        self.put("eo", "")
        for invalid in ("", "<color name='x'>#fff</color>", "<string>", strings(a=" ")):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                self.put("", invalid)
                scan(self.now)


if __name__ == "__main__":
    unittest.main()
