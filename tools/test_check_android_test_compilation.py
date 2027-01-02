import os
import subprocess
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path

import check_android_test_compilation as gate


class AndroidTestCompilationGateTest(unittest.TestCase):
    def test_rc23_pairs_reject_mismatch(self) -> None:
        import json
        import struct
        import zlib

        from compare_alarm_anchors import check_close_face, compare_rc23_pair, compare_silhouettes

        def image(path, blank=False):
            def chunk(kind, data):
                return (struct.pack(">I", len(data)) + kind + data
                        + struct.pack(">I", zlib.crc32(kind + data)))

            raster = b"".join(b"\x00" + bytes([255 if blank or (x + y) % 2 else 0
                                               for x in range(320)]) for y in range(640))
            path.write_bytes(b"\x89PNG\r\n\x1a\n"
                             + chunk(b"IHDR", struct.pack(">IIBBBBB", 320, 640, 8, 0, 0, 0, 0))
                             + chunk(b"IDAT", zlib.compress(raster)) + chunk(b"IEND", b""))

        sha = "a" * 40
        stem = "rc23/320x640-light-1.0/mixed"
        def box(x, y, w=48, h=48):
            return dict(x=x, y=y, w=w, h=h)

        with tempfile.TemporaryDirectory() as temp:
            ref, native = Path(temp) / "browser", Path(temp) / "native"
            base = {
                "source_sha": sha, "viewport": "320x640-light-1.0", "state": "mixed",
                "width": 320, "height": 640, "theme": "light", "font_scale": 1.0,
                "screen": box(0, 0, 320, 640), "footer": box(0, 580, 320, 60),
                "hideAll": box(110, 585), "restore": box(159, 585),
                "unread": box(266, 527),
                "openCount": "2", "minimizedCount": "1",
                "panel": box(6, 480, 308, 95),
                "rows": [{"key": "usb", "bounds": box(6, 510, 308, 50),
                          "ack": box(190, 511), "close": box(244, 511)}],
            }
            for root in (ref, native):
                (root / stem).parent.mkdir(parents=True)
                (root / f"{stem}.json").write_text(json.dumps(base))
                image(root / f"{stem}.png")
            compare_rc23_pair(ref, native, stem, sha)
            for changes, cause in (
                ({"source_sha": "b" * 40}, "SHA"),
                ({"hideAll": box(140, 585)}, "overlap"),
                ({"hideAll": box(134, 585), "restore": box(183, 585)}, "footer action group"),
                ({"hideAll": box(61, 585, 97), "restore": box(158, 585, 97)}, "footer action center"),
                ({"hideAll": box(110, 557), "restore": box(159, 557)}, "footer action anchor"),
                ({"unread": box(242, 527)}, "unread right anchor"),
                ({"unread": box(266, 500)}, "unread bottom anchor"),
                ({"openCount": "1", "minimizedCount": "2"}, "count"),
            ):
                with self.subTest(cause=cause):
                    (native / f"{stem}.json").write_text(json.dumps(base | changes))
                    with self.assertRaisesRegex(ValueError, cause):
                        compare_rc23_pair(ref, native, stem, sha)
            (native / f"{stem}.json").write_text(json.dumps(base))
            image(native / f"{stem}.png", blank=True)
            with self.assertRaisesRegex(ValueError, "blank"):
                compare_rc23_pair(ref, native, stem, sha)
            (native / f"{stem}.png").unlink()
            with self.assertRaises((ValueError, FileNotFoundError)):
                compare_rc23_pair(ref, native, stem, sha)

        def face(square):
            return ([
                bytearray(230 if (max(abs(x - 24), abs(y - 24)) <= 18 if square
                                  else (x - 24) ** 2 + (y - 24) ** 2 <= 18 ** 2) else 120
                          for x in range(48))
                for y in range(48)
            ], 1)

        check_close_face(face(False), box(0, 0), "round")
        with self.assertRaisesRegex(ValueError, "circle"):
            check_close_face(face(True), box(0, 0), "square")
        round_arrow = {(x, y) for x in range(24) for y in range(24)
                       if 64 <= (x - 12) ** 2 + (y - 12) ** 2 <= 100}
        uturn = {point for point in round_arrow if point[1] < 12} | {(3, y) for y in range(12, 21)}
        compare_silhouettes(round_arrow, round_arrow, "reset")
        with self.assertRaisesRegex(ValueError, "silhouette"):
            compare_silhouettes(round_arrow, uturn, "reset")

    def test_assurance_requires_both_discovery_roots(self) -> None:
        root = Path(__file__).resolve().parents[1]
        script = (root / "scripts/pre_push_check.sh").read_text()
        driver = script.split("python3 -B - <<'PY'\n", 1)[1].split("\nPY\n", 1)[0]
        modules = (
            "test_check_android_test_compilation.py", "test_compare_diagnostic_load.py",
            "test_sign_sideload_apk.py",
            "test_generate_alarm_sounds.py", "test_alarm_manifest.py",
            "test_spec_assurance.py", "test_spec_check.py", "test_spec_review_handoff.py",
            "test_spec_semantic_ledger.py", "test_spec_supporting_coverage.py",
            "test_spec_supporting_security.py",
        )
        passing = "import unittest\nclass Case(unittest.TestCase):\n def test_required(self): pass\n"
        failing = "import unittest\nclass Case(unittest.TestCase):\n def test_required(self): self.fail('expected')\n"
        for scenario in ("pass", "checkout_empty", "checkout_fail", "dispatcher_missing", "dispatcher_empty", "dispatcher_fail"):
            with self.subTest(scenario=scenario), tempfile.TemporaryDirectory() as directory:
                workspace = Path(directory) / "workspace"
                checkout = workspace / "tools"
                trusted = Path(directory) / "runner" / "tools"
                checkout.mkdir(parents=True)
                trusted.mkdir(parents=True)
                for module in modules:
                    (checkout / module).write_text(passing)
                target = trusted / "test_verify_build_identity.py"
                target.write_text(passing)
                if scenario == "checkout_empty":
                    (checkout / modules[0]).write_text("")
                elif scenario == "checkout_fail":
                    (checkout / modules[0]).write_text(failing)
                elif scenario == "dispatcher_missing":
                    target.unlink()
                elif scenario == "dispatcher_empty":
                    target.write_text("")
                elif scenario == "dispatcher_fail":
                    target.write_text(failing)
                result = subprocess.run(
                    [sys.executable, "-B", "-c", driver], cwd=workspace,
                    env={**os.environ, "RUNNER_TEMP": str(trusted.parent)},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode == 0, scenario == "pass", result.stdout + result.stderr)

    def test_development_pushes_and_pr_candidates_use_the_full_hosted_gate(self) -> None:
        root = Path(__file__).resolve().parents[1]
        workflow = (root / ".github/workflows/android.yml").read_text()
        triggers, jobs = workflow.split("\njobs:", 1)
        for branch in ("main", "codex/**", "dev/**", "test/**", "integration/**"):
            self.assertIn(branch, triggers)
        self.assertIn("pull_request:", triggers)
        self.assertIn("workflow_call:", triggers)
        self.assertNotIn("self-hosted", workflow)
        self.assertNotIn("continue-on-error:", workflow)
        for job in ("kotlin-tests", "assurance", "native", "release-variant", "debug-apk", "visual-reference", "visual-comparison"):
            body = jobs.split(f"\n  {job}:\n", 1)[1].split("    steps:", 1)[1]
            checkout = body.split("      - name:", 2)[1]
            self.assertIn("uses: actions/checkout@", checkout)
            self.assertIn("ref: ${{ inputs.source_sha || github.sha }}", checkout)
            self.assertIn("persist-credentials: false", checkout)
        assurance = jobs.split("\n  assurance:\n", 1)[1].split("steps:", 1)[0]
        self.assertNotIn("needs:", assurance)
        for job in ("kotlin-tests", "visual-reference"):
            header = jobs.split(f"\n  {job}:\n", 1)[1].split("steps:", 1)[0]
            self.assertIn("needs: alarm-evidence-policy", header)
        self.assertIn('run: sh "$RUNNER_TEMP/scripts/pre_push_check.sh" android', jobs)
        self.assertIn('run: sh "$RUNNER_TEMP/scripts/pre_push_check.sh" assurance', jobs)
        self.assertIn("needs: [kotlin-tests, assurance, native, release-variant, debug-apk, visual-reference, "
                      "visual-comparison, alarm-evidence-policy]", jobs)
        self.assertIn("needs: [kotlin-tests, visual-reference, alarm-evidence-policy]", jobs)
        comparison = jobs.split("\n  visual-comparison:\n", 1)[1].split("    steps:", 1)[0]
        self.assertIn("needs.kotlin-tests.result == 'success'", comparison)
        self.assertIn("github.event_name == 'push' && github.ref == 'refs/heads/codex/rc23-recovery-design'", comparison)
        self.assertIn("needs.kotlin-tests.result == 'failure'", comparison)
        self.assertIn('test "$RESULTS" = "success success success success success success success success"', jobs)
        self.assertIn("tools/compare_rc20_visual_anchors.py", jobs)
        script = (root / "scripts/pre_push_check.sh").read_text()
        self.assertIn("tools/specification/spec_check.py --root . --full --summary-json", jobs)
        self.assertEqual(jobs.count('git archive "$GITHUB_SHA" scripts/pre_push_check.sh'), 2)
        self.assertIn('root.find(".//skipped")', jobs)
        self.assertIn("name: native-test-reports", jobs)
        self.assertIn("test_spec*.py", script)
        self.assertIn("test_sign_sideload_apk.py", script)

    def test_rc20_field_apk_is_a_development_only_debug_artifact(self) -> None:
        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/android.yml").read_text()
        debug = workflow.split("\n  debug-apk:\n", 1)[1].split("\n  visual-comparison:", 1)[0]
        self.assertIn("needs: kotlin-tests", debug)
        field = debug.split("name: Assemble field-check artifact manifest", 1)[1]
        guard = "github.event_name == 'push' && github.ref == 'refs/heads/codex/rc20-implementation'"
        self.assertEqual(field.count(guard), 2)
        self.assertIn("app/build/outputs/apk/sideload/debug/app-sideload-debug.apk", field)
        self.assertIn("sha256sum app-sideload-debug.apk source-commit.txt", field)
        self.assertIn("uses: actions/upload-artifact@v4", field)
        self.assertNotIn("secrets.", field)

    def test_robolectric_sdk_cache_is_development_only_and_does_not_skip_checks(self) -> None:
        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/android.yml").read_text()
        lane = workflow.split("\n  kotlin-tests:\n", 1)[1]
        restore = lane.split("- name: Restore development Robolectric SDK artifacts", 1)[1].split("\n      - name:", 1)[0]
        self.assertIn("github.event_name == 'push'", restore)
        for prefix in ("codex/", "dev/", "test/"):
            self.assertIn(f"startsWith(github.ref, 'refs/heads/{prefix}')", restore)
        self.assertNotIn("refs/heads/main", restore)
        self.assertNotIn("refs/heads/integration/", restore)
        self.assertIn("path: ~/.m2/repository/org/robolectric/android-all-instrumented", restore)
        checks = lane.split("- name: Compile test sources and run the complete suite", 1)[1].split(
            "- name: Save verified development Robolectric SDK artifacts", 1
        )[0]
        self.assertIn(":app:testGooglePlayDebugUnitTest :app:testSideloadDebugUnitTest", checks)
        self.assertNotIn("cache-hit", checks)
        save = lane.split("- name: Save verified development Robolectric SDK artifacts", 1)[1].split("\n      - name:", 1)[0]
        self.assertIn("success() && steps.robolectric-cache.outcome == 'success'", save)

    def test_rc23_field_apk_is_scoped_and_does_not_replace_release_signing(self) -> None:
        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/android.yml").read_text()
        debug = workflow.split("\n  debug-apk:\n", 1)[1].split("\n  visual-comparison:", 1)[0]
        self.assertIn("needs: kotlin-tests", debug)
        field = debug.split("name: Assemble RC23 field-check artifact manifest", 1)[1]
        guard = "github.event_name == 'push' && github.ref == 'refs/heads/codex/rc23-recovery-design'"
        self.assertEqual(field.count(guard), 2)
        self.assertIn("sha256sum app-sideload-debug.apk source-commit.txt > SHA256SUMS", field)
        self.assertIn("git rev-parse HEAD", field)
        self.assertIn("name: rc23-field-debug-${{ github.sha }}", field)
        self.assertNotIn("secrets.", field)
        self.assertNotIn("sign_sideload_apk", field)

    def test_aggregate_rejects_missing_or_unsuccessful_jobs(self) -> None:
        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/android.yml").read_text()
        aggregate = workflow.split("\n  build:\n", 1)[1]
        self.assertIn("if: always()", aggregate)
        self.assertIn("join(needs.*.result, ' ')", aggregate)
        command = aggregate.split("run: ", 1)[1].splitlines()[0]
        for status in ("success", "skipped", "cancelled", "failure", ""):
            with self.subTest(status=status):
                results = ("success success success success success success success " + status).strip()
                run = subprocess.run(["sh", "-c", command], env={"RESULTS": results})
                self.assertEqual(run.returncode == 0, status == "success")

    def test_alarm_evidence_exemption_requires_a_reviewed_release_tag_and_sha(self) -> None:
        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/android.yml").read_text()
        policy = workflow.split("\n  alarm-evidence-policy:\n", 1)[1].split("\n  assurance:", 1)[0]
        self.assertNotIn("uses:", policy)
        self.assertIn("required: ${{ steps.applicability.outputs.required }}", policy)
        for binding in (
            "CALLER_WORKFLOW_REF: ${{ github.workflow_ref }}",
            "RELEASE_TAG: ${{ github.event.inputs.tag }}",
            "EXPECTED_SHA: ${{ github.event.inputs.expected_sha }}",
            "SOURCE_SHA: ${{ inputs.source_sha }}",
        ):
            self.assertIn(binding, policy)
        decision = textwrap.dedent(policy.split("run: |\n", 1)[1])
        rc20 = "4507698e50686e019ea768907978db5ea3e9be70"
        rc21 = "a5dc3a4de8118069e42d648d681082995e555b52"
        rc22 = "a66f7e2303c938ea5c937a90b2a7a4bdc46d3156"
        rc23 = "9f8e7d6c5b4a39281716151413121110ffeeddcc"
        unknown = "f" * 40
        caller = "owner/rtkcollector/.github/workflows/release-debug-apk.yml@refs/heads/main"
        older_tags = (
            ("v1.0-RC17", "43533460ce464206d2a81477128b0051fe98f012"),
            ("v1.0-RC18", "a39d690651dc2cc45720c93ce55d000e4f530916"),
            ("v1.0-RC19", "9924166343fcf94d32fd181fa8d6fe296a9c5261"),
        )
        cases = (
            ("RC21 exact", {}, "false"),
            ("RC20 exact", dict(RELEASE_TAG="v1.0-RC20", SOURCE_SHA=rc20, EXPECTED_SHA=rc20), "false"),
            ("RC21 moved", dict(SOURCE_SHA=unknown, EXPECTED_SHA=unknown), "true"),
            ("RC21 unpeeled tag", dict(SOURCE_SHA="77395f0be1183824b4cfce478576aebf489cc8a3",
                                      EXPECTED_SHA="77395f0be1183824b4cfce478576aebf489cc8a3"), "true"),
            ("RC21 abbreviated", dict(SOURCE_SHA=rc21[:8], EXPECTED_SHA=rc21[:8]), "true"),
            ("wrong reviewed SHA", dict(EXPECTED_SHA=unknown), "true"),
            ("wrong historical tag", dict(RELEASE_TAG="v1.0-RC20"), "true"),
            ("RC22 new", dict(RELEASE_TAG="v1.0-RC22", SOURCE_SHA=unknown, EXPECTED_SHA=unknown), "true"),
            ("RC22 exact", dict(RELEASE_TAG="v1.0-RC22", SOURCE_SHA=rc22, EXPECTED_SHA=rc22), "true"),
            ("RC22 with historical SHA", dict(RELEASE_TAG="v1.0-RC22"), "true"),
            ("RC23 matching arbitrary full SHA", dict(RELEASE_TAG="v1.0-RC23", SOURCE_SHA=rc23,
                                                        EXPECTED_SHA=rc23), "true"),
            ("unknown tag", dict(RELEASE_TAG="v1.0-RC23"), "true"),
            ("development dispatch", dict(RELEASE_TAG="development"), "true"),
            ("push at historical SHA", dict(GITHUB_EVENT_NAME="push"), "true"),
            ("PR at historical SHA", dict(GITHUB_EVENT_NAME="pull_request"), "true"),
            ("wrong workflow", dict(CALLER_WORKFLOW_REF=caller.replace("release-debug-apk.yml", "android.yml")), "true"),
            ("wrong ref", dict(GITHUB_REF="refs/heads/dev/archive"), "true"),
            ("wrong actor", dict(GITHUB_ACTOR="collaborator"), "true"),
            ("wrong triggering actor", dict(GITHUB_TRIGGERING_ACTOR="collaborator"), "true"),
            ("no caller inputs", dict(RELEASE_TAG="", EXPECTED_SHA="", SOURCE_SHA=""), "true"),
        ) + tuple((tag, dict(RELEASE_TAG=tag, SOURCE_SHA=sha, EXPECTED_SHA=sha), "true") for tag, sha in older_tags)
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "output"
            env = dict(os.environ, GITHUB_EVENT_NAME="workflow_dispatch", GITHUB_REF="refs/heads/main",
                       GITHUB_REPOSITORY="owner/rtkcollector", GITHUB_REPOSITORY_OWNER="owner",
                       GITHUB_ACTOR="owner", GITHUB_TRIGGERING_ACTOR="owner", CALLER_WORKFLOW_REF=caller,
                       RELEASE_TAG="v1.0-RC21", EXPECTED_SHA=rc21, SOURCE_SHA=rc21, GITHUB_OUTPUT=str(output))
            for label, inputs, required in cases:
                with self.subTest(case=label):
                    output.write_text("", encoding="utf-8")
                    subprocess.run(["bash", "-eo", "pipefail", "-c", decision], cwd=directory,
                                   env={**env, **inputs}, check=True, capture_output=True, text=True)
                    load_required = "false" if required == "false" or label == "RC22 exact" else "true"
                    self.assertEqual(output.read_text(), f"required={required}\nload_required={load_required}\n")

    def test_rc23_timed_load_is_required_in_the_kotlin_lane(self) -> None:
        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/android.yml").read_text()
        kotlin_lane = workflow.split("\n  kotlin-tests:\n", 1)[1].split("\n  visual-reference:\n", 1)[0]
        timed = kotlin_lane.split("Run and compare the RC23 diagnostic capture load", 1)[1]
        self.assertIn("success() && needs.alarm-evidence-policy.outputs.load_required != 'false'", timed)
        self.assertNotIn("continue-on-error", timed)
        self.assertIn('test ! -e "$RC23_REPORT_DIR"', timed)
        self.assertIn('RC23_TIMED_LOAD: "1"', timed)
        self.assertIn("--rerun-tasks --no-parallel", timed)
        self.assertIn('tools/compare_diagnostic_load.py "$RC23_REPORT_DIR" --expected-sha "$RC23_CANDIDATE_SHA"', timed)
        self.assertIn("if-no-files-found: error", timed)

    def test_alarm_evidence_is_fail_closed_when_required(self) -> None:
        root = Path(__file__).resolve().parents[1]
        workflow = (root / ".github/workflows/android.yml").read_text()
        guard = "needs.alarm-evidence-policy.outputs.required != 'false'"
        self.assertNotIn("hashFiles(", workflow)
        for step in ("Bind alarm Compose evidence to source", "Upload alarm Compose visual evidence"):
            self.assertIn(f"- name: {step}\n        if: ${{{{ !cancelled() && {guard} }}}}", workflow)
        for step in ("Capture the approved alarm reference", "Upload alarm reference evidence",
                     "Download alarm reference", "Download alarm Compose renders",
                     "Compare source-bound alarm geometry", "Publish paired alarm evidence"):
            self.assertIn(f"- name: {step}\n        if: ${{{{ {guard} }}}}", workflow)
        for step in ("Upload alarm Compose visual evidence", "Upload alarm reference evidence",
                     "Publish paired alarm evidence"):
            body = workflow.split(f"- name: {step}\n", 1)[1].split("\n      - ", 1)[0]
            self.assertIn("if-no-files-found: error", body)
        for step, artifact in (("Download alarm reference", "rc22-browser-visual"),
                               ("Download alarm Compose renders", "rc22-native-visual")):
            body = workflow.split(f"- name: {step}\n", 1)[1].split("\n      - ", 1)[0]
            self.assertIn("uses: actions/download-artifact@v4", body)
            self.assertIn(f"name: {artifact}-${{{{ inputs.source_sha || github.sha }}}}", body)

        def step_script(name: str) -> str:
            body = workflow.split(f"- name: {name}\n", 1)[1].split("\n      - ", 1)[0]
            return textwrap.dedent(body.split("run: |\n", 1)[1])

        with tempfile.TemporaryDirectory() as directory:
            checkout = Path(directory) / "checkout"
            checkout.mkdir()
            subprocess.run(["git", "init", "-q"], cwd=checkout, check=True)
            subprocess.run(["git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                            "-c", "commit.gpgsign=false", "commit", "--allow-empty", "-qm", "Fixture"],
                           cwd=checkout, check=True)
            env = dict(os.environ, RUNNER_TEMP=directory)

            def execute(name: str) -> subprocess.CompletedProcess[str]:
                return subprocess.run(["bash", "-eo", "pipefail", "-c", step_script(name)], cwd=checkout,
                                      env=env, capture_output=True, text=True)

            self.assertNotEqual(execute("Bind alarm Compose evidence to source").returncode, 0)
            comparison = "Compare source-bound alarm geometry"
            missing_comparator = execute(comparison)
            self.assertNotEqual(missing_comparator.returncode, 0)
            self.assertIn("compare_alarm_anchors.py", missing_comparator.stderr)
            comparator = checkout / "tools/compare_alarm_anchors.py"
            comparator.parent.mkdir()
            comparator.write_bytes((root / "tools/compare_alarm_anchors.py").read_bytes())
            for kind in ("browser", "native"):
                (Path(directory) / "rc22-pair" / kind).mkdir(parents=True)
            missing_evidence = execute(comparison)
            self.assertNotEqual(missing_evidence.returncode, 0)
            self.assertIn("source-commit.txt", missing_evidence.stderr)
            comparator.write_text("pass\n", encoding="utf-8")
            self.assertNotEqual(execute(comparison).returncode, 0)

    def test_release_qualifies_and_builds_the_same_sha_before_using_secrets(self) -> None:
        release = (Path(__file__).resolve().parents[1] / ".github/workflows/release-debug-apk.yml").read_text()
        preflight, build = release.split("\n  package:", 1)
        self.assertIn("git rev-parse HEAD", preflight)
        self.assertIn("uses: ./.github/workflows/android.yml", preflight)
        self.assertIn("source_sha: ${{ needs.select.outputs.sha }}", preflight)
        self.assertNotIn("secrets:", preflight)
        self.assertNotIn("contents: write", preflight)
        self.assertIn("needs: [select, qualify]", build.split("steps:", 1)[0])
        self.assertIn("ref: ${{ needs.select.outputs.sha }}", build)
        self.assertIn("QUALIFIED_SHA: ${{ needs.qualify.outputs.qualified_sha }}", build)
        self.assertIn('test "$(git rev-parse HEAD)" = "$QUALIFIED_SHA"', build)
        self.assertIn('test "$QUALIFIED_SHA" = "$GITHUB_SHA"', build)
        self.assertIn('test "$QUALIFIED_SHA" = "$(git rev-parse "refs/tags/$RELEASE_TAG^{commit}")"', build)
        self.assertNotIn("if: always()", build)
        self.assertLess(build.index("Verify exact source checkout"), build.index("secrets."))

    def test_ci_does_not_require_gradlew_executable_bit(self) -> None:
        root = Path(__file__).resolve().parents[1]
        workflow = (root / ".github" / "workflows" / "android.yml").read_text(
            encoding="utf-8"
        )

        self.assertNotIn("run: ./gradlew", workflow)
        self.assertIn("run: sh gradlew assembleDebug --no-parallel", workflow)
        self.assertIn('run: sh "$RUNNER_TEMP/scripts/pre_push_check.sh"', workflow)
        self.assertIn(
            'python3 "$RUNNER_TEMP/tools/check_android_test_compilation.py" --root "$ROOT" --mode standard',
            (root / "scripts" / "pre_push_check.sh").read_text(encoding="utf-8"),
        )

    def test_ci_runs_tests_before_native_assembly(self) -> None:
        root = Path(__file__).resolve().parents[1]
        workflow = (root / ".github" / "workflows" / "android.yml").read_text(
            encoding="utf-8"
        )

        test_step = workflow.index("- name: Compile test sources and run the complete suite")
        variant_step = workflow.index("- name: Verify both NTRIP distribution variants")
        report_step = workflow.index("- name: Upload test reports")
        provision_step = workflow.index("- name: Provision pinned RTKLIB-EX source")
        assemble_step = workflow.index("- name: Assemble debug bootstrap")

        self.assertLess(test_step, report_step)
        self.assertLess(test_step, variant_step)
        self.assertLess(variant_step, report_step)
        self.assertLess(report_step, provision_step)
        self.assertLess(test_step, provision_step)
        self.assertLess(provision_step, assemble_step)
        self.assertIn("if: always()", workflow)
        self.assertIn("**/build/test-results/**/*.xml", workflow)
        self.assertIn("**/build/reports/tests/**", workflow)
        self.assertIn("if-no-files-found: error", workflow.split("name: android-test-reports", 1)[1].split("  native:", 1)[0])
        self.assertIn(":app:validateGooglePlayReleaseBundle", workflow)
        self.assertIn("app-googlePlay-release.aab", workflow)
        self.assertIn("third_party/rtklib-ex/snapshot.json", workflow)
        self.assertIn("tools/update_rtklib_ex.py", workflow)
        self.assertIn(":app:testGooglePlayDebugUnitTest", workflow)
        self.assertIn(":app:testSideloadDebugUnitTest", workflow)
        self.assertIn(":app:compileGooglePlayDebugKotlin", workflow)
        self.assertIn(":app:compileSideloadDebugKotlin", workflow)
        self.assertIn("--metadata \"$RUNNER_TEMP/rtklib-ex-snapshot.json\"", workflow)

    def test_missing_empty_or_skipped_reports_cannot_qualify(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with self.assertRaises(gate.GateError):
                gate.require_test_results(root)
            report = root / "TEST-example.xml"
            for body in ("", "<testcase><skipped/></testcase>", "<testcase><error/></testcase>"):
                report.write_text(f'<testsuite tests="1">{body}</testsuite>')
                with self.assertRaises(gate.GateError):
                    gate.require_test_results(root)
            report.write_text('<testsuite tests="1"><testcase/></testsuite>')
            self.assertEqual(gate.require_test_results(root), 1)

    def test_auto_mode_detects_termux(self) -> None:
        environment = {
            "PREFIX": "/data/data/com.termux/files/usr",
            "ANDROID_ROOT": "/system",
        }

        self.assertEqual(gate.resolve_mode("auto", environment), "termux")
        self.assertEqual(gate.resolve_mode("auto", {}), "standard")

    def test_standard_mode_compiles_both_android_test_source_sets(self) -> None:
        commands: list[list[str]] = []

        gate.run_gate(
            Path("/repo"),
            mode="standard",
            environment={},
            runner=lambda command, cwd: commands.append(command),
        )

        self.assertEqual(
            commands,
            [
                ["sh", "gradlew", "clean", "--no-parallel"],
                [
                    "sh",
                    "gradlew",
                    ":app:unitTestClasses",
                    ":app:androidTestClasses",
                    "test",
                    "--no-parallel",
                    "--continue",
                ],
            ],
        )

    def test_windows_standard_mode_uses_gradlew_bat(self) -> None:
        commands: list[list[str]] = []

        gate.run_gate(
            Path("C:/repo"),
            mode="standard",
            environment={"OS": "Windows_NT"},
            runner=lambda command, cwd: commands.append(command),
        )

        self.assertEqual(commands[0][0], "C:/repo/gradlew.bat")

    def test_repository_validation_requires_unit_test_sources(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "gradlew").write_text("wrapper\n", encoding="utf-8")
            build_file = root / "app" / "build.gradle.kts"
            build_file.parent.mkdir(parents=True)
            build_file.write_text("plugins {}\n", encoding="utf-8")

            with self.assertRaisesRegex(gate.GateError, "misleading NO-SOURCE"):
                gate.validate_repository(root, {})

            test_file = root / "app" / "src" / "test" / "ExampleTest.kt"
            test_file.parent.mkdir(parents=True)
            test_file.write_text("class ExampleTest\n", encoding="utf-8")

            gate.validate_repository(root, {})

    def test_repository_validation_requires_exact_robolectric_exclusions(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "gradlew").write_text("wrapper\n", encoding="utf-8")
            build_file = root / "app" / "build.gradle.kts"
            build_file.parent.mkdir(parents=True)
            build_file.write_text("plugins {}\n", encoding="utf-8")
            test_file = root / "app" / "src" / "test" / "RobolectricExampleTest.kt"
            test_file.parent.mkdir(parents=True)
            test_file.write_text(
                """package example

import org.robolectric.RobolectricTestRunner

class RobolectricExampleTest
""",
                encoding="utf-8",
            )

            with self.assertRaisesRegex(gate.GateError, "Missing exclusions"):
                gate.validate_repository(root, {})

            build_file.write_text(
                """tasks.register<org.gradle.api.tasks.testing.Test>(\"termuxTestDebugUnitTest\") {
    filter {
        excludeTestsMatching(\"example.RobolectricExampleTest\")
    }
}
""",
                encoding="utf-8",
            )
            gate.validate_repository(root, {})

    def test_repository_validation_rejects_untracked_test_inputs(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            (root / "gradlew").write_text("wrapper\n", encoding="utf-8")
            build_file = root / "app" / "build.gradle.kts"
            build_file.parent.mkdir(parents=True)
            build_file.write_text("plugins {}\n", encoding="utf-8")
            test_file = root / "app" / "src" / "test" / "ExampleTest.kt"
            test_file.parent.mkdir(parents=True)
            test_file.write_text("class ExampleTest\n", encoding="utf-8")
            subprocess.run(
                ["git", "add", "gradlew", "app/build.gradle.kts"],
                cwd=root,
                check=True,
            )

            with self.assertRaisesRegex(gate.GateError, "not tracked by Git"):
                gate.validate_repository(root, {})

            subprocess.run(
                ["git", "add", "app/src/test/ExampleTest.kt"],
                cwd=root,
                check=True,
            )
            gate.validate_repository(root, {})

            ignored_fixture = root / "app" / "src" / "test" / "resources" / "local.fixture"
            ignored_fixture.parent.mkdir(parents=True)
            ignored_fixture.write_text("local only\n", encoding="utf-8")
            (root / ".gitignore").write_text("*.fixture\n", encoding="utf-8")
            with self.assertRaisesRegex(gate.GateError, "including ignored inputs"):
                gate.validate_repository(root, {})

    def test_repository_validation_requires_every_test_bearing_jvm_module(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "settings.gradle.kts").write_text(
                'include(":app")\ninclude(":core:alpha")\ninclude(":core:empty")\n',
                encoding="utf-8",
            )
            test_file = root / "core" / "alpha" / "src" / "test" / "AlphaTest.kt"
            test_file.parent.mkdir(parents=True)
            test_file.write_text("class AlphaTest\n", encoding="utf-8")

            with self.assertRaisesRegex(gate.GateError, "Missing tasks"):
                gate.validate_pure_jvm_test_tasks(root, configured_tasks=())

            gate.validate_pure_jvm_test_tasks(
                root,
                configured_tasks=(":core:alpha:test",),
            )

    def test_termux_mode_runs_feasible_unit_tests_without_running_aapt2(self) -> None:
        commands: list[list[str]] = []
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)

            def runner(command: list[str], cwd: Path) -> None:
                commands.append(command)
                if ":app:compileSideloadDebugKotlin" in command:
                    source = gate.termux_r_jar_source(root)
                    source.parent.mkdir(parents=True, exist_ok=True)
                    source.write_bytes(b"generated-r-jar")

            gate.run_gate(
                root,
                mode="termux",
                environment={},
                runner=runner,
            )

            self.assertEqual(
                commands,
                [
                    ["sh", "gradlew", "clean", "--no-parallel"],
                    ["sh", "gradlew", ":app:compileSideloadDebugKotlin", "--no-parallel"],
                    [
                        "sh",
                        "gradlew",
                        ":app:termuxTestDebugUnitTest",
                        *gate.PURE_JVM_TEST_TASKS,
                        "-x",
                        ":app:processSideloadDebugResources",
                        "--no-parallel",
                    ],
                    [
                        "sh",
                        "gradlew",
                        ":app:unitTestClasses",
                        ":app:androidTestClasses",
                        "--dry-run",
                        "--no-parallel",
                    ],
                ],
            )
            self.assertEqual(
                gate.termux_r_jar_destination(root).read_bytes(),
                b"generated-r-jar",
            )

    def test_termux_mode_fails_if_production_compile_did_not_generate_r_jar(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaisesRegex(gate.GateError, "generated debug R.jar"):
                gate.run_gate(
                    Path(directory),
                    mode="termux",
                    environment={},
                    runner=lambda command, cwd: None,
                )

    def test_command_failure_is_not_hidden(self) -> None:
        def failing_runner(command: list[str], cwd: Path) -> None:
            raise subprocess.CalledProcessError(1, command)

        with self.assertRaises(subprocess.CalledProcessError):
            gate.run_gate(
                Path("/repo"),
                mode="standard",
                environment={},
                runner=failing_runner,
            )

    def test_rejects_unknown_mode(self) -> None:
        with self.assertRaisesRegex(gate.GateError, "Unsupported mode"):
            gate.resolve_mode("remote", os.environ)


if __name__ == "__main__":
    unittest.main()
