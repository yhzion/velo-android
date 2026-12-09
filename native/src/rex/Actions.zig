//! The actions this client performs itself (#803): what it declares to the server with
//! `client.keymap`, and the rules of those that are not `client.url.open`, whose rules are in
//! `UrlOpen.zig`. Pure decisions, no I/O and no clock: the core reports what the server asked
//! and what it knows of the session, and does what `decide` returns. The app performs what the
//! core hands on (`handoff`) and answers it (`outcome`).
//!
//! A request is answered by its action's rule, under the gates every request has
//! (`Facts`): the person turned Rex's actions on for the remote, Velo was on the phone's
//! screen when the request came, and a session or a pane the request names is one this core
//! has.
//!
//! What Rex publishes of these names is followed (the reference of its iOS actions, read on
//! 2026-12-08, and its Mac actions reference, read on 2026-12-09): `client.keyboard.show`
//! and `client.keyboard.hide` take nothing, and `session.select` is "Go to Session". That
//! one Rex declares with `session_id`, the identifier the server assigned, and with an
//! optional `window_id`. Here it takes `session`, an id or a label (#803), and `session_id`
//! is read as the same: the `rex` CLI refuses an argument the client did not declare, so a
//! request written either way has to reach this phone. A `window_id` is refused, not
//! ignored: Velo shows a session as it was last shown, as a tap on it in the sidebar does.
//! `client.tab.unread` and `client.tab.mute` are Rex's "Mark as Unread" and "Mute Tab",
//! which take an optional `window_id` (the selected tab without one) and an optional
//! boolean that the phone toggles when it is left out. `client.navigate.back` and
//! `client.navigate.forward`, "Navigate Back" and "Navigate Forward" there, are the two
//! steps of the places history (#804). `client.scroll.top` and `client.scroll.bottom` are
//! "Scroll to Top" and "Scroll to Bottom", of the pane on screen. Rex documents
//! `client.host.disconnect` as "Disconnect Host…", with an optional `host`; here it is the
//! saved host's address, and none names the remote the request came through.

const std = @import("std");
const json = std.json;
const Allocator = std.mem.Allocator;
const model = @import("model.zig");
const url_open = @import("UrlOpen.zig");

/// The names of the actions, as bindings and `client.perform` use them. A link's is
/// `UrlOpen.action`.
pub const select_session = "session.select";
pub const show_keyboard = "client.keyboard.show";
pub const hide_keyboard = "client.keyboard.hide";
pub const tab_unread = "client.tab.unread";
pub const tab_mute = "client.tab.mute";
pub const navigate_back = "client.navigate.back";
pub const navigate_forward = "client.navigate.forward";
pub const scroll_top = "client.scroll.top";
pub const scroll_bottom = "client.scroll.bottom";
pub const shells_list = "client.shells.list";
pub const tab_new_shell = "client.tab.new.shell";
pub const host_disconnect = "client.host.disconnect";

/// `session.select`'s entry in the `client.keymap` payload. Neither name is required: the
/// request names its session with one of the two (`selectDeed` refuses one that names none).
const select_declared =
    \\{"name":"session.select","kind":"client","title":"Go to Session",
    \\"description":"Shows a session of this remote on the phone, as a tap on it in Velo's sidebar does.",
    \\"category":"Session","keywords":"session select show jump go identifier id",
    \\"args":{"type":"object","properties":{
    \\"session":{"type":"string","description":"The session to show: its id, or its label when one session of this remote alone has it."},
    \\"session_id":{"type":"string","description":"The session to show by its id, as Rex's own actions name it."}}}}
;

/// `client.keyboard.show`'s entry, and `client.keyboard.hide`'s: they take nothing, so they
/// declare no `args`.
const show_declared =
    \\{"name":"client.keyboard.show","kind":"client","title":"Show Keyboard",
    \\"description":"Opens the keyboard of the terminal on screen.","category":"View",
    \\"keywords":"keyboard show open type input"}
;
const hide_declared =
    \\{"name":"client.keyboard.hide","kind":"client","title":"Hide Keyboard",
    \\"description":"Closes the keyboard of the terminal on screen.","category":"View",
    \\"keywords":"keyboard hide close dismiss"}
;

/// `client.tab.unread`'s entry ("Mark as Unread" in Rex's reference, which takes the same two
/// arguments): the tab on screen is marked when the request names none, and a boolean left
/// out toggles what the phone knows; while the phone shows another remote, the tab is named
/// by its id. `client.tab.mute`'s ("Mute Tab") is the same shape.
const tab_unread_declared =
    \\{"name":"client.tab.unread","kind":"client","title":"Mark as Unread",
    \\"description":"Marks a tab of this remote as unread or as read, as the tab menu's Mark as Unread and Mark as Read do.",
    \\"category":"Tab","keywords":"tab unread read mark seen unseen notification",
    \\"args":{"type":"object","properties":{
    \\"window_id":{"type":"string","description":"The tab to mark: its id. Without it the tab this remote shows, which the phone refuses while it shows another remote."},
    \\"unread":{"type":"boolean","description":"true marks the tab as unread and false marks it read; without it the mark toggles."}}}}
;
const tab_mute_declared =
    \\{"name":"client.tab.mute","kind":"client","title":"Mute Tab",
    \\"description":"Mutes or unmutes a tab of this remote, as the tab menu's Mute and Unmute do.",
    \\"category":"Tab","keywords":"tab mute unmute silence sound notification",
    \\"args":{"type":"object","properties":{
    \\"window_id":{"type":"string","description":"The tab to mute: its id. Without it the tab this remote shows, which the phone refuses while it shows another remote."},
    \\"muted":{"type":"boolean","description":"true mutes the tab and false unmutes it; without it the mute toggles."}}}}
;

/// The places history's two steps, "Navigate Back" and "Navigate Forward" in Rex's reference,
/// where they step through panes; here they are Previous place and Next place (#804).
const navigate_back_declared =
    \\{"name":"client.navigate.back","kind":"client","title":"Navigate Back",
    \\"description":"Steps back through the places visited on this phone, as Velo's Previous place does.",
    \\"category":"View","keywords":"navigate back previous place history"}
;
const navigate_forward_declared =
    \\{"name":"client.navigate.forward","kind":"client","title":"Navigate Forward",
    \\"description":"Steps forward again through the places visited on this phone, as Velo's Next place does.",
    \\"category":"View","keywords":"navigate forward next place history"}
;

/// The pane on screen's scrolls, "Scroll to Top" and "Scroll to Bottom" in Rex's reference.
const scroll_top_declared =
    \\{"name":"client.scroll.top","kind":"client","title":"Scroll to Top",
    \\"description":"Scrolls the pane on screen to the start of its scrollback.",
    \\"category":"View","keywords":"scroll top start beginning home"}
;
const scroll_bottom_declared =
    \\{"name":"client.scroll.bottom","kind":"client","title":"Scroll to Bottom",
    \\"description":"Scrolls the pane on screen back to its latest output.",
    \\"category":"View","keywords":"scroll bottom end latest output"}
;

/// `client.shells.list`'s entry: a question, whose answer goes back in the reply's result.
const shells_declared =
    \\{"name":"client.shells.list","kind":"client","title":"List Shells",
    \\"description":"Answers with the shells and commands a new tab of this remote can run.",
    \\"category":"Tab","keywords":"shells list commands new tab with"}
;

/// `client.tab.new.shell`'s entry: the tab runs one of the entries `client.shells.list`
/// answers, named by its value or by a name that one entry alone has. A remote that is not
/// drawn is shown first, as New Tab with… is.
const new_shell_declared =
    \\{"name":"client.tab.new.shell","kind":"client","title":"New Tab with Shell",
    \\"description":"Shows this remote if it is not drawn, then starts a tab running one of the shells client.shells.list answers.",
    \\"category":"Tab","keywords":"tab new shell command start run",
    \\"args":{"type":"object","properties":{
    \\"shell":{"type":"string","description":"The shell, or command, for the new tab: a value or a name that client.shells.list answers."}},
    \\"required":["shell"]}}
;

/// `client.host.disconnect`'s entry ("Disconnect Host…" in Rex's reference, whose `host` is a
/// saved host's name or identifier): here the host is named by the address it is saved with.
const host_disconnect_declared =
    \\{"name":"client.host.disconnect","kind":"client","title":"Disconnect Host",
    \\"description":"Closes a saved host's connection on this phone, as Velo's Disconnect does; the host stays saved.",
    \\"category":"Host","keywords":"host disconnect close connection saved remote",
    \\"args":{"type":"object","properties":{
    \\"host":{"type":"string","description":"The host to disconnect: the address it is saved with on this phone. Without it the remote this request came through."}}}}
;

/// The `client.keymap` payload: the actions this client performs itself, each with its name,
/// a short description and the schema of its arguments. The server keeps the list for
/// `client.inspect`, checks a request's `args` against the schema before it passes the request
/// on, and refuses itself a request for an action that is not listed.
pub const keymap_payload =
    "{\"actions\":[" ++ url_open.declared ++ "," ++ select_declared ++ "," ++ show_declared ++ "," ++ hide_declared ++
    "," ++ tab_unread_declared ++ "," ++ tab_mute_declared ++ "," ++ navigate_back_declared ++ "," ++ navigate_forward_declared ++
    "," ++ scroll_top_declared ++ "," ++ scroll_bottom_declared ++ "," ++ shells_declared ++ "," ++ new_shell_declared ++
    "," ++ host_disconnect_declared ++ "]}";

pub const Code = url_open.Code;
pub const Refusal = url_open.Refusal;
pub const Context = url_open.Context;

/// What the core reports with a request. What a link reads of it is `UrlOpen.Facts`.
pub const Facts = struct {
    /// The person turned Rex's actions on for this remote (its Details in Velo).
    enabled: bool,
    /// The app takes a link (`Host.onUrlOpen`), and it takes the other actions
    /// (`Host.onAction`): a host without one, such as the probe, performs neither.
    link_taken: bool = true,
    action_taken: bool = true,
    context: Context,
    /// A pane of this remote is shown: the keyboard acts on the terminal on screen.
    pane: bool,
    /// The request comes within the quiet time (`UrlOpen.Pace.soon`). Only a link reads it.
    soon: bool = false,
    /// The request was asked of a phone with Velo on its screen (`UrlOpen.Gate.there`).
    there: bool,
    /// The sessions this core lists, as the sidebar shows them: what `session.select` names.
    sessions: []const model.Session = &.{},
    /// The tabs of this remote this core knows, across the sessions it shows or follows: what
    /// a tab action's `window_id` names.
    tabs: []const []const u8 = &.{},
    /// The tab of this remote the phone shows now, which a tab action acts on when its request
    /// names none. The phone refuses it while it shows another remote.
    shown_tab: ?[]const u8 = null,
};

/// An action other than a link that the app is to perform. Every slice outlives the request's
/// event, which the request's own text does not: the ids point into the core's own knowledge,
/// and the rest are the request's strings (`Perform.action`).
pub const Deed = union(enum) {
    /// The session, by its id, is shown.
    select: []const u8,
    /// The keyboard of the terminal on screen opens (`show_keyboard`) or closes
    /// (`hide_keyboard`).
    keyboard: []const u8,
    /// The tab is marked unread (`true`), read (`false`), or the other way of what the phone
    /// knows (null). `named` says the request named the tab; without it the tab shown filled
    /// the deed in, which is the tab on screen only while the phone shows this remote.
    unread: struct { window: []const u8, unread: ?bool, named: bool },
    /// The tab is muted (`true`), unmuted (`false`), or the other way of what the phone knows
    /// (null). `named` is as the unread deed's.
    mute: struct { window: []const u8, muted: ?bool, named: bool },
    /// A step of the places history, `navigate_back` or `navigate_forward`.
    navigate: []const u8,
    /// The pane on screen scrolls to its start (`scroll_top`) or back to its output
    /// (`scroll_bottom`).
    scroll: []const u8,
    /// The app answers with the shells and commands a new tab of this remote can run.
    shells,
    /// A tab starts with the shell, or command, the request named.
    shell: []const u8,
    /// The saved host named by its address is disconnected; "" is the remote the request came
    /// through.
    disconnect: []const u8,
};

/// An action the app is to perform.
pub const Perform = union(enum) {
    /// A link opens (`UrlOpen.handoff`).
    link: url_open.Target,
    deed: Deed,

    /// The action's name: the one an end event names when the request is over.
    pub fn action(self: Perform) []const u8 {
        return switch (self) {
            .link => url_open.action,
            .deed => |deed| switch (deed) {
                .select => select_session,
                .keyboard, .navigate, .scroll => |name| name,
                .unread => tab_unread,
                .mute => tab_mute,
                .shells => shells_list,
                .shell => tab_new_shell,
                .disconnect => host_disconnect,
            },
        };
    }
};

pub const Verdict = union(enum) {
    perform: Perform,
    refuse: Refusal,
    /// Refused for its pace alone: the quiet time starts anew (`UrlOpen.Pace.mark`).
    hold: Refusal,
};

/// The answer for a request read while Velo was away, or before the core knew what the server
/// sent meanwhile. `UrlOpen.was_away` words a link's.
pub const was_away: Refusal = .{ .code = .refused, .message = "Velo was not on the phone's screen when the request came, so the action was not performed. Bring Velo to the front, then ask again." };

/// The answer for a request the server said was over before the phone read it.
pub const too_late: Refusal = .{ .code = .refused, .message = "Velo read the request after its caller stopped waiting, so the action was not performed. Ask again." };

/// The answer for a request the app did not take, or could not perform and said nothing of.
pub const untaken: Refusal = .{ .code = .internal, .message = "Velo could not perform the action." };

const unknown = "Velo does not perform this action.";
const takes_none = "This client takes no action from Rex.";
const no_terminal = "Velo shows no terminal of this remote now. Show one, then ask again.";
const no_session = "Velo has no session of this remote with this id or label.";
const no_session_named = "The request names no session: give its id or its label as session.";
const two_sessions = "More than one session of this remote has this label. Name the session's id.";
const named_twice = "The request names its session twice: give session or session_id, not both.";
const not_text = "The request's session is not a string.";
const no_window = "Velo shows a session as it was last shown, and takes no window_id here.";
const no_tab = "Velo has no tab of this remote with this id.";
const no_tab_shown = "Velo shows no tab of this remote now. Show one, then ask again.";
const tab_not_text = "The request's tab is not a string.";
const unread_not_bool = "The request's unread is not a boolean.";
const muted_not_bool = "The request's muted is not a boolean.";
const no_shell = "The request names no shell: give one as shell.";
const shell_not_text = "The request's shell is not a string.";
const host_not_text = "The request's host is not a string.";
const left = "Velo is not on the phone's screen, so the action was not performed. Bring Velo to the front, then ask again.";

const Kind = enum {
    select, show_keyboard, hide_keyboard, tab_unread, tab_mute,
    navigate_back, navigate_forward, scroll_top, scroll_bottom,
    shells, new_shell, host_disconnect,
};

fn kind(name: []const u8) ?Kind {
    for ([_]Kind{
        .select,          .show_keyboard,     .hide_keyboard, .tab_unread, .tab_mute,
        .navigate_back,   .navigate_forward,  .scroll_top,    .scroll_bottom,
        .shells,          .new_shell,         .host_disconnect,
    }) |k| {
        if (std.mem.eql(u8, name, nameOf(k))) return k;
    }
    return null;
}

fn nameOf(k: Kind) []const u8 {
    return switch (k) {
        .select => select_session,
        .show_keyboard => show_keyboard,
        .hide_keyboard => hide_keyboard,
        .tab_unread => tab_unread,
        .tab_mute => tab_mute,
        .navigate_back => navigate_back,
        .navigate_forward => navigate_forward,
        .scroll_top => scroll_top,
        .scroll_bottom => scroll_bottom,
        .shells => shells_list,
        .new_shell => tab_new_shell,
        .host_disconnect => host_disconnect,
    };
}

/// What the core does with a request to perform the action `name` with `args` (null: the
/// request has none).
pub fn decide(name: []const u8, args: ?json.Value, facts: Facts) Verdict {
    // A link by its own rule, which reads the gates as they are written here.
    if (std.mem.eql(u8, name, url_open.action)) {
        const verdict = url_open.decide(name, model.str(model.get(args orelse .null, "url")), .{
            .enabled = facts.enabled,
            .listening = facts.link_taken,
            .context = facts.context,
            .pane = facts.pane,
            .soon = facts.soon,
            .there = facts.there,
        });
        return switch (verdict) {
            .refuse => |refusal| .{ .refuse = refusal },
            .hold => |refusal| .{ .hold = refusal },
            .open => |target| .{ .perform = .{ .link = target } },
        };
    }
    const asked = kind(name) orelse return refuse(.not_supported, unknown);
    if (!facts.enabled) return refuse(.not_supported, url_open.turned_off);
    if (!facts.action_taken) return refuse(.not_supported, takes_none);
    switch (facts.context) {
        .unnamed, .known => {},
        .unknown_session => return refuse(.refused, url_open.unknown_session),
        .unknown_pane => return refuse(.refused, url_open.unknown_pane),
    }
    return switch (asked) {
        .select => selectDeed(args, facts),
        .show_keyboard, .hide_keyboard => blk: {
            if (!facts.pane) break :blk refuse(.refused, no_terminal);
            break :blk gate(facts, .{ .keyboard = nameOf(asked) });
        },
        .tab_unread, .tab_mute => tabDeed(args, facts, asked),
        .navigate_back, .navigate_forward => gate(facts, .{ .navigate = nameOf(asked) }),
        .scroll_top, .scroll_bottom => blk: {
            if (!facts.pane) break :blk refuse(.refused, no_terminal);
            break :blk gate(facts, .{ .scroll = nameOf(asked) });
        },
        .shells => gate(facts, .shells),
        .new_shell => shellDeed(args, facts),
        .host_disconnect => disconnectDeed(args, facts),
    };
}

/// `session.select`: the session the request names. `session` is the id of one session or the
/// label one session alone has (`sessionNamed`); `session_id` is the id, as Rex's own actions
/// name it.
fn selectDeed(args: ?json.Value, facts: Facts) Verdict {
    const object = args orelse .null;
    // Not guessed at: the tab the request names would not be shown.
    if (model.str(model.get(object, "window_id"))) |window| if (window.len > 0) return refuse(.refused, no_window);
    const session = model.get(object, "session");
    const by_id = model.get(object, "session_id");
    if (session != null and by_id != null) return refuse(.refused, named_twice);
    const named = session orelse by_id orelse return refuse(.refused, no_session_named);
    if (named != .string) return refuse(.refused, not_text);
    return switch (sessionNamed(facts.sessions, named.string)) {
        .id => |id| gate(facts, .{ .select = id }),
        .missing => refuse(.refused, no_session),
        .ambiguous => refuse(.refused, two_sessions),
    };
}

/// `client.tab.unread` and `client.tab.mute`: the tab the request names by its id, else the
/// one this remote shows (`tabNamed`). A value for the mark or the mute that is not a boolean
/// is refused: what it would leave them at is the phone's to know. Whether the tab was named
/// goes with the deed: the tab shown is the tab on screen only while the phone shows this
/// remote, and the app refuses it for another.
fn tabDeed(args: ?json.Value, facts: Facts, asked: Kind) Verdict {
    const object = args orelse .null;
    const tab = switch (tabNamed(facts, object)) {
        .id => |named| named,
        .not_text => return refuse(.refused, tab_not_text),
        .none_shown => return refuse(.refused, no_tab_shown),
        .missing => return refuse(.refused, no_tab),
    };
    const named = model.get(object, if (asked == .tab_unread) "unread" else "muted");
    const value: ?bool = if (named) |v| blk: {
        if (v != .bool) return refuse(.refused, if (asked == .tab_unread) unread_not_bool else muted_not_bool);
        break :blk v.bool;
    } else null;
    return switch (asked) {
        .tab_unread => gate(facts, .{ .unread = .{ .window = tab.id, .unread = value, .named = tab.named } }),
        else => gate(facts, .{ .mute = .{ .window = tab.id, .muted = value, .named = tab.named } }),
    };
}

/// What a tab action's request names its tab by: the `window_id` in `object`, or none, when
/// the tab shown is the one.
const TabNamed = union(enum) {
    /// The tab's id: the one named and known, or the one shown. `named` says the request
    /// named it, and is false when the tab shown filled it in.
    id: struct { id: []const u8, named: bool },
    /// The request's `window_id` is not a string.
    not_text,
    /// No tab is named, and none is shown.
    none_shown,
    /// The tab named is not one this core knows.
    missing,
};

/// The tab `object` names: by its `window_id`, which this core knows among `Facts.tabs`; an
/// empty text names none, and so does no `window_id`, when `Facts.shown_tab` is the tab.
fn tabNamed(facts: Facts, object: json.Value) TabNamed {
    const value = model.get(object, "window_id") orelse
        return if (facts.shown_tab) |tab| .{ .id = .{ .id = tab, .named = false } } else .none_shown;
    const text = model.str(value) orelse return .not_text;
    if (text.len == 0) return if (facts.shown_tab) |tab| .{ .id = .{ .id = tab, .named = false } } else .none_shown;
    for (facts.tabs) |tab| if (std.mem.eql(u8, tab, text)) return .{ .id = .{ .id = tab, .named = true } };
    return .missing;
}

/// `client.tab.new.shell`: the shell, or command, the request names, which the app looks for
/// among the ones this remote saves.
fn shellDeed(args: ?json.Value, facts: Facts) Verdict {
    const named = model.get(args orelse .null, "shell") orelse return refuse(.refused, no_shell);
    if (named != .string) return refuse(.refused, shell_not_text);
    if (named.string.len == 0) return refuse(.refused, no_shell);
    return gate(facts, .{ .shell = named.string });
}

/// `client.host.disconnect`: the saved host the request names by its address, or none for the
/// remote the request came through.
fn disconnectDeed(args: ?json.Value, facts: Facts) Verdict {
    const named = model.get(args orelse .null, "host");
    const host: []const u8 = if (named) |v| if (v == .string) v.string else return refuse(.refused, host_not_text) else "";
    return gate(facts, .{ .disconnect = host });
}

/// What `text` names among `sessions`.
pub const Session = union(enum) {
    /// The session's id: `text` is it, or the label one session alone has.
    id: []const u8,
    /// No session has `text` as its id or its label.
    missing,
    /// More than one session has `text` as its label.
    ambiguous,
};

/// The session `text` names: by its id first, else by a label that one session alone has. An
/// empty text names none, and so does an empty label.
pub fn sessionNamed(sessions: []const model.Session, text: []const u8) Session {
    if (text.len == 0) return .missing;
    for (sessions) |s| if (std.mem.eql(u8, s.id, text)) return .{ .id = s.id };
    var found: ?[]const u8 = null;
    for (sessions) |s| {
        if (s.label.len == 0 or !std.mem.eql(u8, s.label, text)) continue;
        if (found != null) return .ambiguous;
        found = s.id;
    }
    return if (found) |id| .{ .id = id } else .missing;
}

/// The gates every action has once its own rule passes: nothing is performed for a request that
/// came while Velo was away, and such a request starts no quiet time.
fn gate(facts: Facts, deed: Deed) Verdict {
    if (!facts.there) return .{ .refuse = was_away };
    return .{ .perform = .{ .deed = deed } };
}

fn refuse(code: Code, message: []const u8) Verdict {
    return .{ .refuse = .{ .code = code, .message = message } };
}

/// What the app hears of a request it performs, as JSON: `{"call","action"}`; for
/// `session.select` the `"session"` to show, by its id; for the tab actions the `"window"` to
/// mark or mute, the `"unread"` or `"muted"` boolean, left out when it toggles, and
/// `"named"`, whether the request named the tab; for `client.tab.new.shell` the `"shell"`;
/// for `client.host.disconnect` the `"host"`, empty for the remote the request came through.
pub fn handoff(gpa: Allocator, call: []const u8, deed: Deed) Allocator.Error![]u8 {
    const plain = json.Stringify.Options{ .emit_null_optional_fields = false };
    return switch (deed) {
        .select => |session| json.Stringify.valueAlloc(gpa, .{ .call = call, .action = select_session, .session = session }, .{}),
        .keyboard, .navigate, .scroll => |name| json.Stringify.valueAlloc(gpa, .{ .call = call, .action = name }, .{}),
        .shells => json.Stringify.valueAlloc(gpa, .{ .call = call, .action = shells_list }, .{}),
        .shell => |shell| json.Stringify.valueAlloc(gpa, .{ .call = call, .action = tab_new_shell, .shell = shell }, .{}),
        .disconnect => |host| json.Stringify.valueAlloc(gpa, .{ .call = call, .action = host_disconnect, .host = host }, .{}),
        .unread => |tab| json.Stringify.valueAlloc(gpa, .{ .call = call, .action = tab_unread, .window = tab.window, .unread = tab.unread, .named = tab.named }, plain),
        .mute => |tab| json.Stringify.valueAlloc(gpa, .{ .call = call, .action = tab_mute, .window = tab.window, .muted = tab.muted, .named = tab.named }, plain),
    };
}

/// How the app's try to perform an action ended, as its intent `actionPerformed` names it.
pub const Outcome = enum {
    performed,
    /// Velo is not on the phone's screen, or no workspace took the action.
    away,
    /// The app's own look at the switch found it off.
    off,
    /// The app could not perform it, and says why.
    failed,
};

/// The answer for the server: null when the app performed the action, else why not. `detail`
/// is the app's own words for `failed`. An outcome the rules do not know counts as a failure.
pub fn outcome(name: []const u8, detail: []const u8) ?Refusal {
    const how = std.meta.stringToEnum(Outcome, name) orelse return untaken;
    return switch (how) {
        .performed => null,
        .away => .{ .code = .refused, .message = left },
        .off => .{ .code = .not_supported, .message = url_open.turned_off },
        .failed => .{ .code = .refused, .message = if (detail.len > 0) detail else untaken.message },
    };
}

// --------------------------------------------------------------------------- tests

const testing = std.testing;

const remote_sessions = [_]model.Session{
    .{ .id = "session:a", .label = "work" },
    .{ .id = "session:b", .label = "logs" },
    .{ .id = "session:c", .label = "logs" },
    .{ .id = "session:d", .label = "" },
};

const names = [_][]const u8{
    select_session,    show_keyboard,    hide_keyboard,    tab_unread,
    tab_mute,          navigate_back,    navigate_forward, scroll_top,
    scroll_bottom,     shells_list,      tab_new_shell,    host_disconnect,
};

/// The tabs the tests' facts know, `window:w` the one shown.
const remote_tabs = [_][]const u8{ "window:w", "window:b" };

fn on(context: Context, pane: bool) Facts {
    return .{
        .enabled = true,
        .context = context,
        .pane = pane,
        .there = true,
        .sessions = &remote_sessions,
        .tabs = &remote_tabs,
        .shown_tab = "window:w",
    };
}

fn off() Facts {
    return .{ .enabled = false, .context = .known, .pane = false, .there = false, .sessions = &remote_sessions };
}

/// The facts with no tab shown and none known, as a parked core reports.
fn withoutTab() Facts {
    var facts = on(.known, false);
    facts.tabs = &.{};
    facts.shown_tab = null;
    return facts;
}

/// A request's `args` read from JSON, in an arena the caller deinit's.
fn requestArgs(arena: *std.heap.ArenaAllocator, text: []const u8) !json.Value {
    return json.parseFromSliceLeaky(json.Value, arena.allocator(), text, .{});
}

/// The args each action's own rule accepts, in the order of `names`: a session for
/// `session.select`, a shell for `client.tab.new.shell`, none for the rest.
fn argsFor(arena: *std.heap.ArenaAllocator, name: []const u8) !?json.Value {
    if (std.mem.eql(u8, name, select_session)) return try requestArgs(arena, "{\"session\":\"session:a\"}");
    if (std.mem.eql(u8, name, tab_new_shell)) return try requestArgs(arena, "{\"shell\":\"fish\"}");
    return null;
}

fn expectRefusal(code: Code, got: Verdict) !void {
    try testing.expect(got == .refuse);
    try testing.expectEqual(code, got.refuse.code);
    try testing.expect(got.refuse.message.len > 0);
}

fn expectSelect(got: Verdict, session: []const u8) !void {
    try testing.expect(got == .perform and got.perform == .deed and got.perform.deed == .select);
    try testing.expectEqualStrings(session, got.perform.deed.select);
}

fn expectKeyboard(got: Verdict, name: []const u8) !void {
    try testing.expect(got == .perform and got.perform == .deed and got.perform.deed == .keyboard);
    try testing.expectEqualStrings(name, got.perform.deed.keyboard);
}

/// A tab action's deed: the window, the mark or the mute, null when it toggles, and whether
/// the request named the tab.
fn expectTab(got: Verdict, comptime which: std.meta.Tag(Deed), window: []const u8, value: ?bool, named: bool) !void {
    try testing.expect(got == .perform and got.perform == .deed);
    switch (which) {
        .unread => {
            try testing.expect(got.perform.deed == .unread);
            try testing.expectEqualStrings(window, got.perform.deed.unread.window);
            try testing.expectEqual(value, got.perform.deed.unread.unread);
            try testing.expectEqual(named, got.perform.deed.unread.named);
        },
        .mute => {
            try testing.expect(got.perform.deed == .mute);
            try testing.expectEqualStrings(window, got.perform.deed.mute.window);
            try testing.expectEqual(value, got.perform.deed.mute.muted);
            try testing.expectEqual(named, got.perform.deed.mute.named);
        },
        else => unreachable,
    }
}

test "Actions: the keymap holds the thirteen actions with their schemas" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const root = try json.parseFromSliceLeaky(json.Value, arena.allocator(), keymap_payload, .{});
    const listed = root.object.get("actions").?.array.items;
    try testing.expectEqual(@as(usize, 13), listed.len);
    for (listed, [_][]const u8{
        url_open.action, select_session, show_keyboard, hide_keyboard, tab_unread,
        tab_mute,        navigate_back,  navigate_forward, scroll_top, scroll_bottom,
        shells_list,     tab_new_shell,  host_disconnect,
    }) |entry, name| {
        try testing.expectEqualStrings(name, entry.object.get("name").?.string);
        try testing.expectEqualStrings("client", entry.object.get("kind").?.string);
        // A menu, and `client.inspect`, show both.
        try testing.expect(entry.object.get("title").?.string.len > 0);
        try testing.expect(entry.object.get("description").?.string.len > 0);
    }
    // The session is named by `session` or by `session_id`, and either is enough: the `rex`
    // CLI refuses an argument that is not one of these.
    const select = listed[1].object.get("args").?.object;
    try testing.expect(select.get("required") == null);
    const properties = select.get("properties").?.object;
    try testing.expectEqual(@as(usize, 2), properties.count());
    for ([_][]const u8{ "session", "session_id" }) |key|
        try testing.expectEqualStrings("string", properties.get(key).?.object.get("type").?.string);
    // The keyboard actions take nothing.
    try testing.expect(listed[2].object.get("args") == null);
    try testing.expect(listed[3].object.get("args") == null);
    // A tab action's tab and its boolean are both left out: the tab shown is the one, and the
    // mark or the mute toggles.
    for (listed[4..6]) |entry|
        try testing.expectEqualStrings("string", entry.object.get("args").?.object.get("properties").?.object.get("window_id").?.object.get("type").?.string);
    try testing.expectEqualStrings("boolean", listed[4].object.get("args").?.object.get("properties").?.object.get("unread").?.object.get("type").?.string);
    try testing.expectEqualStrings("boolean", listed[5].object.get("args").?.object.get("properties").?.object.get("muted").?.object.get("type").?.string);
    // The places, the scrolls and the shells take nothing.
    for (listed[6..11]) |entry| try testing.expect(entry.object.get("args") == null);
    // A tab is started with the shell the request names, and none without.
    const shell = listed[11].object.get("args").?.object;
    try testing.expectEqualStrings("string", shell.get("properties").?.object.get("shell").?.object.get("type").?.string);
    try testing.expectEqual(@as(usize, 1), shell.get("required").?.array.items.len);
    try testing.expectEqualStrings("shell", shell.get("required").?.array.items[0].string);
    // A host is disconnected by its address, or the request's remote without one.
    const host = listed[12].object.get("args").?.object;
    try testing.expect(host.get("required") == null);
    try testing.expectEqualStrings("string", host.get("properties").?.object.get("host").?.object.get("type").?.string);
}

test "Actions: each name is answered by its rule, and a name Velo does not perform is not supported, on or off" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    // A link by its own rule: a scheme that rule refuses is refused here too. Not a `file:` link,
    // which #791 made a target of its own, which this request's pane lets through.
    const link = decide(url_open.action, try requestArgs(&arena, "{\"url\":\"https://example.com/\"}"), on(.unnamed, false));
    try testing.expect(link == .perform and link.perform == .link and link.perform.link == .web);
    try expectRefusal(.refused, decide(url_open.action, try requestArgs(&arena, "{\"url\":\"javascript:alert(1)\"}"), on(.known, true)));

    for ([_]bool{ false, true }) |enabled| {
        const facts: Facts = .{ .enabled = enabled, .context = .known, .pane = true, .there = true, .sessions = &remote_sessions };
        try expectRefusal(.not_supported, decide("pane.split", null, facts));
        try expectRefusal(.not_supported, decide("session.selectx", null, facts));
        try expectRefusal(.not_supported, decide("client.keyboard", null, facts));
        try expectRefusal(.not_supported, decide("", null, facts));
    }
    try testing.expectEqualStrings(unknown, decide("pane.split", null, on(.known, true)).refuse.message);

    // Off: each is turned off, whatever its own rule would say.
    const select = try requestArgs(&arena, "{\"session\":\"nope\",\"window_id\":\"window:x\"}");
    for (names) |name| try testing.expectEqualStrings(url_open.turned_off, decide(name, select, off()).refuse.message);

    // Each by its rule.
    try expectSelect(decide(select_session, try requestArgs(&arena, "{\"session\":\"work\"}"), on(.known, false)), "session:a");
    try expectTab(decide(tab_unread, try requestArgs(&arena, "{}"), on(.unnamed, false)), .unread, "window:w", null, false);
    try expectTab(decide(tab_mute, try requestArgs(&arena, "{\"window_id\":\"window:b\",\"muted\":true}"), on(.unnamed, false)), .mute, "window:b", true, true);
    for ([_][]const u8{ show_keyboard, hide_keyboard }) |name| try expectKeyboard(decide(name, null, on(.unnamed, true)), name);
    try expectKeyboard(decide(hide_keyboard, try requestArgs(&arena, "{}"), on(.unnamed, true)), hide_keyboard);
}

test "Actions: a host that takes no action answers not_supported for each, as one that opens no link does" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const select = try requestArgs(&arena, "{\"session\":\"session:b\"}");
    // Only the other actions: a link is still opened.
    var facts = on(.known, true);
    facts.action_taken = false;
    for (names) |name| try expectRefusal(.not_supported, decide(name, select, facts));
    try testing.expectEqualStrings(takes_none, decide(select_session, select, facts).refuse.message);
    try testing.expect(decide(url_open.action, try requestArgs(&arena, "{\"url\":\"https://example.com/\"}"), facts) == .perform);
    // Only a link: the other actions are still performed.
    var links = on(.known, true);
    links.link_taken = false;
    try expectRefusal(.not_supported, decide(url_open.action, try requestArgs(&arena, "{\"url\":\"https://example.com/\"}"), links));
    try expectSelect(decide(select_session, select, links), "session:b");
}

test "Actions: a request names a session and a pane this phone has, for every action" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    // One that names neither passes, also for a session that is not the one named.
    for (names) |name| try testing.expect(decide(name, try argsFor(&arena, name), on(.unnamed, true)) != .refuse);
    const select = try requestArgs(&arena, "{\"session\":\"session:a\"}");
    for (names) |name| {
        try expectRefusal(.refused, decide(name, select, on(.unknown_session, true)));
        try testing.expectEqualStrings(url_open.unknown_session, decide(name, select, on(.unknown_session, true)).refuse.message);
        try expectRefusal(.refused, decide(name, select, on(.unknown_pane, true)));
        try testing.expectEqualStrings(url_open.unknown_pane, decide(name, select, on(.unknown_pane, true)).refuse.message);
    }
}

test "Actions: a request that came while Velo was away performs nothing, for every action" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    for (names) |name| {
        var facts = on(.known, true);
        facts.there = false;
        const got = decide(name, try argsFor(&arena, name), facts);
        try expectRefusal(.refused, got);
        try testing.expectEqualStrings(was_away.message, got.refuse.message);
        try testing.expect(got != .hold);
    }
}

test "Actions: session.select names a session by its id, or by a label one session alone has" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const facts = on(.unnamed, false);
    try expectSelect(decide(select_session, try requestArgs(&arena, "{\"session\":\"session:b\"}"), facts), "session:b");
    // As Rex's own actions name it.
    try expectSelect(decide(select_session, try requestArgs(&arena, "{\"session_id\":\"session:c\"}"), facts), "session:c");
    // By a label one session alone has. An id is looked for first (`sessionNamed`).
    try expectSelect(decide(select_session, try requestArgs(&arena, "{\"session\":\"work\"}"), facts), "session:a");
    try expectSelect(decide(select_session, try requestArgs(&arena, "{\"session_id\":\"work\"}"), facts), "session:a");
    // Not a label: no session, two sessions, none named. A session with an empty label is not
    // named by it: an empty text names none.
    for ([_][]const u8{ "{\"session\":\"nope\"}", "{\"session\":\"logs\"}", "{}", "{\"session\":\"\"}" }) |text| {
        try expectRefusal(.refused, decide(select_session, try requestArgs(&arena, text), facts));
    }
    try testing.expectEqualStrings(no_session, decide(select_session, try requestArgs(&arena, "{\"session\":\"nope\"}"), facts).refuse.message);
    try testing.expectEqualStrings(two_sessions, decide(select_session, try requestArgs(&arena, "{\"session\":\"logs\"}"), facts).refuse.message);
    try testing.expectEqualStrings(no_session_named, decide(select_session, null, facts).refuse.message);
    try testing.expectEqualStrings(no_session_named, decide(select_session, try requestArgs(&arena, "{}"), facts).refuse.message);
    // A session with no label is still one, by its id.
    try expectSelect(decide(select_session, try requestArgs(&arena, "{\"session\":\"session:d\"}"), facts), "session:d");
}

test "Actions: session.select refuses what it would have to guess at, and the keyboard needs a terminal on screen" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const facts = on(.known, true);
    // The tab it would name is not shown.
    try testing.expectEqualStrings(no_window, decide(select_session, try requestArgs(&arena, "{\"session\":\"session:a\",\"window_id\":\"window:x\"}"), facts).refuse.message);
    try expectSelect(decide(select_session, try requestArgs(&arena, "{\"session\":\"session:a\",\"window_id\":\"\"}"), facts), "session:a");
    // Both names, two different sessions among them: neither is chosen.
    for ([_][]const u8{ "{\"session\":\"session:a\",\"session_id\":\"session:a\"}", "{\"session\":\"session:a\",\"session_id\":\"session:b\"}" }) |text| {
        try testing.expectEqualStrings(named_twice, decide(select_session, try requestArgs(&arena, text), facts).refuse.message);
    }
    // Not a string, which a server that checks no schema could pass on.
    try testing.expectEqualStrings(not_text, decide(select_session, try requestArgs(&arena, "{\"session\":7}"), facts).refuse.message);
    // No terminal of this remote is shown, as a parked core shows none: the keyboard and the scrolls need one.
    for ([_][]const u8{ show_keyboard, hide_keyboard, scroll_top, scroll_bottom }) |name| {
        try testing.expectEqualStrings(no_terminal, decide(name, null, on(.known, false)).refuse.message);
    }
    // Off, every action of this client is turned off, whatever its own rule would say.
    for (names) |name| try testing.expectEqualStrings(url_open.turned_off, decide(name, null, off()).refuse.message);
}

test "Actions: a tab action takes the tab its request names, else the one shown, and its switch must be a boolean" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const facts = on(.known, true);
    // None named: the tab shown, and the handoff says so. An empty text names none, as a
    // session's does.
    try expectTab(decide(tab_unread, try requestArgs(&arena, "{}"), facts), .unread, "window:w", null, false);
    try expectTab(decide(tab_mute, try requestArgs(&arena, "{\"window_id\":\"\"}"), facts), .mute, "window:w", null, false);
    // Named by its id: true marks unread, false marks read or unmutes, and left out toggles.
    try expectTab(decide(tab_unread, try requestArgs(&arena, "{\"window_id\":\"window:b\",\"unread\":true}"), facts), .unread, "window:b", true, true);
    try expectTab(decide(tab_unread, try requestArgs(&arena, "{\"window_id\":\"window:b\",\"unread\":false}"), facts), .unread, "window:b", false, true);
    try expectTab(decide(tab_unread, try requestArgs(&arena, "{\"window_id\":\"window:b\"}"), facts), .unread, "window:b", null, true);
    try expectTab(decide(tab_mute, try requestArgs(&arena, "{\"window_id\":\"window:b\",\"muted\":false}"), facts), .mute, "window:b", false, true);
    // Not guessed at: a tab this core does not know, a value that is not a string, a switch
    // that is not a boolean.
    try testing.expectEqualStrings(no_tab, decide(tab_unread, try requestArgs(&arena, "{\"window_id\":\"window:nope\"}"), facts).refuse.message);
    try testing.expectEqualStrings(tab_not_text, decide(tab_mute, try requestArgs(&arena, "{\"window_id\":7}"), facts).refuse.message);
    try testing.expectEqualStrings(unread_not_bool, decide(tab_unread, try requestArgs(&arena, "{\"unread\":\"yes\"}"), facts).refuse.message);
    try testing.expectEqualStrings(muted_not_bool, decide(tab_mute, try requestArgs(&arena, "{\"muted\":\"no\"}"), facts).refuse.message);
    // None named and none shown, as a parked core is.
    const none = withoutTab();
    try testing.expectEqualStrings(no_tab_shown, decide(tab_unread, null, none).refuse.message);
    try testing.expectEqualStrings(no_tab_shown, decide(tab_mute, try requestArgs(&arena, "{\"window_id\":\"\"}"), none).refuse.message);
    // A tab named that this core knows none of.
    try testing.expectEqualStrings(no_tab, decide(tab_mute, try requestArgs(&arena, "{\"window_id\":\"window:b\"}"), none).refuse.message);
}

test "Actions: the places step, the scrolls need the pane on screen, and the shells are asked of the app" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    // A step of the places history reads the common gates alone.
    try testing.expect(decide(navigate_back, null, on(.unnamed, false)) == .perform);
    try testing.expect(decide(navigate_forward, try requestArgs(&arena, "{}"), on(.unnamed, false)) == .perform);
    var away = on(.unnamed, false);
    away.there = false;
    try expectRefusal(.refused, decide(navigate_back, null, away));
    // The scrolls act on the pane on screen: none, no scroll.
    for ([_][]const u8{ scroll_top, scroll_bottom }) |name| {
        try testing.expect(decide(name, null, on(.unnamed, true)) == .perform);
        try testing.expectEqualStrings(no_terminal, decide(name, null, on(.unnamed, false)).refuse.message);
    }
    // The shells are the app's to list, and a tab starts with the shell the request names.
    try testing.expect(decide(shells_list, null, on(.unnamed, false)) == .perform);
    try testing.expect(decide(tab_new_shell, try requestArgs(&arena, "{\"shell\":\"fish\"}"), on(.unnamed, false)) == .perform);
    try testing.expectEqualStrings(no_shell, decide(tab_new_shell, try requestArgs(&arena, "{}"), on(.unnamed, false)).refuse.message);
    try testing.expectEqualStrings(no_shell, decide(tab_new_shell, try requestArgs(&arena, "{\"shell\":\"\"}"), on(.unnamed, false)).refuse.message);
    try testing.expectEqualStrings(shell_not_text, decide(tab_new_shell, try requestArgs(&arena, "{\"shell\":3}"), on(.unnamed, false)).refuse.message);
    try testing.expectEqualStrings(no_shell, decide(tab_new_shell, null, on(.unnamed, false)).refuse.message);
}

test "Actions: a host is disconnected by its address, or the request's own remote without one" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const facts = on(.known, true);
    try testing.expect(decide(host_disconnect, null, facts) == .perform);
    const empty = decide(host_disconnect, try requestArgs(&arena, "{\"host\":\"\"}"), facts);
    try testing.expect(empty == .perform);
    try testing.expectEqualStrings("", empty.perform.deed.disconnect);
    // An address that is not a string names no host.
    try testing.expectEqualStrings(host_not_text, decide(host_disconnect, try requestArgs(&arena, "{\"host\":7}"), facts).refuse.message);
    // Which host is saved, and whether it is disconnected already, is the app's to know; the
    // address the request named is what the app hears.
    const named = decide(host_disconnect, try requestArgs(&arena, "{\"host\":\"http://192.0.2.61\"}"), facts);
    try testing.expect(named == .perform);
    try testing.expectEqualStrings(host_disconnect, named.perform.action());
    try testing.expectEqualStrings("http://192.0.2.61", named.perform.deed.disconnect);
}

test "Actions: the app hears the call, the action, and what the request named" {
    const gpa = testing.allocator;
    const select = try handoff(gpa, "7", .{ .select = "session:a" });
    defer gpa.free(select);
    try testing.expectEqualStrings("{\"call\":\"7\",\"action\":\"session.select\",\"session\":\"session:a\"}", select);
    inline for ([_][]const u8{ show_keyboard, hide_keyboard, navigate_back, navigate_forward, scroll_top, scroll_bottom, shells_list }) |name| {
        const plain = try handoff(gpa, "8", if (comptime std.mem.eql(u8, name, shells_list)) .shells else .{ .keyboard = name });
        defer gpa.free(plain);
        try testing.expectEqualStrings("{\"call\":\"8\",\"action\":\"" ++ name ++ "\"}", plain);
    }
    // The tab actions hand the window on, the boolean when the request named one, and whether
    // it named the tab.
    const unread = try handoff(gpa, "9", .{ .unread = .{ .window = "window:w", .unread = true, .named = true } });
    defer gpa.free(unread);
    try testing.expectEqualStrings("{\"call\":\"9\",\"action\":\"client.tab.unread\",\"window\":\"window:w\",\"unread\":true,\"named\":true}", unread);
    const toggled = try handoff(gpa, "10", .{ .mute = .{ .window = "window:w", .muted = null, .named = false } });
    defer gpa.free(toggled);
    try testing.expectEqualStrings("{\"call\":\"10\",\"action\":\"client.tab.mute\",\"window\":\"window:w\",\"named\":false}", toggled);
    const shell = try handoff(gpa, "11", .{ .shell = "npm run dev" });
    defer gpa.free(shell);
    try testing.expectEqualStrings("{\"call\":\"11\",\"action\":\"client.tab.new.shell\",\"shell\":\"npm run dev\"}", shell);
    // The host named by its address, or the empty one for the request's own remote.
    const host = try handoff(gpa, "12", .{ .disconnect = "http://192.0.2.61" });
    defer gpa.free(host);
    try testing.expectEqualStrings("{\"call\":\"12\",\"action\":\"client.host.disconnect\",\"host\":\"http://192.0.2.61\"}", host);
    const own = try handoff(gpa, "13", .{ .disconnect = "" });
    defer gpa.free(own);
    try testing.expectEqualStrings("{\"call\":\"13\",\"action\":\"client.host.disconnect\",\"host\":\"\"}", own);
    // The name an end event reads for each.
    try testing.expectEqualStrings(url_open.action, (Perform{ .link = .web }).action());
    try testing.expectEqualStrings(select_session, (Perform{ .deed = .{ .select = "session:a" } }).action());
    try testing.expectEqualStrings(hide_keyboard, (Perform{ .deed = .{ .keyboard = hide_keyboard } }).action());
    try testing.expectEqualStrings(tab_mute, (Perform{ .deed = .{ .mute = .{ .window = "window:w", .muted = null, .named = false } } }).action());
    try testing.expectEqualStrings(navigate_forward, (Perform{ .deed = .{ .navigate = navigate_forward } }).action());
    try testing.expectEqualStrings(scroll_bottom, (Perform{ .deed = .{ .scroll = scroll_bottom } }).action());
    try testing.expectEqualStrings(shells_list, (Perform{ .deed = .shells }).action());
    try testing.expectEqualStrings(tab_new_shell, (Perform{ .deed = .{ .shell = "fish" } }).action());
    try testing.expectEqualStrings(host_disconnect, (Perform{ .deed = .{ .disconnect = "" } }).action());
}

test "Actions: each outcome has its answer for the server" {
    try testing.expect(outcome("performed", "") == null);
    try testing.expect(outcome("performed", "said anyway") == null);
    try testing.expectEqual(Code.refused, outcome("away", "").?.code);
    try testing.expectEqualStrings(left, outcome("away", "").?.message);
    // The app found the switch off: the answer of a request that came with it off.
    const switched_off = outcome("off", "").?;
    try testing.expectEqual(Code.not_supported, switched_off.code);
    try testing.expectEqualStrings(url_open.turned_off, switched_off.message);
    const failed = outcome("failed", "Velo shows no terminal now.").?;
    try testing.expectEqual(Code.refused, failed.code);
    try testing.expectEqualStrings("Velo shows no terminal now.", failed.message);
    // With no words of its own, the app's failure is still a failure.
    const unsaid = outcome("failed", "").?;
    try testing.expectEqual(Code.refused, unsaid.code);
    try testing.expectEqualStrings(untaken.message, unsaid.message);
    // An outcome a newer app might send is never a success.
    try testing.expectEqual(untaken, outcome("opened", "").?);
    try testing.expectEqual(untaken, outcome("", "").?);
}

test "Actions: a session is named by its id first, and a label counts only while one session has it" {
    // An id that is another session's label names the session with that id.
    var list = [_]model.Session{ .{ .id = "work", .label = "" }, .{ .id = "session:b", .label = "work" } };
    try expectEqualSession("work", sessionNamed(&list, "work"));
    list[0] = .{ .id = "session:a", .label = "work" };
    try testing.expect(sessionNamed(&list, "work") == .ambiguous);
    // Nothing named, or nothing to name.
    try testing.expect(sessionNamed(&list, "") == .missing);
    try testing.expect(sessionNamed(&.{}, "work") == .missing);
    try testing.expect(sessionNamed(&list, "WORK") == .missing);
}

fn expectEqualSession(id: []const u8, got: Session) !void {
    try testing.expect(got == .id);
    try testing.expectEqualStrings(id, got.id);
}
