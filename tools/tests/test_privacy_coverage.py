import plistlib
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import repository_privacy as privacy


class PrivacyCoverageTest(unittest.TestCase):
    def test_unicode_git_paths_are_scanned(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            subprocess.run(["git", "config", "core.quotePath", "true"], cwd=root, check=True)
            (root / "测试.swift").write_text("ghp_" + "A" * 36, encoding="utf-8")
            (root / "演示.key").write_text("fixture", encoding="utf-8")
            subprocess.run(["git", "add", "."], cwd=root, check=True)
            found = privacy.scan_paths(root, privacy.repository_paths(root))
            self.assertEqual((found.secret_files, found.sensitive_files), (["测试.swift"], ["演示.key"]))

    def test_origin_without_trailing_slash_is_detected(self):
        for ending in ["", ":9987", "/path"]:
            with self.subTest(ending=ending):
                value = '"https://' + 'review-unlisted.invalidhost' + ending + '"'
                self.assertTrue(privacy.has_endpoint_literal(value))

    def test_apple_project_text_is_scanned(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            paths = ["Info.plist", "project.pbxproj", "App.xcconfig"]
            for path in paths:
                (root / path).write_text("ghp_" + "A" * 36, encoding="utf-8")
            self.assertEqual(sorted(paths), privacy.scan_paths(root, paths).secret_files)

    def test_binary_plists_and_unreadable_text_are_distinguished(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "Binary.plist").write_bytes(plistlib.dumps({"key": "fixture"}, fmt=plistlib.FMT_BINARY))
            result = privacy.scan_paths(root, ["Binary.plist", "missing.swift"])
            self.assertTrue(result.failed)
            self.assertEqual(["missing.swift"], result.unreadable_files)
            self.assertNotIn("Binary.plist", privacy.format_result(result))

    def test_whitespace_and_quoted_allowed_hosts(self):
        self.assertTrue(privacy.has_endpoint_literal("https://" + "review-unlisted.invalidhost next"))
        self.assertFalse(privacy.has_endpoint_literal('"https://docs.github.com"'))
        self.assertFalse(privacy.has_endpoint_literal("'https://example.invalid:9987'"))

    def test_apple_dtd_does_not_exempt_other_urls(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            file = root / "Info.plist"
            xml = plistlib.dumps({"name": "fixture"})
            file.write_bytes(xml)
            self.assertFalse(privacy.scan_paths(root, [file.name]).failed)
            file.write_bytes(plistlib.dumps({"endpoint": "https://" + "review-unlisted.invalidhost"}))
            self.assertEqual([file.name], privacy.scan_paths(root, [file.name]).endpoint_files)
