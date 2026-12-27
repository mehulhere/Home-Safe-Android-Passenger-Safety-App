"""Forced SSH command for the Home Safe download. No shell or client-selected paths."""
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import zipfile


def receive(command, stream, public, state):
    match = re.fullmatch(r"publish ([1-9][0-9]{0,9}) ([1-9][0-9]{0,8}) ([0-9a-f]{64}) ([0-9a-f]{40})", command)
    if not match:
        raise ValueError("invalid upload request")
    run, size = map(int, match.groups()[:2])
    digest, commit = match.groups()[2:]
    if run >= 2_100_000_000 or size > 200 * 1024**2:
        raise ValueError("invalid version or size")
    target = public / "home-safe.apk"
    current = state / "current.json"
    with (state / "publish.lock").open("a") as lock, tempfile.TemporaryDirectory(dir=state) as temp:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if current.exists():
            prior = json.loads(current.read_text())
            if run < prior["run"] or (run == prior["run"] and commit != prior["commit"]):
                raise ValueError("refusing an older or conflicting build")
        incoming = Path(temp) / "incoming.apk"
        sha = hashlib.sha256()
        with incoming.open("wb") as out:
            remaining = size
            while remaining:
                chunk = stream.read(min(remaining, 256 * 1024))
                if not chunk:
                    raise ValueError("truncated upload")
                out.write(chunk)
                sha.update(chunk)
                remaining -= len(chunk)
            if stream.read(1) or sha.hexdigest() != digest:
                raise ValueError("size or checksum mismatch")
            out.flush()
            os.fsync(out.fileno())
        with zipfile.ZipFile(incoming) as apk:
            for name in ("AndroidManifest.xml", "classes.dex", "resources.arsc"):
                apk.getinfo(name)
        metadata = dict(run=run, version=f"0.1.{run}", versionCode=run + 1,
                        bytes=size, sha256=digest, commit=commit)
        record = Path(temp) / "record"
        record.write_text(json.dumps(metadata, sort_keys=True) + "\n")
        record.chmod(0o644)
        incoming.chmod(0o644)
        # Both locations are on the same filesystem. A failed upload never truncates a live download.
        if target.is_file() and not target.is_symlink():
            backup = Path(temp) / "previous"
            os.link(target, backup)
            os.replace(backup, state / "previous.apk")
        pending = Path(temp) / "metadata"
        os.link(record, pending)
        os.replace(incoming, target)
        os.replace(record, current)
        os.replace(pending, public / "home-safe.json")
        print(f"Published {metadata['version']} ({size} bytes) {digest}")


if __name__ == "__main__":
    try:
        receive(os.getenv("SSH_ORIGINAL_COMMAND", ""), sys.stdin.buffer,
                Path("/var/www/mehulpahuja.dev/public"), Path(__file__).resolve().parent)
    except (ValueError, OSError, KeyError, zipfile.BadZipFile) as error:
        sys.exit(f"Upload rejected: {error}")
