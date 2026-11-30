//! When the key sounds may be heard (#385). Pure decisions with no state: the app keeps the
//! setting, watches the ringer mode, and knows whether it is in front and whether a key bar is
//! on screen. The output stream is open exactly while `audible` says yes, and a key press asks
//! it again before it plays. The stream's thread asks `judge` whether the output it got is fast
//! enough to play on.
const std = @import("std");

/// Android's `AudioManager.RINGER_MODE_NORMAL`. The other modes are 0 (silent) and 1 (vibrate).
pub const ringer_normal: i32 = 2;

/// What the app passes for the ringer mode before it has read it (`KeySoundNative.RINGER_UNKNOWN`):
/// no mode at all, so nothing sounds until the phone is known not to be silent.
pub const ringer_unknown: i32 = -1;

/// Whether a key sound may be heard, and so whether the stream is open: the app is in front
/// (`foreground`), the Key sounds setting is on (`enabled`), the phone rings (`ringer_mode` is
/// `AudioManager.RINGER_MODE_NORMAL`), and there is something to play it for: a key bar on
/// screen (`bar_shown`) or a sound being tried in the settings (`previewing`). Never in silent or
/// vibrate mode, nor with a mode not known yet. With no bar and no preview the stream is
/// closed: it would write silence, and keep the audio hardware awake, for nothing.
pub fn audible(foreground: bool, enabled: bool, ringer_mode: i32, bar_shown: bool, previewing: bool) bool {
    return foreground and enabled and ringer_mode == ringer_normal and (bar_shown or previewing);
}

/// `audible`, for a phone being measured (#386): while `silent` (the player writes nothing but
/// silence, `KeyPlayer.setSilent`), the stream is also wanted in front with a key bar on screen or
/// a sound being tried, whatever the setting and the ringer say, so that a phone that must make
/// no sound can be measured for when its sounds would be heard. The caller passes the player's
/// own flag: nothing opens the stream past the setting or the ringer unless every frame it writes
/// is silence.
pub fn streamWanted(silent: bool, foreground: bool, enabled: bool, ringer_mode: i32, bar_shown: bool, previewing: bool) bool {
    return audible(foreground, enabled, ringer_mode, bar_shown, previewing) or (silent and foreground and (bar_shown or previewing));
}

/// When the key sounds' stream writes silence for a phone being measured (#386,
/// `KeyStream.measure`). A stream is never made audible while it is open: one opened while the
/// phone is measured, or for a request made then, or open at any moment while it is, writes
/// nothing but silence until it is shut. Measuring may end before the stream that served it has
/// closed (the close is only asked for), and the phone it ran on may be one that must make no
/// sound. A request made once measuring is over has the stream that wrote silence shut, and a
/// fresh one opened for it.
pub const Silence = struct {
    /// The last `measure`: whether the phone is measured.
    asked: bool = false,
    /// The stream last asked for (`want`) was asked for while the phone was measured, or was
    /// still wanted when measuring began.
    for_request: bool = false,
    /// The open stream writes silence until it is shut. Only the stream's thread changes it.
    stream: bool = false,

    /// Measuring begins (`on`) or ends; `wanted`: a stream is asked for now.
    pub fn measure(self: *Silence, on: bool, wanted: bool) void {
        self.asked = on;
        if (on and wanted) self.for_request = true;
    }

    /// A stream is asked for (`value`), or none.
    pub fn want(self: *Silence, value: bool) void {
        self.for_request = value and self.asked;
    }

    /// Whether a stream opened now writes silence.
    pub fn opensSilent(self: Silence) bool {
        return self.asked or self.for_request;
    }

    /// Whether the open stream (`open`) is to be shut before what is asked for now can be heard:
    /// it writes silence, and nothing measured asks for it any more.
    pub fn shuts(self: Silence, open: bool) bool {
        return open and self.stream and !self.opensSilent();
    }

    /// The stream was shut: the next is judged afresh.
    pub fn shut(self: *Silence) void {
        self.stream = false;
    }

    /// After the stream's thread has opened or shut what is wanted (`open`: a stream is open).
    pub fn settle(self: *Silence, open: bool) void {
        self.stream = open and (self.stream or self.opensSilent());
    }

    /// Whether every frame written now is silence.
    pub fn writesSilence(self: Silence) bool {
        return self.asked or self.stream;
    }
};

/// How long after a sound was tried in the settings the stream stays open with no key bar on
/// screen, in ms. derived: the longest voice is 90 ms and a tried lift follows its press by a
/// tenth of a second; two seconds let the next try, a moment later, find the stream open
/// instead of waiting for one to open.
pub const preview_linger_ms: u32 = 2_000;

/// The output delay above which key sounds pause, in µs (#385: 50 ms). A sound that late no
/// longer belongs to the press that made it: Bluetooth, or an output with no fast path.
pub const slow_above_us: i32 = 50_000;

/// How often the stream's thread asks a new stream for its delay before it stops asking, and
/// how long it waits before each time, in ms. derived: a stream has a timestamp to give a few
/// bursts after it starts; five tries over a second and a half cover the slow ones.
pub const judge_tries: u8 = 5;
pub const judge_wait_ms: u32 = 300;

/// By when a stream that was just opened has been judged, in ms after it opened: every try and
/// one wait to spare. Whoever shows that the sounds pause on a slow output asks then.
pub const judged_within_ms: u32 = (@as(u32, judge_tries) + 1) * judge_wait_ms;

/// How long after a judgement is due the app reads its outcome, in ms: the stream's thread is
/// woken by a timer and then asks the stream, so a read at the very time may come first.
pub const read_slack_ms: u32 = 30;

/// How often the app looks again at a stream that has been judged, in ms. A stream that was cut
/// off and opened anew (the output changed) is judged anew, and nothing tells the app: this is
/// the longest the note about a slow output can lag behind the output.
pub const settled_look_ms: u32 = 500;

/// In how many ms the app reads whether the output is too slow (#414): `due_in_ms` is how long
/// until the stream's next judgement is due (negative when it is past due), null when no
/// judgement is pending (the stream is judged, or there is none). A pending judgement is read
/// just after it is due, a judged stream is looked at again every `settled_look_ms`.
pub fn readAfterMs(due_in_ms: ?i64) u32 {
    const due = due_in_ms orelse return settled_look_ms;
    const wait: u32 = @intCast(std.math.clamp(due, 0, judge_wait_ms));
    return wait + read_slack_ms;
}

/// What the stream's thread makes of a new stream's output delay.
pub const Verdict = enum {
    /// Fast enough: key sounds play.
    fast,
    /// Too slow: key sounds pause until another stream replaces this one.
    slow,
    /// Not known yet: ask again in `judge_wait_ms`.
    again,
};

/// The verdict on a stream whose output delay is `latency_us` (µs; negative when the stream has
/// none to give yet) with `tries_left` more times to ask. A stream that never says is taken as
/// fast: a sound that may be late is better than none on a phone that cannot tell.
pub fn judge(latency_us: i32, tries_left: u8) Verdict {
    if (latency_us < 0) return if (tries_left > 0) .again else .fast;
    return if (latency_us > slow_above_us) .slow else .fast;
}

/// The judging of one stream, as the stream's thread keeps it: how often it may still ask, and
/// whether the stream turned out too slow. A stream starts with `begin()`; with no stream it is
/// the default, which asks nothing and pauses nothing.
pub const Judging = struct {
    tries_left: u8 = 0,
    /// Whether the stream was judged too slow: every press on it is refused.
    paused: bool = false,

    /// A stream just opened: it plays, and is asked for its delay `judge_tries` times at most.
    pub fn begin() Judging {
        return .{ .tries_left = judge_tries };
    }

    /// Whether the stream is still to be asked for its delay.
    pub fn pending(self: Judging) bool {
        return self.tries_left > 0;
    }

    /// The stream said its delay (`latency_us`, negative for none yet): one try is used, and the
    /// verdict is told. Fast or slow ends the judging; slow pauses the sounds. With no try left
    /// nothing changes and the verdict is the one already reached.
    pub fn take(self: *Judging, latency_us: i32) Verdict {
        if (self.tries_left == 0) return if (self.paused) .slow else .fast;
        self.tries_left -= 1;
        const verdict = judge(latency_us, self.tries_left);
        switch (verdict) {
            .again => {},
            .fast => self.tries_left = 0,
            .slow => {
                self.tries_left = 0;
                self.paused = true;
            },
        }
        return verdict;
    }
};

test "KeyGate: a stream is asked for its delay until it says, five times at most, and a slow one pauses" {
    // No stream: nothing to ask, nothing paused.
    var none: Judging = .{};
    try std.testing.expect(!none.pending());
    try std.testing.expect(!none.paused);
    try std.testing.expectEqual(Verdict.fast, none.take(200_000));
    try std.testing.expect(!none.paused);

    // A fast stream that says so at once: judged, and asked no more.
    var fast = Judging.begin();
    try std.testing.expect(fast.pending());
    try std.testing.expect(!fast.paused);
    try std.testing.expectEqual(Verdict.fast, fast.take(13_000));
    try std.testing.expect(!fast.pending());
    try std.testing.expect(!fast.paused);
    // A later, slower reading does not change a verdict that was reached.
    try std.testing.expectEqual(Verdict.fast, fast.take(200_000));
    try std.testing.expect(!fast.paused);

    // A slow stream that has no timestamp at first: asked again, then paused.
    var slow = Judging.begin();
    try std.testing.expectEqual(Verdict.again, slow.take(-1));
    try std.testing.expect(slow.pending());
    try std.testing.expect(!slow.paused);
    try std.testing.expectEqual(Verdict.again, slow.take(-1));
    try std.testing.expectEqual(Verdict.slow, slow.take(110_000));
    try std.testing.expect(!slow.pending());
    try std.testing.expect(slow.paused);
    // It stays paused whatever it says later: only another stream is judged anew.
    try std.testing.expectEqual(Verdict.slow, slow.take(5_000));
    try std.testing.expect(slow.paused);
    const next = Judging.begin();
    try std.testing.expect(!next.paused and next.pending());

    // A stream that never says: asked `judge_tries` times, then taken as fast.
    var mute = Judging.begin();
    for (0..judge_tries - 1) |_| {
        try std.testing.expectEqual(Verdict.again, mute.take(-1));
        try std.testing.expect(mute.pending());
    }
    try std.testing.expectEqual(Verdict.fast, mute.take(-1));
    try std.testing.expect(!mute.pending());
    try std.testing.expect(!mute.paused);

    // Judged by then: every try, and one wait to spare.
    try std.testing.expectEqual(@as(u32, 1_800), judged_within_ms);
    try std.testing.expect(judged_within_ms > @as(u32, judge_tries) * judge_wait_ms);
}

test "KeyGate: the app reads the verdict just after it is due, and looks again at a judged stream" {
    // Pending: read after the time left, and a little more.
    try std.testing.expectEqual(@as(u32, 300 + read_slack_ms), readAfterMs(300));
    try std.testing.expectEqual(@as(u32, 120 + read_slack_ms), readAfterMs(120));
    // Due or past due: read at once, after the slack alone.
    try std.testing.expectEqual(read_slack_ms, readAfterMs(0));
    try std.testing.expectEqual(read_slack_ms, readAfterMs(-250));
    // Never later than the next try: a stream is asked every `judge_wait_ms`.
    try std.testing.expectEqual(@as(u32, judge_wait_ms + read_slack_ms), readAfterMs(10_000));
    // Judged, or no stream: looked at again at the settled pace.
    try std.testing.expectEqual(settled_look_ms, readAfterMs(null));
    // Every read comes before the old fixed wait would have, and a judged stream is looked at
    // in less time than a stream takes to be judged anew.
    try std.testing.expect(readAfterMs(@as(i64, judge_wait_ms)) < judged_within_ms);
    try std.testing.expect(settled_look_ms < judged_within_ms);
}

test "KeyGate: sounds only in front, with the setting on, with the phone ringing, for a bar or a preview" {
    const ringer_silent: i32 = 0;
    const ringer_vibrate: i32 = 1;

    try std.testing.expect(audible(true, true, ringer_normal, true, false));
    for ([_]bool{ false, true }) |foreground| {
        for ([_]bool{ false, true }) |enabled| {
            for ([_]i32{ ringer_silent, ringer_vibrate, ringer_normal, ringer_unknown, 3, std.math.minInt(i32) }) |mode| {
                for ([_]bool{ false, true }) |bar_shown| {
                    for ([_]bool{ false, true }) |previewing| {
                        const want = foreground and enabled and mode == 2 and (bar_shown or previewing);
                        try std.testing.expectEqual(want, audible(foreground, enabled, mode, bar_shown, previewing));
                    }
                }
            }
        }
    }
    // Each condition alone keeps it quiet.
    try std.testing.expect(!audible(false, true, ringer_normal, true, true));
    try std.testing.expect(!audible(true, false, ringer_normal, true, true));
    try std.testing.expect(!audible(true, true, ringer_silent, true, true));
    try std.testing.expect(!audible(true, true, ringer_vibrate, true, true));
    try std.testing.expect(!audible(true, true, ringer_unknown, true, true));
    // No key bar on screen and nothing being tried: no stream, though all else is right.
    try std.testing.expect(!audible(true, true, ringer_normal, false, false));
    // Either one is reason enough.
    try std.testing.expect(audible(true, true, ringer_normal, true, false));
    try std.testing.expect(audible(true, true, ringer_normal, false, true));
    try std.testing.expectEqual(@as(u32, 2_000), preview_linger_ms);
}

test "KeyGate: an output slower than 50 ms pauses the sounds, and one that never says plays" {
    try std.testing.expectEqual(@as(i32, 50_000), slow_above_us);
    // Known: fast up to 50 ms, slow above, however many tries are left.
    for ([_]u8{ 0, 1, judge_tries }) |tries_left| {
        try std.testing.expectEqual(Verdict.fast, judge(0, tries_left));
        try std.testing.expectEqual(Verdict.fast, judge(13_000, tries_left));
        try std.testing.expectEqual(Verdict.fast, judge(50_000, tries_left));
        try std.testing.expectEqual(Verdict.slow, judge(50_001, tries_left));
        try std.testing.expectEqual(Verdict.slow, judge(110_000, tries_left));
        try std.testing.expectEqual(Verdict.slow, judge(std.math.maxInt(i32), tries_left));
    }
    // Not known yet (`KeyStream.no_latency` is -1): asked again while tries are left, then
    // taken as fast.
    try std.testing.expectEqual(Verdict.again, judge(-1, judge_tries));
    try std.testing.expectEqual(Verdict.again, judge(-1, 1));
    try std.testing.expectEqual(Verdict.fast, judge(-1, 0));
    try std.testing.expectEqual(Verdict.again, judge(std.math.minInt(i32), 3));
    try std.testing.expectEqual(@as(u8, 5), judge_tries);
    try std.testing.expectEqual(@as(u32, 300), judge_wait_ms);
}

test "KeyGate: a silent player opens the stream past the setting and the ringer, and nothing else does" {
    for ([_]bool{ false, true }) |silent| {
        for ([_]bool{ false, true }) |foreground| {
            for ([_]bool{ false, true }) |enabled| {
                for ([_]i32{ 0, 1, ringer_normal, ringer_unknown }) |mode| {
                    for ([_]bool{ false, true }) |bar_shown| {
                        for ([_]bool{ false, true }) |previewing| {
                            const heard = audible(foreground, enabled, mode, bar_shown, previewing);
                            const want = heard or (silent and foreground and (bar_shown or previewing));
                            try std.testing.expectEqual(want, streamWanted(silent, foreground, enabled, mode, bar_shown, previewing));
                            // Not silent: exactly the rule for sounds heard.
                            if (!silent) try std.testing.expectEqual(heard, streamWanted(silent, foreground, enabled, mode, bar_shown, previewing));
                        }
                    }
                }
            }
        }
    }
    // A silent phone, the setting off: measured, with a bar on screen, in front only.
    try std.testing.expect(streamWanted(true, true, false, 0, true, false));
    try std.testing.expect(!streamWanted(true, false, false, 0, true, false));
    try std.testing.expect(!streamWanted(true, true, false, 0, false, false));
}

test "KeyGate: a stream that wrote silence for a measured phone writes nothing else until it is shut" {
    // Measuring a phone whose stream is asked for and opened.
    var q: Silence = .{};
    q.measure(true, false);
    q.want(true);
    try std.testing.expect(q.opensSilent());
    q.settle(true);
    try std.testing.expect(q.writesSilence());
    // Measuring ends before the stream's close is acted on: still silence, and not shut by it.
    q.measure(false, true);
    try std.testing.expect(!q.shuts(true));
    q.settle(true);
    try std.testing.expect(q.writesSilence());
    // The close: once it is shut, nothing is silenced.
    q.want(false);
    q.shut();
    q.settle(false);
    try std.testing.expect(!q.writesSilence());
    try std.testing.expect(!q.opensSilent());
}

test "KeyGate: a stream asked for while measuring opens silent though measuring ended first" {
    var q: Silence = .{};
    q.measure(true, false);
    q.want(true);
    q.measure(false, true);
    // The stream's thread had not opened it yet, and sees no stream: none to keep silent, but the
    // one it opens next writes silence.
    q.settle(false);
    try std.testing.expect(!q.writesSilence());
    try std.testing.expect(q.opensSilent());
    q.settle(true);
    try std.testing.expect(q.writesSilence());
}

test "KeyGate: a request once measuring is over shuts the stream that wrote silence and opens it afresh" {
    var q: Silence = .{};
    q.measure(true, false);
    q.want(true);
    q.settle(true);
    q.measure(false, true);
    q.settle(true);
    // Asked for again with nothing measured (the setting and the ringer said yes).
    q.want(true);
    try std.testing.expect(q.shuts(true));
    q.shut();
    try std.testing.expect(!q.opensSilent());
    q.settle(true);
    try std.testing.expect(!q.writesSilence());
    try std.testing.expect(!q.shuts(true));
}

test "KeyGate: a stream open when measuring begins writes silence until it is shut or asked for afresh" {
    var q: Silence = .{};
    q.want(true);
    q.settle(true);
    try std.testing.expect(!q.writesSilence());
    q.measure(true, true);
    try std.testing.expect(q.writesSilence());
    q.settle(true);
    q.measure(false, true);
    q.settle(true);
    try std.testing.expect(q.writesSilence());
    try std.testing.expect(!q.shuts(true));
    q.want(true);
    try std.testing.expect(q.shuts(true));
}

test "KeyGate: with nothing measured no stream is silenced or shut" {
    var q: Silence = .{};
    for ([_]bool{ false, true }) |value| {
        q.want(value);
        for ([_]bool{ false, true }) |open| {
            try std.testing.expect(!q.shuts(open));
            q.settle(open);
            try std.testing.expect(!q.writesSilence());
        }
    }
}
