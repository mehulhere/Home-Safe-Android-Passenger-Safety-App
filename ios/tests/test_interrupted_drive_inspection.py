import io
import json
from pathlib import Path
import runpy
import unittest
from zipfile import ZipFile

report = runpy.run_path(str(Path(__file__).resolve().parents[2] /
                            "android/simulation/inspect_drives.py"))["report"]


class DriveInspectionTests(unittest.TestCase):
    def inspect(self, measured, received, tail=b"", missing=None):
        with ZipFile(io.BytesIO(), "w") as archive:
            for name in ("a", "b"):
                meta = dict(id=name, platform="iOS", label="Followed route", emulatorHint=False,
                            report={"samples": 1}, interrupted=name == "a",
                            highFidelity=name == "a" and missing == "sensors.ndjson")
                if meta["highFidelity"]:
                    meta["shadow"] = {"status": "incomplete", "counts": {}}
                archive.writestr(name + "/meta.json", json.dumps(meta))
                if name == "b" or missing != "markers.ndjson":
                    archive.writestr(name + "/markers.ndjson", b"")
                fix = dict(measuredMs=measured, receivedMs=received) if name == "a" else dict(
                    measuredMs=0, receivedMs=0)
                archive.writestr(name + "/fixes.ndjson", json.dumps(fix).encode() + b"\n" +
                                 (tail if name == "a" else b""))
            return list(report(archive))

    def test_truncated_tail_preserves_complete_fixes_and_next_drive(self):
        first, second = self.inspect(1, 2, b'{"measuredMs":')
        self.assertEqual(first["fixes"], 1)
        self.assertCountEqual(first["check_before_training"],
                              ["interrupted", "invalid fixes.ndjson row"])
        self.assertEqual(second["check_before_training"], [])

    def test_negative_trip_clock(self):
        for received in (-1, 0):
            first, second = self.inspect(-2, received)
            self.assertCountEqual(first["check_before_training"],
                                  ["interrupted", "missing or invalid GPS clock"])
            self.assertEqual(second["check_before_training"], [])

    def test_missing_empty_ios_streams(self):
        for stream in ("markers.ndjson", "sensors.ndjson"):
            first, second = self.inspect(0, 0, missing=stream)
            expected = ["interrupted", "missing " + stream]
            if stream == "sensors.ndjson":
                expected.extend(["partial sensor collection", "missing gyro",
                                 "missing accelerometer", "no paired satellite velocity"])
            self.assertCountEqual(first["check_before_training"], expected)
            self.assertEqual(second["check_before_training"], [])


if __name__ == "__main__":
    unittest.main(verbosity=2)
