//! What opening a pane from its notification or its Activity row (#642) sends next (#603, from `PaneAddress.openStep`): show
//! its session, show its tab, restore it from a minimized layer, undo another pane's zoom, focus it.
//! A home-screen shortcut's opening is `Shortcut.open`; the two stay apart because they read
//! different things. A shortcut opens a session or a tab, may be late, and offers choices for a gone
//! target; a notification opens one pane of the remote it came from, and its caller keeps the time.
//! A shown session with no tabs is selected again in both (#558, #600).
//!
//! Pure: the app builds the input from the remote's state and asks again whenever it changes;
//! nothing is kept between calls.
//!
//! Input of `open`:
//!   {"target":{"session":"…","window":"…","block":"…"},
//!    "connected":true,"sessions":["…"],
//!    "session":"…"|null,"window":"…"|null,"focused":"…"|null,
//!    "windows":[{"id":"…","zoomed":"…"|null,"minimized":["…"],"blocks":["…"]}]}
//! `sessions` lists the remote's session ids. `session`, `window` and `focused` are what it shows,
//! and `windows` the tabs of the shown session, in the server's order: each with the block it zooms,
//! the blocks of its minimized layers, and the blocks it draws (its split's, then its floating ones).
//! Output:
//!   {"step":"<Step>"}

const std = @import("std");
const Allocator = std.mem.Allocator;

/// What opening a pane does next. Its name is what crosses JNI.
pub const Step = enum {
    /// Nothing to send: ask again when the remote's state changes.
    wait,
    /// Show the target session (`selectSession`), also when it is shown without its tabs.
    selectSession,
    /// Bring the target pane back from a minimized layer (`restorePane`).
    restore,
    /// Show the target tab (`selectWindow`).
    selectWindow,
    /// Another pane of the target tab is zoomed: undo it (`unzoom`).
    unzoom,
    /// Focus the target pane (`focus`).
    focus,
    /// The target pane is shown and focused: the opening is over.
    ready,
    /// The session, the tab or the pane is not there any more: the opening is over.
    gone,
};

/// The pane a notification opens.
pub const Target = struct {
    session: []const u8,
    window: []const u8,
    block: []const u8,
};

const WindowIn = struct {
    id: []const u8,
    zoomed: ?[]const u8 = null,
    minimized: []const []const u8 = &.{},
    blocks: []const []const u8 = &.{},
};

const Input = struct {
    target: Target,
    connected: bool = false,
    sessions: []const []const u8 = &.{},
    session: ?[]const u8 = null,
    window: ?[]const u8 = null,
    focused: ?[]const u8 = null,
    windows: []const WindowIn = &.{},
};

/// The step of `input` (see the file's comment), as JSON the caller frees with `gpa`. A parse error
/// for input that is not of that shape (JNI gives Kotlin null for it).
pub fn open(gpa: Allocator, input: []const u8) ![]u8 {
    const parsed = try std.json.parseFromSlice(Input, gpa, input, .{ .ignore_unknown_fields = true });
    defer parsed.deinit();
    return std.json.Stringify.valueAlloc(gpa, .{ .step = @tagName(decide(parsed.value)) }, .{});
}

fn decide(in: Input) Step {
    const want = in.target;
    if (!in.connected) return .wait;
    if (!contains(in.sessions, want.session)) return .gone;
    if (!eqlOpt(in.session, want.session)) return .selectSession;
    // The shown session without its tabs is selected again, as a home-screen shortcut's Try Again
    // does: the core asks for them unless they are on their way (its attach answer, a view request,
    // a reconnect's), and asks nothing then (#558, #600). The step stays the same while they come,
    // so it is taken once.
    if (in.windows.len == 0) return .selectSession;
    const tab = for (in.windows) |w| {
        if (std.mem.eql(u8, w.id, want.window)) break w;
    } else return .gone;
    // A minimized pane is restored before its tab is shown: `restorePane` names the tab.
    if (contains(tab.minimized, want.block)) return .restore;
    if (!contains(tab.blocks, want.block)) return .gone;
    if (!eqlOpt(in.window, want.window)) return .selectWindow;
    if (tab.zoomed) |zoom| if (!std.mem.eql(u8, zoom, want.block)) return .unzoom;
    return if (eqlOpt(in.focused, want.block)) .ready else .focus;
}

fn contains(list: []const []const u8, item: []const u8) bool {
    for (list) |x| if (std.mem.eql(u8, x, item)) return true;
    return false;
}

fn eqlOpt(have: ?[]const u8, want: []const u8) bool {
    const h = have orelse return false;
    return std.mem.eql(u8, h, want);
}

/// An input as the app encodes it and the answer the rule gives, character for character.
pub const WireSample = struct {
    input: []const u8,
    answer: []const u8,
};

/// Inputs as Kotlin's `PaneOpenInput` encodes them, each with the rule's answer, byte for byte.
/// Kotlin's `PaneOpenWireTest` (app/src/test) reads these rows from this file, one to a
/// multiline literal, and checks that it encodes the same inputs to the same text and reads the
/// answers: a field the app leaves out or spells otherwise would reach the rule as its default.
/// Ids with a quote and non-ASCII characters, nulls and empty lists cross as they are.
pub const wire_samples = [_]WireSample{
    .{
        .input =
        \\{"target":{"session":"s\"1","window":"탭\"b2","block":"오른\"쪽"},"connected":true,"sessions":["s\"1","세션-2"],"session":"s\"1","window":null,"focused":null,"windows":[{"id":"탭\"b2","zoomed":null,"minimized":[],"blocks":["왼쪽","오른\"쪽"]},{"id":"other","zoomed":"x","minimized":["y"],"blocks":[]}]}
        ,
        .answer =
        \\{"step":"selectWindow"}
        ,
    },
    .{
        .input =
        \\{"target":{"session":"s\"1","window":"탭\"b2","block":"오른\"쪽"},"connected":true,"sessions":["s\"1"],"session":"s\"1","window":"탭\"b2","focused":"왼쪽","windows":[{"id":"탭\"b2","zoomed":"왼쪽","minimized":[],"blocks":["왼쪽","오른\"쪽"]}]}
        ,
        .answer =
        \\{"step":"unzoom"}
        ,
    },
    .{
        .input =
        \\{"target":{"session":"s\"1","window":"탭\"b2","block":"오른\"쪽"},"connected":false,"sessions":[],"session":null,"window":null,"focused":null,"windows":[]}
        ,
        .answer =
        \\{"step":"wait"}
        ,
    },
};

// ---- tests ----

const testing = std.testing;

fn expectStep(want: Step, input: []const u8) !void {
    const text = try open(testing.allocator, input);
    defer testing.allocator.free(text);
    const out = try std.json.parseFromSlice(struct { step: []const u8 }, testing.allocator, text, .{});
    defer out.deinit();
    try testing.expectEqualStrings(@tagName(want), out.value.step);
}

const target = "\"target\":{\"session\":\"s1\",\"window\":\"tab\",\"block\":\"right\"}";
/// The target's tab: `left` in its split, `right` floating.
const t_tab = "{\"id\":\"tab\",\"blocks\":[\"left\",\"right\"]}";
const t_other = "{\"id\":\"other\"}";

/// The input of a notification for pane `right` of tab `tab` of session `s1`, every part of the
/// remote's state given as JSON: connected, its sessions, the session, tab and pane it shows, and the
/// shown session's tabs.
fn state(comptime connected: []const u8, comptime sessions: []const u8, comptime session: []const u8, comptime window: []const u8, comptime focused: []const u8, comptime windows: []const u8) []const u8 {
    return "{" ++ target ++ ",\"connected\":" ++ connected ++ ",\"sessions\":" ++ sessions ++ ",\"session\":" ++ session ++
        ",\"window\":" ++ window ++ ",\"focused\":" ++ focused ++ ",\"windows\":" ++ windows ++ "}";
}

/// The target's pane is shown and focused: the state every other case changes one thing of.
fn ready(comptime part: enum { none, connected, sessions, session, window, focused, windows }, comptime value: []const u8) []const u8 {
    return state(
        if (part == .connected) value else "true",
        if (part == .sessions) value else "[\"s1\"]",
        if (part == .session) value else "\"s1\"",
        if (part == .window) value else "\"tab\"",
        if (part == .focused) value else "\"right\"",
        if (part == .windows) value else "[" ++ t_tab ++ "," ++ t_other ++ "]",
    );
}

// The cases of the Kotlin test it replaces (PaneAlertsTest.openingWaitsForTheOriginalSessionTabAndPaneAndRejectsStaleTargets).

test "a remote that is not connected waits" {
    try expectStep(.wait, ready(.connected, "false"));
}

test "a session the remote does not have is gone" {
    try expectStep(.gone, ready(.sessions, "[]"));
}

test "another session shown selects the target's" {
    try expectStep(.selectSession, ready(.session, "\"elsewhere\""));
}

test "the shown session without its tabs is selected again, which asks for them (#600)" {
    try expectStep(.selectSession, ready(.windows, "[]"));
}

test "another tab shown selects the target's" {
    try expectStep(.selectWindow, ready(.window, "\"other\""));
}

test "another pane zoomed is unzoomed" {
    try expectStep(.unzoom, ready(.windows, "[{\"id\":\"tab\",\"zoomed\":\"left\",\"blocks\":[\"left\",\"right\"]}]"));
}

test "a minimized pane is restored" {
    try expectStep(.restore, ready(.windows, "[{\"id\":\"tab\",\"minimized\":[\"right\"],\"blocks\":[\"left\"]}]"));
}

test "another pane focused focuses the target" {
    try expectStep(.focus, ready(.focused, "\"left\""));
}

test "the target shown and focused is ready" {
    try expectStep(.ready, ready(.none, ""));
}

test "a pane its tab no longer draws is gone, though another tab has it" {
    try expectStep(.gone, ready(.windows, "[{\"id\":\"tab\",\"blocks\":[\"left\"]},{\"id\":\"other\",\"blocks\":[\"left\",\"right\"]}]"));
}

// The branches the Kotlin test did not name.

test "a tab the shown session does not have is gone" {
    try expectStep(.gone, ready(.windows, "[" ++ t_other ++ "]"));
}

test "the target's own zoom is no reason to unzoom" {
    try expectStep(.ready, ready(.windows, "[{\"id\":\"tab\",\"zoomed\":\"right\",\"blocks\":[\"left\",\"right\"]}]"));
    try expectStep(.focus, state("true", "[\"s1\"]", "\"s1\"", "\"tab\"", "\"left\"", "[{\"id\":\"tab\",\"zoomed\":\"right\",\"blocks\":[\"left\",\"right\"]}]"));
}

test "a minimized pane is restored before its tab is shown, and a gone one is gone first" {
    try expectStep(.restore, state("true", "[\"s1\"]", "\"s1\"", "\"other\"", "\"right\"", "[{\"id\":\"tab\",\"minimized\":[\"right\"],\"blocks\":[\"left\"]}," ++ t_other ++ "]"));
    try expectStep(.gone, state("true", "[\"s1\"]", "\"s1\"", "\"other\"", "\"right\"", "[{\"id\":\"tab\",\"blocks\":[\"left\"]}," ++ t_other ++ "]"));
}

test "the tab is shown before another pane's zoom is undone" {
    try expectStep(.selectWindow, state("true", "[\"s1\"]", "\"s1\"", "\"other\"", "\"right\"", "[{\"id\":\"tab\",\"zoomed\":\"left\",\"blocks\":[\"left\",\"right\"]}," ++ t_other ++ "]"));
}

test "nothing shown yet: a connected remote selects the session" {
    try expectStep(.selectSession, state("true", "[\"s1\"]", "null", "null", "null", "[]"));
}

test "a remote that is not connected waits, whatever else it shows" {
    try expectStep(.wait, state("false", "[]", "null", "null", "null", "[]"));
}

test "the first tab of an id is the one read" {
    try expectStep(.gone, ready(.windows, "[{\"id\":\"tab\",\"blocks\":[\"left\"]},{\"id\":\"tab\",\"blocks\":[\"right\"]}]"));
}

test "input of another shape is an error" {
    try testing.expectError(error.SyntaxError, open(testing.allocator, "not json"));
    try testing.expectError(error.MissingField, open(testing.allocator, "{\"connected\":true}"));
}

test "each wire sample gets its answer, character for character" {
    for (wire_samples) |sample| {
        const text = try open(testing.allocator, sample.input);
        defer testing.allocator.free(text);
        try testing.expectEqualStrings(sample.answer, text);
    }
}
