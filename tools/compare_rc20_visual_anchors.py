#!/usr/bin/env python3
"""Compare candidate Compose bounds with the pinned browser reference."""

import argparse
import copy
import json
import math
from pathlib import Path


CASES = ((360, 720, "378x832"), (412, 820, "430x932"))
BROWSER_SCENARIOS = ("details", "saved", "idle", "nofix", "phone", "refresh",
                     "rollback", "restoring", "switch-rejected-and-restored")
NATIVE_SCENARIOS = ("saved", "idle", "no-fix", "phone", "refresh", "checking",
                    "restoring", "restore-failed", "previous", "disconnected")


def require_png(path):
    with path.open("rb") as stream:
        if stream.read(8) != b"\x89PNG\r\n\x1a\n" or path.stat().st_size <= 64:
            raise ValueError(f"Missing or invalid visual capture: {path}")


def match(reference, native, width, height):
    screen = reference["screen"]
    # The browser frame has a one-pixel border; native measurements are
    # relative to its content, with the system bars already removed.
    x, y = screen["x"] + 1, screen["y"] + 1
    expected = [
        row for row in reference["rows"]
        if row["bounds"]["y"] + row["bounds"]["h"] <= y + height
    ]
    if (native["contentWidth"], native["contentHeight"]) != (width, height):
        raise ValueError(f"{width}dp: unexpected native viewport")
    for anchor in ("header", "active"):
        expected_anchor = reference[anchor]
        for field, value in (("top", expected_anchor["y"] - y), ("height", expected_anchor["h"])):
            if not math.isclose(value, native[anchor][field], abs_tol=2, rel_tol=0):
                raise ValueError(f"{width}dp {anchor} {field}: {native[anchor][field]} vs {value}")
    expected_label_left = reference["activeLabel"]["x"] - x
    if not math.isclose(expected_label_left, native["active"]["labelLeft"], abs_tol=2, rel_tol=0):
        raise ValueError(f"{width}dp active label inset: {native['active']['labelLeft']} vs {expected_label_left}")
    if [row["label"] for row in expected] != [row["label"] for row in native["rows"]]:
        raise ValueError(f"{width}dp: visible row count or ordering differs")
    for row, observed in zip(expected, native["rows"]):
        bounds = row["bounds"]
        for field, value in (
            ("top", bounds["y"] - y), ("left", bounds["x"] - x),
            ("width", bounds["w"]), ("height", bounds["h"]),
        ):
            if not math.isclose(value, observed[field], abs_tol=2, rel_tol=0):
                raise ValueError(f"{width}dp {row['label']} {field}: {observed[field]} vs {value}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("browser", type=Path)
    parser.add_argument("native", type=Path)
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    viewports = json.loads((args.browser / "reference-metrics.json").read_text())["viewports"]
    comparisons = []
    for width, height, browser_size in CASES:
        for theme in ("light", "dark"):
            reference = viewports[f"{browser_size}-{theme}"]
            bitmap = args.native / f"ntrip-{width}-{theme}.png"
            require_png(bitmap)
            require_png(args.native / f"ntrip-details-unsaved-{width}-{theme}.png")
            for name in BROWSER_SCENARIOS:
                require_png(args.browser / f"reference-{name}-{browser_size}-{theme}.png")
            for name in NATIVE_SCENARIOS:
                require_png(args.native / f"ntrip-scenario-{name}-{width}-{theme}.png")
            native = json.loads(bitmap.with_suffix(".json").read_text())
            match(reference, native, width, height)
            perturbed = copy.deepcopy(native)
            perturbed["rows"][0]["height"] = reference["rows"][0]["bounds"]["h"] + 3
            try:
                match(reference, perturbed, width, height)
            except ValueError as error:
                if "height:" not in str(error):
                    raise
            else:
                raise ValueError("Comparison accepted a deliberately incorrect row height")
            perturbed = copy.deepcopy(native)
            perturbed["active"]["labelLeft"] = reference["activeLabel"]["x"] - reference["screen"]["x"] + 8
            try:
                match(reference, perturbed, width, height)
            except ValueError as error:
                if "label inset:" not in str(error):
                    raise
            else:
                raise ValueError("Comparison accepted a deliberately incorrect active label inset")
            comparisons.append({"width_dp": width, "height_dp": height, "theme": theme,
                                "visible_rows": len(native["rows"]), "negative_fixture_rejected": True,
                                "browser_scenarios_captured": list(BROWSER_SCENARIOS),
                                "native_scenarios_captured": list(NATIVE_SCENARIOS)})
    args.report.write_text(json.dumps(comparisons, indent=2) + "\n")


if __name__ == "__main__":
    main()
