const std = @import("std");
const ssh = @import("ssh.zig");
const jni = @import("jni.zig");
const Env = jni.Env;
const c = jni.c;
const CText = jni.CText;
const gpa = std.heap.c_allocator;

export fn Java_io_github_yhzion_velo_SshNative_nextAction(env: Env, _: c.jclass, locator: c.jstring, block: c.jstring, request: c.jstring) callconv(.c) c.jstring {
    const a = ssh.load() orelse return null;
    const host = CText.init(gpa, env, locator) catch return null;
    defer host.deinit(gpa);
    const pane = CText.init(gpa, env, block) catch return null;
    defer pane.deinit(gpa);
    const wire = CText.init(gpa, env, request) catch return null;
    defer wire.deinit(gpa);
    var out: ?[*:0]u8 = null;
    const rc = a.next_action(host.bytes, pane.bytes, wire.bytes, &out);
    defer if (out) |ptr| std.c.free(ptr);
    if (rc != 0) return null;
    return jni.newString(gpa, env, std.mem.span(out orelse return null));
}
