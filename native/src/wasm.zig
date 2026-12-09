//! velo-web's entry points: one terminal pane, driven from JavaScript.
//!
//!   velocore_abi()                  -> u32   the ABI this loader knows (1)
//!   pane_create()                   -> ?*Pane
//!   pane_destroy(p)
//!   pane_write(p, bytes, len)
//!   pane_text(p, out, cap)          -> usize bytes the text takes; copies min(len, cap)
//!   pane_generation(p)              -> u64
//!
//! No threads, no EGL, no glyph rasterization: the loader registers a glyph source over
//! JS when the renderer needs one (velo-web draws the grid itself).
const std = @import("std");
const builtin = @import("builtin");
const P = @import("term/Pane.zig");

comptime {
    if (builtin.cpu.arch != .wasm32) @compileError("src/wasm.zig is the wasm32 module velo-web loads; native builds use src/jni.zig and src/probe.zig");
}

/// The ABI velo-web's loader knows.
pub const abi_version: u32 = 1;

fn noGlyph(_: *anyopaque, _: []const u8, _: bool, _: bool, _: u32, _: u32, _: u32) ?P.GlyphBitmap {
    return null;
}
var glyph_ctx: u8 = 0;
const glyphs: P.GlyphSource = .{ .ctx = &glyph_ctx, .rasterize = noGlyph };

pub export fn velocore_abi() u32 {
    return abi_version;
}

/// The loader's way into the module's heap: copy bytes in, read text out.
/// The loader's reactor entry. wasi-libc's command crt exports `_start`, never
/// `_initialize`, so the runtimes' initialize step runs the constructors and the environment
/// setup here instead.
pub export fn _initialize() void {
    __wasm_call_ctors();
    __wasilibc_initialize_environ();
}
extern "c" fn __wasm_call_ctors() void;
extern "c" fn __wasilibc_initialize_environ() void;

/// The loader's way into the module's heap: copy bytes in, read text out.
pub export fn wasm_alloc(len: usize) ?[*]u8 {
    const buf = std.heap.c_allocator.alloc(u8, len) catch return null;
    return buf.ptr;
}

pub export fn wasm_free(ptr: [*]u8, len: usize) void {
    std.heap.c_allocator.free(ptr[0..len]);
}

pub export fn pane_create() ?*P.Pane {
    return P.Pane.create(std.heap.c_allocator, glyphs) catch null;
}

pub export fn pane_destroy(p: *P.Pane) void {
    p.destroy();
}

pub export fn pane_write(p: *P.Pane, bytes: [*]const u8, len: usize) void {
    p.write(bytes[0..len]);
}

pub export fn pane_text(p: *P.Pane, out: [*]u8, cap: usize) usize {
    const text = p.copyText(std.heap.c_allocator) catch return 0;
    defer std.heap.c_allocator.free(text);
    const n = @min(text.len, cap);
    @memcpy(out[0..n], text[0..n]);
    return text.len;
}

pub export fn pane_generation(p: *P.Pane) u64 {
    return p.generation();
}
