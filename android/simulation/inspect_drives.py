"""Check an exported Home Safe ZIP locally without extracting or printing positions."""
import argparse
from collections import Counter
from io import BufferedReader
import json
from statistics import median
from zipfile import ZipFile


def report(archive):
    names = set(archive.namelist())
    if len(names) != len(archive.namelist()):
        raise ValueError("Duplicate files in recording")
    manifests = sorted(n for n in names if n.endswith("/meta.json"))
    if not manifests:
        raise ValueError("No drive metadata in ZIP")
    for number, path in enumerate(manifests, 1):
        meta = json.loads(archive.read(path))
        prefix = path.rsplit("/", 1)[0] + "/"
        if prefix != meta["id"] + "/":
            raise ValueError("Recording ID mismatch")

        def rows(file):
            if prefix + file in names:
                with BufferedReader(archive.open(prefix + file)) as data:
                    for line in data:
                        try:
                            yield json.loads(line)
                        except (json.JSONDecodeError, UnicodeDecodeError):
                            issue = f"invalid {file} row"
                            if issue not in issues:
                                issues.append(issue)

        issues = []
        if meta.get("emulatorHint"):
            issues.append("emulator")
        elif meta.get("emulatorHint") is None:
            issues.append("device unverified")
        if meta.get("interrupted"):
            issues.append("interrupted")
        if meta.get("platform") == "iOS":
            required = ["fixes.ndjson", "markers.ndjson"]
            if meta.get("highFidelity"):
                required.append("sensors.ndjson")
            issues.extend("missing " + file for file in required if prefix + file not in names)
        if meta.get("label", "Unknown") in ("Unknown", "Invalid"):
            issues.append("no usable route label")
        if meta.get("referenceId") and meta["referenceId"] + "/meta.json" not in names:
            issues.append("missing reference")
        # Only the intervals need to survive the scan for the exact median.
        intervals = []
        previous_ms = None
        fix_count = 0
        has_mock = bad_gps_clock = False
        for fix in rows("fixes.ndjson"):
            fix_count += 1
            measured = fix["measuredMs"]
            if fix.get("mock"):
                has_mock = True
            bad_gps_clock = bad_gps_clock or not 0 <= measured <= fix["receivedMs"]
            if previous_ms is not None:
                intervals.append(measured - previous_ms)
            previous_ms = measured
        if fix_count != meta["report"]["samples"]:
            issues.append("GPS count mismatch")
        if has_mock:
            issues.append("mock fixes")
        if not fix_count or bad_gps_clock:
            issues.append("missing or invalid GPS clock")
        if any(v <= 0 for v in intervals):
            issues.append("non-increasing GPS clock")
        shadow = meta.get("shadow") or {}
        counts = Counter()
        first, last = {}, {}
        bad_clock = False
        for event in rows("sensors.ndjson"):
            k, t = event["kind"], event["elapsedNs"]
            if t < shadow.get("startElapsedNs", 0) or t > event["receivedNs"]:
                bad_clock = True
            if k in ("gyro", "accelerometer", "gps", "gnss") and t <= last.get(k, -1):
                bad_clock = True
            first.setdefault(k, t)
            last[k] = t
            counts[k] += 1
        if bad_clock:
            issues.append("invalid sensor clock")
        if shadow:
            if shadow.get("status") != "finished" or shadow.get("dropped"):
                issues.append("partial sensor collection")
            if counts != Counter(shadow.get("counts", {})):
                issues.append("sensor count mismatch")
            for kind in ("gyro", "accelerometer"):
                if not counts[kind]:
                    issues.append("missing " + kind)
            if not shadow.get("velocityPairs"):
                issues.append("no paired satellite velocity")
        markers = Counter(m["event"] for m in rows("markers.ndjson"))
        if sum(markers.values()) != meta.get("markerCount", 0):
            issues.append("marker count mismatch")
        yield dict(drive=number, label=meta.get("label"), placement=meta.get("placement"),
                   fixes=fix_count, median_interval_ms=median(intervals) if intervals else None,
                   max_gap_ms=max(intervals, default=None), markers=markers, samples=counts,
                   sensor_gaps=shadow.get("streamGaps", {}), dropped=shadow.get("dropped", 0),
                   mean_hz={k: round((counts[k]-1)*1e9/(last[k]-first[k]), 2)
                            for k in ("gyro", "accelerometer", "gps", "gnss") if last.get(k, 0) > first.get(k, 0)},
                   velocity_pairs=shadow.get("velocityPairs", 0), review=(shadow.get("parallelReview") or {}).get("verdict"),
                   check_before_training=issues)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("zip_path")
    with ZipFile(parser.parse_args().zip_path) as archive:
        for record in report(archive):
            print(json.dumps(record))
