import tempfile
import unittest
from pathlib import Path
from struct import pack_into
from unittest.mock import patch
from zipfile import ZipFile

from p0_ai_emulator import PACKAGE, execute, validate_record
from p0_ai_packaging import verify_apk, verify_elf


class AndroidMetricTests(unittest.TestCase):
    def test_requires_matching_full_real_metric_record(self):
        record = (
            "run_id=test result=ok runtime=1.23.2 "
            "ocr_cer=0 ocr_wer=0 ocr_lines=4 face_precision=100 face_recall=100 native_face_count=1 "
            "face_negative=0 face_same=0.933 face_different=0.031 labels_top1=2 labels_count=3 "
            "image_retrieval_at1=3 queries=3"
        )
        self.assertEqual(0, validate_record(record, "test")["ocr_cer"])
        self.assertIsNone(validate_record(record, "different"))
        for invalid in (
            record.replace("queries=3", "queries=0"),
            record.replace("queries=3", ""),
            record.replace("face_same=0.933", "face_same=0.25"),
            record.replace("result=ok", "result=failed"),
        ):
            with self.assertRaises(ValueError):
                validate_record(invalid, "test")


    def test_rejects_an_existing_package_before_install(self):
        def guest(*command):
            if command == ("shell", "getprop", "ro.kernel.qemu"):
                return "1"
            if command == ("shell", "getprop", "ro.product.cpu.abi"):
                return "x86_64"
            if command == ("shell", "settings", "get", "global", "airplane_mode_on"):
                return "1"
            if command == ("shell", "pm", "list", "packages", PACKAGE):
                return f"package:{PACKAGE}"
            self.assertNotIn("install", command)
            return ""

        with patch("p0_ai_emulator.adb", side_effect=guest):
            with self.assertRaisesRegex(ValueError, "fresh emulator"):
                execute(Path("probe.apk"))


class AiPackagingTests(unittest.TestCase):
    def test_rejects_runtime_assets_in_baseline(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "fake.apk"
            with ZipFile(apk, "w"):
                pass
            self.assertIsNone(verify_apk(apk, "baseline"))
            with ZipFile(apk, "w") as package:
                package.writestr("assets/ai/models/ocr.onnx", b"fake")
            with self.assertRaisesRegex(ValueError, "leaked"):
                verify_apk(apk, "baseline")

    def test_checks_native_machine_and_16k_load_alignment(self):
        library = bytearray(120)
        library[:6] = b"\x7fELF\x02\x01"
        pack_into("<H", library, 18, 183)
        pack_into("<Q", library, 32, 64)
        pack_into("<HH", library, 54, 56, 1)
        pack_into("<IIQQQQQQ", library, 64, 1, 0, 0, 0, 0, 0, 0, 16384)
        verify_elf(library)
        pack_into("<Q", library, 112, 4096)
        with self.assertRaisesRegex(ValueError, "16 KiB"):
            verify_elf(library)
        pack_into("<H", library, 18, 62)
        with self.assertRaisesRegex(ValueError, "ARM64"):
            verify_elf(library)
