//! What the audio callback runs for the key sounds (#385): it takes the key presses queued by
//! the thread that saw them, starts their voices in the mixer, and fills the output buffer in the
//! channel layout the device gave. Pure Zig (std only): `KeyStream.zig` owns the AAudio stream
//! and calls `fill` from its data callback; the host tests call it as the callback would.
//!
//! Its callers, each kind on its own thread:
//! - The producer (the thread of the key press; one thread at a time): `play`, `playAt`,
//!   `repeatTick`, `repeatTickAt`. They only put a command in the queue, so they never wait for
//!   the audio thread.
//! - Any thread: `setVolume` and `setSilent`, which only store a value the audio thread reads,
//!   and `onsetsInto`, which only reads what it wrote.
//! - The audio thread: `fill` or `fillAt`, and nothing else. No lock, no allocation, no system
//!   call.
//!
//! A sound can be asked for by when it is to be heard (#386): the command carries that time, and
//! `fillAt`, told when the first frame of its buffer is heard, starts the voice that many frames
//! into it. Only sounds requested while measuring have their placement kept (`onsetsInto`).
//! - The stream's owner, only while no `fill` can run (the stream is closed, or not started yet):
//!   `attach`, `detach`.
//! - The stream's owner, while fills run: `change`, `plays`, `withdraw`. They hand the audio
//!   thread another bank (another family's voices) without stopping the stream.
//!
//! The bank outlives every `fill` that reads it (`KeyMixer.zig`'s contract), and `fill` never
//! sees it change under it: with no stream, `attach` and `detach` set it; with one, the owner
//! only offers a bank (`change`), and `fill` takes it between two renders, at its very start.
//! The voices that were sounding fade out on the old bank over a few milliseconds
//! (`KeyMixer.steal_fade_ms`, so that nothing clicks) while new ones play from the new; when the
//! last of them is done, `fill` says so (`plays`). Only then does the owner free the old bank.
const std = @import("std");
const KeySynth = @import("KeySynth.zig");
const KeyMixer = @import("KeyMixer.zig");
const KeyQueue = @import("KeyQueue.zig");

pub const Voice = KeySynth.Voice;
pub const Bank = KeySynth.Bank;
pub const Mixer = KeyMixer.Mixer;
pub const Volume = KeyMixer.Volume;

/// One request from the producer to the audio thread.
/// Timestamped requests carry the producer's recording decision through the queue to `fillAt`.
pub const Command = union(enum) {
    /// A voice at its level, panned by the key's place on the bar, starting `after_ms` after
    /// the fill that takes the command begins (0: with it), or, with `at_ns`, heard from then.
    play: struct { voice: Voice, pan: f32, after_ms: f32 = 0.0, at_ns: ?i64 = null, record: bool = false },
    /// A repeat tick `elapsed_ms` into the hold; `second` picks tick B over tick A. With `at_ns`,
    /// heard from then.
    repeat: struct { elapsed_ms: f32, second: bool, pan: f32, at_ns: ?i64 = null, record: bool = false },
};

/// The furthest ahead a sound is placed, in ns: one asked for later than this starts this far into
/// the stream. derived: a key's moment is planned at most a few frames ahead (`KeyOnset.zig`).
pub const max_ahead_ns: i64 = std.time.ns_per_s;

/// When the frame at `frame` (a stream's frame position) is heard, in ns, from a timestamp of the
/// stream (frame `at_frame` heard at `at_ns`) at `rate` frames a second.
pub fn heardAt(frame: i64, at_frame: i64, at_ns: i64, rate: u32) i64 {
    if (rate == 0) return at_ns;
    const frames: i128 = @as(i128, frame) - at_frame;
    const ns = @divFloor(frames * std.time.ns_per_s, rate);
    return @intCast(std.math.clamp(@as(i128, at_ns) + ns, std.math.minInt(i64), std.math.maxInt(i64)));
}

/// Where a sound due to be heard at `at_ns` starts in a buffer whose first frame is heard at
/// `first_ns`, at `rate`: `wait` frames into it, its first frame heard at `heard_ns`. One due
/// already starts with the buffer, late; one due further ahead than `max_ahead_ns` starts that
/// far ahead.
pub const Placed = struct { wait: u32, heard_ns: i64 };

pub fn place(at_ns: i64, first_ns: i64, rate: u32) Placed {
    if (rate == 0 or at_ns <= first_ns) return .{ .wait = 0, .heard_ns = first_ns };
    // Saturating: a stream's timestamp can be any number, and a first frame far before the sound
    // only means it starts as far ahead as any.
    const ahead: i64 = @min(at_ns -| first_ns, max_ahead_ns);
    const wait: i64 = @divFloor(ahead * @as(i64, rate) + std.time.ns_per_s / 2, std.time.ns_per_s);
    return .{
        .wait = @intCast(wait),
        .heard_ns = first_ns +| @divFloor(wait * std.time.ns_per_s, @as(i64, rate)),
    };
}

/// A sound asked for by when it is to be heard (`asked`) and when its first frame was placed to
/// be heard (`heard`), each in ns; `heard` is `unknown_heard` when the stream had no timestamp
/// to place it by, and it started with the buffer it was taken in.
pub const Onset = struct { asked: i64, heard: i64 };

/// `Onset.heard` when the stream could not say.
pub const unknown_heard: i64 = -1;

/// How many of the last sounds asked for by time are kept for `onsetsInto`. derived: a measuring
/// run reads them every press, two sounds each.
pub const onset_slots: usize = 64;

const OnsetSlot = struct {
    /// 0 while the slot is written, or before it ever was.
    asked: std.atomic.Value(i64) = .init(0),
    heard: std.atomic.Value(i64) = .init(0),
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
    /// Producer only, under the same serialization as `playAt` and `repeatTickAt`. Unlike
    /// `silent`, this follows the current measurement request, not the stream's lifetime.
    record_onsets: bool = false,
    mixer: Mixer = Mixer.init(.{}),
    /// The voices' samples at the stream's rate; null while no stream plays. Written by `attach`
    /// and `detach` while no `fill` can run, and by `fill` as it takes a `change`; read by `fill`
    /// only.
    bank: ?*const Bank = null,
    /// A bank offered by `change` that `fill` has not taken yet.
    next: std.atomic.Value(?*const Bank) = .init(null),
    /// The bank before the last `change`, while voices that began on it fade out. `fill` only.
    retiring: ?*const Bank = null,
    /// The one bank `fill` reads, for the owner: once it is the bank it offered, no `fill` reads
    /// the one before it any more. Null while two are read (a change is fading) and with no
    /// stream.
    playing: std.atomic.Value(?*const Bank) = .init(null),
    /// Whether a stream is there to play what is queued. The producer reads it so that a press
    /// with no stream is dropped at once, not played late when one opens.
    live: std.atomic.Value(bool) = .init(false),
    /// Frames written by `fill` since the process began, for the stream's report.
    frames: std.atomic.Value(u64) = .init(0),
    /// Voices `fill` has started since the process began (a press, a lift, a repeat tick: one
    /// each), for whoever measures that presses reach the callback.
    voices: std.atomic.Value(u64) = .init(0),
    /// How loud the owner wants the sounds. Written by `setVolume`, read by `fill`.
    volume: std.atomic.Value(Volume) = .init(.default),
    /// Whether every frame written is silence, whatever plays and however loud (`setSilent`).
    silent: std.atomic.Value(bool) = .init(false),
    /// Timestamped sounds requested while measuring, and where `fill` placed them.
    onsets: [onset_slots]OnsetSlot = @splat(.{}),
    /// Audio thread only; readers inspect the published slots, not the cursor.
    onset_next: usize = 0,

    // ---- The producer ----

    /// Queues the voice with code `voice_code` (`Voice`'s; not a repeat tick) for a key at
    /// `bar_position` across the bar (0 its left edge, 1 its right). False when nothing will
    /// sound: no stream, an unknown code, or a full queue.
    pub fn play(self: *Player, voice_code: i32, bar_position: f32) bool {
        return self.playAfter(voice_code, bar_position, 0.0);
    }

    /// `play`, for a voice that starts `after_ms` later: a lift queued with its press, when no
    /// finger is there to say when it leaves.
    pub fn playAfter(self: *Player, voice_code: i32, bar_position: f32, after_ms: f32) bool {
        const voice = voiceOf(voice_code) orelse return false;
        return self.offer(.{ .play = .{ .voice = voice, .pan = KeyMixer.panForPosition(bar_position), .after_ms = after_ms } });
    }

    /// `play`, for a voice whose first frame is to be heard at `at_ns` (#386): a key's moment
    /// whose face and vibration start then (`KeyOnset.zig`).
    pub fn playAt(self: *Player, voice_code: i32, bar_position: f32, at_ns: i64) bool {
        const voice = voiceOf(voice_code) orelse return false;
        return self.offer(.{ .play = .{
            .voice = voice,
            .pan = KeyMixer.panForPosition(bar_position),
            .at_ns = at_ns,
            .record = self.record_onsets,
        } });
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

    /// `repeatTick`, for a tick to be heard at `at_ns`: on the hold's beat (#386).
    pub fn repeatTickAt(self: *Player, elapsed_ms: f32, second: bool, bar_position: f32, at_ns: i64) bool {
        return self.offer(.{ .repeat = .{
            .elapsed_ms = elapsed_ms,
            .second = second,
            .pan = KeyMixer.panForPosition(bar_position),
            .at_ns = at_ns,
            .record = self.record_onsets,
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

    /// While `silent`, every frame `fill` writes is silence, whatever plays at whatever volume:
    /// the voices still start and are placed as usual. Muting does not enable onset recording.
    /// From the next `fill` on, across streams.
    pub fn setSilent(self: *Player, silent: bool) void {
        self.silent.store(silent, .release);
    }

    /// Copies the last measured onsets into `out`, as many as fit, and returns how many.
    /// A slot `fill` is writing in that instant is left out.
    pub fn onsetsInto(self: *const Player, out: []Onset) usize {
        var n: usize = 0;
        for (&self.onsets) |*slot| {
            if (n == out.len) break;
            const asked = slot.asked.load(.acquire);
            if (asked == 0) continue;
            const heard = slot.heard.load(.acquire);
            if (slot.asked.load(.acquire) != asked) continue;
            out[n] = .{ .asked = asked, .heard = heard };
            n += 1;
        }
        return n;
    }

    // ---- The audio thread ----

    /// Fills `out`, interleaved frames of `channels` samples each, with the next stretch of
    /// sound: whatever was queued starts at its first frame. Stereo is written as mixed; one
    /// channel gets the two mixed down; with more, the first two carry the sound and the rest
    /// stay silent. Samples past the last whole frame are zeroed.
    pub fn fill(self: *Player, out: []f32, channels: usize) void {
        self.fillAt(out, channels, null);
    }

    /// `fill`, told when the first frame of `out` is heard (`first_ns`; null when the stream
    /// cannot say yet): a sound asked for by time starts the frame it is to be heard at, or with
    /// the buffer when that is past; with no `first_ns`, with the buffer.
    pub fn fillAt(self: *Player, out: []f32, channels: usize, first_ns: ?i64) void {
        // Another family's voices, offered since the last fill: what starts from here on plays
        // from them. What is sounding fades out on the bank it began on, which is read until the
        // last of it is done (`settle`).
        if (self.next.swap(null, .acq_rel)) |fresh| {
            // Outside the owner's contract, which offers again only once the offer before is
            // settled: were one still fading, its bank could not be kept as well as this one's,
            // so every voice stops and nothing reads the bank that is dropped.
            if (self.retiring != null) self.mixer.reset();
            self.retiring = self.bank;
            self.bank = fresh;
            self.playing.store(null, .release);
            self.mixer.retire();
        }
        const rate: u32 = if (self.bank) |bank| bank.sample_rate else 0;
        // No more than the queue holds: a producer that queues as fast as this thread starts
        // voices must not keep it from the render that follows. What it queues meanwhile waits
        // for the next fill.
        var started: u64 = 0;
        for (0..queue_capacity) |_| {
            const command = self.queue.pop() orelse break;
            // The bank's family at the owner's volume, read after the command was taken: a
            // press queued after a volume was set is never started at the volume before it.
            if (self.bank) |bank| {
                self.mixer.setMasterGain(KeyMixer.masterGain(bank.family, self.volume.load(.acquire)));
            }
            switch (command) {
                .play => |p| {
                    const wait = if (p.at_ns) |at| self.placeAt(at, first_ns, rate, p.record) else KeyMixer.delayFrames(rate, p.after_ms);
                    _ = self.mixer.triggerAfter(p.voice, p.pan, wait);
                },
                .repeat => |r| {
                    const wait = if (r.at_ns) |at| self.placeAt(at, first_ns, rate, r.record) else 0;
                    _ = self.mixer.triggerRepeatAfter(r.elapsed_ms, r.second, r.pan, wait);
                },
            }
            started += 1;
        }
        if (started > 0) _ = self.voices.fetchAdd(started, .monotonic);

        const bank = self.bank orelse return @memset(out, 0.0);
        if (channels == 0) {
            // Nothing can be rendered, so nothing fades: what was sounding stops.
            self.mixer.reset();
            self.settle();
            return @memset(out, 0.0);
        }
        defer self.settle();
        // Rendered all the same, so that what sounds goes on as ever; then nothing of it is written.
        defer if (self.silent.load(.acquire)) @memset(out, 0.0);
        const frames = out.len / channels;
        @memset(out[frames * channels ..], 0.0);
        _ = self.frames.fetchAdd(frames, .monotonic);

        if (channels == 2) {
            _ = self.mixer.renderWith(bank, self.retiring, out[0 .. frames * 2]);
            return;
        }

        var stereo: [scratch_frames * 2]f32 = undefined;
        var done: usize = 0;
        while (done < frames) {
            // Typed: `@min` with a constant would narrow `n` to an integer too small for `n * 2`.
            const n: usize = @min(scratch_frames, frames - done);
            _ = self.mixer.renderWith(bank, self.retiring, stereo[0 .. n * 2]);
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

    /// Frames into this fill a sound starts at. Only a measured request publishes its placement.
    fn placeAt(self: *Player, at_ns: i64, first_ns: ?i64, rate: u32, record: bool) u32 {
        const placed: Placed = if (first_ns) |first| place(at_ns, first, rate) else .{ .wait = 0, .heard_ns = unknown_heard };
        if (!record) return placed.wait;
        const slot = &self.onsets[self.onset_next];
        self.onset_next = (self.onset_next + 1) % onset_slots;
        slot.asked.store(0, .release);
        slot.heard.store(placed.heard_ns, .release);
        slot.asked.store(if (at_ns == 0) 1 else at_ns, .release);
        return placed.wait;
    }

    /// After a render: once no voice fades on the bank before a `change`, it is read no more,
    /// and the owner is told that the new one is the only one (`plays`).
    fn settle(self: *Player) void {
        if (self.mixer.retiring()) return;
        self.retiring = null;
        if (self.playing.load(.monotonic) != self.bank) self.playing.store(self.bank, .release);
    }

    // ---- The stream's owner, while no `fill` can run ----

    /// A stream is about to start with `bank` (one family's voices, rendered at the stream's
    /// sample rate): presses queued from now on play, at that family's gain. Whatever was
    /// sounding or queued before is dropped.
    pub fn attach(self: *Player, bank: *const Bank) void {
        self.queue.clear();
        self.mixer.reset();
        self.next.store(null, .release);
        self.retiring = null;
        self.bank = bank;
        self.playing.store(bank, .release);
        self.live.store(true, .release);
    }

    /// The stream is gone: presses are refused from now on, and nothing is left sounding or
    /// queued. The bank may be freed after this returns.
    pub fn detach(self: *Player) void {
        self.live.store(false, .release);
        self.queue.clear();
        self.mixer.reset();
        self.next.store(null, .release);
        self.retiring = null;
        self.bank = null;
        self.playing.store(null, .release);
    }

    // ---- The stream's owner, while fills run ----

    /// Offers `bank` (another family's voices at the stream's rate) to the audio thread: from its
    /// next `fill` on, what starts plays from it, and what was sounding fades out. The stream
    /// goes on. The bank before it must stay alive until `plays(bank)`: fills read it until that
    /// fade is done. One offer at a time: the next only after `plays(bank)`, or after `bank` was
    /// taken back (`withdraw`).
    pub fn change(self: *Player, bank: *const Bank) void {
        self.next.store(bank, .release);
    }

    /// Whether the audio thread reads `bank` and no other: it was attached with it, or took an
    /// offer of it and the voices of the bank before it have faded out. From then on no `fill`
    /// reads the bank before it.
    pub fn plays(self: *const Player, bank: *const Bank) bool {
        return self.playing.load(.acquire) == bank;
    }

    /// Takes back an offer of `bank` the audio thread has not taken (its callback does not run).
    /// True when it was taken back: the bank before it is still the one played, and `bank` was
    /// never read. False when the audio thread took it meanwhile: it reads `bank`, and the bank
    /// before it too until `plays(bank)`.
    pub fn withdraw(self: *Player, bank: *const Bank) bool {
        return self.next.cmpxchgStrong(bank, null, .acq_rel, .acquire) == null;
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

    // The voices started are counted as the callback starts them, not as they are queued: one
    // so far, and a press, a lift queued with it and a repeat tick make three more at the next
    // fill. What was refused is not counted.
    try testing.expectEqual(@as(u64, 1), player.voices.load(.monotonic));
    try testing.expect(player.play(@backingInt(Voice.base), 0.5));
    try testing.expect(player.playAfter(@backingInt(Voice.release), 0.5, 5.0));
    try testing.expect(player.repeatTick(0.0, false, 0.5));
    try testing.expectEqual(@as(u64, 1), player.voices.load(.monotonic));
    player.fill(&out, 2);
    try testing.expectEqual(@as(u64, 4), player.voices.load(.monotonic));
    player.fill(&out, 2);
    try testing.expectEqual(@as(u64, 4), player.voices.load(.monotonic));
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

test "KeyPlayer: another family's voices are taken at the start of the next fill, with the stream running" {
    var hand = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer hand.deinit(testing.allocator);
    var felt = try Bank.init(testing.allocator, 48_000, .felt, KeySynth.default_seed);
    defer felt.deinit(testing.allocator);
    const centre = KeyMixer.panGains(0.0).left;
    const hand_gain = KeyMixer.masterGain(.hand, .medium) * centre;
    const felt_gain = KeyMixer.masterGain(.felt, .medium) * centre;
    const fade: usize = KeyMixer.stealFadeFrames(48_000);

    var player = steadyPlayer();
    var out: [200 * 2]f32 = undefined;
    player.attach(&hand);
    try testing.expect(player.plays(&hand));
    try testing.expect(!player.plays(&felt));

    // A press rings from the hand's voices.
    try testing.expect(player.play(@backingInt(Voice.space), 0.5));
    player.fill(&out, 2);
    const hand_space = hand.samples(.space, 0);
    for (0..200) |i| try testing.expectApproxEqAbs(hand_space[i] * hand_gain, out[i * 2], 1e-7);

    // The felt's voices are offered. Until a fill runs, the hand's are the ones played: the
    // owner may not free them yet.
    player.change(&felt);
    try testing.expect(player.plays(&hand));
    try testing.expect(!player.plays(&felt));

    // The next fill takes them first. A burst shorter than the fade, as a phone gives them:
    // Space is not cut and not carried on in the felt's samples. It goes on in the hand's, down
    // the 2.5 ms ramp, at the gain it began with. A press queued before the fill plays the
    // felt's voice, at the felt's gain, from the burst's first frame.
    try testing.expect(player.play(@backingInt(Voice.base), 0.5));
    const felt_base = felt.samples(.base, 0);
    var burst: [48 * 2]f32 = undefined;
    var frame: usize = 0;
    while (frame < fade) {
        player.fill(&burst, 2);
        // Both banks are read while the fade lasts: neither is the only one, and the owner
        // frees nothing.
        const fading = frame + 48 < fade;
        try testing.expectEqual(!fading, player.plays(&felt));
        try testing.expect(!player.plays(&hand));
        for (0..48) |i| {
            const ramp: f32 = if (frame < fade) @as(f32, @floatFromInt(fade - frame)) / @as(f32, @floatFromInt(fade)) else 0.0;
            const want = hand_space[200 + frame] * hand_gain * ramp + felt_base[frame] * felt_gain;
            try testing.expectApproxEqAbs(want, burst[i * 2], 1e-6);
            frame += 1;
        }
    }
    try testing.expect(player.plays(&felt));
    try testing.expectEqual(@as(usize, 1), player.mixer.activeVoices());

    // The hand's voices are the owner's to free now. Scribbled over, they change nothing that
    // is heard: no fill reads them any more, and none keeps hold of them.
    @memset(hand.storage, 1.0);
    try testing.expectEqual(@as(?*const Bank, null), player.retiring);
    player.fill(&out, 2);
    for (0..200) |i| try testing.expectApproxEqAbs(felt_base[frame + i] * felt_gain, out[i * 2], 1e-7);
    try testing.expect(!player.withdraw(&felt));
    try testing.expect(player.plays(&felt));

    // A second change fades as the first did: Base, still ringing in the felt's samples, goes
    // down the ramp while the water's voices take over.
    var water = try Bank.init(testing.allocator, 48_000, .water, KeySynth.default_seed);
    defer water.deinit(testing.allocator);
    player.change(&water);
    player.fill(&burst, 2);
    try testing.expect(!player.plays(&water));
    for (0..48) |i| {
        const ramp = @as(f32, @floatFromInt(fade - i)) / @as(f32, @floatFromInt(fade));
        try testing.expectApproxEqAbs(felt_base[frame + 200 + i] * felt_gain * ramp, burst[i * 2], 1e-6);
    }
    player.fill(&out, 2);
    try testing.expect(player.plays(&water));
    // Back to the felt's, with nothing sounding, for what follows.
    player.change(&felt);
    player.fill(&burst, 2);
    try testing.expect(player.plays(&felt));

    // A press after the change is settled is the new family's from its first frame, with no
    // trace of the fade before it: here Enter, in the felt's samples at the felt's gain.
    try testing.expect(player.play(@backingInt(Voice.enter), 0.5));
    player.fill(&out, 2);
    const felt_enter = felt.samples(.enter, 0);
    const enter_gain = felt_gain * KeyMixer.dbToGain(Voice.enter.nominalLevelDb());
    for (0..200) |i| try testing.expectApproxEqAbs(felt_enter[i] * enter_gain, out[i * 2], 1e-6);
    // Let it ring out before what follows.
    for (0..30) |_| player.fill(&out, 2);
    try testing.expectEqual(@as(usize, 0), player.mixer.activeVoices());

    // With nothing sounding there is nothing to fade: the fill that takes the offer settles it.
    var quiet = steadyPlayer();
    quiet.attach(&felt);
    quiet.change(&water);
    quiet.fill(&burst, 2);
    try testing.expect(quiet.plays(&water));
    for (burst) |s| try testing.expectEqual(@as(f32, 0.0), s);

    // An offer no fill took can be taken back: the bank played stays, and the one offered was
    // never read.
    player.change(&water);
    try testing.expect(player.withdraw(&water));
    player.fill(&out, 2);
    try testing.expect(player.plays(&felt));
    try testing.expect(!player.withdraw(&water));

    // The stream going drops an offer with everything else: a callback that still came would
    // find no voices, not ones their owner is about to free. The next stream starts as attached.
    player.change(&water);
    player.detach();
    try testing.expect(!player.plays(&felt));
    try testing.expect(!player.plays(&water));
    out = @splat(0.5);
    player.fill(&out, 2);
    for (out) |s| try testing.expectEqual(@as(f32, 0.0), s);
    try testing.expect(!player.plays(&water));
    player.attach(&felt);
    player.fill(&out, 2);
    try testing.expect(player.plays(&felt));
    // And attaching drops an offer made to the stream before.
    player.change(&water);
    player.attach(&felt);
    player.fill(&out, 2);
    try testing.expect(player.plays(&felt));

    // The stream goes while a change still fades: the fade goes with it, and the next stream
    // reads only the bank it is attached with.
    try testing.expect(player.play(@backingInt(Voice.space), 0.5));
    player.fill(&burst, 2);
    player.change(&water);
    player.fill(&burst, 2);
    try testing.expect(!player.plays(&water));
    try testing.expect(!player.plays(&felt));
    try testing.expectEqual(@as(?*const Bank, &felt), player.retiring);
    player.detach();
    try testing.expectEqual(@as(?*const Bank, null), player.retiring);
    player.attach(&water);
    try testing.expect(player.plays(&water));
    player.fill(&burst, 2);
    for (burst) |s| try testing.expectEqual(@as(f32, 0.0), s);
    try testing.expect(player.plays(&water));

    // The same for a stream attached over one whose change still fades (its callback is gone):
    // nothing of the old fade is kept.
    try testing.expect(player.play(@backingInt(Voice.space), 0.5));
    player.fill(&burst, 2);
    player.change(&felt);
    player.fill(&burst, 2);
    try testing.expectEqual(@as(?*const Bank, &water), player.retiring);
    player.attach(&felt);
    try testing.expectEqual(@as(?*const Bank, null), player.retiring);
    try testing.expect(player.plays(&felt));
}

test "KeyPlayer: a press right after a change of a full mixer's voices is the new family's" {
    var hand = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer hand.deinit(testing.allocator);
    var felt = try Bank.init(testing.allocator, 48_000, .felt, KeySynth.default_seed);
    defer felt.deinit(testing.allocator);
    const felt_gain = KeyMixer.masterGain(.felt, .medium) * KeyMixer.panGains(0.0).left;
    const all_slots = KeyMixer.max_voices + KeyMixer.max_steal_tails;

    // Every slot sounding: sixteen voices and four fading out under them.
    var player = steadyPlayer();
    player.attach(&hand);
    var burst: [8 * 2]f32 = undefined;
    for (0..all_slots) |_| try testing.expect(player.play(@backingInt(Voice.space), 0.5));
    player.fill(&burst, 2);
    try testing.expectEqual(all_slots, player.mixer.activeVoices());

    // The voices change and a key is pressed with them: there is no free slot, so the press
    // takes the place of the fade nearest its end, and it reads the new bank, not the old one
    // that slot was reading.
    player.change(&felt);
    try testing.expect(player.play(@backingInt(Voice.nav), 0.5));
    var out: [200 * 2]f32 = undefined;
    player.fill(&out, 2);
    try testing.expect(player.plays(&felt));
    try testing.expectEqual(@as(usize, 1), player.mixer.activeVoices());
    // After the 120 frames of fade only the press sounds: the felt's Nav, whole.
    const nav = felt.samples(.nav, 0);
    for (120..200) |i| try testing.expectApproxEqAbs(nav[i] * felt_gain, out[i * 2], 1e-6);

    // An offer made while one is still fading is outside the owner's contract. Were it made,
    // nothing may read the bank that is dropped: every voice stops, and the last one offered is
    // the only one read.
    var water = try Bank.init(testing.allocator, 48_000, .water, KeySynth.default_seed);
    defer water.deinit(testing.allocator);
    var hasty = steadyPlayer();
    hasty.attach(&hand);
    try testing.expect(hasty.play(@backingInt(Voice.space), 0.5));
    hasty.fill(&burst, 2);
    hasty.change(&felt);
    hasty.fill(&burst, 2);
    try testing.expect(!hasty.plays(&felt));
    hasty.change(&water);
    hasty.fill(&burst, 2);
    try testing.expectEqual(@as(usize, 0), hasty.mixer.activeVoices());
    try testing.expect(hasty.plays(&water));
    try testing.expectEqual(@as(?*const Bank, null), hasty.retiring);
}

/// A stream's callback for a test: fills in bursts until told to stop, leaving the processor
/// to the other threads between them.
fn fillUntilStopped(player: *Player, stop: *std.atomic.Value(bool)) void {
    var out: [96 * 2]f32 = undefined;
    while (!stop.load(.acquire)) {
        player.fill(&out, 2);
        std.Thread.yield() catch {};
    }
}

/// A finger for a test: presses, and turns the volume, until told to stop.
fn pressUntilStopped(player: *Player, stop: *std.atomic.Value(bool)) void {
    var n: usize = 0;
    while (!stop.load(.acquire)) : (n += 1) {
        _ = player.play(@backingInt(Voice.space), 0.3);
        player.setVolume(if (n % 2 == 0) .loud else .soft);
        std.Thread.yield() catch {};
    }
}

test "KeyPlayer: the voices change while one thread fills and another presses" {
    // The three kinds of caller at once, as on a phone: the callback, a finger, and the stream's
    // owner changing the voices and freeing the old ones as soon as it may. Run under the
    // thread sanitizer too (the pull request check does): an order between the threads that is
    // weaker than it must be passes here on x86-64 and is reported there. The finger presses
    // without a pause, faster than the callback starts voices under the sanitizer: a callback
    // that emptied the queue before it rendered would never get to render, nor to take the
    // voices offered.
    var slots: [2]?Bank = .{ null, null };
    defer for (&slots) |*slot| if (slot.*) |*b| b.deinit(testing.allocator);
    var live: usize = 0;
    slots[0] = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    var player: Player = .{};
    player.attach(&slots[0].?);

    var stop = std.atomic.Value(bool).init(false);
    const callback = try std.Thread.spawn(.{}, fillUntilStopped, .{ &player, &stop });
    const finger = std.Thread.spawn(.{}, pressUntilStopped, .{ &player, &stop }) catch |err| {
        stop.store(true, .release);
        callback.join();
        return err;
    };
    // On every way out, a failed expectation too: the threads use `player`, which lives here.
    defer {
        stop.store(true, .release);
        callback.join();
        finger.join();
        player.detach();
    }

    for (0..12) |i| {
        const spare = 1 - live;
        slots[spare] = try Bank.init(testing.allocator, 48_000, KeySynth.Family.all[(i + 1) % KeySynth.Family.count], KeySynth.default_seed);
        const fresh = &slots[spare].?;
        player.change(fresh);
        // The callback takes it at its next run and is done with the old voices 2.5 ms of
        // sound later: far inside the ten seconds given, also under a sanitizer.
        const since = std.Io.Clock.boot.now(testing.io).toMilliseconds();
        while (!player.plays(fresh) and std.Io.Clock.boot.now(testing.io).toMilliseconds() - since < 10_000) {
            std.Thread.yield() catch {};
        }
        // Not taken though the callback runs: both banks stay whole for the threads still
        // running (they are freed once those have stopped), and the test fails.
        try testing.expect(player.plays(fresh));
        // Freed while the callback runs on: it reads only the new ones now.
        slots[live].?.deinit(testing.allocator);
        slots[live] = null;
        live = spare;
    }
}

test "KeyPlayer: a change fades out through one channel and through six as it does through two" {
    var hand = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer hand.deinit(testing.allocator);
    var felt = try Bank.init(testing.allocator, 48_000, .felt, KeySynth.default_seed);
    defer felt.deinit(testing.allocator);

    // The same press and the same change, heard through three layouts.
    var stereo: [300 * 2]f32 = undefined;
    var mono: [300]f32 = undefined;
    var six: [300 * 6]f32 = undefined;
    var players = [_]Player{ steadyPlayer(), steadyPlayer(), steadyPlayer() };
    for (&players) |*p| {
        p.attach(&hand);
        try testing.expect(p.play(@backingInt(Voice.space), 0.5));
    }
    players[0].fill(stereo[0 .. 100 * 2], 2);
    players[1].fill(mono[0..100], 1);
    players[2].fill(six[0 .. 100 * 6], 6);
    for (&players) |*p| p.change(&felt);
    players[0].fill(stereo[100 * 2 ..], 2);
    players[1].fill(mono[100..], 1);
    players[2].fill(six[100 * 6 ..], 6);
    // 200 frames hold the whole fade (120): each has settled.
    for (&players) |*p| try testing.expect(p.plays(&felt));

    var heard = false;
    for (0..300) |i| {
        const l = stereo[i * 2];
        const r = stereo[i * 2 + 1];
        if (i >= 100 and i < 220 and @abs(l) > 1e-3) heard = true;
        try testing.expectApproxEqAbs((l + r) * std.math.sqrt1_2, mono[i], 1e-6);
        try testing.expectEqual(l, six[i * 6]);
        try testing.expectEqual(r, six[i * 6 + 1]);
    }
    // The fade was there to be heard, and nothing is left after it.
    try testing.expect(heard);
    for (220..300) |i| try testing.expectEqual(@as(f32, 0.0), stereo[i * 2]);

    // No channels at all: nothing can fade, so what sounded stops and the change settles.
    var none = steadyPlayer();
    none.attach(&hand);
    try testing.expect(none.play(@backingInt(Voice.space), 0.5));
    none.fill(stereo[0..96], 2);
    none.change(&felt);
    none.fill(mono[0..7], 0);
    try testing.expect(none.plays(&felt));
    try testing.expectEqual(@as(usize, 0), none.mixer.activeVoices());
}

test "KeyPlayer: a lift queued with its press starts its time later, at the stream's rate" {
    for ([_]u32{ 48_000, 44_100 }) |rate| {
        var bank = try Bank.init(testing.allocator, rate, .hand, KeySynth.default_seed);
        defer bank.deinit(testing.allocator);
        const gain = KeyMixer.masterGain(.hand, .medium) * KeyMixer.panGains(0.0).left;
        const base = bank.samples(.base, 0);
        const release = bank.samples(.release, 0);
        // -10 dB under a press.
        const lift_gain = gain * KeyMixer.dbToGain(Voice.release.nominalLevelDb());

        var player = steadyPlayer();
        player.attach(&bank);
        try testing.expect(player.play(@backingInt(Voice.base), 0.5));
        try testing.expect(player.playAfter(@backingInt(Voice.release), 0.5, 10.0));
        const lift_at = rate / 100;

        var out: [96 * 2]f32 = undefined;
        var frame: usize = 0;
        for (0..8) |_| {
            player.fill(&out, 2);
            for (0..96) |i| {
                const lift = if (frame >= lift_at) release[frame - lift_at] * lift_gain else 0.0;
                try testing.expectApproxEqAbs(base[frame] * gain + lift, out[i * 2], 1e-6);
                frame += 1;
            }
        }
    }

    // An unknown voice and a repeat tick's code are refused later as they are at once.
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    var player = steadyPlayer();
    player.attach(&bank);
    try testing.expect(!player.playAfter(99, 0.5, 10.0));
    try testing.expect(!player.playAfter(@backingInt(Voice.tick_b), 0.5, 10.0));
    try testing.expectEqual(@as(usize, 0), player.mixer.activeVoices());
    // With no stream, so is everything.
    player.detach();
    try testing.expect(!player.playAfter(@backingInt(Voice.release), 0.5, 10.0));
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

// ---- Sounds asked for by when they are heard (#386) ----

/// The ns 48 kHz takes for `frames` frames, as `place` rounds it.
fn ns48(frames: i64) i64 {
    return @divFloor(frames * std.time.ns_per_s, 48_000);
}

test "KeyPlayer: place and heardAt" {
    // Due 100 frames into the buffer: 100 frames in, heard where frame 100 is.
    try testing.expectEqual(Placed{ .wait = 100, .heard_ns = 5_000 + ns48(100) }, place(5_000 + ns48(100), 5_000, 48_000));
    // Rounded to the nearest frame: half a frame late rounds up.
    try testing.expectEqual(@as(u32, 1), place(1_000 + 10_417, 1_000, 48_000).wait);
    try testing.expectEqual(@as(u32, 0), place(1_000 + 10_416, 1_000, 48_000).wait);
    // Due at the buffer's first frame, or before it: with it, late.
    try testing.expectEqual(Placed{ .wait = 0, .heard_ns = 7_000 }, place(7_000, 7_000, 48_000));
    try testing.expectEqual(Placed{ .wait = 0, .heard_ns = 7_000 }, place(-9_000, 7_000, 48_000));
    // Too far ahead: as far as `max_ahead_ns`.
    try testing.expectEqual(@as(u32, 48_000), place(std.math.maxInt(i64), 0, 48_000).wait);
    // No rate: with the buffer.
    try testing.expectEqual(Placed{ .wait = 0, .heard_ns = 3 }, place(9, 3, 0));

    // A stream that heard frame 480 at 1 s hears frame 960 10 ms later, and frame 0 10 ms before.
    try testing.expectEqual(@as(i64, std.time.ns_per_s + 10 * std.time.ns_per_ms), heardAt(960, 480, std.time.ns_per_s, 48_000));
    try testing.expectEqual(@as(i64, std.time.ns_per_s - 10 * std.time.ns_per_ms), heardAt(0, 480, std.time.ns_per_s, 48_000));
    try testing.expectEqual(@as(i64, 42), heardAt(960, 480, 42, 0));
    try testing.expectEqual(@as(i64, std.math.maxInt(i64)), heardAt(std.math.maxInt(i64), 0, std.math.maxInt(i64) - 1, 48_000));
}

test "KeyPlayer: an unmeasured sound starts the frame it is due without recording its onset" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    var player = steadyPlayer();
    player.attach(&bank);

    const first: i64 = 1_000 * std.time.ns_per_ms;
    const at = first + ns48(100);
    try testing.expect(player.playAt(@backingInt(Voice.base), 0.5, at));
    var out: [200 * 2]f32 = undefined;
    player.fillAt(&out, 2, first);

    var reference = Mixer.init(.{ .vary = false });
    const info = reference.trigger(.base, KeyMixer.panForPosition(0.5));
    const src = bank.samples(.base, 0);
    for (0..100) |i| try testing.expectEqual(@as(f32, 0.0), out[i * 2]);
    for (100..200) |i| {
        try testing.expectApproxEqAbs(src[i - 100] * info.gain_left, out[i * 2], 1e-6);
        try testing.expectApproxEqAbs(src[i - 100] * info.gain_right, out[i * 2 + 1], 1e-6);
    }
    try testing.expectEqual(@as(u64, 1), player.voices.load(.monotonic));

    var kept: [onset_slots]Onset = undefined;
    try testing.expectEqual(@as(usize, 0), player.onsetsInto(&kept));
}

test "KeyPlayer: a sound due past this buffer starts in a later one, one due already with this one" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    var player = steadyPlayer();
    player.attach(&bank);
    const src = bank.samples(.esc, 0);
    const gain = Mixer.init(.{ .vary = false }).master_gain * KeyMixer.dbToGain(Voice.esc.nominalLevelDb()) * KeyMixer.panGains(0.0).left;

    var out: [200 * 2]f32 = undefined;
    const first: i64 = 5_000 * std.time.ns_per_ms;
    // 300 frames ahead: nothing in this buffer, the voice 100 frames into the next.
    try testing.expect(player.playAt(@backingInt(Voice.esc), 0.5, first + ns48(300)));
    player.fillAt(&out, 2, first);
    for (out) |s| try testing.expectEqual(@as(f32, 0.0), s);
    player.fillAt(&out, 2, first + ns48(200));
    for (0..100) |i| try testing.expectEqual(@as(f32, 0.0), out[i * 2]);
    for (100..200) |i| try testing.expectApproxEqAbs(src[i - 100] * gain, out[i * 2], 1e-6);

    // Due 2 ms before this buffer is heard: it starts with it, and is kept as heard then, late.
    var late = steadyPlayer();
    late.attach(&bank);
    late.record_onsets = true;
    try testing.expect(late.playAt(@backingInt(Voice.esc), 0.5, first - 2 * std.time.ns_per_ms));
    late.fillAt(&out, 2, first);
    for (0..200) |i| try testing.expectApproxEqAbs(src[i] * gain, out[i * 2], 1e-6);
    var kept: [onset_slots]Onset = undefined;
    try testing.expectEqual(@as(usize, 1), late.onsetsInto(&kept));
    try testing.expectEqual(Onset{ .asked = first - 2 * std.time.ns_per_ms, .heard = first }, kept[0]);

    // A stream that cannot say when its buffer is heard starts the sound with it, heard unknown.
    var unsaid = steadyPlayer();
    unsaid.attach(&bank);
    unsaid.record_onsets = true;
    try testing.expect(unsaid.playAt(@backingInt(Voice.esc), 0.5, first + ns48(50)));
    unsaid.fillAt(&out, 2, null);
    try testing.expectApproxEqAbs(src[0] * gain, out[0], 1e-6);
    try testing.expectEqual(@as(usize, 1), unsaid.onsetsInto(&kept));
    try testing.expectEqual(unknown_heard, kept[0].heard);

    // With no stream, a sound asked for by time is refused like any other.
    var closed = steadyPlayer();
    try testing.expect(!closed.playAt(@backingInt(Voice.esc), 0.5, first));
    try testing.expect(!closed.repeatTickAt(0.0, false, 0.5, first));
    try testing.expect(!closed.playAt(@backingInt(Voice.tick_a), 0.5, first));
}

test "KeyPlayer: a repeat tick asked for by time keeps its level curve and starts on its beat" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    var player = steadyPlayer();
    player.attach(&bank);
    const first: i64 = 9_000 * std.time.ns_per_ms;
    try testing.expect(player.repeatTickAt(600.0, true, 0.5, first + ns48(40)));
    var out: [300 * 2]f32 = undefined;
    player.fillAt(&out, 2, first);
    const gain = KeyMixer.default_master_gain * KeyMixer.repeatGain(600.0) * KeyMixer.panGains(0.0).left;
    for (0..40) |i| try testing.expectEqual(@as(f32, 0.0), out[i * 2]);
    for (bank.samples(.tick_b, 0)[0..200], 40..) |s, i| try testing.expectApproxEqAbs(s * gain, out[i * 2], 1e-6);
    var kept: [onset_slots]Onset = undefined;
    try testing.expectEqual(@as(usize, 0), player.onsetsInto(&kept));
}

test "KeyPlayer: while silent every frame is silence, however loud, and the voices are still started and placed" {
    var bank = try Bank.init(testing.allocator, 48_000, .blue, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    const first: i64 = 2_000 * std.time.ns_per_ms;
    for ([_]usize{ 1, 2, 6 }) |channels| {
        var player = steadyPlayer();
        player.attach(&bank);
        player.setVolume(.loud);
        player.setSilent(true);
        player.record_onsets = true;
        try testing.expect(player.play(@backingInt(Voice.esc), 0.0));
        try testing.expect(player.playAt(@backingInt(Voice.enter), 1.0, first + ns48(10)));
        try testing.expect(player.repeatTickAt(0.0, false, 0.5, first));
        try testing.expect(player.playAfter(@backingInt(Voice.release), 0.5, 1.0));

        var out: [700 * 6]f32 = @splat(0.5);
        const buffer = out[0 .. 700 * channels];
        player.fillAt(buffer, channels, first);
        for (buffer) |s| try testing.expectEqual(@as(f32, 0.0), s);
        try testing.expectEqual(@as(u64, 4), player.voices.load(.monotonic));
        try testing.expect(player.mixer.activeVoices() > 0);
        var kept: [onset_slots]Onset = undefined;
        try testing.expectEqual(@as(usize, 2), player.onsetsInto(&kept));

        // Silent through any number of fills and any volume.
        player.setVolume(.loud);
        player.fillAt(buffer, channels, first + ns48(700));
        for (buffer) |s| try testing.expectEqual(@as(f32, 0.0), s);

        // Let go of silence: what still sounds is heard again.
        player.setSilent(false);
        player.fillAt(buffer, channels, first + ns48(1400));
        var heard = false;
        for (buffer) |s| heard = heard or s != 0.0;
        try testing.expect(heard);
    }
}

test "KeyPlayer: the last sounds asked for by time are kept, the oldest given up first" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    var player = steadyPlayer();
    player.attach(&bank);
    player.record_onsets = true;
    var out: [64 * 2]f32 = undefined;
    const first: i64 = 1 * std.time.ns_per_s;
    for (0..onset_slots + 5) |i| {
        try testing.expect(player.playAt(@backingInt(Voice.base), 0.5, first + @as(i64, @intCast(i))));
        player.fillAt(&out, 2, first);
    }
    var kept: [onset_slots + 8]Onset = undefined;
    const n = player.onsetsInto(&kept);
    try testing.expectEqual(onset_slots, n);
    var lowest: i64 = std.math.maxInt(i64);
    for (kept[0..n]) |o| lowest = @min(lowest, o.asked);
    try testing.expectEqual(first + 5, lowest);
    // A smaller room takes what fits.
    var two: [2]Onset = undefined;
    try testing.expectEqual(@as(usize, 2), player.onsetsInto(&two));
}

test "KeyPlayer: a sound placed against a first frame as far off as a timestamp can be starts as far ahead as any" {
    const min = std.math.minInt(i64);
    const max = std.math.maxInt(i64);
    const far = place(max, min, 48_000);
    try std.testing.expectEqual(@as(u32, 48_000), far.wait);
    try std.testing.expectEqual(min + std.time.ns_per_s, far.heard_ns);
    try std.testing.expectEqual(place(max_ahead_ns, 0, 48_000), place(max, 0, 48_000));
    try std.testing.expectEqual(@as(u32, 0), place(min, max, 48_000).wait);
}

test "KeyPlayer: silence set while a voice rings, and over voices placed buffers ahead, writes only zeros until it is let go" {
    var bank = try Bank.init(testing.allocator, 48_000, .blue, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    const first: i64 = 3_000 * std.time.ns_per_ms;
    const frames = 256;
    for ([_]usize{ 1, 2, 6 }) |channels| {
        var player = steadyPlayer();
        player.attach(&bank);
        player.setVolume(.loud);
        var out: [frames * 6]f32 = undefined;
        const buffer = out[0 .. frames * channels];
        // A voice rings, and is heard.
        try testing.expect(player.play(@backingInt(Voice.enter), 0.5));
        player.fillAt(buffer, channels, first);
        var heard = false;
        for (buffer) |s| heard = heard or s != 0.0;
        try testing.expect(heard);
        // Then a press placed three buffers on and a repeat tick two on, both to start under the silence.
        player.record_onsets = true;
        try testing.expect(player.playAt(@backingInt(Voice.esc), 0.0, first + ns48(frames * 3 + 10)));
        try testing.expect(player.repeatTickAt(0.0, false, 1.0, first + ns48(frames * 2 + 5)));
        player.setSilent(true);
        var i: i64 = 1;
        while (i <= 8) : (i += 1) {
            @memset(buffer, 0.5);
            player.fillAt(buffer, channels, first + ns48(frames * i));
            for (buffer) |s| try testing.expectEqual(@as(f32, 0.0), s);
        }
        // All three started and still ring under the silence; the two by time were placed.
        try testing.expectEqual(@as(u64, 3), player.voices.load(.monotonic));
        try testing.expect(player.mixer.activeVoices() > 0);
        var kept: [onset_slots]Onset = undefined;
        try testing.expectEqual(@as(usize, 2), player.onsetsInto(&kept));
        // Let go: what still rings is heard again.
        player.setSilent(false);
        player.fillAt(buffer, channels, first + ns48(frames * 9));
        heard = false;
        for (buffer) |s| heard = heard or s != 0.0;
        try testing.expect(heard);
    }
}
