from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]


class RustWorkflowCiGatesTest(unittest.TestCase):
    def test_rust_workflow_covers_ios_and_opus_lock_changes(self):
        text = (ROOT / ".github/workflows/rust.yml").read_text(encoding="utf-8")
        self.assertIn("'ios/**'", text)
        self.assertIn("'tools/opus-compat.lock.json'", text)
        self.assertIn("./ios/scripts/sync-xcframeworks.sh --skip-rust-build", text)
        self.assertIn("cd ios && swift test", text)
        self.assertIn("xcodebuild -project ios/Ts3MobileiOS.xcodeproj -scheme Ts3MobileiOS", text)
        self.assertIn("generic/platform=iOS Simulator", text)
        self.assertIn("ARCHS=arm64", text)
        sync_script = (ROOT / "ios/scripts/sync-xcframeworks.sh").read_text(encoding="utf-8")
        self.assertIn("--skip-rust-build", sync_script)
        self.assertIn("rust/target/ios-dist", sync_script)


if __name__ == "__main__":
    unittest.main()
