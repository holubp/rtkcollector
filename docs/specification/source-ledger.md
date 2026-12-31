# Specification Authority And Reconciliation Ledger

Canonical requirements live in docs/specification. User documentation and
Superpowers history explain intent but do not override a later explicit owner
decision. Code is implementation evidence, not permission to weaken a contract.

| Source | Authority and chronology | Reconciliation rule |
| --- | --- | --- |
| RC23 recovery, diagnostics and warning controls | [Accepted design](../superpowers/specs/2026-12-31-rc23-recovery-diagnostics-warnings-design.md) at `afd7312f`, based on RC22 `a66f7e23`; [checkpoint plan](../superpowers/plans/2026-12-31-rc23-recovery-diagnostics-warnings.md). | The newer design governs the proposed contracts where older byte/handle-only recovery, receiver Ack, unraised speech, Verbose disclosure, or warning recall differ. See [draft bindings](traceability.md#rc23-checkpoint-01-draft-bindings). No new formal approval, hosted implementation evidence, manual receipt or publication authorization. |
| Post-RC21 alarms, monitoring and build identity | Design accepted at `d0883b1`; Task 1 draft against plan baseline `210f1f5`. See [design](../superpowers/specs/2026-12-30-post-rc21-alarms-design.md), [plan](../superpowers/plans/2026-12-30-post-rc21-alarms.md) and [visual reference](../superpowers/specs/references/post-rc21-alarms.html). | Later design governs the draft where older alarm output/defaults or warning placement differ. Reference is a visual target, not a normative override or an execution receipt. Design acceptance does not approve any formal digest, review, product implementation, integration or publication. See [draft scope](traceability.md#post-rc21-draft-bindings). |
| 2026-12-27 RC20 contract draft | Owner authorized drafting on a separate development branch after the [Actions baseline](https://github.com/holubp/rtkcollector/actions/runs/52156108702) at `5b05d25`. | Review the [proposed changes](conflict-review.md#rc20-contract-proposal) and [test ownership](traceability.md#rc20-change-impact) separately. This is not human approval of requirement digests, the capability inventory, test results, implementation, integration or publication. |
| 2026-12-12-lossless-exports | Human:holubp replied "Approved" to the RC15 capability map and request to resume publication. Inventory: `sha256:d8c7b34695095a87de23f4467e8215850c87b535c1422b92ecb7159cb7b3eec1`. | Map CompactSessionExports, SessionExportRecovery and Um980ExportReplay to the existing session requirements and classify the checkpoint plan as documentation. No change to normative requirements, evidence status, signing rules or release gates. |
| 2026-11-02-rc12-button-separation-rerelease | Human:holubp explicitly requested "The stopping dialogue should have the two button visually separated" and "Fix that and rerelease R12. Set this as a goal." after the previous RC12 replacement | Authorizes visible action separation in UI-STOP-001 and one further RC12 replacement from d1313d1 to the verified spacing-only follow-up, with exact successor recorded before publication. Preserve every prior source/checksum/build receipt, stable signing and all gates. No unrelated runtime or subsequent tag change is authorized. |
| AGENTS.md and owner instructions | Current repository safety and approval rules | Preserve byte-exact raw recording, service ownership, truthful evidence and human-only approval. |
| 2026-12-27-actions-only-qualification | Owner instruction: GitHub Actions only, development pushes before checks | Supersedes local pre-push and Codespaces instructions. Require full successful CI before integration or release. No change to external PR review, evidence, approval or signing obligations. Formal digest approval is separate. |
| 2026-12-26 mock GPS lifecycle design and plan | Design option B approved for planning | Source for proposed lifecycle requirements; not approval of translated requirement or capability digests, implementation, CI or device evidence. |
| 2026-11-02-rc12-owner-approved-replacement | Human:holubp requested "Update RC12 release with these changes" and selected option 2 after the immutable-tag conflict and both alternatives were explained | Authorizes only the one-time RC12 tag/APK replacement from d56d5d2 to verified d1313d1. Amends RELEASE-SIGN-001 narrowly; retains stable signing and all verification gates. Record old/new source and artifact identities. No other tag replacement or general waiver is approved. |
| 2026-11-02-stop-dialog-adjustments | Human:holubp explicitly requested centered Stop confirmation, visible colored confirmation/gray Cancel, and intact USB recovery/position-loss handling in both phases | Authorizes those exact additions to UI-STOP-001 and their narrow presentation-resource mappings. Existing resource paths remain classified; functional Stop styles/backgrounds/text states are implementation, not ungoverned branding. No timing/authorization change, new release or physical-validation claim is approved. |
| 2026-11-01-astra-stop-timer-repair-normal-gates | Human:holubp approved Astra's written repair with "Go ahead. Also resume goal" after clarifying normal fix/review/pre-push/CI, without an exception | Approves the narrow pure refresh-loop and design-document capability mappings implementing existing UI-STOP-001. Immutable timing, recording isolation and normal release gates remain unchanged; no diagnostic workflow waiver or host-GREEN claim is authorized. |
| 2026-11-01-stop-confirmation-approved-plan-release | Human:holubp approved option 1, then the written design including 1-60/1-120 bounds and lifecycle cancellation, then the checkpointable implementation plan with "Approved. Release new RC. Make it a goal." | Authorizes UI-STOP-001 and the narrowly corresponding capability mappings/implementation and next RC. This records approval of the translated approved contract, not a claim that the owner reviewed digest strings or passed physical-device tests. |
| September assurance work in the main workspace | Existing uncommitted checker, inventory and approval records | Preserve that workspace. Vendor tooling separately; reuse an approval only when its exact digest matches current text. |
| Owner decision 2026-09-23-specification-assurance-approval | Explicit approval of the then-current requirement inventory/capability map | Not approval of later changed text, new requirements or a changed capability inventory. Preserve matching records and retain previous records as history when superseded. |
| Later TLS and RC4 decisions | Both Google Play and sideload support explicitly selected plaintext and normal trusted TLS; no unsafe TLS or automatic downgrade | Current SEC-NTRIP-TLS requirements govern. Do not restore obsolete TLS-only build restrictions or invalid-certificate compatibility modes. |
| RC8/RC9 diagnostics and alarms plans | Later approved behavior and implemented changes | Keep essential logging, configurable alarms and recording isolation. Old diagnostic-disabled language does not disable minimal lifecycle evidence. |
| RC10 USB recovery plan and bugreports | Confirmed crash evidence and current recovery contract | Preserve Stop cancellation, per-attachment consent, stale-result rejection and epoch-fenced recovery. Private captures remain local and are not committed or treated as portable verification artifacts. |
| Current source and tests at e8c1c7e | Implemented RC10 with 1,355 local tests/193 suites and independent USB review | This establishes the recorded local scope only, not full specification approval, host CI or physical-device validation. |
| Current human direction to perform strict checking | Replaces the proposed release-specific waiver | Integrate the framework and resolve findings; do not silently release under the prior RC9 exception. |
| RC10 model 6 supporting-coverage correction | Approved with the RC10 baseline | Preserve runtime source coverage; bind actual documentation/process realization separately to receipts, inventory approval and exact semantic scope. |
| RC10 gap reconciliation | Existing behavior formalized and explicitly owner-approved | Runtime-command safety, supported rates, observed message rates, editor discard, UI throttling/expiry, upload prerequisites, baud ordering and RTCM station decoding are approved revisions, not inferred approvals from code. |
| 2026-10-30-rc10-specification-baseline-approval | Explicit human:holubp approval after the in-chat summary | Approve the named 49 revision digests and capability inventory; preserve 107 prior approvals. It is not a passing test or semantic attestation. |
| 2026-10-30-owner-external-pr-governance | Explicit subsequent owner instruction | GitHub protection/review applies to external PR authors, not owner-authored changes; retain all local, independent-audit, CI and release-verification gates. Do not claim universal protected enforcement. |
| 2026-11-01-p30pro-recording-safety-design-approval and plan approval | Human:holubp approved off-main owned startup, cancellation-safe raw finalization and bounded diagnostics, followed by RC11 after verification | Implement that approved contract without changing receiver-command delays, raw architecture or existing workflow behavior. Private P30 captures and historical inferred exception identity are not portable execution evidence. |
| 2026-11-01-rc11-approved-plan-no-further-approval | Subsequent explicit human:holubp direction: "Ensure that as a part of the goal, the next RC is actually released, without stopping for my approval(s)." | Apply this release-specific authorization to the three canonical requirements derived from the already approved design and their reconciled capability inventory. No further human approval checkpoint is required for that scope; this is not a claim that the owner inspected final digest strings, not authorization for unrelated requirement changes, and not a waiver of independent review, local/host tests, artifact verification or truthful pending device evidence. |

## Restored Contracts

PRODUCT-RX-001, UI-CONSOLE-001 and WF-REPLAY-001 existed in the historical
assurance draft but were absent from the release worktree. Their support-claim,
idle-console and replay-isolation intent is restored for explicit review rather
than silently dropping it from the inventory.

## Evidence And Approval Boundary

Mechanical metadata refresh is not a human approval or test execution. Pending
records remain pending. Unexecuted obligations remain not-run. Source audits,
CI execution, Android runtime checks, private field captures and published APK
verification are distinct evidence types and must not substitute for each other.

Local assurance requires current approvals, capability mappings, receipts,
matrix and exact semantic review. Owner-authored release follows the explicit
owner-governance exception above; it is not universal GitHub-protected compliance.
Main protection was absent at discovery; no setting has been changed. External
PR enforcement must be configured/verified before claiming it is active.

## RC21 Decisions And Candidate Evidence

Decision `2026-12-28-rc21-field-fixes`: `human:holubp` approved the exact six
normative requirement digests recorded in `requirement-approvals.json`.
The independent implementation review of `7de85e1` was a hold, not a pass.
The follow-up review of `7fa4467` also held publication. Subsequent fixes
resolved the remaining owner, picker, factory identity and local cache
findings. Astra xhigh passed full source semantics for
`c6cc2fa6d76e6bca479730a7d7781c63d3f1d38a` with hosted scope
`sha256:821a2a62fdc7da56eaa870f0b18e0ef2eb3cea13cf4fdefc4d6518f818f5cb54`
(860 paths, 176 requirements, 1020 traced pairs).
Pending and blocked receipts were rebound without promoting an evidence
state. The [candidate's hosted CI](https://github.com/holubp/rtkcollector/actions/runs/52397485934)
and the final assurance metadata scope remain separate release gates.

Decision `2026-12-29-rc21-capability-map`: `human:holubp` approved the exact
inventory digest `sha256:d1ea08e4c38e9e06bb4aafe09ffb1289b29b69691474b04a36dea9e7a3fe637e`
in direct response to the request naming that digest. This approves the
inventory, not an assurance result. Do not turn unexecuted physical-device,
upgrade, or publication checks into passing results.

## RC20 Requirement Digests

**Approved by `human:holubp` at `f4f733a`.** Decision: `2026-12-27-rc20-contracts`.
The [decision summary](conflict-review.md#rc20-contract-proposal) groups
the proposed changes. Each ID links to the exact text used by the
[hosted review context](https://github.com/holubp/rtkcollector/actions/runs/52162305865)
at [`52c5cc0`](https://github.com/holubp/rtkcollector/commit/52c5cc003eaf72f534d2a85c0a9f24d15097f58b).
The table covers 20 revisions, four promotions to normative status and ten
new requirements. Any change to a digest needs a new review.

A decision by `human:holubp` on these 34 entries covers only the proposed
requirements. It does not approve the capability inventory, test results,
implementation, merge or release. See [verification ownership](traceability.md#rc20-change-impact).

A separate, later direction from `human:holubp` authorizes Codex to execute
the 22-task plan at `ff77cda` and to bind the final capability-map digest only
to changes strictly necessary to implement or verify those 34 approved
requirements. This is advance authorization of scope, not human inspection
of the final digest. Codex bound the inventory at
`sha256:2c9dfcf1265ec53185440958b2e836ed8e7757432e6305e0a7ea74d1baf626a2`
under `2026-12-27-rc20-contracts-advance-map-scope` on 2026-12-28T02:45:40Z. The timestamp
records the binding, not a new human review. The exact digest was emitted
by the [hosted assurance review context](https://github.com/holubp/rtkcollector/actions/runs/52211638339)
for the post-audit inventory. Comparing with `ff77cda` found 66 added
implementation links, all within the 34 approved IDs, no removed links,
and two tooling classifications for the hosted visual checks. No unrelated
requirement change, waiver of verification, merge to main, tag, or release
was authorized. This binding does not attest to test results, implementation
compliance, field readiness or the independently required safety review.

The [next hosted review context](https://github.com/holubp/rtkcollector/actions/runs/52195249578)
provided the implementation and supporting digests used to refresh 321
pending or blocked receipt bindings. The runtime and supporting realization
were unchanged from that checkpoint; no test, manual or review receipt was
promoted. In particular, the separate Play publication blocker stays blocked.

| Requirement | Change | Subject | Requirement digest |
| --- | --- | --- | --- |
| [`ANDROID-ALARM-005`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/android-runtime.md#L124) | Revise | Alarm Isolation | `sha256:d43b422b4605c027b365738869b17fd6432b2973d5c56a78d6762271e460d9f4` |
| [`ANDROID-CONFIG-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/android-runtime.md#L690) | Revise | Running Configuration Uses A Service-Owned Snapshot | `sha256:6031cc6c6e08192bbb83da2bbe3a366390a8916d7f3b7541659bc0e6d6b70116` |
| [`ANDROID-CORRECTION-005`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/android-runtime.md#L931) | New | Verified Manual Handover | `sha256:df62d578d7df76eebd7f6f62f931e6ef0c86d865b2168d6b1c1bb39e47da8dfc` |
| [`ANDROID-DISCOVERY-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/android-runtime.md#L980) | New | Local Position For Station Ranking | `sha256:673a83761eac26bfc06af215841f389265b2d27ba4a9b3d497da90998807724c` |
| [`ANDROID-DISCOVERY-002`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/android-runtime.md#L1011) | New | Revision-Bound Station Cache | `sha256:41fe2856f0064b0d8806d9ec095ca5ad47900d7a72c6d5f7ce440ee6142e47d7` |
| [`ANDROID-MOCK-003`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/android-runtime.md#L835) | Revise | Mock Provider Publishing Is Observable | `sha256:7371e016ce2e1e60e76ea6d2afccbe661060f2a9495408dfccb7a8b3c7b2d5a1` |
| [`ANDROID-MOCK-004`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/android-runtime.md#L800) | Revise | Mock Location Uses Maximum Safe Public Location Fields | `sha256:e31237c1225e67ccd3f6067c23800346c0ea8b6e1993d033c1ad2b952303ed03` |
| [`ANDROID-RECORDING-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/android-runtime.md#L1046) | New | Solution-Only Recording Failure | `sha256:d3aa05927d7a49f3c0f621712eda652c015dcad102d0b0b73ed21da1c7f0708a` |
| [`ARCH-CORR-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/functional-requirements.md#L117) | Revise | Correction Input Is Recorded Separately | `sha256:135802df40019e9b1b3b391ac1da1bccb56f3e6cfe8f80a9deaeeee322825dc5` |
| [`ARCH-RAW-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/functional-requirements.md#L5) | Revise | Receiver RX Raw Stream Is Authoritative | `sha256:42c1a3708843dc4e8accd651244e6d07bdf4fc64cba7419aecefd0d7aa1c76a7` |
| [`ARCH-RAW-004`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/functional-requirements.md#L78) | Revise | Raw Writes Have A Bounded Flush Window | `sha256:57e12eb22bcfa9667efbe31e88f2d912d38280abbc34d5e345e4dec831ece42d` |
| [`ARCH-WRITER-002`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/functional-requirements.md#L176) | Revise | Finalisation Waits For Writer-Using Workers | `sha256:13e78a823a3e4fb164e62efdd1c6e3c3590d2fc43edf4df682369667a61e819e` |
| [`ARCH-WRITER-003`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/functional-requirements.md#L155) | Revise | Cancellation Preserves Accepted Bytes | `sha256:2e779822f6e12d06b65a26538a9121a1274c231d70a7843faa097440c0069526` |
| [`ARCH-WRITER-004`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/functional-requirements.md#L548) | New | Bounded Independent Solution Writers | `sha256:d6250f682cc5e9965a83b557bee89051f294b8063e689e60ae3682c89fc5b587` |
| [`PLAY-PERM-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/publication-readiness.md#L148) | Revise | Release Manifest Uses Only Release-Justified Permissions | `sha256:fde63fa4026d57d0784c8e159c4cfb8bbaf869146a7e85cf18dfe7a898ee40dc` |
| [`SEC-IMPORT-003`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/security-privacy.md#L176) | Revise | Profile Graph Restore Is One Validated Store Transaction | `sha256:55868f3ff91faa5204234e7b87f4cc189ebc1e6df4eb0698b7c78af2f331e8c5` |
| [`SEC-NTRIP-OWNER-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/security-privacy.md#L333) | New | One Credential Owner Per Physical Dial | `sha256:29c0b14e34998dbcc9e5ab49a32a60aed78973c8df9772cc2c085c19e58ac9e2` |
| [`SESSION-FILES-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/session-artifacts.md#L18) | Revise | Required Artifact Separation | `sha256:3a690c127a43715751add034b9f8bb1e3608e60584747d207a2648bee26148c2` |
| [`SESSION-RTKLIB-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/session-artifacts.md#L223) | Promote | RTKLIB Outputs Are Separate Advisory Artifacts | `sha256:7ab7d801b647d411eb0f53e44075c630d4bc560a4809615001f39b4fcdc2bf58` |
| [`SESSION-SEGMENTS-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/session-artifacts.md#L307) | New | Verifiable Correction Boundaries | `sha256:1abf8ee6feb222034da708c93948fc5e6f6a48d1ae5a12bb23b6edf3f1e89597` |
| [`SESSION-SEGMENTS-002`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/session-artifacts.md#L341) | New | Independent Replay By Accepted Segment | `sha256:6dcce17cda3aace5ea2d6d71665db2212bec395f0c8df4032392628bd0b311bf` |
| [`SESSION-UM980-REPLAY-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/session-artifacts.md#L260) | Promote | Screened UM980 Rover Replay | `sha256:bd0329ee3a6e203f8757da150e7e6bb14bb713a80f17f810b06742d39945c97c` |
| [`UI-DEVICE-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/ui-requirements.md#L24) | Revise | Home USB Presence | `sha256:dc9f88ee1409c5566422de0aaa784b51cf6df5f41571718630940cfb8b8d544a` |
| [`UI-ORDER-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/ui-requirements.md#L863) | New | Independent Profile And Workflow Display Order | `sha256:6d9bdb802f78bd2f82b5e99166741e96dfd0a60dd2b9094b980c0eb82783c78a` |
| [`UI-PROFILE-003`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/ui-requirements.md#L718) | Revise | Profile References Preserve Owner Content | `sha256:4101a3558e2f50ebc8e0215ae4a6f47cffc010e171c8cb341de9e913c331f963` |
| [`UI-SETUP-002`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/ui-requirements.md#L451) | Revise | Settings Set Options Have Explicit Application Policy | `sha256:fd3c3387e271c9bf3beaa50554166fd57c2b8acefa72fe40407647cc39fc5f64` |
| [`UI-SWITCH-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/ui-requirements.md#L901) | New | Nearby Station Selection | `sha256:41701cb8981b983e70b0a805d74f6dc1cc5b7a5e389f71aa1b24298f8a0f63b2` |
| [`WF-BUILTIN-SETTINGS-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/workflows.md#L238) | Revise | Built-In Rover Settings Require Explicit NTRIP Selection | `sha256:1c93de87df5d0243ee820e0abe55b94ca51023b90b39c29fdabca79b737f8c87` |
| [`WF-PROFILE-FILTER-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/workflows.md#L195) | Revise | Device Filter Scopes Profile Selection | `sha256:33cb12e96c5853463d23c99b2b7c422a3e6c0ee349988e035b64324d9a500649` |
| [`WF-ROVER-NTRIP-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/workflows.md#L21) | Revise | Rover With NTRIP To Receiver | `sha256:d7c0281bfb5f6325747156b05a48d26e12a53a188e2c058792a062c1e40010e5` |
| [`WF-ROVER-RTKLIB-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/workflows.md#L38) | Promote | Rover With NTRIP To RTKLIB | `sha256:369ab553f500786f1e9617afcf3f4af92f84662772ea0b5a9f361862df3bbbfd` |
| [`WF-RTKLIB-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/workflows.md#L430) | Promote | In-Phone RTKLIB Is An Optional Engine | `sha256:f98d49f178592c2f8becef75382515b45238d0602bfb1f574366612517840ab0` |
| [`WF-SETTINGS-DEPENDENCY-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/workflows.md#L323) | Revise | Correction Source Owns Its Caster Reference | `sha256:b451fac9f7b68158cab88a02ab12eabaf4573bee4bdd37265494f4980674e05f` |
| [`WF-SOLUTION-001`](https://github.com/holubp/rtkcollector/blob/52c5cc003eaf72f534d2a85c0a9f24d15097f58b/docs/specification/workflows.md#L392) | Revise | Device And RTKLIB Solutions Stay Separately Selectable | `sha256:c783ec7cf2bb949770436cc91dbf6647c1eb7f4ef620f504c09d4ae7e0951ff7` |
