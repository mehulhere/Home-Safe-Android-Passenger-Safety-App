"""Export the original shared-drift-20261226 motion witnesses. Run with that study's Python.

    source ./env.sh  # in the private shared-drift-20261226 directory
    "$PY" /path/to/android/simulation/shadow/export.py "$U" [--write]

Only pass a trusted study directory. The original sklearn joblib files are executable.
The APK needs only numerical tree parameters. Live roads and drives have no holdout ID,
so take the mean raw margin over all nine folds. This is a new field comparison, not
the original cross-validated result. Do not use reference labels to select a fold.
"""
import argparse
import hashlib
import io
from pathlib import Path
import struct

import joblib
import numpy as np

ASSET = Path(__file__).resolve().parents[2] / "app/src/main/assets/shadow/witness.bin"


def encode(model, width, iterations):
    if model.n_features_in_ != width or len(model._predictors) != iterations:
        raise ValueError("Unexpected model dimensions")
    data = bytearray(struct.pack(">d", model._baseline_prediction.item()))
    for tree, in model._predictors:
        if not 1 <= len(tree.nodes) <= 23:
            raise ValueError("Invalid tree size")
        data.extend(struct.pack(">B", len(tree.nodes)))
        for n in tree.nodes:
            if n["is_categorical"]:
                raise ValueError("Categorical split unsupported")
            if n["is_leaf"]:
                data.extend(struct.pack(">Bd", 255, n["value"]))
            else:
                data.extend(struct.pack(">BBBd", n["feature_idx"], n["left"], n["right"], n["num_threshold"]))
    return data


def predict(blob, x, iterations):
    """Read back the numerical trees, also hiding all non-motion columns for bounds."""
    f = io.BytesIO(blob)
    baseline = struct.unpack(">d", f.read(8))[0]
    z = np.full((3, len(x)), baseline)
    for _ in range(iterations):
        nodes = []
        for _ in range(f.read(1)[0]):
            feature = f.read(1)[0]
            if feature == 255:
                nodes.append(np.full((3, len(x)), struct.unpack(">d", f.read(8))[0]))
            else:
                nodes.append((feature, *struct.unpack(">BBd", f.read(10))))
        for i in reversed(range(len(nodes))):
            if isinstance(nodes[i], tuple):
                feature, left, right, threshold = nodes[i]
                a, b = nodes[left], nodes[right]
                val = np.where(x[:, feature] <= threshold, a, b)
                if x.shape[1] == 92 and feature < 16:
                    val[1] = np.minimum(a[1], b[1])
                    val[2] = np.maximum(a[2], b[2])
                nodes[i] = val
        z += nodes[0]
    if f.read():
        raise ValueError("Trailing tree data")
    return z


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("study", type=Path)
    parser.add_argument("--write", action="store_true")
    args = parser.parse_args()
    hashes = {name: digest for manifest in ("frozen.sha256", "protect.sha256") for digest, name in
              (line.split() for line in (args.study / manifest).read_text().splitlines())}
    with np.load(args.study / "witness/first.npz") as pack:
        x = pack["X"][:4096]
    if not np.isfinite(x).all():
        raise ValueError("Non-finite study input")
    blob = bytearray(b"HSW2")
    expected = []
    fixture = np.array([np.zeros(92), np.maximum(0, np.arange(92) - 16) / 32], dtype="f4")
    for fold in range(9):
        def load(key):
            name = f"{key}/{fold}.joblib"
            path = args.study / name
            if hashlib.sha256(path.read_bytes()).hexdigest() != hashes[name]:
                raise ValueError("Unexpected model digest")
            return joblib.load(path)

        motion, joint = load("fit")
        protect = load("protect")
        checks = []
        for model, width, iterations in [(motion, 76, 96), (joint, 92, 96), (protect, 92, 180)]:
            encoded = encode(model, width, iterations)
            inputs = np.vstack([fixture, x])[:, -width:]
            full, lower, upper = predict(encoded, inputs, iterations)
            reference = model.decision_function(inputs)
            np.testing.assert_allclose(full, reference, atol=1e-12, rtol=0)
            if not np.all((lower <= reference + 1e-12) & (upper >= reference - 1e-12)):
                raise ValueError("Model outside predicted bounds")
            checks.append([lower[:2], upper[:2]])
            blob.extend(encoded)
        expected.append(checks)
    if args.write:
        ASSET.write_bytes(blob)
    if ASSET.read_bytes() != blob:
        raise ValueError("Witness asset mismatch")
    print(f"{len(x)} rows x 9 folds x 3 models verified. {len(blob)} bytes. sha256 {hashlib.sha256(blob).hexdigest()}")
    print("Synthetic margin bounds", np.mean(expected, axis=0).tolist())


if __name__ == "__main__":
    main()
