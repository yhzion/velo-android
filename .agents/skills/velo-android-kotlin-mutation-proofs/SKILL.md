---
name: velo-android-kotlin-mutation-proofs
description: "Bash mutation-proof harness for new or changed Kotlin/Compose tests in Velo campaign leaves: mutate one line, run the target test class, restore the file from HEAD and prove it with md5, and log under patches/<n>/"
x-omp-provenance:
  generator: manage_skill
  created: 2026-12-12T08:11:02.238Z
  updated: 2026-12-12T10:10:35.659Z
  sessions:
    - fe4b21e6-b830-4fa9-9556-a5c822d103d4
    - 04d60add-a50a-4613-8ec6-49949419b816
  projects:
    - ~/yhzion/velo-wt/917-settings-tokens
    - ~/yhzion/velo-wt/918-settings-shell
---

# Mutation proof harness for Velo Kotlin leaves

HANDBOOK §4 (`~/yhzion/velo-campaign-629/open-issues/HANDBOOK.md`) states: "A test proves nothing until it has failed." For every test added or changed in a leaf, run a one-line mutation that breaks what the test guards, verify the test fails, and restore the file exactly.

## Preparation

- Commit first. Restoration is checked against `git show HEAD:<file>`, so uncommitted changes have no baseline.
- **Never run the harness while uncommitted edits exist.** The harness's `git checkout -- <file>` silently erases them (HISTORICAL 2026-12-12, #918: running only M16 reverted an escape simplification fix). Keep the order edit → commit → mutate.
- Store scripts and logs in `~/yhzion/velo-campaign-629/patches/<n>/`. Complete examples are `patches/917/mutate-917.sh` (34 mutations) and `patches/918/mutate-918.sh` (23 mutations; HISTORICAL: about 3 minutes), with logs in `mutations.log`.
- Bind results to the final head. Repeat if the head changes. An unchanged push alone does not invalidate immutable evidence for that commit. Run in a clean, exclusive probe tree, never in a tree being reviewed.

## Procedure (one mutation)

1. Assert the original text occurs in exactly one place and replace only that occurrence (python replacement, `count == 1`). Pass multi-line replacements through bash `$'...\n...'`.
2. Run the classes that could observe the change through `bash ~/yhzion/velo-campaign-629/gate.sh "$PWD" classes <Class> [<Class> ...]`. Preserve the printed evidence directory even on failure. A missing or incomplete run is not a caught mutation.
3. Judge failure: a `... FAILED` line must exist. A `^e: file:` compile error in the log does not count as caught.
4. Restore with `git checkout -- <file>`. Verify `md5sum <file>` equals `git show HEAD:<file> | md5sum`.
5. Log one line (`RESULT <name>: CAUGHT; failed: <test>`) with the restored md5.
6. At the end confirm `git status --short` is empty.

## Interpreting a NOT CAUGHT mutation

NOT CAUGHT means either the test is weak or the code repeats something the framework already does (dead code). If it is dead code, delete the code and add a commit (HISTORICAL #918: removed KeyUp tracking Compose already filters, and a focus re-request).

## Test-result summary script traps

- If the summary script reads `app/build/test-results/testDebugUnitTest/*.xml`, delete those XMLs before the run. A compile failure leaves the previous run's XMLs behind and reports false results.
- `e: Incremental compilation failed: PersistentEnumerator storage corrupted` is an incremental-cache warning and the build continues. Judge by gradle exit code and `^e: file:` lines.

## Measured traps (HISTORICAL 2026-12-12, #917)

- Under `set -u`, using `$name` in the same `local` statement (`local name="$1" … log="$OUT/mut-$name.log"`) dies as "unbound variable" because it is not set yet. Put `log=` in its own `local` statement.
- An apostrophe in a Kotlin comment (`sheet's`) breaks bash single-quoted strings. Pick an apostrophe-free substring and make the replacement target unique.
- Deleting a line can break syntax, which is not a caught mutation. For example, deleting `.then(if (c) Modifier.border(…) else Modifier),` breaks the argument list; replace that spot with `.then(Modifier),`.
- Extract the failure message only from XML written in this run (`find … -newer <marker>`). Otherwise a previous mutation's failure XML leaks into the message.
- A pixel test that reads the expected color from the same token the code draws with still passes if the token value changes; separate contrast/fixed tests hold the token value.
- A Compose test helper that changes state through repeated calls while reading its own parameter inside a lambda measures only the first value. Read the state object inside the lambda instead.
