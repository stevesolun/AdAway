import sys
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_connected_results as check


class ConnectedResultsTests(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.tests = [
            ("org.adaway.helper.NotificationHelperChannelInstrumentedTest",
             "blockedChannelSuppressesAlertsWhileAppNotificationsAreEnabled"),
            ("org.adaway.helper.NotificationHelperChannelInstrumentedTest",
             "channelResetStopsPreparedForegroundVpnBeforeDeletion"),
        ]
        self.tests.extend((name, "testMethod") for name in check.COMPAT_CLASSES
                          if name != self.tests[0][0])
        self.compat = self.tests.copy()
        self.tests.extend(("org.adaway.OtherTest", f"test{i}") for i in range(8))
        self.shards = [self.tests[i::4] for i in range(4)]
        for index, tests in enumerate(self.shards):
            self.write_report(index, tests)
        self.write_report("compat", self.compat)
        self.log = self.lane(0) / "discovery.txt"
        self.write_discovery(self.tests)
        floor = patch.object(check, "MIN_TESTS", len(self.tests))
        floor.start()
        self.addCleanup(floor.stop)

    def lane(self, name):
        return self.root / f"connected-evidence-{name}"

    def write_discovery(self, tests):
        with self.log.open("w", encoding="utf-8") as log:
            for name, method in tests:
                print(f"INSTRUMENTATION_STATUS: class={name}", file=log)
                print(f"INSTRUMENTATION_STATUS: numtests={len(tests)}", file=log)
                print(f"INSTRUMENTATION_STATUS: test={method}", file=log)
                print("INSTRUMENTATION_STATUS_CODE: 1", file=log)
                print("INSTRUMENTATION_STATUS_CODE: 0", file=log)
            print("INSTRUMENTATION_CODE: -1", file=log)

    def write_report(self, lane, tests, skipped=0, failure=False):
        folder = self.lane(lane)
        folder.mkdir(exist_ok=True)
        root = ET.Element("testsuites", tests=str(len(tests)), failures="0",
                          errors="0", skipped=str(skipped))
        suite = ET.SubElement(root, "testsuite")
        for index, (name, method) in enumerate(tests):
            case = ET.SubElement(suite, "testcase", classname=name, name=method)
            if index < skipped:
                ET.SubElement(case, "skipped")
            if failure:
                ET.SubElement(case, "failure")
        ET.ElementTree(root).write(folder / "TEST-device.xml")

    def test_full_partition_with_conditional_skips(self):
        self.write_report(0, self.shards[0], skipped=1)
        self.write_report("compat", self.compat, skipped=2)
        check.verify(self.root)

    def test_unexpected_skip_cannot_replace_an_allowed_skip_on_either_platform(self):
        # The security test follows the two allowed notification assumptions.
        self.assertIn("CommandReceiverSecurity", self.tests[2][0])
        self.write_report(2, self.shards[2], skipped=1)
        with self.assertRaisesRegex(ValueError, "Android 17: unexpected skips"):
            check.verify(self.root)
        self.write_report(2, self.shards[2])
        self.write_report("compat", self.compat[2:] + self.compat[:2], skipped=1)
        with self.assertRaisesRegex(ValueError, "Android 14: unexpected skips"):
            check.verify(self.root)

    def test_missing_device_and_empty_report(self):
        (self.lane(3) / "TEST-device.xml").unlink()
        with self.assertRaisesRegex(ValueError, "exactly one"):
            check.verify(self.root)
        self.lane(3).rmdir()
        with self.assertRaisesRegex(ValueError, "Device reports"):
            check.verify(self.root)
        self.write_report(3, [])
        with self.assertRaisesRegex(ValueError, "empty"):
            check.verify(self.root)

    def test_count_preserving_overlap_and_substitution(self):
        for replacement, reason in [(self.shards[0][0], "Overlapping"),
                                    (self.shards[1][0], "duplicate"),
                                    (("Wrong", "test"), "unexpected")]:
            with self.subTest(replacement=replacement):
                self.write_report(1, self.shards[1][:-1] + [replacement])
                with self.assertRaisesRegex(ValueError, reason):
                    check.verify(self.root)

    def test_incomplete_duplicate_and_unfinished_discovery(self):
        self.write_discovery(self.tests[:-1])
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            check.verify(self.root)
        self.write_discovery(self.tests + self.tests[:1])
        with self.assertRaisesRegex(ValueError, "duplicate"):
            check.verify(self.root)
        self.log.write_text("INSTRUMENTATION_FAILED: crashed\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Unfinished"):
            check.verify(self.root)

    def test_omitted_compatibility_class_or_method(self):
        self.write_report("compat", self.compat[:-1])
        with self.assertRaisesRegex(ValueError, "Compatibility classes"):
            check.verify(self.root)
        self.write_report("compat", self.compat[:-1] + [(self.compat[-1][0], "wrongMethod")])
        with self.assertRaisesRegex(ValueError, "Android 14"):
            check.verify(self.root)

    def test_hidden_failure_and_skip_regression(self):
        self.write_report(2, self.shards[2], failure=True)
        with self.assertRaisesRegex(ValueError, "failing"):
            check.verify(self.root)
        self.write_report(2, self.shards[2])
        self.write_report(0, self.shards[0], skipped=1)
        with patch.object(check, "MAX_SKIPS", 0), self.assertRaisesRegex(ValueError, "skip count"):
            check.verify(self.root)
        self.write_report("compat", self.compat, skipped=2)
        with patch.object(check, "MAX_COMPAT_SKIPS", 1), self.assertRaisesRegex(ValueError, "skip count"):
            check.verify(self.root)


if __name__ == "__main__":
    unittest.main()
