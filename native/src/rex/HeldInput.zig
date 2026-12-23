//! What is typed for a pane that is on its way: a new tab's (#1353), a split's, a floating one or a new session's
//! (#1361). The server makes it, and until it is there the pane before is on screen and has the focus: a letter typed at
//! once would run in that pane's shell, and the rest in the new one. So what the focused pane gets from the intent on is
//! held here, and goes to the new pane once a view shows it. It is kept as it was typed: the terminal it goes to decides
//! how a key or a paste is written.
//!
//! The app learns of the new pane a moment after the core does, and until then sends what is typed to the pane before.
//! So for the rest of `hold_ms` that goes to the new pane too, while the new pane has the focus.
//!
//! It never goes to the pane before: an Enter among it would run a command there, later than it was typed. When the new
//! one does not come, or not within `hold_ms`, it is dropped, and the person is told. A refusal comes before anyone can
//! have seen it, so what is typed after it is held and dropped the same way until `hold_ms` is over.
//!
//! Pure: `Core` gives the time, asks where input goes, and sends.

const std = @import("std");
const Allocator = std.mem.Allocator;

const HeldInput = @This();

/// How long after the intent what was typed still goes to the new pane. Nothing typed shows meanwhile.
pub const hold_ms = 2_000;

/// An Android key event, as `Core.key` takes it.
pub const Key = struct { code: i32, meta: i32, unicode: u32, action: u8, plain: u32 };

pub const Item = union(enum) {
    key: Key,
    text: []u8,
    paste: struct { text: []u8, confirmed: bool },

    fn free(self: Item, gpa: Allocator) void {
        switch (self) {
            .key => {},
            .text => |text| gpa.free(text),
            .paste => |p| gpa.free(p.text),
        }
    }
};

/// What was asked for, by the word the person is told of it with.
pub const What = enum { tab, pane, session };

what: What,
/// The request it comes by: the question to the pane where its shell is, then the create.
request: u64,
/// The pane that had the focus when it was asked for. Owned.
pane: []u8,
asked_ms: i64,
/// The pane made, once the answer named it; for a session the session, whose focused pane it is. Owned.
made: ?[]u8 = null,
/// Off from when the person went to another tab or pane: what is typed then is for that one.
taking: bool = true,
/// The new pane, once it got what was held. Owned.
arrived: ?[]u8 = null,
/// The error the server refused it with. Owned.
refused: ?struct { code: []u8, message: []u8 } = null,
/// What waits, in the order it was typed; once the new pane is there, the keys that went to it.
items: std.ArrayList(Item) = .empty,

pub fn deinit(self: *HeldInput, gpa: Allocator) void {
    for (self.items.items) |item| item.free(gpa);
    self.items.deinit(gpa);
    if (self.made) |made| gpa.free(made);
    if (self.arrived) |block| gpa.free(block);
    if (self.refused) |e| {
        gpa.free(e.code);
        gpa.free(e.message);
    }
    gpa.free(self.pane);
    self.* = undefined;
}

/// Whether input for `block` is the new pane's, with `focused` the pane that has the focus now. Until it got what is
/// held: the pane before, and the one in focus, which may be the new one and must not pass what waits. After: the pane
/// before, while the new one is in focus.
pub fn takes(self: *const HeldInput, block: []const u8, focused: ?[]const u8) bool {
    if (!self.taking) return false;
    const before = std.mem.eql(u8, block, self.pane);
    const now = focused orelse return before and self.arrived == null;
    if (self.arrived) |new| return before and std.mem.eql(u8, now, new);
    return before or std.mem.eql(u8, block, now);
}

/// Whether the key event is the new pane's. A key let go that was pressed before the intent is for the pane that saw it pressed.
pub fn takesKey(self: *const HeldInput, key: Key) bool {
    if (key.action != 1) return true;
    for (self.items.items) |item| if (item == .key and item.key.code == key.code) return true;
    return false;
}

/// The server refused it. Without memory for its words, it counts as one that did not come in time.
pub fn refuse(self: *HeldInput, gpa: Allocator, code: []const u8, message: []const u8) void {
    if (self.refused != null) return;
    const code_copy = gpa.dupe(u8, code) catch return;
    const message_copy = gpa.dupe(u8, message) catch return gpa.free(code_copy);
    self.refused = .{ .code = code_copy, .message = message_copy };
}

pub fn left(self: *const HeldInput, now: i64) i64 {
    return @max(0, self.asked_ms + hold_ms - now);
}

const testing = std.testing;

test "HeldInput: the pane before and the focused one wait, until the person goes elsewhere (#1353)" {
    var held: HeldInput = .{ .what = .tab, .request = 1, .pane = try testing.allocator.dupe(u8, "old"), .asked_ms = 0 };
    defer held.deinit(testing.allocator);
    try testing.expect(held.takes("old", "old"));
    try testing.expect(held.takes("old", "new"));
    try testing.expect(held.takes("new", "new"));
    try testing.expect(!held.takes("beside", "old"));
    try testing.expect(!held.takes("beside", null));
    held.arrived = try testing.allocator.dupe(u8, "new");
    try testing.expect(held.takes("old", "new"));
    try testing.expect(!held.takes("new", "new"));
    try testing.expect(!held.takes("old", "old"));
    try testing.expect(!held.takes("old", null));
    held.taking = false;
    try testing.expect(!held.takes("old", "new"));
}

test "HeldInput: a key let go waits only when its press does (#1353)" {
    var held: HeldInput = .{ .what = .tab, .request = 1, .pane = try testing.allocator.dupe(u8, "old"), .asked_ms = 0 };
    defer held.deinit(testing.allocator);
    const enter: Key = .{ .code = 66, .meta = 0, .unicode = 0, .action = 0, .plain = 0 };
    var up = enter;
    up.action = 1;
    var again = enter;
    again.action = 2;
    try testing.expect(held.takesKey(enter));
    try testing.expect(held.takesKey(again));
    try testing.expect(!held.takesKey(up));
    try held.items.append(testing.allocator, .{ .key = enter });
    try testing.expect(held.takesKey(up));
    up.code = 67;
    try testing.expect(!held.takesKey(up));
}

test "HeldInput: the time counts from the intent (#1353)" {
    var held: HeldInput = .{ .what = .tab, .request = 1, .pane = try testing.allocator.dupe(u8, "old"), .asked_ms = 100 };
    defer held.deinit(testing.allocator);
    try testing.expectEqual(@as(i64, hold_ms), held.left(100));
    try testing.expectEqual(@as(i64, 1), held.left(100 + hold_ms - 1));
    try testing.expectEqual(@as(i64, 0), held.left(100 + hold_ms + 5));
}
