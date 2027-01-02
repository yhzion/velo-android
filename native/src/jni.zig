//! Root of libvelocore.so: the JNI functions of io.github.yhzion.velo.core.VeloCore
//! (app/src/main/java/io/github/yhzion/velo/core/VeloCore.kt) and the CoreListener callbacks,
//! and those of io.github.yhzion.velo.TailnetNative, io.github.yhzion.velo.SshNative and
//! io.github.yhzion.velo.RailNative (those that take no JNIEnv through jni_rail.zig).
//! Network work runs on Core's threads, except sendComposer on its caller's worker.
const std = @import("std");
const core_mod = @import("rex/Core.zig");
const url_open = @import("rex/UrlOpen.zig");
const jni = @import("sys/jni.zig");
const glyphs = @import("sys/glyphs.zig");
const png = @import("sys/png.zig");
const tailnet = @import("sys/tailnet.zig");
const ssh = @import("sys/ssh.zig");
const net_ports = @import("net/Ports.zig");
const local_net = @import("net/LocalNet.zig");

const Core = core_mod.Core;
const c = jni.c;
const Env = jni.Env;

const gpa = std.heap.c_allocator;

// Zig's defaults write logs and panic messages to stderr, which Android discards.
pub const std_options: std.Options = .{
    .logFn = logToLogcat,
    // Signals belong to ART and debuggerd, which use the stack bionic gives each
    // thread. Zig's default would replace it with a 256 KiB thread-local buffer.
    .signal_stack_size = null,
};
pub const panic = std.debug.FullPanic(panicToLogcat);

fn logToLogcat(
    comptime level: std.log.Level,
    comptime scope: @EnumLiteral(),
    comptime format: []const u8,
    args: anytype,
) void {
    const prio: jni.LogPriority = switch (level) {
        .err => .err,
        .warn => .warn,
        .info => .info,
        .debug => .debug,
    };
    const prefix = if (scope == .default) "" else "(" ++ @tagName(scope) ++ ") ";
    jni.log(prio, prefix ++ format, args);
}

fn panicToLogcat(message: []const u8, _: ?usize) noreturn {
    @branchHint(.cold);
    jni.log(.fatal, "panic: {s}", .{message});
    std.c.abort();
}

extern "android" fn ANativeWindow_fromSurface(env: Env, surface: c.jobject) ?*anyopaque;

/// What the `Long` handle given to Kotlin points to.
const Handle = struct {
    core: *Core,
    /// Global reference to the CoreListener.
    listener: c.jobject,
    on_state: c.jmethodID,
    /// Only advanced after a successful Java callback, under Core.host_lock.
    delivered_gen: u64 = 0,
    on_pane_report: c.jmethodID,
    on_pane_write: c.jmethodID,
    on_pane_screen: c.jmethodID,
    on_pane_scrolled: c.jmethodID,
    on_created: c.jmethodID,
    on_url_open: c.jmethodID,
    on_action: c.jmethodID,
    on_prompt: c.jmethodID,
    on_reconnect_token: c.jmethodID,
    on_error: c.jmethodID,
    /// The glyph source of the core's panes, with the Handle's reference to it: a render thread
    /// its pane gave up may outlive the Handle, and it holds a reference of its own (#178).
    glyphs: *glyphs.Glyphs,
    /// CA directories passed to `Core.create`; kept until `destroy`.
    ca_dirs: [][]u8,

    fn create(env: Env, listener: c.jobject, ca_dirs_array: c.jobjectArray, px_per_sp: f32) !*Handle {
        if (listener == null) return error.NullListener;
        const global = jni.newGlobalRef(env, listener) orelse return error.OutOfMemory;
        errdefer jni.deleteGlobalRef(env, global);

        const source = try glyphs.Glyphs.create(env, listener);
        errdefer source.refs.drop();

        const self = try gpa.create(Handle);
        errdefer gpa.destroy(self);

        const ca_dirs = try readStringArray(env, ca_dirs_array);
        errdefer freeStrings(ca_dirs);

        self.* = .{
            .core = undefined,
            .listener = global,
            .on_pane_report = try jni.methodId(env, global, "onPaneReport", "(Ljava/lang/String;)V"),
            .on_pane_write = try jni.methodId(env, global, "onPaneWrite", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"),
            .on_pane_screen = try jni.methodId(env, global, "onPaneScreen", "(Ljava/lang/String;Ljava/lang/String;)V"),
            .on_pane_scrolled = try jni.methodId(env, global, "onPaneScrolled", "(Ljava/lang/String;Z)V"),
            .on_created = try jni.methodId(env, global, "onCreated", "(Ljava/lang/String;Ljava/lang/String;J)V"),
            .on_url_open = try jni.methodId(env, global, "onUrlOpen", "(Ljava/lang/String;)Z"),
            .on_action = try jni.methodId(env, global, "onAction", "(Ljava/lang/String;)Z"),
            .on_prompt = try jni.methodId(env, global, "onPrompt", "(Ljava/lang/String;)Z"),
            .on_state = try jni.methodId(env, global, "onState", "(JZLjava/lang/String;)V"),
            .on_reconnect_token = try jni.methodId(env, global, "onReconnectToken", "(Ljava/lang/String;Ljava/lang/String;)V"),
            .on_error = try jni.methodId(env, global, "onError", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"),
            .glyphs = source,
            .ca_dirs = ca_dirs,
        };
        self.core = try Core.create(gpa, .{
            .ctx = self,
            .onPaneReport = onPaneReport,
            .onPaneWrite = onPaneWrite,
            .onPaneScreen = onPaneScreen,
            .onCreated = onCreated,
            .onUrlOpen = onUrlOpen,
            .onAction = onAction,
            .onPrompt = onPrompt,
            .onState = onState,
            .onReconnectToken = onReconnectToken,
            .onError = onError,
            .glyphs = self.glyphs.source(),
        }, .{ .ca_dirs = ca_dirs, .dialer = tailnet.dialer(), .ssh = ssh.dialer() }, px_per_sp);
        return self;
    }

    /// Stops the core (it joins its threads, so no callback runs after this) and frees
    /// everything. The glyph source goes with its last holder: here, or later in a render thread
    /// its pane gave up (#178).
    fn destroy(self: *Handle, env: Env) void {
        self.core.destroy();
        self.glyphs.refs.drop();
        jni.deleteGlobalRef(env, self.listener);
        freeStrings(self.ca_dirs);
        gpa.destroy(self);
    }

    /// Call a `void` listener method whose parameters are all Strings, from any thread.
    fn notify(self: *Handle, method: c.jmethodID, strings: []const []const u8) void {
        const env = jni.attach() orelse return;
        if (!jni.pushFrame(env, 4)) return;
        defer jni.popFrame(env);

        var args: [3]c.jvalue = undefined;
        for (strings, args[0..strings.len]) |string, *arg| {
            arg.* = .{ .l = jni.newString(gpa, env, string) orelse return };
        }
        _ = jni.callVoid(env, self.listener, method, args[0..strings.len]);
    }

    /// The app hears from now on, while the pane of `block` keeps a surface, whether the pane
    /// shows its history (`CoreListener.onPaneScrolled`).
    fn watchScroll(self: *Handle, block: []const u8) void {
        self.core.lock.lock();
        defer self.core.lock.unlock();
        const entry = self.core.entries.get(block) orelse return;
        entry.pane.watchScroll(.{ .ctx = self, .block = entry.id, .tell = onPaneScrolled });
    }
};

fn onPaneReport(ctx: *anyopaque, json: []const u8) void {
    const self: *Handle = @ptrCast(@alignCast(ctx));
    self.notify(self.on_pane_report, &.{json});
}

fn onPaneWrite(ctx: *anyopaque, tag: []const u8, result: Core.PaneWriteResult, message: []const u8) void {
    const self: *Handle = @ptrCast(@alignCast(ctx));
    self.notify(self.on_pane_write, &.{ tag, @tagName(result), message });
}

fn onPaneScreen(ctx: *anyopaque, tag: []const u8, text: []const u8) void {
    const self: *Handle = @ptrCast(@alignCast(ctx));
    self.notify(self.on_pane_screen, &.{ tag, text });
}

/// `onPaneScrolled(block, back)`, on the thread that moved the viewport, with the pane's lock held.
fn onPaneScrolled(ctx: *anyopaque, block: []const u8, back: bool) void {
    const self: *Handle = @ptrCast(@alignCast(ctx));
    const env = jni.attach() orelse return;
    if (!jni.pushFrame(env, 1)) return;
    defer jni.popFrame(env);
    const id = jni.newString(gpa, env, block) orelse return;
    _ = jni.callVoid(env, self.listener, self.on_pane_scrolled, &.{ .{ .l = id }, .{ .z = @intFromBool(back) } });
}

/// `onCreated(session, window, tag)`: a session, or a tab of one, made for a `newSession` or `newWindow` intent (#634),
/// and the number that intent was sent with (-1 when it had none).
fn onCreated(ctx: *anyopaque, session: []const u8, window: []const u8, tag: ?i64) void {
    const self: *Handle = @ptrCast(@alignCast(ctx));
    const env = jni.attach() orelse return;
    if (!jni.pushFrame(env, 4)) return;
    defer jni.popFrame(env);
    const session_text = jni.newString(gpa, env, session) orelse return;
    const window_text = jni.newString(gpa, env, window) orelse return;
    _ = jni.callVoid(env, self.listener, self.on_created, &.{
        .{ .l = session_text }, .{ .l = window_text }, .{ .j = tag orelse -1 },
    });
}

/// False when the app did not take the link: the handoff could not be passed on, or the app
/// could not read it (`CoreListener.onUrlOpen`).
fn onUrlOpen(ctx: *anyopaque, json: []const u8) bool {
    const self: *Handle = @ptrCast(@alignCast(ctx));
    const env = jni.attach() orelse return false;
    if (!jni.pushFrame(env, 2)) return false;
    defer jni.popFrame(env);
    const text = jni.newString(gpa, env, json) orelse return false;
    return jni.callBoolean(env, self.listener, self.on_url_open, &.{.{ .l = text }});
}

/// False when the app did not take an action other than a link, a session to show or the
/// keyboard (`CoreListener.onAction`, #803): the handoff could not be passed on, or the app
/// could not read it.
fn onAction(ctx: *anyopaque, json: []const u8) bool {
    const self: *Handle = @ptrCast(@alignCast(ctx));
    const env = jni.attach() orelse return false;
    if (!jni.pushFrame(env, 2)) return false;
    defer jni.popFrame(env);
    const text = jni.newString(gpa, env, json) orelse return false;
    return jni.callBoolean(env, self.listener, self.on_action, &.{.{ .l = text }});
}

/// False when the app did not take a question: the handoff could not be passed on, or the app
/// could not read it (`CoreListener.onPrompt`).
fn onPrompt(ctx: *anyopaque, json: []const u8) bool {
    const self: *Handle = @ptrCast(@alignCast(ctx));
    const env = jni.attach() orelse return false;
    if (!jni.pushFrame(env, 2)) return false;
    defer jni.popFrame(env);
    const text = jni.newString(gpa, env, json) orelse return false;
    return jni.callBoolean(env, self.listener, self.on_prompt, &.{.{ .l = text }});
}

fn onState(ctx: *anyopaque, gen: u64, snapshot: []const u8, patch: ?[]const u8) void {
    const self: *Handle = @ptrCast(@alignCast(ctx));
    const env = jni.attach() orelse return;
    if (!jni.pushFrame(env, 1)) return;
    defer jni.popFrame(env);
    const delta = if (gen == self.delivered_gen + 1) patch else null;
    const text = jni.newString(gpa, env, delta orelse snapshot) orelse return;
    if (jni.callVoid(env, self.listener, self.on_state, &.{
        .{ .j = @intCast(gen) }, .{ .z = @intFromBool(delta == null) }, .{ .l = text },
    })) self.delivered_gen = gen;
}

fn onReconnectToken(ctx: *anyopaque, address: []const u8, token: []const u8) void {
    const self: *Handle = @ptrCast(@alignCast(ctx));
    self.notify(self.on_reconnect_token, &.{ address, token });
}

fn onError(ctx: *anyopaque, code: []const u8, message: []const u8, fix: []const u8, hop: []const u8) void {
    const self: *Handle = @ptrCast(@alignCast(ctx));
    // Also to logcat: the UI shows only the latest error.
    jni.log(.warn, "{s}: {s}", .{ code, message });
    self.notify(self.on_error, &.{ code, message, fix, hop });
}

fn readStringArray(env: Env, array: c.jobjectArray) ![][]u8 {
    const count: usize = if (array == null) 0 else @intCast(env.*.*.GetArrayLength.?(env, array));
    const out = try gpa.alloc([]u8, count);
    var filled: usize = 0;
    errdefer {
        for (out[0..filled]) |string| gpa.free(string);
        gpa.free(out);
    }
    while (filled < count) : (filled += 1) {
        const element = env.*.*.GetObjectArrayElement.?(env, array, @intCast(filled));
        defer env.*.*.DeleteLocalRef.?(env, element);
        out[filled] = try jni.stringToUtf8(gpa, env, element);
    }
    return out;
}

fn freeStrings(strings: [][]u8) void {
    for (strings) |string| gpa.free(string);
    gpa.free(strings);
}

fn handleFrom(handle: c.jlong) ?*Handle {
    return @ptrFromInt(@as(usize, @intCast(@as(u64, @bitCast(handle)))));
}

/// A Java String argument as UTF-8 for the duration of one JNI call.
const Text = struct {
    bytes: []u8,

    fn init(env: Env, string: c.jstring) ?Text {
        return .{ .bytes = jni.stringToUtf8(gpa, env, string) catch return null };
    }

    fn deinit(self: Text) void {
        gpa.free(self.bytes);
    }
};

export fn JNI_OnLoad(vm: [*c]c.JavaVM, _: ?*anyopaque) callconv(.c) c.jint {
    if (!png.register()) {
        jni.log(.err, "Ghostty PNG decoder registration failed", .{});
        return c.JNI_ERR;
    }
    glyphs.init();
    return jni.onLoad(vm);
}

/// start(listener: CoreListener, caDirs: Array<String>, fontScaleDp: Float): Long
/// The Float is pixels per sp. Returns 0 on failure.
export fn Java_io_github_yhzion_velo_core_VeloCore_start(
    env: Env,
    _: c.jclass,
    listener: c.jobject,
    ca_dirs: c.jobjectArray,
    font_scale_dp: c.jfloat,
) callconv(.c) c.jlong {
    const handle = Handle.create(env, listener, ca_dirs, font_scale_dp) catch |err| {
        jni.log(.err, "start failed: {t}", .{err});
        return 0;
    };
    return @bitCast(@as(u64, @intFromPtr(handle)));
}

/// clientLabel(core: Long, nodeName: String?, deviceName: String?, model: String?): Unit
/// What the next hello names this client by is the core's rule (`rex/protocol.zig`, `clientLabel`):
/// the first DNS label of the node's `nodeName`, else the Android `deviceName`, else the `model`.
export fn Java_io_github_yhzion_velo_core_VeloCore_clientLabel(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    node_name: c.jstring,
    device_name: c.jstring,
    model: c.jstring,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const node_text: ?Text = if (node_name == null) null else Text.init(env, node_name);
    defer if (node_text) |text| text.deinit();
    const device_text: ?Text = if (device_name == null) null else Text.init(env, device_name);
    defer if (device_text) |text| text.deinit();
    const model_text: ?Text = if (model == null) null else Text.init(env, model);
    defer if (model_text) |text| text.deinit();
    self.core.setClientLabel(
        if (node_text) |text| text.bytes else null,
        if (device_text) |text| text.bytes else null,
        if (model_text) |text| text.bytes else null,
    );
}

/// localNetworkLookup(url: String): String?
/// The name the app looks up before it asks `localNetwork` about the remote at `url`: a `.local`
/// name, or a number written another way than an IP address; null when the address tells by
/// itself (`net/LocalNet.zig`, `lookupName`).
export fn Java_io_github_yhzion_velo_core_VeloCore_localNetworkLookup(
    env: Env,
    _: c.jclass,
    url: c.jstring,
) callconv(.c) c.jstring {
    const text = Text.init(env, url) orelse return null;
    defer text.deinit();
    const name = local_net.lookupName(text.bytes) orelse return null;
    return jni.newString(gpa, env, name);
}

/// localNetwork(url: String, resolved: String, subnets: String): Boolean
/// Whether the remote at `url` stands on the phone's own local network, which Android 17 gates
/// behind a permission (`net/LocalNet.zig`, `local`): `resolved`, what its looked-up name
/// resolved to, and `subnets`, the phone's networks' addresses as `address/length`, one a line.
export fn Java_io_github_yhzion_velo_core_VeloCore_localNetwork(
    env: Env,
    _: c.jclass,
    url: c.jstring,
    resolved: c.jstring,
    subnets: c.jstring,
) callconv(.c) c.jboolean {
    const address = Text.init(env, url) orelse return c.JNI_FALSE;
    defer address.deinit();
    const answers = Text.init(env, resolved) orelse return c.JNI_FALSE;
    defer answers.deinit();
    const own = Text.init(env, subnets) orelse return c.JNI_FALSE;
    defer own.deinit();
    return @intFromBool(local_net.local(address.bytes, answers.bytes, own.bytes));
}

/// connect(core: Long, url: String, reconnectTokens: String?)
/// `reconnectTokens`: what the app kept for the remote, a JSON object of the address that
/// issued each token (`rex/Tokens.zig`).
export fn Java_io_github_yhzion_velo_core_VeloCore_connect(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    url: c.jstring,
    reconnect_tokens: c.jstring,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const url_text = Text.init(env, url) orelse return;
    defer url_text.deinit();
    const tokens_text: ?Text = if (reconnect_tokens == null) null else Text.init(env, reconnect_tokens);
    defer if (tokens_text) |text| text.deinit();
    self.core.connect(url_text.bytes, if (tokens_text) |text| text.bytes else null);
}

/// requestState(core: Long)
export fn Java_io_github_yhzion_velo_core_VeloCore_requestState(_: Env, _: c.jclass, core: c.jlong) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    self.core.requestState();
}

/// wake(core: Long)
///
/// The app came to the foreground (#801): a control thread waiting between two tries dials now,
/// and the tries after it start over from the first gap. A dial in progress, a connected link, a
/// stopped login and a stream's own wait are left alone, since no epoch, status or note changes.
export fn Java_io_github_yhzion_velo_core_VeloCore_wake(_: Env, _: c.jclass, core: c.jlong) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    self.core.wakeBetweenTries();
}

/// retireCloses(core: Long): Long
export fn Java_io_github_yhzion_velo_core_VeloCore_retireCloses(_: Env, _: c.jclass, core: c.jlong) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return 0;
    return @intCast(self.core.retireCloses());
}

/// destroy(core: Long)
export fn Java_io_github_yhzion_velo_core_VeloCore_destroy(env: Env, _: c.jclass, core: c.jlong) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    self.destroy(env);
}

/// selectSession(core: Long, sessionId: String, openWaiting: Boolean)
/// `openWaiting`: the person switches to the session, so a tab of it that waits for them is opened.
export fn Java_io_github_yhzion_velo_core_VeloCore_selectSession(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    session_id: c.jstring,
    open_waiting: c.jboolean,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const session_text = Text.init(env, session_id) orelse return;
    defer session_text.deinit();
    if (open_waiting != 0) self.core.selectSession(session_text.bytes) else self.core.selectSessionAsIs(session_text.bytes);
}

/// command(core: Long, json: String): Long (the undoable close queued, else zero)
export fn Java_io_github_yhzion_velo_core_VeloCore_command(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    json: c.jstring,
) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return 0;
    const json_text = Text.init(env, json) orelse return 0;
    defer json_text.deinit();
    return @intCast(self.core.commandWithReceipt(json_text.bytes));
}

/// sendText(core: Long, block: String, text: String)
/// Text typed into the pane's terminal, as the `sendText` intent does, without a command built for it.
export fn Java_io_github_yhzion_velo_core_VeloCore_sendText(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    text: c.jstring,
) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return c.JNI_FALSE;
    const block_text = Text.init(env, block) orelse return c.JNI_FALSE;
    defer block_text.deinit();
    const typed = Text.init(env, text) orelse return c.JNI_FALSE;
    defer typed.deinit();
    return @intFromBool(self.core.sendText(block_text.bytes, typed.bytes));
}

export fn Java_io_github_yhzion_velo_core_VeloCore_paste(env: Env, _: c.jclass, core: c.jlong, block: c.jstring, text: c.jstring, confirmed: c.jboolean) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return c.JNI_FALSE;
    const b = Text.init(env, block) orelse return c.JNI_FALSE;
    defer b.deinit();
    const value = Text.init(env, text) orelse return c.JNI_FALSE;
    defer value.deinit();
    return @intFromBool(self.core.paste(b.bytes, value.bytes, confirmed != 0));
}

export fn Java_io_github_yhzion_velo_core_VeloCore_composerTarget(env: Env, _: c.jclass, core: c.jlong, session: c.jstring, block: c.jstring, require_paste: c.jboolean) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return 0;
    const s = Text.init(env, session) orelse return 0;
    defer s.deinit();
    const b = Text.init(env, block) orelse return 0;
    defer b.deinit();
    return @bitCast(self.core.composerTarget(s.bytes, b.bytes, require_paste != 0));
}

export fn Java_io_github_yhzion_velo_core_VeloCore_invalidateComposer(_: Env, _: c.jclass, core: c.jlong) callconv(.c) void {
    if (handleFrom(core)) |self| self.core.invalidateComposer();
}

/// sendComposer(core, epoch, session, block, text, names: Array<String>, data: Array<ByteArray>, submit: Boolean): String?
/// The files go one after another, then the text (`Core.sendComposer`); with `submit`, Return
/// follows the text. Only the explicit "OK" token means success (including if allocating the
/// JNI result fails); a failure is "<error> <sent> <failed>": the error's name, the files sent
/// before it, and the file whose step failed, -1 when it is no one file's.
export fn Java_io_github_yhzion_velo_core_VeloCore_sendComposer(env: Env, _: c.jclass, core: c.jlong, epoch: c.jlong, session: c.jstring, block: c.jstring, text: c.jstring, names: c.jobjectArray, data: c.jobjectArray, submit: c.jboolean) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const s = Text.init(env, session) orelse return null;
    defer s.deinit();
    const b = Text.init(env, block) orelse return null;
    defer b.deinit();
    const t = Text.init(env, text) orelse return null;
    defer t.deinit();
    const file_names = readStringArray(env, names) catch return null;
    defer freeStrings(file_names);
    const count: usize = if (data == null) 0 else @intCast(env.*.*.GetArrayLength.?(env, data));
    if (count != file_names.len) return null;
    const files = gpa.alloc(core_mod.Core.ComposerFile, count) catch return null;
    var copied: usize = 0;
    defer {
        for (files[0..copied]) |file| gpa.free(file.data);
        gpa.free(files);
    }
    var progress: core_mod.Core.ComposerProgress = .{};
    while (copied < count) : (copied += 1) {
        const element: c.jbyteArray = env.*.*.GetObjectArrayElement.?(env, data, @intCast(copied));
        defer env.*.*.DeleteLocalRef.?(env, element);
        if (element == null) return null;
        const len = env.*.*.GetArrayLength.?(env, element);
        if (len < 0 or len > @import("rex/Upload.zig").max_bytes) {
            progress.failed = copied;
            return composerAnswer(env, error.FileTooLarge, progress);
        }
        const copy = gpa.alloc(u8, @intCast(len)) catch return null;
        if (len != 0) env.*.*.GetByteArrayRegion.?(env, element, 0, len, @ptrCast(copy.ptr));
        if (jni.clearException(env)) {
            gpa.free(copy);
            return null;
        }
        files[copied] = .{ .name = file_names[copied], .data = copy };
    }
    self.core.sendComposer(@bitCast(epoch), s.bytes, b.bytes, t.bytes, files, &progress, submit != 0) catch |err| return composerAnswer(env, err, progress);
    return jni.newString(gpa, env, "OK");
}

fn composerAnswer(env: Env, err: anyerror, progress: core_mod.Core.ComposerProgress) c.jstring {
    var buf: [96]u8 = undefined;
    const failed: i64 = if (progress.failed) |i| @intCast(i) else -1;
    const answer = std.fmt.bufPrint(&buf, "{s} {d} {d}", .{ @errorName(err), progress.sent, failed }) catch return null;
    return jni.newString(gpa, env, answer);
}

const shell_upload = @import("rex/ShellUpload.zig");

/// shellUploadStart(core: Long): Long
/// A token for the next upload to a shell's folder (`Core.shellUploadStart`), 0 while another one's worker runs.
export fn Java_io_github_yhzion_velo_core_VeloCore_shellUploadStart(_: Env, _: c.jclass, core: c.jlong) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return 0;
    return @bitCast(self.core.shellUploadStart());
}

/// shellUploadSent(core: Long): Long
/// Bytes of the current upload's archive the socket took so far.
export fn Java_io_github_yhzion_velo_core_VeloCore_shellUploadSent(_: Env, _: c.jclass, core: c.jlong) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return 0;
    return @bitCast(self.core.shellUploadSent());
}

/// shellUploadCancel(core: Long, token: Long)
export fn Java_io_github_yhzion_velo_core_VeloCore_shellUploadCancel(_: Env, _: c.jclass, core: c.jlong, token: c.jlong) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    self.core.shellUploadCancel(@bitCast(token));
}

/// shellUpload(core, epoch, session, block, token, name, archive: ByteArray, entries: Int, size: Int): String?
/// Blocking on the caller's worker (`Core.shellUpload`): the archive goes into the shell's folder under its name,
/// over nothing, and its quoted path is typed there without Enter. The JSON the core answers, or null when the
/// outcome is not known or no answer could be made: never retried for null.
export fn Java_io_github_yhzion_velo_core_VeloCore_shellUpload(env: Env, _: c.jclass, core: c.jlong, epoch: c.jlong, session: c.jstring, block: c.jstring, token: c.jlong, name: c.jstring, archive: c.jbyteArray, entries: c.jint, size: c.jint) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const s = Text.init(env, session) orelse return null;
    defer s.deinit();
    const b = Text.init(env, block) orelse return null;
    defer b.deinit();
    const n = Text.init(env, name) orelse return null;
    defer n.deinit();
    if (archive == null or entries < 0 or size < 0) return null;
    const len = env.*.*.GetArrayLength.?(env, archive);
    if (len < 0 or len > shell_upload.max_bytes) {
        const too_large = (shell_upload.Answer{ .status = .@"error", .code = "FileTooLarge" }).json(gpa) catch return null;
        defer gpa.free(too_large);
        return jni.newString(gpa, env, too_large);
    }
    const copy = gpa.alloc(u8, @intCast(len)) catch return null;
    defer gpa.free(copy);
    if (len != 0) env.*.*.GetByteArrayRegion.?(env, archive, 0, len, @ptrCast(copy.ptr));
    if (jni.clearException(env)) return null;
    const answer = (self.core.shellUpload(@bitCast(epoch), s.bytes, b.bytes, @bitCast(token), n.bytes, copy, @intCast(entries), @intCast(size)) catch return null) orelse return null;
    defer gpa.free(answer);
    return jni.newString(gpa, env, answer);
}

export fn Java_io_github_yhzion_velo_core_VeloCore_blockScope(env: Env, _: c.jclass, core: c.jlong, session: c.jstring, expected: c.jlong) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return 0;
    const s = Text.init(env, session) orelse return 0;
    defer s.deinit();
    return @bitCast(self.core.blockScope(s.bytes, @bitCast(expected)));
}

export fn Java_io_github_yhzion_velo_core_VeloCore_stopBlock(_: Env, _: c.jclass, core: c.jlong, token: c.jlong) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    self.core.stopBlock(@bitCast(token));
}

export fn Java_io_github_yhzion_velo_core_VeloCore_runBlock(env: Env, _: c.jclass, core: c.jlong, token: c.jlong, session: c.jstring, request: c.jstring, archive: c.jbyteArray, fd: c.jint) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const s = Text.init(env, session) orelse return null;
    defer s.deinit();
    const r = Text.init(env, request) orelse return null;
    defer r.deinit();
    const len = if (archive == null) 0 else env.*.*.GetArrayLength.?(env, archive);
    if (len < 0 or len > shell_upload.max_bytes) return null;
    const bytes = gpa.alloc(u8, @intCast(len)) catch return null;
    defer gpa.free(bytes);
    if (len != 0) env.*.*.GetByteArrayRegion.?(env, archive, 0, len, @ptrCast(bytes.ptr));
    if (jni.clearException(env)) return null;
    const answer = self.core.runBlock(@bitCast(token), s.bytes, r.bytes, bytes, fd) catch |err| {
        var buf: [128]u8 = undefined;
        const text = std.fmt.bufPrint(&buf, "{{\"code\":\"{s}\"}}", .{@errorName(err)}) catch return null;
        return jni.newString(gpa, env, text);
    };
    defer gpa.free(answer);
    return jni.newString(gpa, env, answer);
}

export fn Java_io_github_yhzion_velo_core_VeloCore_blockStatus(env: Env, _: c.jclass, core: c.jlong, token: c.jlong) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const text = (self.core.blockStatus(@bitCast(token)) catch return null) orelse return null;
    defer gpa.free(text);
    return jni.newString(gpa, env, text);
}

export fn Java_io_github_yhzion_velo_core_VeloCore_blockStep(env: Env, _: c.jclass, core: c.jlong, token: c.jlong, generation: c.jlong, step: c.jstring) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return 0;
    const next = Text.init(env, step) orelse return 0;
    defer next.deinit();
    return @intFromBool(self.core.blockStep(@bitCast(token), generation, next.bytes));
}

export fn Java_io_github_yhzion_velo_core_VeloCore_blockPcm(env: Env, _: c.jclass, core: c.jlong, token: c.jlong, data: c.jbyteArray, capture: c.jboolean) callconv(.c) c.jint {
    const self = handleFrom(core) orelse return -1;
    if (data == null) return -1;
    const len = env.*.*.GetArrayLength.?(env, data);
    const audio = @import("rex/Blocks.zig").Audio;
    if (len != @as(c.jint, if (capture != 0) audio.mic_packet else audio.speaker_packet)) return -1;
    var buffer: [audio.speaker_packet]u8 = undefined;
    const bytes = buffer[0..@intCast(len)];
    defer std.crypto.secureZero(u8, bytes);
    if (capture != 0) env.*.*.GetByteArrayRegion.?(env, data, 0, len, @ptrCast(bytes.ptr));
    if (jni.clearException(env)) return -1;
    const n = self.core.blockPcm(@bitCast(token), bytes, capture != 0);
    if (capture == 0 and n > 0) env.*.*.SetByteArrayRegion.?(env, data, 0, n, @ptrCast(bytes.ptr));
    return if (jni.clearException(env)) -1 else n;
}

/// downloadGeneration(core: Long): Long
/// What a download started now passes on: a `downloadCancel` after this ends it.
export fn Java_io_github_yhzion_velo_core_VeloCore_downloadGeneration(_: Env, _: c.jclass, core: c.jlong) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return 0;
    return @bitCast(self.core.downloadGeneration());
}

/// paneDownloadBegin(core: Long, block: String, path: String, ifNoneMatch: String?, generation: Long): String
/// Blocking: asks the terminal to open `path` and returns `Core.downloadBegin`'s JSON. A failure
/// before an answer is `{"status":"error","code":"<error>"}`.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneDownloadBegin(env: Env, _: c.jclass, core: c.jlong, block: c.jstring, path: c.jstring, if_none_match: c.jstring, generation: c.jlong) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const b = Text.init(env, block) orelse return null;
    defer b.deinit();
    const p = Text.init(env, path) orelse return null;
    defer p.deinit();
    const v: ?Text = if (if_none_match != null) Text.init(env, if_none_match) orelse return null else null;
    defer if (v) |value| value.deinit();
    const answer = self.core.downloadBegin(gpa, b.bytes, p.bytes, if (v) |value| value.bytes else null, @bitCast(generation)) catch |err| {
        var buf: [96]u8 = undefined;
        const text = std.fmt.bufPrint(&buf, "{{\"status\":\"error\",\"code\":\"{s}\"}}", .{@errorName(err)}) catch return null;
        return jni.newString(gpa, env, text);
    };
    defer gpa.free(answer);
    return jni.newString(gpa, env, answer);
}

/// downloadFetch(core: Long, ticket: String, fd: Int, announced: Long, generation: Long): Long
/// Blocking: writes the file of `ticket` to the open file `fd`, which the caller closes.
/// `announced` is the size the server gave in the begin answer, or -1 when it gave none. Returns
/// the file's size, -1 when `downloadCancel` ended it, -2 when it failed or ended incomplete, or
/// -3 when the file is larger than it was announced to be or than Velo opens (`fd` then holds
/// part of it, up to the limit).
export fn Java_io_github_yhzion_velo_core_VeloCore_downloadFetch(env: Env, _: c.jclass, core: c.jlong, ticket: c.jstring, fd: c.jint, announced: c.jlong, generation: c.jlong) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return -2;
    const t = Text.init(env, ticket) orelse return -2;
    defer t.deinit();
    const size = self.core.downloadFetch(t.bytes, fd, if (announced < 0) null else @intCast(announced), @bitCast(generation)) catch |err| return switch (err) {
        error.Canceled => -1,
        error.TooLarge => -3,
        else => -2,
    };
    return @intCast(size);
}

/// downloadRelease(core: Long, ticket: String, generation: Long): Boolean
/// Blocking: ends the stream of a ticket whose file is not wanted; false when that failed.
export fn Java_io_github_yhzion_velo_core_VeloCore_downloadRelease(env: Env, _: c.jclass, core: c.jlong, ticket: c.jstring, generation: c.jlong) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return c.JNI_FALSE;
    const t = Text.init(env, ticket) orelse return c.JNI_FALSE;
    defer t.deinit();
    self.core.downloadRelease(t.bytes, @bitCast(generation)) catch return c.JNI_FALSE;
    return c.JNI_TRUE;
}

/// downloadCancel(core: Long)
export fn Java_io_github_yhzion_velo_core_VeloCore_downloadCancel(_: Env, _: c.jclass, core: c.jlong) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    self.core.downloadCancel();
}

/// forwardOpen(core: Long, block: String, host: String, port: Int): String
/// Blocking: forwards `host`:`port` of the remote, which a link in the terminal `block` names,
/// to the phone. `{"status":"ok","port":N}` for the phone's 127.0.0.1:N, or
/// `{"status":"error","code":…,"message"?:…}`.
export fn Java_io_github_yhzion_velo_core_VeloCore_forwardOpen(env: Env, _: c.jclass, core: c.jlong, block: c.jstring, host: c.jstring, port: c.jint) callconv(.c) c.jstring {
    return forward(env, core, block, null, host, port);
}

/// forwardRequested(core: Long, block: String, rexHost: String, host: String, port: Int): String
/// `forwardOpen` for a link Rex was asked to open, whose port is one of the machine `rexHost`: the
/// server's record of another host, or "" for the server's own (`Core.forwardRequested`).
export fn Java_io_github_yhzion_velo_core_VeloCore_forwardRequested(env: Env, _: c.jclass, core: c.jlong, block: c.jstring, rex_host: c.jstring, host: c.jstring, port: c.jint) callconv(.c) c.jstring {
    const r = Text.init(env, rex_host) orelse return null;
    defer r.deinit();
    return forward(env, core, block, r.bytes, host, port);
}

/// forwardRestore(core: Long, ticket: Long, server: String, rexHost: String, host: String, port: Int, localPort: Int): String
/// Blocking: makes a forward the person chose to restore again, on the phone's `localPort` and no
/// other, only on `server`, and only while `ticket` is allowed (`Core.forwardRestore`). Answers as
/// `forwardOpen`, with the new forward's `id`.
export fn Java_io_github_yhzion_velo_core_VeloCore_forwardRestore(env: Env, _: c.jclass, core: c.jlong, ticket: c.jlong, server: c.jstring, rex_host: c.jstring, host: c.jstring, port: c.jint, local_port: c.jint) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    // Also where nothing was asked of the core: the ticket is for this call alone.
    defer self.core.forwardRestorable(@bitCast(ticket), false);
    const s = Text.init(env, server) orelse return null;
    defer s.deinit();
    const r = Text.init(env, rex_host) orelse return null;
    defer r.deinit();
    const h = Text.init(env, host) orelse return null;
    defer h.deinit();
    const out = forwardText(env, blk: {
        const p = forwardPort(port) catch |err| break :blk err;
        const local = forwardPort(local_port) catch |err| break :blk err;
        break :blk self.core.forwardRestore(gpa, .{ .server = s.bytes, .local_port = local, .ticket = @bitCast(ticket) }, r.bytes, h.bytes, p);
    });
    if (out == null) self.core.restoreClose(@bitCast(ticket));
    return out;
}

/// forwardRestorable(core: Long, ticket: Long, on: Boolean)
/// Allows the `forwardRestore` that has `ticket`, or no more (`Core.forwardRestorable`).
export fn Java_io_github_yhzion_velo_core_VeloCore_forwardRestorable(_: Env, _: c.jclass, core: c.jlong, ticket: c.jlong, on: c.jboolean) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    self.core.forwardRestorable(@bitCast(ticket), on != c.JNI_FALSE);
}

fn forward(env: Env, core: c.jlong, block: c.jstring, asked_on: ?[]const u8, host: c.jstring, port: c.jint) c.jstring {
    const self = handleFrom(core) orelse return null;
    const b = Text.init(env, block) orelse return null;
    defer b.deinit();
    const h = Text.init(env, host) orelse return null;
    defer h.deinit();
    return forwardText(env, blk: {
        const p = forwardPort(port) catch |err| break :blk err;
        break :blk if (asked_on) |machine| self.core.forwardRequested(gpa, b.bytes, machine, h.bytes, p) else self.core.forwardOpen(gpa, b.bytes, h.bytes, p);
    });
}

fn forwardPort(port: c.jint) error{BadPort}!u16 {
    const p = std.math.cast(u16, port) orelse return error.BadPort;
    return if (p == 0) error.BadPort else p;
}

/// What a forward's making answered, or why it failed, as the text the app reads.
fn forwardText(env: Env, made: anyerror![]u8) c.jstring {
    const answer = made catch |err| {
        var buf: [96]u8 = undefined;
        const text = std.fmt.bufPrint(&buf, "{{\"status\":\"error\",\"code\":\"{s}\"}}", .{@errorName(err)}) catch return null;
        return jni.newString(gpa, env, text);
    };
    defer gpa.free(answer);
    return jni.newString(gpa, env, answer);
}

/// Opens a temporary exact-port callback for one live `client.url.open` request.
export fn Java_io_github_yhzion_velo_core_VeloCore_callbackForward(env: Env, _: c.jclass, core: c.jlong, call: c.jstring, block: c.jstring, host: c.jstring, port: c.jint, address: c.jstring, pid: c.jlong) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const id = Text.init(env, call) orelse return null;
    defer id.deinit();
    const pane = Text.init(env, block) orelse return null;
    defer pane.deinit();
    const h = Text.init(env, host) orelse return null;
    defer h.deinit();
    const bind = Text.init(env, address) orelse return null;
    defer bind.deinit();
    const p = std.math.cast(u16, port) orelse return null;
    if (p == 0 or pid < 0) return null;
    const hint: url_open.Callback = .{ .port = p, .host = h.bytes, .address = bind.bytes, .pid = if (pid > 0) pid else null };
    const answer = self.core.callbackForward(gpa, id.bytes, pane.bytes, hint) catch |err| {
        var buf: [96]u8 = undefined;
        const text = std.fmt.bufPrint(&buf, "{{\"status\":\"error\",\"code\":\"{s}\"}}", .{@errorName(err)}) catch return null;
        return jni.newString(gpa, env, text);
    };
    defer gpa.free(answer);
    const out = jni.newString(gpa, env, answer);
    if (out == null) self.core.callbackClose(id.bytes);
    return out;
}

export fn Java_io_github_yhzion_velo_core_VeloCore_callbackForwardLive(env: Env, _: c.jclass, core: c.jlong, id: c.jstring) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return c.JNI_FALSE;
    const name = Text.init(env, id) orelse return c.JNI_FALSE;
    defer name.deinit();
    return if (self.core.callbackForwardLive(name.bytes)) c.JNI_TRUE else c.JNI_FALSE;
}

export fn Java_io_github_yhzion_velo_core_VeloCore_callbackReady(env: Env, _: c.jclass, core: c.jlong, call: c.jstring) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return c.JNI_FALSE;
    const id = Text.init(env, call) orelse return c.JNI_FALSE;
    defer id.deinit();
    return if (self.core.callbackReady(id.bytes)) c.JNI_TRUE else c.JNI_FALSE;
}

/// forwardClose(core: Long, id: String)
/// Blocking: ends the forward `id`, its connections, and its tunnel block.
export fn Java_io_github_yhzion_velo_core_VeloCore_forwardClose(env: Env, _: c.jclass, core: c.jlong, id: c.jstring) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const name = Text.init(env, id) orelse return;
    defer name.deinit();
    self.core.forwardClose(name.bytes) catch {};
}

/// forwardSweep(core: Long): Boolean
/// Blocking: closes the tunnel blocks this client left behind; false when it could not look.
export fn Java_io_github_yhzion_velo_core_VeloCore_forwardSweep(_: Env, _: c.jclass, core: c.jlong) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return c.JNI_FALSE;
    self.core.forwardSweep() catch return c.JNI_FALSE;
    return c.JNI_TRUE;
}

/// panePorts(core: Long, block: String): String?
/// Blocking: asks the terminal `block` which ports its programs listen to (`Core.panePorts`).
/// `{"status":"ok"|"partial"|"unsupported","ports":[{port,address,target,process}],"total":N,"read":R}`, or
/// `{"status":"error","code","message","read":R}` when the server refused (a pane it no longer knows: `not_found`) or
/// nothing answered, and `{"status":"error","code"}` when the pane is not shown. From the ask on the pane is followed
/// (#799): each list read again on its `ports_changed` is told as a pane report, `onPaneReport`'s `{"portsChanged":…}`,
/// until the command `portsUnfollow`.
export fn Java_io_github_yhzion_velo_core_VeloCore_panePorts(env: Env, _: c.jclass, core: c.jlong, block: c.jstring) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const b = Text.init(env, block) orelse return null;
    defer b.deinit();
    const answer = self.core.panePorts(gpa, b.bytes) catch |err| {
        var buf: [96]u8 = undefined;
        const text = std.fmt.bufPrint(&buf, "{{\"status\":\"error\",\"code\":\"{s}\"}}", .{@errorName(err)}) catch return null;
        return jni.newString(gpa, env, text);
    };
    defer gpa.free(answer);
    return jni.newString(gpa, env, answer);
}

/// blockActions(core: Long, block: String): String?
/// Blocking: asks the pane `block`, one of another creator than Rex's terminal, what a person can do with it now
/// (`Core.blockActions`, #1388). `{"status":"ok","actions":[{title,method,args?,press?,checked,disabledReason?}]}`, or
/// `{"status":"error","code","message"?}` when the server refused, nothing answered or the pane is not shown.
export fn Java_io_github_yhzion_velo_core_VeloCore_blockActions(env: Env, _: c.jclass, core: c.jlong, block: c.jstring) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const b = Text.init(env, block) orelse return null;
    defer b.deinit();
    const answer = self.core.blockActions(gpa, b.bytes) catch |err| {
        var buf: [96]u8 = undefined;
        const text = std.fmt.bufPrint(&buf, "{{\"status\":\"error\",\"code\":\"{s}\"}}", .{@errorName(err)}) catch return null;
        return jni.newString(gpa, env, text);
    };
    defer gpa.free(answer);
    return jni.newString(gpa, env, answer);
}

/// rowMenuAt(core: Long, block: String, x: Float, y: Float): Long
/// The ticket of the menu the core keeps for the row of a file browser's pane `block` at its pixel (x, y)
/// (`Core.rowMenuAt`, #1394): 0 when the pane takes none there. Nothing is sent and nothing opens.
export fn Java_io_github_yhzion_velo_core_VeloCore_rowMenuAt(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    x: c.jfloat,
    y: c.jfloat,
) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return 0;
    const id = Text.init(env, block) orelse return 0;
    defer id.deinit();
    return @bitCast(self.core.rowMenuAt(id.bytes, x, y));
}

/// rowMenu(core: Long, ticket: Long): String?
/// Blocking: asks the pane's program for the menu of `ticket` (`Core.rowMenu`, #1394). `{"status":"ok","path":…,
/// "rows":[{title,separator,disabledReason?,copyPath?}]}`, `{"status":"none"}` or `{"status":"stale"}`; null when
/// the core could not answer.
export fn Java_io_github_yhzion_velo_core_VeloCore_rowMenu(env: Env, _: c.jclass, core: c.jlong, ticket: c.jlong) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const answer = self.core.rowMenu(gpa, @bitCast(ticket)) catch return null;
    defer gpa.free(answer);
    return jni.newString(gpa, env, answer);
}

/// rowMenuRun(core: Long, ticket: Long, item: Int): Boolean
/// Sends the `item`th row's action of the menu `ticket` once (`Core.rowMenuRun`, #1394); false, with nothing sent,
/// for a row below 0, a separator, a disabled row or a menu that is gone.
export fn Java_io_github_yhzion_velo_core_VeloCore_rowMenuRun(_: Env, _: c.jclass, core: c.jlong, ticket: c.jlong, item: c.jint) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return 0;
    if (item < 0) return 0;
    return @intFromBool(self.core.rowMenuRun(@bitCast(ticket), @intCast(item)));
}

/// rowMenuClose(core: Long, ticket: Long): Unit
/// Forgets the menu `ticket` (`Core.rowMenuClose`, #1394): the view dismissed it, or fell back to its tools.
export fn Java_io_github_yhzion_velo_core_VeloCore_rowMenuClose(_: Env, _: c.jclass, core: c.jlong, ticket: c.jlong) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    self.core.rowMenuClose(@bitCast(ticket));
}

/// rowMenuCurrent(core: Long, ticket: Long): Boolean
/// Whether the menu `ticket` is still its pane's (`Core.rowMenuCurrent`, #1394): its pane, cell and session are the
/// same, also after a `none` answer.
export fn Java_io_github_yhzion_velo_core_VeloCore_rowMenuCurrent(_: Env, _: c.jclass, core: c.jlong, ticket: c.jlong) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return 0;
    return @intFromBool(self.core.rowMenuCurrent(@bitCast(ticket)));
}

/// key(core: Long, block: String, keyCode: Int, metaState: Int, unicode: Int, action: Int, plain: Int)
export fn Java_io_github_yhzion_velo_core_VeloCore_key(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    key_code: c.jint,
    meta_state: c.jint,
    unicode: c.jint,
    action: c.jint,
    plain: c.jint,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const block_text = Text.init(env, block) orelse return;
    defer block_text.deinit();
    self.core.key(
        block_text.bytes,
        key_code,
        meta_state,
        @bitCast(unicode),
        std.math.cast(u8, action) orelse return,
        @bitCast(plain),
    );
}

/// paneSurface(core: Long, block: String, surface: Surface?, widthPx: Int, heightPx: Int)
/// A null surface detaches. The pane owns the ANativeWindow reference and releases it.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneSurface(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    surface: c.jobject,
    width_px: c.jint,
    height_px: c.jint,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const block_text = Text.init(env, block) orelse return;
    defer block_text.deinit();
    const window: ?*anyopaque = if (surface == null) null else ANativeWindow_fromSurface(env, surface);
    self.core.paneSurface(block_text.bytes, window, @intCast(@max(width_px, 0)), @intCast(@max(height_px, 0)));
    if (window != null) self.watchScroll(block_text.bytes);
}

/// panePreview(core: Long, block: String, surface: Surface?, widthPx: Int, heightPx: Int)
/// `paneSurface` for a surface that draws the pane without the pane being shown.
export fn Java_io_github_yhzion_velo_core_VeloCore_panePreview(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    surface: c.jobject,
    width_px: c.jint,
    height_px: c.jint,
    minimized: c.jboolean,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const block_text = Text.init(env, block) orelse return;
    defer block_text.deinit();
    const window: ?*anyopaque = if (surface == null) null else ANativeWindow_fromSurface(env, surface);
    const w: u32 = @intCast(@max(width_px, 0));
    const h: u32 = @intCast(@max(height_px, 0));
    if (minimized != 0) self.core.minimizedPreview(block_text.bytes, window, w, h) else self.core.panePreview(block_text.bytes, window, w, h);
}

/// paneResume(core: Long, block: String, surface: Surface?, widthPx: Int, heightPx: Int)
/// `paneSurface` for a pane that is shown again where it was shown before its preview.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneResume(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    surface: c.jobject,
    width_px: c.jint,
    height_px: c.jint,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const block_text = Text.init(env, block) orelse return;
    defer block_text.deinit();
    const window: ?*anyopaque = if (surface == null) null else ANativeWindow_fromSurface(env, surface);
    self.core.paneResume(block_text.bytes, window, @intCast(@max(width_px, 0)), @intCast(@max(height_px, 0)));
    if (window != null) self.watchScroll(block_text.bytes);
}

/// paneSuspend(core: Long, block: String)
/// Detach the pane's surface because the app left the screen.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneSuspend(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const block_text = Text.init(env, block) orelse return;
    defer block_text.deinit();
    self.core.paneSuspend(block_text.bytes);
}

/// paneScale(core: Long, block: String, scale: Float, live: Boolean)
export fn Java_io_github_yhzion_velo_core_VeloCore_paneScale(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    scale: c.jfloat,
    live: c.jboolean,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const block_text = Text.init(env, block) orelse return;
    defer block_text.deinit();
    self.core.paneScale(block_text.bytes, scale, live != 0);
}

/// Drag distance and pointer position, in surface pixels.
export fn Java_io_github_yhzion_velo_core_VeloCore_panePan(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    dx_px: c.jfloat,
    dy_px: c.jfloat,
    x_px: c.jfloat,
    y_px: c.jfloat,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const block_text = Text.init(env, block) orelse return;
    defer block_text.deinit();
    self.core.panePan(block_text.bytes, dx_px, dy_px, x_px, y_px);
}

/// A pointer's scroll (a wheel, a trackpad reported as one) and the pointer's position, in
/// surface pixels, each as a finger's drag: positive `dy` shows earlier rows, as a finger
/// dragging down; a negative `dx` shows later columns of a grid wider than the surface, as a
/// finger dragging left (the app turns a wheel's right into it, #550).
export fn Java_io_github_yhzion_velo_core_VeloCore_panePointerScroll(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    dx_px: c.jfloat,
    dy_px: c.jfloat,
    x_px: c.jfloat,
    y_px: c.jfloat,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const block_text = Text.init(env, block) orelse return;
    defer block_text.deinit();
    self.core.panePointerScroll(block_text.bytes, dx_px, dy_px, x_px, y_px);
}

/// Negative values mean error: -1 unavailable, -2 invalid regex pattern (#928).
/// Otherwise bits 32..61 hold the count, bits 0..31 the one-based position,
/// and bit 62 indicates remaining search work.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneFind(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    needle: c.jstring,
    direction: c.jint,
    top_inset_px: c.jint,
    options: c.jint,
) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return -1;
    const id = Text.init(env, block) orelse return -1;
    defer id.deinit();
    const query = Text.init(env, needle) orelse return -1;
    defer query.deinit();
    const inset: f32 = @floatFromInt(@max(top_inset_px, 0));
    const result = self.core.paneFind(id.bytes, query.bytes, direction, inset, @bitCast(options)) catch |err| {
        return switch (err) {
            error.InvalidPattern => -2,
            else => -1,
        };
    };
    return (@as(i64, @intFromBool(result.pending)) << 62) | (@as(i64, result.count) << 32) | result.position;
}

/// paneCopy(core: Long, block: String): String
/// Kotlin declares a non-null String: returns "" when the pane or its text is unavailable.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneCopy(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    viewport: c.jboolean,
) callconv(.c) c.jstring {
    const text: ?[]u8 = copy: {
        const self = handleFrom(core) orelse break :copy null;
        const block_text = Text.init(env, block) orelse break :copy null;
        defer block_text.deinit();
        if (viewport != 0) break :copy self.core.paneViewportText(gpa, block_text.bytes) catch null;
        break :copy self.core.paneCopy(gpa, block_text.bytes) catch null;
    };
    defer if (text) |bytes| gpa.free(bytes);
    return jni.newString(gpa, env, text orelse "") orelse jni.newString(gpa, env, "");
}

/// paneBracketedPaste(core: Long, block: String): Boolean
/// False when the pane is unavailable: the paste is then asked about, never framed unseen.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneBracketedPaste(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return 0;
    const block_text = Text.init(env, block) orelse return 0;
    defer block_text.deinit();
    return @intFromBool(self.core.paneBracketedPaste(block_text.bytes));
}

/// inputWentOn(core: Long, before: String, after: String): Boolean
export fn Java_io_github_yhzion_velo_core_VeloCore_inputWentOn(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    before: c.jstring,
    after: c.jstring,
) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return 0;
    const before_text = Text.init(env, before) orelse return 0;
    defer before_text.deinit();
    const after_text = Text.init(env, after) orelse return 0;
    defer after_text.deinit();
    return @intFromBool(self.core.inputWentOn(before_text.bytes, after_text.bytes));
}

/// heldPane(core: Long): String?
export fn Java_io_github_yhzion_velo_core_VeloCore_heldPane(env: Env, _: c.jclass, core: c.jlong) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const block = (self.core.heldPane(gpa) catch null) orelse return null;
    defer gpa.free(block);
    return jni.newString(gpa, env, block);
}

/// paneLink(core: Long, block: String, x: Float, y: Float): String?
/// The link under the surface point as JSON (`Core.paneLink`), or null when there is none.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneLink(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    x: c.jfloat,
    y: c.jfloat,
) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const id = Text.init(env, block) orelse return null;
    defer id.deinit();
    const text = (self.core.paneLink(gpa, id.bytes, x, y) catch null) orelse return null;
    defer gpa.free(text);
    return jni.newString(gpa, env, text);
}

/// paneMarkLink(core: Long, block: String, x: Float, y: Float): Boolean
/// Underlines the link under the point until paneUnmarkLink; false when there is none.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneMarkLink(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    x: c.jfloat,
    y: c.jfloat,
) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return 0;
    const id = Text.init(env, block) orelse return 0;
    defer id.deinit();
    return @intFromBool(self.core.paneMarkLink(id.bytes, x, y));
}

/// paneUnmarkLink(core: Long, block: String)
export fn Java_io_github_yhzion_velo_core_VeloCore_paneUnmarkLink(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const id = Text.init(env, block) orelse return;
    defer id.deinit();
    self.core.paneUnmarkLink(id.bytes);
}

/// paneImageList(core: Long, block: String): String?
/// The images the pane's terminal holds, in the viewer's order, as JSON (`Core.paneImageList`); null with no such pane.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneImageList(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const id = Text.init(env, block) orelse return null;
    defer id.deinit();
    const text = (self.core.paneImageList(gpa, id.bytes) catch null) orelse return null;
    defer gpa.free(text);
    return jni.newString(gpa, env, text);
}

/// paneImageAt(core: Long, block: String, x: Float, y: Float): String?
/// The image the pane's last frame drew over the surface point (x, y), as JSON (`Core.paneImageAt`); null when none did.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneImageAt(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    x: c.jfloat,
    y: c.jfloat,
) callconv(.c) c.jstring {
    const self = handleFrom(core) orelse return null;
    const id = Text.init(env, block) orelse return null;
    defer id.deinit();
    const text = (self.core.paneImageAt(gpa, id.bytes, x, y) catch null) orelse return null;
    defer gpa.free(text);
    return jni.newString(gpa, env, text);
}

/// paneImagePixels(core: Long, block: String, id: Long, generation: Long, maxSide: Int): ByteArray?
/// One image of the pane for the viewer (`Core.paneImagePixels`): its width and height as two u32,
/// then straight RGBA. Null when the storage holds no such image.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneImagePixels(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    id: c.jlong,
    generation: c.jlong,
    max_side: c.jint,
) callconv(.c) c.jbyteArray {
    const self = handleFrom(core) orelse return null;
    const id_text = Text.init(env, block) orelse return null;
    defer id_text.deinit();
    // An id is a u32 the app carries as a Long: the terminal numbers the images a program gave no id from
    // 2147483647 up.
    if (id < 0 or id > std.math.maxInt(u32) or generation < 0 or max_side < 0) return null;
    const bytes = (self.core.paneImagePixels(gpa, id_text.bytes, @intCast(id), @intCast(generation), @intCast(max_side)) catch null) orelse return null;
    defer gpa.free(bytes);
    const out = env.*.*.NewByteArray.?(env, @intCast(bytes.len)) orelse return null;
    env.*.*.SetByteArrayRegion.?(env, out, 0, @intCast(bytes.len), @ptrCast(bytes.ptr));
    return out;
}

/// paneClick(core: Long, block: String, x: Float, y: Float): Boolean
/// A tap that the pane's program takes as a left click at the tapped cell; false, with nothing
/// sent, when the program does not take the mouse.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneClick(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    x: c.jfloat,
    y: c.jfloat,
) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return 0;
    const id = Text.init(env, block) orelse return 0;
    defer id.deinit();
    return @intFromBool(self.core.paneClick(id.bytes, x, y));
}

export fn Java_io_github_yhzion_velo_core_VeloCore_paneSelectWord(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    x: c.jfloat,
    y: c.jfloat,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const id = Text.init(env, block) orelse return;
    defer id.deinit();
    self.core.paneSelectWord(id.bytes, x, y);
}

export fn Java_io_github_yhzion_velo_core_VeloCore_paneMoveSelectionHandle(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    start: c.jboolean,
    x: c.jfloat,
    y: c.jfloat,
) callconv(.c) c.jintArray {
    const self = handleFrom(core) orelse return null;
    const id = Text.init(env, block) orelse return null;
    defer id.deinit();
    const bounds = self.core.paneMoveSelectionHandle(id.bytes, start != 0, x, y) orelse return null;
    const out = env.*.*.NewIntArray.?(env, bounds.len) orelse return null;
    env.*.*.SetIntArrayRegion.?(env, out, 0, bounds.len, &bounds);
    return out;
}

/// panePointerSelect(core: Long, block: String, step: Int, x: Float, y: Float, clicks: Int, extend: Boolean): Int
/// A step of a mouse's or a trackpad's selection (`Pane.pointerSelect`); bit 0 selected, bit 1 scroll up, bit 2 down.
export fn Java_io_github_yhzion_velo_core_VeloCore_panePointerSelect(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    step: c.jint,
    x: c.jfloat,
    y: c.jfloat,
    clicks: c.jint,
    extend: c.jboolean,
) callconv(.c) c.jint {
    const self = handleFrom(core) orelse return 0;
    const id = Text.init(env, block) orelse return 0;
    defer id.deinit();
    return self.core.panePointerSelect(id.bytes, step, x, y, clicks, extend != 0);
}

export fn Java_io_github_yhzion_velo_core_VeloCore_paneSelectionBounds(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
) callconv(.c) c.jintArray {
    const self = handleFrom(core) orelse return null;
    const id = Text.init(env, block) orelse return null;
    defer id.deinit();
    const bounds = self.core.paneSelectionBounds(id.bytes) orelse return null;
    const out = env.*.*.NewIntArray.?(env, bounds.len) orelse return null;
    env.*.*.SetIntArrayRegion.?(env, out, 0, bounds.len, &bounds);
    return out;
}

export fn Java_io_github_yhzion_velo_core_VeloCore_paneCopyModeKey(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    key: c.jint,
    extend: c.jboolean,
) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return 0;
    const id = Text.init(env, block) orelse return 0;
    defer id.deinit();
    return @intFromBool(self.core.paneCopyModeKey(id.bytes, key, extend != 0));
}

export fn Java_io_github_yhzion_velo_core_VeloCore_paneJump(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    to: c.jint,
) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return 0;
    const id = Text.init(env, block) orelse return 0;
    defer id.deinit();
    return @intFromBool(self.core.paneJump(id.bytes, to));
}

export fn Java_io_github_yhzion_velo_core_VeloCore_paneSelectedText(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
) callconv(.c) c.jstring {
    const text: ?[]u8 = copy: {
        const self = handleFrom(core) orelse break :copy null;
        const id = Text.init(env, block) orelse break :copy null;
        defer id.deinit();
        break :copy self.core.paneSelectedText(gpa, id.bytes) catch null;
    };
    defer if (text) |bytes| gpa.free(bytes);
    return jni.newString(gpa, env, text orelse "") orelse jni.newString(gpa, env, "");
}

/// paneSwaps(core: Long, block: String): Long
/// How many frames the pane's surfaces have taken; the same number again is the same picture.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneSwaps(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return 0;
    const block_text = Text.init(env, block) orelse return 0;
    defer block_text.deinit();
    return @bitCast(self.core.paneSwaps(block_text.bytes));
}

/// paneGeneration(core: Long, block: String): Long
/// Which pane of `block` this is: the number changes when the pane of the block is made anew
/// (`Core.paneGeneration`, #532), which the card of a tab of another session compares between
/// its looks (#511). 0 for no such pane.
export fn Java_io_github_yhzion_velo_core_VeloCore_paneGeneration(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
) callconv(.c) c.jlong {
    const self = handleFrom(core) orelse return 0;
    const block_text = Text.init(env, block) orelse return 0;
    defer block_text.deinit();
    return @bitCast(self.core.paneGeneration(block_text.bytes));
}

/// paneHasSelection(core: Long, block: String): Boolean
export fn Java_io_github_yhzion_velo_core_VeloCore_paneHasSelection(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return 0;
    const block_text = Text.init(env, block) orelse return 0;
    defer block_text.deinit();
    return @intFromBool(self.core.paneHasSelection(block_text.bytes));
}

/// paneClearSelection(core: Long, block: String)
export fn Java_io_github_yhzion_velo_core_VeloCore_paneClearSelection(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const block_text = Text.init(env, block) orelse return;
    defer block_text.deinit();
    self.core.paneClearSelection(block_text.bytes);
}

/// panePreedit(core: Long, block: String, text: String)
/// The keyboard's composition to draw at the pane's cursor ("" clears it).
export fn Java_io_github_yhzion_velo_core_VeloCore_panePreedit(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
    text: c.jstring,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const block_text = Text.init(env, block) orelse return;
    defer block_text.deinit();
    const preedit = Text.init(env, text) orelse return;
    defer preedit.deinit();
    self.core.panePreedit(block_text.bytes, preedit.bytes);
}

// ---- io.github.yhzion.velo.TailnetNative: the process-wide Tailscale node ----

/// start(dir, hostname, controlUrl, logoutOnly, sendLogs): null when started, else why not.
export fn Java_io_github_yhzion_velo_TailnetNative_start(
    env: Env,
    _: c.jclass,
    dir: c.jstring,
    hostname: c.jstring,
    control_url: c.jstring,
    logout_only: c.jboolean,
    send_logs: c.jboolean,
) callconv(.c) c.jstring {
    const err_name: []const u8 = start: {
        const dir_text = Text.init(env, dir) orelse break :start "OutOfMemory";
        defer dir_text.deinit();
        const host_text = Text.init(env, hostname) orelse break :start "OutOfMemory";
        defer host_text.deinit();
        const dir_z = gpa.dupeSentinel(u8, dir_text.bytes, 0) catch break :start "OutOfMemory";
        defer gpa.free(dir_z);
        const host_z = gpa.dupeSentinel(u8, host_text.bytes, 0) catch break :start "OutOfMemory";
        defer gpa.free(host_z);
        const url_text = Text.init(env, control_url) orelse break :start "OutOfMemory";
        defer url_text.deinit();
        const url_z = gpa.dupeSentinel(u8, url_text.bytes, 0) catch break :start "OutOfMemory";
        defer gpa.free(url_z);
        tailnet.start(dir_z, host_z, url_z, logout_only != 0, send_logs != 0) catch |err| break :start @errorName(err);
        return null;
    };
    return jni.newString(gpa, env, err_name);
}

/// stop()
export fn Java_io_github_yhzion_velo_TailnetNative_stop(_: Env, _: c.jclass) callconv(.c) void {
    tailnet.stop();
}

/// statusJson(): String  (see sys/tailnet.zig `statusJson`; "{}" when stopped)
export fn Java_io_github_yhzion_velo_TailnetNative_statusJson(env: Env, _: c.jclass) callconv(.c) c.jstring {
    const json = tailnet.statusJson(gpa) catch return jni.newString(gpa, env, "{}");
    defer gpa.free(json);
    return jni.newString(gpa, env, json);
}

/// lockStatusJson(): String?  (see sys/tailnet.zig `lockStatusJson`; null when stopped or unreadable)
export fn Java_io_github_yhzion_velo_TailnetNative_lockStatusJson(env: Env, _: c.jclass) callconv(.c) c.jstring {
    const json = tailnet.lockStatusJson(gpa) orelse return null;
    defer gpa.free(json);
    return jni.newString(gpa, env, json);
}

/// logout(): String?  Null when logged out, else why not.
export fn Java_io_github_yhzion_velo_TailnetNative_logout(env: Env, _: c.jclass) callconv(.c) c.jstring {
    var buf: [256]u8 = undefined;
    const failed = tailnet.logout(&buf) orelse return null;
    return jni.newString(gpa, env, failed);
}

/// get200(url: String, timeoutMs: Int): String?  The body of a 200 answer through the
/// node, else null.
export fn Java_io_github_yhzion_velo_TailnetNative_get200(
    env: Env,
    _: c.jclass,
    url: c.jstring,
    timeout_ms: c.jint,
) callconv(.c) c.jstring {
    const url_text = Text.init(env, url) orelse return null;
    defer url_text.deinit();
    const url_z = gpa.dupeSentinel(u8, url_text.bytes, 0) catch return null;
    defer gpa.free(url_z);
    const body = tailnet.get200(gpa, url_z, std.math.cast(u31, timeout_ms) orelse return null) orelse return null;
    defer gpa.free(body);
    return jni.newString(gpa, env, body);
}

/// candidatePorts(scheme: String): IntArray?  The ports a locator of the scheme that names
/// none is tried on, first to last (net/Ports.zig); none for another scheme. Null without
/// memory. The tailnet sweep asks them in turn (Tailnet.kt).
export fn Java_io_github_yhzion_velo_TailnetNative_candidatePorts(env: Env, _: c.jclass, scheme: c.jstring) callconv(.c) c.jintArray {
    const scheme_text = Text.init(env, scheme) orelse return null;
    defer scheme_text.deinit();
    const found = net_ports.ofScheme(scheme_text.bytes);
    var ints: [net_ports.max]c.jint = undefined;
    for (found, 0..) |port, i| ints[i] = @intCast(port);
    const out = env.*.*.NewIntArray.?(env, @intCast(found.len)) orelse return null;
    env.*.*.SetIntArrayRegion.?(env, out, 0, @intCast(found.len), &ints);
    return out;
}

// ---- io.github.yhzion.velo.SshNative: the process-wide SSH pool (sys/ssh.zig) ----
//
// An Int result is 0 for success, an errno value as native/tailscale/ssh.go returns it
// (EPERM: no init yet), or -1 when the native library has no SSH pool. A string argument
// the call cannot take is EINVAL when it is null or holds U+0000 (C cannot take it), and
// ENOMEM when there was no memory for it (`CText.errno`). Every string argument passes
// through `CText`, which zeroes its copy: keys, passphrases and passwords among them.

const CText = jni.CText;
const einval: c.jint = @backingInt(std.posix.E.INVAL);
const enomem: c.jint = @backingInt(std.posix.E.NOMEM);
const eio: c.jint = @backingInt(std.posix.E.IO);

/// Zero and free a C string of the pool that may hold a key.
fn freeSecret(text: ?[*:0]u8) void {
    const p = text orelse return;
    std.crypto.secureZero(u8, std.mem.span(p));
    std.c.free(p);
}

/// A new Java String[] of `strings`; null on failure. Each passes through
/// `newSecretString`: a private key is among them.
fn stringArray(env: Env, strings: []const []const u8) c.jobjectArray {
    const class = env.*.*.FindClass.?(env, "java/lang/String");
    if (jni.clearException(env) or class == null) return null;
    defer env.*.*.DeleteLocalRef.?(env, class);
    const array = env.*.*.NewObjectArray.?(env, @intCast(strings.len), class, null);
    if (jni.clearException(env) or array == null) return null;
    for (strings, 0..) |string, i| {
        const element = jni.newSecretString(gpa, env, string) orelse return null;
        env.*.*.SetObjectArrayElement.?(env, array, @intCast(i), element);
        env.*.*.DeleteLocalRef.?(env, element);
        if (jni.clearException(env)) return null;
    }
    return array;
}

/// init(stateDir: String): Int  Makes the pool, which remembers server sockets in
/// stateDir (host-endpoints.json). Again with the same directory: 0; another: EEXIST.
export fn Java_io_github_yhzion_velo_SshNative_init(env: Env, _: c.jclass, state_dir: c.jstring) callconv(.c) c.jint {
    const rc = initSsh(env, state_dir);
    // A failed init is for good: the dials the pool refuses stop the core (ssh_unavailable).
    ssh.initDone(rc);
    return rc;
}

fn initSsh(env: Env, state_dir: c.jstring) c.jint {
    const a = ssh.load() orelse return ssh.unavailable;
    const dir = CText.init(gpa, env, state_dir) catch |err| return CText.errno(err);
    defer dir.deinit(gpa);
    return a.init(dir.bytes);
}

/// questions(): String?  The JSON array of the questions waiting for an answer, oldest
/// first; null before init or without the pool.
export fn Java_io_github_yhzion_velo_SshNative_questions(env: Env, _: c.jclass) callconv(.c) c.jstring {
    const a = ssh.load() orelse return null;
    var out: ?[*:0]u8 = null;
    const rc = a.questions(&out);
    defer if (out) |text| std.c.free(text);
    if (rc != 0) return null;
    return jni.newString(gpa, env, std.mem.span(out orelse return null));
}

/// answer(id: Long, answer: String, ok: Boolean): Boolean  Answers question id (ok false
/// declines it). False when it no longer waits (or before init, or without the pool).
export fn Java_io_github_yhzion_velo_SshNative_answer(
    env: Env,
    _: c.jclass,
    id: c.jlong,
    answer: c.jstring,
    ok: c.jboolean,
) callconv(.c) c.jboolean {
    const a = ssh.load() orelse return c.JNI_FALSE;
    const text = CText.init(gpa, env, answer) catch return c.JNI_FALSE;
    defer text.deinit(gpa);
    return if (a.answer(id, text.bytes, @intFromBool(ok != 0)) == 0) c.JNI_TRUE else c.JNI_FALSE;
}

/// setIdentities(pems: Array<String>): Int  The keys logins offer, in order: the phone key
/// first, then imported keys as imported; a login offers the first five. Each is
/// unencrypted OpenSSH or PEM; an empty array clears them. EINVAL: a null array or
/// element (the keys stay as they were). 1000+N: a key that does not parse was left out,
/// N the place of the first (from 1); the others are set.
export fn Java_io_github_yhzion_velo_SshNative_setIdentities(env: Env, _: c.jclass, pems: c.jobjectArray) callconv(.c) c.jint {
    const a = ssh.load() orelse return ssh.unavailable;
    if (pems == null) return einval;
    const n: usize = @intCast(env.*.*.GetArrayLength.?(env, pems));
    const keys = gpa.alloc(CText, n) catch return enomem;
    var opened: usize = 0;
    defer {
        for (keys[0..opened]) |key| key.deinit(gpa);
        gpa.free(keys);
    }
    const texts = gpa.alloc([]const u8, n) catch return enomem;
    defer gpa.free(texts);
    for (keys, texts, 0..) |*key, *text, i| {
        const element = env.*.*.GetObjectArrayElement.?(env, pems, @intCast(i));
        if (jni.clearException(env)) return einval;
        defer if (element != null) env.*.*.DeleteLocalRef.?(env, element);
        key.* = CText.init(gpa, env, element) catch |err| return CText.errno(err);
        opened += 1;
        text.* = key.bytes;
    }
    const json = ssh.identitiesJson(gpa, texts) catch return enomem;
    defer {
        std.crypto.secureZero(u8, json);
        gpa.free(json);
    }
    return a.set_identities(json.ptr);
}

/// generateKey(comment: String): Array<String>?  A new Ed25519 key: [pem (unencrypted
/// OpenSSH), publicLine (authorized_keys line ending in comment)]; null on failure.
/// Needs no init.
export fn Java_io_github_yhzion_velo_SshNative_generateKey(env: Env, _: c.jclass, comment: c.jstring) callconv(.c) c.jobjectArray {
    const a = ssh.load() orelse return null;
    const text = CText.init(gpa, env, comment) catch return null;
    defer text.deinit(gpa);
    var pem: ?[*:0]u8 = null;
    var public: ?[*:0]u8 = null;
    const rc = a.generate_key(text.bytes, &pem, &public);
    defer freeSecret(pem);
    defer if (public) |line| std.c.free(line);
    if (rc != 0) return null;
    return stringArray(env, &.{ std.mem.span(pem orelse return null), std.mem.span(public orelse return null) });
}

/// decryptKey(pem: String, passphrase: String?, pemOut: Array<String?>): Int  Opens an
/// imported key with its passphrase (null or "" for none). 0: pemOut[0] is the key as
/// unencrypted OpenSSH PEM. EACCES: the passphrase is missing or wrong. EINVAL: not a key
/// the app can use (or pemOut is empty). Needs no init.
export fn Java_io_github_yhzion_velo_SshNative_decryptKey(
    env: Env,
    _: c.jclass,
    pem: c.jstring,
    passphrase: c.jstring,
    pem_out: c.jobjectArray,
) callconv(.c) c.jint {
    const a = ssh.load() orelse return ssh.unavailable;
    if (pem_out == null or env.*.*.GetArrayLength.?(env, pem_out) < 1) return einval;
    const key = CText.init(gpa, env, pem) catch |err| return CText.errno(err);
    defer key.deinit(gpa);
    const pass: ?CText = if (passphrase == null) null else (CText.init(gpa, env, passphrase) catch |err| return CText.errno(err));
    defer if (pass) |p| p.deinit(gpa);
    var out: ?[*:0]u8 = null;
    const rc = a.decrypt_key(key.bytes, if (pass) |p| p.bytes else null, &out);
    defer freeSecret(out);
    if (rc != 0) return rc;
    const text = jni.newSecretString(gpa, env, std.mem.span(out orelse return eio)) orelse return enomem;
    env.*.*.SetObjectArrayElement.?(env, pem_out, 0, text);
    env.*.*.DeleteLocalRef.?(env, text);
    if (jni.clearException(env)) return einval;
    return 0;
}

/// Install only over the connection identified by the answered password question. No redial.
export fn Java_io_github_yhzion_velo_SshNative_installKeyForLogin(
    env: Env,
    _: c.jclass,
    locator: c.jstring,
    login_id: c.jlong,
    public_line: c.jstring,
    timeout_ms: c.jint,
) callconv(.c) c.jint {
    const a = ssh.load() orelse return ssh.unavailable;
    const target = CText.init(gpa, env, locator) catch |err| return CText.errno(err);
    defer target.deinit(gpa);
    const line = CText.init(gpa, env, public_line) catch |err| return CText.errno(err);
    defer line.deinit(gpa);
    return a.install_key_for_login(target.bytes, login_id, line.bytes, timeout_ms);
}

/// remembered(locator: String): String?  What the pool remembers for the target, as JSON:
/// {"socket": its server socket or "", "refused_until": until when the host's refusal of
/// the forward holds, in unix seconds, 0 for none}. Null before init, for a malformed
/// locator, or without the pool.
export fn Java_io_github_yhzion_velo_SshNative_remembered(env: Env, _: c.jclass, locator: c.jstring) callconv(.c) c.jstring {
    const a = ssh.load() orelse return null;
    const target = CText.init(gpa, env, locator) catch return null;
    defer target.deinit(gpa);
    var out: ?[*:0]u8 = null;
    const rc = a.remembered(target.bytes, &out);
    defer if (out) |text| std.c.free(text);
    if (rc != 0) return null;
    return jni.newString(gpa, env, std.mem.span(out orelse return null));
}

/// forgetSocket(locator: String): Int  Forgets the target's server socket and refusal;
/// its connection and streams stay, and the next stream probes again.
export fn Java_io_github_yhzion_velo_SshNative_forgetSocket(env: Env, _: c.jclass, locator: c.jstring) callconv(.c) c.jint {
    const a = ssh.load() orelse return ssh.unavailable;
    const target = CText.init(gpa, env, locator) catch |err| return CText.errno(err);
    defer target.deinit(gpa);
    return a.forget_socket(target.bytes);
}

/// forget(locator: String): Int  Drops the target's connection and its remembered
/// socket and refusal.
export fn Java_io_github_yhzion_velo_SshNative_forget(env: Env, _: c.jclass, locator: c.jstring) callconv(.c) c.jint {
    const a = ssh.load() orelse return ssh.unavailable;
    const target = CText.init(gpa, env, locator) catch |err| return CText.errno(err);
    defer target.deinit(gpa);
    return a.forget(target.bytes);
}

/// setRoute(locator: String, json: String): Int  The jump hosts the login is reached through, in order, as the JSON
/// the app keeps for its route ({"jumps": [...]}); "" reaches the login by its own address. EINVAL: a malformed
/// locator or a route the pool refuses (the route stays as it was); EPERM: no init.
export fn Java_io_github_yhzion_velo_SshNative_setRoute(env: Env, _: c.jclass, locator: c.jstring, json: c.jstring) callconv(.c) c.jint {
    const a = ssh.load() orelse return ssh.unavailable;
    const target = CText.init(gpa, env, locator) catch |err| return CText.errno(err);
    defer target.deinit(gpa);
    const route = CText.init(gpa, env, json) catch |err| return CText.errno(err);
    defer route.deinit(gpa);
    return a.set_route(target.bytes, route.bytes);
}

/// terminalEffects(bell: Boolean, muted: Boolean): Int — post (1), sound (2), mark the tab (4).
export fn Java_io_github_yhzion_velo_core_VeloCore_terminalEffects(_: Env, _: c.jclass, bell: c.jboolean, muted: c.jboolean) callconv(.c) c.jint {
    return @import("rex/PaneEvents.zig").terminalEffects(bell != 0, muted != 0);
}

// ---- io.github.yhzion.velo.core.VeloCore: when the SSH pool's questions are read (rex/SshQuestionPoll.zig, #580) ----
//
// Pure decisions with no state; they need no core and no pool. A remote crosses as one Int of
// bits and the Long time it entered reconnecting, a status as its code, a time as a Long below 0
// for none, and the poll as a Long that is 0 for no read (`SshQuestionPoll.wire`).

const ssh_poll = @import("rex/SshQuestionPoll.zig");

/// questionPollMs(remotes: IntArray, reconnectingSince: LongArray, asking: Boolean, now: Long): Long
/// How long until the next read of the SSH pool's questions, in ms; 0 for no read. One remote
/// for each place both arrays hold, read a piece at a time (`SshQuestionPoll.wire.pollOver`).
export fn Java_io_github_yhzion_velo_core_VeloCore_questionPollMs(env: Env, _: c.jclass, remotes: c.jintArray, reconnecting_since: c.jlongArray, asking: c.jboolean, now: c.jlong) callconv(.c) c.jlong {
    const n_remotes: usize = if (remotes == null) 0 else @intCast(env.*.*.GetArrayLength.?(env, remotes));
    const n_since: usize = if (reconnecting_since == null) 0 else @intCast(env.*.*.GetArrayLength.?(env, reconnecting_since));
    const arrays: SshPollArrays = .{ .env = env, .remotes = remotes, .since = reconnecting_since };
    return ssh_poll.wire.pollOver(arrays, n_remotes, n_since, asking != 0, now);
}

/// questionPollMs's two arrays, read as `SshQuestionPoll.wire.pollOver` asks: a region at a time.
const SshPollArrays = struct {
    env: Env,
    remotes: c.jintArray,
    since: c.jlongArray,

    comptime {
        if (c.jint != i32 or c.jlong != i64) @compileError("SshQuestionPoll.wire reads jint as i32 and jlong as i64");
    }

    pub fn bits(a: SshPollArrays, at: usize, out: []i32) void {
        a.env.*.*.GetIntArrayRegion.?(a.env, a.remotes, @intCast(at), @intCast(out.len), out.ptr);
    }

    pub fn times(a: SshPollArrays, at: usize, out: []i64) void {
        a.env.*.*.GetLongArrayRegion.?(a.env, a.since, @intCast(at), @intCast(out.len), out.ptr);
    }
};

/// firstDialWaits(sshLogin: Boolean, nodeStarting: Boolean, sshReady: Boolean): Boolean
/// Whether a remote's first dial waits for the starting node, or an SSH login's for the pool.
export fn Java_io_github_yhzion_velo_core_VeloCore_firstDialWaits(_: Env, _: c.jclass, ssh_login: c.jboolean, node_starting: c.jboolean, ssh_ready: c.jboolean) callconv(.c) c.jboolean {
    return if (ssh_poll.firstDialWaits(ssh_login != 0, node_starting != 0, ssh_ready != 0)) c.JNI_TRUE else c.JNI_FALSE;
}

/// dialsWhenSshReady(sshLogin: Boolean, nodeStarting: Boolean): Boolean
/// Whether the SSH pool, now running, lets a waiting remote dial.
export fn Java_io_github_yhzion_velo_core_VeloCore_dialsWhenSshReady(_: Env, _: c.jclass, ssh_login: c.jboolean, node_starting: c.jboolean) callconv(.c) c.jboolean {
    return if (ssh_poll.dialsWhenSshReady(ssh_login != 0, node_starting != 0)) c.JNI_TRUE else c.JNI_FALSE;
}

/// reconnectingSince(previous: Long, status: Int, now: Long): Long
/// When a remote now in status entered reconnecting; below 0 for none.
export fn Java_io_github_yhzion_velo_core_VeloCore_reconnectingSince(_: Env, _: c.jclass, previous: c.jlong, status: c.jint, now: c.jlong) callconv(.c) c.jlong {
    return ssh_poll.wire.timeCode(ssh_poll.reconnectingSince(ssh_poll.wire.time(previous), ssh_poll.wire.status(status), now));
}

// ---- io.github.yhzion.velo.core.VeloCore: what a scanned QR code holds (net/QrCode.zig, #659) ----

const qr_code = @import("net/QrCode.zig");

/// qrCodes(codes: Array<String>): Int
/// What one camera frame's QR codes come to (#659): the index of the address to take, or below 0
/// the refusal to show (`QrCode.wire`). A frame that cannot be read is refused as holding no address.
export fn Java_io_github_yhzion_velo_core_VeloCore_qrCodes(env: Env, _: c.jclass, codes: c.jobjectArray) callconv(.c) c.jint {
    const strings = readStringArray(env, codes) catch return qr_code.wire.other;
    defer freeStrings(strings);
    return qr_code.wire.code(qr_code.pick(strings));
}

// ---- io.github.yhzion.velo.core.VeloCore: the links in a host's login message (rex/HostLinks.zig, #1328) ----

const host_links = @import("rex/HostLinks.zig");

/// hostLinks(message: String): IntArray?
/// The web links in what a host wrote while its login waits, as `HostLinks.find` gives them; null
/// without memory. Needs no core.
export fn Java_io_github_yhzion_velo_core_VeloCore_hostLinks(env: Env, _: c.jclass, message: c.jstring) callconv(.c) c.jintArray {
    const text = jni.stringToUtf8(gpa, env, message) catch return null;
    defer gpa.free(text);
    const found = host_links.find(gpa, text) catch return null;
    defer gpa.free(found);
    const out = env.*.*.NewIntArray.?(env, @intCast(found.len)) orelse return null;
    env.*.*.SetIntArrayRegion.?(env, out, 0, @intCast(found.len), found.ptr);
    return out;
}

// ---- io.github.yhzion.velo.core.VeloCore: the sidebar's folds Velo keeps (sidebar/Folds.zig, #668) ----

const sidebar_folds = @import("sidebar/Folds.zig");

/// keptFolds(input: String): String?  Of the folds in `input`, the ones whose remote is still
/// saved and whose session its remote still lists (a list not known forgets nothing), as JSON
/// (`sidebar/Folds.zig`); null for input of another shape or without memory. Needs no core.
export fn Java_io_github_yhzion_velo_core_VeloCore_keptFolds(env: Env, _: c.jclass, input: c.jstring) callconv(.c) c.jstring {
    if (input == null) return null;
    const text = jni.stringToUtf8(gpa, env, input) catch return null;
    defer gpa.free(text);
    const out = sidebar_folds.kept(gpa, text) catch return null;
    defer gpa.free(out);
    return jni.newString(gpa, env, out);
}

// ---- io.github.yhzion.velo.core.VeloCore: a tab row's swipe in the sidebar (sidebar/TabSwipe.zig, #662) ----

const tab_swipe = @import("sidebar/TabSwipe.zig");

/// tabSwipe(shown: Boolean, fromPx: Float, toPx: Float, revealPx: Float, widthPx: Float): Int
/// A tab row's drag moving from fromPx to toPx (left negative): where letting go leaves the row
/// (hidden 0, buttons 1, close 2) plus four times what is felt (none 0, on 1, off 2). Needs no core.
export fn Java_io_github_yhzion_velo_core_VeloCore_tabSwipe(_: Env, _: c.jclass, shown: c.jboolean, from_px: c.jfloat, to_px: c.jfloat, reveal_px: c.jfloat, width_px: c.jfloat) callconv(.c) c.jint {
    const row: tab_swipe.Row = .{ .shown = shown != 0, .reveal = reveal_px, .width = width_px };
    return tab_swipe.code(tab_swipe.step(row, from_px, to_px));
}

// ---- io.github.yhzion.velo.core.VeloCore: the folder new sessions start in (rex/model.zig, #1335) ----

const rex_model = @import("rex/model.zig");

/// fullPath(path: String): Boolean
/// Whether path is a full one, the only form of a folder a server starts a session in. Needs no core.
export fn Java_io_github_yhzion_velo_core_VeloCore_fullPath(env: Env, _: c.jclass, path: c.jstring) callconv(.c) c.jboolean {
    const text = Text.init(env, path) orelse return c.JNI_FALSE;
    defer text.deinit();
    return @intFromBool(rex_model.fullPath(text.bytes));
}

// ---- io.github.yhzion.velo.core.VeloCore: the key bar's Arrows key (input/ArrowStick.zig, #669) ----
//
// A pure decision with no state; it needs no core. The key crosses as the Long `ArrowStick.pack`
// gives: its state, what to send and to stop now, and when to ask again.

const arrow_stick = @import("input/ArrowStick.zig");

/// arrowStick(state: Long, event: Int, dx: Float, dy: Float, slop: Float, nowMillis: Long, holdMillis: Long): Long
/// The Arrows key after `event` (down 0, move 1, up 2, cancel 3, due 4) at `nowMillis`, the finger
/// `dx`, `dy` px from where it landed, with a dead zone of `slop` px and the hold's timing: the
/// delay from the finger's leaving the dead zone to the first send, and the interval of each axis
/// (the settings' Joystick part, #792).
export fn Java_io_github_yhzion_velo_core_VeloCore_arrowStick(_: Env, _: c.jclass, state: c.jlong, event: c.jint, dx: c.jfloat, dy: c.jfloat, slop: c.jfloat, now_millis: c.jlong, delay_millis: c.jlong, vertical_millis: c.jlong, horizontal_millis: c.jlong) callconv(.c) c.jlong {
    return arrow_stick.stepCode(state, event, dx, dy, slop, now_millis, delay_millis, vertical_millis, horizontal_millis);
}

// ---- io.github.yhzion.velo.core.VeloCore: the key bar's modifiers (input/ModifierLock.zig, #654) ----
//
// Pure decisions with no state; they need no core. The bar's modifiers cross as the Long
// `ModifierLock.pack` gives, a modifier as its code (Ctrl 0, Alt 1, Shift 2), and a set of them
// as an Int of the bits of their codes.

const modifier_lock = @import("input/ModifierLock.zig");

/// modifierTap(state: Long, key: Int, downMillis: Long, upMillis: Long, doubleTapMillis: Long): Long
/// The modifiers after a tap on `key`, its finger down at `downMillis` and up at `upMillis`; a
/// second tap that comes down within `doubleTapMillis` of the first's leaving locks it.
export fn Java_io_github_yhzion_velo_core_VeloCore_modifierTap(_: Env, _: c.jclass, state: c.jlong, key: c.jint, down_millis: c.jlong, up_millis: c.jlong, double_tap_millis: c.jlong) callconv(.c) c.jlong {
    return modifier_lock.tapCode(state, key, down_millis, up_millis, double_tap_millis);
}

/// modifierUsed(state: Long): Long  The modifiers after a key used them: the locked ones stay.
export fn Java_io_github_yhzion_velo_core_VeloCore_modifierUsed(_: Env, _: c.jclass, state: c.jlong) callconv(.c) c.jlong {
    return modifier_lock.usedCode(state);
}

/// A macro sent its own keys: end the double tap without consuming the bar's holds.
export fn Java_io_github_yhzion_velo_core_VeloCore_modifierIntervened(_: Env, _: c.jclass, state: c.jlong) callconv(.c) c.jlong {
    return modifier_lock.pack(modifier_lock.intervened(modifier_lock.unpack(state)));
}

/// modifierOnly(state: Long, keys: Int): Long  The modifiers with only those of `keys` kept.
export fn Java_io_github_yhzion_velo_core_VeloCore_modifierOnly(_: Env, _: c.jclass, state: c.jlong, keys: c.jint) callconv(.c) c.jlong {
    return modifier_lock.onlyCode(state, keys);
}

// ---- io.github.yhzion.velo.RailNative: the rail side rules and the strip's double tap ----
//
// The functions that take no JNIEnv are in jni_rail.zig, so that the host tests call them as the
// VM does (tests.zig); this reference exports them from the library. There JNI's types are spelled
// as plain Zig ones: they must be jni.h's.

const jni_rail = @import("jni_rail.zig");

comptime {
    _ = jni_rail;
    for (.{ .{ jni_rail.jint, c.jint }, .{ jni_rail.jlong, c.jlong }, .{ jni_rail.jboolean, c.jboolean } }) |pair| {
        const ours = @typeInfo(pair[0]).int;
        const theirs = @typeInfo(pair[1]).int;
        if (ours.bits != theirs.bits or ours.signedness != theirs.signedness)
            @compileError("jni_rail.zig spells " ++ @typeName(pair[1]) ++ " as " ++ @typeName(pair[0]));
    }
    if (jni_rail.jfloat != c.jfloat) @compileError("jni_rail.zig spells jfloat as " ++ @typeName(jni_rail.jfloat));
}

// ---- io.github.yhzion.velo.RailNative: the shake that moves the rail (sys/shake.zig) ----
//
// The core reads the motion sensor on a thread of its own and judges each sample there
// (input/RailShake.zig); Kotlin starts and stops it with the workspace and hears only a whole
// shake, as one `onShake()` call on its listener's object, from that thread. A sensor crosses as
// its code: 0 none, 1 linear acceleration, 2 accelerometer (with the core's gravity filter).

const shake_sensor = @import("sys/shake.zig");

/// shakeSensor(): Int  The code of the sensor a shake is felt with on this device.
export fn Java_io_github_yhzion_velo_RailNative_shakeSensor(_: Env, _: c.jclass) callconv(.c) c.jint {
    return @backingInt(shake_sensor.sensorKind());
}

/// shakeStart(listener: RailShakeListener, rotation: Int): Boolean  Starts feeling shakes with
/// the screen at `rotation` (`Display.getRotation()`), stopping one already started. True once
/// the sensor is on; false without a sensor or when it would not turn on.
export fn Java_io_github_yhzion_velo_RailNative_shakeStart(env: Env, _: c.jclass, listener: c.jobject, rotation: c.jint) callconv(.c) c.jboolean {
    return if (shake_sensor.start(env, listener, rotation)) c.JNI_TRUE else c.JNI_FALSE;
}

/// shakeRotate(rotation: Int)  The screen turned: samples are read along its new axes.
export fn Java_io_github_yhzion_velo_RailNative_shakeRotate(_: Env, _: c.jclass, rotation: c.jint) callconv(.c) void {
    shake_sensor.rotate(rotation);
}

/// shakeStop()  Turns the sensor off and ends the thread; no `onShake()` comes after it returns.
export fn Java_io_github_yhzion_velo_RailNative_shakeStop(env: Env, _: c.jclass) callconv(.c) void {
    shake_sensor.stop(env);
}

// ---- io.github.yhzion.velo.DotsNative: the live caption's working dots (sys/Dots.zig) ----
//
// The core draws the three dots of the live caption on a surface Kotlin hands over, on a thread
// of its own with its own EGL context (#1253): hwui, the app's main thread and RenderThread take
// no part while a program works. Kotlin gives the two times and the two colours; the surface's
// reference crosses to the core, which gives it up when the drawing ends.

const dots = @import("sys/Dots.zig");

fn drawerFrom(handle: c.jlong) ?*dots.Drawer {
    return @ptrFromInt(@as(usize, @intCast(@as(u64, @bitCast(handle)))));
}

/// start(surface: Surface, stepMs: Int, intervalMs: Int, accentArgb: Int, backdropArgb: Int): Long
/// Starts the dots on `surface`: a frame at once and one every `stepMs`, the wave in cycles of three
/// `intervalMs`, in `accentArgb` on `backdropArgb`. A handle for `colours` and `stop`; 0 when the
/// core could not start on it, which leaves the surface alone.
export fn Java_io_github_yhzion_velo_DotsNative_start(
    env: Env,
    _: c.jclass,
    surface: c.jobject,
    step_ms: c.jint,
    interval_ms: c.jint,
    accent_argb: c.jint,
    backdrop_argb: c.jint,
) callconv(.c) c.jlong {
    const window: ?*anyopaque = if (surface == null) null else ANativeWindow_fromSurface(env, surface);
    const d = dots.start(window orelse return 0, step_ms, interval_ms, @bitCast(accent_argb), @bitCast(backdrop_argb)) orelse return 0;
    return @intCast(@intFromPtr(d));
}

/// colours(handle: Long, accentArgb: Int, backdropArgb: Int)  The dots in `accentArgb` on
/// `backdropArgb` from the next frame on; nothing on a handle of 0.
export fn Java_io_github_yhzion_velo_DotsNative_colours(
    _: Env,
    _: c.jclass,
    handle: c.jlong,
    accent_argb: c.jint,
    backdrop_argb: c.jint,
) callconv(.c) void {
    const d = drawerFrom(handle) orelse return;
    dots.setColours(d, @bitCast(accent_argb), @bitCast(backdrop_argb));
}

/// stop(handle: Long)  Ends the drawing, which gives the surface up before it returns, and frees
/// the handle; nothing on 0. No frame is drawn on the surface after it.
export fn Java_io_github_yhzion_velo_DotsNative_stop(_: Env, _: c.jclass, handle: c.jlong) callconv(.c) void {
    const d = drawerFrom(handle) orelse return;
    dots.stop(d);
}

// ---- io.github.yhzion.velo.SidebarNative: the sidebar's remote row rules (sidebar/RemoteTap.zig) ----
//
// Pure decisions with no state: the app keeps the fold state and the filter's text. The answers
// cross as the codes of remote_tap.Tap (none 0, collapse 1, select 2) and remote_tap.EmptyRow
// (none 0, new session 1, no match 2). A negative count is read as 0.

const remote_tap = @import("sidebar/RemoteTap.zig");

fn sidebarCount(n: c.jint) u32 {
    return if (n < 0) 0 else @intCast(n);
}

/// remoteTap(connected: Boolean, listed: Int, needsAnswer: Boolean, removed: Boolean): Int
/// What a tap on a remote's row does: none 0, collapse 1, select 2.
export fn Java_io_github_yhzion_velo_SidebarNative_remoteTap(_: Env, _: c.jclass, connected: c.jboolean, listed: c.jint, needs_answer: c.jboolean, removed: c.jboolean) callconv(.c) c.jint {
    return @intFromEnum(remote_tap.tap(.{
        .connected = connected != 0,
        .listed = sidebarCount(listed),
        .needs_answer = needs_answer != 0,
        .removed = removed != 0,
    }));
}

/// emptyRow(connected: Boolean, folded: Boolean, sessions: Int, listed: Int, filtering: Boolean): Int
/// What the line under a remote's row shows when it lists no session: none 0, New Session 1, no match 2.
export fn Java_io_github_yhzion_velo_SidebarNative_emptyRow(_: Env, _: c.jclass, connected: c.jboolean, folded: c.jboolean, sessions: c.jint, listed: c.jint, filtering: c.jboolean) callconv(.c) c.jint {
    return @intFromEnum(remote_tap.emptyRow(.{
        .connected = connected != 0,
        .folded = folded != 0,
        .sessions = sidebarCount(sessions),
        .listed = sidebarCount(listed),
        .filtering = filtering != 0,
    }));
}

// ---- io.github.yhzion.velo.RemoteIconNative: the remote and This Device icons (sidebar/RemoteIcon.zig) ----
//
// An icon crosses as its code, its place in the picker (0 laptop … 11 globe); an unknown code is
// the laptop.

const remote_icon = @import("sidebar/RemoteIcon.zig");

/// count(): Int  How many icons the picker shows.
export fn Java_io_github_yhzion_velo_RemoteIconNative_count(_: Env, _: c.jclass) callconv(.c) c.jint {
    return remote_icon.count;
}

/// id(code: Int): String  The id the app stores for the icon at `code`, and its drawable's name.
export fn Java_io_github_yhzion_velo_RemoteIconNative_id(env: Env, _: c.jclass, code: c.jint) callconv(.c) c.jstring {
    const icon = remote_icon.Icon.fromCode(code) orelse remote_icon.remote_default;
    return jni.newString(gpa, env, icon.id());
}

/// label(code: Int): String  The name the picker shows under the icon at `code`.
export fn Java_io_github_yhzion_velo_RemoteIconNative_label(env: Env, _: c.jclass, code: c.jint) callconv(.c) c.jstring {
    const icon = remote_icon.Icon.fromCode(code) orelse remote_icon.remote_default;
    return jni.newString(gpa, env, icon.label());
}

/// parse(value: String, forDevice: Boolean): Int  The code of the icon a saved value names: an
/// empty or unknown one is the laptop for a remote, the phone for This Device.
export fn Java_io_github_yhzion_velo_RemoteIconNative_parse(env: Env, _: c.jclass, value: c.jstring, for_device: c.jboolean) callconv(.c) c.jint {
    const fallback = if (for_device != 0) remote_icon.device_default else remote_icon.remote_default;
    const text = jni.stringToUtf8(gpa, env, value) catch return fallback.code();
    defer gpa.free(text);
    return remote_icon.parseOr(text, fallback).code();
}

// ---- io.github.yhzion.velo.ReorderNative: the sidebar's reorder rules (sidebar/Reorder.zig) ----
//
// Pure decisions with no state. A row is its index among its siblings. A place crosses as
// one Int: the index of the row it goes before (0 or more), `place_end` for the end, or
// `place_none` for no move. An index below 0 is outside the order.

const reorder = @import("sidebar/Reorder.zig");

const place_end: c.jint = -1;
const place_none: c.jint = -2;

fn placeCode(place: ?reorder.Place) c.jint {
    const p = place orelse return place_none;
    return switch (p) {
        .end => place_end,
        .before => |b| @intCast(b),
    };
}

/// A count or an index from Kotlin; one below 0 is as far outside any order as can be.
fn indexOf(value: c.jint) usize {
    return if (value < 0) std.math.maxInt(usize) else @intCast(value);
}

/// The rows of `tops` and `heights` (px), as many as both hold; null without memory.
fn readRows(env: Env, tops: c.jfloatArray, heights: c.jfloatArray) ?[]reorder.Row {
    const n_tops: usize = if (tops == null) 0 else @intCast(env.*.*.GetArrayLength.?(env, tops));
    const n_heights: usize = if (heights == null) 0 else @intCast(env.*.*.GetArrayLength.?(env, heights));
    const n = @min(n_tops, n_heights);
    const rows = gpa.alloc(reorder.Row, n) catch return null;
    const values = gpa.alloc(f32, n * 2) catch {
        gpa.free(rows);
        return null;
    };
    defer gpa.free(values);
    if (n > 0) {
        env.*.*.GetFloatArrayRegion.?(env, tops, 0, @intCast(n), values[0..n].ptr);
        env.*.*.GetFloatArrayRegion.?(env, heights, 0, @intCast(n), values[n..].ptr);
    }
    for (rows, 0..) |*row, i| row.* = .{ .top = values[i], .height = values[n + i] };
    return rows;
}

/// step(count: Int, index: Int, up: Boolean): Int  Move Up or Move Down of the row at index:
/// the place it goes to, or place_none at the end it faces.
export fn Java_io_github_yhzion_velo_ReorderNative_step(_: Env, _: c.jclass, count: c.jint, index: c.jint, up: c.jboolean) callconv(.c) c.jint {
    if (count < 0) return place_none;
    return placeCode(reorder.step(@intCast(count), indexOf(index), up != 0));
}

/// before(count: Int, moving: Int, target: Int): Int  The place a drop of the row at moving
/// on index target sends, or place_none at its own place.
export fn Java_io_github_yhzion_velo_ReorderNative_before(_: Env, _: c.jclass, count: c.jint, moving: c.jint, target: c.jint) callconv(.c) c.jint {
    if (count < 0) return place_none;
    return placeCode(reorder.before(@intCast(count), indexOf(moving), indexOf(target)));
}

/// moved(count: Int, moving: Int, place: Int): IntArray?  The order after the move, as the
/// indices of the order it leaves; null without memory. place_none leaves it as it is.
export fn Java_io_github_yhzion_velo_ReorderNative_moved(env: Env, _: c.jclass, count: c.jint, moving: c.jint, place: c.jint) callconv(.c) c.jintArray {
    const n: usize = if (count < 0) 0 else @intCast(count);
    const order = gpa.alloc(usize, n) catch return null;
    defer gpa.free(order);
    const p: reorder.Place = if (place == place_end) .end else if (place >= 0) .{ .before = @intCast(place) } else .{ .before = std.math.maxInt(usize) };
    reorder.moved(order, indexOf(moving), p);
    const ints = gpa.alloc(c.jint, n) catch return null;
    defer gpa.free(ints);
    for (ints, order) |*o, i| o.* = @intCast(i);
    const out = env.*.*.NewIntArray.?(env, @intCast(n)) orelse return null;
    if (n > 0) env.*.*.SetIntArrayRegion.?(env, out, 0, @intCast(n), ints.ptr);
    return out;
}

/// slot(tops: FloatArray, heights: FloatArray, lifted: Int, current: Int, middle: Float): Int
/// The index the lifted row lands at with its middle at middle (px), from the slot current.
export fn Java_io_github_yhzion_velo_ReorderNative_slot(env: Env, _: c.jclass, tops: c.jfloatArray, heights: c.jfloatArray, lifted: c.jint, current: c.jint, middle: c.jfloat) callconv(.c) c.jint {
    const rows = readRows(env, tops, heights) orelse return @max(current, 0);
    defer gpa.free(rows);
    return @intCast(reorder.slot(rows, indexOf(lifted), if (current < 0) 0 else @intCast(current), middle));
}

/// within(tops: FloatArray, heights: FloatArray, lifted: Int, middle: Float): Float  The
/// middle kept within the group's places.
export fn Java_io_github_yhzion_velo_ReorderNative_within(env: Env, _: c.jclass, tops: c.jfloatArray, heights: c.jfloatArray, lifted: c.jint, middle: c.jfloat) callconv(.c) c.jfloat {
    const rows = readRows(env, tops, heights) orelse return middle;
    defer gpa.free(rows);
    return reorder.within(rows, indexOf(lifted), middle);
}

/// scrollArmed(armed: Boolean, dx: Float, dy: Float, slop: Float): Boolean
/// Whether a lifted row or key may scroll its list yet: armed before, or the finger dx, dy
/// from where it was lifted has moved slop or more.
export fn Java_io_github_yhzion_velo_ReorderNative_scrollArmed(_: Env, _: c.jclass, armed: c.jboolean, dx: c.jfloat, dy: c.jfloat, slop: c.jfloat) callconv(.c) c.jboolean {
    return if (reorder.scrollArmed(armed != 0, dx, dy, slop)) c.JNI_TRUE else c.JNI_FALSE;
}

/// autoScroll(armed: Boolean, drift: Float, slop: Float, y: Float, top: Float, bottom: Float, edge: Float, max: Float, first: Float, last: Float): Float
/// The px the list scrolls this frame with the finger at y: below 0 toward its start; never
/// past the group's top (first) or bottom (last), 0 before the lift is armed, and 0 toward
/// an edge the finger is leaving (drift, its way along the list in the last moment).
export fn Java_io_github_yhzion_velo_ReorderNative_autoScroll(_: Env, _: c.jclass, armed: c.jboolean, drift: c.jfloat, slop: c.jfloat, y: c.jfloat, top: c.jfloat, bottom: c.jfloat, edge: c.jfloat, max: c.jfloat, first: c.jfloat, last: c.jfloat) callconv(.c) c.jfloat {
    return reorder.autoScroll(armed != 0, drift, slop, y, top, bottom, edge, max, first, last);
}

/// liftable(activity: Boolean, filtering: Boolean, keepable: Boolean, count: Int): Boolean
/// Whether a long press may lift a row of the group.
export fn Java_io_github_yhzion_velo_ReorderNative_liftable(_: Env, _: c.jclass, activity: c.jboolean, filtering: c.jboolean, keepable: c.jboolean, count: c.jint) callconv(.c) c.jboolean {
    const n: usize = if (count < 0) 0 else @intCast(count);
    return if (reorder.liftable(activity != 0, filtering != 0, keepable != 0, n)) c.JNI_TRUE else c.JNI_FALSE;
}

// ---- io.github.yhzion.velo.RemoteIconNative: the icon grid's places (sidebar/RemoteIcon.zig, #330) ----

/// gridRows(columns: Int): Int  The rows of the picker's grid with columns cells to a row; 0
/// for no columns.
export fn Java_io_github_yhzion_velo_RemoteIconNative_gridRows(_: Env, _: c.jclass, columns: c.jint) callconv(.c) c.jint {
    return remote_icon.gridRows(columns);
}

/// gridColumns(columns: Int): Int  The columns of that grid: no more than there are icons; 0
/// for no columns.
export fn Java_io_github_yhzion_velo_RemoteIconNative_gridColumns(_: Env, _: c.jclass, columns: c.jint) callconv(.c) c.jint {
    return remote_icon.gridColumns(columns);
}

/// gridRow(index: Int, columns: Int): Int  The row of the icon at index in that grid; -1 for
/// no place.
export fn Java_io_github_yhzion_velo_RemoteIconNative_gridRow(_: Env, _: c.jclass, index: c.jint, columns: c.jint) callconv(.c) c.jint {
    const place = remote_icon.gridPlace(index, columns) orelse return -1;
    return place.row;
}

/// gridColumn(index: Int, columns: Int): Int  The column of the icon at index in that grid; -1
/// for no place.
export fn Java_io_github_yhzion_velo_RemoteIconNative_gridColumn(_: Env, _: c.jclass, index: c.jint, columns: c.jint) callconv(.c) c.jint {
    const place = remote_icon.gridPlace(index, columns) orelse return -1;
    return place.column;
}

// ---- io.github.yhzion.velo.ReorderNative: where a moved row shows (sidebar/Reorder.zig, #334) ----

/// keepInView(top: Float, height: Float, viewTop: Float, viewBottom: Float): Int  How the list
/// shows a row Move Up or Move Down moved (#334): 0 it stays, 1 its top at the view's top, 2 its
/// bottom at the view's bottom. A row not laid out has a top of minus or plus infinity.
export fn Java_io_github_yhzion_velo_ReorderNative_keepInView(_: Env, _: c.jclass, top: c.jfloat, height: c.jfloat, view_top: c.jfloat, view_bottom: c.jfloat) callconv(.c) c.jint {
    return @intFromEnum(reorder.keepInView(top, height, view_top, view_bottom));
}

// ---- io.github.yhzion.velo.KeyLayoutNative: the key bar's two layouts (input/KeyLayout.zig, #379) ----
//
// The saved strings cross as they are saved: the one-row layout (`keyBar`, names joined by
// `,`) and the grid (`keyBarGrid`, null when none is saved). Each edit gives the string to
// save, or null when nothing changes (also without memory). A cell crosses as its row (0 is
// row 1) and column; one below 0 is no cell.

const key_layout = @import("input/KeyLayout.zig");

/// A Java String argument as UTF-8 (caller frees); null for a null String, error without memory.
fn keyLayoutText(env: Env, string: c.jstring) error{OutOfMemory}!?[]u8 {
    if (string == null) return null;
    return jni.stringToUtf8(gpa, env, string) catch return error.OutOfMemory;
}

/// The String to give Kotlin for an edit's result, freeing it; null for no change.
fn keyLayoutResult(env: Env, result: error{OutOfMemory}!?[]u8) c.jstring {
    const text = (result catch return null) orelse return null;
    defer gpa.free(text);
    return jni.newString(gpa, env, text);
}

fn keyLayoutCell(row: c.jint, column: c.jint) key_layout.Cell {
    return .{ .row = indexOf(row), .column = indexOf(column) };
}

/// The strings of one call: the grid (null when none is saved), the one row and a key.
const KeyLayoutArgs = struct {
    grid: ?[]u8 = null,
    one_row: []u8 = &.{},
    key: []u8 = &.{},

    fn read(env: Env, grid: c.jstring, one_row: c.jstring, key: c.jstring) error{OutOfMemory}!KeyLayoutArgs {
        var args: KeyLayoutArgs = .{};
        errdefer args.deinit();
        args.grid = try keyLayoutText(env, grid);
        if (try keyLayoutText(env, one_row)) |t| args.one_row = t;
        if (try keyLayoutText(env, key)) |t| args.key = t;
        return args;
    }

    fn deinit(args: KeyLayoutArgs) void {
        if (args.grid) |g| gpa.free(g);
        gpa.free(args.one_row);
        gpa.free(args.key);
    }
};

/// usesGrid(upright: Boolean, oneRowFits: Boolean): Boolean  Whether the bar shows the two-row grid.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_usesGrid(_: Env, _: c.jclass, upright: c.jboolean, one_row_fits: c.jboolean) callconv(.c) c.jboolean {
    return if (key_layout.usesGrid(upright != 0, one_row_fits != 0)) c.JNI_TRUE else c.JNI_FALSE;
}

/// group(key: String): Int  The key's group: 0 Escape, 1 Base, 2 Modifier, 3 Navigation.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_group(env: Env, _: c.jclass, key: c.jstring) callconv(.c) c.jint {
    const text = (keyLayoutText(env, key) catch null) orelse return @intFromEnum(key_layout.Group.base);
    defer gpa.free(text);
    return @intFromEnum(key_layout.group(text));
}

/// dropTarget(x: Float, y: Float, cellWidth: Float, cellHeight: Float, gap: Float, padding: Float,
/// columns: Int, rows: Int, scroll: Float, width: Float, extra: Boolean): Int  Where a drop at
/// (x, y) px of the bar lands (key_layout.packDrop): -1 off the bar; else the column in bits
/// 0-15, the row in bits 16-23, and bit 24 for the extra column.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_dropTarget(_: Env, _: c.jclass, x: c.jfloat, y: c.jfloat, cell_width: c.jfloat, cell_height: c.jfloat, gap: c.jfloat, padding: c.jfloat, columns: c.jint, rows: c.jint, scroll: c.jfloat, width: c.jfloat, extra: c.jboolean) callconv(.c) c.jint {
    return key_layout.packDrop(key_layout.dropTarget(.{
        .cell_width = cell_width,
        .cell_height = cell_height,
        .gap = gap,
        .padding = padding,
        .columns = if (columns < 0) 0 else @intCast(columns),
        .rows = if (rows < 0) 0 else @intCast(rows),
        .scroll = scroll,
        .width = width,
        .extra = extra != 0,
    }, x, y));
}

/// rowMove(oneRow: String, from: Int, to: Int): String?  The key at from goes to index to.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_rowMove(env: Env, _: c.jclass, one_row: c.jstring, from: c.jint, to: c.jint) callconv(.c) c.jstring {
    const args = KeyLayoutArgs.read(env, null, one_row, null) catch return null;
    defer args.deinit();
    return keyLayoutResult(env, key_layout.rowMove(gpa, args.one_row, indexOf(from), indexOf(to)));
}

/// rowInsert(oneRow: String, key: String, at: Int): String?  The key dropped from the list at index at.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_rowInsert(env: Env, _: c.jclass, one_row: c.jstring, key: c.jstring, at: c.jint) callconv(.c) c.jstring {
    const args = KeyLayoutArgs.read(env, null, one_row, key) catch return null;
    defer args.deinit();
    return keyLayoutResult(env, key_layout.rowInsert(gpa, args.one_row, args.key, indexOf(at)));
}

/// rowToggle(oneRow: String, key: String): String?  A tap on the key in the list.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_rowToggle(env: Env, _: c.jclass, one_row: c.jstring, key: c.jstring) callconv(.c) c.jstring {
    const args = KeyLayoutArgs.read(env, null, one_row, key) catch return null;
    defer args.deinit();
    return keyLayoutResult(env, key_layout.rowToggle(gpa, args.one_row, args.key));
}

/// rowRemove(oneRow: String, key: String): String?  The key leaves the bar.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_rowRemove(env: Env, _: c.jclass, one_row: c.jstring, key: c.jstring) callconv(.c) c.jstring {
    const args = KeyLayoutArgs.read(env, null, one_row, key) catch return null;
    defer args.deinit();
    return keyLayoutResult(env, key_layout.rowRemove(gpa, args.one_row, args.key));
}

/// keepArmed(armed: String, shown: String): String?  The armed modifiers still on the keys the bar
/// shows; null when every one is.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_keepArmed(env: Env, _: c.jclass, armed: c.jstring, shown: c.jstring) callconv(.c) c.jstring {
    const args = KeyLayoutArgs.read(env, null, armed, shown) catch return null;
    defer args.deinit();
    return keyLayoutResult(env, key_layout.keepArmed(gpa, args.one_row, args.key));
}

/// rowStep(oneRow: String, index: Int, later: Boolean): String?  Move earlier or later by one.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_rowStep(env: Env, _: c.jclass, one_row: c.jstring, index: c.jint, later: c.jboolean) callconv(.c) c.jstring {
    const args = KeyLayoutArgs.read(env, null, one_row, null) catch return null;
    defer args.deinit();
    return keyLayoutResult(env, key_layout.rowStep(gpa, args.one_row, indexOf(index), later != 0));
}

/// grid(grid: String?, oneRow: String): Array<String>?  The grid in use (the saved one, else the
/// one derived from oneRow) as its cells, row 1 then row 2, an empty cell as ""; null without memory.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_grid(env: Env, _: c.jclass, grid: c.jstring, one_row: c.jstring) callconv(.c) c.jobjectArray {
    const args = KeyLayoutArgs.read(env, grid, one_row, null) catch return null;
    defer args.deinit();
    var g = key_layout.readGrid(gpa, args.grid, args.one_row) catch return null;
    defer g.deinit(gpa);
    const cells = gpa.alloc([]const u8, g.columns() * 2) catch return null;
    defer gpa.free(cells);
    for (g.rows, 0..) |r, row| {
        for (r.items, 0..) |name, column| cells[row * g.columns() + column] = name orelse "";
    }
    return stringArray(env, cells);
}

/// gridMove(grid: String?, oneRow: String, fromRow: Int, fromColumn: Int, toRow: Int, toColumn: Int): String?
/// The key in the from cell goes to the to cell (the extra column at toColumn = columns).
export fn Java_io_github_yhzion_velo_KeyLayoutNative_gridMove(env: Env, _: c.jclass, grid: c.jstring, one_row: c.jstring, from_row: c.jint, from_column: c.jint, to_row: c.jint, to_column: c.jint) callconv(.c) c.jstring {
    const args = KeyLayoutArgs.read(env, grid, one_row, null) catch return null;
    defer args.deinit();
    return keyLayoutResult(env, key_layout.gridMove(gpa, args.grid, args.one_row, keyLayoutCell(from_row, from_column), keyLayoutCell(to_row, to_column)));
}

/// gridPlace(grid: String?, oneRow: String, key: String, row: Int, column: Int): String?  The key
/// from the list into that cell (or the extra column); a key there leaves the bar.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_gridPlace(env: Env, _: c.jclass, grid: c.jstring, one_row: c.jstring, key: c.jstring, row: c.jint, column: c.jint) callconv(.c) c.jstring {
    const args = KeyLayoutArgs.read(env, grid, one_row, key) catch return null;
    defer args.deinit();
    return keyLayoutResult(env, key_layout.gridPlace(gpa, args.grid, args.one_row, args.key, keyLayoutCell(row, column)));
}

/// gridToggle(grid: String?, oneRow: String, key: String): String?  A tap on the key in the list.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_gridToggle(env: Env, _: c.jclass, grid: c.jstring, one_row: c.jstring, key: c.jstring) callconv(.c) c.jstring {
    const args = KeyLayoutArgs.read(env, grid, one_row, key) catch return null;
    defer args.deinit();
    return keyLayoutResult(env, key_layout.gridToggle(gpa, args.grid, args.one_row, args.key));
}

/// gridRemove(grid: String?, oneRow: String, key: String): String?  The key's cell becomes empty.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_gridRemove(env: Env, _: c.jclass, grid: c.jstring, one_row: c.jstring, key: c.jstring) callconv(.c) c.jstring {
    const args = KeyLayoutArgs.read(env, grid, one_row, key) catch return null;
    defer args.deinit();
    return keyLayoutResult(env, key_layout.gridRemove(gpa, args.grid, args.one_row, args.key));
}

/// gridStep(grid: String?, oneRow: String, row: Int, column: Int, direction: Int): String?  The
/// screen reader's move: direction 0 up, 1 down, 2 left, 3 right.
export fn Java_io_github_yhzion_velo_KeyLayoutNative_gridStep(env: Env, _: c.jclass, grid: c.jstring, one_row: c.jstring, row: c.jint, column: c.jint, direction: c.jint) callconv(.c) c.jstring {
    const dir = key_layout.Direction.fromCode(direction) orelse return null;
    const args = KeyLayoutArgs.read(env, grid, one_row, null) catch return null;
    defer args.deinit();
    return keyLayoutResult(env, key_layout.gridStep(gpa, args.grid, args.one_row, keyLayoutCell(row, column), dir));
}

// ---- io.github.yhzion.velo.KeyFeelNative: which feel each key touch gets (input/KeyFeel.zig, #384) ----

const key_feel = @import("input/KeyFeel.zig");

/// feel(preset: Int, group: Int, moment: Int, latched: Boolean, sdk: Int, supported: Int,
/// lengths: Int): IntArray?  What a device on API `sdk` that plays the primitives `supported`
/// (bit `code` for each), each lasting its byte of `lengths` in ms (key_feel.Primitive.lengthIn),
/// plays for `moment` on a key of `group` in `preset` (#401), packed as key_feel.pack: [0]
/// nothing, [1, constant], or [2, then primitive, scale in thousandths, pause ms, strength for
/// each step]. Null without memory.
export fn Java_io_github_yhzion_velo_KeyFeelNative_feel(env: Env, _: c.jclass, preset: c.jint, group: c.jint, moment: c.jint, latched: c.jboolean, sdk: c.jint, supported: c.jint, lengths: c.jint) callconv(.c) c.jintArray {
    var ints: [key_feel.packed_max]i32 = undefined;
    const n = key_feel.pack(key_feel.feelCodes(preset, group, moment, latched != 0, sdk, supported), @bitCast(lengths), &ints);
    const out = env.*.*.NewIntArray.?(env, @intCast(n)) orelse return null;
    env.*.*.SetIntArrayRegion.?(env, out, 0, @intCast(n), &ints);
    return out;
}

// ---- io.github.yhzion.velo.KeyStrokeNative: what happened to a key (input/KeyStroke.zig, #384) ----

const key_stroke = @import("input/KeyStroke.zig");

/// step(state: Int, event: Int, repeats: Boolean): Int  What `event` on a key in `state` makes
/// happen, packed as key_stroke.pack: the next state in bits 0-7, the moment's code + 1 in bits
/// 8-15 (0 when nothing is told).
export fn Java_io_github_yhzion_velo_KeyStrokeNative_step(_: Env, _: c.jclass, state: c.jint, event: c.jint, repeats: c.jboolean) callconv(.c) c.jint {
    return key_stroke.stepCodes(state, event, repeats != 0);
}

// ---- io.github.yhzion.velo.KeyBoostNative: the boost a key's lift is drawn with (sys/KeyBoost.zig, #419) ----

const key_boost = @import("sys/KeyBoost.zig");

/// session(uiTid: Int, framePeriodNanos: Long): Boolean  The performance-hint session over the UI
/// thread `uiTid` and the RenderThread(s), whose work is to fit `framePeriodNanos` (the display's
/// frame period), made the first time it is asked. False on a phone without hint sessions, which
/// refuses it once; asked as a finger lands on a key, while the touch's boost covers the making.
export fn Java_io_github_yhzion_velo_KeyBoostNative_session(_: Env, _: c.jclass, ui_tid: c.jint, frame_period_nanos: c.jlong) callconv(.c) c.jboolean {
    return @intFromBool(key_boost.start(ui_tid, frame_period_nanos));
}

/// increase(): Boolean  The finger left: the lift's frames are to run as a press's. False with no
/// session, or when the phone rate-limited the hint.
export fn Java_io_github_yhzion_velo_KeyBoostNative_increase(_: Env, _: c.jclass) callconv(.c) c.jboolean {
    return @intFromBool(key_boost.increase());
}

// ---- io.github.yhzion.velo.KeySoundNative: the key sounds (audio/KeyStream.zig, audio/KeyGate.zig) ----
//
// The stream is opened and closed on a thread of the core's own: `open` and `close` only ask.
// A voice crosses as its code in audio/KeySynth.zig's `Voice` (base 0, navigation 1, Esc 2,
// modifier down 3, modifier latch 4, modifier unlatch 5, Space 6, Enter 7, release 8); the two
// repeat ticks have no code here, `tick` picks between them. A key's place crosses as
// its horizontal position across the bar, 0 at the left edge and 1 at the right. A sound
// family and a volume cross as their codes (`KeySynth.Family`, `KeyMixer.Volume`), which
// `family` and `volume` give for a setting's stored name.

const key_stream = @import("audio/KeyStream.zig");
const key_gate = @import("audio/KeyGate.zig");
const key_synth = @import("audio/KeySynth.zig");
const key_mixer = @import("audio/KeyMixer.zig");
const key_sound = @import("input/KeySound.zig");

/// audible(foreground: Boolean, enabled: Boolean, ringerMode: Int, barShown: Boolean,
/// previewing: Boolean): Boolean  Whether a key sound may be heard, and so whether the stream is
/// open: the app in front, the setting on, `AudioManager.getRingerMode()` normal, and a key
/// bar on screen or a sound being tried. While the phone is measured (`measure`), every frame is
/// silence and the stream is open past the setting and the ringer (key_gate.streamWanted).
export fn Java_io_github_yhzion_velo_KeySoundNative_audible(_: Env, _: c.jclass, foreground: c.jboolean, enabled: c.jboolean, ringer_mode: c.jint, bar_shown: c.jboolean, previewing: c.jboolean) callconv(.c) c.jboolean {
    return if (key_gate.streamWanted(key_stream.measuring(), foreground != 0, enabled != 0, ringer_mode, bar_shown != 0, previewing != 0)) c.JNI_TRUE else c.JNI_FALSE;
}

/// previewLingerMillis(): Int  How long after a sound was tried the stream stays open with no
/// key bar on screen.
export fn Java_io_github_yhzion_velo_KeySoundNative_previewLingerMillis(_: Env, _: c.jclass) callconv(.c) c.jint {
    return @intCast(key_gate.preview_linger_ms);
}

/// family(name: String): Int  The code of the sound family the setting `name` picks: the one of
/// that name (hand, water, felt, red, blue, domes), the default's for any other text.
export fn Java_io_github_yhzion_velo_KeySoundNative_family(env: Env, _: c.jclass, name: c.jstring) callconv(.c) c.jint {
    const default: c.jint = @backingInt(key_synth.Family.default);
    const text = (keyLayoutText(env, name) catch null) orelse return default;
    defer gpa.free(text);
    return @backingInt(key_synth.Family.ofSetting(text));
}

/// volume(name: String): Int  The code of the volume the setting `name` picks: the one of that
/// name (soft, medium, loud), the default's for any other text.
export fn Java_io_github_yhzion_velo_KeySoundNative_volume(env: Env, _: c.jclass, name: c.jstring) callconv(.c) c.jint {
    const default: c.jint = @backingInt(key_mixer.Volume.default);
    const text = (keyLayoutText(env, name) catch null) orelse return default;
    defer gpa.free(text);
    return @backingInt(key_mixer.Volume.ofSetting(text));
}

/// setFamily(family: Int): Boolean  Plays the voices of the family with that code from now on:
/// a stream that plays gets them without stopping. False for an unknown code.
export fn Java_io_github_yhzion_velo_KeySoundNative_setFamily(_: Env, _: c.jclass, family: c.jint) callconv(.c) c.jboolean {
    return if (key_stream.setFamily(family)) c.JNI_TRUE else c.JNI_FALSE;
}

/// setVolume(volume: Int): Boolean  Plays at the volume with that code from the next press on.
/// False for an unknown code.
export fn Java_io_github_yhzion_velo_KeySoundNative_setVolume(_: Env, _: c.jclass, volume: c.jint) callconv(.c) c.jboolean {
    return if (key_stream.setVolume(volume)) c.JNI_TRUE else c.JNI_FALSE;
}

/// preview()  Plays the family that is set once, as a quick tap of a key: its press and, a
/// tap's time later, its lift. Soon after, on the core's thread, once the stream has that
/// family's voices.
export fn Java_io_github_yhzion_velo_KeySoundNative_preview(_: Env, _: c.jclass) callconv(.c) void {
    key_stream.preview();
}

/// voice(key: String, moment: Int, latched: Boolean): Int  What `moment` (KeyStroke's code) on
/// the key named `key` sounds like; `latched`: whether the key, a modifier, was latched before
/// it. A voice's code (0 and up), -1 for nothing, -2 for a repeat tick.
export fn Java_io_github_yhzion_velo_KeySoundNative_voice(env: Env, _: c.jclass, key: c.jstring, moment: c.jint, latched: c.jboolean) callconv(.c) c.jint {
    const text = (keyLayoutText(env, key) catch null) orelse return key_sound.code_none;
    defer gpa.free(text);
    return key_sound.soundCode(text, moment, latched != 0);
}

/// open()  Asks for the output stream; it opens soon after, on the core's thread.
export fn Java_io_github_yhzion_velo_KeySoundNative_open(_: Env, _: c.jclass) callconv(.c) void {
    key_stream.open();
}

/// close()  Asks for no output stream; it closes soon after, on the core's thread.
export fn Java_io_github_yhzion_velo_KeySoundNative_close(_: Env, _: c.jclass) callconv(.c) void {
    key_stream.close();
}

/// play(voice: Int, barPosition: Float): Boolean  Plays a voice for a key at barPosition. False
/// when nothing will sound: no stream, an unknown voice, or too many presses waiting.
export fn Java_io_github_yhzion_velo_KeySoundNative_play(_: Env, _: c.jclass, voice: c.jint, bar_position: c.jfloat) callconv(.c) c.jboolean {
    return if (key_stream.play(voice, bar_position)) c.JNI_TRUE else c.JNI_FALSE;
}

/// tick(hold: Long, nowMs: Long, barPosition: Float): Long  Plays the repeat tick a held key
/// makes at nowMs (a clock that only goes forward), for a key at barPosition. hold is the key's
/// run of ticks so far: what the last tick of this key gave, or -1 for a key that starts one.
/// The run to pass with the key's next tick (key_sound.tick): which of the two ticks plays and
/// how quiet it is follow from it.
export fn Java_io_github_yhzion_velo_KeySoundNative_tick(_: Env, _: c.jclass, hold: c.jlong, now_ms: c.jlong, bar_position: c.jfloat) callconv(.c) c.jlong {
    const t = key_sound.tick(hold, now_ms);
    _ = key_stream.repeatTick(t.elapsed_ms, t.second, bar_position);
    return t.hold;
}

/// judgedWithinMillis(): Int  By when a stream that was just opened has been judged fast enough
/// to play on, or too slow, in ms after it opened.
export fn Java_io_github_yhzion_velo_KeySoundNative_judgedWithinMillis(_: Env, _: c.jclass) callconv(.c) c.jint {
    return @intCast(key_gate.judged_within_ms);
}

/// state(): Int  0 no stream, 1 the stream plays, 2 a stream was wanted and would not open,
/// 3 the stream is open and its output is too slow to play on.
export fn Java_io_github_yhzion_velo_KeySoundNative_state(_: Env, _: c.jclass) callconv(.c) c.jint {
    return @backingInt(key_stream.currentState());
}

/// frames(): Long  Frames the audio callback has written since the process began.
export fn Java_io_github_yhzion_velo_KeySoundNative_frames(_: Env, _: c.jclass) callconv(.c) c.jlong {
    return @intCast(@min(key_stream.framesRendered(), std.math.maxInt(c.jlong)));
}

/// voices(): Long  Voices the audio callback has started since the process began: one for each
/// press, lift and repeat tick that reached it.
export fn Java_io_github_yhzion_velo_KeySoundNative_voices(_: Env, _: c.jclass) callconv(.c) c.jlong {
    return @intCast(@min(key_stream.voicesStarted(), std.math.maxInt(c.jlong)));
}

/// report(): IntArray?  What the stream says of itself (audio/KeyStream.zig's `Report`, in the
/// order of its fields): state, sample rate, channels, frames per burst, buffer frames, buffer
/// capacity, performance mode, xruns, output delay in µs (-1 unknown). Null without memory.
export fn Java_io_github_yhzion_velo_KeySoundNative_report(env: Env, _: c.jclass) callconv(.c) c.jintArray {
    const ints = key_stream.report().ints();
    const out = env.*.*.NewIntArray.?(env, ints.len) orelse return null;
    env.*.*.SetIntArrayRegion.?(env, out, 0, ints.len, &ints);
    return out;
}

// ---- io.github.yhzion.velo.TypingFeelNative: the Typing group of Settings › Keyboard (input/TypingFeel.zig) ----

const typing_feel = @import("input/TypingFeel.zig");

/// group(haptics: Boolean, keySounds: Boolean, ringerMode: Int, outputSlow: Boolean): Int  The
/// group as it is shown, packed as typing_feel.pack: Volume dimmed in bit 0, the key feels dimmed
/// in bit 1, the note under Key sounds in bits 2-3 and the Try your key feel bar's hint in bits 4-6.
export fn Java_io_github_yhzion_velo_TypingFeelNative_group(_: Env, _: c.jclass, haptics: c.jboolean, key_sounds: c.jboolean, ringer_mode: c.jint, output_slow: c.jboolean) callconv(.c) c.jint {
    return typing_feel.groupCodes(haptics != 0, key_sounds != 0, ringer_mode, output_slow != 0);
}

/// tap(change: Int, on: Boolean, haptics: Boolean, keySounds: Boolean, tabHeld: Boolean): Boolean
/// Whether a change of setting is answered with one tap of the Try your key feel bar's Tab key.
export fn Java_io_github_yhzion_velo_TypingFeelNative_tap(_: Env, _: c.jclass, change: c.jint, on: c.jboolean, haptics: c.jboolean, key_sounds: c.jboolean, tab_held: c.jboolean) callconv(.c) c.jboolean {
    return if (typing_feel.tapCodes(change, on != 0, haptics != 0, key_sounds != 0, tab_held != 0)) c.JNI_TRUE else c.JNI_FALSE;
}

/// tapMillis(): Int  How long after it went down the key of an answering tap comes back up.
export fn Java_io_github_yhzion_velo_TypingFeelNative_tapMillis(_: Env, _: c.jclass) callconv(.c) c.jint {
    return typing_feel.tap_ms;
}

/// readAfterMillis(): Int  In how many ms to read state() again to see how the open stream was
/// judged: just after the next judgement is due, or at a slower pace once it is judged (#414).
export fn Java_io_github_yhzion_velo_KeySoundNative_readAfterMillis(_: Env, _: c.jclass) callconv(.c) c.jint {
    return @intCast(key_stream.readAfterMillis());
}

// ---- When each sense of a key's moment starts (input/KeyOnset.zig, #386) ----
//
// Every time crosses in ns on the clock System.nanoTime, Choreographer and AAudio's
// CLOCK_MONOTONIC share.

const key_onset = @import("input/KeyOnset.zig");
const key_player = @import("audio/KeyPlayer.zig");

/// KeyStrokeNative.aligns(device: String): Boolean  Whether the phone `Build.DEVICE` names was
/// measured, and so its senses are aligned; any other plays each as soon as it is told.
export fn Java_io_github_yhzion_velo_KeyStrokeNative_aligns(env: Env, _: c.jclass, device: c.jstring) callconv(.c) c.jboolean {
    const text = (keyLayoutText(env, device) catch null) orelse return c.JNI_FALSE;
    defer gpa.free(text);
    return if (key_onset.delaysOf(text) != null) c.JNI_TRUE else c.JNI_FALSE;
}

/// KeyStrokeNative.onset(device: String, barSurface: Boolean, shown: Int, now: Long, at: Long,
/// repeatIndex: Int, framePeriod: Long): LongArray?  When the senses of a moment start on
/// `device`: onset, when to ask for the vibration, when the sound is heard. `barSurface` says the
/// key bar that shows the moment draws on a surface of its own (#809): a lift's frame is then on
/// time at the press's display time. `shown` (key_onset.Shown: 1 a press, 2 a
/// lift): a frame whose time is `at` shows it, planned at `now` in that frame's callback; 0: it is
/// due on a beat whose first is `at`, `repeatIndex` repeats in. Null for a phone never measured,
/// or without memory.
export fn Java_io_github_yhzion_velo_KeyStrokeNative_onset(env: Env, _: c.jclass, device: c.jstring, bar_surface: c.jboolean, shown: c.jint, now: c.jlong, at: c.jlong, repeat_index: c.jint, frame_period: c.jlong) callconv(.c) c.jlongArray {
    const text = (keyLayoutText(env, device) catch null) orelse return null;
    defer gpa.free(text);
    const plan = key_onset.planCodes(text, bar_surface != 0, shown, now, at, repeat_index, frame_period) orelse return null;
    const out = env.*.*.NewLongArray.?(env, plan.len) orelse return null;
    env.*.*.SetLongArrayRegion.?(env, out, 0, plan.len, &plan);
    return out;
}

/// KeySoundNative.playAt(voice: Int, barPosition: Float, atNanos: Long): Boolean  `play`, for a
/// voice whose first frame is to be heard at atNanos.
export fn Java_io_github_yhzion_velo_KeySoundNative_playAt(_: Env, _: c.jclass, voice: c.jint, bar_position: c.jfloat, at_nanos: c.jlong) callconv(.c) c.jboolean {
    return if (key_stream.playAt(voice, bar_position, at_nanos)) c.JNI_TRUE else c.JNI_FALSE;
}

/// KeySoundNative.tickAt(hold: Long, nowMs: Long, barPosition: Float, atNanos: Long): Long
/// `tick`, for a tick to be heard at atNanos: on its hold's beat.
export fn Java_io_github_yhzion_velo_KeySoundNative_tickAt(_: Env, _: c.jclass, hold: c.jlong, now_ms: c.jlong, bar_position: c.jfloat, at_nanos: c.jlong) callconv(.c) c.jlong {
    const t = key_sound.tick(hold, now_ms);
    _ = key_stream.repeatTickAt(t.elapsed_ms, t.second, bar_position, at_nanos);
    return t.hold;
}

/// KeySoundNative.measure(on: Boolean)  Measuring (debug builds): every frame written is
/// silence, and the stream opens past the setting and the ringer. Silence ends only with the
/// stream that wrote it (`KeyStream.measure`).
export fn Java_io_github_yhzion_velo_KeySoundNative_measure(_: Env, _: c.jclass, on: c.jboolean) callconv(.c) void {
    key_stream.measure(on != 0);
}

/// KeySoundNative.onsets(): LongArray?  The last sounds asked for by time, two numbers each: when
/// it was asked to be heard, when its first frame was placed to be heard (-1: the stream could
/// not say). Null without memory.
export fn Java_io_github_yhzion_velo_KeySoundNative_onsets(env: Env, _: c.jclass) callconv(.c) c.jlongArray {
    var kept: [key_player.onset_slots]key_player.Onset = undefined;
    const n = key_stream.onsetsInto(&kept);
    var flat: [key_player.onset_slots * 2]c.jlong = undefined;
    for (kept[0..n], 0..) |o, i| {
        flat[i * 2] = o.asked;
        flat[i * 2 + 1] = o.heard;
    }
    const out = env.*.*.NewLongArray.?(env, @intCast(n * 2)) orelse return null;
    env.*.*.SetLongArrayRegion.?(env, out, 0, @intCast(n * 2), &flat);
    return out;
}

// ---- io.github.yhzion.velo.GlobalTabsNative: one order of every tab (rex/GlobalTabs.zig, #507) ----
//
// The order crosses as JSON both ways (the input and output shapes are in GlobalTabs.zig). The
// feel crosses as the code of global_tabs.Feel (tick 0, boundary 1).

const global_tabs = @import("rex/GlobalTabs.zig");

/// GlobalTabsNative.order(json: String): String?  The order of every tab the input lists; null
/// for input that is not of its shape, or without memory.
export fn Java_io_github_yhzion_velo_GlobalTabsNative_order(env: Env, _: c.jclass, input: c.jstring) callconv(.c) c.jstring {
    if (input == null) return null;
    const text = jni.stringToUtf8(gpa, env, input) catch return null;
    defer gpa.free(text);
    const out = global_tabs.order(gpa, text) catch return null;
    defer gpa.free(out);
    return jni.newString(gpa, env, out);
}

/// GlobalTabsNative.feel(fromGroup: Int, toGroup: Int): Int  The feel of passing from a slot of
/// one group to a slot of another: tick 0, boundary 1.
export fn Java_io_github_yhzion_velo_GlobalTabsNative_feel(_: Env, _: c.jclass, from_group: c.jint, to_group: c.jint) callconv(.c) c.jint {
    return @intFromEnum(global_tabs.feel(from_group, to_group));
}

/// VeloCore.demandBlocks(core: Long, json: String)
/// The blocks of sessions the core does not show that the app draws now, as
/// `{"blocks":[{"session":"session:…","block":"block:…"}]}`: the whole set (`Core.demandBlocks`).
export fn Java_io_github_yhzion_velo_core_VeloCore_demandBlocks(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    json: c.jstring,
) callconv(.c) void {
    const self = handleFrom(core) orelse return;
    const json_text = Text.init(env, json) orelse return;
    defer json_text.deinit();
    self.core.demandBlocks(json_text.bytes);
}

/// GlobalTabsNative.cardWants(onScreen: Boolean, rested: Boolean, wanted: Boolean): Boolean
/// Whether the card of a tab of another session wants its panes' streams (`global_tabs.cardWants`, #511).
export fn Java_io_github_yhzion_velo_GlobalTabsNative_cardWants(_: Env, _: c.jclass, on_screen: c.jboolean, rested: c.jboolean, wanted: c.jboolean) callconv(.c) c.jboolean {
    return @intFromBool(global_tabs.cardWants(on_screen != 0, rested != 0, wanted != 0));
}

/// GlobalTabsNative.cardFace(wanted: Boolean, ready: Boolean, drawn: Boolean): Int
/// What that card draws, as the code of global_tabs.CardFace: tile 0, covered 1, panes 2 (#511).
export fn Java_io_github_yhzion_velo_GlobalTabsNative_cardFace(_: Env, _: c.jclass, wanted: c.jboolean, ready: c.jboolean, drawn: c.jboolean) callconv(.c) c.jint {
    return @intFromEnum(global_tabs.cardFace(wanted != 0, ready != 0, drawn != 0));
}

/// VeloCore.paneReady(core: Long, block: String): Boolean
/// True once the pane of `block` holds the snapshot of its stream (`Core.paneReady`): the card
/// of a tab of another session shows its tile until then (#511).
export fn Java_io_github_yhzion_velo_core_VeloCore_paneReady(
    env: Env,
    _: c.jclass,
    core: c.jlong,
    block: c.jstring,
) callconv(.c) c.jboolean {
    const self = handleFrom(core) orelse return 0;
    const block_text = Text.init(env, block) orelse return 0;
    defer block_text.deinit();
    return @intFromBool(self.core.paneReady(block_text.bytes));
}

/// GlobalTabsNative.cardLook(was: Int, allReady: Boolean, remade: Boolean, came: Boolean, lost: Boolean, advanced: Boolean): Int
/// One look at the panes of that card, as the bits of global_tabs.CardLook: ready 1, drawn 2,
/// fresh 4 (#511), keeping 8 (#532). What the card saw between two looks — a pane that came, one
/// made anew, one that lost its screen — is what the look reads.
export fn Java_io_github_yhzion_velo_GlobalTabsNative_cardLook(
    _: Env,
    _: c.jclass,
    was: c.jint,
    all_ready: c.jboolean,
    remade: c.jboolean,
    came: c.jboolean,
    lost: c.jboolean,
    advanced: c.jboolean,
) callconv(.c) c.jint {
    const before: global_tabs.CardLook = @bitCast(@as(u8, @truncate(@as(u32, @bitCast(was)) & 15)));
    const look = global_tabs.cardLook(before, all_ready != 0, remade != 0, came != 0, lost != 0, advanced != 0);
    return @as(u8, @bitCast(look));
}

// ---- io.github.yhzion.velo.EndPullNative: a pull past an end (rex/EndPull.zig, #524) ----
//
// The rule of a pull past an end, the rail's window wheel's and the overview's row's. The rule's
// state is the caller's: the wheel hands whether the end was felt, the row that and how far it
// had pulled; each hands its own coming back (`Rearm` in EndPull.zig). The answer packs what the
// caller keeps and whether the step felt the end: the pull's over-past as a float's bits in bits
// 0-31, felt for the pull in bit 32, felt by this step in bit 33.

const end_pull = @import("rex/EndPull.zig");

fn endPullAnswer(state: end_pull.EndPull, felt_now: bool) c.jlong {
    const bits: u64 = @as(u32, @bitCast(state.pulled)) |
        (@as(u64, @intFromBool(state.felt)) << 32) |
        (@as(u64, @intFromBool(felt_now)) << 33);
    return @bitCast(bits);
}

/// EndPullNative.wheel(felt: Boolean, over: Float, threshold: Float, rearm: Float): Long
/// One step of the wheel's pull past an end: the finger is `over` windows past the end it
/// pulled, and the end may be felt again once the finger has come back within `rearm` of the
/// end, even a little past it.
export fn Java_io_github_yhzion_velo_EndPullNative_wheel(
    _: Env,
    _: c.jclass,
    felt: c.jboolean,
    over: c.jfloat,
    threshold: c.jfloat,
    rearm: c.jfloat,
) callconv(.c) c.jlong {
    var state = end_pull.EndPull{ .felt = felt != 0 };
    const felt_now = state.step(over, 0, threshold, .{ .within = rearm });
    return endPullAnswer(state, felt_now);
}

/// EndPullNative.row(pulled: Float, felt: Boolean, over: Float, back: Float, threshold: Float): Long
/// One step of the row's pull past an end: the end may be felt again once the row has come back
/// inside the end as far as it had pulled.
export fn Java_io_github_yhzion_velo_EndPullNative_row(
    _: Env,
    _: c.jclass,
    pulled: c.jfloat,
    felt: c.jboolean,
    over: c.jfloat,
    back: c.jfloat,
    threshold: c.jfloat,
) callconv(.c) c.jlong {
    var state = end_pull.EndPull{ .pulled = pulled, .felt = felt != 0 };
    const felt_now = state.step(over, back, threshold, .as_far_as_pulled);
    return endPullAnswer(state, felt_now);
}

// ---- io.github.yhzion.velo.ShortcutNative: a home-screen shortcut (rex/Shortcut.zig, #545) ----
//
// The address crosses as its text, the target it names and the opening's input and answer as JSON
// (the shapes are in Shortcut.zig).

const shortcut = @import("rex/Shortcut.zig");

/// ShortcutNative.address(remote: String, session: String, tab: String?): String?  The address of
/// that target (a null tab: the session); null when an id is not one an address may carry, or
/// without memory.
export fn Java_io_github_yhzion_velo_ShortcutNative_address(env: Env, _: c.jclass, remote: c.jstring, session: c.jstring, tab: c.jstring) callconv(.c) c.jstring {
    const r = jni.stringToUtf8(gpa, env, remote) catch return null;
    defer gpa.free(r);
    const s = jni.stringToUtf8(gpa, env, session) catch return null;
    defer gpa.free(s);
    const t: ?[]u8 = if (tab == null) null else jni.stringToUtf8(gpa, env, tab) catch return null;
    defer if (t) |text| gpa.free(text);
    const out = shortcut.address(gpa, .{ .remote = r, .session = s, .tab = t }) catch return null;
    defer gpa.free(out);
    return jni.newString(gpa, env, out);
}

/// ShortcutNative.newTabAddress(remote: String, session: String?): String?  The address of a
/// shortcut that opens a new tab on the remote (#671), in that session (a null session: where New
/// Tab would); null when an id is not one an address may carry, or without memory.
export fn Java_io_github_yhzion_velo_ShortcutNative_newTabAddress(env: Env, _: c.jclass, remote: c.jstring, session: c.jstring) callconv(.c) c.jstring {
    const r = jni.stringToUtf8(gpa, env, remote) catch return null;
    defer gpa.free(r);
    const s: ?[]u8 = if (session == null) null else jni.stringToUtf8(gpa, env, session) catch return null;
    defer if (s) |text| gpa.free(text);
    const out = shortcut.address(gpa, .{ .remote = r, .session = s, .new_tab = true }) catch return null;
    defer gpa.free(out);
    return jni.newString(gpa, env, out);
}

/// ShortcutNative.parse(address: String): String?  The target the address names, as
/// {"remote":…,"session":…|null,"tab":…|null,"new_tab":…}; null for text that is not such an address.
export fn Java_io_github_yhzion_velo_ShortcutNative_parse(env: Env, _: c.jclass, address: c.jstring) callconv(.c) c.jstring {
    const text = jni.stringToUtf8(gpa, env, address) catch return null;
    defer gpa.free(text);
    const target = shortcut.parse(text) orelse return null;
    const out = std.json.Stringify.valueAlloc(gpa, target, .{}) catch return null;
    defer gpa.free(out);
    return jni.newString(gpa, env, out);
}

/// ShortcutNative.open(input: String): String?  What opening a shortcut does next, and the targets
/// a gone one offers; null for input that is not of its shape, or without memory.
export fn Java_io_github_yhzion_velo_ShortcutNative_open(env: Env, _: c.jclass, input: c.jstring) callconv(.c) c.jstring {
    const text = jni.stringToUtf8(gpa, env, input) catch return null;
    defer gpa.free(text);
    const out = shortcut.open(gpa, text) catch return null;
    defer gpa.free(out);
    return jni.newString(gpa, env, out);
}

/// ShortcutNative.lateMs(): Int  How long an opening waits before it offers to try again.
export fn Java_io_github_yhzion_velo_ShortcutNative_lateMs(_: Env, _: c.jclass) callconv(.c) c.jint {
    return @intCast(shortcut.late_ms);
}

// ---- io.github.yhzion.velo.ServerVersionNative: a remote's server against the latest Stable (rex/ServerVersion.zig, #620) ----
//
// The release list and the versions cross as their text, the Stable as JSON, the verdict as its number.

const server_version_rules = @import("rex/ServerVersion.zig");

/// ServerVersionNative.stable(list: String): String?  The latest Stable in Rex's release list, as
/// {"version":…,"commit":…}; null for text that is not that list, or without memory.
export fn Java_io_github_yhzion_velo_ServerVersionNative_stable(env: Env, _: c.jclass, list_text: c.jstring) callconv(.c) c.jstring {
    const list = jni.stringToUtf8(gpa, env, list_text) catch return null;
    defer gpa.free(list);
    const out = (server_version_rules.stable(gpa, list) catch return null) orelse return null;
    defer gpa.free(out);
    return jni.newString(gpa, env, out);
}

/// ServerVersionNative.verdict(serverVersion, serverCommit, stableVersion, stableCommit: String): Int
/// 0 unknown, 1 current, 2 older (`ServerVersion.Verdict`); unknown without memory.
export fn Java_io_github_yhzion_velo_ServerVersionNative_verdict(env: Env, _: c.jclass, server_version: c.jstring, server_commit: c.jstring, stable_version: c.jstring, stable_commit: c.jstring) callconv(.c) c.jint {
    const sv = jni.stringToUtf8(gpa, env, server_version) catch return 0;
    defer gpa.free(sv);
    const sc = jni.stringToUtf8(gpa, env, server_commit) catch return 0;
    defer gpa.free(sc);
    const lv = jni.stringToUtf8(gpa, env, stable_version) catch return 0;
    defer gpa.free(lv);
    const lc = jni.stringToUtf8(gpa, env, stable_commit) catch return 0;
    defer gpa.free(lc);
    return @intFromEnum(server_version_rules.verdict(sv, sc, lv, lc));
}

// ---- io.github.yhzion.velo.PaneOpenNative: opening a pane from its notification (rex/PaneOpen.zig, #603) ----
//
// The input and the answer cross as JSON (the shapes are in PaneOpen.zig).

const pane_open = @import("rex/PaneOpen.zig");

/// PaneOpenNative.open(input: String): String?  What opening a pane does next; null for input that
/// is not of its shape, or without memory.
export fn Java_io_github_yhzion_velo_PaneOpenNative_open(env: Env, _: c.jclass, input: c.jstring) callconv(.c) c.jstring {
    const text = jni.stringToUtf8(gpa, env, input) catch return null;
    defer gpa.free(text);
    const out = pane_open.open(gpa, text) catch return null;
    defer gpa.free(out);
    return jni.newString(gpa, env, out);
}

// ---- io.github.yhzion.velo.PaneReplyNative: a pane notification's reply rules (rex/PaneReply.zig, #303) ----
//
// The plan of a notification and the app's record cross as JSON (the shapes are in PaneReply.zig).

const pane_reply = @import("rex/PaneReply.zig");

/// PaneReplyNative.plan(input: String): String?  The plan for a notification; null without one, for
/// input that is not of its shape, or without memory.
export fn Java_io_github_yhzion_velo_PaneReplyNative_plan(env: Env, _: c.jclass, input: c.jstring) callconv(.c) c.jstring {
    const text = jni.stringToUtf8(gpa, env, input) catch return null;
    defer gpa.free(text);
    const out = pane_reply.plan(gpa, text) catch return null;
    defer if (out) |found| gpa.free(found);
    return if (out) |found| jni.newString(gpa, env, found) else null;
}

/// PaneReplyNative.buttons(input: String): String  The phone's buttons for a plan, as JSON; empty for
/// no plan or input that is not of its shape.
export fn Java_io_github_yhzion_velo_PaneReplyNative_buttons(env: Env, _: c.jclass, input: c.jstring) callconv(.c) c.jstring {
    const text = jni.stringToUtf8(gpa, env, input) catch return null;
    defer gpa.free(text);
    const out = pane_reply.buttons(gpa, text) catch return null;
    defer gpa.free(out);
    return jni.newString(gpa, env, out);
}

/// PaneReplyNative.wear(input: String): String  The buttons a watch gets for a plan, as JSON; empty for
/// no plan or input that is not of its shape.
export fn Java_io_github_yhzion_velo_PaneReplyNative_wear(env: Env, _: c.jclass, input: c.jstring) callconv(.c) c.jstring {
    const text = jni.stringToUtf8(gpa, env, input) catch return null;
    defer gpa.free(text);
    const out = pane_reply.wear(gpa, text) catch return null;
    defer gpa.free(out);
    return jni.newString(gpa, env, out);
}

/// PaneReplyNative.keys(input: String): String?  The keys an answer writes, as JSON; null when there is
/// nothing to send, for input that is not of its shape, or without memory.
export fn Java_io_github_yhzion_velo_PaneReplyNative_keys(env: Env, _: c.jclass, input: c.jstring) callconv(.c) c.jstring {
    const text = jni.stringToUtf8(gpa, env, input) catch return null;
    defer gpa.free(text);
    const out = pane_reply.keys(gpa, text) catch return null;
    defer if (out) |found| gpa.free(found);
    return if (out) |found| jni.newString(gpa, env, found) else null;
}

/// PaneReplyNative.check(input: String): Int  The app's record read against the notification, as
/// `ReplyCheck`'s ordinal. The unknown answer for input that is not of its shape.
export fn Java_io_github_yhzion_velo_PaneReplyNative_check(env: Env, _: c.jclass, input: c.jstring) callconv(.c) c.jint {
    const text = jni.stringToUtf8(gpa, env, input) catch return @intFromEnum(pane_reply.Check.unknown);
    defer gpa.free(text);
    return @intFromEnum(pane_reply.check(text));
}

// ---- io.github.yhzion.velo.FloatMoveNative: moving a floating layer (rex/FloatMove.zig, #567) ----
//
// Pure decisions with no state, one axis at a time. A position and a size are fractions of the
// pane area, as the state gives a floating pane's box; a travel, an extent, a reach and a slop
// are px. A place crosses as the code of float_move.Place as the screen shows it (left or top 0, centre 1,
// right or bottom 2), or `no_place` between places. The app keeps what `gone` said of each axis
// of a drag, and says it to `gone` and to `drag` (and to the resize's `drag`) for as long as the
// drag goes on. The last four are a tiled pane's way off its layout into that move (#573).

const float_move = @import("rex/FloatMove.zig");

const no_place: c.jint = -1;

/// FloatMoveNative.gone(was: Boolean, travel: Float, slop: Float): Boolean
/// Whether a finger has gone along an axis in the drag it is on (`float_move.gone`).
export fn Java_io_github_yhzion_velo_FloatMoveNative_gone(_: Env, _: c.jclass, was: c.jboolean, travel: c.jfloat, slop: c.jfloat) callconv(.c) c.jboolean {
    return if (float_move.gone(was != 0, travel, slop)) c.JNI_TRUE else c.JNI_FALSE;
}

/// FloatMoveNative.drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, went: Boolean, mirrored: Boolean): Float
/// Where a finger's drag puts a box that started at origin (`float_move.drag`).
export fn Java_io_github_yhzion_velo_FloatMoveNative_drag(_: Env, _: c.jclass, origin: c.jfloat, size: c.jfloat, travel: c.jfloat, extent: c.jfloat, reach: c.jfloat, went: c.jboolean, mirrored: c.jboolean) callconv(.c) c.jfloat {
    return @floatCast(float_move.drag(origin, size, travel, extent, reach, went != 0, mirrored != 0));
}

/// FloatMoveNative.place(position: Float, size: Float, mirrored: Boolean): Int
/// The place the box is at, as the screen shows it, or no_place (`float_move.placeOnScreen`).
export fn Java_io_github_yhzion_velo_FloatMoveNative_place(_: Env, _: c.jclass, position: c.jfloat, size: c.jfloat, mirrored: c.jboolean) callconv(.c) c.jint {
    const place = float_move.placeOnScreen(position, size, mirrored != 0) orelse return no_place;
    return @intFromEnum(place);
}

/// FloatMoveNative.step(position: Float, size: Float, toFar: Boolean, mirrored: Boolean): Float
/// Where one step to the right or down (toFar), or to the left or up, takes the box (`float_move.stepOnScreen`).
export fn Java_io_github_yhzion_velo_FloatMoveNative_step(_: Env, _: c.jclass, position: c.jfloat, size: c.jfloat, to_far: c.jboolean, mirrored: c.jboolean) callconv(.c) c.jfloat {
    return @floatCast(float_move.stepOnScreen(position, size, to_far != 0, mirrored != 0));
}

/// FloatMoveNative.settle(position: Float, size: Float): Float
/// The nearest place, as where the box starts there (`float_move.settle`).
export fn Java_io_github_yhzion_velo_FloatMoveNative_settle(_: Env, _: c.jclass, position: c.jfloat, size: c.jfloat) callconv(.c) c.jfloat {
    return @floatCast(float_move.settle(position, size));
}

/// FloatMoveNative.floated(): Float
/// The usual floating size, the same each way: what a pane torn off its layout is drawn at (`float_move.floated_size`, #573).
export fn Java_io_github_yhzion_velo_FloatMoveNative_floated(_: Env, _: c.jclass) callconv(.c) c.jfloat {
    return @floatCast(float_move.floated_size);
}

/// FloatMoveNative.torn(was: Boolean, dx: Float, dy: Float, density: Float): Boolean
/// Whether a pane pulled by its handle is off its layout (`float_move.torn`).
export fn Java_io_github_yhzion_velo_FloatMoveNative_torn(_: Env, _: c.jclass, was: c.jboolean, dx: c.jfloat, dy: c.jfloat, density: c.jfloat) callconv(.c) c.jboolean {
    return @intFromBool(float_move.torn(was != 0, dx, dy, density));
}

/// FloatMoveNative.give(along: Float, across: Float, limit: Float): Float
/// How far a pane that has not come off moves with the finger along one axis, in px (`float_move.give`).
export fn Java_io_github_yhzion_velo_FloatMoveNative_give(_: Env, _: c.jclass, along: c.jfloat, across: c.jfloat, limit: c.jfloat) callconv(.c) c.jfloat {
    return @floatCast(float_move.give(along, across, limit));
}

/// FloatMoveNative.under(finger: Float, extent: Float, size: Float, along: Float, inset: Float, mirrored: Boolean): Float
/// Where a box starts when a finger holds it, before it is fitted (`float_move.under`).
export fn Java_io_github_yhzion_velo_FloatMoveNative_under(_: Env, _: c.jclass, finger: c.jfloat, extent: c.jfloat, size: c.jfloat, along: c.jfloat, inset: c.jfloat, mirrored: c.jboolean) callconv(.c) c.jfloat {
    return @floatCast(float_move.under(finger, extent, size, along, inset, mirrored != 0));
}

// ---- io.github.yhzion.velo.FloatResizeNative: resizing a floating layer (rex/FloatResize.zig, #571) ----
//
// Pure decisions with no state, one axis at a time. An origin, a size and a least are fractions
// of the pane area, as the state gives a floating pane's box; a travel, an extent and a reach
// are px. A stop crosses as the code of float_resize.Stop (the middle line 0, the end edge 1),
// or `no_stop` off both.

const float_resize = @import("rex/FloatResize.zig");

const no_stop: c.jint = -1;

/// FloatResizeNative.least(extent: Float, density: Float, down: Boolean): Float
/// The least size on an axis extent px long, as a fraction of it (`float_resize.least`).
export fn Java_io_github_yhzion_velo_FloatResizeNative_least(_: Env, _: c.jclass, extent: c.jfloat, density: c.jfloat, down: c.jboolean) callconv(.c) c.jfloat {
    return @floatCast(float_resize.least(extent, density, down != 0));
}

/// FloatResizeNative.drag(origin: Float, size: Float, travel: Float, extent: Float, reach: Float, went: Boolean, least: Float, mirrored: Boolean): Float
/// The size a finger's drag of the grip gives a box that starts at origin (`float_resize.drag`).
export fn Java_io_github_yhzion_velo_FloatResizeNative_drag(_: Env, _: c.jclass, origin: c.jfloat, size: c.jfloat, travel: c.jfloat, extent: c.jfloat, reach: c.jfloat, went: c.jboolean, least: c.jfloat, mirrored: c.jboolean) callconv(.c) c.jfloat {
    return @floatCast(float_resize.drag(origin, size, travel, extent, reach, went != 0, least, mirrored != 0));
}

/// FloatResizeNative.stop(origin: Float, size: Float, least: Float): Int
/// The stop the box's moving edge is on, or no_stop (`float_resize.stopAt`).
export fn Java_io_github_yhzion_velo_FloatResizeNative_stop(_: Env, _: c.jclass, origin: c.jfloat, size: c.jfloat, least: c.jfloat) callconv(.c) c.jint {
    const stop = float_resize.stopAt(origin, size, least) orelse return no_stop;
    return @intFromEnum(stop);
}

/// FloatResizeNative.step(origin: Float, size: Float, least: Float, larger: Boolean): Float
/// The next of the box's sizes that is larger, or smaller; size itself when there is none (`float_resize.step`).
export fn Java_io_github_yhzion_velo_FloatResizeNative_step(_: Env, _: c.jclass, origin: c.jfloat, size: c.jfloat, least: c.jfloat, larger: c.jboolean) callconv(.c) c.jfloat {
    return @floatCast(float_resize.step(origin, size, least, larger != 0));
}
// ---- io.github.yhzion.velo.PaneMoveNative: the geometry of a pane's move (rex/PaneMove.zig, #780) ----
//
// The tab's layout tree and the point cross as JSON (the shapes are in PaneMove.zig); the
// rectangles and the place come back as JSON, in the coordinates of the card. The tree is
// the one the caller draws — its own lifted or zoom-cleared variant during a move — so the
// core keeps none of it and the answers match what is on screen while a move has not landed.

const pane_move = @import("rex/PaneMove.zig");

/// PaneMoveNative.rects(input: String): String  The rectangles of the tab's tiled panes, as
/// JSON; an empty list without a layout, and for a zoomed pane the tree does not hold.
export fn Java_io_github_yhzion_velo_PaneMoveNative_rects(env: Env, _: c.jclass, input: c.jstring) callconv(.c) c.jstring {
    const text = jni.stringToUtf8(gpa, env, input) catch return null;
    defer gpa.free(text);
    const out = pane_move.rects(gpa, text) catch return null;
    defer gpa.free(out);
    return jni.newString(gpa, env, out);
}

/// PaneMoveNative.placeAt(input: String): String?  What a release at the point would do, as
/// JSON; null for no place, or for input that is not of its shape.
export fn Java_io_github_yhzion_velo_PaneMoveNative_placeAt(env: Env, _: c.jclass, input: c.jstring) callconv(.c) c.jstring {
    const text = jni.stringToUtf8(gpa, env, input) catch return null;
    defer gpa.free(text);
    const out = pane_move.place(gpa, text) catch return null;
    defer if (out) |found| gpa.free(found);
    return if (out) |found| jni.newString(gpa, env, found) else null;
}

/// PaneMoveNative.wireDir(edge: String, rtl: Boolean): String  The server's direction word
/// for a screen edge; the edge itself back when it is none of the four.
export fn Java_io_github_yhzion_velo_PaneMoveNative_wireDir(env: Env, _: c.jclass, edge: c.jstring, rtl: c.jboolean) callconv(.c) c.jstring {
    const text = jni.stringToUtf8(gpa, env, edge) catch return null;
    defer gpa.free(text);
    const found = std.meta.stringToEnum(pane_move.Edge, text) orelse return edge;
    return jni.newString(gpa, env, pane_move.dir(found, rtl != 0));
}
