//! Polyphonic key-sound mixer for the key bar (#385). Pure Zig (std only), zero heap
//! allocations and zero internal pointers, so `render` is fit for a real-time audio callback
//! (`KeyStream.zig` in phase 2).
//!
//! Threading contract: every method is called from ONE thread, the audio thread. `Mixer` has no
//! locking, and `trigger*` and `render` share the slots, the variant counters and the PRNG, so a
//! `trigger` on one thread racing a `render` on another reads half-written slots. Phase 2 hands
//! trigger requests to the audio thread through a lock-free single-producer single-consumer
//! queue and drains it at the top of the callback, before `render`. The same goes for
//! `setMasterGain`, `setVary` and `reset`.
//!
//! The `Bank` is only borrowed for the length of a `render` call, and it has no locking either:
//! it must stay alive and unchanged while a `render` may be running. To replace it for one of
//! another sample rate, stop the stream first and call `reset`: voices still sounding would be
//! cut or play at the wrong pitch. To replace it for another family's at the same rate while the
//! stream runs, call `retire` and render with `renderWith`, passing the old bank until
//! `retiring` is false: the voices that began on the old bank fade out on it over
//! `steal_fade_ms`, and new ones play from the new (`KeyPlayer.zig` does this).
//!
//! Manages overlapping voice slots, per-voice nominal gains, the overall gain of a sound family
//! at the volume the owner picked (`masterGain`), equal-power stereo panning clamped to ±20% by
//! the key's horizontal position on the bar, ±1.5% playback rate variation (linear
//! interpolation), ±1.5 dB per-play level variation, strict round-robin alternation between each
//! voice's two pre-rendered variants, the held-key repeat level curve (-16 dB easing to -24 dB
//! over ~0.6 s), and a short fade-out for the oldest voice when a new one arrives with
//! `max_voices` already playing.
const std = @import("std");
const KeySynth = @import("KeySynth.zig");

pub const Voice = KeySynth.Voice;
pub const Family = KeySynth.Family;
pub const Bank = KeySynth.Bank;

/// Maximum number of simultaneously playing voices. When full, a new trigger takes over from the
/// oldest playing voice so fresh key presses are never dropped. The voice taken over does not stop
/// dead (a click): it fades out over `steal_fade_ms` while the new one starts at once.
pub const max_voices: usize = 16;

/// Length in milliseconds of the linear fade-out of a voice that was taken over.
pub const steal_fade_ms: f32 = 2.5;

/// How many taken-over voices can be fading out at the same time, on top of `max_voices`. Past
/// this (five or more take-overs within `steal_fade_ms`, or a press just after a full mixer's
/// bank was retired), the fade nearest its end is cut.
pub const max_steal_tails: usize = 4;

/// Maximum stereo pan magnitude (±20% from centre).
pub const max_pan: f32 = 0.2;

/// Maximum per-play playback rate deviation (±1.5%).
pub const rate_jitter_max: f32 = 0.015;

/// Maximum per-play level deviation in dB (±1.5 dB).
pub const level_jitter_db_max: f32 = 1.5;

/// Repeat tick level curve: starts at the ticks' own level, -16 dB, and eases 8 dB down to
/// -24 dB over 600 ms (~0.6 s).
pub const repeat_start_db: f32 = -16.0;
pub const repeat_end_db: f32 = -24.0;
pub const repeat_ease_ms: f32 = 600.0;

/// Default interval between held-key repeat ticks in milliseconds: the app's
/// `KeyRepeatIntervalMillis`. Only `triggerRepeat` assumes it; a caller with the real repeat clock
/// uses `triggerRepeatAt`.
pub const repeat_interval_ms: u32 = 60;

/// How loud the owner wants the key sounds (Settings, Key sounds). The names are the stored
/// setting's values and the codes cross JNI: neither may change once shipped.
pub const Volume = enum(u8) {
    soft = 0,
    medium = 1,
    loud = 2,

    /// All volumes in enum order, quietest first.
    pub const all: []const Volume = std.enums.values(Volume);

    /// Total number of volumes.
    pub const count: usize = all.len;

    /// The volume a new installation plays at.
    pub const default: Volume = .medium;

    /// Decodes a JNI integer volume code, returning null for any unknown value.
    pub fn fromCode(code: i32) ?Volume {
        return std.enums.fromInt(Volume, code);
    }

    /// The volume stored under `name` (the enum's own names), or null for any other text.
    pub fn fromName(name: []const u8) ?Volume {
        return std.meta.stringToEnum(Volume, name);
    }

    /// The volume the setting `name` picks: the one of that name, and the default for a text
    /// that names none.
    pub fn ofSetting(name: []const u8) Volume {
        return fromName(name) orelse default;
    }

    /// This volume in dB on the level control of the design's Sound board, where the owner
    /// found the three by ear (2026-11-30): 0 dB there is the gain `board_gain`. The steps are
    /// 6 dB apart; the board's old "quiet", -6 dB, was already loud to the owner.
    pub fn levelDb(self: Volume) f32 {
        return switch (self) {
            .soft => -18.0,
            .medium => -12.0,
            .loud => -6.0,
        };
    }
};

/// The Sound board's gain at 0 dB on its level control: it plays a voice at
/// `0.48 × 10^(dB / 20)`. The volumes are levels on that scale.
pub const board_gain: f32 = 0.48;

/// The overall gain `family` plays with at `volume`, as the Sound board plays it:
/// `board_gain × 10^((volume + trim) / 20)`. The family's trim makes every family as loud as the
/// others at one volume (`KeySynth.Family.trimDb`). A table lookup, fit for the audio thread.
pub fn masterGain(family: Family, volume: Volume) f32 {
    return master_gains[@backingInt(family)][@backingInt(volume)];
}

const master_gains: [Family.count][Volume.count]f32 = gains: {
    // `pow`, eighteen times over, takes more steps at compile time than the default allows.
    @setEvalBranchQuota(20_000);
    var table: [Family.count][Volume.count]f32 = undefined;
    for (Family.all) |family| {
        for (Volume.all) |volume| {
            const db: f64 = @as(f64, volume.levelDb()) + @as(f64, family.trimDb());
            table[@backingInt(family)][@backingInt(volume)] = @floatCast(@as(f64, board_gain) * std.math.pow(f64, 10.0, db / 20.0));
        }
    }
    break :gains table;
};

/// The overall gain of a mixer nobody set one for: the default family at the default volume.
pub const default_master_gain: f32 = master_gains[@backingInt(Family.default)][@backingInt(Volume.default)];

/// Upper bound on `master_gain` (+12 dB) so extreme inputs cannot overflow into inf/NaN.
pub const max_master_gain: f32 = 4.0;

/// Upper bound on a trigger's level in dB, for the same reason (`triggerAtLevel` takes any f32).
pub const max_level_db: f32 = 12.0;

/// Default deterministic PRNG seed for per-play rate and level variation.
pub const default_seed: u32 = 0x5EED_0385;

/// Stereo channel gains returned by equal-power panning.
pub const PanGains = struct {
    left: f32,
    right: f32,
};

/// Configuration for `Mixer.init`.
pub const Config = struct {
    /// Overall linear output gain applied to every voice (default `default_master_gain`).
    master_gain: f32 = default_master_gain,
    /// Deterministic seed for per-play rate and level variation.
    seed: u32 = default_seed,
    /// When true (default), every play varies playback rate ±1.5% and level ±1.5 dB.
    vary: bool = true,
};

/// Snapshot of the resolved parameters chosen for one triggered voice.
pub const TriggerInfo = struct {
    voice: Voice,
    variant: u1,
    rate: f32,
    level_db: f32,
    jitter_db: f32,
    pan: f32,
    gain_left: f32,
    gain_right: f32,
};

/// Converts decibels to a linear amplitude multiplier (`10^(db / 20)`).
pub fn dbToGain(db: f32) f32 {
    if (!std.math.isFinite(db)) return 0.0;
    return @floatCast(std.math.pow(f64, 10.0, @as(f64, db) / 20.0));
}

/// Clamps a stereo pan value to the allowed `[-max_pan, +max_pan]` (±20%) range. Non-finite
/// inputs centre to 0.
pub fn clampPan(pan: f32) f32 {
    if (!std.math.isFinite(pan)) return 0.0;
    return std.math.clamp(pan, -max_pan, max_pan);
}

/// Maps a key's normalized horizontal position on the bar (`0.0` = left edge, `0.5` = centre,
/// `1.0` = right edge) to a stereo pan in `[-0.2, +0.2]`. Non-finite inputs centre to 0.
pub fn panForPosition(normalized_x: f32) f32 {
    if (!std.math.isFinite(normalized_x)) return 0.0;
    const clamped = std.math.clamp(normalized_x, 0.0, 1.0);
    return (clamped - 0.5) * (2.0 * max_pan);
}

/// Equal-power stereo panning gains (`left^2 + right^2 == 1.0`) for `pan`, clamped to ±20%.
/// Matches Web Audio `StereoPannerNode` for mono inputs: `angle = (p + 1) * pi / 4`,
/// `left = cos(angle)`, `right = sin(angle)`.
pub fn panGains(pan: f32) PanGains {
    const p: f64 = clampPan(pan);
    const angle = (p + 1.0) * (std.math.pi * 0.25);
    return .{
        .left = @floatCast(@cos(angle)),
        .right = @floatCast(@sin(angle)),
    };
}

/// Repeat tick level in dB as a function of elapsed repeat time in milliseconds. Starts at
/// -16 dB at 0 ms and eases monotonically (linear in dB, exponential in linear amplitude) to
/// -24 dB at 600 ms (~0.6 s), holding at -24 dB thereafter (also for +inf). NaN and negative
/// times count as 0 ms.
pub fn repeatLevelDb(elapsed_ms: f32) f32 {
    if (std.math.isNan(elapsed_ms) or elapsed_ms <= 0.0) return repeat_start_db;
    if (elapsed_ms >= repeat_ease_ms) return repeat_end_db;
    const t = elapsed_ms / repeat_ease_ms;
    return repeat_start_db + (repeat_end_db - repeat_start_db) * t;
}

/// Repeat tick linear gain for `elapsed_ms` milliseconds of holding.
pub fn repeatGain(elapsed_ms: f32) f32 {
    return dbToGain(repeatLevelDb(elapsed_ms));
}

/// The frames `ms` milliseconds come to at `sample_rate`, for `Mixer.triggerAfter`: none for a
/// time that is negative or not a number, and no more than a minute's worth.
pub fn delayFrames(sample_rate: u32, ms: f32) u32 {
    if (!(ms > 0.0)) return 0;
    const frames = @round(@as(f64, @floatFromInt(sample_rate)) * @min(@as(f64, ms), 60_000.0) / 1000.0);
    return @intFromFloat(frames);
}

/// Number of frames of the take-over fade (`steal_fade_ms`) at `sample_rate`, at least 1.
pub fn stealFadeFrames(sample_rate: u32) u32 {
    const frames = @round(@as(f64, @floatFromInt(sample_rate)) * @as(f64, steal_fade_ms) / 1000.0);
    return @max(1, @as(u32, @intFromFloat(frames)));
}

/// Stateful polyphonic mixer that renders triggered voices into interleaved stereo f32 buffers.
/// Single-threaded: all methods must run on one thread (the audio callback thread in phase 2;
/// enqueue triggers from JNI/UI threads via a lock-free SPSC queue drained before `render`).
pub const Mixer = struct {
    slots: [max_voices + max_steal_tails]Slot = @splat(.{}),
    next_variant: [Voice.count]u1 = @splat(0),
    next_order: u64 = 1,
    master_gain: f32 = default_master_gain,
    vary: bool = true,
    rng: Prng = Prng.init(default_seed),

    const Slot = struct {
        active: bool = false,
        order: u64 = 0,
        voice: Voice = .base,
        variant: u1 = 0,
        pos: f64 = 0.0,
        rate: f64 = 1.0,
        gain_left: f32 = 0.0,
        gain_right: f32 = 0.0,
        /// Set when a newer voice took this one's place, or its bank was retired: it fades out
        /// and then stops.
        fading: bool = false,
        /// Set by `retire`: the voice began on the bank before the one played now, and reads its
        /// samples from there while it fades.
        old: bool = false,
        /// Frames of silence still to come before the voice starts (`triggerAfter`).
        wait: u32 = 0,
        /// Frames of the fade already rendered.
        fade_pos: u32 = 0,
    };

    /// Creates an idle mixer with `config`.
    pub fn init(config: Config) Mixer {
        return .{
            .master_gain = sanitizeGain(config.master_gain),
            .vary = config.vary,
            .rng = Prng.init(config.seed),
        };
    }

    /// Sets the overall linear output gain, within `[0, max_master_gain]` (NaN counts as 0).
    pub fn setMasterGain(self: *Mixer, gain: f32) void {
        self.master_gain = sanitizeGain(gain);
    }

    /// Enables or disables per-play rate (±1.5%) and level (±1.5 dB) variation.
    pub fn setVary(self: *Mixer, vary: bool) void {
        self.vary = vary;
    }

    /// Immediately silences all currently playing voices without changing configuration.
    pub fn reset(self: *Mixer) void {
        self.slots = @splat(.{});
    }

    /// The bank is about to be replaced by another family's at the same rate: every voice that
    /// sounds starts fading out, as one that was taken over does, and goes on reading the bank
    /// it began on, which `renderWith` is passed as `previous` until `retiring` is false.
    pub fn retire(self: *Mixer) void {
        for (&self.slots) |*slot| {
            if (!slot.active) continue;
            // One that has not started yet has nothing to fade: it starts on the new bank.
            if (slot.wait > 0) continue;
            // One already fading keeps its place in its fade.
            slot.fading = true;
            slot.old = true;
        }
    }

    /// Whether a voice that began on a retired bank still fades: that bank is still read.
    pub fn retiring(self: *const Mixer) bool {
        for (self.slots) |slot| {
            if (slot.active and slot.old) return true;
        }
        return false;
    }

    /// Returns the number of voices still sounding, including taken-over voices that are fading
    /// out (so at most `max_voices + max_steal_tails`). Zero means `render` writes silence.
    pub fn activeVoices(self: *const Mixer) usize {
        var count: usize = 0;
        for (self.slots) |slot| {
            if (slot.active) count += 1;
        }
        return count;
    }

    /// Triggers `voice` at its nominal level and stereo `pan` (clamped to ±20%).
    pub fn trigger(self: *Mixer, voice: Voice, pan: f32) TriggerInfo {
        return self.triggerAtLevel(voice, voice.nominalLevelDb(), pan);
    }

    /// Triggers `voice` as `trigger` does, to start `delay_frames` frames into the next `render`
    /// instead of at its first frame: a lift scheduled with its press.
    pub fn triggerAfter(self: *Mixer, voice: Voice, pan: f32, delay_frames: u32) TriggerInfo {
        return self.start(voice, voice.nominalLevelDb(), pan, delay_frames);
    }

    /// Triggers a held-key repeat tick by 0-based `repeat_index` at `repeat_interval_ms` spacing,
    /// alternating `tick_a` (even) and `tick_b` (odd) along the repeat level curve.
    pub fn triggerRepeat(self: *Mixer, repeat_index: u32, pan: f32) TriggerInfo {
        const alternate_b = (repeat_index & 1) == 1;
        // In f32 so that a huge index cannot overflow; the curve holds past `repeat_ease_ms`.
        const elapsed_ms = @as(f32, @floatFromInt(repeat_index)) *
            @as(f32, @floatFromInt(repeat_interval_ms));
        return self.triggerRepeatAt(elapsed_ms, alternate_b, pan);
    }

    /// Triggers a held-key repeat tick at an explicit `elapsed_ms` hold duration, choosing
    /// `tick_b` when `alternate_b` is true and `tick_a` otherwise.
    pub fn triggerRepeatAt(self: *Mixer, elapsed_ms: f32, alternate_b: bool, pan: f32) TriggerInfo {
        return self.triggerRepeatAfter(elapsed_ms, alternate_b, pan, 0);
    }

    /// `triggerRepeatAt`, with `delay_frames` of silence before the tick starts: a tick placed
    /// on its hold's beat (#386).
    pub fn triggerRepeatAfter(self: *Mixer, elapsed_ms: f32, alternate_b: bool, pan: f32, delay_frames: u32) TriggerInfo {
        const voice: Voice = if (alternate_b) .tick_b else .tick_a;
        return self.start(voice, repeatLevelDb(elapsed_ms), pan, delay_frames);
    }

    /// Triggers `voice` at an explicit nominal `level_db` (at most `max_level_db`; -inf is
    /// silence; NaN falls back to the table level) and stereo `pan` (clamped to ±20%). Alternates
    /// between the voice's two pre-rendered variants and applies per-play pitch/level variation
    /// when `self.vary` is true. The voice starts at the first frame of the next `render`.
    pub fn triggerAtLevel(self: *Mixer, voice: Voice, level_db: f32, pan: f32) TriggerInfo {
        return self.start(voice, level_db, pan, 0);
    }

    /// `triggerAtLevel`, with `wait` frames of silence before the voice starts.
    fn start(self: *Mixer, voice: Voice, level_db: f32, pan: f32, wait: u32) TriggerInfo {
        const vi = @backingInt(voice);
        const variant = self.next_variant[vi];
        self.next_variant[vi] ^= 1;

        const clean_db = if (std.math.isNan(level_db))
            voice.nominalLevelDb()
        else
            @min(level_db, max_level_db);
        const rate: f32 = if (self.vary)
            1.0 + self.rng.uniformSigned() * rate_jitter_max
        else
            1.0;
        const jitter_db: f32 = if (self.vary)
            self.rng.uniformSigned() * level_jitter_db_max
        else
            0.0;

        const clamped_pan = clampPan(pan);
        const pg = panGains(clamped_pan);
        const voice_gain = self.master_gain * dbToGain(clean_db + jitter_db);
        const gain_left = voice_gain * pg.left;
        const gain_right = voice_gain * pg.right;

        const slot = self.acquireSlot();
        slot.* = .{
            .active = true,
            .order = self.next_order,
            .voice = voice,
            .variant = variant,
            .pos = 0.0,
            .rate = rate,
            .gain_left = gain_left,
            .gain_right = gain_right,
            .wait = wait,
        };
        self.next_order +%= 1;

        return .{
            .voice = voice,
            .variant = variant,
            .rate = rate,
            .level_db = clean_db,
            .jitter_db = jitter_db,
            .pan = clamped_pan,
            .gain_left = gain_left,
            .gain_right = gain_right,
        };
    }

    /// Fills `out` with interleaved stereo f32 frames (`[L0, R0, L1, R1, ...]`) mixed from all
    /// active voices using buffers from `bank`. Overwrites any prior contents of `out`, clamps
    /// each output sample to `[-1.0, 1.0]` (a non-finite one becomes 0), and returns the number
    /// of stereo frames written (`out.len / 2`): always the whole buffer, silence included. If
    /// `out.len` is odd, the trailing sample is zeroed.
    pub fn render(self: *Mixer, bank: *const Bank, out: []f32) usize {
        return self.renderWith(bank, null, out);
    }

    /// `render`, with the bank that was retired (`retire`) for the voices still fading out on it;
    /// null when there is none, and such a voice then stops at once. Both banks are of the same
    /// sample rate.
    pub fn renderWith(self: *Mixer, bank: *const Bank, previous: ?*const Bank, out: []f32) usize {
        @memset(out, 0.0);
        const frames = out.len / 2;
        if (frames == 0) return 0;

        const fade_frames = stealFadeFrames(bank.sample_rate);
        const fade_frames_f: f32 = @floatFromInt(fade_frames);

        var any_active = false;
        for (&self.slots) |*slot| {
            if (!slot.active) continue;
            const source = if (slot.old) previous orelse {
                slot.active = false;
                continue;
            } else bank;
            const buf = source.samples(slot.voice, slot.variant);
            if (buf.len == 0 or (slot.fading and slot.fade_pos >= fade_frames)) {
                slot.active = false;
                continue;
            }
            any_active = true;
            // A voice that waits lets its frames of silence go by first.
            const first: usize = @min(slot.wait, frames);
            slot.wait -= @intCast(first);
            const len_f: f64 = @floatFromInt(buf.len);
            for (first..frames) |frame| {
                const idx: usize = @intFromFloat(slot.pos);
                if (idx >= buf.len) {
                    slot.active = false;
                    break;
                }
                const frac: f32 = @floatCast(slot.pos - @as(f64, @floatFromInt(idx)));
                const s0 = buf[idx];
                const s1 = if (idx + 1 < buf.len) buf[idx + 1] else 0.0;
                var sample = s0 + (s1 - s0) * frac;
                if (slot.fading) {
                    // A taken-over voice: a linear ramp from full level down to silence.
                    sample *= @as(f32, @floatFromInt(fade_frames - slot.fade_pos)) / fade_frames_f;
                    slot.fade_pos += 1;
                }
                out[frame * 2] += sample * slot.gain_left;
                out[frame * 2 + 1] += sample * slot.gain_right;
                slot.pos += slot.rate;
                if (slot.pos >= len_f or (slot.fading and slot.fade_pos >= fade_frames)) {
                    slot.active = false;
                    break;
                }
            }
        }

        if (any_active) {
            for (out[0 .. frames * 2]) |*s| {
                s.* = if (std.math.isFinite(s.*)) std.math.clamp(s.*, -1.0, 1.0) else 0.0;
            }
        }
        return frames;
    }

    /// Picks the slot for a new voice. With `max_voices` already playing, the oldest of them
    /// starts fading out and stays in its slot; the new voice goes to a free slot, or, when
    /// `max_steal_tails` fades are already running, replaces the fade nearest its end.
    fn acquireSlot(self: *Mixer) *Slot {
        var free: ?usize = null;
        var playing: usize = 0;
        var oldest: usize = 0;
        var oldest_order: u64 = std.math.maxInt(u64);
        var tail: ?usize = null;
        var tail_pos: u32 = 0;
        for (&self.slots, 0..) |*slot, i| {
            if (!slot.active) {
                if (free == null) free = i;
            } else if (slot.fading) {
                if (tail == null or slot.fade_pos > tail_pos) {
                    tail = i;
                    tail_pos = slot.fade_pos;
                }
            } else {
                playing += 1;
                if (slot.order < oldest_order) {
                    oldest_order = slot.order;
                    oldest = i;
                }
            }
        }
        // A playing slot's `fade_pos` is still 0: `triggerAtLevel` wrote the whole slot.
        if (playing >= max_voices) self.slots[oldest].fading = true;
        // With fewer than `max_voices` playing a free slot exists, unless a retired bank left
        // more than `max_steal_tails` slots fading: then the fade nearest its end makes room.
        // `oldest` is a fallback that cannot be reached: with no free slot and no fade, every
        // slot plays, which is more than `max_voices`.
        return &self.slots[free orelse tail orelse oldest];
    }
};

fn sanitizeGain(gain: f32) f32 {
    if (std.math.isNan(gain) or gain < 0.0) return 0.0;
    return @min(gain, max_master_gain);
}

/// Deterministic Mulberry32 PRNG for per-play mixer variation.
const Prng = struct {
    state: u32,

    fn init(seed: u32) Prng {
        return .{ .state = seed };
    }

    fn nextU32(self: *Prng) u32 {
        self.state +%= 0x6D2B79F5;
        var t: u32 = (self.state ^ (self.state >> 15)) *% (1 | self.state);
        t = (t +% ((t ^ (t >> 7)) *% (61 | t))) ^ t;
        return t ^ (t >> 14);
    }

    /// Uniform f32 in `[-1.0, +1.0]`.
    fn uniformSigned(self: *Prng) f32 {
        const unit = @as(f64, @floatFromInt(self.nextU32())) / 4294967295.0;
        return std.math.clamp(@as(f32, @floatCast(unit * 2.0 - 1.0)), -1.0, 1.0);
    }
};

// ---- Unit tests ----

const testing = std.testing;

test "KeyMixer: equal-power panning math, ±20% clamping, and bar position mapping" {
    // Centre: equal channels, total power = 1.
    const c = panGains(0.0);
    try testing.expectApproxEqAbs(@as(f32, std.math.sqrt1_2), c.left, 1e-6);
    try testing.expectApproxEqAbs(@as(f32, std.math.sqrt1_2), c.right, 1e-6);
    try testing.expectApproxEqAbs(@as(f32, 1.0), c.left * c.left + c.right * c.right, 1e-6);

    // Equal power holds across the entire pan range and symmetry holds between -p and +p.
    for ([_]f32{ -1.0, -0.5, -0.2, -0.1, 0.0, 0.1, 0.2, 0.5, 1.0 }) |p| {
        const g = panGains(p);
        try testing.expectApproxEqAbs(@as(f32, 1.0), g.left * g.left + g.right * g.right, 1e-6);
        const mirror = panGains(-p);
        try testing.expectApproxEqAbs(g.left, mirror.right, 1e-6);
        try testing.expectApproxEqAbs(g.right, mirror.left, 1e-6);
    }

    // Left favours L, right favours R, and values beyond ±0.2 clamp to ±0.2.
    const left_edge = panGains(-0.2);
    const far_left = panGains(-1.0);
    try testing.expect(left_edge.left > left_edge.right);
    try testing.expectApproxEqAbs(left_edge.left, far_left.left, 1e-6);
    try testing.expectApproxEqAbs(left_edge.right, far_left.right, 1e-6);
    try testing.expectApproxEqAbs(@as(f32, @floatCast(@cos(0.2 * std.math.pi))), left_edge.left, 1e-6);
    try testing.expectApproxEqAbs(@as(f32, @floatCast(@sin(0.2 * std.math.pi))), left_edge.right, 1e-6);

    const right_edge = panGains(0.2);
    const far_right = panGains(2.5);
    try testing.expect(right_edge.right > right_edge.left);
    try testing.expectApproxEqAbs(right_edge.left, far_right.left, 1e-6);
    try testing.expectApproxEqAbs(right_edge.right, far_right.right, 1e-6);

    // Non-finite pan centres cleanly.
    const nan_pan = panGains(std.math.nan(f32));
    try testing.expectApproxEqAbs(c.left, nan_pan.left, 1e-6);
    try testing.expectApproxEqAbs(c.right, nan_pan.right, 1e-6);

    // Horizontal bar position mapping [0, 1] -> [-0.2, +0.2].
    try testing.expectApproxEqAbs(@as(f32, -0.2), panForPosition(0.0), 1e-6);
    try testing.expectApproxEqAbs(@as(f32, 0.0), panForPosition(0.5), 1e-6);
    try testing.expectApproxEqAbs(@as(f32, 0.2), panForPosition(1.0), 1e-6);
    try testing.expectApproxEqAbs(@as(f32, -0.2), panForPosition(-0.5), 1e-6);
    try testing.expectApproxEqAbs(@as(f32, 0.2), panForPosition(1.5), 1e-6);
    try testing.expectApproxEqAbs(@as(f32, 0.0), panForPosition(std.math.nan(f32)), 1e-6);
}

test "KeyMixer: per-voice nominal gains match the voices' table and render exact stereo levels" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);

    // Verify dbToGain and all 11 nominal dB levels.
    const ExpectedLevel = struct { voice: Voice, db: f32, gain: f32 };
    const levels = [_]ExpectedLevel{
        .{ .voice = .base, .db = 0.0, .gain = 1.0 },
        .{ .voice = .nav, .db = 0.0, .gain = 1.0 },
        .{ .voice = .esc, .db = 1.0, .gain = 1.1220185 },
        .{ .voice = .mod_down, .db = 0.0, .gain = 1.0 },
        .{ .voice = .mod_latch, .db = -12.0, .gain = 0.2511886 },
        .{ .voice = .mod_unlatch, .db = -10.0, .gain = 0.3162278 },
        .{ .voice = .space, .db = 0.0, .gain = 1.0 },
        .{ .voice = .enter, .db = 1.0, .gain = 1.1220185 },
        .{ .voice = .release, .db = -10.0, .gain = 0.3162278 },
        .{ .voice = .tick_a, .db = -16.0, .gain = 0.1584893 },
        .{ .voice = .tick_b, .db = -16.0, .gain = 0.1584893 },
    };
    try testing.expectEqual(Voice.count, levels.len);
    for (levels) |row| {
        try testing.expectApproxEqAbs(row.db, row.voice.nominalLevelDb(), 1e-6);
        try testing.expectApproxEqAbs(row.gain, dbToGain(row.voice.nominalLevelDb()), 1e-5);
    }

    // Disable variation to check exact stereo sample-by-sample scaling for left-panned Esc.
    var mixer = Mixer.init(.{ .master_gain = 0.5, .vary = false });
    const info = mixer.trigger(.esc, -0.2);
    try testing.expectEqual(@as(u1, 0), info.variant);
    try testing.expectApproxEqAbs(@as(f32, 1.0), info.rate, 1e-6);
    try testing.expectApproxEqAbs(@as(f32, 0.0), info.jitter_db, 1e-6);

    const expected_pg = panGains(-0.2);
    const expected_voice_gain = 0.5 * dbToGain(1.0);
    try testing.expectApproxEqAbs(expected_voice_gain * expected_pg.left, info.gain_left, 1e-6);
    try testing.expectApproxEqAbs(expected_voice_gain * expected_pg.right, info.gain_right, 1e-6);

    const src = bank.samples(.esc, 0);
    const out = try testing.allocator.alloc(f32, src.len * 2);
    defer testing.allocator.free(out);

    const frames = mixer.render(&bank, out);
    try testing.expectEqual(src.len, frames);
    try testing.expectEqual(@as(usize, 0), mixer.activeVoices());
    for (src, 0..) |s, i| {
        try testing.expectApproxEqAbs(s * info.gain_left, out[i * 2], 1e-6);
        try testing.expectApproxEqAbs(s * info.gain_right, out[i * 2 + 1], 1e-6);
    }
}

test "KeyMixer: variant alternation and per-play rate (±1.5%) and level (±1.5 dB) jitter bounds" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);

    var mixer = Mixer.init(.{ .master_gain = 0.5, .vary = true, .seed = 12345 });

    var min_rate: f32 = std.math.inf(f32);
    var max_rate: f32 = -std.math.inf(f32);
    var min_db: f32 = std.math.inf(f32);
    var max_db: f32 = -std.math.inf(f32);

    const trials: usize = 400;
    for (0..trials) |i| {
        const info = mixer.trigger(.base, 0.0);
        // Variants strictly alternate 0, 1, 0, 1, ...
        try testing.expectEqual(@as(u1, @intCast(i & 1)), info.variant);

        // Strictly within ±1.5% rate and ±1.5 dB level bounds.
        try testing.expect(info.rate >= 1.0 - rate_jitter_max);
        try testing.expect(info.rate <= 1.0 + rate_jitter_max);
        try testing.expect(info.jitter_db >= -level_jitter_db_max);
        try testing.expect(info.jitter_db <= level_jitter_db_max);

        // The level variation is in the gain the voice plays at (base: 0 dB, centred), in dB.
        const varied = 0.5 * dbToGain(info.jitter_db) * panGains(0.0).left;
        try testing.expectApproxEqAbs(varied, info.gain_left, 1e-6);
        try testing.expectApproxEqAbs(varied, info.gain_right, 1e-6);

        min_rate = @min(min_rate, info.rate);
        max_rate = @max(max_rate, info.rate);
        min_db = @min(min_db, info.jitter_db);
        max_db = @max(max_db, info.jitter_db);
    }

    // Jitter actually explores both sides of the interval rather than staying constant.
    try testing.expect(min_rate < 0.99);
    try testing.expect(max_rate > 1.01);
    try testing.expect(min_db < -1.0);
    try testing.expect(max_db > 1.0);

    // Rate jitter actually affects rendered samples and duration: render into a buffer longer
    // than the voice, check exact linear interpolation sample-by-sample, and verify the last
    // non-zero frame matches floor((len - 1) / rate) and shifts both shorter and longer than len.
    var rate_mixer = Mixer.init(.{ .master_gain = 0.5, .vary = true, .seed = 99 });
    const base_len = bank.samples(.nav, 0).len;
    const render_frames = base_len + 160;
    const render_out = try testing.allocator.alloc(f32, render_frames * 2);
    defer testing.allocator.free(render_out);

    var saw_shorter = false;
    var saw_longer = false;
    for (0..20) |_| {
        rate_mixer.reset();
        const info = rate_mixer.trigger(.nav, 0.0);
        const written = rate_mixer.render(&bank, render_out);
        try testing.expectEqual(render_frames, written);
        try testing.expectEqual(@as(usize, 0), rate_mixer.activeVoices());

        const src = bank.samples(.nav, info.variant);
        const rate_f64: f64 = info.rate;
        var last_nonzero: usize = 0;
        for (0..render_frames) |frame| {
            const p = @as(f64, @floatFromInt(frame)) * rate_f64;
            const expected_sample: f32 = if (p < @as(f64, @floatFromInt(src.len))) blk: {
                const idx: usize = @intFromFloat(p);
                const frac: f32 = @floatCast(p - @as(f64, @floatFromInt(idx)));
                const s0 = src[idx];
                const s1 = if (idx + 1 < src.len) src[idx + 1] else 0.0;
                break :blk s0 + (s1 - s0) * frac;
            } else 0.0;

            try testing.expectApproxEqAbs(expected_sample * info.gain_left, render_out[frame * 2], 1e-5);
            try testing.expectApproxEqAbs(expected_sample * info.gain_right, render_out[frame * 2 + 1], 1e-5);
            if (@abs(render_out[frame * 2]) > 0.0 or @abs(render_out[frame * 2 + 1]) > 0.0) {
                last_nonzero = frame;
            }
        }

        const expected_last: usize = @intFromFloat(@floor(@as(f64, @floatFromInt(src.len - 1)) / rate_f64));
        try testing.expect(@abs(@as(isize, @intCast(last_nonzero)) - @as(isize, @intCast(expected_last))) <= 2);
        if (last_nonzero + 10 < base_len) saw_shorter = true;
        if (last_nonzero > base_len + 10) saw_longer = true;
    }
    try testing.expect(saw_shorter);
    try testing.expect(saw_longer);

    // Variant alternation reaches `render`: consecutive plays output bank.samples(v, 0), then
    // bank.samples(v, 1), then wrap back to bank.samples(v, 0).
    var var_mixer = Mixer.init(.{ .master_gain = 0.5, .vary = false });
    const v_len = bank.samples(.base, 0).len;
    const out0 = try testing.allocator.alloc(f32, v_len * 2);
    defer testing.allocator.free(out0);
    const out1 = try testing.allocator.alloc(f32, v_len * 2);
    defer testing.allocator.free(out1);
    const out2 = try testing.allocator.alloc(f32, v_len * 2);
    defer testing.allocator.free(out2);

    const t0 = var_mixer.trigger(.base, 0.0);
    _ = var_mixer.render(&bank, out0);
    const t1 = var_mixer.trigger(.base, 0.0);
    _ = var_mixer.render(&bank, out1);
    const t2 = var_mixer.trigger(.base, 0.0);
    _ = var_mixer.render(&bank, out2);

    try testing.expectEqual(@as(u1, 0), t0.variant);
    try testing.expectEqual(@as(u1, 1), t1.variant);
    try testing.expectEqual(@as(u1, 0), t2.variant);
    for (bank.samples(.base, 0), 0..) |s, i| {
        try testing.expectApproxEqAbs(s * t0.gain_left, out0[i * 2], 1e-6);
    }
    for (bank.samples(.base, 1), 0..) |s, i| {
        try testing.expectApproxEqAbs(s * t1.gain_left, out1[i * 2], 1e-6);
    }
    try testing.expect(!std.mem.eql(f32, out0, out1));
    try testing.expectEqualSlices(f32, out0, out2);

    // Independent per-voice alternation: triggering .esc does not perturb .base.
    var alt = Mixer.init(.{ .vary = false });
    try testing.expectEqual(@as(u1, 0), alt.trigger(.base, 0.0).variant);
    try testing.expectEqual(@as(u1, 0), alt.trigger(.esc, 0.0).variant);
    try testing.expectEqual(@as(u1, 1), alt.trigger(.base, 0.0).variant);
    try testing.expectEqual(@as(u1, 1), alt.trigger(.esc, 0.0).variant);

    // Invalid master gain sanitises to silence and huge master gain caps at max_master_gain.
    var muted = Mixer.init(.{ .master_gain = -1.0, .vary = false });
    _ = muted.trigger(.enter, 0.0);
    var silent: [64]f32 = undefined;
    _ = muted.render(&bank, &silent);
    for (silent) |s| try testing.expectEqual(@as(f32, 0.0), s);
    muted.setMasterGain(std.math.nan(f32));
    _ = muted.trigger(.enter, 0.0);
    _ = muted.render(&bank, &silent);
    for (silent) |s| try testing.expectEqual(@as(f32, 0.0), s);
    muted.setMasterGain(1e30);
    try testing.expectEqual(max_master_gain, muted.master_gain);
    muted.setMasterGain(std.math.inf(f32));
    try testing.expectEqual(max_master_gain, muted.master_gain);
    muted.setMasterGain(-std.math.inf(f32));
    try testing.expectEqual(@as(f32, 0.0), muted.master_gain);

    // A trigger level is capped as well, so no gain is ever infinite. -inf dB is silence, as a
    // volume of zero turned into dB would be; NaN falls back to the table level.
    var levels = Mixer.init(.{ .master_gain = 1.0, .vary = false });
    for ([_]f32{ 1000.0, std.math.inf(f32) }) |db| {
        const too_loud = levels.triggerAtLevel(.base, db, 0.0);
        try testing.expectEqual(max_level_db, too_loud.level_db);
        try testing.expectApproxEqAbs(dbToGain(max_level_db) * panGains(0.0).left, too_loud.gain_left, 1e-6);
    }
    const silent_voice = levels.triggerAtLevel(.base, -std.math.inf(f32), 0.0);
    try testing.expectEqual(@as(f32, 0.0), silent_voice.gain_left);
    try testing.expectEqual(@as(f32, 0.0), silent_voice.gain_right);
    const fallback = levels.triggerAtLevel(.esc, std.math.nan(f32), 0.0);
    try testing.expectEqual(@as(f32, 1.0), fallback.level_db);
    try testing.expectApproxEqAbs(dbToGain(1.0) * panGains(0.0).left, fallback.gain_left, 1e-6);
}

test "KeyMixer: repeat level curve eases monotonically from -16 dB to -24 dB over ~0.6 s and alternates tick_a / tick_b" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);

    // Endpoint and monotonicity checks on repeatLevelDb / repeatGain.
    try testing.expectApproxEqAbs(@as(f32, -16.0), repeatLevelDb(-10.0), 1e-6);
    try testing.expectApproxEqAbs(@as(f32, -16.0), repeatLevelDb(0.0), 1e-6);
    try testing.expectApproxEqAbs(@as(f32, -20.0), repeatLevelDb(300.0), 1e-5);
    try testing.expectApproxEqAbs(@as(f32, -24.0), repeatLevelDb(600.0), 1e-6);
    try testing.expectApproxEqAbs(@as(f32, -24.0), repeatLevelDb(1500.0), 1e-6);
    try testing.expectApproxEqAbs(@as(f32, -16.0), repeatLevelDb(std.math.nan(f32)), 1e-6);
    try testing.expectApproxEqAbs(@as(f32, -16.0), repeatLevelDb(-std.math.inf(f32)), 1e-6);
    try testing.expectApproxEqAbs(@as(f32, -24.0), repeatLevelDb(std.math.inf(f32)), 1e-6);

    // The default spacing is the app's key repeat interval (KeyRepeatIntervalMillis).
    try testing.expectEqual(@as(u32, 60), repeat_interval_ms);

    var prev_gain = repeatGain(0.0);
    try testing.expectApproxEqAbs(dbToGain(-16.0), prev_gain, 1e-6);
    var ms: u32 = repeat_interval_ms;
    while (ms <= 720) : (ms += repeat_interval_ms) {
        const g = repeatGain(@floatFromInt(ms));
        try testing.expect(g <= prev_gain);
        if (ms <= 600) try testing.expect(g < prev_gain);
        prev_gain = g;
    }
    try testing.expectApproxEqAbs(dbToGain(-24.0), prev_gain, 1e-6);

    // triggerRepeat alternates tick_a / tick_b, each voice alternates its own variants 0 / 1,
    // and the rendered stereo peak follows the curve monotonically from step 0 to step 10+.
    var mixer = Mixer.init(.{ .master_gain = 1.0, .vary = false });
    const tick_frames = bank.samples(.tick_a, 0).len;
    const render_buf = try testing.allocator.alloc(f32, tick_frames * 2);
    defer testing.allocator.free(render_buf);

    var last_db: f32 = 0.0;
    var last_peak: f32 = std.math.inf(f32);
    for (0..15) |step| {
        mixer.reset();
        const info = mixer.triggerRepeat(@intCast(step), 0.1);
        const expected_voice: Voice = if ((step & 1) == 0) .tick_a else .tick_b;
        const expected_variant: u1 = @intCast((step / 2) & 1);
        try testing.expectEqual(expected_voice, info.voice);
        try testing.expectEqual(expected_variant, info.variant);
        // Tick `step` plays 60 ms * step into the hold: -16 dB - 0.8 dB per tick.
        const expected_db: f32 = @max(-24.0, -16.0 - 0.8 * @as(f32, @floatFromInt(step)));
        try testing.expectApproxEqAbs(expected_db, info.level_db, 1e-4);
        if (step > 0) try testing.expect(info.level_db <= last_db);
        if (step >= 10) {
            // 10 * 60 ms = 600 ms -> settled at -24 dB.
            try testing.expectApproxEqAbs(@as(f32, -24.0), info.level_db, 1e-5);
        }

        _ = mixer.render(&bank, render_buf);
        var peak: f32 = 0.0;
        for (render_buf) |s| peak = @max(peak, @abs(s));
        try testing.expect(peak > 0.0);
        if (step > 0) {
            // Peak tracks level_db monotonically (every voice is normalised to -3 dBFS).
            try testing.expect(peak <= last_peak + 1e-4);
        }
        last_db = info.level_db;
        last_peak = peak;
    }

    // Large repeat_index does not overflow and settles at -24 dB.
    const huge = mixer.triggerRepeat(std.math.maxInt(u32), 0.0);
    try testing.expectApproxEqAbs(@as(f32, -24.0), huge.level_db, 1e-5);

    // The real repeat clock goes through triggerRepeatAt: any elapsed time, either tick.
    const at = mixer.triggerRepeatAt(150.0, true, 0.0);
    try testing.expectEqual(Voice.tick_b, at.voice);
    try testing.expectApproxEqAbs(@as(f32, -18.0), at.level_db, 1e-5);

    // The curve starts at the ticks' own level and ends 8 dB under it.
    try testing.expectEqual(Voice.tick_a.nominalLevelDb(), repeat_start_db);
    try testing.expectEqual(Voice.tick_b.nominalLevelDb(), repeat_start_db);
    try testing.expectEqual(@as(f32, -8.0), repeat_end_db - repeat_start_db);
}

test "KeyMixer: a retired bank's voices fade out on it over 2.5 ms while new ones play from the new bank" {
    var hand = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer hand.deinit(testing.allocator);
    var felt = try Bank.init(testing.allocator, 48_000, .felt, KeySynth.default_seed);
    defer felt.deinit(testing.allocator);
    const fade = stealFadeFrames(48_000);
    try testing.expectEqual(@as(u32, 120), fade);

    var mixer = Mixer.init(.{ .master_gain = 1.0, .vary = false });
    try testing.expect(!mixer.retiring());
    const space = mixer.trigger(.space, 0.0);
    var before: [300 * 2]f32 = undefined;
    _ = mixer.render(&hand, &before);
    const hand_space = hand.samples(.space, 0);
    for (0..300) |i| try testing.expectApproxEqAbs(hand_space[i] * space.gain_left, before[i * 2], 1e-7);

    // The hand's voices are retired, and a press starts on the felt's in the same instant.
    mixer.retire();
    try testing.expect(mixer.retiring());
    const base = mixer.trigger(.base, 0.0);
    try testing.expectEqual(@as(usize, 2), mixer.activeVoices());

    // In bursts shorter than the fade, as a callback gives them: Space goes on from where it
    // was, in the hand's samples, down a straight ramp to silence; the new press is the felt's,
    // from its first sample.
    const felt_base = felt.samples(.base, 0);
    var out: [48 * 2]f32 = undefined;
    var frame: usize = 0;
    var previous = before[299 * 2];
    var largest_step: f32 = 0.0;
    for (0..4) |burst| {
        // Still read through the whole fade, and no longer after it.
        try testing.expectEqual(burst * 48 < fade, mixer.retiring());
        _ = mixer.renderWith(&felt, &hand, &out);
        for (0..48) |i| {
            const ramp: f32 = if (frame < fade) @as(f32, @floatFromInt(fade - frame)) / @as(f32, @floatFromInt(fade)) else 0.0;
            const tail = hand_space[300 + frame] * space.gain_left * ramp;
            const fresh = felt_base[frame] * base.gain_left;
            try testing.expectApproxEqAbs(tail + fresh, out[i * 2], 1e-6);
            // The old voice alone, to judge the click: the output less the new press.
            const old_alone = out[i * 2] - fresh;
            largest_step = @max(largest_step, @abs(old_alone - previous));
            previous = old_alone;
            frame += 1;
        }
    }
    try testing.expect(!mixer.retiring());
    try testing.expectEqual(@as(usize, 1), mixer.activeVoices());

    // No click: the faded voice never steps further between two samples than the voice itself
    // does while it rings (its own slope) plus one step of the ramp. Cut dead it could step by
    // its whole level, several times that.
    var slope: f32 = 0.0;
    var level: f32 = 0.0;
    for (300..300 + fade) |i| {
        slope = @max(slope, @abs(hand_space[i] - hand_space[i - 1]) * space.gain_left);
        level = @max(level, @abs(hand_space[i]) * space.gain_left);
    }
    try testing.expect(largest_step <= slope + level / @as(f32, @floatFromInt(fade)) + 1e-6);
    try testing.expect(level > 3.0 * largest_step);

    // With the retired bank no longer passed, a voice still fading on it stops at once: nothing
    // is read from a bank that is not there.
    var late = Mixer.init(.{ .master_gain = 1.0, .vary = false });
    _ = late.trigger(.space, 0.0);
    late.retire();
    _ = late.trigger(.base, 0.0);
    _ = late.renderWith(&felt, null, &out);
    try testing.expect(!late.retiring());
    try testing.expectEqual(@as(usize, 1), late.activeVoices());
    for (0..48) |i| try testing.expectApproxEqAbs(felt_base[i] * base.gain_left, out[i * 2], 1e-7);

    // A voice that was already fading (it was taken over) keeps its place in its fade: 100
    // frames into it, it is done 20 frames after the bank is retired, while the sixteen that
    // only now begin to fade last their whole 120.
    var crowded = Mixer.init(.{ .master_gain = 1.0, .vary = false });
    for (0..max_voices + 1) |_| _ = crowded.trigger(.enter, 0.0);
    var hundred: [100 * 2]f32 = undefined;
    _ = crowded.render(&hand, &hundred);
    try testing.expectEqual(max_voices + 1, crowded.activeVoices());
    crowded.retire();
    try testing.expect(crowded.retiring());
    _ = crowded.renderWith(&felt, &hand, &out);
    try testing.expectEqual(max_voices, crowded.activeVoices());
    _ = crowded.renderWith(&felt, &hand, &out);
    try testing.expectEqual(max_voices, crowded.activeVoices());
    try testing.expect(crowded.retiring());
    _ = crowded.renderWith(&felt, &hand, &out);
    try testing.expect(!crowded.retiring());
    try testing.expectEqual(@as(usize, 0), crowded.activeVoices());

    // Plain `render` knows of no retired bank: a voice left fading on one stops at once, and is
    // not played on from the bank given.
    var plain = Mixer.init(.{ .master_gain = 1.0, .vary = false });
    _ = plain.trigger(.space, 0.0);
    plain.retire();
    _ = plain.render(&hand, &out);
    try testing.expect(!plain.retiring());
    try testing.expectEqual(@as(usize, 0), plain.activeVoices());
    for (out) |s| try testing.expectEqual(@as(f32, 0.0), s);

    // `reset` forgets the retired voices too.
    _ = mixer.trigger(.nav, 0.0);
    mixer.retire();
    mixer.reset();
    try testing.expect(!mixer.retiring());
}

test "KeyMixer: a voice triggered to start later is silent until then and whole after" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);
    const release = bank.samples(.release, 0);
    const base = bank.samples(.base, 0);

    // A press now and its lift 100 frames later, rendered in bursts of 48: the lift starts in
    // the third burst, at its fifth frame, from its own first sample.
    var mixer = Mixer.init(.{ .master_gain = 1.0, .vary = false });
    const down = mixer.trigger(.base, 0.0);
    const up = mixer.triggerAfter(.release, 0.0, 100);
    try testing.expectEqual(Voice.release, up.voice);
    try testing.expectEqual(@as(usize, 2), mixer.activeVoices());
    var out: [48 * 2]f32 = undefined;
    var frame: usize = 0;
    for (0..6) |_| {
        _ = mixer.render(&bank, &out);
        for (0..48) |i| {
            const lift = if (frame >= 100) release[frame - 100] * up.gain_left else 0.0;
            try testing.expectApproxEqAbs(base[frame] * down.gain_left + lift, out[i * 2], 1e-7);
            frame += 1;
        }
    }

    // The delay in frames from one in milliseconds, at the bank's rate.
    try testing.expectEqual(@as(u32, 5280), delayFrames(48_000, 110.0));
    try testing.expectEqual(@as(u32, 4851), delayFrames(44_100, 110.0));
    try testing.expectEqual(@as(u32, 0), delayFrames(48_000, 0.0));
    try testing.expectEqual(@as(u32, 0), delayFrames(48_000, -5.0));
    try testing.expectEqual(@as(u32, 0), delayFrames(48_000, std.math.nan(f32)));
    try testing.expectEqual(@as(u32, 192_000 * 60), delayFrames(192_000, std.math.inf(f32)));

    // No delay is `trigger`: the first frame of the next render.
    var now = Mixer.init(.{ .master_gain = 1.0, .vary = false });
    const at_once = now.triggerAfter(.release, 0.0, 0);
    _ = now.render(&bank, &out);
    for (0..48) |i| try testing.expectApproxEqAbs(release[i] * at_once.gain_left, out[i * 2], 1e-7);

    // A wait as long as the burst exactly: silence, then the whole voice from the next burst.
    var edge = Mixer.init(.{ .master_gain = 1.0, .vary = false });
    const later = edge.triggerAfter(.release, 0.0, 48);
    _ = edge.render(&bank, &out);
    for (out) |s| try testing.expectEqual(@as(f32, 0.0), s);
    try testing.expectEqual(@as(usize, 1), edge.activeVoices());
    _ = edge.render(&bank, &out);
    for (0..48) |i| try testing.expectApproxEqAbs(release[i] * later.gain_left, out[i * 2], 1e-7);

    // Another voice triggered after it does not take its wait: each keeps its own.
    var two = Mixer.init(.{ .master_gain = 1.0, .vary = false });
    const waiting = two.triggerAfter(.release, 0.0, 30);
    const prompt = two.trigger(.nav, 0.0);
    _ = two.render(&bank, &out);
    const nav = bank.samples(.nav, 0);
    for (0..48) |i| {
        const lift = if (i >= 30) release[i - 30] * waiting.gain_left else 0.0;
        try testing.expectApproxEqAbs(nav[i] * prompt.gain_left + lift, out[i * 2], 1e-7);
    }

    // A bank retired while a voice still waits: that voice has nothing to fade, and starts on
    // the new bank when its time comes.
    var felt = try Bank.init(testing.allocator, 48_000, .felt, KeySynth.default_seed);
    defer felt.deinit(testing.allocator);
    var change = Mixer.init(.{ .master_gain = 1.0, .vary = false });
    const lift = change.triggerAfter(.release, 0.0, 20);
    change.retire();
    try testing.expect(!change.retiring());
    _ = change.renderWith(&felt, &bank, &out);
    const felt_release = felt.samples(.release, 0);
    for (0..48) |i| {
        const want = if (i >= 20) felt_release[i - 20] * lift.gain_left else 0.0;
        try testing.expectApproxEqAbs(want, out[i * 2], 1e-7);
    }
}

test "KeyMixer: three volumes 6 dB apart, and a family's trim on top, as the Sound board plays them" {
    // The stored names and the JNI codes, quietest first.
    const VolumeRow = struct { volume: Volume, name: []const u8, code: i32, db: f32 };
    const volumes = [_]VolumeRow{
        .{ .volume = .soft, .name = "soft", .code = 0, .db = -18.0 },
        .{ .volume = .medium, .name = "medium", .code = 1, .db = -12.0 },
        .{ .volume = .loud, .name = "loud", .code = 2, .db = -6.0 },
    };
    try testing.expectEqual(Volume.count, volumes.len);
    for (volumes, Volume.all) |row, volume| {
        try testing.expectEqual(volume, row.volume);
        try testing.expectEqual(row.db, volume.levelDb());
        try testing.expectEqual(@as(?Volume, volume), Volume.fromName(row.name));
        try testing.expectEqual(@as(?Volume, volume), Volume.fromCode(row.code));
        try testing.expectEqualStrings(row.name, @tagName(volume));
    }
    try testing.expectEqual(Volume.medium, Volume.default);
    for (Volume.all) |volume| try testing.expectEqual(volume, Volume.ofSetting(@tagName(volume)));
    for ([_][]const u8{ "", "Medium", "quiet" }) |unknown| try testing.expectEqual(Volume.default, Volume.ofSetting(unknown));
    try testing.expectEqual(@as(?Volume, null), Volume.fromName("Medium"));
    try testing.expectEqual(@as(?Volume, null), Volume.fromName(""));
    try testing.expectEqual(@as(?Volume, null), Volume.fromCode(-1));
    try testing.expectEqual(@as(?Volume, null), Volume.fromCode(@intCast(Volume.count)));

    // The board's expression, 0.48 × 10^((level + trim) / 20), worked out by hand for the trims
    // of the six families (5.2, 3.6, 6.5, 7.6, 7.9 and 8.2 dB).
    try testing.expectEqual(@as(f32, 0.48), board_gain);
    const GainRow = struct { family: Family, soft: f32, medium: f32, loud: f32 };
    const gains = [_]GainRow{
        .{ .family = .hand, .soft = 0.109962, .medium = 0.219402, .loud = 0.437765 },
        .{ .family = .water, .soft = 0.091462, .medium = 0.182491, .loud = 0.364117 },
        .{ .family = .felt, .soft = 0.127715, .medium = 0.254825, .loud = 0.508442 },
        .{ .family = .red, .soft = 0.144958, .medium = 0.289229, .loud = 0.577087 },
        .{ .family = .blue, .soft = 0.150052, .medium = 0.299393, .loud = 0.597367 },
        .{ .family = .domes, .soft = 0.155325, .medium = 0.309914, .loud = 0.618360 },
    };
    try testing.expectEqual(Family.count, gains.len);
    for (gains, Family.all) |row, family| {
        try testing.expectEqual(family, row.family);
        try testing.expectApproxEqAbs(row.soft, masterGain(family, .soft), 1e-6);
        try testing.expectApproxEqAbs(row.medium, masterGain(family, .medium), 1e-6);
        try testing.expectApproxEqAbs(row.loud, masterGain(family, .loud), 1e-6);
    }
    for (Family.all) |family| {
        for (Volume.all) |volume| {
            // Whatever the family, as the board's expression has it.
            const gain = masterGain(family, volume);
            try testing.expectApproxEqRel(board_gain * dbToGain(volume.levelDb() + family.trimDb()), gain, 1e-6);
            // The mixer takes it as it is, with room to spare.
            try testing.expect(gain > 0.0 and gain < max_master_gain);
            var mixer = Mixer.init(.{ .master_gain = gain });
            try testing.expectEqual(gain, mixer.master_gain);
            mixer.setMasterGain(gain);
            try testing.expectEqual(gain, mixer.master_gain);
        }
        // A step louder is 6 dB more, whatever the family.
        try testing.expectApproxEqRel(dbToGain(6.0), masterGain(family, .medium) / masterGain(family, .soft), 1e-6);
        try testing.expectApproxEqRel(dbToGain(6.0), masterGain(family, .loud) / masterGain(family, .medium), 1e-6);
    }
    // A mixer nobody set a gain for plays the default family at the default volume.
    try testing.expectEqual(masterGain(.default, .default), default_master_gain);
    try testing.expectEqual(default_master_gain, (Mixer{}).master_gain);
    try testing.expectEqual(default_master_gain, Mixer.init(.{}).master_gain);
}

test "KeyMixer: overlapping polyphony mixes linearly, respects chunk invariance, and clamps output" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);

    // Two overlapping voices mix as the linear sum of their individually rendered stereo buffers.
    const frames: usize = 1024;
    var single_a: [frames * 2]f32 = undefined;
    var single_b: [frames * 2]f32 = undefined;
    var mixed: [frames * 2]f32 = undefined;

    var m_a = Mixer.init(.{ .master_gain = 0.4, .vary = false });
    _ = m_a.trigger(.base, -0.2);
    _ = m_a.render(&bank, &single_a);

    var m_b = Mixer.init(.{ .master_gain = 0.4, .vary = false });
    _ = m_b.trigger(.nav, 0.2);
    _ = m_b.render(&bank, &single_b);

    var m_both = Mixer.init(.{ .master_gain = 0.4, .vary = false });
    _ = m_both.trigger(.base, -0.2);
    _ = m_both.trigger(.nav, 0.2);
    try testing.expectEqual(@as(usize, 2), m_both.activeVoices());
    _ = m_both.render(&bank, &mixed);

    for (0..frames * 2) |i| {
        try testing.expectApproxEqAbs(single_a[i] + single_b[i], mixed[i], 1e-6);
    }

    // Chunked rendering (e.g. 96-frame AAudio bursts) matches one-shot rendering bit-for-bit.
    var m_one = Mixer.init(.{ .master_gain = 0.5, .vary = true, .seed = 77 });
    var m_chunk = Mixer.init(.{ .master_gain = 0.5, .vary = true, .seed = 77 });
    _ = m_one.trigger(.space, -0.15);
    _ = m_one.trigger(.release, 0.15);
    _ = m_chunk.trigger(.space, -0.15);
    _ = m_chunk.trigger(.release, 0.15);

    var full: [frames * 2]f32 = undefined;
    var chunked: [frames * 2]f32 = undefined;
    _ = m_one.render(&bank, &full);
    var pos: usize = 0;
    while (pos < chunked.len) {
        const step = @min(@as(usize, 192), chunked.len - pos);
        _ = m_chunk.render(&bank, chunked[pos .. pos + step]);
        pos += step;
    }
    try testing.expectEqualSlices(f32, &full, &chunked);

    // Output clamping keeps every stereo sample finite and inside [-1, 1] under extreme polyphony.
    var m_full = Mixer.init(.{ .master_gain = 2.0, .vary = false });
    for (0..max_voices) |_| {
        _ = m_full.trigger(.enter, 0.0);
    }
    var loud: [256]f32 = undefined;
    _ = m_full.render(&bank, &loud);
    for (loud) |s| {
        try testing.expect(std.math.isFinite(s));
        try testing.expect(s >= -1.0 and s <= 1.0);
    }

    // Odd-length buffer zeroes the trailing sample cleanly and returns out.len / 2 frames.
    var odd: [5]f32 = .{ 1.0, 1.0, 1.0, 1.0, 99.0 };
    m_full.reset();
    try testing.expectEqual(@as(usize, 0), m_full.activeVoices());
    try testing.expectEqual(@as(usize, 2), m_full.render(&bank, &odd));
    for (odd) |s| try testing.expectEqual(@as(f32, 0.0), s);
}

test "KeyMixer: a full mixer fades the oldest voice out over 2.5 ms and starts the new one at once" {
    var bank = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    defer bank.deinit(testing.allocator);

    try testing.expectEqual(@as(u32, 120), stealFadeFrames(48_000));
    try testing.expectEqual(@as(u32, 110), stealFadeFrames(44_100));
    try testing.expectEqual(@as(u32, 40), stealFadeFrames(KeySynth.min_sample_rate));
    const fade_frames: usize = stealFadeFrames(48_000);

    // Every voice that sounds after the take-over: what was triggered and how far it has played.
    const Played = struct { info: TriggerInfo, pos: usize };
    var played: [max_voices + 1]Played = undefined;

    // A low master gain keeps 17 voices clear of the output clamp, so the sum stays linear.
    var mixer = Mixer.init(.{ .master_gain = 0.05, .vary = false });
    var buf: [1000 * 2]f32 = undefined;

    // A short tick takes slot 0 and ends, so the oldest playing voice (Esc) is not in slot 0.
    _ = mixer.trigger(.tick_a, 0.0);
    played[0] = .{ .info = mixer.trigger(.esc, -0.2), .pos = 0 };
    _ = mixer.render(&bank, &buf);
    try testing.expectEqual(@as(usize, 1), mixer.activeVoices());
    played[0].pos = 1000;

    for (1..max_voices) |i| played[i] = .{ .info = mixer.trigger(.base, 0.0), .pos = 0 };
    try testing.expectEqual(max_voices, mixer.activeVoices());
    _ = mixer.render(&bank, buf[0 .. 200 * 2]);
    for (played[0..max_voices]) |*p| p.pos += 200;

    // The 17th voice: Esc starts fading, the newcomer and the fifteen others play on untouched.
    played[max_voices] = .{ .info = mixer.trigger(.nav, 0.2), .pos = 0 };
    try testing.expectEqual(max_voices + 1, mixer.activeVoices());

    // Rendered in uneven chunks, as an audio callback would: the ramp carries across them.
    const frames: usize = 300;
    var done: usize = 0;
    while (done < frames) {
        const step = @min(@as(usize, 64), frames - done);
        _ = mixer.render(&bank, buf[done * 2 .. (done + step) * 2]);
        done += step;
    }

    var esc_peak_in_fade: f32 = 0.0;
    for (0..frames) |f| {
        var left: f32 = 0.0;
        var right: f32 = 0.0;
        for (played, 0..) |p, i| {
            var s = bank.samples(p.info.voice, p.info.variant)[p.pos + f];
            if (i == 0) {
                esc_peak_in_fade = @max(esc_peak_in_fade, @abs(s * p.info.gain_left));
                s *= if (f < fade_frames)
                    @as(f32, @floatFromInt(fade_frames - f)) / @as(f32, @floatFromInt(fade_frames))
                else
                    0.0;
            }
            left += s * p.info.gain_left;
            right += s * p.info.gain_right;
        }
        try testing.expectApproxEqAbs(left, buf[f * 2], 1e-6);
        try testing.expectApproxEqAbs(right, buf[f * 2 + 1], 1e-6);
    }
    // Esc was still clearly sounding when it was taken over, so the ramp above is not vacuous.
    try testing.expect(esc_peak_in_fade > 1e-3);
    try testing.expectEqual(max_voices, mixer.activeVoices());

    // The fade nearest its end gives way when more than `max_steal_tails` fades would overlap.
    _ = mixer.trigger(.base, 0.0);
    _ = mixer.render(&bank, buf[0 .. 60 * 2]);
    for (0..max_steal_tails - 1) |_| _ = mixer.trigger(.base, 0.0);
    try testing.expectEqual(max_voices + max_steal_tails, mixer.activeVoices());
    var half_faded: usize = 0;
    for (mixer.slots) |slot| {
        if (slot.active and slot.fading and slot.fade_pos == 60) half_faded += 1;
    }
    try testing.expectEqual(@as(usize, 1), half_faded);

    _ = mixer.trigger(.base, 0.0);
    try testing.expectEqual(max_voices + max_steal_tails, mixer.activeVoices());
    var playing: usize = 0;
    for (mixer.slots) |slot| {
        if (!slot.active) continue;
        if (slot.fading) {
            try testing.expectEqual(@as(u32, 0), slot.fade_pos);
        } else {
            playing += 1;
        }
    }
    try testing.expectEqual(max_voices, playing);

    // Once the fades have run out, exactly `max_voices` are left, and the output stayed sane.
    _ = mixer.render(&bank, buf[0 .. fade_frames * 2]);
    try testing.expectEqual(max_voices, mixer.activeVoices());
    for (buf[0 .. fade_frames * 2]) |s| {
        try testing.expect(std.math.isFinite(s));
        try testing.expect(s >= -1.0 and s <= 1.0);
    }
}

test "KeyMixer: a bank of another sample rate, or a freed one, under sounding voices is safe" {
    var bank_hi = try Bank.init(testing.allocator, KeySynth.max_sample_rate, .hand, KeySynth.default_seed);
    defer bank_hi.deinit(testing.allocator);
    var bank_lo = try Bank.init(testing.allocator, KeySynth.min_sample_rate, .hand, KeySynth.default_seed);
    defer bank_lo.deinit(testing.allocator);

    var buf: [4000 * 2]f32 = undefined;

    // High rate to low: after 4000 frames at 192 kHz every voice is past the end of its 16 kHz
    // buffer (Enter: 17280 samples against 1440), a fading one included. They just stop.
    var mixer = Mixer.init(.{ .vary = false });
    for (0..max_voices) |_| _ = mixer.trigger(.enter, 0.0);
    _ = mixer.trigger(.enter, 0.0);
    try testing.expectEqual(max_voices + 1, mixer.activeVoices());
    _ = mixer.render(&bank_hi, buf[0 .. 100 * 2]);
    try testing.expectEqual(max_voices + 1, mixer.activeVoices());
    _ = mixer.render(&bank_hi, buf[0 .. 3900 * 2]);
    try testing.expectEqual(max_voices, mixer.activeVoices());
    try testing.expectEqual(@as(usize, 64), mixer.render(&bank_lo, buf[0 .. 64 * 2]));
    try testing.expectEqual(@as(usize, 0), mixer.activeVoices());
    for (buf[0 .. 64 * 2]) |s| try testing.expectEqual(@as(f32, 0.0), s);

    // Low rate to high: the voices play on from where they were, inside the longer buffers.
    _ = mixer.trigger(.enter, 0.0);
    _ = mixer.trigger(.tick_a, 0.0);
    _ = mixer.render(&bank_lo, buf[0 .. 200 * 2]);
    try testing.expectEqual(@as(usize, 2), mixer.activeVoices());
    _ = mixer.render(&bank_hi, &buf);
    for (buf) |s| try testing.expect(std.math.isFinite(s) and s >= -1.0 and s <= 1.0);

    // A bank freed on the same thread: its voices stop and the output is silence.
    var bank_gone = try Bank.init(testing.allocator, 48_000, .hand, KeySynth.default_seed);
    mixer.reset();
    _ = mixer.trigger(.space, 0.0);
    _ = mixer.render(&bank_gone, buf[0 .. 100 * 2]);
    bank_gone.deinit(testing.allocator);
    _ = mixer.render(&bank_gone, buf[0 .. 100 * 2]);
    try testing.expectEqual(@as(usize, 0), mixer.activeVoices());
    for (buf[0 .. 100 * 2]) |s| try testing.expectEqual(@as(f32, 0.0), s);
}
