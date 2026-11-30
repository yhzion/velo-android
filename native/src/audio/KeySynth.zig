//! Key-sound synthesizer for the key bar (#385). Pure Zig (std only), with no I/O, no clock and
//! no global state: renders the eleven key voices of one sound family into f32 mono buffers at
//! the caller's sample rate, with two deterministically seeded renderings per voice.
//!
//! The sounds are pebbles. A voice is one stone touching down (two for Space and for the catch),
//! and a stone is two layers: a short burst of band-limited noise, the surfaces meeting, and two
//! or three damped sine modes, the stone ringing. Both swell from nothing (`rise_ms`) instead of
//! starting at full level: no edge, so no click. Then a soft tanh saturation, a 300 Hz
//! second-order Butterworth high-pass, the family's low-pass, a 10 ms squared fade-out, and peak
//! normalisation to -3 dBFS.
//!
//! A `Family` is one sound the owner can pick: pebbles in the hand, by the water, on felt. Each
//! is one base stone (`Stone`), and a key's stone is the base stone scaled by a size (`sizes`):
//! frequencies and noise bands divide by it; decays, rises and settle times multiply by it. A
//! bigger stone is lower, slower and rounder. A family need not be made of stones: `recipe` is
//! the one place that says how a family's voices are built, and one that is added there is
//! rendered, banked and tested like these.
//!
//! The reference implementation is `pebble.js`, whose code the design's Sound board carries too
//! (`pebbleFamily`, `pebbleVoice`). It follows this file step for step, down to the order the
//! random numbers are drawn in. Two tests hold a sound to it. Every number of a recipe is data,
//! and the recipe test compares each one with the reference's. What the renderer makes of those
//! numbers is compared with what the reference's renderer makes of them, a millisecond at a time
//! (the reference test). A sound cannot change without one of them changing too.
//!
//! Three things here are what make every family and every seed pass #385's tests; undoing one
//! while tuning by ear fails the test named with it:
//! 1. The 300 Hz high-pass after the tanh. Without it the skirt of the damped sines and the
//!    tanh's intermodulation leave over 1% of a voice's energy below 300 Hz, which a phone
//!    speaker cannot play and only rattles at. (Test: under 1% of the energy below 300 Hz.)
//! 2. Order: tanh, the filters, then the fade, so the filters' tails also end at zero. (Test: a
//!    silent last sample.)
//! 3. Short decays: a press has at least 90% of its energy inside its first 40 ms. (Test: 90%
//!    inside 40 ms.)
const std = @import("std");

/// Number of distinct renderings pre-computed per voice for round-robin alternation.
pub const variants_per_voice: usize = 2;

/// Default base seed, the reference implementation's.
pub const default_seed: u32 = 7;

/// Target peak level of every rendered voice buffer, in dBFS.
pub const peak_dbfs: f32 = -3.0;

/// Supported sample-rate bounds in Hz: the range the voices are tested over. Every mode of every
/// family stays under 2.6 kHz, the start of a note and its jitter included, far below the
/// lowest rate's Nyquist (8 kHz), so nothing folds back.
pub const min_sample_rate: u32 = 16_000;
pub const max_sample_rate: u32 = 192_000;

/// Errors returned while rendering a voice or building a `Bank`.
pub const Error = error{InvalidSampleRate} || std.mem.Allocator.Error;

/// The sounds the owner can pick between (Settings, Key sounds). The names are the stored
/// setting's values and the codes cross JNI: neither may change once shipped. A family added
/// here needs its trim (`trimDb`) and its recipes (`recipe`), its row in the recipe test's
/// `expected_families` and in the reference test's renderings, and its gains in `KeyMixer`'s
/// volume test; the other tests take every family there is.
pub const Family = enum(u8) {
    /// Pebbles in the hand: a dry, round "tok".
    hand = 0,
    /// Pebbles by the water: a clear, round note whose pitch eases down as it rings.
    water = 1,
    /// Pebbles on felt: a muffled, low "tuk".
    felt = 2,

    /// All families in enum order.
    pub const all: []const Family = std.enums.values(Family);

    /// Total number of families.
    pub const count: usize = all.len;

    /// The family a new installation plays.
    pub const default: Family = .hand;

    /// Decodes a JNI integer family code, returning null for any unknown value.
    pub fn fromCode(code: i32) ?Family {
        return std.enums.fromInt(Family, code);
    }

    /// The family stored under `name` (the enum's own names), or null for any other text.
    pub fn fromName(name: []const u8) ?Family {
        return std.meta.stringToEnum(Family, name);
    }

    /// What makes this family as loud as the others, in dB. Every voice is rendered to the same
    /// peak, but a family whose stones ring shorter carries less energy at that peak and sounds
    /// quieter. derived: the reference's `trim_db`, the A-weighted energy of the family's base
    /// key against the sound #385 first shipped with, measured on the Sound board's buffers.
    pub fn trimDb(self: Family) f32 {
        return switch (self) {
            .hand => stones.hand.trim_db,
            .water => stones.water.trim_db,
            .felt => stones.felt.trim_db,
        };
    }
};

/// The eleven key sounds every family has. Their lengths and levels are the same in all of them.
pub const Voice = enum(u8) {
    /// A base editing key going down (70 ms, 0 dB): the family's base stone.
    base = 0,
    /// A navigation key going down (55 ms, 0 dB): a smaller, higher stone.
    nav = 1,
    /// Escape going down (85 ms, +1 dB): the biggest, lowest stone.
    esc = 2,
    /// A modifier going down (70 ms, 0 dB): a stone a little bigger than a base key's.
    mod_down = 3,
    /// A modifier latching as the finger lifts (55 ms, -12 dB): two small stones seating, the
    /// second one `latch_second_ms` after the first.
    mod_latch = 4,
    /// A modifier letting go as the finger lifts (40 ms, -10 dB): one short stone, its pitch
    /// easing down.
    mod_unlatch = 5,
    /// Space going down (90 ms, 0 dB): a big stone, then a small one beside it 6.5 ms later.
    space = 6,
    /// Enter going down (90 ms, +1 dB): a big stone with the fullest body.
    enter = 7,
    /// A finger lifting off a key (40 ms, -10 dB): a small, short touch whose pitch eases up.
    release = 8,
    /// Held-key repeat grain A (18 ms, along the repeat level curve).
    tick_a = 9,
    /// Held-key repeat grain B (18 ms): grain A, 6% lower.
    tick_b = 10,

    /// All voices in enum order.
    pub const all: []const Voice = std.enums.values(Voice);

    /// Total number of voices.
    pub const count: usize = all.len;

    /// Voice duration in milliseconds.
    pub fn durationMs(self: Voice) u32 {
        return switch (self) {
            .base => 70,
            .nav => 55,
            .esc => 85,
            .mod_down => 70,
            .mod_latch => 55,
            .mod_unlatch => 40,
            .space => 90,
            .enter => 90,
            .release => 40,
            .tick_a => 18,
            .tick_b => 18,
        };
    }

    /// Nominal playback level in dB. Repeat ticks start at -16 dB and ease down to -24 dB in
    /// `KeyMixer` over ~0.6 s of holding.
    pub fn nominalLevelDb(self: Voice) f32 {
        return switch (self) {
            .base, .nav, .mod_down, .space => 0.0,
            .esc, .enter => 1.0,
            .mod_latch => -12.0,
            .mod_unlatch, .release => -10.0,
            .tick_a, .tick_b => -16.0,
        };
    }

    /// Whether this voice is a key-press sound (whose energy must sit >= 90% within the first
    /// 40 ms).
    pub fn isPress(self: Voice) bool {
        return switch (self) {
            .base, .nav, .esc, .mod_down, .space, .enter => true,
            .mod_latch, .mod_unlatch, .release, .tick_a, .tick_b => false,
        };
    }

    /// Decodes a JNI integer voice code, returning null for any unknown value.
    pub fn fromCode(code: i32) ?Voice {
        return std.enums.fromInt(Voice, code);
    }
};

/// Exact sample count for a whole-millisecond duration at `sample_rate` (`floor(sr * ms / 1000)`).
pub fn sampleCount(sample_rate: u32, duration_ms: u32) usize {
    return (@as(usize, sample_rate) * @as(usize, duration_ms)) / 1000;
}

/// Deterministic per-(voice, variant) seed derived from `base_seed`. Bijective over all 22
/// `(voice, variant)` pairs for every `base_seed`, so distinct voices and variants never collide.
pub fn voiceSeed(base_seed: u32, voice: Voice, variant: u1) u32 {
    const idx: u32 = (@as(u32, @backingInt(voice)) << 1) | @as(u32, variant);
    var x: u32 = base_seed +% (idx +% 1) *% 0x9E3779B1;
    x ^= x >> 16;
    x *%= 0x7FEB352D;
    x ^= x >> 15;
    x *%= 0x846CA68B;
    x ^= x >> 16;
    return x;
}

/// Pre-rendered bank holding all `Voice.count` voices of one family, `variants_per_voice` variants
/// each, packed into one contiguous f32 slab. Value-movable: stores offsets rather than internal pointers.
pub const Bank = struct {
    sample_rate: u32,
    family: Family,
    seed: u32,
    storage: []f32,
    offsets: [Voice.count][variants_per_voice]usize,
    lengths: [Voice.count][variants_per_voice]usize,

    /// Renders every voice of `family` and both of its variants at `sample_rate` using
    /// deterministic seeds derived from `seed`. Caller frees with `deinit`.
    pub fn init(gpa: std.mem.Allocator, sample_rate: u32, family: Family, seed: u32) Error!Bank {
        try validateSampleRate(sample_rate);

        var offsets: [Voice.count][variants_per_voice]usize = undefined;
        var lengths: [Voice.count][variants_per_voice]usize = undefined;
        var total_samples: usize = 0;
        var max_voice_len: usize = 0;
        for (Voice.all) |voice| {
            const vi = @backingInt(voice);
            const len = sampleCount(sample_rate, voice.durationMs());
            max_voice_len = @max(max_voice_len, len);
            for (0..variants_per_voice) |variant| {
                offsets[vi][variant] = total_samples;
                lengths[vi][variant] = len;
                total_samples += len;
            }
        }

        const storage = try gpa.alloc(f32, total_samples);
        errdefer gpa.free(storage);

        const work = try gpa.alloc(f64, max_voice_len);
        defer gpa.free(work);

        const max_contact_len = @max(1, msToSamples(sample_rate, max_contact_ms));
        const contact_scratch = try gpa.alloc(f64, max_contact_len);
        defer gpa.free(contact_scratch);

        for (Voice.all) |voice| {
            const vi = @backingInt(voice);
            for (0..variants_per_voice) |variant| {
                const start = offsets[vi][variant];
                const len = lengths[vi][variant];
                const v_seed = voiceSeed(seed, voice, @intCast(variant));
                renderInto(
                    storage[start .. start + len],
                    work[0..len],
                    contact_scratch,
                    sample_rate,
                    recipe(family, voice),
                    v_seed,
                );
            }
        }

        return .{
            .sample_rate = sample_rate,
            .family = family,
            .seed = seed,
            .storage = storage,
            .offsets = offsets,
            .lengths = lengths,
        };
    }

    /// Releases the rendered sample slab and zeroes all offset/length tables so later `samples`
    /// calls on the same thread return empty slices rather than dangling bounds. Not safe while
    /// another thread may still be inside `KeyMixer.Mixer.render` with this bank: see the
    /// threading contract there.
    pub fn deinit(self: *Bank, gpa: std.mem.Allocator) void {
        gpa.free(self.storage);
        self.storage = &.{};
        self.offsets = @splat(@splat(0));
        self.lengths = @splat(@splat(0));
    }

    /// Returns the mono f32 buffer for `voice` and `variant` (0 or 1).
    pub fn samples(self: *const Bank, voice: Voice, variant: u1) []const f32 {
        const vi = @backingInt(voice);
        const start = self.offsets[vi][variant];
        const len = self.lengths[vi][variant];
        return self.storage[start .. start + len];
    }
};

/// Renders a single voice of `family` into a newly allocated mono f32 buffer at `sample_rate`
/// with `seed`. Same `(sample_rate, family, voice, seed)` always produces bit-for-bit identical
/// samples. Caller frees with `gpa.free`.
pub fn renderVoice(gpa: std.mem.Allocator, sample_rate: u32, family: Family, voice: Voice, seed: u32) Error![]f32 {
    try validateSampleRate(sample_rate);

    const len = sampleCount(sample_rate, voice.durationMs());
    const out = try gpa.alloc(f32, len);
    errdefer gpa.free(out);

    const work = try gpa.alloc(f64, len);
    defer gpa.free(work);

    const max_contact_len = @max(1, msToSamples(sample_rate, max_contact_ms));
    const contact_scratch = try gpa.alloc(f64, max_contact_len);
    defer gpa.free(contact_scratch);

    renderInto(out, work, contact_scratch, sample_rate, recipe(family, voice), seed);
    return out;
}

fn validateSampleRate(sample_rate: u32) Error!void {
    if (sample_rate < min_sample_rate or sample_rate > max_sample_rate) {
        return error.InvalidSampleRate;
    }
}

fn msToSamples(sample_rate: u32, ms: f64) usize {
    const raw = @floor(@as(f64, @floatFromInt(sample_rate)) * ms / 1000.0);
    if (raw <= 0.0) return 0;
    return @intFromFloat(raw);
}

/// Deterministic Mulberry32 PRNG matching the reference implementation's.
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

    /// Uniform float in [0, 1).
    fn uniform01(self: *Prng) f64 {
        return @as(f64, @floatFromInt(self.nextU32())) / 4294967296.0;
    }

    /// Standard normal sample via Box-Muller transform.
    fn gauss(self: *Prng) f64 {
        const u1_val = self.uniform01() + 1e-12;
        const u2_val = self.uniform01();
        return @sqrt(-2.0 * @log(u1_val)) * @cos(2.0 * std.math.pi * u2_val);
    }

    /// A factor uniformly within ±1.5% of 1 (`jitter_span` wide).
    fn jitterFactor(self: *Prng) f64 {
        return 1.0 + (self.uniform01() - 0.5) * jitter_span;
    }
};

/// A burst of band-limited noise: the key touching down. Gaussian noise with an exponential
/// decay, a one-pole high-pass at `lo_hz` then a one-pole low-pass at `hi_hz`, normalised to its
/// own peak and added at `at_ms` with `gain`.
pub const Contact = struct {
    ms: f64,
    /// Time constant of the round start: the noise swells as `1 - e^(-t / rise_ms)` before the
    /// band filters, so the touch has no edge. 0 starts it at full level.
    rise_ms: f64 = 0.0,
    tau_ms: f64,
    lo_hz: f64,
    hi_hz: f64,
    at_ms: f64,
    gain: f64,
};

/// A group of damped sine modes at `f_hz × ratios`, each with its own decay and amplitude, added
/// at `at_ms` with `gain`.
pub const Modes = struct {
    /// The group's base frequency, before the rendering's ±1.5% jitter.
    f_hz: f64,
    ratios: []const f64,
    taus_ms: []const f64,
    amps: []const f64,
    /// How long the modes run, in ms; null runs them for the voice's whole length.
    ms: ?f64 = null,
    /// Time constant of the round start: every mode swells as `1 - e^(-t / rise_ms)`. 0 starts
    /// the modes at full level.
    rise_ms: f64 = 0.0,
    /// How far above its frequency each mode starts (0.05 = 5%; negative starts below and rises),
    /// settling with the time constant `settle_ms`. A time of 0 counts as the default, as the
    /// reference has it.
    settle: f64 = 0.0,
    settle_ms: f64 = default_settle_ms,
    at_ms: f64,
    gain: f64,
    /// Uses the jitter drawn for the group before it instead of drawing its own.
    shares_jitter: bool = false,
};

/// One layer of a voice. The layers are rendered in order, and the order matters: each one draws
/// its noise or its jitter from the voice's generator in turn.
pub const Layer = union(enum) {
    contact: Contact,
    modes: Modes,
};

/// Everything that defines a voice's sound: its layers and its saturation drive. The voice's
/// length and level are `Voice.durationMs` and `Voice.nominalLevelDb`.
pub const Recipe = struct {
    layers: []const Layer,
    drive: f64,
    /// Corner of a second-order Butterworth low-pass after the high-pass, which takes the
    /// sparkle off the modes and the `tanh`'s overtones; null leaves the voice as it is.
    lowpass_hz: ?f64 = null,
};

/// Attack: a raised cosine over the first `attack_ms` of every voice.
pub const attack_ms: f64 = 0.15;
/// Fade-out: a squared ramp over the last `fade_ms` of every voice.
pub const fade_ms: f64 = 10.0;
/// Corner of the second-order Butterworth high-pass every voice goes through.
pub const highpass_hz: f64 = 300.0;
/// Time constant of the pitch settling of `Modes.settle` when a layer names none, in ms.
pub const default_settle_ms: f64 = 8.0;
/// Full width of a rendering's frequency jitter: ±1.5%.
pub const jitter_span: f64 = 0.03;
/// The longest contact of any recipe, in ms; sizes the scratch buffer contacts are built in.
/// The felt family's Esc: its 7 ms touch on the biggest stone (× 1.26).
pub const max_contact_ms: f64 = 8.82;
/// When the catch's second stone lands, in ms after the first: the second pulse of the haptic
/// catch (`KeyFeel.latch_delay_ms`). The two move together.
pub const latch_second_ms: f64 = 35.0;

/// The recipe of `voice` in `family`: the sound, as data. Changing a number here changes what
/// the owner picked by ear; the recipe test holds every one of them.
pub fn recipe(family: Family, voice: Voice) Recipe {
    return switch (family) {
        .hand => pebble(stones.hand, voice),
        .water => pebble(stones.water, voice),
        .felt => pebble(stones.felt, voice),
    };
}

/// A pebble family's base stone, the one a base key plays, and what its repeat grains are.
const Stone = struct {
    /// The lowest mode of the base stone, in Hz.
    f0: f64,
    drive: f64,
    lowpass_hz: f64,
    /// See `Family.trimDb`.
    trim_db: f32,
    /// The modes: each one's frequency over `f0`, decay and amplitude. Short voices use the
    /// first two.
    ratios: [3]f64,
    taus_ms: [3]f64,
    amps: [3]f64,
    /// Round start of the modes.
    rise_ms: f64,
    /// Pitch settling of the modes: how far above, and the time constant.
    settle: f64,
    settle_ms: f64,
    body_gain: f64,
    /// The touch: the noise of the surfaces meeting.
    touch: struct { ms: f64, rise_ms: f64, tau_ms: f64, lo_hz: f64, hi_hz: f64, gain: f64 },
    /// Repeat grain A's lowest mode, in Hz; grain B's is `tick_b` times it.
    tick_hz: f64,
    tick_b: f64,
    /// A grain's decays, over those of a stone of its size.
    tick_decay: f64,
};

const stones = struct {
    /// Dry and round: inharmonic ratios close to a real stone's, the plainest touch.
    const hand: Stone = .{
        .f0 = 660.0,
        .drive = 0.9,
        .lowpass_hz = 4500.0,
        .trim_db = 5.2,
        .ratios = .{ 1.0, 1.53, 2.37 },
        .taus_ms = .{ 10.0, 5.0, 3.0 },
        .amps = .{ 1.0, 0.34, 0.14 },
        .rise_ms = 0.35,
        .settle = 0.04,
        .settle_ms = 4.0,
        .body_gain = 0.9,
        .touch = .{ .ms = 3.0, .rise_ms = 0.25, .tau_ms = 0.6, .lo_hz = 800.0, .hi_hz = 2400.0, .gain = 0.3 },
        .tick_hz = 1180.0,
        .tick_b = 0.94,
        .tick_decay = 0.35,
    };
    /// Clear and round: almost a pure tone, its pitch easing down for as long as it rings.
    const water: Stone = .{
        .f0 = 610.0,
        .drive = 0.7,
        .lowpass_hz = 3200.0,
        .trim_db = 3.6,
        .ratios = .{ 1.0, 2.0, 3.2 },
        .taus_ms = .{ 13.0, 5.0, 2.5 },
        .amps = .{ 1.0, 0.16, 0.05 },
        .rise_ms = 1.1,
        .settle = 0.05,
        .settle_ms = 20.0,
        .body_gain = 0.9,
        .touch = .{ .ms = 4.0, .rise_ms = 0.5, .tau_ms = 0.9, .lo_hz = 500.0, .hi_hz = 1500.0, .gain = 0.14 },
        .tick_hz = 1040.0,
        .tick_b = 0.94,
        .tick_decay = 0.35,
    };
    /// Muffled and low: the most noise, the shortest ring, the lowest low-pass.
    const felt: Stone = .{
        .f0 = 560.0,
        .drive = 0.7,
        .lowpass_hz = 2000.0,
        .trim_db = 6.5,
        .ratios = .{ 1.0, 1.5, 2.0 },
        .taus_ms = .{ 8.0, 4.5, 3.0 },
        .amps = .{ 1.0, 0.3, 0.12 },
        .rise_ms = 1.6,
        .settle = 0.05,
        .settle_ms = 6.0,
        .body_gain = 0.9,
        .touch = .{ .ms = 7.0, .rise_ms = 0.8, .tau_ms = 1.8, .lo_hz = 600.0, .hi_hz = 1000.0, .gain = 0.45 },
        .tick_hz = 900.0,
        .tick_b = 0.94,
        .tick_decay = 0.35,
    };
};

/// How big each key's stone is, relative to the base key's.
const sizes = struct {
    const nav: f64 = 0.82;
    const mod_down: f64 = 1.08;
    const enter: f64 = 1.15;
    const space: f64 = 1.2;
    const esc: f64 = 1.26;
    const release: f64 = 0.89;
    /// The catch's two small stones.
    const latch_first: f64 = 0.62;
    const latch_second: f64 = 0.52;
    /// The small stone beside Space's big one.
    const space_second: f64 = 0.93;
};

/// What one stone of a voice does with the family's base stone.
const Touch = struct {
    size: f64 = 1.0,
    /// How many of the base stone's modes ring.
    partials: usize = 3,
    /// Scales the decays, on top of the size.
    decay: f64 = 1.0,
    /// Scales the modes' round start, on top of the size.
    rise: f64 = 1.0,
    /// Scales the touch's noise.
    touch: f64 = 1.0,
    /// Scales the modes: the weight of the body.
    weight: f64 = 1.0,
    /// Scales the whole stone, noise and modes.
    gain: f64 = 1.0,
    /// Pitch settling other than the base stone's, and its time constant before the size.
    settle: ?f64 = null,
    settle_ms: ?f64 = null,
    at_ms: f64 = 0.0,
    /// How long the modes run; null runs them for the voice's whole length.
    ms: ?f64 = null,
};

/// Rounded to three decimals, as the reference rounds every scaled number: what was heard and
/// picked is the rounded value.
fn r3(v: f64) f64 {
    return @round(v * 1000.0) / 1000.0;
}

/// One stone: its touch, then its modes. The order of every product is the reference's, so the
/// rounding lands on the same side.
fn stone(comptime s: Stone, comptime t: Touch) [2]Layer {
    // The reference leaves a silent touch out, and with it the noise it would have drawn from
    // the voice's generator: every layer after it would differ. None is silent today.
    if (s.touch.gain * t.touch <= 0.0) @compileError("a stone with no touch: leave the contact layer out, as the reference does");
    const n = t.partials;
    const ratios = s.ratios[0..n].*;
    const amps = s.amps[0..n].*;
    const taus = comptime scaled: {
        var out: [n]f64 = undefined;
        for (&out, s.taus_ms[0..n]) |*tau, base| tau.* = r3(base * t.size * t.decay);
        break :scaled out;
    };
    return .{
        .{ .contact = .{
            .ms = r3(s.touch.ms * t.size),
            .rise_ms = r3(s.touch.rise_ms * t.size),
            .tau_ms = r3(s.touch.tau_ms * t.size),
            .lo_hz = r3(s.touch.lo_hz / t.size),
            .hi_hz = r3(s.touch.hi_hz / t.size),
            .at_ms = t.at_ms,
            .gain = r3(s.touch.gain * t.touch * t.gain),
        } },
        .{ .modes = .{
            .f_hz = r3(s.f0 / t.size),
            .ratios = &ratios,
            .taus_ms = &taus,
            .amps = &amps,
            .ms = t.ms,
            .rise_ms = r3(s.rise_ms * t.size * t.rise),
            .settle = t.settle orelse s.settle,
            .settle_ms = r3((t.settle_ms orelse s.settle_ms) * t.size),
            .at_ms = t.at_ms,
            .gain = r3(s.body_gain * t.weight * t.gain),
        } },
    };
}

/// A repeat grain at `f_hz`: the stone small enough to ring there, with shorter decays and a
/// quicker start than its size alone would give, and the base stone's own settle time.
fn grain(comptime s: Stone, comptime f_hz: f64) [2]Layer {
    return stone(s, .{
        .size = s.f0 / f_hz,
        .partials = 2,
        .decay = (f_hz / s.f0) * s.tick_decay,
        .rise = (f_hz / s.f0) * 0.7,
        .settle_ms = s.settle_ms * f_hz / s.f0,
    });
}

/// The eleven voices of the pebble family whose base stone is `s`.
fn pebble(comptime s: Stone, voice: Voice) Recipe {
    const layers: []const Layer = switch (voice) {
        .base => comptime &stone(s, .{}),
        .nav => comptime &stone(s, .{ .size = sizes.nav, .weight = 0.9 }),
        .esc => comptime &stone(s, .{ .size = sizes.esc, .weight = 1.1 }),
        .mod_down => comptime &stone(s, .{ .size = sizes.mod_down }),
        // Two small stones seating, the second with the haptic catch's second pulse.
        .mod_latch => comptime &(stone(s, .{ .size = sizes.latch_first, .partials = 2, .decay = 0.7, .touch = 0.7 }) ++
            stone(s, .{ .size = sizes.latch_second, .partials = 2, .decay = 0.75, .touch = 0.5, .at_ms = latch_second_ms, .gain = 0.55, .ms = 20.0 })),
        // Letting go: one stone, its pitch easing down.
        .mod_unlatch => comptime &stone(s, .{ .partials = 2, .decay = 0.6, .touch = 0.5, .settle = 0.05, .settle_ms = 10.0 }),
        // The wide key: a big stone, then a small one touching down beside it.
        .space => comptime &(stone(s, .{ .size = sizes.space }) ++
            stone(s, .{ .size = sizes.space_second, .partials = 2, .decay = 0.5, .touch = 0.5, .at_ms = 6.5, .gain = 0.26, .ms = 25.0 })),
        .enter => comptime &stone(s, .{ .size = sizes.enter, .weight = 1.15, .decay = 1.1 }),
        // Lifting off: a smaller, shorter touch whose pitch eases up instead of down.
        .release => comptime &stone(s, .{ .size = sizes.release, .partials = 2, .decay = 0.55, .touch = 0.45, .settle = -0.03, .settle_ms = 5.0 }),
        .tick_a => comptime &grain(s, s.tick_hz),
        .tick_b => comptime &grain(s, s.tick_hz * s.tick_b),
    };
    return .{ .layers = layers, .drive = s.drive, .lowpass_hz = s.lowpass_hz };
}

fn renderInto(
    out: []f32,
    work: []f64,
    contact_scratch: []f64,
    sample_rate: u32,
    r: Recipe,
    seed: u32,
) void {
    std.debug.assert(out.len == work.len);
    @memset(work, 0.0);
    var rng = Prng.init(seed);

    var jitter: f64 = 1.0;
    for (r.layers) |layer| switch (layer) {
        .contact => |c| addContact(work, contact_scratch, sample_rate, &rng, c),
        .modes => |m| {
            if (!m.shares_jitter) jitter = rng.jitterFactor();
            addModes(work, sample_rate, m.f_hz * jitter, m);
        },
    };
    finish(work, sample_rate, r);

    for (out, work) |*dst, src| {
        dst.* = @floatCast(src);
    }
}

/// The swell of a round start `t_s` seconds in: `1 - e^(-t / rise_ms)`, or 1 when there is none.
fn roundStart(rise_ms: f64, t_s: f64) f64 {
    if (rise_ms <= 0.0) return 1.0;
    return 1.0 - @exp(-t_s / (rise_ms / 1000.0));
}

/// The level of the noise of `c`, before its band filters, `t_s` seconds in: the round start
/// times the decay. It peaks at `rise × ln(1 + tau / rise)`.
fn contactEnvelope(c: Contact, t_s: f64) f64 {
    return roundStart(c.rise_ms, t_s) * @exp(-t_s / (c.tau_ms / 1000.0));
}

/// How far above its settled frequency a mode of `m` runs `t_s` seconds in, as a factor:
/// `1 + settle × e^(-t / settle_ms)`.
fn pitchBend(m: Modes, t_s: f64) f64 {
    if (m.settle == 0.0) return 1.0;
    const settle_ms = if (m.settle_ms > 0.0) m.settle_ms else default_settle_ms;
    return 1.0 + m.settle * @exp(-t_s / (settle_ms / 1000.0));
}

fn addContact(dst: []f64, scratch: []f64, sample_rate: u32, rng: *Prng, c: Contact) void {
    const n = @min(msToSamples(sample_rate, c.ms), scratch.len);
    if (n == 0) return;

    const sr: f64 = @floatFromInt(sample_rate);
    const a = @exp(-2.0 * std.math.pi * c.lo_hz / sr);
    const b = @exp(-2.0 * std.math.pi * c.hi_hz / sr);

    var prev_x: f64 = 0.0;
    var prev_y: f64 = 0.0;
    var acc: f64 = 0.0;
    var peak: f64 = 1e-9;

    for (0..n) |i| {
        const t = @as(f64, @floatFromInt(i)) / sr;
        const v = rng.gauss() * contactEnvelope(c, t);
        const y = a * (prev_y + v - prev_x);
        prev_x = v;
        prev_y = y;
        acc = (1.0 - b) * y + b * acc;
        scratch[i] = acc;
        peak = @max(peak, @abs(acc));
    }

    const start = msToSamples(sample_rate, c.at_ms);
    const scale = c.gain / peak;
    var i: usize = 0;
    while (i < n and start + i < dst.len) : (i += 1) {
        dst[start + i] += scale * scratch[i];
    }
}

/// Adds the modes of `m` at `f_hz` (its base frequency with the rendering's jitter applied),
/// running for `m.ms`, or to the end of `dst` when it names no length.
fn addModes(dst: []f64, sample_rate: u32, f_hz: f64, m: Modes) void {
    std.debug.assert(m.ratios.len == m.taus_ms.len and m.ratios.len == m.amps.len);
    const n = if (m.ms) |ms| msToSamples(sample_rate, ms) else dst.len;
    const start = msToSamples(sample_rate, m.at_ms);
    if (start >= dst.len or n == 0) return;
    const count = @min(n, dst.len - start);

    const sr: f64 = @floatFromInt(sample_rate);

    for (m.ratios, m.taus_ms, m.amps) |ratio, tau_ms, amp| {
        const tau_s = tau_ms / 1000.0;
        const mode_gain = m.gain * amp;
        const base_step = 2.0 * std.math.pi * f_hz * ratio / sr;
        var phase: f64 = 0.0;
        for (0..count) |i| {
            const t = @as(f64, @floatFromInt(i)) / sr;
            phase += base_step * pitchBend(m, t);
            dst[start + i] += mode_gain * roundStart(m.rise_ms, t) * @exp(-t / tau_s) * @sin(phase);
        }
    }
}

/// The last steps of every voice, in this order: the raised-cosine attack, the soft `tanh`
/// saturation, the high-pass, the recipe's low-pass, the squared fade-out, and the peak
/// normalisation to -3 dBFS.
fn finish(x: []f64, sample_rate: u32, r: Recipe) void {
    if (x.len == 0) return;
    applyAttack(x, sample_rate);
    saturate(x, r.drive);
    // Removes the skirt of the damped sines and the tanh's intermodulation below 300 Hz, which a
    // phone speaker would only turn into rattle.
    applyBiquad(x, sample_rate, highpass_hz, .high_pass);
    if (r.lowpass_hz) |hz| applyBiquad(x, sample_rate, hz, .low_pass);
    applyFade(x, sample_rate);
    normalisePeak(x);
}

/// A raised cosine from 0 up to 1 over the first `attack_ms` (at least one sample): the first
/// sample is silent.
fn applyAttack(x: []f64, sample_rate: u32) void {
    const attack = @min(x.len, @max(@as(usize, 1), msToSamples(sample_rate, attack_ms)));
    const attack_f: f64 = @floatFromInt(attack);
    for (0..attack) |i| {
        const w = 0.5 - 0.5 * @cos(std.math.pi * @as(f64, @floatFromInt(i)) / attack_f);
        x[i] *= w;
    }
}

/// Soft saturation `tanh(drive × x) / tanh(drive)`: ±1 stays ±1, anything smaller is lifted.
fn saturate(x: []f64, drive: f64) void {
    const norm_tanh = std.math.tanh(drive);
    for (x) |*s| {
        s.* = std.math.tanh(drive * s.*) / norm_tanh;
    }
}

/// A squared ramp from 1 down towards 0 over the last `fade_ms`.
fn applyFade(x: []f64, sample_rate: u32) void {
    const fade = @min(x.len, msToSamples(sample_rate, fade_ms));
    if (fade == 0) return;
    const fade_f: f64 = @floatFromInt(fade);
    const tail_start = x.len - fade;
    for (0..fade) |i| {
        const r = 1.0 - @as(f64, @floatFromInt(i)) / fade_f;
        x[tail_start + i] *= r * r;
    }
}

/// Scales `x` so its largest sample sits at `peak_dbfs`.
fn normalisePeak(x: []f64) void {
    var peak: f64 = 1e-9;
    for (x) |s| peak = @max(peak, @abs(s));
    const target_peak = std.math.pow(f64, 10.0, @as(f64, peak_dbfs) / 20.0);
    const scale = target_peak / peak;
    for (x) |*s| s.* *= scale;
}

const Pass = enum { high_pass, low_pass };

/// Second-order Butterworth biquad (Q = 1/sqrt(2)) at `cutoff_hz`, passing what is above it or
/// what is below it.
fn applyBiquad(x: []f64, sample_rate: u32, cutoff_hz: f64, pass: Pass) void {
    const sr: f64 = @floatFromInt(sample_rate);
    const w0 = 2.0 * std.math.pi * cutoff_hz / sr;
    const c = @cos(w0);
    const s = @sin(w0);
    const q = std.math.sqrt1_2;
    const alpha = s / (2.0 * q);
    const a0 = 1.0 + alpha;

    const b0 = switch (pass) {
        .high_pass => ((1.0 + c) * 0.5) / a0,
        .low_pass => ((1.0 - c) * 0.5) / a0,
    };
    const b1 = switch (pass) {
        .high_pass => -(1.0 + c) / a0,
        .low_pass => (1.0 - c) / a0,
    };
    const b2 = b0;
    const a1 = (-2.0 * c) / a0;
    const a2 = (1.0 - alpha) / a0;

    var x1: f64 = 0.0;
    var x2: f64 = 0.0;
    var y1: f64 = 0.0;
    var y2: f64 = 0.0;
    for (x) |*slot| {
        const x0 = slot.*;
        const y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
        slot.* = y0;
        x2 = x1;
        x1 = x0;
        y2 = y1;
        y1 = y0;
    }
}

// ---- Unit tests ----

const testing = std.testing;

/// Computes the fraction of total energy strictly below `cutoff_hz` via an N-point zero-padded
/// DFT (Parseval's theorem: sum |X[k]|^2 = N * sum x[n]^2), evaluating low bins with Goertzel.
fn lowBandEnergyRatio(samples: []const f32, sample_rate: u32, cutoff_hz: f64) f64 {
    var total_energy: f64 = 0.0;
    for (samples) |s| {
        const v: f64 = s;
        total_energy += v * v;
    }
    if (total_energy == 0.0) return 0.0;

    var nfft: usize = 8192;
    while (nfft < samples.len) nfft *= 2;
    const nfft_f: f64 = @floatFromInt(nfft);
    const sr_f: f64 = @floatFromInt(sample_rate);

    var low_spec_energy: f64 = 0.0;
    var k: usize = 0;
    while (@as(f64, @floatFromInt(k)) * sr_f / nfft_f < cutoff_hz) : (k += 1) {
        if (k == 0) {
            var dc: f64 = 0.0;
            for (samples) |s| dc += @as(f64, s);
            low_spec_energy += dc * dc;
            continue;
        }
        const omega = 2.0 * std.math.pi * @as(f64, @floatFromInt(k)) / nfft_f;
        const coeff = 2.0 * @cos(omega);
        var s_prev: f64 = 0.0;
        var s_prev2: f64 = 0.0;
        for (samples) |sample| {
            const s = @as(f64, sample) + coeff * s_prev - s_prev2;
            s_prev2 = s_prev;
            s_prev = s;
        }
        const power = s_prev * s_prev + s_prev2 * s_prev2 - coeff * s_prev * s_prev2;
        const weight: f64 = if (k * 2 == nfft) 1.0 else 2.0;
        low_spec_energy += weight * power;
    }
    return low_spec_energy / (nfft_f * total_energy);
}

fn peakDbfs(samples: []const f32) f64 {
    var peak: f64 = 0.0;
    for (samples) |s| peak = @max(peak, @abs(@as(f64, s)));
    return 20.0 * @log10(peak);
}

fn earlyEnergyRatio(samples: []const f32, first_count: usize) f64 {
    const n = @min(samples.len, first_count);
    var early: f64 = 0.0;
    var total: f64 = 0.0;
    for (samples, 0..) |s, i| {
        const e = @as(f64, s) * @as(f64, s);
        total += e;
        if (i < n) early += e;
    }
    if (total == 0.0) return 0.0;
    return early / total;
}

test "KeySynth: earlyEnergyRatio self-check on a buffer with all its energy in a known part" {
    // Constant level over the first 300 of 400 samples: 3/4 of the energy is in them, half of it
    // in the first 150, all of it in any window past 300.
    var buf: [400]f32 = @splat(0.0);
    @memset(buf[0..300], 0.5);
    try testing.expectApproxEqAbs(@as(f64, 0.5), earlyEnergyRatio(&buf, 150), 1e-12);
    try testing.expectApproxEqAbs(@as(f64, 1.0), earlyEnergyRatio(&buf, 300), 1e-12);
    try testing.expectApproxEqAbs(@as(f64, 1.0), earlyEnergyRatio(&buf, 4000), 1e-12);
    try testing.expectEqual(@as(f64, 0.0), earlyEnergyRatio(&buf, 0));
    // The same energy at the far end instead: none of it is early.
    var late: [400]f32 = @splat(0.0);
    @memset(late[300..], 0.5);
    try testing.expectEqual(@as(f64, 0.0), earlyEnergyRatio(&late, 300));
}

test "KeySynth: lowBandEnergyRatio self-check on pure 150 Hz and 1000 Hz tones" {
    const sr: u32 = 48_000;
    const n = sampleCount(sr, 70);
    var low_tone: [3360]f32 = undefined;
    var high_tone: [3360]f32 = undefined;
    for (0..n) |i| {
        const t = @as(f64, @floatFromInt(i)) / @as(f64, @floatFromInt(sr));
        low_tone[i] = @floatCast(@sin(2.0 * std.math.pi * 150.0 * t));
        high_tone[i] = @floatCast(@sin(2.0 * std.math.pi * 1000.0 * t));
    }
    try testing.expect(lowBandEnergyRatio(&low_tone, sr, 300.0) > 0.95);
    try testing.expect(lowBandEnergyRatio(&high_tone, sr, 300.0) < 0.01);
}

/// Every voice's length and level, whether it is a press, and the sample counts the length comes
/// to at the two common rates. The same in every family.
const VoiceRow = struct { voice: Voice, ms: u32, db: f32, press: bool, len_48k: usize, len_44k: usize };
const voice_table = [_]VoiceRow{
    .{ .voice = .base, .ms = 70, .db = 0.0, .press = true, .len_48k = 3360, .len_44k = 3087 },
    .{ .voice = .nav, .ms = 55, .db = 0.0, .press = true, .len_48k = 2640, .len_44k = 2425 },
    .{ .voice = .esc, .ms = 85, .db = 1.0, .press = true, .len_48k = 4080, .len_44k = 3748 },
    .{ .voice = .mod_down, .ms = 70, .db = 0.0, .press = true, .len_48k = 3360, .len_44k = 3087 },
    .{ .voice = .mod_latch, .ms = 55, .db = -12.0, .press = false, .len_48k = 2640, .len_44k = 2425 },
    .{ .voice = .mod_unlatch, .ms = 40, .db = -10.0, .press = false, .len_48k = 1920, .len_44k = 1764 },
    .{ .voice = .space, .ms = 90, .db = 0.0, .press = true, .len_48k = 4320, .len_44k = 3969 },
    .{ .voice = .enter, .ms = 90, .db = 1.0, .press = true, .len_48k = 4320, .len_44k = 3969 },
    .{ .voice = .release, .ms = 40, .db = -10.0, .press = false, .len_48k = 1920, .len_44k = 1764 },
    .{ .voice = .tick_a, .ms = 18, .db = -16.0, .press = false, .len_48k = 864, .len_44k = 793 },
    .{ .voice = .tick_b, .ms = 18, .db = -16.0, .press = false, .len_48k = 864, .len_44k = 793 },
};

test "KeySynth: every voice's length, level and press flag, in enum order" {
    try testing.expectEqual(Voice.count, voice_table.len);
    for (voice_table, Voice.all) |row, voice| {
        try testing.expectEqual(voice, row.voice);
        try testing.expectEqual(row.ms, voice.durationMs());
        try testing.expectEqual(row.db, voice.nominalLevelDb());
        try testing.expectEqual(row.press, voice.isPress());
        try testing.expectEqual(row.len_48k, sampleCount(48_000, voice.durationMs()));
        try testing.expectEqual(row.len_44k, sampleCount(44_100, voice.durationMs()));
    }
}

// The sounds the owner picked between, value by value. The numbers below are the reference
// implementation's (`pebble.js`: `family('a')`, `family('b')`, `family('c')`, the layers the Sound
// board plays), not this file's: a recipe constant that changes must be changed here too, on
// purpose. Values are compared, not rendered samples, which could differ between x86-64 and
// aarch64. No value is kept different from the reference's.
const ExpectedVoice = struct { voice: Voice, layers: []const Layer };
const ExpectedFamily = struct {
    family: Family,
    name: []const u8,
    code: i32,
    drive: f64,
    /// Null for a family with no low-pass.
    lowpass_hz: ?f64,
    trim_db: f32,
    voices: []const ExpectedVoice,
};

/// A stone's touch: noise for `ms`, swelling over `rise_ms` and decaying over `tau_ms`, between
/// `lo_hz` and `hi_hz`.
fn touch(at_ms: f64, ms: f64, rise_ms: f64, tau_ms: f64, lo_hz: f64, hi_hz: f64, gain: f64) Layer {
    return .{ .contact = .{
        .ms = ms,
        .rise_ms = rise_ms,
        .tau_ms = tau_ms,
        .lo_hz = lo_hz,
        .hi_hz = hi_hz,
        .at_ms = at_ms,
        .gain = gain,
    } };
}

/// A stone's ring: modes at `f_hz × ratios`, swelling over `rise_ms`, starting `settle` above
/// their pitch and settling over `settle_ms`; `ms` is null when they run the voice's length.
fn ring(
    at_ms: f64,
    f_hz: f64,
    ratios: []const f64,
    taus_ms: []const f64,
    amps: []const f64,
    rise_ms: f64,
    settle: f64,
    settle_ms: f64,
    gain: f64,
    ms: ?f64,
) Layer {
    return .{ .modes = .{
        .f_hz = f_hz,
        .ratios = ratios,
        .taus_ms = taus_ms,
        .amps = amps,
        .ms = ms,
        .rise_ms = rise_ms,
        .settle = settle,
        .settle_ms = settle_ms,
        .at_ms = at_ms,
        .gain = gain,
    } };
}

const hand_voices = [_]ExpectedVoice{
    .{ .voice = .base, .layers = &.{
        touch(0.0, 3.0, 0.25, 0.6, 800.0, 2400.0, 0.3),
        ring(0.0, 660.0, &.{ 1.0, 1.53, 2.37 }, &.{ 10.0, 5.0, 3.0 }, &.{ 1.0, 0.34, 0.14 }, 0.35, 0.04, 4.0, 0.9, null),
    } },
    .{ .voice = .nav, .layers = &.{
        touch(0.0, 2.46, 0.205, 0.492, 975.61, 2926.829, 0.3),
        ring(0.0, 804.878, &.{ 1.0, 1.53, 2.37 }, &.{ 8.2, 4.1, 2.46 }, &.{ 1.0, 0.34, 0.14 }, 0.287, 0.04, 3.28, 0.81, null),
    } },
    .{ .voice = .esc, .layers = &.{
        touch(0.0, 3.78, 0.315, 0.756, 634.921, 1904.762, 0.3),
        ring(0.0, 523.81, &.{ 1.0, 1.53, 2.37 }, &.{ 12.6, 6.3, 3.78 }, &.{ 1.0, 0.34, 0.14 }, 0.441, 0.04, 5.04, 0.99, null),
    } },
    .{ .voice = .mod_down, .layers = &.{
        touch(0.0, 3.24, 0.27, 0.648, 740.741, 2222.222, 0.3),
        ring(0.0, 611.111, &.{ 1.0, 1.53, 2.37 }, &.{ 10.8, 5.4, 3.24 }, &.{ 1.0, 0.34, 0.14 }, 0.378, 0.04, 4.32, 0.9, null),
    } },
    .{ .voice = .mod_latch, .layers = &.{
        touch(0.0, 1.86, 0.155, 0.372, 1290.323, 3870.968, 0.21),
        ring(0.0, 1064.516, &.{ 1.0, 1.53 }, &.{ 4.34, 2.17 }, &.{ 1.0, 0.34 }, 0.217, 0.04, 2.48, 0.9, null),
        touch(35.0, 1.56, 0.13, 0.312, 1538.462, 4615.385, 0.083),
        ring(35.0, 1269.231, &.{ 1.0, 1.53 }, &.{ 3.9, 1.95 }, &.{ 1.0, 0.34 }, 0.182, 0.04, 2.08, 0.495, 20.0),
    } },
    .{ .voice = .mod_unlatch, .layers = &.{
        touch(0.0, 3.0, 0.25, 0.6, 800.0, 2400.0, 0.15),
        ring(0.0, 660.0, &.{ 1.0, 1.53 }, &.{ 6.0, 3.0 }, &.{ 1.0, 0.34 }, 0.35, 0.05, 10.0, 0.9, null),
    } },
    .{ .voice = .space, .layers = &.{
        touch(0.0, 3.6, 0.3, 0.72, 666.667, 2000.0, 0.3),
        ring(0.0, 550.0, &.{ 1.0, 1.53, 2.37 }, &.{ 12.0, 6.0, 3.6 }, &.{ 1.0, 0.34, 0.14 }, 0.42, 0.04, 4.8, 0.9, null),
        touch(6.5, 2.79, 0.233, 0.558, 860.215, 2580.645, 0.039),
        ring(6.5, 709.677, &.{ 1.0, 1.53 }, &.{ 4.65, 2.325 }, &.{ 1.0, 0.34 }, 0.326, 0.04, 3.72, 0.234, 25.0),
    } },
    .{ .voice = .enter, .layers = &.{
        touch(0.0, 3.45, 0.288, 0.69, 695.652, 2086.957, 0.3),
        ring(0.0, 573.913, &.{ 1.0, 1.53, 2.37 }, &.{ 12.65, 6.325, 3.795 }, &.{ 1.0, 0.34, 0.14 }, 0.402, 0.04, 4.6, 1.035, null),
    } },
    .{ .voice = .release, .layers = &.{
        touch(0.0, 2.67, 0.223, 0.534, 898.876, 2696.629, 0.135),
        ring(0.0, 741.573, &.{ 1.0, 1.53 }, &.{ 4.895, 2.448 }, &.{ 1.0, 0.34 }, 0.312, -0.03, 4.45, 0.9, null),
    } },
    .{ .voice = .tick_a, .layers = &.{
        touch(0.0, 1.678, 0.14, 0.336, 1430.303, 4290.909, 0.3),
        ring(0.0, 1180.0, &.{ 1.0, 1.53 }, &.{ 3.5, 1.75 }, &.{ 1.0, 0.34 }, 0.245, 0.04, 4.0, 0.9, null),
    } },
    .{ .voice = .tick_b, .layers = &.{
        touch(0.0, 1.785, 0.149, 0.357, 1344.485, 4033.455, 0.3),
        ring(0.0, 1109.2, &.{ 1.0, 1.53 }, &.{ 3.5, 1.75 }, &.{ 1.0, 0.34 }, 0.245, 0.04, 4.0, 0.9, null),
    } },
};

const water_voices = [_]ExpectedVoice{
    .{ .voice = .base, .layers = &.{
        touch(0.0, 4.0, 0.5, 0.9, 500.0, 1500.0, 0.14),
        ring(0.0, 610.0, &.{ 1.0, 2.0, 3.2 }, &.{ 13.0, 5.0, 2.5 }, &.{ 1.0, 0.16, 0.05 }, 1.1, 0.05, 20.0, 0.9, null),
    } },
    .{ .voice = .nav, .layers = &.{
        touch(0.0, 3.28, 0.41, 0.738, 609.756, 1829.268, 0.14),
        ring(0.0, 743.902, &.{ 1.0, 2.0, 3.2 }, &.{ 10.66, 4.1, 2.05 }, &.{ 1.0, 0.16, 0.05 }, 0.902, 0.05, 16.4, 0.81, null),
    } },
    .{ .voice = .esc, .layers = &.{
        touch(0.0, 5.04, 0.63, 1.134, 396.825, 1190.476, 0.14),
        ring(0.0, 484.127, &.{ 1.0, 2.0, 3.2 }, &.{ 16.38, 6.3, 3.15 }, &.{ 1.0, 0.16, 0.05 }, 1.386, 0.05, 25.2, 0.99, null),
    } },
    .{ .voice = .mod_down, .layers = &.{
        touch(0.0, 4.32, 0.54, 0.972, 462.963, 1388.889, 0.14),
        ring(0.0, 564.815, &.{ 1.0, 2.0, 3.2 }, &.{ 14.04, 5.4, 2.7 }, &.{ 1.0, 0.16, 0.05 }, 1.188, 0.05, 21.6, 0.9, null),
    } },
    .{ .voice = .mod_latch, .layers = &.{
        touch(0.0, 2.48, 0.31, 0.558, 806.452, 2419.355, 0.098),
        ring(0.0, 983.871, &.{ 1.0, 2.0 }, &.{ 5.642, 2.17 }, &.{ 1.0, 0.16 }, 0.682, 0.05, 12.4, 0.9, null),
        touch(35.0, 2.08, 0.26, 0.468, 961.538, 2884.615, 0.039),
        ring(35.0, 1173.077, &.{ 1.0, 2.0 }, &.{ 5.07, 1.95 }, &.{ 1.0, 0.16 }, 0.572, 0.05, 10.4, 0.495, 20.0),
    } },
    .{ .voice = .mod_unlatch, .layers = &.{
        touch(0.0, 4.0, 0.5, 0.9, 500.0, 1500.0, 0.07),
        ring(0.0, 610.0, &.{ 1.0, 2.0 }, &.{ 7.8, 3.0 }, &.{ 1.0, 0.16 }, 1.1, 0.05, 10.0, 0.9, null),
    } },
    .{ .voice = .space, .layers = &.{
        touch(0.0, 4.8, 0.6, 1.08, 416.667, 1250.0, 0.14),
        ring(0.0, 508.333, &.{ 1.0, 2.0, 3.2 }, &.{ 15.6, 6.0, 3.0 }, &.{ 1.0, 0.16, 0.05 }, 1.32, 0.05, 24.0, 0.9, null),
        touch(6.5, 3.72, 0.465, 0.837, 537.634, 1612.903, 0.018),
        ring(6.5, 655.914, &.{ 1.0, 2.0 }, &.{ 6.045, 2.325 }, &.{ 1.0, 0.16 }, 1.023, 0.05, 18.6, 0.234, 25.0),
    } },
    .{ .voice = .enter, .layers = &.{
        touch(0.0, 4.6, 0.575, 1.035, 434.783, 1304.348, 0.14),
        ring(0.0, 530.435, &.{ 1.0, 2.0, 3.2 }, &.{ 16.445, 6.325, 3.163 }, &.{ 1.0, 0.16, 0.05 }, 1.265, 0.05, 23.0, 1.035, null),
    } },
    .{ .voice = .release, .layers = &.{
        touch(0.0, 3.56, 0.445, 0.801, 561.798, 1685.393, 0.063),
        ring(0.0, 685.393, &.{ 1.0, 2.0 }, &.{ 6.364, 2.448 }, &.{ 1.0, 0.16 }, 0.979, -0.03, 4.45, 0.9, null),
    } },
    .{ .voice = .tick_a, .layers = &.{
        touch(0.0, 2.346, 0.293, 0.528, 852.459, 2557.377, 0.14),
        ring(0.0, 1040.0, &.{ 1.0, 2.0 }, &.{ 4.55, 1.75 }, &.{ 1.0, 0.16 }, 0.77, 0.05, 20.0, 0.9, null),
    } },
    .{ .voice = .tick_b, .layers = &.{
        touch(0.0, 2.496, 0.312, 0.562, 801.311, 2403.934, 0.14),
        ring(0.0, 977.6, &.{ 1.0, 2.0 }, &.{ 4.55, 1.75 }, &.{ 1.0, 0.16 }, 0.77, 0.05, 20.0, 0.9, null),
    } },
};

const felt_voices = [_]ExpectedVoice{
    .{ .voice = .base, .layers = &.{
        touch(0.0, 7.0, 0.8, 1.8, 600.0, 1000.0, 0.45),
        ring(0.0, 560.0, &.{ 1.0, 1.5, 2.0 }, &.{ 8.0, 4.5, 3.0 }, &.{ 1.0, 0.3, 0.12 }, 1.6, 0.05, 6.0, 0.9, null),
    } },
    .{ .voice = .nav, .layers = &.{
        touch(0.0, 5.74, 0.656, 1.476, 731.707, 1219.512, 0.45),
        ring(0.0, 682.927, &.{ 1.0, 1.5, 2.0 }, &.{ 6.56, 3.69, 2.46 }, &.{ 1.0, 0.3, 0.12 }, 1.312, 0.05, 4.92, 0.81, null),
    } },
    .{ .voice = .esc, .layers = &.{
        touch(0.0, 8.82, 1.008, 2.268, 476.19, 793.651, 0.45),
        ring(0.0, 444.444, &.{ 1.0, 1.5, 2.0 }, &.{ 10.08, 5.67, 3.78 }, &.{ 1.0, 0.3, 0.12 }, 2.016, 0.05, 7.56, 0.99, null),
    } },
    .{ .voice = .mod_down, .layers = &.{
        touch(0.0, 7.56, 0.864, 1.944, 555.556, 925.926, 0.45),
        ring(0.0, 518.519, &.{ 1.0, 1.5, 2.0 }, &.{ 8.64, 4.86, 3.24 }, &.{ 1.0, 0.3, 0.12 }, 1.728, 0.05, 6.48, 0.9, null),
    } },
    .{ .voice = .mod_latch, .layers = &.{
        touch(0.0, 4.34, 0.496, 1.116, 967.742, 1612.903, 0.315),
        ring(0.0, 903.226, &.{ 1.0, 1.5 }, &.{ 3.472, 1.953 }, &.{ 1.0, 0.3 }, 0.992, 0.05, 3.72, 0.9, null),
        touch(35.0, 3.64, 0.416, 0.936, 1153.846, 1923.077, 0.124),
        ring(35.0, 1076.923, &.{ 1.0, 1.5 }, &.{ 3.12, 1.755 }, &.{ 1.0, 0.3 }, 0.832, 0.05, 3.12, 0.495, 20.0),
    } },
    .{ .voice = .mod_unlatch, .layers = &.{
        touch(0.0, 7.0, 0.8, 1.8, 600.0, 1000.0, 0.225),
        ring(0.0, 560.0, &.{ 1.0, 1.5 }, &.{ 4.8, 2.7 }, &.{ 1.0, 0.3 }, 1.6, 0.05, 10.0, 0.9, null),
    } },
    .{ .voice = .space, .layers = &.{
        touch(0.0, 8.4, 0.96, 2.16, 500.0, 833.333, 0.45),
        ring(0.0, 466.667, &.{ 1.0, 1.5, 2.0 }, &.{ 9.6, 5.4, 3.6 }, &.{ 1.0, 0.3, 0.12 }, 1.92, 0.05, 7.2, 0.9, null),
        touch(6.5, 6.51, 0.744, 1.674, 645.161, 1075.269, 0.059),
        ring(6.5, 602.151, &.{ 1.0, 1.5 }, &.{ 3.72, 2.093 }, &.{ 1.0, 0.3 }, 1.488, 0.05, 5.58, 0.234, 25.0),
    } },
    .{ .voice = .enter, .layers = &.{
        touch(0.0, 8.05, 0.92, 2.07, 521.739, 869.565, 0.45),
        ring(0.0, 486.957, &.{ 1.0, 1.5, 2.0 }, &.{ 10.12, 5.693, 3.795 }, &.{ 1.0, 0.3, 0.12 }, 1.84, 0.05, 6.9, 1.035, null),
    } },
    .{ .voice = .release, .layers = &.{
        touch(0.0, 6.23, 0.712, 1.602, 674.157, 1123.596, 0.203),
        ring(0.0, 629.213, &.{ 1.0, 1.5 }, &.{ 3.916, 2.203 }, &.{ 1.0, 0.3 }, 1.424, -0.03, 4.45, 0.9, null),
    } },
    .{ .voice = .tick_a, .layers = &.{
        touch(0.0, 4.356, 0.498, 1.12, 964.286, 1607.143, 0.45),
        ring(0.0, 900.0, &.{ 1.0, 1.5 }, &.{ 2.8, 1.575 }, &.{ 1.0, 0.3 }, 1.12, 0.05, 6.0, 0.9, null),
    } },
    .{ .voice = .tick_b, .layers = &.{
        touch(0.0, 4.634, 0.53, 1.191, 906.429, 1510.714, 0.45),
        ring(0.0, 846.0, &.{ 1.0, 1.5 }, &.{ 2.8, 1.575 }, &.{ 1.0, 0.3 }, 1.12, 0.05, 6.0, 0.9, null),
    } },
};

const expected_families = [_]ExpectedFamily{
    .{ .family = .hand, .name = "hand", .code = 0, .drive = 0.9, .lowpass_hz = 4500.0, .trim_db = 5.2, .voices = &hand_voices },
    .{ .family = .water, .name = "water", .code = 1, .drive = 0.7, .lowpass_hz = 3200.0, .trim_db = 3.6, .voices = &water_voices },
    .{ .family = .felt, .name = "felt", .code = 2, .drive = 0.7, .lowpass_hz = 2000.0, .trim_db = 6.5, .voices = &felt_voices },
};

/// Equal within rounding: a product rounded to three decimals and the literal need not be the
/// same f64.
fn expectValue(expected: f64, actual: f64) !void {
    try testing.expectApproxEqRel(expected, actual, 1e-12);
}

fn expectValues(expected: []const f64, actual: []const f64) !void {
    try testing.expectEqual(expected.len, actual.len);
    for (expected, actual) |e, a| try expectValue(e, a);
}

test "KeySynth: every family's recipes hold the reference implementation's values" {
    // A family with no values here fails: every one the owner can pick is held.
    try testing.expectEqual(Family.count, expected_families.len);
    var longest_contact_ms: f64 = 0.0;
    for (expected_families, Family.all) |want_family, family| {
        try testing.expectEqual(family, want_family.family);
        try testing.expectEqual(Voice.count, want_family.voices.len);
        try testing.expectEqual(want_family.trim_db, family.trimDb());
        for (want_family.voices, Voice.all) |want, voice| {
            try testing.expectEqual(voice, want.voice);
            const got = recipe(family, voice);
            try expectValue(want_family.drive, got.drive);
            try testing.expectEqual(want_family.lowpass_hz == null, got.lowpass_hz == null);
            if (want_family.lowpass_hz) |hz| try expectValue(hz, got.lowpass_hz.?);
            try testing.expectEqual(want.layers.len, got.layers.len);
            for (want.layers, got.layers) |want_layer, got_layer| {
                switch (want_layer) {
                    .contact => |w| {
                        try testing.expect(got_layer == .contact);
                        const g = got_layer.contact;
                        try expectValue(w.ms, g.ms);
                        try expectValue(w.rise_ms, g.rise_ms);
                        try expectValue(w.tau_ms, g.tau_ms);
                        try expectValue(w.lo_hz, g.lo_hz);
                        try expectValue(w.hi_hz, g.hi_hz);
                        try testing.expectEqual(w.at_ms, g.at_ms);
                        try expectValue(w.gain, g.gain);
                        longest_contact_ms = @max(longest_contact_ms, g.ms);
                    },
                    .modes => |w| {
                        try testing.expect(got_layer == .modes);
                        const g = got_layer.modes;
                        try expectValue(w.f_hz, g.f_hz);
                        try expectValues(w.ratios, g.ratios);
                        try expectValues(w.taus_ms, g.taus_ms);
                        try expectValues(w.amps, g.amps);
                        try testing.expectEqual(w.ms, g.ms);
                        try expectValue(w.rise_ms, g.rise_ms);
                        try testing.expectEqual(w.settle, g.settle);
                        try expectValue(w.settle_ms, g.settle_ms);
                        try testing.expectEqual(w.at_ms, g.at_ms);
                        try expectValue(w.gain, g.gain);
                        // Every stone draws a jitter of its own.
                        try testing.expect(!g.shares_jitter);
                    },
                }
            }
        }
        // The catch's second stone lands with the haptic catch's second pulse.
        try testing.expectEqual(latch_second_ms, recipe(family, .mod_latch).layers[2].contact.at_ms);
        try testing.expectEqual(latch_second_ms, recipe(family, .mod_latch).layers[3].modes.at_ms);
    }
    try testing.expectEqual(@as(f64, 35.0), latch_second_ms);
    // A longer contact would be cut short by the scratch buffer; a shorter bound would do.
    try testing.expectEqual(longest_contact_ms, max_contact_ms);

    // What every voice of every family shares.
    try testing.expectEqual(@as(f64, 0.15), attack_ms);
    try testing.expectEqual(@as(f64, 10.0), fade_ms);
    try testing.expectEqual(@as(f64, 8.0), default_settle_ms);
    try testing.expectEqual(@as(f64, 0.03), jitter_span);
    try testing.expectEqual(@as(f32, -3.0), peak_dbfs);
    try testing.expectEqual(@as(usize, 2), variants_per_voice);
    try testing.expectEqual(@as(u32, 7), default_seed);
    try testing.expectEqual(@as(f64, 300.0), highpass_hz);
}

test "KeySynth: a family's name and code are the ones stored and sent over JNI" {
    for (expected_families) |want| {
        try testing.expectEqual(@as(?Family, want.family), Family.fromName(want.name));
        try testing.expectEqual(@as(?Family, want.family), Family.fromCode(want.code));
        try testing.expectEqualStrings(want.name, @tagName(want.family));
    }
    try testing.expectEqual(Family.hand, Family.default);
    try testing.expectEqual(@as(?Family, null), Family.fromName(""));
    try testing.expectEqual(@as(?Family, null), Family.fromName("Hand"));
    try testing.expectEqual(@as(?Family, null), Family.fromName("pebble"));
    try testing.expectEqual(@as(?Family, null), Family.fromCode(-1));
    try testing.expectEqual(@as(?Family, null), Family.fromCode(@intCast(Family.count)));
}

test "KeySynth: a contact's round start swells from nothing and peaks at rise × ln(1 + tau / rise)" {
    const sr: f64 = 192_000.0;
    const plain: Contact = .{ .ms = 4.0, .tau_ms = 0.6, .lo_hz = 800.0, .hi_hz = 2400.0, .at_ms = 0.0, .gain = 1.0 };
    var round = plain;
    round.rise_ms = 0.25;

    // No rise: the decay alone, to the bit, as a contact always was.
    try testing.expectEqual(@as(f64, 0.0), plain.rise_ms);
    for (0..768) |i| {
        const t = @as(f64, @floatFromInt(i)) / sr;
        try testing.expectEqual(@exp(-t / 0.0006), contactEnvelope(plain, t));
    }
    try testing.expectEqual(@as(f64, 1.0), contactEnvelope(plain, 0.0));

    // With a rise: silent at first, a rise's worth in it is 63% of the way up, and the highest
    // point is where the swell and the decay balance.
    try testing.expectEqual(@as(f64, 0.0), contactEnvelope(round, 0.0));
    try testing.expectApproxEqAbs((1.0 - @exp(-1.0)) * @exp(-0.25 / 0.6), contactEnvelope(round, 0.00025), 1e-12);
    var peak_i: usize = 0;
    var peak: f64 = 0.0;
    for (0..768) |i| {
        const e = contactEnvelope(round, @as(f64, @floatFromInt(i)) / sr);
        if (e > peak) {
            peak = e;
            peak_i = i;
        }
    }
    const peak_ms = 0.25 * @log(1.0 + 0.6 / 0.25);
    try testing.expectApproxEqAbs(peak_ms, @as(f64, @floatFromInt(peak_i)) * 1000.0 / sr, 1000.0 / sr);

    // The noise itself takes the envelope before its filters: the first sample out is silent with
    // a rise and is not without one. The same seed, so the same noise.
    var scratch: [768]f64 = undefined;
    var with_rise: [768]f64 = @splat(0.0);
    var without: [768]f64 = @splat(0.0);
    var rng = Prng.init(1);
    addContact(&with_rise, &scratch, 192_000, &rng, round);
    rng = Prng.init(1);
    addContact(&without, &scratch, 192_000, &rng, plain);
    try testing.expectEqual(@as(f64, 0.0), with_rise[0]);
    try testing.expect(without[0] != 0.0);
    try testing.expect(with_rise[100] != 0.0);
}

/// One mode that never decays, at `f_hz`: what `addModes` writes is its envelope times the sine of
/// its phase, so the envelope and the phase can be read back from the samples.
fn steadyMode(f_hz: f64) Modes {
    return .{
        .f_hz = f_hz,
        .ratios = &.{1.0},
        .taus_ms = &.{std.math.inf(f64)},
        .amps = &.{1.0},
        .at_ms = 0.0,
        .gain = 1.0,
    };
}

test "KeySynth: modes' round start reaches 1 - 1/e a rise in, and no rise starts at full level" {
    const sr: u32 = 48_000;
    // A tone whose sine is at its top on sample 48, 1 ms in: phase 49 steps = 2.5 pi.
    const f_hz: f64 = 1.25 * 48_000.0 / 49.0;
    const step = 2.0 * std.math.pi * f_hz / 48_000.0;

    // No rise: the sine itself, at full level from its first sample.
    try testing.expectEqual(@as(f64, 1.0), roundStart(0.0, 0.0));
    try testing.expectEqual(@as(f64, 1.0), roundStart(0.0, 0.001));
    var plain: [480]f64 = @splat(0.0);
    addModes(&plain, sr, f_hz, steadyMode(f_hz));
    var phase: f64 = 0.0;
    for (plain) |s| {
        phase += step;
        try testing.expectApproxEqAbs(@sin(phase), s, 1e-12);
    }
    try testing.expectApproxEqAbs(@as(f64, 1.0), plain[48], 1e-12);

    // A 1 ms rise (48 samples): each sample over the sine is the swell 1 - e^(-t / rise).
    var m = steadyMode(f_hz);
    m.rise_ms = 1.0;
    var round: [480]f64 = @splat(0.0);
    addModes(&round, sr, f_hz, m);
    try testing.expectEqual(@as(f64, 0.0), round[0]);
    var checked: usize = 0;
    for (round, plain, 0..) |got, sine, i| {
        if (@abs(sine) < 0.5) continue;
        const t_ms = @as(f64, @floatFromInt(i)) / 48.0;
        try testing.expectApproxEqAbs(1.0 - @exp(-t_ms / 1.0), got / sine, 1e-12);
        checked += 1;
    }
    try testing.expect(checked > 200);
    // At t = rise, sample 48: 1 - 1/e = 0.632 of full level.
    try testing.expectApproxEqAbs(@as(f64, 0.6321205588285577), round[48], 1e-12);

    // A second stone, 2 ms into the voice (sample 96): its swell starts when it does, not when
    // the voice did. Silent as it lands, 0.632 of the way up a rise later (sample 144), and its
    // phase starts with it too.
    m.at_ms = 2.0;
    var later: [480]f64 = @splat(0.0);
    addModes(&later, sr, f_hz, m);
    for (later[0..97]) |s| try testing.expectEqual(@as(f64, 0.0), s);
    try testing.expectApproxEqAbs(@as(f64, 0.6321205588285577), later[96 + 48], 1e-12);
    for (0..384) |i| try testing.expectEqual(round[i], later[96 + i]);
}

test "KeySynth: modes start at at_ms and run for their own length, or to the end of the voice" {
    const sr: u32 = 48_000;
    // From 1 ms (sample 48) for 2 ms (96 samples): nothing before, nothing after.
    var m = steadyMode(1000.0);
    m.at_ms = 1.0;
    m.ms = 2.0;
    var x: [480]f64 = @splat(0.0);
    addModes(&x, sr, 1000.0, m);
    for (x[0..48]) |s| try testing.expectEqual(@as(f64, 0.0), s);
    try testing.expect(x[48] != 0.0);
    try testing.expect(x[48 + 95] != 0.0);
    for (x[48 + 96 ..]) |s| try testing.expectEqual(@as(f64, 0.0), s);

    // No length named: to the last sample of the voice, at any rate.
    m.ms = null;
    for ([_]u32{ 16_000, 44_100, 48_000, 96_000, 192_000 }) |rate| {
        var whole: [397]f64 = @splat(0.0);
        // A tone that is nowhere near a zero on the last sample.
        addModes(&whole, rate, @as(f64, @floatFromInt(rate)) / 7.3, m);
        try testing.expect(@abs(whole[whole.len - 1]) > 1e-3);
    }

    // A length past the end of the voice stops at the end.
    m.ms = 1000.0;
    @memset(&x, 0.0);
    addModes(&x, sr, 1000.0, m);
    try testing.expect(x[x.len - 2] != 0.0);
    // A start past the end adds nothing.
    m.at_ms = 10.0;
    @memset(&x, 0.0);
    addModes(&x, sr, 1000.0, m);
    for (x) |s| try testing.expectEqual(@as(f64, 0.0), s);
}

/// The phase steps of `samples`, a sine whose phase stays under a quarter turn: sample i minus
/// sample i - 1, by the arcsine.
fn phaseStep(samples: []const f64, i: usize) f64 {
    return std.math.asin(samples[i]) - std.math.asin(samples[i - 1]);
}

test "KeySynth: each layer's pitch settles over its own settle_ms" {
    const sr: u32 = 48_000;
    // 20 Hz: slow enough that 10 ms of it stays inside the first quarter turn.
    const step = 2.0 * std.math.pi * 20.0 / 48_000.0;
    var x: [480]f64 = undefined;

    // No settling: every step is the frequency's own.
    @memset(&x, 0.0);
    addModes(&x, sr, 20.0, steadyMode(20.0));
    try testing.expectApproxEqRel(step, phaseStep(&x, 96), 1e-9);
    try testing.expectEqual(@as(f64, 1.0), pitchBend(steadyMode(20.0), 0.002));

    // 5% high, settling over 2 ms: at 2 ms (sample 96) the frequency is f × (1 + 0.05 / e), and
    // it starts at f × 1.05.
    var m = steadyMode(20.0);
    m.settle = 0.05;
    m.settle_ms = 2.0;
    @memset(&x, 0.0);
    addModes(&x, sr, 20.0, m);
    try testing.expectApproxEqRel(step * (1.0 + 0.05 / std.math.e), phaseStep(&x, 96), 1e-9);
    try testing.expectApproxEqRel(step * (1.0 + 0.05 * @exp(-1.0 / 96.0)), phaseStep(&x, 1), 1e-9);
    try testing.expectApproxEqAbs(1.0 + 0.05 / std.math.e, pitchBend(m, 0.002), 1e-15);

    // A layer that names no time settles over the default 8 ms (sample 384).
    m = steadyMode(20.0);
    m.settle = 0.05;
    try testing.expectEqual(default_settle_ms, m.settle_ms);
    @memset(&x, 0.0);
    addModes(&x, sr, 20.0, m);
    try testing.expectApproxEqRel(step * (1.0 + 0.05 / std.math.e), phaseStep(&x, 384), 1e-9);

    // Below its pitch and rising, as a release does: f × (1 - 0.03 / e) a settle time in.
    m.settle = -0.03;
    m.settle_ms = 4.45;
    try testing.expectApproxEqAbs(1.0 - 0.03 / std.math.e, pitchBend(m, 0.00445), 1e-15);
    try testing.expect(pitchBend(m, 0.0) < pitchBend(m, 0.001));

    // A time of 0 is the default 8 ms, as the reference reads it, not a division by zero.
    m.settle = 0.05;
    m.settle_ms = 0.0;
    try testing.expectApproxEqAbs(1.0 + 0.05 / std.math.e, pitchBend(m, 0.008), 1e-15);
    @memset(&x, 0.0);
    addModes(&x, sr, 20.0, m);
    for (x) |s| try testing.expect(std.math.isFinite(s));
    try testing.expectApproxEqRel(step * (1.0 + 0.05 / std.math.e), phaseStep(&x, 384), 1e-9);
}

/// Amplitude a steady `hz` tone settles to after the biquad at `cutoff_hz`: sqrt(2) × its RMS
/// over the second half of 200 ms at 48 kHz (a whole number of cycles for the tones tested).
fn filteredAmplitude(hz: f64, cutoff_hz: f64, pass: Pass) f64 {
    const sr: u32 = 48_000;
    var x: [9600]f64 = undefined;
    for (&x, 0..) |*s, i| {
        s.* = @sin(2.0 * std.math.pi * hz * @as(f64, @floatFromInt(i)) / @as(f64, @floatFromInt(sr)));
    }
    applyBiquad(&x, sr, cutoff_hz, pass);
    var sum_sq: f64 = 0.0;
    for (x[x.len / 2 ..]) |s| sum_sq += s * s;
    return @sqrt(2.0 * sum_sq / @as(f64, @floatFromInt(x.len / 2)));
}

/// What a second-order Butterworth low-pass at `cutoff_hz` leaves of a `hz` tone at 48 kHz:
/// 1 / sqrt(1 + (f / fc)^4), with both frequencies warped as the biquad's bilinear transform
/// warps them (tan(pi f / sr)). Far below the sample rate that is f / fc itself.
fn lowPassGain(hz: f64, cutoff_hz: f64) f64 {
    const ratio = @tan(std.math.pi * hz / 48_000.0) / @tan(std.math.pi * cutoff_hz / 48_000.0);
    return 1.0 / @sqrt(1.0 + ratio * ratio * ratio * ratio);
}

test "KeySynth: the shared last steps: attack, saturation, high-pass, low-pass, fade, peak" {
    const sr: u32 = 48_000;

    // Attack: a raised cosine over 0.15 ms (7 samples at 48 kHz) starting from silence.
    var ones: [1000]f64 = @splat(1.0);
    applyAttack(&ones, sr);
    try testing.expectEqual(@as(f64, 0.0), ones[0]);
    for (0..7) |i| {
        const w = 0.5 - 0.5 * @cos(std.math.pi * @as(f64, @floatFromInt(i)) / 7.0);
        try testing.expectApproxEqAbs(w, ones[i], 1e-12);
    }
    for (ones[7..]) |s| try testing.expectEqual(@as(f64, 1.0), s);
    // At the lowest rate the attack is still there: 2 samples, the first one silent.
    var few: [8]f64 = @splat(1.0);
    applyAttack(&few, min_sample_rate);
    try testing.expectEqual(@as(f64, 0.0), few[0]);
    try testing.expectApproxEqAbs(@as(f64, 0.5), few[1], 1e-12);
    try testing.expectEqual(@as(f64, 1.0), few[2]);

    // Saturation: tanh(drive × x) / tanh(drive). Odd, fixed at ±1, lifting what is below.
    var sat = [_]f64{ -1.0, -0.5, 0.0, 0.5, 1.0 };
    saturate(&sat, 0.9);
    try testing.expectApproxEqAbs(@as(f64, -1.0), sat[0], 1e-12);
    try testing.expectApproxEqAbs(@as(f64, 0.0), sat[2], 1e-12);
    try testing.expectApproxEqAbs(std.math.tanh(@as(f64, 0.45)) / std.math.tanh(@as(f64, 0.9)), sat[3], 1e-12);
    try testing.expectApproxEqAbs(-sat[3], sat[1], 1e-12);
    try testing.expectApproxEqAbs(@as(f64, 1.0), sat[4], 1e-12);
    try testing.expect(sat[3] > 0.55);

    // High-pass: second-order Butterworth at 300 Hz, so |H(f)| = 1 / sqrt(1 + (300 / f)^4).
    try testing.expectApproxEqAbs(@as(f64, 1.0) / @sqrt(17.0), filteredAmplitude(150.0, highpass_hz, .high_pass), 1e-3);
    try testing.expectApproxEqAbs(@as(f64, std.math.sqrt1_2), filteredAmplitude(300.0, highpass_hz, .high_pass), 1e-3);
    try testing.expectApproxEqAbs(@as(f64, 1.0) / @sqrt(1.0001), filteredAmplitude(3000.0, highpass_hz, .high_pass), 1e-3);

    // Low-pass: second-order Butterworth, so |H(f)| = 1 / sqrt(1 + (f / fc)^4): 0.970 an octave
    // below the corner, 0.707 on it, 0.24 an octave above (0.235 at 48 kHz, by the warp).
    try testing.expectApproxEqAbs(lowPassGain(1000.0, 2000.0), filteredAmplitude(1000.0, 2000.0, .low_pass), 1e-4);
    try testing.expectApproxEqAbs(@as(f64, std.math.sqrt1_2), filteredAmplitude(2000.0, 2000.0, .low_pass), 1e-4);
    try testing.expectApproxEqAbs(lowPassGain(4000.0, 2000.0), filteredAmplitude(4000.0, 2000.0, .low_pass), 1e-4);
    try testing.expectApproxEqAbs(@as(f64, 0.970), lowPassGain(1000.0, 2000.0), 2e-3);
    try testing.expectApproxEqAbs(@as(f64, 0.235), lowPassGain(4000.0, 2000.0), 2e-3);
    // The same shape at another corner, and nothing left far above it.
    try testing.expectApproxEqAbs(@as(f64, std.math.sqrt1_2), filteredAmplitude(4500.0, 4500.0, .low_pass), 1e-4);
    try testing.expect(filteredAmplitude(18_000.0, 2000.0, .low_pass) < 0.01);

    // Fade: a squared ramp over the last 10 ms (480 samples at 48 kHz), nothing before it.
    ones = @splat(1.0);
    applyFade(&ones, sr);
    for (ones[0..520]) |s| try testing.expectEqual(@as(f64, 1.0), s);
    try testing.expectEqual(@as(f64, 1.0), ones[520]);
    try testing.expectApproxEqAbs(@as(f64, 0.25), ones[520 + 240], 1e-12);
    try testing.expectApproxEqAbs(@as(f64, 1.0 / (480.0 * 480.0)), ones[999], 1e-12);
    for (521..1000) |i| try testing.expect(ones[i] < ones[i - 1]);

    // Peak: the largest sample lands on -3 dBFS, whatever its sign.
    var loud = [_]f64{ 0.1, -4.0, 2.0 };
    normalisePeak(&loud);
    const target = std.math.pow(f64, 10.0, -3.0 / 20.0);
    try testing.expectApproxEqAbs(-target, loud[1], 1e-12);
    try testing.expectApproxEqAbs(target / 2.0, loud[2], 1e-12);
}

/// A burst that every last step changes: a decaying 1 kHz tone on a 6 kHz one.
fn burst() [2400]f64 {
    var x: [2400]f64 = undefined;
    for (&x, 0..) |*s, i| {
        const t = @as(f64, @floatFromInt(i)) / 48_000.0;
        s.* = @exp(-t / 0.02) * (@sin(2.0 * std.math.pi * 1000.0 * t) + 0.5 * @sin(2.0 * std.math.pi * 6000.0 * t));
    }
    return x;
}

test "KeySynth: the last steps run in order, and the low-pass sits between the high-pass and the fade" {
    const sr: u32 = 48_000;

    // No low-pass named: attack, tanh, high-pass, fade, peak, to the bit.
    var got = burst();
    finish(&got, sr, .{ .layers = &.{}, .drive = 0.9 });
    var want = burst();
    applyAttack(&want, sr);
    saturate(&want, 0.9);
    applyBiquad(&want, sr, highpass_hz, .high_pass);
    applyFade(&want, sr);
    normalisePeak(&want);
    try testing.expectEqualSlices(f64, &want, &got);

    // With one: the same, with the low-pass after the high-pass and before the fade.
    var got_lp = burst();
    finish(&got_lp, sr, .{ .layers = &.{}, .drive = 0.9, .lowpass_hz = 2000.0 });
    var want_lp = burst();
    applyAttack(&want_lp, sr);
    saturate(&want_lp, 0.9);
    applyBiquad(&want_lp, sr, highpass_hz, .high_pass);
    applyBiquad(&want_lp, sr, 2000.0, .low_pass);
    applyFade(&want_lp, sr);
    normalisePeak(&want_lp);
    try testing.expectEqualSlices(f64, &want_lp, &got_lp);
    try testing.expect(!std.mem.eql(f64, &got, &got_lp));

    // Faded after the filters: the last sample is the fade's last step of the filters' tail.
    try testing.expect(@abs(got_lp[got_lp.len - 1]) < 1e-5);
}

test "KeySynth: every voice of every family matches its length, peak -3 dBFS ± 0.1, <1% energy below 300 Hz, and >=90% press energy within 40 ms at 48000 and 44100 Hz" {
    for (Family.all) |family| {
        for ([_]u32{ 48_000, 44_100 }) |sr| {
            for ([_]u32{ default_seed, 0, 42 }) |seed| {
                var bank = try Bank.init(testing.allocator, sr, family, seed);
                defer bank.deinit(testing.allocator);

                const first_40_ms = sampleCount(sr, 40);
                for (voice_table) |row| {
                    const expected_len = if (sr == 48_000) row.len_48k else row.len_44k;

                    for ([_]u1{ 0, 1 }) |variant| {
                        const buf = bank.samples(row.voice, variant);

                        // Exact table length.
                        try testing.expectEqual(expected_len, buf.len);

                        // Every sample finite.
                        for (buf) |s| try testing.expect(std.math.isFinite(s));

                        // Peak within -3.0 dBFS ± 0.1 dB.
                        try testing.expectApproxEqAbs(@as(f64, -3.0), peakDbfs(buf), 0.1);

                        // Energy strictly below 300 Hz under 1%.
                        const low_ratio = lowBandEnergyRatio(buf, sr, 300.0);
                        try testing.expect(low_ratio < 0.01);

                        // For every press sound, at least 90% of energy sits in the first 40 ms.
                        if (row.press) {
                            const ratio_40ms = earlyEnergyRatio(buf, first_40_ms);
                            try testing.expect(ratio_40ms >= 0.90);
                        }

                        // The attack starts every voice from silence, and the fade-out leaves the
                        // tail near zero: no click at either end.
                        try testing.expectEqual(@as(f32, 0.0), buf[0]);
                        try testing.expect(@abs(buf[buf.len - 1]) < 1e-4);
                    }
                }
            }
        }
    }
}

test "KeySynth: deterministic output for the same seed, pairwise-distinct seeds across all 22 renderings, and a sound of its own for each family" {
    for (Family.all) |family| {
        var bank_a = try Bank.init(testing.allocator, 48_000, family, default_seed);
        defer bank_a.deinit(testing.allocator);
        try testing.expectEqual(family, bank_a.family);

        var bank_b = try Bank.init(testing.allocator, 48_000, family, default_seed);
        defer bank_b.deinit(testing.allocator);

        // Same seed produces bit-for-bit identical output for every voice and variant.
        for (Voice.all) |voice| {
            for ([_]u1{ 0, 1 }) |variant| {
                try testing.expectEqualSlices(f32, bank_a.samples(voice, variant), bank_b.samples(voice, variant));
            }
            // Variant 0 and variant 1 of each voice have different waveforms.
            try testing.expect(!std.mem.eql(f32, bank_a.samples(voice, 0), bank_a.samples(voice, 1)));
        }

        // Standalone renderVoice matches Bank for the derived per-(voice, variant) seed.
        const single = try renderVoice(testing.allocator, 48_000, family, .enter, voiceSeed(default_seed, .enter, 1));
        defer testing.allocator.free(single);
        try testing.expectEqualSlices(f32, bank_a.samples(.enter, 1), single);

        // Different base seed produces different audio.
        var bank_other = try Bank.init(testing.allocator, 48_000, family, default_seed + 1);
        defer bank_other.deinit(testing.allocator);
        try testing.expect(!std.mem.eql(f32, bank_a.samples(.base, 0), bank_other.samples(.base, 0)));

        // The families before this one sound different, voice for voice.
        for (Family.all[0..@backingInt(family)]) |earlier| {
            var bank_earlier = try Bank.init(testing.allocator, 48_000, earlier, default_seed);
            defer bank_earlier.deinit(testing.allocator);
            for (Voice.all) |voice| {
                try testing.expect(!std.mem.eql(f32, bank_a.samples(voice, 0), bank_earlier.samples(voice, 0)));
            }
        }
    }

    // All 22 derived seeds are pairwise distinct.
    var all_seeds: [Voice.count * variants_per_voice]u32 = undefined;
    var seed_idx: usize = 0;
    for (Voice.all) |voice| {
        for ([_]u1{ 0, 1 }) |variant| {
            all_seeds[seed_idx] = voiceSeed(default_seed, voice, variant);
            seed_idx += 1;
        }
    }
    for (0..all_seeds.len) |i| {
        for (i + 1..all_seeds.len) |j| {
            try testing.expect(all_seeds[i] != all_seeds[j]);
        }
    }
}

test "KeySynth: in every family a bigger stone is lower: Esc < Base < Nav, and tick_b < tick_a" {
    var base_hz: [Family.count]f64 = undefined;
    for (Family.all, &base_hz) |family, *hz| {
        var bank = try Bank.init(testing.allocator, 48_000, family, default_seed);
        defer bank.deinit(testing.allocator);

        const f_esc = dominantFreqHz(bank.samples(.esc, 0), 48_000, 350.0, 950.0);
        const f_base = dominantFreqHz(bank.samples(.base, 0), 48_000, 350.0, 950.0);
        const f_nav = dominantFreqHz(bank.samples(.nav, 0), 48_000, 350.0, 950.0);
        try testing.expect(f_esc < f_base);
        try testing.expect(f_base < f_nav);

        const f_tick_b = dominantFreqHz(bank.samples(.tick_b, 0), 48_000, 700.0, 1500.0);
        const f_tick_a = dominantFreqHz(bank.samples(.tick_a, 0), 48_000, 700.0, 1500.0);
        try testing.expect(f_tick_b < f_tick_a);
        hz.* = f_base;
    }
    // The base stones themselves: felt (560 Hz) under water (610 Hz) under hand (660 Hz).
    try testing.expect(base_hz[@backingInt(Family.felt)] < base_hz[@backingInt(Family.water)]);
    try testing.expect(base_hz[@backingInt(Family.water)] < base_hz[@backingInt(Family.hand)]);
}

fn dominantFreqHz(samples: []const f32, sample_rate: u32, lo_hz: f64, hi_hz: f64) f64 {
    const sr_f: f64 = @floatFromInt(sample_rate);
    var best_hz: f64 = lo_hz;
    var best_pow: f64 = -1.0;
    var hz: f64 = lo_hz;
    while (hz <= hi_hz) : (hz += 10.0) {
        const omega = 2.0 * std.math.pi * hz / sr_f;
        const coeff = 2.0 * @cos(omega);
        var s_prev: f64 = 0.0;
        var s_prev2: f64 = 0.0;
        for (samples) |sample| {
            const s = @as(f64, sample) + coeff * s_prev - s_prev2;
            s_prev2 = s_prev;
            s_prev = s;
        }
        const power = s_prev * s_prev + s_prev2 * s_prev2 - coeff * s_prev * s_prev2;
        if (power > best_pow) {
            best_pow = power;
            best_hz = hz;
        }
    }
    return best_hz;
}

/// How loud one millisecond of a rendering is: the RMS of its 48 samples at 48 kHz.
fn millisecondRms(samples: []const f32, ms: usize) f64 {
    var sum: f64 = 0.0;
    for (samples[ms * 48 ..][0..48]) |s| sum += @as(f64, s) * @as(f64, s);
    return @sqrt(sum / 48.0);
}

// What the reference implementation's own renderer makes of four voices of each family
// (`pebble.js`: `bank(48000, id, 7)[voice][0]`, the first rendering at 48 kHz from the default
// seed): the RMS of each of the milliseconds in `reference_ms`. The first twelve hold the
// touch, the swell of the modes and Space's second stone (6.5 ms); 35 to 39 hold the catch's
// second stone. A renderer that reads a recipe another way than the reference does (a swell
// counted from the start of the voice instead of the layer's, an envelope applied twice, a
// filter moved) is caught here though every recipe value is right.
// Levels a millisecond long, not samples: the two renderers agree to the last bit at 48 kHz on
// x86-64, and another processor's `exp` and `sin` may differ in it, far inside the tolerance.
const ReferenceRendering = struct { family: Family, voice: Voice, rms: [reference_ms.len]f64 };

const reference_ms = [_]usize{ 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 35, 36, 37, 38, 39 };

const reference_renderings = [_]ReferenceRendering{
    .{ .family = .hand, .voice = .base, .rms = .{ 0.303936753, 0.378076749, 0.430479624, 0.454069489, 0.302494197, 0.342046694, 0.323184790, 0.244301800, 0.255976493, 0.235218917, 0.192607491, 0.187373741, 0.0151051671, 0.0164433797, 0.0145645596, 0.0111982208, 0.0120997379 } },
    .{ .family = .hand, .voice = .space, .rms = .{ 0.251240589, 0.364878051, 0.434407974, 0.503015235, 0.360941911, 0.305054292, 0.336884737, 0.251423473, 0.221178564, 0.321341557, 0.346094632, 0.249981832, 0.0322627694, 0.0286537639, 0.0263630591, 0.0237916926, 0.0213891172 } },
    .{ .family = .hand, .voice = .mod_latch, .rms = .{ 0.373942839, 0.494079267, 0.354691351, 0.322458579, 0.219726375, 0.196399803, 0.153170576, 0.128041655, 0.101768267, 0.0753647072, 0.0604310490, 0.0470773986, 0.229582299, 0.270948056, 0.200750666, 0.146363262, 0.125929886 } },
    .{ .family = .hand, .voice = .release, .rms = .{ 0.416840499, 0.387741191, 0.467124120, 0.317541491, 0.272315571, 0.248247680, 0.175937093, 0.163979138, 0.124440453, 0.103677494, 0.0848769876, 0.0686840948, 0.000107966592, 0.0000528744231, 0.0000231748121, 0.00000707528677, 0.00000120338686 } },
    .{ .family = .water, .voice = .base, .rms = .{ 0.124791786, 0.449417218, 0.425679970, 0.447719108, 0.476663427, 0.419512129, 0.366229087, 0.351832738, 0.367685092, 0.321656431, 0.258958099, 0.277757757, 0.0409924176, 0.0426394643, 0.0398477519, 0.0330417576, 0.0293747459 } },
    .{ .family = .water, .voice = .space, .rms = .{ 0.0891282783, 0.285498848, 0.422969830, 0.456713959, 0.457440825, 0.456285805, 0.391762793, 0.392891561, 0.424937594, 0.447709880, 0.349566287, 0.281925323, 0.0672613679, 0.0632309719, 0.0588956691, 0.0553520467, 0.0516205764 } },
    .{ .family = .water, .voice = .mod_latch, .rms = .{ 0.252803966, 0.464681413, 0.448476121, 0.392658410, 0.334810060, 0.282504104, 0.237201788, 0.198663219, 0.166162710, 0.138887788, 0.116064175, 0.0969958321, 0.164800139, 0.281637837, 0.226311422, 0.213580213, 0.160276011 } },
    .{ .family = .water, .voice = .release, .rms = .{ 0.182554974, 0.464165526, 0.392120029, 0.428466628, 0.396060212, 0.276654161, 0.285128927, 0.249549056, 0.176784268, 0.183241659, 0.152417419, 0.112294120, 0.000666982797, 0.000278715585, 0.000147037334, 0.0000516716657, 0.00000496456198 } },
    .{ .family = .felt, .voice = .base, .rms = .{ 0.0794023457, 0.357118565, 0.426001823, 0.492050812, 0.352335611, 0.284022381, 0.299241626, 0.315743490, 0.231387063, 0.208785275, 0.205084331, 0.156658334, 0.00791880457, 0.00715296213, 0.00655798384, 0.00603926639, 0.00534994983 } },
    .{ .family = .felt, .voice = .space, .rms = .{ 0.0795667728, 0.173186093, 0.258033382, 0.390623773, 0.477777598, 0.407583523, 0.313898350, 0.371797056, 0.384923453, 0.315115694, 0.191585866, 0.175218646, 0.0174842519, 0.0158294026, 0.0147023128, 0.0134291041, 0.0120207509 } },
    .{ .family = .felt, .voice = .mod_latch, .rms = .{ 0.244926160, 0.459972387, 0.412562069, 0.275806950, 0.259995589, 0.179486506, 0.147690565, 0.102051279, 0.0756173177, 0.0549773596, 0.0432749958, 0.0344628193, 0.0987141906, 0.229894060, 0.207030499, 0.160522006, 0.105435771 } },
    .{ .family = .felt, .voice = .release, .rms = .{ 0.228519390, 0.419943177, 0.456524930, 0.382679611, 0.311547225, 0.259964742, 0.212721788, 0.140906988, 0.119940444, 0.105184121, 0.0683363196, 0.0512692352, 0.0000256288007, 0.0000106569673, 0.00000529766265, 0.00000172434419, 1.81463289e-7 } },
};

test "KeySynth: the renderer makes of each family's recipes what the reference's renderer makes of them" {
    // Every family is held: four voices of each.
    for (Family.all) |family| {
        var held: usize = 0;
        for (reference_renderings) |r| {
            if (r.family == family) held += 1;
        }
        try testing.expectEqual(@as(usize, 4), held);
    }
    for (reference_renderings) |want| {
        var bank = try Bank.init(testing.allocator, 48_000, want.family, default_seed);
        defer bank.deinit(testing.allocator);
        const got = bank.samples(want.voice, 0);
        for (reference_ms, want.rms) |ms, rms| {
            // A voice shorter than the millisecond named has nothing there to compare.
            if ((ms + 1) * 48 > got.len) continue;
            try testing.expectApproxEqAbs(rms, millisecondRms(got, ms), 1e-6);
        }
    }
}

/// The A-weighting curve at `hz`, as a linear gain (1 at 1 kHz).
fn aWeight(hz: f64) f64 {
    const f2 = hz * hz;
    const ra = (12194.0 * 12194.0 * f2 * f2) /
        ((f2 + 20.6 * 20.6) * @sqrt((f2 + 107.7 * 107.7) * (f2 + 737.9 * 737.9)) * (f2 + 12194.0 * 12194.0));
    return ra * 1.2589;
}

/// A-weighted energy of `samples` in dB, from an 8192-point zero-padded DFT (Goertzel, one bin at
/// a time): how loud the whole sound is to an ear, more or less. Only differences mean anything.
fn aWeightedEnergyDb(samples: []const f32, sample_rate: u32) f64 {
    const nfft: usize = 8192;
    std.debug.assert(samples.len <= nfft);
    const sr_f: f64 = @floatFromInt(sample_rate);
    var sum: f64 = 0.0;
    for (1..nfft / 2 + 1) |k| {
        const omega = 2.0 * std.math.pi * @as(f64, @floatFromInt(k)) / @as(f64, @floatFromInt(nfft));
        const coeff = 2.0 * @cos(omega);
        var s_prev: f64 = 0.0;
        var s_prev2: f64 = 0.0;
        for (samples) |sample| {
            const s = @as(f64, sample) + coeff * s_prev - s_prev2;
            s_prev2 = s_prev;
            s_prev = s;
        }
        const power = s_prev * s_prev + s_prev2 * s_prev2 - coeff * s_prev * s_prev2;
        const sides: f64 = if (k * 2 == nfft) 1.0 else 2.0;
        const a = aWeight(@as(f64, @floatFromInt(k)) * sr_f / @as(f64, @floatFromInt(nfft)));
        sum += sides * power * a * a;
    }
    return 10.0 * @log10(sum);
}

test "KeySynth: each family's trim makes its base key as loud as the others', in the rendering the trims were measured on" {
    // At the same peak a family that rings shorter is quieter. With its trim added, every
    // family's base key has the same A-weighted energy, to the 0.1 dB the trims are given in.
    // That is so for the rendering the reference measured, which is also the one the app plays
    // first: 48 kHz, the default seed, the first variant. Another seed's noise moves a family
    // by up to a decibel either way; the trims are not measured over those.
    var trimmed: [Family.count]f64 = undefined;
    for (Family.all, &trimmed) |family, *db| {
        var bank = try Bank.init(testing.allocator, 48_000, family, default_seed);
        defer bank.deinit(testing.allocator);
        db.* = aWeightedEnergyDb(bank.samples(.base, 0), 48_000) + family.trimDb();
    }
    for (trimmed[1..]) |db| try testing.expectApproxEqAbs(trimmed[0], db, 0.15);
}

test "KeySynth: boundary sample rates (16000, 96000, 192000 Hz) satisfy all acoustic invariants in every family" {
    for (Family.all) |family| {
        for ([_]u32{ min_sample_rate, 96_000, max_sample_rate }) |sr| {
            var bank = try Bank.init(testing.allocator, sr, family, default_seed);
            defer bank.deinit(testing.allocator);

            const first_40_ms = sampleCount(sr, 40);
            for (Voice.all) |voice| {
                const expected_len = sampleCount(sr, voice.durationMs());
                for ([_]u1{ 0, 1 }) |variant| {
                    const buf = bank.samples(voice, variant);
                    try testing.expectEqual(expected_len, buf.len);
                    try testing.expectApproxEqAbs(@as(f64, -3.0), peakDbfs(buf), 0.1);
                    try testing.expect(lowBandEnergyRatio(buf, sr, 300.0) < 0.01);
                    if (voice.isPress()) {
                        try testing.expect(earlyEnergyRatio(buf, first_40_ms) >= 0.90);
                    }
                }
            }
        }
    }
}

test "KeySynth: rejects invalid sample rates, empties samples after deinit, and decodes Voice codes cleanly" {
    try testing.expectError(error.InvalidSampleRate, Bank.init(testing.allocator, 0, .hand, default_seed));
    try testing.expectError(error.InvalidSampleRate, Bank.init(testing.allocator, 8_000, .hand, default_seed));
    try testing.expectError(error.InvalidSampleRate, Bank.init(testing.allocator, 15_999, .hand, default_seed));
    try testing.expectError(error.InvalidSampleRate, Bank.init(testing.allocator, 192_001, .hand, default_seed));
    try testing.expectError(error.InvalidSampleRate, renderVoice(testing.allocator, 0, .hand, .base, default_seed));

    var bank = try Bank.init(testing.allocator, 48_000, .hand, default_seed);
    bank.deinit(testing.allocator);
    for (Voice.all) |voice| {
        try testing.expectEqual(@as(usize, 0), bank.samples(voice, 0).len);
        try testing.expectEqual(@as(usize, 0), bank.samples(voice, 1).len);
    }

    for (Voice.all) |voice| {
        try testing.expectEqual(@as(?Voice, voice), Voice.fromCode(@backingInt(voice)));
    }
    try testing.expectEqual(@as(?Voice, null), Voice.fromCode(-1));
    try testing.expectEqual(@as(?Voice, null), Voice.fromCode(@intCast(Voice.count)));
}
