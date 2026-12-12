"""Exercise the PowerShell notice guard with a single CycloneDX dependency."""
import json
from pathlib import Path
import subprocess
import tempfile
import unittest


GUARD = Path(__file__).resolve().parents[1] / "check-license-boundary.ps1"


class LicenseBoundaryTest(unittest.TestCase):
    def test_coroutines_coordinate_does_not_replace_dotted_notice(self):
        component = {"group": "org.jetbrains.kotlinx", "name": "kotlinx-coroutines-core-jvm",
                     "version": "1.7.3"}
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "LICENSE.md").write_text("GNU General Public License\n", encoding="utf-8")
            sbom = root / "adaway.cdx.json"
            sbom.write_text(json.dumps({"bomFormat": "CycloneDX", "components": [component]}),
                            encoding="utf-8")

            def check_notice(notice):
                (root / "THIRD_PARTY_LICENSES.md").write_text(
                    f"Current package remains GPL-derived.\n{notice}\n", encoding="utf-8")
                return subprocess.run(
                    ["pwsh", "-NoProfile", "-NonInteractive", "-File", GUARD, "-SbomPath", sbom],
                    cwd=root, capture_output=True, text=True, timeout=20)

            coordinate = "{group}:{name}:{version}".format(**component)
            missing = check_notice(coordinate)
            self.assertEqual(1, missing.returncode, missing.stderr)
            self.assertIn("SBOM dependency missing THIRD_PARTY_LICENSES.md notice: Kotlin coroutines",
                          missing.stderr.splitlines())
            self.assertIn(coordinate, missing.stderr)

            covered = check_notice(f"{coordinate}\nkotlinx.coroutines | Apache-2.0")
            self.assertEqual(0, covered.returncode, covered.stderr)


if __name__ == "__main__":
    unittest.main()
