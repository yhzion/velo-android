//! The geometry of a pane's move (#780, from `ui/PaneMove.kt`): the rectangle of each tiled
//! pane of a tab for its layout tree, and what a release at a point in those rectangles
//! would do. Pure: nothing is kept between calls. The app hands the layout tree it draws
//! (its own lifted or zoom-cleared variant during a move, so the core holds none of it),
//! numbers alone decide, and the app acts on the rectangles and the place.
//!
//! Floating panes never cross: they have no rectangle, and the callers draw them from
//! their own boxes. The walk is the rule `LayoutTree` draws with: the first side gets
//! `(size - gap) * ratio` (the ratio clamped to 0.05..0.95), then the gap, then the rest;
//! `column` splits across, anything else down. A zoomed tab gives the zoomed pane the
//! whole of the card. RTL mirrors every x, so the rectangles are the visual ones and a
//! place's edge is read as the user sees it (`dir` maps it to the server's word).

const std = @import("std");
const Allocator = std.mem.Allocator;

/// A side of a pane as the user sees it on screen (`PaneEdge`). In RTL the server's
/// `left` and `right` are the opposite ones, see `dir`.
pub const Edge = enum { left, right, above, below };

/// A pane's rectangle in the coordinates of its card (`PaneRect`).
pub const Rect = struct {
    block: []const u8,
    left: f32,
    top: f32,
    right: f32,
    bottom: f32,

    fn mirrored(self: Rect, width: f32) Rect {
        return .{ .block = self.block, .left = width - self.right, .top = self.top, .right = width - self.left, .bottom = self.bottom };
    }
};

/// The central box, as a share of a pane's width and height, where a drop swaps instead
/// of splitting (`SwapFrom`, `SwapTo`).
const swap_from: f32 = 0.3;
const swap_to: f32 = 0.7;

/// A node of the layout tree, as Kotlin's `LayoutNode`: a leaf names its `block`, a split
/// its `dir` and the share of `first` it gives. The defaults are Kotlin's, so the fields
/// a serialization leaves out read as the rule draws with them.
const Node = struct {
    block: ?[]const u8 = null,
    dir: ?[]const u8 = null,
    ratio: f32 = 0.5,
    first: ?*Node = null,
    second: ?*Node = null,

    /// Whether the leaf [block] is held anywhere in the tree.
    fn holds(self: *const Node, block: []const u8) bool {
        if (self.block) |held| return std.mem.eql(u8, held, block);
        if (self.first) |first| if (first.holds(block)) return true;
        if (self.second) |second| if (second.holds(block)) return true;
        return false;
    }
};

const RectsIn = struct {
    layout: ?*Node = null,
    zoomed: ?[]const u8 = null,
    width: f32,
    height: f32,
    gap: f32,
    rtl: bool,
};

const RectsOut = struct { rects: []const Rect };

const PlaceIn = struct {
    rects: []const Rect,
    x: f32,
    y: f32,
    tab: []const u8,
    dragged: []const u8,
};

/// What a release at a point would do (`MovePlace`): beside [anchor] on [edge], or a swap
/// with [other]. [highlight] is the half or the whole pane the place draws. A place for
/// no rectangle is no answer at all: `place` returns null.
const PlaceOut = struct {
    kind: []const u8,
    tab: []const u8,
    anchor: ?[]const u8 = null,
    other: ?[]const u8 = null,
    edge: ?Edge = null,
    highlight: Rect,
};

fn parse(comptime T: type, gpa: Allocator, input: []const u8) !std.json.Parsed(T) {
    return std.json.parseFromSlice(T, gpa, input, .{ .ignore_unknown_fields = true });
}

/// Walks the tree as `LayoutTree` lays it out, appending a rectangle per leaf in
/// `paneRects`' order. A split with one side gone walks the side it has, as the server's
/// layout does; a size under the gap gives the first side nothing and the rest to the
/// second, which may put its left past its right, as Kotlin's walk did.
fn walk(node: *const Node, gpa: Allocator, out: *std.ArrayList(Rect), gap: f32, left: f32, top: f32, right: f32, bottom: f32) !void {
    if (node.block) |block| {
        try out.append(gpa, .{ .block = block, .left = left, .top = top, .right = right, .bottom = bottom });
        return;
    }
    const a = node.first;
    const b = node.second;
    if (a == null or b == null) {
        if (a orelse b) |only| try walk(only, gpa, out, gap, left, top, right, bottom);
        return;
    }
    const ratio = std.math.clamp(node.ratio, 0.05, 0.95);
    const column = node.dir != null and std.mem.eql(u8, node.dir.?, "column");
    if (column) {
        const first_size = @max(bottom - top - gap, 0) * ratio;
        try walk(a.?, gpa, out, gap, left, top, right, top + first_size);
        try walk(b.?, gpa, out, gap, left, top + first_size + gap, right, bottom);
    } else {
        const first_size = @max(right - left - gap, 0) * ratio;
        try walk(a.?, gpa, out, gap, left, top, left + first_size, bottom);
        try walk(b.?, gpa, out, gap, left + first_size + gap, top, right, bottom);
    }
}

/// The rectangles of a tab's tiled panes in a card of `width` by `height` (`paneRects`):
/// one full rectangle for a zoomed tab that zooms a pane of its tree, else one per leaf,
/// mirrored on every x when `rtl`. Empty for a tab without a layout, and for a zoomed
/// pane its tree does not hold.
pub fn rects(gpa: Allocator, input: []const u8) ![]u8 {
    const parsed = try parse(RectsIn, gpa, input);
    defer parsed.deinit();
    const in = parsed.value;
    var out: std.ArrayList(Rect) = .empty;
    defer out.deinit(gpa);
    if (in.layout) |layout| {
        if (in.zoomed) |zoomed| {
            if (layout.holds(zoomed)) try out.append(gpa, .{ .block = zoomed, .left = 0, .top = 0, .right = in.width, .bottom = in.height });
        } else {
            try walk(layout, gpa, &out, in.gap, 0, 0, in.width, in.height);
        }
    }
    if (in.rtl) {
        for (out.items) |*rect| rect.* = rect.mirrored(in.width);
    }
    return std.json.Stringify.valueAlloc(gpa, RectsOut{ .rects = out.items }, .{});
}

/// What a release at (`x`, `y`) in `tab` would do over the visual rectangles (`placeAt`).
/// The first rectangle that holds the point decides; the dragged pane's own rectangle and
/// one with a side of no length are no place. A point in a pane's central box is a swap
/// with that pane; elsewhere the edge nearest relative to the pane's size wins, ties in
/// the order left, right, above, below. Null when the point is nowhere.
pub fn place(gpa: Allocator, input: []const u8) !?[]u8 {
    const parsed = try parse(PlaceIn, gpa, input);
    defer parsed.deinit();
    const in = parsed.value;
    const r = for (in.rects) |rect| {
        if (in.x >= rect.left and in.x < rect.right and in.y >= rect.top and in.y < rect.bottom) break rect;
    } else return null;
    if (std.mem.eql(u8, r.block, in.dragged) or r.right - r.left <= 0 or r.bottom - r.top <= 0) return null;
    const fx = (in.x - r.left) / (r.right - r.left);
    const fy = (in.y - r.top) / (r.bottom - r.top);
    if (fx >= swap_from and fx <= swap_to and fy >= swap_from and fy <= swap_to) {
        return try std.json.Stringify.valueAlloc(gpa, PlaceOut{ .kind = "swap", .tab = in.tab, .other = r.block, .highlight = r }, .{});
    }
    // `minOf` reads the first of equal values, so a tie goes left, right, above, below.
    var nearest = fx;
    var edge: Edge = .left;
    if (1 - fx < nearest) {
        nearest = 1 - fx;
        edge = .right;
    }
    if (fy < nearest) {
        nearest = fy;
        edge = .above;
    }
    if (1 - fy < nearest) {
        edge = .below;
    }
    var highlight = r;
    switch (edge) {
        .left => highlight.right = (r.left + r.right) / 2,
        .right => highlight.left = (r.left + r.right) / 2,
        .above => highlight.bottom = (r.top + r.bottom) / 2,
        .below => highlight.top = (r.top + r.bottom) / 2,
    }
    return try std.json.Stringify.valueAlloc(gpa, PlaceOut{
        .kind = "beside",
        .tab = in.tab,
        .anchor = r.block,
        .edge = edge,
        .highlight = highlight,
    }, .{});
}

/// The server's direction word for a screen edge (`wireDir`): left and right exchange in
/// RTL, because the layout is drawn mirrored.
pub fn dir(edge: Edge, rtl: bool) []const u8 {
    return switch (edge) {
        .left => if (rtl) "right" else "left",
        .right => if (rtl) "left" else "right",
        .above => "above",
        .below => "below",
    };
}

// ---- tests ----

const testing = std.testing;

/// A row of leaf `a` and a column of `b` over `c`, as in the issue's 1000x800 example.
fn nested() *Node {
    return split("row", 0.5, leaf("a"), split("column", 0.55, leaf("b"), leaf("c")));
}

fn leaf(block: []const u8) *Node {
    const node = testing.allocator.create(Node) catch unreachable;
    node.* = .{ .block = block };
    return node;
}

fn split(dir_name: []const u8, ratio: f32, first: *Node, second: *Node) *Node {
    const node = testing.allocator.create(Node) catch unreachable;
    node.* = .{ .dir = dir_name, .ratio = ratio, .first = first, .second = second };
    return node;
}

fn forget(node: *Node) void {
    if (node.first) |first| forget(first);
    if (node.second) |second| forget(second);
    testing.allocator.destroy(node);
}

/// The rectangles [node] lays out in a card of [width] by [height], as the export gives
/// them and read back. The parsed answer holds onto the text, so [Found.deinit] frees
/// both.
const Found = struct {
    arena: std.json.Parsed(RectsOut),
    text: []u8,

    fn deinit(self: *const Found) void {
        self.arena.deinit();
        testing.allocator.free(self.text);
    }

    fn value(self: *const Found) []const Rect {
        return self.arena.value.rects;
    }
};

fn rectsOf(node: *Node, width: f32, height: f32, gap: f32, rtl: bool) !Found {
    defer forget(node);
    const in = try std.json.Stringify.valueAlloc(testing.allocator, RectsIn{
        .layout = node,
        .zoomed = null,
        .width = width,
        .height = height,
        .gap = gap,
        .rtl = rtl,
    }, .{});
    defer testing.allocator.free(in);
    const text = try rects(testing.allocator, in);
    errdefer testing.allocator.free(text);
    return .{ .arena = try parse(RectsOut, testing.allocator, text), .text = text };
}

fn expectRect(rect: Rect, left: f32, top: f32, right: f32, bottom: f32) !void {
    try testing.expectApproxEqAbs(left, rect.left, 0.01);
    try testing.expectApproxEqAbs(top, rect.top, 0.01);
    try testing.expectApproxEqAbs(right, rect.right, 0.01);
    try testing.expectApproxEqAbs(bottom, rect.bottom, 0.01);
}

/// What a release at [x], [y] over the rectangles of [rects_text] would do, read back;
/// null where the core answers none. Owns the texts it made, as [Found] does.
const FoundPlace = struct {
    arena: ?std.json.Parsed(PlaceOut),
    answer: ?[]u8,
    input: []u8,

    fn deinit(self: *const FoundPlace) void {
        if (self.arena) |arena| arena.deinit();
        if (self.answer) |answer| testing.allocator.free(answer);
        testing.allocator.free(self.input);
    }

    fn out(self: *const FoundPlace) ?PlaceOut {
        const arena = self.arena orelse return null;
        return arena.value;
    }
};

fn placeAt(rects_text: []const u8, x: f32, y: f32, tab: []const u8, dragged: []const u8) !FoundPlace {
    const parsed = try parse(RectsOut, testing.allocator, rects_text);
    defer parsed.deinit();
    const input = try std.json.Stringify.valueAlloc(testing.allocator, PlaceIn{
        .rects = parsed.value.rects,
        .x = x,
        .y = y,
        .tab = tab,
        .dragged = dragged,
    }, .{});
    errdefer testing.allocator.free(input);
    const answer = try place(testing.allocator, input);
    if (answer) |text| {
        return .{ .arena = try parse(PlaceOut, testing.allocator, text), .answer = text, .input = input };
    }
    return .{ .arena = null, .answer = null, .input = input };
}

test "rectangles follow LayoutTree for nested splits and gaps" {
    const found = try rectsOf(nested(), 1000, 800, 8, false);
    defer found.deinit();
    try testing.expectEqual(@as(usize, 3), found.value().len);
    try expectRect(found.value()[0], 0, 0, 496, 800); // a
    try expectRect(found.value()[1], 504, 0, 1000, 435.6); // b
    try expectRect(found.value()[2], 504, 443.6, 1000, 800); // c

    // The server's ratio is clamped as LayoutTree clamps it, from both ends.
    const skewed = try rectsOf(split("row", 2, leaf("a"), leaf("b")), 1000, 800, 0, false);
    defer skewed.deinit();
    try expectRect(skewed.value()[0], 0, 0, 950, 800);
    try expectRect(skewed.value()[1], 950, 0, 1000, 800);
    const tucked = try rectsOf(split("row", 0.02, leaf("a"), leaf("b")), 1000, 800, 0, false);
    defer tucked.deinit();
    try expectRect(tucked.value()[0], 0, 0, 50, 800);
    try expectRect(tucked.value()[1], 50, 0, 1000, 800);

    // A tab without a layout has no tiled pane, floating ones included.
    const none = try rects(testing.allocator, "{\"width\":100,\"height\":100,\"gap\":8,\"rtl\":false}");
    defer testing.allocator.free(none);
    try testing.expect(std.mem.find(u8, none, "\"rects\":[]") != null);
}

test "rtl mirrors rectangles and the server's direction word" {
    const found = try rectsOf(nested(), 1000, 800, 8, true);
    defer found.deinit();
    try expectRect(found.value()[0], 504, 0, 1000, 800); // a, on the right now
    try expectRect(found.value()[1], 0, 0, 496, 435.6); // b
    try expectRect(found.value()[2], 0, 443.6, 496, 800); // c

    try testing.expectEqualStrings("left", dir(.left, false));
    try testing.expectEqualStrings("right", dir(.right, false));
    try testing.expectEqualStrings("right", dir(.left, true));
    try testing.expectEqualStrings("left", dir(.right, true));
    try testing.expectEqualStrings("above", dir(.above, true));
    try testing.expectEqualStrings("below", dir(.below, true));
}

test "a zoomed pane takes the whole card, and no other is offered" {
    const zoomed_json =
        \\{"layout":{"dir":"row","ratio":0.5,"first":{"block":"a"},"second":{"dir":"column","ratio":0.55,"first":{"block":"b"},"second":{"block":"c"}}},"zoomed":"c","width":1000,"height":800,"gap":8,"rtl":false}
    ;
    const out = try rects(testing.allocator, zoomed_json);
    defer testing.allocator.free(out);
    const parsed = try parse(RectsOut, testing.allocator, out);
    defer parsed.deinit();
    try testing.expectEqual(@as(usize, 1), parsed.value.rects.len);
    try expectRect(parsed.value.rects[0], 0, 0, 1000, 800);

    // A zoomed pane the tree does not hold offers nothing.
    const stray =
        \\{"layout":{"block":"a"},"zoomed":"zz","width":1000,"height":800,"gap":8,"rtl":false}
    ;
    const empty = try rects(testing.allocator, stray);
    defer testing.allocator.free(empty);
    try testing.expect(std.mem.find(u8, empty, "\"rects\":[]") != null);
}

const square_text =
    \\{"rects":[{"block":"p","left":100,"top":100,"right":200,"bottom":200}]}
;
const wide_text =
    \\{"rects":[{"block":"p","left":0,"top":0,"right":1000,"bottom":80}]}
;

test "edges win by relative distance, ties in left, right, above, below" {
    for ([_]struct { x: f32, y: f32, edge: Edge }{
        .{ .x = 110, .y = 150, .edge = .left },
        .{ .x = 190, .y = 150, .edge = .right },
        .{ .x = 150, .y = 110, .edge = .above },
        .{ .x = 150, .y = 190, .edge = .below },
        // Near each corner the nearer side wins: both diagonals of the square.
        .{ .x = 120, .y = 110, .edge = .above },
        // An exact tie goes left, right, above, below in that order: a point as far from the
        // left edge as from the top reads beside the left half, one as far from the right edge
        // as from the top beside the right half; the same for the bottom, where the last step
        // of the order decides.
        .{ .x = 125, .y = 125, .edge = .left },
        .{ .x = 175, .y = 125, .edge = .right },
        .{ .x = 125, .y = 175, .edge = .left },
        .{ .x = 175, .y = 175, .edge = .right },
        .{ .x = 110, .y = 120, .edge = .left },
        .{ .x = 180, .y = 110, .edge = .above },
        .{ .x = 190, .y = 120, .edge = .right },
        .{ .x = 120, .y = 190, .edge = .below },
        .{ .x = 110, .y = 180, .edge = .left },
        .{ .x = 180, .y = 190, .edge = .below },
        .{ .x = 190, .y = 180, .edge = .right },
    }) |case| {
        var found = try placeAt(square_text, case.x, case.y, "t", "dragged");
        defer found.deinit();
        const place_out = found.out().?;
        try testing.expectEqualStrings("beside", place_out.kind);
        try testing.expectEqualStrings("t", place_out.tab);
        try testing.expectEqual(case.edge, place_out.edge.?);
    }

    // The distance is relative to the pane's size, not in pixels: in a wide pane a point
    // 40 px from the left is 4 % across, while 40 px from the top is 50 % down.
    var wide = try placeAt(wide_text, 40, 40, "t", "d");
    defer wide.deinit();
    try testing.expectEqual(Edge.left, wide.out().?.edge.?);

    // Off the rectangle, or past its right or its bottom: no place.
    for ([_]struct { x: f32, y: f32 }{
        .{ .x = 90, .y = 150 },
        .{ .x = 200, .y = 150 },
        .{ .x = 150, .y = 200 },
        .{ .x = 150, .y = 90 },
    }) |case| {
        var none = try placeAt(square_text, case.x, case.y, "t", "d");
        defer none.deinit();
        try testing.expect(none.out() == null);
    }
}

test "edge places highlight their half, a swap the whole pane" {
    const cases = [_]struct { x: f32, y: f32, left: f32, top: f32, right: f32, bottom: f32 }{
        .{ .x = 110, .y = 150, .left = 100, .top = 100, .right = 150, .bottom = 200 },
        .{ .x = 190, .y = 150, .left = 150, .top = 100, .right = 200, .bottom = 200 },
        .{ .x = 150, .y = 110, .left = 100, .top = 100, .right = 200, .bottom = 150 },
        .{ .x = 150, .y = 190, .left = 100, .top = 150, .right = 200, .bottom = 200 },
    };
    for (cases) |case| {
        var found = try placeAt(square_text, case.x, case.y, "t", "d");
        defer found.deinit();
        const place_out = found.out().?;
        try testing.expectEqualStrings("beside", place_out.kind);
        try testing.expectEqualStrings("p", place_out.anchor.?);
        try expectRect(place_out.highlight, case.left, case.top, case.right, case.bottom);
    }

    // The centre box, 30..70 % of each axis, is a swap with the pane.
    var swap = try placeAt(square_text, 150, 150, "t", "d");
    defer swap.deinit();
    const swapped = swap.out().?;
    try testing.expectEqualStrings("swap", swapped.kind);
    try testing.expectEqualStrings("p", swapped.other.?);
    try expectRect(swapped.highlight, 100, 100, 200, 200);

    // Inside the box in both axes at its ends, and an edge once one axis leaves it.
    var within = try placeAt(square_text, 131, 169, "t", "d");
    defer within.deinit();
    try testing.expectEqualStrings("swap", within.out().?.kind);
    var without_x = try placeAt(square_text, 129, 150, "t", "d");
    defer without_x.deinit();
    try testing.expectEqualStrings("beside", without_x.out().?.kind);
    var without_y = try placeAt(square_text, 150, 171, "t", "d");
    defer without_y.deinit();
    try testing.expectEqualStrings("beside", without_y.out().?.kind);
}

test "the dragged pane and the gaps are no place" {
    const found = try rectsOf(nested(), 1000, 800, 8, false);
    defer found.deinit();
    const rects_text = try std.json.Stringify.valueAlloc(testing.allocator, found.arena.value, .{});
    defer testing.allocator.free(rects_text);
    // The gap between a and the column, the gap between b and c, and off every rectangle.
    for ([_]struct { x: f32, y: f32 }{
        .{ .x = 500, .y = 400 },
        .{ .x = 750, .y = 439 },
        .{ .x = 2000, .y = 400 },
    }) |case| {
        var none = try placeAt(rects_text, case.x, case.y, "t", "x");
        defer none.deinit();
        try testing.expect(none.out() == null);
    }
    // The dragged pane is no place even when its rectangle is still in the list.
    var dragged = try placeAt(rects_text, 250, 400, "t", "a");
    defer dragged.deinit();
    try testing.expect(dragged.out() == null);
    var other = try placeAt(rects_text, 250, 400, "t", "b");
    defer other.deinit();
    try testing.expect(other.out() != null);
}

test "a card of one pane, and its lifted card with none" {
    const one = try rectsOf(leaf("a"), 400, 300, 8, false);
    defer one.deinit();
    try testing.expectEqual(@as(usize, 1), one.value().len);
    try expectRect(one.value()[0], 0, 0, 400, 300);
    const one_text = try std.json.Stringify.valueAlloc(testing.allocator, one.arena.value, .{});
    defer testing.allocator.free(one_text);
    var place_found = try placeAt(one_text, 10, 150, "w", "x");
    defer place_found.deinit();
    const beside = place_found.out().?;
    try testing.expectEqual(Edge.left, beside.edge.?);
    try expectRect(beside.highlight, 0, 0, 200, 300);

    // The lifted card of a one-pane tab has no rectangles and no place at all.
    var none = try placeAt("{\"rects\":[]}", 200, 150, "w", "a");
    defer none.deinit();
    try testing.expect(none.out() == null);
}

test "a pane that left its card is no place, the pane that took it is" {
    // The source card of a row a|b lifted: b alone, in the whole card.
    const lifted = try rectsOf(leaf("b"), 1000, 800, 8, false);
    defer lifted.deinit();
    const lifted_text = try std.json.Stringify.valueAlloc(testing.allocator, lifted.arena.value, .{});
    defer testing.allocator.free(lifted_text);
    var found = try placeAt(lifted_text, 100, 400, "t1", "a");
    defer found.deinit();
    const beside = found.out().?;
    try testing.expectEqualStrings("beside", beside.kind);
    try testing.expectEqualStrings("b", beside.anchor.?);

    // Drawn as it was, the dragged pane's own rectangle is no place.
    const whole = try rectsOf(split("row", 0.5, leaf("a"), leaf("b")), 1000, 800, 8, false);
    defer whole.deinit();
    const whole_text = try std.json.Stringify.valueAlloc(testing.allocator, whole.arena.value, .{});
    defer testing.allocator.free(whole_text);
    var none = try placeAt(whole_text, 100, 400, "t1", "a");
    defer none.deinit();
    try testing.expect(none.out() == null);
}

test "the column of c over d, as PaneDragTest's cards hold it" {
    // The exact case the drag UI's tests quote: a column of c over d, ratio 0.5, in the
    // stage's 1000x800 card with the gap 8.
    const found = try rectsOf(split("column", 0.5, leaf("c"), leaf("d")), 1000, 800, 8, false);
    defer found.deinit();
    try testing.expectEqual(@as(usize, 2), found.value().len);
    try expectRect(found.value()[0], 0, 0, 1000, 396); // c
    try expectRect(found.value()[1], 0, 404, 1000, 800); // d
}

test "pick mode's five offers are the places a release takes" {
    // Kotlin's `placesOf` (`ui/PaneDrag.kt`) builds pick mode's five offers from one rectangle:
    // beside it on each side with that half for the highlight, then the swap with the whole
    // rectangle. This property holds the core's answer to the same five — at each offer's own
    // point the drop takes exactly the offer, so what pick mode lists is what a release does.
    const offers = [_]struct { x: f32, y: f32, swap: bool, edge: Edge, left: f32, top: f32, right: f32, bottom: f32 }{
        .{ .x = 110, .y = 150, .swap = false, .edge = .left, .left = 100, .top = 100, .right = 150, .bottom = 200 },
        .{ .x = 190, .y = 150, .swap = false, .edge = .right, .left = 150, .top = 100, .right = 200, .bottom = 200 },
        .{ .x = 150, .y = 110, .swap = false, .edge = .above, .left = 100, .top = 100, .right = 200, .bottom = 150 },
        .{ .x = 150, .y = 190, .swap = false, .edge = .below, .left = 100, .top = 150, .right = 200, .bottom = 200 },
        .{ .x = 150, .y = 150, .swap = true, .edge = .below, .left = 100, .top = 100, .right = 200, .bottom = 200 },
    };
    for (offers) |offer| {
        var found = try placeAt(square_text, offer.x, offer.y, "t2", "zz");
        defer found.deinit();
        const out = found.out().?;
        if (offer.swap) {
            try testing.expectEqualStrings("swap", out.kind);
            try testing.expectEqualStrings("p", out.other.?);
        } else {
            try testing.expectEqualStrings("beside", out.kind);
            try testing.expectEqualStrings("p", out.anchor.?);
            try testing.expectEqual(offer.edge, out.edge.?);
        }
        try testing.expectEqualStrings("t2", out.tab);
        try expectRect(out.highlight, offer.left, offer.top, offer.right, offer.bottom);
    }
}

test "a split narrower than the gap still walks both sides" {
    // The card is narrower than the gap: the first side gets nothing (a rectangle of no
    // width) and the second runs from past its right, as the walk always did.
    const found = try rectsOf(split("row", 0.5, leaf("a"), leaf("b")), 4, 800, 8, false);
    defer found.deinit();
    try testing.expectEqual(@as(usize, 2), found.value().len);
    try expectRect(found.value()[0], 0, 0, 0, 800);
    try expectRect(found.value()[1], 8, 0, 4, 800);
    // A rectangle of no length is no place, as placeAt reads it.
    const text = try std.json.Stringify.valueAlloc(testing.allocator, found.arena.value, .{});
    defer testing.allocator.free(text);
    var none = try placeAt(text, 0, 400, "t", "x");
    defer none.deinit();
    try testing.expect(none.out() == null);
}
