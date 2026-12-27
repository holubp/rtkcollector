# Assurance Conflict Review

## RC20 Contract Proposal

**Requirement text approved.** The owner approved the 34 exact revisions
at `f4f733a`. The green qualification baseline remains `5b05d25`; the
decision does not approve the implementation, inventory, test results
or promotion. The [traceability table](traceability.md#rc20-change-impact)
links each change to its acceptance cases.

| Decision | Proposed rule and limit |
| --- | --- |
| Raw capture | Keep byte-exact RX by default. Only an explicit M8T phone-only RTKLIB output profile can omit both inputs. Never enable omission via migration. Count receipt independently of storage; preserve command TX. Disable regeneration when required inputs are absent. |
| Recording failure | Loss of all viable solution-only outputs is a persistent failure, not a successful recording or a reason to interrupt live positioning. Raw write failure remains fatal. Bound each pending solution queue at 256 KiB and flush dirty output at 256 KiB or 2 s. A timed-out owner keeps its lease. |
| Optional solver | Promote the two RTKLIB workflow and two session contracts. Keep unrelated workflows independent. Use one global file preference for all live and offline jobs. Preserve previous unselected results. RTKLIB preferred mock, displayed fix and saved receiver track have distinct source rules. Huawei API 29 omits extras by default as a precaution, not a proven reboot fix. |
| Setup | Five M8T presets, explicit correction destination, portable v3 format and eleven display orders. No configuration array sorting or receiver changes. Preserve locks, user copies, remembered selection policy and valid same-ID edits. |
| Nearby stations | Default All within locks. Rank physical RTCM3 stations locally. Opt-in foreground approximate phone position, non-mock and at most 30 s old, is for distance only. Refresh missing or 24-hour-old tables, at most 1 MiB per response. No automated roaming, new GGA, VRS/NEAR switching or upload changes. |
| Selection | Permit a temporary whole-owner reference for discovery, not a new saved profile or partial override. Save and Select are independent. Distinguish the live service receipt from next Start. Keep ordinary typed profile edits and credential isolation intact. |
| Live handover | Close before dialing. Each candidate and one restoration get a separate 20 s monotonic window including negotiation, 256 KiB maximum probe, age at most the lower of route limit and 15 s, future skew at most 1 s. Check current UTC and independently qualified rover time up to 5 s old. No routing of rejected bytes. |
| Replay | Version 1 correction-segments.jsonl records every physical attempt, decision, byte range and RX ownership. Integrity-check original inputs and index, solve each accepted span independently; no stitching across gaps or destructive failed regeneration. |
| UI | Replace literal Home status text with accessible icon A. Require revised nearby-stations layout A, native captures, both themes, equal visible row counts and 2 dp tolerances at the specified reference sizes. |

These are proposed behavior and limit decisions. Internal class names, worker
implementation, test harness and sharding may vary without weakening them.
Keep existing project instructions in force until approval. Do not copy
forward a human approval or semantic conclusion. The current capability map
identifies existing integration points only; rebind it to actual code and
obtain separate approval once the implementation paths exist.

## RC10 History

## Resolved By Existing Owner Decisions

- Current SEC-NTRIP-TLS requirements govern explicit plaintext and system-trusted
  TLS in both distribution variants. Historical TLS-only publication restrictions
  and unsafe-TLS proposals are not restored by importing assurance records.
- Essential runtime logging is always present independently of optional verbose
  diagnostics. Old disabled-diagnostics wording is not permission to suppress it.
- USB recovery and alarms use the current RC10/RC9 contracts, not the weaker
  September reconnect wording. Private bugreports establish discovery evidence,
  not a claim that the RC10 hardware fix has been field-validated.
- Canonical formal requirements remain separate from user workflow documentation.

## Approved Baseline

The 49 exact revised/new requirement digests and capability inventory were
explicitly approved by human:holubp under
`2026-10-30-rc10-specification-baseline-approval`. The 107 unchanged approvals
retain their prior references. No test result or project attestation is inferred
from that approval; a subsequent contract edit would need a new exact approval.

## Pending Evidence And Enforcement

- Android runtime/physical receiver/provider checks cannot be inferred from the
  Termux compile and JVM test results.
- The code-level USB review is not an exact full-project semantic attestation.
- The owner subsequently restricted GitHub protection to externally authored PRs
  under `2026-10-30-owner-external-pr-governance`. Owner-authored RC10 does not
  require a second GitHub reviewer or universal protection. External PRs still
  require trusted-base checks and owner review. No repository setting has been
  changed; technical enforcement must not be claimed until actually configured.

These items remain explicit limitations on the corresponding claims. The owner
exception applies only to GitHub governance, not tests or release verification.
Unexecuted evidence must not be recategorized as passed or not applicable.
