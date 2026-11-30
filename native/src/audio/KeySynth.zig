//! Modal key-sound synthesizer for the key bar (#385). Pure Zig (std only), with no I/O, no
//! clock and no global state: renders all eleven key voices into f32 mono buffers at the caller's
//! sample rate, with two deterministically seeded renderings per voice.
//!
//! Each voice combines a short band-limited noise contact, inharmonic damped modes of the keycap
//! and plate (plus an implied low body made of harmonics 2, 3 and 4 of f0/2 for phone speakers),
//! soft tanh saturation, a 300 Hz second-order Butterworth high-pass filter, a 10 ms squared
//! fade-out, and peak normalisation to -3 dBFS.
//!
//! The recipe is the one the owner approved by ear on the design's Sound board. Its reference
//! implementations are the board's script (`Sound.dc.html`, `build()`) and `synth.py`. Every
//! number of it is data, in `recipe`, and the recipe test compares each one with the reference's:
//! the sound cannot change without that test changing too.
//!
//! Where the #385 table is shorter than the reference, the reference's reading is the one
//! implemented (coordinator decision, 2026-11-30):
//! - "decays ×0.8 / ×1.2 / ×1.3 / ×1.35" (`long`) lengthens only the FIRST decay of each mode
//!   group, the one that carries the "tok": the cap's 22 ms and the low body's 10 ms. The higher
//!   modes keep (11, 6, 3) ms and (7, 5) ms.
//! - Nav's "contact band ×1.2" (`bright`) raises the band's lower edge to 1800 × 1.2 Hz and
//!   shortens the contact's decay to 0.3 / 1.2 ms. The upper edge stays at 9 kHz.
//! - The catch (`mod_latch`) and the repeat ticks use drive 1.1, as the reference does; the
//!   table's "drive 1.6" is for the presses.
//!
//! Deliberate differences from the reference. The first three are what make every seed pass
//! #385's tests; undoing one of them while tuning by ear fails the test named with it:
//! 1. A 300 Hz second-order Butterworth high-pass after the tanh. The reference has none;
//!    without it up to 2.9% of a voice's energy sits below 300 Hz (the skirt of the damped sines
//!    plus the tanh's intermodulation), with it every voice is under 0.5%. Phone speakers cannot
//!    play that band anyway. It costs Esc's 470 Hz fundamental about 0.7 dB. (Test: under 1% of
//!    the energy below 300 Hz.)
//! 2. Order: tanh, high-pass, then the 10 ms squared fade, so the filter's tail also ends at
//!    zero. The reference fades first and saturates after. (Test: a silent last sample.)
//! 3. The cap modes and the implied low body share one ±1.5% jitter of f0. The reference draws
//!    two, which lets harmonic 2 of f0/2 beat against f0 and carry energy into the tail: with
//!    some seeds Enter then has under 90% of its energy inside 40 ms. (Test: 90% inside 40 ms.)
//! 4. The repeat ticks' frequency is jittered ±1.5% per rendering like every other voice (#385:
//!    "two renderings per sound"); the reference renders each tick once, unjittered.
const std = @import("std");

/// Number of distinct renderings pre-computed per voice for round-robin alternation.
pub const variants_per_voice: usize = 2;

/// Default base seed matching the reference implementations (`Sound.dc.html` and `synth.py`).
pub const default_seed: u32 = 7;

/// Target peak level of every rendered voice buffer, in dBFS.
pub const peak_dbfs: f32 = -3.0;

/// Supported sample-rate bounds in Hz. 16 kHz is the lowest common rate whose Nyquist (8 kHz)
/// clears the highest mode (the catch's 3.9 kHz × 1.9 = 7.41 kHz, plus jitter). Below it the top
/// modes fold back down: at 8 kHz the catch has 2 to 3% of its energy below 300 Hz, over #385's
/// 1%.
pub const min_sample_rate: u32 = 16_000;
pub const max_sample_rate: u32 = 192_000;

/// Errors returned while rendering a voice or building a `Bank`.
pub const Error = error{InvalidSampleRate} || std.mem.Allocator.Error;

/// The eleven synthesized key sounds from the #385 table.
pub const Voice = enum(u8) {
    /// Base editing key press (f0 620 Hz, 70 ms, 0 dB).
    base = 0,
    /// Navigation key press (f0 760 Hz, 55 ms, 0 dB).
    nav = 1,
    /// Escape key press (f0 470 Hz, 85 ms, +1 dB).
    esc = 2,
    /// Modifier touch-down press (f0 560 Hz, 70 ms, 0 dB).
    mod_down = 3,
    /// Modifier latch catch on finger up (3.9 kHz metal catch, 20 ms, -6 dB).
    mod_latch = 4,
    /// Modifier unlatch on finger up (release at f0 520 Hz, 40 ms, -9 dB).
    mod_unlatch = 5,
    /// Space bar press with stabiliser touch at 4.5 ms (f0 520 Hz, 90 ms, 0 dB).
    space = 6,
    /// Enter key press (f0 540 Hz, 90 ms, +1 dB).
    enter = 7,
    /// Standard key release on finger up (f0 620 Hz, 40 ms, -9 dB).
    release = 8,
    /// Held-key repeat tick A (2.65 kHz, 18 ms, repeat level curve).
    tick_a = 9,
    /// Held-key repeat tick B (2.38 kHz, 18 ms, repeat level curve).
    tick_b = 10,

    /// All voices in enum order.
    pub const all: []const Voice = std.enums.values(Voice);

    /// Total number of voices.
    pub const count: usize = all.len;

    /// Voice duration in milliseconds from the #385 table.
    pub fn durationMs(self: Voice) u32 {
        return switch (self) {
            .base => 70,
            .nav => 55,
            .esc => 85,
            .mod_down => 70,
            .mod_latch => 20,
            .mod_unlatch => 40,
            .space => 90,
            .enter => 90,
            .release => 40,
            .tick_a => 18,
            .tick_b => 18,
        };
    }

    /// Nominal playback level in dB from the #385 table. Repeat ticks start at -14 dB and ease
    /// down to -22 dB in `KeyMixer` over ~0.6 s of holding.
    pub fn nominalLevelDb(self: Voice) f32 {
        return switch (self) {
            .base, .nav, .mod_down, .space => 0.0,
            .esc, .enter => 1.0,
            .mod_latch => -6.0,
            .mod_unlatch, .release => -9.0,
            .tick_a, .tick_b => -14.0,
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

/// Pre-rendered bank holding all `Voice.count` voices, `variants_per_voice` variants each, packed
/// into one contiguous f32 slab. Value-movable: stores offsets rather than internal pointers.
pub const Bank = struct {
    sample_rate: u32,
    seed: u32,
    storage: []f32,
    offsets: [Voice.count][variants_per_voice]usize,
    lengths: [Voice.count][variants_per_voice]usize,

    /// Renders every voice and both of its variants at `sample_rate` using deterministic seeds
    /// derived from `seed`. Caller frees with `deinit`.
    pub fn init(gpa: std.mem.Allocator, sample_rate: u32, seed: u32) Error!Bank {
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
                    voice,
                    v_seed,
                );
            }
        }

        return .{
            .sample_rate = sample_rate,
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

/// Renders a single voice into a newly allocated mono f32 buffer at `sample_rate` with `seed`.
/// Same `(sample_rate, voice, seed)` always produces bit-for-bit identical samples. Caller frees
/// with `gpa.free`.
pub fn renderVoice(gpa: std.mem.Allocator, sample_rate: u32, voice: Voice, seed: u32) Error![]f32 {
    try validateSampleRate(sample_rate);

    const len = sampleCount(sample_rate, voice.durationMs());
    const out = try gpa.alloc(f32, len);
    errdefer gpa.free(out);

    const work = try gpa.alloc(f64, len);
    defer gpa.free(work);

    const max_contact_len = @max(1, msToSamples(sample_rate, max_contact_ms));
    const contact_scratch = try gpa.alloc(f64, max_contact_len);
    defer gpa.free(contact_scratch);

    renderInto(out, work, contact_scratch, sample_rate, voice, seed);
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

/// Deterministic Mulberry32 PRNG matching the `Sound.dc.html` reference implementation.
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
    /// How far above its frequency each mode starts (0.05 = 5%), settling over `settle_ms`.
    settle: f64 = 0.0,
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
};

/// Attack: a raised cosine over the first `attack_ms` of every voice.
pub const attack_ms: f64 = 0.15;
/// Fade-out: a squared ramp over the last `fade_ms` of every voice.
pub const fade_ms: f64 = 10.0;
/// Corner of the second-order Butterworth high-pass every voice goes through.
pub const highpass_hz: f64 = 300.0;
/// Time constant of the pitch settling of `Modes.settle`, in ms.
pub const settle_ms: f64 = 8.0;
/// Full width of a rendering's frequency jitter: ±1.5%.
pub const jitter_span: f64 = 0.03;
/// The longest contact of any recipe, in ms; sizes the scratch buffer contacts are built in.
pub const max_contact_ms: f64 = 1.4;

/// The recipe of `voice`: the approved sound, as data. Changing a number here changes what the
/// owner approved by ear; the recipe test holds every one of them.
pub fn recipe(voice: Voice) Recipe {
    return switch (voice) {
        .base => comptime press(.{ .f0 = 620.0 }),
        .nav => comptime press(.{ .f0 = 760.0, .bright = 1.2, .weight = 0.9, .long = 0.8 }),
        .esc => comptime press(.{ .f0 = 470.0, .weight = 1.1, .long = 1.2 }),
        .mod_down => comptime press(.{ .f0 = 560.0 }),
        .mod_latch => .{ .drive = 1.1, .layers = &.{
            .{ .contact = .{
                .ms = 0.8,
                .tau_ms = 0.2,
                .lo_hz = 3000.0,
                .hi_hz = 11000.0,
                .at_ms = 0.0,
                .gain = 0.5,
            } },
            .{ .modes = .{
                .f_hz = 3900.0,
                .ratios = &.{ 1.0, 1.9 },
                .taus_ms = &.{ 2.2, 1.2 },
                .amps = &.{ 1.0, 0.5 },
                .at_ms = 0.2,
                .gain = 0.5,
            } },
        } },
        .mod_unlatch => comptime release(520.0),
        .space => comptime press(.{ .f0 = 520.0, .long = 1.3, .rattle = true }),
        .enter => comptime press(.{ .f0 = 540.0, .weight = 1.15, .long = 1.35 }),
        .release => comptime release(620.0),
        .tick_a => comptime tick(2650.0),
        .tick_b => comptime tick(2380.0),
    };
}

/// What sets one press apart from another, in the reference implementation's terms.
const PressParams = struct {
    f0: f64,
    /// Nav's "contact band ×1.2": a higher lower edge and a shorter contact.
    bright: f64 = 1.0,
    /// The table's "gain": scales the cap and the low body, not the contact.
    weight: f64 = 1.0,
    /// The table's "decays ×k": scales the first decay of the cap and of the low body only.
    long: f64 = 1.0,
    /// Space's stabiliser touching down a few milliseconds after the stem.
    rattle: bool = false,
};

fn press(comptime p: PressParams) Recipe {
    const stem = [_]Layer{
        .{ .contact = .{
            .ms = 1.4,
            .tau_ms = 0.3 / p.bright,
            .lo_hz = 1800.0 * p.bright,
            .hi_hz = 9000.0,
            .at_ms = 0.0,
            .gain = 0.55,
        } },
        // The cap and the plate: inharmonic modes, the lowest one carries the "tok".
        .{ .modes = .{
            .f_hz = p.f0,
            .ratios = &.{ 1.0, 2.32, 4.25, 6.8 },
            .taus_ms = &.{ 22.0 * p.long, 11.0, 6.0, 3.0 },
            .amps = &.{ 1.0, 0.5, 0.28, 0.12 },
            .settle = 0.05,
            .at_ms = 0.2,
            .gain = 0.9 * p.weight,
        } },
        // The implied low body: harmonics 2, 3 and 4 of f0/2, which a phone speaker can play.
        // It shares the cap's jitter, so its harmonic 2 stays on f0 and cannot beat against it.
        .{ .modes = .{
            .f_hz = p.f0 / 2.0,
            .ratios = &.{ 2.0, 3.0, 4.0 },
            .taus_ms = &.{ 10.0 * p.long, 7.0, 5.0 },
            .amps = &.{ 0.45, 0.3, 0.18 },
            .settle = 0.03,
            .at_ms = 0.4,
            .gain = 0.55 * p.weight,
            .shares_jitter = true,
        } },
    };
    const stabiliser = [_]Layer{
        .{ .contact = .{
            .ms = 1.0,
            .tau_ms = 0.25,
            .lo_hz = 2200.0,
            .hi_hz = 9000.0,
            .at_ms = 4.5,
            .gain = 0.25,
        } },
        .{ .modes = .{
            .f_hz = p.f0 * 1.6,
            .ratios = &.{ 1.0, 2.4 },
            .taus_ms = &.{ 5.0, 3.0 },
            .amps = &.{ 1.0, 0.4 },
            .ms = 20.0,
            .at_ms = 4.7,
            .gain = 0.25,
        } },
    };
    const layers: []const Layer = if (p.rattle) &(stem ++ stabiliser) else &stem;
    return .{ .layers = layers, .drive = 1.6 };
}

fn release(comptime f0: f64) Recipe {
    return .{ .drive = 1.2, .layers = &.{
        .{ .contact = .{
            .ms = 0.9,
            .tau_ms = 0.22,
            .lo_hz = 2600.0,
            .hi_hz = 10000.0,
            .at_ms = 0.0,
            .gain = 0.5,
        } },
        .{ .modes = .{
            .f_hz = f0 * 1.35,
            .ratios = &.{ 1.0, 2.6, 5.1 },
            .taus_ms = &.{ 7.0, 4.0, 2.0 },
            .amps = &.{ 1.0, 0.45, 0.2 },
            .at_ms = 0.15,
            .gain = 0.7,
        } },
    } };
}

fn tick(comptime f_hz: f64) Recipe {
    return .{ .drive = 1.1, .layers = &.{
        .{ .contact = .{
            .ms = 0.5,
            .tau_ms = 0.12,
            .lo_hz = 2400.0,
            .hi_hz = 9000.0,
            .at_ms = 0.0,
            .gain = 0.5,
        } },
        .{ .modes = .{
            .f_hz = f_hz,
            .ratios = &.{ 1.0, 2.13 },
            .taus_ms = &.{ 2.4, 1.3 },
            .amps = &.{ 1.0, 0.45 },
            .at_ms = 0.1,
            .gain = 0.8,
        } },
    } };
}

fn renderInto(
    out: []f32,
    work: []f64,
    contact_scratch: []f64,
    sample_rate: u32,
    voice: Voice,
    seed: u32,
) void {
    std.debug.assert(out.len == work.len);
    @memset(work, 0.0);
    var rng = Prng.init(seed);
    const voice_ms: f64 = @floatFromInt(voice.durationMs());
    const r = recipe(voice);

    var jitter: f64 = 1.0;
    for (r.layers) |layer| switch (layer) {
        .contact => |c| addContact(work, contact_scratch, sample_rate, &rng, c),
        .modes => |m| {
            if (!m.shares_jitter) jitter = rng.jitterFactor();
            addModes(work, sample_rate, m.f_hz * jitter, m, m.ms orelse voice_ms);
        },
    };
    finish(work, sample_rate, r.drive);

    for (out, work) |*dst, src| {
        dst.* = @floatCast(src);
    }
}

fn addContact(dst: []f64, scratch: []f64, sample_rate: u32, rng: *Prng, c: Contact) void {
    const n = @min(msToSamples(sample_rate, c.ms), scratch.len);
    if (n == 0) return;

    const sr: f64 = @floatFromInt(sample_rate);
    const tau_s = c.tau_ms / 1000.0;
    const a = @exp(-2.0 * std.math.pi * c.lo_hz / sr);
    const b = @exp(-2.0 * std.math.pi * c.hi_hz / sr);

    var prev_x: f64 = 0.0;
    var prev_y: f64 = 0.0;
    var acc: f64 = 0.0;
    var peak: f64 = 1e-9;

    for (0..n) |i| {
        const t = @as(f64, @floatFromInt(i)) / sr;
        const v = rng.gauss() * @exp(-t / tau_s);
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
/// running for `ms`.
fn addModes(dst: []f64, sample_rate: u32, f_hz: f64, m: Modes, ms: f64) void {
    std.debug.assert(m.ratios.len == m.taus_ms.len and m.ratios.len == m.amps.len);
    const n = msToSamples(sample_rate, ms);
    const start = msToSamples(sample_rate, m.at_ms);
    if (start >= dst.len or n == 0) return;
    const count = @min(n, dst.len - start);

    const sr: f64 = @floatFromInt(sample_rate);
    const settle_s: f64 = settle_ms / 1000.0;

    for (m.ratios, m.taus_ms, m.amps) |ratio, tau_ms, amp| {
        const tau_s = tau_ms / 1000.0;
        const mode_gain = m.gain * amp;
        const base_step = 2.0 * std.math.pi * f_hz * ratio / sr;
        var phase: f64 = 0.0;
        for (0..count) |i| {
            const t = @as(f64, @floatFromInt(i)) / sr;
            const bend = if (m.settle == 0.0) 1.0 else 1.0 + m.settle * @exp(-t / settle_s);
            phase += base_step * bend;
            dst[start + i] += mode_gain * @exp(-t / tau_s) * @sin(phase);
        }
    }
}

/// The last steps of every voice, in this order: the raised-cosine attack, the soft `tanh`
/// saturation, the high-pass, the squared fade-out, and the peak normalisation to -3 dBFS.
fn finish(x: []f64, sample_rate: u32, drive: f64) void {
    if (x.len == 0) return;
    applyAttack(x, sample_rate);
    saturate(x, drive);
    // Removes the skirt of the damped sines and the tanh's intermodulation below 300 Hz, which a
    // phone speaker would only turn into rattle.
    applyHighPassBiquad(x, sample_rate, highpass_hz);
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

/// Second-order Butterworth high-pass biquad (Q = 1/sqrt(2)) at `cutoff_hz`.
fn applyHighPassBiquad(x: []f64, sample_rate: u32, cutoff_hz: f64) void {
    const sr: f64 = @floatFromInt(sample_rate);
    const w0 = 2.0 * std.math.pi * cutoff_hz / sr;
    const c = @cos(w0);
    const s = @sin(w0);
    const q = std.math.sqrt1_2;
    const alpha = s / (2.0 * q);
    const a0 = 1.0 + alpha;

    const b0 = ((1.0 + c) * 0.5) / a0;
    const b1 = -(1.0 + c) / a0;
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

/// The #385 table in one place: every voice's length and level, whether it is a press, and the
/// sample counts the length comes to at the two common rates.
const IssueRow = struct { voice: Voice, ms: u32, db: f32, press: bool, len_48k: usize, len_44k: usize };
const issue_table = [_]IssueRow{
    .{ .voice = .base, .ms = 70, .db = 0.0, .press = true, .len_48k = 3360, .len_44k = 3087 },
    .{ .voice = .nav, .ms = 55, .db = 0.0, .press = true, .len_48k = 2640, .len_44k = 2425 },
    .{ .voice = .esc, .ms = 85, .db = 1.0, .press = true, .len_48k = 4080, .len_44k = 3748 },
    .{ .voice = .mod_down, .ms = 70, .db = 0.0, .press = true, .len_48k = 3360, .len_44k = 3087 },
    .{ .voice = .mod_latch, .ms = 20, .db = -6.0, .press = false, .len_48k = 960, .len_44k = 882 },
    .{ .voice = .mod_unlatch, .ms = 40, .db = -9.0, .press = false, .len_48k = 1920, .len_44k = 1764 },
    .{ .voice = .space, .ms = 90, .db = 0.0, .press = true, .len_48k = 4320, .len_44k = 3969 },
    .{ .voice = .enter, .ms = 90, .db = 1.0, .press = true, .len_48k = 4320, .len_44k = 3969 },
    .{ .voice = .release, .ms = 40, .db = -9.0, .press = false, .len_48k = 1920, .len_44k = 1764 },
    .{ .voice = .tick_a, .ms = 18, .db = -14.0, .press = false, .len_48k = 864, .len_44k = 793 },
    .{ .voice = .tick_b, .ms = 18, .db = -14.0, .press = false, .len_48k = 864, .len_44k = 793 },
};

test "KeySynth: the #385 table: every voice's length, level and press flag, in enum order" {
    try testing.expectEqual(Voice.count, issue_table.len);
    for (issue_table, Voice.all) |row, voice| {
        try testing.expectEqual(voice, row.voice);
        try testing.expectEqual(row.ms, voice.durationMs());
        try testing.expectEqual(row.db, voice.nominalLevelDb());
        try testing.expectEqual(row.press, voice.isPress());
        try testing.expectEqual(row.len_48k, sampleCount(48_000, voice.durationMs()));
        try testing.expectEqual(row.len_44k, sampleCount(44_100, voice.durationMs()));
    }
}

// The approved sound, value by value. The numbers below are copied by hand from the reference
// implementations (the Sound board's `build()` in `Sound.dc.html`, and `synth.py`), not from the
// code above: a recipe constant that changes must be changed here too, on purpose. Values are
// compared, not rendered samples, which could differ between x86-64 and aarch64.
const ExpectedRecipe = struct { voice: Voice, drive: f64, layers: []const Layer };

fn contactAt(at_ms: f64, ms: f64, tau_ms: f64, lo_hz: f64, hi_hz: f64, gain: f64) Layer {
    return .{ .contact = .{
        .ms = ms,
        .tau_ms = tau_ms,
        .lo_hz = lo_hz,
        .hi_hz = hi_hz,
        .at_ms = at_ms,
        .gain = gain,
    } };
}

/// Modes with no pitch settling and a jitter of their own, running the voice's whole length.
fn modesAt(
    at_ms: f64,
    f_hz: f64,
    ratios: []const f64,
    taus_ms: []const f64,
    amps: []const f64,
    gain: f64,
) Layer {
    return .{ .modes = .{
        .f_hz = f_hz,
        .ratios = ratios,
        .taus_ms = taus_ms,
        .amps = amps,
        .at_ms = at_ms,
        .gain = gain,
    } };
}

const cap_ratios = [_]f64{ 1.0, 2.32, 4.25, 6.8 };
const cap_amps = [_]f64{ 1.0, 0.5, 0.28, 0.12 };
const low_ratios = [_]f64{ 2.0, 3.0, 4.0 };
const low_amps = [_]f64{ 0.45, 0.3, 0.18 };

/// The cap and plate of a press: `f0 × (1, 2.32, 4.25, 6.8)`, settling 5%, 0.2 ms in.
fn cap(f0: f64, taus_ms: []const f64, gain: f64) Layer {
    return .{ .modes = .{
        .f_hz = f0,
        .ratios = &cap_ratios,
        .taus_ms = taus_ms,
        .amps = &cap_amps,
        .settle = 0.05,
        .at_ms = 0.2,
        .gain = gain,
    } };
}

/// The implied low body of a press: harmonics 2, 3, 4 of `f0 / 2`, settling 3%, 0.4 ms in.
/// Unlike the reference, it shares the cap's jitter: drawn apart, harmonic 2 of f0/2 beats
/// against f0 in the tail.
fn low(half_f0: f64, taus_ms: []const f64, gain: f64) Layer {
    return .{ .modes = .{
        .f_hz = half_f0,
        .ratios = &low_ratios,
        .taus_ms = taus_ms,
        .amps = &low_amps,
        .settle = 0.03,
        .at_ms = 0.4,
        .gain = gain,
        .shares_jitter = true,
    } };
}

const press_contact = contactAt(0.0, 1.4, 0.3, 1800.0, 9000.0, 0.55);
const release_contact = contactAt(0.0, 0.9, 0.22, 2600.0, 10000.0, 0.5);
const tick_contact = contactAt(0.0, 0.5, 0.12, 2400.0, 9000.0, 0.5);

const expected_recipes = [_]ExpectedRecipe{
    // key(620)
    .{ .voice = .base, .drive = 1.6, .layers = &.{
        press_contact,
        cap(620.0, &.{ 22.0, 11.0, 6.0, 3.0 }, 0.9),
        low(310.0, &.{ 10.0, 7.0, 5.0 }, 0.55),
    } },
    // key(760, { ms: 55, bright: 1.2, weight: 0.9, long: 0.8 }). "Contact band ×1.2" is the
    // reference's `bright`: the lower edge up to 1800 × 1.2 Hz, the decay down to 0.3 / 1.2 ms,
    // the upper edge unchanged. "Decays ×0.8" is its `long`: the first decay of each group only.
    .{ .voice = .nav, .drive = 1.6, .layers = &.{
        contactAt(0.0, 1.4, 0.25, 2160.0, 9000.0, 0.55),
        cap(760.0, &.{ 17.6, 11.0, 6.0, 3.0 }, 0.81),
        low(380.0, &.{ 8.0, 7.0, 5.0 }, 0.495),
    } },
    // key(470, { ms: 85, weight: 1.1, long: 1.2 })
    .{ .voice = .esc, .drive = 1.6, .layers = &.{
        press_contact,
        cap(470.0, &.{ 26.4, 11.0, 6.0, 3.0 }, 0.99),
        low(235.0, &.{ 12.0, 7.0, 5.0 }, 0.605),
    } },
    // key(560): a plain press. The catch is its own voice (#385), not part of this one as in
    // `synth.py`'s `latch=True`.
    .{ .voice = .mod_down, .drive = 1.6, .layers = &.{
        press_contact,
        cap(560.0, &.{ 22.0, 11.0, 6.0, 3.0 }, 0.9),
        low(280.0, &.{ 10.0, 7.0, 5.0 }, 0.55),
    } },
    // The board's `catchUp`. Drive 1.1 as the reference has it; #385 names 1.6 for the presses.
    .{ .voice = .mod_latch, .drive = 1.1, .layers = &.{
        contactAt(0.0, 0.8, 0.2, 3000.0, 11000.0, 0.5),
        modesAt(0.2, 3900.0, &.{ 1.0, 1.9 }, &.{ 2.2, 1.2 }, &.{ 1.0, 0.5 }, 0.5),
    } },
    // release(520): modes at 1.35 × 520 Hz.
    .{ .voice = .mod_unlatch, .drive = 1.2, .layers = &.{
        release_contact,
        modesAt(0.15, 702.0, &.{ 1.0, 2.6, 5.1 }, &.{ 7.0, 4.0, 2.0 }, &.{ 1.0, 0.45, 0.2 }, 0.7),
    } },
    // key(520, { ms: 90, rattle: true, long: 1.3 }): a press, then the stabiliser at 4.5 ms
    // (modes at 1.6 × 520 Hz, running 20 ms).
    .{ .voice = .space, .drive = 1.6, .layers = &.{
        press_contact,
        cap(520.0, &.{ 28.6, 11.0, 6.0, 3.0 }, 0.9),
        low(260.0, &.{ 13.0, 7.0, 5.0 }, 0.55),
        contactAt(4.5, 1.0, 0.25, 2200.0, 9000.0, 0.25),
        .{ .modes = .{
            .f_hz = 832.0,
            .ratios = &.{ 1.0, 2.4 },
            .taus_ms = &.{ 5.0, 3.0 },
            .amps = &.{ 1.0, 0.4 },
            .ms = 20.0,
            .at_ms = 4.7,
            .gain = 0.25,
        } },
    } },
    // key(540, { ms: 90, weight: 1.15, long: 1.35 })
    .{ .voice = .enter, .drive = 1.6, .layers = &.{
        press_contact,
        cap(540.0, &.{ 29.7, 11.0, 6.0, 3.0 }, 1.035),
        low(270.0, &.{ 13.5, 7.0, 5.0 }, 0.6325),
    } },
    // release(620): modes at 1.35 × 620 Hz.
    .{ .voice = .release, .drive = 1.2, .layers = &.{
        release_contact,
        modesAt(0.15, 837.0, &.{ 1.0, 2.6, 5.1 }, &.{ 7.0, 4.0, 2.0 }, &.{ 1.0, 0.45, 0.2 }, 0.7),
    } },
    // tick(2650) and tick(2380). Drive 1.1 as the reference has it. Unlike the reference, the
    // frequency takes the rendering's jitter, as every voice's does (#385: two renderings each).
    .{ .voice = .tick_a, .drive = 1.1, .layers = &.{
        tick_contact,
        modesAt(0.1, 2650.0, &.{ 1.0, 2.13 }, &.{ 2.4, 1.3 }, &.{ 1.0, 0.45 }, 0.8),
    } },
    .{ .voice = .tick_b, .drive = 1.1, .layers = &.{
        tick_contact,
        modesAt(0.1, 2380.0, &.{ 1.0, 2.13 }, &.{ 2.4, 1.3 }, &.{ 1.0, 0.45 }, 0.8),
    } },
};

/// Equal within rounding: 22 × 1.2 and the literal 26.4 need not be the same f64.
fn expectValue(expected: f64, actual: f64) !void {
    try testing.expectApproxEqRel(expected, actual, 1e-12);
}

fn expectValues(expected: []const f64, actual: []const f64) !void {
    try testing.expectEqual(expected.len, actual.len);
    for (expected, actual) |e, a| try expectValue(e, a);
}

test "KeySynth: every voice's recipe holds the reference implementation's values" {
    try testing.expectEqual(Voice.count, expected_recipes.len);
    for (expected_recipes, Voice.all) |want, voice| {
        try testing.expectEqual(voice, want.voice);
        const got = recipe(voice);
        try expectValue(want.drive, got.drive);
        try testing.expectEqual(want.layers.len, got.layers.len);
        for (want.layers, got.layers) |want_layer, got_layer| {
            switch (want_layer) {
                .contact => |w| {
                    try testing.expect(got_layer == .contact);
                    const g = got_layer.contact;
                    try expectValue(w.ms, g.ms);
                    try expectValue(w.tau_ms, g.tau_ms);
                    try expectValue(w.lo_hz, g.lo_hz);
                    try expectValue(w.hi_hz, g.hi_hz);
                    try testing.expectEqual(w.at_ms, g.at_ms);
                    try expectValue(w.gain, g.gain);
                    // A longer contact would be cut short by the scratch buffer.
                    try testing.expect(g.ms <= max_contact_ms);
                },
                .modes => |w| {
                    try testing.expect(got_layer == .modes);
                    const g = got_layer.modes;
                    try expectValue(w.f_hz, g.f_hz);
                    try expectValues(w.ratios, g.ratios);
                    try expectValues(w.taus_ms, g.taus_ms);
                    try expectValues(w.amps, g.amps);
                    try testing.expectEqual(w.ms, g.ms);
                    try testing.expectEqual(w.settle, g.settle);
                    try expectValue(w.at_ms, g.at_ms);
                    try expectValue(w.gain, g.gain);
                    try testing.expectEqual(w.shares_jitter, g.shares_jitter);
                },
            }
        }
    }

    // What every voice shares.
    try testing.expectEqual(@as(f64, 0.15), attack_ms);
    try testing.expectEqual(@as(f64, 10.0), fade_ms);
    try testing.expectEqual(@as(f64, 8.0), settle_ms);
    try testing.expectEqual(@as(f64, 0.03), jitter_span);
    try testing.expectEqual(@as(f32, -3.0), peak_dbfs);
    try testing.expectEqual(@as(usize, 2), variants_per_voice);
    try testing.expectEqual(@as(u32, 7), default_seed);
    // Not in the reference: without this high-pass up to 2.9% of a voice's energy sits below
    // 300 Hz, over #385's 1%, and a phone speaker only rattles down there.
    try testing.expectEqual(@as(f64, 300.0), highpass_hz);
}

/// Amplitude a steady `hz` tone settles to after the high-pass: sqrt(2) × its RMS over the second
/// half of 200 ms at 48 kHz (a whole number of cycles for the tones tested).
fn highPassedAmplitude(hz: f64) f64 {
    const sr: u32 = 48_000;
    var x: [9600]f64 = undefined;
    for (&x, 0..) |*s, i| {
        s.* = @sin(2.0 * std.math.pi * hz * @as(f64, @floatFromInt(i)) / @as(f64, @floatFromInt(sr)));
    }
    applyHighPassBiquad(&x, sr, highpass_hz);
    var sum_sq: f64 = 0.0;
    for (x[x.len / 2 ..]) |s| sum_sq += s * s;
    return @sqrt(2.0 * sum_sq / @as(f64, @floatFromInt(x.len / 2)));
}

test "KeySynth: the shared last steps: attack, saturation, high-pass, fade, peak" {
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
    saturate(&sat, 1.6);
    try testing.expectApproxEqAbs(@as(f64, -1.0), sat[0], 1e-12);
    try testing.expectApproxEqAbs(@as(f64, 0.0), sat[2], 1e-12);
    try testing.expectApproxEqAbs(std.math.tanh(@as(f64, 0.8)) / std.math.tanh(@as(f64, 1.6)), sat[3], 1e-12);
    try testing.expectApproxEqAbs(-sat[3], sat[1], 1e-12);
    try testing.expectApproxEqAbs(@as(f64, 1.0), sat[4], 1e-12);
    try testing.expect(sat[3] > 0.7);

    // High-pass: second-order Butterworth at 300 Hz, so |H(f)| = 1 / sqrt(1 + (300 / f)^4).
    try testing.expectApproxEqAbs(@as(f64, 1.0) / @sqrt(17.0), highPassedAmplitude(150.0), 1e-3);
    try testing.expectApproxEqAbs(@as(f64, std.math.sqrt1_2), highPassedAmplitude(300.0), 1e-3);
    try testing.expectApproxEqAbs(@as(f64, 1.0) / @sqrt(1.0001), highPassedAmplitude(3000.0), 1e-3);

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

test "KeySynth: every voice matches table length, peak -3 dBFS ± 0.1, <1% energy below 300 Hz, and >=90% press energy within 40 ms at 48000 and 44100 Hz" {
    const table = issue_table;

    for ([_]u32{ 48_000, 44_100 }) |sr| {
        for ([_]u32{ default_seed, 0, 42 }) |seed| {
            var bank = try Bank.init(testing.allocator, sr, seed);
            defer bank.deinit(testing.allocator);

            const first_40_ms = sampleCount(sr, 40);
            for (table) |row| {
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

test "KeySynth: deterministic output for the same seed and pairwise-distinct seeds across all 22 renderings" {
    var bank_a = try Bank.init(testing.allocator, 48_000, default_seed);
    defer bank_a.deinit(testing.allocator);

    var bank_b = try Bank.init(testing.allocator, 48_000, default_seed);
    defer bank_b.deinit(testing.allocator);

    var all_seeds: [Voice.count * variants_per_voice]u32 = undefined;
    var seed_idx: usize = 0;

    // Same seed produces bit-for-bit identical output for every voice and variant.
    for (Voice.all) |voice| {
        for ([_]u1{ 0, 1 }) |variant| {
            try testing.expectEqualSlices(f32, bank_a.samples(voice, variant), bank_b.samples(voice, variant));
            all_seeds[seed_idx] = voiceSeed(default_seed, voice, variant);
            seed_idx += 1;
        }
        // Variant 0 and variant 1 of each voice have different waveforms.
        try testing.expect(!std.mem.eql(f32, bank_a.samples(voice, 0), bank_a.samples(voice, 1)));
    }

    // All 22 derived seeds are pairwise distinct.
    for (0..all_seeds.len) |i| {
        for (i + 1..all_seeds.len) |j| {
            try testing.expect(all_seeds[i] != all_seeds[j]);
        }
    }

    // Standalone renderVoice matches Bank for the derived per-(voice, variant) seed.
    const single = try renderVoice(testing.allocator, 48_000, .enter, voiceSeed(default_seed, .enter, 1));
    defer testing.allocator.free(single);
    try testing.expectEqualSlices(f32, bank_a.samples(.enter, 1), single);

    // Different base seed produces different audio.
    var bank_other = try Bank.init(testing.allocator, 48_000, default_seed + 1);
    defer bank_other.deinit(testing.allocator);
    try testing.expect(!std.mem.eql(f32, bank_a.samples(.base, 0), bank_other.samples(.base, 0)));
}

test "KeySynth: spectral ordering distinguishes Esc < Base < Nav and tick_b < tick_a" {
    var bank = try Bank.init(testing.allocator, 48_000, default_seed);
    defer bank.deinit(testing.allocator);

    const f_esc = dominantFreqHz(bank.samples(.esc, 0), 48_000, 350.0, 950.0);
    const f_base = dominantFreqHz(bank.samples(.base, 0), 48_000, 350.0, 950.0);
    const f_nav = dominantFreqHz(bank.samples(.nav, 0), 48_000, 350.0, 950.0);
    try testing.expect(f_esc < f_base);
    try testing.expect(f_base < f_nav);

    const f_tick_b = dominantFreqHz(bank.samples(.tick_b, 0), 48_000, 2000.0, 3000.0);
    const f_tick_a = dominantFreqHz(bank.samples(.tick_a, 0), 48_000, 2000.0, 3000.0);
    try testing.expect(f_tick_b < f_tick_a);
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

test "KeySynth: boundary sample rates (16000, 96000, 192000 Hz) satisfy all acoustic invariants" {
    for ([_]u32{ min_sample_rate, 96_000, max_sample_rate }) |sr| {
        var bank = try Bank.init(testing.allocator, sr, default_seed);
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

test "KeySynth: rejects invalid sample rates, empties samples after deinit, and decodes Voice codes cleanly" {
    try testing.expectError(error.InvalidSampleRate, Bank.init(testing.allocator, 0, default_seed));
    try testing.expectError(error.InvalidSampleRate, Bank.init(testing.allocator, 8_000, default_seed));
    try testing.expectError(error.InvalidSampleRate, Bank.init(testing.allocator, 15_999, default_seed));
    try testing.expectError(error.InvalidSampleRate, Bank.init(testing.allocator, 192_001, default_seed));
    try testing.expectError(error.InvalidSampleRate, renderVoice(testing.allocator, 0, .base, default_seed));

    var bank = try Bank.init(testing.allocator, 48_000, default_seed);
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
