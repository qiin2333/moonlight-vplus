import base64
import os
from pathlib import Path
import unittest
from unittest.mock import patch

from translation_watch import BEGIN, STATE, TITLE, inputs, main, plan, rows_for, tracker


class WatchTest(unittest.TestCase):
    def setUp(self):
        self.rows = rows_for({("review", "main/string/title"): ["fr", "eo"]})
        endpoint, method, data = plan(None, None, self.rows, 2, "run")
        self.assertEqual((endpoint, method), ("", "POST"))
        self.issue = dict(data, number=7, state="open", user={"login": "github-actions[bot]"})

    def test_identity_and_review_state(self):
        human = dict(self.issue, user={"login": "person"})
        pr = dict(self.issue, pull_request={})
        self.assertEqual(tracker([[human, pr]]), (None, None, {}))
        issue, _, pending = tracker([[human, pr], [self.issue]])
        self.assertEqual(pending, {"main/string/title": ["eo", "fr"]})
        issue["body"] = issue["body"].replace("- [ ]", "- [x]")
        self.assertEqual(tracker([[issue]])[2], {})

    def test_ambiguous_or_damaged_issue(self):
        for pages in ([[self.issue], [self.issue]], [[dict(self.issue, body=BEGIN)]],
                      [[dict(self.issue, body="", title=TITLE)]],
                      [[dict(self.issue, body=self.issue["body"].replace("translation-state", "broken"))]]):
            with self.assertRaises(ValueError):
                tracker(pages)

    def test_incomplete_listing_and_renamed_damaged_tracker(self):
        self.assertEqual(tracker([[]]), (None, None, {}))
        broken = dict(self.issue, title="Renamed", body=self.issue["body"].replace(BEGIN, ""))
        for pages in ([], {}, [None], [[broken]]):
            with self.assertRaises(ValueError):
                tracker(pages)

    def test_trailing_state_data(self):
        body = self.issue["body"]
        encoded = STATE.search(body)[2]
        extra = base64.b64encode(base64.b64decode(encoded) + b"extra").decode()
        with self.assertRaises(ValueError):
            tracker([[dict(self.issue, body=body.replace(encoded, extra))]])

    def test_conflicting_state_records(self):
        other = rows_for({("review", "main/string/other"): ["fr"]})
        record = plan(None, None, other, 2, "run")[2]["body"].splitlines()[1]
        self.issue["body"] = self.issue["body"].replace(BEGIN, BEGIN + "\n" + record)
        with self.assertRaises(ValueError):
            tracker([[self.issue]])

    def test_idempotence_close_and_reopen(self):
        self.assertIsNone(plan(None, None, [], 2, "run"))
        issue, digest, _ = tracker([[self.issue]])
        reordered = rows_for({("review", "main/string/title"): ["eo", "fr"]})
        for state in ("open", "closed"):
            issue["state"] = state
            self.assertIsNone(plan(issue, digest, reordered, 2, "another-run"))
        issue["state"] = "open"
        issue["body"] = "notes" + issue["body"] + "more"
        endpoint, method, data = plan(issue, digest, [], 2, "run")
        self.assertEqual((endpoint, method, data["state"]), ("/7", "PATCH", "closed"))
        self.assertTrue(data["body"].startswith("notes"))
        self.assertTrue(data["body"].endswith("more"))
        issue.update(data)
        issue, digest, _ = tracker([[issue]])
        self.assertIsNone(plan(issue, digest, [], 2, "run"))
        endpoint, method, data = plan(issue, digest, self.rows, 2, "next")
        self.assertEqual((endpoint, method, data["state"]), ("/7", "PATCH", "open"))

    def test_large_update(self):
        rows = rows_for({("missing", f"main/string/key{i}"): ["fr"] for i in range(3000)})
        endpoint, method, data = plan(self.issue, "old", rows, 2, "run")
        self.assertEqual((endpoint, method), ("/7", "PATCH"))
        self.assertNotIn("state", data)
        self.assertLess(len(data["body"]), 65536)
        self.assertIn("2920", data["body"])

    def test_inputs(self):
        files = ["app/src/main/res/values-eo/text.xml", "app/src/root/res/values/strings.xml",
                 "app/src/nonRoot/res/values-zh-rTW/arrays.xml", "scripts/ci/translation_scan.py",
                 "app/src/main/res/values-night/colors.xml", "README.md"]
        listing = b"".join(b"object\t" + path.encode() + b"\0" for path in files)
        with patch("translation_watch.subprocess.check_output", return_value=listing):
            self.assertEqual(list(inputs(Path("."))), files[:4])

    @patch("sys.argv", ["watch", "--publish", "--previous", "previous"])
    @patch("sys.stderr")
    @patch("translation_watch.log")
    @patch("translation_watch.api")
    @patch("translation_watch.scan")
    def test_publication_gate(self, scan, api, log, stderr):
        with patch.dict(os.environ, GITHUB_EVENT_NAME="workflow_dispatch"), self.assertRaises(SystemExit):
            main()
        with patch.dict(os.environ, GITHUB_EVENT_NAME="schedule"), patch("translation_watch.inputs", return_value={"a": "b"}):
            main()
        scan.assert_not_called()
        api.assert_not_called()
