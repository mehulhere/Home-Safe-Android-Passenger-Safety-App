"""Drive the built iOS recorder in isolated isim devices, then inspect the exported bytes."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
APP = HERE / "build/HomeSafe.app"
INSPECT = HERE.parent / "android/simulation/inspect_drives.py"
ROUTE = "28.56,77.21;28.563,77.21;28.565,77.219@12"


class Recorder(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="home-safe-isim-")
        self.addCleanup(tmp.cleanup)
        self.device = Path(tmp.name)
        self.app = self.device / "Containers/com.routeguard.homesafe.recorder"
        self.drives = self.app / "Library/Application Support/Drives"

    def launch(self, steps, *, location=ROUTE, permission="wheninuse", os_version="18"):
        env = dict(os.environ, ISIM_DATA=str(self.device), ISIM_ANIMATIONS="0", ISIM_SKIP_LAUNCH_SCREEN="1",
                   ISIM_LOCATION_PERMISSION=permission, ISIM_LOCATION=location)
        result = subprocess.run(["isim", "run", str(APP), "--os", os_version, "--headless", "--script",
                                 f"wait 0.6; tapid recorder-mode; wait .35; {steps}; wait 0.3; dump; quit"],
                                env=env, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=55)
        self.assertEqual(result.returncode, 0, result.stdout[-1700:])
        return result.stdout

    def saved(self):
        return sorted((json.loads(p.read_text()) for p in self.drives.glob("*/meta.json")),
                      key=lambda entry: entry["startedAtEpochMs"])

    def test_first_launch_and_switches(self):
        log = self.launch("dump; tapid library; wait 0.2; dump; tapid nav-back; tapid consent; "
                          "tapid high; wait 0.2; dump; tapid consent")
        self.assertIn("No saved drives", log)
        self.assertIn("id=high text=on", log)
        self.assertIn("id=consent text=on", log)
        self.assertNotIn("authorization authorized", log)
        self.assertEqual(self.saved(), [])

    def test_denied(self):
        log = self.launch("dump; tapid consent; tapid start; wait 0.6", permission="deny")
        self.assertIn("Allow trip recording", log)
        self.assertIn("Enable Precise Location", log)
        self.assertEqual(self.saved(), [])

    def test_no_fix(self):
        self.launch("tapid consent; tapid start; wait 1; tapid stop", location="none")
        drive, = self.saved()
        self.assertEqual(drive["report"]["samples"], 0)
        self.assertFalse((self.drives / drive["id"] / "sensors.ndjson").exists())

    def test_interrupted(self):
        self.launch("tapid consent; tapid start; wait 1.2; home; wait 0.5")
        drive, = self.saved()
        self.assertTrue(drive["interrupted"])
        log = self.launch("tapid library")
        self.assertIn("Interrupted", log)
        self.assertNotIn("id=stop ", log)
        self.assertEqual(len(self.saved()), 1)

    def assert_recorded_while_inactive(self, drive, start_s, end_s):
        # Require both acquisition and delivery during the inactive interval.
        # A backlog first delivered after unlocking must not satisfy this check.
        folder = self.drives / drive["id"]
        def rows(name):
            return [json.loads(line) for line in (folder / (name + ".ndjson")).read_text().splitlines()]

        def in_window(row, key):
            return start_s * 1e9 < row[key] <= row["receivedNs"] < end_s * 1e9

        fixes = rows("fixes")
        motion = rows("sensors")
        self.assertEqual(len(fixes), drive["report"]["samples"])
        locations = {(r["latitude"], r["longitude"]) for r in fixes if in_window(r, "measuredNs")}
        self.assertGreaterEqual(len(locations), 2, "moving GPS fixes")
        for kind in ("accelerometer", "gyro"):
            samples = [r for r in motion if r["kind"] == kind]
            self.assertEqual(len(samples), drive["shadow"]["counts"][kind])
            times = [r["elapsedNs"] for r in samples if in_window(r, "elapsedNs")]
            self.assertGreaterEqual(len(times), 2, kind)
            self.assertGreater(times[-1] - times[0], (end_s - start_s) * 0.5e9, kind)
        return fixes, motion

    def test_locked(self):
        # Only a full device boot exercises the lock screen and protected-data transitions.
        env = dict(os.environ, ISIM_DATA=str(self.device), ISIM_LOCATION_PERMISSION="wheninuse",
                   ISIM_LOCATION=ROUTE, ISIM_ANIMATIONS="0")
        subprocess.run(["isim", "install", str(APP)], env=env, check=True, capture_output=True, timeout=30)
        steps = ("wait 1.2; launch com.routeguard.homesafe.recorder; wait 1.4; tapid recorder-mode; wait .4; tapid consent; tapid high; "
                 "tapid start; wait 2; lock; wait 8; unlock; wait 1.5; tapid stop; wait 0.6; quit")
        result = subprocess.run(["isim", "boot", "--headless", "--script", steps], env=env, text=True,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=55, check=True)
        self.assertIn("isim shell: locked", result.stdout)
        self.assertIn("isim shell: unlocked", result.stdout)
        drive, = self.saved()
        self.assertFalse(drive["interrupted"])
        self.assert_recorded_while_inactive(drive, 3, 9)

    def test_background_and_opt_out(self):
        self.launch("tapid consent; tapid high; tapid start; wait 1; home; wait 4; activate; wait 1; "
                    "tapid standard; wait 2; tapid stop; tapid nav-back; tapid nav-back; tapid consent", os_version="26")
        drive, = self.saved()
        self.assertEqual(drive["shadow"]["status"], "opted_out")
        fixes, motion = self.assert_recorded_while_inactive(drive, 2, 4.5)
        self.assertGreater(max(r["measuredNs"] for r in fixes) - max(r["elapsedNs"] for r in motion), 1e9)
        log = self.launch("dump", os_version="26")
        self.assertIn("Allow trip recording", log)
        self.assertNotIn("id=start ", log)
        self.assertNotIn("id=high ", log)

    def test_reference_repeat_export_and_delete(self):
        log = self.launch("tapid consent; tapid high; tapid start; wait 2; tapid PhoneMoved; tapid Turn; "
                          "tapid stop; wait .4; tapid placement; wait .3; tapid Hand; tapid route; tapid FollowedRoute; "
                          "tapid reference; tapid high; "
                          "tapid start; wait 1.4; tapid OffRoute; tapid stop; wait .4; tapid placement; wait .3; "
                          "tapid Pocket; tapid route; tapid PlannedDetour; "
                          "tapid nav-back; tapid export; wait 1; tapid docs-export; wait 0.7")
        self.assertIn("Export saved", log)
        archive = self.device / "Files/home-safe-trips.zip"
        first, repeat = self.saved()
        self.assertEqual(first["id"], repeat["referenceId"])
        self.assertEqual(first["placement"], "Hand")
        self.assertEqual(repeat["placement"], "Pocket")
        self.assertEqual(repeat["label"], "PlannedDetour")
        self.assertFalse((self.app / "tmp/HomeSafeExport/home-safe-trips.zip").exists())
        with ZipFile(archive) as z:
            self.assertIsNone(z.testzip())
            for member in z.namelist():
                self.assertEqual(z.read(member), (self.drives / member).read_bytes())
            self.assertNotIn(repeat["id"] + "/sensors.ndjson", z.namelist())
            for meta in (first, repeat):
                self.assertTrue(meta["emulatorHint"])
                self.assertFalse(meta["interrupted"])
                rows = [json.loads(line) for line in z.read(meta["id"] + "/fixes.ndjson").splitlines()]
                self.assertGreaterEqual(len(rows), 2)
                self.assertNotEqual(rows[0]["latitude"], rows[-1]["latitude"])
                self.assertTrue(all(r["mock"] and 0 <= r["measuredNs"] <= r["receivedNs"] for r in rows))
        reports = subprocess.check_output([sys.executable, str(INSPECT), str(archive)], text=True)
        by_label = {r["label"]: r for r in map(json.loads, reports.splitlines())}
        reference = by_label["FollowedRoute"]
        self.assertEqual(reference["markers"], {"PhoneMoved": 1, "Turn": 1})
        self.assertEqual(by_label["PlannedDetour"]["markers"], {"OffRoute": 1})
        self.assertGreater(reference["samples"]["accelerometer"], 0)
        self.assertGreater(reference["samples"]["gyro"], 0)
        self.assertEqual(set(reference["check_before_training"]), {"emulator", "mock fixes", "no paired satellite velocity"})
        self.assertEqual(set(by_label["PlannedDetour"]["check_before_training"]), {"emulator", "mock fixes"})
        log = self.launch(f"tapid library; tapid view-{first['id']}; tapid delete; tapid alert-Cancel; wait .2; tapid delete; tapid alert-Delete; wait .25")
        self.assertIn("Remove linked repeats first", log)
        self.assertEqual(len(self.saved()), 2)
        self.launch(f"tapid library; tapid view-{repeat['id']}; tapid delete; tapid alert-Delete; wait .25; "
                    f"tapid view-{first['id']}; tapid delete; tapid alert-Cancel; wait .2")
        self.assertEqual([drive["id"] for drive in self.saved()], [first["id"]])
        self.launch(f"tapid library; tapid view-{first['id']}; tapid delete; tapid alert-Delete; wait .25")
        self.assertEqual(self.saved(), [])
        self.assertTrue(archive.exists())


if __name__ == "__main__":
    unittest.main(verbosity=2)
