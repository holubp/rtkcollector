"""Validate candidate build identity without executing candidate code."""

import argparse
from datetime import datetime
import json
from pathlib import Path
import re
import zipfile


def validate_identity(label, revision, utc):
    if not isinstance(label, str) or not re.fullmatch(r"(?:development|1\.0(?:-RC[1-9][0-9]*)?)", label):
        raise ValueError("Invalid build label")
    if not isinstance(revision, str) or not re.fullmatch(r"[0-9a-f]{40}", revision):
        raise ValueError("Invalid source revision")
    if not isinstance(utc, str) or not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z", utc):
        raise ValueError("Invalid UTC timestamp")
    try:
        datetime.strptime(utc, "%Y-%m-%dT%H:%M:%SZ")
    except ValueError as exc:
        raise ValueError("Invalid UTC timestamp") from exc
    return {"label": label, "revision": revision, "utc": utc}


def validate_release_tag(tag, allowed_tags):
    if not isinstance(tag, str) or tag not in allowed_tags or not tag.startswith("v"):
        raise ValueError("Unsupported release tag")
    label = tag[1:]
    if not re.fullmatch(r"1\.0(?:-RC[1-9][0-9]*)?", label):
        raise ValueError("Invalid release tag")
    return label


def _record(raw):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError("Duplicate identity field")
            result[key] = value
        return result

    try:
        record = json.loads(raw, object_pairs_hook=unique)
        if not isinstance(record, dict) or set(record) != {"label", "revision", "utc", "flavor", "buildType", "container"}:
            raise ValueError("Invalid identity fields")
        identity = validate_identity(record["label"], record["revision"], record["utc"])
        if record["flavor"] not in ("sideload", "googlePlay") or record["buildType"] not in ("debug", "release") or record["container"] not in ("apk", "aab"):
            raise ValueError("Invalid packaging target")
        if record["container"] == "aab" and (record["flavor"] != "googlePlay" or record["buildType"] != "release"):
            raise ValueError("Unsupported bundle flavor")
        identity.update({key: record[key] for key in ("flavor", "buildType", "container")})
        return identity
    except (UnicodeDecodeError, json.JSONDecodeError, TypeError) as exc:
        raise ValueError("Invalid identity record") from exc


def verify_archive(path, kind, expected):
    asset = {"apk": "assets/rtk-build.json", "aab": "base/assets/rtk-build.json"}.get(kind)
    if asset is None:
        raise ValueError("Unknown archive kind")
    expected = _record(json.dumps(expected))
    if expected["container"] != kind:
        raise ValueError("Container does not match expected identity")
    try:
        with zipfile.ZipFile(path) as archive:
            manifest = "AndroidManifest.xml" if kind == "apk" else "base/manifest/AndroidManifest.xml"
            other_manifest = "base/manifest/AndroidManifest.xml" if kind == "apk" else "AndroidManifest.xml"
            other_asset = "base/assets/rtk-build.json" if kind == "apk" else "assets/rtk-build.json"
            names = archive.namelist()
            if names.count(manifest) != 1 or other_manifest in names or other_asset in names:
                raise ValueError("Wrong or ambiguous container layout")
            matches = [item for item in archive.infolist() if item.filename == asset]
            if len(matches) != 1 or matches[0].file_size > 4096:
                raise ValueError("Missing, duplicate or oversized identity")
            if _record(archive.read(matches[0])) != expected:
                raise ValueError("Build identity mismatch")
    except (OSError, zipfile.BadZipFile, RuntimeError) as exc:
        raise ValueError("Invalid archive") from exc


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="command", required=True)
    create = sub.add_parser("create")
    for arg in ("label", "sha", "utc", "flavor", "build-type", "kind", "output"):
        create.add_argument("--" + arg, required=True)
    verify = sub.add_parser("verify")
    for arg in ("expected", "archive", "kind"):
        verify.add_argument("--" + arg, required=True)
    verify.add_argument("--label", required=True)
    verify.add_argument("--sha", required=True)
    verify.add_argument("--flavor", required=True)
    verify.add_argument("--build-type", required=True)
    args = parser.parse_args()
    if args.command == "create":
        identity = validate_identity(args.label, args.sha, args.utc)
        identity.update(flavor=args.flavor, buildType=args.build_type, container=args.kind)
        identity = _record(json.dumps(identity))
        Path(args.output).write_text(json.dumps(identity, sort_keys=True) + "\n", encoding="utf-8")
    else:
        expected = _record(Path(args.expected).read_bytes())
        if (expected["label"] != args.label or expected["revision"] != args.sha or
                expected["flavor"] != args.flavor or expected["buildType"] != args.build_type or
                expected["container"] != args.kind):
            raise ValueError("Expected identity does not match selected source")
        verify_archive(args.archive, args.kind, expected)


if __name__ == "__main__":
    main()
