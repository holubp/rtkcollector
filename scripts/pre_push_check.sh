#!/bin/sh
set -eu

# Historical filename retained for the repository's checked input inventory.
# Both lanes and the independent full specification step are mandatory in CI.
if [ "${GITHUB_ACTIONS:-}" != true ]; then
    echo "Push a development branch for GitHub Actions qualification; no local builds." >&2
    exit 2
fi

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$ROOT"

case "${1:-}" in
    android)
        exec python3 tools/check_android_test_compilation.py --root "$ROOT" --mode standard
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

echo "Checking the Android test-compilation gate itself..."
PYTHONDONTWRITEBYTECODE=1 PYTHONPATH="$ROOT/tools${PYTHONPATH:+:$PYTHONPATH}" \
    python3 -m unittest discover \
    -s tools \
    -p 'test_check_android_test_compilation.py' \
    -v

echo "Checking formal specification consistency..."
python3 tools/check_spec_requirements.py docs/specification

echo "Checking stable sideload signing..."
python3 -m unittest discover -s tools -p 'test_sign_sideload_apk.py' -v

echo "Checking bundled alarm sounds..."
python3 -m unittest discover -s tools -p 'test_generate_alarm_sounds.py' -v

echo "Checking recording alarm foreground declarations..."
python3 -m unittest discover -s tools -p 'test_alarm_manifest.py' -v

echo "Checking specification assurance tooling..."
PYTHONDONTWRITEBYTECODE=1 PYTHONPATH="$ROOT/tools${PYTHONPATH:+:$PYTHONPATH}" \
    python3 -m unittest discover -s tools -p 'test_spec*.py' -v

echo "Repository contract tests passed; the full specification check is a separate step."
