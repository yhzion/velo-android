//! Rex session model: the parsed `session.view` and the UI state JSON published to Kotlin.
//! Pure data, no I/O.

const std = @import("std");
const json = std.json;
const Allocator = std.mem.Allocator;

pub const Id = []const u8; // "session:<uuid>", "window:<uuid>", "block:<uuid>", "layer:<uuid>"

pub const Layout = union(enum) {
    block: Id,
    /// `id` is the server's `split_id`, which stays the same while the split exists, so a
    /// split is told from any other across views (#859); "" where the server gave none.
    split: struct { column: bool, ratio: f32, first: *Layout, second: *Layout, id: Id = "" }, // column = vertical
};
/// A pane of a floating layer, and where it is drawn (`x`, `y`, `w`, `h`). `bounds` is its
/// layer's own box as the server gave it, in the server's precision: what a move of the
/// layer keeps the size of (`FloatMove.moved`). A layer of one pane is that pane's box; a
/// layer with a split holds several panes. Null when the server gave the layer no box.
pub const Floating = struct { block: Id, layer: Id, x: f32, y: f32, w: f32, h: f32, bounds: ?[4]f64 = null };
/// A floating layer with a split (#572): its id and its layout, as a tiled layout is. A
/// layer of one pane has none: it has no divider to drag. Nor has a layer the server gave
/// no box (`Floating.bounds`): the layout is drawn in that box.
pub const FloatingLayout = struct { layer: Id, layout: *Layout };
pub const PaneAddress = struct { session: Id, window: Id, block: Id };
/// A block of a minimized layer. It carries what a drawn `Block` does, so the app can name it.
pub const HiddenBlock = struct {
    id: Id,
    layer: Id,
    terminal: bool = false,
    label: []const u8 = "",
    title: []const u8 = "",
    owner: ?Id = null,
    shell: bool = true,
    unavailable: ?[]const u8 = null,
    host: ?Id = null,
    browser: bool = false,

    pub fn asBlock(self: HiddenBlock) Block {
        return .{ .id = self.id, .label = self.label, .terminal = self.terminal, .title = self.title, .owner = self.owner, .shell = self.shell, .unavailable = self.unavailable, .host = self.host, .browser = self.browser };
    }

    pub fn shellApi(self: HiddenBlock) bool {
        return self.asBlock().shellApi();
    }
};
/// `terminal`: the block is drawn as a terminal (`presentsTerminal`). `shell`: no creator but
/// Rex's own terminal creator is named for it, so the `com.superlogical.terminal.*` methods may
/// be its; a block of another creator has its stream, `block.event` and methods of its own (#1220). A block
/// whose creator an older server left out keeps what it had: it is no terminal to draw, and
/// the server judges what is asked of it. `unavailable`: what the server says keeps the block
/// from taking calls or input now, in words for people; null while it is available
/// (`availabilityText`). `host`: the other host of the server the block runs on, by the server's
/// record of it (`hosts.list`); null on the server's own machine. It alone says where a block runs
/// (#1330): a `host_id` names a machine too, but no create takes one. `browser`: the file
/// browser that lists a folder (#1394), the one block whose rows have a menu (`isBrowserBlock`);
/// it is drawn as a terminal and takes no terminal method.
pub const Block = struct {
    id: Id,
    label: []const u8,
    terminal: bool,
    title: []const u8 = "",
    owner: ?Id = null,
    shell: bool = true,
    unavailable: ?[]const u8 = null,
    host: ?Id = null,
    browser: bool = false,

    /// A terminal Velo draws whose creator is Rex's own terminal creator: what the
    /// `com.superlogical.terminal` methods, and everything the core asks them for, are for.
    pub fn shellApi(self: Block) bool {
        return self.terminal and self.shell;
    }
};
/// `blocks`: those of the layers that are drawn. `minimized`: at least one block sits in a
/// minimized layer, which is not drawn and not in `blocks`; it keeps running.
pub const Window = struct {
    id: Id,
    label: []const u8,
    icon: ?[]const u8 = null,
    focused: ?Id,
    zoomed: ?Id,
    layout: ?*Layout,
    floating: []Floating,
    /// The floating layers of `floating` that hold a split, in layer order.
    floating_layouts: []const FloatingLayout = &.{},
    blocks: []Block,
    minimized: bool = false,
    hidden: []const HiddenBlock = &.{},
};
pub const View = struct { session: Id, label: []const u8, revision: i64, active_window: ?Id, windows: []Window };
/// A session of the server. `view` is what the core knows of its windows (null until the
/// first answer); the state's `tabs` are made from it.
pub const Session = struct { id: Id, label: []const u8, view: ?*const View = null };

pub const terminal_creator = "com.superlogical.terminal";
/// The creator of the file browser, and the flavor of its block that lists a folder (#1394).
const browser_creator = "com.superlogical.fs";
const browser_flavor = "com.superlogical.fs.browser";

/// Layout trees deeper than this are rejected instead of recursing without bound.
const max_layout_depth = 64;

pub const ParseError = error{ OutOfMemory, InvalidView };

// --- std.json.Value accessors shared by the Model files -------------------------------

/// Member `name` of a JSON object; null when `v` is not an object or has no such member.
pub fn get(v: json.Value, name: []const u8) ?json.Value {
    return switch (v) {
        .object => |o| o.get(name),
        else => null,
    };
}

pub fn str(v: ?json.Value) ?[]const u8 {
    return switch (v orelse return null) {
        .string => |s| s,
        else => null,
    };
}

pub fn num(v: ?json.Value) ?f64 {
    return switch (v orelse return null) {
        .integer => |i| @floatFromInt(i),
        .float => |f| f,
        .number_string => |s| std.fmt.parseFloat(f64, s) catch null,
        else => null,
    };
}

pub fn int(v: ?json.Value) ?i64 {
    return switch (v orelse return null) {
        .integer => |i| i,
        .float => |f| if (@abs(f) < 9.0e18 and @trunc(f) == f) @intFromFloat(f) else null,
        else => null,
    };
}

pub fn boolean(v: ?json.Value) ?bool {
    return switch (v orelse return null) {
        .bool => |b| b,
        else => null,
    };
}

/// Elements of a JSON array; empty for null, missing or non-array values.
pub fn items(v: ?json.Value) []const json.Value {
    return switch (v orelse return &.{}) {
        .array => |a| a.items,
        else => &.{},
    };
}

/// Write `s` as a JSON string. Invalid UTF-8 becomes U+FFFD so the output is always a
/// string (std.json would emit an array of numbers instead).
pub fn writeString(jw: *json.Stringify, s: []const u8) std.Io.Writer.Error!void {
    if (std.unicode.utf8ValidateSlice(s)) return jw.write(s);
    try jw.beginWriteRaw();
    try jw.writer.writeByte('"');
    var i: usize = 0;
    while (i < s.len) {
        const n: usize = std.unicode.utf8ByteSequenceLength(s[i]) catch 0;
        if (n == 0 or i + n > s.len or !std.unicode.utf8ValidateSlice(s[i .. i + n])) {
            try jw.writer.writeAll(&std.unicode.replacement_character_utf8);
            i += 1;
            continue;
        }
        try json.Stringify.encodeJsonStringChars(s[i .. i + n], .{}, jw.writer);
        i += n;
    }
    try jw.writer.writeByte('"');
    jw.endWriteRaw();
}

// --- session.view ---------------------------------------------------------------------

/// Parse a `session.view` result (also the `view` member of bootstrap/attach results).
/// All memory from `arena`. Rex layout: `layers[]` (first kind "tiled" fills the window;
/// "floating" layers have `bounds` [x,y,w,h]; skip state "minimized"); layout node is
/// `{rect, block_id}` or `{rect, split:{split_id, direction:"horizontal"|"vertical", ratio, before, after}}`.
/// A floating layer with a split layout yields one Floating per leaf using the leaf `rect`.
/// `terminal` = the block presents a terminal (`presentsTerminal`); `shell` = it names no creator
/// but "com.superlogical.terminal" (`foreignCreator`); `unavailable` = `availabilityText`.
pub fn parseView(arena: Allocator, value: json.Value) ParseError!View {
    if (value != .object) return error.InvalidView;
    const session = str(get(value, "session_id")) orelse return error.InvalidView;

    var windows: std.ArrayList(Window) = .empty;
    for (items(get(value, "windows"))) |w| {
        const id = str(get(w, "window_id")) orelse continue;
        try windows.append(arena, try parseWindow(arena, id, w));
    }

    return .{
        .session = try arena.dupe(u8, session),
        .label = try arena.dupe(u8, str(get(value, "label")) orelse ""),
        .revision = int(get(value, "revision")) orelse 0,
        .active_window = try dupeOpt(arena, str(get(value, "active_window_id"))),
        .windows = try windows.toOwnedSlice(arena),
    };
}

fn parseWindow(arena: Allocator, id: []const u8, w: json.Value) ParseError!Window {
    var layout: ?*Layout = null;
    var have_tiled = false;
    var floating: std.ArrayList(Floating) = .empty;
    var floating_layouts: std.ArrayList(FloatingLayout) = .empty;
    var blocks: std.ArrayList(Block) = .empty;
    var hidden: std.ArrayList(HiddenBlock) = .empty;

    for (items(get(w, "layers"))) |layer| {
        if (layer != .object) continue;
        // A minimized layer is not drawn; its blocks keep running on the server.
        if (std.mem.eql(u8, str(get(layer, "state")) orelse "", "minimized")) {
            for (items(get(layer, "blocks"))) |b| {
                const block_id = str(get(b, "block_id")) orelse continue;
                try hidden.append(arena, .{
                    .id = try arena.dupe(u8, block_id),
                    .terminal = presentsTerminal(b),
                    .shell = !foreignCreator(b),
                    .unavailable = try availabilityText(arena, b),
                    .browser = isBrowserBlock(b),
                    .layer = try arena.dupe(u8, str(get(layer, "layer_id")) orelse ""),
                    .label = try arena.dupe(u8, str(get(b, "label")) orelse ""),
                    .title = try arena.dupe(u8, str(get(b, "title")) orelse ""),
                    .owner = try dupeOpt(arena, str(get(b, "owner"))),
                    .host = try hostRecord(arena, b),
                });
            }
            continue;
        }

        const node = get(layer, "layout") orelse json.Value.null;
        const tiled = std.mem.eql(u8, str(get(layer, "kind")) orelse "", "tiled");
        if (tiled and !have_tiled) {
            have_tiled = true;
            layout = try parseLayout(arena, node, 0);
        } else {
            // Unknown kinds are drawn as floating.
            const layer_id = try arena.dupe(u8, str(get(layer, "layer_id")) orelse "");
            const first = floating.items.len;
            try collectFloating(arena, &floating, layer_id, node, rect(get(layer, "bounds")), 0);
            // The layer's box, else its layout's, which is the same one.
            const box = box64(get(layer, "bounds")) orelse box64(get(node, "rect"));
            for (floating.items[first..]) |*f| f.bounds = box;
            // A split's divider is dragged as a tiled one is: the layer's tree goes along (#572).
            // A layer without an id is left out: the app tells the layers apart by it. So is
            // one without a box (#594): the app lays the tree out in the layer's box, and has
            // only each pane's own place to draw then.
            if (layer_id.len > 0 and box != null) if (try parseLayout(arena, node, 0)) |tree| if (tree.* == .split)
                try floating_layouts.append(arena, .{ .layer = layer_id, .layout = tree });
        }

        for (items(get(layer, "blocks"))) |b| {
            const block_id = str(get(b, "block_id")) orelse continue;
            try blocks.append(arena, .{
                .id = try arena.dupe(u8, block_id),
                .label = try arena.dupe(u8, str(get(b, "label")) orelse ""),
                .title = try arena.dupe(u8, str(get(b, "title")) orelse ""),
                .terminal = presentsTerminal(b),
                .shell = !foreignCreator(b),
                .unavailable = try availabilityText(arena, b),
                .browser = isBrowserBlock(b),
                .owner = try dupeOpt(arena, str(get(b, "owner"))),
                .host = try hostRecord(arena, b),
            });
        }
    }

    const icon = std.mem.trim(u8, str(get(w, "icon")) orelse "", " \t\r\n");
    return .{
        .id = try arena.dupe(u8, id),
        .label = try arena.dupe(u8, str(get(w, "label")) orelse ""),
        .icon = if (icon.len == 0) null else try arena.dupe(u8, icon),
        .focused = try dupeOpt(arena, str(get(w, "focused_block_id"))),
        .zoomed = try dupeOpt(arena, str(get(w, "zoomed_block_id"))),
        .layout = layout,
        .floating = try floating.toOwnedSlice(arena),
        .floating_layouts = try floating_layouts.toOwnedSlice(arena),
        .blocks = try blocks.toOwnedSlice(arena),
        .minimized = hidden.items.len > 0,
        .hidden = try hidden.toOwnedSlice(arena),
    };
}

fn isTerminalCreator(b: json.Value) bool {
    return std.mem.eql(u8, str(get(b, "creator_name")) orelse "", terminal_creator);
}

/// Whether block `b` names a creator other than Rex's terminal creator (#1220): one whose blocks
/// take none of the `com.superlogical.terminal` methods. A block that names none is not known
/// to be another's.
fn foreignCreator(b: json.Value) bool {
    const creator = str(get(b, "creator_name")) orelse return false;
    return !std.mem.eql(u8, creator, terminal_creator);
}

/// Whether block `b` of a view is the file browser that lists a folder (#1394): Rex's file
/// creator under its browser flavor, drawn as a terminal. Only such a block is asked for its
/// row menu (`com.superlogical.fs.menu`): a block of that creator under another flavor, that
/// flavor of another creator, or one that presents no terminal is not, whatever its label says.
fn isBrowserBlock(b: json.Value) bool {
    return std.mem.eql(u8, str(get(b, "creator_name")) orelse "", browser_creator) and
        std.mem.eql(u8, str(get(b, "flavor")) orelse "", browser_flavor) and presentsTerminal(b);
}

/// Whether block `b` of a view is drawn as a terminal (#1220). Its `ui` lists the kinds of
/// interface it presents, in the order it prefers them, and the first kind a client knows is
/// the one to draw. `terminal` is the one kind Velo knows, so a list that names it presents a
/// terminal, whatever kinds come before it; one that does not, empty or of kinds yet to come,
/// presents none. A server before revision 47 sends no `ui` (nor `null`, which counts the same):
/// the creator decides then, as it did before, and only Rex's own terminals are drawn.
pub fn presentsTerminal(b: json.Value) bool {
    const ui = get(b, "ui") orelse return isTerminalCreator(b);
    return switch (ui) {
        .null => isTerminalCreator(b),
        .array => |kinds| for (kinds.items) |kind| {
            if (std.mem.eql(u8, str(kind) orelse continue, "terminal")) break true;
        } else false,
        else => false,
    };
}

/// The server's record of the other host block `b` runs on (`Block.host`), which the server names
/// from revision 48 on (`protocol.block_host_revision`). A JSON null is as no member.
fn hostRecord(arena: Allocator, b: json.Value) Allocator.Error!?Id {
    const record = str(get(b, "host")) orelse return null;
    return if (record.len == 0) null else try arena.dupe(u8, record);
}

/// What keeps block `b` from taking calls or input now, in words for people (#1220): its
/// `availability`'s message, else its reason as the server words it (`plugin_crashed`, or a
/// reason Velo does not know yet), else "unavailable". Null while the block is available, when
/// the server leaves `availability` out. Every state counts: one that is `starting` takes no
/// input either, and a state Velo does not know counts as unavailable, as the server asks.
fn availabilityText(arena: Allocator, b: json.Value) Allocator.Error!?[]const u8 {
    const availability = get(b, "availability") orelse return null;
    if (availability == .null) return null;
    for ([_][]const u8{ "message", "reason" }) |name| {
        const text = std.mem.trim(u8, str(get(availability, name)) orelse "", " \t\r\n");
        if (text.len > 0) return try arena.dupe(u8, text);
    }
    return "unavailable";
}

fn parseLayout(arena: Allocator, node: json.Value, depth: usize) ParseError!?*Layout {
    if (node != .object) return null;
    if (depth > max_layout_depth) return error.InvalidView;

    if (str(get(node, "block_id"))) |block_id| {
        const leaf = try arena.create(Layout);
        leaf.* = .{ .block = try arena.dupe(u8, block_id) };
        return leaf;
    }

    const split = get(node, "split") orelse return null;
    if (split != .object) return null;
    const first = try parseLayout(arena, get(split, "before") orelse json.Value.null, depth + 1);
    const second = try parseLayout(arena, get(split, "after") orelse json.Value.null, depth + 1);
    // A split with an empty side collapses to the other side.
    const a = first orelse return second;
    const b = second orelse return a;

    const ratio = num(get(split, "ratio")) orelse 0.5;
    const out = try arena.create(Layout);
    out.* = .{ .split = .{
        // An unknown direction is drawn as horizontal.
        .column = std.mem.eql(u8, str(get(split, "direction")) orelse "", "vertical"),
        .ratio = if (std.math.isFinite(ratio)) @floatCast(std.math.clamp(ratio, 0.0, 1.0)) else 0.5,
        .first = a,
        .second = b,
        .id = try arena.dupe(u8, str(get(split, "split_id")) orelse ""),
    } };
    return out;
}

/// One Floating per leaf. The root leaf takes the layer `bounds`; leaves under a split
/// take their own `rect`.
fn collectFloating(
    arena: Allocator,
    out: *std.ArrayList(Floating),
    layer_id: Id,
    node: json.Value,
    bounds: ?[4]f32,
    depth: usize,
) ParseError!void {
    if (node != .object) return;
    if (depth > max_layout_depth) return error.InvalidView;

    if (str(get(node, "block_id"))) |block_id| {
        const r = (if (depth == 0) bounds orelse rect(get(node, "rect")) else rect(get(node, "rect")) orelse bounds) orelse return;
        try out.append(arena, .{
            .block = try arena.dupe(u8, block_id),
            .layer = layer_id,
            .x = r[0],
            .y = r[1],
            .w = r[2],
            .h = r[3],
        });
        return;
    }

    const split = get(node, "split") orelse return;
    if (split != .object) return;
    try collectFloating(arena, out, layer_id, get(split, "before") orelse json.Value.null, bounds, depth + 1);
    try collectFloating(arena, out, layer_id, get(split, "after") orelse json.Value.null, bounds, depth + 1);
}

fn rect(v: ?json.Value) ?[4]f32 {
    const a = items(v);
    if (a.len != 4) return null;
    var out: [4]f32 = undefined;
    for (a, 0..) |e, i| {
        const f = num(e) orelse return null;
        if (!std.math.isFinite(f)) return null;
        out[i] = @floatCast(f);
    }
    return out;
}

/// A rectangle `[x, y, w, h]` in the server's precision, null unless all four are finite.
fn box64(v: ?json.Value) ?[4]f64 {
    const a = items(v);
    if (a.len != 4) return null;
    var out: [4]f64 = undefined;
    for (a, 0..) |e, i| {
        const f = num(e) orelse return null;
        if (!std.math.isFinite(f)) return null;
        out[i] = f;
    }
    return out;
}

fn dupeOpt(arena: Allocator, s: ?[]const u8) Allocator.Error!?[]const u8 {
    return if (s) |x| try arena.dupe(u8, x) else null;
}

// --- UI state -------------------------------------------------------------------------

pub const Status = enum { idle, connecting, connected, reconnecting, @"error" };

/// What the program in a terminal last reported (OSC 7501), worst record first.
pub const Activity = enum {
    idle,
    done,
    working,
    @"error",
    blocked,

    /// Unknown states count as idle, as the server asks.
    pub fn parse(state: ?[]const u8) Activity {
        return std.meta.stringToEnum(Activity, state orelse return .idle) orelse .idle;
    }
};

/// The server's RFC 3339 report time as Unix milliseconds.
pub fn parseRfc3339Ms(text: []const u8) ?i64 {
    if (text.len < 20 or text[4] != '-' or text[7] != '-' or text[13] != ':' or text[16] != ':') return null;
    switch (text[10]) {
        'T', 't', ' ' => {},
        else => return null,
    }
    const year = decimal(text[0..4]) orelse return null;
    const month = decimal(text[5..7]) orelse return null;
    const day = decimal(text[8..10]) orelse return null;
    const hour = decimal(text[11..13]) orelse return null;
    const minute = decimal(text[14..16]) orelse return null;
    const second = decimal(text[17..19]) orelse return null;
    if (month < 1 or month > 12 or hour > 23 or minute > 59 or second > 60) return null;

    const leap = @mod(year, 4) == 0 and (@mod(year, 100) != 0 or @mod(year, 400) == 0);
    const month_days = [_]i64{ 31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31 };
    const month_index: usize = @intCast(month - 1);
    if (day < 1 or day > month_days[month_index]) return null;

    var suffix: usize = 19;
    var millis: i64 = 0;
    if (text[suffix] == '.') {
        suffix += 1;
        const start = suffix;
        var place: i64 = 100;
        while (suffix < text.len and std.ascii.isDigit(text[suffix])) : (suffix += 1) {
            millis += (text[suffix] - '0') * place;
            place = @divTrunc(place, 10);
        }
        if (suffix == start) return null;
    }

    const zone = text[suffix..];
    var offset_minutes: i64 = 0;
    if (zone.len == 6 and (zone[0] == '+' or zone[0] == '-') and zone[3] == ':') {
        const hh = decimal(zone[1..3]) orelse return null;
        const mm = decimal(zone[4..6]) orelse return null;
        if (hh > 23 or mm > 59) return null;
        offset_minutes = (hh * 60 + mm) * (if (zone[0] == '-') @as(i64, -1) else 1);
    } else if (zone.len != 1 or (zone[0] != 'Z' and zone[0] != 'z')) {
        return null;
    }

    // Count Gregorian days before this date and subtract the count before 1970.
    const y = year - 1;
    const days_before_epoch = 719162;
    var days = 365 * y + @divFloor(y, 4) - @divFloor(y, 100) + @divFloor(y, 400) - days_before_epoch + day - 1;
    for (month_days[0..month_index]) |n| days += n;

    // Unix time represents a leap second at the following minute.
    const seconds = days * 86400 + (hour * 60 + minute - offset_minutes) * 60 + second;
    if (second == 60) {
        if (@mod(seconds, 86400) != 0) return null;
        const utc_day = @divFloor(seconds, 86400) - days + day;
        if (utc_day != 1 and utc_day != month_days[month_index] + 1) return null;
    }
    return seconds * 1000 + millis;
}

fn decimal(digits: []const u8) ?i64 {
    var value: i64 = 0;
    for (digits) |digit| {
        if (!std.ascii.isDigit(digit)) return null;
        value = 10 * value + digit - '0';
    }
    return value;
}

/// What the core learned about one terminal block beyond the view. All text is borrowed.
pub const BlockInfo = struct {
    /// Null until a terminal title arrives. An empty title clears the view's title.
    title: ?[]const u8 = null,
    /// File name of the foreground program, such as `zsh`; "" when unknown.
    program: []const u8 = "",
    agent: ?[]const u8 = null,
    /// Catalog ID learned from the full process fields, before paths and scripts are discarded.
    process_glyph: ?[]const u8 = null,
    tab_report: @import("TabMetadata.zig").Details = .{},
    /// Its working directory, with the home directory written as `~`; "" when unknown.
    cwd: []const u8 = "",
    /// Display-only candidate and its eligibility, learned together (#800).
    resume_record: @import("TabMetadata.zig").ResumeRecord = .{},
    activity: Activity = .idle,
    /// Arrival time of the status report, as Unix milliseconds.
    since: ?i64 = null,
    /// Its own shell is in front, at its prompt (`TabMetadata.atPrompt`): closing it ends no program (#1333).
    /// False while that is not known.
    at_prompt: bool = false,
};

/// A port forward of the core (#226): `host`:`port` of the remote, reached on the phone at
/// `127.0.0.1:local_port` through a tunnel block of its own.
pub const ForwardInfo = struct {
    /// What the app calls it: no other forward of the process has this id (`Core.forwardId`).
    id: []const u8,
    host: []const u8,
    port: u16,
    local_port: u16,
    /// Connections it relays now.
    connections: u32,
    /// Its tunnel block is gone on the remote, so it relays nothing until it is made again.
    gone: bool = false,
    /// The phone-side host of a temporary sign-in forward, if this is one.
    callback_host: ?[]const u8 = null,
    /// The other host of the server whose port it is, by the server's record of it; null for the
    /// server's own machine (#1330).
    rex_host: ?[]const u8 = null,
    /// The server whose port it is, by the `host_id` it says (#1421); null when it did not say.
    server: ?[]const u8 = null,
};

pub const UiState = struct {
    status: Status,
    server: []const u8,
    /// Operating system account the server runs as; "" until the server says.
    account: []const u8 = "",
    can_transfer_window: bool = false,
    /// The server has `session.new_layer`: the menus offer New Floating Pane (#664).
    can_new_floating: bool = false,
    can_clear_terminal: bool = false,
    /// The server's terminal creator gives its blocks `reset` (`block_creator.list`), so Reset
    /// Terminal is offered (#647); false until it says so, and while not connected.
    can_reset_terminal: bool = false,
    /// The server makes `com.superlogical.fs` blocks and runs on Linux, so an archive can go
    /// into the working directory of a shell's terminal (`ShellUpload`); false until its
    /// `block_creator.list` and `server.version` say so, and while not connected (#1057).
    can_upload_to_shell_folder: bool = false,
    /// The close request currently offered on this connection, or zero.
    undo_close_id: u64 = 0,
    /// The last close sent, once no close answer is outstanding.
    settled_close_id: u64 = 0,
    /// Latest successful close, whether or not it can still be undone. Survives link loss.
    confirmed_close_id: u64 = 0,
    /// How many times auto-balance evened out a split that came with a ratio of its own (#859):
    /// the app shows a notice for each.
    balance_notice_id: u64 = 0,
    /// The running server's version; null until the server says, and while not connected.
    server_version: ?[]const u8 = null,
    /// The control API revision negotiated with the server; null until known, and while not connected.
    control_api_revision: ?i64 = null,
    /// What the running server's `server.version` names besides its version (#620): its commit,
    /// its platform and its own API revision; null until it says, and while not connected.
    server_commit: ?[]const u8 = null,
    server_platform: ?[]const u8 = null,
    server_api_revision: ?i64 = null,
    /// The `host_id` of the machine and account the server runs as, from `server.status` (#855);
    /// null until it says, and while not connected.
    server_host_id: ?[]const u8 = null,
    server_instance_id: ?[]const u8 = null,
    pane_watches: []const PaneAddress = &.{},
    sessions: []const Session,
    session: ?Id,
    view: ?*const View,
    /// By block id. A block without an entry shows its label.
    blocks: *const std.StringHashMapUnmanaged(BlockInfo),
    /// By block id: the blocks of the tabs of sessions other than the selected one that the
    /// core follows (each tab's lead, and by what it runs each other pane, #226), and the
    /// selected session's minimized panes.
    leads: ?*const std.StringHashMapUnmanaged(BlockInfo) = null,
    forwards: []const ForwardInfo = &.{},
};

/// The block a tab is named after: its focused block, else its first.
pub fn leadBlock(w: *const Window) ?*const Block {
    if (w.focused) |id| {
        for (w.blocks) |*b| if (std.mem.eql(u8, b.id, id)) return b;
    }
    return if (w.blocks.len > 0) &w.blocks[0] else null;
}

/// The JSON Kotlin consumes (app/src/main/java/io/github/yhzion/velo/core/UiState.kt):
/// {status, server, account, canTransferWindow, canNewFloating, canClearTerminal, canResetTerminal, canUploadToShellFolder, undoCloseAvailable, undoCloseId, settledCloseId, confirmedCloseId, balanceNoticeId, serverVersion, controlApiRevision,
///  forwards:[{id,host,port,localPort,connections,gone?,callbackHost?,rexHost?,server?}], sessions:[{id,label,tabs:[{id,label,icon?,glyph,panes,active,minimized,block,title,program,cwd,
///  activity,since?,progress?,atPrompt?,others?,otherGlyphs?,layout?,zoomed?,floating?,floatingLayouts?}]}], session, windows:[{id,label,icon?,glyph,
///  layout,zoomed,minimized, floating:[{block,x,y,w,h,layer?,box?}], floatingLayouts?:[{layer,layout}]}], window, focused,
///  blocks:{id:{icon?,glyph,title,program,cwd,resume?,resumeEligible?,activity,since?,progress?,atPrompt?,terminalUi?,terminalApi?,unavailableReason?,rexHost?}}}
/// A floating pane's `layer` is the id of its layer (left out when the server gave none): the
/// panes of one layer move together (#567). `box` is that layer's own `[x,y,w,h]`, left out
/// when it is the pane's (a layer of one pane). `floatingLayouts` has the layout of each
/// floating layer with a split, as `layout` has the tiled one's (#572), left out when none has.
/// `tabs` are the session's windows in order. It is left out while the windows are not
/// known (`Session.view` null); `[]` is a session without windows. `panes` counts the
/// tab's blocks (not those of minimized layers), `active` marks the session's active
/// window, `minimized` is true when the tab has a block in a minimized layer (a program
/// that runs unseen; the same value is in the tab's entry of `windows`), `block` is the
/// tab's lead block (`leadBlock`; left out for a tab without blocks) and the fields
/// after it describe that block as an entry of `blocks` does. `others` names the programs of
/// its other panes, as `icon` names the lead's, in layout order (`writeOtherPanes`, #226); a tab of
/// the selected session leaves it out, the app reads its `windows` and `blocks` instead.
/// A tab of another session also carries `layout`, `zoomed` and `floating`, in the shapes of
/// its entry of `windows` if its session were selected: what the app draws its card from (#506).
/// `atPrompt` is true for a pane whose own shell is in front at its prompt (`BlockInfo.at_prompt`), and for a tab when
/// that is so of every pane it draws; left out when it is not, and when it is not known (#1333).
/// Both lists use the reported app, window hint, recognized executable, or program basename.
/// Each `glyph` identifies that program in the display catalog or is null. `otherGlyphs`
/// accompanies `others` with one entry per slot, including unknown and non-terminal panes.
/// layout node: {"block":id} or {"dir":"row"|"column","ratio":f,"first":node,"second":node}
/// ("row" = side by side = Rex "horizontal"). `window` = active window, `focused` = its
/// focused block. `attention` is true while a program waits for the user
/// or reports an error. Caller frees.
pub fn stateJson(gpa: Allocator, state: UiState) Allocator.Error![]u8 {
    return (try stateSnapshot(gpa, state)).text;
}

/// Owns one compact JSON object. Treat its bytes as immutable until deinit.
pub const StateSnapshot = struct {
    text: []u8,
    // Exclusive ends of scalars, sessions, windows, blocks, before the comma or `}`.
    ends: [4]usize,

    pub fn deinit(self: StateSnapshot, gpa: Allocator) void {
        gpa.free(self.text);
    }

    fn group(self: StateSnapshot, i: usize) []const u8 {
        const start = if (i == 0) 1 else self.ends[i - 1] + 1;
        return self.text[start..self.ends[i]];
    }

    /// Null if unchanged. Otherwise borrows self.text (all groups) or scratch.items
    /// (some groups); consume the result before freeing or reusing its backing store.
    pub fn delta(self: StateSnapshot, previous: StateSnapshot, gpa: Allocator, scratch: *std.ArrayList(u8)) Allocator.Error!?[]const u8 {
        var changed: [4][]const u8 = undefined;
        var count: usize = 0;
        var size: usize = 1; // closing brace, plus a leading brace or comma per group
        for (0..changed.len) |i| {
            const fields = self.group(i);
            if (std.mem.eql(u8, fields, previous.group(i))) continue;
            changed[count] = fields;
            count += 1;
            size += 1 + fields.len;
        }
        if (count == 0) return null;
        if (count == changed.len) return self.text;

        scratch.clearRetainingCapacity();
        try scratch.ensureTotalCapacity(gpa, size);
        for (changed[0..count], 0..) |fields, i| {
            scratch.appendAssumeCapacity(if (i == 0) '{' else ',');
            scratch.appendSliceAssumeCapacity(fields);
        }
        scratch.appendAssumeCapacity('}');
        return scratch.items;
    }
};

pub fn stateSnapshot(gpa: Allocator, state: UiState) Allocator.Error!StateSnapshot {
    var aw: std.Io.Writer.Allocating = .init(gpa);
    defer aw.deinit();
    var jw: json.Stringify = .{ .writer = &aw.writer };
    // The allocating writer fails only when it cannot grow.
    const ends = writeState(gpa, &jw, state) catch return error.OutOfMemory;
    return .{ .text = try aw.toOwnedSlice(), .ends = ends };
}

const StateError = Allocator.Error || std.Io.Writer.Error;

fn writeState(gpa: Allocator, jw: *json.Stringify, state: UiState) StateError![4]usize {
    const windows: []const Window = if (state.view) |v| v.windows else &.{};
    const active = activeWindow(state.view);

    try jw.beginObject();
    try jw.objectField("status");
    try jw.write(@tagName(state.status));
    try jw.objectField("server");
    try writeString(jw, state.server);
    try jw.objectField("account");
    try writeString(jw, state.account);
    try jw.objectField("canTransferWindow");
    try jw.write(state.can_transfer_window);
    try jw.objectField("canNewFloating");
    try jw.write(state.can_new_floating);
    try jw.objectField("canClearTerminal");
    try jw.write(state.can_clear_terminal);
    try jw.objectField("canResetTerminal");
    try jw.write(state.can_reset_terminal);
    try jw.objectField("canUploadToShellFolder");
    try jw.write(state.can_upload_to_shell_folder);
    try jw.objectField("undoCloseAvailable");
    try jw.write(state.undo_close_id != 0);
    try jw.objectField("undoCloseId");
    try jw.write(state.undo_close_id);
    try jw.objectField("settledCloseId");
    try jw.write(state.settled_close_id);
    try jw.objectField("confirmedCloseId");
    try jw.write(state.confirmed_close_id);
    try jw.objectField("balanceNoticeId");
    try jw.write(state.balance_notice_id);
    try jw.objectField("serverVersion");
    try writeOptString(jw, state.server_version);
    try jw.objectField("controlApiRevision");
    try jw.write(state.control_api_revision);
    try jw.objectField("serverCommit");
    try writeOptString(jw, state.server_commit);
    try jw.objectField("serverApiRevision");
    try jw.write(state.server_api_revision);
    try jw.objectField("serverPlatform");
    try writeOptString(jw, state.server_platform);
    try jw.objectField("serverHostId");
    try writeOptString(jw, state.server_host_id);
    try jw.objectField("serverInstanceId");
    try writeOptString(jw, state.server_instance_id);

    try jw.objectField("session");
    try writeOptString(jw, state.session);
    try jw.objectField("window");
    try writeOptString(jw, if (active) |w| w.id else null);
    try jw.objectField("focused");
    try writeOptString(jw, if (active) |w| w.focused else null);
    try jw.objectField("forwards");
    try jw.beginArray();
    for (state.forwards) |f| {
        try jw.beginObject();
        try jw.objectField("id");
        try writeString(jw, f.id);
        try jw.objectField("host");
        try writeString(jw, f.host);
        try jw.objectField("port");
        try jw.write(f.port);
        try jw.objectField("localPort");
        try jw.write(f.local_port);
        try jw.objectField("connections");
        try jw.write(f.connections);
        if (f.gone) {
            try jw.objectField("gone");
            try jw.write(true);
        }
        if (f.callback_host) |host| {
            try jw.objectField("callbackHost");
            try writeString(jw, host);
        }
        if (f.rex_host) |record| {
            try jw.objectField("rexHost");
            try writeString(jw, record);
        }
        if (f.server) |id| {
            try jw.objectField("server");
            try writeString(jw, id);
        }
        try jw.endObject();
    }
    try jw.endArray();
    const scalars_end = jw.writer.end;

    var other_glyphs: std.ArrayList(?[]const u8) = .empty;
    defer other_glyphs.deinit(gpa);
    try jw.objectField("sessions");
    try jw.beginArray();
    for (state.sessions) |s| {
        try jw.beginObject();
        try jw.objectField("id");
        try writeString(jw, s.id);
        try jw.objectField("label");
        try writeString(jw, s.label);
        // Left out when unknown, as `block` is: `[]` says the session has no tabs.
        if (s.view) |v| {
            try jw.objectField("tabs");
            try jw.beginArray();
            const shown = activeWindow(v);
            for (v.windows) |*w| {
                const lead = leadBlock(w);
                const info = if (lead) |b| blockInfo(state, b.id) else BlockInfo{};
                try jw.beginObject();
                try jw.objectField("id");
                try writeString(jw, w.id);
                try jw.objectField("label");
                try writeString(jw, w.label);
                try writeTabIcon(jw, w.icon, info);
                try jw.objectField("panes");
                try jw.write(w.blocks.len);
                try jw.objectField("terminalBlocks");
                try jw.beginArray();
                for (w.blocks) |b| if (b.terminal) try writeString(jw, b.id);
                for (w.hidden) |b| if (b.terminal) try writeString(jw, b.id);
                try jw.endArray();
                try jw.objectField("active");
                try jw.write(w == shown);
                try jw.objectField("minimized");
                try jw.write(w.minimized);
                if (lead) |b| {
                    try jw.objectField("block");
                    try writeString(jw, b.id);
                }
                try writeBlockInfo(jw, lead, info);
                if (tabAtPrompt(state, w)) try writeAtPrompt(jw);
                // The app makes the selected session's from its `windows` and `blocks`.
                if (!isSelectedSession(state, s.id)) {
                    try writeOtherPanes(gpa, &other_glyphs, jw, state, w, lead);
                    // How the tab places its panes, as its entry of `windows` would say it:
                    // the app draws the tab's card from this (#506).
                    try jw.objectField("layout");
                    if (w.layout) |l| try writeLayout(jw, l) else try jw.write(null);
                    try jw.objectField("zoomed");
                    try writeOptString(jw, w.zoomed);
                    try writeFloating(jw, w);
                }
                try jw.endObject();
            }
            try jw.endArray();
        }
        try jw.endObject();
    }
    try jw.endArray();
    const sessions_end = jw.writer.end;

    try jw.objectField("windows");
    try jw.beginArray();
    for (windows) |*w| {
        const info = if (leadBlock(w)) |b| blockInfo(state, b.id) else BlockInfo{};
        try jw.beginObject();
        try jw.objectField("id");
        try writeString(jw, w.id);
        try jw.objectField("label");
        try writeString(jw, w.label);
        try writeTabIcon(jw, w.icon, info);
        try jw.objectField("layout");
        if (w.layout) |l| try writeLayout(jw, l) else try jw.write(null);
        try jw.objectField("zoomed");
        try writeOptString(jw, w.zoomed);
        try jw.objectField("minimized");
        try jw.write(w.minimized);
        if (w.hidden.len > 0) {
            // Every pane of a minimized layer, in layer stack order, then the same by layer.
            try jw.objectField("minimizedBlocks");
            try jw.beginArray();
            for (w.hidden) |b| try writeString(jw, b.id);
            try jw.endArray();
            try jw.objectField("minimizedLayers");
            try jw.beginArray();
            for (w.hidden, 0..) |b, i| {
                const starts = i == 0 or !std.mem.eql(u8, w.hidden[i - 1].layer, b.layer);
                if (starts) {
                    if (i > 0) try jw.endArray();
                    try jw.beginArray();
                }
                try writeString(jw, b.id);
            }
            try jw.endArray();
            try jw.endArray();
        }
        try writeFloating(jw, w);
        try jw.endObject();
    }
    try jw.endArray();
    const windows_end = jw.writer.end;

    try jw.objectField("blocks");
    try jw.beginObject();
    for (windows, 0..) |w, wi| {
        for (w.blocks, 0..) |b, bi| {
            if (seenBefore(windows, wi, bi, b.id)) continue;
            try jw.objectField(b.id);
            try jw.beginObject();
            const info = state.blocks.get(b.id) orelse BlockInfo{};
            // Each pane's program as a tab's `icon` names its lead's, so the app can draw every pane's brand (#217).
            try writeTabIcon(jw, null, info);
            try writeBlockInfo(jw, &b, info);
            if (info.at_prompt) try writeAtPrompt(jw);
            try writeCapability(jw, &b);
            try jw.endObject();
        }
    }
    // The panes of minimized layers are named too, so the app can label them.
    for (windows, 0..) |w, wi| {
        for (w.hidden, 0..) |h, hi| {
            if (drawnAnywhere(windows, h.id) or hiddenBefore(windows, wi, hi, h.id)) continue;
            const b = h.asBlock();
            try jw.objectField(b.id);
            try jw.beginObject();
            // The core follows a minimized terminal as it does a lead block (#233).
            const info = blockInfo(state, b.id);
            // Each pane's program as a tab's `icon` names its lead's, so the app can draw every pane's brand (#217).
            try writeTabIcon(jw, null, info);
            try writeBlockInfo(jw, &b, info);
            if (info.at_prompt) try writeAtPrompt(jw);
            try writeCapability(jw, &b);
            try jw.endObject();
        }
    }
    try jw.endObject();
    const blocks_end = jw.writer.end;
    try jw.endObject();
    return .{ scalars_end, sessions_end, windows_end, blocks_end };
}

/// A pane whose own shell is in front, at its prompt (`BlockInfo.at_prompt`), or a tab all of whose panes are: what
/// closes without a question (#1333). Left out where it is not so, or not known.
fn writeAtPrompt(jw: *json.Stringify) std.Io.Writer.Error!void {
    try jw.objectField("atPrompt");
    try jw.write(true);
}

/// Whether every pane `w` draws is at its prompt; one that draws none has none to say it of. A minimized pane is told
/// by the tab's `minimized`.
fn tabAtPrompt(state: UiState, w: *const Window) bool {
    for (w.blocks) |b| if (!blockInfo(state, b.id).at_prompt) return false;
    return w.blocks.len > 0;
}

/// What a pane of the selected session is for the app, beyond the defaults an older core never
/// wrote (#1220): `terminalUi` false for a block not drawn as a terminal, `terminalApi` false for
/// one that takes no `com.superlogical.terminal` methods (another creator's, or one not drawn as a
/// terminal), and `unavailableReason`, what keeps it from taking input now, in words for people.
/// `rexHost` is the other host it runs on, by the server's record of it (`Block.host`, #1330).
/// Each is left out at its default, so Rex's own terminals read as they always did.
fn writeCapability(jw: *json.Stringify, b: *const Block) std.Io.Writer.Error!void {
    if (!b.terminal) {
        try jw.objectField("terminalUi");
        try jw.write(false);
    }
    if (!b.shellApi()) {
        try jw.objectField("terminalApi");
        try jw.write(false);
    }
    if (b.unavailable) |reason| {
        try jw.objectField("unavailableReason");
        try writeString(jw, reason);
    }
    if (b.host) |record| {
        try jw.objectField("rexHost");
        try writeString(jw, record);
    }
}

/// Block `id` of `view`, drawn or in a minimized layer, as a drawn `Block`; null when the view
/// does not name it.
pub fn findBlock(view: *const View, id: Id) ?Block {
    for (view.windows) |w| {
        for (w.blocks) |b| if (std.mem.eql(u8, b.id, id)) return b;
        for (w.hidden) |h| if (std.mem.eql(u8, h.id, id)) return h.asBlock();
    }
    return null;
}

/// A window's `floating`: each floating pane with its place in the window, as fractions,
/// its layer, and the layer's box where that is not the pane's own. Then `floatingLayouts`,
/// the layout of each floating layer with a split.
fn writeFloating(jw: *json.Stringify, w: *const Window) std.Io.Writer.Error!void {
    try jw.objectField("floating");
    try jw.beginArray();
    for (w.floating) |f| {
        try jw.beginObject();
        try jw.objectField("block");
        try writeString(jw, f.block);
        inline for (.{ "x", "y", "w", "h" }) |name| {
            try jw.objectField(name);
            try writeF32(jw, @field(f, name));
        }
        if (f.layer.len > 0) {
            try jw.objectField("layer");
            try writeString(jw, f.layer);
        }
        if (f.bounds) |b| {
            const box = [4]f32{ @floatCast(b[0]), @floatCast(b[1]), @floatCast(b[2]), @floatCast(b[3]) };
            if (box[0] != f.x or box[1] != f.y or box[2] != f.w or box[3] != f.h) {
                try jw.objectField("box");
                try jw.beginArray();
                for (box) |v| try writeF32(jw, v);
                try jw.endArray();
            }
        }
        try jw.endObject();
    }
    try jw.endArray();
    // The trees of the layers with a split, so that their dividers are drawn and dragged as a
    // tiled split's are (#572). Left out when no layer has one.
    if (w.floating_layouts.len > 0) {
        try jw.objectField("floatingLayouts");
        try jw.beginArray();
        for (w.floating_layouts) |l| {
            try jw.beginObject();
            try jw.objectField("layer");
            try writeString(jw, l.layer);
            try jw.objectField("layout");
            try writeLayout(jw, l.layout);
            try jw.endObject();
        }
        try jw.endArray();
    }
}

/// What the core learned about block `id`: from the selected session's panes, else from
/// the blocks it follows (the other sessions' tabs' lead blocks and the panes beside them,
/// the selected session's minimized panes).
fn blockInfo(state: UiState, id: Id) BlockInfo {
    if (state.blocks.get(id)) |info| return info;
    if (state.leads) |leads| if (leads.get(id)) |info| return info;
    return .{};
}

fn writeTabIcon(jw: *json.Stringify, icon: ?[]const u8, info: BlockInfo) std.Io.Writer.Error!void {
    const result = displayIcon(icon, info);
    if (result.hint.len != 0) {
        try jw.objectField("icon");
        try writeString(jw, result.hint);
    }
    try jw.objectField("glyph");
    try writeOptString(jw, result.glyph);
}

const DisplayIcon = struct { hint: []const u8 = "", glyph: ?[]const u8 = null };

/// A window or report can explicitly name a different program. Never put the
/// foreground process's glyph on such a hint, even when the hint is unknown.
fn displayIcon(icon: ?[]const u8, info: BlockInfo) DisplayIcon {
    const hint = iconHint(icon, info);
    const command = @import("ProgramGlyph.zig").command;
    const from_process = icon == null and info.agent == null and
        !info.tab_report.app_from_child and info.tab_report.app.len == 0;
    const glyph = if (from_process) info.process_glyph orelse command(info.program) else command(hint);
    return .{ .hint = hint, .glyph = glyph };
}

/// What names a block's program, as a tab's `icon`: "" when nothing does.
fn iconHint(icon: ?[]const u8, info: BlockInfo) []const u8 {
    const report = info.tab_report;
    // A child can report activity for a conversation owned by another program.
    return if (report.app_from_child)
        @import("TabMetadata.zig").agent(icon orelse "") orelse info.agent orelse report.app
    else if (report.app.len > 0)
        report.app
    else
        icon orelse info.agent orelse std.fs.path.basenamePosix(info.program);
}

fn isSelectedSession(state: UiState, id: Id) bool {
    return if (state.session) |selected| std.mem.eql(u8, selected, id) else false;
}

/// A tab's `others`: the program of each pane it draws but `lead`, as `icon` names the lead's, in
/// layout order (the tiled panes, then the floating ones), null for one not known (#226). Left out
/// for a tab of one pane.
fn writeOtherPanes(
    gpa: Allocator,
    glyphs: *std.ArrayList(?[]const u8),
    jw: *json.Stringify,
    state: UiState,
    w: *const Window,
    lead: ?*const Block,
) StateError!void {
    if (w.blocks.len < 2) return;
    // Reuse one list across tabs. Both arrays follow the exact same layout traversal.
    glyphs.clearRetainingCapacity();
    const face = if (lead) |b| b.id else "";
    try jw.objectField("others");
    try jw.beginArray();
    var it = LayoutOrder.init(w);
    while (it.next()) |id| {
        if (std.mem.eql(u8, id, face)) continue;
        const block = for (w.blocks) |*b| {
            if (std.mem.eql(u8, b.id, id)) break b;
        } else continue;
        const result = if (block.terminal) displayIcon(null, blockInfo(state, id)) else DisplayIcon{};
        if (result.hint.len == 0) try jw.write(null) else try writeString(jw, result.hint);
        try glyphs.append(gpa, result.glyph);
    }
    try jw.endArray();
    try jw.objectField("otherGlyphs");
    try jw.write(glyphs.items);
}

/// The blocks a window draws in layout order: its tiled layout's leaves first to last, then its
/// floating blocks, each once (as the app's `tabBlocks`), then any other block it lists.
const LayoutOrder = struct {
    w: *const Window,
    stack: [max_layout_depth + 1]*const Layout = undefined,
    depth: usize = 0,
    floating: usize = 0,
    rest: usize = 0,

    fn init(w: *const Window) LayoutOrder {
        var it: LayoutOrder = .{ .w = w };
        if (w.layout) |l| {
            it.stack[0] = l;
            it.depth = 1;
        }
        return it;
    }

    fn next(it: *LayoutOrder) ?Id {
        while (it.depth > 0) {
            it.depth -= 1;
            switch (it.stack[it.depth].*) {
                .block => |id| return id,
                .split => |s| {
                    if (it.depth + 2 > it.stack.len) continue;
                    it.stack[it.depth] = s.second;
                    it.stack[it.depth + 1] = s.first;
                    it.depth += 2;
                },
            }
        }
        while (it.floating < it.w.floating.len) {
            const id = it.w.floating[it.floating].block;
            it.floating += 1;
            if (it.w.layout) |l| if (layoutContains(l, id)) continue;
            if (floatingBefore(it.w, it.floating - 1, id)) continue;
            return id;
        }
        while (it.rest < it.w.blocks.len) {
            const id = it.w.blocks[it.rest].id;
            it.rest += 1;
            if (it.w.layout) |l| if (layoutContains(l, id)) continue;
            if (floatingBefore(it.w, it.w.floating.len, id)) continue;
            return id;
        }
        return null;
    }
};

fn layoutContains(layout: *const Layout, id: Id) bool {
    return switch (layout.*) {
        .block => |b| std.mem.eql(u8, b, id),
        .split => |s| layoutContains(s.first, id) or layoutContains(s.second, id),
    };
}

fn floatingBefore(w: *const Window, index: usize, id: Id) bool {
    for (w.floating[0..index]) |f| if (std.mem.eql(u8, f.block, id)) return true;
    return false;
}

/// Write a block's display fields into an open object.
/// A label someone gave the block ([givenLabel]) is its `givenName`, which names the pane while
/// its program keeps titling the terminal (#665); `title` stays what the terminal reports,
/// so the app still reads its signs (a Codex spinner). Without a reported title the label
/// stands in, as `titleIsLabel`.
fn writeBlockInfo(jw: *json.Stringify, block: ?*const Block, info: BlockInfo) std.Io.Writer.Error!void {
    if (info.tab_report.title.len > 0) {
        try jw.objectField("statusTitle");
        try writeString(jw, info.tab_report.title);
    }
    if (info.tab_report.summary.len > 0) {
        try jw.objectField("statusSummary");
        try writeString(jw, info.tab_report.summary);
    }
    if (info.tab_report.kind) |kind| {
        try jw.objectField("kind");
        try jw.write(@tagName(kind));
    }
    if (info.tab_report.reported_idle) {
        try jw.objectField("reportedIdle");
        try jw.write(true);
    }
    if (info.tab_report.progress) |progress| {
        try jw.objectField("progress");
        try jw.write(progress);
    }
    const title = info.title orelse if (block) |b| b.title else "";
    const label = if (block) |b| b.label else "";
    if (givenLabel(label)) {
        try jw.objectField("givenName");
        try writeString(jw, label);
    }
    if (title.len == 0 and label.len > 0) {
        try jw.objectField("titleIsLabel");
        try jw.write(true);
    }
    try jw.objectField("title");
    try writeString(jw, if (title.len > 0) title else label);
    try jw.objectField("program");
    try writeString(jw, info.program);
    try jw.objectField("cwd");
    try writeString(jw, info.cwd);
    if (info.resume_record.program.len > 0) {
        try jw.objectField("resume");
        try writeString(jw, info.resume_record.program);
        try jw.objectField("resumeEligible");
        try jw.write(info.resume_record.eligible);
    }
    try jw.objectField("activity");
    try jw.write(@tagName(info.activity));
    if (info.activity != .idle) {
        if (info.since) |ms| {
            try jw.objectField("since");
            try jw.write(ms);
        }
    }
}

/// Whether a block's `label` is a name someone gave it (`session.set_block_label`, a
/// `--label`), not a default: Rex's "shell", which a new terminal block starts with (#236),
/// or one the server makes from an ID, "Block 89abcdef" (which an empty label restores) or
/// "Window 89abcdef" (#198). The app names a pane by it (`BlockInfo.givenName`).
pub fn givenLabel(label: []const u8) bool {
    if (label.len == 0 or std.mem.eql(u8, label, "shell")) return false;
    const id = if (std.mem.startsWith(u8, label, "Block ")) label["Block ".len..] else if (std.mem.startsWith(u8, label, "Window ")) label["Window ".len..] else return true;
    if (id.len != 8) return true;
    for (id) |c| switch (c) {
        '0'...'9', 'a'...'f' => {},
        else => return true,
    };
    return false;
}

/// The view's active window, or its first window when the view names none.
fn activeWindow(view: ?*const View) ?*const Window {
    const v = view orelse return null;
    if (v.active_window) |id| {
        for (v.windows) |*w| if (std.mem.eql(u8, w.id, id)) return w;
    }
    return if (v.windows.len > 0) &v.windows[0] else null;
}

/// `path` with a leading `home` written as `~`, the way a shell prompt shows it: `~/…` on
/// a POSIX host, and `~\…` on Windows, where the home is `C:\Users\me` (#670). The
/// separator after the home is kept as the host wrote it. The result is `path` itself or
/// lives in `buf`.
pub fn tildePath(buf: []u8, path: []const u8, home: []const u8) []const u8 {
    const dir = homeDir(home);
    if (dir.len < 2 or !std.mem.startsWith(u8, path, dir)) return path;
    const rest = path[dir.len..];
    if (rest.len > 0 and !separates(rest[0], dir)) return path;
    if (rest.len + 1 > buf.len) return path;
    buf[0] = '~';
    @memcpy(buf[1 .. 1 + rest.len], rest);
    return buf[0 .. 1 + rest.len];
}

/// The inverse of `tildePath`: `path` with a leading `~` read as `home`. A path that is
/// empty, that is not `~`, `~/…` or (on a Windows home) `~\…`, or whose `home` is not an
/// absolute path, has no form the server can start in, and gives null. The result is
/// `path` itself or lives in `buf`.
pub fn absolutePath(buf: []u8, path: []const u8, home: []const u8) ?[]const u8 {
    if (path.len == 0) return null;
    if (path[0] != '~') return path;
    const rest = path[1..];
    const dir = homeDir(home);
    if (rest.len > 0 and !separates(rest[0], dir)) return null;
    if (!absoluteDir(dir)) return null;
    if (dir.len + rest.len > buf.len) return null;
    @memcpy(buf[0..dir.len], dir);
    @memcpy(buf[dir.len..][0..rest.len], rest);
    return buf[0 .. dir.len + rest.len];
}

/// Whether `path` is a Windows path: a drive (`C:`) or a share (`\\server`).
fn windowsPath(path: []const u8) bool {
    return (path.len >= 2 and path[1] == ':' and std.ascii.isAlphabetic(path[0])) or std.mem.startsWith(u8, path, "\\\\");
}

/// Whether `c` separates directories under `home`: `/`, and `\` too on a Windows home. On a
/// POSIX host `\` is a character of a name.
fn separates(c: u8, home: []const u8) bool {
    return c == '/' or (c == '\\' and windowsPath(home));
}

/// `home` without a separator it ends in, unless that separator is the root's (`/`, `C:\`).
fn homeDir(home: []const u8) []const u8 {
    if (home.len < 2 or !separates(home[home.len - 1], home) or home[home.len - 2] == ':') return home;
    return home[0 .. home.len - 1];
}

/// Whether `dir` names a directory from a root: `/…`, `C:\…`, `C:/…` or `\\server\…`.
fn absoluteDir(dir: []const u8) bool {
    if (dir.len == 0) return false;
    if (dir[0] == '/' or std.mem.startsWith(u8, dir, "\\\\")) return true;
    return windowsPath(dir) and dir.len >= 3 and separates(dir[2], dir);
}

/// Whether `path`, typed as the folder of new sessions, is a full one: `/…`, or a drive's `C:\…` or
/// `C:/…` (#1335). A server told anything else starts the shell in the home folder without a word
/// (measured on 1.0.1 and 1.1.0-preview.3 with `~/src`, `$HOME/src`, `src` and a line break), so the
/// app keeps nothing else. A path longer than a system opens is no better, nor is a share
/// (`\\server\…`), which Windows' own `cmd.exe` cannot start in.
pub fn fullPath(path: []const u8) bool {
    if (path.len >= std.fs.max_path_bytes) return false;
    for (path) |c| if (std.ascii.isControl(c)) return false;
    return absoluteDir(path) and !std.mem.startsWith(u8, path, "\\\\");
}

/// The directory a `com.superlogical.terminal.pwd` answer names, as an absolute path. The
/// server gives a `file://` URL, percent-encoded, when the program reported with OSC 7, and
/// a plain path otherwise. The URL's authority, when there is one, is skipped: it names the
/// machine the shell runs on. Anything else, or nothing, gives null. The result is `pwd`
/// itself or lives in `buf`.
pub fn reportedPath(buf: []u8, pwd: []const u8) ?[]const u8 {
    if (pwd.len == 0) return null;
    const scheme = "file://";
    if (!std.mem.startsWith(u8, pwd, scheme)) return if (pwd[0] == '/') pwd else null;
    const rest = pwd[scheme.len..];
    const start = std.mem.indexOfScalar(u8, rest, '/') orelse return null;
    const path = rest[start..];
    var n: usize = 0;
    var i: usize = 0;
    while (i < path.len) : (i += 1) {
        if (n >= buf.len) return null;
        if (path[i] == '%') {
            if (i + 2 >= path.len) return null;
            const hi = std.fmt.charToDigit(path[i + 1], 16) catch return null;
            const lo = std.fmt.charToDigit(path[i + 2], 16) catch return null;
            buf[n] = @as(u8, hi) << 4 | lo;
            i += 2;
        } else buf[n] = path[i];
        n += 1;
    }
    return buf[0..n];
}

/// True when block `id` already appeared earlier in the view, so the `blocks` object
/// never repeats a key.
fn seenBefore(windows: []const Window, wi: usize, bi: usize, id: Id) bool {
    for (windows[0 .. wi + 1], 0..) |w, i| {
        const upto = if (i == wi) bi else w.blocks.len;
        for (w.blocks[0..upto]) |b| if (std.mem.eql(u8, b.id, id)) return true;
    }
    return false;
}

/// True when block `id` is in the `blocks` of any window.
fn drawnAnywhere(windows: []const Window, id: Id) bool {
    for (windows) |w| for (w.blocks) |b| if (std.mem.eql(u8, b.id, id)) return true;
    return false;
}

/// True when block `id` is a minimized block listed earlier in the view.
fn hiddenBefore(windows: []const Window, wi: usize, hi: usize, id: Id) bool {
    for (windows[0 .. wi + 1], 0..) |w, i| {
        const upto = if (i == wi) hi else w.hidden.len;
        for (w.hidden[0..upto]) |b| if (std.mem.eql(u8, b.id, id)) return true;
    }
    return false;
}

fn writeLayout(jw: *json.Stringify, layout: *const Layout) std.Io.Writer.Error!void {
    try jw.beginObject();
    switch (layout.*) {
        .block => |id| {
            try jw.objectField("block");
            try writeString(jw, id);
        },
        .split => |s| {
            try jw.objectField("dir");
            try jw.write(if (s.column) "column" else "row");
            try jw.objectField("ratio");
            try writeF32(jw, s.ratio);
            try jw.objectField("first");
            try writeLayout(jw, s.first);
            try jw.objectField("second");
            try writeLayout(jw, s.second);
        },
    }
    try jw.endObject();
}

fn writeOptString(jw: *json.Stringify, s: ?[]const u8) std.Io.Writer.Error!void {
    if (s) |x| try writeString(jw, x) else try jw.write(null);
}

/// Shortest decimal that round-trips the f32 (0.2, not 0.20000000298023224).
fn writeF32(jw: *json.Stringify, v: f32) std.Io.Writer.Error!void {
    try jw.print("{d}", .{if (std.math.isFinite(v)) v else 0});
}
