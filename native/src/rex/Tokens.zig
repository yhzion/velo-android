//! Reconnect tokens by the address of the server that issued each. The app keeps them for
//! a remote and gives them to the core at `Core.connect`, as a JSON object:
//! `{"https://rex.example.ts.net:7297":"…"}`. An address that names no port is tried on
//! more than one (`net/Reach.zig`), and the token one server issued is sent to that
//! address alone.
const std = @import("std");
const Allocator = std.mem.Allocator;

/// The token the server at `address` issued, in `tokens`: a copy the caller frees. Null
/// when there is none, and when `tokens` is not such an object.
pub fn get(gpa: Allocator, tokens: ?[]const u8, address: []const u8) Allocator.Error!?[]u8 {
    var arena = std.heap.ArenaAllocator.init(gpa);
    defer arena.deinit();
    const object = (try parse(arena.allocator(), tokens)) orelse return null;
    const value = object.get(address) orelse return null;
    if (value != .string) return null;
    return try gpa.dupe(u8, value.string);
}

/// `tokens` with the token the server at `address` issued being `token`: an object the
/// caller frees (and, from then on, the earlier `tokens`).
pub fn with(gpa: Allocator, tokens: ?[]const u8, address: []const u8, token: []const u8) Allocator.Error![]u8 {
    var arena = std.heap.ArenaAllocator.init(gpa);
    defer arena.deinit();
    const a = arena.allocator();
    var object = (try parse(a, tokens)) orelse std.json.ObjectMap.empty;
    try object.put(a, try a.dupe(u8, address), .{ .string = try a.dupe(u8, token) });
    return std.json.Stringify.valueAlloc(gpa, std.json.Value{ .object = object }, .{});
}

/// The object of `tokens`, living in `a`: null without tokens, and when the text is not
/// an object.
fn parse(a: Allocator, tokens: ?[]const u8) Allocator.Error!?std.json.ObjectMap {
    const text = tokens orelse return null;
    const value = std.json.parseFromSliceLeaky(std.json.Value, a, text, .{}) catch |err| switch (err) {
        error.OutOfMemory => |e| return e,
        else => return null,
    };
    return if (value == .object) value.object else null;
}

test "get: the token of an address, and of that address alone" {
    const gpa = std.testing.allocator;
    const tokens = "{\"https://h\":\"synthetic-443\",\"https://h:7297\":\"synthetic-7297\"}";

    const own = (try get(gpa, tokens, "https://h")).?;
    defer gpa.free(own);
    try std.testing.expectEqualStrings("synthetic-443", own);
    const later = (try get(gpa, tokens, "https://h:7297")).?;
    defer gpa.free(later);
    try std.testing.expectEqualStrings("synthetic-7297", later);
    // Another host, another case, or the port written out: not an address of the object.
    try std.testing.expectEqual(@as(?[]u8, null), try get(gpa, tokens, "https://H"));
    try std.testing.expectEqual(@as(?[]u8, null), try get(gpa, tokens, "https://h:443"));
    try std.testing.expectEqual(@as(?[]u8, null), try get(gpa, null, "https://h"));
    try std.testing.expectEqual(@as(?[]u8, null), try get(gpa, "[1,2]", "https://h"));
    try std.testing.expectEqual(@as(?[]u8, null), try get(gpa, "{not json", "https://h"));
}

test "with: a token is filed by its address, and replaces the one filed there" {
    const gpa = std.testing.allocator;
    const first = try with(gpa, null, "https://h:7297", "synthetic-first");
    const second = try with(gpa, first, "https://h", "synthetic-own");
    gpa.free(first);
    // A later token of the first address replaces it; the other address keeps its own.
    const tokens = try with(gpa, second, "https://h:7297", "synthetic-second");
    gpa.free(second);
    defer gpa.free(tokens);
    try std.testing.expectEqualStrings(
        "{\"https://h:7297\":\"synthetic-second\",\"https://h\":\"synthetic-own\"}",
        tokens,
    );
    const own = (try get(gpa, tokens, "https://h")).?;
    defer gpa.free(own);
    try std.testing.expectEqualStrings("synthetic-own", own);
    const later = (try get(gpa, tokens, "https://h:7297")).?;
    defer gpa.free(later);
    try std.testing.expectEqualStrings("synthetic-second", later);
}
