#!/bin/sh
set -eu

# Historical filename retained for the repository's checked input inventory.
# Both lanes and the independent full specification step are mandatory in CI.
if [ "${GITHUB_ACTIONS:-}" != true ]; then
    echo "Push a development branch for GitHub Actions qualification; no local builds." >&2
    exit 2
fi

ROOT=${GITHUB_WORKSPACE:?Missing Actions checkout}
cd "$ROOT"

case "${1:-}" in
    android)
        exec python3 "$RUNNER_TEMP/tools/check_android_test_compilation.py" --root "$ROOT" --mode standard
        ;;
    assurance) ;;
    *)
        echo "Expected the android or assurance lane; neither alone qualifies a candidate." >&2
        exit 2
        ;;
esac

echo "Checking pending diff formatting..."
git diff --check
git diff --cached --check

echo "Checking formal specification consistency..."
python3 tools/check_spec_requirements.py docs/specification

# unittest discovery alone exits successfully for an empty selection.
python3 -B - <<'PY'
from pathlib import Path
import os
import unittest

required = {
    "test_check_android_test_compilation.py", "test_compare_diagnostic_load.py",
    "test_sign_sideload_apk.py",
    "test_generate_alarm_sounds.py", "test_alarm_manifest.py",
    "test_verify_build_identity.py",
    "test_spec_assurance.py", "test_spec_check.py", "test_spec_review_handoff.py",
    "test_spec_semantic_ledger.py", "test_spec_supporting_coverage.py",
    "test_spec_supporting_security.py",
}
required.update(p.name for p in Path("tools").glob("test_spec*.py"))
suite = unittest.TestSuite()
for module in sorted(required):
    directory = (Path(os.environ["RUNNER_TEMP"]) / "tools"
                 if module == "test_verify_build_identity.py" else Path("tools"))
    tests = unittest.TestLoader().discover(str(directory), pattern=module)
    if not tests.countTestCases():
        raise SystemExit(f"Empty or missing required suite: {module}")
    suite.addTests(tests)
result = unittest.TextTestRunner(verbosity=2).run(suite)
if not result.wasSuccessful() or result.skipped:
    raise SystemExit("Required contract tests failed or skipped")
PY

echo "Repository contract tests passed; the full specification check is a separate step."
