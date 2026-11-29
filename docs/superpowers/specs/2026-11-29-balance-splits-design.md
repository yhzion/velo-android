# Balance Splits: short design

Approved by the owner on 2026-11-29 (rule: equal area).

## Intent

When a tab holds many panes, the ones split last are small: each split halves the pane it
splits, so four `Split Auto`s on the newest pane leave 1/2, 1/4, 1/8 and 1/8 of the tab. The
owner wants one command that makes every pane of the tab the same size again.

## Goals

- `Balance Splits` (Rex for macOS's name for its `pane.balance` action) gives every tiled pane
  of the shown tab the same area: 1/N of the tab for N tiled panes.
- It is in the command palette and in the pane menu (long press on a pane, the rail's `…`),
  after Zoom.
- The native core computes the ratios and sends the commands; Kotlin only lists the item and
  sends one op (native first).

## Non-goals

- Balancing on its own when a pane opens or closes (Rex for macOS's `Autobalance Splits`).
- A gesture on the split handle (double tap).
- Changing the tree: panes keep their places and directions; only the ratios change.
- Floating panes: they keep their bounds.
- Matching whatever rule Rex for macOS uses; it is not known and was not checked.

## Rule

Every split's ratio becomes `leaves(first) / (leaves(first) + leaves(second))`, where `leaves`
counts every tiled pane under a side whatever its direction. A pane's area is the product of
the ratios on its path from the root, and those products telescope to 1/N.

```
before                after (each 1/4)
A | (B / (C | D))     outer 1/4, B / (C | D) 1/3, C | D 1/2
```

| Item | Rule |
|---|---|
| Wire | One `session.resize_pane` per split whose ratio differs from its target by more than 0.001. `before` is the first side's last pane and `after` the second side's first pane, as the drag handle sends them (`PaneArea.kt`). |
| Order | Any: each ratio is the split's own share, so the commands commute. |
| Already even | No command goes out. |
| Enabled | Connected, the tab has two or more tiled panes, and it is not zoomed (the change would not show). |
| App op | `{"op":"balanceSplits","window":<id>}`; the core reads that window's tiled layout from its model. |

## Constraints

- The server has no batch call: a tab with k unbalanced splits gets k layout changes in a row,
  so a program may redraw more than once. Checked on a device, not designed away.
- Ratios live on the server: Rex for macOS on the same session shows the change too, as it does
  for a drag.

## Approaches

| Approach | Trade-off | Picked |
|---|---|---|
| Equal area (every split weighed by all panes under each side) | Every pane is 1/N; a pane can turn tall and narrow. | Yes: the owner's choice. |
| Equal per row (weigh only panes in the same direction, as Ghostty does) | Rows line up, but the alternating tree `Split Auto` builds does not change at all. | No |

## Left to the builder

- Tests: `zig build test` for the rule (the example above, an already even tab, one pane, a
  floating pane left out, a zoomed tab); Kotlin tests for the menu and palette items.
- A one-line CHANGELOG entry under Unreleased (200 characters at most).
