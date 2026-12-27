# Contributing

RtkCollector uses a specification-first workflow.

Agentic coding contributors should also read [AGENTS.md](AGENTS.md). It
summarises repository-specific guardrails, Superpowers workflow usage and
validation expectations for coding agents.

Before implementing non-trivial behaviour:

1. Update the relevant document under `docs/`.
2. Keep receiver-driver API contracts and session-format documentation aligned
   with code.
3. Add focused tests before production code for reusable Kotlin interfaces,
   data models, parsers and protocol helpers.
4. Avoid maps, GIS editing, shapefile handling, RTKLIB integration, Android PPP
   solving and full NTRIP caster implementation in bootstrap work.
5. Preserve the rule that raw capture is authoritative and parser failures must
   not block recording.

## Development and promotion

1. Use a dedicated `codex/<topic>`, `dev/<topic>` or `test/<topic>` branch.
   Inspect the tracked diff and `git status --short --ignored` for missing
   fixtures and gate scripts. Commit all required test inputs, including
   reviewed synthetic fixtures, never private recordings or secrets.
2. Push the branch, even for an intentionally failing test. GitHub Actions is
   the only automated test and build host. No tablet build, local pre-push
   test command, Codespace or self-hosted runner is required or permitted.
3. Inspect **Android / Kotlin Bootstrap** for that commit in Actions. Check
   the actual failing assertion on RED. For GREEN, check the reports and
   job outcomes, not just a successful compile. Approval or review failures
   must be fixed, not waived. Repeat on each changed candidate.
4. Before integration into `main` or `integration/**`, require a successful
   `build` aggregate for the exact proposed tree: use the current PR merge
   result, or fast-forward only to a tested commit. If the base or candidate
   changes, requalify the new result. Never push untested integration changes
   and rely on the subsequent run. External PRs additionally require the
   trusted-base specification check and owner review.
5. Before tagging or publication require the same successful checks on the
   exact release SHA and all release approvals. The sideload workflow repeats
   qualification before signing. A development push never authorizes release.

Pull requests should explain whether they affect byte-exact capture,
background recording, receiver commands, session file compatibility or
correction routing.
