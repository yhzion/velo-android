//! The rail side rules: which side of the screen the workspace rail is on, what moving it
//! to the other side does, and which action moves it. See docs/native-core.md, "Input".
//! Pure decisions, no I/O and no state: the app keeps the settings (Appearance →
//! Interface → Rail position) and asks what they mean here.
//!
//! The user picks a position. Left and Right fix the rail on that side. Dynamic keeps the
//! side it was last moved to (`on_left`, saved by the app across restarts), and a switch
//! action moves it: a double tap on the rail, a long press on the sidebar button, or a
//! shake. A shake needs a motion sensor; on a device without one it is never the action,
//! and the action the user saved stays saved for a device that has one.
//!
//! The values cross JNI as the integer codes of these enums (`Position`, `Action`); an
//! unknown code is the default (`fromCode`), as an unknown saved string is in the app. What
//! the app knows of the sensor crosses as the sensor's code, or as "not known yet" (`Sensor`).

/// Where the user put the rail. Its code is what crosses JNI.
pub const Position = enum(u8) {
    left = 0,
    right = 1,
    dynamic = 2,

    /// The position a code stands for; an unknown one is `right`, the default.
    pub fn fromCode(code: i32) Position {
        return switch (code) {
            0 => .left,
            2 => .dynamic,
            else => .right,
        };
    }
};

/// What moves the rail to the other side in `dynamic`. Its code is what crosses JNI.
pub const Action = enum(u8) {
    double_tap_rail = 0,
    long_press_sidebar = 1,
    shake = 2,

    /// The action a code stands for; an unknown one is `double_tap_rail`, the default.
    pub fn fromCode(code: i32) Action {
        return switch (code) {
            1 => .long_press_sidebar,
            2 => .shake,
            else => .double_tap_rail,
        };
    }
};

/// Why an action cannot be picked on this device, or `none` when it can (`unselectable`). Its
/// code is what crosses JNI.
pub const Unselectable = enum(u8) {
    /// It can be picked.
    none = 0,
    /// A shake, on a device without a motion sensor to feel it.
    no_motion_sensor = 1,
};

/// What the app knows of the motion sensor a shake is felt with. It crosses JNI as the code
/// `RailNative.shakeSensor` gave (sys/shake.zig's `Kind`: 0 none, 1 linear acceleration,
/// 2 accelerometer), or as `unknown_code` while that answer has not come: the app asks for it
/// on a thread of its own as it starts, so that no cold start waits on the sensor service.
pub const Sensor = enum {
    /// The answer has not come yet.
    unknown,
    /// The device has no motion sensor to feel a shake with.
    none,
    /// The device has one.
    present,

    /// The code the app sends while the answer has not come.
    pub const unknown_code: i32 = -1;

    /// The sensor a code stands for: 0 is none, a negative code is not known yet, and any
    /// other code is a sensor (a kind newer than this core's too).
    pub fn fromCode(code: i32) Sensor {
        if (code == 0) return .none;
        return if (code < 0) .unknown else .present;
    }

    /// Whether the rules below count the device as able to feel a shake (their
    /// `shake_available`): unless it is known to have no sensor. A sensor not known yet
    /// counts as one, so while the answer is on its way a saved Shake is shown, can be picked
    /// and moves the rail as saved, and on a device that has a sensor (most do) the answer
    /// changes nothing on screen. Counted as none instead, the Switch action row would show
    /// a saved Shake as the double tap and then turn back to Shake.
    pub fn feels(self: Sensor) bool {
        return self != .none;
    }
};

/// The settings after the rail moved to the other side (`flip`).
pub const Flipped = struct {
    position: Position,
    on_left: bool,

    /// The bits of a packed flip that hold the position's code (`pack`).
    pub const position_mask: i32 = 0xFF;
    /// The bit of a packed flip that is set when the side is the left (`pack`).
    pub const left_bit: i32 = 0x100;

    /// These settings in one integer, as they cross JNI: the position's code in bits 0-7
    /// (`position_mask`), and `left_bit` set when the side is the left.
    pub fn pack(self: Flipped) i32 {
        return @as(i32, @backingInt(self.position)) | (if (self.on_left) left_bit else 0);
    }

    /// The settings a packed integer stands for (`pack`); an unknown position code is the
    /// default, as in `Position.fromCode`, and the bits above `left_bit` are not read.
    pub fn unpack(packed_value: i32) Flipped {
        return .{ .position = Position.fromCode(packed_value & position_mask), .on_left = packed_value & left_bit != 0 };
    }
};

/// The code `activeActionCode` gives when no action moves the rail (a fixed position). It is
/// no action's code.
pub const no_action: i32 = -1;

/// Whether the rail is on the left: `left` and `right` say so, `dynamic` keeps the side
/// it was last moved to.
pub fn effectiveOnLeft(position: Position, saved_on_left: bool) bool {
    return switch (position) {
        .left => true,
        .right => false,
        .dynamic => saved_on_left,
    };
}

/// The settings that put the rail on the other side. In `dynamic` only the side changes,
/// so the user stays in `dynamic`. A fixed position becomes the other fixed one and does not
/// erase the saved side; going back to `dynamic` saves the side the rail is on then (`enter`).
/// The command palette and the switch actions both move the rail this way.
pub fn flip(position: Position, on_left: bool) Flipped {
    return switch (position) {
        .dynamic => .{ .position = .dynamic, .on_left = !on_left },
        .left => .{ .position = .right, .on_left = on_left },
        .right => .{ .position = .left, .on_left = on_left },
    };
}

/// The action that moves the rail now: none unless the position is `dynamic`; the saved
/// one otherwise, but `double_tap_rail` for a shake without a motion sensor.
pub fn activeAction(position: Position, action: Action, shake_available: bool) ?Action {
    if (position != .dynamic) return null;
    return shownAction(action, shake_available);
}

/// `activeAction` as it crosses JNI: the action's code, or `no_action` when none moves the rail.
pub fn activeActionCode(position: Position, action: Action, shake_available: bool) i32 {
    const active = activeAction(position, action, shake_available) orelse return no_action;
    return @backingInt(active);
}

/// The action the setting's menu button shows for the saved one: a shake without a
/// motion sensor shows as `double_tap_rail`, the default. The saved value is not changed.
pub fn shownAction(action: Action, shake_available: bool) Action {
    if (action == .shake and !shake_available) return .double_tap_rail;
    return action;
}

/// Why the Switch action menu cannot pick [action] on this device, or `none` when it can: a
/// shake needs a motion sensor. An action that cannot be picked is the one `shownAction` shows
/// as another, so the menu never shows a saved action it lets the user pick away from silently.
pub fn unselectable(action: Action, shake_available: bool) Unselectable {
    if (action == .shake and !shake_available) return .no_motion_sensor;
    return .none;
}

/// Whether the Switch action menu can pick [action] on this device (`unselectable`).
pub fn selectable(action: Action, shake_available: bool) bool {
    return unselectable(action, shake_available) == .none;
}

/// Whether picking [picked] in the Switch action menu saves it over the [saved] action: only
/// an action the menu can pick (`selectable`) that is not the one its button shows for the
/// saved one (`shownAction`). So picking what the button shows saves nothing, and a saved
/// Shake that a device without a sensor shows as the double tap stays saved when the double
/// tap is picked, for the next device that has one.
pub fn savesPick(saved: Action, picked: Action, shake_available: bool) bool {
    return selectable(picked, shake_available) and picked != shownAction(saved, shake_available);
}

/// The side to save as the user changes the Rail position from [from] to [to], with
/// [saved_on_left] the side saved now. Entering `dynamic` from a fixed position saves the side
/// the rail is on then, so it stays where the user saw it and only a switch action moves it.
/// Any other change keeps the saved side: a fixed position does not erase it, as `flip` does
/// not, and going back to `dynamic` replaces it with the side the rail is on then.
pub fn enter(from: Position, to: Position, saved_on_left: bool) bool {
    if (to == .dynamic and from != .dynamic) return effectiveOnLeft(from, saved_on_left);
    return saved_on_left;
}

const testing = @import("std").testing;

const all_positions = [_]Position{ .left, .right, .dynamic };
const all_actions = [_]Action{ .double_tap_rail, .long_press_sidebar, .shake };

test "RailSide: the codes are the ones the app saves and sends" {
    try testing.expectEqual(@as(u8, 0), @backingInt(Position.left));
    try testing.expectEqual(@as(u8, 1), @backingInt(Position.right));
    try testing.expectEqual(@as(u8, 2), @backingInt(Position.dynamic));
    try testing.expectEqual(@as(u8, 0), @backingInt(Action.double_tap_rail));
    try testing.expectEqual(@as(u8, 1), @backingInt(Action.long_press_sidebar));
    try testing.expectEqual(@as(u8, 2), @backingInt(Action.shake));
}

test "RailSide: a code reads back, and an unknown one is the default" {
    for (all_positions) |position| try testing.expectEqual(position, Position.fromCode(@backingInt(position)));
    for (all_actions) |action| try testing.expectEqual(action, Action.fromCode(@backingInt(action)));
    for ([_]i32{ -1, 3, 255, 1 << 20 }) |code| {
        try testing.expectEqual(Position.right, Position.fromCode(code));
        try testing.expectEqual(Action.double_tap_rail, Action.fromCode(code));
    }
}

test "RailSide: a fixed position says the side, and dynamic keeps the saved one" {
    for ([_]bool{ false, true }) |saved| {
        try testing.expect(effectiveOnLeft(.left, saved));
        try testing.expect(!effectiveOnLeft(.right, saved));
        try testing.expectEqual(saved, effectiveOnLeft(.dynamic, saved));
    }
}

test "RailSide: flipping dynamic changes only the side" {
    try testing.expectEqual(Flipped{ .position = .dynamic, .on_left = true }, flip(.dynamic, false));
    try testing.expectEqual(Flipped{ .position = .dynamic, .on_left = false }, flip(.dynamic, true));
}

test "RailSide: flipping a fixed position takes the other one and keeps dynamic's side" {
    for ([_]bool{ false, true }) |saved| {
        try testing.expectEqual(Flipped{ .position = .right, .on_left = saved }, flip(.left, saved));
        try testing.expectEqual(Flipped{ .position = .left, .on_left = saved }, flip(.right, saved));
    }
}

test "RailSide: a flip always puts the rail on the other side" {
    for (all_positions) |position| {
        for ([_]bool{ false, true }) |saved| {
            const after = flip(position, saved);
            try testing.expectEqual(!effectiveOnLeft(position, saved), effectiveOnLeft(after.position, after.on_left));
        }
    }
}

test "RailSide: no action moves a fixed rail" {
    for (all_actions) |action| {
        for ([_]bool{ false, true }) |sensor| {
            try testing.expectEqual(@as(?Action, null), activeAction(.left, action, sensor));
            try testing.expectEqual(@as(?Action, null), activeAction(.right, action, sensor));
        }
    }
}

test "RailSide: in dynamic the saved action moves the rail, and a shake only with a sensor" {
    for ([_]bool{ false, true }) |sensor| {
        try testing.expectEqual(@as(?Action, .double_tap_rail), activeAction(.dynamic, .double_tap_rail, sensor));
        try testing.expectEqual(@as(?Action, .long_press_sidebar), activeAction(.dynamic, .long_press_sidebar, sensor));
    }
    try testing.expectEqual(@as(?Action, .shake), activeAction(.dynamic, .shake, true));
    try testing.expectEqual(@as(?Action, .double_tap_rail), activeAction(.dynamic, .shake, false));
}

test "RailSide: the menu shows a shake without a sensor as the double tap" {
    for ([_]bool{ false, true }) |sensor| {
        try testing.expectEqual(Action.double_tap_rail, shownAction(.double_tap_rail, sensor));
        try testing.expectEqual(Action.long_press_sidebar, shownAction(.long_press_sidebar, sensor));
    }
    try testing.expectEqual(Action.shake, shownAction(.shake, true));
    try testing.expectEqual(Action.double_tap_rail, shownAction(.shake, false));
}

test "RailSide: a packed flip holds the position's code and the left bit" {
    try testing.expectEqual(@as(i32, 0), (Flipped{ .position = .left, .on_left = false }).pack());
    try testing.expectEqual(@as(i32, 0x100), (Flipped{ .position = .left, .on_left = true }).pack());
    try testing.expectEqual(@as(i32, 1), (Flipped{ .position = .right, .on_left = false }).pack());
    try testing.expectEqual(@as(i32, 0x102), (Flipped{ .position = .dynamic, .on_left = true }).pack());
    // No position's code reaches the left bit.
    for (all_positions) |position| try testing.expectEqual(@as(i32, 0), @as(i32, @backingInt(position)) & ~Flipped.position_mask);
    try testing.expectEqual(@as(i32, 0), Flipped.position_mask & Flipped.left_bit);
}

test "RailSide: a packed flip unpacks to the same settings" {
    for (all_positions) |position| {
        for ([_]bool{ false, true }) |on_left| {
            const settings = Flipped{ .position = position, .on_left = on_left };
            try testing.expectEqual(settings, Flipped.unpack(settings.pack()));
            const after = flip(position, on_left);
            try testing.expectEqual(after, Flipped.unpack(after.pack()));
        }
    }
}

test "RailSide: an unknown packed position unpacks to the default" {
    try testing.expectEqual(Flipped{ .position = .right, .on_left = false }, Flipped.unpack(3));
    try testing.expectEqual(Flipped{ .position = .right, .on_left = true }, Flipped.unpack(0x1FF));
    try testing.expectEqual(Flipped{ .position = .left, .on_left = true }, Flipped.unpack(0x300));
}

test "RailSide: no action is -1 and no action's code, and a fixed rail gives it" {
    try testing.expectEqual(@as(i32, -1), no_action);
    for (all_actions) |action| try testing.expect(@as(i32, @backingInt(action)) != no_action);
    for (all_actions) |action| {
        for ([_]bool{ false, true }) |sensor| {
            try testing.expectEqual(no_action, activeActionCode(.left, action, sensor));
            try testing.expectEqual(no_action, activeActionCode(.right, action, sensor));
            const active = activeAction(.dynamic, action, sensor).?;
            try testing.expectEqual(@as(i32, @backingInt(active)), activeActionCode(.dynamic, action, sensor));
        }
    }
}

test "RailSide: the reasons' codes are the ones the app reads" {
    try testing.expectEqual(@as(u8, 0), @backingInt(Unselectable.none));
    try testing.expectEqual(@as(u8, 1), @backingInt(Unselectable.no_motion_sensor));
}

test "RailSide: only a shake without a sensor cannot be picked, for the missing sensor" {
    for ([_]bool{ false, true }) |sensor| {
        try testing.expectEqual(Unselectable.none, unselectable(.double_tap_rail, sensor));
        try testing.expectEqual(Unselectable.none, unselectable(.long_press_sidebar, sensor));
    }
    try testing.expectEqual(Unselectable.none, unselectable(.shake, true));
    try testing.expectEqual(Unselectable.no_motion_sensor, unselectable(.shake, false));
}

test "RailSide: an action can be picked exactly when the menu shows it as itself" {
    for (all_actions) |action| {
        for ([_]bool{ false, true }) |sensor| {
            try testing.expectEqual(shownAction(action, sensor) == action, selectable(action, sensor));
        }
    }
}

const all_sensors = [_]Sensor{ .unknown, .none, .present };

test "RailSide: a sensor's code reads as none, not known yet, or a sensor" {
    try testing.expectEqual(@as(i32, -1), Sensor.unknown_code);
    try testing.expectEqual(Sensor.unknown, Sensor.fromCode(Sensor.unknown_code));
    try testing.expectEqual(Sensor.none, Sensor.fromCode(0));
    // sys/shake.zig's kinds: linear acceleration 1, accelerometer 2; and one newer than this core.
    for ([_]i32{ 1, 2, 3, 1 << 20 }) |code| try testing.expectEqual(Sensor.present, Sensor.fromCode(code));
    for ([_]i32{ -2, -1 << 20 }) |code| try testing.expectEqual(Sensor.unknown, Sensor.fromCode(code));
}

test "RailSide: a sensor not known yet counts as one, so a saved shake stays as saved" {
    try testing.expect(Sensor.unknown.feels());
    try testing.expect(Sensor.present.feels());
    try testing.expect(!Sensor.none.feels());
    // While the answer is on its way, the rules give what they give with a sensor: nothing
    // on screen changes when it comes on a device that has one.
    for (all_actions) |action| {
        const unknown = Sensor.unknown.feels();
        try testing.expectEqual(shownAction(action, true), shownAction(action, unknown));
        try testing.expectEqual(unselectable(action, true), unselectable(action, unknown));
        for (all_positions) |position| try testing.expectEqual(activeAction(position, action, true), activeAction(position, action, unknown));
    }
    try testing.expectEqual(Unselectable.none, unselectable(.shake, Sensor.unknown.feels()));
}

test "RailSide: picking what the button shows saves nothing, and another action is saved" {
    for (all_actions) |saved| {
        for (all_actions) |picked| {
            try testing.expectEqual(picked != saved, savesPick(saved, picked, true));
        }
    }
}

test "RailSide: without a sensor a saved shake stays saved when the double tap it shows as is picked" {
    try testing.expect(!savesPick(.shake, .double_tap_rail, false));
    try testing.expect(savesPick(.shake, .long_press_sidebar, false));
    // A shake cannot be picked there, so it is never saved over another action.
    for (all_actions) |saved| try testing.expect(!savesPick(saved, .shake, false));
    try testing.expect(savesPick(.double_tap_rail, .long_press_sidebar, false));
    try testing.expect(savesPick(.long_press_sidebar, .double_tap_rail, false));
}

test "RailSide: a pick is saved exactly when it can be picked and the button shows another" {
    for (all_actions) |saved| {
        for (all_actions) |picked| {
            for (all_sensors) |sensor| {
                const felt = sensor.feels();
                try testing.expectEqual(selectable(picked, felt) and shownAction(saved, felt) != picked, savesPick(saved, picked, felt));
            }
        }
    }
}

test "RailSide: entering dynamic from a fixed position saves the side the rail is on" {
    for ([_]bool{ false, true }) |saved| {
        try testing.expect(enter(.left, .dynamic, saved));
        try testing.expect(!enter(.right, .dynamic, saved));
    }
}

test "RailSide: leaving dynamic, or any other change, keeps the saved side" {
    for ([_]bool{ false, true }) |saved| {
        try testing.expectEqual(saved, enter(.dynamic, .left, saved));
        try testing.expectEqual(saved, enter(.dynamic, .right, saved));
        try testing.expectEqual(saved, enter(.dynamic, .dynamic, saved));
        try testing.expectEqual(saved, enter(.left, .right, saved));
        try testing.expectEqual(saved, enter(.right, .left, saved));
        try testing.expectEqual(saved, enter(.left, .left, saved));
        try testing.expectEqual(saved, enter(.right, .right, saved));
    }
}

test "RailSide: after entering dynamic the rail is on the side it was on" {
    for (all_positions) |from| {
        for ([_]bool{ false, true }) |saved| {
            const on_left = enter(from, .dynamic, saved);
            try testing.expectEqual(effectiveOnLeft(from, saved), effectiveOnLeft(.dynamic, on_left));
        }
    }
}

test "RailSide: Left, then Dynamic, then Right and back to Dynamic keeps the rail where it was seen" {
    var position: Position = .left;
    var on_left = false;
    for ([_]Position{ .dynamic, .right, .dynamic, .left, .dynamic }) |to| {
        const before = effectiveOnLeft(position, on_left);
        on_left = enter(position, to, on_left);
        if (to == .dynamic) try testing.expectEqual(before, effectiveOnLeft(to, on_left));
        position = to;
    }
    // Last seen on the left (Left), so Dynamic keeps it there.
    try testing.expect(effectiveOnLeft(position, on_left));
}
