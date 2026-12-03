# Every tab of every remote: one order for the window wheel and the overview

Approved by the owner on 2026-12-04, in conversation (no design canvas). Epic: #504. The text sketches the
owner picked are reproduced under [Look](#look).

## Intent

The rail's window wheel (long press on the scrubbing strip) and the overview's row and grid move
through the tabs of one session on one remote. To reach a tab of another session, or of another
remote, the user has to open the overview and tap that session's chip first.

The owner wants one order for everything: every tab of every session of every connected remote,
in the order the sidebar lists them. Turning the wheel or swiping the row walks that order; when
the front tab belongs to another session, the session strip above the overview shows that
session's chip as the current one, as it does today after a tap on a chip. Letting go on a tab
shows it, with its session and its remote.

Two more decisions shaped the design:

- **Stay attached like the desktop app.** Rex for Mac (build 2264) attaches every session of each
  host it connects to in `session.bootstrap` and never detaches one (measured on the
  workstation's server log on 2026-12-04: a day of use, 7 bootstraps, 2 attaches, 0 detaches,
  while two phones running Velo sent 135 attaches and 132 detaches). It opens data streams only
  for the panes it shows and closes them when it shows another tab. Velo adopts the attachments;
  see [Streams](#streams) for where it keeps its own stream rule.
- **Fresh, not remembered.** A card of a tab whose panes are not streaming shows the tab's tile
  and name until the latest screen arrives. Velo does not keep a last-seen picture of a tab.

## Goals

- One order: connected remotes in the sidebar's order (`AppController.rows`), each remote's
  sessions in the server's order (`UiState.sessions`), each session's tabs in the server's order
  (`sessionTabOrder`). Folding and the sidebar's filter do not change the order.
- The wheel and the overview (row and grid) walk that order and stop at both ends.
- While the wheel turns, the overview's session strip is shown, and its current chip follows the
  session of the tab in front, on its remote.
- Letting go of the wheel, or the row coming to rest on a card, shows that tab: on another remote
  Velo makes that remote the active one; in another session it selects that session; then it
  selects the tab. A tap on a session's chip still goes to that session, as today.
- Every session stays attached on every connected remote, and selecting a session sends no
  `session.detach` and no `session.attach`.
- A card of another session shows its tab's latest screen once it has come, its tile and name
  until then.
- One feel everywhere (see [Feel](#feel)).

## Non-goals

- A remembered screen of a tab that is not streaming.
- Remotes that are not connected: their tabs are not in the order (the strip leaves them out
  today too).
- Moving the overview's geometry from Kotlin to the core (a separate issue under #303).
- Changing the sidebar.

## Anti-goals

- A wheel that cuts out under the finger when the front tab belongs to another remote. The
  switch happens when the finger lets go, never while it turns.
- A session switch for every session the wheel turns past. Turning sends nothing; letting go
  sends one switch.
- A visual boundary without a matching feel, or a feel without a matching visual boundary.

## Look

Two levels of separation, the same in every view:

| Between | Row | Grid | Wheel (rail titles) |
| --- | --- | --- | --- |
| Two tabs of one session | card gap, 24 dp | grid gap, 12 dp | one detent |
| Two sessions (also two remotes) | session gap, 64 dp | a header line, then a new line of cards | a divider between the two titles |
| Before the first / after the last tab | the row stops | the grid stops | the wheel stops |

Grid header: `<remote label> · <session label>`, 32 dp high, the strip's caption style, the
secondary backdrop colour; the shown session's header in the text colour.

```
Grid                                   Row
 MacBook · brave-isle                    ┌────┐ ┌────┐ ┌┈┈┈┐        ┌────┐ ┌┈┈┈┐
 ┌────┐ ┌────┐ ┌┈┈┈┈┐                    │Tab2│ │Tab3│ ┆ + ┆  64 dp │Tab1│ ┆ + ┆
 │Tab1│ │Tab2│ ┆ +  ┆                    └────┘ └────┘ └┈┈┈┘        └────┘ └┈┈┈┘
 └────┘ └────┘ └┈┈┈┈┘                      brave-isle                 velo
 Workstation · velo
 ┌────┐ ┌┈┈┈┈┐
 │Tab1│ ┆ +  ┆
 └────┘ └┈┈┈┈┘
```

**New Tab card:** one at the end of each session's tabs, in the row and the grid. A tap makes a
tab in that session on its remote and shows it. The wheel has no New Tab card.

**Cards of another session:** the tab's tile (the sidebar row's brand) and name, its program and
its activity, on the card's glass, until the first frame of its panes arrives; then its panes, in
the tab's layout. A tap shows the tab. Picking up a card to move it, throwing it to close, the
pinch and the pane move work on the shown session's cards only.

## Feel

The same three feels everywhere, on the same events. The settings' haptics switch turns all of
them off.

| Event | Feel | API ≥ 34 | API < 34 |
| --- | --- | --- | --- |
| The front tab moves to the next tab of the same session | Tick | `SEGMENT_FREQUENT_TICK` (`wheelTickFeedback`, as today) | `CLOCK_TICK` |
| The front tab moves into another session (or remote) | Boundary | `SEGMENT_TICK` | `CONTEXT_CLICK` |
| A pull past the first or the last tab | End | `GESTURE_THRESHOLD_DEACTIVATE` (`wheelEndFeedback`, as today) | none |

"Front" is the card in the row's middle, the title in the wheel's lens, and, in the grid, a line
of cards crossing the strip's bottom edge (a header line crossing it is a Boundary). Letting go on
another tab keeps today's `CONFIRM`.

## Streams

| What | Rule |
| --- | --- |
| Attachments | Every session of every connected remote, from bootstrap on; a new session is attached when it appears |
| Shown session of a streaming remote | Every terminal block of every tab streams, as today, so tab switches inside the session stay instant |
| Streaming remotes | The four most recent connected remotes, as today (`STREAMING_REMOTE_LIMIT`); parking a remote stops its streams and keeps its attachments |
| A card of another session on screen | Its tab's terminal blocks stream while the card is on screen (row, grid, wheel drum), and stop when it leaves the screen or the overview closes |

This keeps Velo's current stream rule for the shown session (the desktop app streams the shown
tab only) because Velo's overview draws every tab of the session live.

## Where the rules live

Following the native-first rule, the order, the separations and the feel between two places are
computed in `native/src/rex/GlobalTabs.zig` (pure Zig, std only) and reach Kotlin through JNI;
the attachments and the streams are the core's (`native/src/rex/Core.zig`). Kotlin keeps the
composition, the geometry it already has (`OverviewMotion.kt`), the haptic calls and the
plumbing between remotes.

## Approaches considered

| Approach | Trade-off | Outcome |
| --- | --- | --- |
| Switch the session at each boundary the wheel crosses | Sends a detach and an attach per session passed; a remote switch under the finger tears down the overview the wheel drives | Rejected |
| Switch once on letting go, keep detach/attach per switch | Smallest change; each landing waits for a detach and an attach | Rejected by the owner in favour of the desktop app's attachments |
| Attach every session, stream only the shown tab (the desktop app exactly) | Fewest streams; every tab switch inside a session waits for new streams, and the overview of the shown session is no longer live | Rejected: a regression of today's instant tab switches |
| **Attach every session, keep the shown session streaming, stream other cards on screen** | More streams than the desktop app; switches inside a session stay instant, other sessions show their latest screen when seen | Chosen |

## Left to the builder

- How the core keeps the views of attached, non-shown sessions current (the existing `Follow`
  machinery may stay).
- How cards of another remote reach that remote's `HostConnection` for their surfaces.
- How long a card must stay on screen before its streams open, if a delay proves needed to avoid
  opening streams for every card a fast throw passes.
