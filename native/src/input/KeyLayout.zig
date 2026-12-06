//! The key bar's two layouts and every edit to them (#379): the one-row list (`keyBar`), the
//! two-row grid with empty cells (`keyBarGrid`), which of the two a window uses, where a drop
//! lands, and each key's group. Pure, std only. Kotlin stores the strings, draws the bar and
//! reports gestures; these rules decide.
//!
//! Saved strings:
//!   one row  `/,Ctrl,Esc,Tab`: key names joined by `,`. Blank fields and repeats are dropped
//!            on reading, as the app's `readKeyOrder` does.
//!   grid     `Esc,Ctrl,Alt,Backspace,Up,;/,Tab,Enter,Left,Down,Right`: row 1 and row 2 joined
//!            by `;`, cells by `,`, an empty cell as an empty field. Both rows have the same
//!            length. No grid saved means the derived one (`derive`); a malformed one too.
//!
//! A key name is any text without `,` or `;` that is not blank. Unknown names are kept, so a
//! saved key the app no longer offers can still be removed.
//!
//! Every edit takes the saved strings and gives the string to save, or null when nothing
//! changes, so that a gesture that does nothing never saves a derived grid. Names in the
//! results are slices of the strings read: keep those alive while a result is used.

const std = @import("std");
const Allocator = std.mem.Allocator;

// ---- Key groups ----

/// What a key does, which decides its keycap's colour (#381) and its feel (#384). Codes cross
/// JNI as these numbers.
pub const Group = enum(u8) {
    escape = 0,
    base = 1,
    modifier = 2,
    navigation = 3,
};

const modifiers = [_][]const u8{ "Ctrl", "Alt", "Shift" };
// Arrows is the one key for the four arrows (#669, `ArrowStick.zig`).
const navigation = [_][]const u8{ "Left", "Down", "Up", "Right", "Arrows", "Home", "End", "PgUp", "PgDn" };

/// The group of the key named `name`: Esc is Escape; Ctrl, Alt and Shift are Modifier; the
/// arrows, Arrows, Home, End, PgUp and PgDn are Navigation; every other key, also one the app
/// does not know, is Base.
pub fn group(name: []const u8) Group {
    if (std.mem.eql(u8, name, "Esc")) return .escape;
    if (contains(&modifiers, name)) return .modifier;
    if (contains(&navigation, name)) return .navigation;
    return .base;
}

fn contains(names: []const []const u8, name: []const u8) bool {
    for (names) |n| if (std.mem.eql(u8, n, name)) return true;
    return false;
}

// ---- Which layout a window uses ----

/// Whether the bar shows the two-row grid: only on an upright window (taller than wide) where
/// the one-row layout does not fit in one row at the minimum cap width (`one_row_fits`, which
/// Kotlin measures with `keyCaps`). Only the one-row layout decides, so editing the grid never
/// changes which layout is in use.
pub fn usesGrid(upright: bool, one_row_fits: bool) bool {
    return upright and !one_row_fits;
}

// ---- Names ----

fn isBlank(text: []const u8) bool {
    for (text) |ch| if (!std.ascii.isWhitespace(ch)) return false;
    return true;
}

/// Whether `name` can be a key on the bar: not blank, and without the separators of the saved
/// strings.
pub fn validName(name: []const u8) bool {
    return !isBlank(name) and std.mem.indexOfAny(u8, name, ",;") == null;
}

fn indexOfName(names: []const []const u8, name: []const u8) ?usize {
    for (names, 0..) |n, i| if (std.mem.eql(u8, n, name)) return i;
    return null;
}

// ---- One row ----

/// The one-row layout saved as `saved`: its names in order, blank fields, repeats and fields
/// that cannot be a key (with a `;`, which the grid string could not hold) dropped.
/// Slices of `saved`; the caller frees the list.
pub fn readRow(gpa: Allocator, saved: []const u8) Allocator.Error![][]const u8 {
    var keys: std.ArrayList([]const u8) = .empty;
    errdefer keys.deinit(gpa);
    var it = std.mem.splitScalar(u8, saved, ',');
    while (it.next()) |field| {
        if (!validName(field) or indexOfName(keys.items, field) != null) continue;
        try keys.append(gpa, field);
    }
    return keys.toOwnedSlice(gpa);
}

/// `keys` as the one-row string.
pub fn writeRow(gpa: Allocator, keys: []const []const u8) Allocator.Error![]u8 {
    return std.mem.join(gpa, ",", keys);
}

/// The row as an owned, growable list, for an edit.
fn editRow(gpa: Allocator, saved: []const u8) Allocator.Error!std.ArrayList([]const u8) {
    return .fromOwnedSlice(try readRow(gpa, saved));
}

/// Move: the key at `from` leaves its place and goes to index `to` of the row after the move;
/// the others shift. Null when `from` is no key or `to` is its own place; a `to` past the end
/// is the end.
pub fn rowMove(gpa: Allocator, saved: []const u8, from: usize, to: usize) Allocator.Error!?[]u8 {
    var keys = try editRow(gpa, saved);
    defer keys.deinit(gpa);
    if (from >= keys.items.len) return null;
    const at = @min(to, keys.items.len - 1);
    if (at == from) return null;
    const key = keys.orderedRemove(from);
    try keys.insert(gpa, at, key);
    return try writeRow(gpa, keys.items);
}

/// Add from the list by a drop: `key` goes to index `at` of the row after the drop (past the
/// end is the end). A key already on the bar moves there instead. Null for a name that cannot
/// be a key, or a key dropped at its own place.
pub fn rowInsert(gpa: Allocator, saved: []const u8, key: []const u8, at: usize) Allocator.Error!?[]u8 {
    if (!validName(key)) return null;
    var keys = try editRow(gpa, saved);
    defer keys.deinit(gpa);
    if (indexOfName(keys.items, key)) |from| return rowMove(gpa, saved, from, at);
    try keys.insert(gpa, @min(at, keys.items.len), key);
    return try writeRow(gpa, keys.items);
}

/// A tap on `key` in the list: a key on the bar leaves it; any other is added as the app always
/// has: `/` first, else before a trailing Backspace, else at the end. Null for a name that
/// cannot be a key, and for the bar's only key: the bar keeps one key at least.
pub fn rowToggle(gpa: Allocator, saved: []const u8, key: []const u8) Allocator.Error!?[]u8 {
    if (!validName(key)) return null;
    var keys = try editRow(gpa, saved);
    defer keys.deinit(gpa);
    if (indexOfName(keys.items, key)) |i| {
        if (keys.items.len == 1) return null;
        _ = keys.orderedRemove(i);
    } else if (std.mem.eql(u8, key, "/")) {
        try keys.insert(gpa, 0, key);
    } else if (keys.items.len > 0 and std.mem.eql(u8, keys.items[keys.items.len - 1], "Backspace")) {
        try keys.insert(gpa, keys.items.len - 1, key);
    } else {
        try keys.append(gpa, key);
    }
    return try writeRow(gpa, keys.items);
}

/// Remove: `key` leaves the bar. Null when it is not on it, and for the bar's only key: the bar
/// keeps one key at least.
pub fn rowRemove(gpa: Allocator, saved: []const u8, key: []const u8) Allocator.Error!?[]u8 {
    var keys = try editRow(gpa, saved);
    defer keys.deinit(gpa);
    const i = indexOfName(keys.items, key) orelse return null;
    if (keys.items.len == 1) return null;
    _ = keys.orderedRemove(i);
    return try writeRow(gpa, keys.items);
}

/// The armed modifiers (`armed`, `,`-joined) that stay armed when the bar shows the keys of
/// `shown` (`,`-joined): those still on it. A latch on a key the bar no longer shows (the layout
/// changed under it) would reach the next key with nothing lit, so it lets go (#380). Null when
/// every armed key is still shown.
pub fn keepArmed(gpa: Allocator, armed: []const u8, shown: []const u8) Allocator.Error!?[]u8 {
    const on = try readRow(gpa, armed);
    defer gpa.free(on);
    const keys = try readRow(gpa, shown);
    defer gpa.free(keys);
    var kept: std.ArrayList([]const u8) = .empty;
    defer kept.deinit(gpa);
    for (on) |key| if (indexOfName(keys, key) != null) try kept.append(gpa, key);
    if (kept.items.len == on.len) return null;
    return try writeRow(gpa, kept.items);
}

/// The screen reader's Move earlier (`later` false) and Move later on the key at `index`: one
/// place. Null at the end it faces, and for no key.
pub fn rowStep(gpa: Allocator, saved: []const u8, index: usize, later: bool) Allocator.Error!?[]u8 {
    if (later) {
        if (index == std.math.maxInt(usize)) return null;
        return rowMoveWithin(gpa, saved, index, index + 1);
    }
    if (index == 0) return null;
    return rowMoveWithin(gpa, saved, index, index - 1);
}

/// `rowMove` with a target that must be in the row.
fn rowMoveWithin(gpa: Allocator, saved: []const u8, from: usize, to: usize) Allocator.Error!?[]u8 {
    const keys = try readRow(gpa, saved);
    const len = keys.len;
    gpa.free(keys);
    if (from >= len or to >= len) return null;
    return rowMove(gpa, saved, from, to);
}


// ---- Two-row grid ----

/// A cell of the grid: `row` 0 is row 1 (the top), 1 is row 2; `column` 0 is the first. The
/// column just past the last is the extra column a drop can append.
pub const Cell = struct { row: usize, column: usize };

/// The two-row grid: two rows of the same length; a cell holds a key name or nothing (null). A
/// key is in at most one cell.
pub const Grid = struct {
    rows: [2]std.ArrayList(?[]const u8) = .{ .empty, .empty },

    pub fn deinit(g: *Grid, gpa: Allocator) void {
        for (&g.rows) |*r| r.deinit(gpa);
    }

    pub fn columns(g: *const Grid) usize {
        return g.rows[0].items.len;
    }

    /// Whether `cell` is in the grid.
    pub fn has(g: *const Grid, cell: Cell) bool {
        return cell.row < 2 and cell.column < g.columns();
    }

    /// The key in `cell` (which must be in the grid), or null for an empty one.
    pub fn at(g: *const Grid, cell: Cell) ?[]const u8 {
        return g.rows[cell.row].items[cell.column];
    }

    fn set(g: *Grid, cell: Cell, key: ?[]const u8) void {
        g.rows[cell.row].items[cell.column] = key;
    }

    /// How many keys the grid holds.
    pub fn count(g: *const Grid) usize {
        var n: usize = 0;
        for (g.rows) |r| {
            for (r.items) |name| n += @intFromBool(name != null);
        }
        return n;
    }

    /// The cell that holds `key`, if any.
    pub fn find(g: *const Grid, key: []const u8) ?Cell {
        for (g.rows, 0..) |r, row| {
            for (r.items, 0..) |name, column| {
                if (name) |n| if (std.mem.eql(u8, n, key)) return .{ .row = row, .column = column };
            }
        }
        return null;
    }

    /// A new empty column after the last.
    fn appendColumn(g: *Grid, gpa: Allocator) Allocator.Error!void {
        try g.rows[0].ensureUnusedCapacity(gpa, 1);
        try g.rows[1].ensureUnusedCapacity(gpa, 1);
        g.rows[0].appendAssumeCapacity(null);
        g.rows[1].appendAssumeCapacity(null);
    }

    /// `cell` in the grid, appending the extra column first when `cell` is in it. False for a
    /// cell past the extra column or in no row.
    fn reach(g: *Grid, gpa: Allocator, cell: Cell) Allocator.Error!bool {
        if (cell.row >= 2 or cell.column > g.columns()) return false;
        if (cell.column == g.columns()) try g.appendColumn(gpa);
        return true;
    }

    /// Trim: removes every column empty in both rows; the others keep their order.
    pub fn trim(g: *Grid) void {
        const top = g.rows[0].items;
        const bottom = g.rows[1].items;
        var kept: usize = 0;
        for (top, bottom) |t, b| {
            if (t == null and b == null) continue;
            top[kept] = t;
            bottom[kept] = b;
            kept += 1;
        }
        g.rows[0].shrinkRetainingCapacity(kept);
        g.rows[1].shrinkRetainingCapacity(kept);
    }

    /// Move the key in `from` to `to`: into an empty cell it goes there and `from` becomes
    /// empty; onto a key the two swap; into the extra column a new column is appended and the
    /// key goes into `to`'s row. False when `from` holds no key, `to` is `from`, or `to` is
    /// neither a cell nor the extra column.
    pub fn move(g: *Grid, gpa: Allocator, from: Cell, to: Cell) Allocator.Error!bool {
        if (!g.has(from)) return false;
        const key = g.at(from) orelse return false;
        if (from.row == to.row and from.column == to.column) return false;
        if (!try g.reach(gpa, to)) return false;
        g.set(from, g.at(to));
        g.set(to, key);
        return true;
    }

    /// Place `key` from the list into `to` (a cell or the extra column): a key already there
    /// leaves the bar, and `key`'s old cell, if it was on the bar, becomes empty. False for a
    /// name that cannot be a key, for a key already in `to`, and for no cell.
    pub fn place(g: *Grid, gpa: Allocator, key: []const u8, to: Cell) Allocator.Error!bool {
        if (!validName(key)) return false;
        if (g.has(to)) if (g.at(to)) |there| if (std.mem.eql(u8, there, key)) return false;
        if (!try g.reach(gpa, to)) return false;
        if (g.find(key)) |old| g.set(old, null);
        g.set(to, key);
        return true;
    }

    /// A tap on `key` in the list: a key on the bar leaves it (its cell becomes empty); any
    /// other goes into the first empty cell in reading order (row 1 left to right, then row 2),
    /// else into row 1 of a new column. False for a name that cannot be a key, and for the
    /// grid's only key: the bar keeps one key at least.
    pub fn toggle(g: *Grid, gpa: Allocator, key: []const u8) Allocator.Error!bool {
        if (!validName(key)) return false;
        if (g.find(key)) |cell| {
            if (g.count() == 1) return false;
            g.set(cell, null);
            return true;
        }
        for (&g.rows) |*r| {
            for (r.items) |*name| if (name.* == null) {
                name.* = key;
                return true;
            };
        }
        try g.appendColumn(gpa);
        g.set(.{ .row = 0, .column = g.columns() - 1 }, key);
        return true;
    }

    /// Remove: `key`'s cell becomes empty; no other key moves. False when it is not on the bar,
    /// and for the grid's only key: the bar keeps one key at least.
    pub fn remove(g: *Grid, key: []const u8) bool {
        const cell = g.find(key) orelse return false;
        if (g.count() == 1) return false;
        g.set(cell, null);
        return true;
    }

    /// The screen reader's Move up, down, left or right on the key in `from`: one cell, swapping
    /// with a key there. False off the grid's edge, and when `from` holds no key.
    pub fn step(g: *Grid, from: Cell, dir: Direction) bool {
        if (!g.has(from) or g.at(from) == null) return false;
        const to: Cell = switch (dir) {
            .up => if (from.row == 0) return false else .{ .row = from.row - 1, .column = from.column },
            .down => if (from.row + 1 >= 2) return false else .{ .row = from.row + 1, .column = from.column },
            .left => if (from.column == 0) return false else .{ .row = from.row, .column = from.column - 1 },
            .right => if (from.column + 1 >= g.columns()) return false else .{ .row = from.row, .column = from.column + 1 },
        };
        const key = g.at(from);
        g.set(from, g.at(to));
        g.set(to, key);
        return true;
    }
};

/// A screen reader's move in the grid. Codes cross JNI as these numbers.
pub const Direction = enum(u8) {
    up = 0,
    down = 1,
    left = 2,
    right = 3,

    pub fn fromCode(code: i32) ?Direction {
        return std.enums.fromInt(Direction, code);
    }
};

/// The derived grid: `keys` (the one-row layout) split in half, row 1 taking the larger half,
/// the shorter row ending in one empty cell.
pub fn derive(gpa: Allocator, keys: []const []const u8) Allocator.Error!Grid {
    const columns = (keys.len + 1) / 2;
    var g: Grid = .{};
    errdefer g.deinit(gpa);
    for (&g.rows) |*r| try r.ensureTotalCapacity(gpa, columns);
    for (keys, 0..) |key, i| g.rows[i / columns].appendAssumeCapacity(key);
    if (g.rows[1].items.len < columns) g.rows[1].appendAssumeCapacity(null);
    return g;
}

/// The grid saved as `saved`, columns empty in both rows removed; null when it is malformed:
/// not two rows of the same length, a blank name, or a key in two cells. Names are slices of
/// `saved`.
pub fn parseGrid(gpa: Allocator, saved: []const u8) Allocator.Error!?Grid {
    var halves = std.mem.splitScalar(u8, saved, ';');
    const texts = [2][]const u8{ halves.next().?, halves.next() orelse return null };
    if (halves.next() != null) return null;
    var g: Grid = .{};
    errdefer g.deinit(gpa);
    for (texts, &g.rows) |text, *r| {
        var cells = std.mem.splitScalar(u8, text, ',');
        while (cells.next()) |field| {
            if (field.len == 0) {
                try r.append(gpa, null);
                continue;
            }
            if (isBlank(field) or g.find(field) != null) {
                g.deinit(gpa);
                return null;
            }
            try r.append(gpa, field);
        }
    }
    if (g.rows[0].items.len != g.rows[1].items.len) {
        g.deinit(gpa);
        return null;
    }
    g.trim();
    return g;
}

/// The grid in use: the saved one (`saved`, null when none is saved), or the one derived from
/// the one-row layout `one_row` when none is saved or it is malformed.
pub fn readGrid(gpa: Allocator, saved: ?[]const u8, one_row: []const u8) Allocator.Error!Grid {
    if (saved) |text| if (try parseGrid(gpa, text)) |g| return g;
    const keys = try readRow(gpa, one_row);
    defer gpa.free(keys);
    return derive(gpa, keys);
}

/// `g` as the grid string, trimmed first. A grid with no column is `;`.
pub fn writeGrid(gpa: Allocator, g: *Grid) Allocator.Error![]u8 {
    g.trim();
    var out: std.ArrayList(u8) = .empty;
    errdefer out.deinit(gpa);
    for (g.rows, 0..) |r, row| {
        if (row > 0) try out.append(gpa, ';');
        for (r.items, 0..) |name, column| {
            if (column > 0) try out.append(gpa, ',');
            if (name) |n| try out.appendSlice(gpa, n);
        }
    }
    return out.toOwnedSlice(gpa);
}

/// An edit of the grid in use.
const Edit = union(enum) {
    move: struct { from: Cell, to: Cell },
    place: struct { key: []const u8, to: Cell },
    toggle: []const u8,
    remove: []const u8,
    step: struct { from: Cell, dir: Direction },
};

/// `edit` on the grid in use (`readGrid`: the saved one, else the one derived from `one_row`):
/// the grid string to save, or null when the written grid is the one read. An edit can change
/// cells and leave the same grid (a key alone in the last column dropped on the extra column
/// of its row: the old column is trimmed), and that saves nothing either, so a derived grid
/// stays derived.
fn editGrid(gpa: Allocator, saved: ?[]const u8, one_row: []const u8, edit: Edit) Allocator.Error!?[]u8 {
    var g = try readGrid(gpa, saved, one_row);
    defer g.deinit(gpa);
    const before = try writeGrid(gpa, &g);
    defer gpa.free(before);
    const changed = switch (edit) {
        .move => |e| try g.move(gpa, e.from, e.to),
        .place => |e| try g.place(gpa, e.key, e.to),
        .toggle => |key| try g.toggle(gpa, key),
        .remove => |key| g.remove(key),
        .step => |e| g.step(e.from, e.dir),
    };
    if (!changed) return null;
    const after = try writeGrid(gpa, &g);
    if (std.mem.eql(u8, before, after)) {
        gpa.free(after);
        return null;
    }
    return after;
}

// Each edit below gives the grid string to save, or null when nothing changes (`editGrid`).
// Any edit that changes a derived grid saves it, from then on kept on its own.

/// `Grid.move` on the grid in use.
pub fn gridMove(gpa: Allocator, saved: ?[]const u8, one_row: []const u8, from: Cell, to: Cell) Allocator.Error!?[]u8 {
    return editGrid(gpa, saved, one_row, .{ .move = .{ .from = from, .to = to } });
}

/// `Grid.place` on the grid in use.
pub fn gridPlace(gpa: Allocator, saved: ?[]const u8, one_row: []const u8, key: []const u8, to: Cell) Allocator.Error!?[]u8 {
    return editGrid(gpa, saved, one_row, .{ .place = .{ .key = key, .to = to } });
}

/// `Grid.toggle` on the grid in use.
pub fn gridToggle(gpa: Allocator, saved: ?[]const u8, one_row: []const u8, key: []const u8) Allocator.Error!?[]u8 {
    return editGrid(gpa, saved, one_row, .{ .toggle = key });
}

/// `Grid.remove` on the grid in use.
pub fn gridRemove(gpa: Allocator, saved: ?[]const u8, one_row: []const u8, key: []const u8) Allocator.Error!?[]u8 {
    return editGrid(gpa, saved, one_row, .{ .remove = key });
}

/// `Grid.step` on the grid in use.
pub fn gridStep(gpa: Allocator, saved: ?[]const u8, one_row: []const u8, from: Cell, dir: Direction) Allocator.Error!?[]u8 {
    return editGrid(gpa, saved, one_row, .{ .step = .{ .from = from, .dir = dir } });
}

// ---- Drop target ----

/// The bar's cells as they lie under a drag, in px of the bar (0 at its left and top edges).
pub const Geometry = struct {
    cell_width: f32,
    cell_height: f32,
    /// Between two cells, across and down.
    gap: f32,
    /// Between the bar's edges and its cells.
    padding: f32,
    columns: usize,
    rows: usize,
    /// How far the bar is scrolled sideways.
    scroll: f32,
    /// The bar's visible width.
    width: f32,
    /// Whether the extra column is offered past the last (the two-row editor's new column; on
    /// the one row, the place after the last key).
    extra: bool,

    /// The bar's height: its rows of cells and their gaps inside the padding.
    pub fn height(geo: Geometry) f32 {
        const rows: f32 = @floatFromInt(geo.rows);
        return 2 * geo.padding + rows * geo.cell_height + @max(rows - 1, 0) * geo.gap;
    }
};

/// Where a drop lands.
pub const Drop = union(enum) {
    /// Outside the bar: the drop removes the key.
    off,
    /// On a cell.
    cell: Cell,
    /// On the extra column, in this row.
    extra: usize,
};

/// The slot along one axis that a point `p` px from the first cell's start lands in: the
/// nearest of `count` slots of `size` with `gap` between them. A gap belongs to the nearer
/// cell, its middle to the later one; the padding before the first and after the last belongs
/// to them.
fn nearest(p: f32, size: f32, gap: f32, count: usize) usize {
    const stride = size + gap;
    const last = count - 1;
    if (!(stride > 0)) return 0;
    const k = @floor((p + gap / 2) / stride);
    if (!(k > 0)) return 0;
    if (k >= @as(f32, @floatFromInt(last))) return last;
    return @intFromFloat(k);
}

/// The drop target of a point (`x`, `y`) on the bar laid out as `geo`: off the bar outside its
/// visible width or its height, else the nearest cell, or the extra column past the last.
pub fn dropTarget(geo: Geometry, x: f32, y: f32) Drop {
    if (!(x >= 0 and x < geo.width and y >= 0 and y < geo.height())) return .off;
    const slots = geo.columns + @intFromBool(geo.extra);
    if (slots == 0 or geo.rows == 0) return .off;
    const column = nearest(x + geo.scroll - geo.padding, geo.cell_width, geo.gap, slots);
    const row = nearest(y - geo.padding, geo.cell_height, geo.gap, geo.rows);
    if (column == geo.columns) return .{ .extra = row };
    return .{ .cell = .{ .row = row, .column = column } };
}

/// `Drop` in one Int for JNI: -1 off; else the column in bits 0-15, the row in bits 16-23, and
/// bit 24 set for the extra column.
pub fn packDrop(drop: Drop) i32 {
    return switch (drop) {
        .off => -1,
        .cell => |c| @intCast((@as(u32, @intCast(@min(c.row, 0xFF))) << 16) | @as(u32, @intCast(@min(c.column, 0xFFFF)))),
        .extra => |row| @intCast((@as(u32, 1) << 24) | (@as(u32, @intCast(@min(row, 0xFF))) << 16)),
    };
}

// ---- Tests ----

const testing = std.testing;

/// Checks that an edit gave `want` (null: no change), and frees what it gave.
fn expectEdit(want: ?[]const u8, got: ?[]u8) !void {
    defer if (got) |g| testing.allocator.free(g);
    if (want) |w| {
        try testing.expect(got != null);
        try testing.expectEqualStrings(w, got.?);
    } else {
        if (got) |g| std.debug.print("expected no change, got \"{s}\"\n", .{g});
        try testing.expect(got == null);
    }
}

fn expectRow(saved: []const u8, want: []const []const u8) !void {
    const keys = try readRow(testing.allocator, saved);
    defer testing.allocator.free(keys);
    try testing.expectEqual(want.len, keys.len);
    for (want, keys) |w, k| try testing.expectEqualStrings(w, k);
}

/// Writes `g` and frees it.
fn written(g: *Grid) ![]u8 {
    defer g.deinit(testing.allocator);
    return writeGrid(testing.allocator, g);
}

fn expectGrid(want: []const u8, g: *Grid) !void {
    const text = try written(g);
    defer testing.allocator.free(text);
    try testing.expectEqualStrings(want, text);
}

const a = testing.allocator;

test "group: Esc, the modifiers, the navigation keys, and every other key is Base" {
    try testing.expectEqual(Group.escape, group("Esc"));
    for ([_][]const u8{ "Ctrl", "Alt", "Shift" }) |k| try testing.expectEqual(Group.modifier, group(k));
    for ([_][]const u8{ "Left", "Down", "Up", "Right", "Arrows", "Home", "End", "PgUp", "PgDn" }) |k| try testing.expectEqual(Group.navigation, group(k));
    for ([_][]const u8{ "Tab", "BackTab", "Enter", "/", "~", "|", "-", "Space", "Paste", "Backspace", "Delete", "F13", "esc", "arrows", "" }) |k|
        try testing.expectEqual(Group.base, group(k));
}

test "usesGrid: only upright with a one row that does not fit" {
    try testing.expect(usesGrid(true, false));
    try testing.expect(!usesGrid(true, true));
    try testing.expect(!usesGrid(false, false));
    try testing.expect(!usesGrid(false, true));
}

test "keepArmed: a latch the shown layout lacks lets go, the others stay" {
    const gpa = std.testing.allocator;
    // Shift armed on the one row, then the grid shows without it: only Ctrl, on both, stays.
    const kept = (try keepArmed(gpa, "Ctrl,Shift", "Esc,Ctrl,Alt,Up,/,Tab,Left,Down")).?;
    defer gpa.free(kept);
    try std.testing.expectEqualStrings("Ctrl", kept);
    // The last latch gone: nothing stays armed.
    const none = (try keepArmed(gpa, "Shift", "Esc,Ctrl")).?;
    defer gpa.free(none);
    try std.testing.expectEqualStrings("", none);
    // Every latch still shown, or none armed: no change.
    try std.testing.expectEqual(null, try keepArmed(gpa, "Ctrl,Alt", "Alt,Esc,Ctrl"));
    try std.testing.expectEqual(null, try keepArmed(gpa, "", "Esc,Ctrl"));
}

test "readRow drops blank fields and repeats, keeps unknown names" {
    try expectRow("/,Ctrl,,Esc, ,Ctrl,F13", &.{ "/", "Ctrl", "Esc", "F13" });
    // A name the grid string could not hold.
    try expectRow("A;B,C", &.{"C"});
    try expectRow("", &.{});
    try expectRow(",,", &.{});
}

test "one row: write round trips" {
    const saved = "/,Ctrl,Esc,Tab,Left,Down,Up,Right,Backspace,F13";
    const keys = try readRow(a, saved);
    defer a.free(keys);
    const text = try writeRow(a, keys);
    defer a.free(text);
    try testing.expectEqualStrings(saved, text);
}

test "one row: move removes from its index and inserts at the target, the others shift" {
    try expectEdit("C,A,B,D", try rowMove(a, "A,B,C,D", 2, 0));
    try expectEdit("B,C,A,D", try rowMove(a, "A,B,C,D", 0, 2));
    try expectEdit("B,C,D,A", try rowMove(a, "A,B,C,D", 0, 3));
    // Past the end is the end.
    try expectEdit("B,C,D,A", try rowMove(a, "A,B,C,D", 0, 9));
    // Its own place, and no key: no change.
    try expectEdit(null, try rowMove(a, "A,B,C,D", 1, 1));
    try expectEdit(null, try rowMove(a, "A,B,C,D", 4, 0));
    try expectEdit(null, try rowMove(a, "A,B,C,D", 3, 9));
    try expectEdit(null, try rowMove(a, "", 0, 0));
}

test "one row: add from the list at the dropped index" {
    try expectEdit("A,X,B,C", try rowInsert(a, "A,B,C", "X", 1));
    try expectEdit("X,A,B,C", try rowInsert(a, "A,B,C", "X", 0));
    try expectEdit("A,B,C,X", try rowInsert(a, "A,B,C", "X", 3));
    try expectEdit("A,B,C,X", try rowInsert(a, "A,B,C", "X", 99));
    try expectEdit("X", try rowInsert(a, "", "X", 0));
    // A key already on the bar moves; at its own place nothing changes.
    try expectEdit("C,A,B", try rowInsert(a, "A,B,C", "C", 0));
    try expectEdit(null, try rowInsert(a, "A,B,C", "B", 1));
    // Not a key.
    try expectEdit(null, try rowInsert(a, "A,B,C", "", 0));
    try expectEdit(null, try rowInsert(a, "A,B,C", " ", 0));
    try expectEdit(null, try rowInsert(a, "A,B,C", "X,Y", 0));
    try expectEdit(null, try rowInsert(a, "A,B,C", "X;Y", 0));
}

test "one row: a tap adds as today (end, before a trailing Backspace, / first) or removes" {
    try expectEdit("A,B,X", try rowToggle(a, "A,B", "X"));
    try expectEdit("A,B,X,Backspace", try rowToggle(a, "A,B,Backspace", "X"));
    try expectEdit("/,A,B,Backspace", try rowToggle(a, "A,B,Backspace", "/"));
    try expectEdit("X", try rowToggle(a, "", "X"));
    try expectEdit("X,Backspace", try rowToggle(a, "Backspace", "X"));
    try expectEdit("A,Backspace", try rowToggle(a, "A,B,Backspace", "B"));
    try expectEdit("A,B", try rowToggle(a, "A,B,Backspace", "Backspace"));
    try expectEdit(null, try rowToggle(a, "A", ""));
    // The bar's only key stays: a tap on it changes nothing.
    try expectEdit(null, try rowToggle(a, "A", "A"));
    try expectEdit("B", try rowToggle(a, "A,B", "A"));
}

test "one row: remove drops the key" {
    try expectEdit("A,C", try rowRemove(a, "A,B,C", "B"));
    // The bar keeps one key at least: its only key is not removed.
    try expectEdit(null, try rowRemove(a, "A", "A"));
    try expectEdit("B", try rowRemove(a, "A,B", "A"));
    try expectEdit(null, try rowRemove(a, "A,B,C", "X"));
    // A saved key the app no longer offers is still removable.
    try expectEdit("A", try rowRemove(a, "A,F13", "F13"));
}

test "one row: TalkBack moves earlier and later, nothing off the ends" {
    try expectEdit("B,A,C", try rowStep(a, "A,B,C", 1, false));
    try expectEdit("A,C,B", try rowStep(a, "A,B,C", 1, true));
    try expectEdit(null, try rowStep(a, "A,B,C", 0, false));
    try expectEdit(null, try rowStep(a, "A,B,C", 2, true));
    try expectEdit(null, try rowStep(a, "A,B,C", 3, false));
    try expectEdit(null, try rowStep(a, "A,B,C", std.math.maxInt(usize), true));
}

test "derive: an even count splits in half" {
    var g = try derive(a, &.{ "A", "B", "C", "D" });
    try testing.expectEqual(@as(usize, 2), g.columns());
    try expectGrid("A,B;C,D", &g);
}

test "derive: an odd count gives row 1 the larger half and row 2 one empty cell at its end" {
    var g = try derive(a, &.{ "/", "Ctrl", "Esc", "Tab", "Left", "Down", "Up", "Right", "Backspace" });
    try testing.expectEqual(@as(usize, 5), g.columns());
    try testing.expect(g.at(.{ .row = 1, .column = 4 }) == null);
    try expectGrid("/,Ctrl,Esc,Tab,Left;Down,Up,Right,Backspace,", &g);
}

test "derive: one key, and none" {
    var one = try derive(a, &.{"A"});
    try expectGrid("A;", &one);
    var none = try derive(a, &.{});
    try testing.expectEqual(@as(usize, 0), none.columns());
    try expectGrid(";", &none);
}

test "parse/write round trips, with empty cells and unknown names" {
    for ([_][]const u8{
        "Esc,Ctrl,Alt,Backspace,Up,;/,Tab,Enter,Left,Down,Right",
        "A,,C;,B,",
        "A;",
        ";A",
        ",F13;Gone,",
        ";",
    }) |saved| {
        var g = (try parseGrid(a, saved)).?;
        try expectGrid(saved, &g);
    }
}

test "parse: the issue's example reads as two rows of six" {
    var g = (try parseGrid(a, "Esc,Ctrl,Alt,Backspace,Up,;/,Tab,Enter,Left,Down,Right")).?;
    defer g.deinit(a);
    try testing.expectEqual(@as(usize, 6), g.columns());
    try testing.expectEqualStrings("Up", g.at(.{ .row = 0, .column = 4 }).?);
    try testing.expect(g.at(.{ .row = 0, .column = 5 }) == null);
    try testing.expectEqualStrings("Down", g.at(.{ .row = 1, .column = 4 }).?);
}

test "parse: columns empty in both rows are trimmed" {
    var g = (try parseGrid(a, "A,,B;,,C")).?;
    try expectGrid("A,B;,C", &g);
}

test "parse: malformed input is null, and the grid in use is then derived" {
    for ([_][]const u8{
        "",
        "A,B",
        "A;B;C",
        "A,B;C",
        "A;B,C",
        "A, ;B,C",
        "A,B;B,C",
        "A,A;,",
    }) |saved| {
        if (try parseGrid(a, saved)) |g| {
            var bad = g;
            bad.deinit(a);
            std.debug.print("parsed malformed \"{s}\"\n", .{saved});
            return error.TestUnexpectedResult;
        }
        var g = try readGrid(a, saved, "A,B,C");
        try expectGrid("A,B;C,", &g);
    }
}

test "readGrid: absent is derived from the one row, a saved grid is its own" {
    var derived = try readGrid(a, null, "A,B,C,D");
    try expectGrid("A,B;C,D", &derived);
    var saved = try readGrid(a, "X,;,Y", "A,B,C,D");
    try expectGrid("X,;,Y", &saved);
}

test "grid: move to an empty cell leaves the old one empty" {
    try expectEdit("A,C;B,", try gridMove(a, "A,;B,C", "", .{ .row = 1, .column = 1 }, .{ .row = 0, .column = 1 }));
}

test "grid: move onto a key swaps the two" {
    try expectEdit("D,B;C,A", try gridMove(a, "A,B;C,D", "", .{ .row = 0, .column = 0 }, .{ .row = 1, .column = 1 }));
}

test "grid: move to the extra column appends one, the key in the row it was dropped on" {
    try expectEdit(",B,;C,D,A", try gridMove(a, "A,B;C,D", "", .{ .row = 0, .column = 0 }, .{ .row = 1, .column = 2 }));
    try expectEdit("A,B,D;C,,", try gridMove(a, "A,B;C,D", "", .{ .row = 1, .column = 1 }, .{ .row = 0, .column = 2 }));
}

test "grid: move that empties a column trims it" {
    // A alone in column 0 moves to the extra column: column 0 is then empty in both rows.
    try expectEdit("B,A;C,", try gridMove(a, "A,B;,C", "", .{ .row = 0, .column = 0 }, .{ .row = 0, .column = 2 }));
    // C moves up beside A: column 1 is then empty.
    try expectEdit("A,C;,", try gridMove(a, "A,,;,C,", "", .{ .row = 1, .column = 1 }, .{ .row = 0, .column = 1 }));
}

test "grid: move does nothing from an empty cell, onto itself, or past the extra column" {
    try expectEdit(null, try gridMove(a, "A,;B,C", "", .{ .row = 0, .column = 1 }, .{ .row = 0, .column = 0 }));
    try expectEdit(null, try gridMove(a, "A,B;C,D", "", .{ .row = 0, .column = 0 }, .{ .row = 0, .column = 0 }));
    try expectEdit(null, try gridMove(a, "A,B;C,D", "", .{ .row = 0, .column = 0 }, .{ .row = 0, .column = 3 }));
    try expectEdit(null, try gridMove(a, "A,B;C,D", "", .{ .row = 0, .column = 0 }, .{ .row = 2, .column = 0 }));
    try expectEdit(null, try gridMove(a, "A,B;C,D", "", .{ .row = 0, .column = 5 }, .{ .row = 0, .column = 0 }));
}

test "grid: place from the list into a cell; a key already there leaves the bar" {
    try expectEdit("A,X;C,D", try gridPlace(a, "A,B;C,D", "", "X", .{ .row = 0, .column = 1 }));
    try expectEdit("A,X;C,", try gridPlace(a, "A,;C,", "", "X", .{ .row = 0, .column = 1 }));
    try expectEdit("A,B,;C,D,X", try gridPlace(a, "A,B;C,D", "", "X", .{ .row = 1, .column = 2 }));
    // A key on the bar placed elsewhere leaves its old cell empty.
    try expectEdit(",B;C,A", try gridPlace(a, "A,B;C,D", "", "A", .{ .row = 1, .column = 1 }));
    // Into its own cell, past the extra column, or not a key: no change.
    try expectEdit(null, try gridPlace(a, "A,B;C,D", "", "A", .{ .row = 0, .column = 0 }));
    try expectEdit(null, try gridPlace(a, "A,B;C,D", "", "X", .{ .row = 0, .column = 3 }));
    try expectEdit(null, try gridPlace(a, "A,B;C,D", "", "", .{ .row = 0, .column = 0 }));
    try expectEdit(null, try gridPlace(a, "A,B;C,D", "", "X;", .{ .row = 0, .column = 0 }));
}

test "grid: a tap adds to the first empty cell in reading order, else a new column in row 1" {
    try expectEdit("A,X;,C", try gridToggle(a, "A,;,C", "", "X"));
    try expectEdit("A,B;X,C", try gridToggle(a, "A,B;,C", "", "X"));
    try expectEdit("A,B,X;C,D,", try gridToggle(a, "A,B;C,D", "", "X"));
    try expectEdit("X;", try gridToggle(a, ";", "", "X"));
    // A key on the bar leaves it.
    try expectEdit(",B;C,D", try gridToggle(a, "A,B;C,D", "", "A"));
    // The grid's only key stays: a tap on it changes nothing.
    try expectEdit(null, try gridToggle(a, "A;", "", "A"));
    try expectEdit(null, try gridToggle(a, null, "A", "A"));
    try expectEdit(null, try gridToggle(a, "A,B;C,D", "", " "));
}

test "grid: remove empties the cell and moves no other key" {
    try expectEdit("A,;C,D", try gridRemove(a, "A,B;C,D", "", "B"));
    try expectEdit(null, try gridRemove(a, "A,B;C,D", "", "X"));
    // The last key of a column: the column goes.
    try expectEdit("A;C", try gridRemove(a, "A,B;C,", "", "B"));
    // The bar keeps one key at least: the grid's only key is not removed, in either row.
    try expectEdit(null, try gridRemove(a, "A;", "", "A"));
    try expectEdit(null, try gridRemove(a, ",;,A", "", "A"));
    try expectEdit(";B", try gridRemove(a, "A;B", "", "A"));
    // Nor from a grid still derived from a one row of one key.
    try expectEdit(null, try gridRemove(a, null, "A", "A"));
    // An unknown saved key is removable.
    try expectEdit("A;", try gridRemove(a, "A;F13", "", "F13"));
}

test "grid: any edit of the derived grid saves it" {
    try expectEdit("B,A;C,", try gridMove(a, null, "A,B,C", .{ .row = 0, .column = 0 }, .{ .row = 0, .column = 1 }));
    try expectEdit("A,B;C,X", try gridToggle(a, null, "A,B,C", "X"));
    // An edit that does nothing saves nothing.
    try expectEdit(null, try gridMove(a, null, "A,B,C", .{ .row = 1, .column = 1 }, .{ .row = 0, .column = 0 }));
    // Nor one that leaves the same grid: a key alone in the last column dropped on the extra
    // column of its row (the old column is trimmed).
    try expectEdit(null, try gridMove(a, null, "/,Ctrl,Esc,Tab,Left,Down,Up,Right,Backspace", .{ .row = 0, .column = 4 }, .{ .row = 0, .column = 5 }));
    try expectEdit(null, try gridMove(a, null, "A,B,C", .{ .row = 0, .column = 1 }, .{ .row = 0, .column = 2 }));
    try expectEdit(null, try gridPlace(a, null, "A,B,C", "B", .{ .row = 0, .column = 2 }));
    try expectEdit(null, try gridMove(a, ";A", "", .{ .row = 1, .column = 0 }, .{ .row = 1, .column = 1 }));
    // A malformed name in the one row never reaches a derived grid.
    try expectEdit("C;X", try gridToggle(a, null, "A;B,C", "X"));
}

/// Each edit of a full nine-column grid (its rows' capacity used up, so a new column allocates)
/// under every allocation failure in turn: no leak, no double free.
fn editFullGrid(gpa: Allocator, which: u8) !void {
    const full = "A,B,C,D,E,F,G,H,I;J,K,L,M,N,O,P,Q,R";
    const to: Cell = .{ .row = 1, .column = 9 };
    const result = switch (which) {
        0 => try gridMove(gpa, full, "", .{ .row = 0, .column = 0 }, to),
        1 => try gridPlace(gpa, full, "", "X", to),
        2 => try gridToggle(gpa, full, "", "X"),
        3 => try gridRemove(gpa, full, "", "A"),
        else => try gridStep(gpa, full, "", .{ .row = 0, .column = 0 }, .right),
    };
    if (result) |r| gpa.free(r);
}

test "grid edits free everything under any allocation failure" {
    for (0..5) |which| try testing.checkAllAllocationFailures(testing.allocator, editFullGrid, .{@as(u8, @intCast(which))});
}

test "grid: TalkBack moves up, down, left and right, swapping, nothing off the edges" {
    const g = "A,B,C;D,,F";
    try expectEdit("A,B,C;D,F,", try gridStep(a, g, "", .{ .row = 1, .column = 2 }, .left));
    try expectEdit("B,A,C;D,,F", try gridStep(a, g, "", .{ .row = 0, .column = 0 }, .right));
    try expectEdit("D,B,C;A,,F", try gridStep(a, g, "", .{ .row = 0, .column = 0 }, .down));
    try expectEdit("A,,C;D,B,F", try gridStep(a, g, "", .{ .row = 0, .column = 1 }, .down));
    try expectEdit("D,B,C;A,,F", try gridStep(a, g, "", .{ .row = 1, .column = 0 }, .up));
    // The edges: row 1 up, row 2 down, column 0 left, the last column right.
    try expectEdit(null, try gridStep(a, g, "", .{ .row = 0, .column = 1 }, .up));
    try expectEdit(null, try gridStep(a, g, "", .{ .row = 1, .column = 0 }, .down));
    try expectEdit(null, try gridStep(a, g, "", .{ .row = 0, .column = 0 }, .left));
    try expectEdit(null, try gridStep(a, g, "", .{ .row = 1, .column = 0 }, .left));
    try expectEdit(null, try gridStep(a, g, "", .{ .row = 0, .column = 2 }, .right));
    try expectEdit(null, try gridStep(a, g, "", .{ .row = 1, .column = 2 }, .right));
    // An empty cell does not move.
    try expectEdit(null, try gridStep(a, g, "", .{ .row = 1, .column = 1 }, .up));
}

test "Direction codes" {
    try testing.expectEqual(Direction.up, Direction.fromCode(0).?);
    try testing.expectEqual(Direction.right, Direction.fromCode(3).?);
    try testing.expect(Direction.fromCode(4) == null);
    try testing.expect(Direction.fromCode(-1) == null);
}

/// Two rows of three 40 × 44 cells, 6 apart, 6 from the edges; the bar 200 wide, the extra column offered.
const bar: Geometry = .{ .cell_width = 40, .cell_height = 44, .gap = 6, .padding = 6, .columns = 3, .rows = 2, .scroll = 0, .width = 200, .extra = true };

fn expectCell(want: Cell, drop: Drop) !void {
    try testing.expectEqualDeep(Drop{ .cell = want }, drop);
}

test "drop target: inside cells, at their edges" {
    // Column 0 is x 6..46, column 1 52..92, column 2 98..138, the extra 144..184. Row 0 is y 6..50, row 1 56..100.
    try expectCell(.{ .row = 0, .column = 0 }, dropTarget(bar, 6, 6));
    try expectCell(.{ .row = 0, .column = 0 }, dropTarget(bar, 45.9, 49.9));
    try expectCell(.{ .row = 0, .column = 1 }, dropTarget(bar, 52, 6));
    try expectCell(.{ .row = 1, .column = 2 }, dropTarget(bar, 137.9, 99.9));
    try testing.expectEqualDeep(Drop{ .extra = 1 }, dropTarget(bar, 150, 60));
}

test "drop target: the gap belongs to the nearer cell" {
    // The gap between columns 0 and 1 is x 46..52, its middle 49.
    try expectCell(.{ .row = 0, .column = 0 }, dropTarget(bar, 48.9, 20));
    try expectCell(.{ .row = 0, .column = 1 }, dropTarget(bar, 49.1, 20));
    // The gap between the rows is y 50..56, its middle 53.
    try expectCell(.{ .row = 0, .column = 1 }, dropTarget(bar, 60, 52.9));
    try expectCell(.{ .row = 1, .column = 1 }, dropTarget(bar, 60, 53.1));
}

test "drop target: the padding belongs to the cells beside it" {
    try expectCell(.{ .row = 0, .column = 0 }, dropTarget(bar, 0, 0));
    try expectCell(.{ .row = 1, .column = 0 }, dropTarget(bar, 2, 105));
    // Past the extra column, still on the bar: the extra column.
    try testing.expectEqualDeep(Drop{ .extra = 0 }, dropTarget(bar, 199, 10));
}

test "drop target: without the extra column, past the last cell is the last cell" {
    var g = bar;
    g.extra = false;
    try expectCell(.{ .row = 0, .column = 2 }, dropTarget(g, 160, 10));
    try expectCell(.{ .row = 1, .column = 2 }, dropTarget(g, 199, 90));
}

test "drop target: off the bar" {
    try testing.expectEqualDeep(Drop.off, dropTarget(bar, -0.1, 10));
    try testing.expectEqualDeep(Drop.off, dropTarget(bar, 200, 10));
    try testing.expectEqualDeep(Drop.off, dropTarget(bar, 10, -1));
    // The bar is 6 + 44 + 6 + 44 + 6 = 106 high.
    try testing.expectApproxEqAbs(@as(f32, 106), bar.height(), 0.001);
    try testing.expectEqualDeep(Drop.off, dropTarget(bar, 10, 106));
    try testing.expectEqualDeep(Drop.off, dropTarget(bar, std.math.nan(f32), 10));
    var empty = bar;
    empty.columns = 0;
    empty.extra = false;
    try testing.expectEqualDeep(Drop.off, dropTarget(empty, 10, 10));
}

test "drop target: scrolled, the point is read along the scrolled cells" {
    var g = bar;
    g.columns = 8;
    g.scroll = 92; // two columns (2 × 46) scrolled out of view
    try expectCell(.{ .row = 0, .column = 2 }, dropTarget(g, 10, 10));
    try expectCell(.{ .row = 1, .column = 4 }, dropTarget(g, 100, 60));
}

test "drop target: one row, an empty bar with the end offered" {
    const one: Geometry = .{ .cell_width = 40, .cell_height = 44, .gap = 6, .padding = 6, .columns = 0, .rows = 1, .scroll = 0, .width = 200, .extra = true };
    try testing.expectEqualDeep(Drop{ .extra = 0 }, dropTarget(one, 100, 20));
}

test "packDrop" {
    try testing.expectEqual(@as(i32, -1), packDrop(.off));
    try testing.expectEqual(@as(i32, 0x1_0007), packDrop(.{ .cell = .{ .row = 1, .column = 7 } }));
    try testing.expectEqual(@as(i32, 0x100_0000), packDrop(.{ .extra = 0 }));
    try testing.expectEqual(@as(i32, 0x101_0000), packDrop(.{ .extra = 1 }));
}
