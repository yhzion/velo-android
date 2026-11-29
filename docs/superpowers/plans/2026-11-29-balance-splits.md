# Balance Splits Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One command, `Balance Splits`, gives every tiled pane of the shown tab the same area (#324).

**Architecture:** A pure Zig rule (`native/src/rex/Balance.zig`) lists the borders of a layout tree whose ratio is not the equal-area one. The core takes a new app op `balanceSplits` for a window, runs the rule on that window's tiled layout from its view, and sends one `session.resize_pane` per border. Kotlin lists the item in the pane menu and the palette and sends the op.

**Tech Stack:** Zig 0.17.1 (std only) in `native/`, Kotlin + Jetpack Compose in `app/`.

**Spec:** `docs/superpowers/specs/2026-11-29-balance-splits-design.md`

## Global Constraints

- Label, everywhere: `Balance Splits`.
- Rule: a split's ratio is `leaves(first) / (leaves(first) + leaves(second))`, counting every tiled pane under a side whatever its direction.
- A border goes out only when `|ratio - target| > 0.001`.
- `before` = the first side's last pane, `after` = the second side's first pane; `direction` is `"vertical"` for a column split (`column == true`), else `"horizontal"`.
- Enabled: connected, two or more tiled panes, the tab not zoomed. Listed only with two or more tiled panes.
- Business logic in Zig; Kotlin only lists, enables and sends (`velo-native-first`).
- CHANGELOG entry under `## Unreleased` / `### Added`, at most 200 characters after `- `.
- Build and tests: `cd native && zig build test`; `ANDROID_HOME=$HOME/Android/Sdk gradle :app:assembleDebug :app:testDebugUnitTest` (no `./gradlew` in the repo).

## Review Focus

1. A zoomed tab: the core sends nothing even if the op arrives (a stale menu), and both items are disabled.
2. Floating panes: they are not counted in the leaf total and get no command; a tab with one tiled pane and floating ones lists no item.
3. A window id the view no longer holds (the tab closed between tap and op): nothing goes out, no crash.
4. An already balanced tab, including ratios stored as `f32` that differ from the `f64` target by rounding: nothing goes out.
5. Unbalanced nested splits of both directions in one tree: each border is named by the right pair of blocks.

---

### Task 1: The equal-area rule

**Files:**
- Create: `native/src/rex/Balance.zig`
- Modify: `native/src/tests.zig` (add `_ = @import("rex/Balance.zig");` with the other rex imports)

**Interfaces:**
- Consumes: `model.Layout` (`native/src/rex/model.zig:10`).
- Produces:
  - `pub const Border = struct { before: model.Id, after: model.Id, column: bool, ratio: f64 };`
  - `pub const tolerance: f64 = 0.001;`
  - `pub fn uneven(gpa: std.mem.Allocator, layout: *const model.Layout) std.mem.Allocator.Error![]Border` — every split, depth first (parent before children), whose ratio is off by more than `tolerance`; the slice is owned by the caller; ids borrow from `layout`.

- [ ] **Step 1: Write the failing tests in `Balance.zig`**

Build trees from stack `model.Layout` nodes. Tests:

```zig
test "uneven: A | (B / (C | D)) gets a quarter each" {
    // outer row 0.5, column 0.5, inner row 0.5 (four Split Autos)
    // expect three borders, in order:
    //   {before "A", after "B", column false, ratio 0.25}
    //   {before "B", after "C", column true,  ratio 1.0/3.0}
    //   inner C | D is already 0.5 -> not listed
}
test "uneven: a balanced tree lists nothing" {
    // the same tree with ratios 0.25, 1/3 as f32, 0.5 -> zero borders
}
test "uneven: one pane lists nothing" {}
test "uneven: (A / B) | (C / D) names each border by its side's last and first pane" {
    // ratios 0.7, 0.3, 0.6 -> outer {B, C, false, 0.5}, left {A, B, true, 0.5}, right {C, D, true, 0.5}
}
```

Compare ratios with `std.testing.expectApproxEqAbs(expected, got, 1e-9)`.

- [ ] **Step 2: Run them and see them fail**

Run: `cd native && zig build test`
Expected: compile error, `uneven` not declared.

- [ ] **Step 3: Implement `uneven` and its helpers `leaves(layout) usize`, `firstLeaf(layout) model.Id`, `lastLeaf(layout) model.Id`**

Recursive walk; the target uses the leaf counts of both sides as `f64`; compare to `@as(f64, split.ratio)`. A file doc comment states the rule and why it gives 1/N (the ratios on a pane's path telescope).

- [ ] **Step 4: Run the tests and see them pass**

Run: `cd native && zig build test`
Expected: PASS, no other test broken.

- [ ] **Step 5: Commit**

```bash
git add native/src/rex/Balance.zig native/src/tests.zig
git commit -m "feat(panes): compute equal-area ratios for a tab's splits (#324)"
```

### Task 2: The core op `balanceSplits`

**Files:**
- Modify: `native/src/rex/protocol.zig` (`Intent` union near line 941; the `Op` enum and its switch near line 1040)
- Modify: `native/src/rex/Core.zig` (import `Balance.zig` beside `SizeRules.zig` at line 18; the intent switch near line 1294; a new `fn balanceSplits` beside `fn minimizeFloating`)
- Test: `native/src/rex/test_core.zig`

**Interfaces:**
- Consumes: `Balance.uneven`, `Balance.Border` (Task 1); `protocol.resizePane(gpa, session, SplitResize)`; `protocol.methods.resizePane`.
- Produces: app op JSON `{"op":"balanceSplits","window":"<window id>"}`; `Intent.balance_splits: Id` (the window).

- [ ] **Step 1: Write the failing tests in `test_core.zig`**

Build the core as `withTwoTerminals` does (bootstrapped, welcome, attach answered with an inline view). The view's tiled layout is `A | (B / (C | D))` with ratios 0.5, 0.5, 0.5 (blocks `block:a`..`block:d`, window `window:w`).

```zig
test "Core: balanceSplits sends one resize per uneven border of the tab" {
    // command {"op":"balanceSplits","window":"window:w"}
    // expect queued(core, protocol.methods.resizePane) == 2
    // the payloads, in order: (block:a, block:b, "horizontal", 0.25), (block:b, block:c, "vertical", 1/3)
}
test "Core: balanceSplits sends nothing for a zoomed tab, an unknown tab or a balanced one" {
    // the same view with "zoomed_block_id":"block:a" -> 0
    // {"op":"balanceSplits","window":"window:gone"} -> 0
    // a view with ratios 0.25, 0.3333333, 0.5 -> 0
}
test "Core: balanceSplits leaves floating panes out" {
    // tiled block:a | block:b at 0.5, plus a floating layer holding block:f -> 0 resizes
}
```

Read each payload as `"Core: released border sends its two subtree anchors and local ratio"` does (`lastQueued` reads only the last; walk `core.outbox.items` for the first).

- [ ] **Step 2: Run them and see them fail**

Run: `cd native && zig build test`
Expected: FAIL, the op is `.unknown` and nothing is queued.

- [ ] **Step 3: Add the intent and its parse**

`balance_splits: Id,` in `Intent` with a doc line; `balanceSplits` in `Op`; `.balanceSplits => return .{ .balance_splits = window orelse return .unknown },`.

- [ ] **Step 4: Implement `fn balanceSplits(self: *Core, session: []const u8, window: []const u8) void`**

Find the window in `self.view`; return when it is missing, `zoomed != null` or `layout == null`. Run `Balance.uneven(self.gpa, layout)`, free the slice after, and send each border with `self.sendCommand(protocol.methods.resizePane, protocol.resizePane(gpa, session, .{ .before, .after, .direction, .ratio }))`. The intent switch: `.balance_splits => |window| if (self.sessionForCommand()) |session| self.balanceSplits(session, window),`.

- [ ] **Step 5: Run the tests and see them pass**

Run: `cd native && zig build test`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add native/src/rex/protocol.zig native/src/rex/Core.zig native/src/rex/test_core.zig
git commit -m "feat(panes): balance a tab's splits from the app op balanceSplits (#324)"
```

### Task 3: The pane menu and palette items

**Files:**
- Modify: `app/src/main/java/io/github/yhzion/velo/ui/MenuModel.kt` (`PaneAction` line 78, `paneMenu` line 114, `PaletteUnits` line 223, `PaletteAction` line 248, `paletteItems` line 291)
- Modify: `app/src/main/java/io/github/yhzion/velo/ui/PaneMenu.kt` (`run` and `PaneAction.icon`)
- Modify: `app/src/main/java/io/github/yhzion/velo/ui/Workspace.kt` (`PaletteUnits(...)` line 1020, `run` line 1033)
- Modify: `CHANGELOG.md`
- Test: `app/src/test/java/io/github/yhzion/velo/ui/MenuModelTest.kt`

**Interfaces:**
- Consumes: the op `balanceSplits` with `"window"` (Task 2).
- Produces:
  - `PaneAction.Balance` (data object), listed right after the Zoom/Restore item.
  - `paneMenu(..., tiledPanes: Int = 0)`: listed when `tiledPanes >= 2`, enabled when `connected && !zoomed`.
  - `PaletteUnits.tiledPanes: Int = 0`; `PaletteAction.BalanceSplits`, listed right after the Zoom item when `tiledPanes >= 2`, enabled when `tab && !u.zoomed` (`tab` already includes connected).
  - `const val BalanceSplitsCommand = "Balance Splits"`.

- [ ] **Step 1: Write the failing tests in `MenuModelTest.kt`**

```kotlin
@Test fun aTabOfTwoOrMoreTiledPanesBalancesItsSplitsFromThePaneMenu() {
    // paneMenu(false, false, 3, tiledPanes = 3): Balance right after Zoom, label "Balance Splits", enabled
    // paneMenu(false, true, 3, tiledPanes = 3): listed, disabled (zoomed)
    // paneMenu(false, false, 3, tiledPanes = 3, connected = false): listed, disabled
    // paneMenu(true, false, 2, tiledPanes = 1): not listed (one tiled pane and a floating one)
}
@Test fun thePaletteBalancesTheShownTabsSplits() {
    // full.copy(tiledPanes = 2): BalanceSplits listed right after Zoom and enabled, label "Balance Splits"
    // full.copy(tiledPanes = 2, zoomed = true): listed, not enabled
    // full.copy(tiledPanes = 2, connected = false): not enabled
    // full.copy(tiledPanes = 1): not listed
}
```

The existing exact-list tests pass `tiledPanes` by default (0), so they stay as they are.

- [ ] **Step 2: Run them and see them fail**

Run: `ANDROID_HOME=$HOME/Android/Sdk gradle :app:testDebugUnitTest --tests '*MenuModelTest*'`
Expected: compile error, `tiledPanes` and `Balance` unknown.

- [ ] **Step 3: Add the model items in `MenuModel.kt`**

Doc lines on `PaneAction.Balance` and `PaletteAction.BalanceSplits` say what they do and that the core computes the ratios. `runPaneLayoutAction` is not touched: it acts on a block, this acts on the tab.

- [ ] **Step 4: Wire the UI**

- `PaneMenu.kt`: `PaneAction.Balance -> act { conn.op("balanceSplits", "window" to window.id) }`; pass `tiledPanes = window.layout?.blocks()?.size ?: 0` to `paneMenu`; icon `Icons.Default.GridView`.
- `Workspace.kt`: `tiledPanes = window?.layout?.blocks()?.size ?: 0` in `PaletteUnits(...)`; `PaletteAction.BalanceSplits -> window?.let { conn.op("balanceSplits", "window" to it.id) }`. Touch nothing else in this file (the rail lane changes the palette's `commands` list).
- `CHANGELOG.md`, under `## Unreleased` / `### Added`: `- Balance Splits, in the command palette and a pane's menu, gives every pane of the tab the same area.`

- [ ] **Step 5: Run the tests and the build**

Run: `ANDROID_HOME=$HOME/Android/Sdk gradle :app:assembleDebug :app:testDebugUnitTest`, then `head=$(git stash create); bash .github/scripts/changelog.sh pr-check "$(git rev-parse origin/main)" "${head:-$(git rev-parse HEAD)}"` (`git stash create` prints nothing on a clean tree)
Expected: BUILD SUCCESSFUL, all tests pass, the changelog check passes.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/io/github/yhzion/velo/ui/MenuModel.kt app/src/main/java/io/github/yhzion/velo/ui/PaneMenu.kt app/src/main/java/io/github/yhzion/velo/ui/Workspace.kt app/src/test/java/io/github/yhzion/velo/ui/MenuModelTest.kt CHANGELOG.md
git commit -m "feat(panes): offer Balance Splits in the pane menu and the palette (#324)"
```

### Task 4: Check on the Velvet and open the PR

**Files:** none changed unless the check finds a fault.

- [ ] **Step 1: Wait for the Velvet**

Use it only when `~/yhzion/velo-wt/.velvet-lock` is gone; then create it with this session's name.

- [ ] **Step 2: Install and run the check**

Install the debug APK. In a tab, split four times with Split Auto. Run Balance Splits from the pane menu, then from the palette on an already even tab.
Expected: every pane takes 1/4 of the tab (read the ratios with `rex api call session.attach` and its `rect`s); the second run sends nothing; no lasting flicker.

- [ ] **Step 3: Remove the lock** with `rm ~/yhzion/velo-wt/.velvet-lock`.

- [ ] **Step 4: Open the PR**

Commit the spec and this plan. Rebase onto `origin/main` after the rail lane (#297) lands. Push `feat/balance-splits`, open the PR with `Closes #324`, and merge only when the coordinator (velo-android-08) gives the turn.
