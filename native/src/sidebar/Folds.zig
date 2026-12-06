//! The sidebar's folds that Velo keeps (#668): of the remotes and sessions a person folded with
//! their chevrons, the ones still there. Velo keeps the folds across the sidebar's closing and
//! across restarts, and forgets a fold once what it folds is gone: a remote that is no longer
//! saved, with its sessions' folds, and a session its remote's server no longer lists.
//!
//! Pure: the app builds the input from the saved remotes and their states, and keeps what comes
//! back; nothing is kept between calls.
//!
//! Input:
//!   {"remotes":[{"remote":"<saved remote id>","sessions":["session:…"]|null}],
//!    "folded":{"remotes":["<remote id>"],"sessions":[{"remote":"<remote id>","session":"session:…"}]}}
//! Output:
//!   {"remotes":["<remote id>"],"sessions":[{"remote":"<remote id>","session":"session:…"}]}
//!
//! `remotes` holds every remote saved on the phone. A remote's `sessions` is the list its server
//! gave, or null while that list is not known (the remote is offline, disconnected, connecting or
//! reconnecting): such a remote forgets nothing, as its sessions are unknown, not gone. A session
//! is its remote's id and the server's id of it, as two remotes may list the same server's
//! sessions (one server saved under two addresses). The folds that stay keep their order.

const std = @import("std");
const Allocator = std.mem.Allocator;

const RemoteIn = struct {
    remote: []const u8,
    /// Null while the remote's list is not known.
    sessions: ?[]const []const u8 = null,
};

const SessionFold = struct {
    remote: []const u8,
    session: []const u8,
};

const FoldsIn = struct {
    remotes: []const []const u8 = &.{},
    sessions: []const SessionFold = &.{},
};

const Input = struct {
    remotes: []const RemoteIn = &.{},
    folded: FoldsIn = .{},
};

/// The saved remote `id` of `remotes`; null when none is.
fn saved(remotes: []const RemoteIn, id: []const u8) ?RemoteIn {
    for (remotes) |r| if (std.mem.eql(u8, r.remote, id)) return r;
    return null;
}

/// Whether `list` holds `id`.
fn holds(list: []const []const u8, id: []const u8) bool {
    for (list) |s| if (std.mem.eql(u8, s, id)) return true;
    return false;
}

/// The folds of `input` that stay (see the file's comment), as JSON the caller frees with `gpa`.
/// A parse error for input that is not of that shape (JNI gives Kotlin null for it).
pub fn kept(gpa: Allocator, input: []const u8) ![]u8 {
    const parsed = try std.json.parseFromSlice(Input, gpa, input, .{ .ignore_unknown_fields = true });
    defer parsed.deinit();
    const in = parsed.value;

    var remotes: std.ArrayList([]const u8) = .empty;
    defer remotes.deinit(gpa);
    for (in.folded.remotes) |id| {
        if (saved(in.remotes, id) != null) try remotes.append(gpa, id);
    }

    var sessions: std.ArrayList(SessionFold) = .empty;
    defer sessions.deinit(gpa);
    for (in.folded.sessions) |fold| {
        const remote = saved(in.remotes, fold.remote) orelse continue;
        // A list not known yet forgets nothing.
        const listed = remote.sessions orelse {
            try sessions.append(gpa, fold);
            continue;
        };
        if (holds(listed, fold.session)) try sessions.append(gpa, fold);
    }

    return std.json.Stringify.valueAlloc(gpa, .{ .remotes = remotes.items, .sessions = sessions.items }, .{});
}

// ---- tests ----

const testing = std.testing;

const Out = struct {
    remotes: []const []const u8,
    sessions: []const SessionFold,
};

fn keptOf(input: []const u8) !std.json.Parsed(Out) {
    const text = try kept(testing.allocator, input);
    defer testing.allocator.free(text);
    return std.json.parseFromSlice(Out, testing.allocator, text, .{ .allocate = .alloc_always });
}

fn expectSessions(want: []const SessionFold, have: []const SessionFold) !void {
    try testing.expectEqual(want.len, have.len);
    for (want, have) |w, h| {
        try testing.expectEqualStrings(w.remote, h.remote);
        try testing.expectEqualStrings(w.session, h.session);
    }
}

fn expectRemotes(want: []const []const u8, have: []const []const u8) !void {
    try testing.expectEqual(want.len, have.len);
    for (want, have) |w, h| try testing.expectEqualStrings(w, h);
}

test "SidebarFolds: a fold of a session its remote still lists stays" {
    const out = try keptOf(
        \\{"remotes":[{"remote":"remote:mac","sessions":["session:a","session:b"]}],
        \\ "folded":{"remotes":["remote:mac"],"sessions":[{"remote":"remote:mac","session":"session:b"},{"remote":"remote:mac","session":"session:a"}]}}
    );
    defer out.deinit();
    try expectRemotes(&.{"remote:mac"}, out.value.remotes);
    // In the order they were folded.
    try expectSessions(&.{ .{ .remote = "remote:mac", .session = "session:b" }, .{ .remote = "remote:mac", .session = "session:a" } }, out.value.sessions);
}

test "SidebarFolds: a session gone from its remote's list is forgotten" {
    const out = try keptOf(
        \\{"remotes":[{"remote":"remote:mac","sessions":["session:a"]}],
        \\ "folded":{"remotes":[],"sessions":[{"remote":"remote:mac","session":"session:a"},{"remote":"remote:mac","session":"session:gone"}]}}
    );
    defer out.deinit();
    try expectSessions(&.{.{ .remote = "remote:mac", .session = "session:a" }}, out.value.sessions);
}

test "SidebarFolds: a remote whose list is empty forgets every session's fold" {
    const out = try keptOf(
        \\{"remotes":[{"remote":"remote:mac","sessions":[]}],
        \\ "folded":{"remotes":["remote:mac"],"sessions":[{"remote":"remote:mac","session":"session:a"}]}}
    );
    defer out.deinit();
    // The remote's own fold stays: it is still saved.
    try expectRemotes(&.{"remote:mac"}, out.value.remotes);
    try expectSessions(&.{}, out.value.sessions);
}

test "SidebarFolds: a remote whose list is not known forgets nothing" {
    const out = try keptOf(
        \\{"remotes":[{"remote":"remote:nas","sessions":null},{"remote":"remote:pc"}],
        \\ "folded":{"remotes":["remote:nas"],"sessions":[{"remote":"remote:nas","session":"session:x"},{"remote":"remote:pc","session":"session:y"}]}}
    );
    defer out.deinit();
    try expectRemotes(&.{"remote:nas"}, out.value.remotes);
    try expectSessions(&.{ .{ .remote = "remote:nas", .session = "session:x" }, .{ .remote = "remote:pc", .session = "session:y" } }, out.value.sessions);
}

test "SidebarFolds: a remote no longer saved forgets its own fold and its sessions' folds" {
    const out = try keptOf(
        \\{"remotes":[{"remote":"remote:mac","sessions":null}],
        \\ "folded":{"remotes":["remote:gone","remote:mac"],"sessions":[{"remote":"remote:gone","session":"session:a"},{"remote":"remote:mac","session":"session:a"}]}}
    );
    defer out.deinit();
    try expectRemotes(&.{"remote:mac"}, out.value.remotes);
    try expectSessions(&.{.{ .remote = "remote:mac", .session = "session:a" }}, out.value.sessions);
}

test "SidebarFolds: a session is its remote's: another remote listing the same id keeps no fold of it" {
    // One server saved under two addresses lists the same sessions on both remotes.
    const out = try keptOf(
        \\{"remotes":[{"remote":"remote:dns","sessions":["session:a"]},{"remote":"remote:ip","sessions":[]}],
        \\ "folded":{"remotes":[],"sessions":[{"remote":"remote:ip","session":"session:a"},{"remote":"remote:dns","session":"session:a"}]}}
    );
    defer out.deinit();
    try expectSessions(&.{.{ .remote = "remote:dns", .session = "session:a" }}, out.value.sessions);
}

test "SidebarFolds: no folds keep nothing, and input of another shape is an error" {
    const out = try keptOf(
        \\{"remotes":[{"remote":"remote:mac","sessions":["session:a"]}]}
    );
    defer out.deinit();
    try expectRemotes(&.{}, out.value.remotes);
    try expectSessions(&.{}, out.value.sessions);
    try testing.expectError(error.UnexpectedToken, kept(testing.allocator, "[]"));
    try testing.expectError(error.MissingField, kept(testing.allocator, "{\"remotes\":[{\"sessions\":[]}]}"));
}

test "SidebarFolds: the output as it crosses JNI" {
    const text = try kept(testing.allocator,
        \\{"remotes":[{"remote":"remote:mac","sessions":["session:a"]}],
        \\ "folded":{"remotes":["remote:mac"],"sessions":[{"remote":"remote:mac","session":"session:a"}]}}
    );
    defer testing.allocator.free(text);
    try testing.expectEqualStrings(
        \\{"remotes":["remote:mac"],"sessions":[{"remote":"remote:mac","session":"session:a"}]}
    , text);
}
