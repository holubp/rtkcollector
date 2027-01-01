#!/usr/bin/env python3
"""Compare source-bound reference and native warning geometry and archive hashes."""

import argparse
import hashlib
import json
from pathlib import Path

NAMES = ("compact-portrait", "p30-portrait", "p30-landscape", "tablet-portrait")
REFERENCE_SHA = "15a14d8fbd0bec5464043a378418397bf0a28b38495e9ccaf3b502cbb7a2da54"


def sha(path):
    data = path.read_bytes()
    if not data:
        raise ValueError(f"empty evidence: {path}")
    return hashlib.sha256(data).hexdigest()


def png(path):
    if path.read_bytes()[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(f"not a PNG: {path}")
    return sha(path)


def close(a, b, tolerance, label):
    if abs(a - b) > tolerance:
        raise ValueError(f"{label}: {a} versus {b} (tolerance {tolerance})")


def compare_rc23_pair(browser, compose, stem, source_commit):
    """Load one browser/native pair with the existing PNG integrity check."""
    ref = json.loads((browser / stem).with_suffix(".json").read_text())
    actual = json.loads((compose / stem).with_suffix(".json").read_text())
    return {
        "reference": png((browser / stem).with_suffix(".png")),
        "native": png((compose / stem).with_suffix(".png")),
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("reference", type=Path)
    parser.add_argument("native", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--source-commit", required=True)
    args = parser.parse_args()
    ref, native = args.reference.resolve(strict=True), args.native.resolve(strict=True)
    ref_commit = (ref / "source-commit.txt").read_text().strip()
    native_commit = (native / "source-commit.txt").read_text().strip()
    if len(ref_commit) != 40 or ref_commit != native_commit or ref_commit != args.source_commit or not all(c in "0123456789abcdef" for c in ref_commit):
        raise ValueError("reference and native source commits differ or are invalid")
    metrics_path = ref / "alarm-reference-metrics.json"
    reference = json.loads(metrics_path.read_text())
    if reference["sha256"] != REFERENCE_SHA:
        raise ValueError("reference HTML digest mismatch")
    result = {"sourceCommit": ref_commit, "referenceMetricsSha256": sha(metrics_path), "viewports": {}}
    for name in NAMES:
        ref_view = reference["viewports"][name]["burst"]
        metrics = native / f"native-{name}.json"
        actual = json.loads(metrics.read_text())
        close(actual["width"], ref_view["screen"]["w"], 1, f"{name} viewport width")
        close(actual["height"], ref_view["screen"]["h"], 1, f"{name} viewport height")
        for control in ("menu", "footer", "primary"):
            for field in ("x", "y", "w", "h"):
                close(actual[control + "Before"][field], actual[control + "After"][field], 1,
                      f"{name} {control} {field} moved")
        overlay, footer = actual["panel"], actual["footerAfter"]
        reference_panel = ref_view.get("warningPanel", ref_view["overlay"])
        if overlay["h"] <= 0 or overlay["y"] + overlay["h"] > footer["y"] + 1:
            raise ValueError(f"{name}: overlay obscures fixed controls")
        close(overlay["x"], reference_panel["x"], 3, f"{name} panel left edge")
        close(overlay["w"], reference_panel["w"], 4, f"{name} panel width")
        close(overlay["h"], reference_panel["h"], 25, f"{name} panel height")
        ref_row = ref_view["rows"][-1]
        close(actual["row"]["h"], ref_row["bounds"]["h"], 5, f"{name} row height")
        close(actual["row"]["w"], ref_row["bounds"]["w"], 4, f"{name} row width")
        for action in ("ack", "hide"):
            close(actual[action]["w"], ref_row[action]["w"], 12, f"{name} {action} width")
            close(actual[action]["h"], ref_row[action]["h"], 8, f"{name} {action} height")
        recall = actual["recall"]
        if recall["y"] < footer["y"] - 1 or recall["y"] + recall["h"] > footer["y"] + footer["h"] + 1:
            raise ValueError(f"{name}: recall control is outside footer")
        ack, hide = actual["ack"], actual["hide"]
        if ack["x"] + ack["w"] > hide["x"] + 1:
            raise ValueError(f"{name}: Ack and Hide overlap")
        result["viewports"][name] = {
            "nativeMetricsSha256": sha(metrics),
            "nativeImageSha256": png(native / f"native-{name}.png"),
            "nativeRecalledSha256": png(native / f"native-recalled-{name}.png"),
            "referenceImageSha256": png(ref / f"alarm-reference-burst-{name}.png"),
            "referenceRecalledSha256": png(ref / f"alarm-reference-recalled-{name}.png"),
        }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + "\n")


if __name__ == "__main__":
    main()
