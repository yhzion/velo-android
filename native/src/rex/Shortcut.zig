//! A home-screen shortcut to a session or a tab of a saved remote (#545, epic #538): Rex for Mac's
//! Quick Terminal on Android; or one that opens a new tab on a saved remote (#671), in one of its
//! sessions or where New Tab would. The address its intent carries (`address`, `parse`), and what
//! opening it does at each state of its remote (`open`).
//!
//! The address names its target by ids alone: the saved remote's row id, the session's and, for a
//! tab, the tab's. It holds no server address and no secret, so an intent that another app sends
//! can only show a session or a tab of a remote saved on the phone, or open a tab on one, as the
//! sidebar does; it never makes the app connect anywhere new. A rename changes no id, so a pinned
//! shortcut still finds its remote and its session.
//!   velo-shortcut://open/<remote>/<session>[/<tab>]
//!   velo-shortcut://new/<remote>[/<session>]
//! Each id is its kind's prefix (`remote:`, `session:`, `window:`) and then 1 to `id_max`
//! characters of [A-Za-z0-9._~:-], which a URI path carries as they are.
//!
//! Pure: the app builds the input from the saved remotes and the remote's state, and asks again
//! whenever one of them changes; nothing is kept between calls. What a new tab's opening asked for
//! (`asked`) the app keeps from the answer that asked for it, and hands back.
//!
//! Input of `open`:
//!   {"target":{"remote":"remote:…","session":"session:…"|null,"tab":"window:…"|null,"new_tab":false},
//!    "saved":["remote:…"],
//!    "connected":true,"failure_dial":3|null,"since_dial":4,"waited_ms":1200,
//!    "sessions":[{"session":"session:…","tabs":["window:…"]|null}],
//!    "session":"session:…"|null,"tab":"window:…"|null,"screen":true,
//!    "asked":{"session":"session:…"|null,"before":["…"]}|null}
//! `saved` lists the remotes saved on the phone. `connected`, `sessions` and the shown `session` and
//! `tab` are the target remote's; a session's `tabs` are null until its screen has come. `screen`
//! is whether the shown session's own screen draws a tab (the workspace's tabs): a session's
//! `tabs` may be its follow's while its own screen is lost (absent: true).
//! `failure_dial` is the dial of the failure the connection keeps (null: none), and `since_dial` the
//! first dial of this attempt (0 takes any): a failure of an earlier dial that the app learns of late
//! is no answer to a Try Again. `waited_ms` is how long this attempt has waited; at `late_ms` it is
//! late. `asked` is the `asked` of this attempt's `newTab` or `newSession` answer (absent: none yet).
//! Output:
//!   {"step":"<Step>","choices":[{"session":"session:…","tab":"window:…"|null}],
//!    "session":"session:…"|null,"asked":{"session":"session:…"|null,"before":["…"]}|null}
//! `choices` lists the other targets on the same remote a gone target offers, in the server's
//! order; it is empty for every other step. `session` is the session `selectSession`, `selectTab`
//! and `newTab` name. `asked` is what a `newTab` or `newSession` asks for, which the app keeps for
//! the rest of the attempt: the session a `newWindow` names and its tabs then, or no session and
//! the remote's sessions then. The new tab is the one shown that is not among them.

const std = @import("std");
const Allocator = std.mem.Allocator;

/// The scheme and host of a session's or a tab's address, before its ids.
pub const prefix = "velo-shortcut://open/";
/// The scheme and host of a new tab's address (#671), before its ids.
pub const new_tab_prefix = "velo-shortcut://new/";
/// The most characters an id may have after its kind's prefix.
pub const id_max = 100;
/// How long an opening waits for its remote and its target before it offers to try again.
pub const late_ms: u32 = 20_000;

/// What a shortcut opens: a session of a saved remote, or one tab of that session; or, with
/// `new_tab`, a new tab on the saved remote (#671).
pub const Target = struct {
    remote: []const u8,
    /// Null only for a new tab's shortcut that names no session: it opens where New Tab would.
    session: ?[]const u8 = null,
    /// Null for the session itself: whichever tab it shows. A new tab's shortcut names none.
    tab: ?[]const u8 = null,
    /// A shortcut that opens a new tab in `session`, or without one in the session the remote
    /// shows (a new session where it shows none), as the workspace's New Tab does.
    new_tab: bool = false,
};

/// The kind of an id: the prefix it must start with.
pub const Kind = enum {
    remote,
    session,
    tab,

    fn prefix(kind: Kind) []const u8 {
        return switch (kind) {
            .remote => "remote:",
            .session => "session:",
            .tab => "window:",
        };
    }
};

/// Whether `text` is an id of `kind` an address may carry.
pub fn validId(kind: Kind, text: []const u8) bool {
    const head = kind.prefix();
    if (!std.mem.startsWith(u8, text, head)) return false;
    const rest = text[head.len..];
    if (rest.len == 0 or rest.len > id_max) return false;
    for (rest) |ch| switch (ch) {
        'A'...'Z', 'a'...'z', '0'...'9', '.', '_', '~', ':', '-' => {},
        else => return false,
    };
    return true;
}

/// The address of `target`, which the caller frees with `gpa`. `error.InvalidTarget` when one of
/// its ids is not one an address may carry (`validId`), a session's or a tab's target names no
/// session, or a new tab's names a tab.
pub fn address(gpa: Allocator, target: Target) ![]u8 {
    if (!validId(.remote, target.remote)) return error.InvalidTarget;
    if (target.session) |s| if (!validId(.session, s)) return error.InvalidTarget;
    if (target.new_tab) {
        if (target.tab != null) return error.InvalidTarget;
        const s = target.session orelse return std.mem.concat(gpa, u8, &.{ new_tab_prefix, target.remote });
        return std.mem.concat(gpa, u8, &.{ new_tab_prefix, target.remote, "/", s });
    }
    const session = target.session orelse return error.InvalidTarget;
    if (target.tab) |t| {
        if (!validId(.tab, t)) return error.InvalidTarget;
        return std.mem.concat(gpa, u8, &.{ prefix, target.remote, "/", session, "/", t });
    }
    return std.mem.concat(gpa, u8, &.{ prefix, target.remote, "/", session });
}

/// The target `text` names, its ids slices of `text`; null for anything that is not an address
/// `address` makes: another scheme or host, a query or a fragment, a missing or extra part, or an
/// id of the wrong kind.
pub fn parse(text: []const u8) ?Target {
    if (std.mem.startsWith(u8, text, new_tab_prefix)) return parseNewTab(text[new_tab_prefix.len..]);
    if (!std.mem.startsWith(u8, text, prefix)) return null;
    var parts = std.mem.splitScalar(u8, text[prefix.len..], '/');
    const remote = parts.next() orelse return null;
    const session = parts.next() orelse return null;
    const tab = parts.next();
    if (parts.next() != null) return null;
    if (!validId(.remote, remote) or !validId(.session, session)) return null;
    if (tab) |t| if (!validId(.tab, t)) return null;
    return .{ .remote = remote, .session = session, .tab = tab };
}

/// A new tab's target from the ids after `new_tab_prefix`: the remote's, and maybe a session's.
fn parseNewTab(ids: []const u8) ?Target {
    var parts = std.mem.splitScalar(u8, ids, '/');
    const remote = parts.next() orelse return null;
    const session = parts.next();
    if (parts.next() != null) return null;
    if (!validId(.remote, remote)) return null;
    if (session) |s| if (!validId(.session, s)) return null;
    return .{ .remote = remote, .session = session, .new_tab = true };
}

/// What opening a shortcut does next. Its name is what crosses JNI.
pub const Step = enum {
    /// Nothing to send: ask again when the remote's state changes.
    wait,
    /// Show the target session (`selectSession`).
    selectSession,
    /// Show the target tab, naming its session too (`selectWindow`), which shows that session first.
    selectTab,
    /// Open a new tab in the answer's `session` (`newWindow` naming it), which shows that session
    /// first and then the tab (#671).
    newTab,
    /// Open a new session, which comes with its first tab (`newSession`): a new tab's shortcut that
    /// names no session, on a remote that shows none, as the workspace's New Tab does (#671).
    newSession,
    /// The target is shown: the opening is over.
    ready,
    /// The remote is not connected, and it reported why or the opening is late: offer to try again.
    offline,
    /// The remote is connected but the target did not show in time: offer to try again.
    stalled,
    /// The remote is not saved on the phone (removed, or never): there is nothing to open.
    remoteGone,
    /// The remote has no such session: offer its sessions.
    sessionGone,
    /// The session has no such tab: offer its tabs, or the session itself when it has none.
    tabGone,
};

/// Another target on the same remote that a gone target offers.
pub const Choice = struct {
    session: []const u8,
    tab: ?[]const u8 = null,
};

const SessionIn = struct {
    session: []const u8,
    /// Null while the session's tabs are not known.
    tabs: ?[]const []const u8 = null,
};

/// What a new tab's opening asked for (#671): the session a `newWindow` named and its tabs then,
/// or for a `newSession` no session and the remote's sessions then.
const Asked = struct {
    session: ?[]const u8 = null,
    before: []const []const u8 = &.{},
};

const Input = struct {
    target: Target,
    saved: []const []const u8 = &.{},
    connected: bool = false,
    failure_dial: ?u64 = null,
    since_dial: u64 = 0,
    waited_ms: u64 = 0,
    sessions: []const SessionIn = &.{},
    session: ?[]const u8 = null,
    tab: ?[]const u8 = null,
    screen: bool = true,
    asked: ?Asked = null,
};

/// A step, the session it names, and what a new tab's step asks for.
const Decision = struct {
    step: Step,
    session: ?[]const u8 = null,
    asked: ?Asked = null,
};

/// The step and the choices of `input` (see the file's comment), as JSON the caller frees with
/// `gpa`. A parse error for input that is not of that shape (JNI gives Kotlin null for it), and
/// `error.InvalidTarget` for a session's or a tab's target with no session.
pub fn open(gpa: Allocator, input: []const u8) ![]u8 {
    const parsed = try std.json.parseFromSlice(Input, gpa, input, .{ .ignore_unknown_fields = true });
    defer parsed.deinit();
    const in = parsed.value;

    // The choices and what a new session's step asks for live until the answer is written.
    var arena = std.heap.ArenaAllocator.init(gpa);
    defer arena.deinit();
    var choices: std.ArrayList(Choice) = .empty;
    const out = try decide(arena.allocator(), in, &choices);
    return std.json.Stringify.valueAlloc(gpa, .{
        .step = @tagName(out.step),
        .choices = choices.items,
        .session = out.session,
        .asked = out.asked,
    }, .{});
}

fn decide(gpa: Allocator, in: Input, choices: *std.ArrayList(Choice)) !Decision {
    const target = in.target;
    // Only a saved remote is opened: an address names no server, so nothing else could be.
    if (!contains(in.saved, target.remote)) return .{ .step = .remoteGone };
    const late = in.waited_ms >= late_ms;
    if (!in.connected) return .{ .step = if (failedSince(in) or late) .offline else .wait };
    if (target.new_tab) return decideNewTab(gpa, in, late, choices);
    const id = target.session orelse return error.InvalidTarget;
    return .{ .step = try decideShown(gpa, in, id, late, choices), .session = id };
}

/// A session's or a tab's opening on its connected remote: `id` is the target session.
fn decideShown(gpa: Allocator, in: Input, id: []const u8, late: bool, choices: *std.ArrayList(Choice)) !Step {
    const target = in.target;
    const session = findSession(in.sessions, id) orelse {
        try offerSessions(gpa, in, choices);
        return .sessionGone;
    };
    const shown = eqlOpt(in.session, id);

    // The session's screen has not come: selecting the session asks for it, at each attempt, also
    // after its tab list failed to come. Selecting the shown one asks again only when its screen is
    // not on its way (#558): the core asks for it when it shows a session. Until it comes the session
    // may still turn out to be gone, and a tab shortcut's tab too: the session is selected first, and
    // its tab only once its tabs are known, so a closed tab is offered the others without a
    // `selectWindow` the server refuses.
    const tabs = session.tabs orelse return if (late) .stalled else .selectSession;
    // Shown with tabs known (its follow's) but drawing none, the session's own screen is lost: it
    // is selected again, as a pane notification's opening does (PaneOpen.zig), which asks the core
    // for it. A session with no tabs draws none either, and opens.
    const screenless = shown and !in.screen and tabs.len > 0;
    const want = target.tab orelse return if (shown and !screenless) .ready else if (late) .stalled else .selectSession;
    if (!contains(tabs, want)) {
        for (tabs) |t| try choices.append(gpa, .{ .session = session.session, .tab = t });
        if (tabs.len == 0) try choices.append(gpa, .{ .session = session.session });
        return .tabGone;
    }
    if (screenless) return if (late) .stalled else .selectSession;
    if (shown and eqlOpt(in.tab, want)) return .ready;
    return if (late) .stalled else .selectTab;
}

/// A new tab's opening on its connected remote (#671). It opens in the shortcut's session, else in
/// the one the remote shows, else, on a remote that lists no session at all, in a new session, as
/// the workspace's New Tab does. A remote that lists sessions but shows none (a parked one) is
/// waited for: the gate's activation shows one of them, and the new tab opens there. That session's
/// tabs are known first, selecting it as a session's shortcut does, so that the new tab can be told
/// from them; then one `newWindow` names it. Once asked, the opening waits for a tab that was not
/// there to show: an attempt asks once, and only a Try Again or a choice asks again.
fn decideNewTab(gpa: Allocator, in: Input, late: bool, choices: *std.ArrayList(Choice)) !Decision {
    if (in.asked) |asked| return awaitNewTab(gpa, in, asked, late, choices);
    const id = in.target.session orelse in.session orelse {
        if (late) return .{ .step = .stalled };
        if (in.sessions.len > 0) return .{ .step = .wait };
        // No session at all: the new session's, with its first tab, is the new tab.
        return .{ .step = .newSession, .asked = .{} };
    };
    const session = findSession(in.sessions, id) orelse {
        // The session the shortcut names is closed: its remote's others are offered, as a session's
        // shortcut offers them, and a choice opens its new tab there.
        if (in.target.session != null) {
            try offerSessions(gpa, in, choices);
            return .{ .step = .sessionGone };
        }
        // The shown one, not in the list yet: the list is on its way.
        return .{ .step = if (late) .stalled else .wait };
    };
    const tabs = session.tabs orelse return .{ .step = if (late) .stalled else .selectSession, .session = id };
    if (late) return .{ .step = .stalled };
    return .{ .step = .newTab, .session = id, .asked = .{ .session = id, .before = tabs } };
}

/// A new tab's opening once it asked: ready when the remote shows a tab it did not have then, in the
/// session it named (a new session's: in a session it did not have then).
fn awaitNewTab(gpa: Allocator, in: Input, asked: Asked, late: bool, choices: *std.ArrayList(Choice)) !Decision {
    if (asked.session) |id| {
        if (findSession(in.sessions, id) == null) {
            try offerSessions(gpa, in, choices);
            return .{ .step = .sessionGone };
        }
        if (eqlOpt(in.session, id)) if (in.tab) |tab| if (!contains(asked.before, tab)) return .{ .step = .ready };
    } else if (in.session) |shown| {
        if (in.tab != null and !contains(asked.before, shown)) return .{ .step = .ready };
    }
    return .{ .step = if (late) .stalled else .wait };
}

fn findSession(sessions: []const SessionIn, id: []const u8) ?SessionIn {
    for (sessions) |s| if (std.mem.eql(u8, s.session, id)) return s;
    return null;
}

/// The remote's sessions, as the choices of a gone session.
fn offerSessions(gpa: Allocator, in: Input, choices: *std.ArrayList(Choice)) !void {
    for (in.sessions) |s| try choices.append(gpa, .{ .session = s.session });
}

/// Whether the remote reported why it is down for this attempt: a failure of the attempt's own dial
/// or a later one. One of an earlier dial that came late is no answer to it.
fn failedSince(in: Input) bool {
    const dial = in.failure_dial orelse return false;
    return dial >= in.since_dial;
}

fn contains(list: []const []const u8, item: []const u8) bool {
    for (list) |x| if (std.mem.eql(u8, x, item)) return true;
    return false;
}

fn eqlOpt(have: ?[]const u8, want: []const u8) bool {
    const h = have orelse return false;
    return std.mem.eql(u8, h, want);
}

// ---- tests ----

const testing = std.testing;

const t_remote = "remote:6f1c0a2e-1d4b-4c55-9a7e-2b8f3d1e9c00";
const session_a = "session:00000000-0000-7000-9000-000000000002";
const session_b = "session:00000000-0000-7000-a000-000000000003";
const tab_a1 = "window:00000000-0000-7000-8000-0000000000a1";
const tab_a2 = "window:00000000-0000-7000-8000-0000000000a2";

test "an address names the remote, the session and the tab" {
    const text = try address(testing.allocator, .{ .remote = t_remote, .session = session_a, .tab = tab_a1 });
    defer testing.allocator.free(text);
    try testing.expectEqualStrings(prefix ++ t_remote ++ "/" ++ session_a ++ "/" ++ tab_a1, text);
    const back = parse(text).?;
    try testing.expectEqualStrings(t_remote, back.remote);
    try testing.expectEqualStrings(session_a, back.session.?);
    try testing.expectEqualStrings(tab_a1, back.tab.?);
}

test "a session's address has no tab" {
    const text = try address(testing.allocator, .{ .remote = t_remote, .session = session_b });
    defer testing.allocator.free(text);
    try testing.expectEqualStrings(prefix ++ t_remote ++ "/" ++ session_b, text);
    const back = parse(text).?;
    try testing.expectEqualStrings(session_b, back.session.?);
    try testing.expect(back.tab == null);
}

test "an id an address cannot carry makes no address" {
    const bad = [_]Target{
        // A server address in place of the remote's id.
        .{ .remote = "https://rex.example.ts.net", .session = session_a },
        .{ .remote = "remote:", .session = session_a },
        .{ .remote = t_remote, .session = "window:x" },
        .{ .remote = t_remote, .session = session_a, .tab = "session:x" },
        .{ .remote = t_remote, .session = "session:a/b" },
        .{ .remote = t_remote, .session = "session:a?x=1" },
        .{ .remote = t_remote, .session = "session:a%2Fb" },
        .{ .remote = t_remote, .session = "session:a b" },
    };
    for (bad) |t| try testing.expectError(error.InvalidTarget, address(testing.allocator, t));
}

test "an id may be as long as id_max and no longer" {
    const tail: [id_max]u8 = @splat('a');
    const longest = "session:" ++ tail;
    const text = try address(testing.allocator, .{ .remote = t_remote, .session = longest });
    testing.allocator.free(text);
    try testing.expectError(error.InvalidTarget, address(testing.allocator, .{ .remote = t_remote, .session = longest ++ "a" }));
}

test "parse takes only the addresses address makes" {
    const ok = prefix ++ t_remote ++ "/" ++ session_a;
    try testing.expect(parse(ok) != null);
    const bad = [_][]const u8{
        "",
        "velo-shortcut://open/",
        "velo-shortcut://open/" ++ t_remote,
        "velo-shortcut://open/" ++ t_remote ++ "/",
        ok ++ "/",
        ok ++ "/" ++ tab_a1 ++ "/" ++ tab_a2,
        ok ++ "?url=https://evil.example",
        ok ++ "#x",
        "velo-shortcut://other/" ++ t_remote ++ "/" ++ session_a,
        "VELO-SHORTCUT://open/" ++ t_remote ++ "/" ++ session_a,
        "velo-pane://open/" ++ t_remote ++ "/" ++ session_a,
        // A server address where the remote's id goes.
        "velo-shortcut://open/https:/rex.example.ts.net/" ++ session_a,
        "velo-shortcut://open/" ++ session_a ++ "/" ++ t_remote,
        "velo-shortcut://open/" ++ t_remote ++ "/" ++ tab_a1,
    };
    for (bad) |text| try testing.expect(parse(text) == null);
}

const Out = struct {
    step: []const u8,
    choices: []const Choice,
    session: ?[]const u8 = null,
    asked: ?Asked = null,
};

fn openOf(input: []const u8) !std.json.Parsed(Out) {
    const text = try open(testing.allocator, input);
    defer testing.allocator.free(text);
    return std.json.parseFromSlice(Out, testing.allocator, text, .{ .allocate = .alloc_always });
}

fn expectStep(want: Step, input: []const u8) !void {
    const out = try openOf(input);
    defer out.deinit();
    try testing.expectEqualStrings(@tagName(want), out.value.step);
}

/// The input of a shortcut to `tab_a2` of `session_a`, its remote saved, with `extra` for the state.
fn tabInput(comptime extra: []const u8) []const u8 {
    return "{\"target\":{\"remote\":\"" ++ t_remote ++ "\",\"session\":\"" ++ session_a ++ "\",\"tab\":\"" ++ tab_a2 ++ "\"}," ++
        "\"saved\":[\"remote:other\",\"" ++ t_remote ++ "\"]," ++
        "\"sessions\":[{\"session\":\"" ++ session_a ++ "\",\"tabs\":[\"" ++ tab_a1 ++ "\",\"" ++ tab_a2 ++ "\"]}," ++
        "{\"session\":\"" ++ session_b ++ "\",\"tabs\":[]}]," ++ extra ++ "}";
}

test "a remote that is not saved is gone, whatever its state" {
    try expectStep(.remoteGone,
        \\{"target":{"remote":"remote:gone","session":"session:a"},"saved":["remote:kept"],
        \\ "connected":true,"sessions":[{"session":"session:a","tabs":[]}],"session":"session:a"}
    );
    try expectStep(.remoteGone,
        \\{"target":{"remote":"remote:gone","session":"session:a"},"saved":[]}
    );
}

test "a remote on its way waits, then offers to try again" {
    try expectStep(.wait, tabInput("\"connected\":false"));
    try expectStep(.offline, tabInput("\"connected\":false,\"waited_ms\":20000"));
    // A failure it reported offers it at once; the core may still connect, and the opening goes on.
    try expectStep(.offline, tabInput("\"connected\":false,\"failure_dial\":1"));
}

test "a connected remote shows the tab, naming its session" {
    try expectStep(.selectTab, tabInput("\"connected\":true,\"session\":\"" ++ session_b ++ "\""));
    try expectStep(.selectTab, tabInput("\"connected\":true,\"session\":\"" ++ session_a ++ "\",\"tab\":\"" ++ tab_a1 ++ "\""));
    try expectStep(.ready, tabInput("\"connected\":true,\"session\":\"" ++ session_a ++ "\",\"tab\":\"" ++ tab_a2 ++ "\""));
    // The same tab id in another session is not the target.
    try expectStep(.selectTab, tabInput("\"connected\":true,\"session\":\"" ++ session_b ++ "\",\"tab\":\"" ++ tab_a2 ++ "\""));
}

test "a tab that does not show in time stalls" {
    try expectStep(.stalled, tabInput("\"connected\":true,\"waited_ms\":20000,\"session\":\"" ++ session_b ++ "\""));
    // Shown in the end, it is ready, late or not.
    try expectStep(.ready, tabInput("\"connected\":true,\"waited_ms\":20000,\"session\":\"" ++ session_a ++ "\",\"tab\":\"" ++ tab_a2 ++ "\""));
}

test "a shown session whose tabs are not known is selected again, which asks for its screen" {
    // Shown, its screen on its way or failed: selecting it again asks the core for its screen, which
    // asks the server only when none is on its way (#558). Each attempt sends it once.
    const input =
        \\{"target":{"remote":"remote:r","session":"session:a","tab":"window:a1"},"saved":["remote:r"],
        \\ "connected":true,"sessions":[{"session":"session:a","tabs":null}],"session":"session:a"
    ;
    try expectStep(.selectSession, input ++ "}");
    try expectStep(.stalled, input ++ ",\"waited_ms\":20000}");
}

test "a gone tab offers the other tabs of its session" {
    const out = try openOf(
        \\{"target":{"remote":"remote:r","session":"session:a","tab":"window:gone"},"saved":["remote:r"],
        \\ "connected":true,"sessions":[{"session":"session:b","tabs":["window:b1"]},
        \\   {"session":"session:a","tabs":["window:a2","window:a1"]}],"session":"session:b","tab":"window:b1"}
    );
    defer out.deinit();
    try testing.expectEqualStrings("tabGone", out.value.step);
    const c = out.value.choices;
    try testing.expectEqual(@as(usize, 2), c.len);
    try testing.expectEqualStrings("session:a", c[0].session);
    try testing.expectEqualStrings("window:a2", c[0].tab.?);
    try testing.expectEqualStrings("window:a1", c[1].tab.?);
}

test "a gone tab of a session with no tabs offers the session" {
    const out = try openOf(
        \\{"target":{"remote":"remote:r","session":"session:a","tab":"window:gone"},"saved":["remote:r"],
        \\ "connected":true,"sessions":[{"session":"session:a","tabs":[]}]}
    );
    defer out.deinit();
    try testing.expectEqualStrings("tabGone", out.value.step);
    try testing.expectEqual(@as(usize, 1), out.value.choices.len);
    try testing.expectEqualStrings("session:a", out.value.choices[0].session);
    try testing.expect(out.value.choices[0].tab == null);
}

test "a gone session offers the remote's sessions, a tab shortcut's too" {
    for ([_][]const u8{ "", ",\"tab\":\"window:a1\"" }) |tab| {
        const head = "{\"target\":{\"remote\":\"remote:r\",\"session\":\"session:gone\"";
        const rest =
            \\},"saved":["remote:r"],"connected":true,
            \\ "sessions":[{"session":"session:b","tabs":["window:b1"]},{"session":"session:a","tabs":null}],"session":"session:b"}
        ;
        const input = try std.mem.concat(testing.allocator, u8, &.{ head, tab, rest });
        defer testing.allocator.free(input);
        const out = try openOf(input);
        defer out.deinit();
        try testing.expectEqualStrings("sessionGone", out.value.step);
        const c = out.value.choices;
        try testing.expectEqual(@as(usize, 2), c.len);
        try testing.expectEqualStrings("session:b", c[0].session);
        try testing.expect(c[0].tab == null);
        try testing.expectEqualStrings("session:a", c[1].session);
    }
}

test "a gone session of a remote with none offers nothing" {
    const out = try openOf(
        \\{"target":{"remote":"remote:r","session":"session:gone"},"saved":["remote:r"],"connected":true,"sessions":[]}
    );
    defer out.deinit();
    try testing.expectEqualStrings("sessionGone", out.value.step);
    try testing.expectEqual(@as(usize, 0), out.value.choices.len);
}

test "a session shortcut shows its session, whichever tab it shows" {
    const head =
        \\{"target":{"remote":"remote:r","session":"session:a"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":["window:a1"]},{"session":"session:b","tabs":["window:b1"]}]
    ;
    try expectStep(.selectSession, head ++ ",\"session\":\"session:b\",\"tab\":\"window:b1\"}");
    try expectStep(.selectSession, head ++ "}");
    // Shown with its screen, whichever tab that shows.
    try expectStep(.ready, head ++ ",\"session\":\"session:a\"}");
    try expectStep(.stalled, head ++ ",\"session\":\"session:b\",\"waited_ms\":20000}");
}

test "the choices of a step that is not gone are empty" {
    const out = try openOf(tabInput("\"connected\":true,\"session\":\"" ++ session_b ++ "\""));
    defer out.deinit();
    try testing.expectEqual(@as(usize, 0), out.value.choices.len);
}

test "input of another shape is an error" {
    try testing.expectError(error.SyntaxError, open(testing.allocator, "not json"));
    try testing.expectError(error.MissingField, open(testing.allocator, "{\"saved\":[]}"));
}

test "a session shortcut waits for its session's screen before it is ready" {
    // The session shows, but its screen (its tabs) has not come: not ready yet (#555 review 1). It is
    // selected again, which asks for its screen if it failed to come (#558).
    const head =
        \\{"target":{"remote":"remote:r","session":"session:b"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":["window:a1"]},{"session":"session:b","tabs":null}],"session":"session:b"
    ;
    try expectStep(.selectSession, head ++ "}");
    try expectStep(.stalled, head ++ ",\"waited_ms\":20000}");
}

test "a session shortcut whose session went before its screen came offers the others" {
    const out = try openOf(
        \\{"target":{"remote":"remote:r","session":"session:b"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":["window:a1"]}],"session":"session:a"}
    );
    defer out.deinit();
    try testing.expectEqualStrings("sessionGone", out.value.step);
    try testing.expectEqual(@as(usize, 1), out.value.choices.len);
    try testing.expectEqualStrings("session:a", out.value.choices[0].session);
}

test "a session whose screen came with no tabs opens" {
    try expectStep(.ready,
        \\{"target":{"remote":"remote:r","session":"session:b"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:b","tabs":[]}],"session":"session:b"}
    );
}

test "a session not shown whose tabs are not known is selected, which brings its screen" {
    // Its tab list failed to come (#555 review 2): selecting it asks for its screen again, at each attempt.
    const tab =
        \\{"target":{"remote":"remote:r","session":"session:b","tab":"window:b1"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":["window:a1"]},{"session":"session:b","tabs":null}],"session":"session:a"
    ;
    // A tab shortcut's session too: the session, not yet its tab (#555 recheck).
    try expectStep(.selectSession, tab ++ "}");
    try expectStep(.stalled, tab ++ ",\"waited_ms\":20000}");
    const session =
        \\{"target":{"remote":"remote:r","session":"session:b"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":["window:a1"]},{"session":"session:b","tabs":null}],"session":"session:a"
    ;
    try expectStep(.selectSession, session ++ "}");
}

test "a tab shortcut selects its session before its tab, so a closed tab sends no selectWindow" {
    // A cold start (#555 recheck): the session is not shown and its tabs are not known yet. A
    // `selectWindow` now would name a tab that may be closed, which the server refuses with an
    // error the app would show beside the notice: the session is selected, and nothing else.
    const head =
        \\{"target":{"remote":"remote:r","session":"session:b","tab":"window:gone"},"saved":["remote:r"],"connected":true,
        \\ "session":"session:a","tab":"window:a1","sessions":[{"session":"session:a","tabs":["window:a1"]},
    ;
    try expectStep(.selectSession, head ++ "{\"session\":\"session:b\",\"tabs\":null}]}");
    // Shown, its screen on its way or failed: the session again (#558), still with no selectWindow.
    const shown =
        \\{"target":{"remote":"remote:r","session":"session:b","tab":"window:gone"},"saved":["remote:r"],"connected":true,
        \\ "session":"session:b","sessions":[{"session":"session:a","tabs":["window:a1"]},
    ;
    try expectStep(.selectSession, shown ++ "{\"session\":\"session:b\",\"tabs\":null}]}");
    // Its tabs came without the target's: the others are offered, and no tab was asked for.
    const out = try openOf(shown ++ "{\"session\":\"session:b\",\"tabs\":[\"window:b1\"]}]}");
    defer out.deinit();
    try testing.expectEqualStrings("tabGone", out.value.step);
    try testing.expectEqual(@as(usize, 1), out.value.choices.len);
    try testing.expectEqualStrings("window:b1", out.value.choices[0].tab.?);
    // A tab that is there is selected once its tabs are known, shown or not.
    try expectStep(.selectTab, shown ++ "{\"session\":\"session:b\",\"tabs\":[\"window:b1\",\"window:gone\"]}]}");
    try expectStep(.selectTab, head ++ "{\"session\":\"session:b\",\"tabs\":[\"window:gone\"]}]}");
}

test "only a failure of the attempt's own dial or a later one counts" {
    // The attempt started with dial 4: a failure of dial 3, which came late, is not its answer (#555 review 4).
    try expectStep(.wait, tabInput("\"connected\":false,\"failure_dial\":3,\"since_dial\":4"));
    // A refusal of dial 4 that came at once is.
    try expectStep(.offline, tabInput("\"connected\":false,\"failure_dial\":4,\"since_dial\":4"));
    try expectStep(.offline, tabInput("\"connected\":false,\"failure_dial\":5,\"since_dial\":4"));
    // The first attempt takes the failure the remote already kept.
    try expectStep(.offline, tabInput("\"connected\":false,\"failure_dial\":1"));
    try expectStep(.wait, tabInput("\"connected\":false,\"failure_dial\":null"));
}

test "an opening is late once it has waited late_ms" {
    try expectStep(.wait, tabInput("\"connected\":false,\"waited_ms\":19999"));
    try expectStep(.offline, tabInput("\"connected\":false,\"waited_ms\":20000"));
}

test "a shown session whose own screen has not come is selected again, though its tabs are known" {
    // Its follow read its tabs, but the core holds no screen of its own (its attach or view request
    // was lost): selecting it again asks the core for it, as a pane notification does (PaneOpen.zig).
    // Without this it would be ready, and the workspace would show it loading with no Try Again.
    const head =
        \\{"target":{"remote":"remote:r","session":"session:a"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":["window:a1"]}],"session":"session:a"
    ;
    try expectStep(.selectSession, head ++ ",\"screen\":false}");
    try expectStep(.stalled, head ++ ",\"screen\":false,\"waited_ms\":20000}");
    try expectStep(.ready, head ++ ",\"screen\":true}");
}

test "a tab shortcut to a shown session without its own screen selects the session, not the tab" {
    const head =
        \\{"target":{"remote":"remote:r","session":"session:a","tab":"window:a2"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":["window:a1","window:a2"]}],"session":"session:a","screen":false
    ;
    try expectStep(.selectSession, head ++ "}");
    try expectStep(.stalled, head ++ ",\"waited_ms\":20000}");
    // A tab its known tabs do not have is still gone, and the others are offered.
    const out = try openOf(
        \\{"target":{"remote":"remote:r","session":"session:a","tab":"window:gone"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":["window:a1"]}],"session":"session:a","screen":false}
    );
    defer out.deinit();
    try testing.expectEqualStrings("tabGone", out.value.step);
    // A session not shown is selected through its tab as before: the screen read is the shown one's.
    try expectStep(.selectTab,
        \\{"target":{"remote":"remote:r","session":"session:a","tab":"window:a2"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":["window:a1","window:a2"]}],"session":"session:b","screen":false}
    );
}

test "an input without screen reads as a screen that came" {
    try expectStep(.ready,
        \\{"target":{"remote":"remote:r","session":"session:a"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":["window:a1"]}],"session":"session:a"}
    );
}

test "a shown session with no tabs opens though it draws none" {
    // `screen` comes from the tabs the workspace draws, which a session with no tabs has none of:
    // with no tabs known either, nothing is missing.
    try expectStep(.ready,
        \\{"target":{"remote":"remote:r","session":"session:b"},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:b","tabs":[]}],"session":"session:b","screen":false}
    );
}

test "a new tab's address names the remote, and its session when it has one" {
    const bare = try address(testing.allocator, .{ .remote = t_remote, .new_tab = true });
    defer testing.allocator.free(bare);
    try testing.expectEqualStrings(new_tab_prefix ++ t_remote, bare);
    const back = parse(bare).?;
    try testing.expect(back.new_tab);
    try testing.expectEqualStrings(t_remote, back.remote);
    try testing.expect(back.session == null and back.tab == null);

    const named = try address(testing.allocator, .{ .remote = t_remote, .session = session_a, .new_tab = true });
    defer testing.allocator.free(named);
    try testing.expectEqualStrings(new_tab_prefix ++ t_remote ++ "/" ++ session_a, named);
    const again = parse(named).?;
    try testing.expect(again.new_tab);
    try testing.expectEqualStrings(session_a, again.session.?);
    try testing.expect(again.tab == null);
}

test "an old address still names a session or a tab, and no new tab" {
    const tab = parse(prefix ++ t_remote ++ "/" ++ session_a ++ "/" ++ tab_a1).?;
    try testing.expect(!tab.new_tab);
    try testing.expectEqualStrings(tab_a1, tab.tab.?);
    const session = parse(prefix ++ t_remote ++ "/" ++ session_a).?;
    try testing.expect(!session.new_tab);
    try testing.expectEqualStrings(session_a, session.session.?);
    // A session's or a tab's target with no session has no address.
    try testing.expectError(error.InvalidTarget, address(testing.allocator, .{ .remote = t_remote }));
    try testing.expectError(error.InvalidTarget, address(testing.allocator, .{ .remote = t_remote, .tab = tab_a1 }));
}

test "a new tab's address takes no tab and no id of the wrong kind" {
    const bad = [_]Target{
        .{ .remote = t_remote, .session = session_a, .tab = tab_a1, .new_tab = true },
        .{ .remote = t_remote, .tab = tab_a1, .new_tab = true },
        .{ .remote = "https://rex.example.ts.net", .new_tab = true },
        .{ .remote = t_remote, .session = tab_a1, .new_tab = true },
        .{ .remote = t_remote, .session = "session:a/b", .new_tab = true },
    };
    for (bad) |t| try testing.expectError(error.InvalidTarget, address(testing.allocator, t));

    const ok = new_tab_prefix ++ t_remote ++ "/" ++ session_a;
    try testing.expect(parse(ok) != null);
    const refused = [_][]const u8{
        "velo-shortcut://new/",
        "velo-shortcut://new",
        "velo-shortcut://new" ++ t_remote,
        new_tab_prefix ++ t_remote ++ "/",
        ok ++ "/",
        // A tab, or another part after the session.
        ok ++ "/" ++ tab_a1,
        new_tab_prefix ++ t_remote ++ "/" ++ tab_a1,
        new_tab_prefix ++ session_a,
        new_tab_prefix ++ session_a ++ "/" ++ t_remote,
        ok ++ "?url=https://evil.example",
        new_tab_prefix ++ t_remote ++ "#x",
        "VELO-SHORTCUT://new/" ++ t_remote,
        "velo-shortcut://New/" ++ t_remote,
        "velo-shortcut://new/https:/rex.example.ts.net",
    };
    for (refused) |text| try testing.expect(parse(text) == null);
}

/// The input of a new tab's shortcut to `session` (empty: none) on `t_remote`, saved, whose
/// sessions are `session_a` (tabs a1, a2) and `session_b` (no tabs), with `extra` for the state.
fn newTabInput(comptime session: []const u8, comptime extra: []const u8) []const u8 {
    const named = if (session.len == 0) "" else ",\"session\":\"" ++ session ++ "\"";
    return "{\"target\":{\"remote\":\"" ++ t_remote ++ "\"" ++ named ++ ",\"new_tab\":true}," ++
        "\"saved\":[\"" ++ t_remote ++ "\"]," ++
        "\"sessions\":[{\"session\":\"" ++ session_a ++ "\",\"tabs\":[\"" ++ tab_a1 ++ "\",\"" ++ tab_a2 ++ "\"]}," ++
        "{\"session\":\"" ++ session_b ++ "\",\"tabs\":[]}]," ++ extra ++ "}";
}

test "a new tab in its session asks one newWindow naming that session, with its tabs then" {
    // The remote shows another session: the new tab's names the shortcut's, not the shown one.
    const out = try openOf(newTabInput(session_a, "\"connected\":true,\"session\":\"" ++ session_b ++ "\""));
    defer out.deinit();
    try testing.expectEqualStrings("newTab", out.value.step);
    try testing.expectEqualStrings(session_a, out.value.session.?);
    const asked = out.value.asked.?;
    try testing.expectEqualStrings(session_a, asked.session.?);
    try testing.expectEqual(@as(usize, 2), asked.before.len);
    try testing.expectEqualStrings(tab_a1, asked.before[0]);
    try testing.expectEqualStrings(tab_a2, asked.before[1]);
    try testing.expectEqual(@as(usize, 0), out.value.choices.len);
    // Its remote on its way, or gone, as any shortcut's.
    try expectStep(.wait, newTabInput(session_a, "\"connected\":false"));
    try expectStep(.offline, newTabInput(session_a, "\"connected\":false,\"waited_ms\":20000"));
    try expectStep(.remoteGone,
        \\{"target":{"remote":"remote:gone","session":"session:a","new_tab":true},"saved":["remote:kept"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":[]}],"session":"session:a"}
    );
}

test "a new tab reads ids alone, so a renamed remote or session opens it the same" {
    const before = try open(testing.allocator, newTabInput(session_a, "\"connected\":true,\"session\":\"" ++ session_b ++ "\""));
    defer testing.allocator.free(before);
    // The names a rename changes are not the rule's to read: whatever they are, the answer is the same.
    const renamed = try open(testing.allocator,
        "{\"target\":{\"remote\":\"" ++ t_remote ++ "\",\"session\":\"" ++ session_a ++ "\",\"new_tab\":true,\"label\":\"Old\"}," ++
            "\"saved\":[\"" ++ t_remote ++ "\"],\"labels\":[\"Studio 2\"]," ++
            "\"sessions\":[{\"session\":\"" ++ session_a ++ "\",\"label\":\"build\",\"tabs\":[\"" ++ tab_a1 ++ "\",\"" ++ tab_a2 ++ "\"]}," ++
            "{\"session\":\"" ++ session_b ++ "\",\"label\":\"renamed\",\"tabs\":[]}],\"connected\":true,\"session\":\"" ++ session_b ++ "\"}");
    defer testing.allocator.free(renamed);
    try testing.expectEqualStrings(before, renamed);
}

test "a new tab waits for its session's tabs, selecting it, before it asks" {
    const input =
        \\{"target":{"remote":"remote:r","session":"session:a","new_tab":true},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":null}],"session":"session:b"
    ;
    const out = try openOf(input ++ "}");
    defer out.deinit();
    try testing.expectEqualStrings("selectSession", out.value.step);
    try testing.expectEqualStrings("session:a", out.value.session.?);
    try testing.expect(out.value.asked == null);
    try expectStep(.stalled, input ++ ",\"waited_ms\":20000}");
    // Late with its tabs known, it asks nothing: Try Again starts a new attempt that does.
    try expectStep(.stalled, newTabInput(session_a, "\"connected\":true,\"waited_ms\":20000"));
}

test "a new tab is ready once its session shows a tab that was not there" {
    const asked = "\"connected\":true,\"asked\":{\"session\":\"" ++ session_a ++ "\",\"before\":[\"" ++ tab_a1 ++ "\",\"" ++ tab_a2 ++ "\"]}";
    // Asked once: the tabs it had, or another session's new tab, are not it.
    try expectStep(.wait, newTabInput(session_a, asked ++ ",\"session\":\"" ++ session_a ++ "\",\"tab\":\"" ++ tab_a2 ++ "\""));
    try expectStep(.wait, newTabInput(session_a, asked ++ ",\"session\":\"" ++ session_b ++ "\",\"tab\":\"window:new\""));
    try expectStep(.wait, newTabInput(session_a, asked ++ ",\"session\":\"" ++ session_a ++ "\""));
    try expectStep(.ready, newTabInput(session_a, asked ++ ",\"session\":\"" ++ session_a ++ "\",\"tab\":\"window:new\""));
    // Not shown in time: Try Again.
    try expectStep(.stalled, newTabInput(session_a, asked ++ ",\"waited_ms\":20000,\"session\":\"" ++ session_a ++ "\",\"tab\":\"" ++ tab_a1 ++ "\""));
    // Never a second newWindow in the same attempt, whatever the state.
    const again = try openOf(newTabInput(session_a, asked ++ ",\"session\":\"" ++ session_b ++ "\""));
    defer again.deinit();
    try testing.expectEqualStrings("wait", again.value.step);
    try testing.expect(again.value.asked == null);
}

test "a new tab without a session opens in the session the remote shows" {
    const out = try openOf(newTabInput("", "\"connected\":true,\"session\":\"" ++ session_b ++ "\""));
    defer out.deinit();
    try testing.expectEqualStrings("newTab", out.value.step);
    try testing.expectEqualStrings(session_b, out.value.session.?);
    try testing.expectEqualStrings(session_b, out.value.asked.?.session.?);
    try testing.expectEqual(@as(usize, 0), out.value.asked.?.before.len);
    // Its tabs not known yet: it is selected, as the remote shows it.
    try expectStep(.selectSession,
        \\{"target":{"remote":"remote:r","new_tab":true},"saved":["remote:r"],"connected":true,
        \\ "sessions":[{"session":"session:a","tabs":null}],"session":"session:a"}
    );
    // Shown but not listed yet: the list is on its way, and nothing is offered.
    try expectStep(.wait,
        \\{"target":{"remote":"remote:r","new_tab":true},"saved":["remote:r"],"connected":true,"sessions":[],"session":"session:a"}
    );
}

test "a new tab without a session on a remote that lists none opens a new session" {
    const out = try openOf(
        \\{"target":{"remote":"remote:r","new_tab":true},"saved":["remote:r"],"connected":true,"sessions":[]}
    );
    defer out.deinit();
    try testing.expectEqualStrings("newSession", out.value.step);
    const asked = out.value.asked.?;
    try testing.expect(asked.session == null);
    try testing.expectEqual(@as(usize, 0), asked.before.len);
    try expectStep(.stalled,
        \\{"target":{"remote":"remote:r","new_tab":true},"saved":["remote:r"],"connected":true,"sessions":[],"waited_ms":20000}
    );
    // Ready once a session it did not have shows its tab.
    const waiting = "\"connected\":true,\"asked\":{\"session\":null,\"before\":[\"" ++ session_a ++ "\",\"" ++ session_b ++ "\"]}";
    try expectStep(.wait, newTabInput("", waiting ++ ",\"session\":\"" ++ session_a ++ "\",\"tab\":\"window:new\""));
    try expectStep(.wait, newTabInput("", waiting ++ ",\"session\":\"session:new\""));
    try expectStep(.ready, newTabInput("", waiting ++ ",\"session\":\"session:new\",\"tab\":\"window:new\""));
    try expectStep(.stalled, newTabInput("", waiting ++ ",\"waited_ms\":20000"));
}

test "a new tab without a session waits on a remote that lists sessions but shows none, then opens in the shown one" {
    // A parked remote: connected, its sessions listed, none shown. No new session is asked for.
    const parked = try openOf(newTabInput("", "\"connected\":true"));
    defer parked.deinit();
    try testing.expectEqualStrings("wait", parked.value.step);
    try testing.expect(parked.value.session == null);
    try testing.expect(parked.value.asked == null);
    try testing.expectEqual(@as(usize, 0), parked.value.choices.len);
    // The gate's activation shows one: the new tab opens in it.
    const shown = try openOf(newTabInput("", "\"connected\":true,\"session\":\"" ++ session_a ++ "\""));
    defer shown.deinit();
    try testing.expectEqualStrings("newTab", shown.value.step);
    try testing.expectEqualStrings(session_a, shown.value.session.?);
    try testing.expectEqualStrings(session_a, shown.value.asked.?.session.?);
    try testing.expectEqual(@as(usize, 2), shown.value.asked.?.before.len);
    // None shown in time: Try Again.
    try expectStep(.stalled, newTabInput("", "\"connected\":true,\"waited_ms\":20000"));
}

test "a new tab's closed session offers the remote's others, before it asks or after" {
    const gone = try openOf(newTabInput("session:gone", "\"connected\":true,\"session\":\"" ++ session_a ++ "\""));
    defer gone.deinit();
    try testing.expectEqualStrings("sessionGone", gone.value.step);
    try testing.expectEqual(@as(usize, 2), gone.value.choices.len);
    try testing.expectEqualStrings(session_a, gone.value.choices[0].session);
    try testing.expect(gone.value.choices[0].tab == null);
    try testing.expectEqualStrings(session_b, gone.value.choices[1].session);
    // Closed while its new tab was on its way.
    const after = try openOf(newTabInput("session:gone",
        "\"connected\":true,\"asked\":{\"session\":\"session:gone\",\"before\":[]},\"session\":\"" ++ session_a ++ "\""));
    defer after.deinit();
    try testing.expectEqualStrings("sessionGone", after.value.step);
    try testing.expectEqual(@as(usize, 2), after.value.choices.len);
}

test "an old shortcut's answer names its session, and one with no session is refused" {
    const out = try openOf(tabInput("\"connected\":true,\"session\":\"" ++ session_b ++ "\""));
    defer out.deinit();
    try testing.expectEqualStrings("selectTab", out.value.step);
    try testing.expectEqualStrings(session_a, out.value.session.?);
    try testing.expect(out.value.asked == null);
    try testing.expectError(error.InvalidTarget, open(testing.allocator,
        \\{"target":{"remote":"remote:r"},"saved":["remote:r"],"connected":true,"sessions":[]}
    ));
}
