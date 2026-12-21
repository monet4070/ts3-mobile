"""Run the actual workflow guards against a local Git remote and a recording gh substitute."""

import json
import os
import subprocess
import sys
import textwrap
import unittest

from release_fixture import ROOT, ReleaseFixture


class DispatchTest(unittest.TestCase):
    def test_missing_or_wrong_mapping_recipient_fails_before_build(self):
        workflow = (ROOT / ".github/workflows/release.yml").read_text()
        step = workflow.split("      - name: Verify required environment settings", 1)[1].split(
            "      - name:", 1
        )[0]
        script = textwrap.dedent(step.split("        run: |\n", 1)[1])
        for recipient, valid in (("", False), ("unrelated-key", False), ("age1" + "a" * 58, True)):
            with self.subTest(valid=valid, length=len(recipient)):
                env = dict(
                    os.environ,
                    MAPPING_RECIPIENT=recipient,
                    HAS_KEYSTORE="true",
                    HAS_ALIAS="true",
                    HAS_STORE_PASS="true",
                    HAS_KEY_PASS="true",
                )
                result = subprocess.run(["bash", "-c", script], env=env, capture_output=True, check=False)
                self.assertEqual(valid, result.returncode == 0, result.stderr)

    def test_dispatch_requires_matching_protected_tag(self):
        workflow = (ROOT / ".github/workflows/release.yml").read_text()
        job = workflow.split("  validate-ref:\n", 1)[1].split("\n  release:\n", 1)[0]
        script = textwrap.dedent(job.split("        run: |\n", 1)[1])
        for kind, ref, protected, supplied, valid in (
            ("tag", "v1.5.0", "true", "", True),
            ("tag", "v1.5.0", "true", "v1.5.0", True),
            ("branch", "v1.5.0", "true", "v1.5.0", False),
            ("tag", "v1.5.0", "false", "", False),
            ("tag", "v1.5.0", "true", "v1.6.0", False),
            ("tag", "other", "true", "", False),
        ):
            with self.subTest(kind=kind, ref=ref, protected=protected, supplied=supplied):
                env = dict(
                    os.environ,
                    GITHUB_REF_TYPE=kind,
                    GITHUB_REF_NAME=ref,
                    REF_PROTECTED=protected,
                    INPUT_TAG=supplied,
                )
                result = subprocess.run(["bash", "-c", script], env=env, capture_output=True, check=False)
                self.assertEqual(valid, result.returncode == 0, result.stderr)


class ReleaseWorkflowTest(ReleaseFixture):
    def setUp(self):
        super().setUp()
        self.remote = self.work / "remote.git"
        self.git("clone", "-q", "--bare", ".", str(self.remote))
        self.git("remote", "add", "origin", str(self.remote))
        self.calls = self.work / "calls.jsonl"
        self.env.update(
            GITHUB_WORKSPACE=str(self.repo),
            GITHUB_REF_NAME=self.tag,
            GITHUB_SHA=self.head,
            RUNNER_TEMP=str(self.work),
            IS_PRERELEASE="false",
            TEST_RELEASES="[[]]",
            GH_CALLS=str(self.calls),
        )
        self.executable(
            self.bin / "gh",
            """
import json, os, sys
with open(os.environ["GH_CALLS"], "a") as calls:
    print(json.dumps(sys.argv[1:]), file=calls)
if sys.argv[1] == "api":
    if os.getenv("TEST_QUERY_FAIL"):
        sys.exit(1)
    print(os.environ["TEST_RELEASES"])
elif sys.argv[1:3] not in (["release", "create"], ["release", "upload"]):
    sys.exit(2)
""",
        )
        self.out.mkdir()
        (self.out / self.apk).touch()
        (self.out / "SHA256SUMS.txt").touch()
        self.build = {"releaseTag": self.tag, "sourceCommit": self.head, "sourceDirty": False, "apkFile": self.apk}

    def run_step(self, operation="upload-draft", failure=None):
        self.calls.write_text("")
        (self.out / "BUILDINFO.json").write_text(json.dumps(self.build))
        result = subprocess.run(
            [sys.executable, "tools/release_workflow.py", operation],
            cwd=self.repo,
            env=self.env,
            text=True,
            capture_output=True,
            check=False,
        )
        writes = [json.loads(line) for line in self.calls.read_text().splitlines()]
        writes = [args for args in writes if args[0] == "release"]
        if failure:
            self.assertNotEqual(0, result.returncode)
            self.assertIn(failure, result.stderr)
            self.assertEqual([], writes)
        else:
            self.assertEqual(0, result.returncode, result.stderr)
        return writes

    def set_release(self, draft=True, prerelease=False):
        release = {"tag_name": self.tag, "draft": draft, "prerelease": prerelease}
        self.env["TEST_RELEASES"] = json.dumps([[{"tag_name": "older"}], [release]])

    def test_accepts_annotated_and_lightweight_tags_at_the_event_commit(self):
        self.run_step("verify-source")
        self.git("tag", "-f", self.tag, self.head)
        self.git("-C", str(self.remote), "update-ref", "refs/tags/" + self.tag, self.head)
        self.run_step("verify-source")
        self.env["GITHUB_SHA"] = "0" * 40
        self.run_step("verify-source", failure="Workflow commit does not match")

    def test_missing_remote_tag_fails_before_signing(self):
        self.git("-C", str(self.remote), "tag", "-d", self.tag)
        self.run_step("verify-source", failure="Remote tag")

    def test_remote_tag_move_after_signing_blocks_upload(self):
        self.run_step("verify-source")
        self.git("-C", str(self.remote), "config", "user.name", "Test")
        self.git("-C", str(self.remote), "config", "user.email", "test@example.invalid")
        other = self.git("-C", str(self.remote), "commit-tree", "HEAD^{tree}", "-m", "moved")
        self.git("-C", str(self.remote), "tag", "-fa", self.tag, other, "-m", "retag")
        self.run_step(failure="Remote tag")

    def test_new_draft_verifies_tag_and_uploads_only_public_assets(self):
        for prerelease in (True, False):
            self.env["IS_PRERELEASE"] = str(prerelease).lower()
            [cmd] = self.run_step()
            self.assertEqual(["release", "create", self.tag], cmd[:3])
            self.assertEqual(
                [str(self.out / name) for name in (self.apk, "BUILDINFO.json", "SHA256SUMS.txt")], cmd[3:6]
            )
            self.assertIn("--draft", cmd)
            self.assertIn("--verify-tag", cmd)
            self.assertEqual(prerelease, "--prerelease" in cmd)

    def test_draft_channel_must_match_in_both_directions(self):
        for prerelease in (True, False):
            self.env["IS_PRERELEASE"] = str(prerelease).lower()
            self.set_release(prerelease=not prerelease)
            self.run_step(failure="Draft prerelease setting differs")
            self.set_release(prerelease=prerelease)
            [cmd] = self.run_step()
            self.assertEqual(["release", "upload", self.tag], cmd[:3])
            self.assertIn("--clobber", cmd)

    def test_published_release_and_query_failure_never_write(self):
        self.set_release(draft=False)
        self.run_step(failure="Refusing to overwrite published")
        self.env["TEST_QUERY_FAIL"] = "1"
        self.run_step(failure="CalledProcessError")

    def test_wrong_build_source_blocks_upload(self):
        self.build["sourceCommit"] = "0" * 40
        self.run_step(failure="Packaged release metadata")

    def test_ambiguous_drafts_never_write(self):
        self.set_release()
        pages = json.loads(self.env["TEST_RELEASES"])
        self.env["TEST_RELEASES"] = json.dumps(pages + [pages[-1]])
        self.run_step(failure="Multiple releases")
