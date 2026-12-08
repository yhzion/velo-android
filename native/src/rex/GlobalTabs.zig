//! One order of every tab of every session of every connected remote (#507, epic #504), and the
//! feel of passing from one place of it to another. The window wheel, the overview's row and its
//! grid all walk this order, so they stop at the same places and feel the same there. Also what
//! the card of a tab of another session does there (#511): when it wants its panes' streams
//! (`cardWants`), what a look at its panes finds (`cardLook`) and what it draws (`cardFace`).
//!
//! Pure: the app builds the input from every remote's state and asks for the order; nothing is
//! kept between calls.
//!
//! Input:
//!   {"remotes":[{"remote":"<row id>","connected":true,
//!                "sessions":[{"session":"session:…","tabs":["window:…"]|null}]}],
//!    "shown":{"remote":"…","session":"…","tab":"…"}|null,
//!    "newTabs":true}
//! Output:
//!   {"slots":[{"remote":"…","session":"…","tab":"window:…"|null,"group":0}],"shown":<index>|-1}
//!
//! Remotes come in the given order (the sidebar's), sessions and tabs in theirs. A remote that is
//! not connected, and a session whose tabs are not known yet (`tabs: null`), add no slots. With
//! `newTabs` each session ends with its New Tab slot (`tab: null`); the wheel asks without them.
//! `shown` is the shown tab's slot; a shown session with no shown tab (`tab: null`) is its New Tab
//! slot, and so has none without `newTabs`.
//! `group` numbers the sessions that have slots, from 0, across remotes: two slots of one group
//! are tabs of one session, and passing between groups crosses a session (or remote) boundary.
//! Groups compare only within one answer (with and without `newTabs` an empty session differs):
//! a session is found again by its `remote` and `session`.

const std = @import("std");
const Allocator = std.mem.Allocator;

/// The feel of passing from one place of the order to the next. Its code is what crosses JNI.
pub const Feel = enum(u8) {
    /// Another tab of the same session: the wheel's light tick.
    tick = 0,
    /// Into another session, or another remote: a distinct tick.
    boundary = 1,
};

/// The feel of passing from a slot of `from_group` to a slot of `to_group`.
pub fn feel(from_group: i32, to_group: i32) Feel {
    return if (from_group == to_group) .tick else .boundary;
}

/// Whether the card of a tab of another session wants the streams of its panes (#511). A card
/// that is `on_screen` asks for them once the row, the grid or the drum it stands in has `rested`
/// there, so a throw opens none for the cards it only passes; one that `wanted` them keeps them
/// while it stays on screen, whatever moves. Off screen it wants none.
pub fn cardWants(on_screen: bool, rested: bool, wanted: bool) bool {
    return on_screen and (wanted or rested);
}

/// What the card of a tab of another session draws (#511). Its code is what crosses JNI.
pub const CardFace = enum(u8) {
    /// The tab's tile and name alone: its panes are not asked for, or none stands to draw.
    tile = 0,
    /// The panes under a cover: they stand (none lost its screen), and either one has yet to
    /// draw the screen it holds, or the panes that came wait covered in their places alone
    /// (#532).
    covered = 1,
    /// The panes, in the tab's layout.
    panes = 2,
};

/// The face of a card that `wanted` its panes' streams (`cardWants`): `ready` once the panes the
/// card keeps stand (`cardLook`), `drawn` once every pane it counts has put a frame of its
/// screen on its surface. No remembered screen: a card that wants nothing, or whose panes do not
/// stand, is its tile.
pub fn cardFace(wanted: bool, ready: bool, drawn: bool) CardFace {
    if (!wanted or !ready) return .tile;
    return if (drawn) .panes else .covered;
}

/// What one look at the panes of a card finds (#511). Its bits cross JNI: `ready` 1, `drawn` 2,
/// `fresh` 4, `keeping` 8 (#532).
pub const CardLook = packed struct(u8) {
    /// The panes the card keeps stand: none of them lost its screen since it held it, and the
    /// tab has panes at all. A pane that came is waited for, not held against them (#532).
    ready: bool = false,
    /// Every pane the card counts has put a frame of that screen on the surface this card gave it.
    drawn: bool = false,
    /// With this look the panes became the ones to draw: their views are made anew, and their
    /// frames count from now.
    fresh: bool = false,
    /// The panes that stay keep what they drew: the panes that came are covered in their places
    /// alone, and the tile stays away while they draw their first frame (#532).
    keeping: bool = false,
    _: u4 = 0,
};

/// One look at the panes of a card, after the look that found `was`. `all_ready`: each pane of
/// the tab holds its snapshot now (a card with no pane is never ready). `remade`: a pane that
/// stayed was made anew since it joined the ones to draw, so the surface it had is gone (#532;
/// the card knows by the pane's generation, which the pane moves before its first frame too).
/// `came`: a pane stands in the tab's layout that the card does not count yet (#532). `lost`: a
/// pane the card counts had its screen at the last look and has it no more (#511). `advanced`:
/// each pane the card counts has put a frame on a surface since it joined the ones to draw.
///
/// The panes that stay keep what they drew when a pane comes: the card waits for the new one
/// alone, covered in its place, and no view of the others is made anew (#532). Another pane that
/// comes while one is waited for keeps the keeping, and the panes that came are waited for
/// together. A pane that lost its screen takes the tile back until its stream has come anew
/// (#511).
pub fn cardLook(was: CardLook, all_ready: bool, remade: bool, came: bool, lost: bool, advanced: bool) CardLook {
    if (!was.ready) return if (all_ready) .{ .ready = true, .fresh = true } else .{};
    if (remade) return .{ .ready = true, .fresh = true };
    if (lost) return .{};
    if (came) return if (was.drawn or was.keeping) .{ .ready = true, .keeping = true } else .{ .ready = true };
    if (was.keeping and !advanced) return .{ .ready = true, .keeping = true };
    // A pane the card counts holds no screen: the wait goes on, with drawn down, so the face is
    // the tile's again while it waits — a keeping look with nothing yet advanced returned above.
    // A look here with `advanced` can only be a tab that holds no pane at all: the card counts a
    // pane as drawn only while it holds its screen (#532), so advanced over panes that are means
    // they all hold their screens, and all_ready stands with them. Such a tab is never ready
    // (all_ready, #511) — the wait has nothing to wait for.
    if (!all_ready) return if (advanced) .{} else .{ .ready = true, .drawn = false };
    return .{ .ready = true, .drawn = was.drawn or advanced };
}

const SessionIn = struct {
    session: []const u8,
    /// Null while the session's tabs are not known.
    tabs: ?[]const []const u8 = null,
};

const RemoteIn = struct {
    remote: []const u8,
    connected: bool = false,
    sessions: []const SessionIn = &.{},
};

const ShownIn = struct {
    remote: []const u8,
    session: []const u8,
    tab: ?[]const u8 = null,
};

const Input = struct {
    remotes: []const RemoteIn = &.{},
    shown: ?ShownIn = null,
    newTabs: bool = false,
};

const Slot = struct {
    remote: []const u8,
    session: []const u8,
    /// Null for the session's New Tab slot.
    tab: ?[]const u8,
    group: u32,
};

/// The order of `input` (see the file's comment), as JSON the caller frees with `gpa`.
/// A parse error for input that is not of that shape (JNI gives Kotlin null for it).
pub fn order(gpa: Allocator, input: []const u8) ![]u8 {
    const parsed = try std.json.parseFromSlice(Input, gpa, input, .{ .ignore_unknown_fields = true });
    defer parsed.deinit();
    const in = parsed.value;

    var slots: std.ArrayList(Slot) = .empty;
    defer slots.deinit(gpa);
    var shown: i64 = -1;
    var group: u32 = 0;

    for (in.remotes) |r| {
        if (!r.connected) continue;
        for (r.sessions) |s| {
            const tabs = s.tabs orelse continue;
            if (tabs.len == 0 and !in.newTabs) continue;
            for (tabs) |t| {
                if (shown < 0 and isShown(in.shown, r.remote, s.session, t)) shown = @intCast(slots.items.len);
                try slots.append(gpa, .{ .remote = r.remote, .session = s.session, .tab = t, .group = group });
            }
            if (in.newTabs) {
                if (shown < 0 and isShown(in.shown, r.remote, s.session, null)) shown = @intCast(slots.items.len);
                try slots.append(gpa, .{ .remote = r.remote, .session = s.session, .tab = null, .group = group });
            }
            group += 1;
        }
    }

    return std.json.Stringify.valueAlloc(gpa, .{ .slots = slots.items, .shown = shown }, .{});
}

/// Whether the slot of `tab` (null: the New Tab slot) in `session` on `remote` is the shown place.
/// A shown session without a shown tab is its New Tab slot (decision D5).
fn isShown(shown: ?ShownIn, remote: []const u8, session: []const u8, tab: ?[]const u8) bool {
    const s = shown orelse return false;
    if (!std.mem.eql(u8, s.remote, remote) or !std.mem.eql(u8, s.session, session)) return false;
    const want = s.tab orelse return tab == null;
    const have = tab orelse return false;
    return std.mem.eql(u8, want, have);
}

// ---- tests ----

const testing = std.testing;

/// The order of `input`, parsed back for the checks.
const Out = struct {
    slots: []const Slot,
    shown: i64,
};

fn orderOf(input: []const u8) !std.json.Parsed(Out) {
    const text = try order(testing.allocator, input);
    defer testing.allocator.free(text);
    return std.json.parseFromSlice(Out, testing.allocator, text, .{ .allocate = .alloc_always });
}

fn expectSlot(slot: Slot, remote: []const u8, session: []const u8, tab: ?[]const u8, group: u32) !void {
    try testing.expectEqualStrings(remote, slot.remote);
    try testing.expectEqualStrings(session, slot.session);
    if (tab) |t| {
        try testing.expect(slot.tab != null);
        try testing.expectEqualStrings(t, slot.tab.?);
    } else try testing.expect(slot.tab == null);
    try testing.expectEqual(group, slot.group);
}

const two_remotes =
    \\{"remotes":[
    \\  {"remote":"mac","connected":true,"sessions":[
    \\    {"session":"session:b","tabs":["window:b2","window:b1"]},
    \\    {"session":"session:a","tabs":["window:a1"]}]},
    \\  {"remote":"ws","connected":true,"sessions":[
    \\    {"session":"session:v","tabs":["window:v1","window:v2"]}]}],
    \\ "shown":null,"newTabs":false}
;

test "remotes keep the given order, sessions and tabs theirs" {
    const out = try orderOf(two_remotes);
    defer out.deinit();
    const s = out.value.slots;
    try testing.expectEqual(@as(usize, 5), s.len);
    try expectSlot(s[0], "mac", "session:b", "window:b2", 0);
    try expectSlot(s[1], "mac", "session:b", "window:b1", 0);
    try expectSlot(s[2], "mac", "session:a", "window:a1", 1);
    try expectSlot(s[3], "ws", "session:v", "window:v1", 2);
    try expectSlot(s[4], "ws", "session:v", "window:v2", 2);
}

test "a disconnected remote has no slots" {
    const out = try orderOf(
        \\{"remotes":[
        \\  {"remote":"off","connected":false,"sessions":[{"session":"session:x","tabs":["window:x1"]}]},
        \\  {"remote":"on","connected":true,"sessions":[{"session":"session:y","tabs":["window:y1"]}]}],
        \\ "shown":{"remote":"off","session":"session:x","tab":"window:x1"},"newTabs":true}
    );
    defer out.deinit();
    const s = out.value.slots;
    try testing.expectEqual(@as(usize, 2), s.len);
    try expectSlot(s[0], "on", "session:y", "window:y1", 0);
    try expectSlot(s[1], "on", "session:y", null, 0);
    // Its shown tab is not in the order either.
    try testing.expectEqual(@as(i64, -1), out.value.shown);
}

test "a session with unknown tabs has no slots" {
    const out = try orderOf(
        \\{"remotes":[{"remote":"mac","connected":true,"sessions":[
        \\  {"session":"session:u","tabs":null},
        \\  {"session":"session:k","tabs":["window:k1"]},
        \\  {"session":"session:w"}]}],
        \\ "shown":null,"newTabs":true}
    );
    defer out.deinit();
    const s = out.value.slots;
    try testing.expectEqual(@as(usize, 2), s.len);
    // Not even a New Tab slot, and no group number of its own.
    try expectSlot(s[0], "mac", "session:k", "window:k1", 0);
    try expectSlot(s[1], "mac", "session:k", null, 0);
}

test "each session ends with its New Tab slot when asked" {
    const out = try orderOf(
        \\{"remotes":[
        \\  {"remote":"mac","connected":true,"sessions":[
        \\    {"session":"session:b","tabs":["window:b2","window:b1"]},
        \\    {"session":"session:a","tabs":["window:a1"]}]},
        \\  {"remote":"ws","connected":true,"sessions":[
        \\    {"session":"session:v","tabs":["window:v1"]}]}],
        \\ "shown":null,"newTabs":true}
    );
    defer out.deinit();
    const s = out.value.slots;
    try testing.expectEqual(@as(usize, 7), s.len);
    try expectSlot(s[0], "mac", "session:b", "window:b2", 0);
    try expectSlot(s[1], "mac", "session:b", "window:b1", 0);
    try expectSlot(s[2], "mac", "session:b", null, 0);
    try expectSlot(s[3], "mac", "session:a", "window:a1", 1);
    try expectSlot(s[4], "mac", "session:a", null, 1);
    try expectSlot(s[5], "ws", "session:v", "window:v1", 2);
    try expectSlot(s[6], "ws", "session:v", null, 2);
}

test "no New Tab slots for the wheel" {
    const out = try orderOf(two_remotes);
    defer out.deinit();
    for (out.value.slots) |slot| try testing.expect(slot.tab != null);
}

test "an empty session has only its New Tab slot when asked" {
    const input_with =
        \\{"remotes":[{"remote":"mac","connected":true,"sessions":[
        \\  {"session":"session:e","tabs":[]},
        \\  {"session":"session:f","tabs":["window:f1"]}]}],
        \\ "shown":null,"newTabs":true}
    ;
    const with = try orderOf(input_with);
    defer with.deinit();
    try testing.expectEqual(@as(usize, 3), with.value.slots.len);
    try expectSlot(with.value.slots[0], "mac", "session:e", null, 0);
    try expectSlot(with.value.slots[1], "mac", "session:f", "window:f1", 1);
    try expectSlot(with.value.slots[2], "mac", "session:f", null, 1);

    // Without New Tab slots it has nothing to show, and takes no group number.
    const without = try orderOf(
        \\{"remotes":[{"remote":"mac","connected":true,"sessions":[
        \\  {"session":"session:e","tabs":[]},
        \\  {"session":"session:f","tabs":["window:f1"]}]}],
        \\ "shown":null,"newTabs":false}
    );
    defer without.deinit();
    try testing.expectEqual(@as(usize, 1), without.value.slots.len);
    try expectSlot(without.value.slots[0], "mac", "session:f", "window:f1", 0);
}

test "shown is the shown tab's slot, -1 without one" {
    const shown =
        \\{"remotes":[
        \\  {"remote":"mac","connected":true,"sessions":[{"session":"session:a","tabs":["window:1","window:2"]}]},
        \\  {"remote":"ws","connected":true,"sessions":[{"session":"session:a","tabs":["window:1","window:2"]}]}],
        \\ "shown":{"remote":"ws","session":"session:a","tab":"window:2"},"newTabs":true}
    ;
    const out = try orderOf(shown);
    defer out.deinit();
    // The same ids on another remote are another place: mac's 2 slots and its New Tab come first.
    try testing.expectEqual(@as(i64, 4), out.value.shown);

    const cases = [_][]const u8{
        // No shown tab at all.
        \\{"remotes":[{"remote":"mac","connected":true,"sessions":[{"session":"session:a","tabs":["window:1"]}]}],
        \\ "shown":null,"newTabs":true}
        ,
        // A shown tab that is not in the order.
        \\{"remotes":[{"remote":"mac","connected":true,"sessions":[{"session":"session:a","tabs":["window:1"]}]}],
        \\ "shown":{"remote":"mac","session":"session:a","tab":"window:9"},"newTabs":true}
        ,
        // A shown session with no shown tab has no slot without New Tab slots (the wheel).
        \\{"remotes":[{"remote":"mac","connected":true,"sessions":[{"session":"session:a","tabs":[]}]}],
        \\ "shown":{"remote":"mac","session":"session:a","tab":null},"newTabs":false}
        ,
        // The shown session's tabs are not known yet.
        \\{"remotes":[{"remote":"mac","connected":true,"sessions":[{"session":"session:a","tabs":null}]}],
        \\ "shown":{"remote":"mac","session":"session:a","tab":"window:1"},"newTabs":false}
        ,
    };
    for (cases) |case| {
        const none = try orderOf(case);
        defer none.deinit();
        try testing.expectEqual(@as(i64, -1), none.value.shown);
    }
}

test "a shown session with no shown tab is its New Tab slot when asked" {
    const input =
        \\{"remotes":[{"remote":"mac","connected":true,"sessions":[
        \\  {"session":"session:a","tabs":["window:1"]},
        \\  {"session":"session:e","tabs":[]}]}],
        \\ "shown":{"remote":"mac","session":"session:e","tab":null},"newTabs":true}
    ;
    const with = try orderOf(input);
    defer with.deinit();
    // session:a's tab and New Tab come first; session:e has only its New Tab slot.
    try testing.expectEqual(@as(i64, 2), with.value.shown);
    try expectSlot(with.value.slots[2], "mac", "session:e", null, 1);

    // A session with tabs but none shown lands on its New Tab slot too, never on a tab.
    const tabs = try orderOf(
        \\{"remotes":[{"remote":"mac","connected":true,"sessions":[{"session":"session:a","tabs":["window:1","window:2"]}]}],
        \\ "shown":{"remote":"mac","session":"session:a","tab":null},"newTabs":true}
    );
    defer tabs.deinit();
    try testing.expectEqual(@as(i64, 2), tabs.value.shown);

    // Without New Tab slots (the wheel) it has none.
    const wheel = try orderOf(
        \\{"remotes":[{"remote":"mac","connected":true,"sessions":[
        \\  {"session":"session:a","tabs":["window:1"]},
        \\  {"session":"session:e","tabs":[]}]}],
        \\ "shown":{"remote":"mac","session":"session:e","tab":null},"newTabs":false}
    );
    defer wheel.deinit();
    try testing.expectEqual(@as(i64, -1), wheel.value.shown);
}

test "groups count sessions across remotes" {
    const out = try orderOf(
        \\{"remotes":[
        \\  {"remote":"a","connected":true,"sessions":[
        \\    {"session":"session:1","tabs":["window:1"]},
        \\    {"session":"session:2","tabs":["window:2","window:3"]}]},
        \\  {"remote":"gone","connected":false,"sessions":[{"session":"session:9","tabs":["window:9"]}]},
        \\  {"remote":"b","connected":true,"sessions":[
        \\    {"session":"session:1","tabs":["window:1"]}]},
        \\  {"remote":"c","connected":true,"sessions":[]},
        \\  {"remote":"d","connected":true,"sessions":[
        \\    {"session":"session:4","tabs":["window:4"]}]}],
        \\ "shown":null,"newTabs":false}
    );
    defer out.deinit();
    const groups = [_]u32{ 0, 1, 1, 2, 3 };
    try testing.expectEqual(groups.len, out.value.slots.len);
    for (groups, out.value.slots) |g, slot| try testing.expectEqual(g, slot.group);
}

test "feel is tick inside a group and boundary across groups" {
    try testing.expectEqual(Feel.tick, feel(0, 0));
    try testing.expectEqual(Feel.tick, feel(3, 3));
    try testing.expectEqual(Feel.boundary, feel(0, 1));
    try testing.expectEqual(Feel.boundary, feel(2, 1));
    try testing.expectEqual(Feel.boundary, feel(0, 5));
    // The codes that cross JNI.
    try testing.expectEqual(@as(u8, 0), @intFromEnum(Feel.tick));
    try testing.expectEqual(@as(u8, 1), @intFromEnum(Feel.boundary));
}

test "a card wants its streams once it rests on screen, and keeps them while it stays there" {
    // A throw passes the card: on screen, never at rest.
    try testing.expect(!cardWants(true, false, false));
    // The row rests with the card on screen.
    try testing.expect(cardWants(true, true, false));
    // The row moves again and the card stays on screen: its streams stay.
    try testing.expect(cardWants(true, false, true));
    // Off screen it wants none, at rest or not, whatever it wanted.
    try testing.expect(!cardWants(false, true, true));
    try testing.expect(!cardWants(false, false, true));
    try testing.expect(!cardWants(false, true, false));
}

test "a card is its tile until every pane has drawn its latest screen" {
    try testing.expectEqual(CardFace.tile, cardFace(false, false, false));
    // Asked for, nothing has come.
    try testing.expectEqual(CardFace.tile, cardFace(true, false, false));
    // Every snapshot is in: the panes come under the tile, which stays until each has a frame.
    try testing.expectEqual(CardFace.covered, cardFace(true, true, false));
    try testing.expectEqual(CardFace.panes, cardFace(true, true, true));
    // A screen that is no longer asked for is not shown, however ready it was.
    try testing.expectEqual(CardFace.tile, cardFace(false, true, true));
    // A pane that lost its screen (its stream started over) takes the card back to its tile.
    try testing.expectEqual(CardFace.tile, cardFace(true, false, true));
    // The codes that cross JNI.
    try testing.expectEqual(@as(u8, 0), @intFromEnum(CardFace.tile));
    try testing.expectEqual(@as(u8, 1), @intFromEnum(CardFace.covered));
    try testing.expectEqual(@as(u8, 2), @intFromEnum(CardFace.panes));
}

test "a look at a card's panes: ready, then drawn, and fresh when they are other panes" {
    const none: CardLook = .{};
    // Asked for, and a pane has no screen yet.
    try testing.expectEqual(none, cardLook(none, false, false, false, false, false));
    // Every snapshot is in: the panes are fresh, and none has drawn for this card.
    const came = cardLook(none, true, false, false, false, false);
    try testing.expectEqual(CardLook{ .ready = true, .fresh = true }, came);
    // A look later one pane has not drawn: still covered, and no longer fresh.
    const waits = cardLook(came, true, false, false, false, false);
    try testing.expectEqual(CardLook{ .ready = true }, waits);
    // Each has drawn: drawn, and it stays so while they are these panes.
    const drew = cardLook(waits, true, false, false, false, true);
    try testing.expectEqual(CardLook{ .ready = true, .drawn = true }, drew);
    try testing.expectEqual(drew, cardLook(drew, true, false, false, false, false));
    // A pane was made anew between two looks: fresh again, nothing drawn.
    try testing.expectEqual(CardLook{ .ready = true, .fresh = true }, cardLook(drew, true, true, false, false, true));
    // A pane lost its screen: nothing, and fresh when it is back.
    try testing.expectEqual(none, cardLook(drew, false, false, false, true, true));
    try testing.expectEqual(CardLook{ .ready = true, .fresh = true }, cardLook(none, true, false, false, false, false));
    // The bits that cross JNI.
    try testing.expectEqual(@as(u8, 1), @as(u8, @bitCast(CardLook{ .ready = true })));
    try testing.expectEqual(@as(u8, 2), @as(u8, @bitCast(CardLook{ .drawn = true })));
    try testing.expectEqual(@as(u8, 4), @as(u8, @bitCast(CardLook{ .fresh = true })));
}

test "a card keeps the panes that stay when a pane comes, and waits for it alone" {
    // The card drew its panes.
    const drew = CardLook{ .ready = true, .drawn = true };
    // A split stands a pane beside them: the panes that stay keep what they drew, covered in the
    // new pane's place alone, and no view was made anew.
    const waits = cardLook(drew, false, false, true, false, false);
    try testing.expectEqual(CardLook{ .ready = true, .keeping = true }, waits);
    // The new pane holds its screen, but has drawn no frame of its own yet: still kept.
    const still = cardLook(waits, true, false, false, false, false);
    try testing.expectEqual(CardLook{ .ready = true, .keeping = true }, still);
    // A pane that came and even drew in the look that counts it (its stream was quick, or the
    // look ran in the frame the pane came in) is waited for all the same, for its look's sake:
    // the panes that stay saw their face stand one look longer.
    const quick = cardLook(drew, true, false, true, false, true);
    try testing.expectEqual(CardLook{ .ready = true, .keeping = true }, quick);
    // A look later it has drawn: the cover lifts, and no view was made anew.
    try testing.expectEqual(drew, cardLook(quick, true, false, false, false, true));
    // It draws its first frame after all: the cover lifts.
    try testing.expectEqual(drew, cardLook(still, true, false, false, false, true));
    // A pane that comes while a pane that came is waited for keeps the keeping: the panes that
    // came are waited for together under their covers, and the panes that stay keep what they
    // drew. A look later the first of them has drawn and the second has not: the wait holds.
    const waitsMore = cardLook(waits, false, false, true, false, false);
    try testing.expectEqual(CardLook{ .ready = true, .keeping = true }, waitsMore);
    try testing.expectEqual(CardLook{ .ready = true, .keeping = true }, cardLook(waitsMore, true, false, false, false, false));
    // A pane went (a pane closed, a zoom): the panes that stay stay drawn, and nothing is waited for.
    try testing.expectEqual(drew, cardLook(drew, true, false, false, false, false));
    // A counted pane that holds no screen, and that the card did not see hold one at the look
    // before (so no lost), is waited for as the first screen is: drawn falls, and the face is
    // the tile's again while its screen comes.
    try testing.expectEqual(CardLook{ .ready = true, .drawn = false }, cardLook(drew, false, false, false, false, false));
    // A staying pane that lost its screen is: the tile comes back for the panes it had.
    try testing.expectEqual(CardLook{}, cardLook(drew, false, false, false, true, false));
    // Made anew while a pane had come: the remake wins, and the views are made anew for both.
    try testing.expectEqual(CardLook{ .ready = true, .fresh = true }, cardLook(drew, false, true, true, false, false));
    // A pane that comes while the card has drawn nothing yet is no keeping: the first screen is
    // waited for as a whole, under the tile.
    const first = CardLook{ .ready = true };
    try testing.expectEqual(first, cardLook(first, true, false, true, false, false));
}

test "a tab that holds no pane is never ready, whatever it drew" {
    // The card drew its panes.
    const drew = CardLook{ .ready = true, .drawn = true };
    // The tab's last pane closed: every counted pane drew (advanced), and none holds a screen —
    // there is no pane left to wait for or to show. The tile.
    try testing.expectEqual(CardLook{}, cardLook(drew, false, false, false, false, true));
    // The same while a pane that came was waited for: the wait has nothing to wait for either.
    const waits = CardLook{ .ready = true, .keeping = true };
    try testing.expectEqual(CardLook{}, cardLook(waits, false, false, false, false, true));
    // A pane that the card waits for has yet to hold its first screen: the keeping goes on,
    // for the screen it will hold is a real one to wait for.
    try testing.expectEqual(waits, cardLook(waits, false, false, false, false, false));
}

test "a pane that drew before its stream was restored is waited for, not a tile" {
    // The card drew its panes, a pane came, and the card waits for it: keeping.
    const waits = CardLook{ .ready = true, .keeping = true };
    // The pane that came put its first frame up before its stream was restored — the render
    // thread draws as soon as the surface arrives, the snapshot is restored later — and the
    // card counts a pane as drawn only while it holds its screen (#532): this look comes with
    // `advanced` false, so the keeping goes on, the panes that stay keep what they drew, and
    // the pane's screen, when it comes, makes no view anew.
    try testing.expectEqual(waits, cardLook(waits, false, false, false, false, false));
    // The same look with `advanced` true can only be a tab with no pane at all (a counted pane
    // is counted as drawn only while it holds its screen): never ready, the tile.
    try testing.expectEqual(CardLook{}, cardLook(waits, false, false, false, false, true));
    // A card that has drawn nothing yet waits the same way under the tile, with drawn down.
    const first = CardLook{ .ready = true };
    try testing.expectEqual(CardLook{ .ready = true, .drawn = false }, cardLook(first, false, false, false, false, false));
}

test "a pane made anew that has drawn no frame yet is fresh all the same" {
    // The card waits for a pane's first frame.
    const waits = CardLook{ .ready = true };
    // Its pane was made anew between two looks, and its stream is back before the next one: no
    // frame went back for a count of frames to see, and its generation did. Fresh: the views are
    // made anew, so the new pane gets a surface of its own.
    try testing.expectEqual(CardLook{ .ready = true, .fresh = true }, cardLook(waits, true, true, false, false, false));
    // A pane that drew and was made anew is fresh too, whatever it drew since it joined.
    const drew = CardLook{ .ready = true, .drawn = true };
    try testing.expectEqual(CardLook{ .ready = true, .fresh = true }, cardLook(drew, true, true, false, false, true));
    // Made anew while a pane that came was waited for: fresh wins, and the views are made anew.
    const keeps = CardLook{ .ready = true, .keeping = true };
    try testing.expectEqual(CardLook{ .ready = true, .fresh = true }, cardLook(keeps, true, true, false, false, false));
}

test "input that is not the order's shape is an error, not a crash" {
    for ([_][]const u8{ "{", "[]", "not json", "{\"remotes\":[{\"connected\":true}]}" }) |bad| {
        if (order(testing.allocator, bad)) |text| {
            testing.allocator.free(text);
            return error.TestExpectedError;
        } else |_| {}
    }
    // Unknown fields are left alone, and missing ones take their defaults.
    const text = try order(testing.allocator, "{\"extra\":1}");
    defer testing.allocator.free(text);
    try testing.expectEqualStrings("{\"slots\":[],\"shown\":-1}", text);
}
