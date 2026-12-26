# Receiver Firmware Implementation Plan

> **For agentic workers:** Use superpowers:subagent-driven-development.

**Goal:** Give operators accurate idle USB status and a safe version check.

**Architecture:** Keep USB ownership separate from pure protocol decoding and
the public directory lookup. Activity handles UI state, not recording.

**Tech stack:** Android, Kotlin, Compose, JUnit, HTTPS.

**Spec:** [Approved design](../specs/2026-12-26-receiver-firmware-design.md)

## Global Constraints

No receiver mutation, no polling during service ownership, no automatic network
access, no firmware downloads. Keep device identifiers local.

## Review Focus

Wrong USB device, queued stale results, split or corrupt frames, concurrent
Start, and misleading archive matches must fail safely.

## Checkpoints

- [x] UI-DEVICE-001: test absent, unmatched, matching and busy states. Wire
  MainActivity selection and lifecycle refresh to HomeDashboard.
- [x] UI-FIRMWARE-001: in receiver/FirmwareProtocol.kt test first and decode
  split UM980 VERSIONA and u-blox MON-VER frames amid noise. Reject bad
  checksums, unrelated messages and generic profiles.
- [x] In receiver/FirmwareArchive.kt test package filtering, compatible series,
  numeric ordering and malformed listings. Limit response size and timeout.
- [x] In receiver/FirmwareQuery.kt test USB exclusion, failure and release.
  Bind ui/receiver/FirmwareScreen.kt to SettingsHub and MainActivity. Discard
  stale results on disconnect or profile changes.
- [x] Update user instructions and assurance records. Remaining hardware checks
  are listed in the user workflow and plan tracker.

Verification before push: focused JVM tests, sh scripts/pre_push_check.sh and
independent review. Clean-host CI and physical receiver checks are separate.
