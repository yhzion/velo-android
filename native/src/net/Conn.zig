//! Connection to a server locator (`Endpoint.zig`) on `std.Io.net`: TLS over TCP for
//! `https` (`TlsClient.zig`, std's client with stricter certificate checks), plain TCP
//! for `http`, a Unix socket for a path, and for `ssh` the socket the app's SSH pool
//! hands over (a stream to the server's Unix socket on the remote host).
//!
//! One `Conn` may be read by one thread and written by another: the read and write
//! halves keep separate state. Writers must be serialized by the caller.
//! (Exception inherited from std: a TLS 1.3 KeyUpdate that requests a reply rekeys
//! the write half from the reading thread.)
//!
//! A connection made with `Net.limits` is bound by them until `unlimit`: its dial (the
//! name's resolution and every address included), its writes and each of its reads give
//! up with error.Timeout at `until`. Every other connection has no bound.
const std = @import("std");
const TlsClient = @import("TlsClient.zig");
const Bundle = std.crypto.Certificate.Bundle;
const endpoint_mod = @import("Endpoint.zig");
const ports_mod = @import("Ports.zig");
const Endpoint = endpoint_mod.Endpoint;

/// When a connection's time is up: a time on the boot clock, in milliseconds (`afterMs`).
pub const Deadline = i64;

/// A bound on one connection, for one address of a locator that names no port
/// (`Reach.zig`): the dial and every read and write fail with error.Timeout at `until`.
pub const Limits = struct {
    until: Deadline,
};

/// The time `ms` milliseconds from now.
pub fn afterMs(io: std.Io, ms: u32) Deadline {
    return nowMs(io) + ms;
}

/// Milliseconds from now until `deadline`: 0 once it has passed.
pub fn msUntil(io: std.Io, deadline: Deadline) i32 {
    return @intCast(@min(@max(deadline - nowMs(io), 0), std.math.maxInt(i32)));
}

fn nowMs(io: std.Io) i64 {
    return std.Io.Clock.boot.now(io).toMilliseconds();
}

/// How long a dial through a `Dialer` takes at most when nothing bounds the connection.
pub const dial_timeout_ms: u32 = 10_000;

/// How a `Conn` reaches its server.
pub const Net = struct {
    /// Directories of CA certificates; empty → system rescan (host builds). Read for
    /// `https` only. Missing directories and unparsable certificate files are skipped.
    ca_dirs: []const []const u8 = &.{},
    /// Asked first for every TCP connection (`https`, `http`); the system network when
    /// absent or when it declines. Never asked for a Unix socket or `ssh`.
    dialer: ?Dialer = null,
    /// Opens every `ssh` connection; without it they fail with error.SshUnavailable.
    ssh: ?SshDialer = null,
    /// Bound the connection in time (`Limits`): for one address of a locator that names
    /// no port (`Reach.zig`). Null, as for every other connection.
    limits: ?Limits = null,
    /// How long a locator that names no port may take to reach one of its addresses, all
    /// tries together (`Reach.zig`).
    reach_timeout_ms: u32 = ports_mod.timeout_ms,
    /// The ports a locator that names none is tried on; `Ports.candidates` when null.
    candidates: ?*const fn (kind: endpoint_mod.Kind) []const u16 = null,
};

/// Another network to open TCP connections on (the app's tailnet node).
pub const Dialer = struct {
    ctx: ?*anyopaque = null,
    /// A connected stream socket to `host`:`port`, owned by the caller from then on;
    /// null to use the system network instead. The dial gives up with an error once
    /// `timeout_ms` have passed.
    dial: *const fn (ctx: ?*anyopaque, host: []const u8, port: u16, timeout_ms: u32) anyerror!?std.posix.fd_t,
};

/// The app's SSH pool (`sys/ssh.zig`), which logs in, finds the Rex server and carries
/// the stream.
pub const SshDialer = struct {
    ctx: ?*anyopaque = null,
    /// A connected stream socket to the Rex server of the `ssh` locator (trimmed), owned
    /// by the caller from then on. On failure the pool may explain it in `problem`.
    dial: *const fn (ctx: ?*anyopaque, locator: []const u8, problem: *SshProblem) anyerror!std.posix.fd_t,
};

/// Why the SSH pool could not open a stream, in its words: a code, the desktop's
/// sentence, and a one-line command that fixes it ("" when none). Empty `code`: no
/// explanation. Fixed storage, so a dialer can fill it without an allocator.
pub const SshProblem = struct {
    buffer: [capacity]u8 = undefined,
    code_len: usize = 0,
    sentence_len: usize = 0,
    fix_len: usize = 0,

    /// Bytes for code, sentence and fix together.
    pub const capacity = 4096;

    pub fn code(self: *const SshProblem) []const u8 {
        return self.buffer[0..self.code_len];
    }

    pub fn sentence(self: *const SshProblem) []const u8 {
        return self.buffer[self.code_len..][0..self.sentence_len];
    }

    pub fn fix(self: *const SshProblem) []const u8 {
        return self.buffer[self.code_len + self.sentence_len ..][0..self.fix_len];
    }

    /// Keep copies. A fix that does not fit is left out whole (a cut command would do
    /// something else); a sentence that does not fit is cut at a character boundary.
    pub fn set(self: *SshProblem, code_text: []const u8, sentence_text: []const u8, fix_text: []const u8) void {
        const code_part = code_text[0..@min(code_text.len, 64)];
        const room = capacity - code_part.len;
        const fix_part = if (sentence_text.len + fix_text.len <= room) fix_text else "";
        var sentence_part = sentence_text[0..@min(sentence_text.len, room - fix_part.len)];
        if (sentence_part.len < sentence_text.len) {
            var end = sentence_part.len;
            while (end > 0 and (sentence_text[end] & 0xC0) == 0x80) end -= 1;
            sentence_part = sentence_part[0..end];
        }
        @memcpy(self.buffer[0..code_part.len], code_part);
        @memcpy(self.buffer[code_part.len..][0..sentence_part.len], sentence_part);
        @memcpy(self.buffer[code_part.len + sentence_part.len ..][0..fix_part.len], fix_part);
        self.code_len = code_part.len;
        self.sentence_len = sentence_part.len;
        self.fix_len = fix_part.len;
    }

    /// From the pool's error JSON, `{"code","sentence","fix"}`. error.BadProblem (and
    /// an empty problem) when it is not that JSON or names no code.
    pub fn setJson(self: *SshProblem, gpa: std.mem.Allocator, text: []const u8) !void {
        self.* = .{};
        const Fields = struct { code: []const u8 = "", sentence: []const u8 = "", fix: []const u8 = "" };
        const parsed = std.json.parseFromSlice(Fields, gpa, text, .{ .ignore_unknown_fields = true }) catch |err| switch (err) {
            error.OutOfMemory => |e| return e,
            else => return error.BadProblem,
        };
        defer parsed.deinit();
        if (parsed.value.code.len == 0) return error.BadProblem;
        self.set(parsed.value.code, parsed.value.sentence, parsed.value.fix);
    }
};

/// The note of an `ssh` locator in a build without the SSH pool (host builds).
pub const ssh_unavailable = "SSH needs the app's native library.";

/// The bound on a `Conn` while it has one (`Conn.bound`, from `Net.limits`).
const Bound = struct {
    until: Deadline,
    /// The socket reader's and writer's own functions (`VTable`s), put back by
    /// `Conn.unlimit`.
    source: *const std.Io.Reader.VTable,
    sink: *const std.Io.Writer.VTable,
    /// The bounded ones, in use until then: the socket's own, with a wait before each.
    bounded_source: std.Io.Reader.VTable,
    bounded_sink: std.Io.Writer.VTable,
    /// A wait ran out: reads and writes fail with error.Timeout (`Conn.readError`,
    /// `Conn.writeError`).
    timed_out: bool = false,
};

fn boundedStream(r: *std.Io.Reader, w: *std.Io.Writer, limit: std.Io.Limit) error{ ReadFailed, WriteFailed, EndOfStream }!usize {
    const conn = readerConn(r);
    try conn.awaitInput();
    return conn.bound.?.source.stream(r, w, limit);
}

fn boundedReadVec(r: *std.Io.Reader, data: [][]u8) error{ ReadFailed, EndOfStream }!usize {
    const conn = readerConn(r);
    try conn.awaitInput();
    return conn.bound.?.source.readVec(r, data);
}

fn readerConn(r: *std.Io.Reader) *Conn {
    const socket_reader: *std.Io.net.Stream.Reader = @fieldParentPtr("interface", r);
    return @fieldParentPtr("stream_reader", socket_reader);
}

fn boundedDrain(w: *std.Io.Writer, data: []const []const u8, splat: usize) error{WriteFailed}!usize {
    const conn = writerConn(w);
    try conn.awaitOutput();
    return conn.bound.?.sink.drain(w, data, splat);
}

fn boundedFlush(w: *std.Io.Writer) error{WriteFailed}!void {
    const conn = writerConn(w);
    try conn.awaitOutput();
    return conn.bound.?.sink.flush(w);
}

fn writerConn(w: *std.Io.Writer) *Conn {
    const socket_writer: *std.Io.net.Stream.Writer = @fieldParentPtr("interface", w);
    return @fieldParentPtr("stream_writer", socket_writer);
}

pub const Conn = struct {
    gpa: std.mem.Allocator,
    io: std.Io,
    stream: std.Io.net.Stream,
    stream_reader: std.Io.net.Stream.Reader,
    stream_writer: std.Io.net.Stream.Writer,
    /// null for `http` and Unix sockets: callers use the stream itself.
    tls_client: ?TlsClient,
    /// Backing memory of the socket buffers, then (TLS only) the TLS buffers.
    buffers: []u8,
    shut: std.atomic.Value(bool),
    /// Set while `Net.limits` bound the connection, until `unlimit`.
    bound: ?Bound = null,

    const buffer_len = TlsClient.min_buffer_len;
    /// Unconsumed bytes a caller may keep buffered in `reader()` (peeked, not yet
    /// tossed) while asking for more. The TLS layer decrypts a whole record (up to
    /// `buffer_len` bytes) behind them and asserts that it fits. Without TLS they sit
    /// in the socket read buffer.
    pub const max_peek = 16 * 1024;
    const read_buffer_len = buffer_len + max_peek;
    comptime {
        std.debug.assert(buffer_len >= max_peek);
    }

    /// Connect to `locator` over `net`: TLS for `https`, as is for `http`, a Unix socket
    /// path and `ssh`. Fails with error.BadLocator when it does not parse, and with
    /// error.SshUnavailable for `ssh` when `net` has no SSH dialer.
    pub fn open(gpa: std.mem.Allocator, io: std.Io, locator: []const u8, net: Net) !*Conn {
        return openExplained(gpa, io, locator, net, null);
    }

    /// `open` that also says why an `ssh` connection failed, when the SSH pool (or the
    /// lack of one) explains it: `problem` gets a code then, and keeps none otherwise.
    /// A connection with `net.limits` is bound by them until `unlimit`.
    pub fn openExplained(gpa: std.mem.Allocator, io: std.Io, locator: []const u8, net: Net, problem: ?*SshProblem) !*Conn {
        if (problem) |p| p.* = .{};
        const endpoint = endpoint_mod.parse(locator) catch return error.BadLocator;
        const secure = switch (endpoint.kind) {
            .https => true,
            .http, .unix, .ssh => false,
        };
        const now = std.Io.Clock.real.now(io);

        // The bundle is only consulted during the handshake.
        var bundle: Bundle = .empty;
        defer bundle.deinit(gpa);
        if (secure) {
            if (net.ca_dirs.len == 0) {
                try bundle.rescan(gpa, io, now);
            } else {
                for (net.ca_dirs) |dir| try addCaDir(&bundle, gpa, io, now, dir);
            }
            if (bundle.map.count() == 0) return error.NoCaCertificates;
        }
        var bundle_lock: std.Io.RwLock = .init;

        const self = try gpa.create(Conn);
        errdefer gpa.destroy(self);
        const buffers = try gpa.alloc(u8, if (secure) 3 * buffer_len + read_buffer_len else 2 * buffer_len);
        errdefer gpa.free(buffers);

        const stream = if (endpoint.kind == .ssh)
            try connectSsh(locator, net.ssh, problem)
        else
            try connect(gpa, io, endpoint, net);
        errdefer stream.close(io);

        self.* = .{
            .gpa = gpa,
            .io = io,
            .stream = stream,
            .stream_reader = stream.reader(io, buffers[0..buffer_len]),
            .stream_writer = stream.writer(io, buffers[buffer_len..][0..buffer_len]),
            .tls_client = null,
            .buffers = buffers,
            .shut = .init(false),
        };
        // The handshake's reads and writes are bound by the limits, which stay until the
        // owner lifts them (`unlimit`).
        if (net.limits) |limits| {
            self.bound = .{
                .until = limits.until,
                .source = self.stream_reader.interface.vtable,
                .sink = self.stream_writer.interface.vtable,
                .bounded_source = self.stream_reader.interface.vtable.*,
                .bounded_sink = self.stream_writer.interface.vtable.*,
            };
            self.bound.?.bounded_source.stream = boundedStream;
            self.bound.?.bounded_source.readVec = boundedReadVec;
            self.bound.?.bounded_sink.drain = boundedDrain;
            self.bound.?.bounded_sink.flush = boundedFlush;
            self.stream_reader.interface.vtable = &self.bound.?.bounded_source;
            self.stream_writer.interface.vtable = &self.bound.?.bounded_sink;
        }
        if (!secure) return self;

        var entropy: [TlsClient.Options.entropy_len]u8 = undefined;
        io.random(&entropy);
        self.tls_client = TlsClient.init(&self.stream_reader.interface, &self.stream_writer.interface, .{
            .host = .{ .explicit = endpoint.host },
            .ca = .{ .bundle = .{ .gpa = gpa, .io = io, .lock = &bundle_lock, .bundle = &bundle } },
            .write_buffer = buffers[2 * buffer_len ..][0..buffer_len],
            .read_buffer = buffers[3 * buffer_len ..],
            .entropy = &entropy,
            .realtime_now = now,
            // The layer above (WebSocket) frames its own messages and close, so a
            // TCP end-of-stream is reported as end-of-stream, not as a TLS error.
            .allow_truncation_attacks = true,
        }) catch |err| switch (err) {
            error.WriteFailed => return self.writeError(),
            error.ReadFailed => return self.readError(),
            else => |e| return e,
        };
        return self;
    }

    /// Plaintext stream from the server (decrypted when TLS).
    pub fn reader(self: *Conn) *std.Io.Reader {
        if (self.tls_client) |*client| return &client.reader;
        return &self.stream_reader.interface;
    }

    /// Plaintext stream to the server. Nothing is sent before `flush`.
    pub fn writer(self: *Conn) *std.Io.Writer {
        if (self.tls_client) |*client| return &client.writer;
        return &self.stream_writer.interface;
    }

    /// Flush the TLS writer, if any, and the socket writer.
    pub fn flush(self: *Conn) !void {
        if (self.tls_client) |*client| client.writer.flush() catch return self.writeError();
        self.stream_writer.interface.flush() catch return self.writeError();
    }

    /// The cause of an `error.ReadFailed` from `reader()`.
    pub fn readError(self: *Conn) anyerror {
        if (self.bound) |bound| if (bound.timed_out) return error.Timeout;
        if (self.tls_client) |*client| if (client.read_err) |err| return err;
        return self.stream_reader.err orelse error.ReadFailed;
    }

    /// End the limits of `Net`: from now on a read or a write waits for the server as
    /// long as it takes. The owner calls it once the connection answered.
    pub fn unlimit(self: *Conn) void {
        if (self.bound) |bound| {
            self.stream_reader.interface.vtable = bound.source;
            self.stream_writer.interface.vtable = bound.sink;
        }
        self.bound = null;
    }

    /// Wait for the server before the socket is read: no longer than until the bound's
    /// deadline. A wait that ran out fails the read (error.Timeout from `readError`).
    fn awaitInput(self: *Conn) error{ReadFailed}!void {
        const bound = &(self.bound orelse return);
        const left = msUntil(self.io, bound.until);
        if (left == 0) {
            self.ranOut();
            return error.ReadFailed;
        }
        var fds = [_]std.posix.pollfd{.{ .fd = self.stream.socket.handle, .events = std.posix.POLL.IN, .revents = 0 }};
        // Something to read, the end or a failure: the read that follows tells which.
        const ready = std.posix.poll(&fds, left) catch return;
        if (ready == 0) {
            self.ranOut();
            return error.ReadFailed;
        }
    }

    /// Wait for room to write before the socket is written: no longer than until the
    /// bound's deadline. A wait that ran out fails the write (error.Timeout from
    /// `writeError`).
    fn awaitOutput(self: *Conn) error{WriteFailed}!void {
        const bound = &(self.bound orelse return);
        const left = msUntil(self.io, bound.until);
        if (left == 0) {
            self.ranOut();
            return error.WriteFailed;
        }
        var fds = [_]std.posix.pollfd{.{ .fd = self.stream.socket.handle, .events = std.posix.POLL.OUT, .revents = 0 }};
        const ready = std.posix.poll(&fds, left) catch return;
        if (ready == 0) {
            self.ranOut();
            return error.WriteFailed;
        }
    }

    /// A wait ran out: from now on the connection's reads and writes fail with
    /// error.Timeout (`readError`, `writeError`).
    fn ranOut(self: *Conn) void {
        if (self.bound) |*bound| bound.timed_out = true;
    }

    /// The cause of an `error.WriteFailed` from `writer()`.
    pub fn writeError(self: *Conn) anyerror {
        if (self.bound) |bound| if (bound.timed_out) return error.Timeout;
        return self.stream_writer.err orelse error.WriteFailed;
    }

    /// Idempotent; safe to call from another thread to unblock a blocked read
    /// (shuts the socket down, then the owner thread calls deinit).
    pub fn shutdown(self: *Conn) void {
        if (self.shut.swap(true, .acq_rel)) return;
        self.stream.shutdown(self.io, .both) catch {};
    }

    pub fn deinit(self: *Conn) void {
        const gpa = self.gpa;
        self.stream.close(self.io);
        gpa.free(self.buffers);
        gpa.destroy(self);
    }
};

/// Connect to the Unix socket at the endpoint's path, or TCP-connect to its host and
/// port: through `net.dialer` when it takes the connection, else on the system network.
fn connect(gpa: std.mem.Allocator, io: std.Io, endpoint: Endpoint, net: Net) !std.Io.net.Stream {
    if (endpoint.kind == .unix) {
        const address = try std.Io.net.UnixAddress.init(endpoint.path);
        return address.connect(io);
    }
    if (net.dialer) |d| {
        if (try d.dial(d.ctx, endpoint.host, endpoint.port, dialTimeout(io, net.limits))) |fd| {
            // A socket the dialer bridges to its own network (libtailscale: one end of a
            // socketpair); the TCP options below do not apply to it.
            return .{ .socket = .{ .handle = fd, .address = .{ .ip4 = .unspecified(endpoint.port) } } };
        }
    }
    const stream = try connectTcp(gpa, io, endpoint.host, endpoint.port, net.limits);
    configureSocket(stream.socket.handle);
    return stream;
}

/// How long a dial may take: what the connection's bound leaves it (`Limits`), else as
/// long as a dial takes at most.
fn dialTimeout(io: std.Io, limits: ?Limits) u32 {
    const bounded = limits orelse return dial_timeout_ms;
    return @intCast(msUntil(io, bounded.until));
}

/// The stream the SSH pool opens for `locator`.
fn connectSsh(locator: []const u8, ssh: ?SshDialer, problem: ?*SshProblem) !std.Io.net.Stream {
    var scratch: SshProblem = .{};
    const explained = problem orelse &scratch;
    const d = ssh orelse {
        explained.set("ssh_unavailable", ssh_unavailable, "");
        return error.SshUnavailable;
    };
    const fd = try d.dial(d.ctx, std.mem.trim(u8, locator, " \t\r\n"), explained);
    // A problem explains a failure only.
    explained.* = .{};
    // One end of a socketpair the pool bridges to an SSH channel; the TCP options of
    // `connect` do not apply to it.
    return .{ .socket = .{ .handle = fd, .address = .{ .ip4 = .unspecified(0) } } };
}

/// What `getaddrinfo` found for a host: the list (freed by the caller with
/// `freeaddrinfo`), or why nothing came.
const Resolved = struct { first: ?*std.c.addrinfo = null, failure: ?anyerror = null };

/// Resolve `host` for a stream socket. Names are resolved by libc: std's own resolver
/// reads /etc/resolv.conf, which Android does not have (netd resolves names there, and
/// only bionic talks to it). Blocking for as long as the resolver takes.
fn resolve(host: []const u8) Resolved {
    var name: [std.Io.net.HostName.max_len + 1]u8 = undefined;
    if (host.len == 0 or host.len >= name.len) return .{ .failure = error.UnknownHostName };
    @memcpy(name[0..host.len], host);
    name[host.len] = 0;

    const hints: std.c.addrinfo = .{
        .flags = .{},
        .family = std.posix.AF.UNSPEC,
        .socktype = std.posix.SOCK.STREAM,
        .protocol = 0,
        .addrlen = 0,
        .canonname = null,
        .addr = null,
        .next = null,
    };
    var list: ?*std.c.addrinfo = null;
    const rc = std.c.getaddrinfo(@ptrCast(&name), null, &hints, &list);
    if (@intFromEnum(rc) != 0) return .{ .failure = switch (rc) {
        .AGAIN => error.TemporaryNameServerFailure,
        .NONAME, .NODATA => error.UnknownHostName,
        .MEMORY => error.OutOfMemory,
        else => error.NameServerFailure,
    } };
    return .{ .first = list };
}

/// One name resolution on a thread of its own (`resolveBounded`). Exactly one of the two
/// frees it, the one that moves `state` off 0: the thread once it is done (the waiter
/// takes the answer and frees), or the waiter that gave up (the thread frees then).
const Lookup = struct {
    gpa: std.mem.Allocator,
    /// The host, NUL-terminated.
    name: [std.Io.net.HostName.max_len + 1]u8 = undefined,
    /// 0 while the resolver runs, 1 once it is done, 2 once the waiter gave up.
    state: std.atomic.Value(u8) = .init(0),
    first: ?*std.c.addrinfo = null,
    failure: ?anyerror = null,

    fn run(self: *Lookup) void {
        const found = resolve(std.mem.sliceTo(&self.name, 0));
        self.first = found.first;
        self.failure = found.failure;
        // Published. The waiter frees once it sees that; it gave up already if not.
        if (self.state.cmpxchgStrong(0, 1, .acq_rel, .acquire) == null) return;
        self.gpa.destroy(self);
    }

    /// The thread's answer, of a lookup that is done: the caller frees nothing else.
    fn take(self: *Lookup) Resolved {
        const found = Resolved{ .first = self.first, .failure = self.failure };
        self.gpa.destroy(self);
        return found;
    }
};

/// `resolve(host)` waited for no longer than until `deadline`: error.Timeout then, and
/// the thread frees what the resolver finds. A host that cannot be a name, and a thread
/// that cannot be made, give `resolve`'s own answer.
fn resolveBounded(gpa: std.mem.Allocator, io: std.Io, host: []const u8, deadline: Deadline) Resolved {
    if (host.len == 0 or host.len >= std.Io.net.HostName.max_len + 1) return resolve(host);
    const lookup = gpa.create(Lookup) catch return resolve(host);
    lookup.* = .{ .gpa = gpa };
    @memcpy(lookup.name[0..host.len], host);
    lookup.name[host.len] = 0;
    const thread = std.Thread.spawn(.{}, Lookup.run, .{lookup}) catch {
        gpa.destroy(lookup);
        return resolve(host);
    };
    thread.detach();
    while (true) {
        if (lookup.state.load(.acquire) == 1) return lookup.take();
        if (msUntil(io, deadline) == 0) {
            // Done in the meantime, the answer is taken as any other.
            if (lookup.state.cmpxchgStrong(0, 2, .acq_rel, .acquire) != null) return lookup.take();
            return .{ .failure = error.Timeout };
        }
        std.Io.sleep(io, .fromMilliseconds(5), .awake) catch {};
    }
}

/// TCP-connect to `host`:`port`, trying each resolved address in order: all within
/// `limits` when there are any (error.Timeout), the name's resolution included, else as
/// long as each takes.
fn connectTcp(gpa: std.mem.Allocator, io: std.Io, host: []const u8, port: u16, limits: ?Limits) !std.Io.net.Stream {
    const found = if (limits) |bounded| resolveBounded(gpa, io, host, bounded.until) else resolve(host);
    defer if (found.first) |first| std.c.freeaddrinfo(first);

    var last: anyerror = found.failure orelse error.UnknownHostName;
    var next = found.first;
    while (next) |info| : (next = info.next) {
        const sockaddr = info.addr orelse continue;
        var address = std.Io.Threaded.addressFromPosix(@ptrCast(@alignCast(sockaddr)));
        address.setPort(port);
        return connectAddress(io, address, limits) catch |err| {
            last = err;
            continue;
        };
    }
    return last;
}

/// One resolved address, connected as `std.Io` connects it, or within `limits`
/// (error.Timeout): waited for no longer than until the deadline, which every address
/// of the name shares.
fn connectAddress(io: std.Io, address: std.Io.net.IpAddress, limits: ?Limits) !std.Io.net.Stream {
    const bounded = limits orelse return address.connect(io, .{ .mode = .stream });
    var storage: std.Io.Threaded.PosixAddress = undefined;
    const len = std.Io.Threaded.addressToPosix(&address, &storage);
    return connectSockaddr(io, &storage.any, len, bounded.until);
}

/// Connect one socket to `sockaddr`, waiting for the connection no longer than until
/// `deadline`: error.Timeout then, with the socket closed. It does not block until it is
/// connected, so a connection that does not complete can be left behind; it blocks after
/// that, as the streams of `std.Io` need.
fn connectSockaddr(io: std.Io, sockaddr: *const std.c.sockaddr, len: std.c.socklen_t, deadline: Deadline) !std.Io.net.Stream {
    const posix = std.posix;
    const made = posix.system.socket(sockaddr.family, posix.SOCK.STREAM | posix.SOCK.CLOEXEC | posix.SOCK.NONBLOCK, 0);
    switch (posix.errno(made)) {
        .SUCCESS => {},
        .MFILE => return error.ProcessFdQuotaExceeded,
        .NFILE => return error.SystemFdQuotaExceeded,
        .NOBUFS, .NOMEM => return error.SystemResources,
        else => |e| return posix.unexpectedErrno(e),
    }
    const fd: posix.socket_t = @intCast(made);
    var connected = false;
    defer {
        if (!connected) _ = std.c.close(fd);
    }

    while (true) {
        const rc = posix.system.connect(fd, sockaddr, len);
        switch (posix.errno(rc)) {
            // In progress (or made at once, to a local peer): waited for below.
            .SUCCESS, .AGAIN, .ALREADY, .INPROGRESS => break,
            .INTR => continue,
            .ADDRNOTAVAIL => return error.AddressUnavailable,
            .CONNREFUSED => return error.ConnectionRefused,
            .CONNRESET => return error.ConnectionResetByPeer,
            .HOSTUNREACH => return error.HostUnreachable,
            .NETUNREACH => return error.NetworkUnreachable,
            .NETDOWN => return error.NetworkDown,
            .ACCES => return error.AccessDenied,
            else => |e| return posix.unexpectedErrno(e),
        }
    }

    const left = msUntil(io, deadline);
    if (left == 0) return error.Timeout;
    var writable = [_]posix.pollfd{.{ .fd = fd, .events = posix.POLL.OUT, .revents = 0 }};
    if ((try posix.poll(&writable, left)) == 0) return error.Timeout;

    // What became of the connection, once the socket is writable: a refused port, a host
    // that could not be reached in the kernel's own time.
    var code: c_int = 0;
    var code_len: posix.socklen_t = @sizeOf(c_int);
    switch (posix.errno(posix.system.getsockopt(fd, posix.SOL.SOCKET, posix.SO.ERROR, &code, &code_len))) {
        .SUCCESS => {},
        else => |e| return posix.unexpectedErrno(e),
    }
    switch (@as(posix.E, @enumFromInt(code))) {
        .SUCCESS => {},
        .CONNREFUSED => return error.ConnectionRefused,
        .CONNRESET => return error.ConnectionResetByPeer,
        .HOSTUNREACH => return error.HostUnreachable,
        .NETUNREACH => return error.NetworkUnreachable,
        .NETDOWN => return error.NetworkDown,
        .TIMEDOUT => return error.Timeout,
        .ACCES => return error.AccessDenied,
        else => |e| return posix.unexpectedErrno(e),
    }

    // Blocking from here on, for the streams.
    const flags = posix.system.fcntl(fd, posix.F.GETFL, @as(c_uint, 0));
    switch (posix.errno(flags)) {
        .SUCCESS => {},
        else => |e| return posix.unexpectedErrno(e),
    }
    const blocking = @as(c_uint, @intCast(flags)) & ~@as(c_uint, 1 << @bitOffsetOf(posix.O, "NONBLOCK"));
    switch (posix.errno(posix.system.fcntl(fd, posix.F.SETFL, blocking))) {
        .SUCCESS => {},
        else => |e| return posix.unexpectedErrno(e),
    }

    var local: std.Io.Threaded.PosixAddress = undefined;
    var local_len: posix.socklen_t = @sizeOf(std.Io.Threaded.PosixAddress);
    switch (posix.errno(posix.system.getsockname(fd, &local.any, &local_len))) {
        .SUCCESS => {},
        else => |e| return posix.unexpectedErrno(e),
    }
    connected = true;
    return .{ .socket = .{ .handle = fd, .address = std.Io.Threaded.addressFromPosix(&local) } };
}

/// Add every certificate file of `path` (PEM; Android stores one per file, followed
/// by a text dump). Per file, so one unreadable or malformed file does not drop the
/// rest of the store.
fn addCaDir(bundle: *Bundle, gpa: std.mem.Allocator, io: std.Io, now: std.Io.Timestamp, path: []const u8) !void {
    if (!std.Io.Dir.path.isAbsolute(path)) return;
    var dir = std.Io.Dir.openDirAbsolute(io, path, .{ .iterate = true }) catch return;
    defer dir.close(io);
    var it = dir.iterate();
    while (it.next(io) catch null) |entry| {
        switch (entry.kind) {
            .file, .sym_link => {},
            else => continue,
        }
        bundle.addCertsFromFilePath(gpa, io, now, dir, entry.name) catch |err| switch (err) {
            error.OutOfMemory => |e| return e,
            else => {},
        };
    }
}

/// Best effort: a socket without these options still works.
fn configureSocket(fd: std.posix.socket_t) void {
    const posix = std.posix;
    const options = [_]struct { level: i32, name: u32, value: c_int }{
        // Keystrokes are small writes; do not let Nagle hold them back.
        .{ .level = posix.IPPROTO.TCP, .name = posix.TCP.NODELAY, .value = 1 },
        // A phone changes networks without the peer noticing. Probe an idle
        // connection after 30 s, every 10 s, and fail a blocked read after 3 misses.
        .{ .level = posix.SOL.SOCKET, .name = posix.SO.KEEPALIVE, .value = 1 },
        .{ .level = posix.IPPROTO.TCP, .name = posix.TCP.KEEPIDLE, .value = 30 },
        .{ .level = posix.IPPROTO.TCP, .name = posix.TCP.KEEPINTVL, .value = 10 },
        .{ .level = posix.IPPROTO.TCP, .name = posix.TCP.KEEPCNT, .value = 3 },
    };
    for (options) |option| {
        posix.setsockopt(fd, option.level, option.name, std.mem.asBytes(&option.value)) catch {};
    }
}
