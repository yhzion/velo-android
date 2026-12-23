//! The built-in blocks that can be opened from the session's Rex Blocks dialog.
//! Only a shell and the browser get windows, and the file viewer a pane beside another. Service
//! blocks use the existing control link, and a single-use ticket and its issuing address never
//! cross into Android.
const std = @import("std");
const model = @import("model.zig");
const protocol = @import("protocol.zig");
const upload = @import("ShellUpload.zig");
const download = @import("Download.zig");
const tunnel = @import("Tunnel.zig");
const ds = @import("DataStream.zig");
const Core = @import("Core.zig").Core;
const Allocator = std.mem.Allocator;
const Value = std.json.Value;
const get = model.get;
const str = model.str;
const encode = std.json.Stringify.valueAlloc;
const prefix = "com.superlogical.";
/// The flavor of the block a reverse forward listens in.
pub const tunnel_listen = prefix ++ "tunnel.listen";
/// The flavor of the block that shows one file, from Rex Server 1.1.0-preview.2 on.
const viewer_flavor = prefix ++ "viewer.file";
/// The longest label the server takes for a block, in characters.
const max_label = 128;
const audio_revision = 40;
const max_connections = 8;

fn eq(a: ?[]const u8, b: []const u8) bool {
    return std.mem.eql(u8, a orelse return false, b);
}

fn hasTerminalUi(f: Value) bool {
    for (model.items(get(f, "ui"))) |ui| if (eq(str(ui), "terminal")) return true;
    return false;
}

pub const Catalog = struct {
    shell: bool = false,
    browser: bool = false,
    viewer: bool = false,
    send: bool = false,
    receive: bool = false,
    guide: bool = false,
    dial: bool = false,
    listen: bool = false,
    microphone: bool = false,
    speaker: bool = false,

    fn has(api: Value, group: []const u8, name: []const u8) bool {
        return (get(get(api, group) orelse .null, name) orelse .null) == .object;
    }

    pub fn read(value: Value, revision: i64) Catalog {
        var c = Catalog{};
        for (model.items(get(value, "creators"))) |creator| {
            const name = str(get(creator, "name")) orelse continue;
            // A creator the server says is unavailable offers nothing, whatever its API lists.
            if ((get(creator, "availability") orelse .null) != .null) continue;
            const api = get(creator, "api") orelse .null;
            for (model.items(get(creator, "flavors"))) |f| {
                const flavor = str(get(f, "flavor")) orelse continue;
                if (eq(name, protocol.terminal_creator) and eq(flavor, protocol.shell_flavor) and
                    (revision < protocol.block_ui_revision or hasTerminalUi(f))) c.shell = true;
                if (eq(name, protocol.fs_creator)) {
                    if (eq(flavor, prefix ++ "fs.browser") and revision >= protocol.block_ui_revision and hasTerminalUi(f)) c.browser = true;
                    if (eq(flavor, protocol.fs_flavor)) {
                        c.send = has(api, "methods", "upload_begin");
                        c.receive = has(api, "methods", "download_begin");
                    }
                }
                if (eq(name, prefix ++ "viewer") and eq(flavor, viewer_flavor) and
                    revision >= protocol.block_ui_revision and hasTerminalUi(f)) c.viewer = true;
                if (eq(name, prefix ++ "onboarding") and eq(flavor, prefix ++ "onboarding.onboarding")) {
                    c.guide = has(api, "methods", "state") and has(api, "methods", "set_step") and has(api, "events", "step_changed");
                }
                if (eq(name, prefix ++ "tunnel") and revision >= 14 and has(api, "methods", "info")) {
                    if (eq(flavor, protocol.tunnel_dial)) c.dial = true;
                    if (eq(flavor, tunnel_listen) and has(api, "events", "connection_requested")) c.listen = true;
                }
                if (eq(name, prefix ++ "audio") and revision >= audio_revision and
                    has(api, "methods", "status") and has(api, "events", "status_changed"))
                {
                    if (eq(flavor, prefix ++ "audio.microphone")) c.microphone = true;
                    if (eq(flavor, prefix ++ "audio.speaker")) c.speaker = true;
                }
            }
        }
        return c;
    }
};

pub const Action = enum { catalog, browser, viewer, send, receive, guide, listen, microphone, speaker };
const Request = struct {
    action: Action,
    path: []const u8 = "",
    name: []const u8 = "",
    entries: usize = 0,
    size: usize = 0,
    phone: u16 = 0,
    remote: u16 = 0,
    replace: bool = false,
    /// The pane a file opens beside, and the side of it: the app knows which pane it draws in
    /// front, and in what size.
    block: []const u8 = "",
    side: protocol.SplitDirection = .right,
};

const Guide = struct {
    generation: i64 = -1,
    text: [256]u8 = undefined,
    len: usize = 0,

    fn update(self: *Guide, value: Value) !void {
        const generation = model.int(get(value, "generation")) orelse return error.BadAnswer;
        if (generation < 0) return error.BadAnswer;
        if (generation <= self.generation) return;
        // At revision 47 the first step is absent, rather than the empty string.
        const step_value = get(value, "step");
        const step: []const u8 = if (step_value) |v| switch (v) {
            .string => |s| s,
            .null => "",
            else => return error.BadAnswer,
        } else "";
        if (step.len > self.text.len) return error.BadAnswer;
        self.generation = generation;
        self.len = step.len;
        @memcpy(self.text[0..step.len], step);
    }
};

pub const Audio = struct {
    // 100 ms of 16 kHz mono or 48 kHz stereo PCM16. Drop the oldest complete
    // samples if the phone or network stalls; never queue stale speech for replay.
    pub const mic_packet = 640;
    pub const speaker_packet = 3840;
    bytes: [speaker_packet * 5]u8 = undefined,
    head: usize = 0,
    used: usize = 0,

    fn push(self: *Audio, input: []const u8, capacity: usize) void {
        const bytes = input[input.len -| capacity..];
        const tail = (self.head + self.used) % capacity;
        const n = @min(capacity - tail, bytes.len);
        @memcpy(self.bytes[tail..][0..n], bytes[0..n]);
        @memcpy(self.bytes[0 .. bytes.len - n], bytes[n..]);
        const dropped = self.used + bytes.len -| capacity;
        self.head = (self.head + dropped) % capacity;
        self.used += bytes.len - dropped;
    }

    fn pop(self: *Audio, output: []u8, capacity: usize) usize {
        const count = @min(output.len, self.used);
        const n = @min(capacity - self.head, count);
        @memcpy(output[0..n], self.bytes[self.head..][0..n]);
        @memcpy(output[n..count], self.bytes[0 .. count - n]);
        self.head = (self.head + count) % capacity;
        self.used -= count;
        return count;
    }
};

/// Core.lock guards registration, status, audio and event delivery. The worker
/// owns its Run until its entire task group has joined. A stop may beat startup.
pub const Book = struct {
    scope: u64 = 1,
    link: u64 = 1,
    serial: u64 = 0,
    slots: [4]Slot = @splat(.{}),

    const Slot = struct {
        token: u64 = 0,
        stop: bool = false,
        run: ?*Run = null,
    };

    fn find(self: *Book, token: u64) ?*Slot {
        for (&self.slots) |*s| if (s.token == token and token != 0) return s;
        return null;
    }

    /// Whether a run holds `block`, or is still waiting for the server to name the block it asked
    /// for, which may be this one: that block is the run's to end.
    pub fn holds(self: *Book, block: []const u8) bool {
        for (&self.slots) |*s| if (s.run) |run| {
            if (run.block.len == 0 or eq(run.block, block)) return true;
        };
        return false;
    }

    /// The same with [own] left out of the waiting runs. A stream asks this before it has a block of
    /// its own, and it is not keeping the listing's block by waiting for a name.
    pub fn holdsApartFrom(self: *Book, own: *const Run, block: []const u8) bool {
        for (&self.slots) |*s| if (s.run) |run| {
            const waiting = run != own and run.block.len == 0;
            if (waiting or eq(run.block, block)) return true;
        };
        return false;
    }

    pub fn begin(self: *Book) u64 {
        for (&self.slots) |*s| if (s.token == 0) {
            self.serial += 1;
            s.* = .{ .token = self.serial };
            return self.serial;
        };
        return 0;
    }

    pub fn stop(self: *Book, token: u64) void {
        const s = self.find(token) orelse return;
        if (s.run == null) {
            s.* = .{};
        } else s.stop = true;
    }

    pub fn cancel(self: *Book) void {
        for (&self.slots) |*s| self.stop(s.token);
    }

    /// A permission prompt pauses the activity without hiding it. Only the dialog
    /// can tell whether playback should continue; capture always stops on pause.
    pub fn pause(self: *Book) void {
        for (&self.slots) |*slot| {
            if (slot.run) |run| if (run.action == .speaker) continue;
            self.stop(slot.token);
        }
    }

    pub fn invalidate(self: *Book, lost_link: bool) void {
        self.scope += 1;
        if (lost_link) self.link += 1;
        self.cancel();
    }

    /// Another session is shown: every dialog's scope is replaced and capture with its page. A speaker
    /// someone started is no dialog answer and keeps playing until it is stopped or the link ends.
    pub fn reselect(self: *Book) void {
        self.scope += 1;
        for (&self.slots) |*slot| {
            if (slot.run) |run| if (run.action == .speaker) continue;
            self.stop(slot.token);
        }
    }

    pub fn status(self: *Book, gpa: Allocator, token: u64) !?[]u8 {
        const slot = self.find(token) orelse return null;
        if (slot.stop) return null;
        const run = slot.run orelse return null;
        if (!run.changed) return null;
        run.changed = false;
        return try encode(gpa, .{
            .ready = run.ready,
            .generation = run.guide.generation,
            .step = run.guide.text[0..run.guide.len],
            .connections = run.connections,
            .refused = run.refused,
            .active = run.in_use,
        }, .{});
    }

    pub fn step(self: *Book, token: u64, generation: i64, next: []const u8) bool {
        const slot = self.find(token) orelse return false;
        const run = slot.run orelse return false;
        if (slot.stop or !run.ready or run.action != .guide or run.pending or run.refresh or run.guide.generation != generation or run.next != null) return false;
        for ([_][]const u8{ "", "tabs", "files", "ports", "audio" }) |name| if (eq(next, name)) {
            run.next = name;
            return true;
        };
        return false;
    }

    pub fn pcm(self: *Book, token: u64, bytes: []u8, capture: bool) i32 {
        const slot = self.find(token) orelse return -1;
        const run = slot.run orelse return -1;
        if (slot.stop or !run.ready) return -1;
        if (capture) {
            if (run.action != .microphone or bytes.len != Audio.mic_packet) return -1;
            run.audio.push(bytes, Audio.mic_packet * 5);
            return Audio.mic_packet;
        }
        if (run.action != .speaker or bytes.len != Audio.speaker_packet) return -1;
        return @intCast(run.audio.pop(bytes, Audio.speaker_packet * 5));
    }

    pub fn event(self: *Book, core: *Core, session: ?[]const u8, kind: []const u8, value: Value) void {
        const payload_session = str(get(value, "session_id"));
        const event_session = session orelse payload_session;
        for (&self.slots) |*slot| {
            const run = slot.run orelse continue;
            if (event_session != null and !eq(event_session, run.session)) continue;
            if (payload_session != null and !eq(payload_session, run.session)) continue;
            if (slot.stop) {
                if (run.stoppedOwnerLost(core, event_session != null, kind, value)) run.created = false;
                continue;
            }
            if (eq(kind, "event_dropped")) {
                const dropped = str(get(value, "block_id"));
                const event_type = str(get(value, "event_type")) orelse "";
                const event_name = str(get(value, "block_event_name")) orelse "";
                if (run.block.len == 0) continue;
                if (dropped) |block| {
                    if (block.len != 0) {
                        if (!eq(block, run.block)) continue;
                        if (!run.relevantDrop(true, event_type, event_name)) continue;
                        run.lostEvent(core, event_type);
                        continue;
                    }
                }
                // For the whole link, a drop that says of what says it is not about this block,
                // unless it is an owner change: as for a run already stopped.
                if (event_session == null and event_type.len != 0 and !ownerChange(event_type)) continue;
                if (!run.relevantDrop(false, event_type, event_name)) continue;
                run.lostEvent(core, event_type);
                continue;
            }
            if (event_session == null or run.block.len == 0 or !eq(str(get(value, "block_id")), run.block)) continue;
            if (eq(kind, "block_owner_changed")) {
                // An owner named by no one is still a change: from then on the block is not this run's to
                // close. A guide, which anyone may hold, goes on, as it does when another client takes it.
                // A stream or a listener that no longer knows whose block it uses ends.
                if (!eq(str(get(value, "owner")), core.client_id)) {
                    run.created = false;
                    if (run.sensitive()) run.fail(error.NotOwner);
                }
            } else if (eq(kind, "block_closed")) {
                run.fail(error.Unavailable);
            } else if (eq(kind, "block_availability_changed")) {
                if ((get(value, "availability") orelse .null) != .null) run.fail(error.Unavailable);
            } else if (eq(kind, "block_event")) {
                const creator = str(get(value, "creator_name"));
                const name = str(get(value, "name"));
                const data = get(value, "payload");
                switch (run.action) {
                    .guide => if (eq(creator, prefix ++ "onboarding") and eq(name, "step_changed")) {
                        if (data) |payload| {
                            const before = run.guide.generation;
                            run.guide.update(payload) catch {
                                run.refresh = true;
                                run.next = null;
                            };
                            if (before != run.guide.generation) {
                                run.next = null;
                                run.changed = true;
                            }
                        } else {
                            run.refresh = true;
                            run.next = null;
                        }
                    },
                    .listen => if (eq(creator, prefix ++ "tunnel") and eq(name, "connection_requested")) {
                        if (data) |payload| run.incoming(payload);
                    },
                    .microphone, .speaker => if (eq(creator, prefix ++ "audio") and eq(name, "status_changed")) {
                        if (data) |payload| run.audioEvent(payload) else run.fail(error.BadAnswer);
                    },
                    else => {},
                }
            }
            core.lock.signal();
        }
    }

    pub fn execute(self: *Book, core: *Core, token: u64, session: []const u8, request: []const u8, archive: []const u8, fd: c_int) ![]u8 {
        const slot = self.find(token) orelse return error.Canceled;
        if (slot.run != null) return error.Busy;
        defer slot.* = .{};
        var arena: std.heap.ArenaAllocator = .init(core.gpa);
        defer arena.deinit();
        const req = try std.json.parseFromSliceLeaky(Request, arena.allocator(), request, .{});
        for (self.slots) |s| if (s.run) |other| {
            if (other.action == req.action) return error.Busy;
        };
        var run = Run{ .core = core, .slot = slot, .session = session, .action = req.action, .link = self.link };
        slot.run = &run;
        const a = arena.allocator();
        defer run.finish(a);
        const catalog = Catalog.read(try run.call(a, protocol.methods.listCreators, &.{}), core.control_api_revision orelse 0);
        if (req.action == .catalog) return encode(core.gpa, catalog, .{});
        const offered = switch (req.action) {
            .catalog => unreachable,
            inline else => |action| @field(catalog, @tagName(action)),
        };
        if (!offered) return error.Unsupported;
        switch (req.action) {
            .catalog => unreachable,
            .browser => {
                if (req.path.len != 0 and !validPath(req.path)) return error.BadPath;
                const answer = try run.call(a, protocol.methods.newWindow, try encode(core.gpa, .{
                    .session_id = session,
                    .idempotency_key = @as([]const u8, &core.createKey()),
                    .focus = true,
                    .layout = .{ .block = .{ .flavor = prefix ++ "fs.browser", .label = "File Browser", .options = .{ .working_dir = if (req.path.len == 0) @as(?[]const u8, null) else req.path } } },
                }, .{ .emit_null_optional_fields = false }));
                if (str(get(answer, "window_id")) == null) return error.BadAnswer;
            },
            // The viewer says in its own pane what it cannot show, so nothing is asked of the file here.
            .viewer => {
                if (!validPath(req.path)) return error.BadPath;
                if (req.block.len == 0) return error.PaneGone;
                const request_id = core.next_id;
                const answer = try run.call(a, protocol.methods.newSplit, try encode(core.gpa, .{
                    .session_id = session,
                    .anchor_id = req.block,
                    .direction = protocol.splitAxis(req.side),
                    .side = protocol.splitSide(req.side),
                    .idempotency_key = @as([]const u8, &core.createKey()),
                    .focus = true,
                    .layout = .{ .block = .{ .flavor = viewer_flavor, .label = fileLabel(req.path), .options = .{ .path = req.path } } },
                }, .{}));
                if (model.items(get(answer, "block_ids")).len == 0) return error.BadAnswer;
                core.splitAnswered(session, request_id, req.block, answer);
            },
            .send => {
                if (!upload.plainPath(req.path)) return error.BadPath;
                if (!req.replace) {
                    // This run owns the fs block the upload makes, as it owns every block it makes:
                    // another client taking it ends the run and the upload with it, and the block stays.
                    return core.sendToFolder(session, req.path, req.name, archive, req.entries, req.size, &slot.stop, .{
                        .ctx = &run,
                        .a = a,
                        .owned = &run.created,
                        .made = Run.made,
                    }) catch |err| if (run.failure) |failed| failed else err;
                }
                try upload.checkArchive(archive, req.name, req.entries, req.size);
                try run.transfer(a, req, archive, fd);
            },
            .receive => try run.transfer(a, req, archive, fd),
            .guide => try run.walkthrough(a),
            .listen => try run.listen(a, req),
            .microphone, .speaker => try run.stream(a),
        }
        return core.gpa.dupe(u8, "{\"status\":\"ok\"}");
    }
};

fn validPath(path: []const u8) bool {
    return upload.plainPath(path) or eq(path, "~") or (std.mem.startsWith(u8, path, "~/") and upload.plainPath(path[1..]));
}

/// What the pane that shows `path`, a `validPath`, is called: the file's name, up to the 128
/// characters a label may have. The root and the home folder have none, and go by their path.
fn fileLabel(path: []const u8) []const u8 {
    const slash = std.mem.lastIndexOfScalar(u8, path, '/') orelse return path;
    const name = path[slash + 1 ..];
    if (name.len == 0) return path;
    var it = std.unicode.Utf8View.initUnchecked(name).iterator();
    return it.peek(max_label);
}

fn usableName(name: []const u8) bool {
    if (name.len == 0 or name.len > 255) return false;
    if (eq(name, ".") or eq(name, "..")) return false;
    if (std.mem.findAny(u8, name, "/\\") != null) return false;
    return std.mem.trim(u8, name, " \t\r\n").len != 0;
}

fn receivePath(path: []const u8) bool {
    if (path.len > 4096 or !validPath(path)) return false;
    if (eq(path, "/") or eq(path, "~") or eq(path, "~/")) return false;
    if (std.mem.findAny(u8, path, "*?[\\") != null) return false;
    var components = std.mem.splitScalar(u8, path, '/');
    while (components.next()) |part| {
        if (eq(part, ".") or eq(part, "..")) return false;
    }
    const slash = std.mem.lastIndexOfScalar(u8, path, '/') orelse return false;
    return usableName(path[slash + 1 ..]);
}

/// Who an owner field names. A server that leaves the field out says nothing: that is not
/// another client's block.
pub const Owner = enum { mine, other, unsaid };

pub fn ownerOf(value: Value, field: []const u8, client: []const u8) Owner {
    const owner = get(value, field) orelse return .unsaid;
    // Null and an empty name say nothing. Anything that is not a name is not this client.
    if (owner == .null) return .unsaid;
    const name = str(owner) orelse return .other;
    if (name.len == 0) return .unsaid;
    return if (eq(name, client)) .mine else .other;
}

/// Whether an event type reports an owner or lifecycle change of a block.
fn ownerChange(event_type: []const u8) bool {
    return eq(event_type, "block_owner_changed") or eq(event_type, "block_closed") or
        eq(event_type, "block_availability_changed");
}

/// Whether an audio status names a client other than `client` as its source. One that names
/// none, or that cannot be read, does not.
fn foreignSource(value: ?Value, client: []const u8) bool {
    const payload = value orelse return false;
    const source = get(payload, "source") orelse return false;
    if (source != .object) return false;
    const holder = str(get(source, "client_id")) orelse return false;
    return holder.len != 0 and !eq(holder, client);
}

fn listenInfoOk(answer: Value, expected: []const u8, client_id: []const u8) bool {
    if (!eq(str(get(answer, "flavor")), "listen")) return false;
    if (!eq(str(get(answer, "address")), expected)) return false;
    if (!eq(str(get(answer, "last_owner")), client_id)) return false;
    if (get(answer, "ssh_agent")) |value| {
        switch (value) {
            .null => {},
            .bool => |on| {
                if (on) return false;
            },
            else => return false,
        }
    }
    return true;
}

pub const Run = struct {
    core: *Core,
    slot: *Book.Slot,
    session: []const u8,
    link: u64,
    action: Action,
    block: []const u8 = "",
    created: bool = false,
    /// The run owns a block whose events nothing waits for: a folder send's fs block.
    passive: bool = false,
    ready: bool = false,
    changed: bool = false,
    failure: ?anyerror = null,
    guide: Guide = .{},
    next: ?[]const u8 = null,
    pending: bool = false,
    refresh: bool = false,
    phone: u16 = 0,
    connections: u8 = 0,
    refs: [max_connections]?[]u8 = @splat(null),
    refused: u32 = 0,
    tasks: std.Io.Group = .init,
    audio: Audio = .{},
    in_use: bool = false,

    fn sensitive(self: *Run) bool {
        return self.action == .microphone or self.action == .speaker or self.action == .listen or
            self.action == .send or self.action == .receive;
    }

    /// Whether a dropped event matters to this run. One that reports an owner or lifecycle change
    /// of a block always does, unless this is a folder send: that waits for its own block's
    /// lifecycle and for no other block's. So does one that does not say of what, for this block
    /// or for this session: no type, or a block event with no name. What it carried may be an
    /// owner change. Otherwise a notice naming this run's own block does, and one naming no block
    /// does when it is of a kind this run waits for.
    fn relevantDrop(self: *const Run, own: bool, event_type: []const u8, event_name: []const u8) bool {
        if (self.passive) return (own and ownerChange(event_type)) or self.ownerUnknown(event_type);
        if (ownerChange(event_type) or event_type.len == 0) return true;
        if (own) return true;
        if (!eq(event_type, "block_event")) return false;
        if (event_name.len == 0) return true;
        return switch (self.action) {
            .guide => eq(event_name, "step_changed"),
            .listen => eq(event_name, "connection_requested"),
            .microphone, .speaker => eq(event_name, "status_changed"),
            .send, .receive => true,
            else => false,
        };
    }

    /// Whether a dropped event of this run's block leaves the owner unknown. One that reports an
    /// owner change does, and so does one that does not say of what. The source of an audio block
    /// can change with any of its events, so for audio every drop does.
    fn ownerUnknown(self: *const Run, event_type: []const u8) bool {
        return event_type.len == 0 or eq(event_type, "block_owner_changed") or
            self.action == .microphone or self.action == .speaker;
    }

    /// Whether an event that reached a run already stopped ends its claim to the block it made:
    /// the server names another client as the owner or, for audio, as the source, or says an
    /// event that could have carried that was dropped, for this block or for the whole session.
    fn stoppedOwnerLost(self: *const Run, core: *Core, for_session: bool, kind: []const u8, value: Value) bool {
        if (self.block.len == 0) return false;
        const block = str(get(value, "block_id")) orelse "";
        if (block.len != 0 and !eq(block, self.block)) return false;
        if (eq(kind, "block_owner_changed")) return !eq(str(get(value, "owner")), core.client_id);
        if (eq(kind, "event_dropped")) {
            const event_type = str(get(value, "event_type")) orelse "";
            // For the whole link, a drop that says of what says it is not about this block, unless it is an owner change.
            if (block.len == 0 and !for_session and event_type.len != 0 and !eq(event_type, "block_owner_changed")) return false;
            return self.ownerUnknown(event_type);
        }
        if (block.len == 0 or !eq(kind, "block_event")) return false;
        return (self.action == .microphone or self.action == .speaker) and
            eq(str(get(value, "name")), "status_changed") and foreignSource(get(value, "payload"), core.client_id);
    }

    /// The server dropped an event of this run's block. The run ends, and the block is no longer
    /// this run's to close when the drop leaves the owner unknown.
    fn lostEvent(self: *Run, core: *Core, event_type: []const u8) void {
        if (self.ownerUnknown(event_type)) self.created = false;
        if (self.action == .guide) {
            self.refresh = true;
            core.lock.signal();
        } else if (self.sensitive()) self.fail(error.EventsLost);
    }

    fn fail(self: *Run, err: anyerror) void {
        if (err == error.NotOwner) self.created = false;
        if (self.failure == null) self.failure = err;
        self.slot.stop = true;
        self.core.lock.signal();
    }

    fn check(self: *Run) !void {
        if (self.failure) |err| return err;
        if (self.slot.stop or self.link != self.core.services.link) return error.Canceled;
    }

    fn active(ctx: *anyopaque) bool {
        const self: *Run = @ptrCast(@alignCast(ctx));
        self.core.lock.lock();
        defer self.core.lock.unlock();
        return !self.slot.stop and self.failure == null;
    }

    /// The run's last step. The block it made is asked about now, whatever became of the run or
    /// of the selection: one another client holds is left to it, and what is still this run's is
    /// closed. The word is taken at the end for every block, one checked during the run too: what
    /// the run read last can have been cut by Stop before it said who holds the block.
    fn finish(self: *Run, a: Allocator) void {
        const core = self.core;
        self.slot.stop = true;
        core.lock.signal();
        core.lock.unlock();
        self.tasks.cancel(core.io);
        core.lock.lock();
        if (self.created and self.block.len != 0 and self.link == core.services.link) self.settledBy(self.listNow(a) catch null);
        if (self.created and self.block.len != 0 and self.link == core.services.link) core.endServiceBlock(self.session, self.block);
        if (self.action == .microphone or self.action == .speaker) std.crypto.secureZero(u8, &self.audio.bytes);
    }

    /// What the server lists now, asked whatever became of the run and of the selection: no stop
    /// and no other session chosen ends the question. Only the link's end does.
    fn listNow(self: *Run, a: Allocator) ![]const Value {
        const reply = try self.core.blockListing(a, self.session);
        const list = get(reply.value, "blocks") orelse return error.BadAnswer;
        if (list != .array and list != .null) return error.BadAnswer;
        return model.items(list);
    }

    /// What the end of a run does with the block it made and never saw the server list as this
    /// client's. From a listing: closed only while the block is still named this client's, or with
    /// no owner named. From no listing, or from one that does not name the block: left as it is,
    /// because nothing this phone may close is closed without the server's word.
    fn settledBy(self: *Run, listed: ?[]const Value) void {
        if (listed) |rows| self.settles(rows) else self.created = false;
    }

    /// What a listing says of the block this run made, read once more before it is closed.
    fn settles(self: *Run, listed: []const Value) void {
        for (listed) |b| {
            if (eq(str(get(b, "block_id")), self.block)) {
                self.checkListed(b) catch {};
                return;
            }
        }
        // Not listed: it is not this run's to close.
        self.created = false;
    }

    /// A request's answer as the server gave it, and none of the run's own checks after it, which
    /// `call` makes. A listing or a status is read as it is, since it says who holds the block:
    /// what the run does with that is decided after, by the run's state then. Stop still ends the
    /// wait, so no answer is read that came after it: the end of the run asks for the block again.
    fn replyValue(self: *Run, a: Allocator, method: []const u8, payload: []u8) !Value {
        return (try self.core.blockReply(a, method, payload, self.session, &self.slot.stop)).value;
    }

    fn call(self: *Run, a: Allocator, method: []const u8, payload: []u8) !Value {
        const value = try self.replyValue(a, method, payload);
        try self.check();
        return value;
    }

    fn create(self: *Run, a: Allocator, flavor: []const u8, options: anytype) !void {
        const answer = try self.core.blockReply(a, protocol.methods.newBlock, try encode(self.core.gpa, .{
            .session_id = self.session,
            .flavor = flavor,
            .options = options,
            .label = "Velo",
        }, .{}), self.session, &self.slot.stop);
        self.block = str(get(answer.value, "block_id")) orelse return error.BadAnswer;
        if (self.block.len == 0) return error.BadAnswer;
        self.created = true;
        try self.check();
    }

    /// Told by an upload of the fs block it made for this run. The run holds that block as one it
    /// created and asks what the server lists for it: a block it cannot use ends the upload here,
    /// and so does another client holding it, which leaves the block with that client.
    fn made(ctx: *anyopaque, a: Allocator, block: []const u8) anyerror!void {
        const self: *Run = @ptrCast(@alignCast(ctx));
        self.block = try a.dupe(u8, block);
        self.created = true;
        self.passive = true;
        self.verifyOwner(a) catch |err| {
            self.fail(err);
            return err;
        };
    }

    fn methodCall(self: *Run, a: Allocator, method: []const u8, args: anytype) !Value {
        return self.call(a, method, try encode(self.core.gpa, .{ .session_id = self.session, .block_id = self.block, .args = args }, .{}));
    }

    /// `audio.status`, read as it is: who streams through the block is taken from the answer, and
    /// what the run does with that is decided after.
    fn statusAnswer(self: *Run, a: Allocator) !Value {
        return self.replyValue(a, prefix ++ "audio.status", try encode(self.core.gpa, .{ .session_id = self.session, .block_id = self.block, .args = struct {}{} }, .{}));
    }

    /// The server's listing, read whatever became of the run: it says who holds the blocks.
    fn blocks(self: *Run, a: Allocator) ![]const Value {
        const answer = try self.replyValue(a, protocol.methods.listBlocks, try protocol.sessionView(self.core.gpa, self.session));
        const list = get(answer, "blocks") orelse return error.BadAnswer;
        if (list != .array and list != .null) return error.BadAnswer;
        return model.items(list);
    }

    fn verifyOwner(self: *Run, a: Allocator) !void {
        for (try self.blocks(a)) |b| {
            if (eq(str(get(b, "block_id")), self.block)) {
                try self.checkListed(b);
                return;
            }
        }
        return error.Unavailable;
    }

    /// What the server lists for the block this run made. Another client's block is never
    /// closed by this run. A block that is still this client's is closed even when the server
    /// lists it in a form this run cannot use, so nothing this run made is left behind.
    fn checkListed(self: *Run, b: Value) !void {
        if (ownerOf(b, "owner", self.core.client_id) == .other) {
            self.created = false;
            return error.NotOwner;
        }
        const placement = get(b, "placement") orelse .null;
        if (placement != .null and !eq(str(placement), "detached")) return error.Unavailable;
        if ((get(b, "availability") orelse .null) != .null) return error.Unavailable;
    }

    fn walkthrough(self: *Run, a: Allocator) !void {
        const flavor = prefix ++ "onboarding.onboarding";
        for (try self.blocks(a)) |b| {
            if (ofService(b, flavor)) {
                const block = str(get(b, "block_id")) orelse return error.BadAnswer;
                if (block.len == 0) return error.BadAnswer;
                self.block = block;
                break;
            }
        } else {
            try self.create(a, flavor, .{ .step = "" });
            try self.verifyOwner(a);
        }
        self.refresh = true;
        while (true) {
            try self.check();
            if (self.refresh) {
                self.next = null;
                self.refresh = false;
                var turn: std.heap.ArenaAllocator = .init(self.core.gpa);
                defer turn.deinit();
                self.pending = true;
                defer self.pending = false;
                const answer = try self.methodCall(turn.allocator(), prefix ++ "onboarding.state", struct {}{});
                try self.guide.update(answer);
                self.ready = true;
                self.changed = true;
            } else if (self.next) |step| {
                self.next = null;
                var turn: std.heap.ArenaAllocator = .init(self.core.gpa);
                defer turn.deinit();
                self.pending = true;
                defer self.pending = false;
                const answer = try self.methodCall(turn.allocator(), prefix ++ "onboarding.set_step", .{ .step = step });
                try self.guide.update(answer);
                self.ready = true;
                self.changed = true;
            } else self.core.lock.wait();
        }
    }

    fn transfer(self: *Run, a: Allocator, req: Request, archive: []const u8, fd: c_int) !void {
        const core = self.core;
        const send = req.action == .send;
        if (!send and (fd < 0 or !receivePath(req.path))) return error.BadPath;
        try self.create(a, protocol.fs_flavor, struct {}{});
        try self.verifyOwner(a);
        var random: [16]u8 = undefined;
        core.io.random(&random);
        const payload = if (send)
            try protocol.fsUploadBegin(core.gpa, self.session, self.block, random, try std.fmt.allocPrint(a, "{s}/", .{std.mem.trimEnd(u8, req.path, "/")}), req.entries, req.size)
        else
            try protocol.fsDownloadBegin(core.gpa, self.session, self.block, random, req.path);
        const reply = try core.blockReply(a, if (send) protocol.methods.fsUploadBegin else prefix ++ "fs.download_begin", payload, self.session, &self.slot.stop);
        try self.check();
        const address = reply.address orelse return error.NotConnected;
        const issued = str(get(reply.value, "ticket")) orelse return error.BadAnswer;
        if ((model.int(get(reply.value, "expires_in_ms")) orelse 0) <= 0) return error.BadAnswer;
        if (send) {
            const destination = str(get(reply.value, "path")) orelse return error.BadAnswer;
            if (!eq(std.mem.trimEnd(u8, destination, "/"), std.mem.trimEnd(u8, req.path, "/"))) return error.TargetChanged;
            core.lock.unlock();
            defer core.lock.lock();
            try upload.send(core.gpa, core.io, address, core.net, issued, archive, .{ .ctx = self, .active = active, .sent = sent });
        } else {
            const entries = model.int(get(reply.value, "entries")) orelse return error.BadAnswer;
            const size = model.int(get(reply.value, "size")) orelse return error.BadAnswer;
            const roots = model.int(get(reply.value, "roots")) orelse return error.BadAnswer;
            if (entries < 1 or entries > upload.max_entries or roots != 1 or size < 0 or size > upload.max_bytes) return error.TooLarge;
            core.lock.unlock();
            defer core.lock.lock();
            var file = File{ .fd = fd };
            // The stream is read as an archive as it is written. One that stops before the archive's two end
            // blocks, or has anything but zeros after them, is no whole archive: the download ends with
            // `Incomplete`, and nothing is offered to be saved.
            _ = try download.fetch(core.gpa, core.io, address, core.net, issued, File.sink(&file), .{ .ctx = self, .active = active }, null);
        }
        try self.check();
    }

    fn sent(ctx: *anyopaque, n: usize) void {
        const self: *Run = @ptrCast(@alignCast(ctx));
        self.core.lock.lock();
        defer self.core.lock.unlock();
        if (self.slot.stop or self.failure != null) return;
        self.in_use = n != 0;
        self.changed = true;
    }

    /// Where a received archive is written, and read as a tar on its way: 512 bytes at a time, a
    /// header says how much content follows it, and two empty blocks end the archive.
    const File = struct {
        fd: c_int,
        left: usize = upload.max_bytes,
        block: [512]u8 = @splat(0),
        /// How much of the block being read is here.
        fill: usize = 0,
        /// Content, padded to a block, that the header last read still owes.
        owed: usize = 0,
        /// The map blocks of an old GNU sparse file are being read. They come before its content,
        /// and its size does not count them: each says in its last word whether one more follows.
        maps: bool = false,
        /// What a sparse header owes for its content, once its map blocks are read.
        held: usize = 0,
        /// Empty blocks read in a row where a header could stand. Two end the archive.
        empty: usize = 0,
        ended: bool = false,
        /// Something no whole archive has: a size that is not a number, or a byte after the end blocks.
        broken: bool = false,

        fn write(ctx: *anyopaque, bytes: []const u8) !void {
            const file: *File = @ptrCast(@alignCast(ctx));
            if (bytes.len > file.left) return error.TooLarge;
            file.left -= bytes.len;
            file.read(bytes);
            var rest = bytes;
            while (rest.len != 0) {
                const n = std.c.write(file.fd, rest.ptr, rest.len);
                if (n < 0 and std.c._errno().* == @backingInt(std.c.E.INTR)) continue;
                if (n <= 0) return error.WriteFailed;
                rest = rest[@intCast(n)..];
            }
        }

        /// Reads the stream as an archive, so that at its end it is known whether it stopped where an
        /// archive stops.
        fn read(file: *File, bytes: []const u8) void {
            var rest = bytes;
            while (rest.len != 0 and !file.broken) {
                if (file.ended) {
                    // Only zeros may follow the end blocks, as a writer pads its last record.
                    if (!std.mem.allEqual(u8, rest, 0)) file.broken = true;
                    return;
                }
                if (file.owed != 0) {
                    const n = @min(file.owed, rest.len);
                    file.owed -= n;
                    rest = rest[n..];
                    continue;
                }
                const n = @min(file.block.len - file.fill, rest.len);
                @memcpy(file.block[file.fill..][0..n], rest[0..n]);
                file.fill += n;
                rest = rest[n..];
                if (file.fill != file.block.len) continue;
                file.fill = 0;
                if (file.maps) {
                    file.maps = file.block[504] != 0;
                    if (!file.maps) file.owed = file.held;
                    continue;
                }
                if (std.mem.allEqual(u8, &file.block, 0)) {
                    file.empty += 1;
                    if (file.empty == 2) file.ended = true;
                    continue;
                }
                file.empty = 0;
                const size = tarSize(&file.block) orelse {
                    file.broken = true;
                    return;
                };
                if (file.block[156] == 'S' and file.block[482] != 0) {
                    file.maps = true;
                    file.held = std.mem.alignForward(usize, size, file.block.len);
                } else file.owed = if (carries(&file.block)) std.mem.alignForward(usize, size, file.block.len) else 0;
            }
        }

        /// Whether an entry of this type carries content of the length its size says. A link, a directory
        /// or a device names one in its link name and holds no content, whatever a writer left in the
        /// size field. Every other entry does, a GNU sparse file among them: its size counts what it
        /// stores and not its map blocks (GNU tar 1.35).
        fn carries(header: *const [512]u8) bool {
            return switch (header[156]) {
                '1'...'6' => false,
                else => true,
            };
        }

        /// How much content the entry of this header holds: its size at byte 124, octal, or base 256
        /// where the first byte's top bit says so. Null where neither reads, or where it is past the limit.
        fn tarSize(header: *const [512]u8) ?usize {
            const field = header[124..136];
            var n: usize = 0;
            if (field[0] & 0x80 != 0) {
                for (field[1..]) |b| n = n *| 256 +| b;
            } else {
                var digit = false;
                for (field) |b| {
                    // A space before the number is padding. One after it, or a zero byte, ends the number.
                    if (b == 0) break;
                    if (b == ' ') {
                        if (digit) break;
                        continue;
                    }
                    if (b < '0' or b > '7') return null;
                    digit = true;
                    n = n *| 8 +| (b - '0');
                }
            }
            return if (n > upload.max_bytes) null else n;
        }

        /// Whether the stream stopped where an archive stops: its two end blocks were read, every
        /// header's content came before them, and nothing but zeros followed.
        fn whole(file: *const File) bool {
            return !file.broken and file.ended;
        }

        /// What a received stream leaves is offered to be saved only where an archive stops.
        fn settled(file: *const File) error{Incomplete}!void {
            if (!file.whole()) return error.Incomplete;
        }

        /// The stream asks at its end whether what it wrote is an archive that stopped where one stops.
        fn end(ctx: *anyopaque) anyerror!void {
            const file: *File = @ptrCast(@alignCast(ctx));
            try file.settled();
        }

        /// How the stream writes the archive and asks about it: the one a receive gives the download,
        /// and the one a test gives what it reads.
        fn sink(file: *File) download.Sink {
            return .{ .ctx = file, .write = File.write, .end = File.end };
        }
    };

    /// Whether the listener this run made is still this client's to use. One that another
    /// client holds is not this run's to close. A server that says nothing of the owner passes
    /// here and fails the check after it, so the block this run made is closed with the run.
    fn listenerOurs(self: *Run, answer: Value) bool {
        if (ownerOf(answer, "last_owner", self.core.client_id) != .other) return true;
        self.created = false;
        return false;
    }

    fn listen(self: *Run, a: Allocator, req: Request) !void {
        if (req.phone == 0 or req.remote == 0) return error.BadPort;
        self.phone = req.phone;
        try self.create(a, tunnel_listen, .{ .address = "127.0.0.1", .port = req.remote });
        const answer = try self.methodCall(a, protocol.methods.tunnelInfo, struct {}{});
        var buf: [32]u8 = undefined;
        const expected = try std.fmt.bufPrint(&buf, "127.0.0.1:{d}", .{req.remote});
        if (!self.listenerOurs(answer)) return error.BadAddress;
        if (!listenInfoOk(answer, expected, self.core.client_id)) return error.BadAddress;
        try self.verifyOwner(a);
        self.ready = true;
        self.changed = true;
        while (!self.slot.stop) self.core.lock.wait();
        try self.check();
    }

    fn incoming(self: *Run, data: Value) void {
        if (!self.ready or !eq(str(get(data, "client")), self.core.client_id)) return;
        const ref = str(get(data, "ref")) orelse return;
        if (ref.len <= 5 or ref.len > 128 or !std.mem.startsWith(u8, ref, "conn:")) return;
        for (ref[5..]) |byte| {
            if (byte <= 0x20 or byte >= 0x7f) return;
        }
        for (self.refs) |held| {
            if (held) |seen| {
                if (std.mem.eql(u8, seen, ref)) return;
            }
        }
        self.changed = true;
        if (self.connections >= max_connections) {
            self.refused +|= 1;
            return;
        }
        var index: ?usize = null;
        for (&self.refs, 0..) |*slot, i| {
            if (slot.* == null) {
                index = i;
                break;
            }
        }
        const at = index orelse return self.fail(error.Busy);
        const copy = self.core.gpa.dupe(u8, ref) catch return self.fail(error.OutOfMemory);
        self.refs[at] = copy;
        self.tasks.concurrent(self.core.io, serve, .{ self, copy }) catch {
            self.refs[at] = null;
            self.core.gpa.free(copy);
            return self.fail(error.Busy);
        };
        self.connections += 1;
    }

    fn serve(self: *Run, ref: []u8) void {
        defer self.core.gpa.free(ref);
        const result = self.relay(ref);
        self.core.lock.lock();
        defer self.core.lock.unlock();
        for (&self.refs) |*held| {
            if (held.*) |seen| {
                if (seen.ptr == ref.ptr) {
                    held.* = null;
                    break;
                }
            }
        }
        self.connections -= 1;
        self.changed = true;
        result catch |err| {
            self.refused +|= 1;
            if (err == error.NotOwner) self.fail(err);
        };
    }

    fn relay(self: *Run, ref: []const u8) !void {
        const core = self.core;
        var arena: std.heap.ArenaAllocator = .init(core.gpa);
        defer arena.deinit();
        const a = arena.allocator();
        const issued = blk: {
            core.lock.lock();
            defer core.lock.unlock();
            try self.check();
            break :blk try self.ticket(a, ref, tunnel.subprotocol);
        };
        const ws = try tunnel.open(core.gpa, core.io, issued.address, core.net, issued.text);
        defer ws.deinit();
        {
            core.lock.lock();
            defer core.lock.unlock();
            try self.check();
            try self.verifyOwner(a);
        }
        const address = std.Io.net.IpAddress{ .ip4 = .loopback(self.phone) };
        const local = try address.connect(core.io, .{ .mode = .stream });
        if (!active(self)) return tunnel.reset(core.io, local);
        switch (tunnel.relay(core.io, ws, local)) {
            .not_owner => return error.NotOwner,
            .reset => return error.Reset,
            .closed => {},
        }
    }

    const Ticket = struct { address: []const u8, text: []const u8 };
    fn ticket(self: *Run, a: Allocator, ref: []const u8, subprotocol: []const u8) !Ticket {
        const payload = try protocol.streamConnect(self.core.gpa, self.session, self.block, ref, subprotocol);
        const reply = try self.core.blockReply(a, protocol.methods.dataConnect, payload, self.session, &self.slot.stop);
        try self.check();
        return .{ .address = reply.address orelse return error.NotConnected, .text = str(get(reply.value, "ticket")) orelse return error.BadAnswer };
    }

    fn checkAudio(self: *Run, data: Value, require_stream: bool) !void {
        if (!eq(str(get(data, "flavor")), @tagName(self.action))) return error.BadAnswer;
        const source = get(data, "source") orelse return error.NoSource;
        if (source != .object) return error.NoSource;
        // A source that names no client cannot be read as this client's or another's.
        const holder = str(get(source, "client_id")) orelse return error.NoSource;
        if (holder.len == 0) return error.NoSource;
        if (!eq(holder, self.core.client_id)) return error.NotOwner;
        if (!(model.boolean(get(data, "ready")) orelse false)) {
            for (model.items(get(data, "problems"))) |problem| {
                if (eq(str(get(problem, "code")), "starting")) return error.Starting;
            }
            return error.NoDevice;
        }
        if (require_stream and !(model.boolean(get(source, "streaming")) orelse false)) return error.NoDevice;
        self.in_use = model.boolean(get(data, if (self.action == .microphone) "listening" else "playing")) orelse false;
        self.changed = true;
    }

    fn audioEvent(self: *Run, data: Value) void {
        self.checkAudio(data, self.ready) catch |err| {
            if (err == error.Starting and !self.ready) return;
            self.fail(err);
        };
    }

    /// The first audio status that is not ready. False while the device is still starting within
    /// its time: the status is asked for again. Any other refusal stands, and another client named
    /// as the source leaves the block it made with that client, as a loss heard of later does.
    fn firstStatus(self: *Run, status: Value, expired: bool) !bool {
        self.checkAudio(status, false) catch |err| {
            if (err == error.Starting and !expired) return false;
            if (err == error.NotOwner) self.fail(err);
            return err;
        };
        return true;
    }

    /// Whether the listed block `b` is of the service `flavor` on the server's own machine, the one
    /// this phone uses. A block that runs on another host of the server is of that machine's
    /// service: it does not keep this one busy, and is not this phone's to close (#1343).
    fn ofService(b: Value, flavor: []const u8) bool {
        return eq(str(get(b, "flavor")), flavor) and (get(b, "host") orelse .null) == .null;
    }

    /// Of a block of this stream's flavor in the listing before the stream asks for one: its id when
    /// no other run of this phone holds it and the server does not name another client as its owner,
    /// which makes it a block an earlier stream of this phone left behind. Null for any other.
    fn leftBehind(self: *Run, b: Value) ?[]const u8 {
        const id = str(get(b, "block_id")) orelse return null;
        if (id.len == 0 or self.core.services.holdsApartFrom(self, id)) return null;
        return if (ownerOf(b, "owner", self.core.client_id) == .other) null else id;
    }

    fn stream(self: *Run, a: Allocator) !void {
        const core = self.core;
        const mic = self.action == .microphone;
        const flavor: []const u8 = if (mic) prefix ++ "audio.microphone" else prefix ++ "audio.speaker";
        // Another client can take one of these blocks while the one before it is closed, and the server
        // closes a block for a client that does not own it (#1261). So each is closed on a listing read
        // after the last close, and asked for once: one listed still is not waited for.
        var closed: std.ArrayList([]const u8) = .empty;
        closing: while (true) {
            next: for (try self.blocks(a)) |b| {
                if (!ofService(b, flavor)) continue;
                // Another client holds the service, or may since its owner cannot be read: busy. A block
                // that is still this client's and that no other run of this phone holds was left behind by
                // an earlier stream, which ended without a word to close it on: the listing is that word.
                const left = self.leftBehind(b) orelse return error.Busy;
                for (closed.items) |id| if (eq(id, left)) continue :next;
                try closed.append(a, left);
                core.endServiceBlock(self.session, left);
                continue :closing;
            }
            break;
        }
        try self.create(a, flavor, struct {}{});
        try self.verifyOwner(a);
        const deadline = ds.nowMs(core.io) + 8000;
        while (true) {
            var turn: std.heap.ArenaAllocator = .init(core.gpa);
            defer turn.deinit();
            const status = try self.statusAnswer(turn.allocator());
            if (try self.firstStatus(status, ds.nowMs(core.io) >= deadline)) break;
            core.lock.unlock();
            std.Io.sleep(core.io, .fromMilliseconds(150), .awake) catch {};
            core.lock.lock();
            try self.check();
        }
        const sub: []const u8 = if (mic) "rex.data.audio.microphone.pcm16k.v1" else "rex.data.audio.speaker.pcm48k.stereo.v1";
        const issued = try self.ticket(a, "audio", sub);
        try self.tasks.concurrent(core.io, audioWorker, .{ self, issued, sub });
        const expires = ds.nowMs(core.io) + 10000;
        while (!self.slot.stop) {
            if (!self.ready and ds.nowMs(core.io) >= expires) return error.Timeout;
            ds.timedWait(&core.lock, 500);
        }
        try self.check();
    }

    fn audioWorker(self: *Run, issued: Ticket, sub: []const u8) void {
        self.audioLoop(issued, sub) catch |err| {
            self.core.lock.lock();
            defer self.core.lock.unlock();
            self.fail(err);
        };
    }

    fn audioLoop(self: *Run, issued: Ticket, sub: []const u8) !void {
        const core = self.core;
        const ws = try tunnel.openStream(core.gpa, core.io, issued.address, core.net, issued.text, sub);
        defer ws.deinit();
        ws.max_message_len = 64 * 1024;
        {
            core.lock.lock();
            defer core.lock.unlock();
            try self.check();
            var confirmation: std.heap.ArenaAllocator = .init(core.gpa);
            defer confirmation.deinit();
            const answer = try self.statusAnswer(confirmation.allocator());
            try self.checkAudio(answer, true);
            try self.check();
            self.ready = true;
            self.changed = true;
            core.lock.signal();
        }
        if (self.action == .microphone) {
            var writer = try core.io.concurrent(sendMic, .{ self, ws });
            defer {
                core.lock.lock();
                self.fail(error.StreamEnded);
                core.lock.unlock();
                writer.cancel(core.io);
            }
            if (try ws.recv() != null) return error.BadStream;
        } else {
            while (try ws.recv()) |message| {
                if (message.opcode != .binary or message.data.len == 0 or message.data.len % 4 != 0) return error.BadStream;
                core.lock.lock();
                defer core.lock.unlock();
                try self.check();
                self.audio.push(message.data, Audio.speaker_packet * 5);
            }
        }
        return error.StreamEnded;
    }

    fn sendMic(self: *Run, ws: *@import("../net/WebSocket.zig").WebSocket) void {
        var buf: [Audio.mic_packet]u8 = undefined;
        defer std.crypto.secureZero(u8, &buf);
        while (true) {
            self.core.lock.lock();
            while (self.audio.used == 0 and !self.slot.stop) self.core.lock.wait();
            const stopped = self.slot.stop;
            const n = self.audio.pop(&buf, Audio.mic_packet * 5);
            self.core.lock.unlock();
            if (stopped) return;
            ws.sendBinary(buf[0..n]) catch return ws.close();
        }
    }
};

const testing = std.testing;

test "Rex Blocks: old connections, unknown creators and missing methods hide unsupported services" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const value = try std.json.parseFromSliceLeaky(Value, arena.allocator(),
        \\{"creators":[
        \\{"name":"com.superlogical.fs","flavors":[{"flavor":"com.superlogical.fs.browser","ui":["terminal"]},{"flavor":"com.superlogical.fs.fs"}],"api":{"methods":{"download_begin":{}}}},
        \\{"name":"foreign","flavors":[{"flavor":"com.superlogical.audio.speaker"}],"api":{"methods":{"status":{}}}},
        \\{"name":"com.superlogical.tunnel","flavors":[{"flavor":"com.superlogical.tunnel.listen"}],"api":{"methods":{"info":{}}}}]}
    , .{});
    const c = Catalog.read(value, 47);
    try testing.expect(c.browser and c.receive and !c.send and !c.speaker and !c.listen);
    try testing.expect(!Catalog.read(value, 46).browser);
    const no_ui = try std.json.parseFromSliceLeaky(Value, arena.allocator(),
        \\{"creators":[{"name":"com.superlogical.fs","flavors":[{"flavor":"com.superlogical.fs.browser"}]}]}
    , .{});
    try testing.expect(!Catalog.read(no_ui, 47).browser);
}

test "Rex Blocks: the file viewer is offered where the server lists it with a terminal interface (#1331)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const terminal = ",\"ui\":[\"terminal\"]";
    for ([_]struct { creator: []const u8 = prefix ++ "viewer", state: []const u8 = "", flavor: []const u8 = viewer_flavor, ui: []const u8 = terminal, revision: i64 = protocol.block_ui_revision, offered: bool = false }{
        .{ .offered = true },
        .{ .ui = ",\"ui\":[\"map\",\"terminal\"]", .offered = true },
        .{ .state = ",\"availability\":null", .offered = true },
        // The interfaces are listed from this revision on.
        .{ .revision = protocol.block_ui_revision - 1 },
        .{ .revision = 0 },
        .{ .ui = "" },
        .{ .ui = ",\"ui\":[]" },
        .{ .ui = ",\"ui\":[\"map\"]" },
        .{ .flavor = prefix ++ "viewer.other" },
        // Another creator's block of that name is not Rex's viewer, nor is one the file creator lists.
        .{ .creator = "foreign" },
        .{ .creator = prefix ++ "fs" },
        .{ .state = ",\"availability\":{\"state\":\"unavailable\",\"reason\":\"plugin_crashed\"}" },
        .{ .state = ",\"availability\":{\"state\":\"starting\",\"reason\":\"x\"}" },
    }) |case| {
        const text = try std.fmt.allocPrint(a, "{{\"creators\":[{{\"name\":\"{s}\"{s},\"flavors\":[{{\"flavor\":\"{s}\"{s}}}]}}]}}", .{ case.creator, case.state, case.flavor, case.ui });
        errdefer std.debug.print("{s} at {d}\n", .{ text, case.revision });
        const catalog = Catalog.read(try std.json.parseFromSliceLeaky(Value, a, text, .{}), case.revision);
        try testing.expectEqual(Catalog{ .viewer = case.offered }, catalog);
    }
    try testing.expectEqual(Catalog{}, Catalog.read(try std.json.parseFromSliceLeaky(Value, a, "{\"creators\":[]}", .{}), protocol.block_ui_revision));
}

test "Rex Blocks: old and duplicate guide updates cannot rewind the shared step" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    var guide = Guide{};
    for ([_][]const u8{ "{\"generation\":0}", "{\"generation\":4,\"step\":\"files\"}", "{\"generation\":3,\"step\":\"tabs\"}", "{\"generation\":4}" }) |s|
        try guide.update(try std.json.parseFromSliceLeaky(Value, arena.allocator(), s, .{}));
    try testing.expectEqualStrings("files", guide.text[0..guide.len]);
    try testing.expectEqual(4, guide.generation);
}

test "Rex Blocks: bounded audio drops old samples and rejects late, cross-direction and stopped packets" {
    var book = Book{};
    const old = book.begin();
    book.invalidate(true);
    const id = book.begin();
    const slot = book.find(id).?;
    var run = Run{ .core = undefined, .slot = slot, .action = .microphone, .link = book.link, .session = "s", .ready = true };
    slot.run = &run;
    var packet: [Audio.mic_packet]u8 = undefined;
    for (0..7) |i| {
        @memset(&packet, @intCast(i));
        try testing.expectEqual(Audio.mic_packet, book.pcm(id, &packet, true));
    }
    try testing.expectEqual(Audio.mic_packet, run.audio.pop(&packet, 5 * Audio.mic_packet));
    try testing.expect(std.mem.allEqual(u8, &packet, 2));
    var out: [Audio.speaker_packet]u8 = undefined;
    try testing.expectEqual(-1, book.pcm(id, &out, false));
    try testing.expectEqual(-1, book.pcm(old, &packet, true));
    book.stop(id);
    try testing.expectEqual(-1, book.pcm(id, &packet, true));
}

test "Rex Blocks: a reverse request requires this session, client, block, a live owner and a free slot" {
    var core: Core = undefined;
    core.lock = .{};
    var client = "client:a".*;
    core.client_id = &client;
    var book = Book{};
    const slot = book.find(book.begin()).?;
    var run = Run{ .core = &core, .slot = slot, .session = "s", .block = "b", .action = .listen, .ready = true, .link = 1, .connections = 8, .created = true };
    slot.run = &run;
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const event = try std.json.parseFromSliceLeaky(Value, arena.allocator(),
        \\{"block_id":"b","name":"connection_requested","creator_name":"com.superlogical.tunnel","payload":{"client":"client:a","ref":"conn:abc"}}
    , .{});
    book.event(&core, "another", "block_event", event);
    run.block = "other";
    book.event(&core, "s", "block_event", event);
    run.block = "b";
    client[7] = 'b';
    book.event(&core, "s", "block_event", event);
    try testing.expectEqual(0, run.refused);
    client[7] = 'a';
    book.event(&core, "s", "block_event", event);
    try testing.expectEqual(1, run.refused);
    book.event(&core, "s", "block_owner_changed", try std.json.parseFromSliceLeaky(Value, arena.allocator(), "{\"block_id\":\"b\",\"owner\":\"other\"}", .{}));
    try testing.expect(slot.stop and !run.created);
    book.event(&core, "s", "block_event", event);
    try testing.expectEqual(1, run.refused);
}

test "Rex Blocks: old revisions, unknown UI and missing capabilities disable services" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const shell = try std.json.parseFromSliceLeaky(Value, a,
        \\{"creators":[{"name":"com.superlogical.terminal","flavors":[{"flavor":"com.superlogical.terminal.shell","ui":["terminal"]}]}]}
    , .{});
    try testing.expect(Catalog.read(shell, 47).shell and Catalog.read(shell, 46).shell);
    const unknown = try std.json.parseFromSliceLeaky(Value, a,
        \\{"creators":[
        \\{"name":"com.superlogical.terminal","flavors":[{"flavor":"com.superlogical.terminal.shell","ui":["map"]}]},
        \\{"name":"com.superlogical.fs","flavors":[{"flavor":"com.superlogical.fs.browser","ui":["map"]}]}]}
    , .{});
    const unknown_catalog = Catalog.read(unknown, 47);
    try testing.expect(!unknown_catalog.shell and !unknown_catalog.browser);
    try testing.expect(Catalog.read(unknown, 46).shell);
    const services = try std.json.parseFromSliceLeaky(Value, a,
        \\{"creators":[
        \\{"name":"com.superlogical.audio","flavors":[{"flavor":"com.superlogical.audio.microphone"},{"flavor":"com.superlogical.audio.speaker"}],"api":{"methods":{"status":{}},"events":{"status_changed":{}}}},
        \\{"name":"com.superlogical.onboarding","flavors":[{"flavor":"com.superlogical.onboarding.onboarding"}],"api":{"methods":{"state":{},"set_step":{}},"events":{"step_changed":{}}}},
        \\{"name":"com.superlogical.tunnel","flavors":[{"flavor":"com.superlogical.tunnel.listen"}],"api":{"methods":{"info":{}},"events":{"connection_requested":{}}}}]}
    , .{});
    const at40 = Catalog.read(services, 40);
    try testing.expect(at40.microphone and at40.speaker and at40.guide and at40.listen);
    const at39 = Catalog.read(services, 39);
    try testing.expect(!at39.microphone and !at39.speaker);
    const at14 = Catalog.read(services, 14);
    try testing.expect(at14.listen and !at14.microphone and !at14.speaker);
    try testing.expect(!Catalog.read(services, 13).listen);
    const missing = try std.json.parseFromSliceLeaky(Value, a,
        \\{"creators":[
        \\{"name":"com.superlogical.audio","flavors":[{"flavor":"com.superlogical.audio.microphone"}],"api":{"events":{"status_changed":{}}}},
        \\{"name":"com.superlogical.audio","flavors":[{"flavor":"com.superlogical.audio.speaker"}],"api":{"methods":{"status":{}}}},
        \\{"name":"com.superlogical.onboarding","flavors":[{"flavor":"com.superlogical.onboarding.onboarding"}],"api":{"methods":{"state":{},"set_step":{}}}}]}
    , .{});
    const missing_catalog = Catalog.read(missing, 47);
    try testing.expect(!missing_catalog.microphone and !missing_catalog.speaker and !missing_catalog.guide);
    // A creator the server says is unavailable offers nothing, whatever its API lists.
    const unavailable = try std.json.parseFromSliceLeaky(Value, a,
        \\{"creators":[
        \\{"name":"com.superlogical.tunnel","availability":{"state":"unavailable"},"flavors":[{"flavor":"com.superlogical.tunnel.listen"}],"api":{"methods":{"info":{}},"events":{"connection_requested":{}}}},
        \\{"name":"com.superlogical.fs","availability":{"state":"unavailable"},"flavors":[{"flavor":"com.superlogical.fs.fs"}],"api":{"methods":{"upload_begin":{},"download_begin":{}}}}]}
    , .{});
    const unavailable_catalog = Catalog.read(unavailable, 47);
    try testing.expect(!unavailable_catalog.listen and !unavailable_catalog.send and !unavailable_catalog.receive);
}

test "Rex Blocks: an audio block an earlier stream of this phone left behind is closed on the listing, and another client's keeps the service busy" {
    var core: Core = undefined;
    core.lock = .{};
    core.services = .{};
    var client = "client:a".*;
    core.client_id = &client;
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const flavor = prefix ++ "audio.microphone";
    // The stream that asks is a run of this phone's book, as it is when it asks, and has no block of
    // its own yet: that alone does not keep the listing's block from being left behind.
    const t = core.services.begin();
    const s = core.services.find(t).?;
    var run = Run{ .core = &core, .slot = s, .session = "s", .action = .microphone, .ready = true, .link = core.services.link };
    s.run = &run;
    // Still this client's, with no other run of this phone holding it: left behind, and this run's to close.
    for ([_][]const u8{
        "{\"block_id\":\"block:old\",\"flavor\":\"" ++ flavor ++ "\",\"owner\":\"client:a\"}",
        "{\"block_id\":\"block:old\",\"flavor\":\"" ++ flavor ++ "\"}",
    }) |text| {
        const left = run.leftBehind(try std.json.parseFromSliceLeaky(Value, a, text, .{}));
        try testing.expect(left != null);
        try testing.expectEqualStrings("block:old", left.?);
    }
    // Another client's, an owner that cannot be read, or a block with no name: the service is busy.
    for ([_][]const u8{
        "{\"block_id\":\"block:old\",\"flavor\":\"" ++ flavor ++ "\",\"owner\":\"client:b\"}",
        "{\"block_id\":\"block:old\",\"flavor\":\"" ++ flavor ++ "\",\"owner\":7}",
        "{\"flavor\":\"" ++ flavor ++ "\",\"owner\":\"client:a\"}",
        "{\"block_id\":\"\",\"flavor\":\"" ++ flavor ++ "\"}",
    }) |text| try testing.expect(run.leftBehind(try std.json.parseFromSliceLeaky(Value, a, text, .{})) == null);
    // A block another run of this phone holds is that run's to end, whoever the listing names as its
    // owner. So is one that a run is still waiting to be named: it may be that one.
    const held = try std.json.parseFromSliceLeaky(Value, a, "{\"block_id\":\"block:old\",\"flavor\":\"" ++ flavor ++ "\",\"owner\":\"client:a\"}", .{});
    const u = core.services.begin();
    const o = core.services.find(u).?;
    var other = Run{ .core = &core, .slot = o, .session = "s", .block = "block:old", .action = .guide, .ready = true, .link = core.services.link };
    o.run = &other;
    try testing.expect(run.leftBehind(held) == null);
    other.block = "";
    try testing.expect(run.leftBehind(held) == null);
}

test "Rex Blocks: a service block that runs on another host of the server is not this phone's to wait for or to close (#1343)" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const flavor = prefix ++ "audio.speaker";
    for ([_]struct { flavor: []const u8 = flavor, says: []const u8, own: bool }{
        .{ .says = "", .own = true },
        .{ .says = ",\"host\":null", .own = true },
        // What a machine calls itself is in every row and names no other host.
        .{ .says = ",\"host_id\":\"e547edbc\"", .own = true },
        .{ .says = ",\"host\":\"host:b\"", .own = false },
        // A host that cannot be read is not taken for the server's own machine.
        .{ .says = ",\"host\":7", .own = false },
        .{ .flavor = prefix ++ "audio.microphone", .says = "", .own = false },
    }) |case| {
        const text = try std.fmt.allocPrint(arena.allocator(), "{{\"block_id\":\"block:s\",\"flavor\":\"{s}\"{s}}}", .{ case.flavor, case.says });
        try testing.expectEqual(case.own, Run.ofService(try std.json.parseFromSliceLeaky(Value, arena.allocator(), text, .{}), flavor));
    }
}

test "Rex Blocks: guide serializes requests and handles events monotonically" {
    var core: Core = undefined;
    core.lock = .{};
    var client = "client:a".*;
    core.client_id = &client;
    var book = Book{};
    const id = book.begin();
    const slot = book.find(id).?;
    var run = Run{ .core = &core, .slot = slot, .session = "s", .block = "b", .action = .guide, .ready = true, .link = book.link };
    slot.run = &run;
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    try run.guide.update(try std.json.parseFromSliceLeaky(Value, a, "{\"generation\":1,\"step\":\"tabs\"}", .{}));
    try testing.expect(book.step(id, 1, "files"));
    try testing.expect(!book.step(id, 1, "ports"));
    run.next = null;
    run.pending = true;
    try testing.expect(!book.step(id, 1, "files"));
    run.pending = false;
    try testing.expect(!book.step(id, 0, "files"));
    try testing.expect(book.step(id, 1, "files"));
    const stale = try std.json.parseFromSliceLeaky(Value, a,
        \\{"block_id":"b","creator_name":"com.superlogical.onboarding","name":"step_changed","payload":{"generation":0,"step":"ports"}}
    , .{});
    run.changed = false;
    book.event(&core, "s", "block_event", stale);
    try testing.expectEqual(@as(i64, 1), run.guide.generation);
    try testing.expect(run.next != null);
    try testing.expectEqualStrings("files", run.next.?);
    try testing.expect(!run.changed);
    const newer = try std.json.parseFromSliceLeaky(Value, a,
        \\{"block_id":"b","creator_name":"com.superlogical.onboarding","name":"step_changed","payload":{"generation":2,"step":"audio"}}
    , .{});
    book.event(&core, "s", "block_event", newer);
    try testing.expectEqual(@as(i64, 2), run.guide.generation);
    try testing.expectEqualStrings("audio", run.guide.text[0..run.guide.len]);
    try testing.expect(run.next == null and run.changed);
    const malformed = try std.json.parseFromSliceLeaky(Value, a,
        \\{"block_id":"b","creator_name":"com.superlogical.onboarding","name":"step_changed","payload":{"step":"ports"}}
    , .{});
    book.event(&core, "s", "block_event", malformed);
    try testing.expect(run.refresh);
    try testing.expect(!book.step(id, 2, "ports"));
    try testing.expectError(error.BadAnswer, run.guide.update(try std.json.parseFromSliceLeaky(Value, a, "{\"generation\":3,\"step\":7}", .{})));
    try testing.expectEqual(@as(i64, 2), run.guide.generation);
    const wrong = try std.json.parseFromSliceLeaky(Value, a,
        \\{"block_id":"b","creator_name":"com.superlogical.other","name":"step_changed","payload":{"generation":3,"step":"ports"}}
    , .{});
    book.event(&core, "s", "block_event", wrong);
    try testing.expectEqual(@as(i64, 2), run.guide.generation);
    // A guide is anyone's to hold. An owner change that names another client, or no one, leaves the
    // block with them and the guide goes on. A stream ends on the same word, since it cannot be used
    // without knowing whose block it is.
    for ([_][]const u8{
        "{\"block_id\":\"b\",\"owner\":\"client:b\"}",
        "{\"block_id\":\"b\"}",
    }) |text| {
        run.created = true;
        slot.stop = false;
        book.event(&core, "s", "block_owner_changed", try std.json.parseFromSliceLeaky(Value, a, text, .{}));
        try testing.expect(!slot.stop and !run.created);
        var other = Book{};
        const t = other.begin();
        const s = other.find(t).?;
        var mic = Run{ .core = &core, .slot = s, .session = "s", .block = "b", .action = .microphone, .ready = true, .link = other.link, .created = true };
        s.run = &mic;
        other.event(&core, "s", "block_owner_changed", try std.json.parseFromSliceLeaky(Value, a, text, .{}));
        try testing.expect(s.stop and !mic.created);
    }
}

test "Rex Blocks: receive accepts one safe path and rejects roots, dot components and patterns" {
    for ([_][]const u8{ "/home/user/file.tar", "~/reports", "~//reports", "/a/.hidden", "~/a/b" }) |path|
        try testing.expect(receivePath(path));
    for ([_][]const u8{
        "",    "/",    "~",        "~/",       "//",       "~/foo/", "/foo/",          ".",    "..",       "/.",      "/..", "/a/./b", "/a/../b",
        "~/.", "~/..", "~/a/../b", "/a/file*", "/a/file?", "/a/[x]", "/a/back\\slash", "/a/ ", "relative", "~user/x",
    }) |path| try testing.expect(!receivePath(path));
    var leaf: [300]u8 = undefined;
    @memset(&leaf, 'a');
    leaf[0] = '/';
    try testing.expect(!receivePath(leaf[0..]));
    var huge: [4100]u8 = undefined;
    @memset(&huge, 'a');
    huge[0] = '/';
    try testing.expect(!receivePath(huge[0..]));
}

test "Rex Blocks: reverse listen validates info and rejects duplicate or malformed requests" {
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    const ok = try std.json.parseFromSliceLeaky(Value, a,
        \\{"flavor":"listen","address":"127.0.0.1:8080","last_owner":"client:a"}
    , .{});
    try testing.expect(listenInfoOk(ok, "127.0.0.1:8080", "client:a"));
    try testing.expect(!listenInfoOk(ok, "127.0.0.1:8081", "client:a"));
    try testing.expect(!listenInfoOk(ok, "127.0.0.1:8080", "client:b"));
    const off = try std.json.parseFromSliceLeaky(Value, a,
        \\{"flavor":"listen","address":"127.0.0.1:8080","last_owner":"client:a","ssh_agent":false}
    , .{});
    try testing.expect(listenInfoOk(off, "127.0.0.1:8080", "client:a"));
    const on = try std.json.parseFromSliceLeaky(Value, a,
        \\{"flavor":"listen","address":"127.0.0.1:8080","last_owner":"client:a","ssh_agent":true}
    , .{});
    try testing.expect(!listenInfoOk(on, "127.0.0.1:8080", "client:a"));
    const bad = try std.json.parseFromSliceLeaky(Value, a,
        \\{"flavor":"listen","address":"127.0.0.1:8080","last_owner":"client:a","ssh_agent":"yes"}
    , .{});
    try testing.expect(!listenInfoOk(bad, "127.0.0.1:8080", "client:a"));
    const wrong = try std.json.parseFromSliceLeaky(Value, a,
        \\{"flavor":"dial","address":"127.0.0.1:8080","last_owner":"client:a"}
    , .{});
    try testing.expect(!listenInfoOk(wrong, "127.0.0.1:8080", "client:a"));
    const missing_owner = try std.json.parseFromSliceLeaky(Value, a,
        \\{"flavor":"listen","address":"127.0.0.1:8080"}
    , .{});
    try testing.expect(!listenInfoOk(missing_owner, "127.0.0.1:8080", "client:a"));

    var core: Core = undefined;
    core.lock = .{};
    var client = "client:a".*;
    core.client_id = &client;
    var book = Book{};
    const id = book.begin();
    const slot = book.find(id).?;
    var run = Run{ .core = &core, .slot = slot, .session = "s", .block = "b", .action = .listen, .ready = true, .link = book.link, .connections = 1, .created = true };
    slot.run = &run;
    var active = "conn:abc".*;
    run.refs[0] = active[0..];
    const dup = try std.json.parseFromSliceLeaky(Value, a,
        \\{"block_id":"b","name":"connection_requested","creator_name":"com.superlogical.tunnel","payload":{"client":"client:a","ref":"conn:abc"}}
    , .{});
    book.event(&core, "s", "block_event", dup);
    try testing.expectEqual(@as(u8, 1), run.connections);
    try testing.expectEqual(@as(u32, 0), run.refused);
    for ([_][]const u8{
        "{\"block_id\":\"b\",\"name\":\"connection_requested\",\"creator_name\":\"com.superlogical.tunnel\",\"payload\":{\"client\":\"client:a\",\"ref\":\"conn:\"}}",
        "{\"block_id\":\"b\",\"name\":\"connection_requested\",\"creator_name\":\"com.superlogical.tunnel\",\"payload\":{\"client\":\"client:a\",\"ref\":\"conn:bad ref\"}}",
        "{\"block_id\":\"b\",\"name\":\"connection_requested\",\"creator_name\":\"com.superlogical.tunnel\",\"payload\":{\"ref\":\"conn:def\"}}",
        "{\"block_id\":\"b\",\"name\":\"connection_requested\",\"creator_name\":\"com.superlogical.other\",\"payload\":{\"client\":\"client:a\",\"ref\":\"conn:def\"}}",
        "{\"block_id\":\"b\",\"name\":\"other\",\"creator_name\":\"com.superlogical.tunnel\",\"payload\":{\"client\":\"client:a\",\"ref\":\"conn:def\"}}",
    }) |text| book.event(&core, "s", "block_event", try std.json.parseFromSliceLeaky(Value, a, text, .{}));
    try testing.expectEqual(@as(u8, 1), run.connections);
    try testing.expectEqual(@as(u32, 0), run.refused);
    const dropped_other = try std.json.parseFromSliceLeaky(Value, a,
        \\{"event_type":"block_event","session_id":"s","block_id":"other","block_event_name":"connection_requested"}
    , .{});
    book.event(&core, "s", "event_dropped", dropped_other);
    try testing.expect(!slot.stop);
    book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a, "{\"event_type\":\"hosts_changed\"}", .{}));
    try testing.expect(!slot.stop);
    const dropped_ours = try std.json.parseFromSliceLeaky(Value, a,
        \\{"event_type":"block_event","session_id":"s","block_id":"b","block_event_name":"connection_requested"}
    , .{});
    book.event(&core, "s", "event_dropped", dropped_ours);
    try testing.expect(slot.stop);

    var book2 = Book{};
    const id2 = book2.begin();
    const slot2 = book2.find(id2).?;
    var run2 = Run{ .core = &core, .slot = slot2, .session = "s", .block = "b", .action = .listen, .ready = true, .link = book2.link, .created = true };
    slot2.run = &run2;
    book2.event(&core, "s", "block_owner_changed", try std.json.parseFromSliceLeaky(Value, a, "{\"block_id\":\"b\",\"owner\":\"client:a\"}", .{}));
    try testing.expect(!slot2.stop and run2.created);
    book2.event(&core, "s", "block_owner_changed", try std.json.parseFromSliceLeaky(Value, a, "{\"block_id\":\"b\"}", .{}));
    try testing.expect(slot2.stop and !run2.created);

    var book3 = Book{};
    const id3 = book3.begin();
    const slot3 = book3.find(id3).?;
    var run3 = Run{ .core = &core, .slot = slot3, .session = "s", .block = "b", .action = .listen, .ready = true, .link = book3.link, .created = true };
    slot3.run = &run3;
    book3.event(&core, "s", "block_availability_changed", try std.json.parseFromSliceLeaky(Value, a, "{\"block_id\":\"b\"}", .{}));
    try testing.expect(!slot3.stop);
    book3.event(&core, "s", "block_availability_changed", try std.json.parseFromSliceLeaky(Value, a, "{\"block_id\":\"b\",\"availability\":{\"state\":\"unavailable\"}}", .{}));
    try testing.expect(slot3.stop);
}

test "Rex Blocks: audio rejects missing owner, readiness or stream and stops on loss" {
    var core: Core = undefined;
    core.lock = .{};
    var client = "client:a".*;
    core.client_id = &client;
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var book = Book{};
    const id = book.begin();
    const slot = book.find(id).?;
    var run = Run{ .core = &core, .slot = slot, .session = "s", .block = "b", .action = .microphone, .ready = true, .link = book.link, .created = true };
    slot.run = &run;
    const ok = try std.json.parseFromSliceLeaky(Value, a,
        \\{"flavor":"microphone","ready":true,"listening":true,"source":{"client_id":"client:a","streaming":true}}
    , .{});
    try run.checkAudio(ok, true);
    try testing.expect(run.in_use and run.changed);
    try testing.expectError(error.NoSource, run.checkAudio(try std.json.parseFromSliceLeaky(Value, a, "{\"flavor\":\"microphone\",\"ready\":true}", .{}), true));
    try testing.expectError(error.NoSource, run.checkAudio(try std.json.parseFromSliceLeaky(Value, a, "{\"flavor\":\"microphone\",\"ready\":true,\"source\":{}}", .{}), true));
    try testing.expectError(error.NotOwner, run.checkAudio(try std.json.parseFromSliceLeaky(Value, a, "{\"flavor\":\"microphone\",\"ready\":true,\"source\":{\"client_id\":\"client:b\",\"streaming\":true}}", .{}), true));
    try testing.expectError(error.BadAnswer, run.checkAudio(try std.json.parseFromSliceLeaky(Value, a, "{\"flavor\":\"speaker\",\"ready\":true,\"source\":{\"client_id\":\"client:a\",\"streaming\":true}}", .{}), true));
    try testing.expectError(error.Starting, run.checkAudio(try std.json.parseFromSliceLeaky(Value, a, "{\"flavor\":\"microphone\",\"ready\":false,\"source\":{\"client_id\":\"client:a\"},\"problems\":[{\"code\":\"starting\"}]}", .{}), false));
    try testing.expectError(error.NoDevice, run.checkAudio(try std.json.parseFromSliceLeaky(Value, a, "{\"flavor\":\"microphone\",\"ready\":false,\"source\":{\"client_id\":\"client:a\"}}", .{}), false));
    try testing.expectError(error.NoDevice, run.checkAudio(try std.json.parseFromSliceLeaky(Value, a, "{\"flavor\":\"microphone\",\"ready\":true,\"source\":{\"client_id\":\"client:a\"}}", .{}), true));
    try run.checkAudio(try std.json.parseFromSliceLeaky(Value, a, "{\"flavor\":\"microphone\",\"ready\":true,\"source\":{\"client_id\":\"client:a\"}}", .{}), false);
    const lost_owner = try std.json.parseFromSliceLeaky(Value, a,
        \\{"block_id":"b","creator_name":"com.superlogical.audio","name":"status_changed","payload":{"flavor":"microphone","ready":true,"source":{"client_id":"client:b","streaming":true}}}
    , .{});
    book.event(&core, "s", "block_event", lost_owner);
    try testing.expect(slot.stop and !run.created);
    for ([_][]const u8{
        "{\"block_id\":\"b\",\"creator_name\":\"com.superlogical.audio\",\"name\":\"status_changed\",\"payload\":{\"flavor\":\"microphone\",\"ready\":false,\"source\":{\"client_id\":\"client:a\"}}}",
        "{\"block_id\":\"b\",\"creator_name\":\"com.superlogical.audio\",\"name\":\"status_changed\",\"payload\":{\"flavor\":\"microphone\",\"ready\":true,\"source\":{\"client_id\":\"client:a\",\"streaming\":false}}}",
        "{\"block_id\":\"b\",\"creator_name\":\"com.superlogical.audio\",\"name\":\"status_changed\",\"payload\":{\"flavor\":\"microphone\",\"ready\":true,\"source\":{\"client_id\":\"client:a\"}}}",
    }) |text| {
        var b = Book{};
        const t = b.begin();
        const s = b.find(t).?;
        var r = Run{ .core = &core, .slot = s, .session = "s", .block = "b", .action = .microphone, .ready = true, .link = b.link, .created = true };
        s.run = &r;
        b.event(&core, "s", "block_event", try std.json.parseFromSliceLeaky(Value, a, text, .{}));
        try testing.expect(s.stop);
    }
    var b2 = Book{};
    const t2 = b2.begin();
    const s2 = b2.find(t2).?;
    var r2 = Run{ .core = &core, .slot = s2, .session = "s", .block = "b", .action = .microphone, .ready = false, .link = b2.link, .created = true };
    s2.run = &r2;
    const starting = try std.json.parseFromSliceLeaky(Value, a,
        \\{"block_id":"b","creator_name":"com.superlogical.audio","name":"status_changed","payload":{"flavor":"microphone","ready":false,"source":{"client_id":"client:a"},"problems":[{"code":"starting"}]}}
    , .{});
    b2.event(&core, "s", "block_event", starting);
    try testing.expect(!s2.stop);
    const no_payload = try std.json.parseFromSliceLeaky(Value, a,
        \\{"block_id":"b","creator_name":"com.superlogical.audio","name":"status_changed"}
    , .{});
    b2.event(&core, "s", "block_event", no_payload);
    try testing.expect(s2.stop);
    // The first status naming another client as the source ends the run there, and the block it
    // made stays with that client. A status that names no source, or a device not ready, leaves
    // the block this run's to close.
    for ([_]struct { text: []const u8, err: anyerror, ours: bool }{
        .{ .text = "{\"flavor\":\"microphone\",\"ready\":true,\"source\":{\"client_id\":\"client:b\",\"streaming\":true}}", .err = error.NotOwner, .ours = false },
        .{ .text = "{\"flavor\":\"microphone\",\"ready\":true}", .err = error.NoSource, .ours = true },
        .{ .text = "{\"flavor\":\"microphone\",\"ready\":false,\"source\":{\"client_id\":\"client:a\"}}", .err = error.NoDevice, .ours = true },
    }) |case| {
        var b3 = Book{};
        const s3 = b3.find(b3.begin()).?;
        var r3 = Run{ .core = &core, .slot = s3, .session = "s", .block = "b", .action = .microphone, .link = b3.link, .created = true };
        s3.run = &r3;
        try testing.expectError(case.err, r3.firstStatus(try std.json.parseFromSliceLeaky(Value, a, case.text, .{}), false));
        if (case.ours) {
            try testing.expect(!s3.stop and r3.created);
        } else {
            try testing.expect(s3.stop and !r3.created);
            try testing.expectEqual(@as(?anyerror, error.NotOwner), r3.failure);
        }
    }
    var b4 = Book{};
    const s4 = b4.find(b4.begin()).?;
    var r4 = Run{ .core = &core, .slot = s4, .session = "s", .block = "b", .action = .microphone, .link = b4.link, .created = true };
    s4.run = &r4;
    const starting_status = try std.json.parseFromSliceLeaky(Value, a, "{\"flavor\":\"microphone\",\"ready\":false,\"source\":{\"client_id\":\"client:a\"},\"problems\":[{\"code\":\"starting\"}]}", .{});
    // Still starting within its time: asked again, and the run goes on.
    const again = try r4.firstStatus(starting_status, false);
    try testing.expect(again == false and !s4.stop and r4.created);
    try testing.expectError(error.Starting, r4.firstStatus(starting_status, true));
}

test "Rex Blocks: a service this run made is closed unless another client owns it" {
    var core: Core = undefined;
    core.lock = .{};
    var client = "client:a".*;
    core.client_id = &client;
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var book = Book{};
    const slot = book.find(book.begin()).?;
    var run = Run{ .core = &core, .slot = slot, .session = "s", .block = "b", .action = .listen, .link = book.link, .created = true };
    slot.run = &run;
    const Case = struct { listed: []const u8, err: ?anyerror, created: bool };
    for ([_]Case{
        .{ .listed = "{\"block_id\":\"b\",\"owner\":\"client:a\",\"placement\":\"detached\"}", .err = null, .created = true },
        // A server that leaves `placement` out says nothing of it.
        .{ .listed = "{\"block_id\":\"b\",\"owner\":\"client:a\"}", .err = null, .created = true },
        // A server that says nothing of the owner does not name another client: still this run's.
        .{ .listed = "{\"block_id\":\"b\",\"placement\":\"detached\"}", .err = null, .created = true },
        // Listed in a form this run cannot use: refused, and still closed with the run.
        .{ .listed = "{\"block_id\":\"b\",\"owner\":\"client:a\",\"placement\":\"tiled\"}", .err = error.Unavailable, .created = true },
        .{ .listed = "{\"block_id\":\"b\",\"owner\":\"client:a\",\"availability\":{\"state\":\"unavailable\"}}", .err = error.Unavailable, .created = true },
        // Another client's: never closed by this run.
        .{ .listed = "{\"block_id\":\"b\",\"owner\":\"client:b\",\"placement\":\"detached\"}", .err = error.NotOwner, .created = false },
        // An owner that is not a name is not this client's.
        .{ .listed = "{\"block_id\":\"b\",\"owner\":7}", .err = error.NotOwner, .created = false },
    }) |case| {
        run.created = true;
        const outcome: ?anyerror = if (run.checkListed(try std.json.parseFromSliceLeaky(Value, a, case.listed, .{}))) null else |err| err;
        try testing.expectEqual(case.err, outcome);
        try testing.expectEqual(case.created, run.created);
    }
    // The listener this run made: another client's is let go, and one whose owner the server
    // did not name stays this run's to close when the check after it fails.
    for ([_]struct { info: []const u8, ours: bool }{
        .{ .info = "{\"last_owner\":\"client:a\"}", .ours = true },
        .{ .info = "{\"last_owner\":\"client:b\"}", .ours = false },
        .{ .info = "{\"last_owner\":null}", .ours = true },
        .{ .info = "{\"last_owner\":\"\"}", .ours = true },
        .{ .info = "{}", .ours = true },
    }) |case| {
        run.created = true;
        try testing.expectEqual(case.ours, run.listenerOurs(try std.json.parseFromSliceLeaky(Value, a, case.info, .{})));
        try testing.expectEqual(case.ours, run.created);
    }
}

test "Rex Blocks: transfer ownership loss aborts active stream and stops closing the block" {
    var core: Core = undefined;
    core.lock = .{};
    var client = "client:a".*;
    core.client_id = &client;
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    for ([_]Action{ .send, .receive }) |action| {
        var book = Book{};
        const id = book.begin();
        const slot = book.find(id).?;
        var run = Run{ .core = &core, .slot = slot, .session = "s", .block = "b", .action = action, .ready = true, .link = book.link, .created = true };
        slot.run = &run;
        try testing.expect(Run.active(&run));
        book.event(&core, "s", "block_owner_changed", try std.json.parseFromSliceLeaky(Value, a,
            \\{"block_id":"b","owner":"client:b"}
        , .{}));
        try testing.expect(slot.stop and !run.created);
        try testing.expectEqual(@as(?anyerror, error.NotOwner), run.failure);
        try testing.expect(!Run.active(&run));
    }
    var book = Book{};
    const id = book.begin();
    const slot = book.find(id).?;
    var run = Run{ .core = &core, .slot = slot, .session = "s", .block = "b", .action = .send, .ready = true, .link = book.link, .created = true };
    slot.run = &run;
    // A dropped progress event says nothing of the owner: the run ends, and the block it made is
    // still its own to close.
    book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a,
        \\{"event_type":"block_event","session_id":"s","block_id":"b","block_event_name":"progress"}
    , .{}));
    try testing.expect(slot.stop and run.created);
    try testing.expectEqual(@as(?anyerror, error.EventsLost), run.failure);
    try testing.expect(!Run.active(&run));
    // A dropped report of an owner change leaves the owner unknown, and so does a drop that does
    // not say of what: the block is no longer this run's to close.
    for ([_][]const u8{
        "{\"event_type\":\"block_owner_changed\",\"session_id\":\"s\",\"block_id\":\"b\"}",
        "{\"session_id\":\"s\",\"block_id\":\"b\"}",
    }) |text| {
        var lost_book = Book{};
        const lost_slot = lost_book.find(lost_book.begin()).?;
        var lost = Run{ .core = &core, .slot = lost_slot, .session = "s", .block = "b", .action = .listen, .ready = true, .link = lost_book.link, .created = true };
        lost_slot.run = &lost;
        lost_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a, text, .{}));
        try testing.expect(lost_slot.stop and !lost.created);
        try testing.expectEqual(@as(?anyerror, error.EventsLost), lost.failure);
    }
    // A run that already stopped, tidying what it made, still gives up its block when the server
    // names another client, by an event for it or for the whole session, or says an event that
    // could have was dropped. A dropped data event still says nothing of the owner.
    const Stopped = struct { action: Action, kind: []const u8, text: []const u8, created: bool };
    for ([_]Stopped{
        .{ .action = .send, .kind = "event_dropped", .text = "{\"event_type\":\"block_owner_changed\",\"session_id\":\"s\",\"block_id\":\"b\"}", .created = false },
        .{ .action = .send, .kind = "event_dropped", .text = "{\"event_type\":\"block_event\",\"session_id\":\"s\",\"block_id\":\"b\",\"block_event_name\":\"progress\"}", .created = true },
        .{ .action = .send, .kind = "event_dropped", .text = "{\"event_type\":\"block_owner_changed\",\"session_id\":\"s\"}", .created = false },
        .{ .action = .send, .kind = "event_dropped", .text = "{\"event_type\":\"block_event\",\"session_id\":\"s\",\"block_event_name\":\"title_changed\"}", .created = true },
        .{ .action = .send, .kind = "block_owner_changed", .text = "{\"block_id\":\"other\",\"owner\":\"client:b\"}", .created = true },
        .{ .action = .microphone, .kind = "block_event", .text = "{\"block_id\":\"b\",\"name\":\"status_changed\",\"payload\":{\"source\":{\"client_id\":\"client:b\"}}}", .created = false },
        .{ .action = .microphone, .kind = "block_event", .text = "{\"block_id\":\"b\",\"name\":\"status_changed\",\"payload\":{\"source\":{\"client_id\":\"client:a\"}}}", .created = true },
        .{ .action = .microphone, .kind = "block_event", .text = "{\"block_id\":\"b\",\"name\":\"status_changed\",\"payload\":{\"source\":{}}}", .created = true },
    }) |case| {
        var stopped_book = Book{};
        const stopped_slot = stopped_book.find(stopped_book.begin()).?;
        var stopped = Run{ .core = &core, .slot = stopped_slot, .session = "s", .block = "b", .action = case.action, .ready = true, .link = stopped_book.link, .created = true };
        stopped_slot.run = &stopped;
        stopped_slot.stop = true;
        stopped_book.event(&core, null, case.kind, try std.json.parseFromSliceLeaky(Value, a, case.text, .{}));
        try testing.expectEqual(case.created, stopped.created);
        // The stopped branch only gives up the block: nothing of it is a failure of the run.
        try testing.expect(stopped.failure == null and stopped_slot.stop);
    }
}

test "Rex Blocks: a block never asked about is settled by the listing taken before it is closed" {
    var core: Core = undefined;
    core.lock = .{};
    var client = "client:a".*;
    core.client_id = &client;
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();
    var book = Book{};
    const slot = book.find(book.begin()).?;
    var run = Run{ .core = &core, .slot = slot, .session = "s", .block = "b", .action = .listen, .link = book.link, .created = true };
    slot.run = &run;
    const Case = struct { listed: []const u8, created: bool };
    for ([_]Case{
        .{ .listed = "{\"block_id\":\"b\",\"owner\":\"client:b\"}", .created = false },
        .{ .listed = "{\"block_id\":\"b\",\"owner\":7}", .created = false },
        // Not listed, or listed as nothing: there is nothing this run may close.
        .{ .listed = "{\"block_id\":\"other\",\"owner\":\"client:b\"}", .created = false },
        .{ .listed = "{}", .created = false },
        .{ .listed = "{\"block_id\":\"b\",\"owner\":\"client:a\"}", .created = true },
        .{ .listed = "{\"block_id\":\"b\"}", .created = true },
    }) |case| {
        run.created = true;
        run.settledBy(&.{try std.json.parseFromSliceLeaky(Value, a, case.listed, .{})});
        try testing.expectEqual(case.created, run.created);
    }
    // No listing could be had: the block is left as it is.
    run.created = true;
    run.settledBy(null);
    try testing.expect(!run.created);
}

test "Rex Blocks: dropped events use payload session and ignore unrelated drops" {
    var core: Core = undefined;
    core.lock = .{};
    var client = "client:a".*;
    core.client_id = &client;
    var arena: std.heap.ArenaAllocator = .init(testing.allocator);
    defer arena.deinit();
    const a = arena.allocator();

    var guide_book = Book{};
    const guide_id = guide_book.begin();
    const guide_slot = guide_book.find(guide_id).?;
    var guide = Run{ .core = &core, .slot = guide_slot, .session = "s", .block = "b", .action = .guide, .ready = true, .link = guide_book.link };
    guide_slot.run = &guide;
    for ([_][]const u8{
        "{\"event_type\":\"hosts_changed\"}",
        "{\"event_type\":\"block_event\",\"session_id\":\"other\",\"block_id\":\"b\",\"block_event_name\":\"step_changed\"}",
        "{\"event_type\":\"block_event\",\"session_id\":\"s\",\"block_id\":\"other\",\"block_event_name\":\"step_changed\"}",
        "{\"event_type\":\"block_event\",\"session_id\":\"s\",\"block_event_name\":\"title_changed\"}",
    }) |text| {
        guide_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a, text, .{}));
        try testing.expect(!guide.refresh and !guide_slot.stop);
    }
    guide_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a,
        \\{"event_type":"block_event","session_id":"s","block_event_name":"step_changed"}
    , .{}));
    try testing.expect(guide.refresh and !guide_slot.stop);
    // A dropped report of an owner change leaves the guide with whoever holds it. The step is
    // still read again, and the guide is no longer this run's to close.
    guide.created = true;
    guide_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a,
        \\{"event_type":"block_owner_changed","session_id":"s","block_id":"b"}
    , .{}));
    try testing.expect(guide.refresh and !guide.created);
    // For the whole link, a drop that says of what says it is not about this block, unless it is an
    // owner change. One that does not say of what may be: the step is read again, and the guide is
    // no longer this run's to close.
    guide.refresh = false;
    guide_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a,
        \\{"event_type":"block_owner_changed"}
    , .{}));
    try testing.expect(guide.refresh and !guide.created);
    guide.refresh = false;
    guide_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a, "{}", .{}));
    try testing.expect(guide.refresh and !guide.created);
    guide.refresh = false;
    guide.created = true;
    guide_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a,
        \\{"event_type":"block_event","block_event_name":"step_changed"}
    , .{}));
    try testing.expect(!guide.refresh and guide.created);

    // A folder send's fs block: no event of it is waited for but its ownership.
    var passive_book = Book{};
    const passive_slot = passive_book.find(passive_book.begin()).?;
    var passive = Run{ .core = &core, .slot = passive_slot, .session = "s", .block = "b", .action = .send, .link = passive_book.link, .created = true, .passive = true };
    passive_slot.run = &passive;
    for ([_][]const u8{
        "{\"event_type\":\"block_event\",\"session_id\":\"s\",\"block_event_name\":\"title_changed\"}",
        "{\"event_type\":\"block_event\",\"session_id\":\"s\",\"block_id\":\"b\",\"block_event_name\":\"progress\"}",
        "{\"event_type\":\"block_closed\",\"session_id\":\"s\"}",
    }) |text| {
        passive_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a, text, .{}));
        try testing.expect(!passive_slot.stop and passive.created);
    }
    for ([_][]const u8{
        "{\"event_type\":\"block_owner_changed\",\"session_id\":\"s\",\"block_id\":\"b\"}",
        "{\"session_id\":\"s\",\"block_id\":\"b\"}",
    }) |text| {
        passive.created = true;
        passive_slot.stop = false;
        passive_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a, text, .{}));
        try testing.expect(passive_slot.stop and !passive.created);
    }
    // Its own block closing does end the send. The block is gone, so there is nothing to close.
    passive_slot.stop = false;
    passive.created = true;
    passive_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a,
        \\{"event_type":"block_closed","session_id":"s","block_id":"b"}
    , .{}));
    try testing.expect(passive_slot.stop and passive.created);

    const Case = struct { action: Action, event_type: []const u8, name: []const u8, created: bool };
    for ([_]Case{
        .{ .action = .microphone, .event_type = "block_event", .name = "status_changed", .created = false },
        .{ .action = .speaker, .event_type = "block_event", .name = "status_changed", .created = false },
        .{ .action = .listen, .event_type = "block_event", .name = "connection_requested", .created = true },
        .{ .action = .send, .event_type = "block_event", .name = "progress", .created = true },
        .{ .action = .receive, .event_type = "block_owner_changed", .name = "", .created = false },
    }) |case| {
        var book = Book{};
        const id = book.begin();
        const slot = book.find(id).?;
        var run = Run{ .core = &core, .slot = slot, .session = "s", .block = "b", .action = case.action, .ready = true, .link = book.link, .created = true };
        slot.run = &run;
        book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a,
            \\{"event_type":"hosts_changed"}
        , .{}));
        book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a,
            \\{"event_type":"block_event","session_id":"other","block_event_name":"status_changed"}
        , .{}));
        try testing.expect(!slot.stop and run.created);
        const dropped = try std.fmt.allocPrint(a, "{{\"event_type\":\"{s}\",\"session_id\":\"s\",\"block_event_name\":\"{s}\"}}", .{ case.event_type, case.name });
        book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a, dropped, .{}));
        try testing.expect(slot.stop and run.created == case.created);
        try testing.expectEqual(@as(?anyerror, error.EventsLost), run.failure);
        try testing.expect(!Run.active(&run));
    }

    var audio_book = Book{};
    const audio_id = audio_book.begin();
    const audio_slot = audio_book.find(audio_id).?;
    var audio = Run{ .core = &core, .slot = audio_slot, .session = "s", .block = "b", .action = .microphone, .ready = true, .link = audio_book.link, .created = true };
    audio_slot.run = &audio;
    audio_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a,
        \\{"event_type":"block_event","session_id":"s","block_event_name":"title_changed"}
    , .{}));
    try testing.expect(!audio_slot.stop);
    // A drop that says of what not, for the run's session: it ends the run, and the block is no
    // longer its own to close where the owner may have changed with the dropped event.
    const Silent = struct { action: Action, text: []const u8, created: bool };
    for ([_]Silent{
        .{ .action = .listen, .text = "{\"session_id\":\"s\"}", .created = false },
        .{ .action = .microphone, .text = "{\"event_type\":\"block_event\",\"session_id\":\"s\"}", .created = false },
        .{ .action = .send, .text = "{\"event_type\":\"block_event\",\"session_id\":\"s\"}", .created = true },
    }) |case| {
        var quiet_book = Book{};
        const quiet_slot = quiet_book.find(quiet_book.begin()).?;
        var quiet = Run{ .core = &core, .slot = quiet_slot, .session = "s", .block = "b", .action = case.action, .ready = true, .link = quiet_book.link, .created = true };
        quiet_slot.run = &quiet;
        quiet_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a, case.text, .{}));
        try testing.expect(quiet_slot.stop and quiet.created == case.created);
    }
    // A run already stopped keeps its block through a drop for the whole link that says of what,
    // and is no owner change. One that could have carried an owner change still ends its claim.
    var resting_book = Book{};
    const resting_slot = resting_book.find(resting_book.begin()).?;
    var resting = Run{ .core = &core, .slot = resting_slot, .session = "s", .block = "b", .action = .microphone, .ready = true, .link = resting_book.link, .created = true };
    resting_slot.run = &resting;
    resting_slot.stop = true;
    resting_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a, "{\"event_type\":\"hosts_changed\"}", .{}));
    try testing.expect(resting.created);
    resting_book.event(&core, null, "event_dropped", try std.json.parseFromSliceLeaky(Value, a, "{\"event_type\":\"block_owner_changed\"}", .{}));
    try testing.expect(!resting.created);
}

test "Rex Blocks: cancel before ready and late callbacks after stop are inert" {
    var core: Core = undefined;
    core.lock = .{};
    var client = "client:a".*;
    core.client_id = &client;
    var book = Book{};
    const early = book.begin();
    book.stop(early);
    try testing.expect(book.find(early) == null);
    try testing.expect((try book.status(testing.allocator, early)) == null);
    const id = book.begin();
    try testing.expect(id != early);
    const slot = book.find(id).?;
    var run = Run{ .core = &core, .slot = slot, .session = "s", .block = "b", .action = .send, .ready = false, .link = book.link, .created = true };
    slot.run = &run;
    book.stop(id);
    try testing.expect(slot.stop);
    try testing.expect(!Run.active(&run));
    run.in_use = false;
    run.changed = false;
    Run.sent(&run, 128);
    try testing.expect(!run.in_use and !run.changed);
    try testing.expect((try book.status(testing.allocator, id)) == null);
    var empty: [0]u8 = .{};
    try testing.expectEqual(@as(i32, -1), book.pcm(id, &empty, true));
    try testing.expect(!book.step(id, 0, "files"));
}

test "Rex Blocks: a permission pause keeps speaker audio but never capture or new reservations" {
    var book = Book{};
    const mic = book.begin();
    const speaker = book.begin();
    const pending = book.begin();
    var input = Run{ .core = undefined, .session = "s", .link = book.link, .slot = book.find(mic).?, .action = .microphone, .ready = true };
    var output = Run{ .core = undefined, .session = "s", .link = book.link, .slot = book.find(speaker).?, .action = .speaker, .ready = true };
    input.slot.run = &input;
    output.slot.run = &output;
    output.audio.push(&.{ 1, 2, 3, 4 }, Audio.speaker_packet * 5);
    book.pause();
    try testing.expect(book.find(pending) == null);
    var capture: [Audio.mic_packet]u8 = @splat(0);
    try testing.expectEqual(-1, book.pcm(mic, &capture, true));
    var playback: [Audio.speaker_packet]u8 = undefined;
    try testing.expectEqual(4, book.pcm(speaker, &playback, false));
    try testing.expectEqualSlices(u8, &.{ 1, 2, 3, 4 }, playback[0..4]);
    book.stop(speaker);
    try testing.expectEqual(-1, book.pcm(speaker, &playback, false));
}

test "Rex Blocks: a new shown session ends the dialogs' runs and capture, and keeps the speaker" {
    var book = Book{};
    const speaker = book.begin();
    const mic = book.begin();
    const call = book.begin();
    const pending = book.begin();
    var output = Run{ .core = undefined, .session = "s", .link = book.link, .slot = book.find(speaker).?, .action = .speaker, .ready = true };
    var input = Run{ .core = undefined, .session = "s", .link = book.link, .slot = book.find(mic).?, .action = .microphone, .ready = true };
    var browser = Run{ .core = undefined, .session = "s", .link = book.link, .slot = book.find(call).?, .action = .browser, .ready = true };
    output.slot.run = &output;
    input.slot.run = &input;
    browser.slot.run = &browser;
    const scope = book.scope;
    book.reselect();
    try testing.expectEqual(scope + 1, book.scope);
    try testing.expect(book.find(pending) == null);
    try testing.expect(book.find(call).?.stop);
    try testing.expect(!book.find(speaker).?.stop);
    try testing.expect(book.find(mic).?.stop);
    // Another server, a disconnect or the core's end (the model cleared) ends the speaker, as the link's end does.
    book.invalidate(false);
    try testing.expect(book.find(speaker).?.stop);
    // A lost link ends a speaker that was kept.
    var linked = Book{};
    const kept = linked.begin();
    var speaker2 = Run{ .core = undefined, .session = "s", .link = linked.link, .slot = linked.find(kept).?, .action = .speaker, .ready = true };
    speaker2.slot.run = &speaker2;
    linked.invalidate(true);
    try testing.expect(linked.find(kept).?.stop);
    // So does Stop all.
    var second = Book{};
    const again = second.begin();
    var speaker3 = Run{ .core = undefined, .session = "s", .link = second.link, .slot = second.find(again).?, .action = .speaker, .ready = true };
    speaker3.slot.run = &speaker3;
    second.cancel();
    try testing.expect(second.find(again).?.stop);
}

test "Rex Blocks: a received archive is whole only where an archive stops, however it is cut up on its way" {
    const header = struct {
        fn of(comptime size: usize) [512]u8 {
            var h: [512]u8 = @splat(0);
            @memcpy(h[0..5], "notes");
            _ = std.fmt.bufPrint(h[124..136], "{o}", .{size}) catch unreachable;
            return h;
        }
    };
    const empty: [512]u8 = @splat(0);
    const padded = struct {
        fn of(comptime start: []const u8, comptime len: usize) [len]u8 {
            var a: [len]u8 = @splat(0);
            @memcpy(a[0..start.len], start);
            return a;
        }
    };
    const text = padded.of("hello archive", 512);
    const half = padded.of("cut here", 4096);
    const Stream = struct {
        /// Reads the pieces one after the other into a new file, and says whether what it holds is
        /// offered to be saved.
        fn go(pieces: []const []const u8) bool {
            var file = Run.File{ .fd = -1 };
            for (pieces) |piece| file.read(piece);
            return asked(&file);
        }

        /// The same pieces, a byte at a time.
        fn crumb(pieces: []const []const u8) bool {
            var file = Run.File{ .fd = -1 };
            for (pieces) |piece| for (piece) |b| file.read(&.{b});
            return asked(&file);
        }

        /// What the stream asks the file at its end, through the sink a receive gives the download:
        /// true where what it holds may be offered to be saved.
        fn asked(file: *Run.File) bool {
            const sink = Run.File.sink(file);
            if (sink.end == null) return false;
            sink.end.?(sink.ctx) catch return false;
            return true;
        }

        /// Where an archive's own blocks end: the end of its last header or content, before its end blocks.
        fn content(archive: []const u8) usize {
            var end = archive.len;
            while (end != 0 and archive[end - 1] == 0) end -= 1;
            return std.mem.alignForward(usize, end, 512);
        }
    };
    const whole = [_][]const u8{ &header.of(13), &text, &header.of(4096), &half, &empty, &empty };
    try testing.expect(Stream.go(&whole));
    try testing.expect(Stream.crumb(&whole));
    // A writer pads its last record with zeros. Anything else after the end blocks is no archive.
    const pad: [1000]u8 = @splat(0);
    try testing.expect(Stream.go(&whole ++ [_][]const u8{&pad}));
    try testing.expect(!Stream.go(&whole ++ [_][]const u8{"x"}));
    // Cut inside a file's zeros, where the bytes before the cut look like an archive's end: the last
    // header is still owed its content.
    try testing.expect(!Stream.go(&.{ &header.of(13), &text, &header.of(4096), half[0..3000] }));
    // The review's case: small files, then one whose end is zeros, cut where its zeros begin.
    const one = padded.of("a", 512);
    try testing.expect(!Stream.go(&.{ &header.of(1), &one, &header.of(1), &one, &header.of(1), &one, &header.of(4096), half[0..3000] }));
    // Nothing, one end block, or a block's worth less than the end.
    try testing.expect(!Stream.go(&.{}));
    try testing.expect(!Stream.go(&.{&empty}));
    try testing.expect(!Stream.go(whole[0 .. whole.len - 1]));
    // A header whose size is neither octal nor base 256.
    var odd = header.of(13);
    @memcpy(odd[124..130], "twelve");
    try testing.expect(!Stream.go(&.{ &odd, &text, &empty, &empty }));
    // A size in base 256, as a writer gives one too large for octal: 16 bytes of content.
    var wide = header.of(0);
    wide[124] = 0x80;
    wide[135] = 16;
    try testing.expect(Stream.go(&.{ &wide, &text, &empty, &empty }));
    // A size past the limit is no content an archive here can hold.
    wide[124] = 0x80;
    wide[125] = 0xff;
    try testing.expect(!Stream.go(&.{ &wide, &text, &empty, &empty }));
    // A hard link, a symbolic link and a directory hold no content, whatever a writer left in the
    // size field. Read as content, it would take the next entry with it, or the end of the archive.
    // A size written after spaces reads the same.
    const kind = struct {
        fn of(comptime flag: u8, comptime size: usize) [512]u8 {
            var h = header.of(size);
            h[156] = flag;
            return h;
        }
    };
    const links = [_][]const u8{ &header.of(13), &text, &kind.of('1', 13), &kind.of('2', 4096), &kind.of('5', 7), &empty, &empty };
    try testing.expect(Stream.go(&links));
    try testing.expect(Stream.crumb(&links));
    inline for (.{ '1', '2', '3', '4', '5', '6' }) |flag| {
        const ending_links = [_][]const u8{ &kind.of(flag, 4096), &empty, &empty };
        try testing.expect(Stream.go(&ending_links));
        try testing.expect(Stream.crumb(&ending_links));
    }
    var spaced = header.of(0);
    @memcpy(spaced[124..136], "     15     ");
    var odd_text = text;
    @memcpy(odd_text[124..130], "twelve");
    try testing.expect(Stream.go(&.{ &spaced, &odd_text, &empty, &empty }));
    try testing.expect(!Stream.go(&.{ &spaced, &empty, &empty }));
    // An old GNU sparse file keeps its map in blocks of its own, which its size does not count. The
    // header says whether any follow, and each says whether one more does: the content is owed after them.
    const sparse = struct {
        fn head(comptime size: usize, comptime more: bool) [512]u8 {
            var h = kind.of('S', size);
            h[482] = if (more) 1 else 0;
            return h;
        }

        fn map(comptime more: bool) [512]u8 {
            var m: [512]u8 = @splat(0);
            @memcpy(m[0..12], "000000013000");
            @memcpy(m[12..24], "000000000150");
            m[504] = if (more) 1 else 0;
            return m;
        }
    };
    const one_map = [_][]const u8{ &sparse.head(13, true), &sparse.map(false), &text, &empty, &empty };
    const two_maps = [_][]const u8{ &sparse.head(13, true), &sparse.map(true), &sparse.map(false), &text, &empty, &empty };
    try testing.expect(Stream.go(&one_map));
    try testing.expect(Stream.go(&two_maps));
    try testing.expect(Stream.crumb(&two_maps));
    // Without its last map block the content is read where a header stands: no whole archive.
    try testing.expect(!Stream.go(&.{ &sparse.head(13, true), &sparse.map(true), &text, &empty, &empty }));
    // Cut with the content still owed.
    try testing.expect(!Stream.go(two_maps[0 .. two_maps.len - 1]));

    // What tar writers make: ustar, PAX with a long name, GNU with a long name, and GNU sparse files
    // made by GNU tar 1.35, one whose map fits in its header and one with a map block of its own. Each
    // is whole in one piece, in pieces of a thousand bytes and in pieces of seven. Without its end
    // blocks, with one of them, or one byte short of both, none is whole.
    const archives = [_][]const u8{
        @embedFile("testdata/archive-ustar.tar"),
        @embedFile("testdata/archive-pax.tar"),
        @embedFile("testdata/archive-gnu.tar"),
        @embedFile("testdata/archive-gnu-sparse.tar"),
        @embedFile("testdata/archive-gnu-sparse-map.tar"),
    };
    for (archives) |archive| for ([_]usize{ 0, 1000, 7 }) |piece| {
        var file = Run.File{ .fd = -1 };
        var rest = archive;
        while (rest.len != 0) {
            const n = if (piece == 0) rest.len else @min(piece, rest.len);
            file.read(rest[0..n]);
            rest = rest[n..];
        }
        const sink = Run.File.sink(&file);
        try testing.expect(sink.end != null);
        try sink.end.?(sink.ctx);
        const last = Stream.content(archive);
        for ([_]usize{ last, last + 512, last + 1024 - 1 }) |cut| {
            var cut_file = Run.File{ .fd = -1 };
            cut_file.read(archive[0..cut]);
            try testing.expectError(error.Incomplete, Run.File.sink(&cut_file).end.?(@ptrCast(&cut_file)));
        }
    };
}
