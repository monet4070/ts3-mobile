from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]


class CiPrivacyGatesTest(unittest.TestCase):
    def test_documentation_only_changes_cannot_skip_privacy_scan(self):
        text = (ROOT / ".github/workflows/android.yml").read_text(encoding="utf-8")
        self.assertNotIn("paths-ignore", text)
        self.assertIn("privacy:", text)
        self.assertIn("check-repository-privacy.ps1", text)
        self.assertIn("python3 -m unittest discover -s tools/tests", text)
        self.assertIn("needs: changes", text)

    def test_powershell_privacy_entrypoint_uses_tested_scanner(self):
        script = (ROOT / "tools/check-repository-privacy.ps1").read_text(encoding="utf-8")
        self.assertIn("repository_privacy.py", script)
        scanner = (ROOT / "tools/repository_privacy.py").read_text(encoding="utf-8")
        for extension in [".rs", ".swift", ".py", ".mjs", ".tsv", ".sh"]:
            self.assertIn(f'"{extension}"', scanner)


if __name__ == "__main__":
    unittest.main()
