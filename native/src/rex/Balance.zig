//! Balance Splits (#324): the ratios that give every tiled pane of a tab the same area.
//!
//! Each split gives its first side `leaves(first) / (leaves(first) + leaves(second))` of its
//! space, counting every pane under a side whatever its direction. A pane's area is the
//! product of the ratios on its path from the root, and each factor's denominator is the
//! next one's numerator: the product is 1/N for a tab of N panes. Weighing only the panes
//! that lie in the split's own direction (Ghostty's rule) would line rows up instead, and
//! would leave the tree `Split Auto` builds, which alternates directions, as it is.
//!
//! Pure: the core sends one `session.resize_pane` per border `uneven` lists. Each ratio is
//! the split's own share, so the commands give the same layout in any order.

const std = @import("std");
const model = @import("model.zig");

/// A border whose split should move to `ratio`, named as the server names it: `before` is the
/// first side's last pane and `after` the second side's first pane. `column` is a split
/// between top and bottom (the server's "vertical").
pub const Border = struct { before: model.Id, after: model.Id, column: bool, ratio: f64 };

/// A split this close to its target is left alone.
pub const tolerance: f64 = 0.001;

/// Every split of `layout` whose ratio is more than `tolerance` from its equal-area one,
/// each parent before its children, first side before second. The caller owns the slice;
/// its ids are `layout`'s own.
pub fn uneven(gpa: std.mem.Allocator, layout: *const model.Layout) std.mem.Allocator.Error![]Border {
    var out: std.ArrayList(Border) = .empty;
    errdefer out.deinit(gpa);
    try collect(gpa, &out, layout);
    return out.toOwnedSlice(gpa);
}

fn collect(gpa: std.mem.Allocator, out: *std.ArrayList(Border), layout: *const model.Layout) std.mem.Allocator.Error!void {
    const s = switch (layout.*) {
        .block => return,
        .split => |s| s,
    };
    const first: f64 = @floatFromInt(leaves(s.first));
    const second: f64 = @floatFromInt(leaves(s.second));
    const target = first / (first + second);
    if (@abs(@as(f64, s.ratio) - target) > tolerance) {
        try out.append(gpa, .{ .before = lastLeaf(s.first), .after = firstLeaf(s.second), .column = s.column, .ratio = target });
    }
    try collect(gpa, out, s.first);
    try collect(gpa, out, s.second);
}

fn leaves(layout: *const model.Layout) usize {
    return switch (layout.*) {
        .block => 1,
        .split => |s| leaves(s.first) + leaves(s.second),
    };
}

fn firstLeaf(layout: *const model.Layout) model.Id {
    return switch (layout.*) {
        .block => |id| id,
        .split => |s| firstLeaf(s.first),
    };
}

fn lastLeaf(layout: *const model.Layout) model.Id {
    return switch (layout.*) {
        .block => |id| id,
        .split => |s| lastLeaf(s.second),
    };
}

const testing = std.testing;

fn split(column: bool, ratio: f32, first: *model.Layout, second: *model.Layout) model.Layout {
    return .{ .split = .{ .column = column, .ratio = ratio, .first = first, .second = second } };
}

fn expectBorder(want: Border, got: Border) !void {
    try testing.expectEqualStrings(want.before, got.before);
    try testing.expectEqualStrings(want.after, got.after);
    try testing.expectEqual(want.column, got.column);
    try testing.expectApproxEqAbs(want.ratio, got.ratio, 1e-9);
}

test "uneven: A | (B / (C | D)) gets a quarter each" {
    var a: model.Layout = .{ .block = "A" };
    var b: model.Layout = .{ .block = "B" };
    var c: model.Layout = .{ .block = "C" };
    var d: model.Layout = .{ .block = "D" };
    var cd = split(false, 0.5, &c, &d);
    var bcd = split(true, 0.5, &b, &cd);
    const root = split(false, 0.5, &a, &bcd);

    const borders = try uneven(testing.allocator, &root);
    defer testing.allocator.free(borders);
    // C | D is already even: two panes, a half each.
    try testing.expectEqual(@as(usize, 2), borders.len);
    try expectBorder(.{ .before = "A", .after = "B", .column = false, .ratio = 0.25 }, borders[0]);
    try expectBorder(.{ .before = "B", .after = "C", .column = true, .ratio = 1.0 / 3.0 }, borders[1]);
}

test "uneven: a balanced tree lists nothing" {
    // The ratios as the server stores them, rounded to f32.
    var a: model.Layout = .{ .block = "A" };
    var b: model.Layout = .{ .block = "B" };
    var c: model.Layout = .{ .block = "C" };
    var d: model.Layout = .{ .block = "D" };
    var cd = split(false, 0.5, &c, &d);
    var bcd = split(true, 1.0 / 3.0, &b, &cd);
    const root = split(false, 0.25, &a, &bcd);

    const borders = try uneven(testing.allocator, &root);
    defer testing.allocator.free(borders);
    try testing.expectEqual(@as(usize, 0), borders.len);
}

test "uneven: one pane lists nothing" {
    const only: model.Layout = .{ .block = "A" };
    const borders = try uneven(testing.allocator, &only);
    defer testing.allocator.free(borders);
    try testing.expectEqual(@as(usize, 0), borders.len);
}

test "uneven: (A / B) | (C / D) names each border by its side's last and first pane" {
    var a: model.Layout = .{ .block = "A" };
    var b: model.Layout = .{ .block = "B" };
    var c: model.Layout = .{ .block = "C" };
    var d: model.Layout = .{ .block = "D" };
    var ab = split(true, 0.3, &a, &b);
    var cd = split(true, 0.6, &c, &d);
    const root = split(false, 0.7, &ab, &cd);

    const borders = try uneven(testing.allocator, &root);
    defer testing.allocator.free(borders);
    try testing.expectEqual(@as(usize, 3), borders.len);
    try expectBorder(.{ .before = "B", .after = "C", .column = false, .ratio = 0.5 }, borders[0]);
    try expectBorder(.{ .before = "A", .after = "B", .column = true, .ratio = 0.5 }, borders[1]);
    try expectBorder(.{ .before = "C", .after = "D", .column = true, .ratio = 0.5 }, borders[2]);
}
