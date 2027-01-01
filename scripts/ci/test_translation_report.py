import unittest

from translation_report import collect, needs_translation, summarize


class TranslationReportTest(unittest.TestCase):
    def test_shared_labels_and_wordplay_are_not_missing_copy(self):
        self.assertFalse(needs_translation("addpc_page_title", "new DianLao ()"))
        self.assertFalse(needs_translation("resolution_1080p", "1080p"))
        self.assertFalse(needs_translation("summary", "%1$s · %2$s"))
        self.assertTrue(needs_translation("bandwidth", "Measured %1$d Mbps"))

    def test_changed_sources_use_effective_translations_across_xml_files(self):
        def catalog(text, german):
            return collect([
                ("app/src/main/res/values/options.xml",
                 f'<resources><string name="choice">{text}</string>'
                 '<string name="protocol" translatable="false">USB</string></resources>'),
                ("app/src/main/res/values-pt/strings.xml",
                 '<resources><string name="choice">Opção</string></resources>'),
                ("app/src/main/res/values-pt-rBR/strings.xml", "<resources/>"),
                ("app/src/main/res/values-de/strings.xml", "<resources/>"),
                ("app/src/main/res/values-de/options.xml",
                 f'<resources><string name="choice">{german}</string></resources>'),
                ("app/src/main/res/values-fr/strings.xml", "<resources/>"),
                ("app/src/nonRoot/res/values/strings.xml",
                 '<resources><string name="choice">Non-root choice</string></resources>'),
            ])

        old, _ = catalog("Choose", "Wählen")
        new, locales = catalog("Choose a player", "Spieler auswählen")
        gaps, review, backlog = summarize(old, new, locales)
        self.assertEqual(gaps, {("main", "choice"): ["fr"]})
        self.assertEqual(review, {("main", "choice"): ["pt", "pt-rBR"]})
        self.assertEqual(backlog, dict.fromkeys(locales, 1))

    def test_shared_labels_with_local_overrides_still_get_reviewed(self):
        key = "controller_diag_group_direction"
        old = {("main", None): {key: "D-pad"}, ("main", "zh"): {key: "方向键"}}
        new = {**old, ("main", None): {key: "Directional pad"}}
        gaps, review, _ = summarize(old, new, ["zh-rCN", "de"])
        self.assertFalse(gaps)
        self.assertEqual(review, {("main", key): ["zh-rCN"]})


if __name__ == "__main__":
    unittest.main()
