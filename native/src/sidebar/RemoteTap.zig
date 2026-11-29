//! The remote row rules of the sidebar (#314): what a tap on a remote's row does. Pure
//! decisions, no I/O and no state: the app keeps the fold state and the filter's text, and
//! asks what they mean here.
//!
//! A remote's row folds and unfolds what is listed under it, as a session's header does,
//! whenever something is: its sessions, or the New Session button of a connected remote
//! with none. With nothing under it (connecting, failed or offline with no session known,
//! an SSH login waiting for an answer) the tap selects the remote, so the workspace shows
//! its connection screen or its question. The active remote the user removed takes no tap.
//!
//! The values cross JNI as the integer codes of these enums (`Tap`).

/// What a tap on a remote's row does. Its code is what crosses JNI.
pub const Tap = enum(u8) {
    /// Nothing: the removed active remote.
    none = 0,
    /// Fold or unfold what is listed under the row.
    collapse = 1,
    /// Select the remote: the workspace shows it.
    select = 2,
};

/// What a remote's row stands for, as the tap rule reads it.
pub const Row = struct {
    /// Its connection is up (the core's status "connected").
    connected: bool,
    /// How many sessions the row lists under it when unfolded, with the filter's text applied;
    /// a folded row counts what it would list.
    listed: u32,
    /// Its SSH login waits for the user's answer, or for Reconnect after none came.
    needs_answer: bool,
    /// The active remote the user removed: still drawn, dimmed, until another is active.
    removed: bool,
};

/// What a tap on the row of `row` does.
pub fn tap(row: Row) Tap {
    if (row.removed) return .none;
    // Its question shows only on the workspace: no fold may stand in the way of it.
    if (row.needs_answer) return .select;
    // A connected remote always lists something: its sessions, "No matching tab" or New Session.
    if (row.connected) return .collapse;
    return if (row.listed > 0) .collapse else .select;
}

const testing = @import("std").testing;

fn rowOf(connected: bool, listed: u32, needs_answer: bool, removed: bool) Row {
    return .{ .connected = connected, .listed = listed, .needs_answer = needs_answer, .removed = removed };
}

test "a connected remote folds, with sessions or with the New Session button under it" {
    try testing.expectEqual(Tap.collapse, tap(rowOf(true, 3, false, false)));
    try testing.expectEqual(Tap.collapse, tap(rowOf(true, 0, false, false)));
}

test "a remote that is not connected but still lists sessions folds" {
    try testing.expectEqual(Tap.collapse, tap(rowOf(false, 2, false, false)));
}

test "a remote with nothing listed that is not connected is selected" {
    // Connecting, failed and offline look alike here: the row lists nothing.
    try testing.expectEqual(Tap.select, tap(rowOf(false, 0, false, false)));
}

test "an SSH login that waits for an answer is selected, so its question shows" {
    try testing.expectEqual(Tap.select, tap(rowOf(false, 0, true, false)));
    // Even with sessions it still knows: the question comes first.
    try testing.expectEqual(Tap.select, tap(rowOf(false, 4, true, false)));
}

test "the removed active remote takes no tap" {
    try testing.expectEqual(Tap.none, tap(rowOf(false, 0, false, true)));
    try testing.expectEqual(Tap.none, tap(rowOf(true, 2, true, true)));
}

test "the codes that cross JNI" {
    try testing.expectEqual(@as(u8, 0), @intFromEnum(Tap.none));
    try testing.expectEqual(@as(u8, 1), @intFromEnum(Tap.collapse));
    try testing.expectEqual(@as(u8, 2), @intFromEnum(Tap.select));
}
