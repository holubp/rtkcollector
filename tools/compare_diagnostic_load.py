"""Validate and compare the RC23 diagnostic capture load reports."""

import argparse
from fractions import Fraction
import json
import os
from pathlib import Path
import re
import sys

LEVELS = ("minimal", "verbose", "debug")
STREAMS = ("rx", "tx", "correction")
METRICS = ("append_p99_ns", "inter_read_p99_ns", "cpu_percentage_points",
           "allocation_bytes_per_second")
LIMITS = (2_000_000, 5_000_000, 5, 1_048_576)


def _object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate JSON key: {key}")
        result[key] = value
    return result


def _read(path):
    def reject_constant(value):
        raise ValueError(f"invalid JSON constant: {value}")

    def reject_float(value):
        raise ValueError(f"non-integer JSON number: {value}")

    def validate_numbers(value):
        if type(value) is int and value < 0:
            raise ValueError("negative JSON number")
        if isinstance(value, dict):
            for item in value.values():
                validate_numbers(item)
        elif isinstance(value, list):
            for item in value:
                validate_numbers(item)

    try:
        with path.open(encoding="utf-8") as source:
            value = json.load(source, object_pairs_hook=_object, parse_constant=reject_constant,
                              parse_float=reject_float)
        validate_numbers(value)
    except (OSError, UnicodeError, ValueError, RecursionError) as exc:
        raise ValueError(f"invalid report {path}: {exc}") from exc
    if not isinstance(value, dict):
        raise ValueError(f"{path}: expected an object")
    return value


def _integer(obj, key, *, positive=False):
    value = obj.get(key)
    if type(value) is not int or value < (1 if positive else 0):
        raise ValueError(f"invalid integer {key}")
    return value


def _digest(value, length, name):
    if not isinstance(value, str) or re.fullmatch(rf"[0-9a-f]{{{length}}}", value) is None:
        raise ValueError(f"invalid {name}")
    return value


def _streams(value):
    if not isinstance(value, dict) or set(value) != set(STREAMS):
        raise ValueError("invalid stream inventory")
    result = {}
    for name in STREAMS:
        item = value[name]
        if not isinstance(item, dict):
            raise ValueError(f"invalid stream {name}")
        result[name] = (_integer(item, "length", positive=True),
                        _digest(item.get("sha256"), 64, "stream digest"))
    return result


def _common(report, level, sha, schedule, streams, fault=None):
    if (report.get("candidate_sha") != sha or report.get("schedule_sha256") != schedule
            or report.get("level") != level or _streams(report.get("streams")) != streams):
        raise ValueError(f"{level}: provenance or stream mismatch")
    if _integer(report, "diagnostic_waits") or _integer(report, "diagnostic_stalls"):
        raise ValueError(f"{level}: diagnostic wait or stall")
    capacity = _integer(report, "queue_capacity", positive=True)
    if _integer(report, "queue_high_water") > capacity:
        raise ValueError(f"{level}: queue capacity exceeded")
    overflow = lost = 0
    for category, total in (("distinct", 200), ("repeats", 2000)):
        observed = _integer(report, category + "_observed")
        dropped = _integer(report, category + "_overflow")
        write_lost = _integer(report, category + "_write_lost")
        if observed + dropped + write_lost != total:
            raise ValueError(f"{level}: invalid {category} accounting")
        overflow += dropped
        lost += write_lost
    if fault is None:
        if overflow or lost:
            raise ValueError(f"{level}: normal trial lost events")
    elif report.get("fault") != fault:
        raise ValueError(f"{level}: fault mismatch")
    elif fault == "overload":
        if not overflow or lost:
            raise ValueError(f"{level}: invalid overload evidence")
        _integer(report, "rx_bytes_while_sink_held", positive=True)
    elif not lost or overflow:
        raise ValueError(f"{level}: invalid storage failure evidence")


def _samples(report, key, minimum):
    values = report.get(key)
    if (not isinstance(values, list) or len(values) < minimum
            or any(type(value) is not int or value < 0 for value in values)):
        raise ValueError(f"invalid samples: {key}")
    ordered = sorted(values)
    return ordered[(99 * len(ordered) + 99) // 100 - 1], ordered[-1]


def _number(value):
    if isinstance(value, Fraction):
        if value.denominator == 1:
            return value.numerator
        try:
            return float(value)
        except OverflowError as exc:
            raise ValueError("measurement too large to report") from exc
    return value


def compare_report(report_dir: Path, *, expected_sha: str | None = None) -> dict:
    """Return a comparison summary, or raise ValueError for invalid evidence."""
    root = Path(report_dir)
    manifest = _read(root / "manifest.json")
    if type(manifest.get("schema_version")) is not int or manifest["schema_version"] != 1:
        raise ValueError("unsupported schema version")
    sha = _digest(manifest.get("candidate_sha"), 40, "candidate SHA")
    if expected_sha is not None and _digest(expected_sha, 40, "expected SHA") != sha:
        raise ValueError("candidate SHA does not match checkout")
    schedule = _digest(manifest.get("schedule_sha256"), 64, "schedule digest")
    streams = _streams(manifest.get("expected_streams"))
    names = {f"pair-{pair}-{level}.json" for pair in range(1, 6) for level in LEVELS}
    names |= {f"{fault}-{level}.json" for fault in ("overload", "storage-failure")
              for level in LEVELS}
    try:
        actual = {p.name for p in root.iterdir() if p.name.endswith(".json") and
                  p.name.startswith(("pair-", "overload-", "storage-failure-"))}
    except OSError as exc:
        raise ValueError(f"cannot list reports: {exc}") from exc
    if actual != names:
        raise ValueError(f"invalid report inventory: missing={sorted(names - actual)}, extra={sorted(actual - names)}")

    trials = []
    paired = {}
    maxima = {level: {} for level in LEVELS}
    for pair in range(1, 6):
        shift = (pair - 1) % 3
        for position, level in enumerate(LEVELS[shift:] + LEVELS[:shift]):
            report = _read(root / f"pair-{pair}-{level}.json")
            _common(report, level, sha, schedule, streams)
            if (_integer(report, "pair", positive=True) != pair or
                    _integer(report, "run_index", positive=True) != 3 * (pair - 1) + position + 1):
                raise ValueError("incorrect pair or run order")
            if report.get("warmup_completed") is not True:
                raise ValueError("warmup not completed")
            verified = _integer(report, "verification_checked_receiver_bytes", positive=True)
            if verified != streams["rx"][0]:
                raise ValueError("receiver verifier did not check the complete RX stream")
            if _integer(report, "scheduled_ns") != 20_000_000_000 or _integer(report, "sink_delay_ns") != 5_000_000:
                raise ValueError("incorrect timing schedule")
            elapsed = _integer(report, "elapsed_ns", positive=True)
            cpu = _integer(report, "process_cpu_ns")
            allocated = _integer(report, "allocated_bytes")
            _integer(report, "exports_completed", positive=True)
            _integer(report, "rotations_completed", positive=True)
            append, append_max = _samples(report, "append_ns", 1)
            gap, gap_max = _samples(report, "inter_read_ns", 2)
            live_frames = _integer(report, "expected_live_frames", positive=True)
            total_reads = len(report["append_ns"])
            if not max(1, total_reads - 32) <= live_frames <= total_reads:
                raise ValueError("too few timed receiver reads exercised live delivery")
            lags = {}
            for name in ("decision", "delivery"):
                key = f"frame_{name}_lag_ms"
                p99, maximum = _samples(report, key, live_frames)
                if len(report[key]) != live_frames or p99 > 250 or maximum > 1_000:
                    raise ValueError(f"incomplete or delayed receiver frame {name}")
                lags[f"frame_{name}_p99_ms"] = p99
                lags[f"frame_{name}_max_ms"] = maximum
            if any(delivery < decision for decision, delivery in zip(
                    report["frame_decision_lag_ms"], report["frame_delivery_lag_ms"])):
                raise ValueError("receiver delivery precedes its framing decision")
            metrics = {"append_p99_ns": append, "inter_read_p99_ns": gap,
                       "append_max_ns": append_max, "inter_read_max_ns": gap_max,
                       "cpu_percentage_points": Fraction(100 * cpu, elapsed),
                       "allocation_bytes_per_second": Fraction(allocated * 1_000_000_000, elapsed),
                       **lags}
            paired[pair, level] = metrics
            for key, value in metrics.items():
                maxima[level][key] = max(maxima[level].get(key, value), value)
            trials.append({"pair": pair, "level": level, "run_index": report["run_index"],
                           "verification_checked_receiver_bytes": verified,
                           "live_frames_delivered": live_frames,
                           **{key: _number(value) for key, value in metrics.items()}})

    medians = {}
    for level in LEVELS[1:]:
        medians[level] = {}
        for key, limit in zip(METRICS, LIMITS):
            median = sorted(paired[pair, level][key] - paired[pair, "minimal"][key]
                            for pair in range(1, 6))[2]
            if level == "verbose" and median > limit:
                raise ValueError(f"verbose {key} exceeds budget")
            medians[level][key] = _number(median)

    faults = []
    for fault in ("overload", "storage-failure"):
        for level in LEVELS:
            report = _read(root / f"{fault}-{level}.json")
            _common(report, level, sha, schedule, streams, fault)
            faults.append(report)
    return {"candidate_sha": sha, "trials": trials, "faults": faults,
            "paired_medians": medians,
            "maxima": {level: {key: _number(value) for key, value in metrics.items()}
                       for level, metrics in maxima.items()}}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report_dir", type=Path)
    parser.add_argument("--expected-sha", default=os.environ.get("GITHUB_SHA"),
                        help="checked-out candidate SHA (or GITHUB_SHA)")
    args = parser.parse_args(argv)
    if args.expected_sha is None:
        parser.error("--expected-sha or GITHUB_SHA is required")
    try:
        result = compare_report(args.report_dir, expected_sha=args.expected_sha)
        print(json.dumps(result, indent=2, allow_nan=False))
    except (ValueError, OSError) as exc:
        print(f"diagnostic load comparison failed: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
