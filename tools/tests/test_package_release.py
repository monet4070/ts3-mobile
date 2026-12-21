import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from package_release import build_buildinfo, format_sha256sums, read_release_config, validate_release_tag
from release_apk import (
    COMMUNITY_RELEASE_CERT_SHA256,
    EXPECTED_ABIS,
    OFFICIAL_APPLICATION_ID,
    parse_badging,
    resolve_build_tools_dir,
    validate_release_badging,
)

REPO_ROOT = Path(__file__).resolve().parents[2]


class PackageReleaseTest(unittest.TestCase):
    def sample_badging(self, extra=""):
        return (
            f"package: name='{OFFICIAL_APPLICATION_ID}' versionCode='20' versionName='1.5.0' "
            "platformBuildVersionName='15' platformBuildVersionCode='35'\n"
            "sdkVersion:'26'\n"
            "targetSdkVersion:'35'\n"
            f"{extra}"
            "native-code: 'arm64-v8a' 'armeabi-v7a' 'x86' 'x86_64'\n"
        )

    def sample_config(self):
        return {
            "applicationId": OFFICIAL_APPLICATION_ID,
            "versionName": "1.5.0",
            "versionCode": 20,
            "compileSdk": 35,
            "minSdk": 26,
            "targetSdk": 35,
            "ndk": "27.0.12077973",
            "cmake": "3.22.1",
            "opusVersion": "1.6.1",
            "gradle": "8.9",
            "androidGradlePlugin": "8.7.0",
            "kotlin": "2.0.0",
        }

    def test_read_release_config_matches_repository_sources(self):
        config = read_release_config(REPO_ROOT)
        self.assertEqual(OFFICIAL_APPLICATION_ID, config["applicationId"])
        self.assertGreaterEqual(config["versionCode"], 20)
        self.assertTrue(config["versionName"])
        self.assertEqual(26, config["minSdk"])
        self.assertEqual(35, config["targetSdk"])
        self.assertEqual(35, config["compileSdk"])
        self.assertTrue(config["gradle"])
        self.assertTrue(config["androidGradlePlugin"])
        self.assertTrue(config["kotlin"])
        self.assertTrue(config["opusVersion"])

    def test_validate_release_tag_requires_exact_v_prefix_match(self):
        validate_release_tag("v1.5.0", "1.5.0")
        validate_release_tag("v1.6.0-rc.1", "1.6.0-rc.1")
        with self.assertRaises(RuntimeError):
            validate_release_tag("1.5.0", "1.5.0")
        with self.assertRaises(RuntimeError):
            validate_release_tag("v1.5.1", "1.5.0")
        with self.assertRaisesRegex(RuntimeError, "Unsafe versionName"):
            validate_release_tag("v1/other", "1/other")

    def test_parse_and_validate_valid_release_badging(self):
        badging = parse_badging(self.sample_badging())
        self.assertFalse(badging["debuggable"])
        self.assertEqual(list(EXPECTED_ABIS), badging["abis"])
        validate_release_badging(badging, self.sample_config())

    def test_debuggable_release_apk_is_rejected(self):
        badging = parse_badging(self.sample_badging(extra="application-debuggable\n"))
        self.assertTrue(badging["debuggable"])
        with self.assertRaises(RuntimeError):
            validate_release_badging(badging, self.sample_config())

    def test_wrong_package_id_version_or_missing_abi_is_rejected(self):
        config = self.sample_config()
        for mutated in [
            self.sample_badging().replace(OFFICIAL_APPLICATION_ID, "io.github.ts3mobile.app.qa"),
            self.sample_badging().replace("versionCode='20'", "versionCode='19'"),
            self.sample_badging().replace("versionName='1.5.0'", "versionName='1.4.0'"),
            self.sample_badging().replace(" 'x86_64'", ""),
        ]:
            with self.assertRaises(RuntimeError):
                validate_release_badging(parse_badging(mutated), config)

    def test_buildinfo_matches_schema_v1_contract(self):
        apk_sha = "ab" * 32
        info = build_buildinfo(
            config=self.sample_config(),
            release_tag="v1.5.0",
            source_commit="01" * 20,
            source_tree="02" * 20,
            source_dirty=False,
            apk_filename="ts3-mobile-1.5.0-release.apk",
            apk_sha256=apk_sha.upper(),
            signing_cert_sha256=COMMUNITY_RELEASE_CERT_SHA256.upper(),
            build_tools_version="35.0.0",
            java_version_banner='openjdk version "17.0.21"',
        )
        self.assertEqual(1, info["schemaVersion"])
        self.assertEqual(OFFICIAL_APPLICATION_ID, info["applicationId"])
        self.assertEqual("v1.5.0", info["releaseTag"])
        self.assertEqual(apk_sha, info["apkSha256"])
        self.assertEqual([COMMUNITY_RELEASE_CERT_SHA256], info["signingCertificateSha256"])
        self.assertFalse(info["debuggable"])
        self.assertTrue(info["zipAligned16KiB"])
        self.assertEqual(list(EXPECTED_ABIS), info["abis"])
        self.assertEqual("35.0.0", info["toolchain"]["buildTools"])

    def test_format_sha256sums_uses_standard_two_space_layout(self):
        apk_digest = "AB" * 32
        info_digest = "CD" * 32
        self.assertEqual(
            f"{apk_digest.lower()}  ts3-mobile-1.5.0-release.apk\n{info_digest.lower()}  BUILDINFO.json\n",
            format_sha256sums([(apk_digest, "ts3-mobile-1.5.0-release.apk"), (info_digest, "BUILDINFO.json")]),
        )

    def test_manual_and_release_workflows_pin_action_shas_and_enforce_guards(self):
        import re

        workflows_dir = REPO_ROOT / ".github/workflows"
        for name in ("build-apk.yml", "release.yml"):
            text = (workflows_dir / name).read_text(encoding="utf-8")
            self.assertIn("workflow_dispatch:", text, name)
            self.assertIn('PYTHONDONTWRITEBYTECODE: "1"', text, name)
            uses = re.findall(r"^\s*uses:\s*([^\s#]+)", text, re.MULTILINE)
            self.assertTrue(uses, f"Expected pinned actions in {name}")
            for action_ref in uses:
                self.assertRegex(
                    action_ref,
                    r"^[^@]+@[0-9a-f]{40}$",
                    f"Action '{action_ref}' in {name} must be pinned to a full 40-char commit SHA",
                )
            self.assertIn("actions/attest-build-provenance@", text, name)

        release_text = (workflows_dir / "release.yml").read_text(encoding="utf-8")
        self.assertIn("environment: release", release_text)
        self.assertIn("tools/package_release.py", release_text)
        self.assertIn("--build-tools-version 35.0.0", release_text)
        self.assertIn("needs: validate-ref", release_text)
        self.assertIn("REF_PROTECTED: ${{ github.ref_protected }}", release_text)
        self.assertLess(
            release_text.index("release_workflow.py verify-source"), release_text.index("package_release.py")
        )
        self.assertIn("release_workflow.py upload-draft", release_text)
        self.assertNotIn("--allow-dirty", release_text)
        self.assertIn('age -r "$MAPPING_RECIPIENT"', release_text)
        paths = re.findall(r"^ +path: (.+)$", release_text, re.MULTILINE)
        self.assertEqual(["${{ runner.temp }}/mapping.txt.age"], paths)

    def test_resolve_build_tools_dir_selects_explicit_version_or_fails_explicitly(self):
        import tempfile

        with tempfile.TemporaryDirectory() as tmp:
            sdk = Path(tmp)
            (sdk / "build-tools/35.0.0").mkdir(parents=True)
            (sdk / "build-tools/36.0.0").mkdir(parents=True)
            self.assertEqual(sdk / "build-tools/35.0.0", resolve_build_tools_dir(sdk, "35.0.0"))
            self.assertEqual(sdk / "build-tools/36.0.0", resolve_build_tools_dir(sdk))
            with self.assertRaises(RuntimeError):
                resolve_build_tools_dir(sdk, "34.0.0")


if __name__ == "__main__":
    unittest.main()
