"""Contract for pure packaging-identity validation and ZIP verification.

verify_build_identity.validate_identity(label, revision, utc) returns a mapping
with exactly those three fields or raises ValueError. verify_archive(path,
kind, expected) returns None on success and raises ValueError on any invalid,
missing, duplicate, or mismatched identity. kind is explicitly 'apk' or 'aab'.
validate_release_tag(tag, allowed_tags) returns the label with only its leading
'v' removed, or raises ValueError. None of these interfaces reads environment
variables or executes archive contents.
"""

import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from verify_build_identity import validate_identity, validate_release_tag, verify_archive


SHA = "0123456789abcdef0123456789abcdef01234567"
RC23_SHA = "9f8e7d6c5b4a39281716151413121110ffeeddcc"
UTC = "2026-12-30T12:34:56Z"
IDENTITY = {"label": "1.0-RC20", "revision": SHA, "utc": UTC,
            "flavor": "sideload", "buildType": "release", "container": "apk"}


class BuildIdentityVerificationTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.archive = Path(self.tmp.name) / "candidate.zip"

    def write_archive(self, entries):
        with zipfile.ZipFile(self.archive, "w") as archive:
            if not any(name.endswith("AndroidManifest.xml") for name, _ in entries):
                manifest = ("base/manifest/AndroidManifest.xml"
                            if any(name.startswith("base/") for name, _ in entries)
                            else "AndroidManifest.xml")
                archive.writestr(manifest, "synthetic manifest")
            for name, value in entries:
                archive.writestr(name, value)

    @staticmethod
    def encoded(identity):
        return json.dumps(identity)

    def test_valid_identity_and_distinct_release_labels(self):
        for label in ("1.0-RC19", "1.0-RC20", "development"):
            with self.subTest(label=label):
                self.assertEqual(
                    {"label": label, "revision": SHA, "utc": UTC},
                    validate_identity(label, SHA, UTC),
                )

    def test_invalid_packaging_inputs_are_rejected(self):
        for label, revision, utc in (
            ("1.0-RC20\nInjected: value", SHA, UTC),
            ("v1.0-RC20;unexpected", SHA, UTC),
            ("1.0-RC20", "abcd", UTC),
            ("1.0-RC20", "g" * 40, UTC),
            ("1.0-RC20", SHA, "2026-02-30T12:34:56Z"),
            ("1.0-RC20", SHA, "2026-12-30T12:34:56+01:00"),
        ):
            with self.subTest(label=label, revision=revision, utc=utc):
                with self.assertRaises(ValueError):
                    validate_identity(label, revision, utc)

    def test_release_tag_requires_exact_allowlist_membership(self):
        allowed = {"v1.0-RC19", "v1.0-RC20", "v1.0"}
        self.assertEqual("1.0-RC20", validate_release_tag("v1.0-RC20", allowed))
        for tag in ("v1.0-RC21", "v1.0-RC20-extra", "v1.0-RC20\n", "1.0-RC20"):
            with self.subTest(tag=tag):
                with self.assertRaises(ValueError):
                    validate_release_tag(tag, allowed)

    def test_valid_apk_and_aab(self):
        for kind, asset in (("apk", "assets/rtk-build.json"),
                            ("aab", "base/assets/rtk-build.json")):
            with self.subTest(kind=kind):
                identity = {**IDENTITY, "container": kind,
                            "flavor": "googlePlay" if kind == "aab" else "sideload"}
                self.write_archive([(asset, self.encoded(identity))])
                self.assertIsNone(verify_archive(self.archive, kind, identity))

    def test_rc23_release_identity_archive_matches_exact_source(self):
        expected = {**IDENTITY, "label": "1.0-RC23", "revision": RC23_SHA}
        self.write_archive([("assets/rtk-build.json", self.encoded(expected))])
        self.assertIsNone(verify_archive(self.archive, "apk", expected))

        for field, value in (("label", "1.0-RC22"), ("revision", "a" * 40)):
            with self.subTest(field=field):
                self.write_archive([("assets/rtk-build.json", self.encoded({**expected, field: value}))])
                with self.assertRaises(ValueError):
                    verify_archive(self.archive, "apk", expected)

    def test_packaged_development_identity(self):
        identity = {**IDENTITY, "label": "development"}
        self.write_archive([("assets/rtk-build.json", self.encoded(identity))])
        self.assertIsNone(verify_archive(self.archive, "apk", identity))

    def test_debug_is_bound_to_debug_not_release(self):
        identity = {**IDENTITY, "label": "development", "buildType": "debug"}
        self.write_archive([("assets/rtk-build.json", self.encoded(identity))])
        self.assertIsNone(verify_archive(self.archive, "apk", identity))
        with self.assertRaises(ValueError):
            verify_archive(self.archive, "apk", {**identity, "buildType": "release"})

    def test_reject_duplicate_fields_and_invalid_expected_identity(self):
        self.write_archive([("assets/rtk-build.json", self.encoded(IDENTITY))])
        with self.assertRaises(ValueError):
            verify_archive(self.archive, "apk", {**IDENTITY, "revision": "bad"})
        duplicate = '{"label":"1.0-RC20","label":"1.0-RC19","revision":"' + SHA + '","utc":"' + UTC + '"}'
        self.write_archive([("assets/rtk-build.json", duplicate)])
        with self.assertRaises(ValueError):
            verify_archive(self.archive, "apk", IDENTITY)

    def test_mismatch_in_any_field_is_rejected(self):
        changes = {"label": "1.0-RC19", "revision": "a" * 40,
                   "utc": "2026-12-30T12:34:57Z", "flavor": "googlePlay",
                   "buildType": "debug", "container": "other"}
        for kind, asset in (("apk", "assets/rtk-build.json"),
                            ("aab", "base/assets/rtk-build.json")):
            for key, value in changes.items():
                with self.subTest(kind=kind, field=key):
                    expected = {**IDENTITY, "container": kind,
                                "flavor": "googlePlay" if kind == "aab" else "sideload"}
                    changed = "sideload" if key == "flavor" and kind == "aab" else value
                    self.write_archive([(asset, self.encoded({**expected, key: changed}))])
                    with self.assertRaises(ValueError):
                        verify_archive(self.archive, kind, expected)

    def test_wrong_layout_legacy_missing_and_invalid_records_are_rejected(self):
        fixtures = (
            ("apk", [("base/assets/rtk-build.json", self.encoded(IDENTITY))]),
            ("aab", [("assets/rtk-build.json", self.encoded(IDENTITY))]),
            ("apk", [("AndroidManifest.xml", "legacy")]),
            ("apk", [("assets/rtk-build.json", "not json")]),
            ("apk", [("assets/rtk-build.json", self.encoded({"label": "1.0-RC20"}))]),
            ("apk", [("assets/rtk-build.json", self.encoded({**IDENTITY, "revision": "bad"}))]),
            ("apk", [("assets/rtk-build.json", self.encoded(IDENTITY)),
                     ("assets/rtk-build.json", self.encoded(IDENTITY))]),
        )
        for kind, entries in fixtures:
            with self.subTest(kind=kind, entries=entries):
                self.write_archive(entries)
                with self.assertRaises(ValueError):
                    verify_archive(self.archive, kind, {**IDENTITY, "container": kind,
                                                       "flavor": "googlePlay" if kind == "aab" else "sideload"})

    def test_wrong_flavor_or_container_cannot_be_substituted(self):
        self.write_archive([("assets/rtk-build.json", self.encoded(IDENTITY))])
        with self.assertRaises(ValueError):
            verify_archive(self.archive, "apk", {**IDENTITY, "flavor": "googlePlay"})
        with self.assertRaises(ValueError):
            verify_archive(self.archive, "aab", {**IDENTITY, "container": "aab", "flavor": "googlePlay"})
        with self.assertRaises(ValueError):
            verify_archive(self.archive, "apk", {key: value for key, value in IDENTITY.items() if key != "buildType"})

    def test_ambiguous_container_is_rejected(self):
        self.write_archive([("assets/rtk-build.json", self.encoded(IDENTITY)),
                            ("base/assets/rtk-build.json", self.encoded(IDENTITY))])
        with self.assertRaises(ValueError):
            verify_archive(self.archive, "apk", IDENTITY)

    def test_invalid_archive_and_kind_are_rejected(self):
        self.archive.write_bytes(b"not a zip")
        with self.assertRaises(ValueError):
            verify_archive(self.archive, "apk", IDENTITY)
        self.write_archive([("assets/rtk-build.json", self.encoded(IDENTITY))])
        with self.assertRaises(ValueError):
            verify_archive(self.archive, "other", IDENTITY)


if __name__ == "__main__":
    unittest.main()
