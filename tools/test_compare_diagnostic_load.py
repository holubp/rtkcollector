import copy
import hashlib
import json
import tempfile
import unittest
from pathlib import Path

from compare_diagnostic_load import compare_report


SHA = "a" * 40
LEVELS = ("minimal", "verbose", "debug")
STREAMS = ("rx", "tx", "correction")


def fingerprint(data):
    return {"length": len(data), "sha256": hashlib.sha256(data).hexdigest()}


def report_files():
    streams = {stream: fingerprint((stream + "\n").encode() * 460) for stream in STREAMS}
    schedule = fingerprint(b"synthetic schedule v1")["sha256"]
    files = {
        "manifest.json": {
            "schema_version": 1,
            "candidate_sha": SHA,
            "schedule_sha256": schedule,
            "expected_streams": streams,
        },
    }

    def evidence(level):
        return {
            "candidate_sha": SHA,
            "schedule_sha256": schedule,
            "level": level,
            "streams": copy.deepcopy(streams),
            "diagnostic_waits": 0,
            "diagnostic_stalls": 0,
            "queue_capacity": 64,
            "queue_high_water": 20,
            "distinct_observed": 200,
            "repeats_observed": 2000,
            "distinct_overflow": 0,
            "repeats_overflow": 0,
            "distinct_write_lost": 0,
            "repeats_write_lost": 0,
        }

    for pair in range(5):
        order = LEVELS[pair % 3 :] + LEVELS[: pair % 3]
        for position, level in enumerate(order):
            cost = {"minimal": 1, "verbose": 2, "debug": 10}[level]
            files[f"pair-{pair + 1}-{level}.json"] = {
                **evidence(level),
                "pair": pair + 1,
                "run_index": 3 * pair + position + 1,
                "warmup_completed": True,
                "verification_checked_receiver_bytes": streams["rx"]["length"],
                "expected_live_frames": 459,
                "frame_decision_lag_ms": [2] * 459,
                "frame_delivery_lag_ms": [4] * 459,
                "scheduled_ns": 20_000_000_000,
                "elapsed_ns": 20_000_000_000,
                "sink_delay_ns": 5_000_000,
                "process_cpu_ns": cost * 600_000_000,
                "allocated_bytes": cost * 10_485_760,
                "append_ns": [cost * 1_000_000] * 460,
                "inter_read_ns": [cost * 2_000_000] * 459,
                "exports_completed": 1,
                "rotations_completed": 1,
            }

    for level in LEVELS:
        files[f"overload-{level}.json"] = {
            **evidence(level),
            "fault": "overload",
            "queue_high_water": 64,
            "distinct_observed": 199,
            "distinct_overflow": 1,
            "rx_bytes_while_sink_held": 128,
        }
        files[f"storage-failure-{level}.json"] = {
            **evidence(level),
            "fault": "storage-failure",
            "distinct_observed": 199,
            "distinct_write_lost": 1,
        }
    return files


class CompareDiagnosticLoadTest(unittest.TestCase):
    def compare(self, files, expected_sha=SHA):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name, value in files.items():
                data = value if isinstance(value, str) else json.dumps(value, allow_nan=False)
                (root / name).write_text(data, encoding="utf-8")
            return compare_report(root, expected_sha=expected_sha)

    def test_valid_report_reports_all_trials_paired_medians_and_maxima(self):
        result = self.compare(report_files())
        self.assertEqual(SHA, result["candidate_sha"])
        self.assertEqual(15, len(result["trials"]))
        self.assertEqual(
            list(range(1, 16)), [trial["run_index"] for trial in result["trials"]]
        )
        self.assertEqual(
            {
                "append_p99_ns": 1_000_000,
                "inter_read_p99_ns": 2_000_000,
                "cpu_percentage_points": 3.0,
                "allocation_bytes_per_second": 524_288,
            },
            result["paired_medians"]["verbose"],
        )
        self.assertAlmostEqual(27.0, result["paired_medians"]["debug"]["cpu_percentage_points"])
        self.assertEqual(10_000_000, result["maxima"]["debug"]["append_max_ns"])
        self.assertEqual(20_000_000, result["maxima"]["debug"]["inter_read_max_ns"])
        self.assertEqual(4, result["maxima"]["debug"]["frame_delivery_max_ms"])
        self.assertEqual(459, result["trials"][0]["live_frames_delivered"])
        self.assertEqual(6, len(result["faults"]))

    def test_load_gate_fails_closed(self):
        normal = "pair-1-verbose.json"
        overload = "overload-debug.json"
        storage = "storage-failure-minimal.json"
        for name in ("manifest.json", "pair-5-debug.json", overload, storage):
            with self.subTest(missing_file=name):
                files = report_files()
                del files[name]
                with self.assertRaises(ValueError):
                    self.compare(files)

        for key in ("elapsed_ns", "append_ns", "inter_read_ns", "process_cpu_ns",
                    "allocated_bytes", "diagnostic_waits", "distinct_overflow", "streams"):
            with self.subTest(missing_field=key):
                files = report_files()
                del files[normal][key]
                with self.assertRaises(ValueError):
                    self.compare(files)

        for field, invalid in (
            ("expected_live_frames", 1),
            ("frame_decision_lag_ms", [2] * 458),
            ("frame_delivery_lag_ms", [4] * 458 + [1001]),
            ("frame_delivery_lag_ms", [251] * 459),
        ):
            with self.subTest(field=field):
                files = report_files()
                files[normal][field] = invalid
                with self.assertRaises(ValueError):
                    self.compare(files)

        complete_report = json.dumps(report_files()[normal])
        for raw in ('{', '[]',
                    complete_report.replace('"elapsed_ns": 20000000000', '"elapsed_ns": NaN'),
                    complete_report.replace('"elapsed_ns": 20000000000', '"elapsed_ns": Infinity'),
                    complete_report.replace('"elapsed_ns":', '"elapsed_ns": 0, "elapsed_ns":')):
            with self.subTest(invalid_json=raw[:64]):
                files = report_files()
                files[normal] = raw
                with self.assertRaises(ValueError):
                    self.compare(files)

        for name, key, value in (
            ("manifest.json", "schema_version", 2),
            (normal, "candidate_sha", "b" * 40),
            (normal, "schedule_sha256", "0" * 64),
            (normal, "level", "debug"),
            (normal, "pair", 2),
            (normal, "run_index", 1),
            ("pair-2-minimal.json", "run_index", 4),
            (normal, "warmup_completed", False),
            (normal, "verification_checked_receiver_bytes", None),
            (normal, "verification_checked_receiver_bytes", 1),
            (normal, "scheduled_ns", 19_000_000_000),
            (normal, "sink_delay_ns", 0),
            (normal, "elapsed_ns", 0),
            (normal, "elapsed_ns", True),
            (normal, "elapsed_ns", -1),
            (normal, "process_cpu_ns", -1),
            (normal, "allocated_bytes", None),
            (normal, "allocated_bytes", "10485760"),
            (normal, "allocated_bytes", 0.5),
            (normal, "append_ns", []),
            (normal, "append_ns", [1_000_000, -1]),
            (normal, "inter_read_ns", [1_000_000]),
            (normal, "exports_completed", 0),
            (normal, "rotations_completed", 0),
            (normal, "queue_capacity", 0),
            (normal, "queue_high_water", 65),
            (normal, "distinct_observed", 199),
            (normal, "repeats_observed", 1999),
            (normal, "repeats_observed", 2001),
            ("pair-2-debug.json", "diagnostic_waits", 1),
            (normal, "diagnostic_stalls", 1),
            (overload, "rx_bytes_while_sink_held", 0),
            (overload, "distinct_overflow", 0),
            (overload, "queue_high_water", 65),
            (storage, "distinct_write_lost", 0),
        ):
            with self.subTest(file=name, field=key, value=value):
                files = report_files()
                files[name][key] = value
                with self.assertRaises(ValueError):
                    self.compare(files)

        for name, observed, lost in (
            (normal, "distinct_observed", "distinct_overflow"),
            (normal, "repeats_observed", "repeats_write_lost"),
        ):
            with self.subTest(accounted_normal_loss=lost):
                files = report_files()
                files[name][observed] -= 1
                files[name][lost] = 1
                with self.assertRaises(ValueError):
                    self.compare(files)

        with self.assertRaises(ValueError):
            self.compare(report_files(), expected_sha="b" * 40)

        for name, counter in ((overload, "distinct_overflow"),
                              (storage, "distinct_write_lost")):
            with self.subTest(fault_not_exercised=name):
                files = report_files()
                files[name]["distinct_observed"] = 200
                files[name][counter] = 0
                with self.assertRaises(ValueError):
                    self.compare(files)

    def test_all_streams_match_expected_lengths_and_digests(self):
        for stream in STREAMS:
            for field, altered in (("sha256", "0" * 64), ("length", 1)):
                for target in ("pair-5-debug.json", "storage-failure-verbose.json", "all"):
                    with self.subTest(stream=stream, field=field, target=target):
                        files = report_files()
                        for name, report in files.items():
                            if name == target or (target == "all" and "streams" in report):
                                report["streams"][stream][field] = altered
                        with self.assertRaises(ValueError):
                            self.compare(files)

    def set_verbose_metric(self, files, field, value, pairs):
        for pair in pairs:
            files[f"pair-{pair}-verbose.json"][field] = value

    def test_each_paired_budget_rejects_an_excursion(self):
        for field, value in (
            ("append_ns", [3_000_001] * 460),
            ("inter_read_ns", [7_000_001] * 459),
            ("process_cpu_ns", 1_600_000_001),
            ("allocated_bytes", 31_457_281),
        ):
            with self.subTest(metric=field):
                files = report_files()
                self.set_verbose_metric(files, field, value, (1, 3, 5))
                with self.assertRaises(ValueError):
                    self.compare(files)

    def test_exact_absolute_budget_boundaries_are_valid(self):
        files = report_files()
        for field, value in (
            ("append_ns", [3_000_000] * 460),
            ("inter_read_ns", [7_000_000] * 459),
            ("process_cpu_ns", 1_600_000_000),
            ("allocated_bytes", 31_457_280),
        ):
            self.set_verbose_metric(files, field, value, range(1, 6))
        self.compare(files)

    def test_measured_zero_cpu_and_allocations_do_not_create_ratio_denominators(self):
        files = report_files()
        for pair in range(1, 6):
            minimal = files[f"pair-{pair}-minimal.json"]
            minimal.update(process_cpu_ns=0, allocated_bytes=0)
            verbose = files[f"pair-{pair}-verbose.json"]
            verbose.update(process_cpu_ns=1_000_000_000, allocated_bytes=20_971_520)
        self.compare(files)

    def test_gate_uses_median_of_paired_differences_not_difference_of_medians(self):
        files = report_files()
        for pair, (minimal, verbose) in enumerate(
            ((1, 4), (2, 5), (3, 1), (10, 13), (11, 1)), start=1,
        ):
            files[f"pair-{pair}-minimal.json"]["append_ns"] = [minimal * 1_000_000] * 460
            files[f"pair-{pair}-verbose.json"]["append_ns"] = [verbose * 1_000_000] * 460
        with self.assertRaises(ValueError):
            self.compare(files)

    def test_reports_true_maximum_separately_from_nearest_rank_p99(self):
        files = report_files()
        files["pair-4-verbose.json"]["append_ns"][-1] = 99_000_000
        result = self.compare(files)
        trial = next(item for item in result["trials"] if item["pair"] == 4 and
                     item["level"] == "verbose")
        self.assertEqual(2_000_000, trial["append_p99_ns"])
        self.assertEqual(99_000_000, trial["append_max_ns"])
        self.assertEqual(99_000_000, result["maxima"]["verbose"]["append_max_ns"])


if __name__ == "__main__":
    unittest.main()
