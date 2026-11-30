//! What the audio callback runs for the key sounds (#385): it takes the key presses queued by
//! the thread that saw them, starts their voices in the mixer, and fills the output buffer in the
//! channel layout the device gave. Pure Zig (std only): `KeyStream.zig` owns the AAudio stream
//! and calls `fill` from its data callback; the host tests call it as the callback would.
//!
//! Three kinds of caller, each on its own thread:
//! - The producer (the thread of the key press; one thread at a time): `play`, `repeatTick`. They
//!   only put a command in the queue, so they never wait for the audio thread.
//! - Any thread: `setVolume`, which only stores a value the audio thread reads.
//! - The audio thread: `fill`, and nothing else. No lock, no allocation, no system call.
//! - The stream's owner, only while no `fill` can run (the stream is closed, or not started yet):
//!   `attach`, `detach`. This is how the bank is replaced, so `fill` never sees a bank change
//!   under it and the bank outlives every `fill` that reads it (`KeyMixer.zig`'s contract).
const std = @import("std");
const KeySynth = @import("KeySynth.zig");
const KeyMixer = @import("KeyMixer.zig");
const KeyQueue = @import("KeyQueue.zig");

pub const Voice = KeySynth.Voice;
pub const Bank = KeySynth.Bank;
pub const Mixer = KeyMixer.Mixer;
pub const Volume = KeyMixer.Volume;

/// One request from the producer to the audio thread.
pub const Command = union(enum) {
    /// A voice at its level, panned by the key's place on the bar.
    play: struct { voice: Voice, pan: f32 },
    /// A repeat tick `elapsed_ms` into the hold; `second` picks tick B over tick A.
    repeat: struct { elapsed_ms: f32, second: bool, pan: f32 },
};

/// How many commands can wait for the next `fill`. derived: a callback comes every few
/// milliseconds and a press queues one command, a lift one more; 64 is tens of fingers' worth.
/// A full queue drops the new command: a sound a burst late is worse than one missed.
pub const queue_capacity: usize = 64;

/// Frames mixed at a time when the device's layout is not stereo. derived: 256 stereo frames are
/// 2 KiB on the audio thread's stack, more than a low-latency burst (48 to 240 frames).
const scratch_frames: usize = 256;

/// The voices a key press may ask for by code: all of `Voice` but the two repeat ticks, which
/// `repeatTick` picks itself along the repeat level curve.
pub fn voiceOf(code: i32) ?Voice {
    const voice = Voice.fromCode(code) orelse return null;
    return switch (voice) {
        .tick_a, .tick_b => null,
        else => voice,
    };
}

pub const Player = struct {
    queue: KeyQueue.Spsc(Command, queue_capacity) = .{},
    mixer: Mixer = Mixer.init(.{}),
    /// The voices' samples at the stream's rate; null while no stream plays. Written by `attach`
    /// and `detach` only, read by `fill` only.
    bank: ?*const Bank = null,
    /// Whether a stream is there to play what is queued. The producer reads it so that a press
    /// with no stream is dropped at once, not played late when one opens.
    live: std.atomic.Value(bool) = .init(false),
    /// Frames written by `fill` since the process began, for the stream's report.
    frames: std.atomic.Value(u64) = .init(0),
    /// How loud the owner wants the sounds. Written by `setVolume`, read by `fill`.
    volume: std.atomic.Value(Volume) = .init(.default),

    // ---- The producer ----

    /// Queues the voice with code `voice_code` (`Voice`'s; not a repeat tick) for a key at
    /// `bar_position` across the bar (0 its left edge, 1 its right). False when nothing will
    /// sound: no stream, an unknown code, or a full queue.
    pub fn play(self: *Player, voice_code: i32, bar_position: f32) bool {
        const voice = voiceOf(voice_code) orelse return false;
        return self.offer(.{ .play = .{ .voice = voice, .pan = KeyMixer.panForPosition(bar_position) } });
    }

    /// Queues a repeat tick `elapsed_ms` after the hold's first repeat, for a key at
    /// `bar_position`; `second` is true for every other tick. False when nothing will sound.
    pub fn repeatTick(self: *Player, elapsed_ms: f32, second: bool, bar_position: f32) bool {
        return self.offer(.{ .repeat = .{
            .elapsed_ms = elapsed_ms,
            .second = second,
            .pan = KeyMixer.panForPosition(bar_position),
        } });
    }

    fn offer(self: *Player, command: Command) bool {
        if (!self.live.load(.acquire)) return false;
        return self.queue.push(command);
    }

    // ---- Any thread ----

    /// The sounds play at `volume` from the next `fill` on: what starts then starts at the new
    /// level, what is sounding rings out at its own. Kept across streams.
    pub fn setVolume(self: *Player, volume: Volume) void {
        self.volume.store(volume, .release);
    }

    // ---- The audio thread ----

    /// Fills `out`, interleaved frames of `channels` samples each, with the next stretch of
    /// sound: whatever was queued starts at its first frame. Stereo is written as mixed; one
    /// channel gets the two mixed down; with more, the first two carry the sound and the rest
    /// stay silent. Samples past the last whole frame are zeroed.
    pub fn fill(self: *Player, out: []f32, channels: usize) void {
        // The bank's family at the owner's volume, before what was queued starts at it.
        if (self.bank) |bank| {
            self.mixer.setMasterGain(KeyMixer.masterGain(bank.family, self.volume.load(.acquire)));
        }
        while (self.queue.pop()) |command| switch (command) {
            .play => |p| _ = self.mixer.trigger(p.voice, p.pan),
            .repeat => |r| _ = self.mixer.triggerRepeatAt(r.elapsed_ms, r.second, r.pan),
        };

        const bank = self.bank orelse return @memset(out, 0.0);
        if (channels == 0) return @memset(out, 0.0);
        const frames = out.len / channels;
        @memset(out[frames * channels ..], 0.0);
        _ = self.frames.fetchAdd(frames, .monotonic);

        if (channels == 2) {
            _ = self.mixer.render(bank, out[0 .. frames * 2]);
            return;
        }

        var stereo: [scratch_frames * 2]f32 = undefined;
        var done: usize = 0;
        while (done < frames) {
            // Typed: `@min` with a constant would narrow `n` to an integer too small for `n * 2`.
            const n: usize = @min(scratch_frames, frames - done);
            _ = self.mixer.render(bank, stereo[0 .. n * 2]);
            for (0..n) |i| {
                const frame = out[(done + i) * channels ..][0..channels];
                if (channels == 1) {
                    frame[0] = mixDown(stereo[i * 2], stereo[i * 2 + 1]);
                } else {
                    frame[0] = stereo[i * 2];
                    frame[1] = stereo[i * 2 + 1];
                    @memset(frame[2..], 0.0);
                }
            }
            done += n;
        }
    }

    // ---- The stream's owner, while no `fill` can run ----

    /// A stream is about to start with `bank` (one family's voices, rendered at the stream's
    /// sample rate): presses queued from now on play, at that family's gain. Whatever was
    /// sounding or queued before is dropped.
    pub fn attach(self: *Player, bank: *const Bank) void {
        self.queue.clear();
        self.mixer.reset();
        self.bank = bank;
        self.live.store(true, .release);
    }

    /// The stream is gone: presses are refused from now on, and nothing is left sounding or
    /// queued. The bank may be freed after this returns.
    pub fn detach(self: *Player) void {
        self.live.store(false, .release);
        self.queue.clear();
        self.mixer.reset();
        self.bank = null;
    }
};

/// Two channels into one, at the same loudness for a sound in the middle: the equal-power pan
/// gives each channel 1/sqrt(2) of it, so their sum is scaled by 1/sqrt(2) back to 1. The pan's
/// ±20% changes that by about 1%. Clamped: the two channels can each be near full scale.
pub fn mixDown(left: f32, right: f32) f32 {
    return std.math.clamp((left + right) * std.math.sqrt1_2, -1.0, 1.0);
}

// ---- Unit tests ----

const testing = std.testing;

/// A player with the per-play variation off, so its output is the bank's samples times a gain.
fn steadyPlayer() Player {
    return .{ .mixer = Mixer.init(.{ .vary = false }) };
}

test "KeyPlayer: a key press may ask for any voice but a repeat tick" {
    for (Voice.all) |voice| {
        const want: ?Voice = switch (voice) {
            .tick_a, .tick_b => null,
            else => voice,
        };
        try testing.expectEqual(want, voiceOf(@backingInt(voice)));
    }
    try testing.expectEqual(@as(?Voice, null), voiceOf(-1));
    try testing.expectEqual(@as(?Voice, null), voiceOf(@intCast(Voice.count)));
    try testing.expectEqual(@as(?Voice, null), voiceOf(std.math.maxInt(i32)));
}

test "KeyPlayer: with no stream a press is refused and fill writes silence" {
    var player = steadyPlayer();
    try testing.expect(!player.play(@backingInt(Voice.base), 0.5));
    try testing.expect(!player.repeatTick(0.0, false, 0.5));

    var out: [64]f32 = @splat(0.5);
    player.fill(&out, 2);
    for (out) |s| try testing.expectEqual(@as(f32, 0.0), s);
    try testing.expectEqual(@as(u64, 0), player.frames.load(.monotonic));
}

test "KeyPlayer: a queued press starts at the first frame of the next fill, at its place on the bar" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);

    var player = steadyPlayer();
    player.attach(&bank);

    // Nothing queued: silence, and the frames are counted.
    var out: [200 * 2]f32 = undefined;
    player.fill(&out, 2);
    for (out) |s| try testing.expectEqual(@as(f32, 0.0), s);
    try testing.expectEqual(@as(u64, 200), player.frames.load(.monotonic));

    // Esc at the bar's left edge: the mixer's own answer for the same trigger is the reference.
    try testing.expect(player.play(@backingInt(Voice.esc), 0.0));
    var reference = Mixer.init(.{ .vary = false });
    const info = reference.trigger(.esc, KeyMixer.panForPosition(0.0));
    try testing.expectApproxEqAbs(@as(f32, -0.2), info.pan, 1e-6);
    try testing.expect(info.gain_left > info.gain_right);

    player.fill(&out, 2);
    const src = bank.samples(.esc, 0);
    for (0..200) |i| {
        try testing.expectApproxEqAbs(src[i] * info.gain_left, out[i * 2], 1e-6);
        try testing.expectApproxEqAbs(src[i] * info.gain_right, out[i * 2 + 1], 1e-6);
    }
    // The voice carries on across fills.
    player.fill(&out, 2);
    for (0..200) |i| try testing.expectApproxEqAbs(src[200 + i] * info.gain_left, out[i * 2], 1e-6);

    // An unknown voice and a repeat tick's own code are refused, and add nothing.
    try testing.expect(!player.play(99, 0.5));
    try testing.expect(!player.play(@backingInt(Voice.tick_a), 0.5));
    try testing.expectEqual(@as(usize, 1), player.mixer.activeVoices());
}

test "KeyPlayer: repeat ticks alternate and follow the level curve" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);

    var out: [900 * 2]f32 = undefined;
    var peaks: [2]f32 = undefined;
    for ([_]bool{ false, true }, [_]f32{ 0.0, 600.0 }, 0..) |second, elapsed_ms, n| {
        var player = steadyPlayer();
        player.attach(&bank);
        try testing.expect(player.repeatTick(elapsed_ms, second, 0.5));
        player.fill(&out, 2);

        // Tick A, then tick B: each mixer starts with a voice's first rendering.
        const voice: Voice = if (second) .tick_b else .tick_a;
        const gain = KeyMixer.default_master_gain * KeyMixer.repeatGain(elapsed_ms) * KeyMixer.panGains(0.0).left;
        const src = bank.samples(voice, 0);
        var peak: f32 = 0.0;
        for (src, 0..) |s, i| {
            try testing.expectApproxEqAbs(s * gain, out[i * 2], 1e-6);
            peak = @max(peak, @abs(out[i * 2]));
        }
        peaks[n] = peak;
    }
    // -16 dB at the start of the hold, -24 dB from 0.6 s on: 8 dB apart.
    try testing.expectApproxEqAbs(KeyMixer.dbToGain(-8.0), peaks[1] / peaks[0], 1e-3);

    // A tick sounds where its key is: at the bar's right edge, the right channel is the louder.
    var player = steadyPlayer();
    player.attach(&bank);
    try testing.expect(player.repeatTick(0.0, false, 1.0));
    player.fill(&out, 2);
    const right_edge = KeyMixer.panGains(KeyMixer.panForPosition(1.0));
    try testing.expect(right_edge.right > right_edge.left);
    const level = KeyMixer.default_master_gain * KeyMixer.repeatGain(0.0);
    for (bank.samples(.tick_a, 0), 0..) |s, i| {
        try testing.expectApproxEqAbs(s * level * right_edge.left, out[i * 2], 1e-6);
        try testing.expectApproxEqAbs(s * level * right_edge.right, out[i * 2 + 1], 1e-6);
    }
}

test "KeyPlayer: one channel gets the two mixed down, more than two get the first two" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);

    // Longer than the scratch buffer, so the chunks are joined too.
    const frames: usize = 700;
    var stereo: [frames * 2]f32 = undefined;
    var mono: [frames]f32 = undefined;
    var six: [frames * 6]f32 = @splat(0.5);

    var a = steadyPlayer();
    a.attach(&bank);
    try testing.expect(a.play(@backingInt(Voice.enter), 0.9));
    a.fill(&stereo, 2);

    var b = steadyPlayer();
    b.attach(&bank);
    try testing.expect(b.play(@backingInt(Voice.enter), 0.9));
    b.fill(&mono, 1);

    var c = steadyPlayer();
    c.attach(&bank);
    try testing.expect(c.play(@backingInt(Voice.enter), 0.9));
    c.fill(&six, 6);

    var heard = false;
    for (0..frames) |i| {
        const l = stereo[i * 2];
        const r = stereo[i * 2 + 1];
        if (@abs(l) > 1e-3) heard = true;
        try testing.expectApproxEqAbs((l + r) * std.math.sqrt1_2, mono[i], 1e-6);
        try testing.expectEqual(l, six[i * 6]);
        try testing.expectEqual(r, six[i * 6 + 1]);
        for (six[i * 6 + 2 .. i * 6 + 6]) |s| try testing.expectEqual(@as(f32, 0.0), s);
    }
    try testing.expect(heard);
    try testing.expectEqual(@as(u64, frames), b.frames.load(.monotonic));

    // The mix-down keeps a centred sound's level and never leaves full scale.
    const centre = KeyMixer.panGains(0.0);
    try testing.expectApproxEqAbs(@as(f32, 1.0), mixDown(centre.left, centre.right), 1e-6);
    try testing.expectEqual(@as(f32, 1.0), mixDown(1.0, 1.0));
    try testing.expectEqual(@as(f32, -1.0), mixDown(-1.0, -1.0));

    // A buffer that is not whole frames: the rest is zeroed. No channels at all: silence.
    var ragged: [7]f32 = @splat(0.5);
    var d = steadyPlayer();
    d.attach(&bank);
    d.fill(&ragged, 6);
    for (ragged) |s| try testing.expectEqual(@as(f32, 0.0), s);
    ragged = @splat(0.5);
    d.fill(&ragged, 0);
    for (ragged) |s| try testing.expectEqual(@as(f32, 0.0), s);
}

test "KeyPlayer: a stream at another sample rate drops what sounded and plays from the new bank" {
    var bank_48 = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank_48.deinit(testing.allocator);
    var bank_44 = try Bank.init(testing.allocator, 44_100, .hand, KeySynth.default_seed);
    defer bank_44.deinit(testing.allocator);

    var player = steadyPlayer();
    var out: [300 * 2]f32 = undefined;

    player.attach(&bank_48);
    try testing.expect(player.play(@backingInt(Voice.space), 0.5));
    player.fill(&out, 2);
    try testing.expectEqual(@as(usize, 1), player.mixer.activeVoices());
    // A press still queued when the stream goes is dropped with it.
    try testing.expect(player.play(@backingInt(Voice.base), 0.5));

    // The device changed: the old stream is closed, so no fill runs across these two calls.
    player.detach();
    try testing.expect(!player.play(@backingInt(Voice.base), 0.5));
    player.attach(&bank_44);
    try testing.expectEqual(@as(usize, 0), player.mixer.activeVoices());
    player.fill(&out, 2);
    for (out) |s| try testing.expectEqual(@as(f32, 0.0), s);

    // The next press plays the 44.1 kHz rendering, from its start. Space was played once
    // before, so this is its second rendering.
    try testing.expect(player.play(@backingInt(Voice.space), 0.5));
    player.fill(&out, 2);
    const gain = KeyMixer.default_master_gain * KeyMixer.panGains(0.0).left;
    const src = bank_44.samples(.space, 1);
    try testing.expectEqual(KeySynth.sampleCount(44_100, 90), src.len);
    for (0..300) |i| try testing.expectApproxEqAbs(src[i] * gain, out[i * 2], 1e-6);
}

test "KeyPlayer: a press plays at its bank's family gain and the owner's volume" {
    var out: [300 * 2]f32 = undefined;
    for (KeySynth.Family.all) |family| {
        var bank = try Bank.init(testing.allocator, 48_000, family, KeySynth.default_seed);
        defer bank.deinit(testing.allocator);
        const src = bank.samples(.base, 0);

        for (Volume.all) |volume| {
            var player = steadyPlayer();
            player.setVolume(volume);
            player.attach(&bank);
            try testing.expect(player.play(@backingInt(Voice.base), 0.5));
            player.fill(&out, 2);
            const gain = KeyMixer.masterGain(family, volume) * KeyMixer.panGains(0.0).left;
            for (0..300) |i| try testing.expectApproxEqAbs(src[i] * gain, out[i * 2], 1e-7);
        }
    }

    // A player nobody told a volume plays at the default one.
    var bank = try Bank.init(testing.allocator, 48_000, .felt, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    var player = steadyPlayer();
    try testing.expectEqual(Volume.default, player.volume.load(.acquire));
    player.attach(&bank);
    try testing.expect(player.play(@backingInt(Voice.base), 0.5));
    player.fill(&out, 2);
    const medium = KeyMixer.masterGain(.felt, .medium) * KeyMixer.panGains(0.0).left;
    const src = bank.samples(.base, 0);
    for (0..300) |i| try testing.expectApproxEqAbs(src[i] * medium, out[i * 2], 1e-7);

    // Turned up while that press rings: it keeps its level, and the next press is louder. Base
    // was played once, so the next one is its second rendering.
    player.setVolume(.loud);
    try testing.expect(player.play(@backingInt(Voice.base), 0.5));
    player.fill(&out, 2);
    const loud = KeyMixer.masterGain(.felt, .loud) * KeyMixer.panGains(0.0).left;
    const next = bank.samples(.base, 1);
    for (0..300) |i| {
        try testing.expectApproxEqAbs(src[300 + i] * medium + next[i] * loud, out[i * 2], 1e-6);
    }

    // The volume outlives the stream: the next one starts at it.
    player.detach();
    player.attach(&bank);
    try testing.expect(player.play(@backingInt(Voice.nav), 0.5));
    player.fill(&out, 2);
    const nav = bank.samples(.nav, 0);
    for (0..300) |i| try testing.expectApproxEqAbs(nav[i] * loud, out[i * 2], 1e-7);
}

test "KeyPlayer: a full queue drops the new press and keeps the old ones" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);

    var player = steadyPlayer();
    player.attach(&bank);
    for (0..queue_capacity) |_| try testing.expect(player.play(@backingInt(Voice.release), 0.5));
    try testing.expect(!player.play(@backingInt(Voice.release), 0.5));

    var out: [32 * 2]f32 = undefined;
    player.fill(&out, 2);
    for (out) |s| try testing.expect(std.math.isFinite(s) and s >= -1.0 and s <= 1.0);
    // The queue is empty again, and the mixer holds as many voices as it can.
    try testing.expectEqual(KeyMixer.max_voices + KeyMixer.max_steal_tails, player.mixer.activeVoices());
    try testing.expect(player.play(@backingInt(Voice.release), 0.5));
}

/// Presses 5000 times, or until `stop`: a test that fails stops it and joins it.
fn pressFromAnotherThread(player: *Player, done: *std.atomic.Value(bool), stop: *std.atomic.Value(bool)) void {
    var sent: usize = 0;
    while (sent < 5_000 and !stop.load(.acquire)) {
        const voice: Voice = if (sent % 2 == 0) .base else .release;
        if (player.play(@backingInt(voice), 0.3)) sent += 1 else std.atomic.spinLoopHint();
    }
    done.store(true, .release);
}

test "KeyPlayer: presses from one thread while another fills" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);

    var player: Player = .{};
    player.attach(&bank);
    var done = std.atomic.Value(bool).init(false);
    var stop = std.atomic.Value(bool).init(false);
    const presser = try std.Thread.spawn(.{}, pressFromAnotherThread, .{ &player, &done, &stop });
    // On every way out, a failed expectation too: the presser uses `player`, which lives here.
    defer {
        stop.store(true, .release);
        presser.join();
    }

    var out: [96 * 2]f32 = undefined;
    var heard = false;
    while (!done.load(.acquire)) {
        player.fill(&out, 2);
        for (out) |s| {
            try testing.expect(std.math.isFinite(s) and s >= -1.0 and s <= 1.0);
            if (s != 0.0) heard = true;
        }
    }
    player.fill(&out, 2);
    try testing.expect(heard);
    try testing.expectEqual(@as(?Command, null), player.queue.pop());
}
