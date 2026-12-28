"""Offline UI tests use disposable simulators with a synthetic local route."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

APP = Path(__file__).resolve().parent / "build/HomeSafe.app"


class Protection(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix="homesafe-test-")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.support = self.root / "Containers/com.routeguard.homesafe.recorder/Library/Application Support"
        self.active = self.support / "Protection/active.json"

    def launch(self, steps, location="0,0", permission="wheninuse"):
        env = dict(os.environ, ISIM_DATA=str(self.root), ISIM_ANIMATIONS="0", ISIM_SKIP_LAUNCH_SCREEN="1",
                   ISIM_LOCATION=location, ISIM_LOCATION_PERMISSION=permission, ISIM_NOTIFICATION_PERMISSION="allow")
        result = subprocess.run(["isim", "run", str(APP), "--headless", "--script",
                                 f"wait .8; {steps}; wait .4; dump; quit"], env=env, capture_output=True,
                                timeout=65, text=True, check=True)
        return result.stdout + result.stderr

    def seed(self):
        self.active.parent.mkdir(parents=True, exist_ok=True)
        self.active.write_text(json.dumps(dict(name="Test station", points=[[0, 0], [0, .05]],
                                               alarm=False, stopped=False, seconds=0, recording=False)))

    def test_mode_navigation(self):
        log = self.launch("tapid safety-mode; wait .4; tapid search; wait .3; dump; "
                          "tapid safety-modes; tapid recorder-mode; wait .3; dump; tapid recorder-modes")
        self.assertIn("Enter at least two letters", log)
        self.assertIn("Allow trip recording", log)
        self.assertRegex(log.rpartition("Allow trip recording")[2], r"\bid=safety-mode(?=\s|$)")
        self.assertFalse(self.active.exists())

    def test_unreadable_trip_blocks_mode_switch(self):
        self.seed()
        self.active.write_text("broken")
        log = self.launch("wait .3")
        self.assertIn("Tracking unavailable", log)
        self.assertNotIn("id=recorder-mode", log)

    def test_cancel_clearing_unreadable_trip(self):
        self.seed()
        self.active.write_text("broken")
        log = self.launch("biometry enrolled on; wait .3; tapid end; wait .5; tapid alert-OK; wait .5; tapid alert-Cancel; wait .6")
        self.assertIn("Saved trip not cleared", log)
        self.assertNotIn("Trip still active", log)
        self.assertEqual(self.active.read_text(), "broken")

    def test_stopped_trip_without_gps(self):
        self.seed()
        state = json.loads(self.active.read_text())
        state.update(alarm=True, stopped=True, seconds=20)
        self.active.write_text(json.dumps(state))
        log = self.launch("wait 11", location="none")
        self.assertIn("GPS unavailable", log)
        self.assertIn("Current movement is unknown", log)
        self.assertNotIn("Vehicle stopped", log)
        self.assertTrue(json.loads(self.active.read_text())["stopped"])

    def test_revoke_location(self):
        self.seed()
        log = self.launch("wait .5", permission="deny")
        self.assertIn("Restore precise location", log)
        self.assertIn("GPS unavailable", log)
        self.assertNotIn("Off route", log)
        self.assertTrue(self.active.exists())

    def test_background_alarm_recovery_and_authenticated_stop(self):
        self.seed()
        detour = "; ".join(f"location {i * .00015:.6f} 0; wait 1.05" for i in range(1, 13))
        log = self.launch("biometry enrolled on; wait 1; dump; home; " + detour +
                          "; activate; wait .6; dump; location none; wait 11; dump")
        self.assertIn("On route", log)
        self.assertIn("id=motion-check", log)
        self.assertIn("Motion check paused", log)
        self.assertNotIn("Motion unavailable", log)
        self.assertNotIn("Motion supports a possible detour", log)
        self.assertIn("Off route", log)
        self.assertIn("Route checks paused until GPS returns", log)
        self.assertTrue(json.loads(self.active.read_text())["alarm"])
        self.assertFalse((self.support / "Drives").exists())
        log = self.launch("dump; tapid end; wait .5; tapid alert-OK; wait .5; tapid alert-Cancel; wait .6; dump; "
                          "tapid end; wait .6; biometry match; wait .8", location="none")
        self.assertIn("Off route", log)
        self.assertIn("Trip still active", log)
        self.assertIn("id=recorder-mode", log)
        self.assertFalse(self.active.exists())


if __name__ == "__main__":
    unittest.main(verbosity=2)
