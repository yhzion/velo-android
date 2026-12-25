//! Rex control/data protocol (API revision 48): message builders and parsers. No I/O.
//! Argument names follow the Method Reference of the server's /llms.txt.

const std = @import("std");
const json = std.json;
const Allocator = std.mem.Allocator;
const model = @import("model.zig");

pub const Id = model.Id;

/// `client.undo_close` and the boolean hold flag were introduced at revision 20.
pub const undo_close_revision = 20;
/// session.transfer_window first shipped in server preview.24; the method requires negotiated revision 22.
pub const transfer_revision = 22;
/// `terminal.format` honours `area` from revision 37 and ignores it below (#624).
pub const format_area_revision = 37;
/// The server honours a create's `idempotency_key` from revision 26. Below it the member is
/// ignored (measured at 25 and 22), so a request sent again there makes a second object: the
/// core sends a lost create again only to a connection of this revision or higher (#796).
pub const create_key_revision = 26;
/// `terminal.input` (text and a key in one write) from revision 35; below it, the method fails
/// with `revision_too_low` and a 31 server has none (#797).
pub const terminal_input_revision = 35;
/// From revision 47 a block names the kinds of interface it presents (`ui`) and whether it can
/// take calls now (`availability`), and `block_availability_changed` says when that changes: a
/// block of another creator that presents a terminal is drawn and used as one (#1220). Below it
/// the server leaves both out, and only Rex's own terminals are drawn, as before.
pub const block_ui_revision = 47;
/// From revision 48 a block on another host of the server names that host (`host`), by the server's
/// record of it; below it such a block looks like one of the server's own machine. A create takes a
/// `host` from 45, and below that is made on the server itself without a word. Both measured on
/// 1.1.0-preview.3 (#1330).
pub const block_host_revision = 48;
/// The revision the hello announces: the highest one a shipped feature uses, and no higher,
/// because the server changes what it sends to a connection at a higher revision (#626).
pub const api_revision = block_host_revision;
pub const control_protocol = "rex.control.v1";
pub const terminal_subprotocol = "rex.data.terminal.v1";
pub const terminal_creator = model.terminal_creator;
pub const terminal_data_ref = "terminal";
pub const shell_flavor = "com.superlogical.terminal.shell";

/// The server rejects a hello of 512 bytes or more.
pub const max_hello_bytes = 511;
const max_version_bytes = 64;

/// The bytes behind a create's `idempotency_key`, and the key's length in hex (#796). The
/// server takes a key of up to 128 bytes and refuses a longer one with `bad_request`
/// (measured on 1.0.1 and 1.0.2-preview.1); 16 random bytes tell two creates apart as well
/// as a UUID does.
pub const create_key_bytes = 16;
pub const create_key_len = create_key_bytes * 2;

/// The `idempotency_key` of one create request, from `random`: lowercase hex, which the
/// server takes as a string of up to 128 bytes (#796).
pub fn createKey(random: [create_key_bytes]u8) [create_key_len]u8 {
    return std.fmt.bytesToHex(random, .lower);
}

/// Method names, one per payload builder below (same identifier as the builder).
pub const methods = struct {
    pub const bootstrap = "session.bootstrap";
    pub const sessionView = "session.view";
    pub const createSession = "session.create";
    pub const dataConnect = "data.connect";
    pub const resizePane = "session.resize_pane";
    pub const newSplit = "session.new_split";
    pub const floatBlock = "session.float_block";
    pub const setLayerState = "session.set_layer_state";
    pub const resizeLayer = "session.resize_layer";
    pub const swapBlocks = "session.swap_blocks";
    pub const moveBlock = "session.move_block";
    pub const zoomBlock = "session.zoom_block";
    pub const closeBlock = "block.close";
    pub const focusBlock = "session.focus_block";
    pub const newWindow = "session.new_window";
    /// Takes `newLayer`, and `newLayerCheck` to learn whether the server has the method (`methodOffered`).
    pub const newLayer = "session.new_layer";
    pub const moveWindow = "session.move_window";
    pub const transferWindow = "session.transfer_window";
    pub const focusWindow = "session.focus_window";
    pub const closeWindow = "session.close_window";
    pub const destroySession = "session.destroy";
    pub const setSessionLabel = "session.set_label";
    pub const setWindowLabel = "session.set_window_label";
    pub const setBlockLabel = "session.set_block_label";
    pub const blockEvent = "block.event";
    /// Takes `blockResize`. Calls a method of the block by its short name, whichever creator made it.
    pub const blockMethod = "block.method";
    pub const ownBlock = "session.own_block";
    pub const disownBlock = "session.disown_block";
    pub const terminalWrite = "com.superlogical.terminal.write";
    /// Takes `terminalInput`: the text and Return as one piece of input, on revision 35 or later (#797).
    pub const terminalInput = "com.superlogical.terminal.input";
    pub const uploadBegin = "com.superlogical.terminal.upload_begin";
    pub const downloadBegin = "com.superlogical.terminal.download_begin";
    /// Takes `fsUploadBegin`, on a `com.superlogical.fs` block (`newFsBlock`): an archive for a directory (#1057).
    pub const fsUploadBegin = "com.superlogical.fs.upload_begin";
    pub const attach = "session.attach";
    pub const newBlock = "session.new_block";
    pub const listBlocks = "session.list_blocks";
    /// Takes `blockCall`. What the block is, and the methods it has with what each requires (#1388).
    pub const describeBlock = "session.describe_block";
    pub const tunnelInfo = "com.superlogical.tunnel.info";
    /// Takes `blockCall`.
    pub const terminalTitle = "com.superlogical.terminal.title";
    pub const terminalProcess = "com.superlogical.terminal.process";
    /// Takes `clipboardRead`. A program's copy that its `clipboard_written` did not carry.
    pub const clipboardRead = "com.superlogical.terminal.clipboard_read";
    /// Takes `blockCall`. The directory a program in the terminal last reported.
    pub const terminalPwd = "com.superlogical.terminal.pwd";
    pub const terminalProgramStatus = "com.superlogical.terminal.program_status";
    /// Takes `terminalFormat`.
    pub const terminalFormat = "com.superlogical.terminal.format";
    /// Takes `terminalBlobRead`.
    pub const terminalBlobRead = "com.superlogical.terminal.blob_read";
    /// Takes `blockCall`. The TCP ports the programs of the terminal listen on (#633); revision 15.
    pub const terminalPorts = "com.superlogical.terminal.ports";
    /// Takes `blockCall`. The programs of the terminal that a restart runs again, each as it
    /// reported with OSC 7577 (#800).
    pub const terminalResumeRecords = "com.superlogical.terminal.program_resume_records";
    /// Takes `blockCall`. Clears the screen and scrollback except for the current line.
    pub const terminalClear = "com.superlogical.terminal.clear";
    /// Takes `blockCall`. Puts the terminal's modes back and clears its screen and scrollback;
    /// the program in it keeps running (#647).
    pub const terminalReset = "com.superlogical.terminal.reset";
    /// Takes `blockCall`. Whether the terminal echoes typed input; not_found on Windows.
    pub const terminalInputMode = "com.superlogical.terminal.input_mode";
    pub const terminalResize = "com.superlogical.terminal.resize";
    /// Takes `terminalSetTheme`: the colors of one terminal, as `com.superlogical.terminal.resize` takes its size (#1158).
    pub const terminalSetTheme = "com.superlogical.terminal.set_theme";
    /// Takes no payload.
    pub const whoami = "server.whoami";
    /// Takes no payload. The reply names the running server's version.
    pub const serverVersion = "server.version";
    /// Takes no payload. Its `host_id` names the machine and account the server runs as (#855).
    pub const serverStatus = "server.status";
    /// Takes no payload. The creators the server makes blocks with, and the methods each gives
    /// its blocks: read before a terminal action is offered (#647).
    pub const listCreators = "block_creator.list";
    pub const moveSession = "session.move";
    /// Takes `Actions.keymap_payload`: the actions this client performs itself (#546, #803).
    pub const clientKeymap = "client.keymap";
    pub const clientReply = "client.reply";
    /// Takes `clientUndoClose` (no fields): brings back what the person closed last on this connection (#631).
    pub const clientUndoClose = "client.undo_close";
};

// --- control messages -----------------------------------------------------------------

/// The hello sent right after the WebSocket opens. Always under 512 bytes: `version` is
/// cut to 64 bytes, an optional label must fit whole, and the reconnect token takes priority.
pub fn hello(gpa: Allocator, version: []const u8, reconnect_token: ?[]const u8, label: ?[]const u8) error{ OutOfMemory, HelloTooLarge }![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("type", "hello");
    b.fieldValue("api_revision", api_revision);
    if (reconnect_token) |t| if (t.len > 0) b.field("reconnect_token", t);
    b.key("client");
    b.begin();
    b.field("kind", "app");
    b.field("platform", "other");
    b.field("name", "Velo");
    b.field("version", utf8Prefix(version, max_version_bytes));
    if (label) |s| if (validLabel(s)) {
        // Budget for the actual JSON string, including escaping, before committing the field.
        var scratch: [max_hello_bytes]u8 = undefined;
        const overhead = b.aw.written().len + ",\"label\":}}".len;
        var encoded: std.Io.Writer = .fixed(scratch[0..max_hello_bytes -| overhead]);
        if (json.Stringify.encodeJsonString(s, .{}, &encoded)) {
            b.key("label");
            b.raw(encoded.buffered());
        } else |_| {} // Not enough room: send exactly the unlabeled hello.
    };
    b.end();
    b.end();
    const out = try b.finish();
    if (out.len > max_hello_bytes) {
        gpa.free(out);
        return error.HelloTooLarge;
    }
    return out;
}

fn validLabel(s: []const u8) bool {
    if (s.len == 0 or s.len > max_hello_bytes) return false;
    const utf8 = std.unicode.Utf8View.init(s) catch return false;
    var chars = utf8.iterator();
    while (chars.nextCodepoint()) |cp| {
        if (cp < 0x20 or (cp >= 0x7f and cp <= 0x9f)) return false;
    }
    return true;
}

/// The label a hello names this client by (#640): the first DNS label of the running node's
/// `node_name`, else the Android `device_name` as it is, else the `device_model`. A name that is
/// missing, blank or not to be carried in a hello (`validLabel`) is passed over for the next one: a
/// device name with a line break in it sends the model where it would send no label at all. Null
/// when none can be carried.
pub fn clientLabel(node_name: ?[]const u8, device_name: ?[]const u8, device_model: ?[]const u8) ?[]const u8 {
    const node = if (node_name) |name| name[0 .. std.mem.indexOfScalar(u8, name, '.') orelse name.len] else null;
    for ([_]?[]const u8{ node, device_name, device_model }) |name| {
        const text = name orelse continue;
        if (!blank(text) and validLabel(text)) return text;
    }
    return null;
}

/// Whether every character of `s` is a space, as the app reads a blank name: Unicode's White_Space.
fn blank(s: []const u8) bool {
    const utf8 = std.unicode.Utf8View.init(s) catch return false;
    var chars = utf8.iterator();
    while (chars.nextCodepoint()) |cp| {
        if (!space(cp)) return false;
    }
    return true;
}

fn space(cp: u21) bool {
    return switch (cp) {
        ' ', 0x09...0x0d, 0x85, 0xa0, 0x1680, 0x2000...0x200a, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000 => true,
        else => false,
    };
}

/// A request. `payload_json` is a JSON object text; empty leaves `payload` out.
pub fn request(gpa: Allocator, id: u64, method: []const u8, payload_json: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    var id_buf: [20]u8 = undefined;
    b.begin();
    b.field("type", "request");
    b.field("id", std.fmt.bufPrint(&id_buf, "{d}", .{id}) catch unreachable);
    b.field("method", method);
    if (payload_json.len > 0) {
        b.key("payload");
        b.raw(payload_json);
    }
    b.end();
    return b.finish();
}

pub const Incoming = union(enum) {
    welcome: struct { client_id: []const u8, reconnect_token: []const u8, api_revision: ?i64 },
    response: struct { id: u64, seq: i64, payload: ?json.Value, err: ?ResponseError },
    event: struct { seq: i64, session: ?Id, kind: []const u8, payload: json.Value }, // session_event is unwrapped: kind = inner type
    other,
};
pub const ResponseError = struct { code: []const u8, message: []const u8, status: i64 };

/// Parse one control message. Everything returned lives in `arena` (nothing points into
/// `text`). Unknown message types are `.other`.
pub fn parse(arena: Allocator, text: []const u8) !Incoming {
    const root = try json.parseFromSliceLeaky(json.Value, arena, text, .{ .allocate = .alloc_always });
    if (root != .object) return error.InvalidMessage;
    const kind = model.str(model.get(root, "type")) orelse return .other;

    if (std.mem.eql(u8, kind, "welcome")) {
        const protocol = model.str(model.get(root, "protocol")) orelse return error.UnsupportedProtocol;
        if (!std.mem.eql(u8, protocol, control_protocol)) return error.UnsupportedProtocol;
        const client = model.get(root, "client") orelse json.Value.null;
        const revision = model.int(model.get(root, "api_revision")) orelse 0;
        return .{ .welcome = .{
            .client_id = model.str(model.get(client, "id")) orelse "",
            .reconnect_token = model.str(model.get(client, "reconnect_token")) orelse "",
            .api_revision = if (revision > 0) revision else null,
        } };
    }

    if (std.mem.eql(u8, kind, "response")) {
        const id_text = model.str(model.get(root, "id")) orelse return .other;
        // This client only sends decimal ids.
        const id = std.fmt.parseUnsigned(u64, id_text, 10) catch return .other;
        const err: ?ResponseError = if (model.get(root, "error")) |e| switch (e) {
            .object => .{
                .code = model.str(model.get(e, "code")) orelse "internal",
                .message = model.str(model.get(e, "message")) orelse "",
                .status = model.int(model.get(e, "status")) orelse 0,
            },
            else => null,
        } else null;
        return .{ .response = .{
            .id = id,
            .seq = model.int(model.get(root, "seq")) orelse 0,
            .payload = if (err == null) model.get(root, "payload") else null,
            .err = err,
        } };
    }

    if (std.mem.eql(u8, kind, "event")) {
        const seq = model.int(model.get(root, "seq")) orelse 0;
        var ev = model.get(root, "payload") orelse return .other;
        var name = model.str(model.get(ev, "type")) orelse return .other;
        var session: ?Id = null;
        if (std.mem.eql(u8, name, "session_event")) {
            const wrapper = model.get(ev, "payload") orelse return .other;
            session = model.str(model.get(wrapper, "session_id"));
            ev = model.get(wrapper, "event") orelse return .other;
            name = model.str(model.get(ev, "type")) orelse return .other;
        }
        return .{ .event = .{
            .seq = seq,
            .session = session,
            .kind = name,
            .payload = model.get(ev, "payload") orelse json.Value.null,
        } };
    }

    return .other;
}

/// What `server.version` says of the running server (#620). Older replies may omit any of it:
/// "" for a text it does not say, null for an API revision it does not.
pub const ServerBuild = struct {
    version: []const u8 = "",
    commit: []const u8 = "",
    /// As `darwin_arm64` or `linux_amd64`.
    platform: []const u8 = "",
    /// The server's own API revision, not the one the welcome negotiated.
    api_revision: ?i64 = null,
};

pub fn serverBuild(payload: json.Value) ServerBuild {
    const trim = struct {
        fn text(value: json.Value, name: []const u8) []const u8 {
            const raw = model.str(model.get(value, name)) orelse return "";
            return std.mem.trim(u8, raw, " \t\r\n");
        }
    };
    const revision = model.int(model.get(payload, "api_revision")) orelse 0;
    return .{
        .version = trim.text(payload, "rex_version"),
        .commit = trim.text(payload, "commit"),
        .platform = trim.text(payload, "platform"),
        .api_revision = if (revision > 0) revision else null,
    };
}

/// The `host_id` of a `server.status` reply: the machine and account the server runs as, which
/// every address that reaches it is told; "" when it names none (#855).
pub fn serverHostId(payload: json.Value) []const u8 {
    const raw = model.str(model.get(payload, "host_id")) orelse return "";
    return std.mem.trim(u8, raw, " \t\r\n");
}

// --- payload builders (JSON object text; caller frees) --------------------------------

/// Which sessions `session.bootstrap` attaches.
pub const Attach = union(enum) {
    /// Leave `attach_session_ids` out: the server picks one (`selected_session`).
    pick,
    /// `attach_session_ids: []`: attach none.
    none,
    /// Exactly these sessions, in this order (`attached_sessions`). The server skips an
    /// id it does not know. The slice is the caller's; the ids are borrowed.
    sessions: []const Id,

    /// Free the slice of `sessions`, allocated with `gpa`.
    pub fn deinit(self: Attach, gpa: Allocator) void {
        switch (self) {
            .sessions => |ids| gpa.free(ids),
            .pick, .none => {},
        }
    }
};

/// `session.bootstrap`: every session's events, block events included (scope `all`: the
/// core follows the tabs of the sessions it does not show), and terminal data tickets,
/// attaching what `attach` says.
pub fn bootstrap(gpa: Allocator, attach: Attach) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("event_scope", "all");
    switch (attach) {
        .pick => {},
        .none => {
            b.key("attach_session_ids");
            b.beginArray();
            b.endArray();
        },
        .sessions => |ids| {
            b.key("attach_session_ids");
            b.beginArray();
            for (ids) |id| b.string(id);
            b.endArray();
        },
    }
    b.key("data_tickets");
    b.beginArray();
    b.begin();
    b.field("creator_name", terminal_creator);
    b.field("data_ref_id", terminal_data_ref);
    b.field("subprotocol", terminal_subprotocol);
    b.end();
    b.endArray();
    b.end();
    return b.finish();
}

/// `session.create` with one window holding a shell, so the session is usable at once.
/// Without `label` the server names the session (`quiet-meadow` and the like). With `cwd` the
/// shell starts there (`shellLayout`), and without it the request names no folder (#1335). `key`
/// is the request's `idempotency_key` (`createKey`): a server that runs the same key twice makes
/// one session (#796).
pub fn createSession(gpa: Allocator, label: ?[]const u8, cwd: ?[]const u8, key: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    if (label) |l| if (l.len > 0) b.field("label", l);
    b.field("idempotency_key", key);
    b.key("initial_windows");
    b.beginArray();
    b.begin();
    b.key("layout");
    shellLayout(&b, null, cwd, null);
    b.end();
    b.endArray();
    b.end();
    return b.finish();
}

pub fn sessionView(gpa: Allocator, session: Id) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.end();
    return b.finish();
}

pub fn dataConnect(gpa: Allocator, session: Id, block: Id) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.field("data_ref_id", terminal_data_ref);
    b.field("subprotocol", terminal_subprotocol);
    b.end();
    return b.finish();
}

/// `data.connect` for the data source `data_ref` of `block`, such as a `conn:` stream of a
/// tunnel block.
pub fn streamConnect(gpa: Allocator, session: Id, block: Id, data_ref: []const u8, subprotocol: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.field("data_ref_id", data_ref);
    b.field("subprotocol", subprotocol);
    b.end();
    return b.finish();
}

/// The flavor of tunnel block that connects each stream its owner opens to one host and port.
pub const tunnel_dial = "com.superlogical.tunnel.dial";

/// The other host of the server that a `session.new_block` runs its block on, by the server's
/// record of it (`model.Block.host`). Without one the server runs the block itself (#1330). A
/// block of a layout takes the same field (`shellLayout`).
fn onHost(b: *Builder, rex_host: ?Id) void {
    if (rex_host) |record| b.field("host", record);
}

/// `session.new_block` of a dial tunnel to `host`:`port` as `rex_host` reaches it (`onHost`),
/// which the phone forwards from `127.0.0.1:client_port` (`client_address` is only shown to
/// people). `key` is the request's `idempotency_key` (#796).
pub fn newTunnel(gpa: Allocator, session: Id, rex_host: ?Id, host: []const u8, port: u16, client_port: u16, key: []const u8) Allocator.Error![]u8 {
    var address: [32]u8 = undefined;
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    onHost(&b, rex_host);
    b.field("flavor", tunnel_dial);
    b.field("idempotency_key", key);
    b.key("options");
    b.begin();
    b.field("host", host);
    b.fieldValue("port", port);
    b.field("client_address", std.fmt.bufPrint(&address, "127.0.0.1:{d}", .{client_port}) catch unreachable);
    b.end();
    b.end();
    return b.finish();
}

pub const SplitDirection = enum { left, right, above, below };

/// The server's split `direction` for a side of the anchor: left and right split it
/// horizontally, above and below vertically.
pub fn splitAxis(direction: SplitDirection) []const u8 {
    return if (direction == .above or direction == .below) "vertical" else "horizontal";
}

/// The server's `side` for a side of the anchor: left and above are the before part.
pub fn splitSide(direction: SplitDirection) []const u8 {
    return if (direction == .above or direction == .left) "before" else "after";
}

/// `session.new_split`: insert and focus one shell on the chosen side of the anchor,
/// on `rex_host` (`onHost`), started in `cwd` when it is given. Without one the server starts the shell in the
/// account's home directory. `key` is the request's `idempotency_key` (#796).
pub fn newSplit(gpa: Allocator, session: Id, rex_host: ?Id, anchor_block: Id, direction: SplitDirection, cwd: ?[]const u8, key: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("anchor_id", anchor_block);
    b.field("direction", splitAxis(direction));
    b.field("side", splitSide(direction));
    b.field("idempotency_key", key);
    b.key("layout");
    shellLayout(&b, rex_host, cwd, null);
    b.fieldValue("focus", true);
    b.end();
    return b.finish();
}

pub const SplitResize = struct { before: Id, after: Id, direction: Id, ratio: f64 };

/// The program status record a `paneWrite` answers: the write goes out only while the
/// server still reports record `id` blocked with this `kind` and, when `updated_at` is
/// set, the same report time. Without it the time is not compared: the rest of an answer
/// whose first write already passed the full check.
pub const PaneExpect = struct { id: []const u8, kind: ?[]const u8, updated_at: ?[]const u8 };

/// Intent `paneWrite`: an answer to a pane's prompt, from a notification. `tag` names the
/// result the core reports back (`Core.paneWrite`).
pub const PaneWrite = struct { tag: []const u8, session: Id, block: Id, text: []const u8, expect: PaneExpect };

/// Intent `paneScreen`: the last lines of a pane's text, for the notification of its prompt.
/// `tag` names the answer the core reports back (`Core.paneScreen`).
pub const PaneScreen = struct { tag: []const u8, session: Id, block: Id };

pub fn resizePane(gpa: Allocator, session: Id, resize: SplitResize) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("before_block_id", resize.before);
    b.field("after_block_id", resize.after);
    b.field("direction", resize.direction);
    b.fieldValue("ratio", resize.ratio);
    b.end();
    return b.finish();
}

/// `session.float_block`: `block` leaves its tiled layout for a floating layer of its own
/// with `bounds`, `[x, y, w, h]` as fractions of its window: `FloatMove.floated` where no
/// place is said, `FloatMove.tornTo` for a pane torn off to a place (#573). The server
/// refuses bounds that do not lie inside the window, as `resizeLayer`'s.
pub fn floatBlock(gpa: Allocator, session: Id, block: Id, bounds: [4]f64) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("bounds");
    b.beginArray();
    for (bounds) |v| b.number(v);
    b.endArray();
    b.end();
    return b.finish();
}

/// `session.set_layer_state`: `state` is "normal" or "minimized". `focus` is left out when null.
pub fn setLayerState(gpa: Allocator, session: Id, layer: Id, state: []const u8, focus: ?bool) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("layer_id", layer);
    b.field("state", state);
    if (focus) |f| b.fieldValue("focus", f);
    b.end();
    return b.finish();
}

/// `session.resize_layer`: the floating layer's new `[x, y, w, h]`, fractions of its window.
/// The server refuses bounds that do not lie inside the window (`FloatMove.moved` and
/// `FloatResize.sized` fit them).
pub fn resizeLayer(gpa: Allocator, session: Id, layer: Id, bounds: [4]f64) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("layer_id", layer);
    b.key("bounds");
    b.beginArray();
    for (bounds) |v| b.number(v);
    b.endArray();
    b.end();
    return b.finish();
}

pub fn swapBlocks(gpa: Allocator, session: Id, first: Id, second: Id) Allocator.Error![]u8 {
    return json.Stringify.valueAlloc(gpa, .{ .session_id = session, .block_id = first, .other_block_id = second }, .{});
}

/// `session.move_block`: dock `block` to the right of `anchor`.
pub fn moveBlock(gpa: Allocator, session: Id, block: Id, anchor: Id) Allocator.Error![]u8 {
    return moveTo(gpa, session, block, anchor, .right, null);
}

/// `session.move_block`: move `block` to the `direction` side of the tiled block `anchor`,
/// placed as `newSplit` places a new pane. `ratio` is the share of the before part of the
/// new split, which is the moved block for left and above; without it the server splits
/// evenly.
pub fn moveTo(gpa: Allocator, session: Id, block: Id, anchor: Id, direction: SplitDirection, ratio: ?f64) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.field("anchor_block_id", anchor);
    b.field("direction", splitAxis(direction));
    b.field("side", splitSide(direction));
    if (ratio) |r| b.fieldValue("ratio", r);
    b.end();
    return b.finish();
}

pub fn zoomBlock(gpa: Allocator, session: Id, block: Id, zoom: bool) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.fieldValue("zoom", zoom);
    b.end();
    return b.finish();
}

/// `block.close`; never closes the last block of a window. Final: for a close Velo makes
/// itself (a tunnel block, a dock tab's anchor), which no undo brings back.
pub fn closeBlock(gpa: Allocator, session: Id, block: Id) Allocator.Error![]u8 {
    return blockClose(gpa, session, block, true, CloseHold.none);
}

/// `keep_last` prevents closing a window's last block. Only a person's close requests a hold.
pub fn blockClose(gpa: Allocator, session: Id, block: Id, keep_last: bool, hold: CloseHold) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.fieldValue("keep_last", keep_last);
    hold.write(&b);
    b.end();
    return b.finish();
}

pub fn focusBlock(gpa: Allocator, session: Id, block: Id) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.end();
    return b.finish();
}

/// `session.new_window` holding one shell, started in `cwd` when it is given. Without one
/// the server starts the shell in the account's home directory. `key` is the request's
/// `idempotency_key` (#796).
pub fn newWindow(gpa: Allocator, session: Id, cwd: ?[]const u8, key: []const u8) Allocator.Error![]u8 {
    return newWindowWith(gpa, session, null, cwd, null, key);
}

/// `newWindow` whose block runs on `rex_host` (`onHost`), and runs `start` in place of the
/// host's default shell (#672).
pub fn newWindowWith(gpa: Allocator, session: Id, rex_host: ?Id, cwd: ?[]const u8, start: ?TabStart, key: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("idempotency_key", key);
    b.key("layout");
    shellLayout(&b, rex_host, cwd, start);
    b.fieldValue("focus", true);
    b.end();
    return b.finish();
}

/// `session.new_layer` holding one shell in a floating layer of tab `window` (the session's
/// active tab when null) at `bounds` (`[x, y, w, h]`, fractions of the window, as
/// `floatBlock`'s), on `rex_host` (`onHost`), started in `cwd` when it is given, as `newWindow`'s. The new shell takes
/// the focus, and with it the tab. `key` is the request's `idempotency_key` (#796).
pub fn newLayer(gpa: Allocator, session: Id, rex_host: ?Id, window: ?Id, bounds: [4]f64, cwd: ?[]const u8, key: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    if (window) |w| b.field("window_id", w);
    b.key("bounds");
    b.beginArray();
    for (bounds) |v| b.number(v);
    b.endArray();
    b.field("idempotency_key", key);
    b.key("layout");
    shellLayout(&b, rex_host, cwd, null);
    b.fieldValue("focus", true);
    b.end();
    return b.finish();
}

/// The session id of `newLayerCheck`: no UUID, so it names no session on any server.
pub const new_layer_check_session = "session:none";

/// The `session.new_layer` that asks whether the server has the method (#664): every field
/// the method requires, in session `new_layer_check_session`, so it can make nothing.
/// Measured on Stable 1.0.1 and Preview 1.0.2-preview.1 at hello 22 and 37: the method
/// refuses it with `bad_request` (invalid session ID), and a method name the server lacks
/// answers `method_not_found` to the same payload. A valid UUID of no session would not do:
/// the server looks a valid session id up before the method, so an unknown method answers
/// `session_not_found` too.
pub fn newLayerCheck(gpa: Allocator, bounds: [4]f64, key: []const u8) Allocator.Error![]u8 {
    return newLayer(gpa, new_layer_check_session, null, null, bounds, null, key);
}

/// Whether the server has a method, from its answer to a call of it whose session id is no
/// UUID: only `method_not_found` means it lacks the method, and anything else, a refusal of
/// the payload too, that it has it. Measured: the answer of a server that has the method,
/// and `method_not_found` for an unknown method name on both fixtures. Inferred: that a
/// server without `session.new_layer` answers its name the same way. The documents give
/// `session.new_layer` no revision, so the answer is what tells (#664).
pub fn methodOffered(err: ?ResponseError) bool {
    const e = err orelse return true;
    return !std.mem.eql(u8, e.code, "method_not_found");
}

/// What a new tab runs in place of the host's default shell (#672): an entry the person saved
/// for the remote. Measured at hello 22: the shell form starts that shell, and the command form
/// runs through the login shell, which reads the startup files first.
pub const TabStart = union(enum) {
    /// A shell by name or path (`fish`, `wsl.exe`), sent as `options.shell`.
    shell: []const u8,
    /// A command line (`npm run dev`), sent as `options.command` `["sh", "-c", line]`: the
    /// server runs it through the login shell, which reads the startup files first.
    command: []const u8,

    pub fn dupe(s: TabStart, gpa: Allocator) Allocator.Error!TabStart {
        return switch (s) {
            .shell => |v| .{ .shell = try gpa.dupe(u8, v) },
            .command => |v| .{ .command = try gpa.dupe(u8, v) },
        };
    }

    pub fn free(s: TabStart, gpa: Allocator) void {
        switch (s) {
            inline else => |v| gpa.free(v),
        }
    }
};

/// An unfocused tab with one temporary tiled anchor. The program exits on its own
/// so a lost connection cannot leave the anchor running indefinitely. `key` is the
/// request's `idempotency_key` (#796).
pub fn newDockTab(gpa: Allocator, session: Id, key: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("idempotency_key", key);
    b.fieldValue("focus", false);
    b.key("layout");
    b.raw(
        \\{"block":{"flavor":"com.superlogical.terminal.shell","label":"Temporary dock anchor",
        \\"options":{"shell":"none","command":["sleep","60"],"exit":{"on_completion":true}}}}
    );
    b.end();
    return b.finish();
}

/// `session.move_window`: put tab `window` before tab `before`; null puts it at the end.
pub fn moveWindow(gpa: Allocator, session: Id, window: Id, before: ?Id) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("window_id", window);
    if (before) |w| b.field("before_window_id", w);
    b.end();
    return b.finish();
}

/// Append an intact window to another session without taking focus there.
pub fn transferWindow(gpa: Allocator, session: Id, window: Id, to: Id) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("window_id", window);
    b.field("to_session_id", to);
    b.end();
    return b.finish();
}

/// `session.move`: put `session` before session `before` in the order every client lists;
/// null puts it at the end. The bootstrap's `event_scope` lets this connection move any
/// session, attached or not (the server answers `conflict` only on a connection that
/// never attached).
pub fn moveSession(gpa: Allocator, session: Id, before: ?Id) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    if (before) |s| b.field("before_session_id", s);
    b.end();
    return b.finish();
}

/// `block.close` which can close the tab if the named block is its last block. Final, as
/// `closeBlock`.
pub fn closeBlockAllowLast(gpa: Allocator, session: Id, block: Id) Allocator.Error![]u8 {
    return blockClose(gpa, session, block, false, CloseHold.none);
}

/// How long the server is asked to keep what a person closed (#631, #793). Revision 33 replaced
/// the boolean hold flag with a duration, which the server reads up to 600 seconds; below it the
/// only field is the boolean one, which always ends at 60 s. Unknown fields are silently ignored.
pub const CloseHold = struct {
    /// The field the negotiated revision has for the hold.
    field: Field,
    /// What the server keeps: the seconds asked for, or the boolean field's 60 s, never more.
    secs: u16,

    pub const Field = enum { none, boolean, seconds };

    /// Nothing is held: the close is final and no undo is offered.
    pub const none: CloseHold = .{ .field = .none, .secs = 0 };

    /// The hold for `seconds` at `revision`; Off (0) and a server below revision 20 hold nothing.
    /// A server that has only the boolean field keeps the close for 60 s: a longer choice is
    /// asked for as that hold and kept no longer, and a shorter one is kept as long as it asked.
    pub fn negotiated(revision: ?i64, seconds: u16) CloseHold {
        const rev = revision orelse return none;
        if (seconds == 0 or rev < undo_close_revision) return none;
        if (rev < 33) return .{ .field = .boolean, .secs = @min(seconds, 60) };
        return .{ .field = .seconds, .secs = seconds };
    }

    pub fn isNone(self: CloseHold) bool {
        return self.field == .none;
    }

    fn write(self: CloseHold, b: *Builder) void {
        switch (self.field) {
            .none => {},
            .boolean => b.fieldValue("undoable", true),
            .seconds => b.fieldValue("undoable_for_secs", self.secs),
        }
    }
};

/// `session.close_window`: the window and every block in it. Final, as `closeBlock`.
pub fn closeWindow(gpa: Allocator, session: Id, window: Id) Allocator.Error![]u8 {
    return windowClose(gpa, session, window, CloseHold.none);
}

pub fn windowClose(gpa: Allocator, session: Id, window: Id, hold: CloseHold) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("window_id", window);
    hold.write(&b);
    b.end();
    return b.finish();
}

/// `session.destroy`: the session and every block in it. Final, as `closeBlock`.
pub fn destroySession(gpa: Allocator, session: Id) Allocator.Error![]u8 {
    return sessionView(gpa, session);
}

/// `session.destroy` of a session the person closed (#631): the server keeps the session,
/// hidden, for an undo.
pub fn sessionDestroy(gpa: Allocator, session: Id, hold: CloseHold) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    hold.write(&b);
    b.end();
    return b.finish();
}

/// `client.undo_close`: an empty object, as the server was asked in the measurement. It
/// goes out on the control connection that sent the close: each connection has its own
/// history of closes, and a new one has none.
pub fn clientUndoClose(gpa: Allocator) Allocator.Error![]u8 {
    return gpa.dupe(u8, "{}");
}

/// What `client.undo_close` brought back: the same session, window and block ids the close
/// took, the block being the window's focused one.
pub const UndoClose = struct { session: Id, window: Id, block: Id };

/// The answer to `client.undo_close` (`UndoClose`); null when it names no one of the three.
/// With nothing to undo the call fails with `not_found` instead of answering.
pub fn undoCloseAnswer(payload: json.Value) ?UndoClose {
    return .{
        .session = model.str(model.get(payload, "session_id")) orelse return null,
        .window = model.str(model.get(payload, "window_id")) orelse return null,
        .block = model.str(model.get(payload, "block_id")) orelse return null,
    };
}

/// Whether a `block_creator.list` answer says the terminal creator gives its blocks `method`
/// (`creators[].api.methods`), as `reset` for Reset Terminal (#647). False for an answer that
/// does not: a server without the method.
pub fn terminalHasMethod(payload: json.Value, method: []const u8) bool {
    for (model.items(model.get(payload, "creators"))) |creator| {
        const name = model.str(model.get(creator, "name")) orelse continue;
        if (!std.mem.eql(u8, name, terminal_creator)) continue;
        const given = model.get(model.get(creator, "api") orelse .null, "methods") orelse return false;
        const named = model.get(given, method) orelse return false;
        return named == .object;
    }
    return false;
}

/// Whether a `block_creator.list` answer lists `creator_name` with no `availability`, which is how
/// the server says a creator cannot be used now, whatever its API lists.
pub fn creatorUsable(payload: json.Value, creator_name: []const u8) bool {
    for (model.items(model.get(payload, "creators"))) |creator| {
        const name = model.str(model.get(creator, "name")) orelse continue;
        if (!std.mem.eql(u8, name, creator_name)) continue;
        return (model.get(creator, "availability") orelse .null) == .null;
    }
    return false;
}

/// The creator whose blocks copy files between the server's machine and this phone, and its
/// one flavor (#1057). A server started with `--no-fs` lists neither.
pub const fs_creator = "com.superlogical.fs";
pub const fs_flavor = "com.superlogical.fs.fs";

/// Whether a `block_creator.list` answer says the server makes `com.superlogical.fs.fs`
/// blocks whose `upload_begin` a client can call (`creators[].api.methods`). False for an
/// answer that does not: a server without the creator (`--no-fs`), or one that says the creator
/// is unavailable, whatever its API lists.
pub fn fsUploadOffered(payload: json.Value) bool {
    for (model.items(model.get(payload, "creators"))) |creator| {
        const name = model.str(model.get(creator, "name")) orelse continue;
        if (!std.mem.eql(u8, name, fs_creator)) continue;
        if ((model.get(creator, "availability") orelse .null) != .null) return false;
        const method = model.get(model.get(model.get(creator, "api") orelse .null, "methods") orelse .null, "upload_begin") orelse return false;
        if (method != .object) return false;
        for (model.items(model.get(creator, "flavors"))) |flavor| {
            const full = model.str(model.get(flavor, "flavor")) orelse continue;
            if (std.mem.eql(u8, full, fs_flavor)) return true;
        }
        return false;
    }
    return false;
}

/// Whether `server.version`'s `platform` is a Linux one, such as `linux_amd64` or
/// `linux_arm64`: the only machines the upload's helper runs on (#1057).
pub fn linuxPlatform(platform: []const u8) bool {
    if (!std.mem.startsWith(u8, platform, "linux")) return false;
    return platform.len == 5 or platform[5] == '_';
}

pub fn focusWindow(gpa: Allocator, session: Id, window: Id) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("window_id", window);
    b.end();
    return b.finish();
}

/// `session.set_label`. An empty label restores the name the server chose for the session.
pub fn setSessionLabel(gpa: Allocator, session: Id, label: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("label", label);
    b.end();
    return b.finish();
}

/// `session.set_window_label`. An empty label restores the default made from the window's
/// ID (`Window 89abcdef`).
pub fn setWindowLabel(gpa: Allocator, session: Id, window: Id, label: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("window_id", window);
    b.field("label", label);
    b.end();
    return b.finish();
}

/// `session.set_block_label`. An empty label restores the default made from the block's ID
/// (`Block 89abcdef`), not the "shell" a terminal block starts with (#665).
pub fn setBlockLabel(gpa: Allocator, session: Id, block: Id, label: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.field("label", label);
    b.end();
    return b.finish();
}

pub const max_composer_text = 64 * 1024 - 13; // room for both paste delimiters, with one byte to spare

fn validateLiteral(text: []const u8, paste: bool) !void {
    const view = std.unicode.Utf8View.init(text) catch return error.ControlCharacter;
    var it = view.iterator();
    while (it.nextCodepoint()) |cp| {
        if (cp == '\n' or cp == '\t') {
            if (!paste) return error.PasteModeRequired;
        } else if (cp < 0x20 or (cp >= 0x7f and cp <= 0x9f)) return error.ControlCharacter;
    }
}

/// One terminal write, with no Enter. The server itself types a completed upload's path,
/// followed by a space, so a text after the files needs no separator of its own.
pub fn composerInput(gpa: Allocator, text: []const u8, paste: bool) ![]u8 {
    if (text.len > max_composer_text) return error.TextTooLarge;
    try validateLiteral(text, paste);
    return std.mem.concat(gpa, u8, &.{ if (paste) "\x1b[200~" else "", text, if (paste) "\x1b[201~" else "" });
}

const paste_start = "\x1b[200~";
const paste_end = "\x1b[201~";

/// True when `text`, typed into a terminal, can do more than be inserted: a line break
/// runs the line in a shell, and any other control character is a key or starts a terminal
/// sequence. A tab is left out: it completes or indents and ends no line.
fn pasteActs(text: []const u8) bool {
    for (text, 0..) |byte, i| {
        if (byte == '\t') continue;
        if (byte < 0x20 or byte == 0x7f) return true;
        // U+0080 to U+009F, the C1 control characters, in UTF-8.
        if (byte == 0xc2 and i + 1 < text.len and text[i + 1] >= 0x80 and text[i + 1] <= 0x9f) return true;
    }
    return false;
}

/// The bytes a paste of `text` writes to a terminal. Caller frees.
/// A terminal with bracketed paste (`bracketed`) gets the text between the two paste marks,
/// so its program takes it as one paste and runs nothing by itself. The end mark is taken
/// out of the text first, so that the text cannot end the paste and type what follows.
/// Without bracketed paste the text arrives as typed keys: a text that acts (`pasteActs`)
/// is `error.NeedsConfirm` unless the user `confirmed` it.
pub fn pasteInput(gpa: Allocator, text: []const u8, bracketed: bool, confirmed: bool) error{ OutOfMemory, NeedsConfirm }![]u8 {
    if (!bracketed) {
        if (!confirmed and pasteActs(text)) return error.NeedsConfirm;
        return gpa.dupe(u8, text);
    }
    var out: std.ArrayList(u8) = try .initCapacity(gpa, paste_start.len + text.len + paste_end.len);
    errdefer out.deinit(gpa);
    out.appendSliceAssumeCapacity(paste_start);
    for (text) |byte| {
        out.appendAssumeCapacity(byte);
        // Looked for after every byte: the bytes around an end mark that was taken out
        // must not join into another one.
        if (std.mem.endsWith(u8, out.items[paste_start.len..], paste_end)) out.items.len -= paste_end.len;
    }
    out.appendSliceAssumeCapacity(paste_end);
    return out.toOwnedSlice(gpa);
}

pub fn validateUploadName(name: []const u8) !void {
    if (name.len == 0 or name.len > 255 or std.mem.findAny(u8, name, "/\\") != null or
        std.mem.eql(u8, name, ".") or std.mem.eql(u8, name, "..")) return error.BadFileName;
    validateLiteral(name, false) catch return error.BadFileName;
}

pub fn uploadBegin(gpa: Allocator, session: Id, block: Id, random: [16]u8, name: []const u8, size: usize) Allocator.Error![]u8 {
    var uuid = random;
    uuid[6] = (uuid[6] & 0x0f) | 0x40;
    uuid[8] = (uuid[8] & 0x3f) | 0x80;
    var ref: [43]u8 = undefined;
    const id = std.fmt.bufPrint(&ref, "upload:{x}-{x}-{x}-{x}-{x}", .{ uuid[0..4], uuid[4..6], uuid[6..8], uuid[8..10], uuid[10..16] }) catch unreachable;
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("args");
    b.begin();
    b.field("ref", id);
    b.field("name", name);
    b.fieldValue("size", size);
    b.end();
    b.end();
    return b.finish();
}

/// `session.new_block` of a `com.superlogical.fs.fs` block on `rex_host` (`onHost`) whose
/// relative paths resolve against `cwd` (`fsUploadOffered`). Detached: no window shows it.
pub fn newFsBlock(gpa: Allocator, session: Id, rex_host: ?Id, cwd: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    onHost(&b, rex_host);
    b.field("flavor", fs_flavor);
    b.field("label", helper_label);
    b.key("options");
    b.begin();
    b.field("working_dir", cwd);
    b.end();
    b.end();
    return b.finish();
}

/// What a block Velo makes for an upload is called, in the session's list of blocks.
pub const helper_label = "Velo upload";

/// `session.new_block` of a detached terminal on `rex_host` (`onHost`) that runs `command`
/// directly, with no shell (`shell` `none`), in `cwd`, and stays open once the program ends so
/// its one answer can be read. Nothing is typed into it and no window shows it.
pub fn newHelper(gpa: Allocator, session: Id, rex_host: ?Id, cwd: []const u8, command: []const []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    onHost(&b, rex_host);
    b.field("flavor", shell_flavor);
    b.field("label", helper_label);
    b.key("options");
    b.begin();
    b.field("shell", "none");
    b.key("command");
    b.beginArray();
    for (command) |argument| b.string(argument);
    b.endArray();
    b.field("cwd", cwd);
    b.fieldValue("login", false);
    b.key("exit");
    b.begin();
    b.fieldValue("on_completion", false);
    b.fieldValue("quick_exit_threshold_ms", 0);
    b.end();
    b.end();
    b.end();
    return b.finish();
}

/// `com.superlogical.fs.upload_begin`: a tar of `entries` regular files and directories with
/// `size` bytes of file content, one top-level entry (`roots` 1), for the existing directory
/// `path`. Its single use ticket goes to `rex.data.bytes.v1` at `/api/data`.
pub fn fsUploadBegin(gpa: Allocator, session: Id, block: Id, random: [16]u8, path: []const u8, entries: usize, size: usize) Allocator.Error![]u8 {
    var uuid = random;
    uuid[6] = (uuid[6] & 0x0f) | 0x40;
    uuid[8] = (uuid[8] & 0x3f) | 0x80;
    var ref: [43]u8 = undefined;
    const id = std.fmt.bufPrint(&ref, "upload:{x}-{x}-{x}-{x}-{x}", .{ uuid[0..4], uuid[4..6], uuid[6..8], uuid[8..10], uuid[10..16] }) catch unreachable;
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("args");
    b.begin();
    b.field("ref", id);
    b.field("path", path);
    b.fieldValue("roots", 1);
    b.fieldValue("entries", entries);
    b.fieldValue("size", size);
    b.end();
    b.end();
    return b.finish();
}

/// `download_begin`: open `path` on the terminal's machine for one `rex.data.bytes.v1` stream.
/// `if_none_match` is the version of a copy already held: the server then sends nothing if it
/// is current.
pub fn downloadBegin(gpa: Allocator, session: Id, block: Id, random: [16]u8, path: []const u8, if_none_match: ?[]const u8) Allocator.Error![]u8 {
    return downloadRequest(gpa, session, block, random, path, if_none_match, false);
}

/// The filesystem block returns a tar, including for a single regular file.
pub fn fsDownloadBegin(gpa: Allocator, session: Id, block: Id, random: [16]u8, path: []const u8) Allocator.Error![]u8 {
    return downloadRequest(gpa, session, block, random, path, null, true);
}

fn downloadRequest(gpa: Allocator, session: Id, block: Id, random: [16]u8, path: []const u8, if_none_match: ?[]const u8, archive: bool) Allocator.Error![]u8 {
    var uuid = random;
    uuid[6] = (uuid[6] & 0x0f) | 0x40;
    uuid[8] = (uuid[8] & 0x3f) | 0x80;
    var ref: [45]u8 = undefined;
    const id = std.fmt.bufPrint(&ref, "download:{x}-{x}-{x}-{x}-{x}", .{ uuid[0..4], uuid[4..6], uuid[6..8], uuid[8..10], uuid[10..16] }) catch unreachable;
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("args");
    b.begin();
    b.field("ref", id);
    if (archive) {
        b.key("paths");
        b.beginArray();
        b.string(path);
        b.endArray();
        b.fieldValue("recursive", true);
    } else {
        b.field("path", path);
        if (if_none_match) |version| b.field("if_none_match", version);
    }
    b.end();
    b.end();
    return b.finish();
}

/// One wheel notch at zero-based terminal coordinates. Rex encodes the event for the PTY.
pub fn wheel(gpa: Allocator, session: Id, block: Id, x: u16, y: u16, delta_y: i8) Allocator.Error![]u8 {
    return json.Stringify.valueAlloc(gpa, .{
        .session_id = session,
        .block_id = block,
        .event = .{ .type = "wheel", .payload = .{ .x = x, .y = y, .delta_y = delta_y } },
    }, .{});
}

/// `block.event` mouse: a button `action` ("press" or "release") at a cell. The server encodes it
/// for the mouse mode the terminal's program turned on.
pub fn mouse(gpa: Allocator, session: Id, block: Id, action: []const u8, x: u16, y: u16) Allocator.Error![]u8 {
    return json.Stringify.valueAlloc(gpa, .{
        .session_id = session,
        .block_id = block,
        .event = .{ .type = "mouse", .payload = .{ .action = action, .button = "left", .x = x, .y = y } },
    }, .{});
}

/// A key as `client.key` names it (#1220): `key` is the physical key after its W3C
/// KeyboardEvent code in snake_case (`key_a`, `arrow_down`), `mods` the modifiers held and
/// `consumed_mods` those the layout used for `text`, each joined with `+` in the server's order,
/// `unshifted_codepoint` what the key types without shift (0 for none), and `action` one of
/// `press`, `release` or `repeat`.
pub const BlockKey = struct {
    key: []const u8,
    mods: []const u8,
    consumed_mods: []const u8,
    text: []const u8,
    unshifted_codepoint: u21,
    composing: bool,
    action: []const u8,
};

/// `block.event` key (#1220): a key straight to a block of another creator, with every field
/// `client.key` takes, in its order. Lua key bindings never see it, as they never see a key
/// written to a terminal.
pub fn blockKey(gpa: Allocator, session: Id, block: Id, key: BlockKey) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("event");
    b.begin();
    b.field("type", "key");
    b.key("payload");
    b.begin();
    b.field("key", key.key);
    b.field("mods", key.mods);
    b.field("consumed_mods", key.consumed_mods);
    b.field("text", key.text);
    b.fieldValue("unshifted_codepoint", key.unshifted_codepoint);
    b.fieldValue("composing", key.composing);
    b.field("action", key.action);
    b.end();
    b.end();
    b.end();
    return b.finish();
}

/// `block.event` paste (#1220): `text` as it is. The server frames it for the block's program,
/// so it is never wrapped in paste marks here.
pub fn blockPaste(gpa: Allocator, session: Id, block: Id, text: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("event");
    b.begin();
    b.field("type", "paste");
    b.key("payload");
    b.begin();
    b.field("text", text);
    b.end();
    b.end();
    b.end();
    return b.finish();
}

/// `block.event` focus (#1220): the block got the focus (`in`) or lost it.
pub fn blockFocus(gpa: Allocator, session: Id, block: Id, in: bool) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("event");
    b.begin();
    b.field("type", "focus");
    b.key("payload");
    b.begin();
    b.field("action", if (in) "in" else "out");
    b.end();
    b.end();
    b.end();
    return b.finish();
}

/// `com.superlogical.terminal.write`: block methods take their own arguments under `args`.
pub fn terminalWrite(gpa: Allocator, session: Id, block: Id, data: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("args");
    b.begin();
    b.field("data", data);
    b.end();
    b.end();
    return b.finish();
}

/// `com.superlogical.terminal.input` (revision 35, #797): `input`, the bytes `composerInput`
/// makes, and Return in one write the server makes, so no other input can land between them.
/// The bytes are one `text` part, sent as `terminal.write` sends them, paste marks and all;
/// Return is a `key` part, which the server encodes for the program's keyboard modes. No
/// text sends Return alone. The server's `paste` part is not used: a terminal without
/// bracketed paste gets each line break of a paste as a Return, where the composer refuses
/// such a text.
pub fn terminalInput(gpa: Allocator, session: Id, block: Id, input: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("args");
    b.begin();
    b.key("parts");
    b.beginArray();
    if (input.len > 0) {
        b.begin();
        b.field("text", input);
        b.end();
    }
    b.begin();
    b.field("key", "enter");
    b.end();
    b.endArray();
    b.end();
    b.end();
    return b.finish();
}

/// `session.own_block` in mode `take`: the caller owns `block` at once, so the terminal
/// takes the caller's size.
pub fn ownBlock(gpa: Allocator, session: Id, block: Id) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.key("block_ids");
    b.beginArray();
    b.string(block);
    b.endArray();
    b.field("mode", "take");
    b.end();
    return b.finish();
}

/// `session.disown_block` of `blocks`: this client owns them no more and leaves the line
/// for each, so that none passes to it when its owner leaves. The attachment stays.
pub fn disownBlocks(gpa: Allocator, session: Id, blocks: []const Id) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.key("block_ids");
    b.beginArray();
    for (blocks) |block| b.string(block);
    b.endArray();
    b.end();
    return b.finish();
}

/// `com.superlogical.terminal.resize`: the size this client wants for the terminal, with
/// the size of one of its cells in px. The server takes 1 to 65535 for each.
pub fn terminalResize(gpa: Allocator, session: Id, block: Id, cols: u16, rows: u16, cell_w_px: u16, cell_h_px: u16) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("args");
    b.begin();
    b.fieldValue("columns", @max(cols, 1));
    b.fieldValue("rows", @max(rows, 1));
    b.fieldValue("cell_width_px", @max(cell_w_px, 1));
    b.fieldValue("cell_height_px", @max(cell_h_px, 1));
    b.end();
    b.end();
    return b.finish();
}

/// `block.method` with `resize` (#1388): what `terminalResize` asks of Rex's own terminal, of a block of another creator.
pub fn blockResize(gpa: Allocator, session: Id, block: Id, cols: u16, rows: u16, cell_w_px: u16, cell_h_px: u16) Allocator.Error![]u8 {
    return json.Stringify.valueAlloc(gpa, .{ .session_id = session, .block_id = block, .method = "resize", .args = .{
        .columns = @max(cols, 1),
        .rows = @max(rows, 1),
        .cell_width_px = @max(cell_w_px, 1),
        .cell_height_px = @max(cell_h_px, 1),
    } }, .{});
}

/// `com.superlogical.terminal.set_theme`: replaces the terminal's default colors. They apply
/// at once if the caller owns the block or no client does, and otherwise when the caller
/// becomes the owner. `args_json` is what [`themeArgs`] wrote (#1158).
pub fn terminalSetTheme(gpa: Allocator, session: Id, block: Id, args_json: []const u8) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("args");
    b.raw(args_json);
    b.end();
    return b.finish();
}

/// A change to one of the 256 palette colors: its index and its RGB.
pub const PaletteChange = struct { u8, [3]u8 };

/// The `args` of `com.superlogical.terminal.set_theme` (#1158): each default color only when
/// it is given, as `#RRGGBB`; `palette` lists `changes` as `index=#RRGGBB`, and is left out
/// when there are none; `light` says whether `scheme` is `light` or `dark`, and null leaves it
/// out, so the terminal decides from the background. `{}` is every built-in color.
pub fn themeArgs(gpa: Allocator, foreground: ?[3]u8, background: ?[3]u8, cursor: ?[3]u8, changes: []const PaletteChange, light: ?bool) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    var color: [7]u8 = undefined;
    var entry: [11]u8 = undefined;
    b.begin();
    if (foreground) |c| b.field("foreground", hexColor(&color, c));
    if (background) |c| b.field("background", hexColor(&color, c));
    if (cursor) |c| b.field("cursor", hexColor(&color, c));
    if (changes.len > 0) {
        b.key("palette");
        b.beginArray();
        for (changes) |change| b.string(paletteChange(&entry, change));
        b.endArray();
    }
    if (light) |is_light| b.field("scheme", if (is_light) "light" else "dark");
    b.end();
    return b.finish();
}

/// `#RRGGBB` in `buf`.
fn hexColor(buf: *[7]u8, color: [3]u8) []const u8 {
    return std.fmt.bufPrint(buf, "#{x:0>2}{x:0>2}{x:0>2}", .{ color[0], color[1], color[2] }) catch unreachable;
}

/// `index=#RRGGBB` in `buf`.
fn paletteChange(buf: *[11]u8, change: PaletteChange) []const u8 {
    var color: [7]u8 = undefined;
    return std.fmt.bufPrint(buf, "{d}={s}", .{ change[0], hexColor(&color, change[1]) }) catch unreachable;
}

/// A block method that takes no arguments of its own, such as
/// `com.superlogical.terminal.process`.
pub fn blockCall(gpa: Allocator, session: Id, block: Id) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.end();
    return b.finish();
}

/// A block method called with `args`, a JSON object, or with none.
pub fn blockMethod(gpa: Allocator, session: Id, block: Id, args: ?json.Value) Allocator.Error![]u8 {
    return json.Stringify.valueAlloc(gpa, .{ .session_id = session, .block_id = block, .args = args }, .{ .emit_null_optional_fields = false });
}

/// `com.superlogical.terminal.clipboard_read` of the copy `id`, from the UTF-8 byte `offset`.
pub fn clipboardRead(gpa: Allocator, session: Id, block: Id, id: i64, offset: usize) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("args");
    b.begin();
    b.fieldValue("id", id);
    b.fieldValue("offset", offset);
    b.end();
    b.end();
    return b.finish();
}
pub const ReplyError = struct { code: []const u8, message: []const u8 };

/// `client.reply` to the `client_perform_requested` event `call`: the action returned nothing
/// (`"result":null`), or it was not performed, with the code (`not_supported`, `refused`,
/// `internal`) and the reason the asking client reads.
/// `client.reply` for `call`: performed, with `result` in the reply's result (a list's
/// answer, #804; `null` when the action answers nothing), or why not.
pub fn clientReplyValue(gpa: Allocator, call: []const u8, result: json.Value, failure: ?ReplyError) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("call_id", call);
    if (failure) |f| {
        b.key("error");
        b.begin();
        b.field("code", f.code);
        b.field("message", f.message);
        b.end();
    } else if (result == .null) {
        b.fieldValue("result", null);
    } else {
        b.key("result");
        const jw = b.out() orelse return error.OutOfMemory;
        jw.write(result) catch return error.OutOfMemory;
    }
    b.end();
    return b.finish();
}

pub fn clientReply(gpa: Allocator, call: []const u8, failure: ?ReplyError) Allocator.Error![]u8 {
    return clientReplyValue(gpa, call, .null, failure);
}

/// The answer to a `client_prompt_requested` question (#657), as `client.reply`'s `result` holds it.
pub const PromptResult = union(enum) {
    /// Typed text: an `input` question, or a `pick` that allows other text.
    text: []const u8,
    /// The chosen items of a `pick`, in the order the question listed them.
    ids: []const []const u8,
    /// The person closed the question.
    cancelled,
};

/// `client.reply` to the `client_prompt_requested` event `call`: `{"result":{"text":…}}`,
/// `{"result":{"ids":[…]}}` or `{"result":{"cancelled":true}}`.
pub fn clientPromptReply(gpa: Allocator, call: []const u8, result: PromptResult) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("call_id", call);
    b.key("result");
    b.begin();
    switch (result) {
        .text => |text| b.field("text", text),
        .ids => |ids| {
            b.key("ids");
            b.beginArray();
            for (ids) |id| b.string(id);
            b.endArray();
        },
        .cancelled => b.fieldValue("cancelled", true),
    }
    b.end();
    b.end();
    return b.finish();
}

/// Which of a terminal's text `terminalFormat` asks for.
pub const FormatArea = enum {
    /// The scrollback and the screen.
    all,
    /// The live screen only (`area` from the top left of `active`). A server below revision
    /// 37 ignores `area` and answers with all of the text (#624).
    live_screen,
};

/// `com.superlogical.terminal.format` of the terminal's text in `area`, spaces at the ends of
/// lines removed. With more than `max_bytes` of it the answer holds its start and names the
/// rest (`id`, `total`) for `terminalBlobRead`.
pub fn terminalFormat(gpa: Allocator, session: Id, block: Id, max_bytes: u32, area: FormatArea) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("args");
    b.begin();
    b.fieldValue("trim", true);
    b.fieldValue("max_bytes", max_bytes);
    if (area == .live_screen) {
        b.key("area");
        b.begin();
        b.key("from");
        b.begin();
        b.field("tag", "active");
        b.fieldValue("x", 0);
        b.fieldValue("y", 0);
        b.end();
        b.end();
    }
    b.end();
    b.end();
    return b.finish();
}

/// `com.superlogical.terminal.format` of a helper's text: its scrollback and screen as
/// plain text, line ends trimmed and wrapped lines joined, up to `max_bytes` of it. The
/// helper's one answer line comes back whole, however narrow the terminal.
pub fn helperFormat(gpa: Allocator, session: Id, block: Id, max_bytes: u32) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("args");
    b.begin();
    b.field("format", "text");
    b.fieldValue("trim", true);
    b.fieldValue("unwrap", true);
    b.fieldValue("max_bytes", max_bytes);
    b.end();
    b.end();
    return b.finish();
}

/// `com.superlogical.terminal.blob_read`: up to `max_bytes` of the result `id` (of a
/// `terminalFormat`), from byte `offset` of it.
pub fn terminalBlobRead(gpa: Allocator, session: Id, block: Id, id: i64, offset: i64, max_bytes: u32) Allocator.Error![]u8 {
    var b: Builder = .init(gpa);
    defer b.deinit();
    b.begin();
    b.field("session_id", session);
    b.field("block_id", block);
    b.key("args");
    b.begin();
    b.fieldValue("id", id);
    b.fieldValue("offset", offset);
    b.fieldValue("max_bytes", max_bytes);
    b.end();
    b.end();
    return b.finish();
}

/// A port a program in a terminal listens on, as the app reads a `ports` answer: its number, the
/// address it is bound to as the server wrote it, the loopback host a forward of it connects to
/// (`target`, [loopbackTarget]), and the program that holds it (`processName`), "" when none is
/// named for its pid.
pub const ListeningPort = struct { port: u16, address: []const u8 = "", target: []const u8 = "", process: []const u8 = "" };

/// What a `com.superlogical.terminal.ports` answer says of a terminal. `status` is `ok` when the
/// server looked at every program of the terminal, `unsupported` when it cannot list ports for
/// this terminal (an operating system it has no scanner for, a terminal that started no program
/// or whose program exited), and `partial` when the list may miss a port: the server says so, it
/// left entries out of a reply that did not fit in one message, or it used a word Velo does not
/// know, which its notes say to read as `partial`. `ports` holds at most [listed_ports_max]
/// endpoints in the server's order; `total` counts every one of them.
pub const PortsAnswer = struct { status: []const u8, ports: []const ListeningPort, total: usize = 0 };

/// The endpoints an answer hands the app at most. The picker lists them as rows over its field: a
/// long list would take long to draw and to read, and push the field away. The rest are counted.
pub const listed_ports_max = 8;

/// How a port's process is named, by the server's own rule for a `ports` reply: the first of its
/// `script`, `argv0` and `name` that is there, as the last part of its path. (`name` alone shows
/// Vite, Next and Rails as `node` or `ruby`.) "" for a process that names none of them.
fn processName(process: json.Value) []const u8 {
    for ([_][]const u8{ "script", "argv0", "name" }) |field| {
        const value = model.str(model.get(process, field)) orelse continue;
        const name = if (std.mem.lastIndexOfAny(u8, value, "/\\")) |i| value[i + 1 ..] else value;
        if (name.len > 0) return name;
    }
    return "";
}

/// `ok` and `unsupported` as the server wrote them; `partial` for `partial`, for a word Velo does
/// not know, and for none (an unknown one is read as `partial`, by the server's notes).
fn portsStatus(status: ?[]const u8) []const u8 {
    const word = status orelse return "partial";
    if (std.mem.eql(u8, word, "ok") or std.mem.eql(u8, word, "unsupported")) return word;
    return "partial";
}

/// The loopback host a tunnel connects to for a listener bound to `address`: the address itself when
/// it is one Velo's links already forward to (`127.…` and `::1`: `isLoopbackHost` in
/// `term/Links.zig`), the loopback of its family when it is a wildcard (`0.0.0.0` is `127.0.0.1`,
/// `::` is `::1`), and null for any other bind, which no supported target reaches: a forward is
/// not widened to it.
fn loopbackTarget(address: []const u8) ?[]const u8 {
    if (std.mem.eql(u8, address, "0.0.0.0")) return "127.0.0.1";
    if (std.mem.eql(u8, address, "::") or std.mem.eql(u8, address, "::1")) return "::1";
    if (!std.mem.startsWith(u8, address, "127.")) return null;
    _ = std.Io.net.Ip4Address.parse(address, 0) catch return null;
    return address;
}

/// The `com.superlogical.terminal.ports` answer `payload`, read defensively ([PortsAnswer]).
/// An entry is listed when it names a port of 1 to 65535, the protocol `tcp` (which a tunnel relays
/// alone: the server's notes say to skip one it does not know) and an address a forward can reach
/// ([loopbackTarget]); its `address` is the original bind. Duplicate routes are offered only
/// when the owner is unambiguous. Distinct loopback addresses remain distinct endpoints.
/// Each port comes with the process its `pid` names in `processes`; a missing `processes`, a pid
/// with no process and a port with no pid leave it with no program. At most [listed_ports_max] are
/// returned and `total` counts them all. Fields Velo does not read change nothing. Everything
/// returned lives in `arena`.
pub fn portsAnswer(arena: Allocator, payload: ?json.Value) PortsAnswer {
    const root = payload orelse json.Value.null;
    // A missing listener could own the very loopback address a reported wildcard would dial.
    const truncated = if (model.get(root, "truncated")) |value| model.boolean(value) orelse true else false;
    const status = if (truncated) "partial" else portsStatus(model.str(model.get(root, "status")));
    if (!std.mem.eql(u8, status, "ok")) return .{ .status = status, .ports = &.{} };
    const listeners = model.items(model.get(root, "ports"));
    const processes = model.items(model.get(root, "processes"));
    // Do not scan an arbitrary inventory, or offer a prefix without checking later collisions.
    if (listeners.len > 4096 or processes.len > 4096) return .{ .status = "partial", .ports = &.{} };
    var names: std.AutoHashMapUnmanaged(i64, []const u8) = .empty;
    for (processes) |process| {
        const pid = model.int(model.get(process, "pid")) orelse continue;
        const named = names.getOrPut(arena, pid) catch break;
        if (!named.found_existing) named.value_ptr.* = processName(process);
    }
    const Route = struct { row: ListeningPort, pid: ?i64, ambiguous: bool = false };
    var routes: std.StringArrayHashMapUnmanaged(Route) = .empty;
    var ports: std.ArrayList(ListeningPort) = .empty;
    for (listeners) |entry| {
        const number = model.int(model.get(entry, "port")) orelse continue;
        const protocol = model.str(model.get(entry, "protocol")) orelse continue;
        const bound = model.str(model.get(entry, "address")) orelse continue;
        if (number < 1 or number > 65535 or !std.mem.eql(u8, protocol, "tcp")) continue;
        const port: u16 = @intCast(number);
        const target = loopbackTarget(bound) orelse continue;
        // One endpoint, named by the host a forward connects to and the port.
        var key: [32]u8 = undefined;
        const endpoint = std.fmt.bufPrint(&key, "{s}:{d}", .{ target, port }) catch unreachable;
        const pid = model.int(model.get(entry, "pid"));
        const kept = routes.getOrPut(arena, endpoint) catch return .{ .status = "partial", .ports = &.{} };
        if (kept.found_existing) {
            if (pid == null or pid != kept.value_ptr.pid) kept.value_ptr.ambiguous = true;
        } else {
            kept.key_ptr.* = arena.dupe(u8, endpoint) catch return .{ .status = "partial", .ports = &.{} };
            const name = if (pid) |id| names.get(id) orelse "" else "";
            kept.value_ptr.* = .{ .pid = pid, .row = .{ .port = port, .address = bound, .target = target, .process = if (name.len <= 256) name else "" } };
        }
    }
    var total: usize = 0;
    for (routes.values()) |route| {
        if (route.ambiguous) continue;
        total += 1;
        if (ports.items.len < listed_ports_max) ports.append(arena, route.row) catch break;
    }
    return .{ .status = "ok", .ports = ports.items, .total = total };
}

/// The shell starts in `cwd` when it is given. The server takes an absolute path only: it
/// does not expand `~`, and any other path, or one to no folder, starts the shell in the home
/// directory (measured on 1.0.1 and 1.1.0-preview.3, #1335). With `start` the block runs that
/// shell or command line ([TabStart]) in place of the default one.
///
/// With `rex_host` the shell is one of that host, and `cwd` a folder there. The API page names
/// `host` for `session.new_block` alone, but a layout's block takes it too: measured with two
/// servers on 1.0.2-snapshot.3443 (revision 52) and 1.1.0-preview.3 (revision 65), for a tab, a
/// split and a floating layer (#1343). A host the server does not reach refuses the request with
/// `conflict`, and nothing is made.
fn shellLayout(b: *Builder, rex_host: ?Id, cwd: ?[]const u8, start: ?TabStart) void {
    b.begin();
    b.key("block");
    b.begin();
    b.field("flavor", shell_flavor);
    onHost(b, rex_host);
    if (cwd != null or start != null) {
        b.key("options");
        b.begin();
        if (cwd) |dir| b.field("cwd", dir);
        if (start) |s| switch (s) {
            .shell => |name| b.field("shell", name),
            .command => |line| {
                b.key("command");
                b.beginArray();
                b.string("sh");
                b.string("-c");
                b.string(line);
                b.endArray();
            },
        };
        b.end();
    }
    b.end();
    b.end();
}

/// Whether `payload`, a request made here, holds a `shellLayout` on another host. A text in it cannot
/// look like one: its quotes are written escaped.
pub fn shellOnHost(payload: []const u8) bool {
    return std.mem.find(u8, payload, "\"flavor\":\"" ++ shell_flavor ++ "\",\"host\":") != null;
}

/// JSON object writer over an allocating buffer. Writes can only fail by running out of
/// memory; the first failure turns every later call into a no-op and `finish` reports it.
const Builder = struct {
    aw: std.Io.Writer.Allocating,
    jw: json.Stringify = undefined,
    bound: bool = false,
    failed: bool = false,

    fn init(gpa: Allocator) Builder {
        return .{ .aw = .init(gpa) };
    }

    fn deinit(b: *Builder) void {
        b.aw.deinit();
    }

    /// The Stringify, or null after a failure. It points at `aw`, so it is bound on first
    /// use, when the Builder has its final address.
    fn out(b: *Builder) ?*json.Stringify {
        if (b.failed) return null;
        if (!b.bound) {
            b.jw = .{ .writer = &b.aw.writer };
            b.bound = true;
        }
        return &b.jw;
    }

    fn begin(b: *Builder) void {
        const jw = b.out() orelse return;
        jw.beginObject() catch b.fail();
    }
    fn end(b: *Builder) void {
        const jw = b.out() orelse return;
        jw.endObject() catch b.fail();
    }
    fn beginArray(b: *Builder) void {
        const jw = b.out() orelse return;
        jw.beginArray() catch b.fail();
    }
    fn endArray(b: *Builder) void {
        const jw = b.out() orelse return;
        jw.endArray() catch b.fail();
    }
    fn key(b: *Builder, name: []const u8) void {
        const jw = b.out() orelse return;
        jw.objectField(name) catch b.fail();
    }
    fn string(b: *Builder, s: []const u8) void {
        const jw = b.out() orelse return;
        model.writeString(jw, s) catch b.fail();
    }
    fn field(b: *Builder, name: []const u8, s: []const u8) void {
        b.key(name);
        b.string(s);
    }
    fn fieldValue(b: *Builder, name: []const u8, v: anytype) void {
        b.key(name);
        const jw = b.out() orelse return;
        jw.write(v) catch b.fail();
    }
    /// A number as its shortest decimal that reads back the same (0.15, never 1.5e-1).
    fn number(b: *Builder, v: f64) void {
        const jw = b.out() orelse return;
        jw.print("{d}", .{v}) catch b.fail();
    }
    /// A complete JSON value, written as is.
    fn raw(b: *Builder, text: []const u8) void {
        const jw = b.out() orelse return;
        jw.beginWriteRaw() catch return b.fail();
        jw.writer.writeAll(text) catch return b.fail();
        jw.endWriteRaw();
    }
    fn fail(b: *Builder) void {
        b.failed = true;
    }
    fn finish(b: *Builder) Allocator.Error![]u8 {
        if (b.failed) return error.OutOfMemory;
        return b.aw.toOwnedSlice();
    }
};

/// Longest prefix of `s` of at most `max` bytes that does not cut a UTF-8 sequence.
fn utf8Prefix(s: []const u8, max: usize) []const u8 {
    if (s.len <= max) return s;
    var n = max;
    while (n > 0 and (s[n] & 0xC0) == 0x80) n -= 1;
    return s[0..n];
}

// --- data connection handshake --------------------------------------------------------

pub const data_hello: u8 = 0x01;
pub const data_resume: u8 = 0x02;
pub const data_welcome: u8 = 0x81;
pub const data_reject: u8 = 0x82;
/// REJECT reason: this client has a connection to that data source of the block already, and
/// a client has one at a time. The server lets go of one that dropped only once it notices.
pub const reject_busy: u8 = 0x02;

/// HELLO: 0x01 then the 16 ticket bytes (`ticket_b64url` is 22 base64url characters).
pub fn dataHello(ticket_b64url: []const u8, out: *[17]u8) error{InvalidTicket}!void {
    const dec = std.base64.url_safe_no_pad.Decoder;
    const n = dec.calcSizeForSlice(ticket_b64url) catch return error.InvalidTicket;
    if (n != 16) return error.InvalidTicket;
    out[0] = data_hello;
    dec.decode(out[1..], ticket_b64url) catch return error.InvalidTicket;
}

/// RESUME: 0x02, the latest reconnect token, then the stream bytes received so far (u64 LE).
pub fn dataResume(token: [16]u8, consumed: u64, out: *[25]u8) void {
    out[0] = data_resume;
    out[1..17].* = token;
    std.mem.writeInt(u64, out[17..25], consumed, .little);
}

pub const DataWelcome = struct { token: [16]u8, resume_ms: u32, nonce: u64 };
pub const DataHandshake = union(enum) { welcome: DataWelcome, reject: u8, invalid };

/// The server's answer to HELLO/RESUME: WELCOME is exactly 32 bytes (0x81, token, 3 zero
/// bytes, resume window u32 LE, nonzero channel nonce u64 LE); REJECT is 0x82 + reason.
pub fn parseDataHandshake(bytes: []const u8) DataHandshake {
    if (bytes.len == 0) return .invalid;
    switch (bytes[0]) {
        data_welcome => {
            if (bytes.len != 32) return .invalid;
            const nonce = std.mem.readInt(u64, bytes[24..32], .little);
            if (nonce == 0) return .invalid;
            return .{ .welcome = .{
                .token = bytes[1..17].*,
                .resume_ms = std.mem.readInt(u32, bytes[20..24], .little),
                .nonce = nonce,
            } };
        },
        data_reject => return if (bytes.len >= 2) .{ .reject = bytes[1] } else .invalid,
        else => return .invalid,
    }
}

// --- user intents ---------------------------------------------------------------------

/// User intent from Kotlin (`VeloCore.command` JSON).
pub const Intent = union(enum) {
    pane_watches: json.Value,
    /// Show the minimized pane `block`; `focus` raises its layer (false: no pane takes focus).
    restore_pane: struct { session: Id, window: Id, block: Id, focus: bool },
    /// Stash `block` of the selected session: minimize its floating layer, or float it first.
    minimize_pane: Id,
    /// Minimize every floating layer of tab `window` of the selected session, or show every
    /// minimized one.
    minimize_floating: struct { window: Id, minimize: bool },
    /// Move the floating layer `layer` of the selected session to (`x`, `y`), fractions of its
    /// window; its size stays (#567).
    move_layer: struct { layer: Id, x: f64, y: f64 },
    /// Give the floating layer `layer` of the selected session the size (`w`, `h`), fractions of
    /// its window; its place stays (#571).
    resize_layer: struct { layer: Id, w: f64, h: f64 },
    resize_pane: SplitResize,
    /// Give every tiled pane of tab `window` of the selected session the same area (#324).
    balance_splits: Id,
    split: struct { block: Id, direction: SplitDirection },
    /// Float `block` of the selected session: at the usual place, or with its box starting
    /// at `at` (x, y), fractions of its window, where a finger let go of it (#573).
    float: struct { block: Id, at: ?[2]f64 },
    dock: Id,
    /// Move `block` to the `direction` side of the tiled block `anchor`, in any tab of the
    /// selected session. `direction` is the server's structure, not the screen's.
    move_pane: struct { block: Id, anchor: Id, direction: SplitDirection },
    /// Swap two blocks placed in tabs of the selected session.
    swap_panes: struct { block: Id, other: Id },
    /// Move `block` out to a new tab at the end (also op `restoreInNewTab`).
    move_to_new_tab: Id,
    undo_move: UndoMove,
    zoom: Id,
    unzoom: Id,
    close: Id,
    close_last_pane: model.PaneAddress,
    /// Close every pane of tab `window` of `session` but `block`, minimized ones too (#663).
    close_other_panes: model.PaneAddress,
    focus: Id,
    /// `tag`: the number the app sent the intent with, which its answer names again (`Host.onCreated`).
    new_session: struct { label: ?[]const u8, tag: ?i64 },
    /// A new tab in `session`; null is the selected session. `tag` as for `new_session`.
    /// `start` runs a saved shell or command line in it (#672); null runs the host's default shell.
    new_window: struct { session: ?Id, tag: ?i64, start: ?TabStart = null },
    /// A shell in a new floating layer of the selected session, in the tab of pane `block`
    /// and started where it is; null is the active tab's focused pane (#664).
    new_floating: ?Id,
    /// Show tab `window` of `session`; null is the selected session.
    select_window: struct { session: ?Id, window: Id },
    close_window: struct { session: Id, window: Id },
    /// Close every tab of `session` but `window` (#663).
    close_other_windows: struct { session: Id, window: Id },
    /// Put tab `window` of `session` before tab `before`; null puts it at the end.
    move_window: struct { session: Id, window: Id, before: ?Id },
    transfer_window: struct { session: Id, window: Id, to: Id },
    close_session: Id,
    /// Ask the server for the last close a person made on this connection back (#631).
    undo_close: u64,
    rename_session: struct { session: Id, label: []const u8 },
    rename_window: struct { session: Id, window: Id, label: []const u8 },
    /// Name the pane `block` of `session`; an empty label gives its naming back to its terminal (#665).
    rename_block: struct { session: Id, block: Id, label: []const u8 },
    send_text: struct { block: Id, text: []const u8 },
    /// Write `text` to the terminal `block` of `session`, whichever session is selected or
    /// none (parked), once the server says its program status still holds `expect`.
    pane_write: PaneWrite,
    /// Read the last lines of the text of the terminal `block` of `session`, whichever
    /// session is selected or none (parked).
    pane_screen: PaneScreen,
    /// The clipboard's text for a terminal; `confirmed` when the user was asked and said yes.
    paste: struct { block: Id, text: []const u8, confirmed: bool },
    /// The pinch on this pane ended: its terminal fits the pane again.
    fit: Id,
    /// A finger went down on this pane.
    touch: Id,
    clear_terminal: Id,
    /// Ask the server to reset the terminal `block` of the selected session (#647).
    reset_terminal: Id,
    /// Do one of the things the block `block` of another creator listed (`Core.blockActions`): call
    /// its method `method`, the full name, with `args` (#1388).
    block_action: struct { block: Id, method: []const u8, args: ?json.Value },
    setting: struct { key: []const u8, value: json.Value },
    /// Show no session: the panes and their streams go; every attachment and the control
    /// connection stay.
    park,
    /// Show a session again after a `park`, preferring this id when it is still listed.
    resume_session: ?[]const u8,
    /// The label prefix of the sessions that exist for this core; "" is no fence.
    fence: []const u8,
    /// Put `session` before session `before` in the server's order; null puts it at the end.
    move_session: struct { session: Id, before: ?Id },
    /// The app's answer to the `client.url.open` request `call` (`UrlOpen.outcome`).
    url_opened: struct { call: []const u8, outcome: []const u8, detail: []const u8 },
    /// The app's answer to a request of another action it performs (`session.select`, the
    /// keyboard, the tabs, the places, the scrolls, the shells, a host's disconnection;
    /// `Actions.outcome`). A list's answer (`client.shells.list`) rides in `result`, which the
    /// core puts in the reply's result (#804).
    action_performed: struct { call: []const u8, outcome: []const u8, detail: []const u8, result: json.Value },
    /// The person's answer to the question `call` (#657): `answer` is `{"text"}`, `{"ids"}` or
    /// `{"cancelled":true}`, and the core checks it against the question (`Prompt.reply`).
    prompt_answered: struct { call: []const u8, answer: json.Value },
    /// The app does not show the question `call`, as when no workspace is on the phone's
    /// screen: the core answers it `not_supported`, which takes only this phone out of it.
    /// `busy`: the phone shows another remote's question, which a new one does not replace.
    prompt_declined: struct { call: []const u8, busy: bool },
    /// The app shows no pane's ports any more: a pane it asked for (`Core.panePorts`) is not
    /// followed from now on, so its `ports_changed` asks for nothing (#799).
    ports_unfollow,
    unknown,
};

/// Intent `undoMove`: the exact inverse of the last pane move, which the app worked out from
/// the layout before that move.
pub const UndoMove = union(enum) {
    /// Swap the same two blocks again.
    swap: struct { block: Id, other: Id },
    /// Move `block` back beside its old sibling `anchor`, with the old split's ratio.
    beside: struct { block: Id, anchor: Id, direction: SplitDirection, ratio: f64 },
    /// Move `block` out to a new tab again, because the move closed its old tab. `label`
    /// names the tab (null keeps the server's name); the tab goes before tab `before`
    /// (null is the end).
    retab: struct { block: Id, label: ?[]const u8, before: ?Id },
};

/// ops: restorePane{session,window,block,focus?}, minimizePane{block}, minimizeFloating{window,minimize},
/// moveLayer{layer,x,y}, resizeLayer{layer,w,h},
/// split{block,dir:"left"|"right"|"above"|"below"}, float{block,x?,y?}, dock, zoom, unzoom, close,
/// focus, fit, touch, clearTerminal, resetTerminal (each {block}), movePane{block,anchor,dir:"left"|"right"|"above"|"below"},
/// swapPanes{block,other}, moveToNewTab{block} (alias restoreInNewTab{block}),
/// undoMove{kind:"swap",block,other} | undoMove{kind:"beside",block,anchor,dir,ratio} |
/// undoMove{kind:"retab",block,label?,before?}, newWindow{session?,tag?,shell?|command?}, newFloating{block?}, newSession{label?,tag?},
/// selectWindow{session?,window}, closeWindow{session,window}, moveWindow{session,window,before?},
/// closeSession{session}, undoClose{request},
/// closeLastPane{session,window,block}, closeOtherTabs{session,window},
/// closeOtherPanes{session,window,block},
/// renameSession{session,label}, renameWindow{session,window,label}, renameBlock{session,block,label},
/// sendText{block,text}, paste{block,text,confirmed?}, setting{key,value},
/// paneWrite{tag,session,block,text,expect:{id,kind?,updatedAt?}}, paneScreen{tag,session,block},
/// park, resumeSession{session?}, fence{prefix?},
/// moveSession{session,before?}, urlOpened{call,outcome,detail?}, actionPerformed{call,outcome,detail?,result?},
/// promptAnswered{call,answer:{text}|{ids}|{cancelled}}, promptDeclined{call,busy?},
/// portsUnfollow, blockAction{block,method,args?}.
/// An unknown op, or one missing a field, is `.unknown`, and so is a newWindow with both
/// `shell` and `command` or with one that is blank, an undoMove beside with a
/// ratio outside (0, 1), a moveLayer to an x or y that is not finite, a float with one of x
/// and y or with one that is not finite, and a resizeLayer to a
/// w or h that is not finite or not above 0; a paste without
/// `confirmed` is not confirmed. Everything returned
/// lives in `arena`.
pub fn parseIntent(arena: Allocator, text: []const u8) !Intent {
    const root = try json.parseFromSliceLeaky(json.Value, arena, text, .{ .allocate = .alloc_always });
    const op = model.str(model.get(root, "op")) orelse return .unknown;
    const block = model.str(model.get(root, "block"));
    const session = model.str(model.get(root, "session"));
    const window = model.str(model.get(root, "window"));

    const Op = enum { resizePane, balanceSplits, paneWatches, restorePane, minimizePane, minimizeFloating, moveLayer, resizeLayer, split, float, dock, movePane, swapPanes, moveToNewTab, restoreInNewTab, undoMove, zoom, unzoom, close, closeLastPane, closeOtherPanes, focus, fit, touch, clearTerminal, resetTerminal, newWindow, newFloating, newSession, selectWindow, closeWindow, closeOtherTabs, moveWindow, transferWindow, closeSession, undoClose, renameSession, renameWindow, renameBlock, sendText, paneWrite, paneScreen, paste, setting, park, resumeSession, fence, moveSession, urlOpened, actionPerformed, promptAnswered, promptDeclined, portsUnfollow, blockAction };
    switch (std.meta.stringToEnum(Op, op) orelse return .unknown) {
        .resizePane => {
            const direction = model.str(model.get(root, "direction")) orelse return .unknown;
            if (!std.mem.eql(u8, direction, "horizontal") and !std.mem.eql(u8, direction, "vertical")) return .unknown;
            const ratio = model.num(model.get(root, "ratio")) orelse return .unknown;
            if (!(ratio > 0 and ratio < 1)) return .unknown;
            return .{ .resize_pane = .{
                .before = model.str(model.get(root, "before")) orelse return .unknown,
                .after = model.str(model.get(root, "after")) orelse return .unknown,
                .direction = direction,
                .ratio = ratio,
            } };
        },
        .balanceSplits => return .{ .balance_splits = window orelse return .unknown },
        .restorePane => return .{ .restore_pane = .{
            .session = session orelse return .unknown,
            .window = window orelse return .unknown,
            .block = block orelse return .unknown,
            .focus = model.boolean(model.get(root, "focus")) orelse false,
        } },
        .minimizePane => return .{ .minimize_pane = block orelse return .unknown },
        .minimizeFloating => return .{ .minimize_floating = .{
            .window = window orelse return .unknown,
            .minimize = model.boolean(model.get(root, "minimize")) orelse return .unknown,
        } },
        .moveLayer => {
            const x = model.num(model.get(root, "x")) orelse return .unknown;
            const y = model.num(model.get(root, "y")) orelse return .unknown;
            if (!std.math.isFinite(x) or !std.math.isFinite(y)) return .unknown;
            return .{ .move_layer = .{ .layer = model.str(model.get(root, "layer")) orelse return .unknown, .x = x, .y = y } };
        },
        .resizeLayer => {
            const w = model.num(model.get(root, "w")) orelse return .unknown;
            const h = model.num(model.get(root, "h")) orelse return .unknown;
            if (!std.math.isFinite(w) or !std.math.isFinite(h) or !(w > 0) or !(h > 0)) return .unknown;
            return .{ .resize_layer = .{ .layer = model.str(model.get(root, "layer")) orelse return .unknown, .w = w, .h = h } };
        },
        .paneWatches => return .{ .pane_watches = model.get(root, "panes") orelse return .unknown },
        .split => {
            const dir = model.str(model.get(root, "dir")) orelse "right";
            const direction: SplitDirection = std.meta.stringToEnum(SplitDirection, dir) orelse return .unknown;
            return .{ .split = .{ .block = block orelse return .unknown, .direction = direction } };
        },
        .float => {
            const x = model.get(root, "x");
            const y = model.get(root, "y");
            if (x == null and y == null) return .{ .float = .{ .block = block orelse return .unknown, .at = null } };
            const at = [2]f64{ model.num(x) orelse return .unknown, model.num(y) orelse return .unknown };
            if (!std.math.isFinite(at[0]) or !std.math.isFinite(at[1])) return .unknown;
            return .{ .float = .{ .block = block orelse return .unknown, .at = at } };
        },
        .dock => return .{ .dock = block orelse return .unknown },
        .movePane => return .{ .move_pane = .{
            .block = block orelse return .unknown,
            .anchor = model.str(model.get(root, "anchor")) orelse return .unknown,
            .direction = std.meta.stringToEnum(SplitDirection, model.str(model.get(root, "dir")) orelse "") orelse return .unknown,
        } },
        .swapPanes => return .{ .swap_panes = .{
            .block = block orelse return .unknown,
            .other = model.str(model.get(root, "other")) orelse return .unknown,
        } },
        .moveToNewTab, .restoreInNewTab => return .{ .move_to_new_tab = block orelse return .unknown },
        .undoMove => {
            const Kind = enum { swap, beside, retab };
            const kind = std.meta.stringToEnum(Kind, model.str(model.get(root, "kind")) orelse "") orelse return .unknown;
            const moved = block orelse return .unknown;
            switch (kind) {
                .swap => return .{ .undo_move = .{ .swap = .{
                    .block = moved,
                    .other = model.str(model.get(root, "other")) orelse return .unknown,
                } } },
                .beside => {
                    const ratio = model.num(model.get(root, "ratio")) orelse return .unknown;
                    if (!(ratio > 0 and ratio < 1)) return .unknown;
                    return .{ .undo_move = .{ .beside = .{
                        .block = moved,
                        .anchor = model.str(model.get(root, "anchor")) orelse return .unknown,
                        .direction = std.meta.stringToEnum(SplitDirection, model.str(model.get(root, "dir")) orelse "") orelse return .unknown,
                        .ratio = ratio,
                    } } };
                },
                .retab => return .{ .undo_move = .{ .retab = .{
                    .block = moved,
                    .label = model.str(model.get(root, "label")),
                    .before = model.str(model.get(root, "before")),
                } } },
            }
        },
        .zoom => return .{ .zoom = block orelse return .unknown },
        .unzoom => return .{ .unzoom = block orelse return .unknown },
        .close => return .{ .close = block orelse return .unknown },
        .closeLastPane => return .{ .close_last_pane = .{
            .session = session orelse return .unknown,
            .window = window orelse return .unknown,
            .block = block orelse return .unknown,
        } },
        .closeOtherPanes => return .{ .close_other_panes = .{
            .session = session orelse return .unknown,
            .window = window orelse return .unknown,
            .block = block orelse return .unknown,
        } },
        .focus => return .{ .focus = block orelse return .unknown },
        .fit => return .{ .fit = block orelse return .unknown },
        .touch => return .{ .touch = block orelse return .unknown },
        .clearTerminal => return .{ .clear_terminal = block orelse return .unknown },
        .resetTerminal => return .{ .reset_terminal = block orelse return .unknown },
        .blockAction => return .{ .block_action = .{
            .block = block orelse return .unknown,
            .method = model.str(model.get(root, "method")) orelse return .unknown,
            .args = model.get(root, "args"),
        } },
        .newSession => return .{ .new_session = .{ .label = model.str(model.get(root, "label")), .tag = model.int(model.get(root, "tag")) } },
        .newWindow => {
            const shell = model.str(model.get(root, "shell"));
            const command = model.str(model.get(root, "command"));
            if (shell != null and command != null) return .unknown;
            const start: ?TabStart = if (shell) |s| .{ .shell = s } else if (command) |c| .{ .command = c } else null;
            if (start) |s| switch (s) {
                inline else => |v| if (std.mem.trim(u8, v, " \t\r\n").len == 0) return .unknown,
            };
            return .{ .new_window = .{ .session = session, .tag = model.int(model.get(root, "tag")), .start = start } };
        },
        .newFloating => return .{ .new_floating = block },
        .selectWindow => return .{ .select_window = .{ .session = session, .window = window orelse return .unknown } },
        .closeWindow => return .{ .close_window = .{
            .session = session orelse return .unknown,
            .window = window orelse return .unknown,
        } },
        .closeOtherTabs => return .{ .close_other_windows = .{
            .session = session orelse return .unknown,
            .window = window orelse return .unknown,
        } },
        .transferWindow => return .{ .transfer_window = .{
            .session = session orelse return .unknown,
            .window = window orelse return .unknown,
            .to = model.str(model.get(root, "to")) orelse return .unknown,
        } },
        .moveWindow => return .{ .move_window = .{
            .session = session orelse return .unknown,
            .window = window orelse return .unknown,
            .before = model.str(model.get(root, "before")),
        } },
        .closeSession => return .{ .close_session = session orelse return .unknown },
        .undoClose => {
            const id = model.int(model.get(root, "request")) orelse return .unknown;
            if (id <= 0) return .unknown;
            return .{ .undo_close = @intCast(id) };
        },
        .renameSession => return .{ .rename_session = .{
            .session = session orelse return .unknown,
            .label = model.str(model.get(root, "label")) orelse return .unknown,
        } },
        .renameWindow => return .{ .rename_window = .{
            .session = session orelse return .unknown,
            .window = window orelse return .unknown,
            .label = model.str(model.get(root, "label")) orelse return .unknown,
        } },
        .renameBlock => return .{ .rename_block = .{
            .session = session orelse return .unknown,
            .block = block orelse return .unknown,
            .label = model.str(model.get(root, "label")) orelse return .unknown,
        } },
        .sendText => return .{ .send_text = .{
            .block = block orelse return .unknown,
            .text = model.str(model.get(root, "text")) orelse return .unknown,
        } },
        .paneWrite => {
            const expect = model.get(root, "expect") orelse return .unknown;
            return .{ .pane_write = .{
                .tag = model.str(model.get(root, "tag")) orelse return .unknown,
                .session = session orelse return .unknown,
                .block = block orelse return .unknown,
                .text = model.str(model.get(root, "text")) orelse return .unknown,
                .expect = .{
                    .id = model.str(model.get(expect, "id")) orelse return .unknown,
                    .kind = model.str(model.get(expect, "kind")),
                    .updated_at = model.str(model.get(expect, "updatedAt")),
                },
            } };
        },
        .paneScreen => return .{ .pane_screen = .{
            .tag = model.str(model.get(root, "tag")) orelse return .unknown,
            .session = session orelse return .unknown,
            .block = block orelse return .unknown,
        } },
        .paste => return .{ .paste = .{
            .block = block orelse return .unknown,
            .text = model.str(model.get(root, "text")) orelse return .unknown,
            .confirmed = model.boolean(model.get(root, "confirmed")) orelse false,
        } },
        .setting => return .{ .setting = .{
            .key = model.str(model.get(root, "key")) orelse return .unknown,
            .value = model.get(root, "value") orelse json.Value.null,
        } },
        .park => return .park,
        .resumeSession => return .{ .resume_session = session },
        .fence => {
            const prefix = model.get(root, "prefix") orelse return .{ .fence = "" };
            return .{ .fence = model.str(prefix) orelse return .unknown };
        },
        .moveSession => return .{ .move_session = .{
            .session = session orelse return .unknown,
            .before = model.str(model.get(root, "before")),
        } },
        .urlOpened => return .{ .url_opened = .{
            .call = model.str(model.get(root, "call")) orelse return .unknown,
            .outcome = model.str(model.get(root, "outcome")) orelse return .unknown,
            .detail = model.str(model.get(root, "detail")) orelse "",
        } },
        .actionPerformed => return .{ .action_performed = .{
            .call = model.str(model.get(root, "call")) orelse return .unknown,
            .outcome = model.str(model.get(root, "outcome")) orelse return .unknown,
            .detail = model.str(model.get(root, "detail")) orelse "",
            .result = model.get(root, "result") orelse json.Value.null,
        } },
        .promptAnswered => return .{ .prompt_answered = .{
            .call = model.str(model.get(root, "call")) orelse return .unknown,
            .answer = model.get(root, "answer") orelse return .unknown,
        } },
        .promptDeclined => return .{ .prompt_declined = .{
            .call = model.str(model.get(root, "call")) orelse return .unknown,
            .busy = model.boolean(model.get(root, "busy")) orelse false,
        } },
        .portsUnfollow => return .ports_unfollow,
    }
}
