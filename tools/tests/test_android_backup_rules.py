import unittest
import xml.etree.ElementTree as ET
from pathlib import Path


APP_MAIN = Path(__file__).resolve().parents[2] / "app" / "src" / "main"


class AndroidBackupRulesTest(unittest.TestCase):
    def test_local_preferences_stay_out_of_backup_and_device_transfer(self):
        rules_dir = APP_MAIN / "res" / "xml"
        legacy = ET.parse(rules_dir / "backup_rules.xml").getroot()
        modern = ET.parse(rules_dir / "data_extraction_rules.xml").getroot()
        local_preferences = {
            ("sharedpref", "ts3_app_locale.xml"),
            ("sharedpref", "ts3_appearance_boot.xml"),
            ("sharedpref", "first_connect_permissions.xml"),
            ("sharedpref", "ts3_chat_image_preview.xml"),
            ("sharedpref", "ts3_moderation_preferences.xml"),
            ("sharedpref", "community_notice_state.xml"),
            ("file", "datastore/ts3_identity_profiles.preferences_pb"),
        }
        for section in (legacy, modern.find("cloud-backup"), modern.find("device-transfer")):
            self.assertIsNotNone(section)
            with self.subTest(section=section.tag):
                exclusions = {(rule.get("domain"), rule.get("path")) for rule in section.findall("exclude")}
                self.assertEqual(set(), local_preferences - exclusions)
