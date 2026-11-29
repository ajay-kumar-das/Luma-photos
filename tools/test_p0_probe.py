import io
import runpy
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

from p0_apk_security import DOMAINS, verify_rules
from p0_fixture_integrity import ASSET, EXPECTED, packaged_manifest, sha256, verify_payload

parse_outcome = runpy.run_path(Path(__file__).with_name("p0-device-probe.py"))["parse_outcome"]
RUN = "326c1453-fec0-4dc3-866b-4a1288dce1e9"
MANIFEST = "a" * 64


class OutcomeTests(unittest.TestCase):
    def setUp(self):
        self.record = (
            f"run_id={RUN} dataset=bundled-v1 manifest={MANIFEST} "
            "result=valid fixture_count=100 loaded=100 elapsed_ms=735"
        )

    def test_accepts_only_matching_complete_result(self):
        self.assertEqual(735, parse_outcome(self.record, RUN, MANIFEST)["elapsed_ms"])
        self.assertIsNone(parse_outcome(self.record, "another-run", MANIFEST))
        self.assertIsNone(parse_outcome("unrelated " + self.record, RUN, MANIFEST))

    def test_rejects_partial_mismatched_and_invalid_runs(self):
        for record in [
            self.record.replace("loaded=100", "loaded=99"),
            self.record.replace(MANIFEST, "b" * 64),
            f"run_id={RUN} dataset=bundled-v1 result=invalid reason=DENIED",
        ]:
            with self.subTest(record=record), self.assertRaises(ValueError):
                parse_outcome(record, RUN, MANIFEST)


class PackageTests(unittest.TestCase):
    def setUp(self):
        self.manifest = "".join(
            f"{sha256(name.encode())} {len(name)} {name}\n" for name in sorted(EXPECTED)
        ).encode()

    def archive(self, changed=None):
        data = io.BytesIO()
        with ZipFile(data, "w") as archive:
            for name in sorted(EXPECTED):
                content = name.upper() if name == changed else name
                archive.writestr("LumaPhase0/" + name, content.encode())
        return data.getvalue()

    def test_rejects_length_matched_corruption(self):
        self.assertEqual(sha256(self.manifest), verify_payload(self.manifest, self.archive()))
        with self.assertRaisesRegex(ValueError, "Invalid digest"):
            verify_payload(self.manifest, self.archive(changed=min(EXPECTED)))

    def test_baseline_lacks_fixture_assets_and_probe_requires_both(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "test.apk"
            with ZipFile(path, "w"):
                pass
            self.assertIsNone(packaged_manifest(path, baseline=True))
            with self.assertRaises(ValueError):
                packaged_manifest(path)
            with ZipFile(path, "w") as package:
                package.writestr(ASSET + ".manifest", self.manifest)
                package.writestr(ASSET + ".zip", self.archive())
            self.assertEqual(sha256(self.manifest), packaged_manifest(path))
            with self.assertRaises(ValueError):
                packaged_manifest(path, baseline=True)


class BackupPolicyTests(unittest.TestCase):
    def test_requires_entire_domain_exclusion_in_both_sections(self):
        tree = "E: data-extraction-rules (line=1)\n"
        for section in ("cloud-backup", "device-transfer"):
            tree += f"  E: {section} (line=2)\n"
            for domain in sorted(DOMAINS):
                tree += f'    E: exclude (line=3)\n      A: domain="{domain}"\n      A: path="."\n'
        verify_rules(tree)
        for unsafe in (
            tree.replace('path="."', 'path="part"', 1),
            tree.replace('domain="external"', 'domain="root"', 1),
            tree.replace("E: exclude", "E: include", 1),
        ):
            with self.assertRaises(ValueError):
                verify_rules(unsafe)
