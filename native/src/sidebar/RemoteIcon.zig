//! The icons a saved remote, and This Device at the top of the sidebar, can show (#318):
//! twelve original drawings on a 24 grid. The app keeps only the chosen id (`Remote.icon`
//! in the saved list, `Settings.deviceIcon`); these rules say which ids there are, in the
//! order the picker shows them, what each is called, what a saved value means and how
//! Rex for Mac's `RemoteHostIcon` names map onto the set. Pure, std only; Kotlin maps an
//! id to its drawable and nothing more.

const std = @import("std");

/// An icon, in picker order: four columns, three rows. The code (`@intFromEnum`) is what
/// crosses to Kotlin.
pub const Icon = enum(u8) {
    laptop,
    desktop,
    mini,
    tower,
    phone,
    tablet,
    server,
    storage,
    board,
    container,
    cloud,
    globe,

    /// The id the app stores and the drawable is named after (`ic_remote_<id>`).
    pub fn id(self: Icon) []const u8 {
        return @tagName(self);
    }

    /// The name the picker shows under the icon, and a screen reader says.
    pub fn label(self: Icon) []const u8 {
        return switch (self) {
            .laptop => "Laptop",
            .desktop => "Desktop",
            .mini => "Mini PC",
            .tower => "Tower",
            .phone => "Phone",
            .tablet => "Tablet",
            .server => "Server",
            .storage => "Storage",
            .board => "Board",
            .container => "Container",
            .cloud => "Cloud",
            .globe => "Globe",
        };
    }

    /// The icon of a code from Kotlin; an unknown code is null.
    pub fn fromCode(value: i32) ?Icon {
        if (value < 0 or value >= count) return null;
        return @enumFromInt(@as(u8, @intCast(value)));
    }

    pub fn code(self: Icon) i32 {
        return @intFromEnum(self);
    }
};

/// How many icons there are.
pub const count: i32 = @intCast(std.enums.values(Icon).len);

/// What a saved remote shows before the user picks one: today's laptop.
pub const remote_default: Icon = .laptop;
/// What This Device shows before the user picks one: today's phone.
pub const device_default: Icon = .phone;

/// The icon a saved value names, or `fallback` for an empty or unknown one (a value a
/// newer version saved, say). Ids are compared exactly: the app only ever stores them as
/// `Icon.id` gives them.
pub fn parseOr(value: []const u8, fallback: Icon) Icon {
    return std.meta.stringToEnum(Icon, value) orelse fallback;
}

/// A saved remote's icon: an empty or unknown value is the laptop.
pub fn parse(value: []const u8) Icon {
    return parseOr(value, remote_default);
}

/// This Device's icon: an empty or unknown value is the phone.
pub fn parseDevice(value: []const u8) Icon {
    return parseOr(value, device_default);
}

/// A cell of the picker's grid, from 0: the row, then the column.
pub const Place = struct { row: i32, column: i32 };

/// How many rows the picker's grid has with `columns` cells to a row: a last row that is
/// not full still counts. No columns is no rows.
pub fn gridRows(columns: i32) i32 {
    if (columns <= 0) return 0;
    // Rounded up without adding to `columns`, which may be any jint.
    return @divFloor(count - 1, columns) + 1;
}

/// How many columns the picker's grid has with `columns` cells to a row: no more than
/// there are icons. No columns is none. A screen reader is told this many.
pub fn gridColumns(columns: i32) i32 {
    if (columns <= 0) return 0;
    return @min(columns, count);
}

/// Where the icon at `index` of the picker's order sits in a grid of `columns` cells to a
/// row (#330): rows fill from the start, so a last row that is not full holds its cells
/// from the first column. A screen reader says this place. Null for no columns, or an
/// index outside the set.
pub fn gridPlace(index: i32, columns: i32) ?Place {
    if (columns <= 0 or index < 0 or index >= count) return null;
    return .{ .row = @divFloor(index, columns), .column = @mod(index, columns) };
}

/// Rex for Mac's `RemoteHostIcon` cases and the icon each becomes, for a future import of
/// its saved hosts. The other icons have no Rex for Mac counterpart.
const rex_names = [_]struct { name: []const u8, icon: Icon }{
    .{ .name = "macbook", .icon = .laptop },
    .{ .name = "desktopComputer", .icon = .desktop },
    .{ .name = "macMini", .icon = .mini },
    .{ .name = "macStudio", .icon = .tower },
    .{ .name = "serverRack", .icon = .server },
    .{ .name = "cloud", .icon = .cloud },
    .{ .name = "globe", .icon = .globe },
};

/// The icon of a Rex for Mac `RemoteHostIcon` name, or null for a name it does not have.
pub fn fromRex(name: []const u8) ?Icon {
    for (rex_names) |entry| if (std.mem.eql(u8, entry.name, name)) return entry.icon;
    return null;
}

/// The Rex for Mac `RemoteHostIcon` name of an icon, or null when Rex for Mac has none.
pub fn rexName(icon: Icon) ?[]const u8 {
    for (rex_names) |entry| if (entry.icon == icon) return entry.name;
    return null;
}

const testing = std.testing;

test "grid: four columns are three full rows, row by row" {
    try testing.expectEqual(@as(i32, 3), gridRows(4));
    try testing.expectEqual(@as(i32, 4), gridColumns(4));
    try testing.expectEqual(Place{ .row = 0, .column = 0 }, gridPlace(0, 4).?);
    try testing.expectEqual(Place{ .row = 0, .column = 3 }, gridPlace(3, 4).?);
    try testing.expectEqual(Place{ .row = 1, .column = 0 }, gridPlace(4, 4).?);
    try testing.expectEqual(Place{ .row = 1, .column = 2 }, gridPlace(6, 4).?);
    try testing.expectEqual(Place{ .row = 2, .column = 3 }, gridPlace(11, 4).?);
}

test "grid: three columns are four rows" {
    try testing.expectEqual(@as(i32, 4), gridRows(3));
    try testing.expectEqual(Place{ .row = 1, .column = 0 }, gridPlace(3, 3).?);
    try testing.expectEqual(Place{ .row = 3, .column = 2 }, gridPlace(11, 3).?);
}

test "grid: a last row that is not full still counts, its cells from the start" {
    try testing.expectEqual(@as(i32, 3), gridRows(5));
    try testing.expectEqual(Place{ .row = 2, .column = 0 }, gridPlace(10, 5).?);
    try testing.expectEqual(Place{ .row = 2, .column = 1 }, gridPlace(11, 5).?);
    try testing.expectEqual(@as(i32, 2), gridRows(7));
    try testing.expectEqual(Place{ .row = 1, .column = 4 }, gridPlace(11, 7).?);
}

test "grid: one column is a column of twelve; more columns than icons is one row" {
    try testing.expectEqual(@as(i32, count), gridRows(1));
    try testing.expectEqual(Place{ .row = 11, .column = 0 }, gridPlace(11, 1).?);
    try testing.expectEqual(@as(i32, 1), gridRows(20));
    try testing.expectEqual(@as(i32, count), gridColumns(20));
    try testing.expectEqual(@as(i32, 1), gridColumns(1));
    try testing.expectEqual(Place{ .row = 0, .column = 11 }, gridPlace(11, 20).?);
}

test "grid: the most columns a jint holds is one row, without overflow" {
    const most = std.math.maxInt(i32);
    try testing.expectEqual(@as(i32, 1), gridRows(most));
    try testing.expectEqual(@as(i32, count), gridColumns(most));
    try testing.expectEqual(Place{ .row = 0, .column = 11 }, gridPlace(11, most).?);
}

test "grid: no columns, or a place outside the set, is no place" {
    try testing.expectEqual(@as(i32, 0), gridRows(0));
    try testing.expectEqual(@as(i32, 0), gridRows(-2));
    try testing.expectEqual(@as(i32, 0), gridColumns(0));
    try testing.expectEqual(@as(i32, 0), gridColumns(-2));
    try testing.expectEqual(@as(?Place, null), gridPlace(0, 0));
    try testing.expectEqual(@as(?Place, null), gridPlace(-1, 4));
    try testing.expectEqual(@as(?Place, null), gridPlace(count, 4));
}

test "the picker order is the issue's: four Devices, then Servers, then Network" {
    const want = [_][]const u8{ "laptop", "desktop", "mini", "tower", "phone", "tablet", "server", "storage", "board", "container", "cloud", "globe" };
    try testing.expectEqual(@as(i32, want.len), count);
    for (want, 0..) |name, i| {
        const icon = Icon.fromCode(@intCast(i)).?;
        try testing.expectEqualStrings(name, icon.id());
        try testing.expectEqual(@as(i32, @intCast(i)), icon.code());
    }
}

test "labels are the ones the picker shows" {
    try testing.expectEqualStrings("Laptop", Icon.laptop.label());
    try testing.expectEqualStrings("Mini PC", Icon.mini.label());
    try testing.expectEqualStrings("Container", Icon.container.label());
    try testing.expectEqualStrings("Globe", Icon.globe.label());
}

test "a code outside the set is no icon" {
    try testing.expectEqual(@as(?Icon, null), Icon.fromCode(-1));
    try testing.expectEqual(@as(?Icon, null), Icon.fromCode(count));
    try testing.expectEqual(@as(?Icon, .globe), Icon.fromCode(count - 1));
}

test "parse: every id names itself" {
    for (std.enums.values(Icon)) |icon| {
        try testing.expectEqual(icon, parse(icon.id()));
        try testing.expectEqual(icon, parseDevice(icon.id()));
    }
}

test "parse: empty or unknown is the laptop for a remote, the phone for This Device" {
    try testing.expectEqual(Icon.laptop, parse(""));
    try testing.expectEqual(Icon.laptop, parse("toaster"));
    try testing.expectEqual(Icon.laptop, parse("Server"));
    try testing.expectEqual(Icon.laptop, parse(" server"));
    try testing.expectEqual(Icon.phone, parseDevice(""));
    try testing.expectEqual(Icon.phone, parseDevice("toaster"));
    try testing.expectEqual(Icon.server, parseOr("server", .globe));
    try testing.expectEqual(Icon.globe, parseOr("", .globe));
}

test "Rex for Mac's seven names map onto the set and back" {
    try testing.expectEqual(@as(?Icon, .laptop), fromRex("macbook"));
    try testing.expectEqual(@as(?Icon, .desktop), fromRex("desktopComputer"));
    try testing.expectEqual(@as(?Icon, .mini), fromRex("macMini"));
    try testing.expectEqual(@as(?Icon, .tower), fromRex("macStudio"));
    try testing.expectEqual(@as(?Icon, .server), fromRex("serverRack"));
    try testing.expectEqual(@as(?Icon, .cloud), fromRex("cloud"));
    try testing.expectEqual(@as(?Icon, .globe), fromRex("globe"));
    try testing.expectEqual(@as(?Icon, null), fromRex("macmini"));
    try testing.expectEqual(@as(?Icon, null), fromRex(""));
    for (rex_names) |entry| try testing.expectEqualStrings(entry.name, rexName(entry.icon).?);
    for ([_]Icon{ .phone, .tablet, .storage, .board, .container }) |icon| try testing.expectEqual(@as(?[]const u8, null), rexName(icon));
}
