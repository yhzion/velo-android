//! The JNI functions of io.github.yhzion.velo.RailNative that take no JNIEnv: the rail side rules
//! (input/RailSide.zig) and the strip's double tap (input/DoubleTap.zig). libvelocore.so exports
//! them through jni.zig, which imports this file; the shake's functions, which need the JNIEnv,
//! stay there.
//!
//! They are here, not in jni.zig, so that the host tests call them as the VM does, through the
//! exported functions themselves: tests.zig reaches this file, and jni.zig, which needs the
//! Android libraries, cannot be built on the host. So JNI's types are spelled as plain Zig ones
//! (`jint` and the rest below), and jni.zig checks at compile time that they are jni.h's.
//!
//! Positions and actions cross as the codes of rail.Position (left 0, right 1, dynamic 2) and
//! rail.Action (double tap rail 0, long press sidebar 1, shake 2); an unknown code is the default.
//! The sensor crosses as the code `shakeSensor` gave (0 none, 1 linear acceleration,
//! 2 accelerometer), or -1 (rail.Sensor.unknown_code) before the app has it.
const std = @import("std");
const rail = @import("input/RailSide.zig");
const tap = @import("input/DoubleTap.zig");

/// JNI's types as jni.h defines them (jni.zig checks them against `jni_c`).
pub const jint = i32;
pub const jlong = i64;
pub const jfloat = f32;
pub const jboolean = u8;
/// The `JNIEnv*` and `jclass` every JNI function takes: these read neither.
const Unused = ?*anyopaque;

const gpa = std.heap.c_allocator;

fn jbool(value: bool) jboolean {
    return @intFromBool(value);
}

/// The sensor code as the rules read it (`rail.Sensor.feels`).
fn feels(sensor: jint) bool {
    return rail.Sensor.fromCode(sensor).feels();
}

// ---- The rail side rules (input/RailSide.zig) ----

/// effectiveOnLeft(position: Int, savedOnLeft: Boolean): Boolean  Whether the rail is on the left.
export fn Java_io_github_yhzion_velo_RailNative_effectiveOnLeft(_: Unused, _: Unused, position: jint, saved_on_left: jboolean) callconv(.c) jboolean {
    return jbool(rail.effectiveOnLeft(rail.Position.fromCode(position), saved_on_left != 0));
}

/// flip(position: Int, onLeft: Boolean): Int  The settings that put the rail on the other side,
/// in one Int (rail.Flipped.pack): the position's code in bits 0-7, and bit 8 (0x100) set when
/// the side is the left.
export fn Java_io_github_yhzion_velo_RailNative_flip(_: Unused, _: Unused, position: jint, on_left: jboolean) callconv(.c) jint {
    return rail.flip(rail.Position.fromCode(position), on_left != 0).pack();
}

/// activeAction(position: Int, action: Int, shakeSensor: Int): Int  The code of the action that
/// moves the rail now, or -1 (rail.no_action) for none (a fixed position).
export fn Java_io_github_yhzion_velo_RailNative_activeAction(_: Unused, _: Unused, position: jint, action: jint, shake_sensor: jint) callconv(.c) jint {
    return rail.activeActionCode(rail.Position.fromCode(position), rail.Action.fromCode(action), feels(shake_sensor));
}

/// shownAction(action: Int, shakeSensor: Int): Int  The code of the action the setting's menu
/// button shows for the saved one.
export fn Java_io_github_yhzion_velo_RailNative_shownAction(_: Unused, _: Unused, action: jint, shake_sensor: jint) callconv(.c) jint {
    return @backingInt(rail.shownAction(rail.Action.fromCode(action), feels(shake_sensor)));
}

/// unselectable(action: Int, shakeSensor: Int): Int  The code of why the Switch action menu cannot
/// pick the action on this device (rail.Unselectable): 0 when it can, 1 for no motion sensor.
export fn Java_io_github_yhzion_velo_RailNative_unselectable(_: Unused, _: Unused, action: jint, shake_sensor: jint) callconv(.c) jint {
    return @backingInt(rail.unselectable(rail.Action.fromCode(action), feels(shake_sensor)));
}

/// savesPick(saved: Int, picked: Int, shakeSensor: Int): Boolean  Whether picking `picked` in the
/// Switch action menu saves it over the `saved` action (rail.savesPick).
export fn Java_io_github_yhzion_velo_RailNative_savesPick(_: Unused, _: Unused, saved: jint, picked: jint, shake_sensor: jint) callconv(.c) jboolean {
    return jbool(rail.savesPick(rail.Action.fromCode(saved), rail.Action.fromCode(picked), feels(shake_sensor)));
}

/// enter(from: Int, to: Int, savedOnLeft: Boolean): Boolean  The side to save as the user changes
/// the Rail position from `from` to `to` (rail.enter): true for the left.
export fn Java_io_github_yhzion_velo_RailNative_enter(_: Unused, _: Unused, from: jint, to: jint, saved_on_left: jboolean) callconv(.c) jboolean {
    return jbool(rail.enter(rail.Position.fromCode(from), rail.Position.fromCode(to), saved_on_left != 0));
}

// ---- The double tap on the rail's free strip (input/DoubleTap.zig) ----
//
// The detector's state lives here; Kotlin holds only its handle. Kind codes are tap.ChangeKind's
// (down 0, move 1, up 2) and the result is tap.resultCode's (none 0, double tap 1).

/// tapNew(): Long  A fresh detector's handle, or 0 when it cannot be made.
export fn Java_io_github_yhzion_velo_RailNative_tapNew(_: Unused, _: Unused) callconv(.c) jlong {
    const d = gpa.create(tap.Detector) catch return 0;
    d.* = .{};
    return @bitCast(@as(u64, @intFromPtr(d)));
}

/// tapStep(handle: Long, kind: Int, pointer: Long, x: Float, y: Float, tMs: Long, pressed: Int,
/// consumed: Boolean, doubleTapTimeoutMs: Long, doubleTapMinTimeMs: Long, doubleTapSlopPx: Float,
/// touchSlopPx: Float, longPressTimeoutMs: Long): Int
/// Feeds the detector one pointer's change as the platform reported it (tap.Detector.feed) and
/// gives the result's code. Handle 0 and an unknown kind give 0.
export fn Java_io_github_yhzion_velo_RailNative_tapStep(
    _: Unused,
    _: Unused,
    handle: jlong,
    kind: jint,
    pointer: jlong,
    x: jfloat,
    y: jfloat,
    t_ms: jlong,
    pressed: jint,
    consumed: jboolean,
    double_tap_timeout_ms: jlong,
    double_tap_min_time_ms: jlong,
    double_tap_slop_px: jfloat,
    touch_slop_px: jfloat,
    long_press_timeout_ms: jlong,
) callconv(.c) jint {
    const d = tapFrom(handle) orelse return 0;
    const change = tap.changeFromCode(kind, pointer, x, y, t_ms, pressed, consumed != 0) orelse return 0;
    return tap.resultCode(d.feed(.{
        .double_tap_timeout_ms = double_tap_timeout_ms,
        .double_tap_min_time_ms = double_tap_min_time_ms,
        .double_tap_slop_px = double_tap_slop_px,
        .touch_slop_px = touch_slop_px,
        .long_press_timeout_ms = long_press_timeout_ms,
    }, change));
}

/// tapFree(handle: Long)  Frees the detector; handle 0 is nothing to free.
export fn Java_io_github_yhzion_velo_RailNative_tapFree(_: Unused, _: Unused, handle: jlong) callconv(.c) void {
    const d = tapFrom(handle) orelse return;
    gpa.destroy(d);
}

fn tapFrom(handle: jlong) ?*tap.Detector {
    return @ptrFromInt(@as(usize, @intCast(@as(u64, @bitCast(handle)))));
}

// ---- Host tests: each function called as the VM calls it ----

const testing = std.testing;

const position_codes = [_]jint{ -1, 0, 1, 2, 3 };
const action_codes = [_]jint{ -1, 0, 1, 2, 3 };
const sensor_codes = [_]jint{ -2, -1, 0, 1, 2, 3 };
const jbools = [_]jboolean{ 0, 1 };

test "RailNative: effectiveOnLeft and flip read the position, then the side" {
    for (position_codes) |position| {
        for (jbools) |side| {
            const p = rail.Position.fromCode(position);
            try testing.expectEqual(jbool(rail.effectiveOnLeft(p, side != 0)), Java_io_github_yhzion_velo_RailNative_effectiveOnLeft(null, null, position, side));
            try testing.expectEqual(rail.flip(p, side != 0).pack(), Java_io_github_yhzion_velo_RailNative_flip(null, null, position, side));
        }
    }
    // Spelled out: Left is the left whatever the saved side, Dynamic keeps it.
    try testing.expectEqual(@as(jboolean, 1), Java_io_github_yhzion_velo_RailNative_effectiveOnLeft(null, null, 0, 0));
    try testing.expectEqual(@as(jboolean, 0), Java_io_github_yhzion_velo_RailNative_effectiveOnLeft(null, null, 2, 0));
    try testing.expectEqual(@as(jint, 0x102), Java_io_github_yhzion_velo_RailNative_flip(null, null, 2, 0));
    try testing.expectEqual(@as(jint, 0x000), Java_io_github_yhzion_velo_RailNative_flip(null, null, 1, 0));
}

test "RailNative: activeAction, shownAction and unselectable read the position, the action, then the sensor" {
    for (action_codes) |action| {
        for (sensor_codes) |sensor| {
            const a = rail.Action.fromCode(action);
            const felt = rail.Sensor.fromCode(sensor).feels();
            for (position_codes) |position| {
                try testing.expectEqual(rail.activeActionCode(rail.Position.fromCode(position), a, felt), Java_io_github_yhzion_velo_RailNative_activeAction(null, null, position, action, sensor));
            }
            try testing.expectEqual(@as(jint, @backingInt(rail.shownAction(a, felt))), Java_io_github_yhzion_velo_RailNative_shownAction(null, null, action, sensor));
            try testing.expectEqual(@as(jint, @backingInt(rail.unselectable(a, felt))), Java_io_github_yhzion_velo_RailNative_unselectable(null, null, action, sensor));
        }
    }
    // Spelled out: Dynamic with a saved shake, on a device without a sensor, one with, and one
    // not known yet, which counts as one.
    try testing.expectEqual(@as(jint, 0), Java_io_github_yhzion_velo_RailNative_activeAction(null, null, 2, 2, 0));
    try testing.expectEqual(@as(jint, 2), Java_io_github_yhzion_velo_RailNative_activeAction(null, null, 2, 2, 1));
    try testing.expectEqual(@as(jint, 2), Java_io_github_yhzion_velo_RailNative_activeAction(null, null, 2, 2, rail.Sensor.unknown_code));
    try testing.expectEqual(rail.no_action, Java_io_github_yhzion_velo_RailNative_activeAction(null, null, 1, 2, 1));
    try testing.expectEqual(@as(jint, 0), Java_io_github_yhzion_velo_RailNative_shownAction(null, null, 2, 0));
    try testing.expectEqual(@as(jint, 2), Java_io_github_yhzion_velo_RailNative_shownAction(null, null, 2, rail.Sensor.unknown_code));
    try testing.expectEqual(@as(jint, 1), Java_io_github_yhzion_velo_RailNative_unselectable(null, null, 2, 0));
    try testing.expectEqual(@as(jint, 0), Java_io_github_yhzion_velo_RailNative_unselectable(null, null, 2, rail.Sensor.unknown_code));
    try testing.expectEqual(@as(jint, 0), Java_io_github_yhzion_velo_RailNative_unselectable(null, null, 0, 0));
}

test "RailNative: savesPick reads the saved action, the picked one, then the sensor" {
    for (action_codes) |saved| {
        for (action_codes) |picked| {
            for (sensor_codes) |sensor| {
                const want = rail.savesPick(rail.Action.fromCode(saved), rail.Action.fromCode(picked), rail.Sensor.fromCode(sensor).feels());
                try testing.expectEqual(jbool(want), Java_io_github_yhzion_velo_RailNative_savesPick(null, null, saved, picked, sensor));
            }
        }
    }
    // Spelled out: without a sensor a saved shake shows as the double tap, so picking the
    // double tap saves nothing; picking the long press does. Swapped, the first would save.
    try testing.expectEqual(@as(jboolean, 0), Java_io_github_yhzion_velo_RailNative_savesPick(null, null, 2, 0, 0));
    try testing.expectEqual(@as(jboolean, 1), Java_io_github_yhzion_velo_RailNative_savesPick(null, null, 2, 1, 0));
    try testing.expectEqual(@as(jboolean, 1), Java_io_github_yhzion_velo_RailNative_savesPick(null, null, 0, 2, 1));
}

test "RailNative: enter reads the position left, the one entered, then the saved side" {
    for (position_codes) |from| {
        for (position_codes) |to| {
            for (jbools) |side| {
                const want = rail.enter(rail.Position.fromCode(from), rail.Position.fromCode(to), side != 0);
                try testing.expectEqual(jbool(want), Java_io_github_yhzion_velo_RailNative_enter(null, null, from, to, side));
            }
        }
    }
    // Spelled out: Left to Dynamic saves the left; Dynamic to Left keeps the right saved.
    try testing.expectEqual(@as(jboolean, 1), Java_io_github_yhzion_velo_RailNative_enter(null, null, 0, 2, 0));
    try testing.expectEqual(@as(jboolean, 0), Java_io_github_yhzion_velo_RailNative_enter(null, null, 2, 0, 0));
}

/// The thresholds as tapStep takes them, in its order.
const Thresholds = struct {
    timeout: jlong = 300,
    min: jlong = 40,
    slop: jfloat = 100,
    touch: jfloat = 8,
    long: jlong = 400,
};

/// One pointer's change as Kotlin sends it.
const Sent = struct { kind: jint, y: jfloat, t: jlong, pressed: jint, consumed: bool = false };

/// Feeds [sent], all of pointer 5 at x 20, to a fresh detector through tapStep under [th], and
/// gives whether a change completed a double tap.
fn tapsThrough(th: Thresholds, sent: []const Sent) !bool {
    const handle = Java_io_github_yhzion_velo_RailNative_tapNew(null, null);
    try testing.expect(handle != 0);
    defer Java_io_github_yhzion_velo_RailNative_tapFree(null, null, handle);
    var doubled = false;
    for (sent) |s| {
        const r = Java_io_github_yhzion_velo_RailNative_tapStep(null, null, handle, s.kind, 5, 20, s.y, s.t, s.pressed, jbool(s.consumed), th.timeout, th.min, th.slop, th.touch, th.long);
        if (r == 1) doubled = true;
    }
    return doubled;
}

/// Two taps of one finger at y 100 (the second at [second_y]); the first held [hold] ms and moved
/// to y 100 + [moved], the second pressed [gap] ms after the first lifted.
fn twoTaps(hold: jlong, moved: jfloat, gap: jlong, second_y: jfloat) [5]Sent {
    const up1 = hold;
    const down2 = up1 + gap;
    return .{
        .{ .kind = 0, .y = 100, .t = 0, .pressed = 1 },
        .{ .kind = 1, .y = 100 + moved, .t = @divTrunc(hold, 2), .pressed = 1 },
        .{ .kind = 2, .y = 100 + moved, .t = up1, .pressed = 0 },
        .{ .kind = 0, .y = second_y, .t = down2, .pressed = 1 },
        .{ .kind = 2, .y = second_y, .t = down2 + 50, .pressed = 0 },
    };
}

test "RailNative: tapStep reads each threshold from its own place" {
    // Each pair of taps sits on one threshold's edge with room on the others: it is a double
    // tap with the thresholds as given, and none with only that threshold a unit tighter. With
    // two thresholds of one type swapped (the five are all different), one of these fails.
    const base: Thresholds = .{};
    const edges = [_]struct { taps: [5]Sent, tighter: Thresholds }{
        // The second press exactly the double-tap timeout after the first lift.
        .{ .taps = twoTaps(50, 0, 300, 100), .tighter = .{ .timeout = 299 } },
        // Exactly the double-tap minimum time after it.
        .{ .taps = twoTaps(50, 0, 40, 100), .tighter = .{ .min = 41 } },
        // Exactly the double-tap slop from the first press.
        .{ .taps = twoTaps(50, 0, 100, 200), .tighter = .{ .slop = 99 } },
        // The first tap moved exactly the touch slop.
        .{ .taps = twoTaps(50, 8, 100, 100), .tighter = .{ .touch = 7 } },
        // The first tap held a unit under the long-press timeout.
        .{ .taps = twoTaps(399, 0, 100, 100), .tighter = .{ .long = 399 } },
    };
    for (edges) |edge| {
        try testing.expect(try tapsThrough(base, &edge.taps));
        try testing.expect(!try tapsThrough(edge.tighter, &edge.taps));
    }
}

test "RailNative: tapStep reads the kind, the pointer, the time, the pressed count and the take" {
    const taps = twoTaps(50, 0, 100, 100);
    try testing.expect(try tapsThrough(.{}, &taps));
    // The second press while another finger is down is another finger joined.
    var joined = taps;
    joined[3].pressed = 2;
    try testing.expect(!try tapsThrough(.{}, &joined));
    // The second lift taken by a handler before the strip is a cancel.
    var taken = taps;
    taken[4].consumed = true;
    try testing.expect(!try tapsThrough(.{}, &taken));
    // A lift as a move: the tap never ends.
    var moved = taps;
    moved[4].kind = 1;
    try testing.expect(!try tapsThrough(.{}, &moved));
}

test "RailNative: tapStep follows the pointer it is given" {
    const handle = Java_io_github_yhzion_velo_RailNative_tapNew(null, null);
    defer Java_io_github_yhzion_velo_RailNative_tapFree(null, null, handle);
    const step = Java_io_github_yhzion_velo_RailNative_tapStep;
    // Pointer 7 presses; pointer 8's lift is not its own, and pointer 7's ends the first tap.
    try testing.expectEqual(@as(jint, 0), step(null, null, handle, 0, 7, 20, 100, 0, 1, 0, 300, 40, 100, 8, 400));
    try testing.expectEqual(@as(jint, 0), step(null, null, handle, 2, 8, 20, 100, 30, 0, 0, 300, 40, 100, 8, 400));
    try testing.expectEqual(@as(jint, 0), step(null, null, handle, 2, 7, 20, 100, 50, 0, 0, 300, 40, 100, 8, 400));
    try testing.expectEqual(@as(jint, 0), step(null, null, handle, 0, 7, 20, 100, 150, 1, 0, 300, 40, 100, 8, 400));
    // Another pointer's lift ends nothing, and the followed one's ends the double tap.
    try testing.expectEqual(@as(jint, 0), step(null, null, handle, 2, 8, 20, 100, 170, 0, 0, 300, 40, 100, 8, 400));
    try testing.expectEqual(@as(jint, 1), step(null, null, handle, 2, 7, 20, 100, 200, 0, 0, 300, 40, 100, 8, 400));
}

test "RailNative: handle 0 and an unknown kind give 0, and handle 0 frees nothing" {
    try testing.expectEqual(@as(jint, 0), Java_io_github_yhzion_velo_RailNative_tapStep(null, null, 0, 0, 1, 20, 100, 0, 1, 0, 300, 40, 100, 8, 400));
    Java_io_github_yhzion_velo_RailNative_tapFree(null, null, 0);
    const handle = Java_io_github_yhzion_velo_RailNative_tapNew(null, null);
    defer Java_io_github_yhzion_velo_RailNative_tapFree(null, null, handle);
    try testing.expect(handle != 0);
    for ([_]jint{ 3, 4, -1 }) |kind| {
        try testing.expectEqual(@as(jint, 0), Java_io_github_yhzion_velo_RailNative_tapStep(null, null, handle, kind, 1, 20, 100, 0, 1, 0, 300, 40, 100, 8, 400));
    }
}
