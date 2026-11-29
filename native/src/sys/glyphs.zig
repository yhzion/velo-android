//! `pane.GlyphSource` over `CoreListener.rasterizeGlyph([BZZIII)[B`. Kotlin draws the
//! glyph with Android fonts and returns a 4-byte little-endian header (`w: u16`, `offset_x: i16`)
//! followed by tightly packed pixels: A8 coverage (len == w*h) or premultiplied RGBA8888
//! (len == w*h*4), where `w` may exceed one cell wide for horizontal overhang (#352) and
//! `h` is the cell height.
const std = @import("std");
const pane = @import("pane");
const jni = @import("jni.zig");
const c = jni.c;

pub const header_bytes: usize = 4;

const gpa = std.heap.c_allocator;

/// Holds each render thread's pixel buffer; the destructor frees it when the thread exits.
var buffer_key: std.c.pthread_key_t = undefined;

/// What the app's rasterizer drew, for every core's panes: the app has one rasterizer and one
/// font, whatever remote a core shows. Lives as long as the library.
var shared: pane.GlyphCache = undefined;

/// Call once from `JNI_OnLoad`, before any pane exists.
pub fn init() void {
    _ = std.c.pthread_key_create(&buffer_key, freeThreadBuffer);
    shared = .init(gpa, pane.GlyphCache.default_cap);
}

fn freeThreadBuffer(value: *anyopaque) callconv(.c) void {
    const buffer: *std.ArrayList(u8) = @ptrCast(@alignCast(value));
    buffer.deinit(gpa);
    gpa.destroy(buffer);
}

fn threadBuffer() ?*std.ArrayList(u8) {
    if (std.c.pthread_getspecific(buffer_key)) |value| return @ptrCast(@alignCast(value));
    const buffer = gpa.create(std.ArrayList(u8)) catch return null;
    buffer.* = .empty;
    if (std.c.pthread_setspecific(buffer_key, buffer) != 0) {
        gpa.destroy(buffer);
        return null;
    }
    return buffer;
}

/// The source of every pane of one core. It has an allocation of its own and lives until its last
/// holder lets go (`refs`, #178): jni.zig's `Handle`, and the link of each render thread that can
/// call it (`pane.RenderLink`). A render thread its pane gave up (#159) may be anywhere in
/// `rasterize` when a disconnect frees the `Handle`. Before `CallObjectMethodA` the call reads
/// `listener` and `rasterize_glyph`, and it gets there through `jni.attach`, `PushLocalFrame`
/// and `NewByteArray`, which can wait for a GC or for ART to suspend the thread. After it the
/// call touches only `env`, the result and the thread's own buffer. The thread's link keeps
/// the source and its listener reference valid until the thread ends, and the thread asks for
/// no further glyph once given up (`Renderer.drawMissing`).
pub const Glyphs = struct {
    refs: pane.GlyphSource.Refs = .{ .free = free },
    /// This source's own global reference to the CoreListener, apart from the `Handle`'s.
    listener: c.jobject,
    rasterize_glyph: c.jmethodID,

    /// With one reference, its owner's.
    pub fn create(env: jni.Env, listener: c.jobject) !*Glyphs {
        const global = jni.newGlobalRef(env, listener) orelse return error.OutOfMemory;
        errdefer jni.deleteGlobalRef(env, global);
        const self = try gpa.create(Glyphs);
        errdefer gpa.destroy(self);
        self.* = .{
            .listener = global,
            .rasterize_glyph = try jni.methodId(env, global, "rasterizeGlyph", "([BZZIII)[B"),
        };
        return self;
    }

    pub fn source(self: *Glyphs) pane.GlyphSource {
        return .{ .ctx = self, .rasterize = rasterize, .cache = &shared, .refs = &self.refs };
    }

    /// The last holder's drop, on its own thread: it may be a render thread its pane gave up.
    /// `jni.attach` gives any thread its env.
    fn free(refs: *pane.GlyphSource.Refs) void {
        const self: *Glyphs = @fieldParentPtr("refs", refs);
        if (jni.attach()) |env| {
            jni.deleteGlobalRef(env, self.listener);
        } else jni.log(.warn, "glyph source freed without a JNIEnv: its listener reference stays", .{});
        gpa.destroy(self);
    }

    /// Runs on a pane's render thread, on atlas misses only. The returned pixels stay
    /// valid until the next call on the same thread.
    fn rasterize(
        ctx: *anyopaque,
        utf8: []const u8,
        bold: bool,
        italic: bool,
        cell_w: u32,
        cell_h: u32,
        columns: u32,
    ) ?pane.GlyphBitmap {
        const self: *Glyphs = @ptrCast(@alignCast(ctx));
        const w = cell_w * columns;
        const h = cell_h;
        if (utf8.len == 0 or w == 0 or h == 0) return null;

        const env = jni.attach() orelse return null;
        if (!jni.pushFrame(env, 4)) return null;
        defer jni.popFrame(env);

        const text = env.*.*.NewByteArray.?(env, @intCast(utf8.len));
        if (jni.clearException(env) or text == null) return null;
        env.*.*.SetByteArrayRegion.?(env, text, 0, @intCast(utf8.len), @ptrCast(utf8.ptr));

        const args = [_]c.jvalue{
            .{ .l = text },
            .{ .z = @intFromBool(bold) },
            .{ .z = @intFromBool(italic) },
            .{ .i = @intCast(cell_w) },
            .{ .i = @intCast(cell_h) },
            .{ .i = @intCast(columns) },
        };
        // Null: the font has no glyph for this text.
        const result = jni.callObject(env, self.listener, self.rasterize_glyph, &args) orelse return null;

        const raw_len = env.*.*.GetArrayLength.?(env, result);
        if (raw_len < header_bytes) {
            jni.log(.warn, "rasterizeGlyph returned {d} bytes (shorter than {d}-byte header)", .{ raw_len, header_bytes });
            return null;
        }
        const len: usize = @intCast(raw_len);

        const buffer = threadBuffer() orelse return null;
        buffer.resize(gpa, len) catch return null;
        env.*.*.GetByteArrayRegion.?(env, result, 0, @intCast(len), @ptrCast(buffer.items.ptr));
        if (jni.clearException(env)) return null;

        const bm_w: u32 = std.mem.readInt(u16, buffer.items[0..2], .little);
        const offset_x: i16 = std.mem.readInt(i16, buffer.items[2..4], .little);
        const pixels = buffer.items[header_bytes..];
        const area = @as(usize, bm_w) * h;
        if (bm_w == 0 or (pixels.len != area and pixels.len != area * 4)) {
            jni.log(.warn, "rasterizeGlyph returned {d} pixel bytes for a {d}x{d} glyph", .{ pixels.len, bm_w, h });
            return null;
        }
        return .{ .pixels = pixels, .w = bm_w, .h = h, .offset_x = offset_x };
    }
};
