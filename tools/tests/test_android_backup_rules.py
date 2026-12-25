from __future__ import annotations

import re
import tempfile
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path


REPO_ROOT = Path(__file__).resolve().parents[2]
APP_MAIN = REPO_ROOT / "app" / "src" / "main"
JAVA_ROOT = APP_MAIN / "java"
RULES_DIR = APP_MAIN / "res" / "xml"

STRING_CONSTANT = re.compile(
    r'\b(?:const\s+)?val\s+([A-Z][A-Z0-9_]*)\s*(?::\s*String\s*)?=\s*"([^"]+)"'
)
DATASTORE_CALL = re.compile(
    r'preferencesDataStore\(\s*(?:name\s*=\s*)?(?:"([^"]+)"|([A-Za-z_][A-Za-z0-9_]*))'
)
SHARED_PREFS_CALL = re.compile(
    r'getSharedPreferences\(\s*(?:"([^"]+)"|([A-Za-z_][A-Za-z0-9_]*))'
)
LEGACY_EXCLUSIONS = {("sharedpref", "first_run_guide.xml")}


def _strip_comments(source: str) -> str:
    without_blocks = re.sub(r"/\*.*?\*/", "", source, flags=re.DOTALL)
    return re.sub(r"//[^\n]*", "", without_blocks)


def discover_storage_exclusions(java_root: Path) -> set[tuple[str, str]]:
    files = sorted(java_root.rglob("*.kt"))
    sources = {path: _strip_comments(path.read_text(encoding="utf-8")) for path in files}
    per_file_constants: dict[Path, dict[str, str]] = {}
    global_candidates: dict[str, set[str]] = {}
    for path, source in sources.items():
        constants = dict(STRING_CONSTANT.findall(source))
        per_file_constants[path] = constants
        for name, value in constants.items():
            global_candidates.setdefault(name, set()).add(value)
    global_constants = {
        name: next(iter(values)) for name, values in global_candidates.items() if len(values) == 1
    }

    def resolve(literal: str | None, identifier: str | None, path: Path) -> str:
        if literal is not None:
            return literal
        assert identifier is not None
        local = per_file_constants[path].get(identifier)
        if local is not None:
            return local
        if identifier in global_constants:
            return global_constants[identifier]
        raise AssertionError(
            f"Unresolved storage name constant {identifier} in {path.relative_to(REPO_ROOT)}"
        )

    exclusions: set[tuple[str, str]] = set()
    for path, source in sources.items():
        for literal, identifier in DATASTORE_CALL.findall(source):
            name = resolve(literal or None, identifier or None, path)
            exclusions.add(("file", f"datastore/{name}.preferences_pb"))
        for literal, identifier in SHARED_PREFS_CALL.findall(source):
            name = resolve(literal or None, identifier or None, path)
            exclusions.add(("sharedpref", f"{name}.xml"))
    return exclusions


def rule_exclusion_lists(xml_path: Path) -> list[list[tuple[str, str]]]:
    root = ET.parse(xml_path).getroot()
    if root.tag == "full-backup-content":
        sections = [root]
    else:
        sections = [root.find("cloud-backup"), root.find("device-transfer")]
    result: list[list[tuple[str, str]]] = []
    for section in sections:
        if section is None:
            raise AssertionError(f"Missing required section in {xml_path.name}")
        result.append([(rule.get("domain"), rule.get("path")) for rule in section.findall("exclude")])
    return result


class AndroidBackupRulesTest(unittest.TestCase):
    def test_every_discovered_storage_name_is_excluded_from_all_backup_paths(self):
        discovered = discover_storage_exclusions(JAVA_ROOT)
        expected = discovered | LEGACY_EXCLUSIONS
        self.assertTrue(discovered, "No DataStore or SharedPreferences storage names were discovered")
        self.assertIn(("sharedpref", "first_run_guide.xml"), expected)

        sections = {
            "backup_rules": rule_exclusion_lists(RULES_DIR / "backup_rules.xml")[0],
            "cloud-backup": rule_exclusion_lists(RULES_DIR / "data_extraction_rules.xml")[0],
            "device-transfer": rule_exclusion_lists(RULES_DIR / "data_extraction_rules.xml")[1],
        }
        for name, rules in sections.items():
            with self.subTest(section=name):
                self.assertEqual(len(rules), len(set(rules)), f"Duplicate exclusions in {name}")
                self.assertEqual(
                    expected,
                    set(rules),
                    f"{name} exclusions drifted from discovered storage names: "
                    f"missing={sorted(expected - set(rules))} unexpected={sorted(set(rules) - expected)}",
                )

        self.assertEqual(set(sections["backup_rules"]), set(sections["cloud-backup"]))
        self.assertEqual(set(sections["backup_rules"]), set(sections["device-transfer"]))

    def test_discovery_handles_constants_multiline_and_literal_calls(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "Storage.kt").write_text(
                """
                private const val PREFS_NAME = "new_prefs"
                private const val DATA_STORE_NAME = "new_store"
                private val Context.store by preferencesDataStore(
                    name = DATA_STORE_NAME,
                    corruptionHandler = handler,
                )
                private val Context.other by preferencesDataStore(name = "literal_store")
                fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                fun literal(context: Context) = context.getSharedPreferences("literal_prefs", Context.MODE_PRIVATE)
                // preferencesDataStore(name = "commented_out")
                """.strip()
                + "\n",
                encoding="utf-8",
            )
            self.assertEqual(
                {
                    ("file", "datastore/new_store.preferences_pb"),
                    ("file", "datastore/literal_store.preferences_pb"),
                    ("sharedpref", "new_prefs.xml"),
                    ("sharedpref", "literal_prefs.xml"),
                },
                discover_storage_exclusions(root),
            )

    def test_missing_exclusion_in_one_rule_section_is_detected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = root / "data_extraction_rules.xml"
            path.write_text(
                """
                <data-extraction-rules>
                    <cloud-backup>
                        <exclude domain="file" path="datastore/new_store.preferences_pb" />
                    </cloud-backup>
                    <device-transfer>
                        <exclude domain="file" path="datastore/new_store.preferences_pb" />
                        <exclude domain="file" path="datastore/new_store.preferences_pb" />
                    </device-transfer>
                </data-extraction-rules>
                """.strip()
                + "\n",
                encoding="utf-8",
            )
            cloud, transfer = rule_exclusion_lists(path)
            expected = {("file", "datastore/new_store.preferences_pb"), ("sharedpref", "new_prefs.xml")}
            self.assertNotEqual(expected, set(cloud))
            self.assertEqual(len(transfer), 2)
            self.assertNotEqual(len(transfer), len(set(transfer)))


if __name__ == "__main__":
    unittest.main()
