//! One terminal pane: a libghostty-vt terminal fed by Core's network thread, a
//! render thread with its own EGL context on Android, selection, copy and key
//! encoding. See docs/native-internal.md for the contract.
const std = @import("std");
const builtin = @import("builtin");
const c = @import("c");
/// Android's key events as a program is told them, for a block of another creator too (`rex/BlockKeys.zig`).
pub const Keys = @import("Keys.zig");
const Contrast = @import("Contrast.zig");

pub const is_android = builtin.abi.isAndroid();
const Renderer = if (is_android) @import("Renderer.zig") else void;
/// The EGL and GLES declarations (`gl.zig`), for what beside the panes draws with them (`sys/Dots.zig`): a module
/// reaches a file once, so it takes them through here.
pub const gl = if (is_android) @import("gl.zig") else void;

pub const BoxDraw = @import("BoxDraw.zig");
pub const Links = @import("Links.zig");
pub const LinkKind = Links.Kind;
pub const Atlas = @import("Atlas.zig");
pub const GlyphCache = @import("GlyphCache.zig");
/// Trace sections and thread names, for the core outside this module too.
pub const Trace = @import("Trace.zig");
pub const SearchOptions = @import("SearchOptions.zig");
/// The pane's Kitty graphics images as the app shows them: the list, the tap's hit and the pixels.
pub const Images = @import("Images.zig");

/// How many bytes of decoded pictures the library keeps per pane (`GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_STORAGE_LIMIT`).
/// The library's own default of 10 MB (10,000,000 bytes) held one picture from omp: it sends pictures up to
/// 1568 px on a side (6.6 MB decoded at 3:2) and keeps eight of them, so each new one evicted an old one.
pub const image_storage_limit: u64 = 64 * 1024 * 1024;
pub const search_opt_case: u32 = SearchOptions.opt_case;
pub const search_opt_regex: u32 = SearchOptions.opt_regex;
pub const search_opt_word: u32 = SearchOptions.opt_word;

pub const GlyphBitmap = struct {
    /// Tightly packed. len == w*h → A8 coverage; len == w*h*4 → RGBA8888 premultiplied.
    pixels: []const u8,
    w: u32,
    h: u32,
    /// Horizontal offset in glyph px from the cell's left edge (negative for left overhang, #352).
    offset_x: i16 = 0,
};

/// Implemented by Core (calls CoreListener.rasterizeGlyph over JNI). Called only from
/// the pane's render thread, only on atlas misses that `cache` does not have, after the
/// frame's build and without the pane lock (`Renderer.completeFrame`). Returned memory is
/// valid until the next call on the same thread.
pub const GlyphSource = struct {
    ctx: *anyopaque,
    rasterize: *const fn (ctx: *anyopaque, utf8: []const u8, bold: bool, italic: bool, cell_w: u32, cell_h: u32, columns: u32) ?GlyphBitmap,
    /// What this source drew, for every pane that has the source. Null: each render thread
    /// asks for what its own atlas lacks.
    cache: ?*GlyphCache = null,
    /// Who keeps the source alive (#178). Null: the source outlives every render thread that
    /// can call it (the host tests' and the probe's).
    refs: ?*Refs = null,

    /// The holders of a source: its owner (jni.zig's `Handle`) and each render thread's link
    /// (`RenderLink`). A pane may give its thread up while the thread is in the source, and the
    /// owner may then go. The last holder to let go frees the source.
    pub const Refs = struct {
        /// Starts with the owner's reference.
        count: std.atomic.Value(u32) = .init(1),
        /// Frees the source. The last `drop` calls it once, on its own thread.
        free: *const fn (refs: *Refs) void,

        /// Only by one who holds a reference already, so the count is never 0 here.
        pub fn take(r: *Refs) void {
            const before = r.count.fetchAdd(1, .monotonic);
            std.debug.assert(before > 0);
        }

        pub fn drop(r: *Refs) void {
            const before = r.count.fetchSub(1, .acq_rel);
            std.debug.assert(before > 0);
            if (before == 1) r.free(r);
        }
    };

    /// A reference for one more holder (`Refs.take`); nothing for a source without `refs`.
    pub fn take(s: GlyphSource) void {
        if (s.refs) |r| r.take();
    }

    pub fn drop(s: GlyphSource) void {
        if (s.refs) |r| r.drop();
    }
};

/// Whether a theme is for light or dark surroundings: what programs in the terminal can ask
/// for (the `scheme` of Rex's `theme` message, #1158).
pub const Scheme = enum { light, dark };

/// A change to one of the 256 palette colors: its index and its RGB.
pub const PaletteChange = struct { u8, [3]u8 };

pub const Theme = struct {
    foreground: ?[3]u8 = null,
    background: ?[3]u8 = null,
    cursor: ?[3]u8 = null,
    /// (index, rgb) overrides of the 256-color palette.
    palette: []const PaletteChange = &.{},
    /// Whether the theme is for light or dark surroundings; null when the terminal decides
    /// from `background` (#1158).
    scheme: ?Scheme = null,
};

/// Local terminal defaults. Rex still owns the rest of the 256-colour palette.
pub const TerminalPalette = struct {
    foreground: [3]u8,
    background: [3]u8,
    cursor: [3]u8,
    selection: [3]u8,
    ansi: [16][3]u8,

    /// Whether the palette is for light or dark surroundings, as the app's `isLight` counts it
    /// (#1158): light when its background is the lighter of its two default colors by WCAG
    /// relative luminance.
    pub fn scheme(self: TerminalPalette) Scheme {
        return if (Contrast.luminance(self.background) > Contrast.luminance(self.foreground)) .light else .dark;
    }
};

/// How many palettes asked for a block are watched for on its stream, the latest (#1158): one
/// sent just before another comes back after it.
const sent_themes_max = 8;

/// The colors of a terminal palette as this client asks Rex for them with
/// `com.superlogical.terminal.set_theme`, and as the server then sends them back to every
/// client of the block (#1158).
pub const SentTheme = struct {
    foreground: [3]u8,
    background: [3]u8,
    cursor: [3]u8,
    ansi: [16][3]u8,
    scheme: Scheme,

    fn of(palette: TerminalPalette) SentTheme {
        return .{
            .foreground = palette.foreground,
            .background = palette.background,
            .cursor = palette.cursor,
            .ansi = palette.ansi,
            .scheme = palette.scheme(),
        };
    }

    /// Whether a `theme` message says these colors and no others.
    fn saidBy(self: SentTheme, theme: Theme) bool {
        if (!std.meta.eql(theme.foreground, @as(?[3]u8, self.foreground))) return false;
        if (!std.meta.eql(theme.background, @as(?[3]u8, self.background))) return false;
        if (!std.meta.eql(theme.cursor, @as(?[3]u8, self.cursor))) return false;
        if (theme.scheme != self.scheme) return false;
        if (theme.palette.len != self.ansi.len) return false;
        for (theme.palette, self.ansi, 0..) |change, color, index| {
            if (@as(usize, change[0]) != index or !std.meta.eql(change[1], color)) return false;
        }
        return true;
    }
};

/// What Rex announced for the block last, as `rexTheme` copies it out (#1158): the first `n` of
/// the changes the caller lent hold its palette changes.
pub const RexTheme = struct {
    foreground: ?[3]u8 = null,
    background: ?[3]u8 = null,
    cursor: ?[3]u8 = null,
    scheme: ?Scheme = null,
    n: usize = 0,
};

/// A cursor shape the person can choose (Appearance › Cursor style, setting `cursor`).
pub const CursorStyle = enum {
    block,
    bar,
    underline,

    fn ghostty(s: CursorStyle) c.GhosttyCursorStyle {
        return switch (s) {
            .block => c.GHOSTTY_CURSOR_STYLE_BLOCK,
            .bar => c.GHOSTTY_CURSOR_STYLE_BAR,
            .underline => c.GHOSTTY_CURSOR_STYLE_UNDERLINE,
        };
    }
};

/// How the cursor is drawn beyond its shape (Appearance › Cursor, #906): its thickness as a
/// fraction of the cell, rounded corners, and whether a move glides to the next cell rather than
/// jumping. The app sends them with the `cursor` setting. A null thickness keeps the thin bar the
/// cursor had before; the hollow cursor keeps its four square strips.
pub const CursorLook = struct {
    thickness: ?f32 = null,
    rounded: bool = false,
    smooth: bool = false,
};

/// Which themes draw bold text in their bright palette (Appearance › Terminal, setting `boldBright`,
/// #908). The app sends one of the four strings; the renderer remaps a bold cell whose foreground
/// is one of the theme's eight base colours to its bright entry when this allows it for the
/// theme's background.
pub const BoldBright = enum { off, always, light, dark };

/// Colours for terminal search matches (setting `searchColors`, #911). Defaults match
/// `VeloPalettes.dark.search` so the first frame before `pushSettings` is already themed.
pub const SearchColors = struct {
    highlight: [3]u8 = .{ 0x8A, 0x6D, 0x1F },
    on_highlight: [3]u8 = .{ 0xF5, 0xF8, 0xFE },
    active: [3]u8 = .{ 0xFF, 0xC2, 0x4B },
    on_active: [3]u8 = .{ 0x0F, 0x10, 0x15 },
};

/// pthread mutex/cond (std.Thread.Mutex is gone in Zig 0.17; libc is always linked).
pub const Lock = struct {
    m: std.c.pthread_mutex_t = .{},
    cv: std.c.pthread_cond_t = .{},

    pub fn lock(l: *Lock) void {
        _ = std.c.pthread_mutex_lock(&l.m);
    }
    pub fn unlock(l: *Lock) void {
        _ = std.c.pthread_mutex_unlock(&l.m);
    }
    pub fn wait(l: *Lock) void {
        _ = std.c.pthread_cond_wait(&l.cv, &l.m);
    }
    pub fn signal(l: *Lock) void {
        _ = std.c.pthread_cond_broadcast(&l.cv);
    }
    /// Waits as `wait`, at most `ns`. True when the time passed without a signal. The
    /// condition keeps the wall clock, so a step of it lengthens one wait by the step.
    pub fn timedWait(l: *Lock, ns: u64) bool {
        var ts: std.c.timespec = undefined;
        if (std.c.clock_gettime(.REALTIME, &ts) != 0) return true;
        const total = @as(u128, @intCast(ts.nsec)) + ns;
        ts.sec += @intCast(total / std.time.ns_per_s);
        ts.nsec = @intCast(total % std.time.ns_per_s);
        return std.c.pthread_cond_timedwait(&l.cv, &l.m, &ts) == .TIMEDOUT;
    }
    /// Waits as `wait`, until `deadline_ns` on the monotonic clock (`monoNow`), which a step of
    /// the wall clock does not move. True when the deadline passed without a signal.
    pub fn waitUntil(l: *Lock, deadline_ns: i128) bool {
        const at = @max(deadline_ns, 0);
        const ts: std.c.timespec = .{ .sec = @intCast(@divFloor(at, std.time.ns_per_s)), .nsec = @intCast(@mod(at, std.time.ns_per_s)) };
        return pthread_cond_clockwait(&l.cv, &l.m, .MONOTONIC, &ts) == .TIMEDOUT;
    }
};

/// Bionic from API 30 (Velo's minSdk), glibc from 2.30. Zig's `std.c` does not declare it.
extern "c" fn pthread_cond_clockwait(noalias cond: *std.c.pthread_cond_t, noalias mutex: *std.c.pthread_mutex_t, clock: std.c.clockid_t, noalias abstime: *const std.c.timespec) std.c.E;

pub fn rgb(v: [3]u8) c.GhosttyColorRgb {
    return .{ .r = v[0], .g = v[1], .b = v[2] };
}

/// What an attach does with the renderer a pane has.
pub const AttachAction = enum {
    /// The window the pane draws to already: the render thread and its EGL surface stay.
    keep,
    /// Another window, a first one, or one whose renderer failed: end it, start one.
    replace,
    /// No window: end it.
    detach,
};

/// Decide an attach. `current` is the window the pane draws to (null without a surface)
/// and `alive` whether its renderer runs; `wanted` is the window asked for (null to
/// detach). A window is the one the pane has when the addresses are equal: the pane
/// holds a reference to its window, so that address cannot belong to another window
/// meanwhile.
pub fn attachStep(current: ?*anyopaque, alive: bool, wanted: ?*anyopaque) AttachAction {
    const window = wanted orelse return .detach;
    return if (current == window and alive) .keep else .replace;
}

/// What becomes of a window reference in an attach.
pub const Ref = enum {
    /// Given up.
    released,
    /// The pane's: the reference to the window it draws to.
    held,
    /// Left to the render thread the pane gave up (#159, `RenderLink`): that thread's EGL
    /// surface is still on the window, and the thread gives the reference up if it ever ends.
    thread,
};

/// The two references an attach meets: the pane's own to the window it draws to
/// (`current`, when it has one) and the one the caller passed in with the window asked
/// for (`incoming`, when it asked for one).
pub const AttachRefs = struct { current: Ref, incoming: Ref };

/// Decide the references of an attach. `started` is whether the renderer a `.replace`
/// starts runs, and `given_up` whether the pane gave up the renderer it ended (it did not end
/// in time, `stop_wait_ns`). Whatever the step, the pane ends with one reference to the
/// window it draws to and no other.
pub fn attachRefs(action: AttachAction, started: bool, given_up: bool) AttachRefs {
    // The thread the pane gave up still has its EGL surface on that window.
    const ended: Ref = if (given_up) .thread else .released;
    return switch (action) {
        // The pane has its own reference to this window: the caller's is one too many.
        .keep => .{ .current = .held, .incoming = .released },
        // The new renderer draws to the window asked for; without one the pane draws to none.
        .replace => .{ .current = ended, .incoming = if (started) .held else .released },
        .detach => .{ .current = ended, .incoming = .released },
    };
}

/// Give a window reference up. The host has no windows: its tests count references
/// through `host_release` instead.
fn releaseWindow(window: *anyopaque) void {
    if (is_android) Renderer.releaseWindow(window) else if (host_release) |release| release(window);
}

/// Host tests only: called for every window reference a pane gives up.
pub var host_release: ?*const fn (window: *anyopaque) void = null;

/// One line when a pane gives up its render thread (`stopRenderer`).
fn logGivenUp(pane: *Pane, window: *anyopaque, waited_ns: i128) void {
    if (is_android) Renderer.logGivenUp(pane, window, waited_ns);
}

/// How long a pane waits for its render thread to end before it gives the thread up (#159).
/// Main waits here with `Core.lock` held (`surfaceDestroyed` → `paneSuspend`/`paneSurface`),
/// and `velo-control` does when the server closes a pane, while main waits for `Core.lock`.
/// Android reports an ANR when main has not answered an input event for 5 s: 2 s leaves the
/// rest of that to what main does besides. A thread that is not stuck ends within a frame and
/// its EGL teardown, tens of milliseconds.
pub const stop_wait_ns: u64 = 2 * std.time.ns_per_s;

/// How long a stop waits instead, when a pane gave its thread up less than `stop_wait_ns` ago
/// (`give_up_until_ns`). The stops come one after another: `HostConnection.destroy` detaches
/// every pane, a `surfaceDestroyed` suspends every pane of the view, and Core's sweep removes
/// each closed pane, while main waits for `Core.lock`. #117's trigger is a sync of the whole
/// window, so several threads can be stuck at once, and a bound for each would add up to an ANR.
/// With one shared bound, k stuck threads cost 2 s + k × 0.2 s. A thread that is not stuck ends
/// within tens of milliseconds, so it is still joined. One that is only slow and is given up
/// frees itself when it ends, as a stuck one would.
pub const burst_wait_ns: u64 = 200 * std.time.ns_per_ms;

/// Until when (`monoNow`) a stop waits `burst_wait_ns` and not `stop_wait_ns`: `stop_wait_ns`
/// past the last give-up, in any pane of any core. Main and `velo-control` both stop panes.
pub var give_up_until_ns: std.atomic.Value(i64) = .init(0);

/// How long past its bound a pane waits for a thread inside it to leave before it says so in
/// the log, once (`RenderLink.waitEnd`). That wait has no end of its own: a call inside the pane
/// that does not return keeps main waiting there, and the line shows it.
pub const leave_late_ns: u64 = 500 * std.time.ns_per_ms;

/// One line when a pane's thread is `leave_late_ns` past the bound and still inside the pane.
fn logLateLeave(window: *anyopaque, late_ns: i128) void {
    if (is_android) Renderer.logLateLeave(window, late_ns) else if (host_late_leave) |f| f(window);
}

/// Host tests only: called for every line `logLateLeave` writes.
pub var host_late_leave: ?*const fn (window: *anyopaque) void = null;

/// How long a stop that starts at `now` waits for its thread.
fn stopBound(now: i128) u64 {
    return if (now < give_up_until_ns.load(.monotonic)) burst_wait_ns else stop_wait_ns;
}

/// What a render thread shares with its pane, kept apart from the pane (#159). A pane waits for
/// its thread to end at most `stop_wait_ns` (`burst_wait_ns` right after another give-up) and
/// then gives it up: a thread stuck in the platform (#117) would otherwise stop main or
/// `velo-control` for good. The pane may then be freed, or draw with a new thread, while the one
/// it gave up is still stuck. So the thread touches the pane only between `enter` and `leave`,
/// and once given up never again; the reference to the window it draws to is then its own. The
/// pane frees the link after joining its thread; a thread given up frees it itself when it ends
/// (`end`). One that never ends leaks the link, its EGL objects, the window's reference and its
/// reference to the glyph source, and with it the listener's global reference, which keeps the
/// destroyed `HostConnection` reachable.
pub const RenderLink = struct {
    gpa: std.mem.Allocator,
    /// The window the thread draws to. Its reference is the pane's until the pane gives the
    /// thread up.
    window: *anyopaque,
    /// The glyph source the thread draws with, outside the pane. The link holds a reference to it
    /// from `create` until the link is freed (#178): the thread calls the source only while it has
    /// the link, so the source outlives it, also when the pane gave it up in the source and the
    /// source's owner went meanwhile.
    glyphs: GlyphSource,
    lock: Lock = .{},
    /// The thread is between `enter` and `leave`.
    in_pane: bool = false,
    /// The thread is done with the pane and the link (`end`).
    done: bool = false,
    /// The pane gave the thread up (`waitEnd`): the thread enters no more.
    given_up: bool = false,
    /// The pane asked the thread to quit (`stop`): it draws no further glyph (`stopAsked`).
    stopping: bool = false,

    /// Called by the pane, which has the source: the count is not 0.
    pub fn create(gpa: std.mem.Allocator, window: *anyopaque, glyphs: GlyphSource) !*RenderLink {
        const l = try gpa.create(RenderLink);
        glyphs.take();
        l.* = .{ .gpa = gpa, .window = window, .glyphs = glyphs };
        return l;
    }

    /// Frees the link and drops its reference to the glyph source, which may free the source.
    pub fn destroy(l: *RenderLink) void {
        const glyphs = l.glyphs;
        l.gpa.destroy(l);
        glyphs.drop();
    }

    /// The thread's side: whether it may touch the pane, until `leave`. False once the pane
    /// gave it up: the pane may be gone, or draw with another thread. Between the two the
    /// thread takes the pane's lock and builds the frame under it. The build calls the
    /// platform: `buildFrame` asks `eglQuerySurface` for the buffer's size twice, and
    /// `buildImages` makes GL texture calls (`glGenTextures`, `glTexImage2D`,
    /// `glDeleteTextures`). These are not known to block, since the thread owns its surface
    /// and they queue no buffer, but the wait for `leave` past the bound (`waitEnd`) relies
    /// on them. What is known to wait on the platform (`present`, the glyph source, the EGL
    /// setup and teardown) happens outside. The bound does not cover a thread stuck while it
    /// holds the pane's lock: `stopRenderer` takes that lock to set `quit` before it waits.
    pub fn enter(l: *RenderLink) bool {
        l.lock.lock();
        defer l.lock.unlock();
        std.debug.assert(!l.in_pane);
        if (l.given_up) return false;
        l.in_pane = true;
        return true;
    }

    /// Whether the pane asked the thread to quit (`stop`) or gave it up. Outside the pane the
    /// thread asks before each glyph it has the glyph source draw: one asked to quit draws no
    /// more of a frame that is never shown, and one given up asks nothing more of a source whose
    /// owner may be gone.
    pub fn stopAsked(l: *RenderLink) bool {
        l.lock.lock();
        defer l.lock.unlock();
        return l.given_up or l.stopping;
    }

    /// The pane's side, as it asks the thread to quit and before it waits (`waitEnd`). The thread
    /// sees `quit` only inside the pane, and a frame that lacks many glyphs (Hangul, CJK) keeps it
    /// outside for long. It sees this between two glyphs: a thread that is not stuck then ends
    /// within one and is joined, also within `burst_wait_ns` (#178).
    pub fn stop(l: *RenderLink) void {
        l.lock.lock();
        defer l.lock.unlock();
        l.stopping = true;
    }

    pub fn leave(l: *RenderLink) void {
        l.lock.lock();
        defer l.lock.unlock();
        l.in_pane = false;
        // A pane past its wait gives the thread up only once it is out.
        l.lock.signal();
    }

    /// The thread's last act, after it gave up its EGL surface. A thread the pane waits for says
    /// it is done, and the pane joins it and frees the link. One the pane gave up gives up the
    /// window's reference and frees the link itself, and with it the link's reference to the
    /// glyph source: the last one, once the source's owner went, frees the source here.
    pub fn end(l: *RenderLink) void {
        l.lock.lock();
        const given_up = l.given_up;
        l.done = true;
        l.lock.signal();
        l.lock.unlock();
        if (!given_up) return;
        releaseWindow(l.window);
        l.destroy();
    }

    /// The pane's side, once it asked the thread to quit: wait for the thread to end, at most
    /// `bound_ns`, then give it up. A thread inside the pane then is waited for until it
    /// leaves, which it does soon (`enter`); `leave_late_ns` past the bound, one line says it
    /// has not. True: the thread has ended; join it, then `destroy` the link. False: it is
    /// given up; detach it, and touch the link no more. The times are on the monotonic clock.
    pub fn waitEnd(l: *RenderLink, bound_ns: u64) bool {
        const deadline = monoNow() + bound_ns;
        const late = deadline + leave_late_ns;
        var said = false;
        l.lock.lock();
        defer l.lock.unlock();
        while (!l.done) {
            const now = monoNow();
            if (now < deadline) {
                _ = l.lock.waitUntil(deadline);
            } else if (!l.in_pane) {
                l.given_up = true;
                return false;
            } else if (said) {
                l.lock.wait();
            } else if (now < late) {
                _ = l.lock.waitUntil(late);
            } else {
                said = true;
                // Not under the link's lock, which the thread takes to leave.
                l.lock.unlock();
                logLateLeave(l.window, now - deadline);
                l.lock.lock();
            }
        }
        return true;
    }
};

/// Frames the render thread draws on its own after an attach in place gave another
/// size: the window hands out buffers of the new size only from its next dequeue on.
pub const frames_after_resize: u8 = 3;

/// The offset rests this long after the last pan, then eases to 0 over the settle.
const scroll_wait_ns: i128 = 150 * std.time.ns_per_ms;
const scroll_settle_ns: i128 = 100 * std.time.ns_per_ms;
/// Frames asked for the offset's sake at most, in case time stands still.
const scroll_frames_max: u16 = 60;

/// The monotonic clock in ns (`libc` is linked; `std`'s needs an `Io` this pane has none of):
/// the settle measures spans of time, so it needs one that never steps.
pub fn monoNow() i128 {
    var ts: std.c.timespec = undefined;
    if (std.c.clock_gettime(.MONOTONIC, &ts) != 0) return 0;
    return @as(i128, ts.sec) * std.time.ns_per_s + ts.nsec;
}

pub const SearchHit = struct {
    start: c.GhosttyPointCoordinate,
    end: c.GhosttyPointCoordinate,

    pub fn contains(hit: SearchHit, x: u16, y: u64) bool {
        return y >= hit.start.y and y <= hit.end.y and
            (y != hit.start.y or x >= hit.start.x) and (y != hit.end.y or x <= hit.end.x);
    }
};

/// The link under a tap: what to open and the cells it covers (screen coordinates, inclusive).
pub const Link = struct {
    kind: LinkKind,
    /// Owned by the caller's allocator.
    target: []u8,
    /// A path's line and column after it; 0 when it has none.
    line: u32 = 0,
    col: u32 = 0,
    /// A program set it on the cells (OSC 8); false for a link read from the text there.
    set: bool = false,
    /// The text on its cells is its target. A link read from the text always shows it; one a
    /// program set can open something the person never saw, also from blank cells.
    shown: bool = true,
    start: c.GhosttyPointCoordinate,
    end: c.GhosttyPointCoordinate,

    pub fn deinit(link: Link, gpa: std.mem.Allocator) void {
        gpa.free(link.target);
    }
};

pub const SearchResult = struct {
    count: u32 = 0,
    position: u32 = 0, // one-based, newest first
    pending: bool = false,
};

/// The most UTF-8 bytes of a composition the pane draws; a longer one is cut at a code point.
pub const preedit_cap: usize = 256;

/// One base code point plus at most page.grapheme_max_len suffixes in libghostty-vt.
const grid_cell_points: usize = 1 + 64;
pub const grid_cell_utf8_cap: usize = 4 * grid_cell_points;
pub const preedit_glyph_cap: usize = grid_cell_utf8_cap + preedit_cap;

/// Column is absolute in the viewport, including a base to the left of the cursor.
pub const PreeditCell = struct {
    utf8: []const u8,
    col: u16,
    span: u8,
    /// Nonzero only when the glyph includes text already on the grid.
    base_span: u8 = 0,
};

/// Grid context and caller-owned storage for the one glyph that can straddle
/// the cursor. Returned glyph slices borrow either this buffer or the input.
pub const PreeditGrid = struct {
    term: c.GhosttyTerminal,
    row: u16,
    cursor_x: u16,
    joined: [preedit_glyph_cap]u8 = undefined,

    const Previous = struct { col: u16, span: u8, count: usize, visible: bool };

    fn previous(g: *const PreeditGrid, cols: u16, points: *[grid_cell_points]u32) ?Previous {
        if (g.cursor_x == 0 or g.cursor_x >= cols) return null;
        var col = g.cursor_x - 1;
        if (g.cursor_x == cols - 1) {
            var pending: bool = false;
            if (c.ghostty_terminal_get(g.term, c.GHOSTTY_TERMINAL_DATA_CURSOR_PENDING_WRAP, &pending) != c.GHOSTTY_SUCCESS) return null;
            if (pending) col = g.cursor_x;
        }
        var ref: c.GhosttyGridRef = .{};
        var wide: c.GhosttyCellWide = undefined;
        while (true) {
            const point: c.GhosttyPoint = .{ .tag = c.GHOSTTY_POINT_TAG_VIEWPORT, .value = .{ .coordinate = .{ .x = col, .y = g.row } } };
            if (c.ghostty_terminal_grid_ref(g.term, point, &ref) != c.GHOSTTY_SUCCESS) return null;
            var cell: c.GhosttyCell = undefined;
            // A wide glyph owns the cell immediately before its spacer tail.
            if (c.ghostty_grid_ref_cell(&ref, &cell) != c.GHOSTTY_SUCCESS or
                c.ghostty_cell_get(cell, c.GHOSTTY_CELL_DATA_WIDE, &wide) != c.GHOSTTY_SUCCESS) return null;
            if (wide == c.GHOSTTY_CELL_WIDE_SPACER_TAIL and col > 0) {
                col -= 1;
                continue;
            }
            if (wide != c.GHOSTTY_CELL_WIDE_NARROW and wide != c.GHOSTTY_CELL_WIDE_WIDE) return null;
            break;
        }
        var count: usize = 0;
        if (c.ghostty_grid_ref_graphemes(&ref, points, points.len, &count) != c.GHOSTTY_SUCCESS or count == 0) return null;
        var style: c.GhosttyStyle = undefined;
        const visible = c.ghostty_grid_ref_style(&ref, &style) == c.GHOSTTY_SUCCESS and style.flags & c.GHOSTTY_STYLE_FLAG_INVISIBLE == 0;
        return .{ .col = col, .span = if (wide == c.GHOSTTY_CELL_WIDE_WIDE) 2 else 1, .count = count, .visible = visible };
    }
};

/// ghostty_unicode_grapheme_width measures a cluster from scratch. After a mode
/// switch the *stored* span need not agree with that measurement. Apply only
/// the new, already-segmented continuation to the stored span.
fn continuedSpan(stored: u8, last_stored: u32, continuation: []const u32) u8 {
    var span = stored;
    var prev = last_stored;
    for (continuation) |cp| {
        if (cp == 0xfe0e or cp == 0xfe0f) {
            // A valid VS base responds to the selector opposite its natural
            // width. An invalid selector is ignored and does not replace prev.
            const natural = c.ghostty_unicode_codepoint_width(prev);
            const probe = [2]u32{ prev, if (natural == 2) 0xfe0e else 0xfe0f };
            var selected: u8 = 0;
            _ = c.ghostty_unicode_grapheme_width(&probe, probe.len, &selected);
            if (selected == natural) continue;
            span = if (cp == 0xfe0e) 1 else 2;
        } else if (span == 1) {
            // U+0600 is a one-cell Prepend: GB9b joins it to cp. The
            // resulting width distinguishes a widening continuation from a
            // mark that preserves width, without a second Unicode table.
            const probe = [2]u32{ 0x0600, cp };
            _ = c.ghostty_unicode_grapheme_width(&probe, probe.len, &span);
        }
        prev = cp;
    }
    return span;
}

/// The cells of `text` from the cursor at column `cursor_x` on a grid `cols` wide, measured
/// with the terminal's own width table. With `graphemes` (mode 2027) a cluster such as an
/// emoji with a skin tone takes one cell run; without it every code point does, as the
/// terminal prints it then. A zero-width code point joins the cell before it. A character
/// that would cross the right edge is not placed, nor is anything after it: the composition
/// shows where it starts, and the remote wraps the text once it is committed.
pub fn layoutPreedit(text: []const u8, cursor_x: u16, cols: u16, graphemes: bool, grid: ?*PreeditGrid, out: []PreeditCell) []PreeditCell {
    if (text.len == 0 or text.len > preedit_cap) return out[0..0];
    var storage: [grid_cell_points + preedit_cap]u32 = undefined;
    // Ghostty checks the previous grid cell only in mode 2027 and only for
    // non-Latin-1 input. The complete prefix matters (e.g. RI parity).
    var it = (std.unicode.Utf8View.init(text) catch return out[0..0]).iterator();
    const prev = if (grid != null and graphemes and it.peekCodepoint().? > 255)
        grid.?.previous(cols, storage[0..grid_cell_points])
    else
        null;
    const prefix_len = if (prev) |p| p.count else 0;
    const cps = storage[prefix_len..];
    var ends: [preedit_cap]u16 = undefined;
    var count: usize = 0;
    // All byte offsets below are relative to the composition, not the prefix.
    while (it.nextCodepoint()) |cp| {
        cps[count] = cp;
        ends[count] = @intCast(it.i);
        count += 1;
    }
    var n: usize = 0;
    var col: u32 = cursor_x;
    var i: usize = 0;
    var start_byte: usize = 0;
    if (prev) |p| {
        // A legacy cell can even contain a break under the current rules.
        // Only its final cluster determines whether the new text joins it.
        var take: usize = 0;
        while (take < prefix_len) {
            take += c.ghostty_unicode_grapheme_width(storage[take..].ptr, prefix_len + count - take, null);
        }
        if (take > prefix_len) {
            i = take - prefix_len;
            const width = continuedSpan(p.span, storage[prefix_len - 1], cps[0..i]);
            start_byte = ends[i - 1];
            col = @as(u32, p.col) + width;
            if (col > cols) return out[0..0];
            // Concealed code points affect placement but never reach the atlas.
            if (p.visible) {
                if (out.len == 0) return out[0..0];
                const joined = &grid.?.joined;
                var len: usize = 0;
                for (storage[0..prefix_len]) |cp| {
                    len += std.unicode.utf8Encode(@intCast(cp), joined[len..]) catch return out[0..0];
                }
                @memcpy(joined[len..][0..start_byte], text[0..start_byte]);
                out[0] = .{ .utf8 = joined[0 .. len + start_byte], .col = p.col, .span = width, .base_span = p.span };
                n = 1;
            }
        }
    }
    while (i < count) {
        var width: u8 = 0;
        const take: usize = if (graphemes)
            c.ghostty_unicode_grapheme_width(cps[i..count].ptr, count - i, &width)
        else blk: {
            width = c.ghostty_unicode_codepoint_width(cps[i]);
            break :blk 1;
        };
        const end_byte = ends[i + take - 1];
        i += take;
        if (width == 0) {
            // In mode 2027 an unattached zero-width cluster is ignored. In
            // legacy mode zero-width code points append to the preceding run.
            if (!graphemes and n > 0) out[n - 1].utf8 = text[out[n - 1].utf8.ptr - text.ptr .. end_byte];
            start_byte = end_byte;
            continue;
        }
        if (n == out.len or col + width > cols) break;
        out[n] = .{ .utf8 = text[start_byte..end_byte], .col = @intCast(col), .span = width };
        n += 1;
        col += width;
        start_byte = end_byte;
    }
    return out[0..n];
}

pub const Pane = struct {
    gpa: std.mem.Allocator,
    glyphs: GlyphSource,
    lock: Lock = .{},
    term: c.GhosttyTerminal,
    search: c.GhosttySearch = null,
    search_hit: ?SearchHit = null,
    /// Matches on the visible viewport rows, in screen coordinates, owned by `gpa` (#911).
    search_hits: std.ArrayList(SearchHit) = .empty,
    /// Bounded search engine for case-sensitive, regex, and whole-word options (#928).
    opt_search: SearchOptions.OptionsSearch = .{},
    /// Monotonic timestamp (ns) of the last search feed/sync (`syncSearchLocked`, #911).
    search_sync_ns: i128 = 0,
    /// True when a write was throttled out of `syncSearchLocked` and awaits the next sync/find (#911).
    search_sync_pending: bool = false,
    /// Keyboard copy mode is open on this pane (`copyModeKey` 0 until Escape): a find moves its cursor.
    copy_mode: bool = false,
    /// The cursor's column before a whole-line extension put it at a row's edge; the next copy-mode move starts there.
    copy_line_x: ?u16 = null,
    /// Ghostty's state for a mouse's or a trackpad's selection (`pointerSelect`): the press's
    /// cell, tracked while the view scrolls, and the unit it selects by. Made at the first press.
    gesture: c.GhosttySelectionGesture = null,
    /// The pointer now down made or extended the selection: its release is no click.
    pointer_selected: bool = false,
    /// The current selection came from a line gesture (a triple click): copying it trims the
    /// trailing spaces a program wrote, which libghostty-vt 1.1.0's line selection keeps (#891).
    /// It lasts while the selection's back end stays where the gesture put it (moving the front
    /// end, by its handle or by a Shift drag, keeps it) and ends when the back end moves.
    line_selected: bool = false,
    /// The pointer now down went down with Shift on a selection: its drag moves that selection's end.
    pointer_extends: bool = false,
    /// The link a finger is on, underlined while it is down (screen coordinates).
    link_mark: ?SearchHit = null,
    search_gen: u64 = 0,
    encoder: c.GhosttyKeyEncoder = null,
    key_event: c.GhosttyKeyEvent = null,
    gen: std.atomic.Value(u64) = .init(1),
    /// The frames the pane's surfaces have taken, each a swap of a frame that drew something
    /// new (`Renderer.present`). The same number twice is the same picture on the surface: the
    /// app keeps a still of a preview until it changes (`ui/PaneStill.kt`).
    swaps: std.atomic.Value(u64) = .init(0),

    /// The cursor shape a program that asks for none gets (Appearance › Cursor style), and
    /// whether it is kept when a program asks for another (Force style, #652).
    cursor_style: c.GhosttyCursorStyle = c.GHOSTTY_CURSOR_STYLE_BLOCK,
    cursor_force: bool = false,
    /// The cursor's thickness, corners and gliding besides its shape (Appearance › Cursor, #906).
    cursor_look: CursorLook = .{},

    /// Keep the latest Rex theme even while the local palette is active. A new
    /// snapshot needs both to reapply the defaults to the replacement terminal. A theme
    /// message that says the colors this client asked the server for is not kept (#1158).
    theme_fg: ?[3]u8 = null,
    theme_bg: ?[3]u8 = null,
    theme_cursor: ?[3]u8 = null,
    palette: [256]c.GhosttyColorRgb = undefined,
    palette_set: bool = false,
    terminal_palette: ?TerminalPalette = null,
    /// The scheme of that theme and its palette changes as Rex announced them (the first
    /// `theme_changes_len`): what clearing the local palette sends back (#1158). `palette`
    /// holds the changes over the defaults instead.
    theme_scheme: ?Scheme = null,
    theme_changes: [256]PaletteChange = undefined,
    theme_changes_len: usize = 0,
    /// The palettes this client asked the server for since it last sent Rex's theme back for
    /// the block, the oldest first and at most `sent_themes_max` (#1158). A `theme` message that
    /// says one of them, the local palette or a look of `device_looks` is a palette of this
    /// device's on the block: no Rex theme.
    theme_sent: [sent_themes_max]SentTheme = undefined,
    theme_sent_len: usize = 0,
    /// The look of each appearance's slot, Light then Dark, as the app holds them (setting
    /// `terminalLooks`, #1158): a palette this device may have asked the server for a
    /// block before its pane, or its process, existed. Null where a slot holds Server colors.
    device_looks: [2]?TerminalPalette = .{ null, null },
    /// The block shows a palette of this device's, which the server keeps until Rex's theme is
    /// sent back for it (#1158): from a palette sent, or one of this device's said back on the
    /// stream, until the server ran the request that sent Rex's back. While it is true and no
    /// palette is applied, Rex's theme is sent back.
    theme_ours: bool = false,
    /// The block's stream said its first `resize` since the pane's last snapshot (#1158). Rex
    /// announces the theme it had for the block right after it, unless every color is built
    /// in: only from then on is it known what clearing the local palette sends back.
    stream_open: bool = false,

    /// Server cell size in px from Rex `resize` (0 when unknown).
    server_cell_w: u32 = 0,
    server_cell_h: u32 = 0,

    // View state (protected by `lock`).
    font_px: f32 = 28,
    /// Cell height in em of the font size: the terminal font's line at the size whose 'M'
    /// fills a cell 0.6 em wide (setting `fontLineHeight`).
    line_height: f32 = 1.2,
    scale: f32 = 1,
    /// Empty margin in px around the terminal grid at the scroll origin.
    pad: f32 = 0,
    /// Horizontal view offset in px into content wider than the surface.
    pan_x: f32 = 0,
    /// Vertical view offset in px into a grid taller than the surface.
    pan_y: f32 = 0,
    /// A READY screen can still have a desktop's taller grid. Frame its cursor once
    /// when the phone surface has a height, without reflowing the server's lines.
    reveal_ready_cursor: bool = false,
    /// Px the viewport is drawn below its row (positive: the bottom of an older row shows
    /// above it). Half a row at most, either way.
    scroll_off: f32 = 0,
    /// Of a drag, the px that are not a wheel event or cursor keys yet. A program that takes
    /// the mouse, and the alternate screen, scroll in whole rows: nothing of it is shown.
    wheel_rem: f32 = 0,
    /// Where a pointer's scroll over the history last left the offset. The settle takes the
    /// picture back to its rows, not this: the pointer's next scroll goes on from here, however
    /// late it comes (#554). Null once anything else has moved the pane.
    pointer_off: ?f32 = null,
    /// When the last pan was, so the offset knows when to rest (`scroll_off`).
    scroll_last_pan_ns: i128 = 0,
    /// The offset the settle began from, and when it began (0: it is not settling).
    scroll_settle_from: f32 = 0,
    scroll_settle_start_ns: i128 = 0,
    /// Frames drawn for the offset's sake since the last pan.
    scroll_wakes: u16 = 0,
    /// The viewport shows history above the live screen, as `noteScrollLocked` last found it.
    scrolled_back: bool = false,
    /// Who hears each change of `scrolled_back`; null while the pane has no surface.
    scroll_watch: ?ScrollWatch = null,
    surface_w: u32 = 0,
    surface_h: u32 = 0,
    /// Set whenever the render thread should draw a new frame.
    wake: bool = true,
    /// The next frame goes to the window even when it draws what the window shows already:
    /// an attach in place may come with a window that waits for a buffer. Other frames that
    /// draw the same are not drawn again (`Renderer.drawsShown`).
    present_due: bool = true,
    /// Ends the names of this pane's threads (`Trace.blockTag` of its block); empty until set.
    thread_tag: [4]u8 = @splat(0),
    thread_tag_len: u8 = 0,
    /// Setting `textContrast`: the render thread draws text too close to its background in
    /// contrast in a colour that reads (`Contrast.text`). On, as the app's switch is by default.
    text_contrast: bool = true,
    /// Setting `boldBright` (#908): which themes draw bold text in their bright palette. Off, as
    /// every version before it drew bold, by weight alone.
    bold_bright: BoldBright = .off,
    /// Setting `searchColors` (#911): colours for search match highlights and the active match.
    search_colors: SearchColors = .{},
    /// Render thread must rebuild every row (terminal replaced by a snapshot).
    force_full: bool = true,
    /// Render thread must drop every cached glyph (the glyph source draws another font).
    glyphs_stale: bool = false,
    /// A pinch is still changing `scale`: the render thread keeps the glyphs it has and
    /// stretches them to the cells, and draws them again once the scale settles (#334).
    scale_live: bool = false,
    quit: bool = false,
    window: ?*anyopaque = null,
    /// Drawing to `window` does not work (EGL setup or a buffer swap failed) and the
    /// render thread has ended. The next attach, of this window too, starts a new one.
    render_failed: bool = false,
    /// Frames the render thread still draws on its own (see `frames_after_resize`).
    settle_frames: u8 = 0,
    /// When the render thread draws a frame it asked for itself (`monoNow`), with
    /// nothing else to draw; 0 for none. It asks while its buffers go out scaled (#117).
    frame_due_ns: i128 = 0,
    thread: ?std.Thread = null,
    /// What `thread` shares with the pane; set with it.
    render_link: ?*RenderLink = null,
    /// What the soft keyboard is still composing for this pane (UTF-8). It is drawn at the
    /// cursor and never sent: the keyboard commits it, and the remote echoes that.
    preedit_buf: [preedit_cap]u8 = undefined,
    preedit_len: usize = 0,
    preedit_clipped: bool = false,
    /// Permission applies only to the buffer revision that was checked by the core.
    preedit_visible: bool = false,
    /// The images the last frame drew, in the order it drew them (`Renderer.placeImages`): what a
    /// tap hits (`imageAt`). Under `lock`.
    image_hits: std.ArrayListUnmanaged(Images.Hit) = .empty,
    /// Where a placement the storage gives no place of its own last showed, by image and placement,
    /// so the pane's list can place it (`Images.list`). Under `lock`.
    image_anchors: std.AutoHashMapUnmanaged(Images.AnchorKey, Images.Anchor) = .empty,
    /// The order such placements first showed in; counts up only.
    image_anchor_seq: u64 = 0,
    /// Counts the frames whose images were placed (`settleImageAnchorsLocked`).
    image_frame: u64 = 0,

    pub fn create(gpa: std.mem.Allocator, glyphs: GlyphSource) !*Pane {
        const self = try gpa.create(Pane);
        errdefer gpa.destroy(self);
        var term: c.GhosttyTerminal = null;
        if (c.ghostty_terminal_new(null, &term, 80, 24) != c.GHOSTTY_SUCCESS) return error.OutOfMemory;
        // The storage limit is set before anything is written, and on the restored terminal too
        // below: a snapshot carries pictures, and the decoder applies its own limit.
        _ = c.ghostty_terminal_set(term, c.GHOSTTY_TERMINAL_OPT_KITTY_IMAGE_STORAGE_LIMIT, &image_storage_limit);
        self.* = .{ .gpa = gpa, .glyphs = glyphs, .term = term };
        errdefer self.freeHandles();
        if (c.ghostty_key_encoder_new(null, &self.encoder) != c.GHOSTTY_SUCCESS) return error.OutOfMemory;
        if (c.ghostty_key_event_new(null, &self.key_event) != c.GHOSTTY_SUCCESS) return error.OutOfMemory;
        return self;
    }

    fn freeHandles(self: *Pane) void {
        self.image_hits.deinit(self.gpa);
        self.image_anchors.deinit(self.gpa);
        c.ghostty_search_free(self.search);
        self.opt_search.deinit(self.gpa);
        self.search_hits.deinit(self.gpa);
        self.search_hits = .empty;
        if (self.key_event != null) c.ghostty_key_event_free(self.key_event);
        if (self.encoder != null) c.ghostty_key_encoder_free(self.encoder);
        // Its tracked press cell belongs to the terminal: it goes first.
        c.ghostty_selection_gesture_free(self.gesture, self.term);
        c.ghostty_terminal_free(self.term);
    }

    pub fn destroy(self: *Pane) void {
        self.detachSurface();
        self.freeHandles();
        self.gpa.destroy(self);
    }

    fn bump(self: *Pane) void {
        // Keep any active search and its viewport hits across terminal writes, resizes and theme
        // changes (#911); `find` re-feeds when `search_gen != generation()`, while snapshot
        // restore explicitly tears down the old terminal's search in `decodeSnapshot`.
        _ = self.gen.fetchAdd(1, .release);
        self.wake = true;
        self.lock.signal();
    }

    // ---------------------------------------------------------------- stream

    /// A new HELLO abandons any cursor reveal pending for the previous stream, and starts the
    /// block's theme over: the new stream says again what Rex had for it (#1158).
    pub fn beginSnapshot(self: *Pane) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.reveal_ready_cursor = false;
        self.stream_open = false;
    }

    /// READY contains the renderable screen; history follows on the same stream. While the
    /// viewport shows history the pane keeps the terminal it has: the lines being read are not
    /// in this one, and `restoreSnapshot` finds them again once the history is in.
    pub fn restoreScreen(self: *Pane, bytes: []const u8) !void {
        Trace.begin("Pane.restoreScreen");
        defer Trace.end();
        _ = try self.decodeSnapshot(bytes, .screen);
    }

    /// Feed bytes that start with a Ghostty snapshot. Returns how many bytes the
    /// snapshot used, or error.NeedMoreData until the whole snapshot has arrived.
    /// Replaces any existing terminal state (a restarted data stream sends a new snapshot).
    /// A viewport that shows history shows the same lines in the new terminal, or its oldest
    /// ones when the lines are gone.
    pub fn restoreSnapshot(self: *Pane, bytes: []const u8) !usize {
        Trace.begin("Pane.restoreSnapshot");
        defer Trace.end();
        return self.decodeSnapshot(bytes, .full);
    }

    fn decodeSnapshot(self: *Pane, bytes: []const u8, part: enum { screen, full }) !usize {
        var term: c.GhosttyTerminal = null;
        var used: usize = 0;
        {
            var dec: c.GhosttySnapshotDecoder = null;
            if (c.ghostty_snapshot_decoder_new_buf(null, &dec, bytes.ptr, bytes.len) != c.GHOSTTY_SUCCESS)
                return error.OutOfMemory;
            _ = c.ghostty_snapshot_decoder_set(dec, c.GHOSTTY_SNAPSHOT_DECODER_OPT_KITTY_IMAGE_STORAGE_LIMIT, &image_storage_limit);
            // A READY terminal must outlive its decoder. End that borrow before
            // publishing the terminal to the pane.
            defer c.ghostty_snapshot_decoder_free(dec);
            const r = switch (part) {
                .screen => c.ghostty_snapshot_decoder_ready(dec, &term),
                .full => c.ghostty_snapshot_decoder_decode(dec, &term),
            };
            switch (r) {
                c.GHOSTTY_SUCCESS => {},
                // Truncated input reports INVALID_VALUE (buffer ended before a marker).
                c.GHOSTTY_INVALID_VALUE => return error.NeedMoreData,
                c.GHOSTTY_OUT_OF_MEMORY => return error.OutOfMemory,
                else => return error.InvalidSnapshot,
            }
            if (part == .full and c.ghostty_snapshot_decoder_get(dec, c.GHOSTTY_SNAPSHOT_DECODER_DATA_SOURCE_OFFSET, &used) != c.GHOSTTY_SUCCESS) {
                c.ghostty_terminal_free(term);
                return error.InvalidSnapshot;
            }
        }

        errdefer c.ghostty_terminal_free(term);
        // The new rows are hashed before the lock is taken: a long history takes a while.
        const new_bar = scrollbarOf(term);
        const find_place = part == .full and new_bar.total > new_bar.len and self.showsHistory();
        const new_rows = try self.gpa.alloc(u64, if (find_place) @intCast(new_bar.total) else 0);
        defer self.gpa.free(new_rows);
        if (find_place) try hashRows(term, 0, new_rows);

        self.lock.lock();
        defer self.lock.unlock();
        if (part == .screen and inHistory(scrollbarOf(self.term))) {
            c.ghostty_terminal_free(term);
            return used;
        }
        const place = if (find_place) try self.placeInLocked(term, new_rows) else null;
        self.closeSearchLocked();
        self.force_full = true;
        self.scroll_off = 0;
        self.pointer_off = null;
        self.wheel_rem = 0;
        // A pointer's press cell was the old terminal's: its gesture starts again.
        c.ghostty_selection_gesture_reset(self.gesture, self.term);
        self.pointer_selected = false;
        self.pointer_extends = false;
        c.ghostty_terminal_free(self.term);
        // The images and their places were the old terminal's.
        self.image_hits.clearRetainingCapacity();
        self.image_anchors.clearRetainingCapacity();
        self.term = term;
        if (place) |row| _ = c.ghostty_terminal_scroll_viewport(self.term, .{
            .tag = c.GHOSTTY_TERMINAL_SCROLL_VIEWPORT_ROW,
            .value = .{ .row = row },
        });
        self.noteScrollLocked(scrollbarOf(self.term));
        self.applyCursorStyleLocked();
        // FINISH neither cancels an unseen READY nor re-arms a reveal after a pan.
        if (part == .screen) self.reveal_ready_cursor = true;
        self.drawRecordLocked();
        self.applyThemeLocked(self.themeDefaults());
        self.bump();
        return used;
    }

    /// Rows compared each way from the viewport's first one to find it in a new terminal.
    const place_rows = 128;

    fn scrollbarOf(term: c.GhosttyTerminal) c.GhosttyTerminalScrollbar {
        var bar: c.GhosttyTerminalScrollbar = .{};
        _ = c.ghostty_terminal_get(term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar);
        return bar;
    }

    /// Whether the viewport starts above the live screen. Never on the alternate screen or in
    /// a terminal without history.
    fn inHistory(bar: c.GhosttyTerminalScrollbar) bool {
        return bar.offset + bar.len < bar.total;
    }

    fn showsHistory(self: *Pane) bool {
        self.lock.lock();
        defer self.lock.unlock();
        return inHistory(scrollbarOf(self.term));
    }

    /// Who hears that the viewport left the live screen for the history, and that it is back.
    pub const ScrollWatch = struct {
        ctx: *anyopaque,
        /// Names the pane to the watcher. Borrowed until `detachSurface`.
        block: []const u8,
        /// Runs with the pane's lock held, on whichever thread moved the viewport: it calls no pane.
        tell: *const fn (ctx: *anyopaque, block: []const u8, back: bool) void,
    };

    /// `watch` hears each change until the pane's surface goes, and at once that the viewport
    /// shows history when it does now.
    pub fn watchScroll(self: *Pane, watch: ScrollWatch) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.scroll_watch = watch;
        if (self.scrolled_back) watch.tell(watch.ctx, watch.block, true);
    }

    /// Called with the lock held after anything that may have moved the viewport, or the live
    /// screen under it. `bar` is the terminal's scrollbar now.
    fn noteScrollLocked(self: *Pane, bar: c.GhosttyTerminalScrollbar) void {
        const back = inHistory(bar);
        if (back == self.scrolled_back) return;
        self.scrolled_back = back;
        if (self.scroll_watch) |w| w.tell(w.ctx, w.block, back);
    }

    /// The row of `term`, whose rows hash to `new_rows`, that the viewport's first row is:
    /// 0 when it is gone, null when the viewport follows the live screen. The pane's terminal
    /// is about to be replaced: it takes the size of `term` here, so that both divide their
    /// lines into the same rows. Caller holds the lock.
    fn placeInLocked(self: *Pane, term: c.GhosttyTerminal, new_rows: []const u64) !?usize {
        const cols = termU16Of(term, c.GHOSTTY_TERMINAL_DATA_COLS);
        const rows = termU16Of(term, c.GHOSTTY_TERMINAL_DATA_ROWS);
        if (cols != self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS) or rows != self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS))
            _ = c.ghostty_terminal_resize(self.term, cols, rows, @max(self.server_cell_w, 1), @max(self.server_cell_h, 1));
        const bar = scrollbarOf(self.term);
        if (!inHistory(bar)) return null;
        const top: usize = @intCast(bar.offset);
        const first = top -| place_rows;
        // Only the history: a program may have changed the rows of the live screen since.
        const end: usize = @min(top + place_rows, @as(usize, @intCast(bar.total - bar.len)));
        var buf: [2 * place_rows]u64 = undefined;
        const old_rows = buf[0 .. end - first];
        // The old terminal has the new size by now: without its rows the snapshot still goes in.
        hashRows(self.term, first, old_rows) catch return null;
        return findRow(old_rows, top - first, new_rows, top) orelse 0;
    }

    /// Hashes the text of the `out.len` rows of `term` from row `first` on, without the blanks
    /// at a row's end.
    fn hashRows(term: c.GhosttyTerminal, first: usize, out: []u64) !void {
        // The text ends at the last row that has any.
        @memset(out, std.hash.Wyhash.hash(0, ""));
        const screen = c.GHOSTTY_POINT_TAG_SCREEN;
        const last_col = termU16Of(term, c.GHOSTTY_TERMINAL_DATA_COLS) - 1;
        const sel: c.GhosttySelection = .{
            .start = gridRefOf(term, screen, .{ .x = 0, .y = @intCast(first) }) orelse return error.FormatFailed,
            .end = gridRefOf(term, screen, .{ .x = last_col, .y = @intCast(first + out.len - 1) }) orelse return error.FormatFailed,
            .rectangle = false,
        };
        // A new formatter writes plain text, a line for each row, trailing blanks trimmed.
        var f: c.GhosttyFormatter = null;
        if (c.ghostty_formatter_terminal_new(null, &f, term) != c.GHOSTTY_SUCCESS) return error.OutOfMemory;
        defer c.ghostty_formatter_free(f);
        if (c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_SELECTION, &sel) != c.GHOSTTY_SUCCESS) return error.FormatFailed;
        var text: [*c]u8 = null;
        var len: usize = 0;
        if (c.ghostty_formatter_format_alloc(f, null, &text, &len) != c.GHOSTTY_SUCCESS) return error.OutOfMemory;
        defer c.ghostty_free(null, text, len);
        if (len == 0) return;
        var lines = std.mem.splitScalar(u8, text[0..len], '\n');
        for (out) |*hash| hash.* = std.hash.Wyhash.hash(0, lines.next() orelse break);
    }

    /// The index in `new` of row `at` of `old`, told by the rows around it: a line alone may be
    /// there many times. Rows may be missing from the start of either and follow the end of
    /// `new`, so in the right place every row both have is equal. That place comes first, then
    /// the one with the most equal rows in a run, then the one nearest to `near`. A run of less
    /// than half the rows both have is another line with the same text.
    fn findRow(old: []const u64, at: usize, new: []const u64, near: usize) ?usize {
        var found: ?usize = null;
        var best: struct { whole: bool, run: usize, off: usize } = undefined;
        for (new, 0..) |hash, n| {
            if (hash != old[at]) continue;
            const above = @min(at, n);
            var up: usize = 0;
            while (up < above and old[at - 1 - up] == new[n - 1 - up]) up += 1;
            const below = @min(old.len - at, new.len - n);
            var down: usize = 1;
            while (down < below and old[at + down] == new[n + down]) down += 1;
            const run = up + down;
            if (run * 2 < above + below) continue;
            const whole = run == above + below;
            const off = if (n > near) n - near else near - n;
            const better = if (found == null)
                true
            else if (whole != best.whole)
                whole
            else if (run != best.run)
                run > best.run
            else
                off < best.off;
            if (!better) continue;
            found = n;
            best = .{ .whole = whole, .run = run, .off = off };
        }
        return found;
    }

    pub fn write(self: *Pane, bytes: []const u8) void {
        if (bytes.len == 0) return;
        self.lock.lock();
        defer self.lock.unlock();
        const screen = self.activeScreenLocked();
        c.ghostty_terminal_vt_write(self.term, bytes.ptr, bytes.len);
        const screen_changed = self.activeScreenLocked() != screen;
        // Also where the viewport was on the live screen: one left at the oldest row of a history
        // that was cleared stays on that row as new output moves the live screen on.
        self.noteScrollLocked(scrollbarOf(self.term));
        // Ghostty applies a default cursor shape to the active screen only, and a screen that
        // becomes active (`CSI ?1049 h`/`l`) keeps the shape it had. One write may switch the
        // screen and back, so apply it after every write: a shape the program chose stays,
        // because Ghostty applies the default only while the cursor follows it.
        self.applyCursorStyleLocked();
        self.bump();
        // Refresh a live search immediately when the write ends on the other screen, else throttled
        // to at most every `search_sync_interval_ns` so eviction or in-place overwrites do not paint
        // stale cells. A write that switches the screen and back counts as an overwrite.
        if (self.opt_search.active) {
            self.syncOptSearchOnWriteLocked(screen_changed);
        } else {
            self.syncSearchLocked(screen_changed);
        }
    }

    fn activeScreenLocked(self: *const Pane) c.GhosttyTerminalScreen {
        var screen: c.GhosttyTerminalScreen = c.GHOSTTY_TERMINAL_SCREEN_PRIMARY;
        _ = c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &screen);
        return screen;
    }

    /// Name this pane's threads (the render thread, the core's data stream) after `tag`.
    /// Set before they start: they read it once, as they name themselves.
    pub fn setThreadTag(self: *Pane, tag: []const u8) void {
        const n = @min(tag.len, self.thread_tag.len);
        @memcpy(self.thread_tag[0..n], tag[0..n]);
        self.thread_tag_len = @intCast(n);
    }

    pub fn threadTag(self: *const Pane) []const u8 {
        return self.thread_tag[0..self.thread_tag_len];
    }

    /// Server terminal size from Rex `resize`. The first after a snapshot says the stream is
    /// past it: the theme Rex had for the block came with it, or every color is built in (#1158).
    pub fn resize(self: *Pane, cols: u16, rows: u16, cell_w_px: u32, cell_h_px: u32) void {
        if (cols == 0 or rows == 0) return;
        self.lock.lock();
        defer self.lock.unlock();
        self.stream_open = true;
        self.server_cell_w = cell_w_px;
        self.server_cell_h = cell_h_px;
        _ = c.ghostty_terminal_resize(self.term, cols, rows, @max(cell_w_px, 1), @max(cell_h_px, 1));
        self.noteScrollLocked(scrollbarOf(self.term));
        self.pointer_off = null; // the lines are divided anew: the rows are others now
        self.bump();
        // Reflow changes hit coordinates immediately: refresh both `search_hits` and `search_hit`.
        if (self.opt_search.active) {
            self.syncOptSearchOnResizeLocked();
        } else {
            self.syncSearchLocked(true);
        }
    }

    /// The block's stream said its first `resize` since the pane's last snapshot (#1158): what
    /// Rex had for the block was announced by then, or every color is built in.
    pub fn streamOpen(self: *Pane) bool {
        self.lock.lock();
        defer self.lock.unlock();
        return self.stream_open;
    }

    /// The cursor shape a program that asks for none gets, and whether it stays when the
    /// program asks for another (`CSI n SP q`). It is Ghostty's default shape: a program's own
    /// shape stands until the program resets it (`CSI 0 SP q`), then the chosen one shows.
    pub fn setCursorStyle(self: *Pane, style: CursorStyle, force: bool) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.cursor_style = style.ghostty();
        self.cursor_force = force;
        self.applyCursorStyleLocked();
        self.wake = true;
        self.lock.signal();
    }

    /// How the cursor is drawn beyond its shape (#906): thickness, rounded corners and gliding.
    /// Takes the lock and wakes the pane, as `setCursorStyle` does, so the next frame draws it.
    pub fn setCursorLook(self: *Pane, look: CursorLook) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.cursor_look = look;
        self.wake = true;
        self.lock.signal();
    }

    fn applyCursorStyleLocked(self: *Pane) void {
        _ = c.ghostty_terminal_set(self.term, c.GHOSTTY_TERMINAL_OPT_DEFAULT_CURSOR_STYLE, &self.cursor_style);
    }

    /// Called with the lock held: the shape the cursor is drawn in when the terminal asks for
    /// `asked`. With Force style the chosen shape; else the terminal's, which is the program's
    /// own shape or, when it asked for none, the chosen one.
    pub fn shownCursorStyle(self: *const Pane, asked: c.GhosttyCursorStyle) c.GhosttyCursorStyle {
        return if (self.cursor_force) self.cursor_style else asked;
    }

    /// The stream's `theme` message: the terminal's default colors as the server has them.
    /// The pane draws with them while no local palette is set, and clearing the palette sends
    /// them back (#1158). The palette slice is valid only during this call.
    pub fn setTheme(self: *Pane, theme: Theme) void {
        self.lock.lock();
        defer self.lock.unlock();
        // The block shows a palette of this device's: one this client asked the server for, or
        // a look it holds. The block shows it, so the pane draws with it. It says nothing about
        // what Rex had for the block, so it is not kept as its Rex theme (#1158).
        const own = self.isOwnThemeLocked(theme);
        if (own) self.theme_ours = true;
        if (!own) {
            // Another client's theme, or Rex's own: it is what goes back once the palette is
            // cleared. Whether the block shows a palette of this device's is not its business.
            self.theme_fg = theme.foreground;
            self.theme_bg = theme.background;
            self.theme_cursor = theme.cursor;
            self.theme_scheme = theme.scheme;
            const n = @min(theme.palette.len, self.theme_changes.len);
            @memcpy(self.theme_changes[0..n], theme.palette[0..n]);
            self.theme_changes_len = n;
        }
        c.ghostty_color_palette_default(&self.palette);
        for (theme.palette) |e| self.palette[e[0]] = rgb(e[1]);
        self.palette_set = theme.palette.len > 0;
        self.applyThemeLocked(.{ theme.foreground, theme.background, theme.cursor });
        self.bump();
    }

    /// Whether a `theme` message says a palette of this device's whole: the local palette, a
    /// look of either appearance's slot, or one this client asked the server for since it last
    /// sent Rex's theme back for the block (#1158). The server sends the last kind back to every
    /// client of the block. Called with the lock held.
    fn isOwnThemeLocked(self: *const Pane, theme: Theme) bool {
        if (self.terminal_palette) |local| if (SentTheme.of(local).saidBy(theme)) return true;
        for (self.device_looks) |look| if (look) |held| if (SentTheme.of(held).saidBy(theme)) return true;
        for (self.theme_sent[0..self.theme_sent_len]) |sent| if (sent.saidBy(theme)) return true;
        return false;
    }

    /// The look of each appearance's slot, Light then Dark (setting `terminalLooks`,
    /// #1158): what a `theme` message is read against as a palette of this device's.
    pub fn setDeviceLooks(self: *Pane, looks: [2]?TerminalPalette) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.device_looks = looks;
    }

    /// This client asked the server for the local palette (#1158): the server keeps it on the
    /// block from now on, and its echo on the stream is this client's own.
    pub fn noteThemeSent(self: *Pane, palette: TerminalPalette) void {
        self.lock.lock();
        defer self.lock.unlock();
        const sent = SentTheme.of(palette);
        self.theme_ours = true;
        // Asked for again, as after a reconnect: once watched for is enough.
        if (self.theme_sent_len > 0 and std.meta.eql(self.theme_sent[self.theme_sent_len - 1], sent)) return;
        // The oldest makes room: it is the one least likely to come back late.
        if (self.theme_sent_len == self.theme_sent.len) {
            std.mem.copyForwards(SentTheme, self.theme_sent[0 .. self.theme_sent.len - 1], self.theme_sent[1..]);
            self.theme_sent_len -= 1;
        }
        self.theme_sent[self.theme_sent_len] = sent;
        self.theme_sent_len += 1;
    }

    /// The server ran this client's request that sent Rex's theme back for the block (#1158): it
    /// stores nothing of this device's on it any more, and nothing sent before is watched for on
    /// its stream.
    pub fn noteThemeRestored(self: *Pane) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.theme_ours = false;
        self.theme_sent_len = 0;
    }

    /// The server stores a theme this client sent for the block (#1158).
    pub fn themeIsOurs(self: *Pane) bool {
        self.lock.lock();
        defer self.lock.unlock();
        return self.theme_ours;
    }

    /// What Rex announced for the block last (#1158), to send it back: its palette changes are
    /// copied into `changes`, as many as it holds.
    pub fn rexTheme(self: *Pane, changes: []PaletteChange) RexTheme {
        self.lock.lock();
        defer self.lock.unlock();
        const n = @min(changes.len, self.theme_changes_len);
        @memcpy(changes[0..n], self.theme_changes[0..n]);
        return .{
            .foreground = self.theme_fg,
            .background = self.theme_bg,
            .cursor = self.theme_cursor,
            .scheme = self.theme_scheme,
            .n = n,
        };
    }

    pub fn setTerminalPalette(self: *Pane, local: ?TerminalPalette) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (std.meta.eql(self.terminal_palette, local)) return;
        self.terminal_palette = local;
        self.drawRecordLocked();
        self.applyThemeLocked(self.themeDefaults());
        self.force_full = true;
        self.bump();
    }

    /// Replace the local preview and revoke its display permission under the same lock: no
    /// render frame may read a new syllable using the previous syllable's permission.
    /// Returns whether the input changed. The remote write never uses this bounded buffer.
    pub fn setPreedit(self: *Pane, text: []const u8) bool {
        var n = @min(text.len, preedit_cap);
        while (n > 0 and n < text.len and text[n] & 0xC0 == 0x80) n -= 1;
        self.lock.lock();
        defer self.lock.unlock();
        const same = std.mem.eql(u8, self.preedit_buf[0..self.preedit_len], text[0..n]);
        const clipped = text.len != n;
        if (same and !clipped and !self.preedit_clipped) return false;
        self.preedit_clipped = clipped;
        if (!same) @memcpy(self.preedit_buf[0..n], text[0..n]);
        self.preedit_len = n;
        self.preeditVisibilityLocked(false);
        return true;
    }

    /// Revoke a previous check on a link or process change. A nonempty buffer needs rechecking.
    pub fn hidePreedit(self: *Pane) bool {
        self.lock.lock();
        defer self.lock.unlock();
        self.preeditVisibilityLocked(false);
        return self.preedit_len != 0;
    }

    pub fn setPreeditVisible(self: *Pane, visible: bool) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.preeditVisibilityLocked(visible and self.preedit_len != 0);
    }

    fn preeditVisibilityLocked(self: *Pane, visible: bool) void {
        if (self.preedit_visible == visible) return;
        self.preedit_visible = visible;
        self.wake = true;
        self.lock.signal();
    }

    /// Only the checked composition may be drawn. Borrowed while the pane lock is held.
    pub fn preeditLocked(self: *const Pane) []const u8 {
        return if (self.preedit_visible) self.preedit_buf[0..self.preedit_len] else "";
    }

    /// `defaults`: foreground, background and cursor to draw with where no local palette is set.
    fn applyThemeLocked(self: *Pane, defaults: [3]?[3]u8) void {
        const opts = [3]c_int{ c.GHOSTTY_TERMINAL_OPT_COLOR_FOREGROUND, c.GHOSTTY_TERMINAL_OPT_COLOR_BACKGROUND, c.GHOSTTY_TERMINAL_OPT_COLOR_CURSOR };
        // Without a local palette the Rex theme's defaults, unset where the theme has none, as in
        // 2.48.0. Where a default is unset the renderer draws libghostty-vt's last pair as 2.48.0
        // did, and after a local palette is cleared the pair from before it (`Renderer.buildRows`).
        const vals: [3]?[3]u8 = if (self.terminal_palette) |*local|
            .{ local.foreground, local.background, local.cursor }
        else
            defaults;
        for (opts, vals) |o, v| {
            var col: c.GhosttyColorRgb = undefined;
            const p: ?*const anyopaque = if (v) |x| blk: {
                col = rgb(x);
                break :blk &col;
            } else null;
            _ = c.ghostty_terminal_set(self.term, @intCast(o), p);
        }
        if (self.terminal_palette) |*local| {
            // Change Ghostty's defaults in place. Program-set colours, scrollback,
            // active selection and the original per-pane Rex palette stay intact.
            var merged: [256]c.GhosttyColorRgb = undefined;
            if (self.palette_set) merged = self.palette else c.ghostty_color_palette_default(&merged);
            for (local.ansi, 0..) |color, i| merged[i] = rgb(color);
            _ = c.ghostty_terminal_set(self.term, c.GHOSTTY_TERMINAL_OPT_COLOR_PALETTE, &merged);
        } else {
            _ = c.ghostty_terminal_set(self.term, c.GHOSTTY_TERMINAL_OPT_COLOR_PALETTE, if (self.palette_set) @ptrCast(&self.palette) else null);
        }
    }

    /// What Rex announced for the block last (#1158): the defaults `applyThemeLocked` takes.
    /// Called with the lock held.
    fn themeDefaults(self: *const Pane) [3]?[3]u8 {
        return .{ self.theme_fg, self.theme_bg, self.theme_cursor };
    }

    /// The 256 colors over the defaults are what Rex announced for the block last again (#1158),
    /// not a palette of this device's the block showed since and the pane drew with. Called with
    /// the lock held.
    fn drawRecordLocked(self: *Pane) void {
        c.ghostty_color_palette_default(&self.palette);
        for (self.theme_changes[0..self.theme_changes_len]) |e| self.palette[e[0]] = rgb(e[1]);
        self.palette_set = self.theme_changes_len > 0;
    }

    /// OSC 0/2 title, or null. Copies into `buf`.
    pub fn title(self: *Pane, buf: []u8) ?[]const u8 {
        self.lock.lock();
        defer self.lock.unlock();
        var s: c.GhosttyString = .{};
        if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_TITLE, &s) != c.GHOSTTY_SUCCESS) return null;
        if (s.len == 0 or s.ptr == null) return null;
        const n = @min(s.len, buf.len);
        @memcpy(buf[0..n], s.ptr[0..n]);
        return buf[0..n];
    }

    /// Increments whenever title or screen content changed.
    pub fn generation(self: *const Pane) u64 {
        return self.gen.load(.acquire);
    }

    // ------------------------------------------------------------- rendering

    /// Make `window` the pane's surface. The window reference is consumed (`attachRefs`
    /// says how). The window the pane draws to already is kept as it is, with its render
    /// thread and EGL surface: only the size changes, so the next frame differs from the
    /// last one only where the size makes it differ.
    pub fn attachSurface(self: *Pane, window: *anyopaque, width_px: u32, height_px: u32) !void {
        return self.setSurface(window, width_px, height_px);
    }

    pub fn detachSurface(self: *Pane) void {
        // A pinch that is still under way ends here: its settled scale may never come (the
        // app left the screen with the fingers down), and the glyphs must not stay stretched.
        self.lock.lock();
        self.scale_live = false;
        if (self.scroll_watch) |w| if (self.scrolled_back) w.tell(w.ctx, w.block, false);
        self.scroll_watch = null;
        self.lock.unlock();
        self.setSurface(null, 0, 0) catch unreachable; // only starting a renderer fails
    }

    fn setSurface(self: *Pane, window: ?*anyopaque, width_px: u32, height_px: u32) !void {
        self.lock.lock();
        const current = self.window;
        const action = attachStep(current, !self.render_failed, window);
        if (action == .keep) {
            if (self.surface_w != width_px or self.surface_h != height_px) {
                self.surface_w = width_px;
                self.surface_h = height_px;
                self.settle_frames = frames_after_resize;
            }
            self.wake = true;
            self.present_due = true;
            self.lock.signal();
        }
        self.lock.unlock();
        var start: StartError!void = {};
        var given_up = false;
        switch (action) {
            .keep => {},
            .replace => {
                given_up = !self.stopRenderer();
                start = self.startRenderer(window.?, width_px, height_px);
            },
            .detach => given_up = !self.stopRenderer(),
        }
        // The only place the pane gives a reference up, and only after the old render thread
        // has ended: its EGL surface is on the window `current` refers to. A thread the pane
        // gave up keeps that reference (`Ref.thread`).
        const refs = attachRefs(action, if (start) |_| true else |_| false, given_up);
        if (refs.current == .released) if (current) |w| releaseWindow(w);
        if (refs.incoming == .released) if (window) |w| releaseWindow(w);
        return start;
    }

    const StartError = std.Thread.SpawnError || error{Unsupported};

    /// Start a render thread on `window`. The window's reference is not touched here.
    fn startRenderer(self: *Pane, window: *anyopaque, width_px: u32, height_px: u32) StartError!void {
        if (!is_android) return error.Unsupported;
        return self.startThread(window, width_px, height_px, Renderer.threadMain, .{});
    }

    /// Start `body` as the pane's render thread on `window`: it runs `body(pane, link, extra...)`,
    /// where `link` is the thread's `RenderLink`. `startRenderer` starts `Renderer.threadMain`; the
    /// host tests start a drawing of their own. The window's reference is not touched here.
    pub fn startThread(self: *Pane, window: *anyopaque, width_px: u32, height_px: u32, comptime body: anytype, extra: anytype) StartError!void {
        const link = try RenderLink.create(self.gpa, window, self.glyphs);
        self.lock.lock();
        self.window = window;
        self.surface_w = width_px;
        self.surface_h = height_px;
        self.quit = false;
        self.wake = true;
        self.lock.unlock();
        self.thread = std.Thread.spawn(.{}, body, .{ self, link } ++ extra) catch |e| {
            link.destroy();
            self.lock.lock();
            self.window = null;
            self.lock.unlock();
            return e;
        };
        self.render_link = link;
    }

    /// End the render thread, if there is one: one that ended by itself (`render_failed`)
    /// is joined all the same. One that does not end within `stop_wait_ns` (`burst_wait_ns`
    /// right after another give-up) is given up (#159): it is left to end by itself, if it ever
    /// does, and the pane forgets it. The pane draws to no window afterwards; the reference to
    /// the one it drew to is not touched here. False when the thread was given up.
    fn stopRenderer(self: *Pane) bool {
        var ended = true;
        if (self.thread) |t| {
            const link = self.render_link.?;
            // Read now: a thread given up may free its link at any time.
            const window = link.window;
            self.lock.lock();
            self.quit = true;
            self.lock.signal();
            self.lock.unlock();
            // After `quit`: a thread that stops drawing glyphs for this then finds `quit` in `run`.
            link.stop();
            const start = monoNow();
            if (link.waitEnd(stopBound(start))) {
                t.join();
                link.destroy();
            } else {
                t.detach();
                const now = monoNow();
                // The stops that follow soon wait briefly (`burst_wait_ns`).
                _ = give_up_until_ns.fetchMax(@intCast(now + stop_wait_ns), .monotonic);
                logGivenUp(self, window, now - start);
                ended = false;
            }
            self.thread = null;
            self.render_link = null;
        }
        self.lock.lock();
        self.window = null;
        self.render_failed = false;
        self.settle_frames = 0;
        self.frame_due_ns = 0;
        self.lock.unlock();
        return ended;
    }

    /// Local text scale (pinch). The size the terminal should have follows from it
    /// (`fitGrid`); asking the server for that size is the core's work. `live`: a pinch is
    /// still changing it, and a scale that is not live follows when it settles.
    pub fn setScale(self: *Pane, scale: f32, live: bool) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.scale_live = live;
        const old = self.scale;
        self.scale = std.math.clamp(scale, 0.25, 8);
        // Keep the same content under the left and top edges of the view.
        self.pan_x = self.pan_x * self.scale / old;
        self.pan_y = self.pan_y * self.scale / old;
        self.scroll_off = 0; // cells of another size: the offset is no fraction of a row
        self.pointer_off = null;
        self.clampPanLocked();
        self.wake = true;
        self.lock.signal();
    }

    /// Margin in px around the grid (keeps text clear of rounded pane corners).
    pub fn setPaddingPx(self: *Pane, px: f32) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.pad = std.math.clamp(px, 0, 256);
        self.scroll_off = 0;
        self.pointer_off = null;
        self.clampPanLocked();
        self.wake = true;
        self.lock.signal();
    }

    /// Base font size in px at scale 1 (from settings).
    pub fn setFontSizePx(self: *Pane, px: f32) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.font_px = @max(px, 4);
        self.scroll_off = 0;
        self.pointer_off = null;
        self.wake = true;
        self.lock.signal();
    }

    /// The glyph source now draws another font with this line height in em.
    pub fn setFont(self: *Pane, line_height: f32) void {
        // Before the renderer sees `glyphs_stale`: the atlas it empties then must not take back
        // a glyph of the old font from the cache.
        if (self.glyphs.cache) |cache| cache.invalidate();
        self.lock.lock();
        defer self.lock.unlock();
        self.line_height = std.math.clamp(line_height, 1, 2);
        self.glyphs_stale = true;
        self.clampPanLocked();
        self.wake = true;
        self.lock.signal();
    }

    /// Setting `textContrast`: whether text too close to its background in contrast is drawn
    /// in a colour that reads (`Contrast.text`). A change draws every row again.
    pub fn setTextContrast(self: *Pane, on: bool) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (self.text_contrast == on) return;
        self.text_contrast = on;
        self.force_full = true;
        self.wake = true;
        self.lock.signal();
    }

    /// Setting `boldBright` (#908): whether bold text is drawn in the theme's bright palette. A
    /// change draws every row again, as a row's colours depend on it.
    pub fn setBoldBright(self: *Pane, mode: BoldBright) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (self.bold_bright == mode) return;
        self.bold_bright = mode;
        self.force_full = true;
        self.wake = true;
        self.lock.signal();
    }

    /// Setting `searchColors` (#911): colours for search match highlights and the active match.
    /// A change draws every row again, as highlighted cells depend on it.
    pub fn setSearchColors(self: *Pane, colors: SearchColors) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (std.meta.eql(self.search_colors, colors)) return;
        self.search_colors = colors;
        self.force_full = true;
        self.wake = true;
        self.lock.signal();
    }

    pub const CellSize = struct { w: u32, h: u32 };

    /// Local cell size: font size × scale; width is the monospace advance (0.6 em),
    /// height `line_height`. Caller holds the lock.
    pub fn cellSizeLocked(self: *const Pane) CellSize {
        const px = self.font_px * self.scale;
        return .{
            .w = @max(1, @as(u32, @intFromFloat(@ceil(px * 0.6)))),
            .h = @max(1, @as(u32, @intFromFloat(@ceil(px * self.line_height)))),
        };
    }

    /// A grid that fits a surface, with the size of its cells in px.
    pub const Fit = struct { cols: u16, rows: u16, cell_w: u16, cell_h: u16 };

    /// Columns and rows of the local cell size (font size × scale) that fit a surface of
    /// `surface_w` × `surface_h` px less the padding on every side. Never less than 1 × 1.
    /// The size is the caller's, so that a surface the pane does not draw to can be
    /// measured too.
    pub fn fitGrid(self: *Pane, surface_w: u32, surface_h: u32) Fit {
        self.lock.lock();
        defer self.lock.unlock();
        const cs = self.cellSizeLocked();
        const max = std.math.maxInt(u16);
        return .{
            .cols = fitCount(surface_w, self.pad, cs.w),
            .rows = fitCount(surface_h, self.pad, cs.h),
            .cell_w = @intCast(@min(cs.w, max)),
            .cell_h = @intCast(@min(cs.h, max)),
        };
    }

    /// Cells of `cell` px that fit `surface` px less `pad` px at both ends; at least one.
    fn fitCount(surface: u32, pad: f32, cell: u32) u16 {
        const usable = @as(f32, @floatFromInt(surface)) - 2 * pad;
        if (usable < @as(f32, @floatFromInt(cell))) return 1;
        return @intFromFloat(@min(@floor(usable / @as(f32, @floatFromInt(cell))), std.math.maxInt(u16)));
    }

    pub const ScrollInput = struct {
        count: u16,
        event: union(enum) { wheel: struct { x: u16, y: u16, delta_y: i8 }, cursor: []const u8 },
    };

    fn modeEnabled(self: *Pane, number: u16) bool {
        var config = c.GhosttyTerminalModeConfig{ .mode = c.ghostty_mode_new(number, false), .value = false };
        return c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_MODE, &config) == c.GHOSTTY_SUCCESS and config.value;
    }

    /// What pans the pane: a finger on it (its drag, and the fling the drag lets go), or a
    /// pointer's scroll (a wheel, a trackpad the platform reports as one).
    pub const PanSource = enum { finger, pointer };

    /// Drag the view by (dx, dy) px, as a finger moving that far would: content follows
    /// the finger. A grid larger than the surface moves first; what is left of a vertical
    /// drag at the grid's edge scrolls history by the nearer whole row and moves the pane's
    /// place by the rest (`scroll_off`), or produces input for the active TUI, in whole rows.
    pub fn pan(self: *Pane, dx: f32, dy: f32, x: f32, y: f32) ?ScrollInput {
        return self.panFrom(.finger, dx, dy, x, y);
    }

    /// A pointer's scroll of `dy` px at (x, y): the pane pans as under a finger dragged that
    /// far, with one difference over the history. A finger lets go and the pane rests on the
    /// nearer row; a wheel is never let go, and the parts of a slow turn may each be under half
    /// a row and further apart than the settle waits. So what a pointer's scroll leaves off the
    /// row stays counted while the picture settles, and its next scroll goes on from there
    /// (`pointer_off`, #554). The picture settles as it did, but each part is drawn from the
    /// kept place, so it moves by what was kept and the part together, and a turn the other
    /// way first takes the kept part back.
    /// A pointer's scroll of `dy` px at (x, y), sideways of nothing.
    pub fn pointerScroll(self: *Pane, dy: f32, x: f32, y: f32) ?ScrollInput {
        return self.pointerScrollBy(0, dy, x, y);
    }

    /// A pointer's scroll at (x, y), sideways as well as up and down (#550): a tilt wheel, or
    /// a trackpad's swipe the platform reports as a mouse's. Both are as a finger's drag: `dy`
    /// as above, and `dx` the finger's way, so a drag to the left (a wheel turned right) shows
    /// later columns. The sideways part moves a grid wider than the surface and nothing else: no
    /// program is told, the history keeps its place, and what a vertical scroll kept off the row
    /// (`pointer_off`) is kept.
    pub fn pointerScrollBy(self: *Pane, dx: f32, dy: f32, x: f32, y: f32) ?ScrollInput {
        return self.panFrom(.pointer, dx, dy, x, y);
    }

    fn panFrom(self: *Pane, source: PanSource, dx: f32, dy: f32, x: f32, y: f32) ?ScrollInput {
        if (!std.math.isFinite(dx) or !std.math.isFinite(dy) or !std.math.isFinite(x) or !std.math.isFinite(y)) return null;
        self.lock.lock();
        defer self.lock.unlock();
        // Cursor framing is a layout change, not unconsumed finger motion.
        if (self.reveal_ready_cursor) self.clampPanLocked();
        self.pan_x -= dx;
        const wanted_y = self.pan_y - dy;
        self.pan_y = wanted_y;
        self.clampPanBoundsLocked();
        // The settle waits again from now, wherever the drag leaves the offset.
        self.scroll_last_pan_ns = monoNow();
        self.scroll_settle_start_ns = 0;
        self.scroll_wakes = 0;

        const ch: f32 = @floatFromInt(self.cellSizeLocked().h);
        const left = self.pan_y - wanted_y; // of the drag, what the grid's pan could not take
        const height = self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS);
        // Mouse reporting wins on either screen. DEC 1007 makes the alternate screen scroll
        // with cursor keys only when the PTY hasn't requested the mouse. Both take whole rows:
        // what is not one yet waits in `wheel_rem`, where nothing shows it.
        var mouse = false;
        _ = c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_MOUSE_TRACKING, &mouse);
        const wheel = mouse and height > 0;
        const keys = !wheel and blk: {
            var screen: c.GhosttyTerminalScreen = c.GHOSTTY_TERMINAL_SCREEN_PRIMARY;
            _ = c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &screen);
            break :blk screen == c.GHOSTTY_TERMINAL_SCREEN_ALTERNATE and self.modeEnabled(1007);
        };
        var rows: i32 = 0;
        // What a pointer's scroll left is the history's, and only until something else moves
        // the pane: a finger starts from the picture it touches, and rows sent to a program
        // are no part of a row here.
        const kept = self.pointer_off;
        self.pointer_off = null;
        if (wheel or keys) {
            self.scroll_off = 0;
            self.wheel_rem += left;
            rows = @intFromFloat(std.math.clamp(@trunc(self.wheel_rem / ch), -10_000, 10_000));
            self.wheel_rem -= @as(f32, @floatFromInt(rows)) * ch;
        } else {
            // A scroll the grid's own pan took whole leaves the history's place as it is. A
            // pointer's goes on from the place it kept, not the picture's: after the picture has
            // settled the next part draws kept + part, and the first part the other way draws
            // from the kept place back, not from the rows.
            if (source == .pointer and left != 0) self.scroll_off = kept orelse self.scroll_off;
            self.scroll_off += left;
            rows = scrollRows(self.scroll_off, ch);
        }
        defer {
            self.wake = true;
            self.lock.signal();
        }
        var before: c.GhosttyTerminalScrollbar = .{};
        if (rows != 0) {
            const count: u16 = @intCast(@min(@abs(rows), height));
            if (wheel) {
                const width = self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS);
                if (width == 0) return null;
                const origin = self.originLocked();
                const cw: f32 = @floatFromInt(self.cellSizeLocked().w);
                return .{ .count = count, .event = .{ .wheel = .{
                    .x = @intFromFloat(std.math.clamp((x - origin.x) / cw, 0, @as(f32, @floatFromInt(width - 1)))),
                    .y = @intFromFloat(std.math.clamp((y - origin.y) / ch, 0, @as(f32, @floatFromInt(height - 1)))),
                    .delta_y = if (rows > 0) -1 else 1,
                } } };
            }
            if (keys) {
                const seq: []const u8 = if (self.modeEnabled(1))
                    (if (rows > 0) "\x1bOA" else "\x1bOB")
                else
                    (if (rows > 0) "\x1b[A" else "\x1b[B");
                return .{ .count = count, .event = .{ .cursor = seq } };
            }
            // Dragging down (dy > 0) shows earlier rows: a negative viewport delta.
            _ = c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &before);
            _ = c.ghostty_terminal_scroll_viewport(self.term, .{
                .tag = c.GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA,
                .value = .{ .delta = -rows },
            });
        }
        // The rows that had nowhere to go take none of the place with them, and neither end
        // of the history has a row to uncover.
        var after: c.GhosttyTerminalScrollbar = .{};
        _ = c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &after);
        self.noteScrollLocked(after);
        if (rows != 0 and @as(i128, after.offset) != @as(i128, before.offset) - rows) {
            self.scroll_off = 0;
        } else {
            self.scroll_off -= @as(f32, @floatFromInt(rows)) * ch;
        }
        if (after.offset == 0) self.scroll_off = @min(self.scroll_off, 0);
        if (rows != 0 and after.offset != before.offset) self.syncSearchOnScrollLocked();
        if (after.offset + after.len == after.total) self.scroll_off = @max(self.scroll_off, 0);
        // After the ends had their say: a turn past either leaves nothing to take back.
        if (source == .pointer) self.pointer_off = if (left != 0) self.scroll_off else kept;
        return null;
    }

    /// The whole rows to scroll for a place `off` px off its rows, of `cell` px each: the
    /// nearer row; half a row stays where it is until a thousandth of a row past it. At most
    /// 10,000 rows either way.
    pub fn scrollRows(off: f32, cell: f32) i32 {
        const whole = @trunc((@abs(off) + cell / 2 - cell / 1000) / cell);
        const rows: i32 = @intFromFloat(std.math.clamp(whole, -10_000, 10_000));
        return if (off < 0) -rows else rows;
    }

    /// How far the viewport is drawn off its rows, in px (see `scroll_off`).
    pub fn scrollOffsetPx(self: *Pane) f32 {
        self.lock.lock();
        defer self.lock.unlock();
        return self.scroll_off;
    }

    /// Whether the render thread should draw another frame for the offset to rest on rows.
    pub fn scrollStep(self: *Pane, now_ns: i128) bool {
        self.lock.lock();
        defer self.lock.unlock();
        return self.scrollStepLocked(now_ns);
    }

    /// Advances the offset by the clock (see `scroll_off`): it waits `scroll_wait_ns` after
    /// the last pan, wanting no frame for that (`scrollWaitLocked` holds the render thread
    /// until it is due), then eases to nothing over `scroll_settle_ns`, a frame at a time.
    /// `scroll_frames_max` bounds the easing only, against a clock that stands still: without
    /// it a frozen clock would ease forever and never let the offset rest. Caller holds the
    /// pane mutex.
    pub fn scrollStepLocked(self: *Pane, now_ns: i128) bool {
        if (self.scroll_off == 0) {
            self.scrollRestLocked();
            return false;
        }
        if (self.scroll_settle_start_ns == 0) {
            const due = self.scroll_last_pan_ns + scroll_wait_ns;
            if (now_ns < due) return false; // the offset waits for its 150 ms
            self.scroll_settle_from = self.scroll_off;
            self.scroll_settle_start_ns = due;
        }
        const t = @as(f32, @floatFromInt(now_ns - self.scroll_settle_start_ns)) / @as(f32, @floatFromInt(scroll_settle_ns));
        if (t >= 1 or self.scroll_wakes >= scroll_frames_max) {
            self.scrollRestLocked();
            return false;
        }
        const s = std.math.clamp(t, 0, 1);
        self.scroll_off = self.scroll_settle_from * (1 - s * s * (3 - 2 * s));
        self.scroll_wakes += 1;
        return true;
    }

    /// How long the render thread may wait before the offset needs it (ns; 0: it is due now),
    /// or null when nothing is: the offset rests, and a pan or output wakes the thread.
    /// Caller holds the pane mutex.
    pub fn scrollWaitLocked(self: *const Pane, now_ns: i128) ?u64 {
        if (self.scroll_off == 0) return null;
        const due = self.scroll_last_pan_ns + scroll_wait_ns;
        if (self.scroll_settle_start_ns != 0 or now_ns >= due) return 0;
        return @intCast(due - now_ns);
    }

    /// How long the render thread waits for the frame it asked for itself (`frame_due_ns`):
    /// null for none, 0 when it is due. Caller holds the pane mutex.
    pub fn frameWaitLocked(self: *const Pane, now_ns: i128) ?u64 {
        if (self.frame_due_ns == 0) return null;
        if (now_ns >= self.frame_due_ns) return 0;
        return @intCast(self.frame_due_ns - now_ns);
    }

    /// (locks) `scrollWaitLocked`, for callers without the mutex held.
    pub fn scrollWait(self: *Pane, now_ns: i128) ?u64 {
        self.lock.lock();
        defer self.lock.unlock();
        return self.scrollWaitLocked(now_ns);
    }

    /// The offset rests; nothing is asked for until the next pan. Caller holds the pane mutex.
    pub fn scrollRestLocked(self: *Pane) void {
        self.scroll_off = 0;
        self.scroll_settle_from = 0;
        self.scroll_settle_start_ns = 0;
        self.scroll_wakes = 0;
    }

    /// Width in px of the grid plus its margins. Caller holds the lock.
    pub fn contentWidthLocked(self: *Pane) f32 {
        const cols: f32 = @floatFromInt(self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS));
        return cols * @as(f32, @floatFromInt(self.cellSizeLocked().w)) + 2 * self.pad;
    }

    /// Height in px of the grid plus its margins. Caller holds the lock.
    pub fn contentHeightLocked(self: *Pane) f32 {
        const rows: f32 = @floatFromInt(self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS));
        return rows * @as(f32, @floatFromInt(self.cellSizeLocked().h)) + 2 * self.pad;
    }

    /// Keep the view offsets inside [0, content size − surface size]. Caller holds the lock.
    pub fn clampPanLocked(self: *Pane) void {
        if (self.reveal_ready_cursor and self.surface_h != 0) {
            self.reveal_ready_cursor = false;
            self.pan_y = revealCell(self.pan_y, self.pad, self.termU16(c.GHOSTTY_TERMINAL_DATA_CURSOR_Y), self.cellSizeLocked().h, self.surface_h);
        }
        self.clampPanBoundsLocked();
    }

    fn clampPanBoundsLocked(self: *Pane) void {
        const max_x = @max(self.contentWidthLocked() - @as(f32, @floatFromInt(self.surface_w)), 0);
        const max_y = @max(self.contentHeightLocked() - @as(f32, @floatFromInt(self.surface_h)), 0);
        self.pan_x = std.math.clamp(self.pan_x, 0, max_x);
        self.pan_y = std.math.clamp(self.pan_y, 0, max_y);
    }

    /// Left/top of the grid in surface px. Caller holds the lock.
    pub fn originLocked(self: *const Pane) struct { x: f32, y: f32 } {
        return .{ .x = @round(self.pad - self.pan_x), .y = @round(self.pad - self.pan_y + self.scroll_off) };
    }

    fn termU16(self: *Pane, data: c_int) u16 {
        return termU16Of(self.term, data);
    }

    fn termU16Of(term: c.GhosttyTerminal, data: c_int) u16 {
        var v: u16 = 0;
        _ = c.ghostty_terminal_get(term, @intCast(data), &v);
        return v;
    }

    fn gridRef(self: *Pane, tag: c.GhosttyPointTag, coord: c.GhosttyPointCoordinate) ?c.GhosttyGridRef {
        return gridRefOf(self.term, tag, coord);
    }

    fn gridRefOf(term: c.GhosttyTerminal, tag: c.GhosttyPointTag, coord: c.GhosttyPointCoordinate) ?c.GhosttyGridRef {
        var ref: c.GhosttyGridRef = .{};
        const pt: c.GhosttyPoint = .{ .tag = tag, .value = .{ .coordinate = coord } };
        return if (c.ghostty_terminal_grid_ref(term, pt, &ref) == c.GHOSTTY_SUCCESS) ref else null;
    }

    fn coordinate(self: *Pane, ref: *const c.GhosttyGridRef, tag: c.GhosttyPointTag) ?c.GhosttyPointCoordinate {
        var pt: c.GhosttyPointCoordinate = undefined;
        return if (c.ghostty_terminal_point_from_grid_ref(self.term, ref, tag, &pt) == c.GHOSTTY_SUCCESS) pt else null;
    }

    /// Presses in the margin have no word; drags beyond the grid stop at its edge. In the
    /// band the pane's offset uncovers, the hit is the row shown there, as a screen row.
    fn hitLocked(self: *Pane, x: f32, y: f32, clamp: bool) ?c.GhosttyGridRef {
        if (!std.math.isFinite(x) or !std.math.isFinite(y)) return null;
        const o = self.originLocked();
        const cs = self.cellSizeLocked();
        const col = @floor((x - o.x) / @as(f32, @floatFromInt(cs.w)));
        const row = @floor((y - o.y) / @as(f32, @floatFromInt(cs.h)));
        const cols: f32 = @floatFromInt(self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS));
        const rows: f32 = @floatFromInt(self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS));
        if (cols == 0 or rows == 0) return null;
        if (row < 0 or row >= rows) {
            // Off the viewport: the band the offset uncovers has a row to show (as a screen
            // row); with the handle's clamp the drag holds at the grid's edge instead, as it
            // did before the band existed.
            if (self.bandRow(y)) |band| {
                if (!clamp and (col < 0 or col >= cols)) return null;
                return self.gridRef(c.GHOSTTY_POINT_TAG_SCREEN, .{
                    .x = @intFromFloat(std.math.clamp(col, 0, cols - 1)),
                    .y = @intCast(band),
                });
            }
            if (!clamp) return null;
        }
        if (!clamp and (col < 0 or col >= cols)) return null;
        return self.gridRef(c.GHOSTTY_POINT_TAG_VIEWPORT, .{
            .x = @intFromFloat(std.math.clamp(col, 0, cols - 1)),
            .y = @intFromFloat(std.math.clamp(row, 0, rows - 1)),
        });
    }

    /// The row of the scrollable area that the pane's offset uncovers at `y` px of the
    /// surface: the row above the viewport with a positive offset, the row below it with a
    /// negative one. Null outside that band. Caller holds the pane mutex.
    fn bandRow(self: *Pane, y: f32) ?u64 {
        if (self.scroll_off == 0) return null;
        const o = self.originLocked();
        const cs = self.cellSizeLocked();
        const rows_px = @as(f32, @floatFromInt(self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS))) * @as(f32, @floatFromInt(cs.h));
        const top = @round(self.pad - self.pan_y); // where the viewport's first row rests
        var scroll: c.GhosttyTerminalScrollbar = .{};
        if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &scroll) != c.GHOSTTY_SUCCESS) return null;
        if (self.scroll_off > 0 and y >= top and y < o.y) return scroll.offset - 1;
        if (self.scroll_off < 0 and y >= o.y + rows_px and y < top + rows_px) return scroll.offset + self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS);
        return null;
    }

    /// The inclusive first/last cell of the glyph under ref. A spacer at the
    /// wrap margin belongs to the wide character at the start of the next row.
    fn glyphEdge(self: *Pane, ref: c.GhosttyGridRef, start: bool) ?c.GhosttyGridRef {
        var cell: c.GhosttyCell = undefined;
        var wide: c.GhosttyCellWide = undefined;
        if (c.ghostty_grid_ref_cell(&ref, &cell) != c.GHOSTTY_SUCCESS or
            c.ghostty_cell_get(cell, c.GHOSTTY_CELL_DATA_WIDE, &wide) != c.GHOSTTY_SUCCESS) return null;
        if (wide == c.GHOSTTY_CELL_WIDE_NARROW or (start and wide == c.GHOSTTY_CELL_WIDE_WIDE) or
            (!start and wide == c.GHOSTTY_CELL_WIDE_SPACER_TAIL)) return ref;
        var pt = self.coordinate(&ref, c.GHOSTTY_POINT_TAG_SCREEN) orelse return null;
        switch (wide) {
            c.GHOSTTY_CELL_WIDE_WIDE => pt.x += 1,
            c.GHOSTTY_CELL_WIDE_SPACER_TAIL => pt.x -= 1,
            c.GHOSTTY_CELL_WIDE_SPACER_HEAD => {
                pt.x = if (start) 0 else 1;
                pt.y += 1;
            },
            else => return null,
        }
        return self.gridRef(c.GHOSTTY_POINT_TAG_SCREEN, pt);
    }

    fn setSelectionLocked(self: *Pane, sel: ?*const c.GhosttySelection) void {
        self.line_selected = false;
        _ = c.ghostty_terminal_set(self.term, c.GHOSTTY_TERMINAL_OPT_SELECTION, sel);
        self.wake = true;
        self.lock.signal();
    }

    fn wordLocked(self: *Pane, x: f32, y: f32) ?c.GhosttySelection {
        const ref = self.glyphEdge(self.hitLocked(x, y, false) orelse return null, true) orelse return null;
        var cell: c.GhosttyCell = undefined;
        var cp: u32 = undefined;
        if (c.ghostty_grid_ref_cell(&ref, &cell) != c.GHOSTTY_SUCCESS or
            c.ghostty_cell_get(cell, c.GHOSTTY_CELL_DATA_CODEPOINT, &cp) != c.GHOSTTY_SUCCESS) return null;
        // Ghostty selects runs of boundary characters too. Empty cells and
        // Unicode White_Space specifically offer Paste without selecting a run.
        switch (cp) {
            0, 9...13, 0x20, 0x85, 0xa0, 0x1680, 0x2000...0x200a, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000 => return null,
            else => {},
        }
        const opts: c.GhosttyTerminalSelectWordOptions = .{ .size = @sizeOf(c.GhosttyTerminalSelectWordOptions), .ref = ref };
        var sel: c.GhosttySelection = .{};
        if (c.ghostty_terminal_select_word(self.term, &opts, &sel) != c.GHOSTTY_SUCCESS) return null;
        sel.start = self.glyphEdge(sel.start, true) orelse return null;
        sel.end = self.glyphEdge(sel.end, false) orelse return null;
        return sel;
    }

    pub fn selectWord(self: *Pane, x: f32, y: f32) void {
        self.lock.lock();
        defer self.lock.unlock();
        const word = self.wordLocked(x, y);
        self.setSelectionLocked(if (word) |*sel| sel else null);
    }

    /// Where `jump` takes the viewport. The values are the ones the JNI caller sends.
    pub const Jump = enum(i32) {
        /// The nearest shell prompt (OSC 133) above the viewport's first row.
        prompt_previous = 0,
        /// The nearest shell prompt below it, or the live screen when the last prompt's rows reach
        /// it (a shell that marks no output start with OSC 133;C). With the output marked, the last
        /// prompt has nothing below it and the viewport stays there.
        prompt_next = 1,
        /// The oldest row of the local history.
        top = 2,
        /// The live screen: the latest output.
        bottom = 3,
    };

    /// Moves the viewport over the local history and says whether anything moved. A prompt jump
    /// with nowhere to go (a shell that marks no prompt, the oldest one, the live screen) leaves
    /// the viewport, the pan and the scroll offset as they are. The top and the bottom are also
    /// the ends of a grid taller than the surface: the top shows its first rows and the bottom the
    /// cursor's row, moving the pan there when the row is already the right one, as on the
    /// alternate screen, which has no history to move over.
    /// No PTY input: the program sees none of it.
    pub fn jump(self: *Pane, to: Jump) bool {
        self.lock.lock();
        defer self.lock.unlock();
        var before: c.GhosttyTerminalScrollbar = .{};
        if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &before) != c.GHOSTTY_SUCCESS) return false;
        // With no history the oldest row is on the live screen. Scrolling to the top would pin
        // the viewport to it all the same, and the output that follows would leave it behind.
        if (to != .top or before.total > before.len) _ = c.ghostty_terminal_scroll_viewport(self.term, switch (to) {
            .prompt_previous => .{ .tag = c.GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA_PROMPT, .value = .{ .delta_prompt = -1 } },
            .prompt_next => .{ .tag = c.GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA_PROMPT, .value = .{ .delta_prompt = 1 } },
            .top => .{ .tag = c.GHOSTTY_TERMINAL_SCROLL_VIEWPORT_TOP },
            .bottom => .{ .tag = c.GHOSTTY_TERMINAL_SCROLL_VIEWPORT_BOTTOM },
        });
        var after: c.GhosttyTerminalScrollbar = .{};
        if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &after) != c.GHOSTTY_SUCCESS) return false;
        self.noteScrollLocked(after);
        const row_moved = after.offset != before.offset;
        if (!row_moved and to != .top and to != .bottom) return false;
        const pan_y = self.pan_y;
        const scroll_off = self.scroll_off;
        self.scrollRestLocked();
        self.pointer_off = null; // the rows are others now
        if (to != .top and after.offset + after.len >= after.total) {
            // Back on the live screen: where the cursor is, as after copy mode.
            self.reveal_ready_cursor = true;
            self.clampPanLocked();
        } else {
            // The row the jump went to is the viewport's first: a grid taller than the surface
            // shows its top, and a cursor still to be framed does not take the pan back.
            self.reveal_ready_cursor = false;
            if (self.surface_h != 0) self.pan_y = revealCell(self.pan_y, self.pad, 0, self.cellSizeLocked().h, self.surface_h);
            self.clampPanBoundsLocked();
        }
        if (row_moved) self.syncSearchOnScrollLocked();
        if (!row_moved and self.pan_y == pan_y and self.scroll_off == scroll_off) return false;
        self.wake = true;
        self.lock.signal();
        return true;
    }

    /// Keyboard copy mode uses the terminal-owned, tracked selection. A plain move leaves
    /// one highlighted cell; Shift keeps the logical anchor, even when moving backwards.
    /// Shift with Up or Down takes whole lines: every row from the anchor's to the cursor's,
    /// full width. The move after that starts from the column the cursor had.
    /// Home and End go to the two ends of the local history. A (`KEYCODE_A`) selects all of
    /// it with the screen: the first kept history row from column 0 through the last screen
    /// row's last column, blank cells included, the cursor at its end. Only copy mode moves
    /// the view to that cursor; a finger selection's Select All leaves the view where it is.
    /// Key 0 enters at the first visible cell. No PTY input (including mouse wheel reports).
    pub fn copyModeKey(self: *Pane, key: i32, extend: bool) bool {
        self.lock.lock();
        defer self.lock.unlock();
        const line_x = self.copy_line_x;
        self.copy_line_x = null;
        if (key == Keys.KEYCODE_ESCAPE) {
            self.copy_mode = false;
            self.setSelectionLocked(null);
            self.scrollRestLocked();
            self.pointer_off = null;
            _ = c.ghostty_terminal_scroll_viewport(self.term, .{ .tag = c.GHOSTTY_TERMINAL_SCROLL_VIEWPORT_BOTTOM });
            self.noteScrollLocked(scrollbarOf(self.term));
            self.syncSearchOnScrollLocked();
            self.reveal_ready_cursor = true;
            self.clampPanLocked();
            return true;
        }
        if (key == 0) self.copy_mode = true;
        var sel: c.GhosttySelection = .{};
        if (key == Keys.KEYCODE_A) {
            const last: c.GhosttyPointCoordinate = .{
                .x = self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS) -| 1,
                .y = self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS) -| 1,
            };
            sel.start = self.glyphEdge(self.gridRef(c.GHOSTTY_POINT_TAG_SCREEN, .{ .x = 0, .y = 0 }) orelse return false, true) orelse return false;
            sel.end = self.glyphEdge(self.gridRef(c.GHOSTTY_POINT_TAG_ACTIVE, last) orelse return false, true) orelse return false;
            if (!self.copy_mode) {
                self.setSelectionLocked(&sel);
                return true;
            }
        } else {
            if (key == 0 or c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SELECTION, &sel) != c.GHOSTTY_SUCCESS) {
                const hit = self.hitLocked(self.pad, self.pad, true) orelse return false;
                const first = self.glyphEdge(hit, true) orelse return false;
                sel.start = first;
                sel.end = first;
            }
            if (key != 0) {
                const adjust: c.GhosttySelectionAdjust = switch (key) {
                    Keys.KEYCODE_DPAD_LEFT => c.GHOSTTY_SELECTION_ADJUST_LEFT,
                    Keys.KEYCODE_DPAD_RIGHT => c.GHOSTTY_SELECTION_ADJUST_RIGHT,
                    Keys.KEYCODE_DPAD_UP => c.GHOSTTY_SELECTION_ADJUST_UP,
                    Keys.KEYCODE_DPAD_DOWN => c.GHOSTTY_SELECTION_ADJUST_DOWN,
                    Keys.KEYCODE_PAGE_UP => c.GHOSTTY_SELECTION_ADJUST_PAGE_UP,
                    Keys.KEYCODE_PAGE_DOWN => c.GHOSTTY_SELECTION_ADJUST_PAGE_DOWN,
                    // The two ends of the local history, not of the line: the first cell of its oldest
                    // row and the end of its last row with text.
                    Keys.KEYCODE_MOVE_HOME => c.GHOSTTY_SELECTION_ADJUST_HOME,
                    Keys.KEYCODE_MOVE_END => c.GHOSTTY_SELECTION_ADJUST_END,
                    else => return false,
                };
                if (line_x) |x| sel.end = self.atColumn(sel.end, x) orelse return false;
                if (c.ghostty_terminal_selection_adjust(self.term, &sel, adjust) != c.GHOSTTY_SUCCESS) return false;
                sel.end = self.glyphEdge(sel.end, true) orelse return false;
                if (!extend) {
                    sel.start = sel.end;
                } else if (key == Keys.KEYCODE_DPAD_UP or key == Keys.KEYCODE_DPAD_DOWN) {
                    const at = self.coordinate(&sel.end, c.GHOSTTY_POINT_TAG_SCREEN) orelse return false;
                    if (!self.wholeLines(&sel)) return false;
                    self.copy_line_x = at.x;
                }
            }
        }
        // Save the absolute endpoint before mutating the terminal; no borrowed grid ref survives a mutation.
        const end = self.coordinate(&sel.end, c.GHOSTTY_POINT_TAG_SCREEN) orelse return false;
        self.setSelectionLocked(&sel);
        var bar: c.GhosttyTerminalScrollbar = .{};
        if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar) != c.GHOSTTY_SUCCESS) return false;
        // Page keys move the viewport a page as well as the endpoint, keeping its place on screen.
        const desired = switch (key) {
            Keys.KEYCODE_PAGE_UP => bar.offset -| bar.len,
            Keys.KEYCODE_PAGE_DOWN => @min(bar.offset + bar.len, bar.total -| bar.len),
            else => bar.offset,
        };
        const top = @min(end.y, @max(desired, (@as(u64, end.y) + 1) -| bar.len));
        if (top != bar.offset) _ = c.ghostty_terminal_scroll_viewport(self.term, .{
            .tag = c.GHOSTTY_TERMINAL_SCROLL_VIEWPORT_ROW,
            .value = .{ .row = @intCast(top) },
        });
        if (top != bar.offset) {
            self.noteScrollLocked(scrollbarOf(self.term));
            self.syncSearchOnScrollLocked();
        }
        self.scrollRestLocked();
        self.pointer_off = null;
        const cs = self.cellSizeLocked();
        self.pan_x = revealCell(self.pan_x, self.pad, self.copy_line_x orelse end.x, cs.w, self.surface_w);
        self.pan_y = revealCell(self.pan_y, self.pad, @intCast(end.y - top), cs.h, self.surface_h);
        self.clampPanBoundsLocked();
        return true;
    }

    /// The cell at column `x` (or the row's last) of the row `ref` is on.
    fn atColumn(self: *Pane, ref: c.GhosttyGridRef, x: u16) ?c.GhosttyGridRef {
        var pt = self.coordinate(&ref, c.GHOSTTY_POINT_TAG_SCREEN) orelse return null;
        pt.x = @min(x, self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS) -| 1);
        return self.gridRef(c.GHOSTTY_POINT_TAG_SCREEN, pt);
    }

    /// Widens `sel` to whole rows: the anchor's, the cursor's and every row between, edge to edge.
    fn wholeLines(self: *Pane, sel: *c.GhosttySelection) bool {
        var order: c.GhosttySelectionOrder = undefined;
        if (c.ghostty_terminal_selection_order(self.term, sel, &order) != c.GHOSTTY_SUCCESS) return false;
        const last = self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS) -| 1;
        const forward = order != c.GHOSTTY_SELECTION_ORDER_REVERSE;
        sel.start = self.atColumn(sel.start, if (forward) 0 else last) orelse return false;
        sel.end = self.atColumn(sel.end, if (forward) last else 0) orelse return false;
        return true;
    }

    /// Ghostty owns the tracked endpoints. Only borrow their current positions
    /// under the lock: output, reflow or a snapshot may move or remove them.
    fn orderedSelectionLocked(self: *Pane) ?c.GhosttySelection {
        var sel: c.GhosttySelection = .{};
        var ordered: c.GhosttySelection = .{};
        if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SELECTION, &sel) != c.GHOSTTY_SUCCESS or
            c.ghostty_terminal_selection_ordered(self.term, &sel, c.GHOSTTY_SELECTION_ORDER_FORWARD, &ordered) != c.GHOSTTY_SUCCESS) return null;
        ordered.start = self.glyphEdge(ordered.start, true) orelse return null;
        ordered.end = self.glyphEdge(ordered.end, false) orelse return null;
        return ordered;
    }

    /// Answers with the range the move left, as `selectionBounds` would, so a
    /// drag does not lock the pane twice per pointer move.
    pub fn moveSelectionHandle(self: *Pane, start: bool, x: f32, y: f32) ?[4]i32 {
        self.lock.lock();
        defer self.lock.unlock();
        var sel = self.orderedSelectionLocked() orelse return null;
        const end_before = sel.end;
        const target = if (start) &sel.start else &sel.end;
        target.* = self.glyphEdge(self.hitLocked(x, y, true) orelse return self.selectionBoundsLocked(), start) orelse return self.selectionBoundsLocked();
        // Never swap the handle under the finger. At a crossing leave just the
        // fixed endpoint's glyph selected (including both cells if wide).
        var order: c.GhosttySelectionOrder = undefined;
        if (c.ghostty_terminal_selection_order(self.term, &sel, &order) != c.GHOSTTY_SUCCESS) return self.selectionBoundsLocked();
        if (order == c.GHOSTTY_SELECTION_ORDER_REVERSE)
            target.* = self.glyphEdge(if (start) sel.end else sel.start, start) orelse return self.selectionBoundsLocked();
        const line = self.line_selected;
        self.setSelectionLocked(&sel);
        // A handle that ends where it began leaves the line's back end in place (#891).
        self.line_selected = line and (start or std.meta.eql(end_before, sel.end));
        return self.selectionBoundsLocked();
    }

    /// A step of a mouse's or a trackpad's selection (`pointerSelect`). The values are the ones the JNI caller sends.
    pub const PointerStep = enum(i32) {
        /// The primary button went down.
        press = 0,
        /// The pointer moved with the button down.
        drag = 1,
        /// The button went up.
        release = 2,
        /// The pointer is held past the pane's top or bottom (`PointerAnswer.scroll`): the view moves a row.
        scroll = 3,
    };

    /// What the app does after a pointer's step.
    pub const PointerAnswer = struct {
        /// The pointer now down made or extended the selection; at the release, whether it did. A
        /// release without one is a plain click, which the app takes as a tap.
        selected: bool = false,
        /// The pointer is held past the pane's top or bottom: the app sends `.scroll` steps, at a
        /// pace of its own, while this says a way.
        scroll: ?enum { up, down } = null,

        /// As the JNI caller reads it: bit 0 `selected`, bit 1 a scroll up, bit 2 a scroll down.
        pub fn bits(a: PointerAnswer) i32 {
            var out: i32 = @intFromBool(a.selected);
            if (a.scroll) |way| out |= if (way == .up) 2 else 4;
            return out;
        }
    };

    /// A mouse's or a trackpad's selection, a step at a time, at (x, y) px of the surface. The
    /// press's `clicks` (the app counts them) choose the unit: one a cell, two a word, three a line.
    /// A press of one click selects nothing; its drag selects from the press's cell to the pointer's.
    /// A word's or a line's press selects that word or line, and its drag goes on by whole words or
    /// lines. Held past the top or the bottom, the drag asks for `.scroll` steps, each of which moves
    /// the view a row over the local history and goes on selecting there; the press's cell stays the
    /// anchor wherever the view goes. With `extend` (Shift) a press on a pane with a selection moves
    /// the selection's end on the cell's side to the cell, and its drag moves that end on.
    /// Nothing reaches the program, also one that takes the mouse.
    pub fn pointerSelect(self: *Pane, step: PointerStep, x: f32, y: f32, clicks: u8, extend: bool) PointerAnswer {
        if (!std.math.isFinite(x) or !std.math.isFinite(y)) return .{};
        self.lock.lock();
        defer self.lock.unlock();
        if (self.gesture == null and c.ghostty_selection_gesture_new(null, &self.gesture) != c.GHOSTTY_SUCCESS) return .{};
        switch (step) {
            .press => {
                self.pointer_selected = false;
                self.pointer_extends = false;
                c.ghostty_selection_gesture_reset(self.gesture, self.term);
                if (extend and self.extendSelectionLocked(x, y, true)) {
                    self.pointer_extends = true;
                    self.pointer_selected = true;
                    return .{ .selected = true };
                }
                const ref = self.hitLocked(x, y, true) orelse return .{};
                const unit: c.GhosttySelectionGestureBehavior = switch (clicks) {
                    0, 1 => c.GHOSTTY_SELECTION_GESTURE_BEHAVIOR_CELL,
                    2 => c.GHOSTTY_SELECTION_GESTURE_BEHAVIOR_WORD,
                    else => c.GHOSTTY_SELECTION_GESTURE_BEHAVIOR_LINE,
                };
                // The app counts the clicks: whatever Ghostty would count, each count takes this unit.
                const units: c.GhosttySelectionGestureBehaviors = .{ .single_click = unit, .double_click = unit, .triple_click = unit };
                _ = self.gestureStepLocked(c.GHOSTTY_SELECTION_GESTURE_EVENT_TYPE_PRESS, ref, x, y, &units, null);
                self.line_selected = clicks >= 3 and self.pointer_selected;
            },
            .drag => if (self.pointer_extends) {
                _ = self.extendSelectionLocked(x, y, false);
            } else {
                const ref = self.hitLocked(x, y, true) orelse return self.pointerAnswerLocked();
                // Back on the press's cell the drag selects nothing again: what it selected goes.
                if (!self.gestureStepLocked(c.GHOSTTY_SELECTION_GESTURE_EVENT_TYPE_DRAG, ref, x, y, null, null) and self.pointer_selected) {
                    self.pointer_selected = false;
                    self.setSelectionLocked(null);
                }
            },
            .scroll => if (!self.pointer_extends) {
                const at = self.viewportCellLocked(x, y) orelse return self.pointerAnswerLocked();
                var bar: c.GhosttyTerminalScrollbar = .{};
                _ = c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar);
                _ = self.gestureStepLocked(c.GHOSTTY_SELECTION_GESTURE_EVENT_TYPE_AUTOSCROLL_TICK, null, x, y, null, &at);
                var after: c.GhosttyTerminalScrollbar = .{};
                _ = c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &after);
                self.noteScrollLocked(after);
                if (after.offset != bar.offset) {
                    // The view is on other rows: nothing of an offset or a pointer's scroll is theirs.
                    self.scrollRestLocked();
                    self.pointer_off = null;
                }
            },
            .release => {
                _ = self.gestureStepLocked(c.GHOSTTY_SELECTION_GESTURE_EVENT_TYPE_RELEASE, self.hitLocked(x, y, true), x, y, null, null);
                const selected = self.pointer_selected;
                self.pointer_selected = false;
                self.pointer_extends = false;
                return .{ .selected = selected };
            },
        }
        return self.pointerAnswerLocked();
    }

    /// Hands one step to the gesture and makes what it selects the terminal's selection: false
    /// when it selects nothing. Caller holds the pane mutex.
    fn gestureStepLocked(
        self: *Pane,
        kind: c.GhosttySelectionGestureEventType,
        ref: ?c.GhosttyGridRef,
        x: f32,
        y: f32,
        units: ?*const c.GhosttySelectionGestureBehaviors,
        viewport: ?*const c.GhosttyPointCoordinate,
    ) bool {
        var event: c.GhosttySelectionGestureEvent = null;
        if (c.ghostty_selection_gesture_event_new(null, &event, kind) != c.GHOSTTY_SUCCESS) return false;
        defer c.ghostty_selection_gesture_event_free(event);
        if (ref) |*at| _ = c.ghostty_selection_gesture_event_set(event, c.GHOSTTY_SELECTION_GESTURE_EVENT_OPT_REF, at);
        if (units) |u| _ = c.ghostty_selection_gesture_event_set(event, c.GHOSTTY_SELECTION_GESTURE_EVENT_OPT_BEHAVIORS, u);
        if (viewport) |v| _ = c.ghostty_selection_gesture_event_set(event, c.GHOSTTY_SELECTION_GESTURE_EVENT_OPT_VIEWPORT, v);
        const moves = kind == c.GHOSTTY_SELECTION_GESTURE_EVENT_TYPE_DRAG or kind == c.GHOSTTY_SELECTION_GESTURE_EVENT_TYPE_AUTOSCROLL_TICK;
        if (kind != c.GHOSTTY_SELECTION_GESTURE_EVENT_TYPE_RELEASE) {
            // The grid's own left edge is 0: a grid panned sideways has its first column off the surface.
            const o = self.originLocked();
            // Ghostty scrolls up within a pixel of the top (y <= 1) but down only past the bottom's last
            // pixel (y > height - 1). The bottom band mirrors the top's: within a pixel of the bottom edge
            // counts as past it, so a drag held on a pane that ends where the screen does scrolls down too.
            const h: f32 = @floatFromInt(@max(self.surface_h, 1));
            const edge_y = if (moves and h - y <= 1) @max(y, h) else y;
            const position: c.GhosttySurfacePosition = .{ .x = x - o.x, .y = edge_y };
            _ = c.ghostty_selection_gesture_event_set(event, c.GHOSTTY_SELECTION_GESTURE_EVENT_OPT_POSITION, &position);
        }
        if (moves) {
            const geometry: c.GhosttySelectionGestureGeometry = .{
                .columns = @max(self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS), 1),
                .cell_width = self.cellSizeLocked().w,
                .padding_left = 0,
                .screen_height = @max(self.surface_h, 1),
            };
            _ = c.ghostty_selection_gesture_event_set(event, c.GHOSTTY_SELECTION_GESTURE_EVENT_OPT_GEOMETRY, &geometry);
        }
        var sel: c.GhosttySelection = .{};
        if (c.ghostty_selection_gesture_event(self.gesture, self.term, event, &sel) != c.GHOSTTY_SUCCESS) return false;
        // setSelectionLocked ends a line gesture's flag; this step continues the gesture it belongs to.
        const line = self.line_selected;
        self.setSelectionLocked(&sel);
        self.line_selected = line;
        self.pointer_selected = true;
        return true;
    }

    /// The pointer's selection as the app reads it after a step. Caller holds the pane mutex.
    fn pointerAnswerLocked(self: *Pane) PointerAnswer {
        var way: c.GhosttySelectionGestureAutoscroll = c.GHOSTTY_SELECTION_GESTURE_AUTOSCROLL_NONE;
        _ = c.ghostty_selection_gesture_get(self.gesture, self.term, c.GHOSTTY_SELECTION_GESTURE_DATA_AUTOSCROLL, &way);
        return .{ .selected = self.pointer_selected, .scroll = switch (way) {
            c.GHOSTTY_SELECTION_GESTURE_AUTOSCROLL_UP => .up,
            c.GHOSTTY_SELECTION_GESTURE_AUTOSCROLL_DOWN => .down,
            else => null,
        } };
    }

    /// The viewport cell nearest the surface point (x, y): past an edge, the edge's. Caller holds the pane mutex.
    fn viewportCellLocked(self: *Pane, x: f32, y: f32) ?c.GhosttyPointCoordinate {
        const o = self.originLocked();
        const cs = self.cellSizeLocked();
        const cols: f32 = @floatFromInt(self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS));
        const rows: f32 = @floatFromInt(self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS));
        if (cols == 0 or rows == 0) return null;
        return .{
            .x = @intFromFloat(std.math.clamp(@floor((x - o.x) / @as(f32, @floatFromInt(cs.w))), 0, cols - 1)),
            .y = @intFromFloat(std.math.clamp(@floor((y - o.y) / @as(f32, @floatFromInt(cs.h))), 0, rows - 1)),
        };
    }

    /// Moves an end of the selection to the glyph at (x, y), whole: its first cell before the
    /// other end, its last after it. A Shift press (`far`) keeps the end on the far side of the cell
    /// and moves the other; its drag moves the end it moved. False without a selection or a cell.
    /// Caller holds the pane mutex.
    fn extendSelectionLocked(self: *Pane, x: f32, y: f32, far: bool) bool {
        const hit = self.hitLocked(x, y, true) orelse return false;
        var sel: c.GhosttySelection = .{};
        var order: c.GhosttySelectionOrder = undefined;
        if (far) {
            const ordered = self.orderedSelectionLocked() orelse return false;
            sel = .{ .start = ordered.start, .end = hit };
            if (c.ghostty_terminal_selection_order(self.term, &sel, &order) != c.GHOSTTY_SUCCESS) return false;
            if (order == c.GHOSTTY_SELECTION_ORDER_REVERSE) sel.start = ordered.end;
        } else {
            if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SELECTION, &sel) != c.GHOSTTY_SUCCESS) return false;
            sel.end = hit;
        }
        if (c.ghostty_terminal_selection_order(self.term, &sel, &order) != c.GHOSTTY_SUCCESS) return false;
        sel.end = self.glyphEdge(hit, order == c.GHOSTTY_SELECTION_ORDER_REVERSE) orelse return false;
        // The moving end keeps the line gesture only while it is the front one: the back end,
        // a line's last cell, is still where the gesture put it (#891).
        const line = self.line_selected;
        self.setSelectionLocked(&sel);
        self.line_selected = line and order == c.GHOSTTY_SELECTION_ORDER_REVERSE;
        return true;
    }

    /// Pane-local pixel anchors, not a rectangle: on a soft wrap end.x can
    /// be less than start.x. Never substitute a different, visible endpoint.
    pub fn selectionBounds(self: *Pane) ?[4]i32 {
        self.lock.lock();
        defer self.lock.unlock();
        return self.selectionBoundsLocked();
    }

    fn selectionBoundsLocked(self: *Pane) ?[4]i32 {
        const sel = self.orderedSelectionLocked() orelse return null;
        const a = self.coordinate(&sel.start, c.GHOSTTY_POINT_TAG_VIEWPORT) orelse return null;
        const b = self.coordinate(&sel.end, c.GHOSTTY_POINT_TAG_VIEWPORT) orelse return null;
        if (b.y >= self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS)) return null;
        const o = self.originLocked();
        const cs = self.cellSizeLocked();
        const left = @as(i64, @intFromFloat(o.x)) + @as(i64, a.x) * cs.w;
        const right = @as(i64, @intFromFloat(o.x)) + (@as(i64, b.x) + 1) * cs.w;
        const first = @as(i64, @intFromFloat(o.y)) + (@as(i64, a.y) + 1) * cs.h;
        const last = @as(i64, @intFromFloat(o.y)) + (@as(i64, b.y) + 1) * cs.h;
        const w = @min(self.surface_w, std.math.maxInt(i32));
        const h = @min(self.surface_h, std.math.maxInt(i32));
        if (left < 0 or left >= w or right <= 0 or right > w or first <= 0 or last > h) return null;
        return .{ @intCast(left), @intCast(first), @intCast(right), @intCast(last) };
    }

    fn setSearchHitLocked(self: *Pane, hit: ?SearchHit) void {
        if (std.meta.eql(self.search_hit, hit)) return;
        self.search_hit = hit;
        self.force_full = true;
        self.wake = true;
        self.lock.signal();
    }

    fn sameSearchHits(a: []const SearchHit, b: []const SearchHit) bool {
        if (a.len != b.len) return false;
        for (a, b) |x, y| if (!std.meta.eql(x, y)) return false;
        return true;
    }

    fn replaceSearchHitsLocked(self: *Pane, hits: []const SearchHit) !void {
        if (sameSearchHits(self.search_hits.items, hits)) return;
        self.search_hits.clearRetainingCapacity();
        try self.search_hits.appendSlice(self.gpa, hits);
        self.force_full = true;
        self.wake = true;
        self.lock.signal();
    }

    fn clearSearchHitsLocked(self: *Pane) void {
        const had = self.search_hits.items.len > 0;
        self.search_hits.clearAndFree(self.gpa);
        if (!had) return;
        self.force_full = true;
        self.wake = true;
        self.lock.signal();
    }

    fn refreshViewportHitsLocked(self: *Pane) !void {
        if (self.search == null) {
            self.clearSearchHitsLocked();
            return;
        }
        var buf: c.GhosttySelectionBuffer = .{ .ptr = null, .cap = 0, .len = 0 };
        const probe = c.ghostty_search_get(self.search, c.GHOSTTY_SEARCH_DATA_VIEWPORT_MATCHES, &buf);
        if (probe == c.GHOSTTY_SUCCESS and buf.len == 0) {
            self.clearSearchHitsLocked();
            return;
        }
        if (probe != c.GHOSTTY_OUT_OF_SPACE and probe != c.GHOSTTY_SUCCESS) {
            self.clearSearchHitsLocked();
            return;
        }
        const raw = try self.gpa.alloc(c.GhosttySelection, buf.len);
        defer self.gpa.free(raw);
        buf = .{ .ptr = raw.ptr, .cap = raw.len, .len = 0 };
        if (c.ghostty_search_get(self.search, c.GHOSTTY_SEARCH_DATA_VIEWPORT_MATCHES, &buf) != c.GHOSTTY_SUCCESS) {
            self.clearSearchHitsLocked();
            return;
        }
        const rows = self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS);
        var next: std.ArrayList(SearchHit) = .empty;
        defer next.deinit(self.gpa);
        try next.ensureTotalCapacity(self.gpa, buf.len);
        for (raw[0..buf.len]) |m| {
            var vp_start: c.GhosttyPointCoordinate = undefined;
            var vp_end: c.GhosttyPointCoordinate = undefined;
            const has_vp_start = c.ghostty_terminal_point_from_grid_ref(self.term, &m.start, c.GHOSTTY_POINT_TAG_VIEWPORT, &vp_start) == c.GHOSTTY_SUCCESS;
            const has_vp_end = c.ghostty_terminal_point_from_grid_ref(self.term, &m.end, c.GHOSTTY_POINT_TAG_VIEWPORT, &vp_end) == c.GHOSTTY_SUCCESS;
            if (!has_vp_end) continue;
            if (has_vp_start and vp_start.y >= rows) continue;
            var hit: SearchHit = undefined;
            if (c.ghostty_terminal_point_from_grid_ref(self.term, &m.start, c.GHOSTTY_POINT_TAG_SCREEN, &hit.start) != c.GHOSTTY_SUCCESS) continue;
            if (c.ghostty_terminal_point_from_grid_ref(self.term, &m.end, c.GHOSTTY_POINT_TAG_SCREEN, &hit.end) != c.GHOSTTY_SUCCESS) continue;
            next.appendAssumeCapacity(hit);
        }
        try self.replaceSearchHitsLocked(next.items);
    }

    /// Minimum monotonic interval between search refreshes triggered by ordinary terminal writes (#911).
    const search_sync_interval_ns: i128 = 100 * std.time.ns_per_ms;

    fn refreshSelectedHitLocked(self: *Pane) void {
        if (self.search == null) {
            self.setSearchHitLocked(null);
            return;
        }
        var match: c.GhosttySelection = .{};
        var hit: SearchHit = undefined;
        if (c.ghostty_search_get(self.search, c.GHOSTTY_SEARCH_DATA_SELECTED_MATCH, &match) == c.GHOSTTY_SUCCESS and
            c.ghostty_terminal_point_from_grid_ref(self.term, &match.start, c.GHOSTTY_POINT_TAG_SCREEN, &hit.start) == c.GHOSTTY_SUCCESS and
            c.ghostty_terminal_point_from_grid_ref(self.term, &match.end, c.GHOSTTY_POINT_TAG_SCREEN, &hit.end) == c.GHOSTTY_SUCCESS)
        {
            self.setSearchHitLocked(hit);
        } else {
            self.setSearchHitLocked(null);
        }
    }

    /// Refresh `search_hits` and any surviving `search_hit` while a search is live without
    /// scrolling the viewport or creating a new selection (#911). When `force` is false (ordinary
    /// output), throttled by `search_sync_ns` so a fast log does not feed on every write; a
    /// skipped write sets `search_sync_pending` so the next `find` or post-window sync catches up.
    fn syncSearchLocked(self: *Pane, force: bool) void {
        if (self.search == null) return;
        const now = monoNow();
        if (!force and self.search_sync_ns != 0 and now - self.search_sync_ns < search_sync_interval_ns) {
            self.search_sync_pending = true;
            return;
        }
        self.search_sync_ns = now;
        self.search_sync_pending = false;
        if (c.ghostty_search_feed(self.search) != c.GHOSTTY_SUCCESS) return;
        self.search_gen = self.generation();
        var status: c.GhosttySearchStatus = undefined;
        for (0..4) |_| {
            if (c.ghostty_search_tick(self.search, &status) != c.GHOSTTY_SUCCESS) break;
            if (status != c.GHOSTTY_SEARCH_STATUS_RUNNING) break;
        }
        // Refresh-only: update coordinates of an existing selection (or null when none survived)
        // and viewport hits without creating a selection, so the next `find` still reveals it.
        self.refreshSelectedHitLocked();
        self.refreshViewportHitsLocked() catch {};
    }

    fn syncSearchOnScrollLocked(self: *Pane) void {
        if (self.opt_search.active) {
            self.refreshOptViewportHitsLocked() catch {};
            return;
        }
        self.syncSearchLocked(true);
    }

    fn syncOptSearchOnWriteLocked(self: *Pane, screen_changed: bool) void {
        if (screen_changed) {
            const restored = self.opt_search.onScreenSwitch(self.gpa, self.activeScreenLocked());
            // A refused scan restores no primary segments into a highlight (#928).
            self.setSearchHitLocked(if (self.opt_search.limit_failed) null else restored);
            self.refreshOptViewportHitsLocked() catch {};
            return;
        }
        // Do not scan scrollback in the write path (#928): mark dirty so the next `find` catches up.
        self.opt_search.markDirty();
        self.search_sync_pending = true;
    }

    fn syncOptSearchOnResizeLocked(self: *Pane) void {
        self.opt_search.onResize(self.gpa);
        self.search_sync_pending = true;
        self.setSearchHitLocked(null);
        self.clearSearchHitsLocked();
    }

    fn refreshOptViewportHitsLocked(self: *Pane) !void {
        if (!self.opt_search.active or self.opt_search.invalid_pattern or self.opt_search.limit_failed) {
            self.clearSearchHitsLocked();
            return;
        }
        var next: std.ArrayList(SearchHit) = .empty;
        defer next.deinit(self.gpa);
        try self.opt_search.collectViewportHits(self.gpa, self.term, &next);
        try self.replaceSearchHitsLocked(next.items);
    }

    fn closeSearchLocked(self: *Pane) void {
        c.ghostty_search_free(self.search);
        self.search = null;
        self.opt_search.close(self.gpa);
        self.search_sync_ns = 0;
        self.search_sync_pending = false;
        self.setSearchHitLocked(null);
        self.clearSearchHitsLocked();
    }

    /// One bounded step on the current screen and its local history. Selection is
    /// independent of touch selection. `top_inset_px` reserves the top of the pane
    /// surface (for the floating search bar) when scrolling to reveal a match (#911).
    /// `options` is a bitmask of `search_opt_case` (1), `search_opt_regex` (2), and
    /// `search_opt_word` (4); 0 keeps libghostty-vt's default literal search (#928).
    /// Never retain Ghostty grid references after unlocking.
    pub fn find(self: *Pane, needle: []const u8, direction: i32, top_inset_px: f32, options: u32) !SearchResult {
        self.lock.lock();
        defer self.lock.unlock();
        // Choosing a match may scroll to it, also in a call that fails after it.
        defer self.noteScrollLocked(scrollbarOf(self.term));
        if (needle.len == 0) {
            self.closeSearchLocked();
            return .{};
        }
        const opts = options & SearchOptions.opt_mask;
        if (opts != 0) {
            return self.findWithOptionsLocked(needle, direction, top_inset_px, opts);
        }
        // Mask 0: tear down any custom options search and run libghostty-vt's default engine.
        if (self.opt_search.active) {
            self.opt_search.close(self.gpa);
            self.setSearchHitLocked(null);
            self.clearSearchHitsLocked();
        }
        if (self.search == null and c.ghostty_search_new(null, &self.search, self.term) != c.GHOSTTY_SUCCESS)
            return error.SearchUnavailable;
        const query: c.GhosttyString = .{ .ptr = needle.ptr, .len = needle.len };
        if (c.ghostty_search_set(self.search, c.GHOSTTY_SEARCH_OPT_NEEDLE, &query) != c.GHOSTTY_SUCCESS)
            return error.SearchUnavailable;
        var status: c.GhosttySearchStatus = undefined;
        _ = c.ghostty_search_get(self.search, c.GHOSTTY_SEARCH_DATA_STATUS, &status);
        if (self.search_gen != self.generation() or self.search_sync_pending or status == c.GHOSTTY_SEARCH_STATUS_FEED_REQUIRED) {
            if (c.ghostty_search_feed(self.search) != c.GHOSTTY_SUCCESS) return error.SearchUnavailable;
            self.search_gen = self.generation();
            self.search_sync_ns = monoNow();
            self.search_sync_pending = false;
        }
        for (0..4) |_| {
            if (c.ghostty_search_tick(self.search, &status) != c.GHOSTTY_SUCCESS) return error.SearchUnavailable;
            if (status != c.GHOSTTY_SEARCH_STATUS_RUNNING) break;
        }
        var count: usize = 0;
        var index: usize = 0;
        _ = c.ghostty_search_get(self.search, c.GHOSTTY_SEARCH_DATA_TOTAL_MATCHES, &count);
        const selected = c.ghostty_search_get(self.search, c.GHOSTTY_SEARCH_DATA_SELECTED_INDEX, &index) == c.GHOSTTY_SUCCESS;
        const navigate = count > 0 and (direction != 0 or !selected);
        if (navigate) {
            self.pointer_off = null; // the select moves the viewport: the rows are others now
            const result = if (direction < 0) c.ghostty_search_select_prev(self.search) else c.ghostty_search_select_next(self.search);
            if (result != c.GHOSTTY_SUCCESS and result != c.GHOSTTY_NO_VALUE) return error.SearchUnavailable;
        }
        var match: c.GhosttySelection = .{};
        var hit: SearchHit = undefined;
        var position: u32 = 0;
        if (c.ghostty_search_get(self.search, c.GHOSTTY_SEARCH_DATA_SELECTED_MATCH, &match) == c.GHOSTTY_SUCCESS and
            c.ghostty_terminal_point_from_grid_ref(self.term, &match.start, c.GHOSTTY_POINT_TAG_SCREEN, &hit.start) == c.GHOSTTY_SUCCESS and
            c.ghostty_terminal_point_from_grid_ref(self.term, &match.end, c.GHOSTTY_POINT_TAG_SCREEN, &hit.end) == c.GHOSTTY_SUCCESS)
        {
            self.setSearchHitLocked(hit);
            _ = c.ghostty_search_get(self.search, c.GHOSTTY_SEARCH_DATA_SELECTED_INDEX, &index);
            position = @intCast(index + 1);
            if (navigate) {
                self.revealSearchMatchLocked(&match.start, top_inset_px);
                if (self.copy_mode) {
                    // In copy mode the match is where the cursor goes, as if it had moved there.
                    var cursor = match;
                    cursor.start = self.glyphEdge(match.start, true) orelse match.start;
                    cursor.end = cursor.start;
                    self.copy_line_x = null;
                    self.setSelectionLocked(&cursor);
                }
                self.wake = true;
                self.lock.signal();
            }
        } else self.setSearchHitLocked(null);
        // `select_next`/`select_prev` and the top-inset adjustment can scroll the viewport after
        // the earlier feed; re-feed so `VIEWPORT_MATCHES` reflects the viewport actually shown.
        if (navigate) {
            if (c.ghostty_search_feed(self.search) != c.GHOSTTY_SUCCESS) return error.SearchUnavailable;
            self.search_sync_ns = monoNow();
            self.search_sync_pending = false;
            _ = c.ghostty_search_get(self.search, c.GHOSTTY_SEARCH_DATA_STATUS, &status);
            _ = c.ghostty_search_get(self.search, c.GHOSTTY_SEARCH_DATA_TOTAL_MATCHES, &count);
        }
        try self.refreshViewportHitsLocked();
        return .{ .count = @intCast(count), .position = position, .pending = status != c.GHOSTTY_SEARCH_STATUS_COMPLETE };
    }

    fn findWithOptionsLocked(self: *Pane, needle: []const u8, direction: i32, top_inset_px: f32, opts: u32) !SearchResult {
        if (self.search != null) {
            c.ghostty_search_free(self.search);
            self.search = null;
            self.search_sync_ns = 0;
            self.search_sync_pending = false;
        }
        const outcome = self.opt_search.step(
            self.gpa,
            self.term,
            self.generation(),
            self.activeScreenLocked(),
            needle,
            opts,
            direction,
        ) catch |err| {
            self.setSearchHitLocked(null);
            self.clearSearchHitsLocked();
            return err;
        };
        self.search_sync_pending = false;
        self.search_gen = self.generation();

        if (outcome.selected_hit) |hit| {
            self.setSearchHitLocked(hit);
            if (outcome.navigated) {
                self.pointer_off = null;
                self.scrollHitIntoViewportLocked(hit);
                if (self.gridRef(c.GHOSTTY_POINT_TAG_SCREEN, hit.start)) |start_ref| {
                    self.revealSearchMatchLocked(&start_ref, top_inset_px);
                    if (self.copy_mode) {
                        var cursor: c.GhosttySelection = .{
                            .start = self.glyphEdge(start_ref, true) orelse start_ref,
                            .end = undefined,
                            .rectangle = false,
                        };
                        cursor.end = cursor.start;
                        self.copy_line_x = null;
                        self.setSelectionLocked(&cursor);
                    }
                }
                self.wake = true;
                self.lock.signal();
            }
        } else {
            self.setSearchHitLocked(null);
        }
        try self.refreshOptViewportHitsLocked();
        return .{ .count = outcome.count, .position = outcome.position, .pending = outcome.pending };
    }

    /// Scroll the terminal viewport so `hit.start.y` is visible if it currently lies outside the
    /// viewport, matching libghostty-vt's `GHOSTTY_SEARCH_SCROLL_IF_NEEDED` policy (#928).
    fn scrollHitIntoViewportLocked(self: *Pane, hit: SearchHit) void {
        var bar: c.GhosttyTerminalScrollbar = .{};
        if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar) != c.GHOSTTY_SUCCESS) return;
        const row_y: u64 = hit.start.y;
        if (row_y < bar.offset or row_y >= bar.offset + bar.len) {
            _ = c.ghostty_terminal_scroll_viewport(self.term, .{
                .tag = c.GHOSTTY_TERMINAL_SCROLL_VIEWPORT_ROW,
                .value = .{ .row = @intCast(row_y) },
            });
        }
    }

    /// Scroll the viewport and pan offset so `ref` (a selected search match) lands visible and
    /// below the floating search bar (`top_inset_px`, #911).
    fn revealSearchMatchLocked(self: *Pane, ref: *const c.GhosttyGridRef, top_inset_px: f32) void {
        var start: c.GhosttyPointCoordinate = undefined;
        if (c.ghostty_terminal_point_from_grid_ref(self.term, ref, c.GHOSTTY_POINT_TAG_VIEWPORT, &start) != c.GHOSTTY_SUCCESS) return;
        const cell = self.cellSizeLocked();
        const inset_raw = if (std.math.isFinite(top_inset_px) and top_inset_px > 0) top_inset_px else 0;
        const cell_h: f32 = @floatFromInt(cell.h);
        const rows = self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS);
        const max_inset: f32 = if (self.surface_h > 0)
            @max(@as(f32, @floatFromInt(self.surface_h)) - cell_h, 0)
        else
            @as(f32, @floatFromInt(rows -| 1)) * cell_h;
        const inset = @min(inset_raw, max_inset);

        if (inset > self.pad and cell.h > 0) {
            const need_rows_f = @ceil((inset - self.pad) / cell_h);
            const min_vp_row: u32 = @min(@as(u32, @intFromFloat(need_rows_f)), rows -| 1);
            if (start.y < min_vp_row) {
                // Known tradeoff against the design sheet's "Keep clear" clause (#911): when
                // scrollback is empty (alternate-screen programs such as vim/less/htop, or a
                // fresh session) and the grid fits the surface, `bar.offset == 0` and
                // `clampPanBoundsLocked` clamps `pan_y` to `[0, max_y]`, so a match in the
                // bar's top rows cannot be pushed below the bar without resizing the PTY.
                var bar: c.GhosttyTerminalScrollbar = .{};
                if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar) == c.GHOSTTY_SUCCESS and bar.offset > 0) {
                    const shift: u64 = @min(bar.offset, @as(u64, min_vp_row - start.y));
                    _ = c.ghostty_terminal_scroll_viewport(self.term, .{
                        .tag = c.GHOSTTY_TERMINAL_SCROLL_VIEWPORT_ROW,
                        .value = .{ .row = @intCast(bar.offset - shift) },
                    });
                    _ = c.ghostty_terminal_point_from_grid_ref(self.term, ref, c.GHOSTTY_POINT_TAG_VIEWPORT, &start);
                }
            }
        }

        self.pan_x = revealCell(self.pan_x, self.pad, start.x, cell.w, self.surface_w);
        self.pan_y = revealCellWithInset(self.pan_y, self.pad, start.y, cell.h, self.surface_h, inset);
        self.clampPanLocked();
    }

    fn revealCell(offset: f32, pad: f32, index: u32, cell: u32, surface: u32) f32 {
        return revealCellWithInset(offset, pad, index, cell, surface, 0);
    }

    fn revealCellWithInset(offset: f32, pad: f32, index: u32, cell: u32, surface: u32, top_inset: f32) f32 {
        const size: f32 = @floatFromInt(cell);
        const start = pad + @as(f32, @floatFromInt(index)) * size;
        const inset = if (surface > 0)
            std.math.clamp(top_inset, 0, @max(@as(f32, @floatFromInt(surface)) - size, 0))
        else
            @max(top_inset, 0);
        return @min(start - inset, @max(offset, start + size - @as(f32, @floatFromInt(surface))));
    }

    /// Selection-only copy. Both the existence check and formatting use the
    /// same locked terminal snapshot, so a disappearing range never copies the screen.
    pub fn selectedText(self: *Pane, gpa: std.mem.Allocator) ![]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        var sel: c.GhosttySelection = .{};
        if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SELECTION, &sel) != c.GHOSTTY_SUCCESS) return gpa.alloc(u8, 0);
        // A line gesture's selection keeps the trailing spaces a program wrote in 1.1.0, and
        // upstream trims them in its clipboard by default. Trim that case only: a word or drag
        // selection keeps the blanks the person chose, and the range test pins one (#891).
        return self.formatTextLocked(gpa, &sel, self.line_selected);
    }

    /// Selected text, or the visible screen text when nothing is selected. Caller frees.
    pub fn copyText(self: *Pane, gpa: std.mem.Allocator) ![]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        var sel: c.GhosttySelection = .{};
        const selected = c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SELECTION, &sel) == c.GHOSTTY_SUCCESS;
        return self.formatTextLocked(gpa, if (selected) &sel else null, true);
    }

    fn visibleAxis(origin: f32, pixels: u32, cell: u32, count: u16) ?[2]u16 {
        const size: f32 = @floatFromInt(cell);
        const first = @max(0, @floor(-origin / size));
        const end = @min(@as(f32, @floatFromInt(count)), @ceil((@as(f32, @floatFromInt(pixels)) - origin) / size));
        if (pixels == 0 or first >= end) return null;
        return .{ @intFromFloat(first), @intFromFloat(end - 1) };
    }

    /// The cells intersecting the surface, independent of the touch selection.
    pub fn viewportText(self: *Pane, gpa: std.mem.Allocator) ![]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        const origin = self.originLocked();
        const cell = self.cellSizeLocked();
        const cols = self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS);
        const x = visibleAxis(origin.x, self.surface_w, cell.w, cols) orelse return gpa.alloc(u8, 0);
        const y = visibleAxis(origin.y, self.surface_h, cell.h, self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS)) orelse return gpa.alloc(u8, 0);
        const end_col = @as(usize, x[1]) + 1;
        const full_width = x[0] == 0 and end_col == cols;
        var text: std.ArrayList(u8) = .empty;
        defer text.deinit(gpa);
        for (y[0]..@as(usize, y[1]) + 1) |row| {
            var ref: c.GhosttyGridRef = .{};
            // A wide glyph can start one cell to the left and still intersect the surface.
            for (x[0] -| 1..end_col) |col| {
                const point: c.GhosttyPoint = .{ .tag = c.GHOSTTY_POINT_TAG_VIEWPORT, .value = .{ .coordinate = .{ .x = @intCast(col), .y = @intCast(row) } } };
                if (c.ghostty_terminal_grid_ref(self.term, point, &ref) != c.GHOSTTY_SUCCESS) return error.FormatFailed;
                var raw: c.GhosttyCell = undefined;
                var wide: c.GhosttyCellWide = undefined;
                if (c.ghostty_grid_ref_cell(&ref, &raw) != c.GHOSTTY_SUCCESS or
                    c.ghostty_cell_get(raw, c.GHOSTTY_CELL_DATA_WIDE, &wide) != c.GHOSTTY_SUCCESS) return error.FormatFailed;
                const width: usize = switch (wide) {
                    c.GHOSTTY_CELL_WIDE_NARROW => 1,
                    c.GHOSTTY_CELL_WIDE_WIDE => 2,
                    else => continue, // A spacer has no glyph of its own.
                };
                const visible_width = @min(col + width, end_col) - @max(col, x[0]);
                if (visible_width == 0) continue;
                var style: c.GhosttyStyle = undefined;
                if (c.ghostty_grid_ref_style(&ref, &style) != c.GHOSTTY_SUCCESS) return error.FormatFailed;
                if (style.flags & c.GHOSTTY_STYLE_FLAG_INVISIBLE != 0) {
                    try text.appendNTimes(gpa, ' ', visible_width);
                } else {
                    try appendCellText(gpa, &text, &ref);
                }
            }
            if (full_width and row < y[1]) {
                var raw_row: c.GhosttyRow = undefined;
                var wraps: bool = false;
                if (c.ghostty_grid_ref_row(&ref, &raw_row) != c.GHOSTTY_SUCCESS or
                    c.ghostty_row_get(raw_row, c.GHOSTTY_ROW_DATA_WRAP, &wraps) != c.GHOSTTY_SUCCESS) return error.FormatFailed;
                if (wraps) continue;
            }
            text.shrinkRetainingCapacity(std.mem.trimEnd(u8, text.items, " ").len);
            if (row < y[1]) try text.append(gpa, '\n');
        }
        text.shrinkRetainingCapacity(std.mem.trimEnd(u8, text.items, "\n").len);
        return text.toOwnedSlice(gpa);
    }

    fn appendCellText(gpa: std.mem.Allocator, text: *std.ArrayList(u8), ref: *const c.GhosttyGridRef) !void {
        var stack: [8]u32 = undefined;
        var points: []u32 = &stack;
        var count: usize = 0;
        var result = c.ghostty_grid_ref_graphemes(ref, points.ptr, points.len, &count);
        if (result == c.GHOSTTY_OUT_OF_SPACE) {
            points = try gpa.alloc(u32, count);
            result = c.ghostty_grid_ref_graphemes(ref, points.ptr, points.len, &count);
        }
        defer if (points.ptr != &stack) gpa.free(points);
        if (result != c.GHOSTTY_SUCCESS) return error.FormatFailed;
        if (count == 0) return text.append(gpa, ' ');
        for (points[0..count]) |cp| {
            var utf8: [4]u8 = undefined;
            const len = try std.unicode.utf8Encode(@intCast(cp), &utf8);
            try text.appendSlice(gpa, utf8[0..len]);
        }
    }

    fn formatTextLocked(self: *Pane, gpa: std.mem.Allocator, selection: ?*c.GhosttySelection, trim: bool) ![]u8 {
        var f: c.GhosttyFormatter = null;
        if (c.ghostty_formatter_terminal_new(null, &f, self.term) != c.GHOSTTY_SUCCESS) return error.OutOfMemory;
        defer c.ghostty_formatter_free(f);
        const fmt: c.GhosttyFormatterFormat = c.GHOSTTY_FORMATTER_FORMAT_PLAIN;
        const yes = true;
        _ = c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_EMIT, &fmt);
        _ = c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_UNWRAP, &yes);
        _ = c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_TRIM, &trim);
        if (selection) |sel| {
            if (c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_SELECTION, sel) != c.GHOSTTY_SUCCESS) return error.FormatFailed;
        }
        var need: usize = 0;
        const r = c.ghostty_formatter_format_buf(f, null, 0, &need);
        if (r == c.GHOSTTY_SUCCESS) return gpa.alloc(u8, 0);
        if (r != c.GHOSTTY_OUT_OF_SPACE) return error.FormatFailed;
        const out = try gpa.alloc(u8, need);
        errdefer gpa.free(out);
        var n: usize = 0;
        if (c.ghostty_formatter_format_buf(f, out.ptr, out.len, &n) != c.GHOSTTY_SUCCESS) return error.FormatFailed;
        if (n < out.len) return gpa.realloc(out, n);
        return out;
    }

    /// The link under the surface point (x, y): an OSC 8 hyperlink, else a URL or path in the
    /// text of the logical line there (the rows a soft wrap joined).
    pub fn linkAt(self: *Pane, gpa: std.mem.Allocator, x: f32, y: f32) !?Link {
        self.lock.lock();
        defer self.lock.unlock();
        return self.linkAtLocked(gpa, x, y);
    }

    /// Underline the link under (x, y) until `unmarkLink`; false when there is none.
    pub fn markLink(self: *Pane, x: f32, y: f32) bool {
        self.lock.lock();
        defer self.lock.unlock();
        const link = (self.linkAtLocked(self.gpa, x, y) catch null) orelse {
            self.setLinkMarkLocked(null);
            return false;
        };
        defer link.deinit(self.gpa);
        self.setLinkMarkLocked(.{ .start = link.start, .end = link.end });
        return true;
    }

    pub fn unmarkLink(self: *Pane) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.setLinkMarkLocked(null);
    }

    fn setLinkMarkLocked(self: *Pane, mark: ?SearchHit) void {
        if (std.meta.eql(self.link_mark, mark)) return;
        self.link_mark = mark;
        self.force_full = true;
        self.wake = true;
        self.lock.signal();
    }

    /// Rows of a logical line read around a tap, each way. A link that runs on past them is no
    /// link: a cut one would open somewhere else (an OAuth URL is 700 bytes, 16 rows on a phone).
    const link_rows: u32 = 64;

    /// One glyph of a logical line: where its text starts and where it is.
    const LineCell = struct { offset: usize, at: c.GhosttyPointCoordinate };

    fn linkAtLocked(self: *Pane, gpa: std.mem.Allocator, x: f32, y: f32) !?Link {
        const hit = self.hitLocked(x, y, false) orelse return null;
        const tapped = self.glyphEdge(hit, true) orelse return null;
        const at = self.coordinate(&tapped, c.GHOSTTY_POINT_TAG_SCREEN) orelse return null;

        var top = at.y;
        while (top > 0 and at.y - top < link_rows and self.rowWraps(top - 1)) top -= 1;
        const cut_top = top > 0 and self.rowWraps(top - 1);
        var bottom = at.y;
        while (bottom - at.y < link_rows and self.rowWraps(bottom)) bottom += 1;
        const cut_bottom = self.rowWraps(bottom);

        var text: std.ArrayList(u8) = .empty;
        defer text.deinit(gpa);
        var cells: std.ArrayList(LineCell) = .empty;
        defer cells.deinit(gpa);
        var tapped_index: ?usize = null;
        const cols = self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS);
        var row = top;
        while (row <= bottom) : (row += 1) {
            for (0..cols) |col| {
                const pt: c.GhosttyPointCoordinate = .{ .x = @intCast(col), .y = row };
                var ref = self.gridRef(c.GHOSTTY_POINT_TAG_SCREEN, pt) orelse break;
                var raw: c.GhosttyCell = undefined;
                var wide: c.GhosttyCellWide = undefined;
                if (c.ghostty_grid_ref_cell(&ref, &raw) != c.GHOSTTY_SUCCESS or
                    c.ghostty_cell_get(raw, c.GHOSTTY_CELL_DATA_WIDE, &wide) != c.GHOSTTY_SUCCESS) return null;
                if (wide == c.GHOSTTY_CELL_WIDE_SPACER_TAIL or wide == c.GHOSTTY_CELL_WIDE_SPACER_HEAD) continue;
                if (pt.x == at.x and pt.y == at.y) tapped_index = cells.items.len;
                try cells.append(gpa, .{ .offset = text.items.len, .at = pt });
                try appendCellText(gpa, &text, &ref);
            }
        }
        const index = tapped_index orelse return null;

        // A hyperlink a program set on the cells comes first: its target can differ from its text.
        const uri = try cellUri(gpa, &tapped);
        defer gpa.free(uri);
        if (uri.len > 0) {
            var first = index;
            while (first > 0 and try self.sameUri(gpa, cells.items[first - 1].at, uri)) first -= 1;
            var last = index;
            while (last + 1 < cells.items.len and try self.sameUri(gpa, cells.items[last + 1].at, uri)) last += 1;
            // What the person reads on those cells, without the blanks around it. A link that
            // runs on past the rows read here is cut, so it does not show its target either.
            const text_end = if (last + 1 < cells.items.len) cells.items[last + 1].offset else text.items.len;
            const label = std.mem.trim(u8, text.items[cells.items[first].offset..text_end], " ");
            return .{
                .kind = Links.classify(uri),
                .target = try gpa.dupe(u8, uri),
                .set = true,
                .shown = std.mem.eql(u8, label, uri),
                .start = cells.items[first].at,
                .end = cells.items[last].at,
            };
        }

        const m = Links.find(text.items, cells.items[index].offset) orelse return null;
        if ((cut_top and m.start == 0) or (cut_bottom and m.end == text.items.len)) return null;
        const target = text.items[m.start..m.target_end];
        return .{
            .kind = m.kind,
            .target = if (m.scheme_missing) try std.mem.concat(gpa, u8, &.{ "http://", target }) else try gpa.dupe(u8, target),
            .line = m.line,
            .col = m.col,
            .start = cells.items[cellOf(cells.items, m.start)].at,
            .end = cells.items[cellOf(cells.items, m.end - 1)].at,
        };
    }

    /// The glyph whose text holds byte `offset` of the line.
    fn cellOf(cells: []const LineCell, offset: usize) usize {
        var i: usize = 0;
        while (i + 1 < cells.len and cells[i + 1].offset <= offset) i += 1;
        return i;
    }

    fn rowWraps(self: *Pane, y: u32) bool {
        const ref = self.gridRef(c.GHOSTTY_POINT_TAG_SCREEN, .{ .x = 0, .y = y }) orelse return false;
        var raw_row: c.GhosttyRow = undefined;
        var wraps = false;
        if (c.ghostty_grid_ref_row(&ref, &raw_row) != c.GHOSTTY_SUCCESS or
            c.ghostty_row_get(raw_row, c.GHOSTTY_ROW_DATA_WRAP, &wraps) != c.GHOSTTY_SUCCESS) return false;
        return wraps;
    }

    /// The OSC 8 URI of a cell, or empty when it has none. Caller frees.
    fn cellUri(gpa: std.mem.Allocator, ref: *const c.GhosttyGridRef) ![]u8 {
        var len: usize = 0;
        if (c.ghostty_grid_ref_hyperlink_uri(ref, null, 0, &len) != c.GHOSTTY_OUT_OF_SPACE) return gpa.alloc(u8, 0);
        const uri = try gpa.alloc(u8, len);
        errdefer gpa.free(uri);
        if (c.ghostty_grid_ref_hyperlink_uri(ref, uri.ptr, uri.len, &len) != c.GHOSTTY_SUCCESS or len != uri.len) {
            gpa.free(uri);
            return gpa.alloc(u8, 0);
        }
        return uri;
    }

    fn sameUri(self: *Pane, gpa: std.mem.Allocator, at: c.GhosttyPointCoordinate, uri: []const u8) !bool {
        const ref = self.gridRef(c.GHOSTTY_POINT_TAG_SCREEN, at) orelse return false;
        var len: usize = 0;
        if (c.ghostty_grid_ref_hyperlink_uri(&ref, null, 0, &len) != c.GHOSTTY_OUT_OF_SPACE or len != uri.len) return false;
        const other = try cellUri(gpa, &ref);
        defer gpa.free(other);
        return std.mem.eql(u8, other, uri);
    }

    /// True when the terminal has a selection, which `copyText` then copies. Without one it
    /// copies the screen, so its text cannot tell the two apart.
    pub fn hasSelection(self: *Pane) bool {
        self.lock.lock();
        defer self.lock.unlock();
        var sel: c.GhosttySelection = .{};
        return c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SELECTION, &sel) == c.GHOSTTY_SUCCESS;
    }

    /// End the selection, if there is one: `copyText` copies the screen again.
    pub fn clearSelection(self: *Pane) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.setSelectionLocked(null);
    }

    pub fn bracketedPaste(self: *Pane) bool {
        self.lock.lock();
        defer self.lock.unlock();
        var query: c.GhosttyTerminalModeConfig = .{ .mode = c.ghostty_mode_new(2004, false), .value = false };
        return c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_MODE, &query) == c.GHOSTTY_SUCCESS and query.value;
    }

    /// A cell of the live screen under a surface point, with the size of the grid it is in
    /// (#1394): a file browser's row menu is asked about the cell, and the size tells whether
    /// the grid is still the one the gesture met.
    pub const LiveCell = struct {
        x: u16,
        y: u16,
        cols: u16,
        rows: u16,

        pub fn eql(a: LiveCell, b: LiveCell) bool {
            return a.x == b.x and a.y == b.y and a.cols == b.cols and a.rows == b.rows;
        }
    };

    /// The cell under the surface point (x, y) with its grid's size, whatever takes the mouse
    /// (#1394): where a long press on a file browser's row is. Null for a point that is not
    /// finite, in the margin or past the grid, and while the surface shows history instead of
    /// the live bottom.
    pub fn liveCell(self: *Pane, x: f32, y: f32) ?LiveCell {
        self.lock.lock();
        defer self.lock.unlock();
        return self.liveCellLocked(x, y);
    }

    /// The cell under the surface point (x, y) when the program in the terminal takes the mouse:
    /// a tap there is its click. Null in the margin, when the program does not take the mouse,
    /// and while the surface shows history instead of the live bottom.
    pub fn mouseCell(self: *Pane, x: f32, y: f32) ?struct { x: u16, y: u16 } {
        self.lock.lock();
        defer self.lock.unlock();
        var mouse = false;
        _ = c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_MOUSE_TRACKING, &mouse);
        if (!mouse) return null;
        const cell = self.liveCellLocked(x, y) orelse return null;
        return .{ .x = cell.x, .y = cell.y };
    }

    /// The cell under the surface point (x, y), with the grid's size, while the surface shows
    /// the live bottom of the screen. Null for a point that is not finite, in the margin or past
    /// the grid, and scrolled back: the program counts rows from the live bottom of the screen,
    /// so the rows on the surface are older ones then, and a click would land on the wrong row.
    /// Caller holds the lock.
    fn liveCellLocked(self: *Pane, x: f32, y: f32) ?LiveCell {
        if (!std.math.isFinite(x) or !std.math.isFinite(y)) return null;
        var scroll: c.GhosttyTerminalScrollbar = .{};
        if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &scroll) == c.GHOSTTY_SUCCESS and
            scroll.offset + scroll.len < scroll.total) return null;
        const o = self.originLocked();
        const cs = self.cellSizeLocked();
        const col = @floor((x - o.x) / @as(f32, @floatFromInt(cs.w)));
        const row = @floor((y - o.y) / @as(f32, @floatFromInt(cs.h)));
        const cols: f32 = @floatFromInt(self.termU16(c.GHOSTTY_TERMINAL_DATA_COLS));
        const rows: f32 = @floatFromInt(self.termU16(c.GHOSTTY_TERMINAL_DATA_ROWS));
        if (col < 0 or col >= cols or row < 0 or row >= rows) return null;
        return .{ .x = @intFromFloat(col), .y = @intFromFloat(row), .cols = @intFromFloat(cols), .rows = @intFromFloat(rows) };
    }

    /// Called by the renderer with the lock held, for an image the frame draws over the cells at
    /// ([col], [row]) of the viewport, [cols] × [rows] of them: a tap on those cells opens it
    /// (`imageAt`). A placement the storage gives no place of its own ([anchored]: a run of
    /// placeholder cells, or one relative to another) is remembered by the row of the document it
    /// shows on, as its place in the pane's list, each time it shows whole (`Images.Anchor`).
    pub fn noteImageLocked(self: *Pane, key: Images.Key, placement: u32, col: i32, row: i32, cols: u32, rows: u32, above: bool, anchored: bool) !void {
        try self.image_hits.append(self.gpa, .{ .key = key, .col = col, .row = row, .cols = cols, .rows = rows, .above = above });
        if (!anchored or row < 0) return;
        const sc = Images.scroll(self.term);
        var now: Images.Anchor = .{
            .generation = key.generation,
            .row = Images.documentRow(sc, row),
            .total = @intCast(@max(sc.total, 0)),
            .screen_top = sc.total - sc.len,
            .seq = self.image_anchor_seq,
            .frame = self.image_frame,
        };
        const k: Images.AnchorKey = .{ .id = key.id, .placement = placement };
        if (self.image_anchors.getPtr(k)) |kept| {
            // Where it shows is now, and the order of its first sight stays. Its runs come one by
            // one in a frame and scroll together: the topmost of them is its place.
            now.seq = kept.seq;
            if (kept.frame == self.image_frame) now.row = @min(kept.row, now.row);
            kept.* = now;
            return;
        }
        if (self.image_anchors.count() >= Images.anchors_max) {
            // The oldest first sight goes.
            var oldest_seq: u64 = std.math.maxInt(u64);
            var oldest: ?Images.AnchorKey = null;
            var it = self.image_anchors.iterator();
            while (it.next()) |e| if (e.value_ptr.seq < oldest_seq) {
                oldest_seq = e.value_ptr.seq;
                oldest = e.key_ptr.*;
            };
            if (oldest) |o| _ = self.image_anchors.remove(o);
        }
        try self.image_anchors.put(self.gpa, k, now);
        self.image_anchor_seq += 1;
    }

    /// Called by the renderer with the lock held, as a frame's images are placed: the document may
    /// have lost rows since the frame before (a scrollback erase). What an anchor stood on in the
    /// history is gone then; what stood on the live screen keeps its cells, numbered from the
    /// screen's top now. Each anchor learns the document as it is, for the next such loss.
    pub fn settleImageAnchorsLocked(self: *Pane) void {
        self.image_frame += 1;
        if (self.image_anchors.count() == 0) return;
        const sc = Images.scroll(self.term);
        var gone: [16]Images.AnchorKey = undefined;
        while (true) {
            var n: usize = 0;
            var it = self.image_anchors.iterator();
            while (it.next()) |e| {
                const a = e.value_ptr;
                if (sc.total < a.total) {
                    const lost = a.total - sc.total;
                    if (a.row < a.screen_top or lost > a.row) {
                        gone[n] = e.key_ptr.*;
                        n += 1;
                        if (n == gone.len) break;
                        continue;
                    }
                    a.row -= lost;
                }
                a.total = sc.total;
                a.screen_top = sc.total - sc.len;
            }
            if (n == 0) return;
            for (gone[0..n]) |k| _ = self.image_anchors.remove(k);
        }
    }

    /// The image the last frame drew over the surface point (x, y), for the viewer to open. Where
    /// two cover a cell, the one the frame drew last: the images above the text after all the ones
    /// below, and in each group the one the terminal reports later. Null in a margin, on no image,
    /// and before a frame drew.
    pub fn imageAt(self: *Pane, x: f32, y: f32) ?Images.Key {
        self.lock.lock();
        defer self.lock.unlock();
        if (!std.math.isFinite(x) or !std.math.isFinite(y) or self.image_hits.items.len == 0) return null;
        const o = self.originLocked();
        const cs = self.cellSizeLocked();
        const col = @floor((x - o.x) / @as(f32, @floatFromInt(cs.w)));
        const row = @floor((y - o.y) / @as(f32, @floatFromInt(cs.h)));
        if (!(col >= 0 and col < 1e9) or !(row >= 0 and row < 1e9)) return null;
        const c0: i64 = @intFromFloat(col);
        const r0: i64 = @intFromFloat(row);
        var best: ?Images.Hit = null;
        for (self.image_hits.items) |h| {
            const left: i64 = h.col;
            const top: i64 = h.row;
            if (!(c0 >= left and c0 < left + h.cols and r0 >= top and r0 < top + h.rows)) continue;
            const kept = best orelse {
                best = h;
                continue;
            };
            // Above the text beats below it; otherwise the later of the frame's list.
            if (h.above or !kept.above) best = h;
        }
        return if (best) |b| b.key else null;
    }

    /// The pane's images in the viewer's order (`Images.list`). The caller frees the list.
    pub fn imageList(self: *Pane, gpa: std.mem.Allocator) !Images.List {
        self.lock.lock();
        defer self.lock.unlock();
        return Images.list(gpa, self.term, &self.image_anchors);
    }

    /// The pixels of the image [key] as the storage keeps them, copied out under the lock: the
    /// storage may let them go at the next write. What `Images.rgba` makes the app's pixels from,
    /// off the lock. Null when the storage no longer holds that image and generation. The caller
    /// frees `src`.
    pub fn imageRaw(self: *Pane, gpa: std.mem.Allocator, key: Images.Key) !?Images.Raw {
        self.lock.lock();
        defer self.lock.unlock();
        var kg: c.GhosttyKittyGraphics = null;
        if (c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_KITTY_GRAPHICS, @ptrCast(&kg)) != c.GHOSTTY_SUCCESS) return null;
        const image = c.ghostty_kitty_graphics_image(kg, key.id) orelse return null;
        var held: u64 = 0;
        _ = c.ghostty_kitty_graphics_image_get(image, c.GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_GENERATION, &held);
        if (held != key.generation) return null;
        var px: c.GhosttyString = .{};
        if (c.ghostty_kitty_graphics_image_get(image, c.GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_PIXELS, &px) != c.GHOSTTY_SUCCESS) return null;
        var raw: Images.Raw = .{ .src = &.{}, .w = 0, .h = 0, .format = 0 };
        _ = c.ghostty_kitty_graphics_image_get(image, c.GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_WIDTH, &raw.w);
        _ = c.ghostty_kitty_graphics_image_get(image, c.GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_HEIGHT, &raw.h);
        _ = c.ghostty_kitty_graphics_image_get(image, c.GHOSTTY_KITTY_GRAPHICS_IMAGE_DATA_FORMAT, &raw.format);
        if (raw.w == 0 or raw.h == 0 or px.ptr == null) return null;
        raw.src = try gpa.dupe(u8, px.ptr[0..px.len]);
        return raw;
    }

    /// Encode an Android key event with libghostty-vt's key encoder using the
    /// terminal's current modes. `key_code` is 0 for a character typed without a key.
    /// action: 0 down, 1 up, 2 repeat.
    pub fn encodeKey(self: *Pane, out: []u8, key_code: i32, meta_state: i32, unicode: u32, action: u8) []const u8 {
        return self.encodeEvent(out, key_code, meta_state, unicode, 0, action);
    }

    /// `encodeKey` for a key event, whose key types `plain` with Ctrl, Alt and Meta let go (`Keys.eventChar`). 0 for
    /// a character that came without one.
    pub fn encodeEvent(self: *Pane, out: []u8, key_code: i32, meta_state: i32, event_char: u32, plain: u32, action: u8) []const u8 {
        const unicode = Keys.eventChar(meta_state, event_char, plain);
        self.lock.lock();
        defer self.lock.unlock();
        _ = c.ghostty_key_encoder_set_from_terminal(self.encoder, self.term);
        // `set_from_terminal` resets win32-input-mode to false even when the
        // terminal has mode 9001 set; enable it here when the program asked for
        // it (#901). Kitty keyboard flags still take precedence inside the encoder.
        const win32 = self.modeEnabled(9001);
        if (win32) {
            const on = true;
            _ = c.ghostty_key_encoder_set(self.encoder, c.GHOSTTY_KEY_ENCODER_OPT_WIN32_INPUT, &on);
        }
        var kitty_flags: c.GhosttyKittyKeyFlags = 0;
        _ = c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_KITTY_KEYBOARD_FLAGS, &kitty_flags);
        // AltGr is no modifier to the program (#1327). Its Alt is taken out, not marked consumed as Shift is below:
        // the encoder still tells a consumed one in a release, under Kitty's report-all and modifyOtherKeys 2, and
        // in a win32 record.
        const meta = if (Keys.altGrTyped(meta_state, unicode)) meta_state & ~Keys.META_ALT_ON else meta_state;
        const ev = self.key_event;
        _ = c.ghostty_key_event_set_action(ev, Keys.mapAction(action));

        // Keep text_buf in the outer scope: ghostty_key_event_set_utf8 borrows its pointer
        // until ghostty_key_encoder_encode returns.
        var text_buf: [4]u8 = undefined;
        if (Keys.deadCombining(unicode)) |combining| {
            // Neither Android nor pinned libghostty-vt 1.1.0 defines dead-key enum values.
            // Report the dead key as unidentified with the combining diacritic as its
            // unshifted code point (CSI <cp> u under Kitty) and no UTF-8 text. Outside
            // Kitty mode, mark the event composing so legacy and win32-input-mode emit
            // nothing before the composed letter arrives (#910).
            _ = c.ghostty_key_event_set_key(ev, c.GHOSTTY_KEY_UNIDENTIFIED);
            _ = c.ghostty_key_event_set_mods(ev, Keys.mapMods(meta));
            _ = c.ghostty_key_event_set_unshifted_codepoint(ev, combining);
            _ = c.ghostty_key_event_set_composing(ev, kitty_flags == 0);
            _ = c.ghostty_key_event_set_utf8(ev, .{ .ptr = null, .len = 0 });
            _ = c.ghostty_key_event_set_consumed_mods(ev, 0);
        } else {
            // Text the key produces. Android reports the shifted character in `unicode`
            // (0 for control/function keys and usually for Ctrl combinations).
            const char = Keys.typedChar(key_code, meta, unicode);
            var text: []const u8 = &.{};
            if (char >= 0x20 and char != 0x7f and char <= 0x10FFFF) {
                const cp: u21 = @intCast(char);
                if (std.unicode.utf8CodepointSequenceLength(cp)) |len| {
                    _ = std.unicode.utf8Encode(cp, &text_buf) catch 0;
                    text = text_buf[0..len];
                } else |_| {}
            }
            // A Ctrl chord the encoder has no byte for: xterm's (#1339). modifyOtherKeys 2 tells a chord by its
            // character, so there the encoder only needs one.
            if (kitty_flags == 0 and !win32) if (Keys.ctrlChar(key_code, meta, char, plain)) |typed| {
                var other_keys = false;
                _ = c.ghostty_terminal_get(self.term, c.GHOSTTY_TERMINAL_DATA_MODIFY_OTHER_KEYS_STATE_2, @ptrCast(&other_keys));
                const alt = meta & Keys.META_ALT_ON != 0;
                if (!other_keys) {
                    if (action == 1) return out[0..0];
                    const bytes = [_]u8{ 0x1B, Keys.ctrlByte(typed) };
                    const sent: []const u8 = if (alt) &bytes else bytes[1..];
                    @memcpy(out[0..sent.len], sent);
                    return out[0..sent.len];
                }
                // With Alt it has written ESC and the key all along.
                if (text.len == 0 and !alt) {
                    text_buf[0] = typed;
                    text = text_buf[0..1];
                }
            };
            // A character typed without a key goes with the one that types it (#1326): Kitty's protocol and win32
            // records name the key, and with none the encoder writes the character alone, its modifiers lost. Legacy
            // goes by the character, and asks for the key only when it types no text, as Enter does, and for a letter,
            // whose capital without a key would be no control character: Ctrl+Ｃ is Ctrl+C.
            const letter = char < 0x80 and std.ascii.isAlphabetic(@intCast(char));
            const by_key = kitty_flags != 0 or win32 or text.len == 0 or letter;
            const chord: Keys.Chord = (if (key_code == 0 and by_key) Keys.chordOf(char, meta) else null) orelse
                .{ .code = key_code, .unshifted = Keys.mapKey(key_code).unshifted, .meta = meta };
            const mods = Keys.mapMods(chord.meta);
            _ = c.ghostty_key_event_set_key(ev, Keys.mapKey(chord.code).key);
            _ = c.ghostty_key_event_set_mods(ev, mods);
            _ = c.ghostty_key_event_set_unshifted_codepoint(ev, chord.unshifted);
            _ = c.ghostty_key_event_set_composing(ev, false);
            _ = c.ghostty_key_event_set_utf8(ev, .{ .ptr = if (text.len > 0) text.ptr else null, .len = text.len });
            // Shift was used to produce the text, so the encoder must not report it again.
            const consumed: c.GhosttyMods = if (text.len > 0) mods & @as(c.GhosttyMods, @intCast(c.GHOSTTY_MODS_SHIFT)) else 0;
            _ = c.ghostty_key_event_set_consumed_mods(ev, consumed);
        }
        var n: usize = 0;
        if (c.ghostty_key_encoder_encode(self.encoder, ev, out.ptr, out.len, &n) != c.GHOSTTY_SUCCESS) return out[0..0];
        return out[0..n];
    }
};
