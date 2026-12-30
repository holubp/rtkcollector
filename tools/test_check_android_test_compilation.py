import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import check_android_test_compilation as gate


class AndroidTestCompilationGateTest(unittest.TestCase):
    def test_assurance_requires_both_discovery_roots(self) -> None:
        root = Path(__file__).resolve().parents[1]
        script = (root / "scripts/pre_push_check.sh").read_text()
        driver = script.split("python3 -B - <<'PY'\n", 1)[1].split("\nPY\n", 1)[0]
        modules = (
            "test_check_android_test_compilation.py", "test_sign_sideload_apk.py",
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
        for job in ("kotlin-tests", "assurance"):
            header = jobs.split(f"\n  {job}:\n", 1)[1].split("steps:", 1)[0]
            self.assertNotIn("needs:", header)
        self.assertIn('run: sh "$RUNNER_TEMP/scripts/pre_push_check.sh" android', jobs)
        self.assertIn('run: sh "$RUNNER_TEMP/scripts/pre_push_check.sh" assurance', jobs)
        self.assertIn("needs: [kotlin-tests, assurance, native, release-variant, debug-apk, visual-reference, visual-comparison]", jobs)
        self.assertIn("needs: [kotlin-tests, visual-reference]", jobs)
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

    def test_aggregate_rejects_missing_or_unsuccessful_jobs(self) -> None:
        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/android.yml").read_text()
        aggregate = workflow.split("\n  build:\n", 1)[1]
        self.assertIn("if: always()", aggregate)
        self.assertIn("join(needs.*.result, ' ')", aggregate)
        command = aggregate.split("run: ", 1)[1].splitlines()[0]
        for status in ("success", "skipped", "cancelled", "failure", ""):
            with self.subTest(status=status):
                results = ("success success success success success success " + status).strip()
                run = subprocess.run(["sh", "-c", command], env={"RESULTS": results})
                self.assertEqual(run.returncode == 0, status == "success")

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
