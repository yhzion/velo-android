//! Whether a remote's Rex server is older than the latest Stable (#620). Pure rules, no I/O:
//! the app reads Rex's official release list (`https://blob.superlogical.com/api/releases/rex/stable`)
//! and keeps what each remote's `server.version` said; these rules read the list and compare.

const std = @import("std");
const testing = std.testing;
const Allocator = std.mem.Allocator;

/// What the remotes list and the Details panel say of a server.
pub const Verdict = enum(u8) {
    /// Not known: the server's version or the latest Stable is missing, or one of them cannot
    /// be read. Nothing is shown.
    unknown = 0,
    /// The latest Stable, or newer.
    current = 1,
    /// Older than the latest Stable: the row and the panel say so.
    older = 2,
};

/// A release list longer than this is not read.
pub const max_list_bytes = 64 * 1024;

/// The least of a commit's hex digits that names it: `git`'s shortest abbreviation.
const min_commit_digits = 7;

/// Whether the server that said [server_version] and [server_commit] is older than the latest
/// Stable, [stable_version] at [stable_commit] (`stable`'s answer; empty when the list could not be
/// read). The commit decides first: a server on Stable's commit is current whatever version it says
/// (the Mac app's bundled server says a preview version for it). Otherwise, or with no commit, the
/// versions' `major.minor.patch` do: a preview or a snapshot of the same or a later version is not
/// older. What cannot be read is `unknown`, never a guess.
pub fn verdict(server_version: []const u8, server_commit: []const u8, stable_version: []const u8, stable_commit: []const u8) Verdict {
    if (server_version.len == 0 or stable_version.len == 0) return .unknown;
    if (sameCommit(server_commit, stable_commit)) return .current;
    const server = core(server_version) orelse return .unknown;
    const latest = core(stable_version) orelse return .unknown;
    return if (std.mem.order(u32, &server, &latest) == .lt) .older else .current;
}

/// Whether two commits name the same one: both hex, the shorter one a prefix of the other, in
/// any case, and at least `min_commit_digits` long.
fn sameCommit(a: []const u8, b: []const u8) bool {
    if (!isCommit(a) or !isCommit(b)) return false;
    const n = @min(a.len, b.len);
    return std.ascii.eqlIgnoreCase(a[0..n], b[0..n]);
}

fn isCommit(text: []const u8) bool {
    if (text.len < min_commit_digits or text.len > 64) return false;
    for (text) |ch| if (!std.ascii.isHex(ch)) return false;
    return true;
}

/// A version's `major.minor.patch`, after an optional `v`; what follows must start with `-` (a
/// pre-release) or `+` (build metadata). Null for anything else.
fn core(version: []const u8) ?[3]u32 {
    var rest = if (std.mem.startsWith(u8, version, "v")) version[1..] else version;
    var out: [3]u32 = undefined;
    for (&out, 0..) |*part, i| {
        var end: usize = 0;
        while (end < rest.len and std.ascii.isDigit(rest[end])) end += 1;
        if (end == 0) return null;
        part.* = std.fmt.parseInt(u32, rest[0..end], 10) catch return null;
        rest = rest[end..];
        if (i < 2) {
            if (rest.len == 0 or rest[0] != '.') return null;
            rest = rest[1..];
        }
    }
    if (rest.len > 0 and rest[0] != '-' and rest[0] != '+') return null;
    return out;
}

/// The latest Stable in Rex's release list [text], as `{"version","commit"}` (the commit empty
/// when the list has none, or one that is not a commit); null for text that is not Rex's Stable
/// list with a version `verdict` can read. The caller frees the answer.
pub fn stable(gpa: Allocator, text: []const u8) !?[]u8 {
    if (text.len > max_list_bytes) return null;
    const List = struct { product: []const u8, channel: []const u8, version: []const u8, commit: ?[]const u8 = null };
    const parsed = std.json.parseFromSlice(List, gpa, text, .{ .ignore_unknown_fields = true }) catch |err| switch (err) {
        error.OutOfMemory => return error.OutOfMemory,
        else => return null,
    };
    defer parsed.deinit();
    const list = parsed.value;
    if (!std.mem.eql(u8, list.product, "rex") or !std.mem.eql(u8, list.channel, "stable")) return null;
    if (core(list.version) == null) return null;
    const commit = if (list.commit) |c| (if (isCommit(c)) c else "") else "";
    return try std.json.Stringify.valueAlloc(gpa, .{ .version = list.version, .commit = commit }, .{});
}

// ---- tests ----

const stable_commit_1_0_1 = "fd6318a2a8b1aeb29f554dc25d55aaaa8febbdb0";

test "a server older than the latest Stable is older (the workstation's 1.0.0 snapshot)" {
    try testing.expectEqual(Verdict.older, verdict("1.0.0-snapshot.2913", "a5d5ccbd08fb8bf4a72668b4d1177ecec7bf137b", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.older, verdict("1.0.0", "", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.older, verdict("1.0.0-preview.2", "", "1.0.1", stable_commit_1_0_1));
}

test "a preview version on Stable's commit is not older" {
    // The Mac app's 1.0.1 bundled server reports 1.0.1-preview.1 for Stable 1.0.1's commit.
    try testing.expectEqual(Verdict.current, verdict("1.0.1-preview.1", stable_commit_1_0_1, "1.0.1", stable_commit_1_0_1));
    // The commit decides before the version does, even a version that reads as older.
    try testing.expectEqual(Verdict.current, verdict("1.0.0-preview.9", stable_commit_1_0_1, "1.0.1", stable_commit_1_0_1));
    // And before the versions are read: a build on Stable's commit whose version does not read as one is current.
    try testing.expectEqual(Verdict.current, verdict("dev", stable_commit_1_0_1, "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.current, verdict("1.0.1", stable_commit_1_0_1, "latest", stable_commit_1_0_1));
}

test "a commit matches in any case and by a prefix of seven or more" {
    try testing.expectEqual(Verdict.current, verdict("1.0.0-preview.9", "FD6318A2A8B1AEB29F554DC25D55AAAA8FEBBDB0", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.current, verdict("1.0.0-preview.9", "fd6318a", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.current, verdict("1.0.0-preview.9", stable_commit_1_0_1, "1.0.1", "fd6318a2"));
    // Shorter than seven is no match: the version decides.
    try testing.expectEqual(Verdict.older, verdict("1.0.0-preview.9", "fd6318", "1.0.1", stable_commit_1_0_1));
    // Nor is text that is not a commit.
    try testing.expectEqual(Verdict.older, verdict("1.0.0-preview.9", "fd6318a-dirty", "1.0.1", "fd6318a-dirty"));
}

test "another commit falls back to the version (the Mac's 1.0.2 preview is not older)" {
    try testing.expectEqual(Verdict.current, verdict("1.0.2-preview.1", "e4ea8225448e191c2a6bbff3a17cef3fc124c5f0", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.older, verdict("1.0.0", "e4ea8225448e191c2a6bbff3a17cef3fc124c5f0", "1.0.1", stable_commit_1_0_1));
}

test "a missing commit compares by version, and a preview of the same or a later version is not older" {
    try testing.expectEqual(Verdict.current, verdict("1.0.1", "", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.current, verdict("1.0.1-preview.1", "", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.current, verdict("1.0.1-snapshot.3000", "", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.current, verdict("1.0.2-preview.1", "", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.current, verdict("1.1.0", "", "1.0.1", ""));
    try testing.expectEqual(Verdict.older, verdict("1.0.0", "", "1.0.1", ""));
}

test "versions compare by number, not by text" {
    try testing.expectEqual(Verdict.current, verdict("1.0.10", "", "1.0.9", ""));
    try testing.expectEqual(Verdict.older, verdict("1.0.9", "", "1.0.10", ""));
    try testing.expectEqual(Verdict.older, verdict("0.9.9", "", "1.0.0", ""));
    try testing.expectEqual(Verdict.current, verdict("2.0.0", "", "1.9.9", ""));
    try testing.expectEqual(Verdict.older, verdict("1.9.9", "", "1.10.0", ""));
    // A `v` before the number and build metadata after it are read past.
    try testing.expectEqual(Verdict.older, verdict("v1.0.0+build.7", "", "v1.0.1", ""));
}

test "a list that cannot be read, or a server that says no version, marks nothing" {
    try testing.expectEqual(Verdict.unknown, verdict("1.0.0", "", "", ""));
    // Without a Stable version a commit alone says nothing, even one that matches.
    try testing.expectEqual(Verdict.unknown, verdict("1.0.0", stable_commit_1_0_1, "", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.unknown, verdict("", "", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.unknown, verdict("", stable_commit_1_0_1, "1.0.1", stable_commit_1_0_1));
    // Not a version: nothing is said rather than a guess.
    try testing.expectEqual(Verdict.unknown, verdict("dev", "", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.unknown, verdict("1.0", "", "1.0.1", stable_commit_1_0_1));
    try testing.expectEqual(Verdict.unknown, verdict("1.0.0", "", "latest", ""));
    try testing.expectEqual(Verdict.unknown, verdict("1.0.99999999999", "", "1.0.1", ""));
    try testing.expectEqual(Verdict.unknown, verdict("1.0.0x", "", "1.0.1", ""));
    // An empty server commit never matches an empty Stable commit.
    try testing.expectEqual(Verdict.unknown, verdict("", "", "", ""));
}

fn expectStable(text: []const u8, version: []const u8, commit: []const u8) !void {
    const out = (try stable(testing.allocator, text)) orelse return error.TestExpectedStable;
    defer testing.allocator.free(out);
    const parsed = try std.json.parseFromSlice(struct { version: []const u8, commit: []const u8 }, testing.allocator, out, .{});
    defer parsed.deinit();
    try testing.expectEqualStrings(version, parsed.value.version);
    try testing.expectEqualStrings(commit, parsed.value.commit);
}

fn expectNoStable(text: []const u8) !void {
    const out = try stable(testing.allocator, text);
    defer if (out) |o| testing.allocator.free(o);
    try testing.expect(out == null);
}

test "the release list gives the latest Stable's version and commit" {
    // As the list answered on 2026-12-06, its artifacts cut to one.
    try expectStable(
        \\{"schemaVersion":1,"product":"rex","channel":"stable","version":"1.0.1",
        \\"commit":"fd6318a2a8b1aeb29f554dc25d55aaaa8febbdb0","createdAt":"2026-12-03T16:50:04.649Z",
        \\"artifacts":[{"os":"linux","arch":"arm64","filename":"rex-linux-arm64.zip","size":17772608}]}
    , "1.0.1", stable_commit_1_0_1);
    // A list without a commit still gives the version.
    try expectStable(
        \\{"product":"rex","channel":"stable","version":"1.2.0"}
    , "1.2.0", "");
    // A commit that is not one is left out, so it can match nothing.
    try expectStable(
        \\{"product":"rex","channel":"stable","version":"1.2.0","commit":"not a commit"}
    , "1.2.0", "");
}

test "a list that is not Rex's Stable list gives nothing" {
    try expectNoStable("");
    try expectNoStable("<!doctype html><title>502</title>");
    try expectNoStable("[]");
    try expectNoStable(
        \\{"product":"rex","channel":"preview","version":"1.0.2-preview.1","commit":"e4ea8225448e191c2a6bbff3a17cef3fc124c5f0"}
    );
    try expectNoStable(
        \\{"product":"other","channel":"stable","version":"1.0.1"}
    );
    try expectNoStable(
        \\{"product":"rex","channel":"stable"}
    );
    try expectNoStable(
        \\{"product":"rex","channel":"stable","version":"latest"}
    );
    try expectNoStable(
        \\{"product":"rex","channel":"stable","version":1}
    );
    // Too long to be the list.
    const long = try testing.allocator.alloc(u8, max_list_bytes + 1);
    defer testing.allocator.free(long);
    @memset(long, ' ');
    const head =
        \\{"product":"rex","channel":"stable","version":"1.0.1"}
    ;
    @memcpy(long[0..head.len], head);
    try expectNoStable(long);
}
