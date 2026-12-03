# Every tab of every remote: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. Each task below is one GitHub issue and one pull request; inside a task, write your own TDD steps from its tests.

**Goal:** The rail's window wheel and the overview's row and grid walk every tab of every session of every connected remote in sidebar order, with every session kept attached as Rex for Mac does.

**Architecture:** The core attaches every session and streams the shown session plus the blocks the UI asks for. A pure Zig module computes the one order, its separations and the feel between two places. Kotlin builds the module's input from every remote's state, draws the order in the existing overview and wheel, and switches remote, session and tab when a finger lets go.

**Tech Stack:** Zig (native/, std only), JNI (`native/src/jni.zig`), Kotlin + Jetpack Compose (app/), Robolectric unit tests.

**Spec:** `docs/superpowers/specs/2026-12-04-global-tab-navigation-design.md` (epic #504)

## Global Constraints

- Native first: rules, orders and decisions go in `native/src/` (pure Zig, std only); Kotlin holds composition, geometry already in `OverviewMotion.kt`, haptic calls and plumbing.
- A new JNI object needs its `Java_io_github_yhzion_velo_<Object>_*` prefix in `native/build.zig`'s version script, and its export in `native/src/jni.zig`; check the release build's R8 keeps it (`minifyReleaseWithR8`).
- Commits: `git config user.name` = `yhzion`, `user.email` = `15242292+yhzion@users.noreply.github.com` (set in the repo); before each push, `git log --format='%h %an <%ae> / %cn <%ce>' origin/main..HEAD` shows only that identity as author and committer.
- Every pull request targets `main`; merges are fast-forwards with `~/yhzion/velo-android-status-378/ff-merge.sh` (no squash, no rebase merge).
- `CHANGELOG.md`: this epic adds at most two items under `## Unreleased` (item A in Task 1, item B in Task 4; later tasks edit item B or use the `skip-changelog` label); each item at most 200 characters after `- `; check with `bash .github/scripts/changelog.sh pr-check "$(git rev-parse origin/main)" "$(git rev-parse HEAD)"`.
- UI text is English. Every haptic goes through the settings' haptics switch (`Settings.haptics`).
- Feel table (spec, [Feel]): Tick = `wheelTickFeedback(sdk)`; Boundary = `SEGMENT_TICK` on API ≥ 34, `CONTEXT_CLICK` below; End = `wheelEndFeedback(sdk)`; letting go on another tab = `CONFIRM`.
- Sizes: row card gap 24 dp (`CardGap`), session gap 64 dp (`SessionGap`); grid gap 12 dp, grid header 32 dp (`GridHeaderHeight`).
- Tests: `cd native && zig build test`; `ANDROID_HOME=$HOME/Android/Sdk gradle :app:testDebugUnitTest` (a new worktree needs `local.properties` with `sdk.dir=/home/feel_so_good/Android/Sdk`).

## Review Focus

- A remote disconnects, or a tab or session closes, while the wheel turns or the row rests on one of its cards: the gesture continues on the frozen list, and landing on a slot that is gone shows the tab shown before, with no switch and no crash (Task 4 and Task 6 tests `landingOnAGoneSlotStays`).
- One remote with one session: everything looks, feels and behaves exactly as before this epic, apart from the session strip during the wheel (Task 4 test `oneSessionRowIsUnchanged`).
- A fast throw across many sessions opens no streams for the cards it only passes (Task 7 test `aThrowOpensNoStreamsUntilTheRowRests`).
- A parked remote (beyond the four streaming ones) still streams a card the user looks at (Task 2 test `a parked core streams a demanded block`).
- A demanded block whose tab closes leaves no stream behind (Task 2 test `a demanded block that leaves its view stops`).

---

### Task 1: The core keeps every session attached (#505)

**Files:**
- Modify: `native/src/rex/protocol.zig` (`Attach`, `bootstrap`)
- Modify: `native/src/rex/Core.zig` (bootstrap answer, `selectSession`, `attach`, `detach`, `session_created`, parking)
- Modify: `app/src/main/java/io/github/yhzion/velo/HostConnection.kt` (`park`, `unpark`)
- Test: `native/src/rex/test_core.zig`, `app/src/test/.../HostConnectionTest.kt` (if it covers park)
- Modify: `CHANGELOG.md` (item A)

**Interfaces:**
- Produces: `protocol.Attach.sessions: []const Id` (bootstrap with `attach_session_ids` = the ids, selected first). A core intent `{"op":"park"}`: stop every stream and drop every pane entry, keep every attachment; `unpark` resumes as today with `resumeSession`. `selectSession` of an attached session sends no `session.detach` and no `session.attach`. JNI signatures do not change.

- [ ] Tests in `test_core.zig`, each with the existing fake server:
  - `bootstrap attaches every listed session`: a bootstrap answer listing s1, s2, s3 with s1 attached makes the core send `session.attach` for s2 and s3 (or, on the first bootstrap, list all three in `attach_session_ids`); afterwards the core's attached set holds s1, s2 and s3.
  - `a reconnect bootstraps every known session`: after the link drops, the next bootstrap payload has `attach_session_ids` = [selected, the other known ids in list order].
  - `selecting an attached session sends no detach or attach`: `selectSession(s2)` sends neither method; `state.session` is s2; pane entries are s2's terminal blocks; s1's entries are gone.
  - `a new session is attached`: a `session_created` for s4 sends `session.attach` for s4.
  - `a destroyed session is forgotten`: `session_destroyed` for s2 removes it from the attached set; no detach is sent.
  - `parking keeps the attachments`: `park` sends no `session.detach`, leaves no pane entries; `unpark` brings the last session's entries back without `session.attach`.
- [ ] Implement until they pass; keep the `Follow` machinery for the views of non-shown sessions if it serves.
- [ ] `HostConnection.park()` sends `op("park")` instead of `op("detach")`.
- [ ] CHANGELOG item A under `### Changed`: `Switching between sessions on the same remote is quicker, because Velo now stays connected to all of them.`
- [ ] Verify on the Velvet against the workstation: `rex api call -s <each session> session.list_clients` lists the Velvet's Velo client in every session; the server log (`journalctl --user -u rex -o cat | grep 'kind=tailscale'`) shows no `session.detach` when switching sessions on the Velvet.
- [ ] Commit, push, open the PR.

### Task 2: Streams on demand and the layouts of other sessions' tabs (#506)

**Files:**
- Modify: `native/src/rex/Core.zig` (`Entry.session`, `streamTicket`, `reconcile`, demand set)
- Modify: `native/src/rex/model.zig` (other sessions' tabs: `layout`, `zoomed`, `floating`)
- Modify: `native/src/jni.zig`, `app/src/main/java/io/github/yhzion/velo/core/VeloCore.kt`, `.../core/UiState.kt` (`TabInfo`), `.../HostConnection.kt`
- Test: `native/src/rex/test_core.zig`, `native/src/rex/test_model.zig`, `app/src/test/.../UiStateTest.kt`

**Interfaces:**
- Consumes: Task 1's attachments.
- Produces:
  - JNI `VeloCore.demandBlocks(core: Long, json: String)`, where `json` = `{"blocks":[{"session":"session:…","block":"block:…"}]}` is the whole set of blocks of non-shown sessions to stream now; the core opens what is new and stops what left the set (a block of the shown session is never doubled and never stopped by this).
  - `TabInfo.layout: LayoutNode? = null`, `TabInfo.zoomed: String? = null`, `TabInfo.floating: List<FloatingLayer> = emptyList()`, written for tabs of non-shown sessions in the same shapes as `windows[]`.
  - Kotlin `data class SessionBlock(val session: String, val block: String)`; `HostConnection.wantStreams(owner: Any, blocks: Set<SessionBlock>)` and `HostConnection.dropStreams(owner: Any)`, which send the union of every owner's blocks through `demandBlocks`. `HostConnection.surface(block, …)` draws a demanded block as any other.

- [ ] Tests in `test_core.zig`:
  - `a demanded block of another session streams`: demand s2/b → an entry for b; its `data.connect` payload names `session_id` s2.
  - `a block no longer demanded stops`: then demand {} → b's entry is gone, its stream stopped.
  - `a demanded block of the shown session is not doubled`: demand s1/b while s1 is shown → one entry; demand {} keeps it.
  - `selecting a session whose block is demanded keeps the stream`: demand s2/b, select s2 → b's stream is not restarted.
  - `a demanded block that leaves its view stops`: s2's view without b → b's entry is gone even while demanded.
  - `a parked core streams a demanded block`.
- [ ] Test in `test_model.zig`: `other session's tab carries its layout, zoom and floating layers`.
- [ ] Test in `UiStateTest.kt`: a state JSON whose session tab has `layout` decodes into `TabInfo.layout`.
- [ ] Implement until they pass; label the PR `skip-changelog` (nothing a user sees yet).
- [ ] Commit, push, open the PR.

### Task 3: One order of every tab (`GlobalTabs`) (#507)

**Files:**
- Create: `native/src/rex/GlobalTabs.zig` (pure, std only, with its tests); register in `native/src/tests.zig`
- Modify: `native/src/jni.zig`, `native/build.zig` (version script prefix `Java_io_github_yhzion_velo_GlobalTabsNative_*`)
- Create: `app/src/main/java/io/github/yhzion/velo/GlobalTabsNative.kt`, `app/src/main/java/io/github/yhzion/velo/ui/GlobalTabs.kt`
- Modify: `app/src/main/java/io/github/yhzion/velo/ui/WindowWheel.kt` (`passFeedback`)
- Test: `app/src/test/.../ui/GlobalTabsTest.kt`

**Interfaces:**
- Produces:
  - Zig `pub fn order(gpa: Allocator, input: []const u8) ![]u8`. Input JSON: `{"remotes":[{"remote":"<row id>","connected":true,"sessions":[{"session":"session:…","tabs":["window:…"]|null}]}],"shown":{"remote":"…","session":"…","tab":"…"}|null,"newTabs":true}`. Output JSON: `{"slots":[{"remote":"…","session":"…","tab":"window:…"|null,"group":0}],"shown":<index>|-1}`. A slot with `tab: null` is the session's New Tab card. `group` counts sessions across remotes from 0.
  - Zig `pub const Feel = enum(u8) { tick = 0, boundary = 1 }` and `pub fn feel(from_group: i32, to_group: i32) Feel`.
  - JNI `GlobalTabsNative.order(json: String): String`, `GlobalTabsNative.feel(fromGroup: Int, toGroup: Int): Int`.
  - Kotlin (`ui/GlobalTabs.kt`): `data class GlobalSlot(val remote: String, val session: String, val tab: String?, val group: Int)`; `data class GlobalOrder(val slots: List<GlobalSlot>, val shown: Int)`; `enum class PassFeel { Tick, Boundary }`; `interface GlobalTabRules { fun order(input: String): GlobalOrder; fun feel(fromGroup: Int, toGroup: Int): PassFeel }`; `object NativeGlobalTabRules : GlobalTabRules`; `fun globalInput(rows: List<Remote>, connection: (Remote) -> HostConnection?, active: HostConnection?, newTabs: Boolean): String` (sessions from `state.sessions`, tabs from `sessionTabOrder`, shown from the active connection's `state.session` and `shownTabId`).
  - `fun passFeedback(feel: PassFeel, sdk: Int): Int` in `WindowWheel.kt`: Tick → `wheelTickFeedback(sdk)`, Boundary → `SEGMENT_TICK` (sdk ≥ 34) else `CONTEXT_CLICK`.

- [ ] Zig tests in `GlobalTabs.zig`:
  - `remotes keep the given order, sessions and tabs theirs`
  - `a disconnected remote has no slots`
  - `a session with unknown tabs has no slots`
  - `each session ends with its New Tab slot when asked`, `no New Tab slots for the wheel`
  - `an empty session has only its New Tab slot when asked`
  - `shown is the shown tab's slot, -1 without one`
  - `groups count sessions across remotes`
  - `feel is tick inside a group and boundary across groups`
- [ ] Kotlin tests in `GlobalTabsTest.kt` with a fake `GlobalTabRules`: `globalInput` lists rows in `rows` order, marks a row without a connected connection `connected: false`, uses `sessionTabOrder` (a filter or a fold changes nothing); `passFeedback` maps both feels on API 33 and 34.
- [ ] Implement until they pass; `skip-changelog`.
- [ ] Commit, push, open the PR.

### Task 4: The overview's row walks every tab (#508)

**Files:**
- Modify: `app/src/main/java/io/github/yhzion/velo/ui/Overview.kt` (`OverviewState`, `TabStage`, `SessionStrip`, `SessionChipView`)
- Modify: `app/src/main/java/io/github/yhzion/velo/ui/OverviewMotion.kt` (row places with `SessionGap`)
- Modify: `app/src/main/java/io/github/yhzion/velo/ui/Workspace.kt` (order input, landing across remotes through the existing `showElsewhere` path)
- Create: `app/src/main/java/io/github/yhzion/velo/ui/GlobalCards.kt` (`OtherTabCard`: tile, name, program, activity on the card's glass)
- Test: `app/src/test/.../ui/OverviewGlobalRowTest.kt`
- Modify: `CHANGELOG.md` (item B)

**Interfaces:**
- Consumes: Task 3 (`GlobalOrder`, `GlobalTabRules`, `globalInput`, `passFeedback`).
- Produces: `OverviewState.order: GlobalOrder` (what the row draws), `OverviewState.front: GlobalSlot?` (the slot in front), `OverviewState.land(slot: GlobalSlot)` (switch remote, session, tab; nothing when the slot is gone), the strip's current chip from `front` while the overview moves. Task 5 and Task 6 build on these names.

- [ ] Tests (Robolectric or plain JVM, fakes for connections):
  - `oneSessionRowIsUnchanged`: one remote, one session → places, cards and feels as before.
  - `sessionsAreSeparatedBySessionGap`: the first card of group 1 sits `SessionGap - CardGap` further than a card inside group 0.
  - `newTabCardEndsEachSession`: a New Tab card after each session's tabs; its tap makes a tab in that session on its remote and shows it.
  - `frontChipFollowsTheSession`: the strip's current chip is the front slot's session on its remote while the row moves.
  - `landingOnAnotherSessionSelectsIt`: the row resting on a card of s2 sends `selectSession(s2)` then `selectWindow(s2, w)`; no detach.
  - `landingOnAnotherRemoteActivatesIt`: activates that remote with the session and the tab handed on.
  - `landingOnAGoneSlotStays`: the slot's remote disconnects first → nothing is sent, the shown tab stays.
  - `otherSessionCardsTakeTapOnly`: no pick-up, no throw to close, no pinch, no pane move on them.
  - `rowFeel`: within a group Tick, across groups Boundary, a pull past either end End.
- [ ] Implement until they pass. Cards of another session draw `OtherTabCard` (Task 7 adds their screens).
- [ ] CHANGELOG item B under `### Added`: `Swipe through the tabs of every session on every connected remote in the overview, in the order of the sidebar.`
- [ ] Verify on the Velvet (workstation + one more remote connected): swiping crosses sessions and remotes, the chip follows, the gap and the feels match the spec table.
- [ ] Commit, push, open the PR.

### Task 5: The grid walks every tab, with a header per session (#509)

**Files:**
- Modify: `Overview.kt` (grid composition), `OverviewMotion.kt` (`GridSpec` places with header lines)
- Test: `app/src/test/.../ui/OverviewGlobalGridTest.kt`

**Interfaces:**
- Consumes: Task 4's `order`, `front`, `land`.
- Produces: grid places where each group starts on a new line under a `GridHeaderHeight` header.

- [ ] Tests: `eachSessionStartsANewLineUnderItsHeader`; `headerNamesRemoteAndSession` (`"<remote label> · <session label>"`, the shown session's header in the text colour); `gridFeel` (a line of cards crossing the strip's bottom edge → Tick, a header → Boundary, a pull past the top or bottom → End); `newTabCardEndsEachSessionInTheGrid`.
- [ ] Implement until they pass; edit item B only if its words no longer fit, else `skip-changelog`.
- [ ] Verify on the Velvet in Grid (Appearance → Interface → Overview).
- [ ] Commit, push, open the PR.

### Task 6: The rail's window wheel walks every tab (#510)

**Files:**
- Modify: `app/src/main/java/io/github/yhzion/velo/ui/RailScrubber.kt` (`WheelWindow`, per-pass feel, divider between groups)
- Modify: `Overview.kt` (`openWheel`, `turnWheel`, `pickWheel` over the order; the strip shows while the wheel turns: drop `!overview.wheel` from the strip's condition)
- Modify: `Workspace.kt` (`wheelWindows` from the order, `onPick` lands through `OverviewState.land`), `Rail.kt` (`railPage` counts the order)
- Test: `app/src/test/.../ui/RailScrubberGlobalTest.kt`

**Interfaces:**
- Consumes: Task 3, Task 4.
- Produces: `WheelWindow(id, name, icon, remote, session, group)`.

- [ ] Tests: `wheelTicksTickInsideASessionAndBoundaryAcross`; `wheelEndsKeepEndFeedback`; `stripShowsWhileTheWheelTurns` and its chip follows the front title; `releaseOnAnotherRemoteActivatesIt`; `landingOnAGoneSlotStays`; `dividerBetweenTitlesOfTwoSessions`; `screenReaderValueNamesSessionAndRemote` (state text: tab name, session label, remote label, place and count).
- [ ] Implement until they pass; edit item B to `Swipe through the tabs of every session on every connected remote in the overview and with the rail's window wheel, in the order of the sidebar.`
- [ ] Verify on the Velvet: long press, turn across sessions and remotes, feel the three feels, let go on another remote's tab.
- [ ] Commit, push, open the PR.

### Task 7: Cards of other sessions show their latest screen (#511)

**Files:**
- Modify: `GlobalCards.kt`, `Overview.kt`, `Workspace.kt` (each card's remote `HostConnection` for its surfaces)
- Test: `app/src/test/.../ui/OtherCardStreamsTest.kt`

**Interfaces:**
- Consumes: Task 2 (`wantStreams`, `dropStreams`, `TabInfo.layout`), Tasks 4–6.

- [ ] Tests with a fake `HostConnection`: `aCardOnScreenWantsItsTerminalBlocks`; `aCardOffScreenDropsThem`; `closingTheOverviewDropsAll`; `shownSessionCardsWantNothing`; `aThrowOpensNoStreamsUntilTheRowRests`; `theCardShowsItsTileUntilTheFirstFrame`.
- [ ] Implement until they pass; the card draws the tab's layout from `TabInfo.layout` with that remote's surfaces once they have a frame; `skip-changelog` unless item B needs a word.
- [ ] Verify on the Velvet: a card of another session shows the tile, then the live screen; the workstation's log shows its `data.connect` and its stream closing when the card leaves.
- [ ] Commit, push, open the PR.

### Task 8: Edge release (#512)

**Files:**
- Modify: `CHANGELOG.md` (move every `## Unreleased` item into the base version's section, as PR #499 did); `VERSION` only in the second case below

- [ ] Pick the base version: while `v2.23.0` (stable) is not published, the base stays `2.23.0` and the tag is the next `v2.23.0-edge.N`; once it is, bump `VERSION` to `2.24.0`, add `## 2.24.0 - <date>`, and tag `v2.24.0-edge.1`.
- [ ] `bash .github/scripts/changelog.sh section <base>` prints the section, every item at most 200 characters.
- [ ] PR, checks, `ff-merge.sh`.
- [ ] Tag the Edge on `main` with the noreply identity (`git -c user.name=yhzion -c user.email=15242292+yhzion@users.noreply.github.com tag -a <tag> -m <tag>`), push the tag, watch `release.yml` to a published prerelease.
- [ ] Install the signed APK on the Velvet (device lock), open it, and check the wheel and the overview across sessions and remotes.
- [ ] Remove merged branches and worktrees.
