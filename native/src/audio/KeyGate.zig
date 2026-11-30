//! When the key sounds may be heard (#385). A pure decision with no state: the app keeps the
//! setting, watches the ringer mode and knows whether it is in front. The output stream is open
//! exactly while this says yes, and a key press asks it again before it plays.
const std = @import("std");

/// Android's `AudioManager.RINGER_MODE_NORMAL`. The other modes are 0 (silent) and 1 (vibrate).
pub const ringer_normal: i32 = 2;

/// What the app passes for the ringer mode before it has read it (`KeySoundNative.RINGER_UNKNOWN`):
/// no mode at all, so nothing sounds until the phone is known not to be silent.
pub const ringer_unknown: i32 = -1;

/// Whether a key sound may be heard: the app is in front (`foreground`), the Key sounds setting
/// is on (`enabled`), and the phone rings (`ringer_mode` is `AudioManager.RINGER_MODE_NORMAL`).
/// Never in silent or vibrate mode, nor with a mode not known yet.
pub fn audible(foreground: bool, enabled: bool, ringer_mode: i32) bool {
    return foreground and enabled and ringer_mode == ringer_normal;
}

test "KeyGate: sounds only in front, with the setting on, with the phone ringing" {
    const ringer_silent: i32 = 0;
    const ringer_vibrate: i32 = 1;

    try std.testing.expect(audible(true, true, ringer_normal));
    for ([_]bool{ false, true }) |foreground| {
        for ([_]bool{ false, true }) |enabled| {
            for ([_]i32{ ringer_silent, ringer_vibrate, ringer_normal, ringer_unknown, 3, std.math.minInt(i32) }) |mode| {
                const want = foreground and enabled and mode == 2;
                try std.testing.expectEqual(want, audible(foreground, enabled, mode));
            }
        }
    }
    // Each condition alone keeps it quiet.
    try std.testing.expect(!audible(false, true, ringer_normal));
    try std.testing.expect(!audible(true, false, ringer_normal));
    try std.testing.expect(!audible(true, true, ringer_silent));
    try std.testing.expect(!audible(true, true, ringer_vibrate));
    try std.testing.expect(!audible(true, true, ringer_unknown));
}
