# RC23 diagnostic capture load report (schema 1)

The hosted JVM producer writes fresh JSON into
`app/build/reports/rc23-load/`. Write UTF-8 objects with unique keys; all
numeric inputs are nonnegative JSON integers (not booleans). Required evidence
must be present, including measured zeroes; null, missing, non-finite,
placeholder and unsupported measurements are not zeroes. The runner must
serialize runs and archive the original reports and comparator output.

## Inventory and provenance

- `manifest.json`: `schema_version` (1), `candidate_sha` (full lower-case
  40-hex source commit), `schedule_sha256` (lower-case 64-hex digest), and
  `expected_streams`.
- `pair-<pair>-<level>.json`: exactly one for each of five pairs (1 through 5)
  and each level (`minimal`, `verbose`, `debug`). For each pair, rotate the
  base order left by `(pair - 1) % 3`; record the actual global, one-based
  `run_index` (1 through 15) and `pair`. Do not select or replace slow trials.
- `overload-<level>.json` and `storage-failure-<level>.json`: separate fault
  executions at each level, not included in the timing aggregates. Each
  records `fault` matching its file prefix.

Each result repeats `candidate_sha`, `schedule_sha256`, and `level`. On
Actions compare the manifest SHA with the checked-out candidate SHA, not only
with the report claims. Hash the deterministic measured schedule before
execution: canonical compact UTF-8 JSON with sorted object keys for the
ordered input events (relative monotonic nanoseconds, event kind and
fixture payload bytes as lower-case hex, or stable synthetic incident ID).
The schedule includes the 20 Hz BESTNAVB, 2 Hz observations, 1 Hz mixed RTCM,
interleaved TX, 10 distinct incidents/s and 100 repeats/s. Apply the fault
injections independently of this input schedule. Warmup data is not part
of this digest or the measured streams.

`expected_streams` and each result's `streams` have entries `rx`, `tx` and
`correction`, each with positive byte `length` and lower-case hex `sha256`.
Derive expected lengths and digests directly from the scheduled bytes,
independently of the app outputs. Fingerprint actual measured artifact bytes
after draining, before any conversion or parsing. Every artifact fingerprint
must match the manifest, even when mishandled bytes agree across all runs.

## Counters in every result

- `diagnostic_waits` and `diagnostic_stalls` must be zero. Instrument producer
  waits for the logger and diagnostic-induced capture stalls directly; a
  low latency percentile or missing instrumentation is not evidence of zero.
- `queue_capacity` is the configured positive diagnostic queue bound and
  `queue_high_water` is its measured maximum occupancy, no more than capacity.
- `distinct_observed`, `repeats_observed`, `distinct_overflow`,
  `repeats_overflow`, `distinct_write_lost`, and `repeats_write_lost` are
  mutually exclusive outcomes within each event category. For each category,
  sum observed, overflow (rejected at admission), and write lost (accepted but
  not persisted because of storage failure). Totals must be 200 distinct and
  2,000 repeats. Count summarized repeats by multiplicity, not record count.
  Collect observed totals and loss counts from actual outcomes after draining,
  not by inferring loss from the expected count or recounting offered inputs.
- Normal trials require all four loss counters to be zero. Overload requires
  positive measured overflow, no write loss, and positive
  `rx_bytes_while_sink_held`. Count bytes appended by the RX writer between
  confirmed sink entry and release of the blocking latch; do not infer progress
  from the final file. Storage failure requires positive write loss and no
  overflow: isolate this injection from queue saturation.

## Timing fields in normal trials

- `warmup_completed` is JSON true. `scheduled_ns` is 20,000,000,000 and
  `sink_delay_ns` is 5,000,000 per diagnostic sink operation.
- `verification_checked_receiver_bytes` equals the expected RX length.
  The timed fixture must obtain a provisional stream proof and the continuous
  verifier must check the final byte without a framing gap or dropped input.
- `elapsed_ns` is the positive monotonic wall-time denominator of the measured
  window. `process_cpu_ns` is the process CPU delta over that same window;
  `allocated_bytes` is the measured delta from JVM thread allocation counters
  for the participating workload, including its diagnostic workers. Unsupported
  counters must fail the producing test, not appear as zero. Keep warmup and
  post-window teardown out of these measurements.
- `append_ns` contains all measured capture RX append latencies; `inter_read_ns`
  contains all gaps between consecutive nonempty RX reads within the measured
  window. Capture monotonic timestamps at the actual read and append boundaries,
  not the synthetic input clock. Require at least one append and at least two
  gaps. Measure export and rotation under load; `exports_completed` and
  `rotations_completed` are positive counts from the timed window.

## Comparator interface and gate

`compare_report(report_dir: Path, *, expected_sha: str | None = None) -> dict`
returns a summary on success and raises `ValueError` on missing, invalid, or
failing evidence. The hosted CLI must supply candidate provenance and exit
nonzero on any rejection. The summary includes `candidate_sha`, `trials` with
metrics and identity in actual run order, `faults` with per-level fault evidence,
`paired_medians` keyed by comparison level, and `maxima` keyed by level.

Compute p99 using nearest rank (one-based ceil(0.99 * N)), and report sample
maxima as `append_max_ns` and `inter_read_max_ns`, not maximum p99. For each
paired group compute its level minus Minimal differences: `append_p99_ns`,
`inter_read_p99_ns`, `cpu_percentage_points` (100 * CPU ns / elapsed ns),
and `allocation_bytes_per_second` (bytes * 1e9 / elapsed ns). Use the median
of the five paired differences, not subtraction of independent medians.
Publish all trials and level maxima, including CPU and allocation maxima.

Verbose median differences must be at most +2,000,000 ns append p99,
+5,000,000 ns inter-read p99, +5 CPU percentage points of one core and
+1,048,576 bytes/s. Equality passes; do not round before applying the gate.
These are absolute deltas, with no division by a baseline metric and no
floor substituting for a zero elapsed denominator. Debug has no timing
budget, but all measurement, correctness and isolation checks still apply;
publish its cost against Minimal separately.
