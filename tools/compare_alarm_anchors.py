#!/usr/bin/env python3
"""Compare source-bound reference and native warning geometry and archive hashes."""

import argparse
import hashlib
import json
import struct
import zlib
from pathlib import Path

NAMES = ("compact-portrait", "p30-portrait", "p30-landscape", "tablet-portrait")
REFERENCE_SHA = "15a14d8fbd0bec5464043a378418397bf0a28b38495e9ccaf3b502cbb7a2da54"
RC23_SCREENS = ((360, 640), (360, 780), (780, 360), (800, 1280), (320, 640))
RC23_STATES = ("empty", "shown", "mixed", "minimized", "pinned", "unread", "icon-gallery", "reset")
RC23_ORIGINAL_SHA = "08565af0080532d73dcdd554cbeb1ef397aa604b17d2d040dfbd3d966e72f435"
RC23_REFERENCE_SHA = "067f787aee3d063c8da7e7a233e383c63a884ffa319dda84164a1aee103d00c6"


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


def rc23_pixels(path, width, height):
    """Decode bounded 8-bit screenshots without external image dependencies."""
    data = path.read_bytes()
    if data[:8] != b"\x89PNG\r\n\x1a\n" or len(data) > 16_000_000:
        raise ValueError(f"invalid PNG: {path}")
    compressed = bytearray()
    channels = {0: 1, 2: 3, 4: 2, 6: 4}
    offset, bpp, kind = 8, None, None
    while offset + 12 <= len(data):
        length, kind = struct.unpack_from(">I4s", data, offset)
        end = offset + length + 12
        if end > len(data):
            raise ValueError(f"truncated PNG: {path}")
        chunk = data[offset + 8:end - 4]
        if kind == b"IHDR":
            w, h, depth, colour, compression, filtering, interlace = struct.unpack(">IIBBBBB", chunk)
            if (w, h) != (width, height) or not (1 <= w <= 1600 and 1 <= h <= 1600):
                raise ValueError(f"PNG dimensions mismatch: {path}")
            if depth != 8 or compression or filtering or interlace or colour not in channels:
                raise ValueError(f"unsupported screenshot PNG: {path}")
            bpp = channels[colour]
        elif kind == b"IDAT":
            compressed.extend(chunk)
        elif kind == b"IEND":
            break
        offset = end
    if bpp is None or not compressed or kind != b"IEND":
        raise ValueError(f"incomplete PNG: {path}")
    stride = width * bpp
    expected = (stride + 1) * height
    decoder = zlib.decompressobj()
    raw = decoder.decompress(compressed, expected + 1)
    if len(raw) != expected or not decoder.eof:
        raise ValueError(f"invalid screenshot raster: {path}")
    rows = []
    previous = bytearray(stride)
    for y in range(height):
        start = y * (stride + 1)
        method = raw[start]
        row = bytearray(raw[start + 1:start + 1 + stride])
        if method > 4:
            raise ValueError(f"invalid PNG filtering: {path}")
        if method:
            for x in range(stride):
                left = row[x - bpp] if x >= bpp else 0
                up = previous[x]
                if method == 4:
                    corner = previous[x - bpp] if x >= bpp else 0
                    p = left + up - corner
                    distances = (abs(p - left), abs(p - up), abs(p - corner))
                    predictor = (left, up, corner)[distances.index(min(distances))]
                else:
                    predictor = left if method == 1 else up if method == 2 else (left + up) // 2
                row[x] = (row[x] + predictor) & 255
        rows.append(row)
        previous = row
    if all(row == rows[0][:bpp] * width for row in rows):
        raise ValueError(f"blank screenshot: {path}")
    return rows, bpp


def compare_rc23_pair(browser, compose, stem, source_commit, expected=None):
    """Reject incomplete, unrelated or geometrically inconsistent evidence."""
    ref = json.loads((browser / stem).with_suffix(".json").read_text())
    actual = json.loads((compose / stem).with_suffix(".json").read_text())
    for record in (ref, actual):
        if record.get("source_sha") != source_commit:
            raise ValueError(f"{stem}: evidence source SHA mismatch")
        for field in ("viewport", "state", "width", "height", "theme", "font_scale"):
            if record.get(field) is None or record[field] != ref[field]:
                raise ValueError(f"{stem}: incompatible {field}")
        if expected is not None:
            for field, value in expected.items():
                if record.get(field) != value:
                    raise ValueError(f"{stem}: invalid {field}")
        for left, right in [(record.get("hideAll"), record.get("restore"))] + [
            (row.get("ack"), row.get("close")) for row in record.get("rows", [])
        ]:
            if left and right and left["x"] + left["w"] > right["x"] + 1 and abs(left["y"] - right["y"]) < 24:
                raise ValueError(f"{stem}: controls overlap or reversed")
    for field in ("openCount", "minimizedCount"):
        if int(ref.get(field) or 0) != int(actual.get(field) or 0):
            raise ValueError(f"{stem}: warning count differs")
    ref_png = (browser / stem).with_suffix(".png")
    actual_png = (compose / stem).with_suffix(".png")
    for image_path in (ref_png, actual_png):
        rc23_pixels(image_path, ref["width"], ref["height"])
    return {
        "reference": png(ref_png),
        "native": png(actual_png),
        "referenceMetrics": sha((browser / stem).with_suffix(".json")),
        "nativeMetrics": sha((compose / stem).with_suffix(".json")),
    }


def compare_rc23_matrix(browser, compose, source_commit):
    results = {}
    for width, height in RC23_SCREENS:
        for theme in ("light", "dark"):
            for scale in (1.0, 1.5):
                viewport = f"{width}x{height}-{theme}-{scale:.1f}"
                for state in RC23_STATES:
                    stem = f"rc23/{viewport}/{state}"
                    results[f"{viewport}/{state}"] = compare_rc23_pair(browser, compose, stem, source_commit, {
                        "viewport": viewport, "state": state, "width": width, "height": height,
                        "theme": theme, "font_scale": scale, "original_reference_sha256": RC23_ORIGINAL_SHA,
                        "reference_sha256": RC23_REFERENCE_SHA,
                    })
    return results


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
    result["rc23"] = compare_rc23_matrix(ref, native, ref_commit)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + "\n")


if __name__ == "__main__":
    main()
