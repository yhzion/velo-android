//! Host tests of sys/jni.zig that need JNI's types (module `jni_c`), and the root of the
//! test-jni step (build.zig). They are not in jni.zig itself: its own tests also run in
//! test-core (tests.zig reaches it through sys/ssh.zig), which has no `jni_c`.
const std = @import("std");
const jni = @import("jni.zig");

const c = jni.c;
const Env = jni.Env;
const CText = jni.CText;

test {
    // jni.zig's own tests.
    _ = jni;
}

/// A JNIEnv with the string functions `CText` and `newString` use: every jstring is
/// `chars`, and NewString keeps the units it gets in `made`.
const FakeJava = struct {
    /// What `Env` points to: the function table.
    table: c.JNIEnv = &functions,
    chars: []const u16,
    /// GetStringChars fails (the VM is out of memory) and leaves an exception.
    no_chars: bool = false,
    exception: bool = false,
    /// GetStringChars calls not yet released.
    held: usize = 0,
    /// The units of the last NewString.
    made: [256]u16 = undefined,
    made_len: usize = 0,

    const functions: c.JNINativeInterface = .{
        .GetStringLength = getStringLength,
        .GetStringChars = getStringChars,
        .ReleaseStringChars = releaseStringChars,
        .NewString = newString,
        .ExceptionCheck = exceptionCheck,
        .ExceptionDescribe = exceptionDescribe,
        .ExceptionClear = exceptionClear,
    };

    fn newString(e: [*c]c.JNIEnv, units: [*c]const c.jchar, len: c.jsize) callconv(.c) c.jstring {
        const self = of(e);
        const n: usize = @intCast(len);
        @memcpy(self.made[0..n], units[0..n]);
        self.made_len = n;
        return @ptrCast(&some_string);
    }

    fn env(self: *FakeJava) Env {
        return &self.table;
    }

    fn of(e: [*c]c.JNIEnv) *FakeJava {
        return @fieldParentPtr("table", @as(*c.JNIEnv, @ptrCast(e)));
    }

    fn getStringLength(e: [*c]c.JNIEnv, _: c.jstring) callconv(.c) c.jsize {
        return @intCast(of(e).chars.len);
    }

    fn getStringChars(e: [*c]c.JNIEnv, _: c.jstring, _: [*c]c.jboolean) callconv(.c) [*c]const c.jchar {
        const self = of(e);
        if (self.no_chars) {
            self.exception = true;
            return null;
        }
        self.held += 1;
        return self.chars.ptr;
    }

    fn releaseStringChars(e: [*c]c.JNIEnv, _: c.jstring, _: [*c]const c.jchar) callconv(.c) void {
        of(e).held -= 1;
    }

    fn exceptionCheck(e: [*c]c.JNIEnv) callconv(.c) c.jboolean {
        return @intFromBool(of(e).exception);
    }

    fn exceptionDescribe(_: [*c]c.JNIEnv) callconv(.c) void {}

    fn exceptionClear(e: [*c]c.JNIEnv) callconv(.c) void {
        of(e).exception = false;
    }
};

/// Any jstring the fake takes: it only has to be non-null.
var some_string: u8 = 0;

test "CText: a Java string as NUL-terminated UTF-8" {
    const gpa = std.testing.allocator;
    var java: FakeJava = .{ .chars = &.{ '-', '-', '-', '\n', 0xD55C, 0xD83D, 0xDE00 } };
    const text = try CText.init(gpa, java.env(), &some_string);
    defer text.deinit(gpa);
    try std.testing.expectEqualStrings("---\n\u{D55C}\u{1F600}", text.bytes);
    try std.testing.expectEqual(0, text.bytes.ptr[text.bytes.len]);
    try std.testing.expectEqual(0, java.held);
}

test "CText: no memory is ENOMEM; a null string or one holding U+0000 is EINVAL" {
    const gpa = std.testing.allocator;
    const enomem: c.jint = @backingInt(std.posix.E.NOMEM);
    const einval: c.jint = @backingInt(std.posix.E.INVAL);
    var java: FakeJava = .{ .chars = &.{ 'k', 'e', 'y' } };

    // Each allocation in turn fails, until none does: every failure is ENOMEM, and
    // nothing is left allocated (the testing allocator checks).
    var fail_index: usize = 0;
    while (true) : (fail_index += 1) {
        var failing: std.testing.FailingAllocator = .init(gpa, .{ .fail_index = fail_index });
        const text = CText.init(failing.allocator(), java.env(), &some_string) catch |err| {
            try std.testing.expectEqual(error.OutOfMemory, err);
            try std.testing.expectEqual(enomem, CText.errno(err));
            continue;
        };
        text.deinit(failing.allocator());
        break;
    }
    // The UTF-8 conversion and the NUL-terminated copy.
    try std.testing.expect(fail_index >= 2);
    try std.testing.expectEqual(0, java.held);

    // The VM has no memory for the string's characters.
    java.no_chars = true;
    const vm_err = CText.init(gpa, java.env(), &some_string);
    try std.testing.expectError(error.OutOfMemory, vm_err);
    try std.testing.expectEqual(enomem, CText.errno(error.OutOfMemory));
    try std.testing.expect(!java.exception);
    java.no_chars = false;

    const null_err = CText.init(gpa, java.env(), null);
    try std.testing.expectError(error.NullString, null_err);
    try std.testing.expectEqual(einval, CText.errno(error.NullString));

    java.chars = &.{ 'a', 0, 'b' };
    const nul_err = CText.init(gpa, java.env(), &some_string);
    try std.testing.expectError(error.HasNul, nul_err);
    try std.testing.expectEqual(einval, CText.errno(error.HasNul));
    try std.testing.expectEqual(0, java.held);
}

test "newSecretString: the UTF-16 copy of a private key is zeroed before it is freed" {
    // ASCII as a PEM is, and text whose UTF-16 is shorter than its UTF-8. The copy is made
    // in a buffer of the caller's, here the test's, to look at after the call (Allocator.free
    // overwrites what it frees in Debug builds, so a check at free time would see nothing).
    for ([_][]const u8{
        "-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXktdjEAAAAABG5vbmU=\n-----END OPENSSH PRIVATE KEY-----\n",
        "key \u{D55C}\u{AE00} \u{1F511}\n",
    }) |secret| {
        var java: FakeJava = .{ .chars = &.{} };
        var scratch: [128]u16 = undefined;
        try std.testing.expect(jni.secretStringIn(java.env(), secret, scratch[0..secret.len]) != null);
        try std.testing.expect(std.mem.allEqual(u16, scratch[0..secret.len], 0));
        // Java got the text all the same.
        const back = try jni.utf16ToUtf8(std.testing.allocator, java.made[0..java.made_len]);
        defer std.testing.allocator.free(back);
        try std.testing.expectEqualStrings(secret, back);
    }

    // Through the allocator: the same text, nothing left allocated (the testing allocator
    // checks); the empty string; no memory is null.
    var java: FakeJava = .{ .chars = &.{} };
    try std.testing.expect(jni.newSecretString(std.testing.allocator, java.env(), "key \u{D55C}") != null);
    try std.testing.expectEqual(5, java.made_len);
    try std.testing.expect(jni.newSecretString(std.testing.allocator, java.env(), "") != null);
    try std.testing.expectEqual(0, java.made_len);
    var failing: std.testing.FailingAllocator = .init(std.testing.allocator, .{ .fail_index = 0 });
    try std.testing.expect(jni.newSecretString(failing.allocator(), java.env(), "key") == null);
}

/// A JavaVM that knows no thread yet: `attach` attaches the caller, and the name it asked
/// to be attached under is kept in `asked`.
const FakeVm = struct {
    var functions: c.struct_JNIInvokeInterface = .{
        .AttachCurrentThread = attachCurrentThread,
        .DetachCurrentThread = detachCurrentThread,
        .GetEnv = getEnv,
    };
    var vm: c.JavaVM = &functions;
    var some_env: c.JNIEnv = null;
    var asked: [32]u8 = undefined;
    var asked_len: usize = 0;

    fn getEnv(_: [*c]c.JavaVM, _: [*c]?*anyopaque, _: c.jint) callconv(.c) c.jint {
        return c.JNI_EDETACHED;
    }

    fn attachCurrentThread(_: [*c]c.JavaVM, env: [*c][*c]c.JNIEnv, raw: ?*anyopaque) callconv(.c) c.jint {
        const args: *c.JavaVMAttachArgs = @ptrCast(@alignCast(raw));
        const name = std.mem.span(args.name);
        asked_len = @min(name.len, asked.len);
        @memcpy(asked[0..asked_len], name[0..asked_len]);
        env.* = &some_env;
        return c.JNI_OK;
    }

    fn detachCurrentThread(_: [*c]c.JavaVM) callconv(.c) c.jint {
        return c.JNI_OK;
    }
};

test "attach: the VM attaches a native thread under the name the thread has (#339)" {
    // The VM renames a thread it attaches; one attached as "velocore" lost the name a trace knows it by.
    _ = jni.onLoad(&FakeVm.vm);
    defer _ = jni.onLoad(null);
    const Named = struct {
        fn run() void {
            _ = std.posix.prctl(.SET_NAME, .{@intFromPtr("velo-draw-1674")}) catch {};
            _ = jni.attach();
        }
    };
    const thread = try std.Thread.spawn(.{}, Named.run, .{});
    thread.join();
    try std.testing.expectEqualStrings("velo-draw-1674", FakeVm.asked[0..FakeVm.asked_len]);

    // A thread the core did not name has its maker's name: it is attached as "velocore".
    const Unnamed = struct {
        fn run() void {
            _ = std.posix.prctl(.SET_NAME, .{@intFromPtr("com.example.terminal")}) catch {};
            _ = jni.attach();
        }
    };
    const other = try std.Thread.spawn(.{}, Unnamed.run, .{});
    other.join();
    try std.testing.expectEqualStrings("velocore", FakeVm.asked[0..FakeVm.asked_len]);
}

const pane = @import("pane");
const glyphs = @import("glyphs.zig");

/// A JNIEnv for the glyph source (`glyphs.Glyphs`): it counts the global references and finds
/// every method, or none. A VM that attaches any thread to it (`ListenerVm`) lets `jni.attach`
/// return it anywhere.
const FakeListener = struct {
    /// What `Env` points to: the function table.
    table: c.JNIEnv = &functions,
    /// Global references made and not deleted yet.
    globals: usize = 0,
    deleted: usize = 0,
    /// The thread that deleted the last one.
    deleted_on: ?std.Thread.Id = null,
    /// GetMethodID finds nothing and leaves an exception.
    no_method: bool = false,
    exception: bool = false,
    /// Bytes returned by `CallObjectMethodA` for `rasterizeGlyph` tests (#352).
    reply: ?[]const u8 = null,

    const functions: c.JNINativeInterface = .{
        .NewGlobalRef = newGlobalRef,
        .DeleteGlobalRef = deleteGlobalRef,
        .GetObjectClass = getObjectClass,
        .DeleteLocalRef = deleteLocalRef,
        .GetMethodID = getMethodId,
        .PushLocalFrame = pushLocalFrame,
        .PopLocalFrame = popLocalFrame,
        .NewByteArray = newByteArray,
        .SetByteArrayRegion = setByteArrayRegion,
        .CallObjectMethodA = callObjectMethodA,
        .GetArrayLength = getArrayLength,
        .GetByteArrayRegion = getByteArrayRegion,
        .ExceptionCheck = exceptionCheck,
        .ExceptionDescribe = exceptionDescribe,
        .ExceptionClear = exceptionClear,
    };

    /// Any jobject: it only has to be non-null.
    var some_object: u8 = 0;
    var some_method: u8 = 0;
    var some_array: u8 = 0;

    fn env(self: *FakeListener) Env {
        return &self.table;
    }

    fn of(e: [*c]c.JNIEnv) *FakeListener {
        return @fieldParentPtr("table", @as(*c.JNIEnv, @ptrCast(e)));
    }

    fn newGlobalRef(e: [*c]c.JNIEnv, _: c.jobject) callconv(.c) c.jobject {
        of(e).globals += 1;
        return @ptrCast(&some_object);
    }

    fn deleteGlobalRef(e: [*c]c.JNIEnv, _: c.jobject) callconv(.c) void {
        const self = of(e);
        self.globals -= 1;
        self.deleted += 1;
        self.deleted_on = std.Thread.getCurrentId();
        ListenerVm.note(.delete);
    }

    fn getObjectClass(_: [*c]c.JNIEnv, _: c.jobject) callconv(.c) c.jclass {
        return @ptrCast(&some_object);
    }

    fn deleteLocalRef(_: [*c]c.JNIEnv, _: c.jobject) callconv(.c) void {}

    fn getMethodId(e: [*c]c.JNIEnv, _: c.jclass, _: [*c]const u8, _: [*c]const u8) callconv(.c) c.jmethodID {
        const self = of(e);
        if (self.no_method) {
            self.exception = true;
            return null;
        }
        return @ptrCast(&some_method);
    }

    fn exceptionCheck(e: [*c]c.JNIEnv) callconv(.c) c.jboolean {
        return @intFromBool(of(e).exception);
    }

    fn exceptionDescribe(_: [*c]c.JNIEnv) callconv(.c) void {}

    fn exceptionClear(e: [*c]c.JNIEnv) callconv(.c) void {
        of(e).exception = false;
    }

    fn pushLocalFrame(_: [*c]c.JNIEnv, _: c.jint) callconv(.c) c.jint {
        return 0;
    }

    fn popLocalFrame(_: [*c]c.JNIEnv, res: c.jobject) callconv(.c) c.jobject {
        return res;
    }

    fn newByteArray(_: [*c]c.JNIEnv, _: c.jsize) callconv(.c) c.jbyteArray {
        return @ptrCast(&some_array);
    }

    fn setByteArrayRegion(_: [*c]c.JNIEnv, _: c.jbyteArray, _: c.jsize, _: c.jsize, _: [*c]const c.jbyte) callconv(.c) void {}

    fn callObjectMethodA(e: [*c]c.JNIEnv, _: c.jobject, _: c.jmethodID, _: [*c]const c.jvalue) callconv(.c) c.jobject {
        return if (of(e).reply != null) @ptrCast(&some_array) else null;
    }

    fn getArrayLength(e: [*c]c.JNIEnv, _: c.jarray) callconv(.c) c.jsize {
        return @intCast((of(e).reply orelse return 0).len);
    }

    fn getByteArrayRegion(e: [*c]c.JNIEnv, _: c.jbyteArray, start: c.jsize, len: c.jsize, out: [*c]c.jbyte) callconv(.c) void {
        const src = of(e).reply orelse return;
        const s: usize = @intCast(start);
        const n: usize = @intCast(len);
        const dst: [*]u8 = @ptrCast(out);
        @memcpy(dst[0..n], src[s..][0..n]);
    }
};

/// A JavaVM that knows a thread only once it attached, as Android's knows no render thread
/// before `jni.attach`. Every thread it attaches gets `env`. It notes its attaches and detaches,
/// and `FakeListener` its deletes, in `events`, in the order they happen.
const ListenerVm = struct {
    var functions: c.struct_JNIInvokeInterface = .{
        .GetEnv = getEnv,
        .AttachCurrentThread = attachCurrentThread,
        .DetachCurrentThread = detachCurrentThread,
    };
    var vm: c.JavaVM = &functions;
    var env: Env = null;
    threadlocal var attached = false;

    const Event = enum { attach, delete, detach };
    /// Written by one thread at a time; the test reads them after `join`.
    var events: [8]Event = undefined;
    var count: usize = 0;

    fn note(event: Event) void {
        if (count < events.len) events[count] = event;
        count += 1;
    }

    fn noted() []const Event {
        return events[0..@min(count, events.len)];
    }

    fn getEnv(_: [*c]c.JavaVM, raw: [*c]?*anyopaque, _: c.jint) callconv(.c) c.jint {
        if (!attached) {
            raw.* = null;
            return c.JNI_EDETACHED;
        }
        raw.* = @ptrCast(env);
        return c.JNI_OK;
    }

    fn attachCurrentThread(_: [*c]c.JavaVM, out: [*c][*c]c.JNIEnv, _: ?*anyopaque) callconv(.c) c.jint {
        attached = true;
        out.* = env;
        note(.attach);
        return c.JNI_OK;
    }

    fn detachCurrentThread(_: [*c]c.JavaVM) callconv(.c) c.jint {
        attached = false;
        note(.detach);
        return c.JNI_OK;
    }
};

test "glyph source: its own reference to the listener goes with its last holder, on that holder's thread (#178)" {
    // jni.zig's `Handle` holds the source's first reference and each render link one more. A
    // render thread its pane gave up may be the last: the reference is deleted there. A thread
    // that never drew a glyph is not attached yet: `free` attaches it, and it is detached when it
    // exits (`detachOnThreadExit`).
    var java: FakeListener = .{};
    ListenerVm.env = java.env();
    ListenerVm.count = 0;
    _ = jni.onLoad(&ListenerVm.vm);
    defer _ = jni.onLoad(null);
    const source = (try glyphs.Glyphs.create(java.env(), @ptrCast(&FakeListener.some_object))).source();
    try std.testing.expectEqual(1, java.globals); // its own, apart from the Handle's

    source.take(); // a render thread's link
    source.drop(); // the Handle goes
    try std.testing.expectEqual(1, java.globals);

    const Last = struct {
        var id: ?std.Thread.Id = null;
        fn run(s: pane.GlyphSource) void {
            id = std.Thread.getCurrentId();
            s.drop();
        }
    };
    const thread = try std.Thread.spawn(.{}, Last.run, .{source});
    thread.join();
    try std.testing.expectEqual(0, java.globals);
    try std.testing.expectEqual(1, java.deleted);
    try std.testing.expectEqual(Last.id, java.deleted_on);
    try std.testing.expectEqualSlices(ListenerVm.Event, &.{ .attach, .delete, .detach }, ListenerVm.noted());
}

test "glyph source: a listener without rasterizeGlyph keeps no reference to it (#178)" {
    var java: FakeListener = .{ .no_method = true };
    try std.testing.expectError(error.MethodNotFound, glyphs.Glyphs.create(java.env(), @ptrCast(&FakeListener.some_object)));
    try std.testing.expectEqual(0, java.globals);
}

test "glyph source: rasterize decodes header width and signed offset_x and rejects malformed payloads (#352)" {
    glyphs.init();
    var java: FakeListener = .{};
    ListenerVm.env = java.env();
    ListenerVm.count = 0;
    _ = jni.onLoad(&ListenerVm.vm);
    defer _ = jni.onLoad(null);
    const source = (try glyphs.Glyphs.create(java.env(), @ptrCast(&FakeListener.some_object))).source();
    defer source.drop();

    // A8 overhanging glyph: cell 6x4, bitmap 9x4 with offset_x = -2.
    var a8_payload: [glyphs.header_bytes + 9 * 4]u8 = undefined;
    std.mem.writeInt(u16, a8_payload[0..2], 9, .little);
    std.mem.writeInt(i16, a8_payload[2..4], -2, .little);
    @memset(a8_payload[glyphs.header_bytes..], 0xAB);
    java.reply = &a8_payload;
    const a8 = source.rasterize(source.ctx, "T", false, true, 6, 4, 1).?;
    try std.testing.expectEqual(@as(u32, 9), a8.w);
    try std.testing.expectEqual(@as(u32, 4), a8.h);
    try std.testing.expectEqual(@as(i16, -2), a8.offset_x);
    try std.testing.expectEqual(@as(usize, 9 * 4), a8.pixels.len);
    try std.testing.expectEqual(@as(u8, 0xAB), a8.pixels[0]);

    // RGBA8888 color glyph: bitmap 8x2 with offset_x = 0.
    var rgba_payload: [glyphs.header_bytes + 8 * 2 * 4]u8 = undefined;
    std.mem.writeInt(u16, rgba_payload[0..2], 8, .little);
    std.mem.writeInt(i16, rgba_payload[2..4], 0, .little);
    @memset(rgba_payload[glyphs.header_bytes..], 0x7F);
    java.reply = &rgba_payload;
    const rgba_bm = source.rasterize(source.ctx, "😀", false, false, 4, 2, 2).?;
    try std.testing.expectEqual(@as(u32, 8), rgba_bm.w);
    try std.testing.expectEqual(@as(u32, 2), rgba_bm.h);
    try std.testing.expectEqual(@as(i16, 0), rgba_bm.offset_x);
    try std.testing.expectEqual(@as(usize, 8 * 2 * 4), rgba_bm.pixels.len);

    // Malformed payloads are rejected cleanly.
    java.reply = &.{ 1, 2 }; // shorter than header
    try std.testing.expect(source.rasterize(source.ctx, "T", false, true, 6, 4, 1) == null);

    var zero_w: [glyphs.header_bytes]u8 = .{ 0, 0, 0, 0 };
    java.reply = &zero_w;
    try std.testing.expect(source.rasterize(source.ctx, "T", false, true, 6, 4, 1) == null);

    var wrong_len: [glyphs.header_bytes + 5]u8 = undefined;
    std.mem.writeInt(u16, wrong_len[0..2], 9, .little);
    std.mem.writeInt(i16, wrong_len[2..4], -2, .little);
    java.reply = &wrong_len;
    try std.testing.expect(source.rasterize(source.ctx, "T", false, true, 6, 4, 1) == null);
}
