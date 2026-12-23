//! One archive into the working directory of a shell's terminal, published under its exact
//! name without replacing anything (#1057). The parts of it that need no core live here: the
//! archive check, the server's `com.superlogical.fs` data stream, the fixed helper program
//! that makes the stage and publishes from it, and what each answer must look like.
//!
//! Measured on an isolated official Linux Rex 1.0.1, 1.0.2-preview.3 and 1.0.2-snapshot.3317:
//! `block_creator.list` names the creator `com.superlogical.fs` with the flavor
//! `com.superlogical.fs.fs` (option `working_dir`), whose `upload_begin` takes `ref`, `path`,
//! `roots`, `entries` and `size` and answers a ticket, `expires_in_ms` and the absolute
//! `path`. Its stream is `rex.data.bytes.v1` at `/api/data`: HELLO, a 32-byte WELCOME, the tar
//! as binary messages, an empty binary EOF, then ONE EMPTY BINARY frame from the server and
//! a close: 1000 when every entry is in place, another code (4006, "data stream broke a
//! rule") when the tar broke a rule, and then nothing was written. That upload replaces names
//! that are already there, so the tar only ever goes to a private stage. A terminal started
//! with `cwd` it cannot use starts in the home directory instead, which the helper checks. A folder a person typed is known thereafter by the name the
//! kernel gives it.
const std = @import("std");
const json = std.json;
const Allocator = std.mem.Allocator;
const websocket = @import("../net/WebSocket.zig");
const WebSocket = websocket.WebSocket;
const protocol = @import("protocol.zig");
const model = @import("model.zig");

/// The archive at most, its headers and end blocks included.
pub const max_bytes = 8 * 1024 * 1024;
/// Headers at most in the archive, directories included.
pub const max_entries = 256;
const chunk_size = 32 * 1024; // Keeps the masked WebSocket send buffer reusable.
const subprotocol = "rex.data.bytes.v1";
const block_bytes = 512;

/// The stage's name inside the working directory: this and 32 hex digits.
pub const stage_prefix = ".velo-upload-";
/// The file in the stage that holds the marker: what says the stage is this upload's.
pub const marker_name = ".velo-owner";
pub const hex_len = 32;
/// Where the helper is, on a Linux server: started directly, with no shell.
pub const helper_program = "/usr/bin/python3";

/// The helper, run as `python3 -I -S -c <this> OP CWD STAGE MARKER [NAME]`. Every argument
/// is its own argv entry: no shell reads any of them, and nothing is interpolated. It
/// answers exactly one line, `VELO1:` and base64 of a JSON object.
pub const helper_script =
    \\import os, sys, json, base64, ctypes, errno, stat
    \\
    \\def out(d):
    \\    data = json.dumps(d, sort_keys=True).encode("utf-8", "surrogateescape")
    \\    sys.stdout.write("VELO1:" + base64.b64encode(data).decode("ascii") + "\n")
    \\    sys.stdout.flush()
    \\
    \\def fail(code):
    \\    out({"status": "error", "code": code})
    \\    sys.exit(0)
    \\
    \\def text(s):
    \\    try:
    \\        return os.fsencode(s).decode("utf-8")
    \\    except UnicodeDecodeError:
    \\        fail("Unsupported")
    \\
    \\def absolute(n):
    \\    return n.startswith("/") and 0 < len(os.fsencode(n)) <= 4096 and all(ord(c) >= 0x20 and ord(c) != 0x7f for c in n)
    \\
    \\def component(n):
    \\    b = os.fsencode(n)
    \\    return 0 < len(b) <= 255 and n not in (".", "..", ".velo-owner") and "/" not in n and "\x00" not in n and not n.startswith(".velo-upload-")
    \\
    \\def hexword(s, n):
    \\    return len(s) == n and all(c in "0123456789abcdef" for c in s)
    \\
    \\def here(expected):
    \\    # The directory this process runs in, checked against the one Velo measured. Rex starts
    \\    # a terminal in the home directory when its cwd is gone or closed to it, and a deleted
    \\    # directory has no name: neither is taken for an answer.
    \\    try:
    \\        fd = os.open(".", os.O_RDONLY | os.O_DIRECTORY | os.O_CLOEXEC)
    \\    except OSError:
    \\        fail("TargetChanged")
    \\    try:
    \\        name = os.getcwd()
    \\        want = os.stat(expected)
    \\        have = os.fstat(fd)
    \\    except OSError:
    \\        fail("TargetChanged")
    \\    if (want.st_dev, want.st_ino) != (have.st_dev, have.st_ino):
    \\        fail("TargetChanged")
    \\    return fd, text(name)
    \\
    \\def open_stage(cfd, stage, marker):
    \\    try:
    \\        sfd = os.open(stage, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC, dir_fd=cfd)
    \\    except OSError:
    \\        fail("StageMissing")
    \\    try:
    \\        mfd = os.open(".velo-owner", os.O_RDONLY | os.O_NOFOLLOW | os.O_CLOEXEC | os.O_NONBLOCK, dir_fd=sfd)
    \\    except OSError:
    \\        fail("StageNotOurs")
    \\    with os.fdopen(mfd, "rb") as f:
    \\        own = f.read(64)
    \\    if own != os.fsencode(marker):
    \\        fail("StageNotOurs")
    \\    return sfd
    \\
    \\def remove_stage(cfd, stage, marker):
    \\    # Only what this upload made: the directory its marker names and what lies in it, no
    \\    # link followed.
    \\    sfd = open_stage(cfd, stage, marker)
    \\    def clear(dfd, depth):
    \\        if depth > 64:
    \\            fail("StageOdd")
    \\        for name in os.listdir(dfd):
    \\            try:
    \\                st = os.stat(name, dir_fd=dfd, follow_symlinks=False)
    \\                if stat.S_ISDIR(st.st_mode):
    \\                    sub = os.open(name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC, dir_fd=dfd)
    \\                    try:
    \\                        clear(sub, depth + 1)
    \\                    finally:
    \\                        os.close(sub)
    \\                    os.rmdir(name, dir_fd=dfd)
    \\                else:
    \\                    os.unlink(name, dir_fd=dfd)
    \\            except OSError:
    \\                fail("StageOdd")
    \\    try:
    \\        clear(sfd, 0)
    \\        os.close(sfd)
    \\        os.rmdir(stage, dir_fd=cfd)
    \\    except OSError:
    \\        fail("StageOdd")
    \\
    \\def renameat2(sfd, src, dfd, dst):
    \\    # renameat2 with RENAME_NOREPLACE: one step that fails with EEXIST instead of replacing.
    \\    libc = ctypes.CDLL(None, use_errno=True)
    \\    call = getattr(libc, "renameat2", None)
    \\    if call is not None:
    \\        call.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint]
    \\        call.restype = ctypes.c_int
    \\        return call(sfd, os.fsencode(src), dfd, os.fsencode(dst), 1)
    \\    number = {"x86_64": 316, "aarch64": 276}.get(os.uname().machine)
    \\    if number is None:
    \\        ctypes.set_errno(errno.ENOSYS)
    \\        return -1
    \\    libc.syscall.restype = ctypes.c_long
    \\    libc.syscall.argtypes = [ctypes.c_long, ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint]
    \\    return libc.syscall(number, sfd, os.fsencode(src), dfd, os.fsencode(dst), 1)
    \\
    \\def check_noreplace(sfd):
    \\    # Probe on the actual destination filesystem, inside the private stage and before sending any data.
    \\    src, taken, dst = ".velo-check-src", ".velo-check-taken", ".velo-check-dst"
    \\    os.mkdir(src, 0o700, dir_fd=sfd)
    \\    try:
    \\        os.mkdir(taken, 0o700, dir_fd=sfd)
    \\        try:
    \\            if renameat2(sfd, src, sfd, taken) == 0 or ctypes.get_errno() != errno.EEXIST:
    \\                return False
    \\            return renameat2(sfd, src, sfd, dst) == 0
    \\        finally:
    \\            os.rmdir(taken, dir_fd=sfd)
    \\    finally:
    \\        for entry in (src, dst):
    \\            try:
    \\                os.rmdir(entry, dir_fd=sfd)
    \\            except FileNotFoundError:
    \\                pass
    \\
    \\def main():
    \\    a = sys.argv[1:]
    \\    if sys.version_info < (3, 4):
    \\        fail("Unsupported")
    \\    if len(a) < 4:
    \\        fail("BadArguments")
    \\    op, expected, stage, marker = a[0:4]
    \\    if op not in ("mkdir", "publish", "clean") or len(a) != (5 if op == "publish" else 4):
    \\        fail("BadArguments")
    \\    if not (stage.startswith(".velo-upload-") and hexword(stage[13:], 32) and hexword(marker, 32) and absolute(expected)):
    \\        fail("BadArguments")
    \\    if op == "publish" and not component(a[4]):
    \\        fail("BadName")
    \\    cfd, cwd = here(expected)
    \\    if op == "mkdir":
    \\        try:
    \\            os.mkdir(stage, 0o700, dir_fd=cfd)
    \\        except OSError:
    \\            fail("StageNotMade")
    \\        sfd, made_marker = -1, False
    \\        reason = "StageNotMade"
    \\        try:
    \\            sfd = os.open(stage, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC, dir_fd=cfd)
    \\            mfd = os.open(".velo-owner", os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC, 0o600, dir_fd=sfd)
    \\            made_marker = True
    \\            try:
    \\                remaining = os.fsencode(marker)
    \\                while remaining:
    \\                    written = os.write(mfd, remaining)
    \\                    if written <= 0:
    \\                        raise OSError("incomplete stage marker")
    \\                    remaining = remaining[written:]
    \\            finally:
    \\                os.close(mfd)
    \\            if not check_noreplace(sfd):
    \\                reason = "Unsupported"
    \\                raise OSError("no atomic no-replace rename")
    \\        except OSError:
    \\            try:
    \\                if made_marker:
    \\                    os.unlink(".velo-owner", dir_fd=sfd)
    \\                os.rmdir(stage, dir_fd=cfd)
    \\            except OSError:
    \\                pass
    \\            fail(reason)
    \\        finally:
    \\            if sfd >= 0:
    \\                os.close(sfd)
    \\        # The kernel's name of the folder, for a caller that typed another name for it.
    \\        out({"status": "ok", "path": cwd})
    \\        return
    \\    if op == "clean":
    \\        remove_stage(cfd, stage, marker)
    \\        out({"status": "ok"})
    \\        return
    \\    sfd = open_stage(cfd, stage, marker)
    \\    name = a[4]
    \\    try:
    \\        fd = os.open(name, os.O_PATH | os.O_NOFOLLOW | os.O_CLOEXEC, dir_fd=sfd)
    \\    except OSError as e:
    \\        fail("Unsupported" if e.errno in (errno.ELOOP, errno.ENOTDIR) else "StageMissing")
    \\    try:
    \\        before = os.fstat(fd)
    \\    finally:
    \\        os.close(fd)
    \\    if not (stat.S_ISREG(before.st_mode) or stat.S_ISDIR(before.st_mode)):
    \\        fail("Unsupported")
    \\    if renameat2(sfd, name, cfd, name) != 0:
    \\        if ctypes.get_errno() != errno.EEXIST:
    \\            fail("PublishFailed")
    \\        # The entry already there stays as it is; this upload's copy goes.
    \\        remove_stage(cfd, stage, marker)
    \\        fail("FileExists")
    \\    path = cwd + name if cwd == "/" else cwd + "/" + name
    \\    try:
    \\        os.unlink(".velo-owner", dir_fd=sfd)
    \\        os.close(sfd)
    \\        os.rmdir(stage, dir_fd=cfd)
    \\    except OSError:
    \\        pass
    \\    # The path, not just our open parent directory, must still name the published item.
    \\    try:
    \\        after = os.stat(path, follow_symlinks=False)
    \\    except OSError:
    \\        fail("Unconfirmed")
    \\    if (after.st_dev, after.st_ino) != (before.st_dev, before.st_ino):
    \\        fail("Unconfirmed")
    \\    out({"status": "ok", "path": path})
    \\
    \\try:
    \\    main()
    \\except SystemExit:
    \\    raise
    \\except Exception:
    \\    try:
    \\        fail("HelperFailed")
    \\    except Exception:
    \\        pass
;

/// What the helper is asked: `argv` after the script.
pub const Op = enum {
    /// Make the stage, private, with its marker.
    mkdir,
    /// Move the staged `name` into the working directory, under that name, or nothing.
    publish,
    /// Remove the stage, when it is this upload's.
    clean,

    pub fn word(self: Op) []const u8 {
        return switch (self) {
            .mkdir => "mkdir",
            .publish => "publish",
            .clean => "clean",
        };
    }
};

/// The stage's name from 16 random bytes.
pub fn stageName(random: [16]u8) [stage_prefix.len + hex_len]u8 {
    var out: [stage_prefix.len + hex_len]u8 = undefined;
    @memcpy(out[0..stage_prefix.len], stage_prefix);
    @memcpy(out[stage_prefix.len..], &std.fmt.bytesToHex(random, .lower));
    return out;
}

/// The marker from 16 other random bytes.
pub fn marker(random: [16]u8) [hex_len]u8 {
    return std.fmt.bytesToHex(random, .lower);
}

/// How many `command` entries `command` needs at most.
pub const command_len = 10;

/// The helper's `command`: the program, the fixed script, then each argument of its own.
pub fn command(buffer: [][]const u8, op: Op, cwd: []const u8, stage: []const u8, own: []const u8, name: ?[]const u8) []const []const u8 {
    const head: []const []const u8 = &.{ helper_program, "-I", "-S", "-c", helper_script };
    @memcpy(buffer[0..head.len], head);
    const tail = buffer[head.len..];
    tail[0..4].* = .{ op.word(), cwd, stage, own };
    if (name) |n| tail[4] = n;
    return buffer[0 .. head.len + 4 + @as(usize, @intFromBool(name != null))];
}

/// What an archive may hold: regular files and directories, under the one top-level name.
const Entry = struct {
    /// The header's `name` field, up to the first NUL or the end of the field.
    name: []const u8,
    /// The header's `prefix` field, or "" when it has none.
    prefix: []const u8,
    dir: bool,
    size: usize,

    fn parse(header: []const u8) !Entry {
        if (header.len != block_bytes) return error.BadArchive;
        var sum: usize = 0;
        for (header, 0..) |byte, i| sum += if (i >= 148 and i < 156) ' ' else byte;
        if (sum != (octal(header[148..156]) orelse return error.BadChecksum)) return error.BadChecksum;
        if (!std.mem.eql(u8, header[257..263], "ustar\x00") or !std.mem.eql(u8, header[263..265], "00")) return error.NotUstar;
        const dir = switch (header[156]) {
            '0' => false,
            '5' => true,
            // Links, devices, a contiguous file, GNU long names and PAX headers.
            '1', '2', '3', '4', '6', '7', 'K', 'L', 'S', 'g', 'x' => return error.Unsupported,
            else => return error.BadArchive,
        };
        const size = octal(header[124..136]) orelse return error.BadArchive;
        if (dir and size != 0) return error.BadArchive;
        const name = tarString(header[0..100]);
        if (name.len == 0) return error.BadArchive;
        const prefix = tarString(header[345..500]);
        return .{ .name = name, .prefix = prefix, .dir = dir, .size = size };
    }
};

fn octal(field: []const u8) ?usize {
    const digits = std.mem.trim(u8, field, " \x00");
    if (digits.len == 0) return null;
    for (digits) |byte| if (byte < '0' or byte > '7') return null;
    return std.fmt.parseUnsigned(usize, digits, 8) catch null;
}

fn tarString(field: []const u8) []const u8 {
    return field[0 .. std.mem.findScalar(u8, field, 0) orelse field.len];
}

/// A path made of components that each name something: not empty, "." or "..", and with
/// no control character in it. `name` is the whole path without a trailing slash.
fn safePath(path: []const u8) bool {
    if (path.len == 0 or path.len > 4096) return false;
    if (!literalText(path) or std.mem.findScalar(u8, path, '\\') != null) return false;
    var parts = std.mem.splitScalar(u8, path, '/');
    while (parts.next()) |part| if (part.len == 0 or std.mem.eql(u8, part, ".") or std.mem.eql(u8, part, "..")) return false;
    return true;
}

/// Checks the USTAR archive against what the server is told: its first entry is `name`
/// (a directory's descendants follow under it), it holds `entries` headers and `size` bytes
/// of file content, only regular files and directories, nothing that leads out of the stage
/// (no absolute path, "." or "..", link, device or special entry), and it ends as a tar does.
/// Called before anything is asked of the server: a refused archive sends nothing.
pub fn checkArchive(archive: []const u8, name: []const u8, entries: usize, size: usize) !void {
    if (archive.len > max_bytes) return error.FileTooLarge;
    if (archive.len % block_bytes != 0 or archive.len < 3 * block_bytes) return error.BadArchive;
    if (name.len > 255 or !safePath(name) or std.mem.findScalar(u8, name, '/') != null or reservedName(name)) return error.BadFileName;
    var rest = archive;
    var count: usize = 0;
    var total: usize = 0;
    var ended = false;
    var paths: [max_entries][256]u8 = undefined;
    var lengths: [max_entries]usize = undefined;
    var root_is_dir = false;
    while (rest.len != 0) {
        const header = rest[0..block_bytes];
        rest = rest[block_bytes..];
        if (std.mem.allEqual(u8, header, 0)) {
            // Two zero blocks end it, then zero padding only.
            if (rest.len < block_bytes or !std.mem.allEqual(u8, rest, 0)) return error.BadArchive;
            ended = true;
            break;
        }
        if (count == max_entries) return error.TooManyEntries;
        const entry = try Entry.parse(header);
        const whole = if (entry.prefix.len == 0) blk: {
            @memcpy(paths[count][0..entry.name.len], entry.name);
            break :blk paths[count][0..entry.name.len];
        } else std.fmt.bufPrint(&paths[count], "{s}/{s}", .{ entry.prefix, entry.name }) catch return error.BadArchive;
        const trimmed = if (entry.dir and std.mem.endsWith(u8, whole, "/")) whole[0 .. whole.len - 1] else whole;
        if (!safePath(trimmed)) return error.BadArchive;
        if (count == 0) {
            // The first entry is the item, by the name it is published under.
            if (!std.mem.eql(u8, trimmed, name)) return error.NotOneItem;
            root_is_dir = entry.dir;
        } else {
            // Everything else is below that name: a file is one entry, a folder's tree
            // stays under it.
            if (!root_is_dir or !std.mem.startsWith(u8, trimmed, name) or trimmed.len <= name.len or trimmed[name.len] != '/') return error.NotOneItem;
        }
        for (lengths[0..count], 0..) |len, i| {
            if (std.mem.eql(u8, paths[i][0..len], trimmed)) return error.BadArchive;
        }
        lengths[count] = trimmed.len;
        if (entry.size > rest.len) return error.BadArchive;
        if (!entry.dir) total += entry.size;
        const padded = std.mem.alignForward(usize, entry.size, block_bytes);
        if (padded > rest.len) return error.BadArchive;
        rest = rest[padded..];
        count += 1;
    }
    if (!ended or count == 0) return error.BadArchive;
    if (count != entries) return error.CountMismatch;
    if (total != size) return error.SizeMismatch;
}

/// The helper's one answer, read from the text of its terminal.
pub const Reply = union(enum) {
    /// `{"status":"ok"}` (`path` null) or `{"status":"ok","path":P}`.
    ok: ?[]const u8,
    /// `{"status":"error","code":C}`: the helper's own word, such as `FileExists`.
    refused: []const u8,
    /// Anything else: no line, two lines, not base64, not JSON, or a shape never written.
    invalid,
};

const reply_mark = "VELO1:";

/// The line the helper wrote, out of the terminal's text (`terminal.format`, `unwrap`).
/// Everything it needs is from `arena`.
pub fn parseReply(content: []const u8, arena: Allocator) Reply {
    var found: ?[]const u8 = null;
    var lines = std.mem.splitScalar(u8, content, '\n');
    while (lines.next()) |line| {
        const trimmed = std.mem.trim(u8, line, " \r\t");
        if (!std.mem.startsWith(u8, trimmed, reply_mark)) continue;
        if (found != null) return .invalid;
        found = trimmed[reply_mark.len..];
    }
    const encoded = found orelse return .invalid;
    const dec = std.base64.standard.Decoder;
    const n = dec.calcSizeForSlice(encoded) catch return .invalid;
    if (n == 0 or n > 8192) return .invalid;
    const bytes = arena.alloc(u8, n) catch return .invalid;
    dec.decode(bytes, encoded) catch return .invalid;
    const value = json.parseFromSliceLeaky(json.Value, arena, bytes, .{}) catch return .invalid;
    if (value != .object) return .invalid;
    const status = model.str(model.get(value, "status")) orelse return .invalid;
    const code = model.get(value, "code");
    const path = model.get(value, "path");
    if (std.mem.eql(u8, status, "error") and path == null) return .{ .refused = model.str(code) orelse return .invalid };
    if (!std.mem.eql(u8, status, "ok") or code != null) return .invalid;
    if (path) |p| {
        if (p != .string or !plainPath(p.string)) return .invalid;
        return .{ .ok = p.string };
    }
    return .{ .ok = null };
}

/// A path that can be typed and named: absolute, at most 4096 bytes, valid UTF-8, and no
/// control character in it (a line break or an escape would act when typed).
pub fn plainPath(path: []const u8) bool {
    if (path.len == 0 or path.len > 4096 or path[0] != '/') return false;
    return path.len == 1 or (literalText(path) and !std.mem.endsWith(u8, path, "/"));
}

fn literalText(text: []const u8) bool {
    const view = std.unicode.Utf8View.init(text) catch return false;
    var it = view.iterator();
    while (it.nextCodepoint()) |point| {
        if (point < 0x20 or (point >= 0x7f and point <= 0x9f)) return false;
    }
    return true;
}

/// The programs a terminal is at the prompt of, by the `name` the server gives the process
/// (its executable's basename). A command a terminal was started with (python3, ssh, vim,
/// a server) has its own name and is no prompt, whatever runs in front of it.
const shells = [_][]const u8{ "ash", "bash", "csh", "dash", "elvish", "fish", "ksh", "mksh", "nu", "sh", "tcsh", "xonsh", "yash", "zsh" };

pub fn knownShell(name: []const u8) bool {
    for (shells) |shell| if (std.mem.eql(u8, name, shell)) return true;
    return false;
}

/// The terminal an upload can go to: a known shell owns it (the child), it is in front with
/// the same pid and directory, and it has not exited. Anything else is no target: a program
/// in front, such as `ssh` or an editor (another pid, or its own directory), a terminal
/// started with a command, an answer without a foreground, or a shell that ended.
pub const Target = struct {
    pid: i64,
    cwd: []const u8,
    name: []const u8,

    pub fn matches(first: Target, other: Target) bool {
        return first.pid == other.pid and std.mem.eql(u8, first.cwd, other.cwd) and std.mem.eql(u8, first.name, other.name);
    }
};

/// What a `com.superlogical.terminal.process` answer says, when it is a target.
pub fn target(payload: ?json.Value) ?Target {
    const value = payload orelse return null;
    if (model.get(value, "last_exit")) |exited| if (exited != .null) return null;
    const child = model.get(value, "child") orelse return null;
    if (child != .object) return null;
    const pid = model.int(model.get(child, "pid")) orelse return null;
    const cwd = model.str(model.get(child, "cwd")) orelse return null;
    const name = model.str(model.get(child, "name")) orelse return null;
    if (pid <= 0 or !plainPath(cwd) or !knownShell(name)) return null;
    // The shell itself is in front, and it is the same shell: pid, name and directory.
    const front = model.get(value, "foreground") orelse return null;
    if (front != .object) return null;
    const front_pid = model.int(model.get(front, "pid")) orelse return null;
    const front_cwd = model.str(model.get(front, "cwd")) orelse return null;
    const front_name = model.str(model.get(front, "name")) orelse return null;
    if (front_pid != pid or !std.mem.eql(u8, front_name, name) or !std.mem.eql(u8, front_cwd, cwd)) return null;
    return .{ .pid = pid, .cwd = cwd, .name = name };
}

/// Where an item is published: `name` in `cwd`, as the helper confirms it (the directory
/// the kernel names, then the name). Root takes no second slash. `buffer` takes
/// `cwd.len + name.len + 1` bytes.
pub fn publishedPath(buffer: []u8, cwd: []const u8, name: []const u8) ![]const u8 {
    if (cwd.len == 1 and cwd[0] == '/') return std.fmt.bufPrint(buffer, "/{s}", .{name});
    return std.fmt.bufPrint(buffer, "{s}/{s}", .{ cwd, name });
}

/// The names an item cannot be published under: the stage's marker, and the stage's own
/// prefix. A staged entry with the marker's name would write over what says the stage is
/// this upload's.
pub fn reservedName(name: []const u8) bool {
    return std.mem.eql(u8, name, marker_name) or std.mem.startsWith(u8, name, stage_prefix);
}

/// Quotes for shells whose syntax is known. Other shells still get the saved path in the UI.
/// A quoted absolute path and a space, never Enter. Caller frees.
pub fn shellQuote(gpa: Allocator, path: []const u8, shell: []const u8) ![]u8 {
    if (!plainPath(path)) return error.BadPath;
    const fish = std.mem.eql(u8, shell, "fish");
    const posix = [_][]const u8{ "ash", "bash", "dash", "ksh", "mksh", "sh", "yash", "zsh" };
    if (!fish) {
        for (posix) |name| {
            if (std.mem.eql(u8, name, shell)) break;
        } else return error.Unsupported;
    }
    var out: std.ArrayList(u8) = .empty;
    errdefer out.deinit(gpa);
    try out.ensureTotalCapacity(gpa, path.len + 3);
    try out.append(gpa, '\'');
    for (path) |byte| {
        if (fish and (byte == '\'' or byte == '\\')) {
            try out.append(gpa, '\\');
            try out.append(gpa, byte);
        } else if (byte == '\'') {
            try out.appendSlice(gpa, "'\\''");
        } else try out.append(gpa, byte);
    }
    try out.appendSlice(gpa, "' ");
    return out.toOwnedSlice(gpa);
}

/// The answer the app reads, as JSON: `{"status":"ok"|"saved"|"error","path"?,"code"?}`.
pub const Answer = struct {
    status: enum { ok, saved, @"error" },
    path: ?[]const u8 = null,
    code: ?[]const u8 = null,

    pub fn json(self: Answer, gpa: Allocator) Allocator.Error![]u8 {
        return std.json.Stringify.valueAlloc(gpa, self, .{ .emit_null_optional_fields = false });
    }
};

/// What the `com.superlogical.fs.upload_begin` answer must say before the tar is sent:
/// a ticket and exactly the stage asked for. Anything else (`Malformed`) sends nothing.
pub const Begun = struct {
    ticket: []const u8,
    /// The absolute path of the stage, as the server wrote it.
    path: []const u8,
};

/// Reads the answer. `stage` is the path that was asked for (with or without its trailing
/// slash): the server's `path` must be that and nothing else, or the answer is malformed.
pub fn begun(payload: ?json.Value, stage: []const u8) ?Begun {
    const value = payload orelse return null;
    const ticket = model.str(model.get(value, "ticket")) orelse return null;
    if ((model.int(model.get(value, "expires_in_ms")) orelse 0) <= 0) return null;
    const path = model.str(model.get(value, "path")) orelse return null;
    const wanted = std.mem.trimEnd(u8, stage, "/");
    if (!std.mem.eql(u8, path, wanted)) return null;
    if (ticket.len == 0 or ticket.len > ds_max_ticket_len) return null;
    return .{ .ticket = ticket, .path = path };
}

const ds_max_ticket_len = 64;

pub const Guard = struct {
    ctx: *anyopaque,
    /// Thread-safe, nonblocking; once false for this upload, remains false.
    active: *const fn (*anyopaque) bool,
    /// Told, as chunks go out, how many bytes of the archive the socket took so far.
    sent: *const fn (*anyopaque, usize) void,
};

/// Blocking, single use. Borrow all arguments through return; `data.len` must be the
/// archive as checked (`checkArchive`). The ref belongs to the begin request, not to this
/// socket. On a lost close after EOF the outcome is unknown: never automatically retry.
/// `locator` is the server's (`net/Endpoint.zig`).
pub fn send(
    gpa: std.mem.Allocator,
    io: std.Io,
    locator: []const u8,
    net: websocket.Net,
    ticket: []const u8,
    data: []const u8,
    guard: Guard,
) !void {
    var hello: [17]u8 = undefined;
    try protocol.dataHello(ticket, &hello);
    var run = Run.init(io, guard);
    try run.check();
    var worker = try io.concurrent(Run.connectAndSend, .{ &run, gpa, locator, net, hello, data });
    // Cancel blocked socket I/O, then join before borrowed memory goes away. A C
    // resolver or custom dial callback is not a Zig I/O cancellation point and must
    // supply its own bound (the Android tailnet dialer does).
    defer worker.cancel(io) catch {};
    while (!run.done.isSet()) {
        try run.check();
        run.done.waitTimeout(io, .{ .duration = .{ .clock = .awake, .raw = .fromMilliseconds(100) } }) catch |err| switch (err) {
            error.Timeout => continue,
            error.Canceled => return err,
        };
    }
    return worker.await(io);
}

const Run = struct {
    io: std.Io,
    guard: Guard,
    /// One deadline including connect/TLS, all chunks, and the final reply; a
    /// sequence of small reads or pings cannot keep extending the budget.
    deadline: std.Io.Timestamp,
    done: std.Io.Event = .unset,

    fn init(io: std.Io, guard: Guard) Run {
        return .{ .io = io, .guard = guard, .deadline = std.Io.Clock.awake.now(io).addDuration(.fromSeconds(120)) };
    }

    fn check(self: *const Run) !void {
        try self.io.checkCancel();
        if (!self.guard.active(self.guard.ctx)) return error.Canceled;
        if (std.Io.Clock.awake.now(self.io).nanoseconds >= self.deadline.nanoseconds) return error.Timeout;
    }

    fn connectAndSend(self: *Run, gpa: std.mem.Allocator, locator: []const u8, net: websocket.Net, hello: [17]u8, data: []const u8) anyerror!void {
        defer self.done.set(self.io);
        try self.check();
        const ws = try WebSocket.connect(gpa, self.io, locator, "/api/data", subprotocol, net);
        // Abort by dropping the transport on error, not by sending a success close.
        defer ws.deinit();
        try self.transfer(ws, hello, data);
    }

    fn transfer(self: *Run, ws: *WebSocket, hello: [17]u8, data: []const u8) !void {
        ws.max_message_len = 32;
        try self.check();
        try ws.sendBinary(&hello);
        const reply = (try ws.recv()) orelse return error.UploadNotConfirmed;
        if (reply.opcode != .binary) return error.BadUploadHandshake;
        switch (protocol.parseDataHandshake(reply.data)) {
            // The fs block's WELCOME is the 32 bytes of every data stream; what follows
            // the resume window is its own and not read here.
            .welcome => {},
            .reject => return if (reply.data.len == 2) error.TicketRejected else error.BadUploadHandshake,
            .invalid => return error.BadUploadHandshake,
        }

        var rest = data;
        var n: usize = 0;
        while (rest.len != 0) {
            try self.check();
            const len = @min(rest.len, chunk_size);
            try ws.sendBinary(rest[0..len]);
            rest = rest[len..];
            n += len;
            self.guard.sent(self.guard.ctx, n);
        }
        try self.check();
        try ws.sendBinary(""); // EOF: the server puts every entry in place now.
        // Measured: one empty binary frame, then the close. A frame with bytes, any second
        // frame, a close of another code, or no close at all confirms nothing.
        const done = (try ws.recv()) orelse return error.UploadNotConfirmed;
        if (done.opcode != .binary or done.data.len != 0) return error.UnexpectedUploadReply;
        if (try ws.recv() != null) return error.UnexpectedUploadReply;
        if (ws.close_code == 1005) return error.UploadNotConfirmed; // RFC 6455: peer supplied no status.
        if (ws.close_code != 1000) return error.UploadRefused;
        try self.check();
    }
};

// --- tests -----------------------------------------------------------------------------

const testing = std.testing;

/// A USTAR header of one entry, the way Python's tarfile writes one.
fn tarHeader(out: *[block_bytes]u8, name: []const u8, kind: u8, size: usize) !void {
    @memset(out, 0);
    @memcpy(out[0..name.len], name);
    _ = try std.fmt.bufPrint(out[100..108], "{o:0>7}\x00", .{@as(u32, if (kind == '5') 0o700 else 0o644)});
    _ = try std.fmt.bufPrint(out[108..116], "{o:0>7}\x00", .{@as(u32, 1000)});
    _ = try std.fmt.bufPrint(out[116..124], "{o:0>7}\x00", .{@as(u32, 1000)});
    _ = try std.fmt.bufPrint(out[124..136], "{o:0>11}\x00", .{size});
    @memset(out[136..148], '0');
    out[147] = 0;
    out[156] = kind;
    @memcpy(out[257..265], "ustar\x0000");
    var sum: usize = 0;
    for (out, 0..) |byte, i| sum += if (i >= 148 and i < 156) ' ' else byte;
    _ = try std.fmt.bufPrint(out[148..155], "{o:0>6}", .{sum});
    out[155] = 0;
}

const EntrySpec = struct { name: []const u8, data: []const u8 = "", kind: u8 = '0' };

/// An archive of `specs`, each entry padded and the two end blocks after.
fn tar(gpa: Allocator, specs: []const EntrySpec) ![]u8 {
    var out: std.ArrayList(u8) = .empty;
    errdefer out.deinit(gpa);
    for (specs) |spec| {
        const at = out.items.len;
        try out.appendNTimes(gpa, 0, block_bytes);
        try tarHeader(out.items[at..][0..block_bytes], spec.name, spec.kind, spec.data.len);
        if (spec.data.len != 0) {
            try out.appendSlice(gpa, spec.data);
            try out.appendNTimes(gpa, 0, (block_bytes - spec.data.len % block_bytes) % block_bytes);
        }
    }
    try out.appendNTimes(gpa, 0, 2 * block_bytes);
    return out.toOwnedSlice(gpa);
}

test "archive check: one file and one folder pass, with their header count and content size" {
    const gpa = testing.allocator;
    const file = try tar(gpa, &.{.{ .name = "photo.jpg", .data = "jpeg bytes" }});
    defer gpa.free(file);
    try checkArchive(file, "photo.jpg", 1, 10);
    const folder = try tar(gpa, &.{
        .{ .name = "docs/", .kind = '5' },
        .{ .name = "docs/a.txt", .data = "A" },
        .{ .name = "docs/sub/", .kind = '5' },
        .{ .name = "docs/sub/b.txt", .data = "BB" },
    });
    defer gpa.free(folder);
    try checkArchive(folder, "docs", 4, 3);
    // A zero-byte file is an item too.
    const empty = try tar(gpa, &.{.{ .name = "empty", .data = "" }});
    defer gpa.free(empty);
    try checkArchive(empty, "empty", 1, 0);
}

test "archive check: a count or size that does not match the headers sends nothing" {
    const gpa = testing.allocator;
    const file = try tar(gpa, &.{.{ .name = "photo.jpg", .data = "jpeg bytes" }});
    defer gpa.free(file);
    try testing.expectError(error.CountMismatch, checkArchive(file, "photo.jpg", 2, 10));
    try testing.expectError(error.SizeMismatch, checkArchive(file, "photo.jpg", 1, 11));
    try testing.expectError(error.SizeMismatch, checkArchive(file, "photo.jpg", 1, 0));
}

test "archive check: links, devices, special entries and extension headers are refused" {
    const gpa = testing.allocator;
    for ([_]u8{ '1', '2', '3', '4', '6', '7', 'L', 'K', 'x', 'g', 'S' }) |kind| {
        const archive = try tar(gpa, &.{ .{ .name = "item", .kind = kind }, .{ .name = "item.txt", .data = "x" } });
        defer gpa.free(archive);
        try testing.expectError(error.Unsupported, checkArchive(archive, "item", 2, 1));
    }
    // A typeflag no tar defines.
    const odd = try tar(gpa, &.{.{ .name = "item", .kind = 'Z', .data = "" }});
    defer gpa.free(odd);
    try testing.expectError(error.BadArchive, checkArchive(odd, "item", 1, 0));
}

test "archive check: nothing leads out of the stage, and the item is one" {
    const gpa = testing.allocator;
    const cases = [_]struct { specs: []const EntrySpec, name: []const u8, entries: usize, size: usize, err: anyerror }{
        .{ .specs = &.{.{ .name = "../evil", .data = "x" }}, .name = "../evil", .entries = 1, .size = 1, .err = error.BadFileName },
        .{ .specs = &.{.{ .name = "/etc/evil", .data = "x" }}, .name = "/etc/evil", .entries = 1, .size = 1, .err = error.BadFileName },
        .{ .specs = &.{ .{ .name = "docs/", .kind = '5' }, .{ .name = "docs/../../evil", .data = "x" } }, .name = "docs", .entries = 2, .size = 1, .err = error.BadArchive },
        .{ .specs = &.{ .{ .name = "docs/", .kind = '5' }, .{ .name = "docs//evil", .data = "x" } }, .name = "docs", .entries = 2, .size = 1, .err = error.BadArchive },
        .{ .specs = &.{ .{ .name = "docs/", .kind = '5' }, .{ .name = "docs/./evil", .data = "x" } }, .name = "docs", .entries = 2, .size = 1, .err = error.BadArchive },
        .{ .specs = &.{ .{ .name = "docs/", .kind = '5' }, .{ .name = "other/evil", .data = "x" } }, .name = "docs", .entries = 2, .size = 1, .err = error.NotOneItem },
        .{ .specs = &.{ .{ .name = "docs/", .kind = '5' }, .{ .name = "docsx/evil", .data = "x" } }, .name = "docs", .entries = 2, .size = 1, .err = error.NotOneItem },
        .{ .specs = &.{ .{ .name = "docs/", .kind = '5' }, .{ .name = "docs/", .kind = '5' } }, .name = "docs", .entries = 2, .size = 0, .err = error.NotOneItem },
        .{ .specs = &.{ .{ .name = "docs/", .kind = '5' }, .{ .name = "docs/a", .data = "a" }, .{ .name = "docs/a", .data = "b" } }, .name = "docs", .entries = 3, .size = 2, .err = error.BadArchive },
        // A file is one entry: nothing follows it.
        .{ .specs = &.{ .{ .name = "a.txt", .data = "x" }, .{ .name = "b.txt", .data = "y" } }, .name = "a.txt", .entries = 2, .size = 2, .err = error.NotOneItem },
        .{ .specs = &.{ .{ .name = "a.txt", .data = "x" }, .{ .name = "a.txt/b", .data = "y" } }, .name = "a.txt", .entries = 2, .size = 2, .err = error.NotOneItem },
        // The first entry is the item, by the name the upload will publish under.
        .{ .specs = &.{.{ .name = "other.txt", .data = "x" }}, .name = "a.txt", .entries = 1, .size = 1, .err = error.NotOneItem },
        // A name with a control character.
        .{ .specs = &.{.{ .name = "a\nb", .data = "x" }}, .name = "a\nb", .entries = 1, .size = 1, .err = error.BadFileName },
        .{ .specs = &.{ .{ .name = "docs/", .kind = '5' }, .{ .name = "docs/a\tb", .data = "x" } }, .name = "docs", .entries = 2, .size = 1, .err = error.BadArchive },
    };
    for (cases) |case| {
        const archive = try tar(gpa, case.specs);
        defer gpa.free(archive);
        try testing.expectError(case.err, checkArchive(archive, case.name, case.entries, case.size));
    }
}

test "archive check: a damaged checksum, another format, a missing end or trailing bytes are refused" {
    const gpa = testing.allocator;
    const good = try tar(gpa, &.{.{ .name = "photo.jpg", .data = "jpeg bytes" }});
    defer gpa.free(good);
    // A byte of the name changed: the checksum no longer holds.
    const damaged = try gpa.dupe(u8, good);
    defer gpa.free(damaged);
    damaged[0] = 'P';
    try testing.expectError(error.BadChecksum, checkArchive(damaged, "photo.jpg", 1, 10));
    // GNU magic.
    const gnu = try gpa.dupe(u8, good);
    defer gpa.free(gnu);
    @memcpy(gnu[257..265], "ustar  \x00");
    var sum: usize = 0;
    for (gnu[0..block_bytes], 0..) |byte, i| sum += if (i >= 148 and i < 156) ' ' else byte;
    _ = try std.fmt.bufPrint(gnu[148..155], "{o:0>6}", .{sum});
    try testing.expectError(error.NotUstar, checkArchive(gnu, "photo.jpg", 1, 10));
    // One end block only.
    try testing.expectError(error.BadArchive, checkArchive(good[0 .. good.len - block_bytes], "photo.jpg", 1, 10));
    // Bytes after the end blocks.
    const trailing = try gpa.alloc(u8, good.len + block_bytes);
    defer gpa.free(trailing);
    @memcpy(trailing[0..good.len], good);
    @memset(trailing[good.len..], 0);
    trailing[good.len] = 1;
    try testing.expectError(error.BadArchive, checkArchive(trailing, "photo.jpg", 1, 10));
    // Zero padding after the end blocks is how a tar is padded to its record.
    @memset(trailing[good.len..], 0);
    try checkArchive(trailing, "photo.jpg", 1, 10);
    // Cut short: a length that is no multiple of the block, and a header without its content.
    try testing.expectError(error.BadArchive, checkArchive(good[0 .. good.len - 1], "photo.jpg", 1, 10));
    try testing.expectError(error.BadArchive, checkArchive(good[0 .. 2 * block_bytes], "photo.jpg", 1, 10));
    try testing.expectError(error.BadArchive, checkArchive("", "photo.jpg", 0, 0));
}

test "archive check: 256 entries and exactly 8 MiB pass, one more of either is refused" {
    const gpa = testing.allocator;
    // One folder and 255 files under it: 256 headers.
    const many = max_entries - 1;
    var specs: [max_entries]EntrySpec = undefined;
    var names: [many][32]u8 = undefined;
    specs[0] = .{ .name = "many/", .kind = '5' };
    for (specs[1..], 0..) |*spec, i| spec.* = .{ .name = try std.fmt.bufPrint(&names[i], "many/f{d}", .{i}) };
    const full = try tar(gpa, &specs);
    defer gpa.free(full);
    try checkArchive(full, "many", max_entries, 0);
    // One header more.
    var more: [max_entries + 1]EntrySpec = undefined;
    var more_names: [max_entries][32]u8 = undefined;
    more[0] = specs[0];
    for (more[1..], 0..) |*spec, i| spec.* = .{ .name = try std.fmt.bufPrint(&more_names[i], "many/g{d}", .{i}) };
    const too_many = try tar(gpa, &more);
    defer gpa.free(too_many);
    try testing.expectError(error.TooManyEntries, checkArchive(too_many, "many", more.len, 0));
    // An archive over 8 MiB does not fit, whatever its headers say.
    const big = try gpa.alloc(u8, max_bytes + block_bytes);
    defer gpa.free(big);
    try testing.expectError(error.FileTooLarge, checkArchive(big, "big", 1, 0));
    // One of exactly 8 MiB: a header, its content and the two end blocks.
    const content_len = max_bytes - 3 * block_bytes;
    const content = try gpa.alloc(u8, content_len);
    defer gpa.free(content);
    const limit_specs = [_]EntrySpec{.{ .name = "big", .data = content }};
    const limit = try tar(gpa, &limit_specs);
    defer gpa.free(limit);
    try testing.expectEqual(max_bytes, limit.len);
    try checkArchive(limit, "big", 1, content_len);
}

fn b64(gpa: Allocator, text: []const u8) ![]u8 {
    const enc = std.base64.standard.Encoder;
    const out = try gpa.alloc(u8, enc.calcSize(text.len));
    _ = enc.encode(out, text);
    return out;
}

test "helper reply: ok with and without a path, and a refusal with its code" {
    var arena_state = std.heap.ArenaAllocator.init(testing.allocator);
    defer arena_state.deinit();
    const arena = arena_state.allocator();
    const gpa = testing.allocator;
    const line = try b64(gpa, "{\"path\": \"/home/me/proj/photo.jpg\", \"status\": \"ok\"}");
    defer gpa.free(line);
    const content = try std.fmt.allocPrint(gpa, "VELO1:{s}\n", .{line});
    defer gpa.free(content);
    try testing.expectEqualStrings("/home/me/proj/photo.jpg", (parseReply(content, arena)).ok.?);
    // Wrapped by an 80-column terminal and unwrapped only in part: the line is found whole.
    const made = try std.fmt.allocPrint(gpa, "noise\n  VELO1:{s}\r\n", .{line});
    defer gpa.free(made);
    try testing.expectEqualStrings("/home/me/proj/photo.jpg", (parseReply(made, arena)).ok.?);
    const plain = try b64(gpa, "{\"status\": \"ok\"}");
    defer gpa.free(plain);
    const ok_line = try std.fmt.allocPrint(gpa, "VELO1:{s}\n", .{plain});
    defer gpa.free(ok_line);
    try testing.expectEqual(@as(?[]const u8, null), (parseReply(ok_line, arena)).ok);
    const refused = try b64(gpa, "{\"code\": \"FileExists\", \"status\": \"error\"}");
    defer gpa.free(refused);
    const refused_line = try std.fmt.allocPrint(gpa, "VELO1:{s}\n", .{refused});
    defer gpa.free(refused_line);
    try testing.expectEqualStrings("FileExists", (parseReply(refused_line, arena)).refused);
}

test "helper reply: a malformed ack is invalid, never ok" {
    var arena_state = std.heap.ArenaAllocator.init(testing.allocator);
    defer arena_state.deinit();
    const arena = arena_state.allocator();
    const gpa = testing.allocator;
    const cases = [_][]const u8{
        "", // no line
        "Traceback (most recent call last):\n", // the helper died before its answer
        "VELO1:", // nothing after the mark
        "VELO1:not base64!\n",
        "VELO1:AAAA\n", // not JSON
        "VELO1:W10=\n", // a JSON array
    };
    for (cases) |case| try testing.expect(parseReply(case, arena) == .invalid);
    const shapes = [_][]const u8{
        "{}",
        "{\"status\":\"maybe\"}",
        "{\"status\":\"error\"}",
        "{\"status\":\"error\",\"code\":7}",
        "{\"status\":\"ok\",\"code\":\"FileExists\"}",
        "{\"status\":\"ok\",\"path\":null}",
        "{\"status\":\"ok\",\"path\":\"\"}",
        "{\"status\":\"ok\",\"path\":\"relative\"}",
    };
    for (shapes) |shape| {
        const line = try b64(gpa, shape);
        defer gpa.free(line);
        const content = try std.fmt.allocPrint(gpa, "VELO1:{s}\n", .{line});
        defer gpa.free(content);
        try testing.expect(parseReply(content, arena) == .invalid);
    }
    // Two answers: neither is taken.
    const line = try b64(gpa, "{\"status\":\"ok\"}");
    defer gpa.free(line);
    const twice = try std.fmt.allocPrint(gpa, "VELO1:{s}\nVELO1:{s}\n", .{ line, line });
    defer gpa.free(twice);
    try testing.expect(parseReply(twice, arena) == .invalid);
}

test "target: a known shell in front with its directory, and nothing else" {
    var arena_state = std.heap.ArenaAllocator.init(testing.allocator);
    defer arena_state.deinit();
    const arena = arena_state.allocator();
    const P = struct {
        fn read(a: Allocator, text: []const u8) ?Target {
            const value = json.parseFromSliceLeaky(json.Value, a, text, .{}) catch unreachable;
            return target(value);
        }
    };
    const shell = "{\"last_exit\":null,\"child\":{\"pid\":7,\"name\":\"bash\",\"path\":\"/usr/bin/bash\",\"cwd\":\"/home/me/proj\"},\"foreground\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/home/me/proj\"},\"home\":\"/home/me\"}";
    const got = P.read(arena, shell).?;
    try testing.expectEqual(@as(i64, 7), got.pid);
    try testing.expectEqualStrings("/home/me/proj", got.cwd);
    for ([_][]const u8{ "zsh", "fish", "sh", "dash", "ash", "ksh", "nu" }) |shell_name| {
        var buf: [256]u8 = undefined;
        const text = try std.fmt.bufPrint(&buf, "{{\"child\":{{\"pid\":7,\"name\":\"{s}\",\"cwd\":\"/x\"}},\"foreground\":{{\"pid\":7,\"name\":\"{s}\",\"cwd\":\"/x\"}}}}", .{ shell_name, shell_name });
        try testing.expect(P.read(arena, text) != null);
    }
    // No foreground at all, or a null one: nothing vouches that the shell is at its prompt.
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/x\"},\"foreground\":null}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/x\"}}"));
    // A program in front: ssh, an editor, a subshell: another pid, or another directory.
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/home/me/proj\"},\"foreground\":{\"pid\":9,\"name\":\"ssh\",\"cwd\":\"/home/me/proj\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/home/me/proj\"},\"foreground\":{\"pid\":9,\"name\":\"vim\",\"cwd\":\"/elsewhere\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/home/me/proj\"},\"foreground\":{\"pid\":9,\"name\":\"bash\",\"cwd\":\"/home/me/proj\"}}"));
    // The same pid with another name or directory is not the shell either.
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/x\"},\"foreground\":{\"pid\":7,\"name\":\"sh\",\"cwd\":\"/x\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/x\"},\"foreground\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/x/\"}}"));
    // A terminal started with a command is no prompt, in front of itself or not: ssh, an editor, python.
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"ssh\",\"cwd\":\"/x\"},\"foreground\":{\"pid\":7,\"name\":\"ssh\",\"cwd\":\"/x\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"vim\",\"cwd\":\"/x\"},\"foreground\":{\"pid\":7,\"name\":\"vim\",\"cwd\":\"/x\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"python3\",\"cwd\":\"/x\"},\"foreground\":{\"pid\":7,\"name\":\"python3\",\"cwd\":\"/x\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"\",\"cwd\":\"/x\"},\"foreground\":{\"pid\":7,\"name\":\"\",\"cwd\":\"/x\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"cwd\":\"/x\"},\"foreground\":{\"pid\":7,\"cwd\":\"/x\"}}"));
    // The shell exited, or the answer names none, or the directory is not plain.
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"last_exit\":{\"exit_code\":0},\"child\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/x\"},\"foreground\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/x\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":null}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"bash\"},\"foreground\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/x\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"~/proj\"},\"foreground\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"~/proj\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/x\\ny\"},\"foreground\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/x\\ny\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"child\":{\"pid\":0,\"name\":\"bash\",\"cwd\":\"/x\"},\"foreground\":{\"pid\":0,\"name\":\"bash\",\"cwd\":\"/x\"}}"));
    try testing.expectEqual(@as(?Target, null), P.read(arena, "{\"foreground\":{\"pid\":7,\"name\":\"bash\",\"cwd\":\"/x\"}}"));
    try testing.expectEqual(@as(?Target, null), target(null));
    try testing.expectEqual(@as(?Target, null), target(.null));
}

test "published path and reserved names: root takes one slash, and the marker's name is no item" {
    var buffer: [64]u8 = undefined;
    try testing.expectEqualStrings("/home/me/proj/photo.jpg", try publishedPath(&buffer, "/home/me/proj", "photo.jpg"));
    try testing.expectEqualStrings("/photo.jpg", try publishedPath(&buffer, "/", "photo.jpg"));
    try testing.expectError(error.NoSpaceLeft, publishedPath(buffer[0..8], "/home/me/proj", "photo.jpg"));
    try testing.expect(reservedName(marker_name));
    try testing.expect(reservedName(".velo-upload-0123456789abcdef0123456789abcdef"));
    try testing.expect(!reservedName(".velo"));
    try testing.expect(!reservedName("photo.jpg"));
    const gpa = testing.allocator;
    const reserved_archive = try tar(gpa, &.{.{ .name = marker_name, .data = "x" }});
    defer gpa.free(reserved_archive);
    try testing.expectError(error.BadFileName, checkArchive(reserved_archive, marker_name, 1, 1));
}

test "shell quote: single quotes, a quote in the path, and nothing that can act" {
    const gpa = testing.allocator;
    const cases = [_]struct { path: []const u8, want: []const u8 }{
        .{ .path = "/home/me/proj/photo.jpg", .want = "'/home/me/proj/photo.jpg' " },
        .{ .path = "/tmp/it's \"q\" $x/y `z`", .want = "'/tmp/it'\\''s \"q\" $x/y `z`' " },
        .{ .path = "/tmp/한국어 파일.jpg", .want = "'/tmp/한국어 파일.jpg' " },
    };
    for (cases) |case| {
        const got = try shellQuote(gpa, case.path, "bash");
        defer gpa.free(got);
        try testing.expectEqualStrings(case.want, got);
    }
    for ([_][]const u8{ "", "relative/x", "/x\ny", "/x\ry", "/x\x1b[31m", "/x\x7f", "/x\u{009b}", "/x/\xff" }) |bad| {
        try testing.expectError(error.BadPath, shellQuote(gpa, bad, "bash"));
    }
    const fish = try shellQuote(gpa, "/tmp/fish's\\name", "fish");
    defer gpa.free(fish);
    try testing.expectEqualStrings("'/tmp/fish\\'s\\\\name' ", fish);
    try testing.expectError(error.Unsupported, shellQuote(gpa, "/tmp/a", "nu"));
}

test "begun: the ticket and exactly the stage asked for, or nothing" {
    var arena_state = std.heap.ArenaAllocator.init(testing.allocator);
    defer arena_state.deinit();
    const arena = arena_state.allocator();
    const P = struct {
        fn read(a: Allocator, text: []const u8, stage: []const u8) ?Begun {
            const value = json.parseFromSliceLeaky(json.Value, a, text, .{}) catch unreachable;
            return begun(value, stage);
        }
    };
    const stage = "/home/me/proj/.velo-upload-0123456789abcdef0123456789abcdef";
    const good = P.read(arena, "{\"ticket\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"expires_in_ms\":60000,\"path\":\"" ++ "/home/me/proj/.velo-upload-0123456789abcdef0123456789abcdef" ++ "\"}", stage ++ "/").?;
    try testing.expectEqualStrings("AAAAAAAAAAAAAAAAAAAAAA", good.ticket);
    try testing.expectEqualStrings(stage, good.path);
    // Malformed acks: no ticket, a dead ticket, no path, or the server's path is not the stage.
    for ([_][]const u8{
        "{\"expires_in_ms\":60000,\"path\":\"/home/me/proj/.velo-upload-0123456789abcdef0123456789abcdef\"}",
        "{\"ticket\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"expires_in_ms\":0,\"path\":\"/home/me/proj/.velo-upload-0123456789abcdef0123456789abcdef\"}",
        "{\"ticket\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"expires_in_ms\":60000}",
        "{\"ticket\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"expires_in_ms\":60000,\"path\":\"/home/me/proj\"}",
        "{\"ticket\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"expires_in_ms\":60000,\"path\":\"/home/me/proj/\"}",
        "{\"ticket\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"expires_in_ms\":60000,\"path\":\"/elsewhere/.velo-upload-0123456789abcdef0123456789abcdef\"}",
        "{\"ticket\":\"\",\"expires_in_ms\":60000,\"path\":\"/home/me/proj/.velo-upload-0123456789abcdef0123456789abcdef\"}",
    }) |text| try testing.expectEqual(@as(?Begun, null), P.read(arena, text, stage ++ "/"));
    try testing.expectEqual(@as(?Begun, null), begun(null, stage));
}

test "stage name and marker: the shape the helper insists on" {
    const name = stageName(@splat(0xab));
    try testing.expectEqualStrings(".velo-upload-abababababababababababababababab", &name);
    try testing.expectEqual(hex_len, marker(@splat(0)).len);
    try testing.expectEqualStrings("00000000000000000000000000000000", &marker(@splat(0)));
    var buffer: [command_len][]const u8 = undefined;
    const command_ = command(&buffer, .publish, "/x", &name, &marker(@splat(1)), "a.txt");
    try testing.expectEqual(@as(usize, 10), command_.len);
    try testing.expectEqualStrings(helper_program, command_[0]);
    try testing.expectEqualStrings("-I", command_[1]);
    try testing.expectEqualStrings("-S", command_[2]);
    try testing.expectEqualStrings("-c", command_[3]);
    try testing.expectEqualStrings(helper_script, command_[4]);
    try testing.expectEqualStrings("publish", command_[5]);
    try testing.expectEqualStrings("/x", command_[6]);
    try testing.expectEqualStrings(&name, command_[7]);
    try testing.expectEqualStrings("01010101010101010101010101010101", command_[8]);
    try testing.expectEqualStrings("a.txt", command_[9]);
    try testing.expectEqual(@as(usize, 9), command(&buffer, .mkdir, "/x", &name, &marker(@splat(1)), null).len);
    // Every argument is its own: a cwd with spaces and quotes reaches the helper unchanged.
    const odd = command(&buffer, .clean, "/it's \"x\"/y", &name, &marker(@splat(1)), null);
    try testing.expectEqualStrings("/it's \"x\"/y", odd[6]);
    // The helper's own words for its operations.
    try testing.expectEqualStrings("mkdir", Op.mkdir.word());
    try testing.expectEqualStrings("publish", Op.publish.word());
    try testing.expectEqualStrings("clean", Op.clean.word());
}

// The stream, as `Upload`'s tests drive it: the fake's frames are read from a fixed reader.

const Fixtures = struct {
    const zero8 = "\x00\x00\x00\x00\x00\x00\x00\x00";
    const welcome = "\x82\x20\x81" ++ zero8 ++ zero8 ++ "\x00\x00\x00" ++ "\x60\xea\x00\x00" ++ "\x01\x00\x00\x00\x00\x00\x00\x00";
    const empty = "\x82\x00";
    const close_ok = "\x88\x02\x03\xe8";
    const close_refused = "\x88\x02\x0f\xa6";
    const hello = "\x01\x00\x01\x02\x03\x04\x05\x06\x07\x08\x09\x0a\x0b\x0c\x0d\x0e\x0f";

    var sent_total: usize = 0;

    fn active(_: *anyopaque) bool {
        return true;
    }

    fn sent(_: *anyopaque, n: usize) void {
        sent_total = n;
    }

    fn exchange(input: []const u8, data: []const u8, writer: *std.Io.Writer, guard: Guard) !void {
        var reader: std.Io.Reader = .fixed(input);
        const ws = try WebSocket.initStreams(testing.allocator, testing.io, &reader, writer);
        defer ws.deinit();
        var run = Run.init(testing.io, guard);
        try run.transfer(ws, hello.*, data);
    }

    fn frame(bytes: *[]u8, opcode: u4) ![]const u8 {
        const h = websocket.decodeHeader(bytes.*) orelse return error.MissingFrame;
        try testing.expect(h.fin and h.masked);
        try testing.expectEqual(opcode, h.opcode);
        const body = bytes.*[h.header_len..];
        try testing.expect(h.len <= body.len);
        const payload = body[0..@intCast(h.len)];
        for (payload, 0..) |*b, i| b.* ^= h.mask[i % 4];
        bytes.* = body[payload.len..];
        return payload;
    }
};

test "fs upload sends the tar in binary chunks, one empty EOF, and takes the empty frame and close 1000" {
    const guard: Guard = .{ .ctx = undefined, .active = Fixtures.active, .sent = Fixtures.sent };
    const data = try testing.allocator.alloc(u8, 65539);
    defer testing.allocator.free(data);
    for (data, 0..) |*b, i| b.* = @truncate(i);
    const sent_bytes = try testing.allocator.alloc(u8, data.len + 256);
    defer testing.allocator.free(sent_bytes);
    Fixtures.sent_total = 0;
    {
        var writer: std.Io.Writer = .fixed(sent_bytes);
        try Fixtures.exchange(Fixtures.welcome ++ Fixtures.empty ++ Fixtures.close_ok, data, &writer, guard);
        var bytes = writer.buffered();
        try testing.expectEqualSlices(u8, Fixtures.hello, try Fixtures.frame(&bytes, 2));
        var used: usize = 0;
        while (true) {
            const chunk = try Fixtures.frame(&bytes, 2);
            if (chunk.len == 0) break;
            try testing.expect(chunk.len <= 65536 and chunk.len <= data.len - used);
            try testing.expectEqualSlices(u8, data[used..][0..chunk.len], chunk);
            used += chunk.len;
        }
        try testing.expectEqual(data.len, used);
        try testing.expectEqualStrings("\x03\xe8", try Fixtures.frame(&bytes, 8));
        try testing.expectEqual(0, bytes.len);
    }
    // Progress counts only archive bytes, not the EOF marker or the close handshake.
    try testing.expectEqual(data.len, Fixtures.sent_total);
}

test "fs upload is confirmed only by the empty frame and the normal close: any other ack sends nothing on" {
    const guard: Guard = .{ .ctx = undefined, .active = Fixtures.active, .sent = Fixtures.sent };
    var sent: [256]u8 = undefined;
    inline for (.{
        .{ Fixtures.welcome ++ Fixtures.close_ok, error.UploadNotConfirmed }, // no empty frame
        .{ Fixtures.welcome ++ Fixtures.empty ++ Fixtures.empty ++ Fixtures.close_ok, error.UnexpectedUploadReply }, // two
        .{ Fixtures.welcome ++ "\x82\x01x" ++ Fixtures.close_ok, error.UnexpectedUploadReply }, // bytes after EOF
        .{ Fixtures.welcome ++ Fixtures.empty ++ Fixtures.close_refused, error.UploadRefused }, // 4006
        .{ Fixtures.welcome ++ Fixtures.empty, error.ConnectionClosed }, // no close at all
        .{ Fixtures.welcome ++ Fixtures.empty ++ "\x88\x00", error.UploadNotConfirmed }, // a close with no code
    }) |case| {
        var writer: std.Io.Writer = .fixed(&sent);
        try testing.expectError(case[1], Fixtures.exchange(case[0], "tar bytes", &writer, guard));
    }
}

test "fs upload: a refused or malformed welcome writes no tar bytes" {
    const guard: Guard = .{ .ctx = undefined, .active = Fixtures.active, .sent = Fixtures.sent };
    for ([_]struct { []const u8, anyerror }{
        .{ "\x82\x02\x82\x01", error.TicketRejected },
        .{ "\x82\x01\x81", error.BadUploadHandshake },
        .{ "\x81\x01x", error.BadUploadHandshake },
        .{ Fixtures.welcome[0..26] ++ Fixtures.zero8, error.BadUploadHandshake },
    }) |case| {
        var sent: [64]u8 = undefined;
        var writer: std.Io.Writer = .fixed(&sent);
        try testing.expectError(case[1], Fixtures.exchange(case[0], "tar bytes", &writer, guard));
        var bytes = writer.buffered();
        try testing.expectEqualSlices(u8, Fixtures.hello, try Fixtures.frame(&bytes, 2));
        try testing.expectEqual(0, bytes.len);
    }
}

const Retarget = struct {
    fn beforeData(ctx: *anyopaque) bool {
        const writer: *std.Io.Writer = @ptrCast(@alignCast(ctx));
        return writer.buffered().len <= 6 + 17; // Only the masked HELLO has gone out.
    }
};

test "fs upload: a cancel after data prevents the committing EOF" {
    var sent: [128]u8 = undefined;
    var writer: std.Io.Writer = .fixed(&sent);
    try testing.expectError(error.Canceled, Fixtures.exchange(Fixtures.welcome, "x", &writer, .{ .ctx = &writer, .active = Retarget.beforeData, .sent = Fixtures.sent }));
    var bytes = writer.buffered();
    _ = try Fixtures.frame(&bytes, 2);
    try testing.expectEqualStrings("x", try Fixtures.frame(&bytes, 2));
    try testing.expectEqual(0, bytes.len);
}

test "fs upload: an expired deadline prevents any HELLO or archive bytes" {
    var ctx: u8 = 0;
    var run = Run.init(testing.io, .{ .ctx = &ctx, .active = Fixtures.active, .sent = Fixtures.sent });
    run.deadline = std.Io.Clock.awake.now(testing.io);
    var reader: std.Io.Reader = .fixed("");
    var sent: [64]u8 = undefined;
    var writer: std.Io.Writer = .fixed(&sent);
    const ws = try WebSocket.initStreams(testing.allocator, testing.io, &reader, &writer);
    defer ws.deinit();
    try testing.expectError(error.Timeout, run.transfer(ws, Fixtures.hello.*, "archive"));
    try testing.expectEqual(0, writer.buffered().len);
}
