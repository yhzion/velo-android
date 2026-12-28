---
name: velo-android-wording-change
description: "Guide to changing or auditing user-visible wording in velo-android (row titles, button labels, descriptions, error sentences, copy toasts): touch points, accessibility duplicate-speech rules, adversarial three-lens review, and verification."
x-omp-provenance:
  generator: learn
  created: 2026-12-13T07:09:55.774Z
  updated: 2026-12-13T09:39:02.147Z
  sessions:
    - 01a26e2f-8322-7685-9dd4-2f8bff61952c
    - 2d73be74-7d62-463b-96f9-cfafe83fcff7
  projects:
    - ~/yhzion/velo-android
---

# Changing and reviewing user-visible wording in velo-android

Guide and verification for changing or exhaustively reviewing user-visible strings: settings row titles, button labels, descriptions, error sentences, and copy toasts.

Record `mode`, `allowed_actions` and `stop_after` separately for the request and each role. An audit is read-only. For a change follow `velo-android-local-gates-and-pr`: one recorded writer per path in a dedicated worktree, never edit or switch shared main or disturb peer work. A small-wave worker stops after edits and scoped tests; a campaign builder follows the assigned handbook brief, not the controller's permissions.

## Structure (check first)

- Labels and saved values are separate. For example, `LastTabClose` has `KeepSession("keep", "Keep")` and `CloseSession("close", "Close")` in `ui/SidebarModel.kt`. Changing only the label has no migration or wire effect.
- Phone-only settings (`phone only, not sent with app.setting`) never affect the wire when saved values change; label changes are even safer.

## Places to change (exhaustive)

1. Screen rows: the first argument of `SettingRow` / `WorkspaceChoice` across `ui/Settings*.kt` and `ui/*Setting.kt` (for example `SettingsAppearance.kt`, `SettingsWorkspace.kt`, `SettingsTerminal.kt`, `SettingsKeyboard.kt`, `SettingsTyping.kt`, `RailPositionSetting.kt`, `OverviewLayoutSetting.kt`, `CapsuleCornerSetting.kt`, `AppUpdateSettings.kt`). `SettingRow` is defined in `ui/theme/Controls.kt`; `WorkspaceChoice` in `ui/SettingsWorkspace.kt` and delegates to `SettingRow`.
2. Search entries: `ui/SettingsSearch.kt` `SettingEntry(title, ko, ..., words = "...")`. The Korean `ko` field is a synonym alias, so it may remain even if it no longer matches the new title. Keep `section`, `subsection`, `subtitle`, and `words` in sync where they repeat the title.
3. Enum labels: `label` fields in `SidebarModel.kt`, `RailPositionSetting.kt`, `PaneStash.kt`, `TypingFeel.kt`, and similar files.
4. KDoc references: old titles in `AppController`, `Sidebar`, `Workspace`, and model comments. Do not touch path notation such as "Appearance › Interface ›" (a file-wide convention); change only the title.
5. The matching row in `docs/settings-design.md`.
6. Supply a user-facing sentence under `## Unreleased` in `CHANGELOG.md`. If the controller owns that path, hand off the sentence for inclusion before the gate; a wave is not a waiver.

## Error sentences, copy toasts, duplicate speech (2026-12-13, #979 measurements)

- Unify error sentences: full sentences with Velo as the subject use the contraction `Velo couldn't …`. Chips and status values (`Doesn't work`, `Can't connect`, `Can't be read right now`) are not sentences; leave them unchanged. The screen prefixes `Error: `, so do not put that prefix inside the sentence.
- Copy toast: `CopyFeedback` stores the copy-target key together with the words, and `note(what): String?` returns both the display condition and the words. When a row has two copy buttons (key line / install command), the key id alone cannot distinguish them; pass words per `KeyAction` to `done(id, words)`. Making `CopiedNote` / `WithCopiedNote` take `words: String?` instead of `shown: Boolean` prevents visibility and text from drifting apart.
- Duplicate-speech badge: clear the dot's contentDescription when the summary text is actually rendered. The expanded Settings navigation uses `chevrons = false` and has no summary, so the dot must speak the name there (`.semantics { if (!chevrons) contentDescription = … }`). Silence it only on collapsed cards, where a summary is rendered.

## Tests affected by wording

- `AppearancePagesTest`: hard-coded contentDescription → update to the new label. `uncut(... it.label)` derives from the enum and follows automatically.
- `SettingsSearchReachTest`: title → route mapping.
- `SegmentCellTest`: uses the wrapping geometry premise (width, scale) of real labels. If a label becomes shorter, the premise can turn vacuous; re-establish it with a long dummy label and state in KDoc that "the real label fits on one line".
- The server key passed to `rexSettingsRoute(settings("interface", "..."))` is a wire key; do not change it.
- Silent-dot assertion: `assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))`. The `SemanticsNodeInteraction.assert` extension requires `import androidx.compose.ui.test.assert` (without it compilation fails with `Unresolved reference 'assert'`).

## Exhaustive review (adversarial three lenses)

Verified procedure for "wording review" requests (HISTORICAL measurement, 2026-12-13: 77 findings → P1 6, P2 33):

1. Have the controller extract an inventory: first arguments of `SettingRow` / `WorkspaceChoice` / `SwitchRow` / `GroupHeader`, caption constants, enums `(saved, label)`, `VeloDialog` / questions / toasts, `SettingsCatalog` (title + Korean aliases + words), and contentDescription. Record the style baseline, source head and exclusions for files peers are editing. In read-only mode keep the inventory and report in memory.
2. Use three independent lenses on that snapshot: grammar and sentence quality; terminology and consistency; accessibility, documentation and search. If dispatch is authorized, select available independent reviewers at runtime. Each brief permits reading only the named inputs and stops with a final message (P1/P2/P3, `file:line`, `[INFERENCE]`, and a no-defect section). For formal campaign reviews follow `reviews/REVIEW-WORKPOOL.md` instead: one item at a time, controller saves the unchanged final review.
3. The controller re-checks every claim directly in the code. HISTORICAL: lens claims were almost always true; line offsets drifted (`:131` → `:122`).
4. Consolidate into confirmed P1/P2, policy decisions, and record-only items (past CHANGELOG entries, dated specs). Return the report; write it outside the repo only if assigned.
5. Known recurrence path: `SettingsSearch.kt` holds literal copies of screen captions (four groups). When changing a caption, consolidate the sources into a shared constant.

## Verification

- The `rg "old wording"` sweep covers `app/src/main` and all of `app/src/test`, not main only. Screen-string assertions live outside screen files (measured 2026-12-13: three `TailnetControlPathTest` assertions were missed by a main-only sweep and caught by the test sweep). Allowed remainders are only `SegmentCellTest` dummy labels, past CHANGELOG entries, and dated specs under `docs/superpowers/specs/`.
- For implementation only, run affected classes serially under **Gate scheduling and evidence** in `velo-android-local-gates-and-pr` (JDK 25, not the shell's 17). Preserve the XML for each run before the next. The full suite still runs once on the pushed head; it is not a reviewer task.
- HISTORICAL measurement (2026-12-13): 4,158 tests, 0 failures, about 12 minutes for the full suite.
- HISTORICAL examples (2026-12-13): "Closing last tab" → "Session on last tab closed", buttons Keep/Close; 7 classes, 41 tests passed. That afternoon's P1-six plus search-copy constant round: 6 classes, 93 tests passed.
