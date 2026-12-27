import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from receive import receive


class UploadTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.state = Path(tmp.name)
        self.public = self.state / "public"
        self.public.mkdir()
        self.target = self.public / "home-safe.apk"
        self.target.write_bytes(b"old")
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w") as apk:
            for name in ("AndroidManifest.xml", "classes.dex", "resources.arsc"):
                apk.writestr(name, name)
        self.data = buf.getvalue()
        self.cmd = f"publish 4 {len(self.data)} {hashlib.sha256(self.data).hexdigest()} " + "a" * 40

    def upload(self, command, data):
        receive(command, io.BytesIO(data), self.public, self.state)

    def test_publish_and_stale_run(self):
        self.upload(self.cmd, self.data)
        self.assertEqual(self.target.read_bytes(), self.data)
        self.assertEqual((self.state / "previous.apk").read_bytes(), b"old")
        info = json.loads((self.public / "home-safe.json").read_text())
        self.assertEqual((info["version"], info["versionCode"]), ("0.1.4", 5))
        for cmd in [self.cmd.replace("publish 4", "publish 3"), self.cmd[:-1] + "b"]:
            with self.assertRaises(ValueError):
                self.upload(cmd, self.data)
        self.assertEqual((self.state / "previous.apk").read_bytes(), b"old")

    def test_unsafe_or_incomplete_upload_preserves_live_file(self):
        for cmd, data in [("sh", b""), (self.cmd + "; true", self.data),
                          (self.cmd, self.data[:-1]), (self.cmd, self.data + b"x"),
                          (self.cmd, bytes(len(self.data)))]:
            with self.assertRaises(ValueError):
                self.upload(cmd, data)
        self.assertEqual(self.target.read_bytes(), b"old")
        self.assertEqual(list(self.public.iterdir()), [self.target])
