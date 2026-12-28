"""Run with the five-20261227 study Python: export_rolling.py STUDY [--write].

The joblib is executable. Verify the frozen digest before deserializing it.
Only the numerical classifier, baseline and strict margin threshold enter the APK.
"""
import argparse
import hashlib
from pathlib import Path
import struct

import joblib
import numpy as np

from export import ASSET, predict

OUTPUT = ASSET.with_name("rolling.bin")
MODEL_SHA256 = "b9287725232db9032c466c7a7f15a95449e64fa46ea519cbfce55b1fed4b262d"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("study", type=Path)
    parser.add_argument("--write", action="store_true")
    args = parser.parse_args()
    path = args.study / "rolling.joblib"
    if hashlib.sha256(path.read_bytes()).hexdigest() != MODEL_SHA256:
        raise ValueError("Unexpected rolling model")
    model = joblib.load(path)
    threshold = np.load(args.study / "threshold.npy").item()
    if threshold != 8 or model.classes_.tolist() != [0, 1]:
        raise ValueError("Unexpected rolling threshold or classes")
    if model.n_features_in_ != 100 or len(model._predictors) != 135:
        raise ValueError("Unexpected rolling model dimensions")
    trees = bytearray(struct.pack(">d", model._baseline_prediction.item()))
    for tree, in model._predictors:
        if not 1 <= len(tree.nodes) <= 29:
            raise ValueError("Invalid rolling tree size")
        trees.extend(struct.pack(">B", len(tree.nodes)))
        for n in tree.nodes:
            if n["is_categorical"]:
                raise ValueError("Categorical split unsupported")
            if n["is_leaf"]:
                trees.extend(struct.pack(">Bd", 255, n["value"]))
            else:
                trees.extend(struct.pack(">BBBd", n["feature_idx"], n["left"], n["right"], n["num_threshold"]))
    x = np.random.default_rng(141).uniform(-5, 25, (4096, 100)).astype("f4")
    np.testing.assert_allclose(-predict(trees, x, 135)[0], -model.decision_function(x), atol=1e-12, rtol=0)
    blob = struct.pack(">4sd", b"HSR1", threshold) + trees
    if args.write:
        OUTPUT.write_bytes(blob)
    if OUTPUT.read_bytes() != blob:
        raise ValueError("Rolling asset mismatch")
    print(f"{len(x)} rows verified. {len(blob)} bytes. sha256 {hashlib.sha256(blob).hexdigest()}")


if __name__ == "__main__":
    main()
