import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import repository_privacy as privacy


class RepositoryPrivacyRulesTest(unittest.TestCase):
    def scan_file(self, name: str, content: str):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
            return privacy.scan_paths(root, [name])

    def test_source_extensions_are_scanned_for_real_endpoints(self):
        for extension in [".rs", ".swift", ".py", ".mjs", ".tsv", ".sh"]:
            with self.subTest(extension=extension):
                result = self.scan_file(f"fixture{extension}", 'let host = "' + "ts3" + 'server://' + 'voice.realcompany.net"\n')
                self.assertEqual([f"fixture{extension}"], result.endpoint_files)

    def test_synthetic_endpoints_and_rfc_test_addresses_do_not_false_positive(self):
        content = "\n".join(
            [
                'host: "voice.example.invalid"',
                'host: "example.com"',
                'host: "127.0.0.1"',
                'host: "10.0.0.2"',
                'host: "203.0.113.42"',
                'host: "2001:db8::1"',
                'link: "https://github.com/monet4070/ts3-mobile"',
                'link: "https://docs.github.com/en/actions/reference/workflows-and-actions/contexts"',
                'link: "https://cli.github.com/manual/gh_workflow_run"',
                'link: "https://android.googlesource.com/platform/frameworks/av"',
            ]
        )
        result = self.scan_file("ValidFixture.swift", content)
        self.assertFalse(result.failed, result)

    def test_public_addresses_and_non_documentation_hosts_fail(self):
        for content in [
            'const host = "' + "8.8.8." + '8"',
            'const host = "' + "2001:4860:4860:" + ':8888"',
            'const url = "' + "https://" + 'voice.realcompany.net/invite"',
            'const url = "' + "http://" + '8.8.' + '4.4"',
        ]:
            with self.subTest(content=content):
                result = self.scan_file("Endpoint.rs", content)
                self.assertIn("Endpoint.rs", result.endpoint_files)

    def test_sensitive_names_and_suffixes_are_rejected(self):
        for name in [".env.local", ".env.production", "key.der", "profile.mobileprovision", "release.jks"]:
            with self.subTest(name=name):
                result = self.scan_file(name, "fixture")
                self.assertEqual([name], result.sensitive_files)
        self.assertTrue(privacy.scan_paths(Path("."), [".env.example"]).sensitive_files == [])

    def test_private_keys_provider_tokens_and_hardcoded_secret_assignments_fail(self):
        for content in [
            "-----BEGIN " + "PRIVATE KEY-----\nAAAA\n-----END " + "PRIVATE KEY-----",
            'token = "' + "ghp_" + "a" * 36 + '"',
            'let password = "' + "SuperHardcoded" + 'CredentialValue123456"',
            '"api_key": "' + "ABCDEFGHIJKLMNOPQRSTUVWXYZ" + '123456"',
        ]:
            with self.subTest(content=content):
                result = self.scan_file("Secrets.swift", content)
                self.assertIn("Secrets.swift", result.secret_files)

    def test_existing_synthetic_credentials_do_not_false_positive(self):
        content = "\n".join(
            [
                'let serverPassword = "server-secret-password"',
                'let password = "SYNTHETIC_PASSWORD"',
                'let token = "11111111-1111-4111-8111-111111111111"',
                'let password = "Fixture 密码 e\\u0301 🌏 2026"',
            ]
        )
        result = self.scan_file("Fixture.swift", content)
        self.assertEqual([], result.secret_files)

    def test_cli_uses_git_file_listing_and_reports_only_paths(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            endpoint = 'let host = "' + "ts3" + 'server://' + 'voice.realcompany.net"\n'
            (root / "voice.swift").write_text(endpoint, encoding="utf-8")
            result = subprocess.run(
                [sys.executable, str(Path(__file__).resolve().parents[1] / "repository_privacy.py"), "--root", str(root)],
                capture_output=True,
                text=True,
            )
            self.assertEqual(2, result.returncode)
            self.assertIn("voice.swift", result.stdout)
            self.assertNotIn("voice." + "realcompany.net", result.stdout)


if __name__ == "__main__":
    unittest.main()
