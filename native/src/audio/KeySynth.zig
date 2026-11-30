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
//! implementations are the board's script (`Sound.dc.html`, `build()`) and `synth.py`.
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
//! Deliberate differences from the reference, so that every seed meets #385's "nothing below
//! 300 Hz" (under 1% of the energy):
//! 1. A 300 Hz second-order Butterworth high-pass after the tanh. The reference has none;
//!    without it up to 2.9% of a voice's energy sits below 300 Hz (the skirt of the damped sines
//!    plus the tanh's intermodulation), with it every voice is under 0.5%. Phone speakers cannot
//!    play that band anyway. It costs Esc's 470 Hz fundamental about 0.7 dB.
//! 2. Order: tanh, high-pass, then the 10 ms squared fade, so the filter's tail also ends at
//!    zero. The reference fades first and saturates after.
//! 3. The cap modes and the implied low body share one ±1.5% jitter of f0. The reference draws
//!    two, which lets harmonic 2 of f0/2 beat against f0 in the tail.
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
/// modes fold back down: at 8 kHz the catch has about 3% of its energy below 300 Hz, over #385's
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

        const max_contact_len = @max(1, msToSamples(sample_rate, 1.4));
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

    /// Releases the rendered sample slab and zeroes all offset/length tables so subsequent
    /// `samples` calls return empty slices rather than dangling bounds.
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

    const max_contact_len = @max(1, msToSamples(sample_rate, 1.4));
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

    /// Jitters `value` uniformly within ±1.5%.
    fn jitter(self: *Prng, value: f64) f64 {
        return value * (1.0 + (self.uniform01() - 0.5) * 0.03);
    }
};

const KeyParams = struct {
    f0: f64,
    bright: f64 = 1.0,
    weight: f64 = 1.0,
    long: f64 = 1.0,
    rattle: bool = false,
};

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
    const ms = voice.durationMs();

    switch (voice) {
        .base => renderKey(work, contact_scratch, sample_rate, &rng, ms, .{ .f0 = 620.0 }),
        .nav => renderKey(work, contact_scratch, sample_rate, &rng, ms, .{
            .f0 = 760.0,
            .bright = 1.2,
            .weight = 0.9,
            .long = 0.8,
        }),
        .esc => renderKey(work, contact_scratch, sample_rate, &rng, ms, .{
            .f0 = 470.0,
            .weight = 1.1,
            .long = 1.2,
        }),
        .mod_down => renderKey(work, contact_scratch, sample_rate, &rng, ms, .{ .f0 = 560.0 }),
        .mod_latch => renderModLatch(work, contact_scratch, sample_rate, &rng, ms),
        .mod_unlatch => renderRelease(work, contact_scratch, sample_rate, &rng, ms, 520.0),
        .space => renderKey(work, contact_scratch, sample_rate, &rng, ms, .{
            .f0 = 520.0,
            .long = 1.3,
            .rattle = true,
        }),
        .enter => renderKey(work, contact_scratch, sample_rate, &rng, ms, .{
            .f0 = 540.0,
            .weight = 1.15,
            .long = 1.35,
        }),
        .release => renderRelease(work, contact_scratch, sample_rate, &rng, ms, 620.0),
        .tick_a => renderTick(work, contact_scratch, sample_rate, &rng, ms, 2650.0),
        .tick_b => renderTick(work, contact_scratch, sample_rate, &rng, ms, 2380.0),
    }

    for (out, work) |*dst, src| {
        dst.* = @floatCast(src);
    }
}

fn renderKey(
    work: []f64,
    contact_scratch: []f64,
    sample_rate: u32,
    rng: *Prng,
    ms: u32,
    p: KeyParams,
) void {
    const ms_f: f64 = @floatFromInt(ms);
    addContact(work, contact_scratch, sample_rate, rng, 1.4, 0.3 / p.bright, 1800.0 * p.bright, 9000.0, 0.0, 0.55);

    // One shared ±1.5% fundamental jitter keeps harmonic 2 of the implied low body (f0/2) locked
    // to the cap fundamental so random seeds cannot create destructive beating in the tail.
    const f0_j = rng.jitter(p.f0);
    // `long` (the table's "decays ×k") scales only the first decay of each group, as the reference
    // implementation does: see the file header.
    addModes(
        work,
        sample_rate,
        f0_j,
        &.{ 1.0, 2.32, 4.25, 6.8 },
        &.{ 22.0 * p.long, 11.0, 6.0, 3.0 },
        &.{ 1.0, 0.5, 0.28, 0.12 },
        ms_f,
        0.05,
        0.2,
        0.9 * p.weight,
    );
    addModes(
        work,
        sample_rate,
        f0_j / 2.0,
        &.{ 2.0, 3.0, 4.0 },
        &.{ 10.0 * p.long, 7.0, 5.0 },
        &.{ 0.45, 0.3, 0.18 },
        ms_f,
        0.03,
        0.4,
        0.55 * p.weight,
    );

    if (p.rattle) {
        addContact(work, contact_scratch, sample_rate, rng, 1.0, 0.25, 2200.0, 9000.0, 4.5, 0.25);
        addModes(
            work,
            sample_rate,
            rng.jitter(p.f0 * 1.6),
            &.{ 1.0, 2.4 },
            &.{ 5.0, 3.0 },
            &.{ 1.0, 0.4 },
            20.0,
            0.0,
            4.7,
            0.25,
        );
    }

    finish(work, sample_rate, 1.6);
}

fn renderModLatch(
    work: []f64,
    contact_scratch: []f64,
    sample_rate: u32,
    rng: *Prng,
    ms: u32,
) void {
    addContact(work, contact_scratch, sample_rate, rng, 0.8, 0.2, 3000.0, 11000.0, 0.0, 0.5);
    addModes(
        work,
        sample_rate,
        rng.jitter(3900.0),
        &.{ 1.0, 1.9 },
        &.{ 2.2, 1.2 },
        &.{ 1.0, 0.5 },
        @floatFromInt(ms),
        0.0,
        0.2,
        0.5,
    );
    finish(work, sample_rate, 1.1);
}

fn renderRelease(
    work: []f64,
    contact_scratch: []f64,
    sample_rate: u32,
    rng: *Prng,
    ms: u32,
    f0: f64,
) void {
    addContact(work, contact_scratch, sample_rate, rng, 0.9, 0.22, 2600.0, 10000.0, 0.0, 0.5);
    addModes(
        work,
        sample_rate,
        rng.jitter(f0 * 1.35),
        &.{ 1.0, 2.6, 5.1 },
        &.{ 7.0, 4.0, 2.0 },
        &.{ 1.0, 0.45, 0.2 },
        @floatFromInt(ms),
        0.0,
        0.15,
        0.7,
    );
    finish(work, sample_rate, 1.2);
}

fn renderTick(
    work: []f64,
    contact_scratch: []f64,
    sample_rate: u32,
    rng: *Prng,
    ms: u32,
    freq_hz: f64,
) void {
    addContact(work, contact_scratch, sample_rate, rng, 0.5, 0.12, 2400.0, 9000.0, 0.0, 0.5);
    addModes(
        work,
        sample_rate,
        rng.jitter(freq_hz),
        &.{ 1.0, 2.13 },
        &.{ 2.4, 1.3 },
        &.{ 1.0, 0.45 },
        @floatFromInt(ms),
        0.0,
        0.1,
        0.8,
    );
    finish(work, sample_rate, 1.1);
}

fn addContact(
    dst: []f64,
    scratch: []f64,
    sample_rate: u32,
    rng: *Prng,
    ms: f64,
    tau_ms: f64,
    lo_hz: f64,
    hi_hz: f64,
    at_ms: f64,
    gain: f64,
) void {
    const n = @min(msToSamples(sample_rate, ms), scratch.len);
    if (n == 0) return;

    const sr: f64 = @floatFromInt(sample_rate);
    const tau_s = tau_ms / 1000.0;
    const a = @exp(-2.0 * std.math.pi * lo_hz / sr);
    const b = @exp(-2.0 * std.math.pi * hi_hz / sr);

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

    const start = msToSamples(sample_rate, at_ms);
    const scale = gain / peak;
    var i: usize = 0;
    while (i < n and start + i < dst.len) : (i += 1) {
        dst[start + i] += scale * scratch[i];
    }
}

fn addModes(
    dst: []f64,
    sample_rate: u32,
    f0: f64,
    ratios: []const f64,
    taus_ms: []const f64,
    amps: []const f64,
    ms: f64,
    drop: f64,
    at_ms: f64,
    gain: f64,
) void {
    std.debug.assert(ratios.len == taus_ms.len and ratios.len == amps.len);
    const n = msToSamples(sample_rate, ms);
    const start = msToSamples(sample_rate, at_ms);
    if (start >= dst.len or n == 0) return;
    const count = @min(n, dst.len - start);

    const sr: f64 = @floatFromInt(sample_rate);
    const drop_s: f64 = 0.008;

    for (ratios, taus_ms, amps) |ratio, tau_ms, amp| {
        const tau_s = tau_ms / 1000.0;
        const mode_gain = gain * amp;
        const base_step = 2.0 * std.math.pi * f0 * ratio / sr;
        var phase: f64 = 0.0;
        for (0..count) |i| {
            const t = @as(f64, @floatFromInt(i)) / sr;
            const bend = if (drop == 0.0) 1.0 else 1.0 + drop * @exp(-t / drop_s);
            phase += base_step * bend;
            dst[start + i] += mode_gain * @exp(-t / tau_s) * @sin(phase);
        }
    }
}

/// Applies the 0.15 ms raised-cosine attack, soft tanh saturation, a 300 Hz 2nd-order
/// Butterworth high-pass filter, a 10 ms squared fade-out, and peak normalisation to -3 dBFS.
fn finish(x: []f64, sample_rate: u32, drive: f64) void {
    if (x.len == 0) return;

    const attack = @min(x.len, @max(@as(usize, 1), msToSamples(sample_rate, 0.15)));
    const attack_f: f64 = @floatFromInt(attack);
    for (0..attack) |i| {
        const w = 0.5 - 0.5 * @cos(std.math.pi * @as(f64, @floatFromInt(i)) / attack_f);
        x[i] *= w;
    }

    const norm_tanh = std.math.tanh(drive);
    for (x) |*s| {
        s.* = std.math.tanh(drive * s.*) / norm_tanh;
    }

    // Remove the causal damped-sine DC/low-frequency skirt and tanh intermodulation products
    // below 300 Hz so mobile speakers never receive sub-300 Hz rumble.
    applyHighPassBiquad(x, sample_rate, 300.0);

    const fade = @min(x.len, msToSamples(sample_rate, 10.0));
    if (fade > 0) {
        const fade_f: f64 = @floatFromInt(fade);
        const tail_start = x.len - fade;
        for (0..fade) |i| {
            const r = 1.0 - @as(f64, @floatFromInt(i)) / fade_f;
            x[tail_start + i] *= r * r;
        }
    }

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

                    // Smooth fade-out leaves tail near zero.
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
