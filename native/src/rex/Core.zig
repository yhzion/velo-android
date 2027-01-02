//! The Rex client core: one control connection, the session/window/block model, one
//! terminal pane and data stream per terminal block, and the user intents.
//! See docs/native-core.md (section `rex/Core.zig + rex/DataStream.zig`).
//!
//! Threads: one control thread for the lifetime of the core (connect, hello, bootstrap,
//! receive loop, reconnect), one writer thread per control connection (so that calls
//! from the UI thread never block on the socket), one thread per data stream.
//! `lock` guards every field below it. Host callbacks run outside `lock`, serialized
//! by `host_lock`, and must not call back into the core.
const std = @import("std");
const builtin = @import("builtin");
const pane = @import("pane");
const ws_mod = @import("../net/WebSocket.zig");
const endpoint_mod = @import("../net/Endpoint.zig");
const reach = @import("../net/Reach.zig");
const model = @import("model.zig");
const tab_meta = @import("TabMetadata.zig");
const protocol = @import("protocol.zig");
const block_keys = @import("BlockKeys.zig");
const block_actions = @import("BlockActions.zig");
const tokens_mod = @import("Tokens.zig");
const ds = @import("DataStream.zig");
const size_rules = @import("SizeRules.zig");
const theme_rules = @import("ThemeRules.zig");
const balance = @import("Balance.zig");
const float_move = @import("FloatMove.zig");
const float_resize = @import("FloatResize.zig");
const upload = @import("Upload.zig");
const shell_upload = @import("ShellUpload.zig");
const download = @import("Download.zig");
const tunnel = @import("Tunnel.zig");
const blocks_mod = @import("Blocks.zig");
const url_open = @import("UrlOpen.zig");
const HeldInput = @import("HeldInput.zig");
const client_actions = @import("Actions.zig");
const script_prompt = @import("Prompt.zig");
const row_menu = @import("RowMenu.zig");
const log = std.log.scoped(.forward);
const action_log = std.log.scoped(.action);

const json = std.json;
const Allocator = std.mem.Allocator;
const WebSocket = ws_mod.WebSocket;
pub const Net = ws_mod.Net;
pub const SshProblem = ws_mod.SshProblem;

pub const DataStream = ds.DataStream;
pub const backoffMs = ds.backoffMs;

/// Sent in the hello; the app's versionName.
const client_version = "2.0.0";
/// Terminal font size in sp until the `fontSize` setting arrives.
const default_font_sp: f32 = 13;
/// Largest `com.superlogical.terminal.write` payload sent in one request.
const max_write_bytes = 64 * 1024;
/// How long a data stream waits for its `data.connect` ticket.
const ticket_wait_ms = 10_000;
/// A dead link gives no read error for minutes, and the server's pings are answered
/// inside the WebSocket. After this much silence the core asks for the session list;
/// with no message at all by `link_dead_ms` it drops the connection and reconnects.
const link_probe_ms = 30_000;
pub const link_dead_ms = 50_000;
/// A create whose answer the link took with it is sent once more only this long after its
/// first attempt (#796). The server forgets a key in time (the previews answered with the
/// first session 540 s after it and made another 600 s after it), and a resend it no longer
/// knows makes a second one. A usual reconnect ends well inside: a quiet link is dropped at
/// `link_dead_ms`, and the reconnect waits at most 15 s. The time is the boot clock's, so
/// the time a phone sleeps counts.
pub const create_again_ms = 120_000;
/// A `session.view` of the selected session not answered in time is lost (#600): the
/// time of a request the core awaits (`Awaited`).
pub const view_lost_ms = Awaited.lost_ms;
pub const view_after_ms = Awaited.after_ms;

/// A request whose answer the core waits for, timed by its id (`Core.awaited`), and given up
/// by its rule when that answer is lost on a link that lives (#600, `Core.giveUp`). The
/// writer alone gives it up (`Core.watchLink`).
pub const Awaited = struct {
    /// Not answered this long after it went out, the request is lost once the server is
    /// known to have read it. An answer takes well under a second. Shorter than a
    /// home-screen shortcut's wait (`Shortcut.late_ms`, 20 s), with `after_ms` and the
    /// list's way there and back, so that the Try Again it then offers asks again.
    pub const lost_ms = 15_000;
    /// The server read a request once it answered one sent after it on the same link: a
    /// link keeps the order of what it carries, however long it stalled. The request's own
    /// answer may still be a moment behind, since the server answers requests side by side;
    /// past this, counted from when that later answer came, it is lost. A link that stalls
    /// again for longer between the two answers has the request given up early, as a failed
    /// one: asking again is the user's.
    pub const after_ms = 2_000;

    /// Its request id.
    id: u64 = 0,
    /// When it was sent (`ds.nowMs`), for `lost_ms`.
    sent_ms: i64 = 0,
    /// When an answer to a request sent after it first came: the server read it. Null
    /// before (`after_ms`).
    passed_ms: ?i64 = null,
    /// A `session.list` went after it at its time, to learn whether the server read it.
    probed: bool = false,

    /// The answer to request `answered` came at `now`. Whether it tells, past the request's
    /// time, that the server read it: the writer then times the rest.
    fn heard(self: *Awaited, answered: u64, now: i64) bool {
        if (self.passed_ms != null or answered <= self.id) return false;
        self.passed_ms = now;
        return now - self.sent_ms >= lost_ms;
    }

    /// Whether its answer is lost at `now`: `lost_ms` went by since it was sent, and
    /// `after_ms` since the server answered one sent after it.
    fn lost(self: Awaited, now: i64) bool {
        if (now - self.sent_ms < lost_ms) return false;
        const passed = self.passed_ms orelse return false;
        return now - passed >= after_ms;
    }

    /// How long from `now` until the writer looks at it again: its time (`lost_ms`), then
    /// `after_ms` after the server read it. Null past its time until the server is known to
    /// have read it: the answer that tells so wakes the writer (`Core.heard`).
    pub fn lostIn(self: Awaited, now: i64) ?i64 {
        const due = self.sent_ms + lost_ms;
        if (now < due) return due - now;
        const passed = self.passed_ms orelse return null;
        const left = passed + after_ms - now;
        return if (left > 0) left else null;
    }

    /// Whether at `now` it is at its time and the server is not known to have read it, with
    /// no `session.list` after it yet: the list's answer would tell.
    fn unread(self: Awaited, now: i64) bool {
        return !self.probed and self.passed_ms == null and now - self.sent_ms >= lost_ms;
    }
};

/// What the writer does when it has nothing to send (`Core.watchLink`).
pub const Watch = union(enum) {
    /// The link went silent: drop it.
    drop,
    /// A request was queued: send it.
    sent,
    /// Something came of the watch: deliver it.
    deliver,
    /// Wait this long, or until woken.
    wait: i64,
};

const pane_events = @import("PaneEvents.zig");

pub const Host = struct { // implemented by jni.zig (and by probe.zig / tests)
    ctx: *anyopaque,
    /// snapshot is always complete (the CLI prints it); Android consumes patch when present.
    onState: *const fn (ctx: *anyopaque, gen: u64, snapshot: []const u8, patch: ?[]const u8) void,
    onPaneReport: ?*const fn (ctx: *anyopaque, json: []const u8) void = null,
    onPaneWrite: ?*const fn (ctx: *anyopaque, tag: []const u8, result: Core.PaneWriteResult, message: []const u8) void = null,
    /// A session, or a tab of one, that the server made for this phone's `newSession`, or `newWindow`, intent
    /// (#634): its id as the answer named it, and the number `tag` the intent was sent with (null when it had
    /// none). `window` is "" for a session. Told before the state that shows it; a tab made for any other
    /// purpose (a pane moved out to one) is not told.
    onCreated: ?*const fn (ctx: *anyopaque, session: []const u8, window: []const u8, tag: ?i64) void = null,
    /// The answer to the `paneScreen` intent `tag`: the last lines of the pane's text
    /// (`screenTail`), "" when they could not be read.
    onPaneScreen: ?*const fn (ctx: *anyopaque, tag: []const u8, text: []const u8) void = null,
    /// A link a Rex user asked this client to open (`UrlOpen.handoff`). The host opens it or
    /// asks the person, and answers with the intent `urlOpened`. False: the host did not
    /// take it, and the core answers the request itself.
    onUrlOpen: ?*const fn (ctx: *anyopaque, json: []const u8) bool = null,
    /// An action a Rex user asked this client to perform, other than a link (`Actions.handoff`):
    /// to show a session, or to open or close the keyboard (#803). The host performs it and
    /// answers with the intent `actionPerformed`. False: the host did not take it, and the core
    /// answers the request itself.
    onAction: ?*const fn (ctx: *anyopaque, json: []const u8) bool = null,
    /// A question a Rex action asks the person (`Prompt.read`, #657), or `{"call","ended":true}`
    /// when it ended without this phone's answer. The host shows it and answers with the intent
    /// `promptAnswered`. False: the host did not take a question, and the core answers it itself.
    onPrompt: ?*const fn (ctx: *anyopaque, json: []const u8) bool = null,
    /// The token the server at `address` issued for this client (its `welcome`). The host
    /// keeps it for that address: it is sent to that server alone (`Tokens.zig`).
    onReconnectToken: *const fn (ctx: *anyopaque, address: []const u8, token: []const u8) void,
    /// `fix`: a one-line command that fixes the failure, for the user to copy (from the
    /// SSH pool); "" when there is none.
    /// `hop`: the login of the jump host the SSH failure was at (#887); "" when it was the target's own.
    onError: *const fn (ctx: *anyopaque, code: []const u8, message: []const u8, fix: []const u8, hop: []const u8) void,
    glyphs: pane.GlyphSource,
};

// ------------------------------------------------------------------ pure helpers

/// Error note for a socket path longer than the system's limit (`sockaddr_un`).
const socket_path_too_long = "The socket path is too long for this phone: it must be at most 108 bytes.";

/// Why an ssh connection failed (`SshProblem` codes) when retrying cannot fix it: the
/// user said no to a question, the host's key changed, the host refused the
/// password or the phone's key, the host turned the login away and said why (PAM's
/// account or auth step: after a right password or a key it took, the pool reports the
/// first two as `closed_before_login`, which is retried), the host left an answer without
/// a reply until the login gave up (`answer_stalled`, #786: a second login would send a
/// second push or link), there is no Rex there, the locator is wrong,
/// this build has no SSH, or the host offers only algorithms the pool refuses. Trying
/// again would ask again, pile up refused logins or probe for nothing, so the core stops
/// until Reconnect.
const permanent_failures = [_][]const u8{
    "declined",            "host_key_changed", "password_refused", "key_refused",
    "not_installed",       "malformed",        "no_user",          "ssh_unavailable",
    "no_common_algorithm", "login_refused",    "answer_stalled",
};

pub fn permanentFailure(code: []const u8) bool {
    for (permanent_failures) |permanent| if (std.mem.eql(u8, code, permanent)) return true;
    return false;
}

/// Why the core does not connect to a locator.
pub const Refusal = struct {
    /// Code of the error note: `no_user` for an ssh locator without a user, else `bad_url`.
    code: []const u8,
    /// Why the locator does not parse.
    problem: endpoint_mod.ParseError,
    /// The locator, trimmed.
    locator: []const u8,

    /// Explain why the locator was refused.
    pub fn format(self: Refusal, w: *std.Io.Writer) std.Io.Writer.Error!void {
        try w.writeAll(switch (self.problem) {
            error.Empty => "Enter a server address.",
            error.Whitespace => "Use spaces only in Unix socket paths, not in server URLs.",
            error.Password => "Remove the password from the server address.",
            error.NoHost => "Enter the hostname or IP address of the server.",
            error.NoUser => return w.print("Missing SSH username in {s}. For example: ssh://user@{s}.", .{ self.locator, sshHost(self.locator) }),
            error.NotAbsolute => "Use a full Unix socket path starting with /, for example /tmp/rex.sock.",
            error.Malformed => "Check the format of the server address.",
            error.BadAccount => "Check the account in the server address: use only letters, digits, ., _ and -, and don't start it with -.",
            error.UnsupportedScheme => {
                const scheme = self.locator[0 .. std.mem.find(u8, self.locator, "://") orelse 0];
                try w.writeAll("Velo doesn't support ");
                for (scheme) |ch| try w.writeByte(std.ascii.toLower(ch));
                return w.writeAll(":// server addresses.");
            },
        });
    }
};

/// What the core does with a locator: connect to its endpoint, or refuse it.
pub const Target = union(enum) {
    /// Points into the locator.
    endpoint: endpoint_mod.Endpoint,
    refused: Refusal,
};

/// The core connects to every locator `Endpoint.parse` takes. A password is refused as
/// such even in an ssh locator; an ssh locator without a user is `no_user`, unless its
/// host or port is no good too.
pub fn locate(locator: []const u8) Target {
    const trimmed = std.mem.trim(u8, locator, " \t\r\n");
    const endpoint = endpoint_mod.parse(trimmed) catch |err| {
        // Only an ssh locator lacks a user.
        const problem = if (err == error.NoUser) withoutUser(trimmed) else err;
        const code = if (problem == error.NoUser) "no_user" else "bad_url";
        return .{ .refused = .{ .code = code, .problem = problem, .locator = trimmed } };
    };
    return .{ .endpoint = endpoint };
}

/// Why an ssh locator without a user is refused: `NoUser` when it parses with a user,
/// so that the sentence suggests a locator that works; else what is wrong with its host
/// or port.
fn withoutUser(locator: []const u8) endpoint_mod.ParseError {
    const scheme_end = std.mem.find(u8, locator, "://") orelse return error.Malformed;
    var rest = locator[scheme_end + 3 ..];
    if (std.mem.findScalar(u8, rest, '@')) |at| rest = rest[at + 1 ..];
    var buf: [320]u8 = undefined;
    const with_user = std.fmt.bufPrint(&buf, "ssh://user@{s}", .{rest}) catch return error.Malformed;
    _ = endpoint_mod.parse(with_user) catch |err| return err;
    return error.NoUser;
}

/// The host of an ssh locator as written, without user and port; an IPv6 address keeps
/// its brackets, so `ssh://user@` + host is a locator again.
fn sshHost(locator: []const u8) []const u8 {
    const scheme_end = std.mem.find(u8, locator, "://") orelse return "";
    var authority = locator[scheme_end + 3 ..];
    if (std.mem.findScalar(u8, authority, '@')) |at| authority = authority[at + 1 ..];
    if (authority.len > 0 and authority[0] == '[') {
        const close = std.mem.findScalar(u8, authority, ']') orelse return authority;
        return authority[0 .. close + 1];
    }
    return authority[0 .. std.mem.findScalar(u8, authority, ':') orelse authority.len];
}

/// The sentence for an upgrade the server answered with `status` instead of `101`, and with
/// `body`. A login server's body is JSON: `{"error": …, "code": …, "accounts": […]}`; its
/// `error` is told after the status, and for `account_required` the accounts it offers. A
/// body that says nothing of the kind keeps the status alone. Written into `buf`.
pub fn upgradeRefusal(buf: []u8, status: u16, body: []const u8) []const u8 {
    const Said = struct {
        @"error": []const u8 = "",
        code: []const u8 = "",
        accounts: []const []const u8 = &.{},
    };
    var memory: [ws_mod.Refusal.max_body * 2]u8 = undefined;
    var fixed: std.heap.FixedBufferAllocator = .init(&memory);
    const said = std.json.parseFromSliceLeaky(Said, fixed.allocator(), body, .{ .ignore_unknown_fields = true }) catch
        return plainRefusal(buf, status);
    var w: std.Io.Writer = .fixed(buf);
    const told = if (std.mem.eql(u8, said.code, "account_required") and said.accounts.len > 0)
        writeAccountsNeeded(&w, status, said.accounts)
    else if (said.@"error".len > 0)
        w.print("the server refused the connection (HTTP {d}): {s}", .{ status, said.@"error" })
    else
        return plainRefusal(buf, status);
    told catch return plainRefusal(buf, status);
    return w.buffered();
}

/// The sentence of a login server that needs an account named in the address, with the ones it
/// offers. It keeps the status marker `(HTTP N)` that the app reads as "the host was reached".
fn writeAccountsNeeded(w: *std.Io.Writer, status: u16, accounts: []const []const u8) std.Io.Writer.Error!void {
    try w.print("the server refused the connection (HTTP {d}): it needs an account in the address, one of: ", .{status});
    for (accounts, 0..) |account, i| try w.print("{s}{s}", .{ if (i == 0) "" else ", ", account });
}

/// A refused upgrade told by its status alone.
fn plainRefusal(buf: []u8, status: u16) []const u8 {
    return std.fmt.bufPrint(buf, "the server refused the connection (HTTP {d})", .{status}) catch "the server refused the connection";
}

/// The app reports a held key as 2, including Android's repeated down events (#1234).
/// The pane and block encoders both use 0 down, 1 up, 2 repeat. Reject other actions.
pub fn keyAction(android_action: u8) ?u8 {
    return switch (android_action) {
        0 => 0,
        1 => 1,
        2 => 2,
        else => null,
    };
}

fn layoutHas(layout: *const model.Layout, block: []const u8) bool {
    return switch (layout.*) {
        .block => |id| std.mem.eql(u8, id, block),
        .split => |s| layoutHas(s.first, block) or layoutHas(s.second, block),
    };
}

fn firstLeafExcept(layout: *const model.Layout, block: []const u8) ?model.Id {
    return switch (layout.*) {
        .block => |id| if (std.mem.eql(u8, id, block)) null else id,
        .split => |s| firstLeafExcept(s.first, block) orelse firstLeafExcept(s.second, block),
    };
}

/// The tiled block to dock `block` beside: the focused tiled block of the window that
/// holds `block`, else that window's first tiled block. Never `block` itself.
/// Null when the window has no other tiled block.
pub fn dockAnchor(view: *const model.View, block: []const u8) ?model.Id {
    for (view.windows) |w| {
        const here = for (w.blocks) |b| {
            if (std.mem.eql(u8, b.id, block)) break true;
        } else false;
        if (!here) continue;
        const layout = w.layout orelse return null;
        if (w.focused) |f| {
            if (!std.mem.eql(u8, f, block) and layoutHas(layout, f)) return f;
        }
        return firstLeafExcept(layout, block);
    }
    return null;
}

/// Whether `block` is drawn in a tab of `view`, tiled or floating.
fn placed(view: *const model.View, block: []const u8) bool {
    for (view.windows) |w| {
        for (w.blocks) |b| if (std.mem.eql(u8, b.id, block)) return true;
    }
    return false;
}

/// Whether `block` is a tiled block of a tab of `view`: what `session.move_block` takes as
/// its anchor.
fn tiled(view: *const model.View, block: []const u8) bool {
    for (view.windows) |w| {
        if (w.layout) |layout| if (layoutHas(layout, block)) return true;
    }
    return false;
}

/// Whether `block` can move out to a new tab: its tab in `view` holds another block
/// (tiled, floating or minimized) and stays, or the block floats in a tab without tiled
/// panes and becomes tiled in a tab of its own. The only pane of a tab would only make the
/// same tab again.
fn canMoveToNewTab(view: *const model.View, block: []const u8) bool {
    for (view.windows) |w| {
        const here = for (w.blocks) |b| {
            if (std.mem.eql(u8, b.id, block)) break true;
        } else false;
        if (!here) continue;
        if (w.blocks.len > 1 or w.hidden.len > 0) return true;
        if (w.layout != null) return false;
        for (w.floating) |f| if (std.mem.eql(u8, f.block, block)) return true;
        return false;
    }
    return false;
}

/// Length of the longest prefix of `bytes` of at most `max` bytes that does not end
/// inside a UTF-8 sequence.
pub fn writeChunkLen(bytes: []const u8, max: usize) usize {
    if (bytes.len <= max) return bytes.len;
    var n = max;
    while (n > 0 and (bytes[n] & 0xC0) == 0x80) n -= 1;
    return if (n == 0) max else n;
}

/// What a new connection's `session.bootstrap` attaches: every session in `known`, the
/// selected one first, so that one request brings every attachment back. With none
/// selected the server picks one to show, unless the core is parked (`auto_pick` false):
/// then the known sessions, and none is shown. The sessions the answer lists beyond these
/// are attached when it arrives (`Core.syncAttachments`). The result's slice is allocated
/// with `gpa` (`protocol.Attach.deinit`); its ids point into the arguments.
pub fn bootstrapAttach(gpa: Allocator, selected: ?[]const u8, known: []const model.Session, auto_pick: bool) Allocator.Error!protocol.Attach {
    if (selected == null and auto_pick) return .pick;
    if (selected == null and known.len == 0) return .none;
    var ids: std.ArrayList(model.Id) = .empty;
    errdefer ids.deinit(gpa);
    if (selected) |s| try ids.append(gpa, s);
    for (known) |k| {
        if (selected) |s| if (std.mem.eql(u8, s, k.id)) continue;
        try ids.append(gpa, k.id);
    }
    return .{ .sessions = try ids.toOwnedSlice(gpa) };
}

/// The session to show when `gone` goes away: the one after it in the list, else the one
/// before it, else none. The result points into `sessions`.
pub fn neighbour(sessions: []const model.Session, gone: []const u8) ?model.Id {
    for (sessions, 0..) |s, i| {
        if (!std.mem.eql(u8, s.id, gone)) continue;
        if (i + 1 < sessions.len) return sessions[i + 1].id;
        return if (i > 0) sessions[i - 1].id else null;
    }
    return null;
}

/// The foreground program of a `com.superlogical.terminal.process` result (else the
/// shell the terminal started), its directory with the home written as `~`, and the
/// account's home. `cwd` is part of the result or lives in `buf`.
fn processInfo(buf: []u8, result: json.Value) struct {
    program: []const u8,
    agent: ?[]const u8,
    glyph: ?[]const u8,
    cwd: []const u8,
    home: []const u8,
} {
    const proc = for ([_][]const u8{ "foreground", "child" }) |field| {
        if (model.get(result, field)) |p| if (p == .object) break p;
    } else json.Value.null;
    const home = model.str(model.get(result, "home")) orelse "";
    const name = tab_meta.program(proc);
    return .{
        .program = name,
        .glyph = tab_meta.processGlyph(proc, name),
        .agent = tab_meta.processAgent(proc),
        .cwd = model.tildePath(buf, model.str(model.get(proc, "cwd")) orelse "", home),
        .home = home,
    };
}

/// A line editor such as Bash readline disables kernel echo and canonical input. A silent
/// canonical read (e.g. `read -s`) or a known password program must not show the IME preview.
/// Missing, malformed or failed replies never grant permission, including unsupported hosts.
const PreeditAsk = struct {
    mode_id: u64,
    process_id: u64,
    mode_allows: ?bool = null,
    program_allows: ?bool = null,
    /// Another edit arrived in flight. Query again rather than applying stale permission.
    again: bool = false,

    fn allowsMode(result: json.Value) bool {
        const echo = model.boolean(model.get(result, "echo")) orelse return false;
        const canonical = model.boolean(model.get(result, "canonical")) orelse return false;
        return echo or !canonical;
    }

    fn allowsProgram(result: json.Value) bool {
        // The shell that owns the PTY (child) is not evidence about the foreground program.
        const foreground = model.get(result, "foreground") orelse return false;
        const name = model.str(model.get(foreground, "name")) orelse return false;
        if (name.len == 0) return false;
        for ([_][]const u8{ "sudo", "su", "doas", "passwd" }) |p| if (std.mem.eql(u8, name, p)) return false;
        return true;
    }
};

/// What a `com.superlogical.terminal.program_status` result says of its terminal: the
/// state and when its report arrived, in epoch milliseconds.
pub const Report = struct {
    activity: model.Activity = .idle,
    since: ?i64 = null,
};

/// The most urgent state in a `com.superlogical.terminal.program_status` result, with the
/// `updated_at` of the record that carries it: the earliest when several records share
/// that state. Records with missing or unreadable timestamps supply no time.
pub fn worstActivity(result: json.Value) Report {
    var worst: Report = .{};
    for (model.items(model.get(result, "records"))) |record| {
        const a = model.Activity.parse(model.str(model.get(record, "state")));
        if (a == .idle or @backingInt(a) < @backingInt(worst.activity)) continue;
        const at = model.parseRfc3339Ms(model.str(model.get(record, "updated_at")) orelse "");
        if (a != worst.activity) {
            worst = .{ .activity = a, .since = at };
        } else if (at) |ms| {
            if (worst.since == null or ms < worst.since.?) worst.since = ms;
        }
    }
    return worst;
}

// ------------------------------------------------------------------------- Core

/// Both paste marks, as `protocol.pasteInput` writes them around a text.
const paste_marks = "\x1b[200~\x1b[201~";
const paste_mark_len = paste_marks.len / 2;

/// Where one paste lies in a pane's input, counted as `Entry.taken` is.
const Paste = struct {
    start: usize,
    end: usize,
    /// Between paste marks, which `start` and `end` include.
    bracketed: bool,

    /// The bytes that end this paste for a program that got its first `got` bytes: the rest
    /// of the start mark, if that was cut, and what is missing of the end mark.
    fn closing(p: Paste, got: usize) []const u8 {
        const text_end = p.end - p.start - paste_mark_len;
        return paste_marks[@min(got, paste_mark_len) + (got -| text_end) ..];
    }
};

/// One block drawn as a terminal, with a pane and a data stream: a block of the selected session,
/// or a block of another session that the app demands (`watched`). Most are Rex's own terminals
/// (`shell`); a block of another creator that presents a terminal (#1220) is drawn the same way
/// and takes its input through `block.event`.
const Entry = struct {
    core: *Core,
    /// Block id; also the key in `Core.entries`.
    id: []u8,
    /// The session the block is of (owned): its `data.connect` names it.
    session: []u8,
    /// A block of a session the core does not show, streamed because the app demands it
    /// (`Core.demanded`): it is drawn and nothing else. No input goes to it, the size rules
    /// send nothing for it, and it has no record in `Core.blocks`: what its tab shows comes
    /// from its lead (`Core.leads`). Showing its session makes it a pane like any other,
    /// on the same stream (`reconcile`), and the other way round (`demote`).
    watched: bool = false,
    /// Names the entry in pending requests (an id would dangle once the block is gone).
    serial: u64,
    pane: *pane.Pane,
    /// Null when the stream's thread has ended.
    stream: ?*ds.DataStream = null,
    /// A locally viewed minimized terminal has no input, ownership or resize requests.
    minimized_preview: bool = false,
    /// Rex's own terminal (`model.Block.shellApi`), copied from the view: the
    /// `com.superlogical.terminal` methods, and everything the core asks them for (its title,
    /// process, status, colors, ports, files), are for it alone. A block of another creator has
    /// its stream, `session.own_block`, `block.event` input (#1220) and its own `resize` (#1388).
    shell: bool = true,
    /// The server says the block takes no calls or input now (`model.Block.unavailable`), copied
    /// from the view (the words stay the view's): it has no stream and gets no input until a view
    /// says it is back (#1220).
    unavailable: bool = false,
    /// A `block_availability_changed` said the block is available again: the next view that
    /// still draws it as a terminal opens a stream for it afresh, once (#1220).
    recovered: bool = false,
    /// A fresh stream is to start once the stopped one's thread ends (`streamExited`): the
    /// block came back while its old stream was still going away (#1220).
    restream: bool = false,
    /// The block left the view: the entry is out of `Core.entries` and is destroyed
    /// when its stream thread ends.
    removed: bool = false,
    seen: bool = true,
    /// Null until the terminal reports its title, which may be empty.
    title: ?[]u8 = null,
    /// Foreground program's file name and working directory ("" when unknown).
    program: []u8 = &.{},
    agent: ?[]const u8 = null, // static process identity
    process_glyph: ?[]const u8 = null, // static display ID, independent of agent identity
    tab_report: tab_meta.Details = .{},
    title_revision: u64 = 0,
    has_control_title: bool = false,
    // Selected panes may have overlapping refreshes. A late response must
    // not restore a previous process or restart an already finished task.
    last_process_response: u64 = 0,
    last_status_response: u64 = 0,
    last_status_request: u64 = 0,
    /// Whether `activity` is the server's word: false for a pane made now, until its status is answered.
    status_known: bool = false,
    last_title_request: u64 = 0,
    last_process_request: u64 = 0,
    /// The server's chosen resume candidate and trust decision (#800).
    resume_record: tab_meta.ResumeRecord = .{},
    /// What the last answer about its process said (`tab_meta.atPrompt`, #1333); false where none counts any more.
    at_prompt: bool = false,
    last_resume_request: u64 = 0,
    /// At most one live pair of prompt checks per pane; never contains IME text.
    preedit_ask: ?PreeditAsk = null,
    cwd: []u8 = &.{},
    activity: model.Activity = .idle,
    /// Report arrival time for `activity`, in epoch milliseconds by the server's clock.
    since: ?i64 = null,

    ticket_state: enum { none, waiting, ready, failed } = .none,
    /// The `data.connect` answer's ticket, with the address that issued it (`Issued`).
    issued: Issued = .{},

    /// Typed bytes not sent yet. Terminal writes are not ordered by the server, so
    /// only one write per block is in flight and later input waits for its response.
    input: std.ArrayList(u8) = .empty,
    write_inflight: bool = false,
    /// Bytes ever taken out of the front of `input` for a write: the position of its first
    /// byte. The last write took those from `write_start` on.
    taken: usize = 0,
    write_start: usize = 0,
    /// The pastes not yet known to be written whole, in order.
    pastes: std.ArrayList(Paste) = .empty,

    /// Size the app gave the pane's surface last, in px (0 before the first surface).
    surface_w: u32 = 0,
    surface_h: u32 = 0,
    /// When this client takes the block and which size it asked for.
    size: size_rules.State = .{},
    /// What this client told the server about the block's colors, and when again (#1158).
    theme: theme_rules.State = .{},

    /// Drop what is not sent yet, and with it what is known of its pastes.
    fn clearInput(entry: *Entry) void {
        entry.input.clearRetainingCapacity();
        entry.pastes.clearRetainingCapacity();
    }
};

/// What the core knows of a session it does not show: its view, read again when a
/// `session_view_changed` of that session names a newer revision. No panes and no streams
/// but those of the blocks the app demands (`Core.demanded`).
const Follow = struct {
    /// Session id; also the key in `Core.follows`.
    session: []u8,
    arena: ?std.heap.ArenaAllocator = null,
    view: ?model.View = null,
    /// Highest `session_view_changed` revision seen for the session.
    want_revision: i64 = -1,
    inflight: bool = false,
    again: bool = false,
    /// As for the selected session, availability changes are not ordered by view revision.
    view_floor: u64 = 0,
    /// The view was asked for or brought on this control connection.
    asked: bool = false,
    /// The view is this connection's word: read on it. One held from the connection before
    /// (`clearLink`) is not, and says nothing of what the session has now (`adopt`, #872).
    view_current: bool = false,
};

/// The lead block of a tab of a followed session, when it is a terminal: what the state
/// shows for that tab. Kept current by the block's events and the methods they point to.
/// A terminal block of a minimized layer of the selected session is kept so too: it has
/// no pane, and the state names it from this (#233). So is each other terminal pane of a
/// followed session's tab, but only by what it runs (`Core.beside`, #226).
const Lead = struct {
    /// Block id; also the key in `Core.leads`, `Core.stashed` or `Core.beside`.
    id: []u8,
    /// Owned.
    session: []u8,
    /// Names the lead in pending requests.
    serial: u64,
    seen: bool = true,
    /// While paused, the last caption stays visible but only a new view may restart reads.
    reads: enum { due, asked, paused } = .due,
    title: ?[]u8 = null,
    program: []u8 = &.{},
    agent: ?[]const u8 = null, // static process identity
    process_glyph: ?[]const u8 = null, // static display ID, independent of agent identity
    tab_report: tab_meta.Details = .{},
    title_revision: u64 = 0,
    cwd: []u8 = &.{},
    /// As an entry's (#1333).
    at_prompt: bool = false,
    activity: model.Activity = .idle,
    since: ?i64 = null,
    /// Only for minimized panes of the selected session (#800).
    resume_record: tab_meta.ResumeRecord = .{},
    /// The row owns the read even when its temporary preview requested it.
    last_resume_request: u64 = 0,
    /// One request of each kind at a time; an event meanwhile asks once more after it.
    process: Refresh = .{},
    status: Refresh = .{},
    title_refresh: Refresh = .{},
    resume_refresh: Refresh = .{},

    /// Whether `activity` is the server's word: no read of it is due or on its way. A block beside
    /// a lead never asks for it (`Core.beside`).
    fn statusKnown(lead: *const Lead) bool {
        return lead.reads != .due and !lead.status.inflight;
    }

    fn resetReads(lead: *Lead) void {
        if (lead.reads == .asked) lead.reads = .due;
        lead.last_resume_request = 0;
        lead.process = .{};
        lead.status = .{};
        lead.title_refresh = .{};
        lead.resume_refresh = .{};
    }

    const Refresh = struct {
        inflight: bool = false,
        again: bool = false,

        /// Its read on the way was lost (`Core.giveUp`, #613): whether to read again, for a
        /// change that came meanwhile.
        fn giveUp(r: *Refresh) bool {
            if (!r.inflight) return false;
            r.inflight = false;
            return r.again;
        }
    };
};

/// A tab picked in a session as it was shown (`Core.picked`): the view the session was
/// followed with, and one read before the focus ran, name the tab it had before (#517).
const Picked = struct {
    /// Window id. Owned.
    window: []u8,
    /// Which `session.focus_window` it waits for (`Pending.focus_picked`).
    serial: u64,
    /// The session's revision after the focus, from its answer: a view at least that new
    /// is the server's word. Null until the answer.
    revision: ?i64 = null,
    /// Whether the held view's `active_window` is this pick and not the server's word,
    /// which `was` keeps then (it lives in that view's arena).
    written: bool = false,
    was: ?model.Id = null,
};

/// Where the attachment of one session stands on this control connection.
const Attachment = union(enum) {
    /// `session.attach` is on its way, until its answer is lost (#602): timed in
    /// `Core.awaited`.
    asked,
    /// The bootstrap or a `session.attach` answered with it.
    attached,
    /// The server refused it, or its answer was lost (`Core.giveUp`): not asked again
    /// on this connection unless the user selects the session.
    refused,
};

const TitleRequest = struct { serial: u64, revision: u64 };

/// A move of `block` out to a new tab: the tab is made with a temporary anchor, the block
/// moves beside it, then the anchor closes.
const DockTab = struct {
    session: []u8,
    block: []u8,
    select_gen: u64,
    /// The pane move this is (`Core.move_serial`); 0 for an Undo.
    serial: u64,
    anchor: ?[]u8 = null,
    /// The created tab, from the `session.new_window` answer.
    window: ?[]u8 = null,
    /// An Undo gives the tab the label and place of the tab the move closed.
    label: ?[]u8 = null,
    before: ?[]u8 = null,
};

/// A close a person made on this control connection, which the server keeps running, out
/// of every view, so that `client.undo_close` brings it back with the same ids (#631). The
/// server's history holds the closes before it too; Velo keeps the last one alone.
const KeptClose = struct {
    /// The session of what was closed. Owned.
    session: []u8,
    /// The blocks the server holds, as the core's view of the session drew them: a pane's,
    /// a tab's, or none of a destroyed session (the server sends no `block_closed` for
    /// what it held). Each `block_closed` of one takes it out, and the last ends what can
    /// be undone (`blockClosed`). Owned.
    blocks: std.ArrayList([]u8) = .empty,
    /// The request that closed: answered with an error, nothing was closed.
    request: u64,
    /// A session was destroyed. Its `session_destroyed` came with the destroy, and the
    /// session it brings back is attached to no client (`sessionBack`).
    destroyed: bool = false,
    /// The session destroyed was shown: shown again when the undo brings it back.
    shown: bool = false,
    /// When the close was queued (`ds.nowMs`): the server's hold ends a fixed time after it,
    /// also where nothing says so (`undoHoldOver`).
    sent_ms: i64,
    /// The sessions a person chose before the close (`Core.explicit_selects`): one chosen since
    /// means they moved away from the session the close destroyed.
    selects: u64,
    /// The request of `client.undo_close` sent for this close, once asked; 0 before. Asked for
    /// no more, whatever its answer.
    undo_request: u64 = 0,
    /// How long this close is held: the seconds it asked the server for, plus `undo_hold_grace_ms`
    /// for the close's way there (#631). Kept with the close, as the setting may change meanwhile.
    hold_ms: i64,
    invalid: bool = false, // Its blocks or session went before the close answer.

    fn deinit(self: *KeptClose, gpa: Allocator) void {
        for (self.blocks.items) |id| gpa.free(id);
        self.blocks.deinit(gpa);
        gpa.free(self.session);
    }
};

/// What a person closed, for `KeptClose.blocks`: a pane, a tab (each block it holds), or a
/// whole session (no block is followed).
const Closed = union(enum) { pane: model.Id, tab: model.Id, session };

/// A second added to the hold a close asks for (#631): the close's way to the server. Where
/// nothing says the hold ended (a destroyed session, a tab whose blocks the core does not know)
/// the kept close ends by its own hold and this.
pub const undo_hold_grace_ms: i64 = 1_000;

/// An undo asked for, the pending entry of its request (`Pending.undo_close`): all its answer
/// needs, whatever became of the close it is for (#631). A close made after it replaces the kept
/// one, so the answer must not read that. Owned by its pending entry.
const UndoAsk = struct {
    /// The request of the close this asks for, which names the kept close that is still its own.
    close: u64,
    /// The session what was closed is of. Owned.
    session: []u8,
    /// A destroyed session comes back attached to no client, and at revision 22 no event says so.
    destroyed: bool,
    /// The session was shown when it was destroyed, and the sessions a person chose then: shown
    /// again unless they chose another since.
    shown: bool,
    selects: u64,

    fn create(gpa: Allocator, kept: *const KeptClose) Allocator.Error!*UndoAsk {
        const session = try gpa.dupe(u8, kept.session);
        errdefer gpa.free(session);
        const sent = try gpa.create(UndoAsk);
        sent.* = .{ .close = kept.request, .session = session, .destroyed = kept.destroyed, .shown = kept.shown, .selects = kept.selects };
        return sent;
    }

    fn free(self: *UndoAsk, gpa: Allocator) void {
        gpa.free(self.session);
        gpa.destroy(self);
    }
};

/// A request to perform an action that the core keeps until it knows that its caller still
/// waits (`UrlOpen.Gate.check`): a link to open, or one of `Actions.zig`'s. Owned.
const UrlKept = struct {
    /// The call (the first `call_len` bytes), then the handoff, as `Note.url_open` or
    /// `Note.action` holds them.
    text: []u8,
    call_len: usize,
    /// The request's `requester.client_id`: the server names it again when the request ends.
    requester: []u8,
    /// The action asked for, one of the declared names (`Actions.keymap_payload`): the note the
    /// host gets, the words of its answers, and the end event that says it is over.
    action: []const u8,
    /// The kind of link the request would open, for the log and for wording the app's answer;
    /// null for another action, one of `Actions.zig`'s deeds.
    kind: ?url_open.Kind,
    deadline: i64,
    callback: ?CallbackConsent = null,
    callback_scan: ?u64 = null,
    /// The pane a loopback link was asked for in; null when the request names none.
    asked_in: ?AskedIn = null,

    fn call(self: UrlKept) []const u8 {
        return self.text[0..self.call_len];
    }

    fn free(self: UrlKept, gpa: Allocator) void {
        gpa.free(self.text);
        gpa.free(self.requester);
        if (self.callback) |c| c.deinit(gpa);
        if (self.asked_in) |pane_name| pane_name.deinit(gpa);
    }
};

/// The pane a request names, which need not be a shown one. Owned.
const AskedIn = struct {
    session: []u8,
    block: []u8,

    fn init(gpa: Allocator, session: []const u8, block: []const u8) Allocator.Error!AskedIn {
        const named = try gpa.dupe(u8, session);
        errdefer gpa.free(named);
        return .{ .session = named, .block = try gpa.dupe(u8, block) };
    }

    fn deinit(self: AskedIn, gpa: Allocator) void {
        gpa.free(self.session);
        gpa.free(self.block);
    }
};

/// The wait for the answer to one request, and then for a view that shows what the
/// server made of it. A floating layer's box (`AskedBox`) and a pane asked to float
/// (`Core.floating`) are both kept by one, and for both a view as new as the answer shows
/// it (`shown`) and an answer is lost by the same time (`lost`). For both only a view of
/// the session it was asked in tells of it: another session's view, or none, leaves it
/// (#607 `floatingOver`, #618 `askedOver`).
const Wait = struct {
    /// The request, until its answer comes.
    request: ?u64,
    /// When it was sent (`ds.nowMs`).
    sent_ms: i64,
    /// The session's revision with what was asked, once the server answered: a view as new
    /// shows it, or what came of it since.
    revision: ?i64 = null,

    /// Whether a view at `held` is as new as the answer: what the view has is then the
    /// server's word.
    fn shown(wait: Wait, held: i64) bool {
        return if (wait.revision) |revision| held >= revision else false;
    }

    /// Whether the answer is waited for no more at `now`: the request has been on its way
    /// for as long as a silent link is given (`link_dead_ms`). The server answers every
    /// request, and the link this one went out on still talks, or it would have been
    /// dropped: the answer is lost.
    fn lost(wait: Wait, now: i64) bool {
        return wait.request != null and now - wait.sent_ms >= link_dead_ms;
    }
};

/// What the core keeps of a pane it asked to float (`Core.floating`): the wait for the
/// request, and the session the pane was asked in, whose views alone tell whether it floats.
const FloatNote = struct {
    wait: Wait,
    /// Owned.
    session: []u8,
    /// The box the pane was asked to float in: where it was torn to, or the usual place.
    /// Null for a pane floated to be stashed, which its answer minimizes (#680).
    bounds: ?[4]f64 = null,
    /// Whether another session, or none, was shown since the pane was asked to float: the
    /// app's picture of the tear (`FloatTears`) is gone then, and the state draws the pane
    /// floating until a view of its session does (#680, `drawnView`).
    left: bool = false,
    /// The id of the request the note was made with, which counts up: the order the panes
    /// were asked to float in, which is the order the server puts their layers on top.
    asked: u64 = 0,
};

/// What the core keeps of the `session.resize_layer` requests of one floating layer
/// (`Core.asked`): the box it asked last, the wait for that request, the session it was
/// asked in, whose views alone tell whether the box is shown (#618), and the box that
/// waits for its answer.
const AskedBox = struct {
    /// What the layer's last request was sent with.
    bounds: [4]f64,
    /// The session the layer's last request was sent in. Owned.
    session: []u8,
    /// The wait for that request. One request of a layer is on its way at a time: the
    /// server takes two that reach it together in either order. A view as new as its
    /// answer has the box to build on.
    wait: Wait,
    /// The box to ask when the answer comes: the last one a move or a resize made while
    /// the request was on its way.
    next: ?[4]f64 = null,
};

/// A pane move or an Undo that is one request: on success `block` is focused.
const PaneMove = struct { session: []u8, block: []u8, select_gen: u64, serial: u64 };

/// A tab whose tiled panes this device split or closed one of while `Core.balance_after` is
/// on (#666): balanced once the request succeeded and the held view shows its new layout
/// (`Core.settleBalance`). Owned.
const BalanceNote = struct {
    /// The `session.new_split` or `block.close` that changes the layout.
    request: u64,
    session: []u8,
    window: []u8,
    /// A close's pane, gone from the tab when the close took effect. A split's new pane,
    /// there when it took effect: null until the answer names it.
    block: ?[]u8,
    split: bool,
    /// The server answered the request with success. A view can show the change before the
    /// answer, and a refused close can meet a view without its pane (closed elsewhere first):
    /// only an answered note is balanced.
    answered: bool = false,

    fn free(n: BalanceNote, gpa: Allocator) void {
        gpa.free(n.session);
        gpa.free(n.window);
        if (n.block) |b| gpa.free(b);
    }
};

/// A split of a session's views, by the id the server gave it, that this device has seen (#859).
/// `own`: it came with a ratio of its own (`Balance.ofItsOwn`), which auto-balance tells the
/// person of when it evens the ratio out. A split this phone made itself is never its own.
/// Owned.
const SeenSplit = struct { session: []u8, id: []u8, own: bool, held: bool = false };

/// A split this phone's own request made, by session and by the id its answer gave, until a
/// view shows it (#859). `revision` is the session's revision that answer named: a view older
/// than that was asked before the split was made, and says nothing of it (#872). Owned.
const MadeSplit = struct {
    session: []u8,
    id: []u8,
    revision: ?i64 = null,

    fn free(s: MadeSplit, gpa: Allocator) void {
        gpa.free(s.session);
        gpa.free(s.id);
    }
};

/// The theme Rex had for a block whose pane went away while nothing could be sent (#1158): it
/// goes back for the block on the next link. Owned.
const OwedRestore = struct {
    session: []u8,
    block: []u8,
    args: []u8,
    /// The restore on its way when the pane went: once its answer says it ran, the copy is not needed.
    request: ?u64 = null,
};

const Pending = union(enum) {
    bootstrap,
    pane_baseline: u64,
    pane_location: u64,
    list,
    /// `select_gen` when the request was sent.
    view: u64,
    /// `session.view` of a followed session (its id).
    follow_view: []u8,
    /// A `view` given up without a word while the view was held (`Core.giveUp`, #613): its
    /// answer, should it come after all, is taken as an update. It is no longer timed.
    late_view: u64,
    /// A `follow_view` given up (its id): given up without a word, with a view held or
    /// none. Owned.
    late_follow: []u8,
    /// `session.move_window` of a tab reorder, with the session it moved a tab in. Owned.
    window_moved: []u8,
    window_transferred: struct { from: []u8, to: []u8 },
    /// `session.float_block` of a pane being stashed, with the session it floated in. On the
    /// answer the new layer is minimized. Owned.
    stash_floated: []u8,
    /// `session.attach` of this session (its id). Owned.
    attach: []u8,
    /// `session.focus_window` of the tab in `Core.picked` with this serial.
    focus_picked: u64,
    /// The created session: whether to show it when the answer arrives, and the number the intent was sent with
    /// (`Host.onCreated`).
    create_session: struct { show: bool, tag: ?i64 },
    /// Entry serial.
    ticket: u64,
    /// Entry serial.
    write: u64,
    composer,
    /// `download_begin` of the download waiting in `Core.download`.
    download,
    /// `server.whoami`: the account the server runs as.
    whoami,
    /// `server.version`: the running server's version, for the details panel.
    server_version,
    /// `server.status`: the `host_id` of the machine and account the server runs as (#855).
    server_status,
    /// `protocol.newLayerCheck`, sent after the bootstrap: its answer says whether the
    /// server has `session.new_layer` (`protocol.methodOffered`, #664).
    new_layer_check,
    /// `block_creator.list`: whether the server's terminal creator gives its blocks `reset` (#647).
    creators,
    clear_terminal,
    /// `com.superlogical.terminal.reset`: a server without the method has no Reset Terminal (#647).
    reset_terminal,
    /// Entry serial: `com.superlogical.terminal.set_theme`, the colors of a block (#1158). A
    /// refusal retires the method for the connection; the answer to the restore the entry waits
    /// for confirms it.
    set_theme: u64,
    /// Entry serial: `com.superlogical.terminal.input_mode`, for the pane's composition.
    input_mode: u64,
    /// Entry serial: `com.superlogical.terminal.process`, for the pane's composition.
    preedit_process: u64,
    /// Entry serial: `com.superlogical.terminal.process`.
    process: u64,
    /// Entry serial: `com.superlogical.terminal.program_status`.
    program_status: u64,
    /// Entry serial: `com.superlogical.terminal.program_resume_records` (#800).
    resume_records: u64,
    /// Entry serial: `session.own_block`.
    take: u64,
    /// Entry serial: `com.superlogical.terminal.resize`.
    resize: u64,
    /// Lead serial: `com.superlogical.terminal.process`.
    lead_process: u64,
    /// Lead serial: `com.superlogical.terminal.program_status`.
    lead_status: u64,
    /// Lead serial: `com.superlogical.terminal.program_resume_records` (#800).
    lead_resume: u64,
    /// Lead serial: `com.superlogical.terminal.title`.
    lead_title: TitleRequest,
    entry_title: TitleRequest,
    /// A close or destroy: a target that is already gone is no error.
    close,
    /// `client.undo_close` of intent `undoClose` (#631): a `not_found` is no error either. Owned.
    undo_close: *UndoAsk,
    /// A user intent: only its error matters.
    command,
    /// `session.resize_layer` of a floating layer's move or resize: its answer sends the box
    /// that waited behind it, or says from which revision on a view shows the box
    /// (`Core.asked`).
    layer_box,
    /// `session.float_block` of intent `float`: its answer says from which revision on a
    /// view shows the pane floating (`Core.floating`).
    float_sent,
    /// `com.superlogical.terminal.pwd` of the focused pane before `session.new_window` makes
    /// a tab there, or `session.new_layer` a floating pane in tab `window` when `floating`
    /// (#664; "": the active tab). `cwd` is the directory the pane's tab shows, sent when the
    /// answer names none, `block` the pane, and `rex_host` the host both are on (#1343; "": the server's own machine);
    /// `tag` is the number the intent was sent with (#634); `start` is what
    /// the tab runs in place of the default shell (#672). Owned.
    new_tab_pwd: struct { session: []u8, block: []u8, rex_host: []u8, cwd: []u8, tag: ?i64, floating: bool, window: []u8, start: ?protocol.TabStart },
    /// `session.new_window` of the intent `newWindow`: the tab it makes is told to the app by the id its answer
    /// names, for the number `tag` the intent was sent with (`Host.onCreated`). Owned.
    new_tab: struct { session: []u8, tag: ?i64 },
    /// `com.superlogical.terminal.pwd` of the anchor pane before `session.new_split` splits
    /// it. `cwd` is the directory Velo keeps for the pane, sent when the answer names none, and
    /// `rex_host` is as for `new_tab_pwd`. Owned.
    new_split_pwd: struct { session: []u8, anchor: []u8, rex_host: []u8, direction: protocol.SplitDirection, cwd: []u8 },
    /// `session.new_split`, or `session.move_block` of a pane docked beside an anchor (intent
    /// `dock`), with the session it may make a split in (its id): its answer names the splits
    /// it made (`splitMade`). Owned.
    split_asked: []u8,
    dock_tab_created,
    dock_tab_moved,
    /// The `block.close` of a dock tab's temporary anchor, as `close`. Its revision counts
    /// for the pane move with this serial (0: none).
    dock_tab_closed: u64,
    /// `session.move_block` of a pane move or an Undo. Owned.
    pane_moved: PaneMove,
    /// `session.swap_blocks` of a pane swap or its Undo, under a marker of its own: a swap
    /// makes no split, so unlike a move it leaves no ask of one at the link's end (#872).
    /// Owned.
    swap_blocks: PaneMove,
    /// The `session.focus_block` after the pane move with this serial (0: an Undo).
    pane_focused: u64,
    /// A request whose answer a thread other than the control thread waits for (`Core.ask`).
    ask: *Ask,
    /// A detached create outlived its waiter: the block its eventual answer names is closed
    /// once a listing says it is still this client's. `foreign` once a notice that named no block
    /// may have told of another client taking it. `notices` is `forward_notices` from before a restored
    /// tunnel was asked for: one since then can have named its block, which the next sweep looks at.
    late_close_block: struct { session: []u8, foreign: bool = false, notices: ?usize = null },
    /// That block and its session while the listing is asked for. Owned.
    late_owned: struct { session: []u8, block: []u8, foreign: bool = false },
    /// The upload worker stopped waiting, but later input still needs this write's answer.
    shell_path_result,
    /// The originating pane's port scan, before a callback is shown for approval.
    callback_ports,
    callback_reply,
    /// `com.superlogical.terminal.ports` of the pane whose ports the app follows, read again on its `ports_changed`
    /// (#799): the follow's serial (`PortsWatch.serial`).
    ports_follow: u64,
    /// A `paneWrite` reading the pane's program status before it writes.
    pane_write_check: *PaneWriteOp,
    /// A `paneWrite` whose record held, reading the pane's processes: the record's owner
    /// (`PaneWriteOp.owner`) must still be in front (`ownerInFront`).
    pane_write_owner: *PaneWriteOp,
    /// The `terminal.write` of a `paneWrite` that passed its check: its tag (owned) and
    /// the byte count the server must confirm.
    pane_write: struct { tag: []u8, bytes: usize },
    /// The `terminal.format` of a `paneScreen`: the text, or its start and where the rest is.
    pane_screen: PaneScreenOp,
    /// The `terminal.blob_read` of a `paneScreen` whose text did not fit in one answer.
    pane_screen_tail: PaneScreenOp,
    /// A mark (`UrlOpen.Gate`): a `server.whoami` sent for its place in what the server writes.
    url_mark: u64,
    /// `com.superlogical.terminal.clipboard_read` of `Core.clipboard_read`, named by its request id.
    clipboard_read,
    /// Entry serial: a `block.event` of input for a block of another creator (#1220). A block that
    /// went unavailable on the way has its view read again; one that is gone says nothing.
    block_input: u64,
    /// Nothing to do with the answer.
    silent,
};

/// A create request on its way (#796): its method and payload, the `idempotency_key` in it
/// included, the remote it went to ("" when there was none) and when it was queued. Owned,
/// kept until the answer, so that a connection that ends without one can send the same
/// request again.
const SentCreate = struct { method: []const u8, payload: []u8, target: []const u8, sent_ms: i64 };

/// A create whose answer the link took with it (#796): `request` is the id it went under, which
/// keeps the order of the first attempts. The request goes once more on the next connection to
/// `target`, the remote of the first attempt, until `create_again_ms` after `sent_ms`, with the
/// key of the first attempt, so that the server answers with what it made instead of making a
/// second one. Owned.
const CreateAgain = struct {
    request: u64,
    /// The remote the first attempt was queued for.
    target: []const u8,
    method: []const u8,
    payload: []u8,
    /// When the first attempt was queued (`ds.nowMs`).
    sent_ms: i64,
    pending: Pending,

    fn before(_: void, a: CreateAgain, b: CreateAgain) bool {
        return a.request < b.request;
    }
};

/// A `paneWrite` intent between its status check and its write. Owned by its pending entry.
const PaneWriteOp = struct {
    arena: std.heap.ArenaAllocator,
    write: protocol.PaneWrite,
    /// The pid the server named as the owner of the record the write answers; 0 before the
    /// status check answered.
    owner: i64 = 0,

    fn create(gpa: Allocator, w: protocol.PaneWrite) Allocator.Error!*PaneWriteOp {
        const op = try gpa.create(PaneWriteOp);
        op.owner = 0;
        op.arena = .init(gpa);
        errdefer {
            op.arena.deinit();
            gpa.destroy(op);
        }
        const a = op.arena.allocator();
        op.write = .{
            .tag = try a.dupe(u8, w.tag),
            .session = try a.dupe(u8, w.session),
            .block = try a.dupe(u8, w.block),
            .text = try a.dupe(u8, w.text),
            .expect = .{
                .id = try a.dupe(u8, w.expect.id),
                .kind = if (w.expect.kind) |k| try a.dupe(u8, k) else null,
                .updated_at = if (w.expect.updated_at) |t| try a.dupe(u8, t) else null,
            },
        };
        return op;
    }

    fn destroy(op: *PaneWriteOp, gpa: Allocator) void {
        op.arena.deinit();
        gpa.destroy(op);
    }
};

fn optionalEql(a: ?[]const u8, b: ?[]const u8) bool {
    if (a == null or b == null) return a == null and b == null;
    return std.mem.eql(u8, a.?, b.?);
}

/// Whether a `com.superlogical.terminal.program_status` result still holds the record a
/// `paneWrite` answers: the same id, blocked, of the same kind and, unless `expect` leaves
/// it out, reported at the same time (compared as instants; text that is no time as text).
pub fn statusHolds(expect: protocol.PaneExpect, result: json.Value) bool {
    for (model.items(model.get(result, "records"))) |record| {
        if (!std.mem.eql(u8, model.str(model.get(record, "id")) orelse "", expect.id)) continue;
        if (!std.mem.eql(u8, model.str(model.get(record, "state")) orelse "", "blocked")) return false;
        if (!optionalEql(model.str(model.get(record, "kind")), expect.kind)) return false;
        const wanted = expect.updated_at orelse return true;
        const at = model.str(model.get(record, "updated_at")) orelse return false;
        const a = model.parseRfc3339Ms(at);
        const b = model.parseRfc3339Ms(wanted);
        return if (a != null and b != null) a.? == b.? else std.mem.eql(u8, at, wanted);
    }
    return false;
}

/// The pid of the process the server names as the owner of record `id` in a
/// `com.superlogical.terminal.program_status` result: the pane's foreground process when
/// the record was reported. The server adds it itself; a report cannot set it. Null when
/// the record has none, as from a server that does not name owners.
pub fn ownerPid(id: []const u8, result: json.Value) ?i64 {
    for (model.items(model.get(result, "records"))) |record| {
        if (!std.mem.eql(u8, model.str(model.get(record, "id")) orelse "", id)) continue;
        const pid = model.get(model.get(record, "owner") orelse return null, "pid") orelse return null;
        return if (pid == .integer) pid.integer else null;
    }
    return null;
}

/// Whether a `com.superlogical.terminal.process` result still has the process `owner` in
/// front. A result that names no foreground process has nothing to compare with and counts
/// as in front, which is what the write did before the owner was checked (#32).
pub fn ownerInFront(owner: i64, result: json.Value) bool {
    const pid = model.get(model.get(result, "foreground") orelse return true, "pid") orelse return true;
    return pid != .integer or pid.integer == owner;
}

/// A `paneScreen` intent in flight. Owned by its pending entry.
const PaneScreenOp = struct {
    tag: []u8,
    session: []u8,
    block: []u8,
    /// The read starts after the start of the text, so its first line may be part of one.
    cut: bool = false,

    fn create(gpa: Allocator, tag: []const u8, session: []const u8, block: []const u8) Allocator.Error!PaneScreenOp {
        const t = try gpa.dupe(u8, tag);
        errdefer gpa.free(t);
        const s = try gpa.dupe(u8, session);
        errdefer gpa.free(s);
        return .{ .tag = t, .session = s, .block = try gpa.dupe(u8, block) };
    }

    fn free(op: PaneScreenOp, gpa: Allocator) void {
        gpa.free(op.tag);
        gpa.free(op.session);
        gpa.free(op.block);
    }
};

/// The most lines of a pane's text a notification shows (#32): enough for a prompt's
/// question and its choices, few enough to read on a watch.
pub const screen_lines = 8;
/// The most bytes of one such line: 120 columns of Latin text, 40 of Hangul. A longer line
/// is cut and ends with "…".
pub const screen_line_bytes = 120;
/// How much of the end of a pane's text is read for those lines.
pub const screen_tail_bytes = 8192;

/// The length of the box-drawing character (U+2500 to U+257F) `s` starts with, or 0.
fn boxLen(s: []const u8) usize {
    return if (s.len >= 3 and s[0] == 0xE2 and (s[1] == 0x94 or s[1] == 0x95) and s[2] & 0xC0 == 0x80) 3 else 0;
}

/// `line` without the blanks and the box-drawing characters at its ends: the text a program
/// drew inside a frame, and nothing for a rule of a frame.
fn screenLine(line: []const u8) []const u8 {
    var s = line;
    while (s.len > 0) {
        const n: usize = if (s[0] == ' ' or s[0] == '\t' or s[0] == '\r') 1 else boxLen(s);
        if (n == 0) break;
        s = s[n..];
    }
    while (s.len > 0) {
        const last = s[s.len - 1];
        const n: usize = if (last == ' ' or last == '\t' or last == '\r') 1 else if (s.len >= 3) boxLen(s[s.len - 3 ..]) else 0;
        if (n == 0) break;
        s = s[0 .. s.len - n];
    }
    return s;
}

/// The last `screen_lines` lines of `text` that hold text, joined by "\n" in their order:
/// what a pane shows at its end, for the notification of the prompt that is up there (#32).
/// Blank lines and the rules of frames are left out, and a line longer than
/// `screen_line_bytes` is cut at a character. `whole` is false for text read from the
/// middle of the pane's text: the first line may then be part of one and is left out.
/// Caller frees.
pub fn screenTail(gpa: Allocator, text: []const u8, whole: bool) Allocator.Error![]u8 {
    const body = if (whole) text else text[if (std.mem.findScalar(u8, text, '\n')) |i| i + 1 else text.len..];
    var lines: [screen_lines][]const u8 = undefined;
    var n: usize = 0;
    var it = std.mem.splitBackwardsScalar(u8, body, '\n');
    while (it.next()) |raw| {
        const line = screenLine(raw);
        if (line.len == 0) continue;
        n += 1;
        lines[screen_lines - n] = line;
        if (n == screen_lines) break;
    }
    var out: std.ArrayList(u8) = .empty;
    errdefer out.deinit(gpa);
    for (lines[screen_lines - n ..], 0..) |line, i| {
        if (i > 0) try out.append(gpa, '\n');
        if (line.len <= screen_line_bytes) {
            try out.appendSlice(gpa, line);
            continue;
        }
        var end: usize = screen_line_bytes;
        while (end > 0 and line[end] & 0xC0 == 0x80) end -= 1;
        try out.appendSlice(gpa, line[0..end]);
        try out.appendSlice(gpa, "…");
    }
    return out.toOwnedSlice(gpa);
}

/// A ticket with the address of the server that issued it (`net/Reach.zig`: the control
/// connection of a remote reaches one of its addresses). The two are kept as one value and
/// used together or not at all: the ticket is sent to its issuer's address, whatever
/// address the control connection reaches later. Without memory for the address nothing
/// is kept (`set`), and the ticket is not used.
const Issued = struct {
    text: [ds.max_ticket_len]u8 = undefined,
    len: usize = 0,
    /// Owned. Null: no ticket is kept.
    address: ?[]u8 = null,

    /// The ticket kept, when one is.
    fn ticket(self: *const Issued) ?[]const u8 {
        if (self.address == null) return null;
        return self.text[0..self.len];
    }

    /// Keep `text` as issued by `address`: false when the address cannot be copied, and
    /// then nothing is kept.
    fn set(self: *Issued, gpa: Allocator, text: []const u8, address: []const u8) bool {
        if (text.len > self.text.len) {
            self.deinit(gpa);
            return false;
        }
        const copy = gpa.dupe(u8, address) catch {
            self.deinit(gpa);
            return false;
        };
        @memcpy(self.text[0..text.len], text);
        self.len = text.len;
        if (self.address) |old| gpa.free(old);
        self.address = copy;
        return true;
    }

    fn deinit(self: *Issued, gpa: Allocator) void {
        if (self.address) |address| gpa.free(address);
        self.* = .{};
    }
};

// Lives on the sending thread's stack. Access only with Core.lock; no pointer to
// this or to an Entry is retained in the pending map or by the writer thread.
const Composer = struct {
    core: *Core,
    generation: u64,
    session: []const u8,
    block: []const u8,
    unsent: ?[]u8 = null,
    expected_bytes: ?usize = null, // null: upload_begin, otherwise terminal.write
    /// The bytes of the `text` part of a `terminal.input` (#797), which has no exact count to
    /// expect: its answer's `bytes_written` counts them and Return, as the server encoded it.
    input_bytes: ?usize = null,
    paste: bool = false,
    /// The `upload_begin` answer's ticket, with the address that issued it (`Issued`).
    issued: Issued = .{},
    reply: enum { waiting, confirmed, refused, invalid, paste_changed } = .waiting,

    fn active(ctx: *anyopaque) bool {
        const op: *Composer = @ptrCast(@alignCast(ctx));
        const self = op.core;
        self.lock.lock();
        defer self.lock.unlock();
        return op.generation == self.composerGeneration(op.session, op.block);
    }
};

/// The block run a folder send is part of. The run owns the fs block the upload makes: it is
/// told of the block when it is made (`made`, which copies into `a` and asks the server what it
/// lists for it; any failure ends the upload), the upload ends while the run no longer holds it
/// (`owned`), and the run closes the block itself.
pub const UploadOwner = struct {
    ctx: *anyopaque,
    a: Allocator,
    owned: *const bool,
    made: *const fn (ctx: *anyopaque, a: Allocator, block: []const u8) anyerror!void,
};

/// One upload to the folder of a shell's terminal, on its worker's stack while it runs
/// (`Core.shellUpload`). The app's cancel reaches it under Core.lock (`stop`); no pointer
/// to it is kept once the call ends. Its blocks' ids are owned.
const ShellUploadOp = struct {
    core: *Core,
    session: []const u8,
    block: []const u8,
    generation: u64,
    link_epoch: u64,
    /// The app token of a shell-folder upload (`shellUpload`), 0 for a Files upload.
    token: u64 = 0,
    link_lost: bool = false,
    /// The Files dialog targets a folder directly, not a terminal's foreground process.
    folder: ?[]const u8 = null,
    /// The other host the terminal runs on (`Core.paneHost`), read once: every block this upload
    /// makes runs there, the cleanup's too when the pane is gone by then. Null for the server's own
    /// machine, where a folder send always goes. Owned.
    rex_host: ?[]u8 = null,
    canceled: ?*const bool = null,
    /// The run that owns the fs block of a folder send, from the moment it was told of it.
    owner: ?UploadOwner = null,
    bound: bool = false,
    /// Set by `shellUploadCancel`: the asks in flight end at once, and the tar stops.
    stop: bool = false,
    stage_name: [shell_upload.stage_prefix.len + shell_upload.hex_len]u8 = undefined,
    marker: [shell_upload.hex_len]u8 = undefined,
    /// The directory the stage is in, once measured. Owned.
    cwd: ?[]u8 = null,
    /// The mkdir helper, fs block, publish helper and clean helper, until they close.
    blocks: [4]?[]u8 = .{ null, null, null, null },
    /// Blocks another client was named the owner of, or may hold since a report of an owner
    /// change was dropped: before or after they were remembered. None is this upload's to close.
    /// Owned.
    foreign: std.ArrayList([]u8) = .empty,
    /// One more could not be kept, for want of memory: from then on every block is treated as
    /// another client's, which leaves a helper of this upload's open sooner than it closes another's.
    foreign_all: bool = false,
    /// Notices that named no block, for this upload's session or for the whole link: each may have
    /// told of any block, one still being made included.
    unnamed: usize = 0,
    /// `unnamed` when the publish helper's create was sent.
    unnamed_at_publish: usize = 0,
    /// The stage may exist and needs cleanup on this link.
    stage_made: bool = false,
    /// A publish or terminal write still owned by the worker, until the writer takes it.
    effect_frame: ?[]u8 = null,
    writing_path: bool = false,
    publish_started: bool = false,

    fn onLink(op: *const ShellUploadOp) bool {
        return !op.link_lost and !op.core.quit and op.core.ready and op.link_epoch == op.core.epoch;
    }

    fn stopped(op: *const ShellUploadOp) bool {
        return op.stop or (op.canceled != null and op.canceled.?.*);
    }

    fn checkTarget(op: *const ShellUploadOp) error{ Canceled, TargetChanged }!void {
        if (op.stopped()) return error.Canceled;
        if (!op.onLink()) return error.TargetChanged;
        // Another client holds the fs block this upload's run made: the run says why.
        if (op.bound and !op.owner.?.owned.*) return error.Canceled;
        if (op.folder != null) {
            if (op.generation != op.core.services.scope or !op.core.isSelected(op.session)) return error.TargetChanged;
        } else if (op.generation != op.core.composerGeneration(op.session, op.block)) return error.TargetChanged;
    }

    /// `err` as the person is told of it: what is refused for a pane of another host is that
    /// host's to give, and says nothing of the server's own machine (#1330).
    fn blamed(op: *const ShellUploadOp, err: anyerror) anyerror {
        if (op.rex_host == null) return err;
        return switch (err) {
            // No answer is one too: a host that is off or away. Once the item may be in place the
            // upload ends without an error, so nothing was published.
            error.Unsupported, error.NoHelper, error.ServerRefused, error.Timeout => error.OtherHost,
            else => err,
        };
    }

    fn checkEffect(op: *const ShellUploadOp) error{ Canceled, TargetChanged, Busy }!void {
        try op.checkTarget();
        if (op.writing_path and op.effect_frame != null) {
            const entry = op.core.shownEntry(op.block) orelse return error.TargetChanged;
            if (entry.write_inflight or entry.input.items.len != 0) return error.Busy;
        }
    }

    fn active(ctx: *anyopaque) bool {
        const op: *ShellUploadOp = @ptrCast(@alignCast(ctx));
        const self = op.core;
        self.lock.lock();
        defer self.lock.unlock();
        op.checkTarget() catch return false;
        return true;
    }

    fn sent(ctx: *anyopaque, n: usize) void {
        const op: *ShellUploadOp = @ptrCast(@alignCast(ctx));
        op.core.shell_upload_sent.store(n, .release);
    }

    fn remember(self: *ShellUploadOp, gpa: Allocator, block: []const u8) Allocator.Error!void {
        const copy = try gpa.dupe(u8, block);
        for (&self.blocks) |*slot| if (slot.* == null) {
            slot.* = copy;
            return;
        };
        gpa.free(copy);
        return error.OutOfMemory;
    }

    fn forget(self: *ShellUploadOp, gpa: Allocator, block: []const u8) void {
        for (&self.blocks) |*slot| if (slot.*) |kept| {
            if (std.mem.eql(u8, kept, block)) {
                gpa.free(kept);
                slot.* = null;
                return;
            }
        };
    }

    /// Another client was named the owner of `block`, or may hold it. From then on the block is
    /// not this upload's to close, whether it was remembered yet or not: a notice can come between
    /// a helper's answer and the moment the upload takes note of its id.
    fn letGo(self: *ShellUploadOp, gpa: Allocator, block: []const u8) void {
        if (self.isForeign(block)) return;
        const copy = gpa.dupe(u8, block) catch {
            self.foreign_all = true;
            return;
        };
        self.foreign.append(gpa, copy) catch {
            gpa.free(copy);
            self.foreign_all = true;
        };
    }

    /// Every block the upload remembers so far, and every one still being made: for a notice that
    /// named no block. A helper is read against the count of such notices when its answer comes,
    /// so one made since lets go as it is remembered.
    fn letGoAll(self: *ShellUploadOp, gpa: Allocator) void {
        self.unnamed += 1;
        for (self.blocks) |slot| if (slot) |kept| self.letGo(gpa, kept);
    }

    /// This client was named the owner of `block` again: the block is this upload's to close once more.
    fn takeBack(self: *ShellUploadOp, gpa: Allocator, block: []const u8) void {
        var i: usize = 0;
        while (i < self.foreign.items.len) {
            if (std.mem.eql(u8, self.foreign.items[i], block)) gpa.free(self.foreign.orderedRemove(i)) else i += 1;
        }
    }

    /// Whether another client holds `block`, or may: not this upload's to close.
    fn isForeign(self: *const ShellUploadOp, block: []const u8) bool {
        if (self.foreign_all) return true;
        for (self.foreign.items) |kept| if (std.mem.eql(u8, kept, block)) return true;
        return false;
    }

    fn freeBlocks(self: *ShellUploadOp, gpa: Allocator) void {
        for (&self.blocks) |*slot| if (slot.*) |kept| {
            gpa.free(kept);
            slot.* = null;
        };
        for (self.foreign.items) |kept| gpa.free(kept);
        self.foreign.clearAndFree(gpa);
    }

    /// Register this upload and give it the private stage name and marker it uses.
    fn prepare(op: *ShellUploadOp, core: *Core) void {
        var random: [16]u8 = undefined;
        core.io.random(&random);
        op.stage_name = shell_upload.stageName(random);
        core.io.random(&random);
        op.marker = shell_upload.marker(random);
        core.shell_upload = op;
    }

    /// Release everything the upload kept unless another upload replaced it meanwhile.
    fn finish(op: *ShellUploadOp, core: *Core) void {
        if (core.shell_upload) |current| {
            if (current == op) core.shell_upload = null;
        }
        op.freeBlocks(core.gpa);
        if (op.rex_host) |record| {
            op.rex_host = null;
            core.gpa.free(record);
        }
        if (op.cwd) |cwd| {
            op.cwd = null;
            core.gpa.free(cwd);
        }
    }
};

/// A `download_begin` waiting for its answer. Lives on the asking thread's stack and is reached
/// only through `Core.download`, under Core.lock.
const DownloadOp = struct {
    id: u64,
    gpa: Allocator,
    answer: ?[]u8 = null,
};

/// What the app reads of a `download_begin` answer.
const DownloadAnswer = struct {
    status: []const u8,
    ticket: ?[]const u8 = null,
    path: ?[]const u8 = null,
    name: ?[]const u8 = null,
    size: ?i64 = null,
    version: ?[]const u8 = null,
    code: ?[]const u8 = null,
    message: ?[]const u8 = null,
};

fn downloadAnswer(gpa: Allocator, payload: ?json.Value, err: ?protocol.ResponseError) Allocator.Error![]u8 {
    const options: json.Stringify.Options = .{ .emit_null_optional_fields = false };
    if (err) |e| return json.Stringify.valueAlloc(gpa, DownloadAnswer{ .status = "error", .code = e.code, .message = e.message }, options);
    const result = payload orelse json.Value.null;
    const current = if (model.get(result, "not_modified")) |v| v == .bool and v.bool else false;
    const ticket = model.str(model.get(result, "ticket"));
    if (!current and ticket == null)
        return json.Stringify.valueAlloc(gpa, DownloadAnswer{ .status = "error", .code = "invalid", .message = "the server sent no ticket" }, options);
    return json.Stringify.valueAlloc(gpa, DownloadAnswer{
        .status = if (current) "not_modified" else "ok",
        .ticket = if (current) null else ticket,
        .path = model.str(model.get(result, "path")),
        .name = model.str(model.get(result, "name")),
        .size = model.int(model.get(result, "size")),
        .version = model.str(model.get(result, "version")),
    }, options);
}

/// The open file a download writes to, and the cancel generation it was started in.
const FetchTarget = struct {
    core: *Core,
    generation: u64,
    fd: c_int,

    fn write(ctx: *anyopaque, bytes: []const u8) anyerror!void {
        const self: *FetchTarget = @ptrCast(@alignCast(ctx));
        var rest = bytes;
        while (rest.len != 0) {
            const n = std.c.write(self.fd, rest.ptr, rest.len);
            if (n < 0) {
                if (std.c._errno().* == @backingInt(std.c.E.INTR)) continue;
                return error.WriteFailed;
            }
            rest = rest[@intCast(n)..];
        }
    }

    fn active(ctx: *anyopaque) bool {
        const self: *FetchTarget = @ptrCast(@alignCast(ctx));
        return self.core.download_cancel.load(.acquire) == self.generation;
    }
};

/// A request that a thread other than the control thread sends and waits for (`Core.ask`).
const Ask = struct {
    id: u64 = 0,
    done: bool = false,
    /// The address the control connection reached when the answer came: a ticket in the
    /// answer was issued there. Owned.
    address: ?[]u8 = null,
    /// The answer as JSON text; null when the server refused the request.
    payload: ?[]u8 = null,
    take_ports: bool = false,
    reply_arena: ?std.heap.ArenaAllocator = null,
    ports_payload: ?json.Value = null,
    /// Why the server refused it.
    code: ?[]u8 = null,
    message: ?[]u8 = null,

    fn deinit(self: *Ask, gpa: Allocator) void {
        if (self.reply_arena) |*arena| arena.deinit();
        if (self.payload) |p| gpa.free(p);
        if (self.address) |a| gpa.free(a);
        if (self.code) |c| gpa.free(c);
        if (self.message) |m| gpa.free(m);
        self.* = .{};
    }

    /// The string `name` of the answer, parsed with `arena`.
    fn string(self: *const Ask, arena: Allocator, name: []const u8) ?[]const u8 {
        const text = self.payload orelse return null;
        const value = json.parseFromSliceLeaky(json.Value, arena, text, .{}) catch return null;
        return model.str(model.get(value, name));
    }
};

/// A pane's ports as the app reads them, from its own ask (`Core.panePorts`) and as the host is told a followed
/// pane's (`Core.noteFollowedPorts`): what `protocol.portsAnswer` read of the server's reply, and which read of the
/// pane it is (`read`, [PortsWatch]).
const PortsList = struct { status: []const u8, ports: []const protocol.ListeningPort, total: usize, read: u64 };

/// Why a read of a pane's ports has no list: the server refused, or nothing answered.
const PortsRefusal = struct { status: []const u8 = "error", code: []const u8, message: []const u8, read: u64 };

/// The pane whose ports the app asked for last (`Core.panePorts`), followed from then on (#799): each of its
/// `ports_changed` makes the core read the list again (`requestFollowedPorts`) and tell it to the host
/// (`noteFollowedPorts`). The follow ends with the intent `portsUnfollow`, when another pane is asked for and when
/// the link goes: nothing is asked while none is followed.
const PortsWatch = struct {
    /// Owned. Null while none is followed.
    block: ?[]u8 = null,
    /// Counts the follows: a read sent for one before tells nothing (`Pending.ports_follow`).
    serial: u64 = 0,
    /// Counts the reads of the list, the app's asks as the event's. Each answer names its own, and the newest list is
    /// the one with the greatest: a list can reach the app after one read later than it (`Core.panePorts` on a thread
    /// of its own, the others as reports).
    reads: u64 = 0,
    /// The read an event asked for while it is on its way; 0 when none is.
    reading: u64 = 0,
    /// An event came while that read was on its way: its answer is read again after.
    again: bool = false,

    /// The app asked for the ports of `block`: from now its changes are followed. Without memory for its id none is
    /// followed: the app's question is still answered.
    fn follow(w: *PortsWatch, gpa: Allocator, block: []const u8) void {
        w.end(gpa);
        w.block = gpa.dupe(u8, block) catch return;
    }

    /// Nothing is followed any more, and no read on its way tells.
    fn end(w: *PortsWatch, gpa: Allocator) void {
        if (w.block) |old| gpa.free(old);
        w.block = null;
        w.serial += 1;
        w.reading = 0;
        w.again = false;
    }

    fn deinit(w: *PortsWatch, gpa: Allocator) void {
        if (w.block) |old| gpa.free(old);
        w.* = .{};
    }
};

const too_old_message = "This remote's Rex server is too old to forward ports.";
const no_shell_there = "The pane runs on another machine, and Rex could not start a shell there. It may be out of reach.";
const other_host_message = "The pane runs on another machine, and Rex could not forward a port from it.";
const port_taken_message = "This port of the phone is already in use.";
const other_port_message = "Velo forwards it to another port of this phone now. Stop that one first.";

/// A forward that is restored (`Core.forwardRestore`): the server it is kept for, by the `host_id` it
/// says, the phone's port it takes, and the number of this try, which the app allows
/// (`Core.forwardRestorable`). `taken_back` is `forwardRestore`'s own: set once the app allows it no more.
pub const Restore = struct { server: []const u8, local_port: u16, ticket: u64, taken_back: ?*const bool = null };

/// A try to restore a forward that the app allows on this link, and where the one that runs hears that
/// it does no more.
const Permit = struct { ticket: u64, taken_back: ?*bool = null };

/// The connections one forward serves at a time. Any app on the phone can connect to its
/// port, and each connection costs a task here and a stream on the remote. A browser that
/// loads a page keeps a handful per origin, so a development page never comes near this.
pub const forward_connections_max = 64;

/// The exact terminal and callback retained across the screen mark and the consent dialog.
const CallbackConsent = struct {
    pane: []u8,
    hint: url_open.Callback,
    generation: u64,
    seq: i64,
    watch: ?CallbackWatch = null,

    fn init(gpa: Allocator, pane_id: []const u8, hint: url_open.Callback, generation: u64, seq: i64) !CallbackConsent {
        const block = try gpa.dupe(u8, pane_id);
        errdefer gpa.free(block);
        const host = try gpa.dupe(u8, hint.host);
        errdefer gpa.free(host);
        var copy = hint;
        copy.host = host;
        copy.address = try gpa.dupe(u8, hint.address);
        return .{ .pane = block, .hint = copy, .generation = generation, .seq = seq };
    }

    fn deinit(self: CallbackConsent, gpa: Allocator) void {
        gpa.free(self.pane);
        gpa.free(self.hint.host);
        gpa.free(self.hint.address);
        if (self.watch) |w| w.deinit(gpa);
    }

    fn matches(self: CallbackConsent, pane_id: []const u8, hint: url_open.Callback) bool {
        return std.mem.eql(u8, self.pane, pane_id) and self.hint.port == hint.port and self.hint.pid == hint.pid and
            std.mem.eql(u8, self.hint.host, hint.host) and std.mem.eql(u8, self.hint.address, hint.address);
    }
};

/// An OAuth forward belongs to the listener found before Velo asked for approval.
const CallbackWatch = struct {
    call: []u8,
    pane: []u8,
    bind: []u8,
    since: []u8,
    pid: i64,

    fn init(gpa: Allocator, call: []const u8, pane_id: []const u8, matched: url_open.CallbackListener) !CallbackWatch {
        const approved = try gpa.dupe(u8, call);
        errdefer gpa.free(approved);
        const source = try gpa.dupe(u8, pane_id);
        errdefer gpa.free(source);
        const bind = try gpa.dupe(u8, matched.bind);
        errdefer gpa.free(bind);
        return .{ .call = approved, .pane = source, .bind = bind, .since = try gpa.dupe(u8, matched.since), .pid = matched.pid };
    }

    fn deinit(self: CallbackWatch, gpa: Allocator) void {
        gpa.free(self.call);
        gpa.free(self.pane);
        gpa.free(self.bind);
        gpa.free(self.since);
    }
};

const CallbackOpen = struct { call: []const u8, hint: url_open.Callback };

/// How many forwards the cores of this process made: the next one's number.
var forwards_made: std.atomic.Value(u64) = .init(0);

/// A loopback listener relayed over a detached Rex tunnel block (#226).
const Forward = struct {
    /// What the app calls it (`id`). No other forward of this process has it, while the blocks of two servers
    /// can have one id.
    number: u64,
    session: []u8,
    block: []u8,
    /// The server that has `block`, by the `host_id` it says (#1421); "" for one that says none. Settled before
    /// the forward is made (`awaitServer`), but for a sign-in's, which nobody restores and which does not wait
    /// for it. Another server can answer at the address on a later link.
    server: []u8 = &.{},
    /// The try that made it, for a restored one (`Restore.ticket`).
    ticket: ?u64 = null,
    /// The other host of the server that dials `host`:`port`, by the server's record of it; null
    /// for the server's own machine (#1330).
    rex_host: ?[]u8 = null,
    host: []u8,
    port: u16,
    local_port: u16,
    listener: std.Io.net.Server,
    other_listener: ?std.Io.net.Server = null,
    callback: ?CallbackWatch = null,
    callback_until: i64 = 0,
    /// Relay only after the browser accepted the URL and Rex accepted our reply to its caller.
    callback_phase: union(enum) { prepared, replying: u64, active } = .prepared,
    /// Its accept loop and the connections it relays.
    tasks: std.Io.Group = .init,
    // Under `Core.lock`:
    /// Connections it relays now.
    connections: u32 = 0,
    /// This link is attached to `session` and owns `block`: a new block is the caller's.
    claimed: bool = true,
    /// How many notices have let the block go since the forward began. A claim asked for while one
    /// came is not made: the notice names a later owner than the claim's answer does.
    let_go: usize = 0,
    closing: bool = false,
    /// The remote has no such block or session any more: the next tap, or the app for a forward
    /// the person chose to restore (`forwardRestore`), makes the forward again.
    gone: bool = false,

    fn destroy(self: *Forward, gpa: Allocator) void {
        gpa.free(self.session);
        gpa.free(self.block);
        gpa.free(self.server);
        if (self.rex_host) |record| gpa.free(record);
        gpa.free(self.host);
        if (self.callback) |watch| watch.deinit(gpa);
        gpa.destroy(self);
    }
};

/// The phone's `127.0.0.1:port`, or a free port when another program has it or Android
/// keeps it from apps (below 1024).
pub fn listenLoopback(port: u16) !std.Io.net.Server {
    return listenOn(port) catch |err| switch (err) {
        error.AddressInUse, error.AccessDenied => listenOn(0),
        else => err,
    };
}

/// A listener on `127.0.0.1:port`. The connections of an earlier listener that wait out
/// TIME_WAIT do not keep the port from it (`SO_REUSEADDR`), so a forward stopped and made
/// again keeps its port, and with it the page's origin. A listening socket still keeps the
/// port: `SO_REUSEPORT`, which `std.Io.net` sets with `reuse_address`, would share it.
fn listenOn(port: u16) !std.Io.net.Server {
    const linux = std.os.linux;
    const rc = linux.socket(linux.AF.INET, linux.SOCK.STREAM | linux.SOCK.CLOEXEC, 0);
    if (linux.errno(rc) != .SUCCESS) return error.SystemResources;
    const fd: linux.fd_t = @intCast(rc);
    errdefer _ = linux.close(fd);
    const on: c_int = 1;
    if (linux.errno(linux.setsockopt(fd, linux.SOL.SOCKET, linux.SO.REUSEADDR, std.mem.asBytes(&on), @sizeOf(c_int))) != .SUCCESS)
        return error.SystemResources;
    var address: linux.sockaddr.in = .{ .port = std.mem.nativeToBig(u16, port), .addr = std.mem.nativeToBig(u32, 0x7f00_0001) };
    switch (linux.errno(linux.bind(fd, @ptrCast(&address), @sizeOf(linux.sockaddr.in)))) {
        .SUCCESS => {},
        .ADDRINUSE => return error.AddressInUse,
        .ACCES, .PERM => return error.AccessDenied,
        else => return error.Unexpected,
    }
    if (linux.errno(linux.listen(fd, 128)) != .SUCCESS) return error.Unexpected;
    var len: linux.socklen_t = @sizeOf(linux.sockaddr.in);
    if (linux.errno(linux.getsockname(fd, @ptrCast(&address), &len)) != .SUCCESS) return error.Unexpected;
    return .{
        .socket = .{ .handle = fd, .address = .{ .ip4 = .loopback(std.mem.bigToNative(u16, address.port)) } },
        .options = {},
    };
}

fn forwardAnswer(gpa: Allocator, port: u16) Allocator.Error![]u8 {
    return std.fmt.allocPrint(gpa, "{{\"status\":\"ok\",\"port\":{d}}}", .{port});
}

/// The answer for one that the app ends by its `id`: a sign-in's, and a restored one.
fn namedAnswer(gpa: Allocator, port: u16, id: []const u8) Allocator.Error![]u8 {
    return json.Stringify.valueAlloc(gpa, .{ .status = "ok", .port = port, .id = id }, .{});
}

fn forwardRefusal(gpa: Allocator, code: []const u8, message: []const u8) Allocator.Error![]u8 {
    return json.Stringify.valueAlloc(gpa, .{ .status = "error", .code = code, .message = message }, .{});
}

const Note = union(enum) {
    pane_report: []u8,
    pane_write: struct { text: []u8, tag_len: usize, result: Core.PaneWriteResult },
    /// The tag, then the lines.
    pane_screen: struct { text: []u8, tag_len: usize },
    /// The address that issued the token, then the token.
    token: struct { address: []u8, token: []u8 },
    err: struct { code: []u8, message: []u8, fix: []u8, hop: []u8 },
    /// The call of a request the host opens (the first `call_len` bytes), then its `UrlOpen.handoff`.
    url_open: struct { text: []u8, call_len: usize },
    /// The call of a request of another action the host performs (the first `call_len` bytes),
    /// then its `Actions.handoff`.
    action: struct { text: []u8, call_len: usize },
    /// A session, or a tab, made for a `newSession` or `newWindow` intent: its id, then the tab's ("" for a session),
    /// and the number the intent was sent with.
    created: struct { text: []u8, session_len: usize, tag: ?i64 },
    /// For the host's `onPrompt`: the call (the first `call_len` bytes), then the question's
    /// handoff, or the notice that it ended (`ask` false).
    prompt: struct { text: []u8, call_len: usize, ask: bool },
};

extern "android" fn ANativeWindow_release(window: *anyopaque) void;

/// The control handshake of one address of a locator (`reach.Handshake.greet`): the hello,
/// with the token that address issued, then the welcome. The welcome's parts live in
/// `arena` until the connection is served.
const ControlGreet = struct {
    core: *Core,
    /// The connection this greeting belongs to (`Core.epoch`). One that was replaced
    /// (`Core.connect`) or whose core ends (`Core.destroy`) is stopped at once:
    /// `Core.endGreeting` shuts its socket, and the wait for the welcome ends.
    epoch: u64,
    /// The remote's tokens as the app kept them (`Core.token`).
    tokens: ?[]const u8,
    /// Why the greeting failed, in the words `serve` uses.
    reason_buf: *[160]u8,
    reason: *[]const u8,
    arena: std.heap.ArenaAllocator,
    /// The welcome of the address that answered.
    welcome: Welcome = undefined,
    /// The connection while it is greeted, under `hold`: only `Core.endGreeting` reaches
    /// it from another thread, and only to shut it down. Nothing once it is greeted.
    hold: pane.Lock = .{},
    ws: ?*WebSocket = null,

    const Welcome = @FieldType(protocol.Incoming, "welcome");

    fn greet(ctx: ?*anyopaque, ws: *WebSocket, address: []const u8) anyerror!void {
        const self: *ControlGreet = @ptrCast(@alignCast(ctx.?));
        const gpa = self.core.gpa;
        // The token this address issued goes to this address alone (`Tokens.zig`).
        const token = try tokens_mod.get(gpa, self.tokens, address);
        defer if (token) |t| gpa.free(t);
        const hello = blk: {
            self.core.lock.lock();
            defer self.core.lock.unlock();
            const label = self.core.client_label[0..self.core.client_label_len];
            break :blk protocol.hello(gpa, client_version, token, label) catch |err| switch (err) {
                // Only a token too large even without the label requires a new client.
                error.HelloTooLarge => protocol.hello(gpa, client_version, null, label) catch return error.OutOfMemory,
                error.OutOfMemory => return error.OutOfMemory,
            };
        };
        defer gpa.free(hello);
        ws.sendText(hello) catch |err| return self.failed(err);

        const first = (ws.recv() catch |err| return self.failed(err)) orelse {
            self.reason.* = Core.closeReason(ws, self.reason_buf);
            return error.NoWelcome;
        };
        self.welcome = switch (protocol.parse(self.arena.allocator(), first.data) catch .other) {
            .welcome => |w| w,
            else => {
                self.reason.* = "the server did not send a welcome";
                return error.NoWelcome;
            },
        };
    }

    /// `reach.Handshake.connected`: the connection is noted, so that `Core.endGreeting`
    /// can shut it down while the welcome is waited for.
    fn connected(ctx: ?*anyopaque, ws: *WebSocket) void {
        const self: *ControlGreet = @ptrCast(@alignCast(ctx.?));
        self.hold.lock();
        self.ws = ws;
        self.hold.unlock();
    }

    /// `reach.Handshake.released`: the connection is dropped, and no thread reaches it
    /// through this greeting any more.
    fn released(ctx: ?*anyopaque, ws: *WebSocket) void {
        const self: *ControlGreet = @ptrCast(@alignCast(ctx.?));
        self.release(ws);
    }

    /// No thread reaches `ws` through this greeting from now on.
    fn release(self: *ControlGreet, ws: *WebSocket) void {
        self.hold.lock();
        if (self.ws == ws) self.ws = null;
        self.hold.unlock();
    }

    /// `reach.Handshake.stopped`: the connection was replaced, or the core is ending.
    fn stopped(ctx: ?*anyopaque) bool {
        const self: *ControlGreet = @ptrCast(@alignCast(ctx.?));
        self.core.lock.lock();
        defer self.core.lock.unlock();
        return self.core.quit or self.core.epoch != self.epoch;
    }

    fn failed(self: *ControlGreet, err: anyerror) anyerror {
        self.reason.* = @errorName(err);
        return err;
    }
};

/// The method the one dispatch of a row's action goes as (#1394): the action's name and its
/// arguments are its payload (`row_menu.action`).
const client_action_method = "client.action";

/// How long a file browser's answer to a row's menu is waited for (#1394): a block without the
/// method refuses at once; one that does not answer in time has no menu.
const row_menu_wait_ms: i64 = 2_000;

/// What `Core.rowMenu` answers the app (#1394), as `ui/RowMenu.kt` reads it: `ok` with the rows
/// as the app shows them and the path they are on (Copy Path's), `none` when the block has no
/// menu for the cell, and `stale` when the ask no longer stands. The actions stay in the core.
const RowMenuAnswer = struct {
    status: []const u8 = "stale",
    path: []const u8 = "",
    rows: []const row_menu.Row = &.{},
};

/// The one row menu a gesture on a file browser's pane asked for (#1394), from `Core.rowMenuAt`
/// until it is run, closed, replaced by a newer gesture, or dropped with the link or the model.
/// What `Core.rowMenuStands` compares the pane with, and the rows of the answer once read. Under
/// `lock`; no pointer to it is kept across the ask's wait, which finds it by `ticket` after.
const RowMenuSlot = struct {
    /// What the app names the menu by; never 0.
    ticket: u64,
    /// `Core.epoch` when asked: another link ends it.
    link_epoch: u64,
    /// `Entry.serial` of its pane: a pane made anew under the same id is another.
    serial: u64,
    /// The session, block and window it was asked in and of (owned): the menu stands only there.
    session: []u8,
    block: []u8,
    window: []u8,
    /// The surface point of the gesture, and the cell of the live grid it met: until the menu
    /// is done that point must be that cell of that grid, or its rows are not the ones seen.
    x: f32,
    y: f32,
    cell: pane.Pane.LiveCell,
    /// `asking` while `rowMenu` waits; `shown` once it read the answer; `none` when there is no
    /// menu (refused, unsupported, unanswered): the app closes that too, a stale one it never sees.
    state: enum { captured, asking, shown, none },
    /// Owns the answer's rows (`menu`) and the words they were read from.
    arena: std.heap.ArenaAllocator,
    menu: ?row_menu.Menu = null,

    fn destroy(self: *RowMenuSlot, gpa: Allocator) void {
        self.arena.deinit();
        gpa.free(self.session);
        gpa.free(self.block);
        gpa.free(self.window);
        gpa.destroy(self);
    }
};

pub const Core = struct {
    gpa: Allocator,
    host: Host,
    /// How connections reach the server. Borrowed: the caller keeps the CA directories
    /// and the dialer's context alive until `destroy`.
    net: Net,
    px_per_sp: f32,
    threaded: std.Io.Threaded,
    io: std.Io,
    control: ?std.Thread = null,

    /// Serializes callbacks and owns the baseline actually handed to the host. Captures
    /// can reach this lock out of order; never diff against a capture that was skipped.
    host_lock: pane.Lock = .{},
    delivered_seq: u64 = 0,
    state_gen: u64 = 0,
    last_state: ?model.StateSnapshot = null,
    patch_buf: std.ArrayList(u8) = .empty,

    lock: pane.Lock = .{},
    quit: bool = false,
    /// Bumped by connect/destroy: the control thread drops what it is doing.
    epoch: u64 = 0,
    /// The server's locator (`net/Endpoint.zig`) as given, trimmed: what the control
    /// connection dials, and the data streams until it answered. Empty when there is
    /// nothing to connect to.
    server: []u8 = &.{},
    /// Where the control connection of `server` last got its welcome: the address it
    /// reached (`net/Reach.zig`: `server` with the port written out when it names none and
    /// another answered). The data streams, uploads, downloads and tunnels dial it, so
    /// each reaches the server whose tickets it carries. Owned; null until a control
    /// connection answered, and from a change of the target.
    reached: ?[]u8 = null,
    /// The greeting of the control connection in progress (`runConnection`), which
    /// `endGreeting` can stop. Under `lock`.
    greeting: ?*ControlGreet = null,
    /// The ticket of the last `downloadBegin` answer that had one, with the address that
    /// issued it: `downloadFetch` and `downloadRelease` send it there, and nowhere else.
    download_ticket: Issued = .{},
    /// The reconnect tokens of `server` as the app keeps them (`rex/Tokens.zig`): a JSON
    /// object of the address that issued each. What each address's hello carries. Owned.
    token: ?[]u8 = null,
    client_label: [protocol.max_hello_bytes]u8 = undefined,
    client_label_len: usize = 0,
    status: model.Status = .idle,
    /// The control API revision the welcome settled on; null until it names one.
    control_api_revision: ?i64 = null,
    /// The running server's version from `server.version`; "" until it says.
    server_version: []u8 = &.{},
    /// The commit, the platform and the API revision of its own that `server.version` names
    /// (#620): ""/null until it says, or when it does not.
    server_commit: []u8 = &.{},
    server_platform: []u8 = &.{},
    server_api_revision: ?i64 = null,
    /// The `host_id` of the machine and account the server runs as, from `server.status`
    /// (#855); "" until it says, and once the link is down.
    server_host_id: []u8 = &.{},
    /// The live Rex instance: null until known, empty only when this server has no instance ID.
    server_instance_id: ?[]u8 = null,
    /// Whether the server has `session.new_layer`, from its answer to `new_layer_check`; null
    /// until it answers, and while not connected (#664).
    new_layer_offered: ?bool = null,
    can_clear_terminal: bool = false,
    /// The server's terminal creator gives its blocks `reset` (`block_creator.list`, #647): Reset
    /// Terminal is offered while it does, on this connection.
    can_reset_terminal: bool = false,
    /// The server's terminal creator gives its blocks `program_resume_records`
    /// (`block_creator.list`, #800): a pane's resume records are asked while it does, on this
    /// connection, and a server without the method is asked none.
    resume_records_offered: bool = false,
    /// The server's terminal creator gives its blocks `set_theme` (`block_creator.list`, #1158):
    /// the blocks this client owns are told the phone's terminal palette while it does, on this
    /// connection.
    theme_offered: bool = false,
    /// A bootstrap succeeded for this server: later failures are `reconnecting`.
    ever_connected: bool = false,
    /// The epoch whose connection stopped on a failure retrying cannot fix
    /// (`permanentFailure`): nothing connects, data streams included, until connect,
    /// disconnect or destroy changes the epoch.
    stopped: ?u64 = null,
    /// True while the control thread waits between two tries (`Core.sleep`), under `lock`: a
    /// `wakeBetweenTries` ends that wait, and at any other time it is only remembered.
    in_backoff: bool = false,
    /// A `wakeBetweenTries` that came while waiting: the wait ends and the tries start over (#801). Under `lock`.
    woken: bool = false,
    /// A `wakeBetweenTries` that came while no wait was under way — while a dial was in
    /// progress, say — remembered for the failure that dial ends in: the tries start over
    /// from the first gap then (#801). Cleared when the wait for a failure begins, when the
    /// epoch changes and when a connection that reached its bootstrap ends. Under `lock`.
    wake_pending: bool = false,

    // Control connection.
    ws: ?*WebSocket = null,
    /// The writer thread is running and sends `outbox`.
    link_up: bool = false,
    /// Bootstrap is done: requests can be sent.
    ready: bool = false,
    /// The control thread must drop the connection (bootstrap failed).
    drop_link: bool = false,
    drop_reason: []const u8 = "",
    outbox: std.ArrayList([]u8) = .empty,
    pending: std.AutoHashMapUnmanaged(u64, Pending) = .empty,
    /// The requests on their way whose answers the core times (`Awaited`), by request id
    /// (#613). What one waits for is its entry in `pending`; its mark stays where it is
    /// (`view_inflight`, an `asked` attachment). An answer reads this alone (`heard`), and
    /// the writer gives a lost one up by its rule (`loseAwaited`). An entry goes with its
    /// answer, its giving up, the link, and the mark it timed (`unawait`): none outlives it.
    awaited: std.AutoArrayHashMapUnmanaged(u64, Awaited) = .empty,
    /// What is typed for the tab, pane or session the person asked for last, while it is on its way (#1353, #1361).
    held_input: ?HeldInput = null,
    /// The creates on their way, by request id (#796): what is sent again when a connection
    /// ends without its answer (`CreateAgain`).
    creates_sent: std.AutoHashMapUnmanaged(u64, SentCreate) = .empty,
    /// The creates on their way that ask for a shell on another host (`markHostCreate`).
    host_creates: std.AutoHashMapUnmanaged(u64, void) = .empty,
    /// The creates whose answer the link took with it (#796): sent once more, with the key
    /// of the first attempt, on the next connection to their remote that honours the key
    /// within `create_again_ms`, and never after that.
    creates_again: std.ArrayList(CreateAgain) = .empty,
    /// The `downloadBegin` waiting for its answer, if any.
    download: ?*DownloadOp = null,
    /// Bumped by `downloadCancel`: a running `downloadFetch` ends.
    download_cancel: std.atomic.Value(u64) = .init(0),
    /// The port forwards (#226), in the order they were made.
    forwards: std.ArrayList(*Forward) = .empty,
    /// Ordinary tunnel creates whose returned block is not yet registered.
    ordinary_forward_creates: usize = 0,
    /// The tries to restore a forward that the app allows on this link (`forwardRestorable`, #1421).
    restorable: std.ArrayList(Permit) = .empty,
    /// How many links ended: an answer of a link that did says nothing on the next one.
    links_ended: u64 = 0,
    /// The link whose sweep ended (`forwardSweep`): a restore on another one sweeps first.
    swept_link: ?u64 = null,
    /// This link's server said which one it is (`server_host_id`), or that it does not say (#1421). One that does
    /// not answer in time is taken as one that does not say.
    server_said: bool = false,
    server_waiters: if (builtin.is_test) usize else void = if (builtin.is_test) 0 else {},
    /// The app's connection is being destroyed (`retireCloses`): no forward is made for it any more.
    retired: bool = false,
    sweep_waiters: if (builtin.is_test) usize else void = if (builtin.is_test) 0 else {},
    /// How long an answer that can be another host's is waited for: what a tunnel says of itself, a
    /// new tunnel, and the process of a terminal to upload to. A test shortens it.
    host_wait_ms: i64 = ticket_wait_ms,
    /// While a sign-in tunnel is made, the sweep must not close its block as an orphan.
    callback_setup: union(enum) { idle, creating, checking: []const u8 } = .idle,
    /// After the path frame leaves, input waits for its answer or the link's end, even if
    /// the upload worker finished. Owns `block` until then.
    shell_path_write: ?struct { id: u64, block: []const u8, deadline: i64, sent: bool = false } = null,
    /// The pane whose ports the app follows (#799), as its last `panePorts` left it.
    ports_watch: PortsWatch = .{},
    services: blocks_mod.Book = .{},
    dock_tab: ?DockTab = null,
    /// The session revision the last pane move ended with: the highest `revision` among
    /// the answers to its requests. An Undo is exact only for that layout, so it is refused
    /// once the session is newer (`undoMove`). Null until a move completes on this
    /// connection and selection, and again from the next move or Undo: an Undo has no redo.
    undo_revision: ?i64 = null,
    /// The close a person made last on this control connection, which the server keeps for
    /// `client.undo_close` (#631), and `undoCloseAvailable` says is kept: null once nothing
    /// can be asked for. A new connection's history is empty (`clearLink`).
    kept_close: ?KeptClose = null,
    // Captured at send time, not offers until the server answers. Request order, not answer order,
    // determines the latest successful close on this control connection.
    pending_closes: std.ArrayList(KeptClose) = .empty,
    last_close_sent: u64 = 0,
    last_close_confirmed: u64 = 0,
    /// The destroyed session `client.undo_close` brought back, which was shown when it went:
    /// shown again by the list answer that names it (`showUndone`). Owned.
    undo_show: ?[]u8 = null,
    /// Ignore a pre-restore session list delivered after a fresher list.
    last_list_answer: u64 = 0,
    last_undo_shown: u64 = 0,
    /// The sessions a person chose, one count for all (`showAsked`). A close remembers it, so
    /// that an undo shows its session again only while nobody chose another since.
    explicit_selects: u64 = 0,
    /// What is kept of the `session.resize_layer` requests of a floating layer, by layer id
    /// (owned keys): the box this device asked last while the held view may not show it,
    /// which the layer's next move or resize builds on, and the one request of the layer
    /// that is on its way with the box that waits behind it (#571, `layerBase`).
    asked: std.StringHashMapUnmanaged(AskedBox) = .empty,
    /// The panes this device asked to float (intents `float` and `minimizePane`) whose
    /// request is on its way, or which the held view may still tile, by block id (owned
    /// keys), each with the wait for its request, its session and its box: a second request
    /// to float one sends nothing (#573, `floatAsked`), and back on its session the state
    /// draws it floating (#680, `drawnView`).
    floating: std.StringHashMapUnmanaged(FloatNote) = .empty,
    /// Numbers the pane moves. Answers of an older move, or of an Undo (serial 0), leave
    /// `undo_revision` alone.
    move_serial: u64 = 0,
    next_id: u64 = 1,
    composer_gen: u64 = 1,
    composer: ?*Composer = null,
    /// The upload to the folder of a shell's terminal that runs now, if any ([ShellUploadOp]):
    /// its worker holds the core until it ends, and no other upload or composer send starts
    /// meanwhile. Under `lock`.
    shell_upload: ?*ShellUploadOp = null,
    /// The token of the upload the app started last (`shellUploadStart`); 0 before the first.
    shell_upload_token: u64 = 0,
    /// Notices, on this link, that a report was dropped which named no block: each may have told
    /// of any block, one a create is still waiting for the name of. Those for the whole link are
    /// counted in `unnamed_link`, those for one session in `unnamed_sessions`, by its id. Under `lock`.
    unnamed_link: usize = 0,
    unnamed_sessions: std.StringHashMapUnmanaged(usize) = .empty,
    /// Notices on this link that let a forward's block go, read while no forward held it yet as
    /// well: a forward made while one came does not hold its block for sure. Under `lock`.
    forward_notices: usize = 0,
    /// Whether that token was canceled (`shellUploadCancel`): its upload types no path.
    shell_upload_canceled: bool = false,
    /// Bytes of the current upload's archive the socket took so far (`shellUploadSent`).
    shell_upload_sent: std.atomic.Value(usize) = .init(0),
    /// The server's `block_creator.list` names the `com.superlogical.fs` creator with
    /// `upload_begin` (#1057); a server started with `--no-fs` names none.
    fs_upload_offered: bool = false,
    /// The same answer names the terminal creator with `terminal.format`: the helper the
    /// upload's staging runs in is read through it. A server without it cannot take the
    /// upload's first step.
    shell_helper_offered: bool = false,
    /// All three: an archive can go into the folder of a shell's terminal (`shellUpload`).
    can_upload_to_shell_folder: bool = false,
    /// An event arrived before the bootstrap response: read the state again after it.
    refresh_pending: bool = false,
    /// When the last control message arrived.
    last_rx_ms: i64 = 0,
    /// The silence probe for the current quiet period went out.
    probed: bool = false,

    /// This client's id from the welcome ("" before the first one): the `owner` of the
    /// blocks it owns.
    client_id: []u8 = &.{},

    // Model.
    sessions: std.ArrayList(model.Session) = .empty,
    selected: ?[]u8 = null,
    /// Bumped whenever `selected` changes; answers for an older selection are stale.
    select_gen: u64 = 0,
    /// With no session selected, show one (the server's pick, else the first listed).
    /// False after a `park` intent until selection or promotion resumes it.
    auto_pick: bool = true,
    /// The sessions this control connection is attached to, by session id (owned keys):
    /// every session that exists for this core, shown or not, as Rex for Mac keeps them
    /// (#505). `asked` until the `session.attach` answers or is lost. Selecting a session never
    /// detaches one; a destroyed session is forgotten. Empty while the link is down: the
    /// next bootstrap attaches them all again (`bootstrapAttach`).
    attached: std.StringHashMapUnmanaged(Attachment) = .empty,
    /// The last `session.bootstrap` failed: the next one names the selected session only,
    /// as before #505, in case one of the many it named was the reason. The others are
    /// attached one by one when the answer arrives. Cleared by a bootstrap that answers.
    bootstrap_failed: bool = false,
    /// The tab the user picked in a session that was not shown then (`selectWindow`
    /// naming it): the active one in the state until the server's view says which is.
    picked: ?Picked = null,
    picked_serial: u64 = 0,
    /// The person switched to the shown session, and which of its tabs waits for them is still to
    /// be looked for (`openWaitingTab`). It is looked for once per switch.
    waiting_tab_due: bool = false,
    /// When the looking ends (`ds.nowMs`): reports that come later move nobody.
    waiting_tab_until: i64 = 0,
    view_arena: ?std.heap.ArenaAllocator = null,
    view: ?model.View = null,
    /// Whether the held view is this connection's word (`Follow.view_current`).
    view_current: bool = false,
    /// Highest `session_view_changed` revision seen for the selected session.
    want_revision: i64 = -1,
    view_inflight: bool = false,
    view_again: bool = false,
    /// First request id that can confirm the latest block availability event (#1234).
    /// The server can answer an earlier session.view after the event at the same revision.
    view_floor: u64 = 0,
    /// The sessions the core does not show, by session id: every listed session but the
    /// selected one, also for a parked core, which shows none (#518).
    follows: std.StringHashMapUnmanaged(*Follow) = .empty,
    /// Lead blocks of the followed sessions' tabs, by block id.
    leads: std.StringHashMapUnmanaged(*Lead) = .empty,
    /// Terminal blocks of the selected session's minimized layers, by block id: no pane is
    /// drawn for them, so they are followed as lead blocks are (#233).
    stashed: std.StringHashMapUnmanaged(*Lead) = .empty,
    /// The terminal blocks of the followed sessions' tabs other than their lead blocks, by
    /// block id. Only their process is asked, for the program a tab's tile draws behind
    /// its face (#226): one request each at first and one per `process_changed`.
    beside: std.StringHashMapUnmanaged(*Lead) = .empty,
    /// The fence (intent `fence`): with a prefix, a session exists for this core only
    /// when its label starts with it or this core created it. "" is no fence.
    fence_prefix: []u8 = &.{},
    /// The person lets Rex users of this remote open links on this phone, in this remote's
    /// details (setting `remoteControl`, #546, one for each connection since #557). Off, every
    /// `client_perform_requested` is answered `not_supported`.
    remote_control: bool = false,
    /// Programs on this remote may copy to the phone's clipboard (setting `programCopy`, #650).
    program_copy: bool = false,
    /// The copy without its text that is being read (`programCopied`). A newer copy in the
    /// shown, focused pane replaces it; a copy from any other pane leaves it alone.
    clipboard_read: ?pane_events.ClipboardRead = null,
    /// The person has the tab balanced after a split or a close made on this phone (setting
    /// `autoBalanceSplits`, #666). Off, nothing is balanced but by Balance Splits.
    balance_after: bool = false,
    /// How long a close a person makes here is held for an undo: the seconds the setting
    /// `undoCloseSecs` asks for (#793), 60 until it says otherwise and 0 for Off, which asks
    /// the server for no hold and offers no undo.
    undo_close_secs: u16 = 60,
    /// The folder a session made here starts in (setting `newSessionFolder`, #1335), as the person
    /// typed it: the server takes a full path only. "" names none: the server picks the folder.
    new_session_folder: []u8 = &.{},
    /// The splits and closes of this device that wait to be balanced (`settleBalance`).
    balance_notes: std.ArrayList(BalanceNote) = .empty,
    /// The splits this device has seen, by session, and which came with a ratio of their own
    /// (#859): auto-balance tells of those it evens out (`seeSplits`). Kept over a session
    /// change and a lost link: a split keeps its id while it exists.
    seen_splits: std.ArrayList(SeenSplit) = .empty,
    /// The splits this phone's own requests made, by session and by the id the answer gave,
    /// until a view shows each (#859): told of never. A view of their session that does not
    /// show one drops it (#872). Owned.
    made_splits: std.ArrayList(MadeSplit) = .empty,
    /// The sessions of the splits this phone asked for whose answer the link took with it
    /// (#872), one entry for each request that was on its way: the server may have made the
    /// split, and no answer names it. The next view of a session that is this connection's
    /// word takes each split it shows for the first time as this phone's own, one entry each,
    /// and the entries of that session go with the view, taken or not. Kept over a session
    /// change, as the made splits are. Owned.
    unanswered_splits: std.ArrayList([]u8) = .empty,
    /// How many balances after this phone's own split or close moved a split that came with a
    /// ratio of its own: the state's `balanceNoticeId`, which the app shows a notice for each
    /// of (#859). A balance counts once, however many such splits it moved.
    balance_notice: u64 = 0,
    /// This connection declared the client's actions (`declareActions`).
    actions_declared: bool = false,
    /// The `call_id` of the request the host has and has not answered, of whichever action
    /// (`Host.onUrlOpen`, `Host.onAction`). Owned.
    url_call: ?[]u8 = null,
    /// Only a dispatched callback needs its caller's end event after handoff (#1056).
    callback_requester: ?[]u8 = null,
    callback_deadline: i64 = 0,
    callback_consent: ?CallbackConsent = null,
    /// The kind of link that request would open (`UrlOpen.Kind`): its answer is worded by it.
    url_kind: url_open.Kind = .web,
    /// The pace of the links this remote's requests open: one in `UrlOpen.quiet_ms`.
    url_pace: url_open.Pace = .{},
    /// Whether a request read now is one its caller still waits for, asked with Velo on screen (#559).
    url_gate: url_open.Gate = .{},
    /// The count (`seq`) of the last event read over this link. An answer carries the count of
    /// the moment the server made it, and `url_gate` compares the two.
    event_seq: i64 = 0,
    /// The request the core read and keeps until the server answers the mark sent after it.
    url_kept: ?UrlKept = null,
    /// The event count of the last request read (`performRequested`): of the one the core keeps
    /// or the person is asked about, should Velo leave the screen meanwhile (#563).
    url_seq: i64 = 0,
    /// The answer to a request read before this link was ready (`replyPerformed`), sent once it
    /// is. Owned.
    url_reply_held: ?[]const u8 = null,
    /// The question the host shows and the person has not answered (#657). One at a time: a server
    /// may ask another meanwhile, which is refused as busy (#1385).
    prompt_open: ?script_prompt.Open = null,
    /// The first fence command opts in, even if its prefix is empty. Lifting the fence
    /// does not stop tracking: a later prefix must still recognize our earlier creates.
    track_creations: bool = false,
    /// Owned session ids from `session.create` answers since opting in.
    made: std.StringHashMapUnmanaged(void) = .empty,
    /// A fenced core's panes outlived the control connection. Their stream restarts
    /// and new input wait for the selected session's attach answer.
    resume_pending: bool = false,

    // Panes.
    /// By block id: the terminal blocks of the selected session's view, and the demanded
    /// blocks of the other sessions that their followed views draw (`Entry.watched`).
    entries: std.StringHashMapUnmanaged(*Entry) = .empty,
    /// The blocks of sessions the core does not show that the app wants streamed now
    /// (`demandBlocks`): block id → session id, both owned. The app's wish, kept as given:
    /// a block has a pane only while the view of its session draws it as a terminal, and a
    /// block of the selected session is a pane by its view, whatever this holds. It outlives
    /// the control connection; another server or `destroy` drops it.
    demanded: std.StringHashMapUnmanaged([]u8) = .empty,
    /// Block id → what the UI shows for it. Keys and text are owned by the entries.
    blocks: std.StringHashMapUnmanaged(model.BlockInfo) = .empty,
    /// The block of another creator in the selected session last told it has focus (#1220).
    /// Owned; cleared when its entry is gone, unavailable, another session is shown or the link ends.
    focus_told: ?[]u8 = null,
    /// The row menu a gesture asked a file browser's pane for last (#1394), if any (`RowMenuSlot`):
    /// one at a time, the newest gesture's. Under `lock`.
    row_menu: ?*RowMenuSlot = null,
    /// The ticket of `row_menu`, what the app names it by. Counts up; never 0.
    row_menu_ticket: u64 = 0,
    /// Operating system account the server runs as; "" until `server.whoami` answers.
    account: []u8 = &.{},
    /// The account's home directory, from the last `process` answer; "" before the first.
    home: []u8 = &.{},
    next_serial: u64 = 1,
    /// Data stream threads that have not ended yet (including removed entries).
    live_streams: usize = 0,

    // Settings.
    font_sp: f32 = default_font_sp,
    /// Cell height in em of the font size: the line of the font the host draws, at the size
    /// whose 'M' fills a cell 0.6 em wide (setting `fontLineHeight`).
    line_height: f32 = 1.2,
    /// Margin around each terminal grid in px (setting `panePaddingPx`).
    pad_px: f32 = 0,
    /// Text too close to its background in contrast is drawn in a colour that reads (setting
    /// `textContrast`, #653). On, as the app's switch is by default.
    text_contrast: bool = true,
    /// The cursor shape a program that asks for none gets, and whether a program's own shape
    /// gives way to it (setting `cursor`, #652).
    cursor_style: pane.CursorStyle = .block,
    cursor_force: bool = false,
    /// The cursor's thickness, corners and gliding besides its shape (setting `cursor`, #906).
    cursor_look: pane.CursorLook = .{},
    /// Whether bold text is drawn in the theme's bright palette (setting `boldBright`, #908):
    /// off, always, or only in a light or a dark theme.
    bold_bright: pane.BoldBright = .off,
    /// The phone's terminal palette. Null follows each pane's own Rex theme.
    terminal_palette: ?pane.TerminalPalette = null,
    /// Counts the changes of the terminal palette (#1158): what a block was last told is
    /// compared with it.
    palette_generation: u32 = 0,
    /// The look of each appearance's slot, Light then Dark (setting `terminalLooks`,
    /// #1158): a palette this device may have asked the server for a block before its pane existed.
    device_looks: [2]?pane.TerminalPalette = .{ null, null },
    /// Rex's theme still to go back for blocks whose panes went away while the link was down (#1158).
    owed_restores: std.ArrayList(OwedRestore) = .empty,
    /// Colours for search match highlights and the active match (setting `searchColors`, #911).
    search_colors: pane.SearchColors = .{},

    pane_watches: ?pane_events.Watches = null,
    terminal_alerts: pane_events.TerminalAlerts = .{},

    // Host notifications collected under `lock`, delivered by `release`.
    dirty: bool = false,
    state_seq: u64 = 0,
    /// The first capture that must go out in full. Later captures inherit the request
    /// if they overtake that capture before it reaches host_lock.
    full_from_seq: u64 = 0,
    notes: std.ArrayList(Note) = .empty,

    pub fn create(gpa: Allocator, host: Host, net: Net, px_per_sp: f32) !*Core {
        const self = try gpa.create(Core);
        errdefer gpa.destroy(self);
        self.* = .{
            .gpa = gpa,
            .host = host,
            .net = net,
            .px_per_sp = if (px_per_sp > 0) px_per_sp else 1,
            .threaded = .init(gpa, .{}),
            .io = undefined,
        };
        self.io = self.threaded.io();
        errdefer self.threaded.deinit();
        self.control = try std.Thread.spawn(.{}, controlMain, .{self});
        return self;
    }

    /// Stops every thread of the core, then frees it. No host callback runs after this
    /// returns. Waits for a TLS connect that is in progress.
    pub fn destroy(self: *Core) void {
        self.lock.lock();
        self.closeForwardBlocks();
        self.quit = true;
        self.epoch += 1;
        self.endGreeting();
        self.clearModel();
        if (self.ws) |w| w.close();
        self.lock.signal();
        self.lock.unlock();

        if (self.control) |t| t.join();

        self.lock.lock();
        while (self.live_streams > 0) self.lock.wait();
        var forwards = self.forwards;
        self.forwards = .empty;
        for (forwards.items) |f| f.closing = true;
        self.lock.unlock();
        for (forwards.items) |f| self.endForward(f);
        forwards.deinit(self.gpa);

        const gpa = self.gpa;
        if (self.held_input) |*held| held.deinit(gpa);
        self.held_input = null;
        self.clearLink();
        for (self.creates_again.items) |kept| freeCreateAgain(gpa, kept);
        self.creates_again.deinit(gpa);
        self.creates_sent.deinit(gpa);
        self.host_creates.deinit(gpa);
        self.owed_restores.deinit(gpa);
        self.restorable.deinit(gpa);
        self.outbox.deinit(gpa);
        self.pending.deinit(gpa);
        self.awaited.deinit(gpa);
        self.sessions.deinit(gpa);
        self.entries.deinit(gpa);
        self.demanded.deinit(gpa);
        self.attached.deinit(gpa);
        self.dropPicked();
        self.asked.deinit(gpa);
        self.balance_notes.deinit(gpa);
        self.forgetOwnRatios();
        self.seen_splits.deinit(gpa);
        self.made_splits.deinit(gpa);
        self.unanswered_splits.deinit(gpa);
        self.forgetAllFloating();
        self.floating.deinit(gpa);
        self.follows.deinit(gpa);
        self.leads.deinit(gpa);
        self.stashed.deinit(gpa);
        self.beside.deinit(gpa);
        gpa.free(self.fence_prefix);
        gpa.free(self.new_session_folder);
        self.dropUrlCall();
        if (self.url_kept) |kept| kept.free(gpa);
        if (self.prompt_open) |open| open.deinit(gpa);
        var made = self.made.keyIterator();
        while (made.next()) |id| gpa.free(id.*);
        self.made.deinit(gpa);
        var unnamed = self.unnamed_sessions.keyIterator();
        while (unnamed.next()) |id| gpa.free(id.*);
        self.unnamed_sessions.deinit(gpa);
        self.blocks.deinit(gpa);
        gpa.free(self.account);
        gpa.free(self.home);
        gpa.free(self.client_id);
        if (self.pane_watches) |watches| watches.deinit(gpa);
        self.ports_watch.deinit(gpa);
        self.freeNotes(&self.notes);
        if (self.last_state) |last| last.deinit(gpa);
        self.patch_buf.deinit(gpa);
        gpa.free(self.server);
        self.download_ticket.deinit(gpa);
        if (self.reached) |reached| gpa.free(reached);
        if (self.token) |t| gpa.free(t);
        self.threaded.deinit();
        gpa.destroy(self);
    }

    /// What the next hello names this client by (#640): of the running node's name, the Android
    /// device's and the model, the first a hello can carry (`protocol.clientLabel`). Local
    /// metadata, including for an automatic retry. Never redials.
    pub fn setClientLabel(self: *Core, node_name: ?[]const u8, device_name: ?[]const u8, device_model: ?[]const u8) void {
        const label = protocol.clientLabel(node_name, device_name, device_model) orelse "";
        self.lock.lock();
        defer self.lock.unlock();
        self.client_label_len = if (label.len <= self.client_label.len) label.len else 0;
        @memcpy(self.client_label[0..self.client_label_len], label[0..self.client_label_len]);
    }

    /// Connect to the server at `url`, any locator the desktop takes (`locate`):
    /// `https://rex.example.ts.net`, `http://127.0.0.1:7890`, `/tmp/rex.sock`,
    /// `ssh://me@host:2222` (through `Net.ssh`). Also Reconnect after a stop.
    /// An address that names no port is tried on its addresses in turn (443, then 7297 for
    /// `https`: `net/Reach.zig`), all within one timeout; the first that answers is kept,
    /// and the data streams dial it from then on. `reconnect_tokens` is what the host kept
    /// for the remote (`Tokens.zig`): the hello to an address carries the token that
    /// address issued.
    /// Replaces any current connection; another server (not `Endpoint.same`) also drops
    /// the session model. A session selected before the first connect stays: the
    /// bootstrap names it, so the server does not pick one. Returns at once.
    pub fn connect(self: *Core, url: []const u8, reconnect_tokens: ?[]const u8) void {
        self.lock.lock();
        defer self.release();
        if (self.quit) return;
        self.epoch += 1;
        self.services.invalidate(true);
        self.endGreeting();
        if (self.ws) |w| w.close();
        self.lock.signal();
        self.dirty = true;

        const endpoint = switch (locate(url)) {
            .endpoint => |endpoint| endpoint,
            .refused => |refusal| {
                self.clearModel();
                self.clearTarget();
                self.status = .@"error";
                if (std.fmt.allocPrint(self.gpa, "{f}", .{refusal})) |sentence| {
                    defer self.gpa.free(sentence);
                    self.noteError(refusal.code, sentence);
                } else |_| {}
                return;
            },
        };
        const same = if (endpoint_mod.parse(self.server)) |old| old.same(endpoint) else |_| false;
        if (self.server.len > 0 and !same) self.clearModel();
        if (!self.setTarget(url, reconnect_tokens)) {
            self.status = .@"error";
            self.noteError("internal", "out of memory");
            return;
        }
        self.status = .connecting;
    }

    /// The person switches to `session` (a `session:<uuid>` id). The session shown until now stays
    /// attached: its panes and their streams go, nothing is detached. A tab of it that waits for
    /// the person is opened (`openWaitingTab`). The shown session selected again asks for what it
    /// lacks (`askShownAgain`) and stays on its tab.
    pub fn selectSession(self: *Core, session: []const u8) void {
        self.select(session, true);
    }

    /// `selectSession` that stays on the session's active tab: a restored session, or one whose
    /// tab is named next.
    pub fn selectSessionAsIs(self: *Core, session: []const u8) void {
        self.select(session, false);
    }

    fn select(self: *Core, session: []const u8, open_waiting: bool) void {
        self.lock.lock();
        defer self.release();
        if (self.quit or session.len == 0) return;
        if (self.isSelected(session)) {
            // Tapping the shown session is a choice to stay.
            if (open_waiting) self.waiting_tab_due = false;
            self.selectionAsked();
            return self.askShownAgain();
        }
        // Before the list is known this is a wish; the bootstrap answer decides.
        if (self.ready and !self.exists(session)) return;
        self.auto_pick = true;
        self.leaveHeldInput();
        self.showAsked(session);
        // Not of a wish: the session a new connection shows is no switch.
        self.waiting_tab_due = open_waiting and self.ready;
        self.waiting_tab_until = ds.nowMs(self.io) + waiting_tab_ms;
        self.openWaitingTab();
    }

    /// The blocks of sessions the core does not show that the app draws now, as
    /// `{"blocks":[{"session":"session:…","block":"block:…"}]}`: the whole set, which
    /// replaces the one before. Each terminal block of it that the view of its session
    /// draws gets a pane and a data stream, with a ticket asked for in that session, also
    /// while the core is parked. A block that left the set loses them, and so does one that
    /// leaves its session's view while it is still in the set. A block of the selected
    /// session is a pane already: naming it opens no second stream, and leaving it out stops
    /// none. Showing the session of a demanded block keeps its stream. A text of another
    /// shape changes nothing.
    pub fn demandBlocks(self: *Core, text: []const u8) void {
        var arena: std.heap.ArenaAllocator = .init(self.gpa);
        defer arena.deinit();
        const value = json.parseFromSliceLeaky(json.Value, arena.allocator(), text, .{}) catch return;
        const list = model.get(value, "blocks") orelse return;
        if (list != .array) return;

        self.lock.lock();
        defer self.release();
        if (self.quit) return;
        const gpa = self.gpa;
        var next: std.StringHashMapUnmanaged([]u8) = .empty;
        for (list.array.items) |item| {
            const session = model.str(model.get(item, "session")) orelse continue;
            const block = model.str(model.get(item, "block")) orelse continue;
            if (session.len == 0 or block.len == 0 or next.contains(block)) continue;
            const id = gpa.dupe(u8, block) catch continue;
            const owner = gpa.dupe(u8, session) catch {
                gpa.free(id);
                continue;
            };
            next.put(gpa, id, owner) catch {
                gpa.free(owner);
                gpa.free(id);
            };
        }
        var same = next.count() == self.demanded.count();
        var it = next.iterator();
        while (same) {
            const kv = it.next() orelse break;
            const held = self.demanded.get(kv.key_ptr.*) orelse "";
            same = std.mem.eql(u8, held, kv.value_ptr.*);
        }
        if (same) return freeDemand(gpa, &next);
        freeDemand(gpa, &self.demanded);
        self.demanded = next;
        self.syncWatched();
    }

    fn freeDemand(gpa: Allocator, set: *std.StringHashMapUnmanaged([]u8)) void {
        var it = set.iterator();
        while (it.next()) |kv| {
            gpa.free(kv.key_ptr.*);
            gpa.free(kv.value_ptr.*);
        }
        set.deinit(gpa);
        set.* = .empty;
    }

    /// Handle one control message text as the receive loop does, without a socket.
    /// Test seam: lets host tests drive responses and events through the real handlers.
    pub fn receive(self: *Core, text: []const u8) void {
        var arena: std.heap.ArenaAllocator = .init(self.gpa);
        defer arena.deinit();
        const incoming = protocol.parse(arena.allocator(), text) catch return;
        self.lock.lock();
        defer self.release();
        if (self.quit) return;
        self.heard(incoming, &arena);
    }

    /// A control message came: the link is alive, and the message is handled. An answer is
    /// one request timed no more, and tells that the server read each timed request sent
    /// before it (`Awaited.after_ms`, #600, #602); past its time the writer is woken to time
    /// the rest: the writer alone gives a request up (`watchLink`). Only the requests on
    /// their way are looked at (`awaited`, #613).
    fn heard(self: *Core, incoming: protocol.Incoming, arena: *std.heap.ArenaAllocator) void {
        const now = ds.nowMs(self.io);
        self.last_rx_ms = now;
        self.probed = false;
        if (incoming == .response) {
            const id = incoming.response.id;
            // Transfer the parsed message intact. No serialization or join under the mutex.
            if (self.pending.get(id)) |pending| if (pending == .ask and pending.ask.take_ports and incoming.response.err == null) {
                pending.ask.reply_arena = arena.*;
                pending.ask.ports_payload = incoming.response.payload;
                arena.* = .init(self.gpa);
            };
            _ = self.awaited.swapRemove(id);
            var wake = false;
            for (self.awaited.values()) |*wait| {
                if (wait.heard(id, now)) wake = true;
            }
            if (wake) self.lock.signal();
        }
        self.handleIncoming(incoming);
    }

    /// A user intent as JSON (see `protocol.parseIntent`).
    pub fn command(self: *Core, text: []const u8) void {
        _ = self.commandWithReceipt(text);
    }

    /// The request ID of the undoable close queued by this command, or zero. Read under the
    /// command lock: another command or link cannot intervene. next_id never resets on reconnect.
    pub fn commandWithReceipt(self: *Core, text: []const u8) u64 {
        var arena: std.heap.ArenaAllocator = .init(self.gpa);
        defer arena.deinit();
        const intent = protocol.parseIntent(arena.allocator(), text) catch .unknown;

        self.lock.lock();
        defer self.release();
        if (self.quit) return 0;
        const first_request = self.next_id;
        self.commandLocked(intent);
        return if (self.last_close_sent >= first_request) self.last_close_sent else 0;
    }

    fn commandLocked(self: *Core, intent: protocol.Intent) void {
        const gpa = self.gpa;
        switch (intent) {
            .focus, .select_window, .new_window, .new_floating, .new_session, .split, .close, .close_last_pane, .close_other_panes, .close_window, .close_other_windows, .close_session => {
                self.invalidateComposerLocked();
                self.leaveHeldInput();
                // The person chose where to go, or works here already.
                self.waiting_tab_due = false;
            },
            else => {},
        }
        switch (intent) {
            .unknown => self.noteError("bad_request", "unknown command"),
            .restore_pane => |target| {
                if (!self.ready or !self.isSelected(target.session)) return;
                const view = self.view orelse return;
                for (view.windows) |w| {
                    if (!std.mem.eql(u8, w.id, target.window)) continue;
                    for (w.hidden) |b| {
                        if (b.layer.len == 0 or !std.mem.eql(u8, b.id, target.block)) continue;
                        // Restore without focusing a sibling in the same floating layer.
                        self.sendCommand(protocol.methods.setLayerState, protocol.setLayerState(gpa, target.session, b.layer, "normal", target.focus));
                        return;
                    }
                }
            },
            .minimize_pane => |block| if (self.sessionForCommand()) |session| self.minimizePane(session, block),
            .minimize_floating => |m| if (self.sessionForCommand()) |session| self.minimizeFloating(session, m.window, m.minimize),
            .move_layer => |m| if (self.sessionForCommand()) |session| self.moveLayer(session, m.layer, m.x, m.y),
            .resize_layer => |r| if (self.sessionForCommand()) |session| self.resizeLayer(session, r.layer, r.w, r.h),
            .pane_watches => |value| self.setPaneWatches(value),
            .setting => |s| self.applySetting(s.key, s.value),
            .park => {
                var pending = self.pending.valueIterator();
                while (pending.next()) |p| {
                    if (p.* == .create_session) p.create_session.show = false;
                }
                self.selectionAsked();
                self.auto_pick = false;
                // Parked: with no session selected the only panes and streams left are
                // those of demanded blocks. Every attachment stays (#505), and every
                // session is followed, so that the state lists their tabs (#518).
                self.setSelected(null);
            },
            .resume_session => |preferred| {
                // Choose under the same lock as session_destroyed and session.list.
                if (self.selected != null) return;
                self.selectionAsked();
                self.auto_pick = true;
                if (preferred) |id| {
                    if (!self.ready or self.listed(id)) return self.show(id);
                }
                // An empty list is handled by the next bootstrap or list answer.
                self.pickSession();
            },
            .fence => |prefix| self.setFence(prefix),
            .ports_unfollow => self.unfollowPorts(),
            .send_text => |t| {
                if (self.sessionForCommand() == null) return;
                _ = self.typeText(t.block, t.text);
            },
            .pane_write => |w| self.paneWrite(w),
            .pane_screen => |s| self.paneScreen(s),
            .paste => |p| _ = self.pasteOrHold(p.block, p.text, p.confirmed),
            // Reports about a pane, not requests of the user: never an error.
            .fit => |block| if (self.entries.get(block)) |entry| self.sizeStep(entry, .fit),
            .touch => |block| if (self.entries.get(block)) |entry| self.sizeStep(entry, .used),
            // A block known to be no terminal of Rex's own has neither: nothing is sent, and no
            // refusal is reported for what the menus do not offer it (#1220).
            .clear_terminal => |block| if (self.sessionForCommand()) |session| {
                if (!self.shellBlockUsable(session, block)) return;
                const call = protocol.blockCall(gpa, session, block) catch return;
                _ = self.sendRequest(protocol.methods.terminalClear, call, .clear_terminal);
            },
            // The program in the terminal goes on running; the server sends the reset on the stream.
            .reset_terminal => |block| if (self.sessionForCommand()) |session| {
                if (!self.shellBlockUsable(session, block)) return;
                const call = protocol.blockCall(gpa, session, block) catch return;
                _ = self.sendRequest(protocol.methods.terminalReset, call, .reset_terminal);
            },
            // What the block listed a moment ago (`blockActions`). It may no longer apply, which
            // the server says. A person did it, so the pane takes the block, as typing does.
            .block_action => |call| if (self.entries.get(call.block)) |entry| if (self.blockInputSession(entry)) |session| {
                self.sizeStep(entry, .used);
                const payload = protocol.blockMethod(gpa, session, entry.id, call.args) catch return;
                _ = self.sendRequest(call.method, payload, .{ .block_input = entry.serial });
            },
            .resize_pane => |resize| if (self.sessionForCommand()) |session|
                self.sendCommand(protocol.methods.resizePane, protocol.resizePane(gpa, session, resize)),
            .balance_splits => |window| if (self.sessionForCommand()) |session| self.balanceSplits(session, window, false),
            .split => |s| if (self.sessionForCommand()) |session| {
                const rex_host = self.shellHost(session, s.block) catch return;
                defer if (rex_host) |record| gpa.free(record);
                const request = self.next_id;
                // A block of another creator has no directory to ask: split at once, as below (#1220).
                if (self.shellEntry(s.block) != null or (self.stashed.contains(s.block) and !self.knownUnavailable(s.block))) {
                    var buf: [2 * (std.fs.max_path_bytes + 1)]u8 = undefined;
                    const cwd = self.newTabCwd(s.block, &buf);
                    self.askNewSplit(session, s.block, rex_host, s.direction, cwd);
                } else {
                    // A pane the core does not know gets its split at once, in the home directory.
                    const asked = self.splitAsked(session);
                    const payload = protocol.newSplit(gpa, session, rex_host, s.block, s.direction, null, &self.createKey());
                    if (!self.sendCreate(protocol.methods.newSplit, payload, asked)) freePending(gpa, asked);
                    self.expectBalance(request, s.block, true);
                }
                if (self.next_id != request) self.holdInput(request, .pane);
            },
            // With a place, the pane was torn off its layout by its handle (#573): its box starts
            // there, fitted as a move's is (`FloatMove.tornTo`). Without, the usual place.
            .float => |f| if (self.sessionForCommand()) |session| self.floatPane(session, f.block, f.at),
            .dock => |block| if (self.sessionForCommand()) |session| {
                const anchor = if (self.view) |*v| dockAnchor(v, block) else null;
                if (anchor) |a| {
                    self.sendSplitCommand(session, protocol.methods.moveBlock, protocol.moveBlock(gpa, session, block, a));
                } else {
                    self.noteError("conflict", "no tiled pane to dock beside");
                }
            },
            .move_pane => |m| if (self.sessionForCommand()) |session|
                self.movePane(session, m.block, m.anchor, m.direction, null, false),
            .swap_panes => |s| if (self.sessionForCommand()) |session|
                self.swapPanes(session, s.block, s.other, false),
            .move_to_new_tab => |block| if (self.sessionForCommand()) |session|
                self.startDockTab(session, block, null) catch self.noteError("internal", "could not move the pane to a new tab"),
            .undo_move => |undo| if (self.sessionForCommand()) |session| self.undoMove(session, undo),
            .zoom => |block| if (self.sessionForCommand()) |session|
                self.sendCommand(protocol.methods.zoomBlock, protocol.zoomBlock(gpa, session, block, true)),
            .unzoom => |block| if (self.sessionForCommand()) |session|
                self.sendCommand(protocol.methods.zoomBlock, protocol.zoomBlock(gpa, session, block, false)),
            // A person's close is kept by the server for an undo (#631).
            .close => |block| if (self.sessionForCommand()) |session| {
                const request = self.next_id;
                self.sendClose(session, protocol.methods.closeBlock, protocol.blockClose(gpa, session, block, true, self.closeHold()), .command, .{ .pane = block });
                self.expectBalance(request, block, false);
            },
            .close_last_pane => |target| {
                if (!self.isSelected(target.session)) return;
                const view = self.view orelse return;
                for (view.windows) |w| {
                    if (!std.mem.eql(u8, w.id, target.window)) continue;
                    if (!w.minimized and w.blocks.len == 1 and std.mem.eql(u8, w.blocks[0].id, target.block)) {
                        const request = self.next_id;
                        self.sendClose(target.session, protocol.methods.closeBlock, protocol.blockClose(gpa, target.session, target.block, false, self.closeHold()), .close, .{ .pane = target.block });
                        self.expectBalance(request, target.block, false);
                    }
                    break;
                }
            },
            .close_other_panes => |target| self.closeOtherPanes(target),
            // The server's view names the focus once it moves: `syncFocus` tells the blocks
            // of another creator then, never from a held view that may trail a rapid intent.
            .focus => |block| if (self.sessionForCommand()) |session| {
                self.sendCommand(protocol.methods.focusBlock, protocol.focusBlock(gpa, session, block));
            },
            .new_session => |s| {
                if (!self.ready) return self.noteError("not_connected", "not connected to the server");
                const folder: ?[]const u8 = if (self.new_session_folder.len > 0) self.new_session_folder else null;
                const payload = protocol.createSession(gpa, s.label, folder, &self.createKey()) catch return;
                const request = self.next_id;
                if (self.sendCreate(protocol.methods.createSession, payload, .{ .create_session = .{ .show = true, .tag = s.tag } })) self.holdInput(request, .session);
            },
            .new_window => |n| {
                // Read first: selecting a followed session ends its follow and its leads.
                var buf: [2 * (std.fs.max_path_bytes + 1)]u8 = undefined;
                const focused = self.newTabPane(n.session);
                const cwd = if (focused) |block| self.newTabCwd(block, &buf) else null;
                const rex_host = self.shellHost(n.session, self.focusedPaneOf(n.session)) catch return;
                defer if (rex_host) |record| gpa.free(record);
                if (self.sessionFor(n.session)) |session| {
                    const request = self.next_id;
                    // A pane the core does not know gets its tab at once, in the home directory.
                    if (focused) |block| self.askNewTab(session, block, rex_host, cwd, n.tag, false, null, n.start) else self.sendNewTab(session, rex_host, null, n.tag, n.start);
                    if (self.next_id != request) self.holdInput(request, .tab);
                }
            },
            .new_floating => |named| {
                const session = self.sessionForCommand() orelse return;
                if (self.new_layer_offered != true) return self.noteError("unsupported", "this server cannot open a new floating pane");
                var buf: [2 * (std.fs.max_path_bytes + 1)]u8 = undefined;
                const asked = named orelse self.newTabPane(session);
                const rex_host = self.shellHost(session, named orelse self.focusedPaneOf(session)) catch return;
                defer if (rex_host) |record| gpa.free(record);
                // The tab is named now: one picked before the pane answers does not get the layer.
                const tab = self.floatingTab(session, asked);
                const request = self.next_id;
                // Without a pane the core knows, the floating pane comes at once, in the home directory.
                if (asked) |block|
                    self.askNewTab(session, block, rex_host, self.newTabCwd(block, &buf), null, true, tab, null)
                else
                    _ = self.sendCreate(protocol.methods.newLayer, protocol.newLayer(gpa, session, rex_host, tab, float_move.floated, null, &self.createKey()), .command);
                if (self.next_id != request) self.holdInput(request, .pane);
            },
            // Sent with the `session.view` that showing another session asks, not after its
            // answer: whichever the server runs first, the view this core ends on is the one
            // after the focus (see `installView`).
            .select_window => |s| {
                // Another session's tab, or one picked while the last such pick is not
                // settled: the state names it at once.
                const pick = self.picked != null or (if (s.session) |named| self.ready and !self.isSelected(named) else false);
                // A tab of the session shown already asks for what that session lacks, as
                // selecting it does (the sidebar's tab row, #600, #602). Another session's
                // is shown first (`sessionFor`), which asks for its screen.
                const shown = if (s.session) |named| self.isSelected(named) else true;
                const session = self.sessionFor(s.session) orelse return;
                if (shown) {
                    self.selectionAsked();
                    self.askShownAgain();
                }
                if (!pick) return self.sendCommand(protocol.methods.focusWindow, protocol.focusWindow(gpa, session, s.window));
                self.pickWindow(session, s.window);
            },
            .close_window => |c| self.sendClose(c.session, protocol.methods.closeWindow, protocol.windowClose(gpa, c.session, c.window, self.closeHold()), .close, .{ .tab = c.window }),
            .close_other_windows => |c| self.closeOtherWindows(c.session, c.window),
            // The answer's revision tells whether the tab strip changed, so the view is
            // read at once instead of waiting for the server's event (see `sessionRevision`).
            .move_window => |m| {
                const owned = gpa.dupe(u8, m.session) catch return;
                self.sendFor(m.session, protocol.methods.moveWindow, protocol.moveWindow(gpa, m.session, m.window, m.before), .{ .window_moved = owned });
            },
            .transfer_window => |m| self.transferWindow(m.session, m.window, m.to) catch self.noteError("internal", "could not send the tab move"),
            .close_session => |session| self.sendClose(session, protocol.methods.destroySession, protocol.sessionDestroy(gpa, session, self.closeHold()), .close, .session),
            .rename_session => |r| self.sendFor(r.session, protocol.methods.setSessionLabel, protocol.setSessionLabel(gpa, r.session, r.label), .command),
            .rename_window => |r| self.sendFor(r.session, protocol.methods.setWindowLabel, protocol.setWindowLabel(gpa, r.session, r.window, r.label), .command),
            .rename_block => |r| self.sendFor(r.session, protocol.methods.setBlockLabel, protocol.setBlockLabel(gpa, r.session, r.block, r.label), .command),
            // Any session, selected or not: the bootstrap's event scope lets this connection
            // move every one. The server's `session_moved` has the core list them again.
            .move_session => |m| self.sendFor(m.session, protocol.methods.moveSession, protocol.moveSession(gpa, m.session, m.before), .command),
            .url_opened => |o| self.urlOpened(o.call, o.outcome, o.detail),
            .action_performed => |a| self.actionPerformed(a.call, a.outcome, a.detail, a.result),
            .prompt_answered => |p| self.promptAnswered(p.call, p.answer),
            .prompt_declined => |d| self.promptDeclined(d.call, d.busy),
            .undo_close => |request| self.undoClose(request),
        }
    }

    // ------------------------------------------------------------- stashing panes
    //
    // A stashed pane is a minimized floating layer: it keeps running, hidden. Each request
    // is checked against the held view right before it is sent, like a pane move, and the
    // server's refusal to hide a tab's last panes on screen is never provoked.

    const last_on_screen = "the tab's last pane on screen stays";

    // A pane this device asked to float is asked for no second time while the first request
    // is on its way, or while the held view may still tile the pane for being older than the
    // answer: the app shows it tiled until then, its menu still offers `Float` and `Float and
    // Minimize`, and the server would refuse the pane it floated. What is noted of a pane
    // (`floating`) is the wait for its request (`Wait`, as a layer's box in `asked` keeps)
    // and the session it was asked in (#607). Only a Float asked in that session is held
    // back (`floatAsked`). It ends so, unlike a layer's box by the views:
    //   - The answer: a refusal, an answer that names no revision, and one the held view is
    //     as new as end it. So does one that comes when the held view of the pane's session
    //     does not tile the pane. Else it waits for a view of that session (`settleFloating`).
    //   - A view of the pane's session as new as the answer, or one that tiles the pane no
    //     more: over, once the answer came. Another session's view, or none, says nothing of
    //     the pane: back on its session the core shows first the view its follow held, which
    //     may be older than the answer and tile the pane still (#607). Another session's
    //     view that draws the pane ends it: the pane's tab went there. A request on its way
    //     is waited for whatever the view: the pane is not asked again there and back.
    //   - The pane's session gone from the list: over, once the answer came.
    //   - The link: everything.
    //   - An answer that is lost (`Wait.lost`): at the writer's turn at that time
    //     (`loseFloating`, #680), or when the pane is next asked to float first, which then
    //     goes out. The late answer is the answer to no request that is waited for.
    // Back on its session, a pane torn off there is drawn floating in the box it was asked
    // to float in until a view of the session ends the note (`drawnView`, #680).

    /// Intent `float`: one `session.float_block` for `block`, at the usual place or with
    /// its box starting at `at`, where a finger let go of the pane (#573). Nothing is sent
    /// for a pane that is asked already (`floatAsked`).
    fn floatPane(self: *Core, session: []const u8, block: []const u8, at: ?[2]f64) void {
        if (self.floatAsked(session, block)) return;
        const bounds = if (at) |place| float_move.tornTo(place[0], place[1]) else float_move.floated;
        const payload = protocol.floatBlock(self.gpa, session, block, bounds) catch return;
        const request = self.next_id;
        if (self.sendRequest(protocol.methods.floatBlock, payload, .float_sent)) self.noteFloating(session, block, request, bounds);
    }

    /// Whether `block` is noted as asked to float in `session`, unless the answer it waits
    /// for is lost: the pane may be asked again then. A note of another session is not this
    /// one's: the pane's tab went to `session` meanwhile (#607), and the request is sent.
    fn floatAsked(self: *Core, session: []const u8, block: []const u8) bool {
        const kept = self.floating.get(block) orelse return false;
        if (!std.mem.eql(u8, kept.session, session)) return false;
        if (!kept.wait.lost(ds.nowMs(self.io))) return true;
        self.forgetFloating(block);
        return false;
    }

    /// `request` went out just now and asks `block` of `session` to float in `bounds` (null:
    /// to be stashed).
    fn noteFloating(self: *Core, session: []const u8, block: []const u8, request: u64, bounds: ?[4]f64) void {
        const gpa = self.gpa;
        // Without the note a second request could go out, which is what the server refuses: no harm more.
        const noted = gpa.dupe(u8, block) catch return;
        const in = gpa.dupe(u8, session) catch return gpa.free(noted);
        self.forgetFloating(block);
        self.floating.put(gpa, noted, .{ .wait = .{ .request = request, .sent_ms = ds.nowMs(self.io) }, .session = in, .bounds = bounds, .asked = request }) catch {
            gpa.free(noted);
            gpa.free(in);
        };
    }

    /// The answer to the `session.float_block` with id `request`, if a pane is noted with
    /// it: refused, the pane may be asked again. Taken, the answer names the revision from
    /// which a view shows the pane floating, and the pane stays noted until a view of its
    /// session is that new, if it tiles the pane still (`floatingOver`).
    fn floatAnswered(self: *Core, request: u64, payload: ?json.Value, refused: bool) void {
        var all = self.floating.iterator();
        while (all.next()) |kv| {
            const kept = &kv.value_ptr.wait;
            if (kept.request != request) continue;
            kept.request = null;
            kept.revision = if (refused) null else model.int(model.get(payload orelse .null, "revision"));
            if (self.floatingOver(kv.key_ptr.*, kv.value_ptr.*)) self.forgetFloating(kv.key_ptr.*);
            return;
        }
    }

    /// The held view changed, or there is none any more, or the list of sessions did. A
    /// pane whose answer came is noted no longer by the rules of `floatingOver`. A request
    /// on its way is waited for regardless.
    fn settleFloating(self: *Core) void {
        again: while (true) {
            var all = self.floating.iterator();
            while (all.next()) |kv| {
                if (kv.value_ptr.wait.request != null) continue;
                if (!self.floatingOver(kv.key_ptr.*, kv.value_ptr.*)) continue;
                self.forgetFloating(kv.key_ptr.*);
                continue :again;
            }
            return;
        }
    }

    /// Whether the note of `block`, whose answer came, is over: the answer named no revision
    /// (a refusal too), or the held view is of the pane's session and is as new as the
    /// answer or tiles the pane no more, or another session's view draws the pane (its tab
    /// went there), or the session is listed no more. Another session's view without the
    /// pane, or none, leaves the note: its session's view held on the way back may be
    /// older than the answer (#607).
    fn floatingOver(self: *const Core, block: []const u8, note: FloatNote) bool {
        if (note.wait.revision == null) return true;
        if (self.view) |*v| {
            if (std.mem.eql(u8, v.session, note.session)) return note.wait.shown(v.revision) or !tiles(v, block);
            if (placed(v, block)) return true;
        }
        return !self.listed(note.session);
    }

    fn tiles(view: *const model.View, block: []const u8) bool {
        for (view.windows) |w| if (w.layout) |l| {
            if (layoutHas(l, block)) return true;
        };
        return false;
    }

    fn forgetFloating(self: *Core, block: []const u8) void {
        if (self.floating.fetchRemove(block)) |kv| {
            self.gpa.free(kv.key);
            self.gpa.free(kv.value.session);
            // The state draws the pane as the view has it again (#680).
            self.dirty = true;
        }
    }

    /// `session` is shown no more: what the app drew of a pane torn off there is gone with
    /// its tab, and the state draws the pane from here on (#680).
    fn leaveFloating(self: *Core, session: []const u8) void {
        var all = self.floating.valueIterator();
        while (all.next()) |note| if (std.mem.eql(u8, note.session, session)) {
            note.left = true;
        };
    }

    /// How long from `now` until the answer of a float on its way is lost (`Wait.lost`):
    /// the soonest of them. Null with none on its way.
    fn floatLostIn(self: *const Core, now: i64) ?i64 {
        var soonest: ?i64 = null;
        var all = self.floating.valueIterator();
        while (all.next()) |note| if (note.wait.request != null) {
            const left = @max(0, link_dead_ms - (now - note.wait.sent_ms));
            soonest = if (soonest) |s| @min(s, left) else left;
        };
        return soonest;
    }

    /// Forget every pane whose float's answer is lost at `now`, as its next float would
    /// (`floatAsked`): the state draws it as the view has it again (#680). Whether one was.
    fn loseFloating(self: *Core, now: i64) bool {
        var lost = false;
        again: while (true) {
            var all = self.floating.iterator();
            while (all.next()) |kv| {
                if (!kv.value_ptr.wait.lost(now)) continue;
                self.forgetFloating(kv.key_ptr.*);
                lost = true;
                continue :again;
            }
            return lost;
        }
    }

    /// No pane is noted as asked to float: the link they were asked on is gone.
    fn forgetAllFloating(self: *Core) void {
        var all = self.floating.iterator();
        while (all.next()) |kv| {
            self.gpa.free(kv.key_ptr.*);
            self.gpa.free(kv.value_ptr.session);
        }
        self.floating.clearRetainingCapacity();
    }

    /// Intent `minimizePane`: minimize the floating layer of `block`, or float a tiled
    /// `block` first and minimize the layer the answer names (`.stash_floated`). That
    /// float is noted as intent `float`'s is, and nothing is sent for a tiled pane that is
    /// asked to float already (`floatAsked`): the server would refuse the second request,
    /// and the pane floats without being hidden.
    fn minimizePane(self: *Core, session: []const u8, block: []const u8) void {
        const gpa = self.gpa;
        const view = self.view orelse return;
        for (view.windows) |w| {
            const tiled_here = if (w.layout) |l| layoutHas(l, block) else false;
            const layer: ?model.Id = for (w.floating) |f| {
                if (std.mem.eql(u8, f.block, block)) break f.layer;
            } else null;
            if (!tiled_here and layer == null) continue;
            // Something placed in this tab must stay on screen.
            var stays = if (w.layout) |l| firstLeafExcept(l, block) != null else false;
            for (w.floating) |f| {
                if (std.mem.eql(u8, f.block, block)) continue;
                if (layer) |own| if (std.mem.eql(u8, f.layer, own)) continue;
                stays = true;
            }
            if (!stays) return self.noteError("bad_request", last_on_screen);
            if (layer) |own| {
                if (own.len == 0) return;
                return self.sendCommand(protocol.methods.setLayerState, protocol.setLayerState(gpa, session, own, "minimized", null));
            }
            if (self.floatAsked(session, block)) return;
            const owned = gpa.dupe(u8, session) catch return;
            const request = self.next_id;
            self.sendFor(session, protocol.methods.floatBlock, protocol.floatBlock(gpa, session, block, float_move.floated), .{ .stash_floated = owned });
            if (self.pending.contains(request)) self.noteFloating(session, block, request, null);
            return;
        }
    }

    // A move keeps a layer's size and a resize keeps its place, and `session.resize_layer`
    // takes both. The held view is older than a request by its way to the server and back:
    // a resize let go right after a move would send the place the view still has, and put
    // the layer back there for every client (#571). So the core keeps the box it last asked
    // for a layer (`asked`) and builds the layer's next request on it, until the held view
    // is as new as that request's answer.
    //
    // And the server takes the requests of one connection side by side: of two for one
    // layer that reach it together, the later one is often taken first, and the earlier
    // one's box is then the layer's. So one request of a layer is on its way at a time. A
    // move or a resize made meanwhile changes the box that waits (`AskedBox.next`), which
    // is built on like one that was asked, and the answer, a refusal too, sends it.
    //
    // The state draws what is kept: the box that waits, else the box asked, while the held
    // view is of the box's session (#675, `drawnView`), also while its request is on its way.
    // What is kept ends so, and the state then draws the view's box again:
    //   - The answer: the box that waits is asked. With none, the box asked is kept until
    //     a view of its session as new as the answer (it shows the box, or what another
    //     client made of it since), and not at all when the server refused it or named no
    //     revision.
    //   - A view that does not float the layer on screen, another session's view or none:
    //     the box that waits is dropped. A view of the box's session that floats the layer
    //     no more ends a box whose answer came too. Another session's view, or none, does
    //     not (#618): back on the session the core shows first the view its follow held,
    //     which may be older than the answer, and a resize let go on it would send the place
    //     that view still has. Another session's view that floats the layer ends it: the
    //     layer's tab went there. A request on its way is still waited for: on its way it
    //     is, whatever the view.
    //   - The box's session gone from the list: over, once the answer came.
    //   - The link: everything. Its answers come no more, and nothing is asked again.
    //   - An answer that is lost (`Wait.lost`): everything of the layer, at the writer's
    //     turn at that time (`loseAsked`), or when the layer's next move or resize finds it
    //     so first. Until then the box asked is drawn (up to `link_dead_ms`), and from then
    //     the view's. Should the answer come that late, the box that waits is not asked: the
    //     screen went back to the server's box when the answer was counted as lost, and a
    //     size let go a minute before would be the layer's out of nowhere. A box let go just
    //     before the answer counted as lost goes the same way, by any door: the core does
    //     not keep when a box was let go.

    /// What is kept of `layer`, unless the answer it waits for is lost.
    fn askedOf(self: *Core, layer: []const u8) ?*AskedBox {
        const kept = self.asked.getPtr(layer) orelse return null;
        if (!kept.wait.lost(ds.nowMs(self.io))) return kept;
        self.forgetAsked(layer);
        return null;
    }

    /// The bounds a move or a resize of `layer` builds on, where the held view has `held`:
    /// the box that waits for an answer, else the box this device asked while the view may
    /// not show it, else the view's.
    fn layerBase(self: *Core, layer: []const u8, held: [4]f64) [4]f64 {
        const kept = self.askedOf(layer) orelse return held;
        return kept.next orelse kept.bounds;
    }

    /// A move or a resize gives `layer` the box `to`: asked at once, or when the answer to
    /// the layer's request on its way comes. The box on its way itself does not wait: the
    /// server is about to have it.
    fn askLayerBox(self: *Core, session: []const u8, layer: []const u8, to: [4]f64) void {
        if (self.askedOf(layer)) |kept| if (kept.wait.request != null) {
            kept.next = if (std.mem.eql(f64, &to, &kept.bounds)) null else to;
            // The state draws the box that waits (#675).
            self.dirty = true;
            return;
        };
        self.sendLayerBox(session, layer, to);
    }

    /// Send `session.resize_layer` that gives `layer` the box `to`, and keep it as the
    /// layer's request on its way. A request that cannot be kept is not sent: it would not
    /// be waited for. When nothing goes out nothing is kept of the layer, and its next
    /// request builds on the view.
    fn sendLayerBox(self: *Core, session: []const u8, layer: []const u8, to: [4]f64) void {
        const gpa = self.gpa;
        const kept = kept: {
            const payload = protocol.resizeLayer(gpa, session, layer, to) catch break :kept null;
            const slot = self.asked.getOrPut(gpa, layer) catch {
                gpa.free(payload);
                break :kept null;
            };
            if (!slot.found_existing) slot.key_ptr.* = gpa.dupe(u8, layer) catch {
                self.asked.removeByPtr(slot.key_ptr);
                gpa.free(payload);
                return;
            };
            if (!slot.found_existing) slot.value_ptr.session = &.{};
            const in = gpa.dupe(u8, session) catch {
                gpa.free(payload);
                break :kept null;
            };
            const request = self.next_id;
            if (!self.sendRequest(protocol.methods.resizeLayer, payload, .layer_box)) {
                gpa.free(in);
                break :kept null;
            }
            gpa.free(slot.value_ptr.session);
            slot.value_ptr.* = .{ .bounds = to, .session = in, .wait = .{ .request = request, .sent_ms = ds.nowMs(self.io) } };
            // The state draws the box asked (#675).
            self.dirty = true;
            break :kept slot.value_ptr;
        };
        if (kept == null) self.forgetAsked(layer);
    }

    /// The answer to the `session.resize_layer` with id `request`: `payload`, which a
    /// refusal has none of. The layer has no request on its way now, so the box that waited
    /// is asked, unless the answer was waited for no more (`Wait.lost`): that box is
    /// dropped then, and the answer is otherwise taken as any.
    /// With none waiting, a refusal ends the box that was asked. So does an answer without
    /// a revision, and one the held view is as new as already: the server took a box it
    /// had, and no view comes of it. Else the box waits for that view (`settleAsked`). Of
    /// a layer the held view does not float, nothing is asked, and the box is kept by the
    /// rules of `askedOver`.
    fn layerBoxAnswered(self: *Core, request: u64, payload: ?json.Value) void {
        var all = self.asked.iterator();
        while (all.next()) |kv| {
            const kept = kv.value_ptr;
            if (kept.wait.request != request) continue;
            const layer = kv.key_ptr.*;
            if (kept.wait.lost(ds.nowMs(self.io))) kept.next = null;
            kept.wait.request = null;
            kept.wait.revision = model.int(model.get(payload orelse .null, "revision"));
            // A box waits only while the held view floats the layer: any other view drops it (`settleAsked`).
            if (kept.next) |next| {
                // The held view floats the layer, so the session it is of is the one shown.
                const session = self.selected orelse return self.forgetAsked(layer);
                return self.sendLayerBox(session, layer, next);
            }
            if (self.askedOver(layer, kept.*)) self.forgetAsked(layer);
            return;
        }
    }

    /// The held view changed, or there is none any more, or the list of sessions did. Of a
    /// layer the view does not float on screen nothing waits to be asked. A box whose
    /// answer came is kept no more by the rules of `askedOver`. A request on its way is
    /// waited for regardless.
    fn settleAsked(self: *Core) void {
        again: while (true) {
            var all = self.asked.iterator();
            while (all.next()) |kv| {
                const kept = kv.value_ptr;
                if (!self.heldFloats(kv.key_ptr.*)) kept.next = null;
                if (kept.wait.request != null) continue;
                if (!self.askedOver(kv.key_ptr.*, kept.*)) continue;
                self.forgetAsked(kv.key_ptr.*);
                continue :again;
            }
            return;
        }
    }

    /// Whether the box of `layer`, whose answer came, is kept no more: the answer named no
    /// revision (a refusal too), or the held view is of the box's session and is as new as
    /// the answer or does not float the layer with bounds, or another session's view floats
    /// the layer (its tab went there), or the session is listed no more. Another session's
    /// view without the layer, or none, leaves the box: back on its session the core shows
    /// first the view its follow held, which may be older than the answer (#618).
    fn askedOver(self: *const Core, layer: []const u8, kept: AskedBox) bool {
        if (kept.wait.revision == null) return true;
        if (self.view) |*v| {
            if (std.mem.eql(u8, v.session, kept.session)) return !floatsWithBounds(v, layer) or kept.wait.shown(v.revision);
            if (floatsLayer(v, layer)) return true;
        }
        return !self.listed(kept.session);
    }

    /// Whether the held view floats `layer` with bounds: a box of it can be asked.
    fn heldFloats(self: *const Core, layer: []const u8) bool {
        return if (self.view) |*v| floatsWithBounds(v, layer) else false;
    }

    fn floatsLayer(view: *const model.View, layer: []const u8) bool {
        for (view.windows) |w| for (w.floating) |f| {
            if (std.mem.eql(u8, f.layer, layer)) return true;
        };
        return false;
    }

    fn floatsWithBounds(view: *const model.View, layer: []const u8) bool {
        for (view.windows) |w| for (w.floating) |f| {
            if (std.mem.eql(u8, f.layer, layer)) return f.bounds != null;
        };
        return false;
    }

    fn forgetAsked(self: *Core, layer: []const u8) void {
        if (self.asked.fetchRemove(layer)) |kv| {
            self.gpa.free(kv.key);
            self.gpa.free(kv.value.session);
            // The state draws the view's box again (#675).
            self.dirty = true;
        }
    }

    /// How long from `now` until the answer of a layer's box on its way is lost (`Wait.lost`):
    /// the soonest of them. Null with none on its way.
    fn askedLostIn(self: *const Core, now: i64) ?i64 {
        var soonest: ?i64 = null;
        var all = self.asked.valueIterator();
        while (all.next()) |kept| if (kept.wait.request != null) {
            const left = @max(0, link_dead_ms - (now - kept.wait.sent_ms));
            soonest = if (soonest) |s| @min(s, left) else left;
        };
        return soonest;
    }

    /// Forget every layer whose box's answer is lost at `now`, as its next move or resize
    /// would (`askedOf`): the state draws the view's box again (#675). Else the box asked
    /// would be drawn until something else published the state, on a quiet session for
    /// good, and a resize begun on it would build on the view's box. Whether one was.
    fn loseAsked(self: *Core, now: i64) bool {
        var lost = false;
        again: while (true) {
            var all = self.asked.iterator();
            while (all.next()) |kv| {
                if (!kv.value_ptr.wait.lost(now)) continue;
                self.forgetAsked(kv.key_ptr.*);
                lost = true;
                continue :again;
            }
            return lost;
        }
    }

    /// The held view as the state draws it (#675): a floating layer whose box this device
    /// asked, and the view may not show yet, is drawn at the box its next request builds on
    /// (`layerBase`), each of its panes where it is in the layer. Else, back on a session
    /// whose follow held a view older than the answer, the layer is drawn at its old box
    /// until the new view, and a move or a resize preview starts there: the box asked is
    /// what is sent, so the layer jumps when that view comes. The view itself stays the
    /// server's word: what is kept is ended by it (`askedOver`). Null without a view; the
    /// view itself when no layer is drawn otherwise. Made in `a`.
    ///
    /// So is a pane torn off in the view's session, once another session or none was shown
    /// meanwhile (`FloatNote.left`), while the view tiles it still (#680): it leaves its
    /// layout as the server makes it leave (`withoutLeaf`) and floats in the box it was
    /// asked to float in, on top in the order they were asked, its tab zoomed no more if it
    /// was the pane zoomed, with no layer named, which nothing moves or resizes
    /// before the view names it. Else, back on the session, the follow's older view draws
    /// it tiled until the new view, which jumps it to its place. On its session the app
    /// draws the tear itself until the view (`FloatTears`), and the state does not.
    fn drawnView(self: *const Core, a: Allocator) Allocator.Error!?*const model.View {
        const held = if (self.view) |*v| v else return null;
        if (self.asked.count() == 0 and self.floating.count() == 0) return held;
        const now = ds.nowMs(self.io);
        var copy: ?*model.View = null;
        for (held.windows, 0..) |w, wi| for (w.floating, 0..) |f, fi| {
            const from = f.bounds orelse continue;
            const to = self.drawnBox(held, f.layer, now) orelse continue;
            if (std.mem.eql(f64, &from, &to)) continue;
            const view = try copied(a, held, &copy);
            view.windows[wi].floating[fi] = refitted(f, from, to);
        };
        // The panes drawn torn off, in the order they were asked: each later one on top.
        var torn: std.ArrayList(Torn) = .empty;
        var notes = self.floating.iterator();
        while (notes.next()) |kv| {
            const note = kv.value_ptr.*;
            const box = note.bounds orelse continue;
            if (!note.left or note.wait.lost(now)) continue;
            if (!std.mem.eql(u8, note.session, held.session)) continue;
            try torn.append(a, .{ .block = kv.key_ptr.*, .box = box, .asked = note.asked });
        }
        std.mem.sort(Torn, torn.items, {}, Torn.before);
        for (torn.items) |t| {
            const view = if (copy) |v| v else held;
            for (view.windows, 0..) |w, wi| {
                const layout = w.layout orelse continue;
                if (!layoutHas(layout, t.block)) continue;
                const win = &(try copied(a, held, &copy)).windows[wi];
                win.layout = try withoutLeaf(a, layout, t.block);
                // The server unzooms a tab whose zoomed pane floats, and keeps another pane zoomed.
                if (win.zoomed) |z| if (std.mem.eql(u8, z, t.block)) {
                    win.zoomed = null;
                };
                const floating = try a.alloc(model.Floating, win.floating.len + 1);
                @memcpy(floating[0..win.floating.len], win.floating);
                floating[win.floating.len] = .{
                    .block = t.block,
                    .layer = "",
                    .x = @floatCast(t.box[0]),
                    .y = @floatCast(t.box[1]),
                    .w = @floatCast(t.box[2]),
                    .h = @floatCast(t.box[3]),
                    .bounds = t.box,
                };
                win.floating = floating;
                break;
            }
        }
        return copy orelse held;
    }

    /// A pane `drawnView` draws torn off: its block, the box it was asked to float in, and
    /// the id of that request.
    const Torn = struct {
        block: []const u8,
        box: [4]f64,
        asked: u64,

        fn before(_: void, x: Torn, y: Torn) bool {
            return x.asked < y.asked;
        }
    };

    /// `held` copied in `a` for the state to draw otherwise, once (`copy`): its tabs and
    /// their floating panes are its own, the rest is shared.
    fn copied(a: Allocator, held: *const model.View, copy: *?*model.View) Allocator.Error!*model.View {
        if (copy.*) |view| return view;
        const out = try a.create(model.View);
        out.* = held.*;
        out.windows = try a.dupe(model.Window, held.windows);
        for (out.windows) |*win| win.floating = try a.dupe(model.Floating, win.floating);
        copy.* = out;
        return out;
    }

    /// `layout` without the leaf `block`, made in `a` where it changes: the split that held
    /// it is the other side of it, every other split keeps its ratio, as the server lays a
    /// tab out when a pane of it floats. Null when `block` was the only leaf.
    fn withoutLeaf(a: Allocator, layout: *model.Layout, block: []const u8) Allocator.Error!?*model.Layout {
        switch (layout.*) {
            .block => |id| return if (std.mem.eql(u8, id, block)) null else layout,
            .split => |s| {
                const first = try withoutLeaf(a, s.first, block) orelse return s.second;
                const second = try withoutLeaf(a, s.second, block) orelse return s.first;
                if (first == s.first and second == s.second) return layout;
                const out = try a.create(model.Layout);
                out.* = .{ .split = .{ .column = s.column, .ratio = s.ratio, .first = first, .second = second, .id = s.id } };
                return out;
            },
        }
    }

    /// The box `layer` is drawn at in `view` instead of the view's, at `now`: the one this
    /// device asked in the view's session, unless its answer is lost. Revisions are each
    /// session's own, so another session's view is drawn as it is. A view of the session as
    /// new as the answer, a refusal, or anything else that ends the box (`askedOver`), has
    /// taken it away already.
    fn drawnBox(self: *const Core, view: *const model.View, layer: []const u8, now: i64) ?[4]f64 {
        const kept = self.asked.get(layer) orelse return null;
        if (kept.wait.lost(now)) return null;
        if (!std.mem.eql(u8, kept.session, view.session)) return null;
        return kept.next orelse kept.bounds;
    }

    /// Pane `f` of a layer at `from`, with the layer at `to`: where it is in the layer stays.
    /// The pane of a layer of one pane is the layer's box.
    fn refitted(f: model.Floating, from: [4]f64, to: [4]f64) model.Floating {
        var out = f;
        out.bounds = to;
        const own = [4]f64{ f.x, f.y, f.w, f.h };
        const whole = for (own, from) |p, b| {
            if (p != @as(f32, @floatCast(b))) break false;
        } else true;
        const box: [4]f64 = if (whole or from[2] <= 0 or from[3] <= 0) to else .{
            to[0] + (own[0] - from[0]) * to[2] / from[2],
            to[1] + (own[1] - from[1]) * to[3] / from[3],
            own[2] * to[2] / from[2],
            own[3] * to[3] / from[3],
        };
        out.x = @floatCast(box[0]);
        out.y = @floatCast(box[1]);
        out.w = @floatCast(box[2]);
        out.h = @floatCast(box[3]);
        return out;
    }

    /// Nothing is kept: the link the requests were sent on is gone.
    fn forgetAllAsked(self: *Core) void {
        var all = self.asked.iterator();
        while (all.next()) |kv| {
            self.gpa.free(kv.key_ptr.*);
            self.gpa.free(kv.value_ptr.session);
        }
        self.asked.clearRetainingCapacity();
    }

    /// Intent `moveLayer`: `session.resize_layer` that puts the floating layer `layer` at
    /// (`x`, `y`) with the size it has (#567): the server's, or the one this device asked
    /// last (`layerBase`). The place is fitted first (`FloatMove.moved`): the server refuses
    /// bounds that leave the window, and every client of the session shares them. It waits
    /// for the answer to a request of the layer that is on its way (`askLayerBox`). Nothing
    /// is sent for a layer the held view does not draw, one without bounds, or a place the
    /// layer is at, or was asked to, already.
    fn moveLayer(self: *Core, session: []const u8, layer: []const u8, x: f64, y: f64) void {
        if (layer.len == 0) return;
        const view = self.view orelse return;
        for (view.windows) |w| for (w.floating) |f| {
            if (!std.mem.eql(u8, f.layer, layer)) continue;
            const bounds = self.layerBase(layer, f.bounds orelse return);
            const to = float_move.moved(bounds, x, y);
            if (to[0] == bounds[0] and to[1] == bounds[1]) return;
            return self.askLayerBox(session, layer, to);
        };
    }

    /// Intent `resizeLayer`: `session.resize_layer` that gives the floating layer `layer` the
    /// size (`w`, `h`) at the place it has (#571): the server's, or the one this device asked
    /// last (`layerBase`). The size is fitted first (`FloatResize.sized`): the server refuses
    /// bounds that leave the window, and every client of the session shares them. The server
    /// grows and shrinks the panes of a layer with a split with it. It waits for the answer
    /// to a request of the layer that is on its way (`askLayerBox`). Nothing is sent for a
    /// layer the held view does not draw, one without bounds, a size that leaves a side none,
    /// or the size the layer has, or was asked to have, already.
    fn resizeLayer(self: *Core, session: []const u8, layer: []const u8, w: f64, h: f64) void {
        if (layer.len == 0) return;
        const view = self.view orelse return;
        for (view.windows) |win| for (win.floating) |f| {
            if (!std.mem.eql(u8, f.layer, layer)) continue;
            const bounds = self.layerBase(layer, f.bounds orelse return);
            const to = float_resize.sized(bounds, w, h) orelse return;
            if (to[2] == bounds[2] and to[3] == bounds[3]) return;
            return self.askLayerBox(session, layer, to);
        };
    }

    /// Intent `balanceSplits`: one `session.resize_pane` per split of tab `window`'s tiled
    /// layout that is not at its equal-area ratio (`Balance.uneven`). A zoomed tab shows one
    /// pane, so nothing would change on screen: it is left as it is.
    ///
    /// `auto` is the balance after this phone's own split or close (#666). Where it moves a
    /// split that came with a ratio of its own away from it, the person is told of that split
    /// once (`evensOwnRatio`), and the state's `balanceNoticeId` counts the balance once,
    /// however many such splits it moved (#859). Balance Splits is the person's own doing, and
    /// tells nothing.
    fn balanceSplits(self: *Core, session: []const u8, window: []const u8, auto: bool) void {
        const gpa = self.gpa;
        const view = self.view orelse return;
        for (view.windows) |w| {
            if (!std.mem.eql(u8, w.id, window)) continue;
            if (w.zoomed != null) return;
            const layout = w.layout orelse return;
            const borders = balance.uneven(gpa, layout) catch return;
            defer gpa.free(borders);
            var told = false;
            for (borders) |b| {
                if (auto and self.evensOwnRatio(session, b.id)) told = true;
                self.sendCommand(protocol.methods.resizePane, protocol.resizePane(gpa, session, .{
                    .before = b.before,
                    .after = b.after,
                    .direction = if (b.column) "vertical" else "horizontal",
                    .ratio = b.ratio,
                }));
            }
            if (told) {
                self.balance_notice += 1;
                self.dirty = true;
            }
            return;
        }
    }

    /// A split or close of `block` was sent as request `request` (if `next_id` moved past it):
    /// with `balance_after` on, the tab whose tiled layout holds `block` is noted, to be
    /// balanced once the request succeeded and the change is in the held view
    /// (`settleBalance`). A floating pane's split or close leaves the tiled layout as it is:
    /// nothing is noted.
    fn expectBalance(self: *Core, request: u64, block: []const u8, split: bool) void {
        if (!self.balance_after or self.next_id == request) return;
        const view = self.view orelse return;
        const window = for (view.windows) |w| {
            const layout = w.layout orelse continue;
            if (layoutHas(layout, block)) break w.id;
        } else return;
        const gpa = self.gpa;
        const session = gpa.dupe(u8, view.session) catch return;
        const window_copy = gpa.dupe(u8, window) catch return gpa.free(session);
        const closed: ?[]u8 = if (split) null else gpa.dupe(u8, block) catch {
            gpa.free(session);
            gpa.free(window_copy);
            return;
        };
        const note: BalanceNote = .{ .request = request, .session = session, .window = window_copy, .block = closed, .split = split };
        self.balance_notes.append(gpa, note) catch note.free(gpa);
    }

    /// The answer to request `request`, which may be a noted split or close: a refusal drops
    /// its note, and a success marks it answered (a split's answer also names the new pane its
    /// layout waits for). The view may have shown the change before the answer came: it is
    /// looked at again.
    fn balanceAnswered(self: *Core, request: u64, payload: ?json.Value, refused: bool) void {
        for (self.balance_notes.items, 0..) |*n, i| {
            if (n.request != request) continue;
            if (refused) {
                n.free(self.gpa);
                _ = self.balance_notes.orderedRemove(i);
                return;
            }
            if (n.split) {
                const ids = model.items(model.get(payload orelse .null, "block_ids"));
                const made = if (ids.len == 0) null else model.str(ids[0]);
                n.block = if (made) |id| self.gpa.dupe(u8, id) catch null else null;
                if (n.block == null) {
                    n.free(self.gpa);
                    _ = self.balance_notes.orderedRemove(i);
                    return;
                }
            }
            n.answered = true;
            return self.settleBalance();
        }
    }

    /// Balance each noted tab whose split or close the held view shows done, once, and drop
    /// the notes of tabs that are gone or of another session than the one shown.
    fn settleBalance(self: *Core) void {
        const view = self.view orelse return;
        var i: usize = 0;
        while (i < self.balance_notes.items.len) {
            const n = self.balance_notes.items[i];
            const state = balanceState(&view, n);
            if (state == .waiting) {
                i += 1;
                continue;
            }
            _ = self.balance_notes.orderedRemove(i);
            defer n.free(self.gpa);
            if (state == .gone) continue;
            // Two changes of the tab in one view are balanced once.
            var j = i;
            while (j < self.balance_notes.items.len) {
                const other = self.balance_notes.items[j];
                if (std.mem.eql(u8, other.window, n.window) and balanceState(&view, other) == .ready) {
                    _ = self.balance_notes.orderedRemove(j);
                    other.free(self.gpa);
                } else j += 1;
            }
            self.balanceSplits(view.session, n.window, true);
        }
    }

    const BalanceState = enum { waiting, ready, gone };

    fn balanceState(view: *const model.View, n: BalanceNote) BalanceState {
        if (!std.mem.eql(u8, view.session, n.session)) return .gone;
        const w = for (view.windows) |w| {
            if (std.mem.eql(u8, w.id, n.window)) break w;
        } else return .gone;
        if (!n.answered) return .waiting;
        const block = n.block orelse return .waiting;
        // A close that leaves no tiled pane leaves nothing to balance.
        const layout = w.layout orelse return if (n.split) .waiting else .gone;
        return if (layoutHas(layout, block) == n.split) .ready else .waiting;
    }

    fn forgetBalance(self: *Core) void {
        for (self.balance_notes.items) |n| n.free(self.gpa);
        self.balance_notes.clearRetainingCapacity();
    }

    /// A new view of its session is held: note its splits (#859), before anything is balanced
    /// in it. A split not seen before is remembered with whether it came with a ratio of its
    /// own, unless this phone made it (`splitMade`) or asked for it and lost the answer
    /// (`keepUnansweredSplits`); one that is no longer at such a ratio, as Balance Splits or
    /// another device leaves it, is not one of its own any more. A split that left the view is
    /// forgotten, and so is a split this phone made that the view, new enough to show it, does
    /// not have, with every ask of the session (#872). The other sessions' splits stay as they
    /// were remembered, until a view of theirs is held.
    ///
    /// `earlier`: the view is not this connection's word (`Follow.view_current`), one taken
    /// over from a follow that the connection before read. It may have been read before the
    /// link's end, so with an ask of the session standing it decides nothing of what is this
    /// phone's own: a split it shows for the first time may be the one that was asked for as
    /// well as one there before, and is told of never; the asks wait for the view read after it.
    fn seeSplits(self: *Core, view: *const model.View, earlier: bool) void {
        const gpa = self.gpa;
        var asks = false;
        for (self.unanswered_splits.items) |kept| {
            if (std.mem.eql(u8, kept, view.session)) asks = true;
        }
        const undecided = earlier and asks;
        for (self.seen_splits.items) |*s| s.held = false;
        for (view.windows) |w| if (w.layout) |layout| self.seeSplit(view.session, layout, undecided);
        var i: usize = 0;
        while (i < self.seen_splits.items.len) {
            const s = self.seen_splits.items[i];
            if (s.held or !std.mem.eql(u8, s.session, view.session)) {
                i += 1;
                continue;
            }
            _ = self.seen_splits.orderedRemove(i);
            gpa.free(s.id);
            gpa.free(s.session);
        }
        // What the view shows of the session's splits is all it has: a split this phone made
        // that is not among them was closed, here or elsewhere, and is not kept past the view.
        // A view older than the split's answer was asked before the split was made, and says
        // nothing of it.
        i = 0;
        while (i < self.made_splits.items.len) {
            const kept = self.made_splits.items[i];
            if (!std.mem.eql(u8, kept.session, view.session) or (kept.revision != null and view.revision < kept.revision.?)) {
                i += 1;
                continue;
            }
            _ = self.made_splits.orderedRemove(i);
            kept.free(gpa);
        }
        // The asks of the session go with its view, whether a split took one or not, but not
        // with one that is not this connection's word: it may have been read before they were
        // made, and the view read after it takes them.
        if (undecided) return;
        i = 0;
        while (i < self.unanswered_splits.items.len) {
            const kept = self.unanswered_splits.items[i];
            if (!std.mem.eql(u8, kept, view.session)) {
                i += 1;
                continue;
            }
            _ = self.unanswered_splits.orderedRemove(i);
            gpa.free(kept);
        }
    }

    fn seeSplit(self: *Core, session: []const u8, layout: *const model.Layout, undecided: bool) void {
        const s = switch (layout.*) {
            .block => return,
            .split => |s| s,
        };
        self.seeSplit(session, s.first, undecided);
        self.seeSplit(session, s.second, undecided);
        // A split the server gave no id cannot be told from another across views.
        if (s.id.len == 0) return;
        const gpa = self.gpa;
        // This phone's own split, at whatever ratio the view first shows it.
        const made = self.madeHere(session, s.id);
        for (self.seen_splits.items) |*seen| {
            if (!std.mem.eql(u8, seen.id, s.id) or !std.mem.eql(u8, seen.session, session)) continue;
            seen.held = true;
            if (made or (seen.own and !balance.ofItsOwn(layout))) seen.own = false;
            return;
        }
        const copy = gpa.dupe(u8, s.id) catch return;
        const owner = gpa.dupe(u8, session) catch return gpa.free(copy);
        // Seen for the first time: while an ask of its session stands, every split the view
        // shows for the first time is taken as the one a request of this phone made whose
        // answer was lost (#872) — the ask does not say which split the request made, and a
        // wrongful notice is the worse fault, so one is not told from the other. A made
        // entry names its split already and keeps precedence. Of a view that may have been
        // read before the ask nothing is known: that one is told of never too.
        const asked = !made and !undecided and self.unansweredHere(session);
        self.seen_splits.append(gpa, .{ .session = owner, .id = copy, .own = !(made or asked or undecided) and balance.ofItsOwn(layout), .held = true }) catch {
            gpa.free(copy);
            gpa.free(owner);
        };
    }

    /// Whether `id` is a split of `session` this phone made that no view has shown yet
    /// (`splitMade`): this view shows it now, so it is taken from those.
    fn madeHere(self: *Core, session: []const u8, id: []const u8) bool {
        for (self.made_splits.items, 0..) |kept, i| {
            if (!std.mem.eql(u8, kept.id, id) or !std.mem.eql(u8, kept.session, session)) continue;
            _ = self.made_splits.orderedRemove(i);
            kept.free(self.gpa);
            return true;
        }
        return false;
    }

    /// Whether an ask of `session` stands (`keepUnansweredSplits`): a request that may have
    /// made a split lost its answer, and no view of the session has been read since. While
    /// one stands, every split a view of the session shows for the first time is taken as
    /// this phone's own (#872); the ask does not say which split the request made, so it is
    /// not spent on the first one that shows — `seeSplits` drops the asks of the session
    /// with its view.
    fn unansweredHere(self: *Core, session: []const u8) bool {
        for (self.unanswered_splits.items) |kept| {
            if (std.mem.eql(u8, kept, session)) return true;
        }
        return false;
    }

    /// The answer to a request of this phone names the splits it made in `session`: `split_ids`
    /// of `session.new_split`, `created_split_id` of `session.move_block`. They are this
    /// phone's own, told of never (#859), at whatever ratio a view first shows them: kept by
    /// session and id until one does.
    fn splitMade(self: *Core, session: []const u8, payload: ?json.Value) void {
        const value = payload orelse return;
        const revision = model.int(model.get(value, "revision"));
        for (model.items(model.get(value, "split_ids"))) |id| {
            if (model.str(id)) |named| self.keepMadeSplit(session, named, revision);
        }
        if (model.str(model.get(value, "created_split_id"))) |id| self.keepMadeSplit(session, id, revision);
    }

    /// `answer` is what a worker's `session.new_split`, sent as request `request` to split
    /// `anchor`, was answered: the split it made is this phone's own and its tab is balanced
    /// after it, as with a split the `split` command makes. Called with the lock held.
    pub fn splitAnswered(self: *Core, session: []const u8, request: u64, anchor: []const u8, answer: json.Value) void {
        self.splitMade(session, answer);
        self.expectBalance(request, anchor, true);
        self.balanceAnswered(request, answer, false);
    }

    fn keepMadeSplit(self: *Core, session: []const u8, id: []const u8, revision: ?i64) void {
        if (id.len == 0) return;
        for (self.made_splits.items) |kept| {
            if (std.mem.eql(u8, kept.id, id) and std.mem.eql(u8, kept.session, session)) return;
        }
        const gpa = self.gpa;
        const owner = gpa.dupe(u8, session) catch return;
        const copy = gpa.dupe(u8, id) catch return gpa.free(owner);
        self.made_splits.append(gpa, .{ .session = owner, .id = copy, .revision = revision }) catch {
            gpa.free(owner);
            gpa.free(copy);
        };
    }

    /// The link ended with requests on their way that may have made splits: whether the server
    /// ran each is not known, and no answer names what it made. Each leaves its session among
    /// the unanswered splits until the next view of that session that is this connection's
    /// word (`seeSplits`), where a split seen for the first time is taken as this phone's own
    /// (#872). Called before `keepCreatesAgain`, which takes the creates' entries out of the
    /// requests on their way. A request of a session the model was dropped for (`clearModel`)
    /// leaves none: the server it was sent to is gone with the model, and no view of it can
    /// answer the ask (#872).
    fn keepUnansweredSplits(self: *Core) void {
        var it = self.pending.iterator();
        while (it.next()) |kv| {
            const session = splitSession(kv.value_ptr.*) orelse continue;
            var known = false;
            for (self.sessions.items) |s| {
                if (std.mem.eql(u8, s.id, session)) {
                    known = true;
                    break;
                }
            }
            if (!known) continue;
            const copy = self.gpa.dupe(u8, session) catch continue;
            self.unanswered_splits.append(self.gpa, copy) catch self.gpa.free(copy);
        }
    }

    /// Auto-balance is about to move the split `id` of `session`: true when that split came
    /// with a ratio of its own (#859). From here it is not one of its own, so a split is told
    /// of once.
    fn evensOwnRatio(self: *Core, session: []const u8, id: []const u8) bool {
        for (self.seen_splits.items) |*s| {
            if (!std.mem.eql(u8, s.session, session) or !std.mem.eql(u8, s.id, id)) continue;
            const own = s.own;
            s.own = false;
            return own;
        }
        return false;
    }

    /// All that was remembered of ratios of its own, with the core: a session change and a
    /// lost link keep it (#859), as a split keeps its id while it exists.
    fn forgetOwnRatios(self: *Core) void {
        for (self.seen_splits.items) |s| {
            self.gpa.free(s.id);
            self.gpa.free(s.session);
        }
        self.seen_splits.clearRetainingCapacity();
        self.forgetMadeSplits();
    }

    /// The splits this phone's own requests made and the asks of the ones it asked for, all
    /// of them: they belong to the server the answers came from, and none comes back from a
    /// different one (#872).
    fn forgetMadeSplits(self: *Core) void {
        for (self.made_splits.items) |kept| kept.free(self.gpa);
        self.made_splits.clearRetainingCapacity();
        for (self.unanswered_splits.items) |kept| self.gpa.free(kept);
        self.unanswered_splits.clearRetainingCapacity();
    }

    /// Intent `minimizeFloating`: one request per floating layer of tab `window` (`minimize`),
    /// which needs a tiled pane to stay, or per minimized layer of it (else).
    fn minimizeFloating(self: *Core, session: []const u8, window: []const u8, minimize: bool) void {
        const gpa = self.gpa;
        const view = self.view orelse return;
        for (view.windows) |w| {
            if (!std.mem.eql(u8, w.id, window)) continue;
            if (minimize) {
                if (w.layout == null) return;
                layers: for (w.floating, 0..) |f, i| {
                    if (f.layer.len == 0) continue;
                    for (w.floating[0..i]) |earlier| if (std.mem.eql(u8, earlier.layer, f.layer)) continue :layers;
                    self.sendCommand(protocol.methods.setLayerState, protocol.setLayerState(gpa, session, f.layer, "minimized", null));
                }
            } else {
                layers: for (w.hidden, 0..) |h, i| {
                    if (h.layer.len == 0) continue;
                    for (w.hidden[0..i]) |earlier| if (std.mem.eql(u8, earlier.layer, h.layer)) continue :layers;
                    self.sendCommand(protocol.methods.setLayerState, protocol.setLayerState(gpa, session, h.layer, "normal", false));
                }
            }
            return;
        }
    }

    /// Write `text` to the terminal of `block` in the selected session, which the caller
    /// has checked (`sessionForCommand`). A block of another creator is typed into instead
    /// (`typeIntoBlock`, #1220).
    fn writeText(self: *Core, block: []const u8, text: []const u8) bool {
        if (self.entries.get(block)) |entry| {
            if (!entry.shell) return self.typeIntoBlock(entry, text);
            return self.queueInput(entry, text);
        }
        if (self.resume_pending or self.shellPathHeld(block)) return false;
        // A block a view names as no terminal of Rex's own takes no terminal write (#1220).
        if (self.knownNoShell(block) or self.knownUnavailable(block)) return false;
        // Not a terminal this core mirrors: let the server decide.
        const payload = protocol.terminalWrite(self.gpa, self.selected.?, block, text) catch return false;
        return self.sendRequest(protocol.methods.terminalWrite, payload, .command);
    }

    pub const PaneWriteResult = enum {
        /// The server wrote all of the text.
        sent,
        /// The prompt is no longer the one the answer was for: nothing was written.
        changed,
        /// Not connected, no such session, or the check failed: nothing was written.
        not_sent,
        /// The write went out and was not confirmed: part or all of it may be there.
        unconfirmed,
    };

    /// Intent `paneWrite`: read the pane's program status, and write the text only while it
    /// still holds `expect` (`statusHolds`) and the process the server named as the record's
    /// owner is still the pane's foreground process (`ownerInFront`). Unlike `sendText` it names its session, so it
    /// works for a session that is not selected and for a parked core, whose control
    /// connection stays. Nothing is queued while the link is down. One answer for `tag`
    /// follows through the dedicated onPaneWrite callback.
    fn paneWrite(self: *Core, w: protocol.PaneWrite) void {
        if (!self.ready) return self.notePaneWrite(w.tag, .not_sent, "not connected to the server");
        if (!self.exists(w.session)) return self.notePaneWrite(w.tag, .not_sent, "the session is gone");
        // No program status to check, and no terminal to write to (#1220).
        if (!self.shellBlockUsable(w.session, w.block)) return self.notePaneWrite(w.tag, .not_sent, "the pane is not a terminal");
        if (w.text.len == 0 or w.text.len > protocol.max_composer_text) return self.notePaneWrite(w.tag, .not_sent, "the answer is empty or too long");
        const gpa = self.gpa;
        const op = PaneWriteOp.create(gpa, w) catch return self.notePaneWrite(w.tag, .not_sent, "out of memory");
        const payload = protocol.blockCall(gpa, w.session, w.block) catch {
            op.destroy(gpa);
            return self.notePaneWrite(w.tag, .not_sent, "out of memory");
        };
        if (!self.sendRequest(protocol.methods.terminalProgramStatus, payload, .{ .pane_write_check = op })) {
            self.notePaneWrite(w.tag, .not_sent, "the status check could not be sent");
            op.destroy(gpa);
        }
    }

    /// The answer to a `paneWrite` status check: write, or report why not.
    fn paneWriteChecked(self: *Core, op: *PaneWriteOp, payload: ?json.Value, err: ?protocol.ResponseError) void {
        const w = op.write;
        if (err) |e| return self.notePaneWrite(w.tag, .not_sent, e.message);
        if (!self.shellBlockUsable(w.session, w.block)) return self.notePaneWrite(w.tag, .not_sent, "the pane is not a terminal");
        if (!statusHolds(w.expect, payload orelse .null)) return self.notePaneWrite(w.tag, .changed, "the prompt was answered or changed");
        // Any program that writes to the pane can report a status, so a record that still
        // holds says nothing of which program would read the answer. The server names the
        // process that was in front when the record was reported: the answer goes out only
        // while that process is still in front, not to a program started since (#32). A
        // server that names no owner gives nothing to compare, and the record alone decides,
        // as it did before.
        const owner = ownerPid(w.expect.id, payload orelse .null) orelse return self.paneWriteSend(w);
        const gpa = self.gpa;
        const next = PaneWriteOp.create(gpa, w) catch return self.notePaneWrite(w.tag, .not_sent, "out of memory");
        next.owner = owner;
        const call = protocol.blockCall(gpa, w.session, w.block) catch {
            next.destroy(gpa);
            return self.notePaneWrite(w.tag, .not_sent, "out of memory");
        };
        if (!self.sendRequest(protocol.methods.terminalProcess, call, .{ .pane_write_owner = next })) {
            self.notePaneWrite(w.tag, .not_sent, "the process check could not be sent");
            next.destroy(gpa);
        }
    }

    /// The answer to a `paneWrite` process check: write while the record's owner is in front.
    fn paneWriteOwned(self: *Core, op: *PaneWriteOp, payload: ?json.Value, err: ?protocol.ResponseError) void {
        const w = op.write;
        if (err) |e| return self.notePaneWrite(w.tag, .not_sent, e.message);
        if (!self.shellBlockUsable(w.session, w.block)) return self.notePaneWrite(w.tag, .not_sent, "the pane is not a terminal");
        if (!ownerInFront(op.owner, payload orelse .null)) return self.notePaneWrite(w.tag, .changed, "another program is in front of the one that asked");
        self.paneWriteSend(w);
    }

    /// The write of a `paneWrite` that passed its checks.
    fn paneWriteSend(self: *Core, w: protocol.PaneWrite) void {
        if (!self.shellBlockUsable(w.session, w.block)) return self.notePaneWrite(w.tag, .not_sent, "the pane is not a terminal");
        if (self.shellPathHeld(w.block)) return self.notePaneWrite(w.tag, .not_sent, "an upload path is still being inserted");
        const gpa = self.gpa;
        const tag = gpa.dupe(u8, w.tag) catch return self.notePaneWrite(w.tag, .not_sent, "out of memory");
        const write = protocol.terminalWrite(gpa, w.session, w.block, w.text) catch {
            gpa.free(tag);
            return self.notePaneWrite(w.tag, .not_sent, "out of memory");
        };
        if (!self.sendRequest(protocol.methods.terminalWrite, write, .{ .pane_write = .{ .tag = tag, .bytes = w.text.len } })) {
            self.notePaneWrite(tag, .not_sent, "the write could not be sent");
            gpa.free(tag);
        }
    }

    fn notePaneWrite(self: *Core, tag: []const u8, result: PaneWriteResult, message: []const u8) void {
        if (self.host.onPaneWrite == null) return;
        const text = std.mem.concat(self.gpa, u8, &.{ tag, message }) catch return;
        self.notes.append(self.gpa, .{ .pane_write = .{ .text = text, .tag_len = tag.len, .result = result } }) catch self.gpa.free(text);
    }

    /// Tell the app (`Host.onCreated`) of a session, or a tab of one, the server made for an intent of the person's
    /// (#634) that was sent with the number `tag`. `release` hands the notes over before the state of the same
    /// moment, so the app knows the id first.
    fn noteCreated(self: *Core, session: []const u8, window: []const u8, tag: ?i64) void {
        if (self.host.onCreated == null) return;
        const text = std.mem.concat(self.gpa, u8, &.{ session, window }) catch return;
        self.notes.append(self.gpa, .{ .created = .{ .text = text, .session_len = session.len, .tag = tag } }) catch self.gpa.free(text);
    }

    /// Intent `paneScreen`: read the last lines of the pane's screen from the server
    /// (`screenTail`), for the notification of a prompt (#32). Only the live screen is asked
    /// for (#624): a server below revision 37 sends the scrollback too, and the answer is
    /// read the same way. The server keeps a terminal's
    /// text whether or not a client shows it, so this works for a pane that has no view, in
    /// a session that is not selected, and for a parked core; the core's own copy of a pane
    /// exists only for the selected session's. Nothing is queued while the link is down. One
    /// answer for `tag` follows through onPaneScreen, with no lines when they could not be read.
    fn paneScreen(self: *Core, s: protocol.PaneScreen) void {
        // A block known to be no terminal of Rex's own has no screen to format (#1220).
        if (!self.ready or !self.exists(s.session) or !self.shellBlockUsable(s.session, s.block)) return self.notePaneScreen(s.tag, "");
        const gpa = self.gpa;
        const op = PaneScreenOp.create(gpa, s.tag, s.session, s.block) catch return self.notePaneScreen(s.tag, "");
        const payload = protocol.terminalFormat(gpa, s.session, s.block, screen_tail_bytes, .live_screen) catch {
            op.free(gpa);
            return self.notePaneScreen(s.tag, "");
        };
        if (!self.sendRequest(protocol.methods.terminalFormat, payload, .{ .pane_screen = op })) {
            self.notePaneScreen(s.tag, "");
            op.free(gpa);
        }
    }

    /// The answer to a `paneScreen` format: all of the text, or its start. The text is the
    /// screen, or from an older server the scrollback and then the screen, so only its end is
    /// wanted: when more remains, the last `screen_tail_bytes` of it are read.
    fn paneScreenFormatted(self: *Core, op: PaneScreenOp, payload: ?json.Value, err: ?protocol.ResponseError) void {
        const result = payload orelse .null;
        const content = model.str(model.get(result, "content"));
        if (err != null or content == null) return self.notePaneScreen(op.tag, "");
        if (!self.shellBlockUsable(op.session, op.block)) return self.notePaneScreen(op.tag, "");
        const id = model.get(result, "id") orelse return self.notePaneLines(op.tag, content.?, true);
        // A server that does not say how long the text is gives no way to its end.
        const total = model.int(model.get(result, "total")) orelse return self.notePaneScreen(op.tag, "");
        if (id != .integer or total < 0) return self.notePaneScreen(op.tag, "");
        const offset = @max(0, total - screen_tail_bytes);
        const gpa = self.gpa;
        var next = PaneScreenOp.create(gpa, op.tag, op.session, op.block) catch return self.notePaneScreen(op.tag, "");
        next.cut = offset > 0;
        // A read counts its bytes as JSON text, where one byte takes up to six.
        const read = protocol.terminalBlobRead(gpa, op.session, op.block, id.integer, offset, screen_tail_bytes * 6) catch {
            next.free(gpa);
            return self.notePaneScreen(op.tag, "");
        };
        if (!self.sendRequest(protocol.methods.terminalBlobRead, read, .{ .pane_screen_tail = next })) {
            self.notePaneScreen(op.tag, "");
            next.free(gpa);
        }
    }

    /// The answer to a `paneScreen` read of the end of the text. A read that stops before
    /// the end would show lines that are not the last ones, so it counts as no answer.
    fn paneScreenRead(self: *Core, op: PaneScreenOp, payload: ?json.Value, err: ?protocol.ResponseError) void {
        const result = payload orelse .null;
        const data = model.str(model.get(result, "data"));
        if (err != null or data == null or model.boolean(model.get(result, "eof")) != true) return self.notePaneScreen(op.tag, "");
        if (!self.shellBlockUsable(op.session, op.block)) return self.notePaneScreen(op.tag, "");
        self.notePaneLines(op.tag, data.?, !op.cut);
    }

    fn notePaneLines(self: *Core, tag: []const u8, text: []const u8, whole: bool) void {
        const lines = screenTail(self.gpa, text, whole) catch return self.notePaneScreen(tag, "");
        defer self.gpa.free(lines);
        self.notePaneScreen(tag, lines);
    }

    fn notePaneScreen(self: *Core, tag: []const u8, lines: []const u8) void {
        if (self.host.onPaneScreen == null) return;
        const text = std.mem.concat(self.gpa, u8, &.{ tag, lines }) catch return;
        self.notes.append(self.gpa, .{ .pane_screen = .{ .text = text, .tag_len = tag.len } }) catch self.gpa.free(text);
    }

    /// Text typed into [block], as the `sendText` intent does (`command`): only while a session is attached.
    pub fn sendText(self: *Core, block: []const u8, text: []const u8) bool {
        self.lock.lock();
        defer self.release();
        if (self.quit or self.sessionForCommand() == null) return false;
        return self.typeText(block, text);
    }

    fn typeText(self: *Core, block: []const u8, text: []const u8) bool {
        const held = self.holdFor(block) orelse return self.writeText(block, text);
        if (held.arrived) |new| return self.writeText(new, text);
        const copy = self.gpa.dupe(u8, text) catch return false;
        held.items.append(self.gpa, .{ .text = copy }) catch {
            self.gpa.free(copy);
            return false;
        };
        return true;
    }

    /// True once the core has queued the paste, or holds it for a pane on its way (`held_input`), not merely because the UI requested it.
    pub fn paste(self: *Core, block: []const u8, text: []const u8, confirmed: bool) bool {
        self.lock.lock();
        defer self.release();
        return !self.quit and self.pasteOrHold(block, text, confirmed);
    }

    fn pasteOrHold(self: *Core, block: []const u8, text: []const u8, confirmed: bool) bool {
        const held = self.holdFor(block) orelse return self.pasteLocked(block, text, confirmed);
        if (held.arrived) |new| return self.pasteLocked(new, text, confirmed);
        const copy = self.gpa.dupe(u8, text) catch return false;
        held.items.append(self.gpa, .{ .paste = .{ .text = copy, .confirmed = confirmed } }) catch {
            self.gpa.free(copy);
            return false;
        };
        return true;
    }

    fn pasteLocked(self: *Core, block: []const u8, text: []const u8, confirmed: bool) bool {
        if (self.sessionForCommand() == null) return false;
        const entry = self.entries.get(block);
        if (entry) |e| if (e.unavailable or e.removed) return false;
        // Recheck the mode here: it can change after the UI decides whether to ask.
        const bracketed = if (entry) |e| pasteMode(e) else false;
        const input = protocol.pasteInput(self.gpa, text, bracketed, confirmed) catch |err| {
            if (err == error.NeedsConfirm) self.noteError("paste_needs_confirm", "the terminal has bracketed paste off; paste again to confirm");
            return false;
        };
        defer self.gpa.free(input);
        // A block of another creator takes the text itself, in one `paste` event: the server
        // frames it for the block's program, so it goes as it is, never in paste marks (#1220).
        if (entry) |e| if (!e.shell) {
            const session = self.blockInputSession(e) orelse return false;
            self.sizeStep(e, .used);
            return self.sendBlockInput(e, protocol.blockPaste(self.gpa, session, e.id, text));
        };
        if (entry) |e| return self.queuePaste(e, input, bracketed);
        return self.writeText(block, input);
    }

    /// An Android key event for a terminal block (action: 0 down, 1 up, 2 repeat).
    /// `plain` is what the key types with Ctrl, Alt and Meta let go, 0 for a character without a key event.
    pub fn key(self: *Core, block: []const u8, key_code: i32, meta: i32, unicode: u32, action: u8, plain: u32) void {
        const pressed: HeldInput.Key = .{ .code = key_code, .meta = meta, .unicode = unicode, .action = keyAction(action) orelse return, .plain = plain };
        self.lock.lock();
        defer self.release();
        const held = self.holdFor(block) orelse return self.keyLocked(block, pressed);
        if (!held.takesKey(pressed)) return self.keyLocked(block, pressed);
        held.items.append(self.gpa, .{ .key = pressed }) catch return;
        if (held.arrived) |new| self.keyLocked(new, pressed);
    }

    fn keyLocked(self: *Core, block: []const u8, k: HeldInput.Key) void {
        const entry = self.entries.get(block) orelse return;
        if (entry.unavailable) return;
        if (!entry.shell) return self.keyIntoBlock(entry, k.code, k.meta, pane.Keys.eventChar(k.meta, k.unicode, k.plain), k.action);
        var buf: [128]u8 = undefined;
        const bytes = entry.pane.encodeEvent(&buf, k.code, k.meta, k.unicode, k.plain, k.action);
        if (bytes.len > 0) _ = self.queueInput(entry, bytes);
    }

    // ------------------------------------- what is typed for a pane on its way (#1353, #1361, `HeldInput`)

    /// A new tab, pane or session was asked for by `request`: what the focused pane gets from here on is for it.
    fn holdInput(self: *Core, request: u64, what: HeldInput.What) void {
        self.dropHeldInput("conflict", switch (what) {
            inline else => |w| "a new " ++ @tagName(w) ++ " was asked for after it",
        });
        const focused = focusedBlock(self.view) orelse return;
        const copy = self.gpa.dupe(u8, focused) catch return;
        self.held_input = .{ .what = what, .request = request, .pane = copy, .asked_ms = ds.nowMs(self.io) };
    }

    /// The pane said where its shell is, asked by `question`: the create goes out next, and what is held waits for that.
    fn heldInputFollows(self: *Core, question: u64) void {
        if (self.held_input) |*held| if (held.request == question) {
            held.request = self.next_id;
        };
    }

    /// The answer to the create `request`, which may be the one input is held for: what it made, or why it made nothing.
    fn heldInputAnswered(self: *Core, request: u64, payload: ?json.Value, err: ?protocol.ResponseError) void {
        const held = if (self.held_input) |*h| h else return;
        if (held.request != request or held.made != null) return;
        if (err) |e| return held.refuse(self.gpa, e.code, e.message);
        const answer = payload orelse .null;
        const made = if (held.what == .session) model.get(answer, "session_id") else made: {
            const blocks = model.items(model.get(answer, "block_ids"));
            break :made if (blocks.len > 0) blocks[0] else null;
        };
        held.made = self.gpa.dupe(u8, model.str(made) orelse return) catch return;
        self.settleHeldInput();
    }

    /// What takes the input for `block` in its place now, if anything does.
    fn holdFor(self: *Core, block: []const u8) ?*HeldInput {
        const held = if (self.held_input) |*h| h else return null;
        return if (held.takes(block, focusedBlock(self.view))) held else null;
    }

    /// Whether what is typed into `before` is for the same pane as what is typed into `after`, which has the focus now: the one
    /// asked for while `before` had it (#1362). Text the keyboard still composes goes on there. False once the person picked
    /// another pane, or the hold is over.
    pub fn inputWentOn(self: *Core, before: []const u8, after: []const u8) bool {
        self.lock.lock();
        defer self.lock.unlock();
        return if (self.held_input) |*held| held.takes(before, after) else false;
    }

    /// The pane that had the focus when a new one was asked for, while what is typed into it is held for that one: where the
    /// app types while it shows no pane, as from the moment a new session is shown until its first pane is known (#1362).
    pub fn heldPane(self: *Core, gpa: Allocator) !?[]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        const held = if (self.held_input) |*h| h else return null;
        return if (held.takes(held.pane, focusedBlock(self.view))) try gpa.dupe(u8, held.pane) else null;
    }

    /// The person went to another tab or pane: what is typed from here on is for that one. What
    /// is held already is still the new pane's.
    fn leaveHeldInput(self: *Core) void {
        if (self.held_input) |*held| held.taking = false;
    }

    /// The new pane is known and a view shows it: it gets what was held for it, before anything
    /// the app sends there itself. What the app still sends to the pane before, until it has the
    /// state that names the new one, follows (`holdFor`).
    fn settleHeldInput(self: *Core) void {
        const held = if (self.held_input) |*h| h else return;
        if (held.arrived != null) return;
        const made = held.made orelse return;
        const view = self.view orelse return;
        if (!self.isSelected(view.session)) return;
        const block = if (held.what != .session) made else if (std.mem.eql(u8, view.session, made)) focusedBlock(view) orelse return else return;
        if (!placed(&view, block) or !self.entries.contains(block)) return;
        held.arrived = self.gpa.dupe(u8, block) catch return;
        for (held.items.items) |item| switch (item) {
            .key => |k| self.keyLocked(block, k),
            .text => |text| _ = self.writeText(block, text),
            .paste => |p| _ = self.pasteLocked(block, p.text, p.confirmed),
        };
    }

    /// Nothing comes for what is held, for `reason`, or for the one the server refused it with: it
    /// is dropped, never typed into the pane before, and the person is told. With none nothing is said.
    fn dropHeldInput(self: *Core, code: []const u8, reason: []const u8) void {
        var held = self.held_input orelse return;
        self.held_input = null;
        defer held.deinit(self.gpa);
        if (held.items.items.len == 0 or held.arrived != null) return;
        const message = std.fmt.allocPrint(self.gpa, "{s}; what you typed for the new {t} was not sent", .{ if (held.refused) |e| e.message else reason, held.what }) catch return;
        defer self.gpa.free(message);
        self.noteError(if (held.refused) |e| e.code else code, message);
    }

    /// Whether the hold ended at `now`, the new pane not being there in time.
    fn heldInputOver(self: *Core, now: i64) bool {
        const held = if (self.held_input) |*h| h else return false;
        if (held.left(now) > 0) return false;
        switch (held.what) {
            inline else => |w| self.dropHeldInput("new_" ++ @tagName(w) ++ "_late", "the new " ++ @tagName(w) ++ " did not open in time"),
        }
        return true;
    }

    // ------------------------------------- input for a block of another creator (#1220)
    //
    // A block of another creator drawn as a terminal reads no bytes encoded for a terminal and
    // takes no `com.superlogical.terminal.write`. Its input goes as `block.event`s, which run in
    // the order they are sent: each key and each character typed alone as `client.key` names it,
    // longer text as `paste`, and the pointer as the `mouse` and `wheel` a terminal's program gets.
    // None of it is kept for later: nothing typed goes again on a new link, or to a plugin that
    // started over.

    /// The session input for `entry`'s block of another creator goes to now; null when none may:
    /// a watched or minimized pane takes none, nor a block the server says is unavailable, nor
    /// any while the link is down or its session reattaches.
    fn blockInputSession(self: *const Core, entry: *const Entry) ?[]const u8 {
        if (entry.shell or entry.watched or entry.minimized_preview or entry.unavailable or entry.removed) return null;
        if (!self.ready or self.resume_pending) return null;
        const session = self.selected orelse return null;
        if (!std.mem.eql(u8, entry.session, session)) return null;
        return session;
    }

    /// Queue `block.event` `payload` for `entry`'s block. Whether it was queued.
    fn sendBlockInput(self: *Core, entry: *const Entry, payload: Allocator.Error![]u8) bool {
        const text = payload catch return false;
        return self.sendRequest(protocol.methods.blockEvent, text, .{ .block_input = entry.serial });
    }

    /// A key pressed, let go or held on `entry`'s block of another creator, with every field
    /// `client.key` names (`block_keys.key`). A key Velo cannot name that types nothing tells the
    /// block nothing, but the release of a character without a key does: it says which it is.
    /// A press takes the block, as typing into a terminal does.
    fn keyIntoBlock(self: *Core, entry: *Entry, key_code: i32, meta: i32, unicode: u32, action: u8) void {
        const session = self.blockInputSession(entry) orelse return;
        const act = block_keys.action(action) orelse return;
        var scratch: block_keys.Scratch = .{};
        const k = block_keys.key(&scratch, key_code, meta, unicode, act);
        if (std.mem.eql(u8, k.key, "unidentified") and k.text.len == 0 and k.unshifted_codepoint == 0 and !k.composing) return;
        if (action != 1) self.sizeStep(entry, .used);
        _ = self.sendBlockInput(entry, protocol.blockKey(self.gpa, session, entry.id, k));
    }

    /// `named` pressed, with the text it types, and let go on `entry`'s block. Whether both went.
    fn pressIntoBlock(self: *Core, entry: *Entry, session: []const u8, named: block_keys.Named) bool {
        for ([_][]const u8{ "press", "release" }, [_][]const u8{ named.text, "" }) |act, text| {
            const k: protocol.BlockKey = .{
                .key = named.key,
                .mods = named.mods,
                .consumed_mods = if (text.len > 0) named.mods else "",
                .text = text,
                .unshifted_codepoint = named.unshifted,
                .composing = false,
                .action = act,
            };
            if (!self.sendBlockInput(entry, protocol.blockKey(self.gpa, session, entry.id, k))) return false;
        }
        return true;
    }

    /// Text typed into `entry`'s block of another creator, as the keyboard or the IME commits
    /// it: a character alone and the control characters a keyboard types as their keys, and its
    /// longer runs as pastes (`block_keys.Typed`). A text that holds a key encoded for a terminal
    /// sends nothing.
    fn typeIntoBlock(self: *Core, entry: *Entry, text: []const u8) bool {
        const session = self.blockInputSession(entry) orelse return false;
        if (!block_keys.typable(text)) return false;
        self.sizeStep(entry, .used);
        var steps: block_keys.Typed = .{ .text = text };
        while (steps.next()) |step| {
            const sent = switch (step) {
                .text => |run| self.sendBlockInput(entry, protocol.blockPaste(self.gpa, session, entry.id, run)),
                .key => |named| self.pressIntoBlock(entry, session, named),
            };
            if (!sent) return false;
        }
        return true;
    }

    /// Forget the block of another creator last told it has focus (#1220), without sending.
    fn forgetFocusTold(self: *Core) void {
        if (self.focus_told) |old| self.gpa.free(old);
        self.focus_told = null;
    }

    /// Tell the told block it lost focus before its session or view goes; `send_out` is false
    /// when the link or model is dropping and no request may go.
    fn leaveFocusTold(self: *Core, send_out: bool) void {
        if (self.focus_told) |old| {
            if (send_out) if (self.entries.get(old)) |entry| if (self.blockInputSession(entry)) |session| {
                _ = self.sendBlockInput(entry, protocol.blockFocus(self.gpa, session, entry.id, false));
            };
        }
        self.forgetFocusTold();
    }

    /// Tell a block of another creator that gained or lost the focus of the installed view
    /// (#1220): driven by the server's view and current entry capabilities, so tab, session,
    /// close and recovery changes are told and rapid focus intents settle on the latest view.
    fn syncFocus(self: *Core) void {
        var want: ?[]const u8 = null;
        if (focusedBlock(self.view)) |block| if (self.entries.get(block)) |entry| {
            if (!entry.shell and !entry.unavailable and !entry.watched and !entry.minimized_preview and !entry.removed) want = block;
        };
        if (self.focus_told) |old| {
            if (want != null and std.mem.eql(u8, old, want.?)) return;
            if (self.entries.get(old)) |entry| if (self.blockInputSession(entry)) |session| {
                _ = self.sendBlockInput(entry, protocol.blockFocus(self.gpa, session, entry.id, false));
            };
            self.forgetFocusTold();
        }
        if (want) |block| {
            const entry = self.entries.get(block) orelse return;
            const session = self.blockInputSession(entry) orelse return;
            if (self.sendBlockInput(entry, protocol.blockFocus(self.gpa, session, entry.id, true))) {
                self.focus_told = self.gpa.dupe(u8, block) catch null;
            }
        }
    }

    /// Attach (`window` = ANativeWindow) or detach (null) the pane's render surface.
    /// The window reference is consumed in every case. The first surface with an area
    /// shows the pane: the core takes its block and asks for the size that fits
    /// (`SizeRules`). A surface with a zero axis shows nothing. A surface for a pane that
    /// is shown only replaces it; the app sends the `fit` intent once the new size has
    /// settled. A pane whose surface was a preview is shown by it as by a first surface.
    pub fn paneSurface(self: *Core, block: []const u8, window: ?*anyopaque, w: u32, h: u32) void {
        self.setPaneSurface(block, window, w, h, .surface);
    }

    /// Like `paneSurface`, but the surface is a preview (the tab overview): it draws the
    /// pane as a shown pane's surface does, while for the size rules the pane is not
    /// shown, so nothing is taken and no size is asked for, also when it is touched or
    /// typed into. `paneSurface` with the same window afterwards shows the pane without a
    /// new renderer, and the other way round.
    pub fn panePreview(self: *Core, block: []const u8, window: ?*anyopaque, w: u32, h: u32) void {
        self.setPaneSurface(block, window, w, h, .preview);
    }

    /// A surface for a minimized terminal. Its stream lives only while the viewer is open.
    /// A late surface callback after another client restores the block cannot detach its normal view.
    pub fn minimizedPreview(self: *Core, block: []const u8, window: ?*anyopaque, w: u32, h: u32) void {
        self.lock.lock();
        defer self.release();
        const win = window orelse {
            if (self.entries.get(block)) |entry| if (entry.minimized_preview) self.removeEntry(entry);
            return;
        };
        // A minimized terminal no tab draws: Rex's own with its row, or another creator's (#1220).
        if (!self.quit and self.ready) if (self.minimizedTerminal(block)) |hidden| {
            if (!self.entries.contains(block)) {
                // A change may precede the view that describes the new instance. Keep the
                // viewer attached, but wait for that view before opening its stream (#1234).
                var caps: Caps = .of(hidden.asBlock());
                if (self.stashed.get(block)) |row| if (row.reads == .paused) {
                    caps.unavailable = true;
                };
                if (self.selected) |session| self.createEntry(block, session, null, .minimized_preview, caps);
            }
            if (self.entries.get(block)) |entry| if (entry.minimized_preview) {
                entry.pane.attachSurface(win, w, h) catch {};
                return;
            };
        };
        if (pane.is_android) ANativeWindow_release(win);
    }

    /// Like `paneSurface` for a pane that is back where it was shown before: its surface
    /// was a preview and the overview closed on the tab it was opened from, or its surface
    /// went away without the pane (`paneSuspend`) and is back: the app is on the screen
    /// again, or what covered the panes is gone. A pane that was shown there is shown again
    /// as it was. Nothing is taken, also not from a client that took the terminal meanwhile,
    /// and a size is asked for only when the fit changed. A pane that was not shown before,
    /// or was closed since, is shown as `paneSurface` shows it.
    pub fn paneResume(self: *Core, block: []const u8, window: ?*anyopaque, w: u32, h: u32) void {
        self.setPaneSurface(block, window, w, h, .resumed);
    }

    /// Detach the pane's surface because the app left the screen (the screen went off,
    /// another app came to the front) or its own sidebar or screen covers the panes: the
    /// pane's view is gone and the pane is not. `paneResume` shows the pane again without
    /// a take.
    pub fn paneSuspend(self: *Core, block: []const u8) void {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return;
        if (entry.minimized_preview) return;
        entry.pane.detachSurface();
        self.sizeStep(entry, .suspended);
    }

    /// `as` is what a window makes of the pane for the size rules: `.surface` (shown),
    /// `.resumed` (shown again as it was) or `.preview`. No window is `.hidden` for all
    /// three.
    fn setPaneSurface(self: *Core, block: []const u8, window: ?*anyopaque, w: u32, h: u32, as: size_rules.Event) void {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse {
            // No pane to own the reference.
            if (window) |win| if (pane.is_android) ANativeWindow_release(win);
            return;
        };
        // The old workspace surface can disappear after the local viewer opened.
        if (entry.minimized_preview) {
            if (window) |win| if (pane.is_android) ANativeWindow_release(win);
            return;
        }
        if (window) |win| {
            // On failure the pane has released the window.
            entry.pane.attachSurface(win, w, h) catch {};
            entry.surface_w = w;
            entry.surface_h = h;
            self.sizeStep(entry, as);
        } else {
            entry.pane.detachSurface();
            self.sizeStep(entry, .hidden);
        }
    }

    /// `live`: a pinch is still changing the scale (`Pane.setScale`).
    pub fn paneScale(self: *Core, block: []const u8, scale: f32, live: bool) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (self.entries.get(block)) |entry| entry.pane.setScale(scale, live);
    }

    /// A drag of (dx, dy) px on the pane: pans sideways, scrolls through scrollback.
    pub fn panePan(self: *Core, block: []const u8, dx: f32, dy: f32, x: f32, y: f32) void {
        self.lock.lock();
        defer self.release();
        const entry = self.entries.get(block) orelse return;
        self.sendScroll(entry, block, entry.pane.pan(dx, dy, x, y) orelse return);
    }

    /// A pointer's scroll of (`dx`, `dy`) px over the pane at (x, y), a wheel's or a trackpad's that the
    /// platform reports as one: a drag that far, of which the history keeps what is not a row
    /// yet, and whose sideways part moves a grid wider than the surface (`Pane.pointerScrollBy`).
    pub fn panePointerScroll(self: *Core, block: []const u8, dx: f32, dy: f32, x: f32, y: f32) void {
        self.lock.lock();
        defer self.release();
        const entry = self.entries.get(block) orelse return;
        self.sendScroll(entry, block, entry.pane.pointerScrollBy(dx, dy, x, y) orelse return);
    }

    /// What a pan is to the pane's program: wheel reports, or cursor keys. Caller holds the lock.
    fn sendScroll(self: *Core, entry: *Entry, block: []const u8, input: pane.Pane.ScrollInput) void {
        // A watched pane scrolls what it holds; nothing goes to its program.
        if (entry.watched) return;
        if (entry.unavailable) return;
        if (!entry.shell) return self.scrollBlock(entry, input);
        const session = self.selected orelse return;
        const stream = entry.stream orelse return;
        if (!self.ready or self.resume_pending or !stream.live_snapshot.load(.acquire)) return;
        for (0..input.count) |_| switch (input.event) {
            .wheel => |w| self.sendCommand(protocol.methods.blockEvent, protocol.wheel(self.gpa, session, block, w.x, w.y, w.delta_y)),
            .cursor => |bytes| _ = self.queueInput(entry, bytes),
        };
    }

    /// `sendScroll` for a block of another creator (#1220): the wheel reports go as they are,
    /// and the rows a terminal would read as cursor keys go as the arrow keys themselves.
    fn scrollBlock(self: *Core, entry: *Entry, input: pane.Pane.ScrollInput) void {
        const session = self.blockInputSession(entry) orelse return;
        const stream = entry.stream orelse return;
        if (!stream.live_snapshot.load(.acquire)) return;
        for (0..input.count) |_| {
            const sent = switch (input.event) {
                .wheel => |w| self.sendBlockInput(entry, protocol.wheel(self.gpa, session, entry.id, w.x, w.y, w.delta_y)),
                .cursor => |bytes| self.pressIntoBlock(entry, session, .{ .key = if (bytes[bytes.len - 1] == 'A') "arrow_up" else "arrow_down" }),
            };
            if (!sent) return;
        }
    }

    /// A tap at (x, y) of a pane whose program takes the mouse: a left click at the tapped cell.
    /// False, with nothing sent, when the program does not take the mouse or there is no cell there.
    pub fn paneClick(self: *Core, block: []const u8, x: f32, y: f32) bool {
        self.lock.lock();
        defer self.release();
        const entry = self.shownEntry(block) orelse return false;
        // A block the server says takes no input now is clicked by nothing (#1220).
        if (entry.unavailable) return false;
        // A terminal another device sized is taken by this very tap (the `touch` op): the program is
        // refitted before a click could reach it, and the cell would hold something else then.
        // That tap only takes the terminal; the next one clicks.
        if (!entry.size.owned or entry.size.take_inflight) return false;
        const cell = entry.pane.mouseCell(x, y) orelse return false;
        const session = self.selected orelse return false;
        const stream = entry.stream orelse return false;
        // As for the wheel: a held picture may be an old program's, which never asked for the mouse.
        if (!self.ready or self.resume_pending or !stream.live_snapshot.load(.acquire)) return false;
        if (!entry.shell) {
            if (self.blockInputSession(entry) == null) return false;
            _ = self.sendBlockInput(entry, protocol.mouse(self.gpa, session, block, "press", cell.x, cell.y));
            _ = self.sendBlockInput(entry, protocol.mouse(self.gpa, session, block, "release", cell.x, cell.y));
            return true;
        }
        self.sendCommand(protocol.methods.blockEvent, protocol.mouse(self.gpa, session, block, "press", cell.x, cell.y));
        self.sendCommand(protocol.methods.blockEvent, protocol.mouse(self.gpa, session, block, "release", cell.x, cell.y));
        return true;
    }

    pub fn paneFind(self: *Core, block: []const u8, needle: []const u8, direction: i32, top_inset_px: f32, options: u32) !@import("pane").SearchResult {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return error.UnknownBlock;
        return entry.pane.find(needle, direction, top_inset_px, options);
    }

    /// Selected text of the pane, or its visible screen text. Caller frees.
    pub fn paneCopy(self: *Core, gpa: Allocator, block: []const u8) ![]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return error.UnknownBlock;
        return entry.pane.copyText(gpa);
    }

    /// The link under the surface point (x, y) of the pane, as the app reads it:
    /// `{"kind":"url"|"localhost"|"file","target":"…","line":0,"col":0,"set":false,"shown":true}`.
    /// `set` says a program set the link (OSC 8), and `shown` that the text on its cells is its
    /// target: the app asks before it opens a link the person could not read. Null when there
    /// is no link there or no such pane. Caller frees.
    pub fn paneLink(self: *Core, gpa: Allocator, block: []const u8, x: f32, y: f32) !?[]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return null;
        const link = (try entry.pane.linkAt(gpa, x, y)) orelse return null;
        defer link.deinit(gpa);
        return try json.Stringify.valueAlloc(gpa, .{
            .kind = @tagName(link.kind),
            .target = link.target,
            .line = link.line,
            .col = link.col,
            .set = link.set,
            .shown = link.shown,
        }, .{});
    }

    /// Underline the link under (x, y) of the pane until `paneUnmarkLink`; false when there is none.
    pub fn paneMarkLink(self: *Core, block: []const u8, x: f32, y: f32) bool {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return false;
        return entry.pane.markLink(x, y);
    }

    pub fn paneUnmarkLink(self: *Core, block: []const u8) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (self.entries.get(block)) |entry| entry.pane.unmarkLink();
    }

    pub fn paneSelectWord(self: *Core, block: []const u8, x: f32, y: f32) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (self.entries.get(block)) |entry| entry.pane.selectWord(x, y);
    }

    pub fn paneCopyModeKey(self: *Core, block: []const u8, key_code: i32, extend: bool) bool {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return false;
        return entry.pane.copyModeKey(key_code, extend);
    }

    /// A local jump of the pane's viewport (`Pane.Jump`); false for a pane or a jump that is not there.
    pub fn paneJump(self: *Core, block: []const u8, to: i32) bool {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return false;
        return entry.pane.jump(std.enums.fromInt(pane.Pane.Jump, to) orelse return false);
    }

    pub fn paneMoveSelectionHandle(self: *Core, block: []const u8, start: bool, x: f32, y: f32) ?[4]i32 {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return null;
        return entry.pane.moveSelectionHandle(start, x, y);
    }

    /// A step of a mouse's or a trackpad's selection over the pane (`Pane.pointerSelect`), as
    /// `Pane.PointerAnswer.bits`; 0 for no such pane or step. Local: the program gets nothing.
    pub fn panePointerSelect(self: *Core, block: []const u8, step: i32, x: f32, y: f32, clicks: i32, extend: bool) i32 {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return 0;
        const at = std.enums.fromInt(pane.Pane.PointerStep, step) orelse return 0;
        return entry.pane.pointerSelect(at, x, y, @intCast(std.math.clamp(clicks, 0, 3)), extend).bits();
    }

    pub fn paneSelectionBounds(self: *Core, block: []const u8) ?[4]i32 {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return null;
        return entry.pane.selectionBounds();
    }

    /// The images the pane's terminal holds, in the viewer's order, as the app reads it (#1274):
    /// `{"generation":n,"images":[{"id":…,"generation":…,"w":…,"h":…,"row":…}, …]}`. The generation
    /// is the Kitty storage's: it changes whenever the storage does. Null when there is no such
    /// pane. Caller frees.
    pub fn paneImageList(self: *Core, gpa: Allocator, block: []const u8) !?[]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return null;
        const list = try entry.pane.imageList(gpa);
        defer list.deinit(gpa);
        return try json.Stringify.valueAlloc(gpa, .{ .generation = list.generation, .images = list.entries }, .{});
    }

    /// The image a tap at (x, y) of a pane opens, as `{"id":…,"generation":…}`: the one the pane's
    /// last frame drew over that cell. Null when none did there or there is no such pane. Caller frees.
    pub fn paneImageAt(self: *Core, gpa: Allocator, block: []const u8, x: f32, y: f32) !?[]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return null;
        const image = entry.pane.imageAt(x, y) orelse return null;
        return try json.Stringify.valueAlloc(gpa, .{ .id = image.id, .generation = image.generation }, .{});
    }

    /// The pixels of one image of a pane for the viewer (`Images.rgba` of `Pane.imageRaw`): its width
    /// and height as two u32, then straight RGBA, at most `max_side` px on either side (0: any).
    /// Null when the storage holds no image of that id and generation, or no such pane. The pixels
    /// are copied under the lock and made after it: a large image takes a while, and the core goes
    /// on meanwhile. Caller frees.
    pub fn paneImagePixels(self: *Core, gpa: Allocator, block: []const u8, id: u32, generation: u64, max_side: u32) !?[]u8 {
        const raw = held: {
            self.lock.lock();
            defer self.lock.unlock();
            const entry = self.entries.get(block) orelse return null;
            break :held try entry.pane.imageRaw(gpa, .{ .id = id, .generation = generation });
        } orelse return null;
        defer gpa.free(raw.src);
        const pixels = try pane.Images.rgba(gpa, raw.src, raw.w, raw.h, raw.format, max_side);
        defer gpa.free(pixels.rgba);
        const out = try gpa.alloc(u8, 8 + pixels.rgba.len);
        @memcpy(out[0..4], &std.mem.toBytes(pixels.w));
        @memcpy(out[4..8], &std.mem.toBytes(pixels.h));
        @memcpy(out[8..], pixels.rgba);
        return out;
    }

    pub fn paneSelectedText(self: *Core, gpa: Allocator, block: []const u8) ![]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return error.UnknownBlock;
        return entry.pane.selectedText(gpa);
    }

    /// How many frames the pane's surfaces have taken (`Pane.swaps`); 0 for no such pane. The
    /// same number again is the same picture on the surface.
    pub fn paneSwaps(self: *Core, block: []const u8) u64 {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return 0;
        return entry.pane.swaps.load(.monotonic);
    }

    /// Which pane of `block` this is (`Entry.serial`): the number changes when the pane of the
    /// block is made anew, also while it has drawn no frame yet that a count of frames could
    /// go back by (#532). 0 for no such pane.
    pub fn paneGeneration(self: *Core, block: []const u8) u64 {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return 0;
        return entry.serial;
    }

    /// True when the active screen of this pane has a selection.
    pub fn paneHasSelection(self: *Core, block: []const u8) bool {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return false;
        return entry.pane.hasSelection();
    }

    /// End the selection without feeding any input to the terminal.
    pub fn paneClearSelection(self: *Core, block: []const u8) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (self.entries.get(block)) |entry| entry.pane.clearSelection();
    }

    /// The IME's uncommitted text stays local. Only the session and block IDs go into the
    /// two parallel queries. A fresh answer is needed even when the same word is edited.
    pub fn panePreedit(self: *Core, block: []const u8, text: []const u8) void {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return;
        if (!entry.pane.setPreedit(text)) return;
        if (text.len == 0) {
            entry.preedit_ask = null;
            return;
        }
        self.checkPreedit(entry);
    }

    fn checkPreedit(self: *Core, entry: *Entry) void {
        if (entry.preedit_ask) |*pending| {
            pending.again = true;
            return;
        }
        // A block of another creator has no input mode to ask: its composition stays unshown (#1220).
        if (!self.ready or self.resume_pending or entry.watched or !entry.shell or entry.unavailable) return;
        const session = self.selected orelse return;
        const mode = protocol.blockCall(self.gpa, session, entry.id) catch return;
        const mode_id = self.next_id;
        if (!self.sendRequest(protocol.methods.terminalInputMode, mode, .{ .input_mode = entry.serial })) return;
        const process = protocol.blockCall(self.gpa, session, entry.id) catch return;
        const process_id = self.next_id;
        if (!self.sendRequest(protocol.methods.terminalProcess, process, .{ .preedit_process = entry.serial })) return;
        entry.preedit_ask = .{ .mode_id = mode_id, .process_id = process_id };
    }

    fn finishPreeditCheck(self: *Core, entry: *Entry) void {
        const check = entry.preedit_ask.?;
        const mode = check.mode_allows orelse return;
        const program = check.program_allows orelse return;
        entry.preedit_ask = null;
        if (check.again) self.checkPreedit(entry) else entry.pane.setPreeditVisible(mode and program);
    }

    /// True when a paste into the pane of `block` would be framed as a bracketed paste
    /// (`pasteMode`). The app asks this to decide whether the user must confirm a paste;
    /// the `paste` command reads the mode again when it runs.
    pub fn paneBracketedPaste(self: *Core, block: []const u8) bool {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return false;
        return pasteMode(entry);
    }

    pub fn paneViewportText(self: *Core, gpa: Allocator, block: []const u8) ![]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return error.UnknownBlock;
        return entry.pane.viewportText(gpa);
    }

    /// True once the pane of `block` shows the terminal's snapshot.
    pub fn paneReady(self: *Core, block: []const u8) bool {
        self.lock.lock();
        defer self.lock.unlock();
        const entry = self.entries.get(block) orelse return false;
        return if (entry.stream) |s| s.isRestored() else false;
    }

    fn focusedBlock(view: ?model.View) ?[]const u8 {
        const v = view orelse return null;
        if (v.windows.len == 0) return null;
        const window = for (v.windows) |w| {
            if (std.mem.eql(u8, v.active_window orelse "", w.id)) break w;
        } else v.windows[0];
        return windowPane(window);
    }

    /// The pane of the tab that has its focus, else its first tiled one.
    fn windowPane(window: model.Window) ?[]const u8 {
        if (window.focused) |id| return id;
        var layout = window.layout orelse return null;
        while (layout.* == .split) layout = layout.split.first;
        return layout.block;
    }

    /// The focused pane of the active tab of `session`, for a selected and for a followed
    /// session, when the core knows it as a terminal.
    fn newTabPane(self: *Core, session: ?[]const u8) ?[]const u8 {
        const id = session orelse self.selected orelse return null;
        const view = if (self.viewOf(id)) |v| v.* else return null;
        const block = focusedBlock(view) orelse return null;
        // Only Rex's own terminal has a directory to inherit: a tab opened from a block of
        // another creator starts in the home directory, as from a pane the core does not know (#1220).
        const known = if (self.entries.get(block)) |entry| entry.shell else self.leads.contains(block) or
            self.beside.contains(block) or self.stashed.contains(block);
        return if (known) block else null;
    }

    /// The directory the tab of `block` shows, as an absolute path; null without one. The
    /// result lives in `buf`.
    fn newTabCwd(self: *Core, block: []const u8, buf: []u8) ?[]const u8 {
        const cwd = if (self.shownEntry(block)) |entry|
            entry.cwd
        else if (self.leads.get(block) orelse self.beside.get(block) orelse self.stashed.get(block)) |lead|
            lead.cwd
        else
            return null;
        return model.absolutePath(buf, cwd, self.home);
    }

    /// Every tab this core knows, across the sessions it shows or follows: what a tab action's
    /// `window_id` names (#804). The ids point into the views, which live while this core does,
    /// so the caller frees the list alone. An allocation that fails is the caller's to read
    /// (`performRequested`): none is known then, and the tab actions are refused.
    fn knownTabs(self: *Core) Allocator.Error![][]const u8 {
        var tabs: std.ArrayList([]const u8) = .empty;
        errdefer tabs.deinit(self.gpa);
        if (self.view) |*v| for (v.windows) |w| try tabs.append(self.gpa, w.id);
        var it = self.follows.iterator();
        while (it.next()) |kv| if (kv.value_ptr.*.view) |*v| for (v.windows) |w| try tabs.append(self.gpa, w.id);
        return try tabs.toOwnedSlice(self.gpa);
    }

    /// The tab of this remote the phone shows now: the selected session's active tab, else its
    /// first. Null while no view of it is held, as a parked core holds none (#804). It is the
    /// tab on screen only while the phone shows this remote; the app refuses the tab a request
    /// left unnamed for another, so a tab on a remote that is not shown is named by its id.
    fn shownTab(self: *const Core) ?[]const u8 {
        const selected = self.selected orelse return null;
        return self.floatingTab(selected, null);
    }

    /// The tab a new floating pane of `session` goes to (#664): the tab holding pane `block`,
    /// else the active tab; null without a view of the session.
    fn floatingTab(self: *const Core, session: []const u8, block: ?[]const u8) ?[]const u8 {
        const view = self.viewOf(session) orelse return null;
        if (block) |id| {
            for (view.windows) |w| {
                for (w.blocks) |b| if (std.mem.eql(u8, b.id, id)) return w.id;
                for (w.hidden) |h| if (std.mem.eql(u8, h.id, id)) return w.id;
            }
        }
        for (view.windows) |w| if (std.mem.eql(u8, view.active_window orelse "", w.id)) return w.id;
        return if (view.windows.len > 0) view.windows[0].id else null;
    }

    /// Make a tab of `session`, or a floating pane in tab `window` (null: the active tab) when
    /// `floating`, where the shell of `block` last reported it was, as the desktop app does:
    /// the pane is asked first, and `session.new_window` or `session.new_layer` follows with
    /// that directory, or with `cwd` when the answer names none. A new tab runs `start` when given (#672).
    /// Either is on `rex_host` (`shellHost`): the directory is one of that machine.
    fn askNewTab(self: *Core, session: []const u8, block: []const u8, rex_host: ?model.Id, cwd: ?[]const u8, tag: ?i64, floating: bool, window: ?[]const u8, start: ?protocol.TabStart) void {
        const gpa = self.gpa;
        // A block of another creator has no directory to ask (#1220): the tab, or the floating
        // pane, comes at once in the home directory, as for a pane the core does not know.
        if (self.knownNoShell(block) or self.knownUnavailable(block)) {
            if (!floating) return self.sendNewTab(session, rex_host, null, tag, start);
            const tab = window orelse self.floatingTab(session, block);
            return self.sendCreateFor(session, protocol.methods.newLayer, protocol.newLayer(gpa, session, rex_host, tab, float_move.floated, null, &self.createKey()), .command);
        }
        const question = newTabQuestion(gpa, session, block, rex_host, cwd, tag, floating, window, start) catch return;
        const payload = protocol.blockCall(gpa, session, block) catch return freePending(gpa, question);
        if (!self.sendRequest(protocol.methods.terminalPwd, payload, question)) freePending(gpa, question);
    }

    fn newTabQuestion(gpa: Allocator, session: []const u8, block: []const u8, rex_host: ?model.Id, cwd: ?[]const u8, tag: ?i64, floating: bool, window: ?[]const u8, start: ?protocol.TabStart) Allocator.Error!Pending {
        const owner = try gpa.dupe(u8, session);
        errdefer gpa.free(owner);
        const from = try gpa.dupe(u8, block);
        errdefer gpa.free(from);
        const machine = try gpa.dupe(u8, rex_host orelse "");
        errdefer gpa.free(machine);
        const shown = try gpa.dupe(u8, cwd orelse "");
        errdefer gpa.free(shown);
        const tab = try gpa.dupe(u8, window orelse "");
        errdefer gpa.free(tab);
        const runs: ?protocol.TabStart = if (start) |s| try s.dupe(gpa) else null;
        return .{ .new_tab_pwd = .{ .session = owner, .block = from, .rex_host = machine, .cwd = shown, .tag = tag, .floating = floating, .window = tab, .start = runs } };
    }

    /// The host of the server a shell made from the pane `block` of `session` runs on (`paneHost`):
    /// the pane's own, whose folder it starts in (#1343). Null is the server's own machine: also for
    /// a pane that is unavailable, as its host may be out of reach and a shell must still be had,
    /// and for one no held view tells of. A copy, as the view goes with the next one. Caller frees.
    fn shellHost(self: *Core, session: ?[]const u8, block: ?[]const u8) Allocator.Error!?[]u8 {
        const made_from = block orelse return null;
        if (self.knownUnavailable(made_from)) return null;
        const there = self.paneHost(session orelse self.selected orelse return null, made_from) catch return null;
        return if (there) |record| try self.gpa.dupe(u8, record) else null;
    }

    /// The pane in focus of the active tab of `session` (null: the selected one), whatever made it.
    fn focusedPaneOf(self: *const Core, session: ?[]const u8) ?[]const u8 {
        const view = self.viewOf(session orelse self.selected orelse return null) orelse return null;
        return focusedBlock(view.*);
    }

    /// `session.new_window` of the intent `newWindow`: a tab the person asked for, told to the app by the id its
    /// answer names for the number `tag` the intent was sent with (`Host.onCreated`, #634). A tab made for another
    /// purpose, as a pane moved out to one is (`startDockTab`), is asked as any command.
    fn sendNewTab(self: *Core, session: []const u8, rex_host: ?model.Id, cwd: ?[]const u8, tag: ?i64, start: ?protocol.TabStart) void {
        const asked: Pending = if (self.gpa.dupe(u8, session)) |copy| .{ .new_tab = .{ .session = copy, .tag = tag } } else |_| .command;
        self.sendCreateFor(session, protocol.methods.newWindow, protocol.newWindowWith(self.gpa, session, rex_host, cwd, start, &self.createKey()), asked);
    }

    /// Split `block` of `session` on `direction` where the shell of `block` last reported it
    /// was, as `askNewTab` does for a new tab: the pane is asked first, and `session.new_split`
    /// follows with that directory, or with `cwd` when the answer names none. The new shell is on
    /// `rex_host` (`shellHost`).
    fn askNewSplit(self: *Core, session: []const u8, block: []const u8, rex_host: ?model.Id, direction: protocol.SplitDirection, cwd: ?[]const u8) void {
        const gpa = self.gpa;
        const question = newSplitQuestion(gpa, session, block, rex_host, direction, cwd) catch return;
        const payload = protocol.blockCall(gpa, session, block) catch return freePending(gpa, question);
        if (!self.sendRequest(protocol.methods.terminalPwd, payload, question)) freePending(gpa, question);
    }

    fn newSplitQuestion(gpa: Allocator, session: []const u8, block: []const u8, rex_host: ?model.Id, direction: protocol.SplitDirection, cwd: ?[]const u8) Allocator.Error!Pending {
        const owner = try gpa.dupe(u8, session);
        errdefer gpa.free(owner);
        const anchor = try gpa.dupe(u8, block);
        errdefer gpa.free(anchor);
        const machine = try gpa.dupe(u8, rex_host orelse "");
        errdefer gpa.free(machine);
        return .{ .new_split_pwd = .{ .session = owner, .anchor = anchor, .rex_host = machine, .direction = direction, .cwd = try gpa.dupe(u8, cwd orelse "") } };
    }

    fn composerGeneration(self: *Core, session: []const u8, block: []const u8) u64 {
        if (self.quit or !self.ready or self.status != .connected or self.resume_pending or
            !self.isSelected(session)) return 0;
        // A block the server says takes no input now is no target to hold (#1220).
        const entry = self.shownEntry(block) orelse return 0;
        if (!entry.shell or entry.unavailable) return 0;
        const focused = focusedBlock(self.view) orelse return 0;
        return if (std.mem.eql(u8, focused, block)) self.composer_gen else 0;
    }

    pub fn composerTarget(self: *Core, session: []const u8, block: []const u8, require_paste: bool) u64 {
        self.lock.lock();
        defer self.lock.unlock();
        const generation = self.composerGeneration(session, block);
        if (require_paste and generation != 0) {
            const entry = self.entries.get(block).?;
            if (self.shellPathHeld(block)) return 0;
            if (self.composer != null or self.shell_upload != null or entry.write_inflight or entry.input.items.len != 0 or !pasteMode(entry)) return 0;
        }
        return generation;
    }

    fn invalidateComposerLocked(self: *Core) void {
        self.composer_gen += 1;
        if (self.composer != null or self.shell_upload != null) self.lock.signal();
    }

    pub fn invalidateComposer(self: *Core) void {
        self.lock.lock();
        defer self.lock.unlock();
        self.invalidateComposerLocked();
    }

    /// Only a live, restored terminal can vouch for a mode-dependent paste.
    fn pasteMode(entry: *Entry) bool {
        // A block of another creator reads a paste itself, never in paste marks: it counts as a
        // terminal without bracketed paste, whatever its picture says (#1220).
        if (!entry.shell) return false;
        const stream = entry.stream orelse return false;
        return stream.live_snapshot.load(.acquire) and entry.pane.bracketedPaste();
    }

    /// Ask the terminal of `block` to open `path` for download. Blocking: returns the answer as
    /// the app reads it, `{"status":"ok"|"not_modified"|"error",…}`. Caller frees.
    /// `generation` is `downloadGeneration` when the download started: a cancel since then ends it.
    pub fn downloadBegin(self: *Core, gpa: Allocator, block: []const u8, path: []const u8, if_none_match: ?[]const u8, generation: u64) ![]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        if (self.download_cancel.load(.acquire) != generation) return error.Canceled;
        // Files are a terminal of Rex's own to give (#1220).
        if (self.shellEntry(block) == null) return error.UnknownBlock;
        if (self.download != null) return error.Busy;
        const session = self.selected orelse return error.NotConnected;
        var random: [16]u8 = undefined;
        self.io.random(&random);
        var op: DownloadOp = .{ .id = self.next_id, .gpa = gpa };
        if (!self.sendRequest(protocol.methods.downloadBegin, try protocol.downloadBegin(self.gpa, session, block, random, path, if_none_match), .download))
            return error.NotConnected;
        self.download = &op;
        defer self.download = null;
        // An answer that comes after the wait gave up finds no request to match.
        defer _ = self.pending.remove(op.id);
        const epoch = self.epoch;
        const deadline = ds.nowMs(self.io) + ticket_wait_ms;
        while (op.answer == null) {
            if (self.download_cancel.load(.acquire) != generation) return error.Canceled;
            if (self.epoch != epoch or !self.ready) return error.NotConnected;
            const remaining = deadline - ds.nowMs(self.io);
            if (remaining <= 0) return error.Timeout;
            ds.timedWait(&self.lock, @intCast(remaining));
        }
        return op.answer.?;
    }

    /// Write the file of a `downloadBegin` ticket to the open file `fd` (the caller closes it).
    /// Blocking; returns the file's size. A `downloadCancel` since `generation` ends it with
    /// `error.Canceled`. `announced` is the `size` of the begin answer, when it had one: a file
    /// that turns out larger, or larger than `download.max_file_bytes`, ends with `error.TooLarge`.
    pub fn downloadFetch(self: *Core, ticket: []const u8, fd: c_int, announced: ?u64, generation: u64) !u64 {
        var target: FetchTarget = .{ .core = self, .generation = generation, .fd = fd };
        // The ticket goes to the address that issued it, kept with it, and nowhere else;
        // without that address no connection is opened.
        const server = (try self.ticketServer(ticket)) orelse return error.Canceled;
        defer self.gpa.free(server);
        return download.fetch(self.gpa, self.io, server, self.net, ticket, .{ .ctx = &target, .write = FetchTarget.write }, .{ .ctx = &target, .active = FetchTarget.active }, announced);
    }

    /// End the stream of a `downloadBegin` ticket whose file is not wanted. Blocking.
    pub fn downloadRelease(self: *Core, ticket: []const u8, generation: u64) !void {
        var target: FetchTarget = .{ .core = self, .generation = generation, .fd = -1 };
        // As `downloadFetch`: without the address that issued the ticket nothing is released.
        const server = (try self.ticketServer(ticket)) orelse return;
        defer self.gpa.free(server);
        return download.release(self.gpa, self.io, server, self.net, ticket, .{ .ctx = &target, .active = FetchTarget.active });
    }

    /// A copy of the address that issued `ticket` (the last `downloadBegin` answer that had
    /// one), looked up and copied under one lock: the ticket is sent there, and nowhere
    /// else. Null for another ticket, and for one whose address could not be kept.
    fn ticketServer(self: *Core, ticket: []const u8) Allocator.Error!?[]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        const kept = &self.download_ticket;
        if (kept.len != ticket.len or !std.mem.eql(u8, kept.text[0..kept.len], ticket)) return null;
        const issued = kept.address orelse return null;
        return try self.gpa.dupe(u8, issued);
    }

    /// What a download started now passes to `downloadBegin` and `downloadFetch`.
    pub fn downloadGeneration(self: *Core) u64 {
        return self.download_cancel.load(.acquire);
    }

    /// End the download that `downloadBegin` or `downloadFetch` runs now, if any.
    pub fn downloadCancel(self: *Core) void {
        self.lock.lock();
        defer self.lock.unlock();
        _ = self.download_cancel.fetchAdd(1, .acq_rel);
        self.lock.signal();
    }

    // ------------------------------------------------------------ port forwards (#226)

    /// Sends `method` with `payload` (owned) and waits for the answer in `a`, at most
    /// `wait_ms`. For threads other than the control thread; called with `lock` held, which
    /// it releases while it waits. Ends without an answer when the link or the core ends,
    /// or when `stop` is set.
    fn ask(self: *Core, a: *Ask, method: []const u8, payload: []u8, stop: ?*const bool, wait_ms: i64) !void {
        return self.askOnLink(a, method, payload, stop, wait_ms, null);
    }

    /// A shell upload's request: cancellation is the upload's own stop or the book slot
    /// it was given, while a null upload waits as cleanup does (no cancel observed).
    fn askUpload(self: *Core, a: *Ask, method: []const u8, payload: []u8, operation: ?*const ShellUploadOp, wait_ms: i64) !void {
        return self.askOnLinkWait(a, method, payload, null, operation, wait_ms, null);
    }

    /// A create can finish after its UI deadline. Keep only the session ID, not the waiter.
    fn askOnLink(self: *Core, a: *Ask, method: []const u8, payload: []u8, stop: ?*const bool, wait_ms: i64, late_close: ?[]u8) !void {
        return self.askOnLinkWait(a, method, payload, stop, null, wait_ms, late_close);
    }

    fn askOnLinkWait(self: *Core, a: *Ask, method: []const u8, payload: []u8, stop: ?*const bool, operation: ?*const ShellUploadOp, wait_ms: i64, late_close: ?[]u8) !void {
        var close_owned = late_close;
        defer if (close_owned) |session| self.gpa.free(session);
        a.deinit(self.gpa);
        a.take_ports = std.mem.eql(u8, method, protocol.methods.terminalPorts);
        a.id = self.next_id;
        if (!self.sendRequest(method, payload, .{ .ask = a })) return error.NotConnected;
        const epoch = self.epoch;
        // A notice that named no block between now and the end of the wait may have told of the
        // block this request is waiting for: one for the whole link, or for the request's own session.
        const unnamed = self.unnamedNow(if (close_owned) |session| session else null);
        defer {
            const session: ?[]const u8 = if (close_owned) |owned| owned else null;
            self.finishAsk(a.id, if (self.ready and self.epoch == epoch and !self.quit) &close_owned else null, !std.meta.eql(self.unnamedNow(session), unnamed));
        }
        const deadline = ds.nowMs(self.io) + wait_ms;
        while (!a.done) {
            if (self.quit) return error.Canceled;
            if (stop) |s| if (s.*) return error.Canceled;
            if (operation) |op| if (op.stopped()) return error.Canceled;
            if (self.epoch != epoch or !self.ready) return error.NotConnected;
            const remaining = deadline - ds.nowMs(self.io);
            if (remaining <= 0) return error.Timeout;
            // A book slot is written under the core lock and signals the wait; polling the
            // upload's cancel also ends promptly when only a bare pointer changes.
            const slice: i64 = if (operation != null) @min(remaining, shell_wait_slice_ms) else remaining;
            ds.timedWait(&self.lock, @intCast(slice));
        }
    }

    /// A block this phone asked for after its waiter left. It is closed only while the server
    /// still lists it as this client's, so the listing is asked for first, and never when a notice
    /// may already have told of another client taking it (`foreign`).
    fn askLateOwner(self: *Core, session: []const u8, block: []const u8, foreign: bool) void {
        const gpa = self.gpa;
        const kept_session = gpa.dupe(u8, session) catch return;
        const kept_block = gpa.dupe(u8, block) catch {
            gpa.free(kept_session);
            return;
        };
        const view = protocol.sessionView(gpa, session) catch {
            gpa.free(kept_session);
            gpa.free(kept_block);
            return;
        };
        const sent = self.sendRequest(protocol.methods.listBlocks, view, .{ .late_owned = .{ .session = kept_session, .block = kept_block, .foreign = foreign } });
        if (!sent) {
            gpa.free(kept_session);
            gpa.free(kept_block);
        }
    }

    /// Whether a notice is for the session `own` is in. One that names no session is for the whole
    /// link: what it may let go of is let go of. Nothing is given back on one, since another
    /// session may hold a block of the same id.
    fn noticeNames(notice: ?[]const u8, own: []const u8) bool {
        return notice == null or std.mem.eql(u8, notice.?, own);
    }

    /// What a create asked now is compared with at its end: the notices, since, that named no
    /// block, for the whole link and for the create's own session.
    const Unnamed = struct { link: usize, own: usize };

    fn unnamedNow(self: *Core, session: ?[]const u8) Unnamed {
        return .{ .link = self.unnamed_link, .own = if (session) |s| self.unnamed_sessions.get(s) orelse 0 else 0 };
    }

    /// A report was dropped that named no block, for the whole link or for one session. A count
    /// that cannot be kept for its session counts for the whole link, which says no less than it.
    fn unnamedNotice(self: *Core, session: ?[]const u8) void {
        const s = session orelse {
            self.unnamed_link += 1;
            return;
        };
        if (self.unnamed_sessions.getPtr(s)) |count| {
            count.* += 1;
            return;
        }
        const own = self.gpa.dupe(u8, s) catch {
            self.unnamed_link += 1;
            return;
        };
        self.unnamed_sessions.put(self.gpa, own, 1) catch {
            self.gpa.free(own);
            self.unnamed_link += 1;
        };
    }

    /// The server named another client as the owner of `block`, said one that cannot be read, or
    /// said a report that could have been was dropped: the upload of that session lets the block go.
    fn uploadLetsGo(self: *Core, session: ?[]const u8, block: []const u8) void {
        const op = self.shell_upload orelse return;
        if (noticeNames(session, op.session)) op.letGo(self.gpa, block);
    }

    /// The same word ends the late cleanup of that block: its listing, when it comes, closes nothing.
    fn lateCleanupLetsGo(self: *Core, session: ?[]const u8, block: []const u8) void {
        var it = self.pending.valueIterator();
        while (it.next()) |pending| switch (pending.*) {
            .late_owned => |*kept| if (noticeNames(session, kept.session) and std.mem.eql(u8, kept.block, block)) {
                kept.foreign = true;
            },
            else => {},
        };
    }

    /// The same for every late cleanup of that session, or of any session: a notice that named
    /// no block may have told of any of them, one whose create still waits for its answer too.
    fn lateCleanupLetsGoAll(self: *Core, session: ?[]const u8) void {
        var it = self.pending.valueIterator();
        while (it.next()) |pending| switch (pending.*) {
            .late_owned => |*kept| if (noticeNames(session, kept.session)) {
                kept.foreign = true;
            },
            .late_close_block => |*kept| if (noticeNames(session, kept.session)) {
                kept.foreign = true;
            },
            else => {},
        };
    }

    /// The same word ends a forward's claim to its block: the forward no longer holds it for sure.
    /// Its next stream takes the block back, and ending it asks the server who holds it first.
    fn forwardLetsGo(self: *Core, session: ?[]const u8, block: []const u8) void {
        self.forward_notices +%= 1;
        for (self.forwards.items) |fwd| {
            if (std.mem.eql(u8, fwd.block, block) and noticeNames(session, fwd.session)) {
                fwd.claimed = false;
                fwd.let_go +%= 1;
            }
        }
    }

    /// The same for every forward of that session, or of any session.
    fn forwardLetsGoAll(self: *Core, session: ?[]const u8) void {
        self.forward_notices +%= 1;
        for (self.forwards.items) |fwd| if (noticeNames(session, fwd.session)) {
            fwd.claimed = false;
            fwd.let_go +%= 1;
        };
    }

    /// The server named this client as the owner of a forward's block again, in the session the
    /// notice names. A notice of the whole link gives nothing back: another session may hold a
    /// block of the same id.
    fn forwardTakesBack(self: *Core, session: ?[]const u8, block: []const u8) void {
        for (self.forwards.items) |fwd| {
            if (session) |s| {
                if (std.mem.eql(u8, fwd.block, block) and std.mem.eql(u8, s, fwd.session)) fwd.claimed = true;
            }
        }
    }

    /// The server named another client as the owner of `block`, named no one, or said a report that
    /// could have been was dropped: from now on nothing this phone keeps closes or holds the block
    /// on its own word.
    fn blockLetsGo(self: *Core, session: ?[]const u8, block: []const u8) void {
        self.uploadLetsGo(session, block);
        self.lateCleanupLetsGo(session, block);
        self.forwardLetsGo(session, block);
    }

    /// Whether a listing still names `block` as this client's, or says nothing of its owner.
    /// One it does not list, or one another client holds, is not this phone's to close.
    fn listedAsOurs(payload: ?json.Value, block: []const u8, client_id: []const u8) bool {
        const value = payload orelse return false;
        for (model.items(model.get(value, "blocks") orelse return false)) |b| {
            const named = model.str(model.get(b, "block_id")) orelse continue;
            if (!std.mem.eql(u8, named, block)) continue;
            // An owner that cannot be read is no proof that the block is this client's.
            const field = model.get(b, "owner") orelse return true;
            if (field == .null) return true;
            const owner = model.str(field) orelse return false;
            return owner.len == 0 or std.mem.eql(u8, owner, client_id);
        }
        return false;
    }

    /// Ends a request's wait. One that outlives its waiter keeps its place until its answer comes,
    /// `foreign` once a notice that named no block came since it was asked: that notice may have
    /// told of the block the answer will name.
    fn finishAsk(self: *Core, id: u64, late_close: ?*?[]u8, foreign: bool) void {
        if (late_close) |owned| if (owned.*) |session| if (self.pending.getPtr(id)) |pending| {
            pending.* = .{ .late_close_block = .{ .session = session, .foreign = foreign } };
            owned.* = null;
            return;
        };
        _ = self.pending.remove(id);
    }

    /// Detached blocks belong to this link; a late answer closes only the block it names.
    /// Takes the request payload, as `ask` does.
    fn askBlock(self: *Core, a: *Ask, session: []const u8, payload: []u8, stop: ?*const bool, wait_ms: i64) !void {
        return self.askBlockOn(a, session, payload, stop, null, wait_ms);
    }

    fn askBlockUpload(self: *Core, a: *Ask, session: []const u8, payload: []u8, operation: *const ShellUploadOp, wait_ms: i64) !void {
        return self.askBlockOn(a, session, payload, null, operation, wait_ms);
    }

    fn askBlockOn(self: *Core, a: *Ask, session: []const u8, payload: []u8, stop: ?*const bool, operation: ?*const ShellUploadOp, wait_ms: i64) !void {
        const late = self.gpa.dupe(u8, session) catch |err| {
            self.gpa.free(payload);
            return err;
        };
        return self.askOnLinkWait(a, protocol.methods.newBlock, payload, stop, operation, wait_ms, late);
    }

    /// Capture a dialog's exact link and session before Android can open a picker.
    pub fn blockScope(self: *Core, session: []const u8, expected: u64) u64 {
        self.lock.lock();
        defer self.lock.unlock();
        if (!self.ready or self.quit or self.status != .connected or self.resume_pending or
            !self.isSelected(session) or !self.isAttached(session)) return 0;
        // Android delivers a document result before onResume. It may check the session
        // then, but it cannot reserve or run a worker while the screen is away.
        if (expected == 0) return self.services.scope;
        return if (self.url_gate.shown and expected == self.services.scope) self.services.begin() else 0;
    }

    pub fn stopBlock(self: *Core, token: u64) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (token == 0) self.services.cancel() else self.services.stop(token);
        self.lock.signal();
    }

    pub fn runBlock(self: *Core, token: u64, session: []const u8, request: []const u8, archive: []const u8, fd: c_int) ![]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        if (!self.isSelected(session) or !self.ready or !self.isAttached(session) or !self.url_gate.shown) {
            self.services.stop(token);
            return error.TargetChanged;
        }
        return self.services.execute(self, token, session, request, archive, fd);
    }

    pub fn blockStatus(self: *Core, token: u64) !?[]u8 {
        self.lock.lock();
        defer self.lock.unlock();
        return self.services.status(self.gpa, token);
    }

    pub fn blockStep(self: *Core, token: u64, generation: i64, step: []const u8) bool {
        self.lock.lock();
        defer self.lock.unlock();
        if (!self.services.step(token, generation, step)) return false;
        self.lock.signal();
        return true;
    }

    pub fn blockPcm(self: *Core, token: u64, data: []u8, capture: bool) i32 {
        self.lock.lock();
        defer self.lock.unlock();
        const n = self.services.pcm(token, data, capture);
        if (capture and n > 0) self.lock.signal();
        return n;
    }

    const BlockReply = struct { value: json.Value, address: ?[]const u8 };

    /// Called by Blocks with the lock held. Replies outlive the waiter's buffer,
    /// and a ticket travels with the address from the very same response.
    pub fn blockReply(self: *Core, a: Allocator, method: []const u8, payload: []u8, session: []const u8, stop: *const bool) !BlockReply {
        if (stop.* or !self.isSelected(session) or !self.ready) {
            self.gpa.free(payload);
            return error.Canceled;
        }
        var asked: Ask = .{};
        defer asked.deinit(self.gpa);
        if (std.mem.eql(u8, method, protocol.methods.newBlock)) {
            try self.askBlock(&asked, session, payload, stop, ticket_wait_ms);
        } else try self.ask(&asked, method, payload, stop, ticket_wait_ms);
        if (asked.code) |code| {
            if (std.mem.eql(u8, code, "revision_too_low") or std.mem.eql(u8, code, "method_not_found")) return error.Unsupported;
            // A split is refused for the pane it is made beside, or for want of room, before what it
            // is to show is looked at (#1331).
            if (std.mem.eql(u8, method, protocol.methods.newSplit)) {
                if (std.mem.eql(u8, code, "not_found")) return error.PaneGone;
                if (std.mem.eql(u8, code, "conflict")) return error.NoRoom;
            }
            if (std.mem.eql(u8, code, "conflict")) return error.Busy;
            return error.ServerRefused;
        }
        const value = try shellPayload(a, asked.payload);
        return .{ .value = value, .address = if (asked.address) |address| try a.dupe(u8, address) else null };
    }

    /// What the server lists for a session's blocks, asked whatever became of the run or of the
    /// selection: the check before a block this phone made is closed. No stop and no change of
    /// selection ends it. Only the link's end does, or the server's word.
    /// Called by Blocks with the lock held.
    pub fn blockListing(self: *Core, a: Allocator, session: []const u8) !BlockReply {
        const payload = try protocol.sessionView(self.gpa, session);
        if (!self.ready) {
            self.gpa.free(payload);
            return error.NotConnected;
        }
        var asked: Ask = .{};
        defer asked.deinit(self.gpa);
        try self.ask(&asked, protocol.methods.listBlocks, payload, null, ticket_wait_ms);
        if (asked.code) |code| {
            if (std.mem.eql(u8, code, "revision_too_low") or std.mem.eql(u8, code, "method_not_found")) return error.Unsupported;
            return error.ServerRefused;
        }
        return .{ .value = try shellPayload(a, asked.payload), .address = null };
    }

    pub fn endServiceBlock(self: *Core, session: []const u8, block: []const u8) void {
        if (!self.ready) return;
        var close: Ask = .{};
        defer close.deinit(self.gpa);
        self.ask(&close, protocol.methods.closeBlock, protocol.closeBlock(self.gpa, session, block) catch return, null, shell_tidy_wait_ms) catch {};
    }

    /// The other host of the server that the pane `block` of `session` runs on (`model.Block.host`),
    /// by the view held of that session; null for the server's own machine. Every block made for the
    /// pane names it in its create: it is for the files and the ports of that machine (#1330). A pane
    /// no held view names is `UnknownBlock`, and never taken for one of the server's own machine.
    /// The answer is the view's: a caller that lets the lock go keeps a copy.
    fn paneHost(self: *const Core, session: []const u8, block: []const u8) error{UnknownBlock}!?model.Id {
        const view = self.viewOf(session) orelse return error.UnknownBlock;
        return (model.findBlock(view, block) orelse return error.UnknownBlock).host;
    }

    /// A kept host record; null for "", the server's own machine.
    fn hostNamed(kept: []const u8) ?model.Id {
        return if (kept.len > 0) kept else null;
    }

    fn findForward(self: *const Core, rex_host: ?[]const u8, host: []const u8, port: u16) ?*Forward {
        for (self.forwards.items) |f| {
            if (f.callback != null) continue;
            // The same port of another machine is another one. A record is never empty.
            if (!std.mem.eql(u8, f.rex_host orelse "", rex_host orelse "")) continue;
            if (f.port == port and std.mem.eql(u8, f.host, host)) return f;
        }
        return null;
    }

    /// Blocking, on an app thread: makes `host`:`port` of the machine the terminal `block` runs
    /// on, which a link in it names, reachable on the phone, and answers where as JSON:
    /// `{"status":"ok","port":N}` (the phone's `127.0.0.1:N`), or `{"status":"error","code",
    /// "message"}`. A forward of the same host and port of the same machine is used again. The phone
    /// listens on the same port when it can, so the browser's origin is the one on the remote.
    pub fn forwardOpen(self: *Core, gpa: Allocator, block: []const u8, host: []const u8, port: u16) ![]u8 {
        return self.openForward(gpa, block, null, host, port, null, null);
    }

    /// `forwardOpen` for a link Rex was asked to open: `block` is the shown pane it goes through
    /// (`forwardPane`), and the port is one of `rex_host`, the machine the link was asked for on, as
    /// the hand-over names it (`UrlOpen.withHost`); "" for the server's own (#1330).
    pub fn forwardRequested(self: *Core, gpa: Allocator, block: []const u8, rex_host: []const u8, host: []const u8, port: u16) ![]u8 {
        return self.openForward(gpa, block, rex_host, host, port, null, null);
    }

    pub fn callbackForward(self: *Core, gpa: Allocator, call: []const u8, block: []const u8, hint: url_open.Callback) ![]u8 {
        return self.openForward(gpa, block, null, hint.host, hint.port, .{ .call = call, .hint = hint }, null);
    }

    /// Blocking, on an app thread: makes a forward the person chose to restore again (#1421), when
    /// the app that held it was stopped or its block is gone. No pane names the port: it is one of
    /// `rex_host`, the server's record of the machine, "" for the server's own. The phone listens on
    /// the port of `restore` and no other, as its programs know that one: one that is in use is refused
    /// as `port_taken`. Answers as `forwardOpen`, with the new forward's `id`; a forward of the
    /// same host and port that runs there already is answered without one, and one that runs on
    /// another port of the phone is in the way (`other_port`).
    pub fn forwardRestore(self: *Core, gpa: Allocator, restore: Restore, rex_host: []const u8, host: []const u8, port: u16) ![]u8 {
        var taken_back = false;
        const unswept = blk: {
            self.lock.lock();
            defer self.lock.unlock();
            const i = self.permitOf(restore.ticket) orelse return error.Canceled;
            self.restorable.items[i].taken_back = &taken_back;
            break :blk self.swept_link != self.links_ended;
        };
        defer self.forwardRestorable(restore.ticket, false);
        // The app's own sweep could not start, or was of a link that ended before the app heard of it.
        if (unswept) self.forwardSweep() catch {};
        var asked = restore;
        asked.taken_back = &taken_back;
        return self.openForward(gpa, "", rex_host, host, port, null, asked);
    }

    /// Allows the one `forwardRestore` that has `ticket`, on this link, or with `on` false no more
    /// (#1421). The app says so on its own thread: one being made then ends at once, relays nothing and
    /// gives its port back, so a person who gives a port up does not wait for the remote's answer. No
    /// other try is concerned.
    pub fn forwardRestorable(self: *Core, ticket: u64, on: bool) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (on) {
            // Without room for it the restore is refused, and the app tries again.
            self.restorable.append(self.gpa, .{ .ticket = ticket }) catch {};
        } else if (self.permitOf(ticket)) |i| {
            const permit = self.restorable.swapRemove(i);
            if (permit.taken_back) |said| {
                said.* = true;
                self.lock.signal();
            }
        }
    }

    fn permitOf(self: *const Core, ticket: u64) ?usize {
        for (self.restorable.items, 0..) |permit, i| if (permit.ticket == ticket) return i;
        return null;
    }

    /// Whether `restore` may go on: the app still allows it, and this link is to the server it is kept
    /// for. Another server can answer at the same address, and the person chose no port of it.
    /// Caller holds the lock.
    fn checkRestore(self: *const Core, restore: Restore) error{ Canceled, NotConnected }!void {
        if (self.permitOf(restore.ticket) == null) return error.Canceled;
        if (!self.ready or !std.mem.eql(u8, self.server_host_id, restore.server)) return error.NotConnected;
    }

    /// Waits until this link's server said which one it is, or that it does not say, so that a forward is made
    /// with its server's name and never gets one later (#1421). Caller holds the lock.
    fn awaitServer(self: *Core) !void {
        const link = self.links_ended;
        const deadline = ds.nowMs(self.io) + self.host_wait_ms;
        if (builtin.is_test) {
            self.server_waiters += 1;
            self.lock.signal();
        }
        defer if (builtin.is_test) {
            self.server_waiters -= 1;
        };
        while (true) {
            if (self.quit or self.retired or !self.ready or self.links_ended != link) return error.NotConnected;
            if (self.server_said) return;
            const left = deadline - ds.nowMs(self.io);
            if (left <= 0) return self.forgoServerName();
            ds.timedWait(&self.lock, @intCast(left));
        }
    }

    /// This link's server did not answer which one it is: on this link it is one that does not say, so that ports
    /// can be forwarded all the same (#1421). The question is given up with it. An answer that came later would
    /// name the server while a forward of it has no name, and a stop of that one would forget no choice.
    fn forgoServerName(self: *Core) void {
        var it = self.pending.iterator();
        while (it.next()) |kv| if (kv.value_ptr.* == .server_status) {
            self.pending.removeByPtr(kv.key_ptr);
            break;
        };
        self.server_said = true;
        self.lock.signal();
    }

    /// What the forward `f`, which runs already, answers to one who asks for it again.
    fn runningAnswer(gpa: Allocator, f: *const Forward, restore: ?Restore) ![]u8 {
        if (restore) |r| if (r.local_port != f.local_port) return forwardRefusal(gpa, "other_port", other_port_message);
        return forwardAnswer(gpa, f.local_port);
    }

    pub fn callbackReady(self: *Core, call: []const u8) bool {
        self.lock.lock();
        defer self.lock.unlock();
        return self.callbackAllowed(call);
    }

    fn callbackAllowed(self: *Core, call: []const u8) bool {
        const target = self.callback_consent orelse return false;
        return self.ready and self.remote_control and self.url_gate.open() and self.url_kind == .callback and
            ds.nowMs(self.io) < self.callback_deadline and
            std.mem.eql(u8, self.url_call orelse return false, call) and
            target.generation == self.composerGeneration(self.selected orelse return false, target.pane);
    }

    /// `asked_on` is the machine a request names (`forwardRequested`); null for the pane's own.
    /// `restore` is a forward made again (`forwardRestore`), which names no pane in `block`; null for a
    /// forward of a pane.
    fn openForward(self: *Core, gpa: Allocator, block: []const u8, asked_on: ?[]const u8, host: []const u8, port: u16, callback: ?CallbackOpen, restore: ?Restore) ![]u8 {
        var watch: ?CallbackWatch = null;
        defer if (watch) |w| w.deinit(self.gpa);
        // The other host that dials, if any (#1330): a copy, as the view goes with the next one. The
        // forward takes it at the end.
        var rex_host: ?[]u8 = null;
        defer if (rex_host) |record| self.gpa.free(record);
        var remote_host = host;
        var callback_epoch: u64 = 0;
        var opening_link: u64 = undefined;
        var ports: Ask = .{};
        defer ports.deinit(self.gpa);
        const session = while (true) {
            self.lock.lock();
            errdefer self.lock.unlock();
            // Only a terminal of Rex's own names its ports (#1220).
            if (restore == null and self.shellEntry(block) == null) return error.UnknownBlock;
            if (!self.ready or self.retired) return error.NotConnected;
            if (restore) |r| try self.checkRestore(r);
            const machine = asked_on orelse try self.paneHost(self.selected orelse return error.NotConnected, block) orelse "";
            if (rex_host == null and machine.len != 0) rex_host = try self.gpa.dupe(u8, machine);
            const there = if (callback == null) self.findForward(rex_host, host, port) else null;
            if (there) |f| {
                // One of another server, which answered at this address before, is not what is restored.
                const other = if (restore) |r| f.server.len != 0 and !std.mem.eql(u8, f.server, r.server) else false;
                if (!f.gone and !other) {
                    const result = try runningAnswer(gpa, f, restore);
                    self.lock.unlock();
                    return result;
                }
            }
            // Only a new one waits: one that runs was answered as it is.
            if (callback == null and restore == null and !self.server_said) {
                try self.awaitServer();
                // The view, and with it the pane's machine, can be another one by now.
                if (rex_host) |record| self.gpa.free(record);
                rex_host = null;
                self.lock.unlock();
                continue;
            }
            if (there) |f| {
                // Its block is not there: it gives its port back first.
                self.removeForward(f);
                self.release();
                self.endForward(f);
                continue;
            }
            // A parked core shows no session, and the tunnel of a restored forward needs only one to be in.
            const shown = self.selected orelse if (restore != null and self.sessions.items.len > 0) self.sessions.items[0].id else return error.NotConnected;
            const selected = try self.gpa.dupe(u8, shown);
            errdefer self.gpa.free(selected);
            if (callback) |c| {
                if (!self.callbackAllowed(c.call) or !self.callback_consent.?.matches(block, c.hint)) return error.Canceled;
                if (self.callback_consent.?.watch == null) return error.Canceled;
                callback_epoch = self.epoch;
                try self.ask(&ports, protocol.methods.terminalPorts, try protocol.blockCall(self.gpa, selected, block), null, 3000);
                if (!self.callbackAllowed(c.call) or self.epoch != callback_epoch or !self.isSelected(selected) or self.shellEntry(block) == null) return error.Canceled;
                const expected = self.callback_consent.?.watch orelse return error.Canceled;
                const matched = url_open.callbackListener(ports.ports_payload orelse .null, c.hint) orelse return error.ListenerUnavailable;
                if (!sameCallback(expected, matched)) return error.ListenerUnavailable;
                watch = expected;
                self.callback_consent.?.watch = null;
                remote_host = matched.target;
            }
            opening_link = self.links_ended;
            self.lock.unlock();
            break selected;
        };
        var session_owned = true;
        defer if (session_owned) self.gpa.free(session);
        var listener = (if (callback != null) self.listenCallback(host, port) else if (restore) |r| listenOn(r.local_port) else listenLoopback(port)) catch |err| {
            log.warn("could not listen for a forward: {s}", .{@errorName(err)});
            if (callback != null) return error.CallbackPortUnavailable;
            if (restore != null and err == error.AddressInUse) return forwardRefusal(gpa, "port_taken", port_taken_message);
            return forwardRefusal(gpa, "listen_failed", "Velo could not listen on a port of this phone.");
        };
        var listener_owned = true;
        defer if (listener_owned) listener.deinit(self.io);
        const local_port = listener.socket.address.getPort();
        // localhost can resolve to either family. Reserve both or open neither.
        var other = if (callback != null and std.mem.eql(u8, host, "localhost"))
            self.listenCallback("::1", port) catch return error.CallbackPortUnavailable
        else
            null;
        defer if (other) |*s| s.deinit(self.io);

        self.lock.lock();
        defer self.release();
        // The link can be another one since the lock was last held: its server did not say which one it is yet.
        if (restore) |r| try self.checkRestore(r);
        if (self.retired or self.links_ended != opening_link) return error.NotConnected;
        const opening_epoch = self.epoch;
        if (callback) |c| {
            if (!self.callbackAllowed(c.call) or self.epoch != callback_epoch or self.callback_setup != .idle) return error.Canceled;
            self.callback_setup = .creating;
        } else self.ordinary_forward_creates += 1;
        defer {
            if (callback != null) self.callback_setup = .idle else self.ordinary_forward_creates -= 1;
            self.lock.signal();
        }
        var made: Ask = .{};
        defer made.deinit(self.gpa);
        const tunnel_request = try protocol.newTunnel(self.gpa, session, rex_host, remote_host, port, local_port, &self.createKey());
        const notices = self.forward_notices;
        const stop: ?*const bool = if (restore) |r| r.taken_back else null;
        self.askBlock(&made, session, tunnel_request, stop, if (callback != null) 3000 else self.host_wait_ms) catch |err| {
            if (restore != null) if (self.pending.getPtr(made.id)) |late| if (late.* == .late_close_block) {
                late.late_close_block.notices = notices;
            };
            // The server answers for a host that went silent only after about a minute: Velo says before that
            // which machine it was. A tunnel made late is closed when its answer comes.
            if (err == error.Timeout and rex_host != null) return forwardRefusal(gpa, "OtherHost", other_host_message);
            return err;
        };
        var arena: std.heap.ArenaAllocator = .init(self.gpa);
        defer arena.deinit();
        const tunnel_block = made.string(arena.allocator(), "block_id") orelse {
            const code = made.code orelse "internal";
            // The server made the pane there, so it is not too old, and what it says of the other host
            // holds that host's address (measured on 1.1.0-preview.3): the person reads Velo's own words.
            if (rex_host != null) return forwardRefusal(gpa, "OtherHost", other_host_message);
            // A server before API revision 14 has no tunnel blocks.
            if (std.mem.eql(u8, code, "not_found")) return forwardRefusal(gpa, "too_old", too_old_message);
            return forwardRefusal(gpa, code, made.message orelse "The remote did not make the forward.");
        };
        // Once the server named the block, every failed exit closes it on this link. A restored one that
        // another client may have taken meanwhile is left to the next sweep, which asks whose it is.
        var discard_tunnel = true;
        defer if (discard_tunnel and self.epoch == opening_epoch and self.links_ended == opening_link and
            (restore == null or self.forward_notices == notices))
        {
            if (protocol.closeBlock(self.gpa, session, tunnel_block)) |payload| {
                _ = self.sendRequest(protocol.methods.closeBlock, payload, .close);
            } else |_| {}
        };
        if (!self.ready or self.epoch != opening_epoch or self.links_ended != opening_link) return error.NotConnected;
        if (restore) |r| try self.checkRestore(r);
        if (callback) |c| {
            if (!self.callbackAllowed(c.call) or self.epoch != callback_epoch) return error.Canceled;
            self.callback_setup = .{ .checking = tunnel_block };
            self.lock.signal();
            const expected = watch.?;
            const hint: url_open.Callback = .{ .port = port, .host = remote_host, .address = expected.bind, .pid = expected.pid };
            // `remote_host` can point into `ports`, the original scan's arena.
            var checked: Ask = .{};
            defer checked.deinit(self.gpa);
            try self.ask(&checked, protocol.methods.terminalPorts, try protocol.blockCall(self.gpa, session, block), null, 2000);
            if (!self.callbackAllowed(c.call) or self.epoch != callback_epoch) return error.Canceled;
            if (!sameCallback(expected, url_open.callbackListener(checked.ports_payload orelse .null, hint))) return error.ListenerUnavailable;
        }
        // Another tap made the same forward meanwhile: that one stays.
        if (callback == null) if (self.findForward(rex_host, host, port)) |f| if (!f.gone) {
            return runningAnswer(gpa, f, restore);
        };
        const number = forwards_made.fetchAdd(1, .monotonic) + 1;
        var id_buf: [28]u8 = undefined;
        const answer = if (callback != null or restore != null) try namedAnswer(gpa, local_port, forwardId(number, &id_buf)) else try forwardAnswer(gpa, local_port);
        errdefer gpa.free(answer);

        const fwd = try self.gpa.create(Forward);
        fwd.* = .{
            .number = number,
            .session = session,
            .block = self.gpa.dupe(u8, tunnel_block) catch |err| {
                self.gpa.destroy(fwd);
                return err;
            },
            .host = self.gpa.dupe(u8, remote_host) catch |err| {
                self.gpa.free(fwd.block);
                self.gpa.destroy(fwd);
                return err;
            },
            .server = self.gpa.dupe(u8, self.server_host_id) catch |err| {
                self.gpa.free(fwd.host);
                self.gpa.free(fwd.block);
                self.gpa.destroy(fwd);
                return err;
            },
            .ticket = if (restore) |r| r.ticket else null,
            .rex_host = rex_host,
            .port = port,
            .local_port = local_port,
            .listener = listener,
            .other_listener = other,
            .callback = watch,
            .callback_until = if (callback != null) self.callback_deadline else 0,
            // The block is this client's by its making, unless a notice that came meanwhile says
            // another client holds it: that notice could not be read by a forward not made yet.
            .let_go = self.forward_notices - notices,
            .claimed = self.forward_notices == notices,
        };
        // Field ownership moves only after the accept tasks are in place. They lock the core
        // before using the block, so a losing setup can take them away before releasing it.
        errdefer {
            self.gpa.free(fwd.block);
            self.gpa.free(fwd.host);
            self.gpa.free(fwd.server);
            self.gpa.destroy(fwd);
        }
        try self.forwards.ensureUnusedCapacity(self.gpa, 1);
        // Start the secondary listener first. The first task must be canceled outside the
        // mutex if the second cannot start.
        if (other) |s| try fwd.tasks.concurrent(self.io, acceptForwarded, .{ self, fwd, s });
        fwd.tasks.concurrent(self.io, acceptForwarded, .{ self, fwd, listener }) catch |err| {
            fwd.closing = true;
            self.lock.unlock();
            fwd.tasks.cancel(self.io);
            self.lock.lock();
            return err;
        };
        self.forwards.appendAssumeCapacity(fwd);
        session_owned = false;
        rex_host = null;
        listener_owned = false;
        other = null;
        watch = null;
        discard_tunnel = false;
        self.dirty = true;
        return answer;
    }

    fn listenCallback(self: *Core, host: []const u8, port: u16) !std.Io.net.Server {
        const address: std.Io.net.IpAddress = if (std.mem.eql(u8, host, "::1"))
            .{ .ip6 = .loopback(port) }
        else if (std.mem.eql(u8, host, "localhost"))
            .{ .ip4 = .loopback(port) }
        else blk: {
            const ip = try std.Io.net.Ip4Address.parse(host, port);
            if (ip.bytes[0] != 127) return error.NotLoopback;
            break :blk .{ .ip4 = ip };
        };
        // No port substitution and no SO_REUSEPORT: the callback cannot be shared.
        return address.listen(self.io, .{});
    }

    /// Recheck just this callback. If its owner stopped listening, finish any current
    /// browser response but don't start relaying to a different process on that port.
    pub fn callbackForwardLive(self: *Core, id: []const u8) bool {
        self.lock.lock();
        defer self.release();
        const fwd = self.forwardOf(id) orelse return false;
        const watch = fwd.callback orelse return false;
        if (!self.ready or !self.remote_control or fwd.closing or ds.nowMs(self.io) >= fwd.callback_until) return false;
        switch (fwd.callback_phase) {
            .prepared => return !fwd.gone and self.callbackAllowed(watch.call),
            .replying => return !fwd.gone,
            .active => {},
        }
        if (fwd.gone) return fwd.connections != 0;
        if (!self.shellBlockUsable(fwd.session, watch.pane)) return false;
        const request = protocol.blockCall(self.gpa, fwd.session, watch.pane) catch return false;
        const epoch = self.epoch;
        var looked: Ask = .{};
        defer looked.deinit(self.gpa);
        self.ask(&looked, protocol.methods.terminalPorts, request, null, 2000) catch return false;
        const current = self.forwardOf(id) orelse return false;
        if (self.epoch != epoch or !self.remote_control or current.closing) return false;
        const check = current.callback orelse return false;
        const hint: url_open.Callback = .{ .port = current.port, .host = current.host, .address = check.bind, .pid = check.pid };
        const matched = url_open.callbackListener(looked.ports_payload orelse .null, hint);
        if (!sameCallback(check, matched)) current.gone = true;
        return !current.gone or current.connections != 0;
    }

    fn sameCallback(watch: CallbackWatch, matched: ?url_open.CallbackListener) bool {
        return if (matched) |port| port.pid == watch.pid and
            std.mem.eql(u8, port.bind, watch.bind) and std.mem.eql(u8, port.since, watch.since) else false;
    }

    /// Blocking, on an app thread: asks the terminal `block`, a pane of the selected session, for
    /// the ports its programs listen to (`com.superlogical.terminal.ports`, #633) and answers as
    /// JSON: `{"status":"ok"|"partial"|"unsupported","ports":[{port,address,target,process}],
    /// "total":N,"read":R}`, as `protocol.portsAnswer` reads the reply, or `{"status":"error",
    /// "code","message","read":R}` when the server refused (a pane it no longer knows:
    /// `not_found`) or nothing answered. From this ask on the pane is followed (#799,
    /// [PortsWatch]): each of its `ports_changed` has the core read the list again and tell it
    /// to the host, while the app follows it. The lock is held for the question alone: the
    /// reply is read and written without it, so the control thread goes on while a long one is
    /// parsed.
    pub fn panePorts(self: *Core, gpa: Allocator, block: []const u8) ![]u8 {
        var asked: Ask = .{};
        defer asked.deinit(self.gpa);
        var read: u64 = 0;
        {
            self.lock.lock();
            defer self.release();
            if (self.shellEntry(block) == null) return error.UnknownBlock;
            if (!self.ready) return error.NotConnected;
            const session = try self.gpa.dupe(u8, self.selected orelse return error.NotConnected);
            defer self.gpa.free(session);
            const payload = try protocol.blockCall(self.gpa, session, block);
            self.ports_watch.follow(self.gpa, block);
            self.ports_watch.reads += 1;
            read = self.ports_watch.reads;
            try self.ask(&asked, protocol.methods.terminalPorts, payload, null, ticket_wait_ms);
        }
        // The reply is this thread's alone: its request left `pending` inside `ask`.
        if (asked.code) |code| return json.Stringify.valueAlloc(gpa, PortsRefusal{ .code = code, .message = asked.message orelse "", .read = read }, .{});
        const reply = asked.ports_payload orelse
            return json.Stringify.valueAlloc(gpa, PortsRefusal{ .code = "invalid", .message = "Velo could not read the remote's answer.", .read = read }, .{});
        const list = protocol.portsAnswer(asked.reply_arena.?.allocator(), reply);
        return json.Stringify.valueAlloc(gpa, PortsList{ .status = list.status, .ports = list.ports, .total = list.total, .read = read }, .{});
    }

    /// Blocking, on an app thread: what a person can do now with `block`, a pane of the selected
    /// session of another creator than Rex's terminal (#1388). Answers as JSON
    /// `{"status":"ok","actions":[{title,method,args?,press?,checked,disabledReason?}]}`, as
    /// `block_actions.read` makes them, with no actions for a block that lists none, or
    /// `{"status":"error","code","message"}` when the server refused. The lock is held for the
    /// questions alone.
    pub fn blockActions(self: *Core, gpa: Allocator, block: []const u8) ![]u8 {
        var arena_state: std.heap.ArenaAllocator = .init(self.gpa);
        defer arena_state.deinit();
        const arena = arena_state.allocator();
        var described: Ask = .{};
        defer described.deinit(self.gpa);
        try self.askOtherCreator(&described, block, protocol.methods.describeBlock);
        if (described.code) |code| return blockActionsRefused(gpa, code, described.message);
        const about = try json.parseFromSliceLeaky(json.Value, arena, described.payload orelse return error.BadAnswer, .{});
        var actions: []const block_actions.Action = &.{};
        if (try block_actions.listMethod(arena, about)) |method| {
            var listing: Ask = .{};
            defer listing.deinit(self.gpa);
            try self.askOtherCreator(&listing, block, method);
            if (listing.code) |code| return blockActionsRefused(gpa, code, listing.message);
            actions = try block_actions.read(arena, about, try json.parseFromSliceLeaky(json.Value, arena, listing.payload orelse return error.BadAnswer, .{ .allocate = .alloc_always }));
        }
        return json.Stringify.valueAlloc(gpa, .{ .status = "ok", .actions = actions }, .{ .emit_null_optional_fields = false });
    }

    fn blockActionsRefused(gpa: Allocator, code: []const u8, message: ?[]const u8) ![]u8 {
        return json.Stringify.valueAlloc(gpa, .{ .status = "error", .code = code, .message = message orelse "" }, .{});
    }

    /// Asks `method` of `block`, a pane that takes `block.event` input now, and waits for the
    /// answer in `a`. Takes the lock.
    fn askOtherCreator(self: *Core, a: *Ask, block: []const u8, method: []const u8) !void {
        self.lock.lock();
        defer self.release();
        const entry = self.shownEntry(block) orelse return error.UnknownBlock;
        if (entry.shell) return error.UnknownBlock;
        if (entry.unavailable) return error.Unavailable;
        const session = self.blockInputSession(entry) orelse return error.NotConnected;
        try self.ask(a, method, try protocol.blockCall(self.gpa, session, entry.id), null, ticket_wait_ms);
    }

    // ------------------------------------------------- the menu of a file browser's row (#1394)
    //
    // A pane of Rex's file browser (`model.Block.browser`) has a menu for the row a finger rests
    // on or a secondary click lands on. The core asks the block what can be done with the cell
    // (`row_menu.menu_method`) and keeps the answer as its one menu (`RowMenuSlot`); the person's
    // choice goes as one `client.action` (`row_menu.action`). Asking runs nothing. A menu stands
    // only while its pane is the one asked of: the same entry under the same id, in its session
    // and the active window, shown and owned, with the same cell of the same grid under the
    // point. One that does not stand is stale, and stale is neither shown nor run.

    /// A gesture at the surface point (x, y) of `block`, a pane of Rex's file browser, may be for
    /// a row's menu (#1394): `rowMenu` asks with the ticket this gives, once. A newer gesture
    /// replaces the menu asked before. 0, with nothing to ask, when the pane can have no menu
    /// now (`rowMenuEligible`) or the point is not a cell of its live grid: the gesture keeps its
    /// ordinary behavior. Sends nothing.
    pub fn rowMenuAt(self: *Core, block: []const u8, x: f32, y: f32) u64 {
        self.lock.lock();
        defer self.release();
        const entry = self.shownEntry(block) orelse return 0;
        const window = self.rowMenuWindow(entry) orelse return 0;
        if (!self.rowMenuEligible(entry)) return 0;
        const cell = entry.pane.liveCell(x, y) orelse return 0;
        const session = self.blockInputSession(entry) orelse return 0;
        // The newer gesture ends the menu before it, whatever became of it.
        self.rowMenuDrop();
        const slot = self.rowMenuCapture(entry, session, window, x, y, cell) catch return 0;
        self.row_menu_ticket = if (self.row_menu_ticket == std.math.maxInt(u64)) 1 else self.row_menu_ticket + 1;
        slot.ticket = self.row_menu_ticket;
        self.row_menu = slot;
        return slot.ticket;
    }

    /// The menu `rowMenuAt` asks with: an empty slot holding its own copies of the session, block
    /// and window ids, so it stands on its own once the lock goes. Whatever failed is freed.
    fn rowMenuCapture(self: *Core, entry: *const Entry, session: []const u8, window: []const u8, x: f32, y: f32, cell: pane.Pane.LiveCell) !*RowMenuSlot {
        const gpa = self.gpa;
        const kept_session = try gpa.dupe(u8, session);
        errdefer gpa.free(kept_session);
        const kept_block = try gpa.dupe(u8, entry.id);
        errdefer gpa.free(kept_block);
        const kept_window = try gpa.dupe(u8, window);
        errdefer gpa.free(kept_window);
        const slot = try gpa.create(RowMenuSlot);
        slot.* = .{
            .ticket = 0,
            .link_epoch = self.epoch,
            .serial = entry.serial,
            .session = kept_session,
            .block = kept_block,
            .window = kept_window,
            .x = x,
            .y = y,
            .cell = cell,
            .state = .captured,
            .arena = .init(gpa),
        };
        return slot;
    }

    /// Blocking, on an app thread: the menu of the row the gesture of `ticket` met, as
    /// `{"status":"ok","path":…,"rows":[{title,separator,disabledReason,copyPath}]}` (`RowMenuAnswer`,
    /// the rows as `row_menu.read` makes them). `{"status":"none"}` when the block has no menu for
    /// the cell, refuses (a server without the method too) or does not answer in time, and
    /// `{"status":"stale"}` when the ask no longer stands: the menu was replaced or closed, or
    /// the pane is not the one asked of (`rowMenuCurrent`). The menu and the pane are looked up
    /// again after the wait, which lets the lock go. Asked once per ticket; the lock stays held
    /// outside the wait, including for the lookups and while reading the answer into the menu's
    /// arena. Caller frees.
    pub fn rowMenu(self: *Core, gpa: Allocator, ticket: u64) ![]u8 {
        var asked: Ask = .{};
        defer asked.deinit(self.gpa);
        self.lock.lock();
        defer self.release();
        const slot = self.rowMenuSlot(ticket) orelse return rowMenuJson(gpa, .{});
        if (slot.state != .captured or !self.rowMenuStands(slot)) return rowMenuJson(gpa, .{});
        const payload = row_menu.request(self.gpa, slot.session, slot.block, slot.cell.x, slot.cell.y) catch |err| return err;
        slot.state = .asking;
        self.ask(&asked, row_menu.menu_method, payload, null, row_menu_wait_ms) catch {};
        // The wait released the lock: the menu may have been replaced, closed or dropped, and
        // the pane gone or changed. Nothing of either was kept; both are looked up again.
        const now = self.rowMenuSlot(ticket) orelse return rowMenuJson(gpa, .{});
        if (!self.rowMenuStands(now)) return rowMenuJson(gpa, .{});
        var answer: RowMenuAnswer = .{ .status = "none" };
        if (asked.code == null) if (asked.payload) |text| {
            // The rows are read into the menu's own arena, the answer's words with them: `read`
            // copies what it keeps there.
            if (row_menu.read(now.arena.allocator(), text) catch null) |menu| {
                now.menu = menu;
                now.state = .shown;
                answer = .{ .status = "ok", .path = menu.path, .rows = menu.rows };
            }
        };
        if (now.state == .asking) now.state = .none;
        return rowMenuJson(gpa, answer);
    }

    /// Runs row `item` of the menu of `ticket`, counted as the app shows the rows, separators
    /// included: the one `client.action` of the block for it (`row_menu.action`), and the menu
    /// ends with it, so one choice is one dispatch. False, the menu kept, for a separator, a row
    /// that cannot run now or one the menu does not have; false for a menu that is not shown or
    /// no longer stands (`rowMenuCurrent`): a stale click does nothing. Nothing is keyed,
    /// clicked or resized.
    pub fn rowMenuRun(self: *Core, ticket: u64, item: u32) bool {
        self.lock.lock();
        defer self.release();
        const slot = self.rowMenuSlot(ticket) orelse return false;
        if (slot.state != .shown or !self.rowMenuStands(slot)) return false;
        const menu = slot.menu orelse return false;
        const payload = (row_menu.action(self.gpa, menu, item, slot.session, slot.block) catch return false) orelse return false;
        // Used up before anything goes, whatever becomes of the send.
        const serial = slot.serial;
        self.rowMenuDrop();
        return self.sendRequest(client_action_method, payload, .{ .block_input = serial });
    }

    /// Ends the menu of `ticket`: the app dismissed it, or the gesture took its ordinary behavior
    /// after `none`. Another ticket's stays. Nothing is sent.
    pub fn rowMenuClose(self: *Core, ticket: u64) void {
        self.lock.lock();
        defer self.release();
        if (self.rowMenuSlot(ticket) != null) self.rowMenuDrop();
    }

    /// Whether the menu of `ticket` is the one held and still stands (`rowMenuStands`), shown or
    /// answered `none`: the app shows and runs what is for it only while this is so.
    pub fn rowMenuCurrent(self: *Core, ticket: u64) bool {
        self.lock.lock();
        defer self.release();
        const slot = self.rowMenuSlot(ticket) orelse return false;
        return self.rowMenuStands(slot);
    }

    /// The window of the held view that draws `entry`'s block as Rex's file browser, the one
    /// block whose rows have a menu (#1394), when that window is the active one: the window the
    /// view names, else its first, as the app draws it. Its id, the view's words. Null for any
    /// other block, a hidden one, one of another window, or a view naming an active window it
    /// does not list.
    fn rowMenuWindow(self: *const Core, entry: *const Entry) ?[]const u8 {
        const v = self.view orelse return null;
        if (v.windows.len == 0) return null;
        const w = if (v.active_window) |active| blk: {
            const named = for (v.windows) |win| {
                if (std.mem.eql(u8, active, win.id)) break win;
            } else return null;
            break :blk named;
        } else v.windows[0];
        for (w.blocks) |b| if (std.mem.eql(u8, b.id, entry.id)) return if (b.browser) w.id else null;
        return null;
    }

    /// Whether `entry`'s pane can be asked for a row menu now: as a click on a block of another
    /// creator takes it (`paneClick`) — available, owned and not being taken, a live picture of
    /// the screen, input allowed now (`blockInputSession`) — on a surface of its own that is no
    /// preview. Its active window is the caller's (`rowMenuWindow`).
    fn rowMenuEligible(self: *const Core, entry: *const Entry) bool {
        if (entry.unavailable or !entry.size.shown) return false;
        if (!entry.size.owned or entry.size.take_inflight) return false;
        const stream = entry.stream orelse return false;
        if (!stream.live_snapshot.load(.acquire)) return false;
        return self.blockInputSession(entry) != null;
    }

    /// Whether `slot`'s menu still stands, whatever its state: asked on this link, of the pane
    /// that is still the shown entry of its block (the same one, under the same id), in its
    /// session and its active window, eligible now, with the cell of its point the one the
    /// gesture met. A pane resized, moved, scrolled back, replaced, closed or shown in another
    /// tab fails. Caller holds the lock.
    fn rowMenuStands(self: *Core, slot: *const RowMenuSlot) bool {
        if (self.quit or slot.link_epoch != self.epoch) return false;
        const entry = self.shownEntry(slot.block) orelse return false;
        if (entry.serial != slot.serial) return false;
        if (!std.mem.eql(u8, entry.session, slot.session)) return false;
        const window = self.rowMenuWindow(entry) orelse return false;
        if (!std.mem.eql(u8, window, slot.window)) return false;
        if (!self.rowMenuEligible(entry)) return false;
        const cell = entry.pane.liveCell(slot.x, slot.y) orelse return false;
        return cell.eql(slot.cell);
    }

    /// The menu the app names by `ticket`, when it is the one held: a newer gesture replaced another.
    fn rowMenuSlot(self: *Core, ticket: u64) ?*RowMenuSlot {
        const slot = self.row_menu orelse return null;
        return if (slot.ticket == ticket) slot else null;
    }

    /// Ends the menu asked for last, whatever its state and wherever its answer is (#1394): a
    /// newer gesture, `rowMenuClose`, the link's end, another model, `destroy`. Nothing is sent;
    /// an ask that waited for it finds no menu after its wait and answers `stale`.
    fn rowMenuDrop(self: *Core) void {
        if (self.row_menu) |slot| slot.destroy(self.gpa);
        self.row_menu = null;
    }

    fn rowMenuJson(gpa: Allocator, answer: RowMenuAnswer) ![]u8 {
        return json.Stringify.valueAlloc(gpa, answer, .{});
    }

    /// A `ports_changed` of `block`: when it is the pane the app follows, its list is read
    /// again (#799). The event carries the list too, but a reply is never cut, and the app
    /// reads replies the one way (`protocol.portsAnswer`). An event of another pane changes
    /// nothing.
    fn portsChanged(self: *Core, block: []const u8) void {
        if (self.knownNoShell(block) or self.knownUnavailable(block)) return;
        const followed = self.ports_watch.block orelse return;
        if (!std.mem.eql(u8, followed, block)) return;
        self.requestFollowedPorts();
    }

    /// Reads the list of the followed pane. One read is on its way at a time, so their answers
    /// come in the order of the changes; an event that comes meanwhile is read after its answer.
    fn requestFollowedPorts(self: *Core) void {
        const watch = &self.ports_watch;
        const block = watch.block orelse return;
        if (watch.reading != 0) {
            watch.again = true;
            return;
        }
        const session = self.selected orelse return;
        if (!self.shellBlockUsable(session, block)) {
            watch.again = false;
            return;
        }
        const payload = protocol.blockCall(self.gpa, session, block) catch return;
        watch.again = false;
        watch.reads += 1;
        const read = watch.reads;
        watch.reading = read;
        if (!self.sendAwaited(protocol.methods.terminalPorts, payload, .{ .ports_follow = watch.serial })) watch.reading = 0;
    }

    /// The read of the followed pane ended, answered or lost (`giveUp`): one an event asked for
    /// meanwhile is sent now. Caller holds the lock.
    fn followedPortsReadEnded(self: *Core) void {
        self.ports_watch.reading = 0;
        if (self.ports_watch.again) self.requestFollowedPorts();
    }

    /// Tells the host the list `answer` of its read `read` for the pane `block` it follows, as
    /// `panePorts` would answer it: `{"portsChanged":{"block":…,"answer":…}}`, a pane report
    /// (`Host.onPaneReport`), which the app shows in place of what it had (#799).
    fn noteFollowedPorts(self: *Core, block: []const u8, read: u64, payload: ?json.Value, err: ?protocol.ResponseError) void {
        var arena: std.heap.ArenaAllocator = .init(self.gpa);
        defer arena.deinit();
        const report = blk: {
            if (err) |e| break :blk json.Stringify.valueAlloc(
                self.gpa,
                .{ .portsChanged = .{ .block = block, .answer = PortsRefusal{ .code = e.code, .message = e.message, .read = read } } },
                .{},
            ) catch return;
            const list = protocol.portsAnswer(arena.allocator(), payload);
            break :blk json.Stringify.valueAlloc(
                self.gpa,
                .{ .portsChanged = .{ .block = block, .answer = PortsList{ .status = list.status, .ports = list.ports, .total = list.total, .read = read } } },
                .{},
            ) catch return;
        };
        self.notes.append(self.gpa, .{ .pane_report = report }) catch self.gpa.free(report);
    }

    /// The app follows no pane's ports (`portsUnfollow`, #799): nothing is asked for one again.
    fn unfollowPorts(self: *Core) void {
        self.ports_watch.end(self.gpa);
    }

    /// Blocking, on an app thread: ends the forward that the app calls `id` (`forwardId`), its
    /// connections, and its tunnel block. A block another client may have taken since this link held it is
    /// not closed on no word: the server is asked who holds it first, and only a block still
    /// named this client's is closed.
    pub fn forwardClose(self: *Core, id: []const u8) !void {
        self.lock.lock();
        const fwd = self.forwardOf(id) orelse {
            self.lock.unlock();
            return error.UnknownForward;
        };
        self.closeForward(fwd);
    }

    /// Blocking: JNI did not deliver the answer of the restore `ticket`, so the app cannot end the forward it made
    /// (#1421). Ends it as `forwardClose` does; a restore that made none leaves nothing to end.
    pub fn restoreClose(self: *Core, ticket: u64) void {
        self.lock.lock();
        for (self.forwards.items) |fwd| if (fwd.ticket == ticket) return self.closeForward(fwd);
        self.lock.unlock();
    }

    /// Ends `fwd`. Called with the lock held, which it gives back.
    fn closeForward(self: *Core, fwd: *Forward) void {
        self.removeForward(fwd);
        // Since this link last held the block, another client may have taken it: `forwardTicket`
        // takes it back on the next connection, and a sweep after a new link closes only what is
        // still this client's. An explicit end asks the same before it closes anything.
        if (fwd.claimed or self.forwardBlockStillOurs(fwd)) {
            // A block this link cannot close now is closed by a later sweep (`forwardSweep`).
            if (protocol.closeBlock(self.gpa, fwd.session, fwd.block)) |payload| {
                _ = self.sendRequest(protocol.methods.closeBlock, payload, .close);
            } else |_| {}
        }
        self.release();
        self.endForward(fwd);
    }

    /// Whether the server names this client as the last owner of a forward's block, asked now.
    /// False when it cannot be asked, so that nothing is closed on no word.
    fn forwardBlockStillOurs(self: *Core, fwd: *const Forward) bool {
        if (!self.ready) return false;
        const call = protocol.blockCall(self.gpa, fwd.session, fwd.block) catch return false;
        var info: Ask = .{};
        defer info.deinit(self.gpa);
        self.ask(&info, protocol.methods.tunnelInfo, call, null, ticket_wait_ms) catch return false;
        var arena_state: std.heap.ArenaAllocator = .init(self.gpa);
        defer arena_state.deinit();
        return self.isMe(info.string(arena_state.allocator(), "last_owner"));
    }

    /// JNI did not deliver the answer. End only the forward this approval opened.
    pub fn callbackClose(self: *Core, call: []const u8) void {
        self.lock.lock();
        for (self.forwards.items) |fwd| {
            const watched = fwd.callback orelse continue;
            if (!std.mem.eql(u8, watched.call, call)) continue;
            self.removeForward(fwd);
            if (protocol.closeBlock(self.gpa, fwd.session, fwd.block)) |payload| {
                _ = self.sendRequest(protocol.methods.closeBlock, payload, .close);
            } else |_| {}
            self.release();
            self.endForward(fwd);
            return;
        }
        self.lock.unlock();
    }

    /// What the app calls the forward of `number`, in the state, in its answer and to end it.
    fn forwardId(number: u64, buf: *[28]u8) []const u8 {
        return std.fmt.bufPrint(buf, "forward:{d}", .{number}) catch unreachable;
    }

    fn forwardOf(self: *const Core, id: []const u8) ?*Forward {
        var buf: [28]u8 = undefined;
        for (self.forwards.items) |f| if (std.mem.eql(u8, forwardId(f.number, &buf), id)) return f;
        return null;
    }

    /// Takes `fwd` out of `forwards` and tells its connections to end; `endForward` stops it.
    fn removeForward(self: *Core, fwd: *Forward) void {
        for (self.forwards.items, 0..) |f, i| {
            if (f == fwd) {
                _ = self.forwards.orderedRemove(i);
                break;
            }
        }
        fwd.closing = true;
        self.dirty = true;
        self.lock.signal();
    }

    /// Closes the forwards' blocks while the link is up. The core closes its link as it goes,
    /// which ends this client on the server: no later core could know them as its own.
    fn closeForwardBlocks(self: *Core) void {
        var a: Ask = .{};
        defer a.deinit(self.gpa);
        for (self.forwards.items) |f| {
            f.closing = true;
            if (!self.ready) continue;
            const payload = protocol.closeBlock(self.gpa, f.session, f.block) catch continue;
            self.ask(&a, protocol.methods.closeBlock, payload, null, 1000) catch {};
        }
    }

    /// Stops a forward no longer in `forwards`. Not under `lock`: its connections take it.
    fn endForward(self: *Core, fwd: *Forward) void {
        fwd.tasks.cancel(self.io);
        fwd.listener.deinit(self.io);
        if (fwd.other_listener) |*s| s.deinit(self.io);
        fwd.destroy(self.gpa);
    }

    /// Blocking, on an app thread: closes the tunnel blocks that this client left in the
    /// sessions, such as the forwards of an app that was stopped, or a reverse forward whose end
    /// got no word from the server. Blocks of other clients, of this core's forwards and of a
    /// Rex Blocks run that is open now stay.
    pub fn forwardSweep(self: *Core) !void {
        const gpa = self.gpa;
        self.lock.lock();
        defer self.release();
        if (!self.ready) return error.NotConnected;
        const epoch = self.epoch;
        const link = self.links_ended;
        defer if (self.links_ended == link) {
            self.swept_link = link;
        };
        // Copied: the list may change while the core waits for answers.
        var sessions: std.ArrayList([]u8) = .empty;
        defer {
            for (sessions.items) |id| gpa.free(id);
            sessions.deinit(gpa);
        }
        for (self.sessions.items) |s| {
            const id = try gpa.dupe(u8, s.id);
            sessions.append(gpa, id) catch |err| {
                gpa.free(id);
                return err;
            };
        }
        var blocks_answer: Ask = .{};
        defer blocks_answer.deinit(gpa);
        var info: Ask = .{};
        defer info.deinit(gpa);
        var silent = false;
        for (sessions.items) |session| {
            try self.ask(&blocks_answer, protocol.methods.listBlocks, try protocol.sessionView(gpa, session), null, ticket_wait_ms);
            var arena: std.heap.ArenaAllocator = .init(gpa);
            defer arena.deinit();
            const value = json.parseFromSliceLeaky(json.Value, arena.allocator(), blocks_answer.payload orelse continue, .{}) catch continue;
            const blocks = model.get(value, "blocks") orelse continue;
            if (blocks != .array) continue;
            for (blocks.array.items) |b| {
                const flavor = model.str(model.get(b, "flavor")) orelse "";
                const listen = std.mem.eql(u8, flavor, blocks_mod.tunnel_listen);
                if (!listen and !std.mem.eql(u8, flavor, protocol.tunnel_dial)) continue;
                const id = model.str(model.get(b, "block_id")) orelse continue;
                // A listen block that a Rex Blocks run holds, or may be making now, is that run's to end.
                if (listen and self.services.holds(id)) continue;
                if (self.heldForwardBlock(id)) continue;
                self.ask(&info, protocol.methods.tunnelInfo, try protocol.blockCall(gpa, session, id), null, self.host_wait_ms) catch |err| switch (err) {
                    // The server does not answer for a host that went silent (measured on 1.1.0-preview.3,
                    // for about a minute): the tunnels after that one are looked at all the same (#1330).
                    error.Timeout => {
                        silent = true;
                        continue;
                    },
                    else => return err,
                };
                if (!self.isMe(info.string(arena.allocator(), "last_owner"))) continue;
                // A detached tunnel's create reply can follow the sweep's read.
                while (self.callback_setup == .creating or self.ordinary_forward_creates != 0) {
                    if (builtin.is_test) {
                        self.sweep_waiters += 1;
                        self.lock.signal();
                    }
                    defer if (builtin.is_test) {
                        self.sweep_waiters -= 1;
                    };
                    if (self.epoch != epoch or !self.ready or self.quit) return error.NotConnected;
                    ds.timedWait(&self.lock, 2000);
                }
                if (self.epoch != epoch or !self.ready or self.quit) return error.NotConnected;
                if (self.heldForwardBlock(id)) continue;
                _ = self.sendRequest(protocol.methods.closeBlock, try protocol.closeBlock(gpa, session, id), .close);
            }
        }
        // A tunnel that did not answer may still be this phone's: the app sweeps again.
        if (silent) return error.Timeout;
    }

    fn heldForwardBlock(self: *const Core, id: []const u8) bool {
        if (self.callback_setup == .checking and std.mem.eql(u8, self.callback_setup.checking, id)) return true;
        for (self.forwards.items) |f| if (std.mem.eql(u8, f.block, id)) return true;
        return false;
    }

    /// The forward's accept loop, until the forward ends.
    fn acceptForwarded(self: *Core, fwd: *Forward, listener: std.Io.net.Server) std.Io.Cancelable!void {
        var socket = listener;
        while (true) {
            const local = socket.accept(self.io) catch |err| switch (err) {
                error.Canceled => return error.Canceled,
                else => {
                    // Such as no file descriptors left: try again in a moment.
                    try std.Io.sleep(self.io, .fromMilliseconds(100), .awake);
                    continue;
                },
            };
            // Counted here, not in its task: the next accept must already see this one.
            if (!self.admitConnection(fwd)) {
                tunnel.reset(self.io, local);
                continue;
            }
            fwd.tasks.concurrent(self.io, serveForwarded, .{ self, fwd, local }) catch {
                self.countConnection(fwd, -1);
                tunnel.reset(self.io, local);
            };
        }
    }

    /// Counts one more connection of `fwd`; false when it serves `forward_connections_max` already.
    fn admitConnection(self: *Core, fwd: *Forward) bool {
        self.lock.lock();
        defer self.release();
        if (fwd.closing or fwd.gone or fwd.connections >= forward_connections_max) return false;
        fwd.connections += 1;
        self.dirty = true;
        return true;
    }

    /// One connection the forward accepted and counted: a stream of its block, then the relay.
    fn serveForwarded(self: *Core, fwd: *Forward, local: std.Io.net.Stream) void {
        defer self.countConnection(fwd, -1);
        // This connection's own ticket, with the address that issued it: a connection
        // asked later cannot overwrite it.
        var issued = self.forwardTicket(fwd) catch |err| {
            log.info("no stream for a forwarded connection: {s}", .{@errorName(err)});
            return tunnel.reset(self.io, local);
        };
        defer issued.deinit(self.gpa);
        // The ticket goes to the address that issued it, and nowhere else.
        const ws = tunnel.open(self.gpa, self.io, issued.address.?, self.net, issued.ticket().?) catch |err| {
            log.info("could not open a forwarded connection's stream: {s}", .{@errorName(err)});
            if (err == error.NotOwner) {
                self.lock.lock();
                fwd.claimed = false;
                self.lock.unlock();
            }
            return tunnel.reset(self.io, local);
        };
        defer ws.deinit();
        if (tunnel.relay(self.io, ws, local) == .not_owner) {
            // Another client took the block: the next connection takes it back.
            self.lock.lock();
            fwd.claimed = false;
            self.lock.unlock();
        }
    }

    /// Early connections wait for browser handoff and expire with that approval. The worker's
    /// group keeps `fwd` alive even when the forward has already been removed.
    fn awaitCallbackHandoff(self: *Core, fwd: *Forward, watch: CallbackWatch) !void {
        while (fwd.callback_phase != .active) {
            if (fwd.closing or fwd.gone or !self.ready or !self.remote_control) return error.Canceled;
            if (fwd.callback_phase == .prepared and !self.callbackAllowed(watch.call)) return error.Canceled;
            const left = fwd.callback_until - ds.nowMs(self.io);
            if (left <= 0) return error.Canceled;
            ds.timedWait(&self.lock, @intCast(left));
        }
    }

    fn callbackRelaying(self: *const Core, fwd: *const Forward) bool {
        return fwd.callback_phase == .active and !fwd.closing and !fwd.gone and self.ready and self.remote_control and
            ds.nowMs(self.io) < fwd.callback_until;
    }

    /// Recheck just before using a ticket. Rex provides a host/port tunnel, not a dial bound
    /// atomically to a listener identity, so a scan that cannot check that identity stops the relay.
    fn verifyCallbackListener(self: *Core, fwd: *Forward, watch: CallbackWatch) !void {
        if (!self.callbackRelaying(fwd)) return error.Canceled;
        if (!self.shellBlockUsable(fwd.session, watch.pane)) return error.Canceled;
        const request = try protocol.blockCall(self.gpa, fwd.session, watch.pane);
        var looked: Ask = .{};
        defer looked.deinit(self.gpa);
        try self.ask(&looked, protocol.methods.terminalPorts, request, &fwd.closing, 2000);
        if (!self.callbackRelaying(fwd)) return error.Canceled;
        const hint: url_open.Callback = .{ .port = fwd.port, .host = fwd.host, .address = watch.bind, .pid = watch.pid };
        if (!sameCallback(watch, url_open.callbackListener(looked.ports_payload orelse .null, hint))) {
            fwd.gone = true;
            return error.ListenerUnavailable;
        }
    }

    fn countConnection(self: *Core, fwd: *Forward, change: i2) void {
        self.lock.lock();
        if (change > 0) fwd.connections += 1 else fwd.connections -= 1;
        self.dirty = true;
        self.release();
    }

    /// Asks this link's server something for a stream of `fwd`, and goes on only on that link and while the
    /// forward is not ending: an answer of a link that ended, a refusal as well, says nothing of the next one.
    fn askForStream(self: *Core, fwd: *const Forward, a: *Ask, method: []const u8, payload: []u8) !void {
        const link = self.links_ended;
        try self.ask(a, method, payload, &fwd.closing, ticket_wait_ms);
        if (!self.ready or self.links_ended != link) return error.NotConnected;
        if (fwd.closing) return error.Canceled;
    }

    /// A ticket for a new stream of the forward's block, with the address that issued it
    /// (`Issued`): this connection's own. Attaches the block's session and takes the block
    /// first when this link has not. Without the address no ticket is given.
    fn forwardTicket(self: *Core, fwd: *Forward) !Issued {
        const gpa = self.gpa;
        self.lock.lock();
        defer self.lock.unlock();
        if (fwd.closing) return error.Canceled;
        if (fwd.gone) return error.Gone;
        if (!self.ready) return error.NotConnected;
        if (fwd.callback) |watch| {
            try self.awaitCallbackHandoff(fwd, watch);
            if (!self.callbackRelaying(fwd)) return error.Canceled;
        }
        var a: Ask = .{};
        defer a.deinit(gpa);
        if (!fwd.claimed) {
            // `data.connect` needs the session attached. One that does not exist for this
            // core (a fence) is attached here, outside `attached`.
            if (!self.isAttached(fwd.session)) {
                try self.askForStream(fwd, &a, protocol.methods.attach, try protocol.sessionView(gpa, fwd.session));
                if (a.payload == null) return self.refusedStream(fwd, &a);
                if (self.exists(fwd.session)) self.noteAttachment(fwd.session, .attached);
            }
            const asked = fwd.let_go;
            try self.askForStream(fwd, &a, protocol.methods.ownBlock, try protocol.ownBlock(gpa, fwd.session, fwd.block));
            if (a.payload == null) return self.refusedStream(fwd, &a);
            // A notice that lets the block go while the claim was asked for came the later of the
            // two words: the block is not this link's for sure, whatever the answer said of before.
            fwd.claimed = fwd.let_go == asked;
        }
        var random: [8]u8 = undefined;
        self.io.random(&random);
        var ref: [21]u8 = undefined;
        const name = std.fmt.bufPrint(&ref, "conn:{x}", .{random[0..]}) catch unreachable;
        try self.askForStream(fwd, &a, protocol.methods.dataConnect, try protocol.streamConnect(gpa, fwd.session, fwd.block, name, tunnel.subprotocol));
        if (fwd.callback) |watch| try self.verifyCallbackListener(fwd, watch);
        var arena: std.heap.ArenaAllocator = .init(gpa);
        defer arena.deinit();
        const ticket = a.string(arena.allocator(), "ticket") orelse return self.refusedStream(fwd, &a);
        // The address that issued it, kept when the answer came: without it no connection
        // is opened.
        var issued: Issued = .{ .address = a.address orelse return error.Canceled };
        a.address = null;
        if (ticket.len > issued.text.len) return error.Refused;
        @memcpy(issued.text[0..ticket.len], ticket);
        issued.len = ticket.len;
        return issued;
    }

    /// What a refused step of `forwardTicket` says about the forward.
    fn refusedStream(self: *Core, fwd: *Forward, a: *const Ask) error{Refused} {
        const code = a.code orelse "";
        // The session is not attached any more, whatever `attached` says: attach it next
        // time.
        if (std.mem.eql(u8, code, "conflict")) {
            fwd.claimed = false;
            self.forgetAttachment(fwd.session);
        }
        // No such block or session (`own_block` of a block the session lacks is a bad request).
        if (std.mem.eql(u8, code, "not_found") or std.mem.eql(u8, code, "session_not_found") or std.mem.eql(u8, code, "bad_request"))
            fwd.gone = true;
        return error.Refused;
    }

    /// One file of a composer send: its name on the remote and its bytes.
    pub const ComposerFile = struct { name: []const u8, data: []const u8 };

    /// How far a composer send got. `sent`: the files uploaded, whose paths the server typed.
    /// `failed`: the file whose step failed, or null when the failure is no one file's (the
    /// text, the target, another send).
    pub const ComposerProgress = struct { sent: usize = 0, failed: ?usize = null };

    /// A blocking send of a draft: each file in turn through `upload_begin` and its data stream,
    /// whose path the server types followed by a space once the file has arrived, then the
    /// text, without Enter. With `submit` (#797) Return follows the text in one write on a
    /// server of revision 35 or later (`terminal.input`), and as a second write on an older one.
    /// A failure stops there: the files before it are sent (`progress`).
    /// Every name and size, and the text, is checked before anything goes. The caller holds
    /// the Core alive and supplies immutable arguments until return. No network I/O takes
    /// the core lock or runs on the UI thread.
    pub fn sendComposer(self: *Core, generation: u64, session: []const u8, block: []const u8, text: []const u8, files: []const ComposerFile, progress: *ComposerProgress, submit: bool) !void {
        progress.* = .{};
        if (files.len == 0 and text.len == 0) return error.EmptyDraft;
        for (files, 0..) |file, i| {
            progress.failed = i;
            try protocol.validateUploadName(file.name);
            if (file.data.len > upload.max_bytes) return error.FileTooLarge;
        }
        progress.failed = null;

        self.lock.lock();
        defer self.lock.unlock();
        // Nothing is written yet: the app may say so, unlike a TargetChanged that ends a write's wait.
        if (generation == 0 or generation != self.composerGeneration(session, block)) return error.TargetChangedBeforeWrite;
        const entry = self.entries.get(block).?;
        // Compose types into Rex's own terminals and uploads to their machine (#1220).
        if (!entry.shell or entry.unavailable) return error.TargetChangedBeforeWrite;
        if (self.shellPathHeld(block)) return error.InputBusy;
        if (self.composer != null or self.shell_upload != null or entry.write_inflight or entry.input.items.len != 0) return error.InputBusy;
        var op: Composer = .{ .core = self, .generation = generation, .session = session, .block = block };
        self.composer = &op;
        defer {
            self.composer = null;
            op.issued.deinit(self.gpa);
            if (self.entries.get(block)) |remaining| {
                if (generation == self.composerGeneration(session, block)) self.flushInput(remaining) else remaining.clearInput();
            }
        }

        // Made before the first file goes, so a text the pane cannot take sends nothing at all.
        const input: ?[]u8 = if (text.len == 0) null else blk: {
            op.paste = pasteMode(entry);
            break :blk try protocol.composerInput(self.gpa, text, op.paste);
        };
        defer if (input) |bytes| self.gpa.free(bytes);
        for (files, 0..) |file, i| {
            progress.failed = i;
            var random: [16]u8 = undefined;
            self.io.random(&random);
            op.expected_bytes = null;
            try self.composerRequest(&op, protocol.methods.uploadBegin, try protocol.uploadBegin(self.gpa, session, block, random, file.name, file.data.len));
            // The file goes to the address that issued the ticket, kept with it: without
            // that address (not kept for want of memory) it is not sent.
            const server = op.issued.address orelse return error.TargetChanged;
            self.lock.unlock();
            const sent = upload.send(self.gpa, self.io, server, self.net, op.issued.ticket().?, file.data, .{ .ctx = &op, .active = Composer.active });
            self.lock.lock();
            if (generation != self.composerGeneration(session, block)) return error.TargetChanged;
            try sent;
            progress.sent = i + 1;
        }
        progress.failed = null;
        if (submit and self.canTerminalInput()) {
            // One request, so that no other input lands between the text and Return (#797). It
            // is not followed by the two writes when it fails: a failed `terminal.input` sends
            // nothing, and one that timed out may have sent everything.
            op.input_bytes = if (input) |bytes| bytes.len else 0;
            try self.composerRequest(&op, protocol.methods.terminalInput, try protocol.terminalInput(self.gpa, session, block, input orelse ""));
            return;
        }
        if (input) |bytes| {
            op.expected_bytes = bytes.len;
            try self.composerRequest(&op, protocol.methods.terminalWrite, try protocol.terminalWrite(self.gpa, session, block, bytes));
        }
        if (submit) {
            // An older server: Return is its own write, as it is when the person presses it.
            op.paste = false; // The text is written already: a pane that left bracketed paste since must not drop Return.
            op.expected_bytes = 1;
            try self.composerRequest(&op, protocol.methods.terminalWrite, try protocol.terminalWrite(self.gpa, session, block, "\r"));
        }
    }

    /// Whether this connection can send a text and Return in one `terminal.input` (#797): from
    /// revision 35, which the welcome names for an older server too (#626).
    fn canTerminalInput(self: *const Core) bool {
        return (self.control_api_revision orelse 0) >= protocol.terminal_input_revision;
    }

    /// A single guarded slot in the original control writer; abandoning a wait drops
    /// an unsent frame, and a late answer has no pending request to match.
    fn composerRequest(self: *Core, op: *Composer, method: []const u8, payload: []u8) !void {
        defer self.gpa.free(payload);
        const id = self.next_id;
        self.next_id += 1;
        try self.pending.put(self.gpa, id, .composer);
        defer _ = self.pending.remove(id);
        op.reply = .waiting;
        op.unsent = try protocol.request(self.gpa, id, method, payload);
        defer if (op.unsent) |s| {
            self.gpa.free(s);
            op.unsent = null;
        };
        self.lock.signal();
        const deadline = ds.nowMs(self.io) + ticket_wait_ms;
        while (op.generation == self.composerGeneration(op.session, op.block)) {
            switch (op.reply) {
                .confirmed => return,
                .refused => return error.ServerRefused,
                .invalid => return error.Unconfirmed,
                .paste_changed => return error.PasteModeRequired,
                .waiting => {},
            }
            const remaining = deadline - ds.nowMs(self.io);
            if (remaining <= 0) return error.Timeout;
            ds.timedWait(&self.lock, @intCast(remaining));
        }
        return error.TargetChanged;
    }

    /// The composer's next frame for the writer. Called with `lock` held; also a test seam for
    /// a frame the writer has not taken yet.
    pub fn takeComposerFrame(self: *Core) ?[]u8 {
        const op = self.composer orelse return null;
        const frame = op.unsent orelse return null;
        op.unsent = null;
        if (op.generation != self.composerGeneration(op.session, op.block)) {
            self.gpa.free(frame);
            return null;
        }
        // The frame of the text itself, a write or a `terminal.input`, was made between paste
        // marks for a pane that has since left bracketed paste: typed as keys, its line breaks
        // would each run a line, so it is not sent.
        const is_text = op.expected_bytes != null or op.input_bytes != null;
        if (is_text and op.paste and !pasteMode(self.entries.get(op.block).?)) {
            self.gpa.free(frame);
            op.reply = .paste_changed;
            self.lock.signal();
            return null;
        }
        return frame;
    }

    // ------------------------------------------------- upload to a shell's folder (#1057)

    /// How long a helper may take to its one answer, and how often its text is read meanwhile.
    const shell_helper_wait_ms: i64 = 10_000;
    const shell_helper_poll_ms: u32 = 50;
    /// How often a shell upload's waits recheck its stop flags without a signal.
    const shell_wait_slice_ms: i64 = 50;
    const shell_helper_format_max: u32 = 64 * 1024;
    /// A request that only tidies up (a block's close) waits no longer than this.
    const shell_tidy_wait_ms: i64 = 1_000;

    const ShellError = error{ OutOfMemory, Canceled, TargetChanged, FileExists, Unsupported, NoHelper, Timeout, Busy, NotConnected, BadFileName, FileTooLarge, TooManyEntries, ServerRefused, UploadFailed, HelperFailed, BadAnswer, BadArchive, BadChecksum, NotUstar, CountMismatch, SizeMismatch, NotOneItem, NoSpaceLeft };

    /// Whether an archive can go into a shell's folder on this server: it makes fs blocks,
    /// its terminal gives the helper `format`, and it runs on Linux. The answers must have
    /// come; a link's end forgets them (#626).
    fn refreshShellUploadLocked(self: *Core) void {
        const can = self.fs_upload_offered and self.shell_helper_offered and protocol.linuxPlatform(self.server_platform);
        if (can == self.can_upload_to_shell_folder) return;
        self.can_upload_to_shell_folder = can;
        self.dirty = true;
    }

    /// A fresh token for an upload (`shellUpload`), with its progress at 0. Zero, and
    /// nothing changed, while another upload's worker runs: one at a time.
    pub fn shellUploadStart(self: *Core) u64 {
        self.lock.lock();
        defer self.lock.unlock();
        if (self.shell_upload != null) return 0;
        self.shell_upload_token += 1;
        self.shell_upload_canceled = false;
        self.shell_upload_sent.store(0, .release);
        return self.shell_upload_token;
    }

    /// Bytes of the current upload's archive the socket took so far.
    pub fn shellUploadSent(self: *Core) u64 {
        return self.shell_upload_sent.load(.acquire);
    }

    /// Cancels this token before the writer takes its next effect. A publish already sent
    /// may have completed; cancellation never starts a second publish or types its path.
    pub fn shellUploadCancel(self: *Core, token: u64) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (token == 0 or token != self.shell_upload_token) return;
        self.shell_upload_canceled = true;
        if (self.shell_upload) |op| {
            if (op.token == token) op.stop = true;
        }
        self.lock.signal();
    }

    /// Blocking, on an app worker: `archive`, one item named `name`, goes into the working
    /// directory of the shell of the terminal `block` of the focused pane of `session`, under
    /// that name and over nothing, and then its quoted path is typed there without Enter.
    /// That is on the machine the terminal runs on, and so is every helper. Another host that cannot
    /// make them, or take the upload, is `OtherHost`, and nothing is tried on the server's own.
    /// The server's own upload replaces names that exist, so the tar goes to a private stage
    /// first and a helper moves it into place with a step that fails when the name is taken
    /// (`FileExists`: what was there stays). Before the tar, before the publish and before
    /// the typing, the terminal is measured afresh (`terminal.process`): the same known
    /// shell, in front, in the same directory, or nothing more happens (`TargetChanged`).
    /// Answers as the app reads it (`shell_upload.Answer`): `ok` typed the path, `saved`
    /// published it but did not confirm typing it, `error` says that nothing was published
    /// and why, and null when the publish's outcome is not known (the helper was asked and
    /// its answer did not come, or confirms nothing): never a path then, and never retried
    /// here. The caller holds the core alive and supplies immutable arguments until return.
    /// No network I/O takes the core lock or runs on the UI thread.
    pub fn shellUpload(self: *Core, epoch: u64, session: []const u8, block: []const u8, token: u64, name: []const u8, archive: []const u8, entries: usize, size: usize) Allocator.Error!?[]u8 {
        // Everything about the archive is checked before anything is asked.
        shell_upload.checkArchive(archive, name, entries, size) catch |err| return self.shellRefusal(err);
        self.lock.lock();
        defer self.lock.unlock();
        if (token == 0 or token != self.shell_upload_token or self.shell_upload_canceled) return self.shellRefusal(error.Canceled);
        if (!self.ready or !self.can_upload_to_shell_folder) return self.shellRefusal(error.Unsupported);
        if (self.composer != null or self.shell_upload != null) return self.shellRefusal(error.Busy);
        if (epoch == 0 or epoch != self.composerGeneration(session, block)) return self.shellRefusal(error.TargetChanged);
        // Only a terminal of Rex's own has a shell and a folder to upload to (#1220).
        if (self.shellEntry(block) == null) return self.shellRefusal(error.Unsupported);
        const there = self.paneHost(session, block) catch return self.shellRefusal(error.TargetChanged);
        const rex_host = if (there) |record| try self.gpa.dupe(u8, record) else null;
        var op: ShellUploadOp = .{ .core = self, .session = session, .block = block, .generation = epoch, .link_epoch = self.epoch, .token = token, .rex_host = rex_host };
        op.prepare(self);
        defer op.finish(self);
        return self.shellRun(&op, session, block, name, archive, entries, size) catch |err| self.shellRefusal(op.blamed(err));
    }

    /// The same Linux no-replace staging as shellUpload, without typing into a pane. `owner` is
    /// the block run the send is part of: it owns the fs block the staging makes and closes it.
    /// Null leaves the block to this call, as for a send with no run.
    pub fn sendToFolder(self: *Core, session: []const u8, folder: []const u8, name: []const u8, archive: []const u8, entries: usize, size: usize, stop: *const bool, owner: ?UploadOwner) ![]u8 {
        if (!self.can_upload_to_shell_folder) return error.Unsupported;
        if (self.shell_upload != null or self.composer != null) return error.Busy;
        try shell_upload.checkArchive(archive, name, entries, size);
        var op = ShellUploadOp{ .core = self, .session = session, .block = "", .generation = self.services.scope, .folder = folder, .canceled = stop, .link_epoch = self.epoch, .owner = owner };
        op.prepare(self);
        defer op.finish(self);
        return (try self.shellRun(&op, session, "", name, archive, entries, size)) orelse error.Unconfirmed;
    }

    /// The error `err` as the app reads it: a code, and no message, so no path or ticket
    /// travels in it.
    fn shellRefusal(self: *Core, err: anyerror) Allocator.Error!?[]u8 {
        const code: []const u8 = switch (err) {
            error.Canceled => "Canceled",
            error.TargetChanged => "TargetChanged",
            error.OtherHost => "OtherHost",
            error.FileExists => "FileExists",
            error.Unsupported, error.NoHelper => "Unsupported",
            error.Timeout => "Timeout",
            error.Busy => "Busy",
            error.NotConnected => "NotConnected",
            error.BadFileName => "BadFileName",
            error.FileTooLarge => "FileTooLarge",
            error.TooManyEntries => "TooManyEntries",
            error.ServerRefused => "ServerRefused",
            error.UploadFailed => "UploadFailed",
            error.HelperFailed => "HelperFailed",
            error.BadAnswer => "BadAnswer",
            error.BadArchive, error.BadChecksum, error.NotUstar, error.CountMismatch, error.SizeMismatch, error.NotOneItem => "BadArchive",
            error.OutOfMemory => return error.OutOfMemory,
            else => "Failed",
        };
        return try (shell_upload.Answer{ .status = .@"error", .code = code }).json(self.gpa);
    }

    /// Guard the two effects that must not sit in the ordinary, unguarded outbox.
    fn shellEffect(self: *Core, asked: *Ask, op: *ShellUploadOp, method: []const u8, payload: []u8, writing_path: bool) ShellError!void {
        defer self.gpa.free(payload);
        try op.checkTarget();
        asked.deinit(self.gpa);
        asked.id = self.next_id;
        self.next_id += 1;
        var late_close: ?[]u8 = if (writing_path) null else try self.gpa.dupe(u8, op.session);
        if (!writing_path) op.unnamed_at_publish = op.unnamed;
        defer if (late_close) |session| self.gpa.free(session);
        try self.pending.put(self.gpa, asked.id, .{ .ask = asked });
        defer self.finishShellEffect(asked.id, op, &late_close);
        op.writing_path = writing_path;
        const deadline = ds.nowMs(self.io) + ticket_wait_ms;
        if (writing_path) {
            if (self.shell_path_write != null) return error.Busy;
            self.shell_path_write = .{ .id = asked.id, .block = try self.gpa.dupe(u8, op.block), .deadline = deadline };
        }
        op.effect_frame = try protocol.request(self.gpa, asked.id, method, payload);
        defer if (op.effect_frame) |frame| {
            self.gpa.free(frame);
            op.effect_frame = null;
        };
        self.lock.signal();
        while (!asked.done) {
            try op.checkEffect();
            const remaining = deadline - ds.nowMs(self.io);
            if (remaining <= 0) return error.Timeout;
            ds.timedWait(&self.lock, @intCast(@min(remaining, shell_wait_slice_ms)));
        }
    }

    fn finishShellEffect(self: *Core, id: u64, op: *const ShellUploadOp, late_close: *?[]u8) void {
        if (self.shell_path_write) |held| if (held.id == id) {
            if (held.sent and op.onLink()) {
                // The worker can go but the server must acknowledge the write before typing continues.
                if (self.pending.getPtr(id)) |pending| pending.* = .shell_path_result;
                return;
            }
            self.finishShellPath(id);
        };
        self.finishAsk(id, if (op.publish_started and op.onLink()) late_close else null, op.unnamed != op.unnamed_at_publish);
    }

    fn shellPathHeld(self: *const Core, block: []const u8) bool {
        const held = self.shell_path_write orelse return false;
        return std.mem.eql(u8, held.block, block);
    }

    fn finishShellPath(self: *Core, id: u64) void {
        const held = self.shell_path_write orelse return;
        if (held.id != id) return;
        self.shell_path_write = null;
        defer self.gpa.free(held.block);
        if (self.entries.get(held.block)) |entry| self.flushInput(entry);
    }

    /// The last local check before the writer takes a publish or terminal write. Under `lock`.
    pub fn takeShellEffectFrame(self: *Core) ?[]u8 {
        const op = self.shell_upload orelse return null;
        const frame = op.effect_frame orelse return null;
        op.checkEffect() catch {
            self.lock.signal();
            return null;
        };
        op.effect_frame = null;
        if (op.writing_path) self.shell_path_write.?.sent = true else op.publish_started = true;
        return frame;
    }

    /// The answer `text` as JSON, its strings copied out of it (the text goes with its ask).
    fn shellPayload(a: Allocator, text: ?[]const u8) ShellError!json.Value {
        const bytes = text orelse return error.BadAnswer;
        return json.parseFromSliceLeaky(json.Value, a, bytes, .{ .allocate = .alloc_always }) catch return error.BadAnswer;
    }

    /// The terminal `block` as it is now: a known shell in front, in its directory, or no
    /// target. Asked of the server afresh each time.
    fn shellTarget(self: *Core, asked: *Ask, a: Allocator, op: *ShellUploadOp, session: []const u8, block: []const u8) ShellError!shell_upload.Target {
        try op.checkTarget();
        try self.askUpload(asked, protocol.methods.terminalProcess, try protocol.blockCall(self.gpa, session, block), op, self.host_wait_ms);
        if (asked.code != null) return error.ServerRefused;
        return shell_upload.target(try shellPayload(a, asked.payload)) orelse error.TargetChanged;
    }

    /// The block a `session.new_block` answer made. Null when the server has no such flavor
    /// (`not_found`): a server without the creator.
    fn shellMadeBlock(asked: *Ask, a: Allocator) ShellError!?[]const u8 {
        if (asked.code) |code| return if (std.mem.eql(u8, code, "not_found")) null else error.ServerRefused;
        return model.str(model.get(try shellPayload(a, asked.payload), "block_id")) orelse error.BadAnswer;
    }

    /// Runs `kind` of the helper in a fresh detached terminal in `cwd`, reads its one answer
    /// and closes the terminal. Its answer's strings are from `a`. A publish uses the
    /// guarded writer slot; once the frame goes out, the helper's reply is the only proof.
    fn shellHelper(self: *Core, asked: *Ask, a: Allocator, op: *ShellUploadOp, session: []const u8, kind: shell_upload.Op, cwd: []const u8, name: ?[]const u8) ShellError!shell_upload.Reply {
        if (!op.onLink()) return error.NotConnected;
        if (kind != .clean) try op.checkTarget();
        var buffer: [shell_upload.command_len][]const u8 = undefined;
        const argv = shell_upload.command(&buffer, kind, cwd, &op.stage_name, &op.marker, name);
        const payload = try protocol.newHelper(self.gpa, session, op.rex_host, cwd, argv);
        const unnamed = op.unnamed;
        if (kind == .publish) {
            try self.shellEffect(asked, op, protocol.methods.newBlock, payload, false);
        } else {
            // Let an already queued mkdir answer so its helper closes before stage cleanup.
            try self.askBlock(asked, session, payload, null, ticket_wait_ms);
        }
        if (asked.code) |code| {
            // Not found (no such terminal flavor), or the program could not be started
            // (`internal`, such as no /usr/bin/python3): this server has no helper.
            if (std.mem.eql(u8, code, "not_found") or std.mem.eql(u8, code, "internal")) return error.NoHelper;
            return error.ServerRefused;
        }
        const helper = model.str(model.get(try shellPayload(a, asked.payload), "block_id")) orelse return error.BadAnswer;
        // A notice that named no block came while this helper was being made: it may have told of this one.
        if (op.unnamed != unnamed) op.letGo(self.gpa, helper);
        defer self.shellClose(asked, op, session, helper) catch {};
        try op.remember(self.gpa, helper);
        const deadline = ds.nowMs(self.io) + shell_helper_wait_ms;
        const reply: shell_upload.Reply = reading: {
            while (true) {
                if (!op.onLink()) return error.NotConnected;
                if (kind != .clean and op.stopped()) return error.Canceled;
                const remaining = deadline - ds.nowMs(self.io);
                if (remaining <= 0) return error.Timeout;
                const cancel: ?*const ShellUploadOp = if (kind == .clean) null else op;
                try self.askUpload(asked, protocol.methods.terminalFormat, try protocol.helperFormat(self.gpa, session, helper, shell_helper_format_max), cancel, @min(remaining, ticket_wait_ms));
                if (asked.code == null) {
                    const value = try shellPayload(a, asked.payload);
                    // With an `id` the text was cut short: more of it is on the server.
                    if (model.get(value, "id") == null) {
                        switch (shell_upload.parseReply(model.str(model.get(value, "content")) orelse "", a)) {
                            .invalid => {}, // Nothing written yet: read again.
                            else => |found| break :reading found,
                        }
                    }
                }
                ds.timedWait(&self.lock, shell_helper_poll_ms);
            }
        };
        return reply;
    }

    /// Closes a block an upload made, finally: no undo holds it. It stays in `op.blocks`
    /// for the tidy when the server did not confirm it.
    fn shellClose(self: *Core, asked: *Ask, op: *ShellUploadOp, session: []const u8, block: []const u8) !void {
        if (op.isForeign(block)) return;
        if (!op.onLink()) return;
        self.ask(asked, protocol.methods.closeBlock, try protocol.closeBlock(self.gpa, session, block), null, shell_tidy_wait_ms) catch return;
        // A block the server no longer has is as closed.
        if (asked.code) |code| if (!std.mem.eql(u8, code, "not_found")) return;
        op.forget(self.gpa, block);
    }

    /// At the end of an upload, on every exit while the link is up: the blocks it made
    /// close first (a helper still running ends with its block), then the stage goes when
    /// it was made and the publish did not take it. The tidy is not the upload's: a cancel
    /// ends the upload, not its tidying, on the same connection. What the link can no
    /// longer reach stays on the server: nothing of it is asked for on a later link.
    fn shellTidy(self: *Core, asked: *Ask, op: *ShellUploadOp, session: []const u8) void {
        for (op.blocks) |slot| if (slot) |kept| self.shellClose(asked, op, session, kept) catch {};
        if (!op.stage_made or !op.onLink()) return;
        var arena_state: std.heap.ArenaAllocator = .init(self.gpa);
        defer arena_state.deinit();
        _ = self.shellHelper(asked, arena_state.allocator(), op, session, .clean, op.cwd.?, null) catch {};
    }

    /// The upload itself, with `lock` held (let go while the tar goes). See `shellUpload`.
    fn shellRun(self: *Core, op: *ShellUploadOp, session: []const u8, block: []const u8, name: []const u8, archive: []const u8, entries: usize, size: usize) ShellError!?[]u8 {
        var arena_state: std.heap.ArenaAllocator = .init(self.gpa);
        defer arena_state.deinit();
        const a = arena_state.allocator();
        var asked: Ask = .{};
        defer asked.deinit(self.gpa);
        defer self.shellTidy(&asked, op, session);

        // The target as it is now.
        var first = if (op.folder) |cwd| shell_upload.Target{ .cwd = cwd, .pid = 0, .name = "" } else try self.shellTarget(&asked, a, op, session, block);
        try op.checkTarget();
        var path_buf: [std.fs.max_path_bytes + 256]u8 = undefined;
        op.cwd = try self.gpa.dupe(u8, first.cwd);
        // A name that cannot make a path there refuses before anything is made in the directory.
        if (!shell_upload.plainPath(try shell_upload.publishedPath(&path_buf, first.cwd, name))) return error.BadFileName;
        // The stage: private, marked as this upload's, made by the helper in that directory.
        // Asked for before it is made, so a helper that does not answer leaves it to tidy.
        op.stage_made = true;
        const made = self.shellHelper(&asked, a, op, session, .mkdir, first.cwd, null) catch |err| {
            if (err == error.NoHelper or err == error.ServerRefused) op.stage_made = false;
            return err;
        };
        switch (made) {
            // A typed folder is known by the kernel's name of it: a symlink or a dot component
            // names the same directory another way, and the publish answer is compared with
            // the name the helper measured.
            .ok => |found| if (op.folder != null) if (found) |cwd| {
                const confirmed = try self.gpa.dupe(u8, cwd);
                self.gpa.free(op.cwd.?);
                op.cwd = confirmed;
                first.cwd = cwd;
            },
            .refused => |code| {
                op.stage_made = false;
                if (std.mem.eql(u8, code, "TargetChanged")) return error.TargetChanged;
                if (std.mem.eql(u8, code, "Unsupported")) return error.Unsupported;
                return error.HelperFailed;
            },
            .invalid => return error.BadAnswer,
        }
        var stage_buf: [std.fs.max_path_bytes + shell_upload.stage_prefix.len + shell_upload.hex_len]u8 = undefined;
        const stage_path = try shell_upload.publishedPath(&stage_buf, first.cwd, op.stage_name[0..]);
        const published = try shell_upload.publishedPath(&path_buf, first.cwd, name);
        if (!shell_upload.plainPath(published)) return error.BadFileName;

        // The fs block, and its ticket for exactly the stage. A folder send's run is told of the
        // block and closes it with the run; an upload with no run remembers its own.
        try op.checkTarget();
        const unnamed = op.unnamed;
        try self.askBlockUpload(&asked, session, try protocol.newFsBlock(self.gpa, session, op.rex_host, first.cwd), op, ticket_wait_ms);
        const fs_block = (try shellMadeBlock(&asked, a)) orelse return error.Unsupported;
        // A notice that named no block came while this block was being made: it may have told of this one.
        // A run that took the block closes it on the server's word, whatever came. One that left it here,
        // and an upload with no run, close it only while it is not another client's.
        const maybe_foreign = op.unnamed != unnamed;
        if (op.owner) |owner| {
            owner.made(owner.ctx, owner.a, fs_block) catch |err| {
                // The run says why, as its own failure. From the moment the run took the block it is the
                // run's to close, after the server is asked who holds it, and one the run found another
                // client holding is nobody's to close here. Only a run that could not take the block, for
                // want of memory, leaves it to this upload.
                if (err == error.OutOfMemory) {
                    if (maybe_foreign) op.letGo(self.gpa, fs_block);
                    self.shellClose(&asked, op, session, fs_block) catch {};
                }
                return if (err == error.OutOfMemory) error.OutOfMemory else error.Canceled;
            };
            op.bound = true;
        } else {
            if (maybe_foreign) op.letGo(self.gpa, fs_block);
            op.remember(self.gpa, fs_block) catch |err| {
                self.shellClose(&asked, op, session, fs_block) catch {};
                return err;
            };
        }
        try op.checkTarget();
        var random: [16]u8 = undefined;
        self.io.random(&random);
        try self.askUpload(&asked, protocol.methods.fsUploadBegin, try protocol.fsUploadBegin(self.gpa, session, fs_block, random, stage_path, entries, size), op, ticket_wait_ms);
        try op.checkTarget();
        if (asked.code != null) return error.ServerRefused;
        // The answer must name a live ticket and the stage, and nothing else: the tar is
        // sent to no other place.
        const begun = shell_upload.begun(try shellPayload(a, asked.payload), stage_path) orelse return error.BadAnswer;
        var issued: Issued = .{ .address = asked.address orelse return error.Canceled };
        asked.address = null;
        defer issued.deinit(self.gpa);
        @memcpy(issued.text[0..begun.ticket.len], begun.ticket);
        issued.len = begun.ticket.len;

        // Use the address that issued the ticket. The worker holds the upload slot,
        // but lets the control connection and the UI run while the archive goes.
        self.lock.unlock();
        const sent = shell_upload.send(self.gpa, self.io, issued.address.?, self.net, issued.ticket().?, archive, .{ .ctx = op, .active = ShellUploadOp.active, .sent = ShellUploadOp.sent });
        self.lock.lock();
        try op.checkTarget();
        sent catch |err| return switch (err) {
            error.Canceled => error.Canceled,
            error.Timeout => error.Timeout,
            error.UploadRefused => error.ServerRefused,
            error.OutOfMemory => error.OutOfMemory,
            else => error.UploadFailed,
        };

        // Measured again before anything is published: the same shell, in the same
        // directory, still in front; and the pane the app chose, not canceled. The wait
        // above let the lock go, so this is looked at again, under it, before the publish
        // is queued.
        if (op.folder == null) {
            const again = try self.shellTarget(&asked, a, op, session, block);
            if (!first.matches(again)) return error.TargetChanged;
        }
        try op.checkTarget();

        // The publish. From the moment the helper is asked for, an answer that does not
        // come, or confirms nothing, leaves the outcome unknown (null): never a path, and
        // never a retry.
        const reply = self.shellHelper(&asked, a, op, session, .publish, first.cwd, name) catch |err| {
            if (op.publish_started) return null;
            return err;
        };
        const path = switch (reply) {
            .ok => |found| found orelse return null,
            .refused => |code| {
                // FileExists: the helper removed this upload's copy; the entry there stays.
                if (std.mem.eql(u8, code, "FileExists")) {
                    op.stage_made = false;
                    return error.FileExists;
                }
                if (std.mem.eql(u8, code, "TargetChanged")) return error.TargetChanged;
                if (std.mem.eql(u8, code, "Unsupported")) return error.Unsupported;
                if (std.mem.eql(u8, code, "StageMissing") or std.mem.eql(u8, code, "StageNotOurs") or
                    std.mem.eql(u8, code, "BadName") or std.mem.eql(u8, code, "PublishFailed")) return error.HelperFailed;
                return null;
            },
            .invalid => return null,
        };
        // Only the item, at its name, in the measured directory is typed: a path the
        // helper confirms elsewhere is not vouched for.
        if (!shell_upload.plainPath(path) or !std.mem.eql(u8, path, published)) return null;
        op.stage_made = false;
        // Published. Whatever ends the typing now, the app hears where it is.
        const typed = op.folder == null and self.shellType(&asked, a, op, session, block, first, path);
        return try (shell_upload.Answer{ .status = if (typed) .ok else .saved, .path = path }).json(self.gpa);
    }

    /// Types the quoted `path` into the terminal, without Enter, while the pane is still
    /// the one the app chose and its shell the one measured: the generation, a fresh
    /// `terminal.process`, nothing queued to type, and no cancel. False unless the server
    /// confirms every byte.
    fn shellType(self: *Core, asked: *Ask, a: Allocator, op: *ShellUploadOp, session: []const u8, block: []const u8, first: shell_upload.Target, path: []const u8) bool {
        const now = self.shellTarget(asked, a, op, session, block) catch return false;
        if (!first.matches(now)) return false;
        op.checkTarget() catch return false;
        const entry = self.shownEntry(block) orelse return false;
        if (entry.write_inflight or entry.input.items.len != 0) return false;
        const text = shell_upload.shellQuote(self.gpa, path, first.name) catch return false;
        defer self.gpa.free(text);
        self.shellEffect(asked, op, protocol.methods.terminalWrite, protocol.terminalWrite(self.gpa, session, block, text) catch return false, true) catch return false;
        const value = shellPayload(a, asked.payload) catch return false;
        const written = model.get(value, "bytes_written") orelse return false;
        return written == .integer and written.integer == @as(i64, @intCast(text.len));
    }

    // ------------------------------------------------------------ host delivery

    /// Republish a complete baseline, even when the model has not changed. Like other
    /// core calls, this must not be made synchronously from a host callback.
    pub fn requestState(self: *Core) void {
        self.lock.lock();
        defer self.release();
        self.full_from_seq = self.state_seq + 1;
        self.dirty = true;
    }

    /// Unlock `lock`, then deliver what was collected under it: errors, a new
    /// reconnect token, and any new state. Compare states in delivery order.
    fn release(self: *Core) void {
        const state = if (self.dirty and !self.quit) blk: {
            pane.Trace.begin("Core.stateSnapshot");
            defer pane.Trace.end();
            break :blk self.stateSnapshot() catch null;
        } else null;
        if (state != null) {
            self.dirty = false;
            self.state_seq += 1;
        }
        const seq = self.state_seq;
        const full_from = self.full_from_seq;
        var notes = self.notes;
        self.notes = .empty;
        const deliver = !self.quit;
        self.lock.unlock();

        defer self.freeNotes(&notes);
        if (!deliver or (state == null and notes.items.len == 0)) return;

        // The call of a request the host did not take, with its answer, once `host_lock` is
        // free again.
        var untaken: ?struct { call: []const u8, refusal: url_open.Refusal } = null;
        defer if (untaken) |u| self.urlUntaken(u.call, u.refusal);
        // The same for a question.
        var prompt_untaken: ?[]const u8 = null;
        defer if (prompt_untaken) |call| self.promptUntaken(call);
        self.host_lock.lock();
        defer self.host_lock.unlock();
        const host = self.host;
        for (notes.items) |note| switch (note) {
            .pane_report => |r| if (host.onPaneReport) |callback| callback(host.ctx, r),
            .pane_write => |w| if (host.onPaneWrite) |callback| callback(host.ctx, w.text[0..w.tag_len], w.result, w.text[w.tag_len..]),
            .pane_screen => |s| if (host.onPaneScreen) |callback| callback(host.ctx, s.text[0..s.tag_len], s.text[s.tag_len..]),
            .created => |c| if (host.onCreated) |callback| callback(host.ctx, c.text[0..c.session_len], c.text[c.session_len..], c.tag),
            .token => |t| host.onReconnectToken(host.ctx, t.address, t.token),
            .err => |e| host.onError(host.ctx, e.code, e.message, e.fix, e.hop),
            .url_open => |u| if (host.onUrlOpen) |callback| {
                if (!callback(host.ctx, u.text[u.call_len..])) untaken = .{ .call = u.text[0..u.call_len], .refusal = url_open.untaken };
            },
            .action => |a| if (host.onAction) |callback| {
                if (!callback(host.ctx, a.text[a.call_len..])) untaken = .{ .call = a.text[0..a.call_len], .refusal = client_actions.untaken };
            },
            .prompt => |p| if (host.onPrompt) |callback| {
                if (!callback(host.ctx, p.text[p.call_len..]) and p.ask) prompt_untaken = p.text[0..p.call_len];
            },
        };
        if (state) |snapshot| self.publishState(snapshot, seq, full_from);
    }

    /// Consumes snapshot under host_lock. Generation counts publications, not captures.
    fn publishState(self: *Core, snapshot: model.StateSnapshot, seq: u64, full_from: u64) void {
        pane.Trace.begin("Core.publishState");
        defer pane.Trace.end();
        if (seq <= self.delivered_seq) return snapshot.deinit(self.gpa);
        const force_full = full_from > self.delivered_seq;
        self.delivered_seq = seq;
        var patch: ?[]const u8 = null;
        if (self.last_state) |last| {
            if (!force_full) {
                // A full snapshot is already available if the scratch buffer cannot grow.
                const changed = (snapshot.delta(last, self.gpa, &self.patch_buf) catch snapshot.text) orelse
                    return snapshot.deinit(self.gpa);
                if (changed.ptr != snapshot.text.ptr) patch = changed;
            }
            last.deinit(self.gpa);
        }
        self.last_state = snapshot;
        self.state_gen += 1;
        self.host.onState(self.host.ctx, self.state_gen, snapshot.text, patch);
    }

    fn stateSnapshot(self: *Core) !model.StateSnapshot {
        var arena: std.heap.ArenaAllocator = .init(self.gpa);
        defer arena.deinit();
        const a = arena.allocator();
        // Each session with the view the core holds for it.
        const sessions = try a.alloc(model.Session, self.sessions.items.len);
        for (self.sessions.items, sessions) |s, *out| out.* = .{ .id = s.id, .label = s.label, .view = self.viewOf(s.id) };
        const forwards = try a.alloc(model.ForwardInfo, self.forwards.items.len);
        for (self.forwards.items, forwards) |f, *out| out.* = .{
            .id = forwardId(f.number, try a.create([28]u8)),
            .host = f.host,
            .port = f.port,
            .local_port = f.local_port,
            .connections = f.connections,
            .gone = f.gone,
            .callback_host = if (f.callback == null) null else if (f.other_listener != null) "localhost" else f.host,
            .rex_host = f.rex_host,
            .server = if (f.server.len != 0) f.server else null,
        };
        var leads: std.StringHashMapUnmanaged(model.BlockInfo) = .empty;
        // The selected session's minimized panes are named from theirs (#233), the followed
        // sessions' other panes by what they run (#226).
        for ([_]*const std.StringHashMapUnmanaged(*Lead){ &self.stashed, &self.leads, &self.beside }) |map| {
            var it = map.valueIterator();
            while (it.next()) |l| try leads.put(a, l.*.id, .{
                .title = l.*.title,
                .program = l.*.program,
                .agent = l.*.agent,
                .process_glyph = l.*.process_glyph,
                .tab_report = l.*.tab_report,
                .cwd = l.*.cwd,
                .resume_record = l.*.resume_record,
                .activity = l.*.activity,
                .since = l.*.since,
                .at_prompt = l.*.at_prompt,
            });
        }
        return model.stateSnapshot(self.gpa, .{
            .status = self.status,
            .server = self.server,
            .account = self.account,
            .can_transfer_window = self.ready and self.canTransferWindow(),
            .can_new_floating = self.ready and self.new_layer_offered == true,
            .can_clear_terminal = self.ready and self.can_clear_terminal,
            .can_reset_terminal = self.ready and self.can_reset_terminal,
            .can_upload_to_shell_folder = self.ready and self.can_upload_to_shell_folder,
            .confirmed_close_id = self.last_close_confirmed,
            .balance_notice_id = self.balance_notice,
            .undo_close_id = self.undoCloseId(),
            .settled_close_id = if (self.pending_closes.items.len == 0) self.last_close_sent else 0,
            .server_version = if (self.status == .connected and self.ready and self.server_version.len > 0) self.server_version else null,
            .control_api_revision = if (self.status == .connected and self.ready) self.control_api_revision else null,
            .server_commit = if (self.status == .connected and self.ready and self.server_commit.len > 0) self.server_commit else null,
            .server_platform = if (self.status == .connected and self.ready and self.server_platform.len > 0) self.server_platform else null,
            .server_api_revision = if (self.status == .connected and self.ready) self.server_api_revision else null,
            .server_host_id = if (self.status == .connected and self.ready and self.server_host_id.len > 0) self.server_host_id else null,
            .server_instance_id = if (self.status == .connected and self.ready) self.server_instance_id else null,
            .sessions = sessions,
            .session = self.selected,
            .view = try self.drawnView(a),
            .blocks = &self.blocks,
            .leads = &leads,
            .pane_watches = if (self.pane_watches) |watches| watches.targets.value else &.{},
            .forwards = forwards,
        });
    }

    fn freeNotes(self: *Core, notes: *std.ArrayList(Note)) void {
        const gpa = self.gpa;
        for (notes.items) |note| switch (note) {
            .pane_report => |r| gpa.free(r),
            .pane_write => |w| gpa.free(w.text),
            .pane_screen => |s| gpa.free(s.text),
            .created => |c| gpa.free(c.text),
            .token => |t| {
                gpa.free(t.address);
                gpa.free(t.token);
            },
            .err => |e| {
                gpa.free(e.code);
                gpa.free(e.message);
                gpa.free(e.fix);
                gpa.free(e.hop);
            },
            .url_open => |u| gpa.free(u.text),
            .action => |a| gpa.free(a.text),
            .prompt => |p| gpa.free(p.text),
        };
        notes.deinit(gpa);
        notes.* = .empty;
    }

    fn noteError(self: *Core, code: []const u8, message: []const u8) void {
        self.noteFailure(code, message, "", "");
    }

    /// `noteError` with the command that fixes it ("" for none), and the login of the jump host the SSH failure
    /// was at ("" for none; #887).
    fn noteFailure(self: *Core, code: []const u8, message: []const u8, fix: []const u8, hop: []const u8) void {
        const gpa = self.gpa;
        const code_copy = gpa.dupe(u8, code) catch return;
        const message_copy = gpa.dupe(u8, message) catch {
            gpa.free(code_copy);
            return;
        };
        const fix_copy = gpa.dupe(u8, fix) catch {
            gpa.free(code_copy);
            gpa.free(message_copy);
            return;
        };
        const hop_copy = gpa.dupe(u8, hop) catch {
            gpa.free(code_copy);
            gpa.free(message_copy);
            gpa.free(fix_copy);
            return;
        };
        self.notes.append(gpa, .{ .err = .{ .code = code_copy, .message = message_copy, .fix = fix_copy, .hop = hop_copy } }) catch {
            gpa.free(code_copy);
            gpa.free(message_copy);
            gpa.free(fix_copy);
            gpa.free(hop_copy);
        };
    }

    fn noteResponseError(self: *Core, e: protocol.ResponseError) void {
        self.noteError(e.code, e.message);
    }

    // ---------------------------------------------------------------- settings

    fn applySetting(self: *Core, name: []const u8, value: json.Value) void {
        if (std.mem.eql(u8, name, "fontSize")) {
            const sp = model.num(value) orelse return;
            if (!std.math.isFinite(sp) or sp <= 0) return;
            self.font_sp = @floatCast(std.math.clamp(sp, 4, 96));
            var it = self.entries.valueIterator();
            while (it.next()) |entry| {
                entry.*.pane.setFontSizePx(self.font_sp * self.px_per_sp);
                self.sizeStep(entry.*, .fit);
            }
        } else if (std.mem.eql(u8, name, "display")) {
            // The display's scale changed while the app ran (Display size, Font size): px per sp
            // and the pane padding in px change together, and every pane is fitted once.
            if (value != .object) return;
            const scale = model.num(value.object.get("pxPerSp")) orelse return;
            const px = model.num(value.object.get("panePaddingPx")) orelse return;
            if (!std.math.isFinite(scale) or scale <= 0 or !std.math.isFinite(px) or px < 0) return;
            self.px_per_sp = @floatCast(scale);
            self.pad_px = @floatCast(px);
            var it = self.entries.valueIterator();
            while (it.next()) |entry| {
                entry.*.pane.setFontSizePx(self.font_sp * self.px_per_sp);
                entry.*.pane.setPaddingPx(self.pad_px);
                self.sizeStep(entry.*, .fit);
            }
        } else if (std.mem.eql(u8, name, "fontLineHeight")) {
            // Sent after the host switched fonts: every pane redraws its glyphs.
            const em = model.num(value) orelse return;
            if (!std.math.isFinite(em) or em <= 0) return;
            self.line_height = @floatCast(em);
            var it = self.entries.valueIterator();
            while (it.next()) |entry| {
                entry.*.pane.setFont(self.line_height);
                self.sizeStep(entry.*, .fit);
            }
        } else if (std.mem.eql(u8, name, "textContrast")) {
            // Every pane draws its rows again: the colours they were built with depend on it (#653).
            const on = model.boolean(value) orelse return;
            self.text_contrast = on;
            var it = self.entries.valueIterator();
            while (it.next()) |entry| entry.*.pane.setTextContrast(on);
        } else if (std.mem.eql(u8, name, "boldBright")) {
            // Every pane draws its rows again: which colour a bold cell is drawn in depends on it
            // (#908). A string that is none of the four keeps the value the panes were given last.
            const mode = std.meta.stringToEnum(pane.BoldBright, model.str(value) orelse return) orelse return;
            self.bold_bright = mode;
            var it = self.entries.valueIterator();
            while (it.next()) |entry| entry.*.pane.setBoldBright(mode);
        } else if (std.mem.eql(u8, name, "terminalPalette")) {
            // Only an explicit empty array clears the override.
            if (value != .array) return;
            const items = value.array.items;
            const next = if (items.len == 0) null else parseTerminalPalette(items) orelse return;
            var it = self.entries.valueIterator();
            while (it.next()) |entry| entry.*.pane.setTerminalPalette(next);
            if (std.meta.eql(self.terminal_palette, next)) return;
            self.terminal_palette = next;
            self.palette_generation +%= 1;
            // Every block is told the new colors, or the theme Rex had for it again (#1158).
            it = self.entries.valueIterator();
            while (it.next()) |entry| self.syncTheme(entry.*);
        } else if (std.mem.eql(u8, name, "terminalLooks")) {
            // The look of the Light and of the Dark slot (#1158), an empty array where a slot
            // holds Server colors. Anything else keeps what the panes were given last.
            if (value != .array or value.array.items.len != 2) return;
            var looks: [2]?pane.TerminalPalette = .{ null, null };
            for (value.array.items, &looks) |item, *look| {
                if (item != .array) return;
                look.* = if (item.array.items.len == 0) null else parseTerminalPalette(item.array.items) orelse return;
            }
            if (std.meta.eql(self.device_looks, looks)) return;
            self.device_looks = looks;
            var looks_at = self.entries.valueIterator();
            while (looks_at.next()) |entry| entry.*.pane.setDeviceLooks(looks);
        } else if (std.mem.eql(u8, name, "searchColors")) {
            // Colours for search match highlights and the active match (#911). Every pane draws
            // its rows again when they change; an absent object or any malformed colour keeps
            // what the panes were given last.
            if (value != .object) return;
            const highlight = parseHexColor(model.str(model.get(value, "highlight")) orelse return) orelse return;
            const on_highlight = parseHexColor(model.str(model.get(value, "onHighlight")) orelse return) orelse return;
            const active = parseHexColor(model.str(model.get(value, "active")) orelse return) orelse return;
            const on_active = parseHexColor(model.str(model.get(value, "onActive")) orelse return) orelse return;
            self.search_colors = .{
                .highlight = highlight,
                .on_highlight = on_highlight,
                .active = active,
                .on_active = on_active,
            };
            var it = self.entries.valueIterator();
            while (it.next()) |entry| entry.*.pane.setSearchColors(self.search_colors);
        } else if (std.mem.eql(u8, name, "cursor")) {
            // Appearance › Cursor shape, Force style and the cursor's thickness, corners and
            // gliding (#652, #906): every pane draws it from its next frame. The three look
            // fields are optional, so an older app's {style, force} still applies; a value that
            // is absent or unusable keeps what the panes were given last.
            const style = std.meta.stringToEnum(pane.CursorStyle, model.str(model.get(value, "style")) orelse return) orelse return;
            const force = model.boolean(model.get(value, "force")) orelse return;
            self.cursor_style = style;
            self.cursor_force = force;
            if (model.num(model.get(value, "thickness"))) |raw| {
                // A fraction of the cell; a value outside 5%–100% is taken as the nearest end, so
                // the cursor stays visible. A number that is not finite proves nothing and is ignored.
                if (std.math.isFinite(raw)) self.cursor_look.thickness = @floatCast(std.math.clamp(raw, 0.05, 1.0));
            }
            if (model.boolean(model.get(value, "rounded"))) |on| self.cursor_look.rounded = on;
            if (model.boolean(model.get(value, "smooth"))) |on| self.cursor_look.smooth = on;
            var it = self.entries.valueIterator();
            while (it.next()) |entry| {
                entry.*.pane.setCursorStyle(style, force);
                entry.*.pane.setCursorLook(self.cursor_look);
            }
        } else if (std.mem.eql(u8, name, "remoteControl")) {
            // Off, nothing is declared again, and each request from here on is answered
            // `not_supported`: the server keeps a declared list until the client ends.
            self.remote_control = model.boolean(value) orelse return;
            self.declareActions();
            if (!self.remote_control) {
                if (self.callback_consent != null) self.urlOpened(self.url_call.?, "off", "");
                self.cancelKeptCallback(url_open.outcome(.callback, "off", "").?);
                for (self.forwards.items) |fwd| if (fwd.callback != null) {
                    fwd.callback_until = 0;
                    fwd.gone = true;
                };
            }
            // A question the phone shows leaves it: the other apps keep showing it.
            if (!self.remote_control) if (self.prompt_open) |open| {
                self.refusePrompt(open.call, script_prompt.turned_off);
                self.closePrompt();
            };
        } else if (std.mem.eql(u8, name, "programCopy")) {
            self.program_copy = model.boolean(value) orelse return;
            if (!self.program_copy) self.dropClipboardRead();
        } else if (std.mem.eql(u8, name, "onScreen")) {
            // Velo came to the phone's screen or left it (#559). Coming there over a link that is
            // up, the core sends a mark: what the server sent while Velo was away is read before
            // the mark's answer, and a request among it is refused (`UrlOpen.Gate`).
            const shown = model.boolean(value) orelse return;
            if (!shown) {
                self.services.pause();
                self.lock.signal();
            }
            if (self.url_gate.screen(shown, self.ready)) |mark| self.sendScreenMark(mark);
            // Velo left with a request unfinished, which the core keeps or the person is asked
            // about: the one behind it in the server's line is made once it ends, and was asked
            // while Velo was away (#563).
            if (!shown and (self.url_kept != null or self.url_call != null)) {
                self.url_gate.left(self.url_seq);
                self.cancelKeptCallback(words(url_open.action).away);
            }
        } else if (std.mem.eql(u8, name, "autoBalanceSplits")) {
            // Balance a tab after a split or a close made on this phone (#666). Off, the
            // splits and closes on their way are balanced no more.
            self.balance_after = model.boolean(value) orelse return;
            if (!self.balance_after) self.forgetBalance();
        } else if (std.mem.eql(u8, name, "undoCloseSecs")) {
            // How long the next close is held for an undo (#793). The server reads 0 to 600
            // seconds; Off decodes to 0 and asks it for no hold. A close already kept keeps
            // the hold it was sent with.
            const secs = model.int(value) orelse return;
            if (secs < 0 or secs > 600) return;
            self.undo_close_secs = @intCast(secs);
        } else if (std.mem.eql(u8, name, "newSessionFolder")) {
            // Where the next session made here starts (#1335), "" for the server's own choice.
            const folder = self.gpa.dupe(u8, model.str(value) orelse return) catch return;
            self.gpa.free(self.new_session_folder);
            self.new_session_folder = folder;
        }
    }

    /// Packed RGB integers in role order, then ANSI 0 through 15.
    fn parseTerminalPalette(items: []const json.Value) ?pane.TerminalPalette {
        var colors: [20][3]u8 = undefined;
        if (items.len != colors.len) return null;
        for (items, &colors) |item, *color| {
            if (item != .integer) return null;
            const value = std.math.cast(u24, item.integer) orelse return null;
            color.* = .{ @truncate(value >> 16), @truncate(value >> 8), @truncate(value) };
        }
        return .{
            .foreground = colors[0],
            .background = colors[1],
            .cursor = colors[2],
            .selection = colors[3],
            .ansi = colors[4..].*,
        };
    }

    /// `#rrggbb` to RGB bytes; null for anything else.
    fn parseHexColor(text: []const u8) ?[3]u8 {
        if (text.len != 7 or text[0] != '#') return null;
        var rgb: [3]u8 = undefined;
        for (&rgb, 0..) |*channel, i| {
            const hi = std.fmt.charToDigit(text[1 + i * 2], 16) catch return null;
            const lo = std.fmt.charToDigit(text[2 + i * 2], 16) catch return null;
            channel.* = hi << 4 | lo;
        }
        return rgb;
    }

    // ------------------------------------------------------------- connection

    /// Nothing to connect to.
    fn clearTarget(self: *Core) void {
        const gpa = self.gpa;
        gpa.free(self.server);
        if (self.reached) |reached| gpa.free(reached);
        if (self.token) |t| gpa.free(t);
        self.server = &.{};
        self.reached = null;
        self.token = null;
    }

    /// Replace the server to connect to: `locator`, trimmed, with the tokens the app kept
    /// for it (`Tokens.zig`). Where an earlier control connection reached is forgotten.
    fn setTarget(self: *Core, locator: []const u8, tokens: ?[]const u8) bool {
        const gpa = self.gpa;
        const trimmed = std.mem.trim(u8, locator, " \t\r\n");
        const server_copy = gpa.dupe(u8, trimmed) catch return false;
        const token_copy: ?[]u8 = if (tokens) |t| (if (t.len == 0) null else gpa.dupe(u8, t) catch {
            gpa.free(server_copy);
            return false;
        }) else null;
        gpa.free(self.server);
        if (self.reached) |reached| gpa.free(reached);
        if (self.token) |t| gpa.free(t);
        self.server = server_copy;
        self.reached = null;
        self.token = token_copy;
        return true;
    }

    const Outcome = enum {
        /// connect/disconnect/destroy took over.
        replaced,
        /// Never reached a bootstrap on this connection.
        failed,
        /// Dropped after a successful bootstrap.
        dropped,
        /// Never reached a bootstrap, for a reason retrying cannot fix
        /// (`permanentFailure`): wait for connect instead.
        stopped,
    };

    fn controlMain(self: *Core) void {
        pane.Trace.nameThread("velo-control", "");
        const gpa = self.gpa;
        var attempt: u32 = 0;
        while (true) {
            self.lock.lock();
            while (!self.quit and self.server.len == 0) self.lock.wait();
            if (self.quit) {
                self.lock.unlock();
                return;
            }
            const epoch = self.epoch;
            const locator = gpa.dupe(u8, self.server) catch null;
            const token: ?[]u8 = if (self.token) |t| gpa.dupe(u8, t) catch null else null;
            self.lock.unlock();
            defer if (token) |t| gpa.free(t);
            defer if (locator) |l| gpa.free(l);

            const outcome: Outcome = if (locator) |l| self.runConnection(epoch, l, token) else .failed;

            self.lock.lock();
            if (self.quit) {
                self.lock.unlock();
                return;
            }
            if (outcome == .replaced or self.epoch != epoch) {
                attempt = 0;
                self.wake_pending = false;
                self.release();
                continue;
            }
            if (outcome == .stopped) {
                // `connectFailedAs` stopped the core with its note (same epoch, so it did):
                // no backoff and no data stream until connect (Reconnect), disconnect or
                // destroy changes the epoch.
                std.debug.assert(self.stopped == epoch);
                self.release();
                self.lock.lock();
                while (!self.quit and self.epoch == epoch) self.lock.wait();
                self.lock.unlock();
                attempt = 0;
                continue;
            }
            if (outcome == .dropped) {
                attempt = 0;
                // The connection had reached its bootstrap: a wake remembered under it has
                // nothing left to start over (#801).
                self.wake_pending = false;
            }
            self.status = if (self.ever_connected) .reconnecting else .@"error";
            self.dirty = true;
            self.release();

            // A wake that came while this failure's dial was in progress, too late to end a
            // wait, was remembered: the tries start over from the first gap (#801). A wake
            // from here on is taken by `sleep` itself.
            self.lock.lock();
            const woke_dialing = self.wake_pending;
            self.wake_pending = false;
            self.lock.unlock();
            if (woke_dialing) attempt = 0;

            const delay = backoffMs(attempt);
            attempt +|= 1;
            // A connect (Reconnect), a disconnect, destroy or a wake ended the wait: the tries
            // start over from the first gap (#801), as they do when one ends a dial in progress.
            if (self.sleep(epoch, delay)) attempt = 0;
        }
    }

    /// Wait `ms`. True when connect, disconnect, destroy or `wakeBetweenTries` ended the wait first.
    fn sleep(self: *Core, epoch: u64, ms: u32) bool {
        const deadline = ds.nowMs(self.io) + ms;
        self.lock.lock();
        defer self.lock.unlock();
        self.in_backoff = true;
        // The wait takes a wake over from here, so one remembered before it is dropped (#801).
        self.wake_pending = false;
        while (!self.quit and self.epoch == epoch and !self.woken) {
            const now = ds.nowMs(self.io);
            if (now >= deadline) break;
            ds.timedWait(&self.lock, @intCast(@min(deadline - now, 1000)));
        }
        self.in_backoff = false;
        const woken = self.woken;
        self.woken = false;
        return woken or self.quit or self.epoch != epoch;
    }

    /// The app came to the foreground (#801): a control thread waiting between two tries dials now,
    /// and the tries after it start over from the first gap. Nothing else is touched: a dial in
    /// progress, a connected link, a login stopped on a failure retrying cannot fix and a stream's
    /// own wait are left as they are, and no epoch, status or note changes, so no login is
    /// replaced and no SSH notice is cleared. A wake that comes while no wait is under way — while
    /// a dial is in progress, say — is remembered: from the failure that dial ends in, the tries
    /// start over from the first gap.
    pub fn wakeBetweenTries(self: *Core) void {
        self.lock.lock();
        defer self.lock.unlock();
        if (!self.in_backoff) {
            self.wake_pending = true;
            return;
        }
        self.woken = true;
        self.lock.signal();
    }

    fn runConnection(self: *Core, epoch: u64, locator: []const u8, tokens: ?[]const u8) Outcome {
        // Why an ssh connection failed, in the SSH pool's words (4 KiB, this thread's stack).
        var problem: SshProblem = .{};
        var reason_buf: [160]u8 = undefined;
        var reason: []const u8 = "";
        var greet = ControlGreet{ .core = self, .epoch = epoch, .tokens = tokens, .reason_buf = &reason_buf, .reason = &reason, .arena = .init(self.gpa) };
        defer greet.arena.deinit();
        // Until its welcome, the greeting can be ended from another thread (`endGreeting`).
        self.lock.lock();
        self.greeting = &greet;
        self.lock.unlock();
        defer {
            self.lock.lock();
            if (self.greeting == &greet) self.greeting = null;
            self.lock.unlock();
        }
        // The addresses of the locator, which the one reached points into until the connection ends.
        var found: reach.Addresses = .{};
        const reached = switch (reach.dial(self.gpa, self.io, locator, self.net, .{
            .ctx = &greet,
            .path = "/api/control",
            .subprotocol = protocol.control_protocol,
            .greet = ControlGreet.greet,
            .connected = ControlGreet.connected,
            .released = ControlGreet.released,
            .stopped = ControlGreet.stopped,
        }, &problem, &found)) {
            .reached => |reached| reached,
            .failed => |failure| {
                // A greeting that `destroy` or another `connect` ended says nothing of the server.
                self.lock.lock();
                const replaced = self.quit or self.epoch != epoch;
                self.lock.unlock();
                if (replaced) return .replaced;
                return self.connectRefused(epoch, failure, &problem, reason);
            },
        };
        // From here only this thread reaches the connection.
        greet.release(reached.ws);
        const ws = reached.ws;

        self.lock.lock();
        if (self.quit or self.epoch != epoch) {
            self.lock.unlock();
            ws.close();
            ws.deinit();
            return .replaced;
        }
        // From here the data paths dial the address that answered, and the tickets this
        // connection answers name it. Without memory for the address the connection is not
        // served: its tickets would go with another address.
        self.setReached(reached.address) catch {
            self.lock.unlock();
            ws.close();
            ws.deinit();
            self.connectFailed(epoch, "out of memory");
            return .failed;
        };
        self.ws = ws;
        self.lock.unlock();

        var writer: ?std.Thread = null;
        const got_ready = self.serve(ws, epoch, reached.address, greet.welcome, &writer, &reason_buf, &reason);

        self.lock.lock();
        self.linkEnded();
        const replaced = self.quit or self.epoch != epoch;
        if (got_ready and !replaced) {
            self.status = .reconnecting;
            self.dirty = true;
            self.noteFailure("link_interrupted", if (reason.len > 0) reason else "Connection closed", "", "");
        }
        self.lock.signal();
        self.release();

        ws.close();
        if (writer) |t| t.join();
        ws.deinit();

        if (replaced) return .replaced;
        if (got_ready) return .dropped;
        self.connectFailed(epoch, reason);
        return .failed;
    }

    fn connectFailed(self: *Core, epoch: u64, message: []const u8) void {
        self.connectFailedAs(epoch, "connect_failed", if (message.len > 0) message else "connection closed", "", "", false);
    }

    /// No address of the locator answered (`failure`): noted like a connection that never
    /// reached a bootstrap, in the SSH pool's words when it explained the failure. A
    /// greeting that failed says why in `reason`. Otherwise the failure that says how far
    /// its address got is told in those words (`reach.Failure.sentence`), as a timeout that
    /// no longer looks the same wherever it ran out (#798).
    fn connectRefused(self: *Core, epoch: u64, failure: reach.Failure, problem: *const SshProblem, reason: []const u8) Outcome {
        if (problem.code().len > 0) {
            // A failure that stops the core is noted even after a first connection:
            // nothing would report it later.
            const stop = permanentFailure(problem.code());
            self.connectFailedAs(epoch, problem.code(), problem.sentence(), problem.fix(), problem.hop(), stop);
            return if (stop) .stopped else .failed;
        }
        const err = failure.err;
        var buf: [ws_mod.Refusal.max_body + 128]u8 = undefined;
        const message = if (failure.in_greet and err != error.Timeout)
            reason
        else if (err == error.UpgradeRejected)
            upgradeRefusal(&buf, failure.http_status, failure.refusal.body())
        else if (err == error.NameTooLong)
            // Only a Unix socket path gives it (`UnixAddress.init`).
            socket_path_too_long
        else
            failure.sentence(&buf) orelse std.fmt.bufPrint(&buf, "could not reach the server ({s})", .{@errorName(err)}) catch "could not reach the server";
        self.connectFailed(epoch, message);
        return .failed;
    }

    /// The note of a connection that never reached a bootstrap, with its own code and fix:
    /// only before the first bootstrap for this server, unless `stop`. With `stop` (a
    /// failure retrying cannot fix) the core stops (`stopped`) in the same step, before
    /// `onError` runs: a data stream that dials during the callback would start a new login.
    fn connectFailedAs(self: *Core, epoch: u64, code: []const u8, message: []const u8, fix: []const u8, hop: []const u8, stop: bool) void {
        self.lock.lock();
        if (!self.quit and self.epoch == epoch) {
            if (stop) {
                self.stopped = epoch;
                self.status = .@"error";
                self.dirty = true;
            }
            if (stop or !self.ever_connected) self.noteFailure(code, message, fix, hop);
        }
        self.release();
    }

    /// Bootstrap, then the receive loop, on the control connection that answered `hello`
    /// with `welcome` from `address`. Returns whether the connection reached a successful
    /// bootstrap; `reason` says why it ended.
    fn serve(
        self: *Core,
        ws: *WebSocket,
        epoch: u64,
        address: []const u8,
        welcome: ControlGreet.Welcome,
        writer: *?std.Thread,
        reason_buf: *[160]u8,
        reason: *[]const u8,
    ) bool {
        const gpa = self.gpa;
        var arena: std.heap.ArenaAllocator = .init(gpa);
        defer arena.deinit();

        // Bootstrap is the first request; the writer thread starts after it is sent.
        self.lock.lock();
        if (self.quit or self.epoch != epoch) {
            self.lock.unlock();
            return false;
        }
        self.setClient(welcome.client_id, welcome.api_revision);
        if (welcome.reconnect_token.len > 0) self.storeToken(address, welcome.reconnect_token);
        const id = self.next_id;
        self.next_id += 1;
        const request: ?[]u8 = blk: {
            const wanted = self.bootstrapWanted(gpa) catch break :blk null;
            defer wanted.deinit(gpa);
            const payload = protocol.bootstrap(gpa, wanted) catch break :blk null;
            defer gpa.free(payload);
            const text = protocol.request(gpa, id, protocol.methods.bootstrap, payload) catch break :blk null;
            self.pending.put(gpa, id, .bootstrap) catch {
                gpa.free(text);
                break :blk null;
            };
            break :blk text;
        };
        self.release();
        const text = request orelse return false;
        defer gpa.free(text);
        ws.sendText(text) catch |err| {
            reason.* = @errorName(err);
            return false;
        };

        self.lock.lock();
        self.link_up = true;
        self.last_rx_ms = ds.nowMs(self.io);
        self.probed = false;
        self.lock.unlock();
        writer.* = std.Thread.spawn(.{}, writerMain, .{ self, ws }) catch {
            reason.* = "out of threads";
            return false;
        };

        var got_ready = false;
        while (true) {
            const message = (ws.recv() catch |err| {
                reason.* = @errorName(err);
                return got_ready;
            }) orelse {
                reason.* = closeReason(ws, reason_buf);
                return got_ready;
            };
            if (message.opcode != .text) continue;
            _ = arena.reset(.{ .retain_with_limit = 1024 * 1024 });
            // A message this client cannot read is skipped, like an unknown type.
            const incoming = protocol.parse(arena.allocator(), message.data) catch continue;

            self.lock.lock();
            if (self.quit or self.epoch != epoch) {
                self.lock.unlock();
                return got_ready;
            }
            self.heard(incoming, &arena);
            got_ready = got_ready or self.ready;
            const drop = self.drop_link;
            if (drop) {
                const n = @min(self.drop_reason.len, reason_buf.len);
                @memcpy(reason_buf[0..n], self.drop_reason[0..n]);
                reason.* = reason_buf[0..n];
            }
            self.release();
            if (drop) return got_ready;
        }
    }

    fn closeReason(ws: *WebSocket, buf: *[160]u8) []const u8 {
        if (ws.close_code == 0) return "connection closed";
        return std.fmt.bufPrint(buf, "closed by the server ({d} {s})", .{ ws.close_code, ws.close_reason }) catch "closed by the server";
    }

    /// Keep the token `address` issued for the connections to come (`Tokens.zig`), and
    /// hand it to the host for that address.
    fn storeToken(self: *Core, address: []const u8, token: []const u8) void {
        const gpa = self.gpa;
        if (tokens_mod.with(gpa, self.token, address, token) catch null) |text| {
            if (self.token) |t| gpa.free(t);
            self.token = text;
        }
        const note = gpa.dupe(u8, token) catch return;
        const from = gpa.dupe(u8, address) catch {
            gpa.free(note);
            return;
        };
        self.notes.append(gpa, .{ .token = .{ .address = from, .token = note } }) catch {
            gpa.free(from);
            gpa.free(note);
        };
    }

    /// The control connection reached `address`: the data paths dial it from now on, and
    /// the tickets it answers name it.
    fn setReached(self: *Core, address: []const u8) Allocator.Error!void {
        const copy = try self.gpa.dupe(u8, address);
        if (self.reached) |old| self.gpa.free(old);
        self.reached = copy;
    }

    /// End the greeting in progress (`runConnection`, before its welcome): its socket is
    /// shut down, so the wait for the welcome ends at once. With `lock` held.
    fn endGreeting(self: *Core) void {
        const greet = self.greeting orelse return;
        greet.hold.lock();
        if (greet.ws) |ws| if (ws.conn) |conn| conn.shutdown();
        greet.hold.unlock();
    }

    /// Sends queued requests so that API calls never block on the socket, and watches
    /// for a link that went silent.
    fn writerMain(self: *Core, ws: *WebSocket) void {
        pane.Trace.nameThread("velo-writer", "");
        const gpa = self.gpa;
        while (true) {
            self.lock.lock();
            while (self.link_up and self.outbox.items.len == 0) {
                if (self.takeComposerFrame() orelse self.takeShellEffectFrame()) |frame| {
                    self.lock.unlock();
                    defer gpa.free(frame);
                    ws.sendText(frame) catch {
                        dropLink(ws);
                        return;
                    };
                    self.lock.lock();
                    continue;
                }
                switch (self.watchLink(ds.nowMs(self.io))) {
                    .drop => {
                        self.lock.unlock();
                        dropLink(ws);
                        return;
                    },
                    .sent => continue,
                    .deliver => {
                        // As a core call does; then look again.
                        self.release();
                        self.lock.lock();
                    },
                    .wait => |next| ds.timedWait(&self.lock, @intCast(next)),
                }
            }
            if (!self.link_up) {
                self.lock.unlock();
                return;
            }
            var batch = self.outbox;
            self.outbox = .empty;
            self.lock.unlock();

            var failed = false;
            for (batch.items) |text| {
                if (!failed) ws.sendText(text) catch {
                    failed = true;
                };
                gpa.free(text);
            }
            batch.deinit(gpa);
            if (failed) {
                dropLink(ws);
                return;
            }
        }
    }

    /// The writer's turn with nothing to send at `now`, under `lock`: drop a link that went
    /// silent, ask a quiet one for the list, give up the requests whose answers are lost, or
    /// say how long to wait.
    pub fn watchLink(self: *Core, now: i64) Watch {
        const quiet = now - self.last_rx_ms;
        if (quiet >= link_dead_ms) return .drop;
        // Do not let new typing race an unacknowledged path write. If it never answers,
        // reconnect without replaying it or the keys held behind it.
        if (self.shell_path_write) |held| if (held.sent and now >= held.deadline) return .drop;
        // The hold on a kept close is over and nothing said so (#631): said now, once.
        if (self.undoHoldOver(now)) return .deliver;
        // The server stopped waiting for the question the app shows: it closes, once.
        if (self.promptOver(now)) return .deliver;
        if (self.heldInputOver(now)) return .deliver;
        if (quiet >= link_probe_ms and self.ready and !self.probed) {
            self.probed = true;
            self.requestList();
            return .sent;
        }
        if (self.loseAwaited(now)) return .deliver;
        if (self.loseAsked(now)) return .deliver;
        if (self.loseFloating(now)) return .deliver;
        if (self.probeAwaited(now)) return .sent;
        var next = if (quiet < link_probe_ms and self.ready) link_probe_ms - quiet else link_dead_ms - quiet;
        if (self.shell_path_write) |held| if (held.sent) {
            next = @min(next, held.deadline - now);
        };
        // And until the hold on a kept close ends, for the writer to wake once.
        if (self.undoHoldLeft(now)) |left| next = @min(next, left);
        // And until the question the app shows is over.
        if (self.prompt_open) |open| if (script_prompt.left(open, now)) |left| {
            next = @min(next, left);
        };
        // Only while a request is awaited: at its time, and once the server read it.
        if (self.awaitedLostIn(now)) |left| next = @min(next, left);
        // And while a layer's box is on its way: the state draws it until its answer is lost (#675).
        if (self.askedLostIn(now)) |left| next = @min(next, left);
        // And while a float is on its way: the state may draw the pane torn off until then (#680).
        if (self.floatLostIn(now)) |left| next = @min(next, left);
        // And while input waits for a new tab (#1353).
        if (self.held_input) |*held| next = @min(next, held.left(now));
        return .{ .wait = next };
    }

    /// Make the control thread's recv fail, which tears the link down. No close
    /// frame: the server keeps the client for a reconnect with the token.
    fn dropLink(ws: *WebSocket) void {
        if (ws.conn) |conn| conn.shutdown() else ws.close();
    }

    /// Forget everything tied to the control connection that just ended.
    fn clearLink(self: *Core) void {
        const gpa = self.gpa;
        self.forgetFocusTold();
        // No menu stands on a link that ended (#1394): one a thread waits for answers stale.
        self.rowMenuDrop();
        if (self.shell_path_write) |held| gpa.free(held.block);
        self.shell_path_write = null;
        // Before their entries go, and before the creates are set apart: a request that may
        // have made a split lost its answer with the link (#872).
        self.keepUnansweredSplits();
        // Before their entries go: the creates on their way lost their answer with the link, and
        // each goes once more on the next connection (#796).
        self.keepCreatesAgain();
        for (self.outbox.items) |text| gpa.free(text);
        self.outbox.clearRetainingCapacity();
        var it = self.pending.valueIterator();
        while (it.next()) |p| {
            switch (p.*) {
                // Nothing was written: the status check or the process check never answered.
                .pane_write_check, .pane_write_owner => |op| self.notePaneWrite(op.write.tag, .not_sent, "the connection to the server dropped"),
                // The server may or may not have run the write.
                .pane_write => |w| self.notePaneWrite(w.tag, .unconfirmed, "the connection to the server dropped"),
                .window_transferred => self.noteError("not_confirmed", "the connection dropped before the tab move was confirmed; check both sessions"),
                .pane_screen, .pane_screen_tail => |op| self.notePaneScreen(op.tag, ""),
                else => {},
            }
            freePending(gpa, p.*);
        }
        self.pending.clearRetainingCapacity();
        // The pane whose ports the app followed was asked for on this link (#799): its reads are gone with it.
        self.ports_watch.end(gpa);
        // The server answers for a client whose link dropped: the request the host holds has no call to answer.
        self.actions_declared = false;
        self.dropUrlCall();
        self.dropUrlKept();
        if (self.url_reply_held) |held| self.gpa.free(held);
        self.url_reply_held = null;
        self.dropClipboardRead();
        // The server takes this client out of the question it shows, and sends no end for it.
        self.closePrompt();
        self.url_gate.linkLost();
        self.event_seq = 0;
        self.gpa.free(self.server_version);
        self.server_version = &.{};
        self.gpa.free(self.server_commit);
        self.server_commit = &.{};
        self.gpa.free(self.server_platform);
        self.server_platform = &.{};
        self.gpa.free(self.server_host_id);
        self.server_host_id = &.{};
        self.server_said = false;
        if (self.server_instance_id) |id| self.gpa.free(id);
        self.server_instance_id = null;
        self.server_api_revision = null;
        self.control_api_revision = null;
        self.new_layer_offered = null;
        self.can_clear_terminal = false;
        self.can_reset_terminal = false;
        self.resume_records_offered = false;
        self.theme_offered = false;
        self.fs_upload_offered = false;
        self.shell_helper_offered = false;
        self.can_upload_to_shell_folder = false;
        self.forgetAllFloating();
        self.clearDockTab();
        self.forgetMove();
        // A new connection has an empty history of closes (#631).
        self.clearPendingCloses();
        self.endUndoClose();
        self.freeUndoShow();
        self.last_list_answer = 0;
        self.last_undo_shown = 0;
        // Their answers come no more, and the server may never have had them.
        self.forgetAllAsked();
        // Whether the server ran the splits and closes on their way is not known.
        self.forgetBalance();
        self.awaited.clearRetainingCapacity();
        self.terminal_alerts.reset(gpa);
        if (self.pane_watches) |watches| for (watches.items) |*w| w.reset(gpa);
        self.view_inflight = false;
        self.view_again = false;
        // A new connection is no switch of the person's.
        self.waiting_tab_due = false;
        // The views held are the connection's that ended: none is the next one's word (#872).
        self.view_current = false;
        var follows = self.follows.valueIterator();
        while (follows.next()) |f| {
            f.*.inflight = false;
            f.*.again = false;
            f.*.asked = false;
            f.*.view_current = false;
        }
        for ([_]*std.StringHashMapUnmanaged(*Lead){ &self.leads, &self.stashed, &self.beside }) |map| {
            var leads = map.valueIterator();
            while (leads.next()) |l| {
                l.*.resetReads();
                self.copyResumeRecord(&l.*.resume_record, .{});
                self.setLeadAtPrompt(l.*, false);
            }
        }
        self.resume_pending = false;
        self.refresh_pending = false;
        // Attachments are the connection's: the next bootstrap asks for them all again.
        self.clearAttachments();
        var entries = self.entries.valueIterator();
        while (entries.next()) |e| {
            const entry = e.*;
            // The next link may not even offer the method. No prior decision survives it.
            if (entry.resume_record.program.len > 0) {
                self.copyResumeRecord(&entry.resume_record, .{});
                self.syncBlockInfo(entry);
            }
            // Its name stays; what runs now is known again with its next answer (#1333).
            self.setAtPrompt(entry, false);
            entry.preedit_ask = null;
            _ = entry.pane.hidePreedit();
            if (entry.ticket_state == .waiting) entry.ticket_state = .failed;
            // The server may or may not have run a write that was in flight; typing
            // it again could run a command twice.
            entry.write_inflight = false;
            entry.clearInput();
            entry.size.linkLost();
            // What was told for the block may not have reached the server: it is told again.
            entry.theme.linkLost();
        }
    }

    /// The session a request of this phone may have made a split in, whose answer names the
    /// splits it made (`splitMade`): `session.new_split`, a pane move, a pane docked beside an
    /// anchor. Null of every other request: a pane swap (`session.swap_blocks`) makes no
    /// split, and the temporary split of a tab a pane is moved to (`moveIntoDockTab`) has an
    /// anchor that closes at once, which no view shows.
    fn splitSession(p: Pending) ?[]const u8 {
        return switch (p) {
            .split_asked => |session| session,
            .pane_moved => |m| m.session,
            else => null,
        };
    }

    fn freePending(gpa: Allocator, p: Pending) void {
        switch (p) {
            .new_tab_pwd => |question| {
                gpa.free(question.session);
                gpa.free(question.block);
                gpa.free(question.rex_host);
                gpa.free(question.cwd);
                gpa.free(question.window);
                if (question.start) |s| s.free(gpa);
            },
            .new_split_pwd => |question| {
                gpa.free(question.session);
                gpa.free(question.anchor);
                gpa.free(question.rex_host);
                gpa.free(question.cwd);
            },
            .attach, .follow_view, .late_follow, .window_moved, .stash_floated, .split_asked => |session| gpa.free(session),
            .late_close_block => |kept| gpa.free(kept.session),
            .late_owned => |kept| {
                gpa.free(kept.session);
                gpa.free(kept.block);
            },
            .new_tab => |asked| gpa.free(asked.session),
            .undo_close => |sent| sent.free(gpa),
            .window_transferred => |m| {
                gpa.free(m.from);
                gpa.free(m.to);
            },
            .pane_write_check, .pane_write_owner => |op| op.destroy(gpa),
            .pane_write => |w| gpa.free(w.tag),
            .pane_screen, .pane_screen_tail => |op| op.free(gpa),
            .pane_moved, .swap_blocks => |m| {
                gpa.free(m.session);
                gpa.free(m.block);
            },
            else => {},
        }
    }

    /// Free a create kept to go again (#796), and the entry that handles its answer.
    fn freeCreateAgain(gpa: Allocator, kept: CreateAgain) void {
        gpa.free(kept.target);
        gpa.free(kept.payload);
        freePending(gpa, kept.pending);
    }

    /// Queue a request. Takes ownership of `payload` (JSON object text, may be empty).
    fn sendRequest(self: *Core, method: []const u8, payload: []const u8, pending: Pending) bool {
        const gpa = self.gpa;
        defer gpa.free(payload);
        if (!self.ready) return false;
        const id = self.next_id;
        const text = protocol.request(gpa, id, method, payload) catch return false;
        self.pending.put(gpa, id, pending) catch {
            gpa.free(text);
            return false;
        };
        self.outbox.append(gpa, text) catch {
            _ = self.pending.remove(id);
            gpa.free(text);
            return false;
        };
        self.next_id += 1;
        self.lock.signal();
        return true;
    }

    /// Queue a request whose answer the core times (`awaited`): given up by its rule when
    /// lost (`loseAwaited`). Without room for its time it goes untimed, as before #600: its
    /// answer or the link's end clears its mark. Whether it was sent.
    fn sendAwaited(self: *Core, method: []const u8, payload: []const u8, pending: Pending) bool {
        if (!self.sendRequest(method, payload, pending)) return false;
        const id = self.next_id - 1;
        self.awaited.put(self.gpa, id, .{ .id = id, .sent_ms = ds.nowMs(self.io) }) catch {};
        return true;
    }

    /// The `idempotency_key` of a create request (#796): 16 random bytes in hex, a new one for
    /// every create.
    pub fn createKey(self: *Core) [protocol.create_key_len]u8 {
        var random: [protocol.create_key_bytes]u8 = undefined;
        self.io.random(&random);
        return protocol.createKey(random);
    }

    /// Queue a create (#796), a request that makes a session, a tab, a split or a floating pane
    /// and whose answer the person waits for. Its payload is kept (`creates_sent`): a connection
    /// that ends without the answer sends the same request once more, its key telling the server
    /// not to make a second one. Takes ownership of `payload`. `pending` stays the caller's
    /// whenever nothing was queued. Whether it was queued.
    fn sendCreate(self: *Core, method: []const u8, payload: Allocator.Error![]u8, pending: Pending) bool {
        const gpa = self.gpa;
        const text = payload catch return false;
        // Without room for a copy the create goes out as before #796, and is not sent again.
        const copy: ?[]u8 = gpa.dupe(u8, text) catch null;
        const request = self.next_id;
        if (!self.sendRequest(method, text, pending)) {
            if (copy) |kept| gpa.free(kept);
            return false;
        }
        self.keptCreate(request, method, copy);
        return true;
    }

    /// `sendFor` for a create (#796): the request goes once more when the connection ends without
    /// its answer. `pending` may own memory: it is freed here whenever nothing is sent.
    fn sendCreateFor(self: *Core, session: []const u8, method: []const u8, payload: Allocator.Error![]u8, pending: Pending) void {
        const text = payload catch return freePending(self.gpa, pending);
        // Without room for a copy the create goes out as before #796, and is not sent again.
        const copy: ?[]u8 = self.gpa.dupe(u8, text) catch null;
        const request = self.next_id;
        if (!self.sendForText(session, method, text, pending)) {
            if (copy) |kept| self.gpa.free(kept);
            return freePending(self.gpa, pending);
        }
        self.keptCreate(request, method, copy);
    }

    /// Remember a create on its way that asks for a shell on another host of the server
    /// (`shellHost`), for the words of its failure. Without memory for it the server's stand.
    fn markHostCreate(self: *Core, request: u64, payload: []const u8) void {
        if (protocol.shellOnHost(payload)) self.host_creates.put(self.gpa, request, {}) catch {};
    }

    /// Whether an error with `code` may say that another host of the server did not answer: measured
    /// (#1330, #1343) `conflict` for one never reached, `internal` for one that fell silent.
    fn hostUnreached(code: []const u8) bool {
        for ([_][]const u8{ "conflict", "internal", "block_unavailable" }) |unreached| if (std.mem.eql(u8, code, unreached)) return true;
        return false;
    }

    /// Whether the shell made from the pane `block` still goes to `kept`, the host read before the pane
    /// was asked where it is: not when the pane went unavailable meanwhile, by a view or by `err` in
    /// the answer's place, as `shellHost` has it. The folder goes with the host: it is one of that
    /// machine. With no other host ("") there is nothing to take back.
    fn stillThere(self: *const Core, block: []const u8, kept: []const u8, err: ?protocol.ResponseError) bool {
        if (kept.len == 0) return true;
        if (err) |e| if (std.mem.eql(u8, e.code, "block_unavailable")) return false;
        return !self.knownUnavailable(block);
    }

    /// Keep the payload of the create queued as request `request` (#796), when a copy of it was
    /// made: it goes with its answer or with the link. The remote and the time are taken as it
    /// is queued. They are not read when the link ends: `connect` names another remote under
    /// the lock, and the old link's end is told only after, so what is current then may be the
    /// new remote, which the first attempt never went to.
    fn keptCreate(self: *Core, request: u64, method: []const u8, copy: ?[]u8) void {
        const gpa = self.gpa;
        const payload = copy orelse return;
        self.markHostCreate(request, payload);
        const target: ?[]u8 = if (self.server.len > 0) gpa.dupe(u8, self.server) catch {
            gpa.free(payload);
            return;
        } else null;
        const kept = SentCreate{
            .method = method,
            .payload = payload,
            .target = target orelse "",
            .sent_ms = ds.nowMs(self.io),
        };
        self.creates_sent.put(gpa, request, kept) catch freeSentCreate(gpa, kept);
    }

    /// Free a create kept on its way (#796).
    fn freeSentCreate(gpa: Allocator, kept: SentCreate) void {
        gpa.free(kept.target);
        gpa.free(kept.payload);
    }

    /// The answer to the create `request` came (#796): it is not sent again.
    fn createAnswered(self: *Core, request: u64) void {
        const kept = self.creates_sent.fetchRemove(request) orelse return;
        freeSentCreate(self.gpa, kept.value);
    }

    /// The creates on their way when the link ended (#796) go to `creates_again`, with the entry
    /// that handles their answer. One whose entry is gone already is dropped: so is one queued
    /// for no remote, or that has no room to be kept. None of those is sent again.
    fn keepCreatesAgain(self: *Core) void {
        const gpa = self.gpa;
        var sent = self.creates_sent;
        self.creates_sent = .empty;
        self.host_creates.clearRetainingCapacity();
        defer sent.deinit(gpa);
        var it = sent.iterator();
        while (it.next()) |entry| {
            const first = entry.value_ptr.*;
            const pending = self.pending.fetchRemove(entry.key_ptr.*) orelse {
                freeSentCreate(gpa, first);
                continue;
            };
            const again = CreateAgain{
                .request = entry.key_ptr.*,
                .target = first.target,
                .method = first.method,
                .payload = first.payload,
                .sent_ms = first.sent_ms,
                .pending = pending.value,
            };
            // Of no remote it has nowhere to go: dropped, and the next one looked at.
            if (first.target.len == 0) {
                freeCreateAgain(gpa, again);
                continue;
            }
            self.creates_again.append(gpa, again) catch freeCreateAgain(gpa, again);
        }
    }

    /// Send once more, as this connection's first requests, the creates whose answer the link
    /// before took with it (#796), in the order of their first attempts and with their keys: the
    /// server answers with what it made then, or makes it now when the first request never
    /// reached it. Only to a connection that honours the key: below
    /// `protocol.create_key_revision` the server ignores it, and the resend would be a second
    /// create. Only within `create_again_ms` of the first attempt, and only when this
    /// connection is to the remote that attempt went to: anything else is dropped, as is one
    /// that cannot be queued. A resend that loses its answer too is dropped with the link like
    /// any request: nothing is sent a third time.
    fn sendCreatesAgain(self: *Core) void {
        const gpa = self.gpa;
        var again = self.creates_again;
        self.creates_again = .empty;
        defer again.deinit(gpa);
        const honoured = (self.control_api_revision orelse 0) >= protocol.create_key_revision;
        const now = ds.nowMs(self.io);
        std.mem.sort(CreateAgain, again.items, {}, CreateAgain.before);
        for (again.items) |kept| {
            var handed = false;
            defer {
                gpa.free(kept.target);
                gpa.free(kept.payload);
                if (!handed) freePending(gpa, kept.pending);
            }
            if (!honoured) continue;
            if (now - kept.sent_ms >= create_again_ms) continue;
            if (!std.mem.eql(u8, kept.target, self.server)) continue;
            const text = gpa.dupe(u8, kept.payload) catch continue;
            const request = self.next_id;
            handed = self.sendRequest(kept.method, text, kept.pending);
            if (handed) self.markHostCreate(request, kept.payload);
        }
    }

    /// Time no more the requests on their way whose pending entries `of` names: the mark
    /// that waited for their answers is gone, and an answer, should it come, is read as
    /// before (#613). Called wherever such a mark goes without its answer, so that no time
    /// outlives its mark.
    fn unawait(self: *Core, of: Awaits) void {
        var i: usize = 0;
        while (i < self.awaited.count()) {
            const p = self.pending.get(self.awaited.keys()[i]);
            if (p == null or of.names(p.?)) self.awaited.swapRemoveAt(i) else i += 1;
        }
    }

    /// What `unawait` lets go.
    const Awaits = union(enum) {
        /// The selected session's view request.
        view,
        /// The attach of this session.
        attach: []const u8,
        /// Every attach.
        attaches,
        /// The requests of the pane or the lead with this serial.
        serial: u64,
        /// The take of the pane with this serial.
        take: u64,
        /// The view request of this followed session.
        follow: []const u8,

        fn names(of: Awaits, p: Pending) bool {
            return switch (of) {
                .view => p == .view,
                .attach => |session| p == .attach and std.mem.eql(u8, p.attach, session),
                .attaches => p == .attach,
                .serial => |serial| switch (p) {
                    .write, .take, .lead_process, .lead_status, .lead_resume => |named| named == serial,
                    .lead_title => |q| q.serial == serial,
                    else => false,
                },
                .take => |serial| p == .take and p.take == serial,
                .follow => |session| p == .follow_view and std.mem.eql(u8, p.follow_view, session),
            };
        }
    };

    /// The selected session when a user command can be sent now; else reports why not.
    fn sessionForCommand(self: *Core) ?[]const u8 {
        if (self.ready) if (self.selected) |s| return s;
        self.noteError("not_connected", if (self.ready) "no session selected" else "not connected to the server");
        return null;
    }

    /// The session a tab command acts on: `wanted`, selected first when it is not, else
    /// the selected session. Reports why a command cannot be sent now.
    fn sessionFor(self: *Core, wanted: ?[]const u8) ?[]const u8 {
        const session = wanted orelse return self.sessionForCommand();
        if (!self.ready) {
            self.noteError("not_connected", "not connected to the server");
            return null;
        }
        if (!self.exists(session)) return null;
        if (!self.isSelected(session)) {
            self.auto_pick = true;
            self.showAsked(session);
        }
        return self.selected;
    }

    /// A user command that names its session: sent whichever session is selected. One
    /// that names a session which does not exist for this core is dropped.
    /// `pending` may own memory: it is freed here whenever nothing is sent.
    fn sendFor(self: *Core, session: []const u8, method: []const u8, payload: Allocator.Error![]u8, pending: Pending) void {
        const text = payload catch return freePending(self.gpa, pending);
        if (!self.sendForText(session, method, text, pending)) freePending(self.gpa, pending);
    }

    /// `sendFor` with the payload built: `text` (owned) goes out as `pending` once `session`
    /// exists for this core, else it is freed. Whether it was queued.
    fn sendForText(self: *Core, session: []const u8, method: []const u8, text: []u8, pending: Pending) bool {
        if (!self.ready) {
            self.gpa.free(text);
            self.noteError("not_connected", "not connected to the server");
            return false;
        }
        if (!self.exists(session)) {
            self.gpa.free(text);
            return false;
        }
        return self.sendRequest(method, text, pending);
    }

    fn closeHold(self: *const Core) protocol.CloseHold {
        return .negotiated(self.control_api_revision, self.undo_close_secs);
    }

    /// Older connections still close normally, without an unknown payload field or an undo offer.
    fn sendClose(self: *Core, session: []const u8, method: []const u8, payload: Allocator.Error![]u8, pending: Pending, closed: Closed) void {
        const hold = self.closeHold();
        if (hold.isNone()) return self.sendFor(session, method, payload, pending);
        const text = payload catch return;
        const request = self.next_id;
        if (self.sendForText(session, method, text, pending)) self.keptForUndo(request, session, closed, hold.secs) catch {
            // The wire call is already queued. If we cannot track it, no older close is safe.
            self.clearPendingCloses();
            self.endUndoClose();
        };
    }

    // The server has no call that closes several tabs or panes (#663): each other one gets the
    // close a person's own close sends, all queued at once. So the answer of one, `not_found` for
    // one another client closed meanwhile or a refusal, neither holds back nor cancels the rest,
    // and each is kept for an undo as it alone would be: an undo brings back the last that closed.

    /// Intent `closeOtherTabs`: `session.close_window` for each tab of `session` but `keep`, in
    /// the order the core's view of the session holds them. Nothing goes when `keep` is gone.
    fn closeOtherWindows(self: *Core, session: []const u8, keep: []const u8) void {
        if (!self.ready) return self.noteError("not_connected", "not connected to the server");
        const view = self.viewOf(session) orelse return;
        for (view.windows) |w| {
            if (std.mem.eql(u8, w.id, keep)) break;
        } else return;
        for (view.windows) |w| {
            if (std.mem.eql(u8, w.id, keep)) continue;
            self.sendClose(session, protocol.methods.closeWindow, protocol.windowClose(self.gpa, session, w.id, self.closeHold()), .close, .{ .tab = w.id });
        }
    }

    /// Intent `closeOtherPanes`: `block.close` for each pane of the tab but the kept one, drawn or
    /// minimized. Nothing goes when the tab or the kept pane is gone.
    fn closeOtherPanes(self: *Core, target: model.PaneAddress) void {
        if (!self.ready) return self.noteError("not_connected", "not connected to the server");
        const view = self.viewOf(target.session) orelse return;
        for (view.windows) |w| {
            if (!std.mem.eql(u8, w.id, target.window)) continue;
            const drawn = for (w.blocks) |b| {
                if (std.mem.eql(u8, b.id, target.block)) break true;
            } else false;
            const hidden = for (w.hidden) |b| {
                if (std.mem.eql(u8, b.id, target.block)) break true;
            } else false;
            if (!drawn and !hidden) return;
            for (w.blocks) |b| self.closeOtherPane(target, b.id);
            for (w.hidden) |b| self.closeOtherPane(target, b.id);
            return;
        }
    }

    fn closeOtherPane(self: *Core, target: model.PaneAddress, block: []const u8) void {
        if (std.mem.eql(u8, block, target.block)) return;
        self.sendClose(target.session, protocol.methods.closeBlock, protocol.blockClose(self.gpa, target.session, block, true, self.closeHold()), .close, .{ .pane = block });
    }

    fn transferWindow(self: *Core, from: []const u8, window: []const u8, to: []const u8) Allocator.Error!void {
        if (!self.ready) return self.noteError("not_connected", "not connected to the server");
        if (!self.canTransferWindow()) return self.noteError("unsupported", "this server cannot move tabs between sessions");
        if (std.mem.eql(u8, from, to)) return self.noteError("bad_request", "choose a different session");
        // The list belongs to this host and already excludes sessions outside the fence.
        if (!self.listed(from) or !self.listed(to)) return self.noteError("session_not_found", "the source or destination session is no longer available");
        const view = self.viewOf(from) orelse return self.noteError("not_found", "the source session's tabs are unavailable");
        for (view.windows) |w| {
            if (std.mem.eql(u8, w.id, window)) break;
        } else return self.noteError("not_found", "the tab is no longer in the source session");

        const source = try self.gpa.dupe(u8, from);
        errdefer self.gpa.free(source);
        const dest = try self.gpa.dupe(u8, to);
        errdefer self.gpa.free(dest);
        const payload = try protocol.transferWindow(self.gpa, from, window, to);
        if (!self.sendRequest(protocol.methods.transferWindow, payload, .{ .window_transferred = .{ .from = source, .to = dest } })) return error.OutOfMemory;
    }

    fn sendCommand(self: *Core, method: []const u8, payload: Allocator.Error![]u8) void {
        const text = payload catch return;
        _ = self.sendRequest(method, text, .command);
    }

    /// `sendCommand` for a request that may make a split of `session`: its answer names the
    /// split, which is this phone's own (`splitMade`).
    fn sendSplitCommand(self: *Core, session: []const u8, method: []const u8, payload: Allocator.Error![]u8) void {
        const text = payload catch return;
        const asked = self.splitAsked(session);
        if (!self.sendRequest(method, text, asked)) freePending(self.gpa, asked);
    }

    /// The entry a request that may make a split of `session` goes under: the session (its
    /// id), which says where the splits its answer names belong (`splitSession`); `.command`
    /// without room for a copy.
    fn splitAsked(self: *Core, session: []const u8) Pending {
        return if (self.gpa.dupe(u8, session)) |copy| .{ .split_asked = copy } else |_| .command;
    }

    // ------------------------------------------------------------- pane moves
    //
    // The app chose a move from a layout that may have changed since, so each move is
    // checked against the held view right before it is sent, and refused without sending
    // when the held view no longer allows it. Nothing is replayed on an error or a new
    // connection.

    const layout_changed = "the layout changed; drag it again";
    const undo_stale = "the layout changed; Undo is no longer possible";

    fn refuseMove(self: *Core, undo: bool) void {
        self.noteError("conflict", if (undo) undo_stale else layout_changed);
    }

    /// Nothing is undoable any more: a pane move or an Undo starts, or the view or the
    /// connection of the last move is gone. Answers still on their way count for nothing.
    fn forgetMove(self: *Core) void {
        self.move_serial += 1;
        self.undo_revision = null;
    }

    /// The serial that the answers of a pane move about to be sent carry; 0 for an Undo,
    /// whose answers count for nothing.
    fn beginMove(self: *Core, undo: bool) u64 {
        self.forgetMove();
        return if (undo) 0 else self.move_serial;
    }

    /// Count the `revision` of an answer to pane move `serial` towards `undo_revision`.
    fn noteMoveRevision(self: *Core, serial: u64, payload: ?json.Value) void {
        if (serial == 0 or serial != self.move_serial) return;
        const revision = model.int(model.get(payload orelse .null, "revision")) orelse return;
        if (self.undo_revision == null or revision > self.undo_revision.?) self.undo_revision = revision;
    }

    /// Intents `movePane` and Undo `beside`.
    fn movePane(self: *Core, session: []const u8, block: []const u8, anchor: []const u8, direction: protocol.SplitDirection, ratio: ?f64, undo: bool) void {
        const view = self.view orelse return self.refuseMove(undo);
        if (std.mem.eql(u8, block, anchor) or !placed(&view, block) or !tiled(&view, anchor)) return self.refuseMove(undo);
        const payload = protocol.moveTo(self.gpa, session, block, anchor, direction, ratio) catch return;
        self.sendMove(protocol.methods.moveBlock, payload, session, block, undo, false);
    }

    /// Intents `swapPanes` and Undo `swap`. The other block may float: the server swaps
    /// blocks of any layer.
    fn swapPanes(self: *Core, session: []const u8, block: []const u8, other: []const u8, undo: bool) void {
        const view = self.view orelse return self.refuseMove(undo);
        if (std.mem.eql(u8, block, other) or !placed(&view, block) or !placed(&view, other)) return self.refuseMove(undo);
        const payload = protocol.swapBlocks(self.gpa, session, block, other) catch return;
        self.sendMove(protocol.methods.swapBlocks, payload, session, block, undo, true);
    }

    /// Send a pane move, a pane swap or an Undo that is one request. Takes `payload`. A swap
    /// goes under its own pending marker, which no ask of a split waits behind (#872).
    fn sendMove(self: *Core, method: []const u8, payload: []u8, session: []const u8, block: []const u8, undo: bool, swap: bool) void {
        const gpa = self.gpa;
        const session_copy = gpa.dupe(u8, session) catch return gpa.free(payload);
        const block_copy = gpa.dupe(u8, block) catch {
            gpa.free(session_copy);
            return gpa.free(payload);
        };
        const move: PaneMove = .{ .session = session_copy, .block = block_copy, .select_gen = self.select_gen, .serial = self.beginMove(undo) };
        const pending: Pending = if (swap) .{ .swap_blocks = move } else .{ .pane_moved = move };
        if (!self.sendRequest(method, payload, pending)) {
            gpa.free(session_copy);
            gpa.free(block_copy);
        }
    }

    /// Focus the block a pane move or an Undo placed, so that its tab shows, also when the
    /// block was not focused before.
    fn focusMoved(self: *Core, session: []const u8, block: []const u8, serial: u64) void {
        const payload = protocol.focusBlock(self.gpa, session, block) catch return;
        _ = self.sendRequest(protocol.methods.focusBlock, payload, .{ .pane_focused = serial });
    }

    /// Intent `undoMove`. The app worked the inverse out from the layout before the last
    /// move, so it is exact only while the session is still at the revision that move ended
    /// with. A newer revision the server announced, which the held view does not show yet,
    /// also refuses it.
    fn undoMove(self: *Core, session: []const u8, undo: protocol.UndoMove) void {
        const done = self.undo_revision orelse return self.refuseMove(true);
        const view = self.view orelse return self.refuseMove(true);
        if (@max(view.revision, self.want_revision) > done) return self.refuseMove(true);
        switch (undo) {
            .swap => |s| self.swapPanes(session, s.block, s.other, true),
            .beside => |b| self.movePane(session, b.block, b.anchor, b.direction, b.ratio, true),
            .retab => |r| self.startDockTab(session, r.block, .{ .label = r.label, .before = r.before }) catch
                self.noteError("internal", "could not move the pane to a new tab"),
        }
    }

    /// What an Undo `retab` gives the new tab.
    const Retab = struct { label: ?[]const u8, before: ?[]const u8 };

    /// Intents `moveToNewTab` and Undo `retab` (`undo` set): a new tab at the end with a
    /// temporary anchor, since `session.new_window` always starts a new block, then the
    /// block moves beside the anchor (`moveIntoDockTab`) and the anchor closes.
    fn startDockTab(self: *Core, session: []const u8, block: []const u8, undo: ?Retab) Allocator.Error!void {
        if (self.dock_tab != null) return;
        const view = self.view orelse return self.refuseMove(undo != null);
        if (!canMoveToNewTab(&view, block)) return self.refuseMove(undo != null);
        const gpa = self.gpa;
        const session_copy = try gpa.dupe(u8, session);
        errdefer gpa.free(session_copy);
        const block_copy = try gpa.dupe(u8, block);
        errdefer gpa.free(block_copy);
        const retab = undo orelse Retab{ .label = null, .before = null };
        const label: ?[]u8 = if (retab.label) |l| try gpa.dupe(u8, l) else null;
        errdefer if (label) |l| gpa.free(l);
        const before: ?[]u8 = if (retab.before) |w| try gpa.dupe(u8, w) else null;
        errdefer if (before) |w| gpa.free(w);
        const payload = try protocol.newDockTab(gpa, session, &self.createKey());
        const serial = self.beginMove(undo != null);
        if (!self.sendRequest(protocol.methods.newWindow, payload, .dock_tab_created)) return error.OutOfMemory;
        self.dock_tab = .{
            .session = session_copy,
            .block = block_copy,
            .select_gen = self.select_gen,
            .serial = serial,
            .label = label,
            .before = before,
        };
    }

    fn clearDockTab(self: *Core) void {
        const dock = self.dock_tab orelse return;
        self.gpa.free(dock.session);
        self.gpa.free(dock.block);
        if (dock.anchor) |anchor| self.gpa.free(anchor);
        if (dock.window) |window| self.gpa.free(window);
        if (dock.label) |label| self.gpa.free(label);
        if (dock.before) |before| self.gpa.free(before);
        self.dock_tab = null;
    }

    fn moveIntoDockTab(self: *Core, payload: json.Value) Allocator.Error!void {
        const dock = if (self.dock_tab) |*d| d else return;
        const ids = model.items(model.get(payload, "block_ids"));
        const anchor = if (ids.len == 1) model.str(ids[0]) orelse "" else "";
        if (!std.mem.startsWith(u8, anchor, "block:") or std.mem.eql(u8, anchor, dock.block)) {
            self.clearDockTab();
            return self.noteError("invalid_response", "the server did not return a temporary dock anchor");
        }
        dock.anchor = try self.gpa.dupe(u8, anchor);
        if (model.str(model.get(payload, "window_id"))) |window| dock.window = try self.gpa.dupe(u8, window);
        const move = try protocol.moveBlock(self.gpa, dock.session, dock.block, anchor);
        if (!self.sendRequest(protocol.methods.moveBlock, move, .dock_tab_moved)) {
            self.finishDockTab(false);
            self.noteError("internal", "could not move the pane to the new tab");
        }
    }

    fn finishDockTab(self: *Core, moved: bool) void {
        const dock = self.dock_tab orelse return;
        defer self.clearDockTab();
        if (dock.anchor) |anchor| {
            // Close only the block returned by our new-window request. On move failure,
            // the empty temporary tab can close with it. Never close a whole tab by ID.
            // A failed move is no move: then the answer counts for no Undo.
            if (protocol.closeBlockAllowLast(self.gpa, dock.session, anchor)) |payload| {
                _ = self.sendRequest(protocol.methods.closeBlock, payload, .{ .dock_tab_closed = if (moved) dock.serial else 0 });
            } else |_| {
                // The temporary command closes its own pane after it exits.
            }
        }
        if (!moved) return;
        if (dock.select_gen == self.select_gen) self.focusMoved(dock.session, dock.block, dock.serial);
        // An Undo puts back the tab that the move closed: its label, then its place.
        const window = dock.window orelse return;
        if (dock.label) |label| self.sendCommand(protocol.methods.setWindowLabel, protocol.setWindowLabel(self.gpa, dock.session, window, label));
        if (dock.before) |before| self.sendCommand(protocol.methods.moveWindow, protocol.moveWindow(self.gpa, dock.session, window, before));
    }

    // --------------------------------------------------------------- responses

    fn handleIncoming(self: *Core, incoming: protocol.Incoming) void {
        switch (incoming) {
            // `serve` reads the welcome itself; this is the one a test feeds in.
            .welcome => |w| self.setClient(w.client_id, w.api_revision),
            .other => {},
            .response => |r| {
                // The server words why a shell of another host did not start for its developers, with
                // that host's address in it (#1343).
                var err = r.err;
                if (self.host_creates.remove(r.id)) if (err) |*e| if (hostUnreached(e.code)) {
                    e.message = no_shell_there;
                };
                // Sent again it is not, answered or refused (#796).
                self.createAnswered(r.id);
                if (self.pending.fetchRemove(r.id)) |kv| {
                    switch (kv.value) {
                        // An error answers a mark as well: its count is what the mark was sent for.
                        .url_mark => |mark| self.urlMarked(mark, r.seq),
                        else => self.handleResponse(r.id, kv.value, r.payload, err),
                    }
                }
            },
            .event => |e| {
                self.event_seq = e.seq;
                self.handleEvent(e.session, e.kind, e.payload);
                // The events the server made before it answered the kept request's mark are read.
                if (self.url_gate.caught(e.seq)) self.urlPassed();
            },
        }
    }

    fn handleResponse(self: *Core, request_id: u64, pending: Pending, payload: ?json.Value, err: ?protocol.ResponseError) void {
        const gpa = self.gpa;
        defer freePending(gpa, pending);
        // A request of this phone made splits: they are its own, at whatever ratio they come
        // (#859). Not the temporary split of a tab a pane is moved to (`moveIntoDockTab`):
        // its anchor closes at once, and no view shows it.
        if (err == null) if (splitSession(pending)) |session| self.splitMade(session, payload);
        switch (pending) {
            .late_close_block => |kept| if (err == null) {
                const block = model.str(model.get(payload orelse .null, "block_id")) orelse return;
                self.askLateOwner(kept.session, block, kept.foreign or (kept.notices orelse self.forward_notices) != self.forward_notices);
            },
            .late_owned => |kept| {
                // Closed only on the server's word: a listing that names the block this client's, or
                // names no owner, and no takeover heard of before it. A listing that was refused or
                // cannot be read is no word: the block is left as it is.
                if (err == null and !kept.foreign and listedAsOurs(payload, kept.block, self.client_id)) {
                    const close = protocol.closeBlock(gpa, kept.session, kept.block) catch return;
                    _ = self.sendRequest(protocol.methods.closeBlock, close, .close);
                }
            },
            .shell_path_result => self.finishShellPath(request_id),
            .callback_ports => self.callbackPorts(request_id, if (err == null) payload else null),
            .callback_reply => self.callbackReplied(request_id, err == null),
            .pane_write_check => |op| self.paneWriteChecked(op, payload, err),
            .pane_write_owner => |op| self.paneWriteOwned(op, payload, err),
            .pane_screen => |op| self.paneScreenFormatted(op, payload, err),
            .pane_screen_tail => |op| self.paneScreenRead(op, payload, err),
            .pane_write => |w| {
                if (err) |e| return self.notePaneWrite(w.tag, .unconfirmed, e.message);
                const written = model.get(payload orelse .null, "bytes_written") orelse .null;
                if (written == .integer and written.integer == @as(i64, @intCast(w.bytes)))
                    self.notePaneWrite(w.tag, .sent, "")
                else
                    self.notePaneWrite(w.tag, .unconfirmed, "the server did not confirm the whole answer");
            },
            .dock_tab_created => {
                if (err) |e| {
                    self.clearDockTab();
                    return self.noteResponseError(e);
                }
                self.moveIntoDockTab(payload orelse .null) catch {
                    self.finishDockTab(false);
                    self.noteError("internal", "could not move the pane to the new tab");
                };
            },
            .dock_tab_moved => {
                if (err == null) if (self.dock_tab) |dock| self.noteMoveRevision(dock.serial, payload);
                self.finishDockTab(err == null);
                if (err) |e| self.noteResponseError(e);
            },
            .dock_tab_closed => |serial| if (err) |e| self.noteCloseError(e) else self.noteMoveRevision(serial, payload),
            .pane_moved, .swap_blocks => |m| {
                if (err) |e| return self.noteResponseError(e);
                self.noteMoveRevision(m.serial, payload);
                if (m.select_gen == self.select_gen) self.focusMoved(m.session, m.block, m.serial);
            },
            .pane_focused => |serial| if (err) |e| self.noteResponseError(e) else self.noteMoveRevision(serial, payload),
            .composer => {
                const op = self.composer orelse return;
                const result = payload orelse json.Value.null;
                op.reply = if (err != null) .refused else .invalid;
                if (err == null) {
                    if (op.expected_bytes) |n| {
                        const written = model.get(result, "bytes_written") orelse .null;
                        if (written == .integer and written.integer == @as(i64, @intCast(n))) op.reply = .confirmed;
                    } else if (op.input_bytes) |n| {
                        // More than the text's own bytes: Return is at least one.
                        const written = model.get(result, "bytes_written") orelse .null;
                        if (written == .integer and written.integer > @as(i64, @intCast(n))) op.reply = .confirmed;
                    } else if (model.str(model.get(result, "ticket"))) |t| {
                        // The ticket is kept with the address that issued it (`Issued`),
                        // the one this answer came from; without memory for the address it
                        // is not taken.
                        if ((model.int(model.get(result, "expires_in_ms")) orelse 0) > 0) {
                            if (self.reached) |reached| {
                                if (op.issued.set(gpa, t, reached)) op.reply = .confirmed;
                            }
                        }
                    }
                }
                self.lock.signal();
            },
            .ask => |a| {
                if (err) |e| {
                    const code = if (a.take_ports and e.code.len > 128) "invalid" else e.code;
                    const message = if (a.take_ports and e.message.len > 512) "" else e.message;
                    a.code = gpa.dupe(u8, code) catch null;
                    a.message = gpa.dupe(u8, message) catch null;
                } else if (!a.take_ports) {
                    a.payload = json.Stringify.valueAlloc(gpa, payload orelse .null, .{}) catch null;
                }
                // The address this answer came from, kept with it: a ticket in it was
                // issued there. Without memory for it a ticket of this answer is not used.
                if (err == null) {
                    if (self.reached) |reached| {
                        if (a.address) |old| gpa.free(old);
                        a.address = gpa.dupe(u8, reached) catch null;
                    }
                }
                a.done = true;
                self.finishShellPath(request_id);
                self.lock.signal();
            },
            .ports_follow => |serial| {
                // A follow that ended, or a pane asked for since, shows nothing of this read: the
                // answer would be named with a pane it was not read for.
                if (self.ports_watch.serial != serial) return;
                const read = self.ports_watch.reading;
                const block = self.ports_watch.block orelse return;
                self.followedPortsReadEnded();
                self.noteFollowedPorts(block, read, payload, err);
            },
            .download => {
                const op = self.download orelse return;
                if (op.id != request_id) return;
                op.answer = downloadAnswer(op.gpa, payload, err) catch return;
                // The ticket the app gets is kept with the address that issued it
                // (`downloadFetch`); without memory for the address it is not kept.
                if (err == null) {
                    if (model.str(model.get(payload orelse .null, "ticket"))) |t| {
                        if (self.reached) |reached| _ = self.download_ticket.set(gpa, t, reached);
                    }
                }
                self.lock.signal();
            },
            .bootstrap => {
                if (err) |e| {
                    // A failed bootstrap may have taken effect in part: start over on
                    // a new connection.
                    self.noteResponseError(e);
                    self.bootstrap_failed = true;
                    self.drop_link = true;
                    self.drop_reason = "session.bootstrap failed";
                    return;
                }
                self.bootstrap_failed = false;
                self.applyBootstrap(payload orelse .null);
            },
            .pane_baseline => |serial| {
                const w = self.watchBySerial(serial) orelse return;
                w.baseline_pending = false;
                const records = model.get(payload orelse .null, "records") orelse .null;
                if (err == null and records == .array) {
                    if (pane_events.baseline(gpa, w.target, records, w.reports.items)) |r| {
                        if (w.reports.items.len == 0) {
                            self.notes.append(gpa, .{ .pane_report = r }) catch gpa.free(r);
                        } else {
                            // Check the location before delivering any live part of this snapshot.
                            for (w.reports.items) |live| gpa.free(live);
                            w.reports.clearRetainingCapacity();
                            w.reports.appendAssumeCapacity(r);
                        }
                    } else |_| {}
                }
                self.flushPaneReports(w);
            },
            .pane_location => |serial| {
                const w = self.watchBySerial(serial) orelse return;
                w.location_pending = false;
                var arena: std.heap.ArenaAllocator = .init(gpa);
                defer arena.deinit();
                const view = model.parseView(arena.allocator(), payload orelse .null) catch return self.finishPaneReports(w, false);
                if (err == null and std.mem.eql(u8, view.session, w.target.session) and view.revision < w.revision)
                    return self.flushPaneReports(w);
                self.finishPaneReports(w, err == null and pane_events.contains(&view, w.target));
            },
            .list => {
                if (err) |e| return self.noteResponseError(e);
                if (request_id < self.last_list_answer) return;
                self.last_list_answer = request_id;
                self.setSessions(model.get(payload orelse .null, "sessions"));
                // The attaches are asked before the pick, so that `syncFollows` waits for
                // their answers instead of asking `session.view` for the views the answers
                // bring (#516).
                self.syncAttachments();
                self.pickSession();
                // A view asked for or brought on this connection is not asked for again.
                self.syncFollows();
                // The list names the session an undo brought back, if that is the one to show again (#631).
                self.showUndone();
            },
            .view => |gen| {
                // Of a session shown before: the flag is the newer request's (`clearView`).
                if (gen != self.select_gen) return;
                self.view_inflight = false;
                // A later answer than a late one it would bring (#613).
                self.forgetLate(.view);
                if (request_id < self.view_floor) return self.requestView();
                if (err) |e| {
                    // A destroyed session is reported by its own event.
                    if (!std.mem.eql(u8, e.code, "session_not_found")) self.noteResponseError(e);
                    return;
                }
                self.applyView(payload, null, .update);
                if (self.view_again) self.requestView();
            },
            // The answer to a view request given up without a word (`giveUp`, #613): taken as
            // any update, an older view than the one held dropped. It clears no mark: a
            // request on its way now is another one, which waits for its own answer.
            .late_view => |gen| {
                if (gen != self.select_gen or self.view == null or err != null or request_id < self.view_floor) return;
                // A request on its way was sent for the revisions known then: the view this
                // installs asks it for nothing more (`installView`), a change after it does.
                const again = self.view_again;
                self.applyView(payload, null, .update);
                if (self.view_inflight) self.view_again = again;
            },
            // With a view or none: a follow's loss is told to nobody. Taken as its answer
            // would have been, the view of the selected session too.
            .late_follow => |session| {
                const follow = self.follows.get(session) orelse return;
                if (err != null or request_id < follow.view_floor) return;
                _ = self.applyFollowView(follow, payload orelse .null);
                if (self.adoptsFollowed(follow)) self.adopt();
            },
            .window_transferred => |m| {
                if (err) |e| return self.noteResponseError(e);
                const result = payload orelse .null;
                const from = model.int(model.get(result, "revision")) orelse return self.noteError("invalid_response", "tab move was not confirmed");
                const to = model.int(model.get(result, "to_revision")) orelse return self.noteError("invalid_response", "tab move was not confirmed");
                self.sessionRevision(m.from, from);
                self.sessionRevision(m.to, to);
            },
            .window_moved => |session| {
                if (err) |e| return self.noteResponseError(e);
                const revision = model.int(model.get(payload orelse .null, "revision")) orelse return;
                self.sessionRevision(session, revision);
            },
            .stash_floated => |session| {
                self.floatAnswered(request_id, payload, err != null);
                if (err) |e| return self.noteResponseError(e);
                const layer = model.str(model.get(payload orelse .null, "layer_id")) orelse
                    return self.noteError("internal", "the pane floated but could not be minimized");
                self.sendFor(session, protocol.methods.setLayerState, protocol.setLayerState(gpa, session, layer, "minimized", null), .command);
            },
            .follow_view => |session| {
                const follow = self.follows.get(session) orelse return;
                follow.inflight = false;
                self.forgetLate(.{ .follow = session });
                if (request_id < follow.view_floor) return self.requestFollowView(follow);
                // A failure is nothing the user did; a destroyed session is reported by
                // its own event.
                if (err == null) _ = self.applyFollowView(follow, payload orelse .null);
                if (self.adoptsFollowed(follow)) return self.adopt();
                // Read again only for a change the answer does not hold.
                const behind = if (follow.view) |v| follow.want_revision > v.revision else false;
                const again = follow.again;
                follow.again = false;
                if (err == null and (again or behind)) self.requestFollowView(follow);
            },
            .attach => |session| {
                const shown = self.isSelected(session);
                if (err) |e| {
                    if (std.mem.eql(u8, e.code, "session_not_found")) {
                        // It went while this client did not see it: nothing to report.
                        // The list answer picks, as for a saved session that is gone.
                        self.forgetAttachment(session);
                        self.dropFollow(session);
                        self.removeSession(session);
                        if (shown) self.setSelected(null);
                        self.requestList();
                        return;
                    }
                    self.noteAttachment(session, .refused);
                    // A session the user did not ask to see: nothing to report. No view
                    // comes with this answer: its follow asks for one at once (#516).
                    if (!shown) {
                        self.askFollowWithoutAttach(session);
                        return;
                    }
                    // Refused: the user is told, and no other session is shown in its
                    // place.
                    self.noteResponseError(e);
                    self.auto_pick = false;
                    self.setSelected(null);
                    return;
                }
                self.noteAttachment(session, .attached);
                // The view of the session shown installs as its own; the view of one that
                // is not shown starts its follow (#516), so that no `session.view` is
                // asked for it — none was asked while the attach was on its way either
                // (`syncFollows`).
                if (shown) {
                    self.applyView(model.get(payload orelse .null, "view"), null, .attach);
                } else {
                    self.seedFollowView(session, model.get(payload orelse .null, "view"));
                }
            },
            .create_session => |asked| {
                self.heldInputAnswered(request_id, payload, err);
                if (err) |e| return self.noteResponseError(e);
                const id = model.str(model.get(payload orelse .null, "session_id")) orelse
                    return self.noteError("bad_response", "session.create named no session");
                // Told before the state that shows it (#634).
                self.noteCreated(id, "", asked.tag);
                if (self.track_creations and !self.made.contains(id)) if (gpa.dupe(u8, id)) |copy| {
                    self.made.put(gpa, copy, {}) catch gpa.free(copy);
                } else |_| {};
                // The server does not attach the caller; switch to it like a session tap.
                // Its `session_created` attaches one that is not shown.
                if (asked.show) {
                    self.auto_pick = true;
                    self.showAsked(id);
                }
                // A fenced core let the `session_created` of this session pass unread.
                if (self.fence_prefix.len > 0) self.requestList();
            },
            .whoami => {
                // An older server without the method leaves the account unknown.
                if (err != null) return;
                self.setText(&self.account, model.str(model.get(payload orelse .null, "account")) orelse "");
            },
            .new_layer_check => {
                const offered = protocol.methodOffered(err);
                if (self.new_layer_offered != offered) {
                    self.new_layer_offered = offered;
                    self.dirty = true;
                }
            },
            .server_version => {
                if (err != null) return;
                const build = protocol.serverBuild(payload orelse .null);
                self.setText(&self.server_version, build.version);
                self.setText(&self.server_commit, build.commit);
                self.setText(&self.server_platform, build.platform);
                if (self.server_api_revision != build.api_revision) {
                    self.server_api_revision = build.api_revision;
                    self.dirty = true;
                }
                self.refreshShellUploadLocked();
            },
            .server_status => {
                self.server_said = true;
                self.lock.signal();
                // An older server without the method leaves the machine unknown (#855).
                if (err) |e| {
                    if (self.server_instance_id == null and (std.mem.eql(u8, e.code, "method_not_found") or
                        std.mem.eql(u8, e.code, "revision_too_low"))) self.noteServerInstance(.null);
                    return;
                }
                self.noteServerInstance(payload orelse .null);
                self.setText(&self.server_host_id, protocol.serverHostId(payload orelse .null));
            },
            // Commands are offered independently, based on the terminal creator on this link.
            .creators => {
                const clear = err == null and protocol.terminalHasMethod(payload orelse .null, "clear");
                const reset = err == null and protocol.terminalHasMethod(payload orelse .null, "reset");
                const offered = err == null and protocol.terminalHasMethod(payload orelse .null, "program_resume_records");
                const theme = err == null and protocol.terminalHasMethod(payload orelse .null, "set_theme");
                self.fs_upload_offered = err == null and protocol.fsUploadOffered(payload orelse .null);
                // The helper goes by whether the creator can be used. The commands above go by the
                // terminal's methods alone, as they did before the helper was read (#647, #800).
                self.shell_helper_offered = err == null and protocol.creatorUsable(payload orelse .null, protocol.terminal_creator) and
                    protocol.terminalHasMethod(payload orelse .null, "format");
                self.refreshShellUploadLocked();
                if (self.can_clear_terminal == clear and self.can_reset_terminal == reset and self.resume_records_offered == offered and self.theme_offered == theme) return;
                const drawn = self.can_clear_terminal != clear or self.can_reset_terminal != reset;
                self.can_clear_terminal = clear;
                self.can_reset_terminal = reset;
                // The view's answer can come first and make the panes: they ask now (#800).
                const newly_listed = offered and !self.resume_records_offered;
                self.resume_records_offered = offered;
                if (newly_listed) self.requestAllResume();
                // It can come first and make them owned too: they are told the palette now (#1158).
                // A server whose terminals lack the method is owed no restore either.
                const newly_told = theme and !self.theme_offered;
                self.theme_offered = theme;
                if (!theme) self.forgetOwedRestores();
                if (newly_told) self.syncAllThemes();
                if (drawn) self.dirty = true;
            },
            // The pane follows the stream, not the reply. Retire only the unsupported command.
            .clear_terminal, .reset_terminal => {
                const e = err orelse return;
                if (std.mem.eql(u8, e.code, "method_not_found") or std.mem.eql(u8, e.code, "revision_too_low")) {
                    const offered = if (pending == .clear_terminal) &self.can_clear_terminal else &self.can_reset_terminal;
                    if (offered.*) {
                        offered.* = false;
                        self.dirty = true;
                    }
                    return;
                }
                if (!std.mem.eql(u8, e.code, "not_found")) self.noteResponseError(e);
            },
            // The colors are not something the user asked for: a server without the method, or
            // too old for the request, is asked no more on this connection, and nothing is shown (#1158).
            .set_theme => |serial| {
                if (err) |e| {
                    // Retires the method whatever pane asked, and whether or not it is still known.
                    if (std.mem.eql(u8, e.code, "method_not_found") or std.mem.eql(u8, e.code, "revision_too_low")) {
                        self.theme_offered = false;
                        return;
                    }
                    if (std.mem.eql(u8, e.code, "not_found")) {
                        // A block that is gone keeps nothing of this client's, so its restore
                        // needs no repeating, here or on the next link (#1158).
                        self.settleOwedRestore(request_id);
                        const entry = self.entryBySerial(serial) orelse return;
                        if (entry.theme.restored(request_id)) entry.pane.noteThemeRestored();
                    } else if (self.entryBySerial(serial)) |entry| entry.theme.restoreFailed(request_id);
                    return;
                }
                // The server ran the request that sent Rex's theme back, and no palette went
                // after it: it keeps nothing of this client's for the block from then on. A copy
                // owed for a pane that went while this was on its way is not sent.
                self.settleOwedRestore(request_id);
                const entry = self.entryBySerial(serial) orelse return;
                if (entry.theme.restored(request_id)) entry.pane.noteThemeRestored();
            },
            .input_mode => |serial| {
                const entry = self.entryBySerial(serial) orelse return;
                const check = if (entry.preedit_ask) |*v| v else return;
                if (check.mode_id != request_id) return;
                check.mode_allows = err == null and PreeditAsk.allowsMode(payload orelse .null);
                self.finishPreeditCheck(entry);
            },
            .preedit_process => |serial| {
                const entry = self.entryBySerial(serial) orelse return;
                const check = if (entry.preedit_ask) |*v| v else return;
                if (check.process_id != request_id) return;
                check.program_allows = err == null and PreeditAsk.allowsProgram(payload orelse .null);
                self.finishPreeditCheck(entry);
            },
            .process => |serial| {
                const entry = self.entryBySerial(serial) orelse return;
                if (request_id < entry.last_process_response) return;
                entry.last_process_response = request_id;
                // Asked since something changed: a failed read keeps the name, and says nothing of what runs now (#1333).
                if (err != null) return self.setAtPrompt(entry, false);
                var buf: [std.fs.max_path_bytes + 1]u8 = undefined;
                const info = processInfo(&buf, payload orelse .null);
                // An answer that was on its way when the terminal stopped is the old shell's.
                // One to a read that a newer one follows is of what ran before the change.
                entry.at_prompt = !entry.unavailable and request_id >= entry.last_process_request and
                    tab_meta.atPrompt(payload orelse .null);
                entry.agent = info.agent;
                entry.process_glyph = info.glyph;
                if (info.home.len > 0) self.setText(&self.home, info.home);
                self.setText(&entry.program, info.program);
                self.setText(&entry.cwd, info.cwd);
                self.syncBlockInfo(entry);
            },
            .program_status => |serial| {
                const entry = self.entryBySerial(serial) orelse return;
                entry.status_known = true;
                defer self.openWaitingTab();
                if (err != null or request_id < entry.last_status_response) return;
                entry.last_status_response = request_id;
                const worst = worstActivity(payload orelse .null);
                const details = tab_meta.Details.read(payload orelse .null, worst.activity, worst.since);
                const changed = entry.tab_report.replace(self.gpa, details) catch false;
                if (!changed and worst.activity == entry.activity and worst.since == entry.since) return;
                entry.activity = worst.activity;
                entry.since = worst.since;
                self.syncBlockInfo(entry);
            },
            .resume_records => |serial| {
                const entry = self.entryBySerial(serial) orelse return;
                if (request_id != entry.last_resume_request) return;
                self.setResumeRecord(entry.id, if (err == null) tab_meta.ResumeRecord.read(payload orelse .null) else .{});
            },
            .ticket => |serial| {
                const entry = self.entryBySerial(serial) orelse return;
                if (entry.ticket_state != .waiting or streamStopped(entry)) return;
                const ticket = model.str(model.get(payload orelse .null, "ticket"));
                // Kept with the address that issued it, the one this answer came from
                // (`Issued`); without memory for the address it is not kept.
                const kept = if (ticket) |t| (if (self.reached) |reached| entry.issued.set(gpa, t, reached) else false) else false;
                if (kept) {
                    entry.ticket_state = .ready;
                } else {
                    // `not_found` is a block that closed while the request was on its way. A
                    // block that is only looked at is nothing the user asked for: its stream
                    // tries again, and nothing is reported.
                    if (err) |e| if (!entry.watched and !std.mem.eql(u8, e.code, "not_found")) self.noteResponseError(e);
                    entry.ticket_state = .failed;
                }
                self.lock.signal();
            },
            .write => |serial| {
                if (err) |e| self.noteResponseError(e);
                const entry = self.entryBySerial(serial) orelse return;
                entry.write_inflight = false;
                if (err != null) self.dropRefusedPaste(entry);
                self.flushInput(entry);
            },
            .take => |serial| {
                const entry = self.entryBySerial(serial) orelse return;
                entry.size.take_inflight = false;
                // A refusal (say, the block closed on the way) is nothing the user did,
                // and nothing sends the take again by itself.
                if (err != null) return self.sizeStep(entry, .refused);
                // A take that succeeded made this client the owner. The answer may list no
                // blocks; one that names another client says the block was taken again.
                entry.size.owned = true;
                for (model.items(model.get(payload orelse .null, "blocks"))) |b| {
                    if (!std.mem.eql(u8, model.str(model.get(b, "block_id")) orelse "", entry.id)) continue;
                    if (model.str(model.get(b, "owner"))) |owner| entry.size.owned = self.isMe(owner);
                }
                // A pane shown again while this take was in flight still wants its own.
                self.sizeStep(entry, .answered);
                self.syncTheme(entry);
            },
            .resize => |serial| {
                const e = err orelse return;
                // A block without the method (#1388) will not have it for the same size either.
                if (std.mem.eql(u8, e.code, "method_not_found")) return;
                // The server does not hold this size: the next fit asks again.
                const entry = self.entryBySerial(serial) orelse return;
                entry.size.asked = null;
            },
            .lead_process => |serial| {
                const lead = self.leadBySerial(serial) orelse return;
                lead.process.inflight = false;
                const newer = lead.process.again;
                if (newer) self.requestLeadProcess(lead);
                // Nothing tells of a later change in a session that is not attached (#1333).
                self.setLeadAtPrompt(lead, !newer and err == null and self.isAttached(lead.session) and
                    tab_meta.atPrompt(payload orelse .null));
                if (err != null) return;
                var buf: [std.fs.max_path_bytes + 1]u8 = undefined;
                const info = processInfo(&buf, payload orelse .null);
                if (!std.mem.eql(u8, lead.agent orelse "", info.agent orelse "")) self.dirty = true;
                // Two entry scripts can change the tile without changing the process name.
                if (!std.mem.eql(u8, lead.process_glyph orelse "", info.glyph orelse "")) self.dirty = true;
                lead.agent = info.agent;
                lead.process_glyph = info.glyph;
                if (info.home.len > 0) self.setText(&self.home, info.home);
                self.setText(&lead.program, info.program);
                self.setText(&lead.cwd, info.cwd);
            },
            .lead_status => |serial| {
                const lead = self.leadBySerial(serial) orelse return;
                defer self.openWaitingTab();
                lead.status.inflight = false;
                if (lead.status.again) self.requestLeadStatus(lead);
                if (err != null) return;
                const worst = worstActivity(payload orelse .null);
                const details = tab_meta.Details.read(payload orelse .null, worst.activity, worst.since);
                const changed = lead.tab_report.replace(self.gpa, details) catch false;
                if (!changed and worst.activity == lead.activity and worst.since == lead.since) return;
                lead.activity = worst.activity;
                lead.since = worst.since;
                self.dirty = true;
            },
            .lead_resume => |serial| {
                const lead = self.leadBySerial(serial) orelse return;
                self.finishLeadResume(lead, if (err == null) payload else null);
            },
            .entry_title => |q| {
                const entry = self.entryBySerial(q.serial) orelse return;
                if (err != null or q.revision != entry.title_revision) return;
                if (model.str(model.get(payload orelse .null, "title"))) |title| self.setEntryTitle(entry, title);
            },
            .lead_title => |q| {
                const lead = self.leadBySerial(q.serial) orelse return;
                lead.title_refresh.inflight = false;
                if (lead.title_refresh.again) self.requestLeadTitle(lead);
                if (err != null or q.revision != lead.title_revision) return;
                if (model.str(model.get(payload orelse .null, "title"))) |title| _ = self.setTitle(&lead.title, title);
            },
            // A close that failed closed nothing: nothing is held for an undo (#631).
            .close, .command, .split_asked => {
                self.closeAnswered(request_id, err == null);
                self.balanceAnswered(request_id, payload, err != null);
                self.heldInputAnswered(request_id, payload, err);
                if (err) |e| {
                    if (pending == .close) self.noteCloseError(e) else self.noteResponseError(e);
                }
            },
            // The answer of an undo carries all it needs (`UndoAsk`): it is for the close it asked
            // for. One made after that replaced the kept close, and is left as it is (#631).
            .undo_close => |sent| {
                const own = if (self.kept_close) |kept| kept.undo_request == request_id else false;
                // `not_found`: nothing was held, so nothing changed and nothing is said.
                if (err) |e| {
                    if (!std.mem.eql(u8, e.code, "not_found")) self.noteResponseError(e);
                    if (own) self.endUndoClose();
                    return;
                }
                // The answer names what came back. A destroyed session comes back attached to
                // no client, and at revision 22 no event says it is back: it is asked for
                // again (`sessionBack`), and shown again when it was the session shown and the
                // person chose no other since.
                if (sent.destroyed) {
                    const back = protocol.undoCloseAnswer(payload orelse .null);
                    const session = if (back) |b| b.session else sent.session;
                    if (std.mem.eql(u8, session, sent.session))
                        self.sessionBack(session, sent.shown and sent.selects == self.explicit_selects, sent.close);
                }
                if (own) self.endUndoClose();
            },
            // The tab the `newWindow` intent asked for: the app is told the id its answer named (#634).
            .new_tab => |asked| {
                if (err) |e| {
                    self.heldInputAnswered(request_id, null, e);
                    return self.noteResponseError(e);
                }
                const window = model.str(model.get(payload orelse .null, "window_id")) orelse return;
                self.noteCreated(asked.session, window, asked.tag);
                self.heldInputAnswered(request_id, payload, null);
            },
            .layer_box => {
                self.layerBoxAnswered(request_id, payload);
                if (err) |e| self.noteResponseError(e);
            },
            .float_sent => {
                self.floatAnswered(request_id, payload, err != null);
                if (err) |e| self.noteResponseError(e);
            },
            .focus_picked => |serial| {
                if (err) |e| self.noteResponseError(e);
                const p = if (self.picked) |*p| p else return;
                if (p.serial != serial) return;
                // Refused: the state goes back to the tab the server names.
                if (err != null) return self.settlePicked();
                const held: i64 = if (self.view) |v| v.revision else -1;
                const revision = model.int(model.get(payload orelse .null, "revision")) orelse held + 1;
                p.revision = revision;
                // The held view may be that new already; else it is read, also when the
                // focus changed nothing an event tells of.
                self.keepPicked();
                if (self.picked != null and self.want_revision < revision) {
                    self.want_revision = revision;
                    self.requestView();
                }
            },
            .new_tab_pwd => |question| {
                // The directory the shell reported, else the one the tab shows.
                var buf: [std.fs.max_path_bytes + 1]u8 = undefined;
                const reported = if (err == null)
                    model.reportedPath(&buf, model.str(model.get(payload orelse .null, "pwd")) orelse "")
                else
                    null;
                const there = self.stillThere(question.block, question.rex_host, err);
                const rex_host = if (there) hostNamed(question.rex_host) else null;
                const cwd = if (there) reported orelse (if (question.cwd.len > 0) question.cwd else null) else null;
                self.heldInputFollows(request_id);
                if (question.floating) {
                    const tab = if (question.window.len > 0) question.window else null;
                    self.sendCreateFor(question.session, protocol.methods.newLayer, protocol.newLayer(gpa, question.session, rex_host, tab, float_move.floated, cwd, &self.createKey()), .command);
                } else {
                    self.sendNewTab(question.session, rex_host, cwd, question.tag, question.start);
                }
            },
            .new_split_pwd => |question| {
                // The directory the shell reported, else the one the pane shows.
                var buf: [std.fs.max_path_bytes + 1]u8 = undefined;
                const reported = if (err == null)
                    model.reportedPath(&buf, model.str(model.get(payload orelse .null, "pwd")) orelse "")
                else
                    null;
                const there = self.stillThere(question.anchor, question.rex_host, err);
                const rex_host = if (there) hostNamed(question.rex_host) else null;
                const cwd = if (there) reported orelse (if (question.cwd.len > 0) question.cwd else null) else null;
                self.heldInputFollows(request_id);
                const request = self.next_id;
                const split = protocol.newSplit(gpa, question.session, rex_host, question.anchor, question.direction, cwd, &self.createKey());
                self.sendCreateFor(question.session, protocol.methods.newSplit, split, self.splitAsked(question.session));
                if (self.view) |v| if (std.mem.eql(u8, v.session, question.session)) {
                    self.expectBalance(request, question.anchor, true);
                };
            },
            // `handleIncoming` takes a mark's answer: it knows the answer's count.
            .url_mark => {},
            .clipboard_read => self.clipboardReadAnswered(request_id, payload, err),
            // Input for a block of another creator (#1220). Typed while its plugin went down, it
            // fails until a view says so: the view is read again, once for many keys, and none
            // of them is reported. A block or session that is gone is told by its own event.
            .block_input => |serial| {
                const e = err orelse return;
                if (std.mem.eql(u8, e.code, "block_unavailable")) {
                    if (self.entryBySerial(serial)) |entry| if (!entry.watched) self.requestView();
                    return;
                }
                if (std.mem.eql(u8, e.code, "not_found") or std.mem.eql(u8, e.code, "session_not_found")) return;
                self.noteResponseError(e);
            },
            .silent => {},
        }
    }

    /// The error of a close or destroy request.
    fn noteCloseError(self: *Core, e: protocol.ResponseError) void {
        // Already closed, by this client or another: what the user asked for.
        if (std.mem.eql(u8, e.code, "not_found") or std.mem.eql(u8, e.code, "session_not_found")) return;
        self.noteResponseError(e);
    }

    fn noteServerInstance(self: *Core, status: json.Value) void {
        const id = switch (model.get(status, "instance_id") orelse .null) {
            .null => "",
            .string => |value| value,
            else => return,
        };
        if (self.server_instance_id) |before| if (std.mem.eql(u8, before, id)) return;
        const copy = self.gpa.dupe(u8, id) catch return;
        if (self.server_instance_id) |before| self.gpa.free(before);
        self.server_instance_id = copy;
        self.dirty = true;
    }

    fn applyBootstrap(self: *Core, payload: json.Value) void {
        self.setSessions(model.get(model.get(payload, "attach_all") orelse .null, "sessions"));
        if (model.get(payload, "server_status")) |status| {
            if (status == .object and model.get(status, "instance_id") != null) self.noteServerInstance(status);
        }
        self.ready = true;
        // First on this connection, before new work: the creates whose answer the link before
        // took with it (#796).
        self.sendCreatesAgain();
        // Velo came to the screen while this link was not ready: the server may have sent a
        // request before that, and the mark the core could not send then goes out now (#559).
        if (self.url_gate.again()) |mark| self.sendScreenMark(mark);
        // A request read before this answer could not be answered over the link: its caller
        // hears now, and does not wait out its limit (#563).
        if (self.url_reply_held) |held| {
            self.url_reply_held = null;
            _ = self.sendRequest(protocol.methods.clientReply, held, .silent);
        }
        self.ever_connected = true;
        self.status = .connected;
        self.dirty = true;
        // With a fence the bootstrap attached nothing, so that no session is named before
        // its label is known. A selection the list does not hold is none of this core's.
        const fenced = self.fence_prefix.len > 0;
        if (fenced) if (self.selected) |s| if (!self.exists(s)) self.setSelected(null);

        _ = self.sendRequest(protocol.methods.whoami, &.{}, .whoami);
        self.declareActions();
        if (self.pane_watches) |watches| for (watches.items) |*w| self.requestPaneBaseline(w);

        // `selected_session` when the server picked, `attached_sessions` when we named
        // them: this connection is attached to every one of them from here on. With a
        // fence neither was asked for: one that is reported all the same is let go before
        // anything is made for it, unless it is the selection of this core.
        var picked: ?json.Value = null;
        var first: ?json.Value = null;
        var named: ?json.Value = null;
        if (model.get(payload, "selected_session")) |s| if (s == .object) {
            if (!self.letGo(s)) picked = s;
        };
        if (picked) |s| if (attachedId(s)) |id| {
            self.noteAttachment(id, .attached);
            if (self.isSelected(id)) named = s;
        };
        for (model.items(model.get(payload, "attached_sessions"))) |s| {
            if (self.letGo(s)) continue;
            const id = attachedId(s) orelse continue;
            self.noteAttachment(id, .attached);
            if (first == null) first = s;
            if (named == null and self.isSelected(id)) named = s;
        }
        // The one to show: the selected session; with none selected the server's pick, else
        // the first it attached; none for a parked core, which stays attached to them all.
        const chosen = if (self.selected != null) named else if (self.auto_pick) picked orelse first else null;
        const view = if (chosen) |c| model.get(c, "view") else null;
        // The sessions the answer lists and did not attach: a first connection, a fence.
        // Before the one to show is picked, so that `syncFollows` waits for these answers
        // instead of asking `session.view` for the views they bring (#516). The selected
        // session's attach is asked first, as the bootstrap names it (#505): `showSelected`
        // would have asked for it before the others did. One the list no longer holds is
        // none of this core's; the pick below says so.
        if (self.selected) |s| if (self.listed(s)) self.requestAttach(s);
        self.syncAttachments();
        // Every attached session this answer does not show starts its follow from the view
        // the answer carried for it (#516): no `session.view` is asked for it until an
        // event names a newer revision.
        const chosen_id = if (chosen) |c| attachedId(c) else null;
        if (picked) |s| self.seedFollow(s, chosen_id);
        for (model.items(model.get(payload, "attached_sessions"))) |s| self.seedFollow(s, chosen_id);
        if (model.str(model.get(view orelse .null, "session_id"))) |session| {
            if (!self.isSelected(session)) self.setSelected(session);
            self.applyView(view, model.get(payload, "data_tickets"), .bootstrap);
        } else if (self.selected != null) {
            if (fenced) {
                // The list holds it: attach it now. Panes that outlived the last
                // connection stay, and their streams wait for the answer.
                self.resume_pending = self.hasPanes();
                self.showSelected();
            } else {
                // The session we asked for is gone.
                self.setSelected(null);
            }
        }
        self.pickSession();
        // Every other session's view comes from its attach answer (#516); events keep it
        // current, and one is asked for only when an answer brought none.
        self.syncFollows();
        self.restartWatched();

        if (self.refresh_pending) {
            self.refresh_pending = false;
            self.requestList();
            self.requestView();
        }
        // Wait for this link's terminal capabilities before offering either command, and
        // before asking a pane what resumes (#800).
        self.can_clear_terminal = false;
        self.can_reset_terminal = false;
        self.resume_records_offered = false;
        self.theme_offered = false;
        self.fs_upload_offered = false;
        self.shell_helper_offered = false;
        self.can_upload_to_shell_folder = false;
        _ = self.sendRequest(protocol.methods.listCreators, &.{}, .creators);
        // Diagnostics never hold up bootstrap or turn an unavailable method into a connection error.
        _ = self.sendRequest(protocol.methods.serverVersion, &.{}, .server_version);
        // One that cannot even be asked says nothing either.
        if (!self.sendRequest(protocol.methods.serverStatus, &.{}, .server_status)) self.server_said = true;
        // Whether the server has `session.new_layer`: a request it cannot act on (#664).
        if (protocol.newLayerCheck(self.gpa, float_move.floated, &self.createKey())) |check| {
            _ = self.sendRequest(protocol.methods.newLayer, check, .new_layer_check);
        } else |_| {}
    }

    /// With no session selected, show the first one, unless the core is parked.
    fn pickSession(self: *Core) void {
        if (self.selected != null or !self.ready or !self.auto_pick or self.sessions.items.len == 0) return;
        self.show(self.sessions.items[0].id);
    }

    /// The session a bootstrap answer's `selected_session` or `attached_sessions` entry is of.
    fn attachedId(entry: json.Value) ?[]const u8 {
        return model.str(model.get(model.get(entry, "view") orelse .null, "session_id")) orelse
            model.str(model.get(model.get(entry, "session") orelse .null, "session_id"));
    }

    fn handleEvent(self: *Core, event_session: ?[]const u8, kind_name: []const u8, payload: json.Value) void {
        // Asked of this client, whatever it shows: answered before anything else is read.
        if (std.mem.eql(u8, kind_name, "client_perform_requested")) return self.performRequested(payload);
        if (std.mem.eql(u8, kind_name, "client_performed")) return self.performEnded(payload);
        if (std.mem.eql(u8, kind_name, "client_prompt_requested")) return self.promptRequested(payload);
        if (std.mem.eql(u8, kind_name, "client_prompt_ended")) return self.promptEnded(payload);
        // Scope `all` also brings the client events and kinds a newer server adds: none of
        // them is a reason to ask the server anything.
        const Kind = enum {
            session_created,
            session_destroyed,
            session_moved,
            session_label_changed,
            window_label_changed,
            session_view_changed,
            block_owner_changed,
            block_event,
            block_closed,
            block_availability_changed,
            event_dropped,
        };
        const kind = std.meta.stringToEnum(Kind, kind_name) orelse return;
        const session = event_session orelse model.str(model.get(payload, "session_id"));
        // A session that does not exist for this core: nothing it does is a reason to
        // ask, except a label that may bring it in.
        if (self.ready and self.fence_prefix.len > 0) switch (kind) {
            .session_created => {
                const born = model.get(payload, "session") orelse .null;
                if (model.str(model.get(born, "session_id"))) |id| {
                    if (!self.admits(id, model.str(model.get(born, "label")) orelse "")) return;
                }
            },
            .session_label_changed => if (session) |s| {
                if (!self.admits(s, model.str(model.get(payload, "label")) orelse "")) {
                    // Renamed out of the prefix, or never in it.
                    self.unlist(s);
                    return;
                }
            },
            else => if (session) |s| if (!self.exists(s)) return,
        };
        if (!self.ready) {
            // The bootstrap result may or may not include this change.
            self.refresh_pending = true;
            return;
        }
        const mine = if (session) |s| self.isSelected(s) else false;
        // A block an upload made that another client now holds, or may hold since a report of its owner
        // change was dropped, is no longer that upload's to close, whether the upload took note of the
        // block's id yet or not. The same word ends the late cleanup of a block this phone asked for
        // after its waiter left, and a forward's claim to its block.
        if (std.mem.eql(u8, kind_name, "block_owner_changed")) {
            const block = model.str(model.get(payload, "block_id")) orelse "";
            if (block.len != 0) switch (blocks_mod.ownerOf(payload, "owner", self.client_id)) {
                // Another client holds the block. So may one whose new owner cannot be read or is
                // named by no one: a change of owner is no proof that the block is this phone's.
                .other, .unsaid => self.blockLetsGo(session, block),
                .mine => {
                    // Given back only in the session the notice names: another session may hold a
                    // block of the same id.
                    if (session) |s| {
                        if (self.shell_upload) |op| {
                            if (std.mem.eql(u8, op.session, s)) op.takeBack(self.gpa, block);
                        }
                    }
                    self.forwardTakesBack(session, block);
                },
            };
        } else if (std.mem.eql(u8, kind_name, "event_dropped")) {
            const event_type = model.str(model.get(payload, "event_type")) orelse "";
            if (event_type.len == 0 or std.mem.eql(u8, event_type, "block_owner_changed")) {
                const block = model.str(model.get(payload, "block_id")) orelse "";
                if (block.len != 0) {
                    self.blockLetsGo(session, block);
                } else {
                    // For the session, or for the whole link: every block each of them took note of
                    // so far, and each one a create is still waiting for the name of.
                    self.unnamedNotice(session);
                    if (self.shell_upload) |op| {
                        if (noticeNames(session, op.session)) op.letGoAll(self.gpa);
                    }
                    self.lateCleanupLetsGoAll(session);
                    self.forwardLetsGoAll(session);
                }
            }
        }
        self.services.event(self, session, kind_name, payload);
        switch (kind) {
            .session_created => {
                // Attached at once, as every session is; the list answer gives its place.
                if (model.str(model.get(model.get(payload, "session") orelse .null, "session_id")) orelse session) |born| {
                    if (self.exists(born)) self.requestAttach(born);
                }
                self.requestList();
            },
            .session_moved => self.requestList(),
            .session_destroyed => {
                const gone = session orelse return self.requestList();
                // What the server kept of this session for an undo is freed with it, a session
                // it keeps for an undo excepted: to every client that one is destroyed all the
                // same (#631).
                self.keptSessionGone(gone);
                // Shown here at once; the list answer confirms it.
                const next = if (mine and self.auto_pick) neighbour(self.sessions.items, gone) else null;
                // Forgotten: there is nothing left to detach from.
                self.forgetAttachment(gone);
                self.dropFollow(gone);
                self.removeSession(gone);
                // `next` is the id of another list entry, which the removal left alone.
                if (mine) if (next) |n| self.show(n) else self.setSelected(null);
                self.requestList();
            },
            // Only the panes of the selected session reach the size rules.
            .block_owner_changed => if (mine) {
                const entry = self.shownEntry(model.str(model.get(payload, "block_id")) orelse return) orelse return;
                entry.size.owned = self.isMe(model.str(model.get(payload, "owner")));
                self.syncTheme(entry);
            },
            .block_event => {
                if (session) |s| self.receivePaneEvent(s, payload);
                if (mine) self.handleBlockEvent(payload) else self.followedBlockEvent(payload);
            },
            .session_label_changed => {
                self.requestList();
                if (mine) self.requestView();
            },
            .window_label_changed => if (mine) self.requestView(),
            .session_view_changed => {
                const revision = model.int(model.get(payload, "revision")) orelse return;
                if (self.pane_watches) |watches| for (watches.items) |*w| {
                    if (std.mem.eql(u8, w.target.session, session orelse return)) w.revision = @max(w.revision, revision);
                };
                self.sessionRevision(session orelse return, revision);
            },
            // A block of the session went unavailable, or is back (#1220). The event changes no
            // revision, so the view is read whatever revision is held, and many such events read
            // it once (`requestView`, `requestFollowView`). A block back reads the view before
            // its stream opens again: it may present another interface now.
            .block_availability_changed => {
                const s = session orelse return;
                const block = model.str(model.get(payload, "block_id")) orelse "";
                if ((model.get(payload, "availability") orelse .null) == .null) {
                    if (self.entries.get(block)) |entry| if (std.mem.eql(u8, entry.session, s)) {
                        entry.recovered = true;
                        self.setAtPrompt(entry, false);
                    };
                }
                // Stop reads now, even if no view ever shows the block as unavailable.
                for ([_]*std.StringHashMapUnmanaged(*Lead){ &self.leads, &self.beside, &self.stashed }) |map| {
                    const lead = map.get(block) orelse continue;
                    if (std.mem.eql(u8, lead.session, s)) self.pauseLead(lead);
                }
                if (mine) {
                    self.view_floor = self.next_id;
                    self.requestView();
                } else if (self.follows.get(s)) |follow| {
                    follow.view_floor = self.next_id;
                    self.requestFollowView(follow);
                }
            },
            // The server freed a block. One it kept for an undo sends this only at the end of
            // its hold (#631).
            .block_closed => self.blockClosed(session, payload),
            .event_dropped => if (session == null) {
                if (!std.mem.eql(u8, model.str(model.get(payload, "event_type")) orelse "", "hosts_changed"))
                    self.requestList();
            } else if (mine) {
                self.requestView();
                const block = model.str(model.get(payload, "block_id")) orelse "";
                if (self.stashed.get(block)) |lead| self.requestLead(lead);
                if (std.mem.eql(u8, model.str(model.get(payload, "event_type")) orelse "", "block_event") and
                    std.mem.eql(u8, model.str(model.get(payload, "block_event_name")) orelse "", "program_resume_changed"))
                {
                    // The snapshot was lost. A minimized row already asked in requestLead.
                    self.setResumeRecord(block, .{});
                    if (self.shownEntry(block)) |entry| if (!entry.minimized_preview) self.requestResume(entry);
                }
                // What runs in a shown pane, or its reports, changed unheard: a close goes by both (#1333).
                if (std.mem.eql(u8, model.str(model.get(payload, "event_type")) orelse "", "block_event")) {
                    const name = model.str(model.get(payload, "block_event_name")) orelse "";
                    if (self.shownEntry(block)) |entry| {
                        if (std.mem.eql(u8, name, "process_changed")) {
                            self.setAtPrompt(entry, false);
                            self.requestProcess(entry);
                        } else if (std.mem.eql(u8, name, "program_status_changed") or std.mem.eql(u8, name, "program_status_removed")) {
                            self.requestProgramStatus(entry);
                        }
                    }
                }
                if (std.mem.eql(u8, model.str(model.get(payload, "event_type")) orelse "", "block_event") and
                    std.mem.eql(u8, model.str(model.get(payload, "block_event_name")) orelse "", "title_changed"))
                {
                    const entry = self.shownEntry(model.str(model.get(payload, "block_id")) orelse return) orelse return;
                    self.requestEntryTitle(entry);
                }
                // A `ports_changed` the server dropped is a change of the followed pane's list too (#799): the list is read
                // again, as it is for the event itself. One of another pane asks nothing.
                if (std.mem.eql(u8, model.str(model.get(payload, "event_type")) orelse "", "block_event") and
                    std.mem.eql(u8, model.str(model.get(payload, "block_event_name")) orelse "", "ports_changed"))
                {
                    self.portsChanged(model.str(model.get(payload, "block_id")) orelse return);
                }
            } else if (self.follows.get(session.?)) |follow| {
                self.requestFollowView(follow);
                const block = model.str(model.get(payload, "block_id")) orelse "";
                if (self.leads.get(block)) |lead| self.requestLead(lead);
                if (self.beside.get(block)) |other| self.requestBeside(other);
            },
        }
    }

    /// `session` is at `revision` on the server: from its `session_view_changed` or from the
    /// answer of a command that changed it. A selected session reads its view when the held
    /// one is older; a followed session does so through `followRevision`.
    fn sessionRevision(self: *Core, session: []const u8, revision: i64) void {
        if (!self.isSelected(session)) {
            if (self.follows.get(session)) |follow| self.followRevision(follow, revision);
            return;
        }
        if (revision > self.want_revision) self.want_revision = revision;
        if (self.view) |v| {
            if (revision > v.revision) self.requestView();
        } else if (self.isAttached(session)) {
            // Attached without a view (its view request failed): read it now, unless a
            // request is on its way (#600). With the attach answer on its way that answer
            // brings the view, and `installView` compares it with `want_revision`.
            self.adopt();
        }
    }

    // ---------------------------------------------------------- undo a close (#631)
    //
    // A person's close requests a 60-second hold using the negotiated revision's field. The
    // server keeps the programs running outside the view. `client.undo_close` restores the same
    // IDs. The history belongs to the control connection: a new connection has none.
    // The core keeps the last such close (`kept_close`) and the state says whether an
    // undo can be asked for now (`undoCloseAvailable`); Velo offers no redo.

    /// Capture the target while the view still contains it. Queueing the request suspends Undo;
    /// it does not commit the close or discard the previous successful hold. `hold_secs` is what
    /// the close asked the server to keep it for, which sets how long the core keeps it.
    fn keptForUndo(self: *Core, request: u64, session: []const u8, closed: Closed, hold_secs: u16) Allocator.Error!void {
        const gpa = self.gpa;
        const owner = try gpa.dupe(u8, session);
        errdefer gpa.free(owner);
        var blocks: std.ArrayList([]u8) = .empty;
        errdefer {
            for (blocks.items) |id| gpa.free(id);
            blocks.deinit(gpa);
        }
        switch (closed) {
            .pane => |block| {
                try blocks.ensureUnusedCapacity(gpa, 1);
                blocks.appendAssumeCapacity(try gpa.dupe(u8, block));
            },
            .tab => |window| if (self.viewOf(session)) |view| for (view.windows) |w| {
                if (!std.mem.eql(u8, w.id, window)) continue;
                try blocks.ensureUnusedCapacity(gpa, w.blocks.len + w.hidden.len);
                for (w.blocks) |b| blocks.appendAssumeCapacity(try gpa.dupe(u8, b.id));
                for (w.hidden) |b| blocks.appendAssumeCapacity(try gpa.dupe(u8, b.id));
            },
            .session => {},
        }
        const destroyed = closed == .session;
        try self.pending_closes.append(gpa, .{
            .session = owner,
            .blocks = blocks,
            .request = request,
            .destroyed = destroyed,
            .shown = destroyed and self.isSelected(session),
            .sent_ms = ds.nowMs(self.io),
            .hold_ms = @as(i64, hold_secs) * 1_000 + undo_hold_grace_ms,
            .selects = self.explicit_selects,
        });
        self.last_close_sent = request;
        self.dirty = true;
    }

    /// Nothing is kept for `client.undo_close` any more: the undo was answered, nothing was
    /// closed, the hold ended, or the session or the link went (#631).
    fn endUndoClose(self: *Core) void {
        if (self.kept_close) |*kept| kept.deinit(self.gpa);
        self.kept_close = null;
        self.dirty = true;
    }

    /// The Android owner is being destroyed. Stop accepting close answers and return its final
    /// success watermark under the same lock, even if its last state has not reached main.
    /// The core itself can stay until a worker of the app is done: a forward that one still waits to
    /// make is not made any more (#1421).
    pub fn retireCloses(self: *Core) u64 {
        self.lock.lock();
        defer self.lock.unlock();
        self.retired = true;
        self.lock.signal();
        self.clearPendingCloses();
        self.endUndoClose();
        return self.last_close_confirmed;
    }

    fn clearPendingCloses(self: *Core) void {
        for (self.pending_closes.items) |*k| k.deinit(self.gpa);
        self.pending_closes.deinit(self.gpa);
        self.pending_closes = .empty;
    }

    fn undoCloseId(self: *const Core) u64 {
        if (self.pending_closes.items.len != 0) return 0;
        const kept = self.kept_close orelse return 0;
        return if (kept.undo_request == 0) kept.request else 0;
    }

    /// Intent `undoClose`: `client.undo_close`, on the connection that made the close. From
    /// here nothing is asked for, whatever the answer: the closes the server's history holds
    /// before this one stay there.
    fn undoClose(self: *Core, request: u64) void {
        _ = self.undoHoldOver(ds.nowMs(self.io));
        if (self.undoCloseId() != request) return;
        const kept = &self.kept_close.?;
        const sent = UndoAsk.create(self.gpa, kept) catch return;
        const payload = protocol.clientUndoClose(self.gpa) catch return sent.free(self.gpa);
        kept.undo_request = self.next_id;
        if (!self.sendRequest(protocol.methods.clientUndoClose, payload, .{ .undo_close = sent })) {
            kept.undo_request = 0;
            return sent.free(self.gpa);
        }
        self.dirty = true;
    }

    /// The hold on the kept close is over at `now` and nothing else ended it: a destroyed
    /// session and a tab of unknown blocks send no `block_closed` (#631). It is let go, and
    /// the state says so. Each close ends by the hold it was sent with (#793).
    fn undoHoldOver(self: *Core, now: i64) bool {
        var ended = false;
        if (self.kept_close) |k| if (now - k.sent_ms >= k.hold_ms) {
            self.endUndoClose();
            ended = true;
        };
        var i: usize = 0;
        while (i < self.pending_closes.items.len) {
            const waiting = self.pending_closes.items[i];
            if (now - waiting.sent_ms < waiting.hold_ms) {
                i += 1;
                continue;
            }
            var expired = self.pending_closes.orderedRemove(i);
            expired.deinit(self.gpa);
            self.dirty = true;
            ended = true;
        }
        return ended;
    }

    /// How long the writer waits for the next hold to end, among the one kept and the ones
    /// still waiting; null when nothing is held.
    fn undoHoldLeft(self: *const Core, now: i64) ?i64 {
        var left: ?i64 = null;
        if (self.kept_close) |k| left = k.sent_ms + k.hold_ms - now;
        for (self.pending_closes.items) |k| {
            const one = k.sent_ms + k.hold_ms - now;
            left = if (left) |old| @min(old, one) else one;
        }
        return if (left) |l| @max(0, l) else null;
    }

    fn closeAnswered(self: *Core, request: u64, success: bool) void {
        for (self.pending_closes.items, 0..) |k, i| {
            if (k.request != request) continue;
            var answered = self.pending_closes.orderedRemove(i);
            if (success and request > self.last_close_confirmed) {
                self.last_close_confirmed = request;
                self.endUndoClose();
                if (!answered.invalid) self.kept_close = answered else answered.deinit(self.gpa);
            } else answered.deinit(self.gpa);
            _ = self.undoHoldOver(ds.nowMs(self.io));
            self.dirty = true;
            return;
        }
    }

    /// `client.undo_close` brought the destroyed session `session` back (#631). To every
    /// client it was destroyed, so none is attached to it, and at revision 22 no event says it
    /// is back. It is asked for as a session that appears: the list, whose answer attaches it
    /// again, and shows it again when it was the session shown (`shown`).
    fn sessionBack(self: *Core, session: []const u8, shown: bool, request: u64) void {
        self.requestList();
        if (shown and request > self.last_undo_shown) {
            self.last_undo_shown = request;
            const copy = self.gpa.dupe(u8, session) catch return;
            if (self.undo_show) |old| self.gpa.free(old);
            self.undo_show = copy;
        }
    }

    /// The list answer names the session an undo brought back, to show again (#631): shown
    /// now, as it was when it was destroyed. A list that does not name it leaves the wish,
    /// as one read before the undo may.
    fn showUndone(self: *Core) void {
        const session = self.undo_show orelse return;
        if (!self.listed(session)) return;
        // `show` reads the id, so the wish is let go once it has run.
        defer self.freeUndoShow();
        if (!self.isSelected(session)) self.show(session);
    }

    fn freeUndoShow(self: *Core) void {
        if (self.undo_show) |old| self.gpa.free(old);
        self.undo_show = null;
    }

    /// The server freed a block (`block_closed`) (#631). While it holds a block for
    /// `client.undo_close` it sends none for it, so this ends the hold of a block it kept:
    /// the last of them ends what can be undone.
    fn blockClosed(self: *Core, session: ?[]const u8, payload: json.Value) void {
        const owner = session orelse return;
        const block = model.str(model.get(payload, "block_id")) orelse return;
        for (self.pending_closes.items) |*k| removeHeldBlock(self.gpa, k, owner, block);
        if (self.kept_close) |*k| {
            removeHeldBlock(self.gpa, k, owner, block);
            if (k.invalid) self.endUndoClose();
        }
    }

    fn removeHeldBlock(gpa: Allocator, kept: *KeptClose, owner: []const u8, block: []const u8) void {
        if (!std.mem.eql(u8, owner, kept.session)) return;
        for (kept.blocks.items, 0..) |id, i| {
            if (!std.mem.eql(u8, id, block)) continue;
            gpa.free(kept.blocks.orderedRemove(i));
            if (kept.blocks.items.len == 0) kept.invalid = true;
            return;
        }
    }

    fn keptSessionGone(self: *Core, session: []const u8) void {
        for (self.pending_closes.items) |*k| {
            if (!k.destroyed and std.mem.eql(u8, k.session, session)) k.invalid = true;
        }
        const kept = self.kept_close orelse return;
        if (!kept.destroyed and std.mem.eql(u8, kept.session, session)) self.endUndoClose();
    }

    // ------------------------------------------------------- client actions (#546)

    /// The answers the core gives a request it keeps or hands on when it ends them itself.
    const Words = struct { away: url_open.Refusal, late: url_open.Refusal, untaken: url_open.Refusal };

    /// The words for the action `name`: a link's own (`UrlOpen`), which speak of a link, or the
    /// other actions' (`Actions`).
    fn words(name: []const u8) Words {
        return if (std.mem.eql(u8, name, url_open.action))
            .{ .away = url_open.was_away, .late = url_open.too_late, .untaken = url_open.untaken }
        else
            .{ .away = client_actions.was_away, .late = client_actions.too_late, .untaken = client_actions.untaken };
    }

    fn untakenFor(name: []const u8) url_open.Refusal {
        return words(name).untaken;
    }

    /// Declares the actions this client performs itself (`client.keymap`,
    /// `Actions.keymap_payload`), once per connection and only while the person has them on.
    /// The server keeps the list until the client ends, and an empty list does not clear it: a
    /// request that comes after the person turned them off is answered `not_supported`
    /// (`performRequested`).
    fn declareActions(self: *Core) void {
        if (!self.remote_control or self.actions_declared or !self.ready) return;
        const payload = self.gpa.dupe(u8, client_actions.keymap_payload) catch return;
        self.actions_declared = self.sendRequest(protocol.methods.clientKeymap, payload, .silent);
    }

    /// A `client_perform_requested` event: another client of the server asks this one to
    /// perform an action (`client.perform`, as `rex open` does). Every request is answered,
    /// and at once unless the app would perform it: the server keeps the asking client waiting,
    /// also for a client that declared no action. A request is answered by its action's rule:
    /// a link's `UrlOpen.decide`, the others' `Actions.decide`, which reads the same gates.
    ///
    /// A request the app would perform stays with the core until it knows that its caller
    /// still waits (`keepAction`): the request says nothing of when it was made, and the
    /// phone may read it long after its caller gave up (#559).
    fn performRequested(self: *Core, payload: json.Value) void {
        const call = model.str(model.get(payload, "call_id")) orelse return;
        // The server sends a client one request at a time: the one kept here is over. It is
        // answered all the same, as one the server said ended.
        self.lateUrlKept();
        if (self.callback_consent != null and !std.mem.eql(u8, self.url_call.?, call)) self.dropUrlCall();
        self.url_gate.read();
        self.url_seq = self.event_seq;
        const there = self.url_gate.there(self.event_seq);
        // Read while Velo was not there: the request behind it in the server's line was asked
        // while Velo was away too, so the gate stays shut until that line is empty
        // (`UrlOpen.Gate.refused`). A mark that is owed goes out after this request's answer.
        defer {
            if (!there) self.url_gate.refused(self.url_seq);
            if (self.url_gate.again()) |mark| self.sendScreenMark(mark);
        }
        const name = model.str(model.get(payload, "action")) orelse "";
        const args = model.get(payload, "args");
        const session = model.str(model.get(payload, "session_id"));
        const block = model.str(model.get(payload, "block_id"));
        const requester = model.str(model.get(model.get(payload, "requester") orelse .null, "client_id")) orelse "";
        const through = self.forwardPane(block);
        const now = ds.nowMs(self.io);
        // The tabs a tab action names, and the one shown when none is named. An allocation
        // that fails leaves none known: such a request is refused then, and nothing is done
        // on a guess.
        const tabs = self.knownTabs() catch &.{};
        defer if (tabs.len > 0) self.gpa.free(tabs);
        switch (client_actions.decide(name, args, .{
            .enabled = self.remote_control,
            .link_taken = self.host.onUrlOpen != null,
            .action_taken = self.host.onAction != null,
            .context = self.callContext(session, block),
            .pane = through != null,
            .soon = self.url_pace.soon(now),
            .there = there,
            .sessions = self.sessions.items,
            .tabs = tabs,
            .shown_tab = self.shownTab(),
        })) {
            .refuse => |refusal| self.replyPerformed(call, refusal, .null),
            .hold => |refusal| {
                self.url_pace.mark(now);
                self.replyPerformed(call, refusal, .null);
            },
            // `decide` lets through only a request the app is to perform; a link is one with a url.
            .perform => |perform| {
                var target = through;
                if (perform == .link and perform.link == .callback) {
                    const pane_id = block orelse return self.replyPerformed(call, wrongCallbackPane, .null);
                    // A sign-in callback is found among the ports of a terminal of Rex's own (#1220).
                    if (self.composerGeneration(session orelse "", pane_id) == 0 or self.shellEntry(pane_id) == null)
                        return self.replyPerformed(call, wrongCallbackPane, .null);
                    target = pane_id;
                }
                self.keepAction(call, perform, model.str(model.get(args orelse .null, "url")) orelse "", target, requester, session, block) catch self.replyPerformed(call, untakenFor(perform.action()), .null);
            },
        }
    }

    const wrongCallbackPane: url_open.Refusal = .{ .code = .refused, .message = "Open the requesting pane in Velo before forwarding its sign-in callback." };
    const unknown_machine: url_open.Refusal = .{ .code = .refused, .message = "Velo does not know yet which machine the requesting pane runs on. Try again." };

    const no_file_pane: url_open.Refusal = .{ .code = .refused, .message = "Velo downloads a file through a terminal on its screen that runs on the file's machine. Open one in Velo first." };

    /// Keeps a request the app would perform, and sends a mark after it. The app gets the
    /// request when the server answers the mark (`urlMarked`), unless the server said before
    /// that the request ended (`performEnded`) or sent the next one.
    /// `session` and `block` are the pane the request names.
    fn keepAction(self: *Core, call: []const u8, perform: client_actions.Perform, url: []const u8, through: ?[]const u8, requester: []const u8, session: ?[]const u8, block: ?[]const u8) Allocator.Error!void {
        const gpa = self.gpa;
        const handed = switch (perform) {
            .link => |target| try url_open.handoff(gpa, call, url, target, through),
            .deed => |deed| try client_actions.handoff(gpa, call, deed),
        };
        defer gpa.free(handed);
        const text = try std.mem.concat(gpa, u8, &.{ call, handed });
        errdefer gpa.free(text);
        const from = try gpa.dupe(u8, requester);
        errdefer gpa.free(from);
        const callback: ?CallbackConsent = if (perform == .link and perform.link == .callback)
            try .init(gpa, through.?, perform.link.callback, self.composer_gen, self.event_seq)
        else
            null;
        errdefer if (callback) |c| c.deinit(gpa);
        const asked_in: ?AskedIn = if (perform == .link and (perform.link == .loopback or perform.link == .file) and session != null and block != null)
            try .init(gpa, session.?, block.?)
        else
            null;
        errdefer if (asked_in) |pane_name| pane_name.deinit(gpa);
        if (!self.sendUrlMark(self.url_gate.check())) {
            self.url_gate.over();
            return error.OutOfMemory;
        }
        self.url_kept = .{
            .text = text,
            .call_len = call.len,
            .requester = from,
            .action = perform.action(),
            .deadline = ds.nowMs(self.io) + 9_000,
            .callback = callback,
            .asked_in = asked_in,
            .kind = switch (perform) {
                .link => |target| std.meta.activeTag(target),
                .deed => null,
            },
        };
    }

    /// A mark of Velo being on the screen. One that cannot be sent leaves Velo not there, and
    /// the core tries again when it reads a request (`UrlOpen.Gate.again`).
    fn sendScreenMark(self: *Core, mark: u64) void {
        if (!self.sendUrlMark(mark)) self.url_gate.unsent(mark);
    }

    /// A mark is a `server.whoami` sent for its answer's count alone (`seq`): the server made
    /// the events up to that count before it read the mark.
    fn sendUrlMark(self: *Core, mark: u64) bool {
        return self.sendRequest(protocol.methods.whoami, &.{}, .{ .url_mark = mark });
    }

    /// The server answered a mark with the count `seq` (`UrlOpen.Gate.answered`). For the mark of
    /// the request kept here: once the events up to that count are read and none said that the
    /// request ended, its caller still waited when the server read the mark.
    fn urlMarked(self: *Core, mark: u64, seq: i64) void {
        if (self.url_gate.answered(mark, seq, self.event_seq) == .checked) self.urlPassed();
    }

    /// The caller still waited when Rex read the mark. For a callback, pin the listener
    /// before asking the person, rather than approving whatever happens to own the port later.
    fn urlPassed(self: *Core) void {
        var kept = self.takeUrlKept() orelse return;
        if (!self.url_gate.open()) return self.refuseKept(kept, words(kept.action).away);
        if (kept.callback) |c| {
            if (self.callbackScanRefusal(kept, c)) |refusal| return self.refuseKept(kept, refusal);
            const payload = protocol.blockCall(self.gpa, self.selected.?, c.pane) catch
                return self.refuseKept(kept, words(kept.action).untaken);
            const id = self.next_id;
            if (!self.sendRequest(protocol.methods.terminalPorts, payload, .callback_ports))
                return self.refuseKept(kept, words(kept.action).untaken);
            kept.callback_scan = id;
            self.url_kept = kept;
            return;
        }
        // The port is one of the machine the pane that asked runs on, whichever pane it is forwarded
        // through (#1330). Read now: a pane made a moment ago may not have been in a view before.
        const there = if (kept.asked_in) |pane_name|
            self.askedHost(pane_name.session, pane_name.block) catch return self.refuseKept(kept, unknown_machine)
        else
            null;
        const named: ?Allocator.Error![]u8 = if (kept.kind == .file) named: {
            // A download gives a file of its pane's own machine, so the pane is one of that machine (#1343).
            const through = self.filePane(if (kept.asked_in) |pane_name| pane_name.block else null, there) orelse
                return self.refuseKept(kept, no_file_pane);
            break :named url_open.withPane(self.gpa, kept.text, through);
        } else if (there) |record| url_open.withHost(self.gpa, kept.text, record) else null;
        if (named) |made| {
            const text = made catch return self.refuseKept(kept, words(kept.action).untaken);
            self.gpa.free(kept.text);
            kept.text = text;
        }
        self.handAction(kept);
    }

    /// The other host of the pane that asked for a link (`paneHost`). A server below revision 48
    /// names none, so a pane no view tells of yet is there as one of its own machine, as ever.
    fn askedHost(self: *const Core, session: []const u8, block: []const u8) error{UnknownBlock}!?model.Id {
        return self.paneHost(session, block) catch |err|
            if ((self.control_api_revision orelse 0) < protocol.block_host_revision) null else err;
    }

    fn callbackScanRefusal(self: *Core, kept: UrlKept, consent: CallbackConsent) ?url_open.Refusal {
        if (!self.remote_control) return url_open.outcome(.callback, "off", "");
        if (!self.url_gate.open()) return words(kept.action).away;
        if (ds.nowMs(self.io) >= kept.deadline) return words(kept.action).late;
        const selected = self.selected orelse return wrongCallbackPane;
        if (self.composerGeneration(selected, consent.pane) != consent.generation) return wrongCallbackPane;
        return null;
    }

    fn callbackPorts(self: *Core, id: u64, reply: ?json.Value) void {
        var kept = self.url_kept orelse return;
        if (kept.callback_scan != id) return;
        self.url_kept = null;
        const consent = &kept.callback.?;
        if (self.callbackScanRefusal(kept, consent.*)) |refusal| return self.refuseKept(kept, refusal);
        const matched = url_open.callbackListener(reply orelse .null, consent.hint) orelse
            return self.refuseKept(kept, .{ .code = .refused, .message = "Velo could not find the sign-in listener in the requesting pane." });
        consent.watch = CallbackWatch.init(self.gpa, kept.call(), consent.pane, matched) catch
            return self.refuseKept(kept, words(kept.action).untaken);
        self.handAction(kept);
    }

    fn refuseKept(self: *Core, kept: UrlKept, refusal: url_open.Refusal) void {
        defer kept.free(self.gpa);
        self.replyPerformed(kept.call(), refusal, .null);
    }

    fn takeUrlKept(self: *Core) ?UrlKept {
        const kept = self.url_kept orelse return null;
        self.url_kept = null;
        if (kept.callback_scan) |id| _ = self.pending.remove(id);
        return kept;
    }

    fn cancelKeptCallback(self: *Core, refusal: url_open.Refusal) void {
        const kept = self.url_kept orelse return;
        if (kept.callback == null) return;
        self.url_gate.over();
        self.refuseKept(self.takeUrlKept().?, refusal);
    }

    /// A `client_performed` event: a `client.perform` request of some client ended. The event
    /// scope `all` brings every client's. One of this client says that the server's line of
    /// requests to it moves on (`UrlOpen.Gate.ended`). One for the action and from the
    /// requester of the request kept here says that request is over: its caller's wait ran
    /// out before this phone read it. The event names no call, and requests of one requester
    /// that wait in line could be told apart by nothing else. So the request is answered all
    /// the same: the server drops an answer to a call that is over (`not_found`), and a caller
    /// that waits after all hears why nothing opened.
    fn performEnded(self: *Core, payload: json.Value) void {
        if (!self.isMe(model.str(model.get(payload, "client_id")))) return;
        if (self.url_gate.ended(self.event_seq)) |mark| self.sendScreenMark(mark);
        const requester = model.str(model.get(model.get(payload, "requester") orelse .null, "client_id")) orelse "";
        const action = model.str(model.get(payload, "action")) orelse "";
        if (self.callback_consent) |c| {
            if (self.event_seq > c.seq and std.mem.eql(u8, self.callback_requester.?, requester) and
                std.mem.eql(u8, action, url_open.action)) self.dropUrlCall();
        }
        const kept = self.url_kept orelse return;
        if (!std.mem.eql(u8, action, kept.action) or !std.mem.eql(u8, requester, kept.requester)) return;
        if (kept.callback) |c| if (self.event_seq <= c.seq) return;
        self.lateUrlKept();
    }

    /// The request kept here is over. It is answered: the server drops an answer to a call
    /// that ended, and a caller that waits after all hears why nothing opened.
    fn lateUrlKept(self: *Core) void {
        const kept = self.takeUrlKept() orelse return;
        self.url_gate.over();
        self.refuseKept(kept, words(kept.action).late);
    }

    /// The link dropped: the request kept here has no call to answer.
    fn dropUrlKept(self: *Core) void {
        if (self.takeUrlKept()) |kept| kept.free(self.gpa);
        self.url_gate.over();
    }

    /// What this core knows of the session and the pane a request names. The server passes
    /// both on unchecked. A pane is looked for only in a view that is current: a pane made
    /// a moment ago is not in an older one.
    fn callContext(self: *const Core, session: ?[]const u8, block: ?[]const u8) url_open.Context {
        const s = session orelse return if (block == null) .unnamed else .unknown_pane;
        if (!self.listed(s) and !self.made.contains(s)) return .unknown_session;
        const b = block orelse return .known;
        const view = self.viewOf(s) orelse return .known;
        const current = if (self.isSelected(s))
            !self.view_inflight and view.revision >= self.want_revision
        else if (self.follows.get(s)) |follow|
            !follow.inflight and view.revision >= follow.want_revision
        else
            false;
        if (!current) return .known;
        for (view.windows) |w| {
            for (w.blocks) |known| if (std.mem.eql(u8, known.id, b)) return .known;
            for (w.hidden) |known| if (std.mem.eql(u8, known.id, b)) return .known;
            for (w.floating) |known| if (std.mem.eql(u8, known.block, b)) return .known;
        }
        return .unknown_pane;
    }

    /// The pane a request's forward is made through (`forwardOpen` takes a pane of the selected
    /// session), and the one its file is downloaded through (`downloadBegin` takes the same):
    /// the one the request names when it is shown, else the focused one, else any. Null while
    /// this remote shows no pane, as a parked core does.
    /// Only a terminal of Rex's own: a block of another creator neither forwards nor gives files (#1220).
    /// One that stands in does not say whose port it is: that is the machine of the pane the request
    /// names (`askedHost`).
    fn forwardPane(self: *const Core, named: ?[]const u8) ?[]const u8 {
        if (!self.ready or self.selected == null) return null;
        if (named) |block| if (self.shellEntry(block) != null) return block;
        if (focusedBlock(self.view)) |block| if (self.shellEntry(block) != null) return block;
        var it = self.entries.iterator();
        while (it.next()) |kv| if (!kv.value_ptr.*.watched and kv.value_ptr.*.shell and !kv.value_ptr.*.unavailable) return kv.key_ptr.*;
        return null;
    }

    /// The shown terminal a file of the machine `rex_host` (null: the server's own) is downloaded
    /// through: the pane that asked when it is shown, else the focused one, else any (#1343). Null
    /// when no shown terminal runs there.
    fn filePane(self: *const Core, asked_in: ?[]const u8, rex_host: ?model.Id) ?[]const u8 {
        if (!self.ready) return null;
        if (asked_in) |block| if (self.givesFilesOf(block, rex_host)) return block;
        if (focusedBlock(self.view)) |block| if (self.givesFilesOf(block, rex_host)) return block;
        var it = self.entries.keyIterator();
        while (it.next()) |block| if (self.givesFilesOf(block.*, rex_host)) return block.*;
        return null;
    }

    fn givesFilesOf(self: *const Core, block: []const u8, rex_host: ?model.Id) bool {
        if (self.shellEntry(block) == null) return false;
        const there = self.askedHost(self.selected orelse return false, block) catch return false;
        return std.mem.eql(u8, there orelse "", rex_host orelse "");
    }

    /// Hands a kept request to the host and keeps its call for the host's answer (`urlOpened`,
    /// `actionPerformed`). A request the host still holds is one the server gave up on, since
    /// it sends one at a time: the newer one takes its place. Takes `kept`.
    fn handAction(self: *Core, kept: UrlKept) void {
        const gpa = self.gpa;
        var owns_requester = true;
        defer if (owns_requester) gpa.free(kept.requester);
        var approval = kept.callback;
        defer if (approval) |c| c.deinit(gpa);
        defer if (kept.asked_in) |pane_name| pane_name.deinit(gpa);
        const untaken = words(kept.action).untaken;
        const held = gpa.dupe(u8, kept.call()) catch {
            defer gpa.free(kept.text);
            return self.replyPerformed(kept.call(), untaken, .null);
        };
        const note: Note = if (kept.kind != null)
            .{ .url_open = .{ .text = kept.text, .call_len = kept.call_len } }
        else
            .{ .action = .{ .text = kept.text, .call_len = kept.call_len } };
        self.notes.append(gpa, note) catch {
            defer gpa.free(kept.text);
            gpa.free(held);
            return self.replyPerformed(kept.call(), untaken, .null);
        };
        self.dropUrlCall();
        self.url_call = held;
        // A link is not logged: it may carry a sign-in code.
        if (kept.kind) |kind| {
            self.url_kind = kind;
            if (kind == .callback) {
                self.callback_requester = kept.requester;
                self.callback_deadline = kept.deadline;
                self.callback_consent = approval;
                approval = null;
                owns_requester = false;
            }
            action_log.info("{s} call {s}: handed to the app ({s})", .{ kept.action, held, @tagName(kind) });
        } else action_log.info("{s} call {s}: handed to the app", .{ kept.action, held });
    }

    fn dropUrlCall(self: *Core) void {
        if (self.url_call) |call| {
            for (self.forwards.items) |fwd| if (fwd.callback) |watch| {
                if (fwd.callback_phase == .prepared and std.mem.eql(u8, watch.call, call)) {
                    fwd.gone = true;
                    fwd.callback_until = 0;
                }
            };
            if (self.callback_consent != null) self.lock.signal();
        }
        if (self.url_call) |call| self.gpa.free(call);
        self.url_call = null;
        if (self.callback_requester) |from| self.gpa.free(from);
        self.callback_requester = null;
        self.callback_deadline = 0;
        if (self.callback_consent) |c| c.deinit(self.gpa);
        self.callback_consent = null;
    }

    /// The host's answer to the request it holds (intent `urlOpened`). An answer to another
    /// call, such as one a newer request or a dropped link ended, goes nowhere.
    fn urlOpened(self: *Core, call: []const u8, outcome: []const u8, detail: []const u8) void {
        if (!std.mem.eql(u8, self.url_call orelse return, call)) return;
        const refusal = url_open.outcome(self.url_kind, outcome, detail);
        if (refusal == null and self.url_kind == .callback) {
            if (self.replyCallback(call)) self.dropUrlCall() else self.answerUrlCall(call, url_open.outcome(.callback, "away", ""), .null);
            return;
        }
        if (refusal == null) self.url_pace.mark(ds.nowMs(self.io));
        self.answerUrlCall(call, refusal, .null);
    }

    fn replyCallback(self: *Core, call: []const u8) bool {
        if (!self.callbackAllowed(call)) return false;
        for (self.forwards.items) |fwd| if (fwd.callback) |watch| {
            if (!std.mem.eql(u8, watch.call, call) or fwd.closing or fwd.gone or fwd.callback_phase != .prepared) continue;
            const now = ds.nowMs(self.io);
            if (now >= fwd.callback_until) return false;
            const payload = protocol.clientReplyValue(self.gpa, call, .null, null) catch return false;
            const id = self.next_id;
            if (!self.sendRequest(protocol.methods.clientReply, payload, .callback_reply)) return false;
            fwd.callback_phase = .{ .replying = id };
            fwd.callback_until = @min(fwd.callback_until, now + 3000);
            self.lock.signal();
            return true;
        };
        return false;
    }

    fn callbackReplied(self: *Core, id: u64, accepted: bool) void {
        for (self.forwards.items) |fwd| {
            if (fwd.callback_phase != .replying or fwd.callback_phase.replying != id) continue;
            const now = ds.nowMs(self.io);
            if (accepted and !fwd.closing and !fwd.gone and self.ready and self.remote_control and now < fwd.callback_until) {
                fwd.callback_phase = .active;
                fwd.callback_until = now + 5 * 60_000;
                self.url_pace.mark(now);
            } else {
                fwd.gone = true;
                fwd.callback_until = 0;
            }
            self.lock.signal();
            return;
        }
    }

    /// The host's answer to a request of another action that it holds (intent
    /// `actionPerformed`, #803): `performed`, or why not (`Actions.outcome`). A list's answer
    /// (`client.shells.list`) rides in `result`, which goes back in the reply's result (#804).
    /// It starts no quiet time.
    fn actionPerformed(self: *Core, call: []const u8, outcome: []const u8, detail: []const u8, result: json.Value) void {
        self.answerUrlCall(call, client_actions.outcome(outcome, detail), result);
    }

    /// The host did not take the handoff of `call` (`Host.onUrlOpen` or `Host.onAction` said
    /// so): it did not reach the app, or the app could not read it. The request is answered
    /// all the same with `refusal`, since its caller would wait its ten seconds out. Called
    /// without `lock`.
    fn urlUntaken(self: *Core, call: []const u8, refusal: url_open.Refusal) void {
        self.lock.lock();
        defer self.release();
        self.answerUrlCall(call, refusal, .null);
    }

    fn answerUrlCall(self: *Core, call: []const u8, refusal: ?url_open.Refusal, result: json.Value) void {
        const held = self.url_call orelse return;
        if (!std.mem.eql(u8, held, call)) return;
        self.replyPerformed(held, refusal, result);
        self.dropUrlCall();
    }

    /// `client.reply` for `call`: performed, with a list's answer in the result when the app
    /// answered one (`actionPerformed`), or why not.
    fn replyPerformed(self: *Core, call: []const u8, refusal: ?url_open.Refusal, result: json.Value) void {
        const failure: ?protocol.ReplyError = if (refusal) |r| .{ .code = @tagName(r.code), .message = r.message } else null;
        action_log.info("call {s}: {s}", .{ call, if (refusal) |r| @tagName(r.code) else "performed" });
        const payload = protocol.clientReplyValue(self.gpa, call, if (refusal == null) result else .null, failure) catch return;
        // Before the link is ready nothing can be sent: the answer waits for it (`applyBootstrap`),
        // and the caller does not wait out its limit (#563).
        if (!self.ready) {
            if (self.url_reply_held) |old| self.gpa.free(old);
            self.url_reply_held = payload;
            return;
        }
        _ = self.sendRequest(protocol.methods.clientReply, payload, .silent);
    }

    // ------------------------------------------------------------- questions (#657)

    /// A `client_prompt_requested` event: a Rex action asks the person a question. The host shows
    /// it, or the core refuses it at once (`Prompt.read`).
    fn promptRequested(self: *Core, payload: json.Value) void {
        const call = model.str(model.get(payload, "call_id")) orelse return;
        const now = ds.nowMs(self.io);
        // One whose time is over is no reason to refuse the next.
        _ = self.promptOver(now);
        const verdict = script_prompt.read(self.gpa, payload, .{
            .enabled = self.remote_control,
            .listening = self.host.onPrompt != null,
            .there = self.url_gate.there(self.event_seq),
            .asking = self.prompt_open != null,
            .now_ms = now,
        }) catch return self.refusePrompt(call, script_prompt.untaken);
        switch (verdict) {
            .ignore => {},
            .refuse => |why| self.refusePrompt(call, why),
            .show => |s| self.showPrompt(s.open, s.handoff),
        }
    }

    /// Hands the question to the host and keeps it for the person's answer: the host shows none of
    /// this remote's now (`Facts.asking`). Takes both.
    fn showPrompt(self: *Core, open: script_prompt.Open, handoff: []u8) void {
        const gpa = self.gpa;
        defer gpa.free(handoff);
        const text = std.mem.concat(gpa, u8, &.{ open.call, handoff }) catch {
            defer open.deinit(gpa);
            return self.refusePrompt(open.call, script_prompt.untaken);
        };
        self.notes.append(gpa, .{ .prompt = .{ .text = text, .call_len = open.call.len, .ask = true } }) catch {
            gpa.free(text);
            defer open.deinit(gpa);
            return self.refusePrompt(open.call, script_prompt.untaken);
        };
        self.prompt_open = open;
        action_log.info("question {s}: handed to the app", .{open.call});
    }

    /// A `client_prompt_ended` event: the question ended without this phone's answer, as when
    /// another device answered it first. The host closes it, whatever the reason.
    fn promptEnded(self: *Core, payload: json.Value) void {
        const call = model.str(model.get(payload, "call_id")) orelse return;
        const open = self.prompt_open orelse return;
        if (!std.mem.eql(u8, open.call, call)) return;
        action_log.info("question {s}: ended ({s})", .{ call, model.str(model.get(payload, "reason")) orelse "" });
        self.closePrompt();
    }

    /// The question the host shows is over without its answer: the host hears that it ended.
    fn closePrompt(self: *Core) void {
        const gpa = self.gpa;
        const open = self.prompt_open orelse return;
        self.prompt_open = null;
        defer open.deinit(gpa);
        const text = script_prompt.ended(gpa, open.call) catch return;
        self.notes.append(gpa, .{ .prompt = .{ .text = text, .call_len = 0, .ask = false } }) catch gpa.free(text);
    }

    /// The question the host shows is over at `now`: the server stopped waiting for it (its
    /// `timeout_ms`). The host closes it, and a later answer is not sent; nothing goes to the
    /// server, which ended it itself.
    fn promptOver(self: *Core, now: i64) bool {
        const open = self.prompt_open orelse return false;
        if ((script_prompt.left(open, now) orelse return false) > 0) return false;
        action_log.info("question {s}: its time is over", .{open.call});
        self.closePrompt();
        return true;
    }

    /// The person's answer to the question `call` (intent `promptAnswered`). An answer to a
    /// question that ended goes nowhere, and one the question does not take is not sent: it stays open.
    fn promptAnswered(self: *Core, call: []const u8, answer: json.Value) void {
        const open = self.prompt_open orelse return;
        if (!std.mem.eql(u8, open.call, call)) return;
        const payload = (script_prompt.reply(self.gpa, open, answer) catch return) orelse {
            action_log.info("question {s}: an answer it does not take", .{call});
            return;
        };
        self.prompt_open = null;
        defer open.deinit(self.gpa);
        action_log.info("question {s}: answered", .{open.call});
        _ = self.sendRequest(protocol.methods.clientReply, payload, .silent);
    }

    /// The host did not take the question `call` (`Host.onPrompt` said so). Called without `lock`.
    fn promptUntaken(self: *Core, call: []const u8) void {
        self.lock.lock();
        defer self.release();
        self.promptDeclined(call, false);
    }

    /// The app does not show the question `call` (intent `promptDeclined`, or the host did not
    /// take it): this phone leaves it, and the other apps keep showing it. `busy`: the phone shows
    /// another remote's question, which a new one does not replace.
    fn promptDeclined(self: *Core, call: []const u8, busy: bool) void {
        const open = self.prompt_open orelse return;
        if (!std.mem.eql(u8, open.call, call)) return;
        self.prompt_open = null;
        defer open.deinit(self.gpa);
        self.refusePrompt(open.call, if (busy) script_prompt.busy else script_prompt.untaken);
    }

    /// `client.reply` for the question `call` that this phone does not show, for `why`: it takes
    /// only this phone out of it.
    fn refusePrompt(self: *Core, call: []const u8, why: protocol.ReplyError) void {
        action_log.info("question {s}: {s}", .{ call, why.code });
        const payload = protocol.clientReply(self.gpa, call, why) catch return;
        _ = self.sendRequest(protocol.methods.clientReply, payload, .silent);
    }

    fn setPaneWatches(self: *Core, value: json.Value) void {
        const next = pane_events.Watches.init(self.gpa, value) catch return;
        for (next.items) |*w| {
            if (self.pane_watches) |old| {
                for (old.items) |*prev| {
                    if (!pane_events.same(w.target, prev.target)) continue;
                    const target = w.target;
                    w.* = prev.*;
                    w.target = target;
                    prev.reports = .empty;
                    break;
                }
            }
            if (w.serial == 0) {
                w.serial = self.next_serial;
                self.next_serial += 1;
                if (self.ready) self.requestPaneBaseline(w);
            }
        }
        if (self.pane_watches) |old| old.deinit(self.gpa);
        self.pane_watches = if (next.items.len != 0) next else null;
        if (next.items.len == 0) next.deinit(self.gpa);
        self.dirty = true;
    }

    fn watchBySerial(self: *Core, serial: u64) ?*pane_events.Watch {
        const watches = self.pane_watches orelse return null;
        for (watches.items) |*w| if (w.serial == serial) return w;
        return null;
    }

    fn requestPaneBaseline(self: *Core, w: *pane_events.Watch) void {
        // A block known to be no terminal of Rex's own has no program status to read (#1220).
        if (!self.exists(w.target.session) or self.knownNoShell(w.target.block) or self.knownUnavailable(w.target.block)) return;
        const payload = protocol.blockCall(self.gpa, w.target.session, w.target.block) catch return;
        w.baseline_pending = self.sendRequest(protocol.methods.terminalProgramStatus, payload, .{ .pane_baseline = w.serial });
    }

    fn receivePaneEvent(self: *Core, session: []const u8, event: json.Value) void {
        const watches = self.pane_watches orelse return;
        const block = model.str(model.get(event, "block_id")) orelse return;
        for (watches.items) |*w| {
            if (!std.mem.eql(u8, session, w.target.session) or !std.mem.eql(u8, block, w.target.block)) continue;
            const r = (pane_events.report(self.gpa, w.target, event) catch null) orelse continue;
            w.reports.append(self.gpa, r) catch {
                self.gpa.free(r);
                continue;
            };
            self.flushPaneReports(w);
        }
    }

    fn flushPaneReports(self: *Core, w: *pane_events.Watch) void {
        if (w.reports.items.len == 0 or w.baseline_pending or w.location_pending) return;
        const s = w.target.session;
        if (!self.exists(s)) return self.finishPaneReports(w, false);
        // A reconnect can retain an old view until the new attach or follow request answers.
        const current = if (self.isSelected(s)) !self.resume_pending and self.view != null and !self.view_inflight else if (self.follows.get(s)) |f| f.asked and !f.inflight else false;
        if (current) if (self.viewOf(s)) |v| {
            if (v.revision >= w.revision) return self.finishPaneReports(w, pane_events.contains(v, w.target));
        };
        // A parked host needs only the location, never an attach or a terminal stream.
        const payload = protocol.sessionView(self.gpa, s) catch return self.finishPaneReports(w, false);
        w.location_pending = self.sendRequest(protocol.methods.sessionView, payload, .{ .pane_location = w.serial });
        if (!w.location_pending) self.finishPaneReports(w, false);
    }

    fn finishPaneReports(self: *Core, w: *pane_events.Watch, present: bool) void {
        for (w.reports.items) |r| {
            if (present) self.notes.append(self.gpa, .{ .pane_report = r }) catch self.gpa.free(r) else self.gpa.free(r);
        }
        w.reports.clearRetainingCapacity();
    }

    /// A terminal reported a new foreground process or program status. Both events carry
    /// only part of what the methods return, so each one asks for the whole answer. Only the
    /// events of Rex's own terminals count: one of another creator's block asks nothing,
    /// whatever it is called (#1220).
    fn handleBlockEvent(self: *Core, payload: json.Value) void {
        const block = model.str(model.get(payload, "block_id")) orelse return;
        const name = model.str(model.get(payload, "name")) orelse return;
        if (std.meta.stringToEnum(pane_events.TerminalEvent, name)) |kind| {
            if (self.resume_pending) return;
            const notice = pane_events.TerminalNotice.parse(kind, payload) orelse return;
            if (!(self.terminal_alerts.admit(self.gpa, notice, ds.nowMs(self.io)) catch false)) return;
            if (self.view) |view| if (notice.window(view)) |tab| return self.noteTerminal(notice, view.session, tab);
            // The event can precede the attach answer or the new pane's view.
            self.terminal_alerts.hold(self.gpa, notice) catch {};
            return;
        }
        if (!terminalEvent(payload)) return;
        // Before the pane is looked up: one the app follows is read again also while it is minimized.
        if (std.mem.eql(u8, name, "ports_changed")) self.portsChanged(block);
        const entry = self.shownEntry(block) orelse {
            // A minimized pane: named in the state, with no pane to refresh.
            if (self.stashed.get(block)) |lead| self.leadEvent(lead, payload);
            return;
        };
        if (!entry.shell or entry.unavailable) return;
        if (std.mem.eql(u8, name, "process_changed")) {
            // Not known until the answer, however long that takes (#1333).
            self.setAtPrompt(entry, false);
            self.requestProcess(entry);
            if (entry.pane.hidePreedit()) self.checkPreedit(entry);
        } else if (std.mem.eql(u8, name, "program_status_changed") or std.mem.eql(u8, name, "program_status_removed")) {
            self.requestProgramStatus(entry);
        } else if (std.mem.eql(u8, name, "program_resume_changed")) {
            self.resumeChanged(block, entry.resume_record, payload);
            self.requestResume(entry);
        } else if (std.mem.eql(u8, name, "clipboard_written")) {
            self.programCopied(entry, model.get(payload, "payload") orelse .null);
        } else if (std.mem.eql(u8, name, "title_changed")) {
            const title = model.str(model.get(model.get(payload, "payload") orelse .null, "title")) orelse return;
            self.setEntryTitle(entry, title);
        }
    }

    /// Whether a `block_event` may be a terminal's (#1220): one that names its creator names Rex's
    /// own terminal creator. An event of another creator's block is no terminal's by its name
    /// alone: its `process_changed` or `title_changed` reads nothing of a terminal. One that names
    /// no creator is judged by its block, as before.
    fn terminalEvent(payload: json.Value) bool {
        const creator = model.str(model.get(payload, "creator_name")) orelse return true;
        return std.mem.eql(u8, creator, model.terminal_creator);
    }

    fn noteTerminal(self: *Core, notice: pane_events.TerminalNotice, session: []const u8, tab: []const u8) void {
        const r = notice.report(self.gpa, session, tab) catch return;
        self.notes.append(self.gpa, .{ .pane_report = r }) catch self.gpa.free(r);
    }

    /// A program in `entry` copied (OSC 52). With the setting on and the pane the shown, focused
    /// one, its text goes to the phone's clipboard: carried in the event, or read to its end.
    /// Only such a copy ends the read of an earlier one; a copy from any other pane changes nothing.
    fn programCopied(self: *Core, entry: *Entry, data: json.Value) void {
        if (!self.program_copy or !self.copyShown(entry)) return;
        self.dropClipboardRead();
        if (model.str(model.get(data, "text"))) |text| {
            if (text.len <= pane_events.max_copy_bytes) self.noteProgramCopy(text);
            return;
        }
        self.clipboard_read = pane_events.ClipboardRead.notice(entry.serial, data) orelse return;
        self.requestClipboardRead();
    }

    /// The pane is shown, not as a preview, and focused in the active tab.
    fn copyShown(self: *const Core, entry: *const Entry) bool {
        if (!entry.shell or entry.unavailable or entry.watched or entry.minimized_preview or !entry.size.shown) return false;
        return std.mem.eql(u8, focusedBlock(self.view) orelse "", entry.id);
    }

    fn requestClipboardRead(self: *Core) void {
        const read = if (self.clipboard_read) |*r| r else return;
        const entry = self.entryBySerial(read.entry) orelse return self.dropClipboardRead();
        if (!entry.shell or entry.unavailable or entry.watched or entry.minimized_preview) return self.dropClipboardRead();
        const session = self.selected orelse return self.dropClipboardRead();
        if (!std.mem.eql(u8, entry.session, session)) return self.dropClipboardRead();
        const payload = protocol.clipboardRead(self.gpa, session, entry.id, read.id, read.data.items.len) catch return self.dropClipboardRead();
        const id = self.next_id;
        if (!self.sendRequest(protocol.methods.clipboardRead, payload, .clipboard_read)) return self.dropClipboardRead();
        read.request = id;
    }

    fn clipboardReadAnswered(self: *Core, request_id: u64, payload: ?json.Value, err: ?protocol.ResponseError) void {
        const read = if (self.clipboard_read) |*r| r else return;
        // An answer for a copy that a newer one replaced.
        if (read.request != request_id) return;
        read.request = null;
        if (err != null) return self.dropClipboardRead();
        const done = read.append(self.gpa, payload orelse .null) catch return self.dropClipboardRead();
        if (!done) return self.requestClipboardRead();
        defer self.dropClipboardRead();
        // The focus may have moved while the copy was read.
        const entry = self.entryBySerial(read.entry) orelse return;
        if (self.program_copy and self.copyShown(entry)) self.noteProgramCopy(read.data.items);
    }

    fn dropClipboardRead(self: *Core) void {
        if (self.clipboard_read) |*read| read.deinit(self.gpa);
        self.clipboard_read = null;
    }

    /// The copy for the app, as a pane report of its own (`{"copy":…}`).
    fn noteProgramCopy(self: *Core, text: []const u8) void {
        const report = json.Stringify.valueAlloc(self.gpa, .{ .copy = text }, .{}) catch return;
        self.notes.append(self.gpa, .{ .pane_report = report }) catch self.gpa.free(report);
    }

    /// What a pane made now, or one back on a new connection, asks about its terminal. A block
    /// of another creator has no terminal methods to ask (#1220); its title comes on its stream.
    fn requestBlockInfo(self: *Core, entry: *Entry) void {
        if (!entry.shell or entry.unavailable) return;
        self.requestCaption(entry);
        self.requestResume(entry);
    }

    fn requestCaption(self: *Core, entry: *Entry) void {
        self.requestProcess(entry);
        self.requestProgramStatus(entry);
        if (self.resume_pending) return;
        entry.has_control_title = false;
        self.requestEntryTitle(entry);
    }

    fn requestEntryTitle(self: *Core, entry: *Entry) void {
        if (self.resume_pending or !entry.shell or entry.unavailable) return;
        const session = self.selected orelse return;
        const payload = protocol.blockCall(self.gpa, session, entry.id) catch return;
        // A newer query or title event supersedes every earlier query for this entry.
        entry.title_revision +%= 1;
        const id = self.next_id;
        if (self.sendRequest(protocol.methods.terminalTitle, payload, .{ .entry_title = .{ .serial = entry.serial, .revision = entry.title_revision } })) {
            entry.last_title_request = id;
        }
    }

    fn requestProcess(self: *Core, entry: *Entry) void {
        if (self.resume_pending or !entry.shell or entry.unavailable) return;
        const session = self.selected orelse return;
        const payload = protocol.blockCall(self.gpa, session, entry.id) catch return;
        const id = self.next_id;
        if (self.sendRequest(protocol.methods.terminalProcess, payload, .{ .process = entry.serial })) {
            entry.last_process_request = id;
        }
    }

    fn requestProgramStatus(self: *Core, entry: *Entry) void {
        if (self.resume_pending or !entry.shell or entry.unavailable) return;
        const session = self.selected orelse return;
        const payload = protocol.blockCall(self.gpa, session, entry.id) catch return;
        const id = self.next_id;
        if (self.sendRequest(protocol.methods.terminalProgramStatus, payload, .{ .program_status = entry.serial })) {
            entry.last_status_request = id;
        }
    }

    /// The event lists all remaining records. A clear can concern another owner.
    /// Keep a matching name only, never an old grant or a grant from the event.
    fn resumeChanged(self: *Core, block: []const u8, old: tab_meta.ResumeRecord, event: json.Value) void {
        if (old.program.len == 0) return;
        const current = tab_meta.ResumeRecord.read(model.get(event, "payload") orelse .null);
        self.setResumeRecord(block, if (std.mem.eql(u8, current.program, old.program)) .{ .program = old.program } else .{});
    }

    /// Only the owner's latest read may publish a decision or time it out. These
    /// two pending variants hold just the owner's serial.
    fn cancelResumeRead(self: *Core, id: u64) void {
        if (id == 0) return;
        _ = self.pending.remove(id);
        _ = self.awaited.swapRemove(id);
    }

    fn sendResumeRead(self: *Core, session: []const u8, block: []const u8, last: *u64, pending: Pending) bool {
        self.cancelResumeRead(last.*);
        last.* = 0;
        defer if (last.* == 0) self.setResumeRecord(block, .{});
        const payload = protocol.blockCall(self.gpa, session, block) catch return false;
        if (!self.sendAwaited(protocol.methods.terminalResumeRecords, payload, pending)) return false;
        last.* = self.next_id - 1;
        return true;
    }

    /// Ask for the terminal's resume candidates (#800). Asked when the pane is made
    /// or the link returns, and at each `program_resume_changed` of its block. Not asked of a
    /// server whose terminals lack the method (`resume_records_offered`), nor for a demanded
    /// pane of a session the core does not show, which has no record in `blocks`.
    fn requestResume(self: *Core, entry: *Entry) void {
        if (!self.resume_records_offered or self.resume_pending or entry.watched or entry.removed or !entry.shell or entry.unavailable) return;
        if (entry.minimized_preview) {
            // Refresh immediately as for a shown pane, but address the answer to the row:
            // it outlives the preview. Retire only the superseded read and its timeout.
            const lead = self.stashed.get(entry.id) orelse return;
            lead.resume_refresh = .{};
            return self.requestLeadResume(lead);
        }
        const session = self.selected orelse return;
        _ = self.sendResumeRead(session, entry.id, &entry.last_resume_request, .{ .resume_records = entry.serial });
    }

    /// The server's terminals turned out to list resume records: every pane and minimized pane
    /// made before asks, unless its read is on the way (#800).
    fn requestAllResume(self: *Core) void {
        var panes = self.entries.valueIterator();
        while (panes.next()) |entry| {
            if (!entry.*.minimized_preview and !self.pending.contains(entry.*.last_resume_request)) self.requestResume(entry.*);
        }
        var stashed = self.stashed.valueIterator();
        while (stashed.next()) |lead| {
            if (!lead.*.resume_refresh.inflight) self.requestLeadResume(lead.*);
        }
    }

    /// Replace `slot` with a copy of `text`; keeps the old value when memory runs out.
    fn setText(self: *Core, slot: *[]u8, text: []const u8) void {
        if (std.mem.eql(u8, slot.*, text)) return;
        const copy = self.gpa.dupe(u8, text) catch return;
        self.gpa.free(slot.*);
        slot.* = copy;
        self.dirty = true;
    }

    /// Publish what `entry` knows about its block. Entries with nothing to say have no
    /// record, so the UI falls back to the block's label.
    fn syncBlockInfo(self: *Core, entry: *Entry) void {
        // The tab of a watched block shows what its lead knows.
        if (entry.removed or entry.watched) return;
        self.blocks.put(self.gpa, entry.id, .{
            .title = entry.title,
            .program = entry.program,
            .agent = entry.agent,
            .process_glyph = entry.process_glyph,
            .tab_report = entry.tab_report,
            .cwd = entry.cwd,
            .resume_record = entry.resume_record,
            .activity = entry.activity,
            .since = entry.since,
            .at_prompt = entry.at_prompt,
        }) catch {
            _ = self.blocks.remove(entry.id);
        };
        self.dirty = true;
    }

    /// Whether the shell of `entry` is at its prompt (#1333): published on its own only when it changes.
    fn setAtPrompt(self: *Core, entry: *Entry, at_prompt: bool) void {
        if (entry.at_prompt == at_prompt) return;
        entry.at_prompt = at_prompt;
        self.syncBlockInfo(entry);
    }

    fn setLeadAtPrompt(self: *Core, lead: *Lead, at_prompt: bool) void {
        if (lead.at_prompt == at_prompt) return;
        lead.at_prompt = at_prompt;
        self.dirty = true;
    }

    /// Copy name and eligibility together, even when only the trust decision changed.
    fn copyResumeRecord(self: *Core, slot: *tab_meta.ResumeRecord, record: tab_meta.ResumeRecord) void {
        if (!std.mem.eql(u8, slot.program, record.program)) {
            const name = self.gpa.dupe(u8, record.program) catch "";
            self.gpa.free(slot.program);
            slot.program = name;
        } else if (slot.eligible == record.eligible) return;
        slot.eligible = slot.program.len > 0 and record.eligible;
        self.dirty = true;
    }

    /// A minimized pane's local view and its row share one decision. The row outlives the view.
    fn setResumeRecord(self: *Core, block: []const u8, record: tab_meta.ResumeRecord) void {
        if (self.stashed.get(block)) |lead| self.copyResumeRecord(&lead.resume_record, record);
        if (self.shownEntry(block)) |entry| {
            self.copyResumeRecord(&entry.resume_record, record);
            self.syncBlockInfo(entry);
        }
    }

    // ------------------------------------------------------------------- model

    fn isSelected(self: *const Core, session: []const u8) bool {
        return if (self.selected) |s| std.mem.eql(u8, s, session) else false;
    }

    /// Replace the session list with a `sessions` array (`[{session_id, label}]`).
    fn setSessions(self: *Core, value: ?json.Value) void {
        const gpa = self.gpa;
        const list = model.items(value);
        // The silence probe asks for the list every 30 s: no change, no new state.
        // With a fence the list holds only the sessions that exist for this core. The
        // selected one stays in it until it is let go below, for its place in the order.
        var count: usize = 0;
        var same = true;
        var selected_out = false;
        // Before the bootstrap answer is applied nothing is attached: a selection that is
        // not this core's is simply not listed.
        const keep_place = self.ready;
        for (list) |item| {
            const id = model.str(model.get(item, "session_id")) orelse continue;
            const label = model.str(model.get(item, "label")) orelse "";
            if (!self.admits(id, label)) {
                if (!keep_place or !self.isSelected(id)) continue;
                selected_out = true;
            }
            same = same and count < self.sessions.items.len and
                std.mem.eql(u8, self.sessions.items[count].id, id) and
                std.mem.eql(u8, self.sessions.items[count].label, label);
            count += 1;
        }
        if (same and count == self.sessions.items.len and !selected_out) return;

        self.freeSessions();
        self.dirty = true;
        for (list) |item| {
            const listed_id = model.str(model.get(item, "session_id")) orelse continue;
            const listed_label = model.str(model.get(item, "label")) orelse "";
            if (!self.admits(listed_id, listed_label) and !(selected_out and self.isSelected(listed_id))) continue;
            const id = gpa.dupe(u8, listed_id) catch break;
            const label = gpa.dupe(u8, listed_label) catch {
                gpa.free(id);
                break;
            };
            self.sessions.append(gpa, .{ .id = id, .label = label }) catch {
                gpa.free(id);
                gpa.free(label);
                break;
            };
        }
        if (selected_out) self.expelSelected();
        // A pane asked to float, or a layer's box asked, in a session that is gone waits for
        // no view of it (#607, #618).
        self.settleFloating();
        self.settleAsked();
    }

    fn freeSessions(self: *Core) void {
        const gpa = self.gpa;
        for (self.sessions.items) |s| {
            gpa.free(s.id);
            gpa.free(s.label);
        }
        self.sessions.clearRetainingCapacity();
    }

    /// Change the selected session: its view and panes go away, but for the panes of
    /// blocks the app demands (`demanded`), which go on streaming.
    fn setSelected(self: *Core, session: ?[]const u8) void {
        self.services.reselect();
        self.lock.signal();
        self.invalidateComposerLocked();
        if (self.selected) |old_sel| if (session == null or !std.mem.eql(u8, old_sel, session.?)) self.leaveFocusTold(true);
        const gpa = self.gpa;
        const copy: ?[]u8 = if (session) |s| gpa.dupe(u8, s) catch null else null;
        const old = self.selected;
        self.selected = copy;
        self.select_gen += 1;
        if (old) |o| {
            const other = copy == null or !std.mem.eql(u8, o, copy.?);
            // While its panes are still known: their terminals are let go.
            if (other) self.disownPanes(o);
            // The app's pictures of the panes torn off there go with its tab (#680).
            if (other) self.leaveFloating(o);
            // Before its panes go: the tabs keep what the panes knew. Also for a core that
            // shows no session from here on (#518).
            if (other) self.handOver(o);
            gpa.free(o);
        }
        self.resume_pending = false;
        self.clearView();
        self.syncFollows();
        self.dirty = true;
    }

    fn clearView(self: *Core) void {
        self.terminal_alerts.reset(self.gpa);
        self.view = null;
        self.forgetFocusTold();
        if (self.view_arena) |arena| arena.deinit();
        self.view_arena = null;
        self.want_revision = -1;
        self.view_inflight = false;
        self.unawait(.view);
        self.forgetLate(.view);
        self.view_again = false;
        self.view_floor = 0;
        self.dropPicked();
        self.waiting_tab_due = false;
        // Nor a pane that waits for a view of its float: one whose request is on its way stays noted.
        self.settleFloating();
        // The last move was in this view: no Undo for another session.
        self.forgetMove();
        // Nor a box that waits to be asked of its layers, or waits for a view of them.
        self.settleAsked();
        self.reconcile(null, false);
    }

    /// Drop sessions, selection, view and panes (another server, disconnect, destroy).
    fn clearModel(self: *Core) void {
        self.services.invalidate(false);
        self.lock.signal();
        self.leaveFocusTold(false);
        self.rowMenuDrop();
        if (self.selected) |old| self.gpa.free(old);
        self.selected = null;
        self.select_gen += 1;
        self.auto_pick = true;
        // Its blocks are this server's: before the panes go, so that none stays for it.
        freeDemand(self.gpa, &self.demanded);
        self.clearView();
        // What their panes still owed the server is this server's.
        self.forgetOwedRestores();
        self.clearFollows();
        // The made splits and the asks are this server's too: a different server's splits
        // cannot come back, and one this phone asked a server it left for is gone with it.
        self.forgetMadeSplits();
        self.clearAttachments();
        self.freeSessions();
        self.ever_connected = false;
        self.dirty = true;
    }

    /// The user picked the shown session again, or one of its tabs: ask for what it lacks,
    /// a request whose answer failed or was lost, unless one is on its way. With no view
    /// held its view, as after a `session.view` that failed (#558, #600). With a view held,
    /// an update known of and not asked for, its own lost or refused (#600). Its attach
    /// refused or lost, also with a view held: a fenced core's panes of the last connection
    /// wait for it (`resume_pending`, #602). Else nothing.
    fn askShownAgain(self: *Core) void {
        const session = self.selected orelse return;
        const v = self.view orelse return self.showSelected();
        if (self.isRefused(session)) {
            self.showSelected();
        } else if (v.revision < self.want_revision and !self.view_inflight) {
            self.requestView();
        }
    }

    /// A session the person chose (`selectSession`, an intent that names another session): counted,
    /// so that an undo does not take its place again (`KeptClose.selects`).
    fn showAsked(self: *Core, session: []const u8) void {
        self.selectionAsked();
        self.show(session);
    }

    fn selectionAsked(self: *Core) void {
        self.explicit_selects += 1;
        self.freeUndoShow();
    }

    /// Select `session` and show it. Not connected: the next bootstrap attaches it first.
    fn show(self: *Core, session: []const u8) void {
        if (self.ready and !self.exists(session)) return;
        const gpa = self.gpa;
        // `session` may point into `self.selected`, which setSelected frees.
        const owned = gpa.dupe(u8, session) catch return;
        defer gpa.free(owned);
        self.setSelected(owned);
        self.showSelected();
    }

    /// Bring the selected session's view; the view and the panes held stay meanwhile.
    /// Attached already, as every session is once its attach answered: nothing is asked to
    /// attach, and the view the core followed it with becomes its own at once (`adopt`).
    /// Else the `session.attach` answer brings the view.
    fn showSelected(self: *Core) void {
        if (!self.ready) return;
        const session = self.selected orelse return;
        const state = self.attached.get(session) orelse return self.requestAttach(session);
        switch (state) {
            .attached => self.adopt(),
            // Its answer shows it (`Pending.attach`), or it is given up (`giveUp`).
            .asked => {},
            // Refused, or its answer lost: the user asks for it now, so ask the server once more.
            // A fenced core's panes that wait for it (`resume_pending`) resume on its answer.
            .refused => {
                self.forgetAttachment(session);
                self.requestAttach(session);
            },
        }
    }

    /// The selected session is attached and has no view of its own yet: take the one it
    /// was followed with, so that its panes and their streams start without waiting for
    /// the server, and read the view once for what a follow does not keep (the owner of
    /// each block: until that answer a pane counts as not owned, see `installView`).
    /// Without a followed view that answer is the first one.
    /// The selected session, attached, holds no view of its own (its own request failed,
    /// or is on its way) and its follow holds one: the followed view is its own now, as
    /// when a session is selected with it (`adopt`), and the follow ends (#600).
    fn adoptsFollowed(self: *const Core, follow: *const Follow) bool {
        return follow.view != null and self.isSelected(follow.session) and self.view == null and
            self.isAttached(follow.session);
    }

    fn adopt(self: *Core) void {
        const session = self.selected orelse return;
        if (self.follows.get(session)) |follow| if (follow.view) |view| {
            const arena = follow.arena.?;
            follow.view = null;
            follow.arena = null;
            self.want_revision = @max(self.want_revision, follow.want_revision);
            self.installView(view, arena, null, .{ .adopted = follow.view_current });
        };
        // `installView` asked already when the follow knew of a newer revision.
        if (!self.view_inflight) self.requestView();
    }

    /// `session` is shown no more and stays attached: give up its panes' terminals, as the
    /// `session.detach` of old did for them. A client that stays in line for a block gets
    /// it when its owner leaves, and the terminal then takes the size this client asked
    /// for when it showed the pane; out of the line, a terminal nobody looks at here keeps
    /// its size. Showing the session again takes them as a first surface does. Tunnel
    /// blocks are not panes and stay claimed.
    fn disownPanes(self: *Core, session: []const u8) void {
        if (!self.ready or !self.isAttached(session)) return;
        const gpa = self.gpa;
        var blocks: std.ArrayList(model.Id) = .empty;
        defer blocks.deinit(gpa);
        var it = self.entries.valueIterator();
        // A watched block is of another session, and nothing of it was ever taken. A pane
        // that goes on as a watched one (its block is demanded) is given up like the rest.
        while (it.next()) |entry| if (!entry.*.watched) blocks.append(gpa, entry.*.id) catch return;
        if (blocks.items.len == 0) return;
        // The same order whatever the map's: one request reads like the next.
        std.mem.sort(model.Id, blocks.items, {}, struct {
            fn before(_: void, a: model.Id, b: model.Id) bool {
                return std.mem.lessThan(u8, a, b);
            }
        }.before);
        const payload = protocol.disownBlocks(gpa, session, blocks.items) catch return;
        _ = self.sendRequest(protocol.methods.disownBlock, payload, .silent);
    }

    /// Whether a pane of `w`, a minimized one too, waits for the person, as the mark of its tab
    /// says. Null while none is known to and the report of one is still to come.
    fn tabWaits(self: *const Core, w: *const model.Window) ?bool {
        var known = true;
        for (w.blocks) |b| {
            const entry = self.entries.get(b.id) orelse continue;
            if (entry.activity == .blocked) return true;
            // Only an available terminal of Rex's own is asked.
            if (entry.shell and !entry.unavailable and !entry.status_known) known = false;
        }
        for (w.hidden) |h| {
            const lead = self.stashed.get(h.id) orelse continue;
            if (lead.activity == .blocked) return true;
            if (!lead.statusKnown()) known = false;
        }
        return if (known) false else null;
    }

    /// How long after a switch a waiting tab may still be opened: later the person is at work in the tab shown.
    const waiting_tab_ms = 5_000;

    /// After the person's switch to the shown session: open its first tab, in tab order, that
    /// waits for them, unless its active tab does. Called again as its view and the reports of its
    /// panes arrive, until they decide; nothing that changes after that moves the person.
    fn openWaitingTab(self: *Core) void {
        if (!self.waiting_tab_due or !self.view_current) return;
        if (ds.nowMs(self.io) > self.waiting_tab_until) {
            self.waiting_tab_due = false;
            return;
        }
        const view = if (self.view) |*v| v else return;
        const active = view.active_window orelse "";
        for (view.windows) |*w| {
            if (!std.mem.eql(u8, w.id, active)) continue;
            if (self.tabWaits(w) orelse return) {
                self.waiting_tab_due = false;
                return;
            }
        }
        const waiting: ?model.Id = for (view.windows) |*w| {
            if (self.tabWaits(w) orelse return) break w.id;
        } else null;
        self.waiting_tab_due = false;
        const window = waiting orelse return;
        self.invalidateComposerLocked();
        self.pickWindow(view.session, window);
    }

    /// Focus the tab `id` of the shown `session` on the server; the state names it the active one
    /// at once (`keepPicked`).
    fn pickWindow(self: *Core, session: []const u8, id: []const u8) void {
        const gpa = self.gpa;
        const call = protocol.focusWindow(gpa, session, id) catch return;
        self.picked_serial += 1;
        if (!self.sendRequest(protocol.methods.focusWindow, call, .{ .focus_picked = self.picked_serial })) return;
        const window = gpa.dupe(u8, id) catch return;
        var next: Picked = .{ .window = window, .serial = self.picked_serial };
        // The held view may carry the pick this one replaces.
        if (self.picked) |last| {
            next.written = last.written;
            next.was = last.was;
            gpa.free(last.window);
        }
        self.picked = next;
        self.keepPicked();
    }

    /// Name the picked tab the active one of the held view, or let the pick go: when the
    /// view is the server's word on it (as new as the focus answer said, or naming that
    /// tab itself), or has no such tab.
    fn keepPicked(self: *Core) void {
        const p = if (self.picked) |*p| p else return;
        const view = if (self.view) |*v| v else return;
        const word = if (p.written) p.was else view.active_window;
        const agrees = std.mem.eql(u8, word orelse "", p.window);
        const settled = if (p.revision) |r| view.revision >= r else false;
        if (!agrees and !settled) for (view.windows) |w| {
            if (!std.mem.eql(u8, w.id, p.window)) continue;
            if (!p.written) p.was = view.active_window;
            p.written = true;
            // The view's own copy of the id: it lives as long as the view.
            view.active_window = w.id;
            self.dirty = true;
            return;
        };
        self.settlePicked();
    }

    /// The pick is over: the held view names the tab the server named again.
    fn settlePicked(self: *Core) void {
        const p = self.picked orelse return;
        if (p.written) if (self.view) |*view| {
            view.active_window = p.was;
            self.dirty = true;
        };
        self.dropPicked();
    }

    fn dropPicked(self: *Core) void {
        const p = self.picked orelse return;
        self.gpa.free(p.window);
        self.picked = null;
    }

    /// The state of the attachment of `session` on this connection, in place. An attach on
    /// its way that this settles (a forward attached the session itself) is timed no more:
    /// its answer, should it come, is taken as any.
    fn noteAttachment(self: *Core, session: []const u8, state: Attachment) void {
        const gpa = self.gpa;
        if (self.attached.getPtr(session)) |held| {
            if (held.* == .asked and state != .asked) self.unawait(.{ .attach = session });
            held.* = state;
            return;
        }
        const id = gpa.dupe(u8, session) catch return;
        self.attached.put(gpa, id, state) catch gpa.free(id);
    }

    /// `data.connect` and `session.own_block` of `session` work on this connection.
    fn isAttached(self: *const Core, session: []const u8) bool {
        const state = self.attached.get(session) orelse return false;
        return state == .attached;
    }

    /// Whether the server refused `session`'s attach on this connection, or its answer was
    /// lost (`giveUp`).
    fn isRefused(self: *const Core, session: []const u8) bool {
        const state = self.attached.get(session) orelse return false;
        return state == .refused;
    }

    /// Ask the server to attach `session`, once per connection: nothing is sent for one
    /// that is attached, asked for or refused.
    fn requestAttach(self: *Core, session: []const u8) void {
        const gpa = self.gpa;
        if (!self.ready or self.attached.contains(session)) return;
        const owned = gpa.dupe(u8, session) catch return;
        const payload = protocol.sessionView(gpa, owned) catch return gpa.free(owned);
        if (!self.sendAwaited(protocol.methods.attach, payload, .{ .attach = owned })) return gpa.free(owned);
        self.noteAttachment(session, .asked);
    }

    /// `session` is none of this connection's any more: it was destroyed, or detached.
    fn forgetAttachment(self: *Core, session: []const u8) void {
        // First: `session` may be the key this frees.
        self.unawait(.{ .attach = session });
        const held = self.attached.fetchRemove(session) orelse return;
        self.gpa.free(held.key);
    }

    fn clearAttachments(self: *Core) void {
        self.unawait(.attaches);
        var it = self.attached.keyIterator();
        while (it.next()) |id| self.gpa.free(id.*);
        self.attached.clearRetainingCapacity();
    }

    /// Make `attached` match the session list: every listed session is attached or asked
    /// for, and one that is neither listed nor shown is let go. Without a fence such a
    /// session is gone (its `session_destroyed` was missed): forgotten, nothing is sent.
    /// With a fence it may live on outside the prefix: detached.
    fn syncAttachments(self: *Core) void {
        if (!self.ready) return;
        // Removing invalidates the iterator: start over after each removal.
        sweep: while (true) {
            var it = self.attached.iterator();
            while (it.next()) |kv| {
                const id = kv.key_ptr.*;
                if (kv.value_ptr.* == .asked or self.listed(id) or self.made.contains(id) or self.isSelected(id)) continue;
                if (self.fence_prefix.len > 0 and kv.value_ptr.* == .attached) self.detach(id) else self.forgetAttachment(id);
                continue :sweep;
            }
            break;
        }
        for (self.sessions.items) |s| self.requestAttach(s.id);
    }

    /// Detach from `session`, which goes on existing but not for this core (the fence).
    /// Selecting another session never detaches one.
    fn detach(self: *Core, session: []const u8) void {
        // Its tunnel blocks pass to another client: a forward takes its block back when
        // it next needs a stream.
        for (self.forwards.items) |f| {
            if (std.mem.eql(u8, f.session, session)) f.claimed = false;
        }
        if (protocol.sessionView(self.gpa, session)) |payload| {
            _ = self.sendRequest("session.detach", payload, .silent);
        } else |_| {}
        // Last: `session` may be the key this frees.
        self.forgetAttachment(session);
    }

    fn requestList(self: *Core) void {
        _ = self.sendRequest("session.list", &.{}, .list);
    }

    fn requestView(self: *Core) void {
        const session = self.selected orelse return;
        if (!self.ready) return;
        if (self.view_inflight or self.resume_pending) {
            self.view_again = true;
            return;
        }
        const payload = protocol.sessionView(self.gpa, session) catch return;
        if (self.sendAwaited(protocol.methods.sessionView, payload, .{ .view = self.select_gen })) {
            self.view_inflight = true;
            self.view_again = false;
        }
    }

    /// At its time, a request the server is not known to have read (`Awaited.unread`) is
    /// followed by a `session.list`: its answer tells that the server read every request
    /// sent before it (`Awaited.after_ms`). So one list counts for every request on its way,
    /// also one whose time has not come: many attaches asked together ask one list, not one
    /// each (#602). A request sent after it asks its own at its time. Whether it was sent. A
    /// link that stays silent is the link watch's.
    fn probeAwaited(self: *Core, now: i64) bool {
        if (!self.ready) return false;
        const waits = self.awaited.values();
        for (waits) |wait| {
            if (wait.unread(now)) break;
        } else return false;
        for (waits) |*wait| wait.probed = true;
        self.requestList();
        return true;
    }

    /// How long from `now` until the writer looks at the requests on their way again: the
    /// soonest of them (`Awaited.lostIn`). Null with none timed: none on its way, or each
    /// past its time and not known to be read.
    fn awaitedLostIn(self: *const Core, now: i64) ?i64 {
        var soonest: ?i64 = null;
        for (self.awaited.values()) |wait| if (wait.lostIn(now)) |left| {
            soonest = if (soonest) |s| @min(s, left) else left;
        };
        return soonest;
    }

    /// Give up every request whose answer is lost (`Awaited.lost`), each by its rule
    /// (`giveUp`). Its answer, should it come later, is dropped: its pending entry goes. A
    /// shown session left without its view is told once a turn, whichever of its requests
    /// were lost. Whether one was given up.
    fn loseAwaited(self: *Core, now: i64) bool {
        var lost = false;
        var said = false;
        var i: usize = 0;
        while (i < self.awaited.count()) {
            const wait = self.awaited.values()[i];
            if (!wait.lost(now)) {
                i += 1;
                continue;
            }
            // The last entry moves here: it is looked at next. What giving up sends is new,
            // and lost at none of its times.
            self.awaited.swapRemoveAt(i);
            lost = true;
            const held = self.pending.fetchRemove(wait.id) orelse continue;
            if (self.giveUp(wait.id, held.value, &said)) |late| self.keepLate(wait.id, late) else freePending(self.gpa, held.value);
        }
        return lost;
    }

    /// The request `p` was lost: what waited for its answer goes on.
    ///
    /// - The selected session's view request, as one that failed: nothing waits for it, so
    ///   selecting the session again asks again, and with no view held it is reported. With
    ///   a view held the screen is there and nothing is said; the next
    ///   `session_view_changed` asks again (#600). Then its answer, should it come after
    ///   all, is taken as an update (`late_view`, #613): nothing was said that it could
    ///   belie, and an older view than the one held is dropped. Reported, it is dropped.
    /// - An attach, as one the server refused (#602): its entry is refused, so that nothing
    ///   asks for it again by itself, a list answer neither, and selecting the session asks
    ///   again (`showSelected`). The server holds the attachment then, which a second attach
    ///   answers as a first. The shown session stays selected: the server did not refuse it.
    ///   It is told as a lost view request is: only with no view held. With a view held, a
    ///   fenced core's panes of the last connection stay and keep waiting for an attach
    ///   answer (`resume_pending`): the one selecting the session asks for resumes them
    ///   (`installView`), which a cleared mark would not. One not shown says nothing, as its
    ///   refusal does.
    /// - A pane's write, as sent (#613): the server read it, and answers a write as soon as it
    ///   holds it, whether the terminal reads or not (measured on 1.0.0-snapshot.2913), so the
    ///   answer was lost and not the bytes. It is not written again, which could run a command
    ///   twice; what was typed meanwhile, never sent, is written now. Nothing is said: the
    ///   pane's screen, which its stream brings, shows what the terminal got.
    /// - A take, as one the server refused (#613): nothing takes the block again by itself,
    ///   the next use or show of the pane does. Nothing is said, as for a refusal. Should the
    ///   server have made this client the owner, its `block_owner_changed` says so.
    /// - A tab's read of what its lead block runs, reports or is titled (#613): read again if
    ///   something changed meanwhile (`Lead.Refresh.again`), else nothing is asked until the
    ///   next change. Nothing is said.
    /// - A pane's resume read (#800): remove the name and decision just as on an error.
    ///   A minimized row asks once more if a change arrived during the read.
    /// - A followed session's view request, so too: read again if a change came meanwhile
    ///   (`Follow.again`) or a newer revision than the view held is known, else nothing is
    ///   asked until the next change or list. Its late answer is taken (`late_follow`),
    ///   with a view held or none: nothing was said of it.
    /// - The followed pane's ports (#799): nothing is said, and the list the app has stays; a
    ///   change that came meanwhile is read again.
    ///
    /// `said`: the shown session was told of a loss in this turn. Returns what to keep under
    /// the request's id for its late answer (`keepLate`), which owns what `p` owned; with
    /// null `p` is freed.
    fn giveUp(self: *Core, request_id: u64, p: Pending, said: *bool) ?Pending {
        switch (p) {
            .view => |gen| {
                if (gen != self.select_gen) return null;
                self.view_inflight = false;
                // A coalesced availability event still needs its first post-event read.
                // A late answer to the older request cannot satisfy it.
                if (request_id < self.view_floor) {
                    self.requestView();
                    return null;
                }
                // A change it was to ask for once more is the next change's to ask (#600),
                // or its late answer's: nothing of it waits for the next request's answer.
                self.view_again = false;
                if (self.view == null) {
                    self.noteNoAnswer(said);
                    return null;
                }
                return .{ .late_view = gen };
            },
            .attach => |session| {
                const state = self.attached.getPtr(session) orelse return null;
                if (state.* != .asked) return null;
                state.* = .refused;
                // No attach answer will bring the view now: the follow of a session that
                // is not shown asks for it at once (#516, #602).
                self.askFollowWithoutAttach(session);
                if (self.isSelected(session) and self.view == null) self.noteNoAnswer(said);
            },
            .write => |serial| {
                const entry = self.entryBySerial(serial) orelse return null;
                if (!entry.write_inflight) return null;
                entry.write_inflight = false;
                self.flushInput(entry);
            },
            .take => |serial| {
                const entry = self.entryBySerial(serial) orelse return null;
                if (!entry.size.take_inflight) return null;
                entry.size.take_inflight = false;
                self.sizeStep(entry, .refused);
            },
            .lead_process => |serial| {
                const lead = self.leadBySerial(serial) orelse return null;
                if (lead.process.giveUp()) self.requestLeadProcess(lead);
                self.setLeadAtPrompt(lead, false);
            },
            .lead_status => |serial| {
                const lead = self.leadBySerial(serial) orelse return null;
                if (lead.status.giveUp()) self.requestLeadStatus(lead);
                self.openWaitingTab();
            },
            .resume_records => |serial| {
                const entry = self.entryBySerial(serial) orelse return null;
                self.setResumeRecord(entry.id, .{});
            },
            .lead_resume => |serial| {
                const lead = self.leadBySerial(serial) orelse return null;
                self.finishLeadResume(lead, null);
            },
            .lead_title => |q| {
                const lead = self.leadBySerial(q.serial) orelse return null;
                if (lead.title_refresh.giveUp()) self.requestLeadTitle(lead);
            },
            .follow_view => |session| {
                const follow = self.follows.get(session) orelse return null;
                if (!follow.inflight) return null;
                follow.inflight = false;
                // Not read on this connection after all: the next list asks again.
                follow.asked = false;
                if (request_id < follow.view_floor) {
                    self.requestFollowView(follow);
                    return null;
                }
                const behind = if (follow.view) |v| follow.want_revision > v.revision else follow.want_revision >= 0;
                const again = follow.again;
                follow.again = false;
                if (again or behind) self.requestFollowView(follow);
                return .{ .late_follow = session };
            },
            // Nothing is said of a lost read of the followed pane's ports (#799): the list the
            // app has stays, and a change that came meanwhile is read again.
            .ports_follow => |serial| {
                if (self.ports_watch.serial != serial or self.ports_watch.reading == 0) return null;
                self.followedPortsReadEnded();
            },
            else => {},
        }
        return null;
    }

    /// What a request given up without a word leaves: whose late answer is taken.
    const Late = union(enum) {
        view,
        /// Of this followed session.
        follow: []const u8,
    };

    /// Keep `late` (`Pending.late_view` or `late_follow`) under the id of the request given
    /// up: its answer, should it come after all, is taken. Of one view only the newest is
    /// kept.
    fn keepLate(self: *Core, id: u64, late: Pending) void {
        self.forgetLate(switch (late) {
            .late_view => .view,
            .late_follow => |session| .{ .follow = session },
            else => unreachable,
        });
        self.pending.put(self.gpa, id, late) catch freePending(self.gpa, late);
    }

    /// A late answer of `of` is taken no more: the answer to a request sent after it came,
    /// or the view it would update went. The link that drops forgets it with every pending
    /// request (`clearLink`).
    fn forgetLate(self: *Core, of: Late) void {
        var it = self.pending.iterator();
        while (it.next()) |kv| {
            const kept = switch (kv.value_ptr.*) {
                .late_view => of == .view,
                .late_follow => |session| of == .follow and std.mem.eql(u8, session, of.follow),
                else => false,
            };
            if (!kept) continue;
            const p = kv.value_ptr.*;
            self.pending.removeByPtr(kv.key_ptr);
            freePending(self.gpa, p);
            return;
        }
    }

    /// The shown session is left without its view by a lost request: told once a turn.
    fn noteNoAnswer(self: *Core, said: *bool) void {
        if (said.*) return;
        self.noteError("no_answer", "the server did not send the session's screen");
        said.* = true;
    }

    /// Bootstrap and attach answers supply the authoritative view of an attachment.
    /// A view update older than the held view is dropped.
    fn applyView(self: *Core, value: ?json.Value, tickets: ?json.Value, source: ViewSource) void {
        var arena: std.heap.ArenaAllocator = .init(self.gpa);
        const parsed = model.parseView(arena.allocator(), value orelse .null) catch return arena.deinit();
        if (!self.isSelected(parsed.session)) return arena.deinit();
        if (source == .update) if (self.view) |held| {
            if (parsed.revision < held.revision) return arena.deinit();
        };
        self.installView(parsed, arena, tickets, source);
    }

    const ViewSource = union(enum) {
        bootstrap,
        attach,
        update,
        /// The view the session was followed with, taken over when it is selected: whether it
        /// is this connection's word (`Follow.view_current`).
        adopted: bool,
    };

    /// Make `view`, which lives in `arena`, the selected session's: its panes follow.
    fn installView(self: *Core, view: model.View, arena: std.heap.ArenaAllocator, tickets: ?json.Value, source: ViewSource) void {
        const reattached = source == .attach and self.resume_pending;
        if (reattached) self.resume_pending = false;
        if (!std.mem.eql(u8, focusedBlock(self.view) orelse "", focusedBlock(view) orelse "")) self.invalidateComposerLocked();
        self.view = view;
        const pending = &self.terminal_alerts.pending;
        var kept: usize = 0;
        for (pending.items) |notice| {
            if (notice.window(view)) |tab| {
                self.noteTerminal(notice, view.session, tab);
            } else if (view.revision < self.want_revision) {
                pending.items[kept] = notice;
                kept += 1;
                continue;
            }
            pane_events.TerminalAlerts.freeHeld(self.gpa, notice);
        }
        pending.shrinkRetainingCapacity(kept);
        if (self.view_arena) |old| old.deinit();
        self.view_arena = arena;
        self.dirty = true;
        self.settleFloating();
        self.settleAsked();
        // A view read now is this connection's word; one taken over from a follow is it only
        // if the follow's was (`seeSplits`).
        self.view_current = switch (source) {
            .adopted => |current| current,
            else => true,
        };
        if (self.view) |*held| self.seeSplits(held, !self.view_current);
        self.settleBalance();
        // A new view: its active tab is the server's word, until a pick is written over it.
        if (self.picked) |*p| {
            p.written = false;
            p.was = null;
        }
        self.keepPicked();
        self.reconcile(tickets, source == .bootstrap or reattached);
        // A followed view's owners are as old as its last read: `block_owner_changed` of a
        // session that is not shown is not kept. A pane made from one counts as not owned,
        // so that its first surface takes it; the view `adopt` asks for names the owners.
        if (source == .adopted) {
            var made = self.entries.valueIterator();
            while (made.next()) |entry| {
                entry.*.size.owned = false;
                entry.*.theme.lost();
            }
        }
        // Its panes know its blocks from here on.
        self.dropFollow(view.session);
        // Use the confirmed owners and surviving entries before taking or writing.
        var entries = self.entries.valueIterator();
        while (entries.next()) |entry| {
            const buffered = reattached and entry.*.input.items.len > 0;
            self.sizeStep(entry.*, if (buffered) .used else .online);
            self.syncTheme(entry.*);
            if (buffered) self.flushInput(entry.*);
        }
        self.syncFocus();
        self.settleHeldInput();
        if (self.want_revision > view.revision or (reattached and self.view_again)) self.requestView();
        self.openWaitingTab();
    }

    // ------------------------------------------------------- the other sessions
    //
    // The core is attached to every session and shows one, the selected session. It reads
    // the view of every other session once per connection and again when a
    // `session_view_changed` of that session names a newer revision, and it keeps the lead
    // block of each of their tabs current from that block's events (event scope `all`).
    // Nothing here reaches the size rules, and the only panes and data streams of these
    // sessions are those of the blocks the app demands (`keepDemanded`). A parked core,
    // which shows no session, follows them all, so its state lists every tab (#518).

    /// The view the state shows for `session`: the selected session's own, else the
    /// followed one. A session selected before its followed view was read keeps its follow
    /// until its own view arrives.
    fn viewOf(self: *const Core, session: []const u8) ?*const model.View {
        if (self.isSelected(session)) if (self.view) |*v| return v;
        const follow = self.follows.get(session) orelse return null;
        return if (follow.view) |*v| v else null;
    }

    fn listed(self: *const Core, session: []const u8) bool {
        for (self.sessions.items) |s| if (std.mem.eql(u8, s.id, session)) return true;
        return false;
    }

    fn removeSession(self: *Core, session: []const u8) void {
        for (self.sessions.items, 0..) |s, i| {
            if (!std.mem.eql(u8, s.id, session)) continue;
            _ = self.sessions.orderedRemove(i);
            self.gpa.free(s.id);
            self.gpa.free(s.label);
            self.dirty = true;
            self.settleFloating();
            self.settleAsked();
            return;
        }
    }

    // ---------------------------------------------------------------- the fence
    //
    // A debug build runs against servers whose other sessions are in use, and new ones
    // appear while it runs. Before connecting, the debug app sends `fence` even if its
    // prefix is empty. While a prefix is set, a session exists for this core only when
    // its label starts with the prefix or the core created it. The state, the pick, the
    // neighbour rule and the follows see only those sessions. An intent, event or bootstrap
    // answer that still names another session is dropped where it comes in. A release
    // build sends no fence.

    /// A session with this label is one of this core's.
    fn admits(self: *const Core, session: []const u8, label: []const u8) bool {
        return self.fence_prefix.len == 0 or std.mem.startsWith(u8, label, self.fence_prefix) or self.made.contains(session);
    }

    /// `session` may be named in a request. With a fence the label decides, and the list
    /// is where the labels are: a session it does not hold does not exist.
    fn exists(self: *const Core, session: []const u8) bool {
        return self.fence_prefix.len == 0 or self.listed(session) or self.made.contains(session);
    }

    /// What a new connection's `session.bootstrap` attaches (see `bootstrapAttach`). With
    /// a fence always none: no label is known yet, so the core attaches its sessions, and
    /// picks one, when the list has arrived. Called with `lock` held; the caller frees the
    /// result with `protocol.Attach.deinit`.
    pub fn bootstrapWanted(self: *const Core, gpa: Allocator) Allocator.Error!protocol.Attach {
        if (self.fence_prefix.len > 0) return .none;
        const known: []const model.Session = if (self.bootstrap_failed) &.{} else self.sessions.items;
        return bootstrapAttach(gpa, self.selected, known, self.auto_pick);
    }

    /// A session a bootstrap answer reports attached although a fenced core asked for
    /// none: detached at once, before a view or a pane is made for it, unless it is this
    /// core's selection. True when it was let go.
    fn letGo(self: *Core, entry: json.Value) bool {
        if (self.fence_prefix.len == 0) return false;
        const id = attachedId(entry) orelse return false;
        if (self.exists(id) and (self.selected == null or self.isSelected(id))) return false;
        self.detach(id);
        return true;
    }

    /// The selected session stopped existing for this core (renamed out of the prefix,
    /// another prefix): detach it and pick as after its destruction.
    fn expelSelected(self: *Core) void {
        const gone = self.selected orelse return;
        const next = if (self.auto_pick) neighbour(self.sessions.items, gone) else null;
        self.detach(gone);
        self.dropFollow(gone);
        // `next` is the id of another list entry, which the removal leaves alone.
        self.removeSession(gone);
        if (next) |n| self.show(n) else self.setSelected(null);
    }

    /// `session` stopped existing for this core.
    fn unlist(self: *Core, session: []const u8) void {
        if (self.isSelected(session)) return self.expelSelected();
        self.dropFollow(session);
        self.removeSession(session);
        if (self.attached.contains(session)) self.detach(session);
    }

    /// Set the fence prefix; "" lifts the fence. The same prefix changes nothing. The
    /// sessions that no longer exist leave the list and are no longer followed; the
    /// selected one is detached and the core picks as after its destruction. The list is
    /// read again, for the sessions that exist now.
    fn setFence(self: *Core, prefix: []const u8) void {
        const gpa = self.gpa;
        self.track_creations = true;
        if (std.mem.eql(u8, prefix, self.fence_prefix)) return;
        const copy = gpa.dupe(u8, prefix) catch return;
        gpa.free(self.fence_prefix);
        self.fence_prefix = copy;

        var selected_out = false;
        var i: usize = 0;
        while (i < self.sessions.items.len) {
            const s = self.sessions.items[i];
            if (self.admits(s.id, s.label)) {
                i += 1;
            } else if (self.isSelected(s.id)) {
                selected_out = true;
                i += 1;
            } else {
                self.dropFollow(s.id);
                if (self.attached.contains(s.id)) self.detach(s.id);
                _ = self.sessions.orderedRemove(i);
                gpa.free(s.id);
                gpa.free(s.label);
                self.dirty = true;
            }
        }
        if (selected_out) self.expelSelected();
        self.syncFollows();
        if (self.ready) self.requestList();
    }

    /// Make `follows` match the session list: one per session other than the selected
    /// one, also for a parked core, which shows none and follows them all (#518). A follow
    /// starts from the view its bootstrap or attach answer carried (#516); while that
    /// answer is on its way no view is asked for, and one is asked only when the answer
    /// brought none, or a view request of this connection was lost.
    fn syncFollows(self: *Core) void {
        // Removing invalidates the iterator: start over after each removal.
        sweep: while (true) {
            var it = self.follows.valueIterator();
            while (it.next()) |f| {
                if (self.listed(f.*.session)) continue;
                self.dropFollow(f.*.session);
                continue :sweep;
            }
            break;
        }
        for (self.sessions.items) |s| {
            if (self.isSelected(s.id)) continue;
            const follow = self.follows.get(s.id) orelse self.createFollow(s.id) orelse continue;
            if (follow.asked) continue;
            if (self.attached.get(s.id)) |state| if (state == .asked) continue;
            self.requestFollowView(follow);
        }
    }

    /// Start the follow of the session an attach answer's entry names from the view the
    /// answer carried for it, unless it is the session this answer shows (`chosen`): that
    /// one's view installs as its own. One the answer attached but this core let go (a
    /// fence) has no attachment here and gets no follow.
    fn seedFollow(self: *Core, entry: json.Value, chosen: ?[]const u8) void {
        const id = attachedId(entry) orelse return;
        if (chosen) |c| if (std.mem.eql(u8, c, id)) return;
        if (!self.attached.contains(id)) return;
        self.seedFollowView(id, model.get(entry, "view"));
    }

    /// Start the follow of `session` from `view`, the view its bootstrap or attach answer
    /// carried (#516): no `session.view` is asked for it until an event names a newer
    /// revision. The answer held no view of the session — none that reads, or none at all
    /// — so the follow is not marked asked, and the next list answer asks for one as it
    /// did before. A view the follow held from the connection before stays held: it is
    /// not this connection's word, and `syncFollows` asks for a newer one.
    fn seedFollowView(self: *Core, session: []const u8, view: ?json.Value) void {
        const follow = self.follows.get(session) orelse self.createFollow(session) orelse return;
        if (self.applyFollowView(follow, view orelse .null)) follow.asked = true;
    }

    /// No attach answer will bring the view of `session` (its attach was refused, or its
    /// answer was lost): the follow of a session that is not shown asks for one now
    /// (#516, #602). The shown session reads its view through `adopt` and `showSelected`.
    fn askFollowWithoutAttach(self: *Core, session: []const u8) void {
        if (self.isSelected(session)) return;
        const follow = self.follows.get(session) orelse return;
        if (!follow.asked) self.requestFollowView(follow);
    }

    fn createFollow(self: *Core, session: []const u8) ?*Follow {
        const gpa = self.gpa;
        const follow = gpa.create(Follow) catch return null;
        const id = gpa.dupe(u8, session) catch {
            gpa.destroy(follow);
            return null;
        };
        follow.* = .{ .session = id };
        self.follows.put(gpa, id, follow) catch {
            gpa.free(id);
            gpa.destroy(follow);
            return null;
        };
        return follow;
    }

    /// Stop following `session`: its view and the lead blocks of its tabs go.
    fn dropFollow(self: *Core, session: []const u8) void {
        const follow = self.follows.get(session) orelse return;
        self.unawait(.{ .follow = follow.session });
        self.forgetLate(.{ .follow = follow.session });
        follow.view = null;
        self.syncLeads(follow);
        _ = self.follows.remove(follow.session);
        if (follow.arena) |arena| arena.deinit();
        self.gpa.free(follow.session);
        self.gpa.destroy(follow);
        self.dirty = true;
        // Without its view a demanded block of the session has nothing to be drawn from.
        self.syncWatched();
    }

    fn clearFollows(self: *Core) void {
        while (true) {
            var it = self.follows.valueIterator();
            const follow = it.next() orelse break;
            self.dropFollow(follow.*.session);
        }
    }

    /// The selected session `old` is another session's turn: follow it from the view and
    /// the block texts its panes hold, so that its tabs do not blink. Called while its
    /// panes are still there.
    fn handOver(self: *Core, old: []const u8) void {
        // A follow of the selected session exists only until its attach answers
        // (`applyView` ends it), so with one there is no view of the panes to hand over.
        if (!self.listed(old) or self.follows.contains(old)) return;
        const follow = self.createFollow(old) orelse return;
        follow.view = self.view;
        follow.arena = self.view_arena;
        self.view = null;
        self.view_arena = null;
        follow.want_revision = self.want_revision;
        // A view held while the link is down is read again by the next connection.
        follow.asked = self.ready and follow.view != null;
        follow.view_current = self.view_current;
        self.syncLeads(follow);
        if (follow.view) |v| if (follow.want_revision > v.revision) self.requestFollowView(follow);
    }

    fn requestFollowView(self: *Core, follow: *Follow) void {
        if (!self.ready) return;
        if (follow.inflight) {
            follow.again = true;
            return;
        }
        const gpa = self.gpa;
        const session = gpa.dupe(u8, follow.session) catch return;
        const payload = protocol.sessionView(gpa, session) catch return gpa.free(session);
        if (!self.sendAwaited(protocol.methods.sessionView, payload, .{ .follow_view = session })) return gpa.free(session);
        follow.inflight = true;
        follow.again = false;
        follow.asked = true;
    }

    /// A `session_view_changed` of a followed session: at most one view request. While
    /// one is in flight its answer is compared with the revision instead.
    fn followRevision(self: *Core, follow: *Follow, revision: i64) void {
        if (revision > follow.want_revision) follow.want_revision = revision;
        if (follow.inflight) return;
        if (follow.view) |v| if (revision <= v.revision) return;
        self.requestFollowView(follow);
    }

    /// Take a `session.view` result of a followed session; an older revision is dropped.
    /// Whether the answer held a view of the session at all — one of another session, or
    /// one that does not read, did not, and only a held view marks the follow asked
    /// (#516).
    fn applyFollowView(self: *Core, follow: *Follow, value: json.Value) bool {
        var arena: std.heap.ArenaAllocator = .init(self.gpa);
        const parsed = model.parseView(arena.allocator(), value) catch {
            arena.deinit();
            return false;
        };
        if (!std.mem.eql(u8, parsed.session, follow.session)) {
            arena.deinit();
            return false;
        }
        if (follow.view) |held| {
            if (parsed.revision < held.revision) {
                arena.deinit();
                return true;
            }
        }
        if (follow.arena) |old| old.deinit();
        follow.arena = arena;
        follow.view = parsed;
        follow.view_current = true;
        self.dirty = true;
        self.syncLeads(follow);
        // A demanded block the view draws now starts; one it no longer draws stops.
        self.syncWatched();
        return true;
    }

    /// Make `leads` match the tabs of `follow`'s view: one per tab whose lead block is a
    /// terminal of Rex's own. A new lead asks the server what its terminal runs. Make `beside`
    /// match the other such terminals the tabs draw: a new one asks only for its process (#226).
    /// A block of another creator is asked nothing: its tab shows its label (#1220).
    fn syncLeads(self: *Core, follow: *Follow) void {
        for ([_]*std.StringHashMapUnmanaged(*Lead){ &self.leads, &self.beside }) |map| {
            var it = map.valueIterator();
            while (it.next()) |l| {
                if (std.mem.eql(u8, l.*.session, follow.session)) l.*.seen = false;
            }
        }
        if (follow.view) |*view| for (view.windows) |*w| {
            const face = model.leadBlock(w);
            for (w.blocks) |*block| {
                if (!block.shellApi()) continue;
                const map = if (face != null and block == face.?) &self.leads else &self.beside;
                self.syncLead(map, follow.session, block, false);
            }
        };
        for ([_]*std.StringHashMapUnmanaged(*Lead){ &self.leads, &self.beside }) |map| {
            sweep: while (true) {
                var rest = map.valueIterator();
                while (rest.next()) |l| {
                    if (l.*.seen) continue;
                    self.destroyLead(map, l.*);
                    continue :sweep;
                }
                break;
            }
        }
    }

    /// Late answers must not reach the restarted program, but its tab or minimized row
    /// keeps the last known caption until fresh answers arrive (#1234).
    fn pauseLead(self: *Core, lead: *Lead) void {
        if (lead.reads == .paused) return;
        self.cancelResumeRead(lead.last_resume_request);
        self.unawait(.{ .serial = lead.serial });
        lead.serial = self.next_serial;
        self.next_serial += 1;
        lead.resetReads();
        lead.reads = .paused;
        self.setLeadAtPrompt(lead, false);
        // Keep the candidate's name, not the old instance's grant (#800).
        if (lead.resume_record.eligible) self.setResumeRecord(lead.id, .{ .program = lead.resume_record.program });
    }

    fn syncLead(self: *Core, map: *std.StringHashMapUnmanaged(*Lead), session: []const u8, b: *const model.Block, reattached: bool) void {
        const lead = map.get(b.id) orelse self.createLead(map, session, b) orelse return;
        lead.seen = true;
        if (b.unavailable != null) return self.pauseLead(lead);
        if (!reattached and lead.reads == .asked) return;
        lead.reads = .due;
        if (map == &self.beside) self.requestBeside(lead) else self.requestLead(lead);
    }

    /// A lead of `b` of `session` in `map` (`leads`, `stashed` or `beside`).
    fn createLead(self: *Core, map: *std.StringHashMapUnmanaged(*Lead), session: []const u8, b: *const model.Block) ?*Lead {
        const block = b.id;
        const gpa = self.gpa;
        const lead = gpa.create(Lead) catch return null;
        const id = gpa.dupe(u8, block) catch {
            gpa.destroy(lead);
            return null;
        };
        const owner = gpa.dupe(u8, session) catch {
            gpa.free(id);
            gpa.destroy(lead);
            return null;
        };
        lead.* = .{ .id = id, .session = owner, .serial = self.next_serial };
        map.put(gpa, id, lead) catch {
            gpa.free(owner);
            gpa.free(id);
            gpa.destroy(lead);
            return null;
        };
        self.next_serial += 1;
        // Only its process is asked about a block beside a followed tab's lead (#226).
        const full = map != &self.beside;
        // The pane of a session shown until now knows its block already.
        if (self.shownEntry(block)) |entry| {
            self.setText(&lead.program, entry.program);
            self.setText(&lead.cwd, entry.cwd);
            lead.agent = entry.agent;
            lead.process_glyph = entry.process_glyph;
            lead.at_prompt = entry.at_prompt;
            // A block beside a lead keeps no report or title: nothing would keep them current.
            if (full) {
                if (entry.title) |title| _ = self.setTitle(&lead.title, title);
                _ = lead.tab_report.replace(gpa, entry.tab_report) catch false;
                lead.activity = entry.activity;
                lead.since = entry.since;
            }
            // A minimized pane goes on saying what resumes (#800); nothing asks a block beside a lead.
            if (map == &self.stashed) self.copyResumeRecord(&lead.resume_record, entry.resume_record);
            // Only a running shell can take over outstanding reads from the old serial.
            if (self.ready and b.unavailable == null and !entry.recovered and !entry.unavailable and entry.program.len > 0) {
                lead.reads = .asked;
                if (full and self.pending.contains(entry.last_status_request)) self.requestLeadStatus(lead);
                if (self.pending.contains(entry.last_process_request)) self.requestLeadProcess(lead);
                if (map == &self.stashed and self.pending.contains(entry.last_resume_request)) self.requestLeadResume(lead);
                if (self.pending.get(entry.last_title_request)) |request| {
                    if (full and request == .entry_title and request.entry_title.revision == entry.title_revision) self.requestLeadTitle(lead);
                }
            }
        } else if (if (map == &self.leads) self.beside.get(block) else if (!full) self.leads.get(block) else null) |was| {
            // A pane of a followed tab that becomes its lead, or a lead that steps aside: it
            // keeps what it runs. A lead still asks for its report and title.
            self.setText(&lead.program, was.program);
            self.setText(&lead.cwd, was.cwd);
            lead.agent = was.agent;
            lead.process_glyph = was.process_glyph;
            lead.at_prompt = was.at_prompt;
            if (!full and was.reads == .asked and !was.process.inflight) lead.reads = .asked;
        }
        self.dirty = true;
        return lead;
    }

    fn destroyLead(self: *Core, map: *std.StringHashMapUnmanaged(*Lead), lead: *Lead) void {
        const gpa = self.gpa;
        self.cancelResumeRead(lead.last_resume_request);
        self.unawait(.{ .serial = lead.serial });
        _ = map.remove(lead.id);
        gpa.free(lead.session);
        lead.tab_report.deinit(gpa);
        if (lead.title) |title| gpa.free(title);
        gpa.free(lead.program);
        gpa.free(lead.cwd);
        gpa.free(lead.resume_record.program);
        gpa.free(lead.id);
        gpa.destroy(lead);
        self.dirty = true;
    }

    fn leadBySerial(self: *Core, serial: u64) ?*Lead {
        for ([_]*const std.StringHashMapUnmanaged(*Lead){ &self.leads, &self.stashed, &self.beside }) |map| {
            var it = map.valueIterator();
            while (it.next()) |lead| if (lead.*.serial == serial) return lead.*;
        }
        return null;
    }

    /// Ask what the lead's terminal runs, reports and is titled.
    fn requestLead(self: *Core, lead: *Lead) void {
        if (!self.ready or lead.reads == .paused) return;
        self.requestLeadProcess(lead);
        self.requestLeadStatus(lead);
        self.requestLeadTitle(lead);
        // A minimized pane's row is a pane's row, which says what resumes (#800); the row of a
        // followed session's tab is not.
        if (self.stashed.get(lead.id) == lead) self.requestLeadResume(lead);
        lead.reads = .asked;
    }

    /// Ask what a block beside a followed tab's lead runs (#226).
    fn requestBeside(self: *Core, other: *Lead) void {
        if (!self.ready or other.reads == .paused) return;
        self.requestLeadProcess(other);
        other.reads = .asked;
    }

    fn requestLeadTitle(self: *Core, lead: *Lead) void {
        if (lead.title_refresh.inflight) {
            lead.title_refresh.again = true;
            return;
        }
        lead.title_refresh.again = false;
        const payload = protocol.blockCall(self.gpa, lead.session, lead.id) catch return;
        lead.title_refresh.inflight = self.sendAwaited(protocol.methods.terminalTitle, payload, .{ .lead_title = .{ .serial = lead.serial, .revision = lead.title_revision } });
    }

    fn requestLeadProcess(self: *Core, lead: *Lead) void {
        if (lead.process.inflight) {
            lead.process.again = true;
            return;
        }
        lead.process.again = false;
        const payload = protocol.blockCall(self.gpa, lead.session, lead.id) catch return;
        lead.process.inflight = self.sendAwaited(protocol.methods.terminalProcess, payload, .{ .lead_process = lead.serial });
    }

    fn requestLeadStatus(self: *Core, lead: *Lead) void {
        if (lead.status.inflight) {
            lead.status.again = true;
            return;
        }
        lead.status.again = false;
        const payload = protocol.blockCall(self.gpa, lead.session, lead.id) catch return;
        lead.status.inflight = self.sendAwaited(protocol.methods.terminalProgramStatus, payload, .{ .lead_status = lead.serial });
    }

    /// Ask for the minimized pane's resume candidates (#800).
    fn requestLeadResume(self: *Core, lead: *Lead) void {
        if (!self.resume_records_offered or self.resume_pending or lead.reads == .paused) return;
        if (lead.resume_refresh.inflight) {
            lead.resume_refresh.again = true;
            return;
        }
        lead.resume_refresh.again = false;
        lead.resume_refresh.inflight = self.sendResumeRead(lead.session, lead.id, &lead.last_resume_request, .{ .lead_resume = lead.serial });
    }

    /// A change during a read supersedes its result. Failure (including timeout)
    /// still clears the cached decision while the one follow-up is pending.
    fn finishLeadResume(self: *Core, lead: *Lead, result: ?json.Value) void {
        lead.resume_refresh.inflight = false;
        if (result == null or !lead.resume_refresh.again)
            self.setResumeRecord(lead.id, tab_meta.ResumeRecord.read(result orelse .null));
        if (lead.resume_refresh.again) self.requestLeadResume(lead);
    }

    /// A block of a session that is not selected sent an event: its lead's events are
    /// followed, a pane beside it asks only when its process changes (#226).
    fn followedBlockEvent(self: *Core, payload: json.Value) void {
        const block = model.str(model.get(payload, "block_id")) orelse return;
        if (!terminalEvent(payload)) return;
        if (self.leads.get(block)) |lead| return self.leadEvent(lead, payload);
        const other = self.beside.get(block) orelse return;
        if (other.reads == .paused) return;
        if (std.mem.eql(u8, model.str(model.get(payload, "name")) orelse "", "process_changed")) {
            self.setLeadAtPrompt(other, false);
            self.requestLeadProcess(other);
        }
    }

    /// A followed block sent an event: a lead block of a tab of a session that is not
    /// selected, or a minimized pane of the selected one. A block beside a lead asks only
    /// when its process changes (`followedBlockEvent`); any other block costs no request.
    fn leadEvent(self: *Core, lead: *Lead, payload: json.Value) void {
        if (lead.reads == .paused) return;
        const name = model.str(model.get(payload, "name")) orelse return;
        if (std.mem.eql(u8, name, "process_changed")) {
            self.setLeadAtPrompt(lead, false);
            self.requestLeadProcess(lead);
        } else if (std.mem.eql(u8, name, "program_status_changed") or std.mem.eql(u8, name, "program_status_removed")) {
            self.requestLeadStatus(lead);
        } else if (std.mem.eql(u8, name, "program_resume_changed")) {
            // Only a minimized pane of the selected session is asked: its row is a pane's row (#800).
            if (self.stashed.get(lead.id) == lead) {
                self.resumeChanged(lead.id, lead.resume_record, payload);
                self.requestLeadResume(lead);
            }
        } else if (std.mem.eql(u8, name, "title_changed")) {
            const title = model.str(model.get(model.get(payload, "payload") orelse .null, "title")) orelse return;
            lead.title_revision +%= 1;
            // The one event that carries all of its answer.
            _ = self.setTitle(&lead.title, title);
        }
    }

    // ------------------------------------------------------------------- panes

    /// Make `entries` match the blocks the view draws as terminals: new blocks get a pane and
    /// a data stream, blocks that left every window lose theirs. The demanded blocks of
    /// the other sessions keep theirs (`keepDemanded`). A block of another creator that
    /// presents a terminal is one of them (#1220); what the view says of it is copied into its
    /// entry (`followBlock`).
    fn reconcile(self: *Core, tickets: ?json.Value, reattached: bool) void {
        var it = self.entries.valueIterator();
        while (it.next()) |entry| entry.*.seen = false;

        if (self.view) |view| for (view.windows) |w| for (w.blocks) |b| {
            if (!b.terminal) continue;
            if (self.entries.get(b.id)) |entry| {
                const restoring = entry.minimized_preview;
                if (restoring) {
                    entry.pane.detachSurface();
                    entry.minimized_preview = false;
                }
                if (entry.seen) continue;
                entry.seen = true;
                const refresh = reattached or entry.watched or entry.unavailable or entry.recovered or (!entry.shell and b.shellApi());
                if (entry.watched) {
                    entry.watched = false;
                    self.inherit(entry);
                }
                // Its tickets are asked for in the session that draws it.
                self.setEntrySession(entry, view.session);
                // Its stream ended (say, a server restart): open a new one. One of a block the
                // server says is unavailable stops, and one of a block back starts afresh.
                self.followBlock(entry, .of(b), reattached);
                // Ask only after installing the new capabilities, including on promotion and
                // restore. The old instance's metadata does not describe the one back (#1234).
                if (refresh) self.requestBlockInfo(entry) else if (restoring) self.requestResume(entry);
                if (reattached and entry.pane.hidePreedit()) self.checkPreedit(entry);
            } else {
                self.createEntry(b.id, view.session, ticketFor(tickets, b.id), .shown, .of(b));
            }
            // The view names each block's owner; a block this client made is its own.
            if (self.entries.get(b.id)) |entry| entry.size.owned = self.isMe(b.owner);
        };
        self.keepDemanded();
        // Before the panes go: a pane minimized now starts from what it knew.
        self.syncStashed(reattached);

        // Removing invalidates the iterator: start over after each removal.
        sweep: while (true) {
            var rest = self.entries.valueIterator();
            while (rest.next()) |entry| {
                if (entry.*.seen) continue;
                if (entry.*.minimized_preview) if (self.minimizedTerminal(entry.*.id)) |hidden| {
                    const caps: Caps = .of(hidden.asBlock());
                    const back = entry.*.recovered or entry.*.unavailable;
                    if (reattached or back or caps.unavailable or entry.*.shell != caps.shell)
                        self.followBlock(entry.*, caps, reattached);
                    // The open viewer has its own caption, but shares the row's resume read.
                    if (back and caps.shell and !caps.unavailable) self.requestCaption(entry.*);
                    continue;
                };
                self.removeEntry(entry.*);
                continue :sweep;
            }
            break;
        }
    }

    /// Make `stashed` match Rex's own terminals of the view's minimized layers that no tab
    /// draws. A new one asks what its terminal runs, reports and is titled (three requests), and
    /// of a server whose terminals list them, what resumes (#800), unless the pane it was until
    /// now knew already (#233). On a new connection
    /// (`reattached`) every one asks: a pane minimized while the link was down knew only
    /// what it ran before.
    fn syncStashed(self: *Core, reattached: bool) void {
        var it = self.stashed.valueIterator();
        while (it.next()) |l| l.*.seen = false;
        if (self.view) |view| for (view.windows) |w| for (w.hidden) |h| {
            // Only a terminal of Rex's own has a row: its methods say what it runs (#1220).
            if (!h.shellApi()) continue;
            if (self.entries.get(h.id)) |entry| if (entry.seen) continue;
            self.syncLead(&self.stashed, view.session, &h.asBlock(), reattached);
        };
        sweep: while (true) {
            var rest = self.stashed.valueIterator();
            while (rest.next()) |l| {
                if (l.*.seen) continue;
                self.destroyLead(&self.stashed, l.*);
                continue :sweep;
            }
            break;
        }
    }

    // ------------------------------------------- demanded blocks of other sessions
    //
    // The app draws tabs of sessions the core does not show (the cards of the overview and
    // of the window wheel, #504) and names their terminal blocks with `demandBlocks`. Each
    // of them that the followed view of its session draws has an entry here as a pane of the
    // selected session has: a pane and a data stream, whose ticket is asked for in the
    // block's own session, which is attached as every session is (#505). Such an entry is
    // `watched`: looked at only. What its tab shows in the state stays its lead's.

    /// The block of the followed view `view` that draws `block` as a terminal (not in a
    /// minimized layer); null when it does not.
    fn drawnTerminal(view: *const model.View, block: []const u8) ?*const model.Block {
        for (view.windows) |w| for (w.blocks) |*b| {
            if (b.terminal and std.mem.eql(u8, b.id, block)) return b;
        };
        return null;
    }

    /// Mark the entries of the demanded blocks that the views of their sessions draw, and
    /// make the ones that are missing. A pane of the session shown until now that is
    /// demanded stays, looked at only (`demote`). The selected session's own view decides
    /// for its blocks.
    fn keepDemanded(self: *Core) void {
        var it = self.demanded.iterator();
        while (it.next()) |kv| {
            const block = kv.key_ptr.*;
            const session = kv.value_ptr.*;
            const selected = self.isSelected(session);
            if (selected and self.view != null) continue;
            // Selected and not shown yet: the view it was followed with still holds.
            const view = self.viewOf(session) orelse continue;
            const drawn = drawnTerminal(view, block) orelse continue;
            const entry = self.entries.get(block) orelse {
                self.createEntry(block, session, null, .watched, .of(drawn.*));
                continue;
            };
            // The local viewer of a minimized pane is the shown session's.
            if (entry.minimized_preview) continue;
            entry.seen = true;
            if (!entry.watched) {
                // A pane of this session already: its own view is on its way.
                if (selected and std.mem.eql(u8, entry.session, session)) continue;
                // A pane the shown session's view draws stays its pane, whatever session
                // the demand names for the block (a tab on its way to another session).
                if (self.view) |*own| if (drawnTerminal(own, block) != null) continue;
                // A pane of the session shown until now. When the demand names the one
                // shown from here on (the tab went there), that session's view makes it a
                // pane again, in its own name.
                self.demote(entry);
            }
            self.setEntrySession(entry, session);
            self.followBlock(entry, .of(drawn.*), false);
        }
    }

    /// The demand or a followed view changed: make the watched entries match. The panes of
    /// the selected session are left as they are.
    fn syncWatched(self: *Core) void {
        var it = self.entries.valueIterator();
        while (it.next()) |entry| {
            if (entry.*.watched) entry.*.seen = false;
        }
        self.keepDemanded();
        // Removing invalidates the iterator: start over after each removal.
        sweep: while (true) {
            var rest = self.entries.valueIterator();
            while (rest.next()) |entry| {
                if (!entry.*.watched or entry.*.seen) continue;
                self.removeEntry(entry.*);
                continue :sweep;
            }
            break;
        }
    }

    /// A new control connection: the streams of the watched entries may have died with the
    /// old one, as those of the shown session's panes (`reconcile` restarts these).
    fn restartWatched(self: *Core) void {
        var it = self.entries.valueIterator();
        while (it.next()) |entry| {
            if (!entry.*.watched or entry.*.unavailable) continue;
            if (entry.*.stream) |stream| stream.restart() else self.startStream(entry.*, null);
        }
    }

    /// The session of `entry` is no longer shown and its block is demanded: it is looked at
    /// only from here on, on the stream it has. Its lead holds what the pane knew
    /// (`handOver`), so its record leaves `blocks`; input not sent yet is dropped, and the
    /// size rules forget what this client took and asked for.
    fn demote(self: *Core, entry: *Entry) void {
        entry.watched = true;
        self.cancelResumeRead(entry.last_resume_request);
        self.copyResumeRecord(&entry.resume_record, .{});
        // Its block was given up with the session's other panes (`disownPanes`): shown
        // again, it is taken and sized as a pane made then.
        entry.size.givenUp();
        entry.theme.lost();
        // Its take on the way counts for nothing: its answer is no answer to the take of a
        // show again.
        var it = self.pending.iterator();
        while (it.next()) |kv| if (kv.value_ptr.* == .take and kv.value_ptr.take == entry.serial) {
            self.pending.removeByPtr(kv.key_ptr);
            break;
        };
        self.unawait(.{ .take = entry.serial });
        _ = self.blocks.remove(entry.id);
        entry.clearInput();
        entry.preedit_ask = null;
        _ = entry.pane.hidePreedit();
        self.dirty = true;
        // Its block was this client's until now: the colors this device asked for it go back (#1158).
        self.leaveTheme(entry, false);
    }

    fn setEntrySession(self: *Core, entry: *Entry, session: []const u8) void {
        if (std.mem.eql(u8, entry.session, session)) return;
        const copy = self.gpa.dupe(u8, session) catch return;
        self.gpa.free(entry.session);
        entry.session = copy;
    }

    /// Whether the selected session has a pane: a watched block is none of its.
    fn hasPanes(self: *const Core) bool {
        var it = self.entries.valueIterator();
        while (it.next()) |entry| if (!entry.*.watched) return true;
        return false;
    }

    /// The pane of `block` in the selected session; a block that is only watched has none.
    fn shownEntry(self: *const Core, block: []const u8) ?*Entry {
        const entry = self.entries.get(block) orelse return null;
        return if (entry.watched) null else entry;
    }

    /// The pane of `block` in the selected session when it is Rex's own terminal and available
    /// (`Entry.shell`, `!Entry.unavailable`): one the `com.superlogical.terminal` methods may be
    /// asked of. A block of another creator or an unavailable block takes none of them (#1220).
    fn shellEntry(self: *const Core, block: []const u8) ?*Entry {
        const entry = self.shownEntry(block) orelse return null;
        return if (entry.shell and !entry.unavailable) entry else null;
    }

    /// Whether `block` is known to take no `com.superlogical.terminal` method (#1220): a pane of
    /// another creator, or a block a held view names with another creator (`model.Block.shell`).
    /// None is sent for it, and nothing is reported for the refusal it would earn. A block no
    /// view names, or one whose creator an older server left out, is the server's to judge, as
    /// before.
    fn knownNoShell(self: *const Core, block: []const u8) bool {
        if (self.entries.get(block)) |entry| return !entry.shell;
        if (self.view) |*v| if (model.findBlock(v, block)) |b| return !b.shell;
        var it = self.follows.valueIterator();
        while (it.next()) |follow| if (follow.*.view) |*v| if (model.findBlock(v, block)) |b| return !b.shell;
        return false;
    }

    /// Whether `block` is known to take no `com.superlogical.terminal` method or input now
    /// because the server says it is unavailable (#1220).
    fn knownUnavailable(self: *const Core, block: []const u8) bool {
        if (self.entries.get(block)) |entry| if (entry.unavailable) return true;
        if (self.view) |*v| if (model.findBlock(v, block)) |b| if (b.unavailable != null) return true;
        var it = self.follows.valueIterator();
        while (it.next()) |follow| if (follow.*.view) |*v| if (model.findBlock(v, block)) |b| if (b.unavailable != null) return true;
        return false;
    }

    /// Whether `block` of `session` may take `com.superlogical.terminal` methods now: a known
    /// shell that is available, and whose entry (when present) belongs to that session.
    fn shellBlockUsable(self: *const Core, session: []const u8, block: []const u8) bool {
        if (self.knownNoShell(block) or self.knownUnavailable(block)) return false;
        if (self.entries.get(block)) |entry| {
            if (!entry.shell or entry.unavailable) return false;
            if (!std.mem.eql(u8, entry.session, session)) return false;
        }
        return true;
    }

    /// What a view says of a block an entry draws (#1220), copied into the entry: the view's
    /// memory is not the entry's to keep.
    const Caps = struct {
        shell: bool = true,
        unavailable: bool = false,

        fn of(b: model.Block) Caps {
            return .{ .shell = b.shellApi(), .unavailable = b.unavailable != null };
        }
    };

    /// Make `entry` follow what a view now says of its block (#1220). A block the server says is
    /// unavailable loses its stream, and with it every way for input to reach it. One that is
    /// back, or that an event said is back (`Entry.recovered`), gets a stream made afresh once
    /// the old one's thread is gone: never the old one resumed, which the plugin that started
    /// over does not know. Otherwise a stream that ended is opened again for Rex's own terminal,
    /// as always, and for another creator's block only on a new connection (`reattached`): such
    /// a block closes its stream when it has no terminal data to give, and opening it at every
    /// view would ask for it in a loop.
    fn followBlock(self: *Core, entry: *Entry, caps: Caps, reattached: bool) void {
        const was_unavailable = entry.unavailable;
        const was_shell = entry.shell;
        entry.shell = caps.shell;
        entry.unavailable = caps.unavailable;
        if (was_unavailable != caps.unavailable or was_shell != caps.shell) {
            // An action begun on the pane as it was does not reach it as it is now.
            self.invalidateComposerLocked();
            self.dirty = true;
            self.setAtPrompt(entry, false);
            if (!caps.shell or caps.unavailable) entry.clearInput();
        }
        // A restart can finish between views. The block id survived, but the program that
        // received focus did not. Let syncFocus tell only the new instance (#1234).
        if (!was_shell and (caps.shell or caps.unavailable or entry.recovered)) {
            if (self.focus_told) |old| if (std.mem.eql(u8, old, entry.id)) self.forgetFocusTold();
        }
        if (caps.unavailable) {
            entry.recovered = false;
            entry.restream = false;
            if (entry.stream) |stream| {
                stream.stop();
                // Its thread may be waiting here for a ticket.
                self.lock.signal();
            }
            return;
        }
        const back = was_unavailable or entry.recovered;
        entry.recovered = false;
        // The UI may not have seen an unavailable frame. Recheck the shown grid on
        // the next online step; SizeRules coalesces a later fit of the same surface.
        if (back and entry.size.shown) entry.size.ask_pending = true;
        // A plugin that started over may be another version, or have its first size again (#1388):
        // a pane that is not shown now asks when it is.
        if (back and !caps.shell) entry.size.asked = null;
        if (entry.stream) |stream| {
            if (back) {
                stream.stop();
                entry.restream = true;
                self.lock.signal();
            } else if (reattached) stream.restart();
        } else if (back or reattached or entry.shell) {
            self.startStream(entry, null);
        }
    }

    /// The block of a minimized layer of the selected session's view that a local viewer may
    /// draw (`minimizedPreview`): a terminal no tab draws. One of Rex's own is one with a row
    /// (`stashed`, #233); a block of another creator drawn as a terminal has none, having nothing
    /// to ask (#1220).
    fn minimizedTerminal(self: *const Core, block: []const u8) ?model.HiddenBlock {
        const view: ?*const model.View = if (self.view) |*v| v else null;
        if (self.stashed.contains(block))
            return (if (view) |v| hiddenOf(v, block) else null) orelse .{ .id = block, .layer = "", .terminal = true };
        const v = view orelse return null;
        const hidden = hiddenOf(v, block) orelse return null;
        if (!hidden.terminal or hidden.shellApi()) return null;
        for (v.windows) |w| for (w.blocks) |b| if (std.mem.eql(u8, b.id, block)) return null;
        return hidden;
    }

    fn hiddenOf(view: *const model.View, block: []const u8) ?model.HiddenBlock {
        for (view.windows) |w| for (w.hidden) |h| if (std.mem.eql(u8, h.id, block)) return h;
        return null;
    }

    fn ticketFor(tickets: ?json.Value, block: []const u8) ?[]const u8 {
        for (model.items(tickets)) |t| {
            const id = model.str(model.get(t, "block_id")) orelse continue;
            if (std.mem.eql(u8, id, block)) return model.str(model.get(t, "ticket"));
        }
        return null;
    }

    /// Set the pane's role before its first requests, including a minimized preview's
    /// read through its row. A watched block asks nothing about its terminal, nor does a block
    /// of another creator (`caps`, #1220), which also has no stream while it is unavailable.
    fn createEntry(self: *Core, block: []const u8, session: []const u8, ticket: ?[]const u8, role: enum { shown, watched, minimized_preview }, caps: Caps) void {
        const gpa = self.gpa;
        const p = pane.Pane.create(gpa, self.host.glyphs) catch return;
        p.setThreadTag(pane.Trace.blockTag(block));
        p.setFontSizePx(self.font_sp * self.px_per_sp);
        p.setFont(self.line_height);
        p.setPaddingPx(self.pad_px);
        p.setTextContrast(self.text_contrast);
        p.setBoldBright(self.bold_bright);
        p.setTerminalPalette(self.terminal_palette);
        p.setDeviceLooks(self.device_looks);
        p.setSearchColors(self.search_colors);
        p.setCursorStyle(self.cursor_style, self.cursor_force);
        p.setCursorLook(self.cursor_look);
        const entry = gpa.create(Entry) catch return p.destroy();
        const id = gpa.dupe(u8, block) catch {
            gpa.destroy(entry);
            return p.destroy();
        };
        const owner = gpa.dupe(u8, session) catch {
            gpa.free(id);
            gpa.destroy(entry);
            return p.destroy();
        };
        entry.* = .{
            .core = self,
            .id = id,
            .session = owner,
            .watched = role == .watched,
            .minimized_preview = role == .minimized_preview,
            .serial = self.next_serial,
            .pane = p,
            .shell = caps.shell,
            .unavailable = caps.unavailable,
        };
        self.entries.put(gpa, id, entry) catch return self.destroyEntry(entry);
        self.next_serial += 1;
        if (!entry.watched) {
            self.inherit(entry);
            self.requestBlockInfo(entry);
        }
        if (!entry.unavailable) self.startStream(entry, ticket);
    }

    /// A tab of a session followed until now, or a pane shown again: `entry` starts from
    /// what its row or its capsule showed.
    fn inherit(self: *Core, entry: *Entry) void {
        const lead = self.stashed.get(entry.id) orelse self.leads.get(entry.id) orelse self.beside.get(entry.id) orelse return;
        if (lead.title) |title| _ = self.setTitle(&entry.title, title);
        self.setText(&entry.program, lead.program);
        self.setText(&entry.cwd, lead.cwd);
        self.copyResumeRecord(&entry.resume_record, lead.resume_record);
        entry.agent = lead.agent;
        entry.process_glyph = lead.process_glyph;
        entry.at_prompt = lead.at_prompt;
        _ = entry.tab_report.replace(self.gpa, lead.tab_report) catch false;
        entry.activity = lead.activity;
        entry.since = lead.since;
        // What a block beside a lead reports was never asked.
        entry.status_known = self.beside.get(entry.id) != lead and lead.statusKnown();
        self.syncBlockInfo(entry);
    }

    fn startStream(self: *Core, entry: *Entry, ticket: ?[]const u8) void {
        entry.stream = ds.DataStream.start(self.gpa, self.io, self.reached orelse self.server, self.net, entry.pane, ticket, .{
            .ctx = entry,
            .ticket = streamTicket,
            .title = streamTitle,
            .exited = streamExited,
            .may_dial = streamMayDial,
            .opened = streamOpened,
        }) catch return;
        self.live_streams += 1;
    }

    /// The block is gone: stop its stream. The pane goes with the stream's thread.
    fn removeEntry(self: *Core, entry: *Entry) void {
        self.cancelResumeRead(entry.last_resume_request);
        self.unawait(.{ .serial = entry.serial });
        if (self.focus_told) |old| if (std.mem.eql(u8, old, entry.id)) {
            if (self.blockInputSession(entry)) |session| {
                _ = self.sendBlockInput(entry, protocol.blockFocus(self.gpa, session, entry.id, false));
            }
            self.forgetFocusTold();
        };
        // The block shows this device's palette until Rex's theme is sent back for it (#1158).
        self.leaveTheme(entry, true);
        _ = self.entries.remove(entry.id);
        _ = self.blocks.remove(entry.id);
        entry.removed = true;
        // The UI drops the block's surface now; stop drawing to it.
        entry.pane.detachSurface();
        if (entry.stream) |s| {
            s.stop();
            // Its thread may be waiting here for a ticket.
            self.lock.signal();
        } else {
            self.destroyEntry(entry);
        }
    }

    fn destroyEntry(self: *Core, entry: *Entry) void {
        const gpa = self.gpa;
        entry.pane.destroy();
        entry.input.deinit(gpa);
        entry.pastes.deinit(gpa);
        entry.tab_report.deinit(gpa);
        entry.issued.deinit(gpa);
        if (entry.title) |title| gpa.free(title);
        gpa.free(entry.program);
        gpa.free(entry.cwd);
        gpa.free(entry.resume_record.program);
        gpa.free(entry.session);
        gpa.free(entry.id);
        gpa.destroy(entry);
    }

    fn entryBySerial(self: *Core, serial: u64) ?*Entry {
        var it = self.entries.valueIterator();
        while (it.next()) |entry| if (entry.*.serial == serial) return entry.*;
        return null;
    }

    /// Bytes typed into a terminal. Dropped while disconnected and kept on the pane
    /// while its fenced session is reattaching.
    fn queueInput(self: *Core, entry: *Entry, bytes: []const u8) bool {
        if (!entry.shell or entry.unavailable or entry.removed or entry.minimized_preview or entry.watched or
            !self.ready or self.selected == null) return false;
        if (!std.mem.eql(u8, entry.session, self.selected.?)) return false;
        // Typing is using the terminal: it follows this device from here on.
        self.sizeStep(entry, .used);
        entry.input.appendSlice(self.gpa, bytes) catch return false;
        self.flushInput(entry);
        return true;
    }

    /// `queueInput` of a whole paste, marks included when it is `bracketed`.
    fn queuePaste(self: *Core, entry: *Entry, bytes: []const u8, bracketed: bool) bool {
        entry.pastes.ensureUnusedCapacity(self.gpa, 1) catch return false;
        const start = entry.taken + entry.input.items.len;
        if (!self.queueInput(entry, bytes)) return false;
        entry.pastes.appendAssumeCapacity(.{ .start = start, .end = start + bytes.len, .bracketed = bracketed });
        return true;
    }

    /// The server refused the last write: the unsent rest of a paste it held a part of is
    /// dropped, so that the program gets no text with a hole. A bracketed paste the program
    /// got an earlier part of is closed first. The closing bytes are plain input: refused
    /// too, they are not sent again.
    fn dropRefusedPaste(self: *Core, entry: *Entry) void {
        const pastes = entry.pastes.items;
        var n: usize = 0;
        // Only the last paste of the write can have a rest, and only the first an earlier part.
        var rest: usize = 0;
        var closing: []const u8 = "";
        while (n < pastes.len and pastes[n].start < entry.taken) : (n += 1) {
            const p = pastes[n];
            if (p.end <= entry.write_start) continue;
            rest = p.end -| entry.taken;
            if (p.bracketed and p.start < entry.write_start) closing = p.closing(entry.write_start - p.start);
        }
        if (n == 0) return;
        entry.input.replaceRangeAssumeCapacity(0, rest, &.{});
        entry.input.insertSlice(self.gpa, 0, closing) catch {
            closing = "";
        };
        for (pastes[n..]) |*p| {
            p.start = p.start - rest + closing.len;
            p.end = p.end - rest + closing.len;
        }
        entry.pastes.replaceRangeAssumeCapacity(0, n, &.{});
    }

    fn flushInput(self: *Core, entry: *Entry) void {
        if (!entry.shell or entry.unavailable or entry.removed) return;
        if (!self.ready or self.resume_pending or entry.watched) return;
        if (self.composer) |op| if (std.mem.eql(u8, op.block, entry.id)) return;
        if (entry.write_inflight or entry.input.items.len == 0 or self.shellPathHeld(entry.id)) return;
        const session = self.selected orelse return;
        if (!std.mem.eql(u8, entry.session, session)) return;
        const n = writeChunkLen(entry.input.items, max_write_bytes);
        const payload = protocol.terminalWrite(self.gpa, session, entry.id, entry.input.items[0..n]) catch return;
        if (!self.sendAwaited(protocol.methods.terminalWrite, payload, .{ .write = entry.serial })) return;
        entry.write_inflight = true;
        entry.input.replaceRangeAssumeCapacity(0, n, &.{});
        entry.write_start = entry.taken;
        entry.taken += n;
        // Everything before this write is answered for.
        var done: usize = 0;
        while (done < entry.pastes.items.len and entry.pastes.items[done].end <= entry.write_start) done += 1;
        entry.pastes.replaceRangeAssumeCapacity(0, done, &.{});
    }

    // ----------------------------------------------------------- terminal size

    /// The control connection ended. Called with `lock` held; also a test seam for a
    /// dropped link.
    pub fn linkEnded(self: *Core) void {
        self.links_ended += 1;
        // The app allowed them on this link: it sweeps the next one first, and allows them anew.
        for (self.restorable.items) |permit| if (permit.taken_back) |said| {
            said.* = true;
        };
        self.restorable.clearRetainingCapacity();
        self.services.invalidate(true);
        if (self.shell_upload) |op| op.link_lost = true;
        self.invalidateComposerLocked();
        self.leaveFocusTold(false);
        // With the code that is no reason for the remote being down.
        self.dropHeldInput("not_connected", "the connection ended");
        // A request that another thread waits for ends: no answer comes on a new link.
        self.lock.signal();
        // A new link takes no tunnel block.
        for (self.forwards.items) |f| {
            f.claimed = false;
            if (f.callback != null) {
                f.callback_until = 0;
                f.gone = true;
            }
        }
        self.ws = null;
        self.link_up = false;
        self.ready = false;
        self.drop_link = false;
        self.clearLink();
    }

    /// Keep this client's id. Another id is another client to the server (the reconnect
    /// token was not accepted): it owns nothing yet.
    fn setClient(self: *Core, id: []const u8, revision: ?i64) void {
        if (self.control_api_revision != revision) {
            self.control_api_revision = revision;
            self.dirty = true;
        }
        if (std.mem.eql(u8, self.client_id, id)) return;
        const copy = self.gpa.dupe(u8, id) catch return;
        self.gpa.free(self.client_id);
        self.client_id = copy;
        var it = self.entries.valueIterator();
        while (it.next()) |entry| {
            entry.*.size.owned = false;
            entry.*.theme.lost();
        }
    }

    fn canTransferWindow(self: *const Core) bool {
        return (self.control_api_revision orelse 0) >= protocol.transfer_revision;
    }

    fn isMe(self: *const Core, owner: ?[]const u8) bool {
        const id = owner orelse return false;
        return self.client_id.len > 0 and std.mem.eql(u8, id, self.client_id);
    }

    /// The grid that fits the surface the app gave the pane; null while that surface
    /// has no area (before the first one, or a size with a zero axis).
    fn wantedSize(entry: *const Entry) ?size_rules.Size {
        if (entry.surface_w == 0 or entry.surface_h == 0) return null;
        const fit = entry.pane.fitGrid(entry.surface_w, entry.surface_h);
        return .{ .cols = fit.cols, .rows = fit.rows, .cell_w = fit.cell_w, .cell_h = fit.cell_h };
    }

    /// Report `event` for the entry's pane to the size rules and send what they decide.
    /// The take goes first, but only takes run in order on the server: a size that
    /// arrives before its take applies when this client becomes the owner. Called with
    /// `lock` held.
    fn sizeStep(self: *Core, entry: *Entry, event: size_rules.Event) void {
        // The person works in a pane of the shown session: no tab is opened over it any more.
        if (event == .used) self.waiting_tab_due = false;
        if (entry.minimized_preview) return;
        // Taking a block needs the attached session. A watched block is never taken or
        // sized: the rules hear of its surface and send nothing, as without a connection. Nor
        // is a block the server says takes no calls now (#1220).
        const session: ?[]const u8 = if (self.ready and !self.resume_pending and !entry.watched and !entry.unavailable) self.selected else null;
        const actions = entry.size.step(event, wantedSize(entry), session != null);
        const to = session orelse return;
        const gpa = self.gpa;
        if (actions.take) {
            const sent = if (protocol.ownBlock(gpa, to, entry.id)) |payload|
                self.sendAwaited(protocol.methods.ownBlock, payload, .{ .take = entry.serial })
            else |_|
                false;
            if (!sent) entry.size.take_inflight = false;
        }
        // A block of another creator is asked by its own `resize` (#1388). One without the method
        // refuses, which is not told: the pane pans the grid its stream says, as any it did not ask for.
        if (actions.resize) |size| {
            const method = if (entry.shell) protocol.methods.terminalResize else protocol.methods.blockMethod;
            const request = if (entry.shell) &protocol.terminalResize else &protocol.blockResize;
            const sent = if (request(gpa, to, entry.id, size.cols, size.rows, size.cell_w, size.cell_h)) |payload|
                self.sendRequest(method, payload, .{ .resize = entry.serial })
            else |_|
                false;
            if (!sent) entry.size.asked = null;
        }
    }

    // ----------------------------------------------------------- terminal theme

    /// The restores owed while the link was down go first (#1158), then `syncTheme` for every block.
    fn syncAllThemes(self: *Core) void {
        self.sendOwedRestores(null);
        var it = self.entries.valueIterator();
        while (it.next()) |entry| self.syncTheme(entry.*);
    }

    /// Tell the server the colors of `entry`'s block, as far as this client may now (#1158):
    /// the phone's terminal palette while this client owns the block, and with no palette the
    /// theme Rex had before this client's own, whether or not this client owns the block (the
    /// server keeps it for this client). A watched pane owns nothing, so it is told no palette,
    /// and gets Rex's theme back like any block this client gave up. Called with `lock` held, by
    /// everything that can change the answer: the setting, the block's owner, what the server
    /// offers and what the block's stream said about the block.
    fn syncTheme(self: *Core, entry: *Entry) void {
        // Only Rex's own terminal takes colors (`set_theme`, #1220).
        if (!self.theme_offered or entry.minimized_preview or !entry.shell or entry.unavailable) return;
        if (!(self.ready and !self.resume_pending) or self.selected == null) return;
        // A restore owed for the block goes first, whatever is sent for it now (#1158).
        self.sendOwedRestores(entry.id);
        // The block follows its owner's colors: what this client asked for it is not what the
        // server shows now. The palette is asked for again when this client owns it once more.
        const owned = entry.size.owned;
        if (!owned) entry.theme.lost();
        const palette: ?u32 = if (self.terminal_palette == null) null else self.palette_generation;
        switch (entry.theme.action(owned, entry.pane.streamOpen(), palette, entry.pane.themeIsOurs())) {
            .none => {},
            .palette => {
                const local = self.terminal_palette.?;
                var changes: [local.ansi.len]protocol.PaletteChange = undefined;
                for (&changes, local.ansi, 0..) |*change, color, index| change.* = .{ @intCast(index), color };
                const args = protocol.themeArgs(self.gpa, local.foreground, local.background, local.cursor, &changes, local.scheme() == .light) catch return;
                if (!self.sendSetTheme(entry.session, entry.id, args, .{ .set_theme = entry.serial })) return;
                entry.theme.toldPalette(self.palette_generation);
                entry.pane.noteThemeSent(local);
            },
            // Owned or not: the server keeps it for this client, and shows it when the block is
            // this client's. It counts as sent back when the server says it ran the request.
            .restore => self.restoreTheme(entry),
        }
    }

    /// This client gives `entry`'s block up (`gone` false), or the pane goes (`gone` true)
    /// (#1158): Rex's theme goes back for it, palette or not, as for any block this client does
    /// not own. Now, or on the next link when nothing can be sent. A restore still on its way
    /// is asked for again by the entry itself while it lives; a pane that goes keeps it owed
    /// until its answer says it ran or the next link sends it.
    fn leaveTheme(self: *Core, entry: *Entry, gone: bool) void {
        // A block of another creator, or one that takes no calls, is never told a theme (#1220).
        if (!entry.shell or entry.unavailable) {
            entry.theme.linkLost();
            entry.pane.noteThemeRestored();
            return;
        }
        if (!entry.pane.themeIsOurs()) return;
        if (entry.theme.restore_request) |on_its_way| {
            if (!gone) return;
            const args = self.rexThemeArgs(entry) orelse return;
            self.oweRestore(entry.session, entry.id, args, on_its_way);
            return;
        }
        if (self.ready and self.theme_offered and !self.quit) return self.restoreTheme(entry);
        const args = self.rexThemeArgs(entry) orelse return;
        self.oweRestore(entry.session, entry.id, args, null);
    }

    /// The `args` of `com.superlogical.terminal.set_theme` that send Rex's theme back for
    /// `entry`'s block, as its pane recorded it, or `{}` where none was announced (#1158). Caller
    /// frees.
    fn rexThemeArgs(self: *Core, entry: *Entry) ?[]u8 {
        var changes: [256]protocol.PaletteChange = undefined;
        const record = entry.pane.rexTheme(&changes);
        const light = if (record.scheme) |scheme| scheme == .light else null;
        return protocol.themeArgs(self.gpa, record.foreground, record.background, record.cursor, changes[0..record.n], light) catch null;
    }

    /// Queue Rex's theme back for `entry`'s block (#1158), and wait for the answer to its request.
    fn restoreTheme(self: *Core, entry: *Entry) void {
        const args = self.rexThemeArgs(entry) orelse return;
        const id = self.next_id;
        if (self.sendSetTheme(entry.session, entry.id, args, .{ .set_theme = entry.serial })) entry.theme.restoreQueued(id);
    }

    /// Free the restores owed to the server: they cannot be sent to it any more (#1158).
    fn forgetOwedRestores(self: *Core) void {
        for (self.owed_restores.items) |owed| {
            self.gpa.free(owed.session);
            self.gpa.free(owed.block);
            self.gpa.free(owed.args);
        }
        self.owed_restores.clearRetainingCapacity();
    }

    /// Keep a restore of Rex's theme for a block whose pane went away while nothing could be
    /// sent (#1158). Takes `args`.
    fn oweRestore(self: *Core, session: []const u8, block: []const u8, args: []u8, request: ?u64) void {
        const gpa = self.gpa;
        const s = gpa.dupe(u8, session) catch return gpa.free(args);
        // One copy per block: a newer record replaces the one owed before.
        for (self.owed_restores.items) |*owed| if (std.mem.eql(u8, owed.block, block)) {
            gpa.free(owed.session);
            gpa.free(owed.args);
            owed.session = s;
            owed.args = args;
            owed.request = request;
            return;
        };
        const b = gpa.dupe(u8, block) catch {
            gpa.free(s);
            return gpa.free(args);
        };
        self.owed_restores.append(gpa, .{ .session = s, .block = b, .args = args, .request = request }) catch {
            gpa.free(s);
            gpa.free(b);
            gpa.free(args);
        };
    }

    /// The answer to restore request `request_id` settles the copy owed for it: the restore ran,
    /// or the block is gone (#1158).
    fn settleOwedRestore(self: *Core, request_id: u64) void {
        const gpa = self.gpa;
        var i: usize = 0;
        while (i < self.owed_restores.items.len) {
            if (self.owed_restores.items[i].request != request_id) {
                i += 1;
                continue;
            }
            const owed = self.owed_restores.orderedRemove(i);
            gpa.free(owed.session);
            gpa.free(owed.block);
            gpa.free(owed.args);
        }
    }

    /// Send the restores owed for `block`, or for every block where it is null (#1158). The link
    /// is up and the server offers the method.
    fn sendOwedRestores(self: *Core, block: ?[]const u8) void {
        const gpa = self.gpa;
        var i: usize = 0;
        while (i < self.owed_restores.items.len) {
            const owed = self.owed_restores.items[i];
            if (block) |id| if (!std.mem.eql(u8, owed.block, id)) {
                i += 1;
                continue;
            };
            if (self.knownNoShell(owed.block) or self.knownUnavailable(owed.block)) {
                _ = self.owed_restores.orderedRemove(i);
                gpa.free(owed.session);
                gpa.free(owed.block);
                gpa.free(owed.args);
                continue;
            }
            _ = self.sendSetTheme(owed.session, owed.block, owed.args, .silent);
            _ = self.owed_restores.orderedRemove(i);
            gpa.free(owed.session);
            gpa.free(owed.block);
        }
    }

    /// Queue `com.superlogical.terminal.set_theme` for `block` with `args`, which is freed here.
    /// Whether it was queued.
    fn sendSetTheme(self: *Core, session: []const u8, block: []const u8, args: []u8, pending: Pending) bool {
        defer self.gpa.free(args);
        const payload = protocol.terminalSetTheme(self.gpa, session, block, args) catch return false;
        return self.sendRequest(protocol.methods.terminalSetTheme, payload, pending);
    }

    // ------------------------------------------- data stream callbacks (its thread)

    /// Get a `data.connect` ticket for the entry's block, in the block's own session; waits
    /// for the answer.
    fn streamTicket(ctx: *anyopaque, buf: *[ds.max_ticket_len]u8) ds.Ticket {
        const entry: *Entry = @ptrCast(@alignCast(ctx));
        const self = entry.core;
        self.lock.lock();
        defer self.lock.unlock();
        if (self.quit or entry.removed or streamStopped(entry)) return .gone;
        // Tickets need the attached session: the selected one's attach may be on its way
        // (`resume_pending`); a watched block's session is attached as every session is.
        if (entry.watched) {
            if (!self.isAttached(entry.session)) return .retry;
        } else if (self.resume_pending or self.selected == null) return .retry;
        const payload = protocol.dataConnect(self.gpa, entry.session, entry.id) catch return .retry;
        const request = self.next_id;
        if (!self.sendRequest(protocol.methods.dataConnect, payload, .{ .ticket = entry.serial })) return .retry;
        // A replacement stream reuses the entry's serial, not this request id (#1234).
        defer _ = self.pending.remove(request);

        entry.ticket_state = .waiting;
        defer entry.ticket_state = .none;
        const deadline = ds.nowMs(self.io) + ticket_wait_ms;
        while (entry.ticket_state == .waiting) {
            if (self.quit or entry.removed or streamStopped(entry)) return .gone;
            const now = ds.nowMs(self.io);
            if (now >= deadline) return .retry;
            ds.timedWait(&self.lock, @intCast(@min(deadline - now, 500)));
        }
        if (entry.ticket_state != .ready) return .retry;
        // The ticket goes to the address that issued it, kept with it when the answer came
        // (`Issued`): a stream made for another address (the remote answered on another
        // port since) is pointed there before it dials, and without that address, or
        // memory for the change, the ticket is not handed out.
        const address = entry.issued.address orelse return .retry;
        const ticket = entry.issued.ticket().?;
        if (entry.stream) |stream| stream.redirect(address) catch return .retry;
        @memcpy(buf[0..ticket.len], ticket);
        return .{ .ok = buf[0..ticket.len] };
    }

    /// False while the control connection is stopped (`stopped`): a stream dialing an
    /// ssh locator again, say to RESUME, would start a new login.
    fn streamMayDial(ctx: *anyopaque) bool {
        const entry: *Entry = @ptrCast(@alignCast(ctx));
        const self = entry.core;
        self.lock.lock();
        defer self.lock.unlock();
        return self.stopped != self.epoch;
    }

    /// The stream of the entry's block said its first `resize` since its snapshot: from now on
    /// what Rex had for the block is known, and this client's own theme may be sent (#1158).
    fn streamOpened(ctx: *anyopaque) void {
        const entry: *Entry = @ptrCast(@alignCast(ctx));
        const self = entry.core;
        self.lock.lock();
        defer self.release();
        if (!entry.removed) self.syncTheme(entry);
    }

    fn streamTitle(ctx: *anyopaque, title: []const u8) void {
        const entry: *Entry = @ptrCast(@alignCast(ctx));
        const self = entry.core;
        self.lock.lock();
        defer self.release();
        // A snapshot replayed on the data stream may be older than a control event. The
        // title of a watched block is its lead's to keep.
        if (entry.removed or entry.watched or entry.has_control_title) return;
        self.updateEntryTitle(entry, title);
    }

    fn setEntryTitle(self: *Core, entry: *Entry, title: []const u8) void {
        entry.has_control_title = true;
        entry.title_revision +%= 1;
        self.updateEntryTitle(entry, title);
    }

    fn updateEntryTitle(self: *Core, entry: *Entry, title: []const u8) void {
        if (self.setTitle(&entry.title, title)) self.syncBlockInfo(entry);
    }

    fn setTitle(self: *Core, slot: *?[]u8, title: []const u8) bool {
        if (slot.*) |old| if (std.mem.eql(u8, old, title)) return false;
        const copy = self.gpa.dupe(u8, title) catch return false;
        if (slot.*) |old| self.gpa.free(old);
        slot.* = copy;
        self.dirty = true;
        return true;
    }

    /// Last call of a stream thread. Nothing of the core is touched after the unlock:
    /// `destroy` frees the core once `live_streams` is zero.
    fn streamExited(ctx: *anyopaque) void {
        const entry: *Entry = @ptrCast(@alignCast(ctx));
        const self = entry.core;
        self.lock.lock();
        if (entry.stream) |s| s.destroy();
        entry.stream = null;
        self.live_streams -= 1;
        if (entry.removed) {
            self.destroyEntry(entry);
        } else if (entry.restream) {
            // The block came back while this stream went away: a stream of its own starts now
            // (`followBlock`, #1220).
            entry.restream = false;
            if (!self.quit and !entry.unavailable) self.startStream(entry, null);
        }
        self.lock.signal();
        self.lock.unlock();
    }

    /// The entry's stream was told to stop: its block is unavailable, or came back and gets a
    /// stream afresh (#1220). Neither the ticket wait nor a reply may outlive that stream.
    /// Called with `lock` held; a new stream starts only after the old one's thread exits.
    fn streamStopped(entry: *const Entry) bool {
        const stream = entry.stream orelse return false;
        return stream.stopping.load(.acquire);
    }
};
