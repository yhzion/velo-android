# libvelocore: core modules contract

`native/src/` minus `term/` (see `native-internal.md` for `term/Pane.zig`). Seven owners,
file-disjoint. Every file imports only what its row lists.

| Unit | Files | Imports |
|---|---|---|
| Build + JNI | `native/build.zig`, `native/src/jni.zig`, `native/src/jni_rail.zig`, `native/src/tests.zig`, `native/src/sys/jni.zig`, `native/src/sys/glyphs.zig`, `native/src/sys/shake.zig`, `native/src/sys/Dots.zig` | `rex/Core.zig`, `input/RailSide.zig`, `input/DoubleTap.zig`, `input/RailShake.zig`, `input/KeyLayout.zig`, `input/KeyStroke.zig`, `input/KeyFeel.zig`, `input/KeySound.zig`, `input/TypingFeel.zig`, `sidebar/RemoteTap.zig`, `sidebar/RemoteIcon.zig`, `sidebar/Reorder.zig`, `sidebar/Folds.zig`, `sidebar/TabSwipe.zig`, `audio/KeyStream.zig`, `audio/KeyGate.zig`, `audio/KeySynth.zig`, `audio/KeyMixer.zig` (relative), `pane`, `c`, `jni_c`, std |
| Net | `native/src/net/Conn.zig`, `net/WebSocket.zig`, `net/Endpoint.zig`, `net/Ports.zig`, `net/Reach.zig`, `net/Lookup.zig`, `net/test_net.zig`, `net/test_reach.zig` | std only |
| Model | `native/src/rex/model.zig`, `rex/protocol.zig`, `rex/StreamFilter.zig`, `rex/Tokens.zig`, `rex/test_model.zig`, `rex/testdata/*` | std only |
| Core | `native/src/rex/Core.zig`, `rex/DataStream.zig`, `rex/HeldInput.zig`, `rex/PaneMove.zig`, `rex/PaneReply.zig`, `rex/test_core.zig`, `rex/test_size_rules.zig`, `native/src/probe.zig` | `net/*`, `rex/model.zig`, `rex/protocol.zig`, `rex/StreamFilter.zig`, `pane` (named module), std |
| Input | `native/src/input/*.zig` (`input/RailSide.zig`, `input/DoubleTap.zig`, `input/RailShake.zig`, `input/KeyLayout.zig`, `input/KeyStroke.zig`, `input/KeyFeel.zig`, `input/KeySound.zig`, `input/TypingFeel.zig`; `KeyFeel.zig` reads `KeyLayout.zig` and `KeyStroke.zig` relatively, `KeySound.zig` those two, `KeyFeel.zig` and `audio/KeySynth.zig`, `TypingFeel.zig` `KeyStroke.zig` and `audio/KeyGate.zig`) | each other (relative), `audio/KeySynth.zig` and `audio/KeyGate.zig` (relative), std |
| Sidebar | `native/src/sidebar/*.zig` (`sidebar/RemoteTap.zig`, `sidebar/Reorder.zig`, `sidebar/RemoteIcon.zig`, `sidebar/Folds.zig`, `sidebar/TabSwipe.zig`) | std only |
| Audio | `native/src/audio/*.zig`: the key sounds (`audio/KeySynth.zig`, `audio/KeyMixer.zig`, `audio/KeyQueue.zig`, `audio/KeyPlayer.zig`, `audio/KeyGate.zig`) and their AAudio output (`audio/KeyStream.zig`) | each other (relative), std; `audio/KeyStream.zig` also `input/KeyFeel.zig` and `input/KeyStroke.zig` (relative), `sys/jni.zig` (logcat) and `pane` (its thread's name) |

Named modules (set up in build.zig): `c` (host translate-c of `src/c.h`, ghostty only),
`pcre2` (host translate-c of the 8-bit `pcre2.h` from PCRE2 main at `9ad4a2e956`
(10.50.0-DEV, after 10.49), built without JIT; import `pcre2`),
`pane` (root `src/term/Pane.zig`, imports `c` and `pcre2`), `jni_c` (host translate-c of NDK `jni.h`).
There is no `core` module: Zig 0.17 rejects imports outside a module's root directory, so
every root that needs Core sits in `src/` and imports `rex/Core.zig` relatively:
`src/jni.zig` (the library), `src/probe.zig` (host executable), `src/tests.zig` (host test
root importing the tests of net/ (`test_net.zig`, `test_reach.zig`, `test_endpoint.zig`, `test_tls.zig`,
`TlsClient.zig`), rex/ (`test_model.zig`, `Tokens.zig`, `test_core.zig`, `test_size_rules.zig`, `Download.zig`, `TabMetadata.zig`,
`Balance.zig`, `FloatMove.zig`, `FloatResize.zig`, `HeldInput.zig`, `PaneMove.zig`, `PaneReply.zig`, `Tunnel.zig`), the pure parts of `sys/ssh.zig`, `sys/tailnet.zig` and
`sys/shake.zig`, `sys/Dots.zig`, input/ (`RailSide.zig`, `DoubleTap.zig`, `RailShake.zig`, `KeyLayout.zig`, `KeyStroke.zig`, `KeyFeel.zig`, `KeySound.zig`, `TypingFeel.zig`), `jni_rail.zig`,
sidebar/ (`RemoteTap.zig`, `RemoteIcon.zig`, `Reorder.zig`, `Folds.zig`, `TabSwipe.zig`), and audio/ (`KeySynth.zig`, `KeyMixer.zig`, `KeyQueue.zig`,
`KeyPlayer.zig`, `KeyGate.zig`, the pure part of `KeyStream.zig`)). The term
tests keep their own root `src/term/test_pane.zig`.

`src/jni.zig` is reached by none of the test roots. `zig build check-jni` analyses it, and
all its exports reach, for the library's target (`aarch64-linux-android.30`) and makes nothing;
`zig build test` runs it whenever the NDK is there, so a pull request that changes `native/` compiles
the library's root (#305). What no export reaches is analysed by no build, as before. What the
exports and the Kotlin declarations agree on is held as text by `NativeSignaturesTest` and the
`*NativeSignatureTest` of each object: for `VeloCore` and every `*Native` object, the names of the
functions, the parameter types in order, the return types and the parameter names (the Kotlin
camelCase read as snake_case, which the exports spell). The check catches none of what only linking
shows (a missing or doubled symbol, the version script), nor code generation and the LLVM backend
behind it, nor the `ReleaseFast` mode (the check runs in `Debug`), nor the x86_64 library, nor the
Android builds of libghostty-vt and PCRE2.

## Zig 0.17.1 implementation notes

- No `@cImport`. No `std.Thread.Mutex`/`Condition`: use `pane.Lock` (pthread mutex+cond
  wrapper exported by `term/Pane.zig`: `lock()`, `unlock()`, `wait()`, `signal()`), or
  `std.c.pthread_mutex_t`. Threads: `std.Thread.spawn(.{}, fn, .{args})`.
- I/O goes through `std.Io`. Create one `var threaded: std.Io.Threaded = .init(gpa, .{});`
  per core and use `threaded.io()`. libc is always linked (host and Android).
- TCP: `const host: std.Io.net.HostName = try .init(name);`
  `const stream = try host.connect(io, 443, .{ .mode = .stream });` (uses libc
  `getaddrinfo`, which works on Android). `stream.reader(io, buf)` / `stream.writer(io, buf)`
  return structs whose `.interface` is the `std.Io.Reader` / `std.Io.Writer`.
  `stream.close(io)`.
- TLS: `std.crypto.tls.Client.init(&reader.interface, &writer.interface, .{ .host =
  .{ .explicit = name }, .ca = .{ .bundle = .{ .gpa, .io, .lock = &rwlock, .bundle = &bundle } },
  .read_buffer, .write_buffer, .entropy = &entropy, .realtime_now = std.Io.Clock.real.now(io) })`.
  Buffers ≥ `std.crypto.tls.Client.min_buffer_len`; the socket reader buffer too.
  `entropy`: `[std.crypto.tls.Client.Options.entropy_len]u8` filled by `io.random(&buf)`.
  `std.Io.RwLock` init is `.init`. Reference: `lib/std/http/Client.zig` `Tls.create`.
  After init use `client.reader` / `client.writer` (`std.Io.Reader`/`Writer`), flush both
  the TLS writer and the socket writer. Rex connections use `net/TlsClient.zig`, a copy of
  this client with the same API and stricter certificate checks (see its header).
- TLS cipher selection: the Android core builds for the baseline CPU of each ABI. `std.crypto`
  picks its AES code at compile time, so AES-GCM runs in software, and the client offers
  ChaCha20-Poly1305 first. The Rex server (Go's `crypto/tls`) puts ChaCha20 ahead of
  AES-GCM when the client lists it first, so Rex connections use ChaCha20. A server that
  enforces its own order (nginx with `ssl_prefer_server_ciphers on`, Python's `ssl` by
  default) may pick AES-GCM, which then runs in software, about four times slower than
  ChaCha20 by Zig's own figures for a baseline x86_64 CPU (`TlsClient.zig`).
  - Why not `-Dcpu=baseline+aes`: against the Rex server it would only trade ChaCha20 for
    hardware AES-GCM, and ChaCha20 took 0-3 % of the data thread's samples in a 5 MB
    flood. The core would also die with SIGILL on the first AES-GCM record on an arm64
    device without the crypto extensions, which ARMv8.0 leaves optional (the Raspberry
    Pi 3 and 4 lack them).
- CA bundle: `var bundle: std.crypto.Certificate.Bundle = .empty;` then
  `bundle.addCertsFromDirPathAbsolute(gpa, io, std.Io.Clock.real.now(io), dir)` per dir.
  Android versions can expose system roots in `/apex/com.android.conscrypt/cacerts` or
  `/system/etc/security/cacerts`. On the host use `bundle.rescan(gpa, io, now)`.
- JSON: `std.json.parseFromSlice(std.json.Value, gpa, bytes, .{})`,
  `std.json.Stringify.valueAlloc(gpa, value, .{})`. Base64: `std.base64.url_safe_no_pad`.
- `std.ArrayList(T)` is unmanaged: `.empty`, `append(gpa, x)`, `deinit(gpa)`.

## `net/Ports.zig` (Net)

The ports a locator that names none is tried on, in order: the one definition of the rule.

```zig
/// 443, then 7297 (where Tailscale Serve publishes a Rex server by default); 80; 22; none for a Unix socket path.
pub fn candidates(kind: Kind) []const u16;
/// The first of them: the port such a locator names (`Endpoint.port`), left out of an address again.
pub fn primary(kind: Kind) u16;
/// `candidates` by the scheme as a locator spells it (`TailnetNative.candidatePorts`, jni.zig).
pub fn ofScheme(scheme: []const u8) []const u16;
/// How long an address that names no port may take to reach one of them, all tries together (`Reach.zig`).
pub const timeout_ms: u32 = 10_000;
```

## `net/Reach.zig` (Net)

Where a locator that names no port is tried on more than one address, and nowhere else: the
control connection of the core (`Core.runConnection`) calls `dial`, and the connections that
follow dial the address it reached, which names a port.

```zig
/// The addresses a locator is tried on. A caller of `dial` keeps one while it uses the address reached.
pub const Addresses = struct { pub fn all(self: *const Addresses) []const []const u8; };
/// `locator` and, for an http(s) locator that names no port, the same scheme, account and host with each later
/// port of its kind written out: `https://h`, `https://h:7297`, `https://alice@h:7297`. The ports are `of`, else `Ports.candidates`.
pub fn addresses(locator: []const u8, of: ?*const fn (kind: Kind) []const u16, out: *Addresses) error{BadLocator}!void;
pub const Handshake = struct {
    ctx: ?*anyopaque = null,
    path: []const u8,
    subprotocol: []const u8,
    /// The protocol's handshake on the upgraded WebSocket. An error: the address is not kept.
    greet: *const fn (ctx: ?*anyopaque, ws: *WebSocket, address: []const u8) anyerror!void,
    /// The owner's hooks, by which a core ends a greeting that is in progress (optional):
    /// `connected` hands it the connection, `released` has it forgotten before the
    /// connection is dropped, `stopped` says the owner gave up.
    connected: ?*const fn (ctx: ?*anyopaque, ws: *WebSocket) void = null,
    released: ?*const fn (ctx: ?*anyopaque, ws: *WebSocket) void = null,
    stopped: ?*const fn (ctx: ?*anyopaque) bool = null,
};
pub const Reached = struct { ws: *WebSocket, address: []const u8 }; // the address points into `found`
/// `refusal`: the body of an upgrade the server rejected (`WebSocket.Refusal`), empty when it said none.
/// `stage`: how far the address got when it failed (`Conn.Stage`); `address`: that address; `tried`: every address tried, into `found`.
pub const Failure = struct {
    err: anyerror, stage: Conn.Stage = .none, address: []const u8 = "", tried: []const []const u8 = &.{},
    http_status: u16 = 0, refusal: WebSocket.Refusal = .{}, in_greet: bool = false,
    /// The failure in words for the person, on one line: `nothing answered at rex.example.ts.net:7297 (TailnetDialFailed); port 443 was tried too`.
    /// Null when it says nothing of an address: nothing was dialed, the phone itself failed, or the greeting failed for another reason.
    pub fn sentence(self: *const Failure, buf: []u8) ?[]const u8;
};
pub const Result = union(enum) { reached: Reached, failed: Failure };
pub fn dial(gpa: std.mem.Allocator, io: std.Io, locator: []const u8, net: Net, handshake: Handshake, problem: ?*SshProblem, found: *Addresses) Result;
```

Each address gets the WebSocket upgrade of `path` with `subprotocol`, then `greet`, and is kept
when both succeed. All tries share `Net.reach_timeout_ms`: an address that fails gives way at
once, one that says nothing gives way at its share of the time at the latest (half, of two),
and the last address ends when the whole time is up (`Net.limits`, `Dialer.dial`'s
`timeout_ms`). A locator with one address (one that names its port, a socket path) has the
whole time for its own connection, as the last of several has (#870): a server that takes
the connection and never answers the upgrade, or the hello, is given up with error.Timeout
at that address, which is reported as tried, where it was waited for forever. An ssh login
is connected without a bound, as before: its login waits for the user as long as a
question's dialog is up, and for the host for minutes after it (#786), so a bound taken
before the login would be up when the stream came. A Rex server behind that stream that
takes the connection and never answers is waited for as before: that bound belongs where
the stream is opened (`Conn.openExplained`), not in `dial`.
A failure that is the phone's own (no memory,
no trust store, no name for the host) ends the tries. When nothing answered, the failure
reported is the last one's, unless it only says that nothing listens there and an earlier
address said more. Either says how far its address got (`Failure.sentence`: the stage, or
the name the phone could not look up or did not get in time, the address as `host:port`, the
error's name, and every other port tried), so that a server that takes the connection and
stalls no longer looks like an address where nothing answered. The kept connection is no
longer bound (`Conn.unlimit`). For the core
`greet` is `ControlGreet`: the hello carries the token that address issued (`rex/Tokens.zig`),
and the welcome must answer it. A greeting the owner stopped (`stopped`: `Core.destroy`,
another `Core.connect`) is ended at once by its `connected` connection being shut down, and
reports error.Canceled.

## `net/Lookup.zig` (Net)

A host's name resolved within a deadline, for a bounded connection (`net/Conn.zig`).
`getaddrinfo` blocks for as long as the resolver takes and cannot be interrupted, so
`bounded` makes the lookup on a thread of its own and waits no longer than until the
deadline. A lookup that cannot be made, in memory or as a thread, fails: a name is never
resolved without a bound on behalf of a bounded connection.

```zig
/// A time on the boot clock, in milliseconds.
pub const Deadline = i64;
pub fn afterMs(io: std.Io, ms: u32) Deadline; // the time `ms` milliseconds from now
pub fn msUntil(io: std.Io, deadline: Deadline) i32; // 0 once it has passed
/// What `getaddrinfo` found: the list (freed by whoever owns it, with `release`), or why nothing came.
pub const Resolved = struct { first: ?*std.c.addrinfo = null, failure: ?anyerror = null };
pub fn release(found: Resolved) void;
/// Blocking, for as long as the resolver takes.
pub fn resolve(host: []const u8) Resolved;
/// error.NameLookupTimedOut once the deadline passed, which no connection's own timeout
/// shares; a host that is no name fails at once; without memory, or without a thread, that
/// failure is returned instead.
pub fn bounded(gpa: std.mem.Allocator, io: std.Io, host: []const u8, deadline: Deadline) Resolved;
/// `bounded` with the maker of the lookup's thread and the dropper of a late answer given.
pub fn waitFor(gpa: std.mem.Allocator, io: std.Io, host: []const u8, deadline: Deadline, spawn: Spawn, drop: Drop) Resolved;
pub const Lookup = struct {
    pub fn run(self: *Lookup) void; // the thread: resolves, then publishes
    /// While the waiter still waits, the answer becomes the lookup's, which the waiter takes
    /// (and frees the lookup); once the waiter gave up, the answer is dropped and the thread
    /// frees the lookup.
    pub fn publish(self: *Lookup, found: Resolved) void;
    pub fn take(self: *Lookup) Resolved;
};
```

Exactly one of the thread and the waiter frees a lookup: the one that moves its state off 0.
An answer that comes after the waiter gave up is dropped with its list.

## `net/Conn.zig` (Net)

```zig
/// How a `Conn` reaches its server.
pub const Net = struct {
    /// Directories of CA certificates; empty → system rescan (host builds).
    ca_dirs: []const []const u8 = &.{},
    /// Asked first for every TCP connection (https, http); the system network when absent
    /// or when it declines. Never asked for a Unix socket or ssh.
    dialer: ?Dialer = null,
    /// Opens every ssh connection (the app's SSH pool, `sys/ssh.zig`); without it they
    /// fail with error.SshUnavailable.
    ssh: ?SshDialer = null,
    /// Bound the connection in time (`Limits`): for one address of a locator that names
    /// no port (`Reach.zig`), and for a data stream's connection until the server answered
    /// it (`rex/DataStream.zig`). Null, as for every other connection.
    limits: ?Limits = null,
    /// Told of the connection while it is made, until it is freed (`Watch`). Null: nobody is.
    watch: ?Watch = null,
    /// How long a data stream's connection may take to be answered — its dial, the TLS
    /// handshake, the WebSocket upgrade and the WELCOME or REJECT that answers its HELLO or
    /// RESUME —, all together (`rex/DataStream.zig`).
    stream_timeout_ms: u32 = 10_000,
    /// How long a locator that names no port may take to reach one of its addresses, all
    /// tries together (`Reach.zig`).
    reach_timeout_ms: u32 = ports_mod.timeout_ms,
    /// The ports a locator that names none is tried on; `Ports.candidates` when null.
    candidates: ?*const fn (kind: Kind) []const u16 = null,
};
/// A bound on one connection: its dial (the name's resolution within the deadline,
/// `Lookup.bounded`, and every address included), its writes and each of its reads give up
/// with error.Timeout at `until`. `Reach.zig` ends an address's bound at its share of the
/// time at the latest, so the next one has the rest. While the bound lasts, a write is sent
/// without waiting for the socket (`MSG_DONTWAIT`) and the socket is waited for only until
/// the deadline; a failure of `poll` fails the read or the write. A connection without
/// limits reads and writes as std does. A data stream's connection is bound from its dial
/// to the server's first answer (`rex/DataStream.zig`).
pub const Limits = struct { until: Deadline };
/// An owner told of its connection while it is made (`Conn.openExplained`), so that it can
/// end the making from another thread: `connected` once the socket is connected, before the
/// TLS handshake, and `released` right before the connection's memory goes, on every path.
/// Between the two the owner may call `Conn.shutdown` from another thread, which ends a
/// handshake that waits for a silent server at once.
pub const Watch = struct {
    ctx: ?*anyopaque = null,
    connected: *const fn (ctx: ?*anyopaque, conn: *Conn) void,
    released: *const fn (ctx: ?*anyopaque, conn: *Conn) void,
};
/// The time helpers of `net/Lookup.zig`, as `Conn` gives them.
pub const Deadline = lookup_mod.Deadline;
pub const afterMs = lookup_mod.afterMs;
pub const msUntil = lookup_mod.msUntil;
/// How long a dial through a `Dialer` takes at most when nothing bounds the connection.
pub const dial_timeout_ms: u32 = 10_000;
/// Another network to open TCP connections on (the app's tailnet node, `sys/tailnet.zig`).
pub const Dialer = struct {
    ctx: ?*anyopaque = null,
    /// A connected stream socket to host:port, owned by the caller; null = use the system network.
    /// The dial gives up with an error once `timeout_ms` have passed.
    dial: *const fn (ctx: ?*anyopaque, host: []const u8, port: u16, timeout_ms: u32) anyerror!?std.posix.fd_t,
};
/// The app's SSH pool: logs in, finds the Rex server, carries the stream.
pub const SshDialer = struct {
    ctx: ?*anyopaque = null,
    /// A connected stream socket to the Rex server of the ssh locator (trimmed), owned by
    /// the caller. On failure the pool may explain it in `problem`.
    dial: *const fn (ctx: ?*anyopaque, locator: []const u8, problem: *SshProblem) anyerror!std.posix.fd_t,
};
/// Why the pool could not open a stream: code, user-facing message, and a one-line
/// command that fixes it ("" when none). Fixed 4 KiB storage; an empty code explains
/// nothing. A fix that does not fit is left out whole; a sentence is cut at a character.
pub const SshProblem = struct {
    pub fn code(self: *const SshProblem) []const u8;
    pub fn sentence(self: *const SshProblem) []const u8;
    pub fn fix(self: *const SshProblem) []const u8;
    pub fn set(self: *SshProblem, code: []const u8, sentence: []const u8, fix: []const u8) void;
    /// From the pool's `{"code","sentence","fix"}`; error.BadProblem without a code.
    pub fn setJson(self: *SshProblem, gpa: std.mem.Allocator, text: []const u8) !void;
};
pub const Conn = struct {
    /// Connect to `locator` over `net`: TLS for HTTPS, plain TCP for explicit HTTP,
    /// a Unix socket for an absolute path (a bare host is HTTPS),
    /// and for an SSH locator, plain HTTP over the socket `net.ssh` hands back. A connection
    /// with `net.limits` is bound by them until `unlimit`.
    pub fn open(gpa: std.mem.Allocator, io: std.Io, locator: []const u8, net: Net) !*Conn;
    /// `open` that also says why an ssh connection failed: `problem` gets a code when the
    /// pool (or the lack of one) explains it. A problem with a working dial is cleared.
    pub fn openExplained(gpa: std.mem.Allocator, io: std.Io, locator: []const u8, net: Net, problem: ?*SshProblem) !*Conn;
    /// End the limits of `Net`: from now on a read or a write waits for the server as long as it takes.
    pub fn unlimit(self: *Conn) void;
    pub fn reader(self: *Conn) *std.Io.Reader;
    pub fn writer(self: *Conn) *std.Io.Writer;
    /// Flush TLS and socket writers.
    pub fn flush(self: *Conn) !void;
    /// Idempotent; safe to call from another thread to unblock a blocked read
    /// (shuts the socket down, then the owner thread calls deinit).
    pub fn shutdown(self: *Conn) void;
    pub fn deinit(self: *Conn) void;
};
```

## `net/WebSocket.zig` (Net)

RFC 6455 client over a `Conn`. Terminal data sockets offer RFC 7692 `permessage-deflate` with a fresh compression context per message. A server that declines the extension sends plain frames. The message size limit applies to both wire and decoded bytes.

```zig
pub const Opcode = enum { text, binary };
pub const Message = struct { opcode: Opcode, data: []const u8 }; // valid until next recv()

pub const WebSocket = struct {
    /// HTTP/1.1 upgrade to wss://host{path} with `Sec-WebSocket-Protocol: subprotocol`, or
    /// `subprotocol,rex.as.ACCOUNT` when an http(s) locator names an account (`https://alice@host`).
    /// Fails with error.UpgradeRejected (status in `status_code`) or error.BadSubprotocol.
    pub fn connect(gpa: std.mem.Allocator, io: std.Io, host: []const u8, path: []const u8,
        subprotocol: []const u8, net: Net) !*WebSocket;
    /// Blocks. Reassembles fragments, answers ping with pong, returns null on close
    /// (close code in `close_code`, reason in `close_reason`).
    pub fn recv(self: *WebSocket) !?Message;
    /// Thread-safe against recv() and other sends (internal write lock). Masks frames.
    pub fn sendText(self: *WebSocket, data: []const u8) !void;
    pub fn sendBinary(self: *WebSocket, data: []const u8) !void;
    /// Sends close (1000) if still open and shuts the socket down; unblocks recv().
    pub fn close(self: *WebSocket) void;
    pub fn deinit(self: *WebSocket) void;
    close_code: u16 = 0,
    close_reason: []const u8 = "",
    status_code: u16 = 0,
};

// Pure helpers, unit-tested without a network:
pub fn encodeFrame(out: *std.ArrayList(u8), gpa: std.mem.Allocator, fin: bool, opcode: u4, mask: [4]u8, payload: []const u8) !void;
pub const FrameHeader = struct { fin: bool, opcode: u4, masked: bool, mask: [4]u8, len: u64, header_len: usize };
pub fn decodeHeader(bytes: []const u8) ?FrameHeader; // null = need more bytes
pub fn acceptKey(key_b64: []const u8, out: *[28]u8) void; // Sec-WebSocket-Accept
```

An account in an `https` or `http` locator (`https://alice@host`; `Endpoint.parse` takes a
passwd-style name, ASCII letters, digits, `_`, `-` and `.`, not empty, not starting with `-`,
and refuses anything else as `BadAccount`) is offered on every upgrade of that locator,
control and data alike, as a second protocol after the connection's own:
`Sec-WebSocket-Protocol: rex.control.v1,rex.as.alice`. This is what the official CLI sends; a
login server hands the connection to that account's Rex server, and an ordinary server ignores
it. The `Host` header, the path and `hello` do not change. The server selects only the first
protocol, which the handshake checks. Without an account the request is as before. A refused
upgrade's body (`Content-Length` bytes, at most `Refusal.max_body`) is kept in
`Options.refusal_out`: a login server explains itself there as JSON
`{"error": …, "code": …, "accounts": […]}`.

## `rex/model.zig` (Model) — pure data, no I/O

```zig
pub const Id = []const u8; // "session:<uuid>", "window:<uuid>", "block:<uuid>", "layer:<uuid>"

pub const Layout = union(enum) {
    block: Id,
    split: struct { column: bool, ratio: f32, first: *Layout, second: *Layout }, // column = vertical
};
/// `bounds`: the layer's own box as the server gave it, in the server's precision (a move
/// of the layer keeps its size); null when the server gave the layer none.
pub const Floating = struct { block: Id, layer: Id, x: f32, y: f32, w: f32, h: f32, bounds: ?[4]f64 = null };
/// A floating layer with a split (#572): its id and its layout, as the tiled layout is.
/// A layer the server gave no box (`Floating.bounds`) has none: the layout is drawn in that box.
pub const FloatingLayout = struct { layer: Id, layout: *Layout };
pub const Block = struct { id: Id, label: []const u8, terminal: bool, title: []const u8 = "", owner: ?Id = null, host: ?Id = null }; // host: the other host it runs on (#1330)
/// `blocks`: those of the layers that are drawn. `minimized`: at least one block sits in a
/// minimized layer, which is not drawn and not in `blocks`. `floating_layouts`: the floating
/// layers with an id, a box and a split, in layer order; a layer of one pane has none.
pub const Window = struct { id: Id, label: []const u8, focused: ?Id, zoomed: ?Id, layout: ?*Layout, floating: []Floating, floating_layouts: []const FloatingLayout = &.{}, blocks: []Block, minimized: bool = false };
pub const View = struct { session: Id, label: []const u8, revision: i64, active_window: ?Id, windows: []Window };
/// `view`: what the core knows of the session's windows; null until the first answer.
pub const Session = struct { id: Id, label: []const u8, view: ?*const View = null };

/// Parse a `session.view` result (also the `view` member of bootstrap/attach results).
/// All memory from `arena`. Rex layout: `layers[]` (first kind "tiled" fills the window;
/// "floating" layers have `bounds` [x,y,w,h]; skip state "minimized"); layout node is
/// `{rect, block_id}` or `{rect, split:{direction:"horizontal"|"vertical", ratio, before, after}}`.
/// A floating layer with a split layout yields one Floating per leaf using the leaf `rect`
/// (a fraction of the window, like `bounds`); each carries the layer's `bounds`, and the
/// layer's tree goes to `floating_layouts` (#572), unless the layer has neither `bounds` nor
/// a `rect` at its layout's root (#594): its panes are then drawn each on its own `rect`.
/// A block offers a terminal when `ui` lists `terminal`; with no `ui`, use the creator name as before.
pub fn parseView(arena: std.mem.Allocator, value: std.json.Value) !View;

pub const Status = enum { idle, connecting, connected, reconnecting, @"error" };
pub const Activity = enum { idle, done, working, @"error", blocked };
/// What the core learned about one terminal block beyond the view: the OSC title, the
/// foreground program and its directory (`com.superlogical.terminal.process`), the
/// most urgent state its programs reported (`com.superlogical.terminal.program_status`),
/// and whether its own shell is in front, at its prompt (`TabMetadata.atPrompt`, #1333).
pub const BlockInfo = struct { title: []const u8 = "", program: []const u8 = "", cwd: []const u8 = "", activity: Activity = .idle, at_prompt: bool = false };
pub const UiState = struct {
    status: Status, server: []const u8, url: []const u8,
    /// Operating system account the server runs as (`server.whoami`); "" until it answers.
    account: []const u8 = "",
    /// The server's host list (`hosts.list`) and its hash; "" before the first answer.
    hosts: []const HostEntry = &.{}, hosts_hash: []const u8 = "",
    sessions: []const Session, session: ?Id,
    view: ?*const View,
    /// By block id. A block without an entry shows its label.
    blocks: *const std.StringHashMapUnmanaged(BlockInfo),
    /// By block id: the lead blocks of the tabs of sessions other than the selected one.
    leads: ?*const std.StringHashMapUnmanaged(BlockInfo) = null,
};
/// The block a tab is named after: its focused block, else its first.
pub fn leadBlock(w: *const Window) ?*const Block;
/// The JSON Kotlin consumes (app/src/main/java/io/github/yhzion/velo/core/UiState.kt):
/// {status, server, url, account, hosts:[{id,label,endpoints:[…],icon}], hostsHash,
///  sessions:[{id,label,tabs:[{id,label,panes,active,minimized,block,title,program,cwd,
///  activity,attention,atPrompt?}]}], session, windows:[{id,label,icon,
///  layout, zoomed, minimized, minimizedBlocks:[id], minimizedLayers:[[id]],
///  floating:[{block,x,y,w,h,layer?,box?}], floatingLayouts?:[{layer,layout}]}], window, focused,
///  blocks:{id:{title,program,cwd,activity,attention,atPrompt?}}}
/// A floating pane's `layer` is its layer's id (left out when the server gave none); `box` is
/// that layer's own [x,y,w,h], left out when it is the pane's (a layer of one pane) (#567).
/// `floatingLayouts` has the layout of each floating layer with a split, in the shape of
/// `layout`, so that its dividers are drawn and dragged as a tiled split's (`resizePane`);
/// left out when no layer has one (#572). A tab of another session carries it too.
/// `tabs`: the session's windows in the session's order. Left out while the core does not
/// know them: before the session's view arrived, when its `session.view` failed, and for
/// every session of a core without a selected session. `[]` is a session that has no
/// tabs. `panes` = the tab's blocks, tiled and floating, without those of minimized
/// layers (`parseView` skips them), `active` = the session's active window (its first
/// when the view names none), `block` = the tab's lead block (`leadBlock`; left out for a
/// tab without blocks), and `title`, `program`, `cwd`, `activity`, `attention`, `givenName` describe
/// that block as its entry of `blocks` does (`title` falls back to the block's label, with `titleIsLabel`;
/// `givenName` is the label when someone gave it one (`givenLabel`: not empty, not Rex's "shell",
/// not an ID-made "Block 89abcdef" or "Window 89abcdef"), left out otherwise. The app names the pane
/// by it before the terminal's title, which stays `title` so its signs still show, and a tab with no
/// label of its own follows its lead pane's name; #665).
/// `atPrompt` is true for a pane whose own shell is in front at its prompt, and for a tab when that is
/// so of every pane it draws: what closes without a question (#1333). A script is no prompt, though its
/// `program` is a shell's name too. Left out when it is not so, and while it is not known: before the
/// first answer, after a failed one, and after a lost link until the pane has answered again.
/// `minimized` (always written; the same value in the tab and in the selected session's
/// entry of `windows`) is true when the tab has at least one block in a minimized layer:
/// a program that runs where nothing draws it. Such a block is not in `panes`, never the
/// tab's `block`, in no layout and no `floating`. So:
///   empty tab             panes 0, minimized false, no `block`
///   all panes minimized   panes 0, minimized true, no `block`, `title` "", `program` ""
///   visible + minimized   panes >= 1, minimized true, `block` = a visible one
///   one plain shell       panes 1, minimized false
/// and "this tab is one shell and nothing else" is `panes == 1 and not minimized`. What
/// the minimized blocks run is not published. A tab with a minimized block also writes
/// `minimizedBlocks` (the id of every block of every minimized layer, in layer stack
/// order) and `minimizedLayers` (the same ids grouped by layer, one array per layer), and
/// each of those blocks is named in the `blocks` map, so the app can show one entry per
/// stashed pane. `icon` is left out: the server's view names none.
/// `session`, `windows`, `window`, `focused` and `blocks` are the selected session's and
/// agree with its `tabs`; `blocks` holds no block of another session.
/// layout node: {"block":id} or {"dir":"row"|"column","ratio":f,"first":node,"second":node}
/// ("row" = side by side = Rex "horizontal"). `window` = active window, `focused` = its
/// focused block. `attention` is true while a program waits for the user or reports an
/// error. Caller frees.
pub fn stateJson(gpa: std.mem.Allocator, state: UiState) ![]u8;
```

## `rex/protocol.zig` (Model) — message builders/parsers, no I/O

```zig
pub const transfer_revision = 22; // session.transfer_window
pub const format_area_revision = 37; // terminal.format honours area (#624)
pub const block_ui_revision = 47; // block and flavor terminal UI declarations (#1220)
pub const block_host_revision = 48; // a block on another host of the server names it (#1330)
pub const api_revision = block_host_revision; // what the hello announces
pub fn hello(gpa, version: []const u8, reconnect_token: ?[]const u8, label: ?[]const u8) ![]u8; // < 512 bytes
pub fn clientLabel(node_name: ?[]const u8, device_name: ?[]const u8, device_model: ?[]const u8) ?[]const u8; // the label the hello names the client by (#640)
pub fn request(gpa, id: u64, method: []const u8, payload_json: []const u8) ![]u8; // payload_json is a JSON object text
pub const Incoming = union(enum) {
    welcome: struct { client_id: []const u8, reconnect_token: []const u8, api_revision: i64 },
    response: struct { id: u64, seq: i64, payload: ?std.json.Value, err: ?struct { code: []const u8, message: []const u8, status: i64 } },
    event: struct { seq: i64, session: ?Id, kind: []const u8, payload: std.json.Value }, // session_event is unwrapped: kind = inner type
    other,
};
pub fn parse(arena, text: []const u8) !Incoming;

// Payload builders (JSON object text). Argument names verified against /llms.txt rev 18:
pub const Attach = union(enum) { pick, none, sessions: []const Id }; // the server picks / attach_session_ids [] / [id, …]
pub fn bootstrap(gpa, attach: Attach) ![]u8;            // event_scope "all" (every session's events, block events too); data_tickets terminal
pub fn sessionView(gpa, session: Id) ![]u8;
pub fn dataConnect(gpa, session: Id, block: Id) ![]u8;  // data_ref_id "terminal", subprotocol rex.data.terminal.v1
pub fn newSplit(gpa, session: Id, anchor_block: Id, direction: SplitDirection, cwd: ?[]const u8, key: []const u8) ![]u8; // direction vertical|horizontal, side before|after, idempotency_key = `key` (#796), layout one shell block (options.cwd = `cwd` when given), focus true
pub fn floatBlock(gpa, session: Id, block: Id) ![]u8;   // bounds [0.15,0.15,0.7,0.7]
pub fn resizeLayer(gpa, session: Id, layer: Id, bounds: [4]f64) ![]u8; // session.resize_layer {session_id, layer_id, bounds:[x,y,w,h]}; each number its shortest decimal; a move (#567) and a resize (#571) both send it
pub fn moveBlock(gpa, session: Id, block: Id, anchor: Id) ![]u8; // dock: moveTo(…, .right, null)
pub fn moveTo(gpa, session: Id, block: Id, anchor: Id, direction: SplitDirection, ratio: ?f64) ![]u8; // session.move_block; direction and side as newSplit maps them; ratio = share of the before part, left out when null
pub fn swapBlocks(gpa, session: Id, first: Id, second: Id) ![]u8; // session.swap_blocks {block_id, other_block_id}
pub fn moveWindow(gpa, session: Id, window: Id, before: ?Id) ![]u8; // session.move_window; before_window_id left out = the end
pub fn moveSession(gpa, session: Id, before: ?Id) ![]u8; // session.move; before_session_id left out = the end
pub fn zoomBlock(gpa, session: Id, block: Id, zoom: bool) ![]u8;
pub fn closeBlock(gpa, session: Id, block: Id) ![]u8;   // keep_last true
pub fn focusBlock(gpa, session: Id, block: Id) ![]u8;
pub fn newWindow(gpa, session: Id, cwd: ?[]const u8, key: []const u8) ![]u8; // idempotency_key = `key` (#796), layout one shell block, focus true; options.cwd = `cwd` when given
pub fn newLayer(gpa, session: Id, window: ?Id, bounds: [4]f64, cwd: ?[]const u8, key: []const u8) ![]u8; // session.new_layer in tab `window` (null: the active tab): bounds, idempotency_key = `key` (#796), layout one shell block (options.cwd as newWindow's), focus true
pub fn newLayerCheck(gpa, bounds: [4]f64, key: []const u8) ![]u8; // newLayer in session `new_layer_check_session` ("session:none", no UUID): asks whether the server has the method
pub fn methodOffered(err: ?ResponseError) bool;          // false only for `method_not_found`: the server lacks the method
pub fn newWindowWith(gpa, session: Id, cwd: ?[]const u8, start: ?TabStart, key: []const u8) ![]u8; // newWindow running start: options.shell, or options.command ["sh","-c",line] (#672)
pub fn focusWindow(gpa, session: Id, window: Id) ![]u8;
pub fn closeWindow(gpa, session: Id, window: Id) ![]u8;  // session.close_window: the window and every block in it
pub fn destroySession(gpa, session: Id) ![]u8;           // session.destroy
pub fn setSessionLabel(gpa, session: Id, label: []const u8) ![]u8; // session.set_label; "" restores the server's name
pub fn setWindowLabel(gpa, session: Id, window: Id, label: []const u8) ![]u8; // session.set_window_label; "" restores `Window 89abcdef`
pub fn setBlockLabel(gpa, session: Id, block: Id, label: []const u8) ![]u8; // session.set_block_label; "" restores `Block 89abcdef`
pub fn blockCall(gpa, session: Id, block: Id) ![]u8;     // a block method without arguments (terminal process, program_status, title, ports, reset)
pub fn terminalWrite(gpa, session: Id, block: Id, data: []const u8) ![]u8; // method com.superlogical.terminal.write, args {data}
pub const ListeningPort = struct { port: u16, address: []const u8 = "", target: []const u8 = "", process: []const u8 = "" }; // a port of a ports answer: its bind, the loopback a forward connects to, and the program that holds it
pub fn portsAnswer(arena, payload: ?std.json.Value) PortsAnswer; // a com.superlogical.terminal.ports answer read for the app (`Core.panePorts`)
pub fn terminalHasMethod(payload: std.json.Value, method: []const u8) bool; // a block_creator.list answer says the terminal creator gives its blocks `method` (`creators[].api.methods`), as `reset` (#647)
pub const methods = struct { pub const bootstrap = "session.bootstrap"; /* … one const per method above */ };

// Data connection handshake:
pub fn dataHello(ticket_b64url: []const u8, out: *[17]u8) !void;
pub fn dataResume(token: [16]u8, consumed: u64, out: *[25]u8) void;
pub const DataWelcome = struct { token: [16]u8, resume_ms: u32, nonce: u64 };
pub fn parseDataHandshake(bytes: []const u8) union(enum) { welcome: DataWelcome, reject: u8, invalid };

/// User intent from Kotlin (`VeloCore.command` JSON).
pub const Intent = union(enum) {
    split: struct { block: Id, below: bool }, float: struct { block: Id, at: ?[2]f64 }, dock: Id, zoom: Id, unzoom: Id,
    move_pane: struct { block: Id, anchor: Id, direction: SplitDirection }, // server structure, not screen
    swap_panes: struct { block: Id, other: Id },
    move_to_new_tab: Id,                                 // also op restoreInNewTab
    undo_move: union(enum) {
        swap: struct { block: Id, other: Id },
        beside: struct { block: Id, anchor: Id, direction: SplitDirection, ratio: f64 },
        retab: struct { block: Id, label: ?[]const u8, before: ?Id }, // null label = the server's name, null before = the end
    },
    close: Id, focus: Id, new_session: struct { label: ?[]const u8 },
    new_window: struct { session: ?Id, start: ?TabStart = null }, // null session = the selected one; start = a saved shell or command (#672)
    new_floating: ?Id,                                   // #664; the pane whose tab gets the layer and whose directory the shell starts in, null = the active tab's focused pane
    select_window: struct { session: ?Id, window: Id },  // null = the selected session
    close_window: struct { session: Id, window: Id }, close_session: Id,
    move_window: struct { session: Id, window: Id, before: ?Id }, // null before = the end
    move_session: struct { session: Id, before: ?Id },   // null before = the end
    rename_session: struct { session: Id, label: []const u8 },
    rename_window: struct { session: Id, window: Id, label: []const u8 },
    rename_block: struct { session: Id, block: Id, label: []const u8 }, // #665
    send_text: struct { block: Id, text: []const u8 },
    paste: struct { block: Id, text: []const u8, confirmed: bool },
    fit: Id, touch: Id,
    setting: struct { key: []const u8, value: std.json.Value },
    hosts_put: struct { id: []const u8, label: []const u8, url: []const u8 }, hosts_remove: []const u8,
    park, fence: []const u8, unknown,
};
/// ops: split{block,dir:"right"|"below"}, float{block,x?,y?}, dock, zoom, unzoom, close, focus, fit,
/// touch (each {block}), movePane{block,anchor,dir:"left"|"right"|"above"|"below"},
/// swapPanes{block,other}, moveToNewTab{block} (alias restoreInNewTab{block}),
/// undoMove{kind:"swap",block,other} | undoMove{kind:"beside",block,anchor,dir,ratio} |
/// undoMove{kind:"retab",block,label?,before?}, newWindow{session?,tag?,shell?|command?}, newFloating{block?}, newSession{label?,tag?},
/// selectWindow{session?,window}, closeWindow{session,window}, moveWindow{session,window,before?},
/// moveSession{session,before?}, closeSession{session}, undoClose, renameSession{session,label},
/// closeOtherTabs{session,window}, closeOtherPanes{session,window,block},
/// renameWindow{session,window,label}, renameBlock{session,block,label},
/// sendText{block,text}, paste{block,text,confirmed?}, setting{key,value},
/// hostsPut{id,label,url}, hostsRemove{id}, park, fence{prefix?}. An unknown op, or one
/// missing a required field, is `.unknown`, and so is an undoMove beside with a ratio
/// outside (0, 1); a paste without `confirmed` is not confirmed.
pub fn parseIntent(arena, json: []const u8) !Intent;
/// The bytes a paste writes: with bracketed paste `ESC[200~` text `ESC[201~`, every
/// `ESC[201~` taken out of the text first; without it the text as it is, or
/// `error.NeedsConfirm` when it has a control character other than a tab and is not confirmed.
pub fn pasteInput(gpa, text: []const u8, bracketed: bool, confirmed: bool) ![]u8;

/// `session.own_block` in mode `take`.
pub fn ownBlock(gpa, session: Id, block: Id) ![]u8;
/// `com.superlogical.terminal.resize`; each value is sent as at least 1.
pub fn terminalResize(gpa, session: Id, block: Id, cols: u16, rows: u16, cell_w_px: u16, cell_h_px: u16) ![]u8;
```

The hello names the client Velo. Its optional `client.label` is chosen by the core (`protocol.clientLabel`, #640): the first DNS label of the running built-in Tailscale node's reported name (for example, `velo-1`), else the Android device name if non-blank, else the model. The app hands the core the three names and keeps no rule of its own. A change applies on the next hello, including automatic retries. A name that is blank, is not UTF-8, holds a control character or is over 511 bytes is passed over for the next one, so a device name with a line break in it sends the model. A label that would take the escaped hello to 512 bytes or more is omitted, without shortening the label or displacing a reconnect token.

### The announced control API revision (#626)

What the hello announces decides what the server gives this connection. Measured on 2026-12-06 against the
macbook-pro-rex server (1.0.2-preview.1, API 37) and the workstation server (1.0.0-snapshot.2913, API 31), with a
throwaway client that sent each revision in its hello (evidence in #626).

- The welcome carries two numbers. `api_revision` is the revision this connection runs at: the lower of the revision
  the hello announced and the newest the server supports. `api_server_revision` is the newest the server supports.
  Velo announces 48 (`protocol.api_revision`, #1330; 47 since #1220, 37 since #624, 22 before). The welcome's `api_revision`
  is 48 on newer servers and the server's own revision on an older one.
  A hello above the server's revision is lowered to the server's (37 and 99 on the API 31 server both gave 31).
- `server.version` and `server.status` report the server's own `api_revision` (and `api_min_revision`). They do not
  depend on what the hello announced.
- The server holds a method or a field back from a connection at a lower revision. It does not look at the
  server's own revision for that. `help.all` and `rex api describe` do not change with the announced revision and do
  not name the revision a method needs.

| Revision the connection runs at | What changes (API 37 server, same test session) |
|---|---|
| 22 to 29 | Nothing Velo reads differs from 31 in the answers and events measured, except the create keys below: from 26 the server honours `idempotency_key`, and below it ignores the member. |
| 26 | `session.create` with an `idempotency_key` makes one session for a key sent twice. At 25 and 22 the member is ignored and the same key makes a second session (measured on stable 1.0.1, preview 1.0.2-preview.1 and preview 1.0.2-preview.2, `Creates and their keys`, #796). |
| 30 | `server.status` (so `session.bootstrap`'s `server_status`) gains `pairing`. Seen on the API 31 server: 22 to 29 leave it out, 30 and 31 have it. |
| 31 to 34 | `com.superlogical.terminal.input` fails: `revision_too_low`, status 400, "needs API revision 35" (a 31 server has no such method: `method_not_found`, 404). `terminal.format` ignores `area`. |
| 35 | `terminal.input` works: `parts` `text` plus `key` `enter`, and `paste` plus `key` `enter`, each answer `{"bytes_written": N}`. A part of an unknown kind fails with `bad_request` and sends nothing. `area` is still ignored. |
| 36 | `block_created` and `block_closed` gain `creator_name`, `flavor` and `label`. `block_closed` also gains `reason`: `request` (block.close), `exit` (the program ended), `session` (the session was destroyed). Below 36 `block_closed` is `{block_id}` only. |
| 37 | `terminal.format` honours `area`: `{"from":{"tag":"active","x":0,"y":0}}` returned the 24 live rows (87 lines, 436 bytes without it). |

On isolated Rex Server 1.1.0-preview.1 (server API 57, #1220), a sweep starting at 37 first received `ui` on the
file browser block and terminal-capable flavors at 47. In that fixture the welcome changed only its negotiated
revision, and the observed `server.status`, data-ticket and audio block event shapes did not change after
normalizing instance IDs and other volatile values. This did not exercise a remote host or a third-party plugin
crash. `drag` and `drop` first appeared at 49 and are not used by Velo.

**The host of a block (#1330).** Velo announces 48 because the server names the other host a block runs on only from
there. Measured on 2026-12-23 with two isolated servers of 1.1.0-preview.3 (server API 65), the second registered on
the first with `hosts.put`:

- `host`, the record `host:<uuid>` of `hosts.list`, is told of a block at 48 and above, and at 47 and below it is not.
  `session.new_block` takes `host` from 45. Below that it ignores the member without a word and makes the block on the
  server itself, so a create that names a host is no proof that the block is there.
- Announcing 48 in place of 47 changed three things in the 131 requests compared, which cover every method Velo calls:
  the welcome's own `api_revision`, `host` on such a block in `session.view`, `session.attach` and
  `session.list_blocks`, and `host` in the `block_created` and `block_closed` events of such a block. Stable 1.0.1
  (API 31) answers both hellos alike.
- A tunnel or an upload made without `host` for a pane of the other host worked on the first server's ports and files.
  Made with it, both worked on the second one's, and the bytes go through the first server.
- **A server that speaks 45 to 47 does not name the host.** Velo cannot tell such a pane from one of the server's own
  machine, and its uploads and forwards still go to the server's own machine there.
- While the other host is silent the server leaves `tunnel.info`, `terminal.process` and creates on it without an answer
  for up to about a minute. Then they fail (`block_unavailable`; `conflict` for a create, with the host's address in the
  message, so Velo shows words of its own).

**A shell made from a pane is on the pane's host (#1343).** The API page names `host` for `session.new_block` alone, but
the `block` of a layout takes it as well: measured on 2026-12-23 with two isolated servers, the first of 1.1.0-preview.3
(server API 65) and of 1.0.2-snapshot.3443 (52), `session.new_window`, `session.new_split` and `session.new_layer` each
made the shell on the second one, in a `cwd` of that machine. A record the server does not know is refused with
`conflict` and nothing is made; while the second server is silent the answer is an error after some time. A member the
server does not know is ignored without a word, so Velo sends `host` only where the server named the pane's.
`Core.shellHost` picks it: the pane's own host, or the server's own machine for a pane that is unavailable, so that a
shell can still be made when the other host is gone. A file a client asks the phone to open is downloaded through a
shown terminal of the file's own machine (`Core.filePane`), and refused without one. Rex Blocks stays with the server's
own machine: its files, its File Browser and Open File, its audio.

`Block.host` keeps the record, and it alone says where a block runs; a `host_id` decides nothing. `Core.paneHost` reads
it for every block Velo makes for a pane: the dial tunnel of a forward, and the first helper, the stage helper, the
`com.superlogical.fs.fs` block, the publish helper and the cleanup helper of Upload to Shell Folder. Where the other
host cannot do it, the answer is `OtherHost`, and nothing is tried on the server's own machine. Forwards are kept per
machine (`findForward`). A `localhost` link Rex was asked to open is one of the machine of the pane that asked, also
when another pane carries it (`Core.forwardRequested`); with 48 or later, a request from a pane no view tells of yet is
refused with "Try again". Velo waits 10 s (`Core.host_wait_ms`) for a host that is silent, and then answers `OtherHost`
too. `forwardSweep` goes on after a tunnel whose host does not answer, and ends with an error, so that the app sweeps again.

**Open File (#1331).** `Blocks.Catalog.viewer` is true where `com.superlogical.viewer` lists the flavor
`com.superlogical.viewer.file` with `ui: ["terminal"]`, which needs 47. The action `viewer` sends one
`session.new_split` beside the pane it is given, on the side it is given, with the options `{path}` and the file's name
as the label (at most 128 characters). The app gives the pane the tab draws in focus and the side Split Auto takes for
it. A file that cannot be read is no refusal: the viewer says so in its own pane. The split is refused with
`PaneGone` (`not_found`) or `NoRoom` (`conflict`). The viewer runs on the server's own machine.

`ui` describes rendering, not support for the shell creator's methods. A file browser advertises `ui: ["terminal"]`
but rejects shell `format`, `resize`, `title`, `write` and `input` calls. Velo uses its terminal stream and generic
`block.event` instead. A bootstrap ticket requested for `com.superlogical.terminal` does not cover the file browser;
the stream obtains one through `data.connect`. Shell-only actions are not offered on that pane. An availability change
refreshes the view, including when its layout revision has not changed, so the pane can show the server's reason and
resume with its current UI kind.

**The size of such a block (#1388).** It has a `resize` of its own, which the core calls as `block.method` with the
method `resize`, by the size rules and with the size a shell in the same pane gets. At the server's own size its last
rows, where the file browser opens its text fields, are behind the on-screen keyboard. `session.describe_block` names
the method and `block_creator.list` does not, so the core asks without looking. A block without it refuses
(`method_not_found`), is not asked for the same size again, and the pane pans over the grid its stream says. Measured
with the browser and the viewer on 1.1.0-preview.3, 1.1.0-preview.4 and 1.1.0-snapshot.3811 at revision 48.

**Typed text in such a block (#1384).** Its shortcuts read `key` events. A `paste` reaches it only while a text field of
its own is open, such as the filter of the file browser. So text from the on-screen keyboard and the key bar goes two
ways (`BlockKeys.Typed`). A character with no other next to it but a control character is the key of a US keyboard that types it,
with Shift where it takes Shift and the character as `text`, pressed and let go. One that no US key types, such as é or an
emoji, is the key `unidentified` with itself as `text`. Longer text goes as one `paste`, and so does what an input method
composes (Hangul, kana, bopomofo, Han). Measured on 1.1.0-preview.3, 1.1.0-preview.4 and 1.1.0-snapshot.3811 at revision
48: as a paste `j`, `?`, `x` and `G` did nothing in the browser and the viewer, as keys they did what their help says, and
in an open filter both ways typed the character.

**Block Actions… (#1388).** `Core.blockActions(gpa, block)` is blocking, for an app thread, as `panePorts` is. It asks the
server for the block's methods (`session.describe_block`) and, where one is `shortcuts`, asks the block with it what a
person can do now. `BlockActions.read` makes the menu's items of the two answers, in the block's order:

```json
{"status":"ok","actions":[{"title":"Toggle Hidden Files","method":"com.superlogical.fs.toggle_hidden","checked":true},
{"title":"Filter This Folder","method":"com.superlogical.fs.filter","press":"/","checked":false}]}
```

An item also has the `args` the block named and a `disabledReason`, where there are any. A block without the method has no
actions, and a refusal is `{"status":"error","code","message"}`. Left out is what a menu has no use for: closing the block,
the list itself, and what moves by a step (scrolling, pages, and a `select_` that an arrow does); going to an end stays.
A menu gets 64 items at most. The snapshot has marks of its own for a palette (`api.methods[].actions`). At revision 48
they include closing and leave out what needs an argument, such as Filter and Rename (at 73 those two are marked), and
1.1.0-preview.4 has none, so Velo does not read them.

A method whose `input_schema` requires an argument the item does not bring is refused without it (`bad_request`). Such an
item has `press` instead, the character among its `keys` that opens a text field for it in the block; without one it is
left out. The keys are those of the block's owner. The app types that character once the pane has the focus, and shows the
keyboard. The block does not say whether a text field is open already, and then the character is typed into it. On the
snapshot `client.action` with the full name and no arguments opened the field of Filter and of Rename by itself, Rename
also over an open filter; the other way round nothing was drawn. 1.1.0-preview.3 and preview.4 refuse such a call
(`bad_request`), so Velo does not use it yet.

Any other item goes back as the op `blockAction{block,method,args?}`, which calls the method; a state that is over is
refused with `conflict` and reported.
Measured on 1.1.0-preview.4 and 1.1.0-snapshot.3811 at revision 48; `shortcuts` gave the same items on both.

**File browser row menu (#1394).** On a server that offers it, a long press or secondary click asks
`com.superlogical.fs.menu` about the cell under the pointer, not the browser's selection. The core keeps
the returned path with the original pane and connection. Choosing Open, Rename or Copy Path sends one
`client.action` for that path, even if the selection has since moved. A menu with no file actions leaves
the gesture to the text tools. Block Actions still lists the browser's other commands.

Measured on 1.1.0-snapshot.3930 at revision 48: Rename can ask only the app that chose it, without
`session_id` or `block_id` on the question. The usual permission and busy rules apply. A refusal can open
the browser's inline field, so the app must not retry with a key. Preview.4 has no `menu` method.

Answers measured the same at every revision from 22 to 37: `server.version`, `session.create`, `session.attach`,
`session.view`, `session.new_window`, `block.close`, `session.destroy`, `session.list`, `session.bootstrap` (shape).
Between the API 31 and API 37 servers the other documented changes are additive (`tailscale.outbound`, `layer_id` on
blocks and targets) apart from one rename: `block.close`, `session.close_window` and `session.destroy` take
`undoable_for_secs` (0 to 600) in place of `undoable`. Velo selects the field from the negotiated revision, not the
server's maximum. The following compatibility measurements used **hello 22** on both servers:

| Call at hello 22 | stable 1.0.1 (API 31) | preview 1.0.2-preview.1 (API 37) |
|---|---|---|
| `block.close` `{session_id, block_id, keep_last: true, undoable: true}` | Held. The block leaves the view. `client.undo_close` answers `{session_id, window_id, block_id}` with the **same IDs**, and the block is back in the view. | Same. |
| `block.close` with `undoable_for_secs: 60` (a number) | Field ignored: the block closes at once (`block_closed` is sent at once), and `client.undo_close` answers `not_found` 404 "nothing to undo". | Held for the given seconds; undo works. |
| `block.close` with `undoable: 60` (a number) | `bad_request` 400: "json: cannot unmarshal number into Go struct field BlockCloseInput.undoable of type bool". | Accepted, but nothing is held: close is final. |

Velo sends `undoable: true` at revisions 20–32 and `undoable_for_secs` with the setting's seconds at revision 33 or
later (60 until the person picks another time, #793). Below 20, and with the setting at Off, it sends an ordinary
close and offers no undo. The boolean hold ended after 60.1 s on both servers at hello 22. Only
the connection that requested a hold can undo it; Velo never retries a close to discover the right field.

Consequences for Velo:

- A feature that needs a newer revision needs two things: Velo announces at least that revision, and the welcome's
  `api_revision` (`Core.control_api_revision`, the same value `canTransferWindow` reads against 22) is at or above it.
  That one check also covers an older server, because the welcome is lowered to the server's revision. Velo does not
  need `server.version` or `help.all` to tell servers apart.
- The composer's single `terminal.input` call (Send and submit, #797) needs 35. Reading only the live screen with `area` (#624) needs 37.
  Announce the highest revision a shipped feature uses and no higher: a revision Velo announces but does not handle
  changes what the server sends. At revision 30, `server_status` gains `pairing`, which Velo does not read. At 36,
  `block_created` and `block_closed` gain fields. `Core.handleEvent` uses only the existing `block_id` on
  `block_closed` to end a held close (#631); it follows `session_view_changed` rather than `block_created`.
- `Core.paneScreen` asks `terminal.format` for the live screen only (`area` from `active` 0,0) and does not gate it:
  a server below 37 ignores `area` and sends the scrollback too, and the answer is read the same way. The
  notification's lines are then those on the screen; below 37 lines from the scrollback can still fill in.
- Where the gate is false Velo keeps today's calls. A `terminal.input` that fails sends nothing, so it must not be
  followed by the old two calls; the failure shows as `revision_too_low` or `method_not_found` and means the gate was wrong.
- The Forward Port… dialog (`Core.panePorts`, #633) needs 15 for its list, and 14 for the tunnel blocks the
  forward it feeds is made through. The pane menu and the palette list the command only where the remote is
  connected and the welcome's `api_revision` is 14 or more (`canForwardPorts` in `ui/LocalForwards.kt`); a remote
  that is not connected lists it disabled, as it does every command that asks the server. At 14 the list fails
  with `revision_too_low`: the dialog says the server is too old to list ports and keeps its field, and a typed
  port is forwarded all the same.
- `session.new_layer` (New Floating Pane, #664) is documented without a revision, so no revision tells a server that
  lacks it. After each bootstrap the core sends `newLayerCheck`: every field the method requires, in session
  `session:none`, which is no UUID and so names no session on any server. Measured on 1.0.1 and 1.0.2-preview.1 at
  hello 22 and 37: `session.new_layer` refuses it with `bad_request` (invalid session ID) and makes no layer or
  session, and an unknown method name with the same payload answers `method_not_found`. Inferred, as no server without
  the method was at hand: such a server answers `method_not_found` too. A valid UUID of no session would not tell:
  the server looks a valid session id up before the method, so an unknown method answers `session_not_found` (measured).
  Only `method_not_found` reads as not offered. Until the answer, and on a server that lacks the method,
  `canNewFloating` is false and neither the pane menu nor the palette lists the item.

### The ports a pane's programs listen on (`Core.panePorts`, #633)

`panePorts(gpa, block) ![]u8` is blocking, for an app thread, as `forwardOpen` is: `HostConnection.panePorts`
runs it on a forward's worker. The pane `block` must be one the selected session shows (`shownEntry`), else
`error.UnknownBlock`; nothing is asked while the link is down (`error.NotConnected`). It sends
`com.superlogical.terminal.ports` (`protocol.methods.terminalPorts`) with `blockCall`, so with the pane's
`session_id` and `block_id` alone, and waits as `ask` does (`ticket_wait_ms`). The reply is read by
`protocol.portsAnswer`, and the JNI `panePorts(core, block)` hands the app its JSON:
`{"status":"ok"|"partial"|"unsupported","ports":[{"port","address","target","process"}],"total":N,"read":R}`, or, when the server refused
or nothing answered, `{"status":"error","code","message","read":R}` (the app reads `not_found` as the pane being gone).

`portsAnswer` reads the reply defensively. A port of `ports` is listed when it names a port of 1 to 65535 and
the protocol `tcp`, which alone a tunnel relays (the server's notes say to skip a protocol the client does not
know). Its `process` is the first of its pid's `script`, `argv0` and `name` in `processes`, as the last part of
its path, by the server's rule for labelling a port (`name` alone shows Vite, Next and Rails as `node` or
`ruby`); a port with no matching process has no label. The picker offers at most eight unambiguous loopback targets.
IPv4 and IPv6 wildcards use their own family's loopback; other non-loopback binds are not offered. A route
with competing owners is omitted rather than attributed to the first process. `status` is the server's `ok` or `unsupported`, and
`partial` for the server's `partial`, for a word Velo does not know and for a reply that was `truncated` (its
stored whole copy is not read with `blob_read`). Only a complete inventory yields selectable rows; otherwise the picker accepts a typed port only.

From its ask on, the pane is followed (`Core.ports_watch`, #799) until the intent `portsUnfollow{}`, which the
dialog sends when it goes (`HostConnection.unfollowPorts`), until another pane is asked for, and when the link
goes: nothing is asked while none is followed. Each `ports_changed` of the pane (`block_event`, its `name`, and one
the server reports as dropped, `event_dropped` of that event) has
the control thread read the list again (`requestFollowedPorts`: the event carries the list too, but a reply is
never cut, and replies are read the one way). One read is on its way at a time, timed as a lead's read is
(`sendAwaited`); an event that comes meanwhile is read after its answer, a read that is lost says nothing, and
the answer of a read from before the last ask, or of a follow that ended, is dropped. Each answer names its
read (`read`: a count of the reads of followed panes, the app's asks as the event's): the newest list is the one
with the greatest, whichever reached the app last, since `panePorts` answers on a thread of its own and the
others come as reports. A list read again is told as `{"portsChanged":{"block":…,"answer":…}}`, a pane
report (`Host.onPaneReport`), whose `answer` is what `panePorts` would answer; `HostConnection.panePorts`
hands each to the dialog that asked, which shows the newest. Its tests end `rex/test_core.zig`
(`zig build test -Dtest-filter=ports`).

### Clear or reset a terminal (#647)

**Reset Terminal** asks the server. Intent `resetTerminal{block}` → `com.superlogical.terminal.reset`
with `blockCall`, pending `reset_terminal`. The server resets its terminal and sends `CAN RIS`
(`18 1B 63`) on the pane's data stream (measured on Stable 1.0.1 and Preview 1.0.2-preview.1): the
pane follows by what it receives, its modes back and its screen and scrollback empty, while the
program keeps running (the same pid answers the next command). The app asks first
(`ui/Workspace.kt`, `ResetTerminalDialog`).

**Clear Terminal** sends `clearTerminal{block}` → `com.superlogical.terminal.clear` with the same
`blockCall` payload, without confirmation. The pane follows the stream. On the normal screen,
only the current line remains, at the top; the program and its modes are unchanged. Clear does
nothing while a full-screen program such as an editor is running.

After bootstrap, `block_creator.list` (pending `creators`) determines `canClearTerminal` and
`canResetTerminal` independently from the terminal creator's `api.methods`. A failed list offers
neither. A `method_not_found` or `revision_too_low` reply retires just that command, without an
error message; `not_found` means the pane has gone. Both flags expire when the link ends.

Tests: `zig build test -Dtest-filter=647`; set `VELO_URL` to a disposable server to run the
Clear and Reset live tests as well.

### What resumes after a restart (#800)

Rex's Program Resume: a program reports with OSC 7577 how to start it again once its terminal
restarts, and the next bootstrap shows the restored sessions. Velo reads whether a pane's terminal
holds such a record, to say so on the pane's row.

Measured on a Rex Server 1.0.2-preview.2 (commit `08104eed`, API revision 37) on the loopback,
2026-12-08:

- `block_creator.list` lists `program_resume_records` under the terminal creator's `api.methods`
  and `program_resume_changed` under its `api.events`. Rex Server 1.0.1 (API revision 31) lists
  both, with the same record.
- The method is `com.superlogical.terminal.program_resume_records`
  (`protocol.methods.terminalResumeRecords`), a block method: it takes `session_id`, `block_id` and
  its own arguments under `args`, and has none (`{"type":"object","additionalProperties":false}`).
  Sent with `blockCall` (`session_id` and `block_id`, no `args`), it answered as below.
- A terminal with a record answered
  `{"records":[{"owner":{"pid":3497780,"name":"bash"},"program":"claude","cwd":"/tmp/800-resume","reported_at":"2026-12-08T11:56:43Z","chosen":true,"untrusted_reason":"no_rule","command":["claude","--resume","demo-session"]}]}`;
  a terminal with none, `{"records":[]}`. The records come newest report first, and `chosen` marks
  the one a restart would use. Always there: `owner` (`pid`, `name`), `program`, `reported_at` and
  `command`. Optional: `cwd`, `chosen`, `trusted`, `rule`, `source`, `untrusted_reason`, `env` and
  `reported_command`. The server's own description says that a command and a variable can hold a
  secret, such as a token passed as a flag, and `program` is "the last element of the command's
  program, such as claude", to name the record by.
- A block the server does not know: `not_found` (404).
- The event is a block event inside `session_event`, as every block event is:
  `{"block_id":…,"creator_name":"com.superlogical.terminal","name":"program_resume_changed","payload":{"records":[…],"reason":…}}`.
  Its `records` are the whole list without each `command` and `env`. `reason` was `report` for a
  program's report, `clear` for its clear, and `owner_exited` some seconds after the process that
  owned a record exited in a terminal that stayed open. One event came for each of the three.
- Whether a block gets `OSC7577_TOKEN` is the server's, measured on 2026-12-09 with four isolated
  servers on the loopback, a block in each printing whether the variable is set: `--restore=false`
  (it logs that it neither restores nor saves sessions) left it unset, with or without
  `resume.enabled`; a server without that flag, with an empty `init.lua` or with
  `rex.set("resume.enabled", true)`, set it. A program in a block without the token cannot report,
  so nothing in it resumes; the config line changes nothing about that.

The core asks the method for a pane when the pane is made or the link returns (`requestBlockInfo`),
and again at each `program_resume_changed` of its block (`handleBlockEvent`), as it reads a status
change: the event says that the records changed, and the method is read. Only a server whose
terminal creator lists the method is asked (`resume_records_offered`, from the `creators` answer;
a pane made before that answer asks at it, `requestAllResume`).

Rex's [session restore diagnostics](https://www.superlogical.com/rex/docs/features/session-restore#debugging)
separate selection (`chosen`) from permission to resume without asking (`trusted`). The measured
record above is chosen but has `untrusted_reason: "no_rule"`. `tab_meta.ResumeRecord.read` keeps
only the chosen program's name and a display flag. Velo never builds or runs a resume command.
The state carries these together as `resume` and `resumeEligible` on a block. A change event
withdraws eligibility until a fresh read. Only a name still chosen in the event's full list
can remain visible as a candidate. An empty list removes it immediately. A dropped change
event clears both fields and triggers a refresh. Dropping the link also clears both fields.

For a minimized pane, the row (`Lead`) owns the read even while a local preview is open.
Opening or refreshing the preview supersedes the previous read and its timeout. Closing
the preview leaves the latest read with the row. Restoring the pane transfers responsibility
to the shown pane (`Entry`), which asks again under its own serial. Both owners time the
latest read with `Awaited`. An error or a lost answer removes both fields. A superseded or
expired request cannot restore them. Changes while a minimized row waits for its answer
cause one follow-up read, even if that answer never arrives.

The label describes the last observed selection. A foreground change (`process_changed`)
alone does not trigger a resume read. In a two-record fixture, both the shown and minimized
pane kept `demo/true` after the foreground changed to `tool` without a resume event. The next
preview read reported `tool/false`. The foreground name alone says nothing about eligibility.

Other sessions' leads and neighboring blocks do not request it. The hardware pane switcher,
full-screen picker (including screen reader descriptions), minimized pane menu and palette
use the same wording from `resumeLine` in `ui/SidebarModel.kt`. A palette command's description
is independent of whether that command is enabled.

### Rex compatibility matrix (offline)

| Input | Velo behavior | Evidence |
|---|---|---|
| [Single choice](https://www.superlogical.com/rex/docs/customize/custom-ui#asking-for-a-choice) with `value: "BAN"` | The filter hides Apple. Enter picks Banana's ID `visible` before a later subtitle match. Empty and absent values preserve the order. | `ScriptPromptPaletteTest` and `test_core.zig` check the same handoff. |
| Replace `BAN` with `APP` or append `z`, then press Go immediately | The replacement picks Apple. The miss leaves the prompt open unless other text is allowed. | Robolectric uses the Compose field's `InputConnection` without waiting for recomposition. |
| Hold a choice or a “Use” row while the filter replaces it | Lifting does not pick the replacement. A fresh tap picks it. A choice that stays under the finger can still be picked. | Split pointer events in the dialog and the in-window overlay. |
| Go inside nested IME edits | One Go waits for the outermost end, including when the text stays the same. Closing the connection cancels its Go. | Real Compose input connections in both Robolectric windows, with edits and actions on separate turns. |
| [Another app answers first](https://www.superlogical.com/rex/docs/customize/custom-ui#which-apps-are-asked) | The matching call closes. A queued Enter sends nothing. An unrelated call's end leaves the prompt open. | Two isolated cores with replayed end events and the Android prompt host with shadow transport. |
| One named record with `chosen: true`, `trusted: true` and no `untrusted_reason` | “demo is eligible for automatic resume”. The server still decides at restart. | Synthetic record through the advertised method, state decoding and pane picker. |
| Chosen but missing or negative trust, conflicting reason, or older Velo state with only `resume` | “demo is a resume candidate”. | Native parser and separate legacy snapshot in `ResumeLineUiTest`. |
| No method, no unambiguous chosen program, or no record | No line. Unsupported servers receive no read. | Creator, reconnect and parser fixtures. |
| A preview closes before the latest clear arrives | The minimized row loses both resume fields. Older answers cannot reinstate eligibility. | `test_core.zig` replays both response orders, a later grant, restoration and link loss. |
| A read expires on an active link | The row loses its label. The next valid read can restore it. | Synthetic writer time for shown and minimized panes, plus replacement blocks applied to the open picker in `ResumeLineUiTest`. |

The prompt intercepts only its own field's input connection. Compose applies batched edits
before returning from the outermost `endBatchEdit`. An extra end is ignored. An unsupported
or inconsistent batch signal blocks Go on that connection. A restart cancels the old Go.
After an empty batch or one that changed only selection or composing ranges, a fresh Go
can use the visible filter. If the restart loses an accepted text edit, keyboard submission
waits for an observable text change. The person can still tap a visible choice.

Hardware Enter during an open batch is ignored. IME Enter (including the numeric keypad)
and Go share one request on the connection that received them. The outer batch end and
key callbacks can arrive in either order. Submission waits for both, even if another
empty batch opens first. Closing the connection cancels its request.

Each question has one Compose `TextFieldState`. The filter and the answer read its
text directly. IME keys go to the focused field synchronously, so Compose handles
selection, shortcuts and dead accents in the same order as hardware keys. During an
IME batch, keys and subsequent commands wait for the earlier commands to take effect.
Focus traversal remains available. A Cut requested through the IME runs on the
current selection, before another connection can replace it.

IME Backspace and Forward Delete still remove the selection or the adjacent grapheme.
For example, typing N then Backspace in `BAz` leaves `BAz`. Enter finds no match.
A restart finishes key-only edits at their own selection and discards a batch with an
unfinished text replacement. A fresh Go cannot inherit an outstanding deletion.
On Android 14 and later, an inactive connection cannot start a handwriting preview.

A second finger cancels the tap and cannot start a click on another row. Once the list
consumes movement, the row leaves the releases to the list, including when the original
finger lifts first and the other lifts without another move. These checks use the pinned
Compose build and synthetic input in Robolectric, without a physical keyboard or vendor IME.

[Rex zoom](https://www.superlogical.com/rex/docs/reference/api#sessionzoom_block) targets the
block's layer. A tiled zoom can stay behind a floating layer. A floating zoom requires focus.
The following are independent inputs to `model.parseView`. T is tiled and F is floating.
Velo currently reads only `zoomed_block_id`.

| Focus | `tiled_zoomed_block_id` | `zoomed_block_id` | Schema meaning | Velo `Window.zoomed` |
|---|---|---|---|---|
| T | none | none | Neither zoomed | none |
| T | T | T | T zoomed behind floating layers | T |
| F | T | none | F at normal size over zoomed T | none |
| F | T | F | F covers zoomed T | F |
| F | none | F | Only F zoomed | F |
| T | absent | T | Older single-zoom view | T |

`test_model.zig` checks the layouts and both zoom and unzoom request bodies for each target.
Velo cannot retain a separate background T in the third and fourth cases. No isolated Rex
server ran in this check. Focus transitions, layer ordering on screen and restoring T
after F closes remain unverified. Production zoom behavior is unchanged.

Run `zig build test` in `native` with each of `-Dtest-filter=question`, `-Dtest-filter='resume record'`,
`-Dtest-filter=#800` and `-Dtest-filter=zoom`. The Android regression tests include
`ScriptPromptPaletteTest`, `ResumeLineUiTest`, `MenuModelTest` and `ZoomMinimapUiTest`.

## `rex/StreamFilter.zig` (Model)

Splits a terminal data stream into the Ghostty snapshot, program bytes and Rex messages.

```zig
pub const RexMessage = union(enum) {
    resize: struct { cols: u16, rows: u16, cell_w_px: u32, cell_h_px: u32 },
    theme: struct { foreground: ?[3]u8, background: ?[3]u8, cursor: ?[3]u8, palette: []const struct { u8, [3]u8 } },
    child_exited: i32,
};
pub const Sink = struct {
    ctx: *anyopaque,
    /// Bytes of program output (Rex APCs with the channel nonce removed). One chunk's output
    /// comes in one call, split only at a Rex message, at another `ESC _` and at a last ESC.
    bytes: *const fn (ctx: *anyopaque, data: []const u8) void,
    message: *const fn (ctx: *anyopaque, msg: RexMessage) void,
};
pub const StreamFilter = struct {
    pub fn init(gpa: std.mem.Allocator, nonce: u64) StreamFilter;
    pub fn deinit(self: *StreamFilter) void;
    /// Feed post-snapshot stream bytes in any chunking. `ESC _ rex1;<nonce>;<json> ESC \`
    /// with a matching decimal nonce → `message`; any other bytes (including APCs with
    /// another nonce and sequences split across chunks) → `bytes`, in order.
    pub fn feed(self: *StreamFilter, data: []const u8, sink: Sink) void;
};
```

## `rex/Tokens.zig` (Model)

Reconnect tokens by the address of the server that issued each: what the host keeps for a
remote and gives to `Core.connect`, as a JSON object `{"https://h:7297":"…"}`. An address that
names no port is tried on more than one (`net/Reach.zig`), and the token one server issued is
sent to that address alone.

```zig
/// The token `address` issued, in `tokens`: a copy the caller frees. Null when there is none.
pub fn get(gpa: std.mem.Allocator, tokens: ?[]const u8, address: []const u8) Allocator.Error!?[]u8;
/// `tokens` with the token `address` issued being `token`: an object the caller frees.
pub fn with(gpa: std.mem.Allocator, tokens: ?[]const u8, address: []const u8, token: []const u8) Allocator.Error![]u8;
```

## `rex/Core.zig` + `rex/DataStream.zig` (Core)

```zig
pub const Host = struct {          // implemented by jni.zig (and by probe.zig / tests)
    ctx: *anyopaque,
    onState: *const fn (ctx: *anyopaque, gen: u64, snapshot: []const u8, patch: ?[]const u8) void,
    onPaneReport: ?*const fn (ctx: *anyopaque, json: []const u8) void = null,
    onPaneWrite: ?*const fn (ctx: *anyopaque, tag: []const u8, result: Core.PaneWriteResult, message: []const u8) void = null,
    onCreated: ?*const fn (ctx: *anyopaque, session: []const u8, window: []const u8, tag: ?i64) void = null,
    onReconnectToken: *const fn (ctx: *anyopaque, address: []const u8, token: []const u8) void, // the token the server at `address` issued
    onError: *const fn (ctx: *anyopaque, code: []const u8, message: []const u8, fix: []const u8) void,
    glyphs: pane.GlyphSource,
};
pub const Core = struct {
    pub fn create(gpa: std.mem.Allocator, host: Host, net: Net, px_per_sp: f32) !*Core;
    pub fn destroy(self: *Core) void;
    pub fn connect(self: *Core, url: []const u8, tokens: ?[]const u8) void; // e.g. https://rex.example.ts.net, ssh://user@rex.example.ts.net, or /path/to/rex.sock; also reconnects after a stop. `tokens`: what the host kept, by the address that issued each (`rex/Tokens.zig`)
    pub fn disconnect(self: *Core) void;
    pub fn requestState(self: *Core) void;
    pub fn selectSession(self: *Core, session: []const u8) void; // the person's switch: a tab of it that waits for them is opened (`openWaitingTab`)
    pub fn selectSessionAsIs(self: *Core, session: []const u8) void; // stays on its active tab; before the first connect: the session the bootstrap names
    pub fn command(self: *Core, json: []const u8) void;
    pub fn key(self: *Core, block: []const u8, key_code: i32, meta: i32, unicode: u32, action: u8) void;
    pub fn paneSurface(self: *Core, block: []const u8, window: ?*anyopaque, w: u32, h: u32) void;
    pub fn panePreview(self: *Core, block: []const u8, window: ?*anyopaque, w: u32, h: u32) void;
    pub fn paneResume(self: *Core, block: []const u8, window: ?*anyopaque, w: u32, h: u32) void;
    pub fn paneSuspend(self: *Core, block: []const u8) void;
    pub fn paneScale(self: *Core, block: []const u8, scale: f32, live: bool) void; // live: a pinch is still changing it
    pub fn panePan(self: *Core, block: []const u8, dx: f32, dy: f32, x: f32, y: f32) void;
    pub fn paneTouch(self: *Core, block: []const u8, action: u8, x: f32, y: f32) void;
    pub fn panePointerSelect(self: *Core, block: []const u8, step: i32, x: f32, y: f32, clicks: i32, extend: bool) i32; // a mouse's selection step (Pane.pointerSelect); local only
    pub fn paneCopy(self: *Core, gpa: std.mem.Allocator, block: []const u8) ![]u8;
    pub fn paneBracketedPaste(self: *Core, block: []const u8) bool; // would a paste be framed now
    pub fn paneHasSelection(self: *Core, block: []const u8) bool; // would paneCopy copy a selection
    pub fn paneClearSelection(self: *Core, block: []const u8) void; // a tap on the pane ends its selection
    pub fn paneSwaps(self: *Core, block: []const u8) u64; // frames its surfaces took (Pane.swaps); 0 for no pane
    pub fn paneReady(self: *Core, block: []const u8) bool; // its pane holds the snapshot of its stream; false for no pane
};
```

Behaviour:
- One control thread: reach the server (`net/Reach.zig`: a locator that names no port is
  tried on 443, then 7297, all within one timeout; the first address whose Rex server answers
  the hello with a welcome is kept, and the data streams, uploads, downloads and tunnels dial
  it from then on: `Core.reached`), send hello with the token that address issued
  (`rex/Tokens.zig`), read welcome (publish its token for that address), `session.bootstrap`,
  then loop on `recv`.
  A greeting in progress is ended at once by `destroy` and by another `connect`
  (`endGreeting`).
  Publishes a full snapshot or a patch when state changes. On drop: status `reconnecting`, backoff
  1 s → 2 minutes (`backoffMs`: 1, 2, 4, 8, 8, 30 s, then 120 s, #801), reconnect with the
  latest tokens. The gaps start over from 1 s after a connection that reached its bootstrap,
  after a stop, at every `connect` (Reconnect), and at `wake`: the app came to the foreground,
  which ends a wait between two tries and nothing else (a dial in progress, a connected link, a
  stopped login and a stream's own wait stay as they are; no epoch, status or note changes). A
  wake that came while no wait was under way is remembered: the failure the dial in progress
  ends in starts the tries over from 1 s (#801).
- A ticket is kept with the address that issued it, as one value (`Issued`): what the
  control connection reached when it answered the request. The ticket is sent to that
  address, and nowhere else, whatever address the control connection reaches later. A
  data stream is pointed at it before it dials (`DataStream.redirect`), so it follows the
  remote when that answers on another port, while a RESUME goes where the stream got its
  token; an upload, a download and a forwarded connection dial it. A reconnect, to the same
  address or to another, cancels nothing by itself. Without the address nothing is sent: a
  download ticket the core did not issue, or whose address could not be kept, is canceled
  without a dial (`error.Canceled`), an upload is not sent (`error.TargetChanged`), and a
  forwarded connection is closed. `setReached` fails when the address cannot be kept, and
  then the connection is not served.
- An upgrade the server refused is noted `connect_failed` with `the server refused the
  connection (HTTP N)`, followed by the `error` of a JSON body (`Core.upgradeRefusal`); a
  login server's `account_required` names the accounts it offers instead.
- Any other failure that says how far its address got is noted `connect_failed` with those
  words (`Core.connectRefused` asks `Failure.sentence`), on one line: `nothing answered at
  rex.example.ts.net:7297 (TailnetDialFailed); port 443 was tried too`, `the TLS handshake
  with studio.example:443 did not finish (CertificateHostMismatch); port 7297 was tried
  too`, `the server at rex.example.ts.net:443 did not answer the upgrade (Timeout); port
  7297 was tried too`, `the server at rex.example.ts.net:443 did not answer the greeting
  (Timeout); port 7297 was tried too`, `the phone could not look up the name of
  rex.example.ts.net:443 (UnknownHostName)`, and `the phone could not look up the name of
  rex.example.ts.net:7297 (NameLookupTimedOut); port 443 was tried too` for a name the phone
  did not get, in the time the address had or at all: no port is named unless an earlier
  address was tried. The stage is the core's:
  the dial, the TLS handshake, the upgrade, the greeting. A failure without one keeps
  `could not reach the server (<error>)`: a locator that does not parse, no CA certificates,
  an `ssh` dial the pool did not explain, and the phone's own (out of memory, no file
  descriptor).
- An ssh connection that fails gets the note of the SSH pool: its code and sentence, and
  `fix` for `onError` (otherwise `connect_failed`, fix ""). Codes retrying cannot fix
  (`declined`, `host_key_changed`, `password_refused`, `key_refused`, `not_installed`,
  `malformed`, `no_user`, `ssh_unavailable`, `no_common_algorithm`, `login_refused`,
  `answer_stalled`: the host left an answer without a reply until the login gave up, #786) **stop** the core: the note goes out even
  after a first connection, status `error`, no backoff, and no data stream dials
  (`DataStream.Owner.may_dial` is false) until `connect` (Reconnect), `disconnect` or
  `destroy` changes the epoch. The stop is recorded with the note, before `onError` runs. Other codes (`unreachable`, `not_ssh`,
  `closed_before_login`, `ssh_not_ready`, `internal`) back off and retry as above.
- `session_view_changed` with a revision higher than the held view → `session.view`.
  `session_created`/`session_destroyed`/`session_moved`/`session_label_changed`/`window_label_changed`
  → refresh the session list / view.
- One `DataStream` (thread + WebSocket `/api/data`) per terminal block of the selected
  session's windows, and per demanded block of another session (#506, see "Sessions and
  tabs"). Ticket from bootstrap `data_tickets` when present, else `data.connect`. HELLO → WELCOME; first stream bytes are the snapshot. `Framing` reads
  its record headers as they arrive. In format 1, READY ends the screen and FINISH ends
  the snapshot. If they arrive separately, `pane.restoreScreen` validates and shows the
  READY prefix. At FINISH, `pane.restoreSnapshot` installs the terminal with its history.
  A pane that shows history keeps its old terminal at READY; at FINISH its first visible row
  is found in the new history by its text and the rows around it, or the oldest row is shown.
  Neither decode is repeated for each chunk. An unknown envelope is tried until the
  decoder stops returning `error.NeedMoreData`; a record that would end past 256 MiB ends
  the stream as too large. A new stream (HELLO) frees what the last one collected; a RESUME
  keeps it. Then `StreamFilter` → `pane.write` / `pane.resize` /
  `pane.setTheme`. Count consumed stream bytes; on drop RESUME within the resume window,
  else new ticket + HELLO (pane gets a fresh snapshot). Close code 4000 = block closed.
  A connection is bound from its dial to the server's first answer (`Net.stream_timeout_ms`,
  10 s: the dial, the TLS handshake, the upgrade, then the WELCOME or REJECT), and not after
  it (#854): a server that takes the connection and says nothing is a failed attempt, which
  waits `backoffMs` as a host that is down does, where it was waited for forever. While the
  connection is being made it is noted through `Net.watch`, so `stop` and `restart` shut it
  down at once once its socket is connected.
  A failed attempt waits `backoffMs` (the control connection's gaps, #801; the count starts
  over when the pane has taken the stream — a RESUME's first data, a HELLO's snapshot once
  the pane takes it whole, however many messages it came in — and at a `restart`), except
  REJECT `0x02`
  (`protocol.reject_busy`): the server holds this client's connection to the block. The app
  comes back as the same client after its process was killed (its reconnect token), with no
  RESUME token for the old process's streams, and the server lets go of one only when it
  stops answering pings: about two minutes for a tab not shown, which shows an empty
  terminal meanwhile. Those attempts wait 1 s doubling to 4 s (`busyBackoffMs`), counted
  apart from the failures, so the stream starts within about 4 s of the server letting go.
- Panes live in a `block id → *pane.Pane` map, created on first sight with
  `host.glyphs`, `setFontSizePx(font_sp * px_per_sp)`; destroyed when the block leaves
  every window of the selected session, unless the app demands it and the view of its
  session draws it (a watched pane, #506). Pane title changes (poll `generation()` on the
  data thread after each write) republish state.
- Threads name themselves as they start, so a trace tells them apart:
  `velo-control`, `velo-writer` (the control socket's writer), `velo-tslog` (the tailnet log
  pipe), and per pane `velo-data-<tag>` and `velo-draw-<tag>`, where `<tag>` is the end of
  the block id (`Trace.blockTag`: four bytes at most). ATrace sections
  (`native/src/term/Trace.zig`, inactive off Android) include `Renderer.buildFrame`,
  `Renderer.present`, `Renderer.drawMissing` (inside `present`: the glyphs the frame's build
  found missing, drawn without the pane lock), `Renderer.findGlyph` (one missing glyph
  looked for in the glyph cache the panes share), `Renderer.rasterizeGlyph` (one glyph the
  cache lacked, drawn by the app), `DataStream.feed` (one received message: its `Pane.write`s and their waits for
  the pane lock; not one section per write),
  `Pane.restoreSnapshot`, `Core.stateSnapshot` and `Core.publishState`. A thread the
  core named keeps its name when it calls into Java (`jni.attach` attaches it under it).
- Android key actions: 0 down, 1 up, 2 multiple→treat as repeat. `key` encodes with
  `pane.encodeKey` and sends `com.superlogical.terminal.write`. Touch actions from
  Android `MotionEvent`: 0 down, 1 up, 2 move, 3 cancel → Pane expects 0 down, 1 move,
  2 up: map 0→0, 2→1, 1/3→2.
- A character without a key code (the soft keyboard sends a code only with letters and digits)
  that comes with a modifier goes as the key that types it on a US keyboard (`Keys.chordOf`,
  #1326) to a program that asked for Kitty's protocol or for win32 records (mode 9001): both
  tell a modifier only with a key, so Ctrl+`?` is Ctrl+Shift+`/` there. Kitty's protocol tells a
  character no US key types by its own code point, a capital by its small letter's; a win32 record
  has no key for it, and it goes as text. What an input method composes (Hangul, kana, bopomofo, Han) is text in both.
  Everywhere else the bytes go by the character, composed text included: Ctrl+`?` is DEL, and
  Alt+한 is ESC and 한. Enter and Tab type no text and go as their keys, and so does an ASCII
  letter with Ctrl or Alt. With Ctrl or Alt a full-width character without a key code is its ASCII
  one to every program (`Keys.typedChar`): Ctrl+`ｃ` interrupts.
- Android gives no character for a hardware key while Ctrl is held, so `key` also takes `plain`: what
  the key types with Ctrl, Alt and Meta let go. To a program without Kitty's protocol, win32 records
  and modifyOtherKeys 2, a Ctrl chord Ghostty's encoder has no byte for sends what xterm sends
  (`Keys.ctrlChar`, #1339), from the key bar and a macro too: Ctrl+`[` is ESC, Ctrl+I is Tab, Ctrl+M
  is CR, Ctrl+Shift+C is Ctrl+C, and Ctrl+`-`, which has no control byte, is `-`. The layout's own
  character counts before the one of a US keyboard, unless it is no ASCII one. With Alt, Ctrl+`[`,
  Ctrl+I and Ctrl+M send ESC before the byte. Ctrl+Shift with Z, P, comma or period from a hardware
  keyboard is the app's own chord: when the app has no use for it, such a program gets nothing. modifyOtherKeys 2
  gets `CSI 27` with the character; a program that asked for modifyOtherKeys 1 gets the plain bytes.
- With Ctrl or Alt of the key bar armed, one character the keyboard starts to compose goes with
  the modifier at once when no input method converts it (`armedKeyText`): ASCII, and a Latin,
  Greek or Cyrillic letter. Any other is composed, and goes with the modifier when the keyboard
  commits it alone. The Backspace with which the editor makes room for what replaces a character
  the terminal has carries no armed modifier.
- Right Alt that typed a character is AltGr: the program gets the character and no Alt
  (`Keys.altGrTyped`, #1327). Android gives a character with right Alt held only when the layout
  names one for it. The English (US) layout names none, so right Alt stays Alt there. Android's
  default map, used while no layout is picked, names ç, ß and dead accents for either Alt: right
  Alt+C is ç on it. Left Alt always stays Alt and chooses no character (`Keys.eventChar`, #1344):
  left Alt+U is ESC and u there, and starts no accent. A dead key typed with right Alt keeps its
  Alt, as it types no character. In a block of another creator both rules hold too (`BlockKeys.key`): its
  `client.key` tells the Alt as held and as used for the character (`consumed_mods`).
- Intents: split → `com.superlogical.terminal.pwd` of the anchor pane (when known as a
  terminal), then `session.new_split` with the directory it names, else the absolute
  directory Velo keeps for that pane (#646); float → `session.float_block` with bounds: the
  usual ones (`FloatMove.floated`, `[0.15, 0.15, 0.7, 0.7]`), or with `x` and `y` (a pane
  torn off its layout, #573) a box of that size starting there, fitted into the window
  (`FloatMove.tornTo`). An op with one of the two, or with one that is no finite number,
  is `unknown`. A pane already asked to float is asked for no second time while that
  request is on its way, nor before a view is as new as its answer (`Core.floating`, #573,
  below at the tear-off); dock →
  `session.move_block` beside the window's focused tiled block (or first tiled block);
  zoom/unzoom → `session.zoom_block`; close → `block.close` with the negotiated hold; focus →
  `session.focus_block`; newWindow → `com.superlogical.terminal.pwd` of the focused pane of
  the active tab, then `session.new_window` with the directory it names, else the absolute
  directory the tab shows (#351, #354), its block running the intent's `shell` (`options.shell`) or
  `command` (`options.command` `["sh", "-c", line]`, which the login shell runs after its startup files)
  when given (#672; both, or a blank one, is unknown); newFloating (#664) → the same question of the named pane, else the focused
  one, then `session.new_layer` in the tab that pane is in (named when the intent comes, so a tab picked before the
  answer does not get it; the active tab when no tab holds the pane), at the usual floating bounds (`FloatMove.floated`),
  with that directory and `focus: true`; refused with `unsupported` while `canNewFloating` is false; newSession →
  `session.create` (one shell window, its shell in the folder of the setting `newSessionFolder`; "", the default,
  names none and sends no `cwd`, #1335) then `session.attach` to its answer; the id the answer
  to either names is told to the app first, as `onCreated(session, window, tag)` with the number
  `tag` the intent was sent with (#634);
  selectWindow → `session.focus_window`; closeWindow → `session.close_window` and closeSession → `session.destroy`,
  both with the negotiated hold; closeOtherTabs and closeOtherPanes (#663) → that `session.close_window`, or a
  person's `block.close` (`keep_last`), for each other tab of the session or pane of the tab (minimized ones too),
  all queued at once, as the server has no call that closes several: one answered with an error stops none of the
  others. Nothing goes when the kept tab or pane is not in the view the core holds; renameSession → `session.set_label`; renameWindow →
  `session.set_window_label`; renameBlock → `session.set_block_label` (#665; "" restores the server's `Block 89abcdef`,
  which names nothing, so the terminal's title names the pane again); moveWindow → `session.move_window`; moveSession → `session.move`;
  sendText → terminal write; setting `fontSize` (sp) → `setFontSizePx` on all panes; setting
  `textContrast` (true or false) → `setTextContrast` on all panes (#653: text too close to its
  background in contrast is drawn in a color that reads, the rule of `term/Contrast.zig`). The
  [Terminal › Typography](settings-design.md#typography) and [Terminal › Colors](settings-design.md#colors)
  controls affect terminal rendering. The server supplies the pane palette. Interface › Appearance
  controls the size and color scheme of the Android interface independently. With a terminal
  palette applied (`terminalPalette`, below) the core also sends
  `com.superlogical.terminal.set_theme` for each block this client owns — foreground,
  background, cursor, ANSI 0–15 and a `scheme` (light when the background is the lighter of the
  two defaults) — because a program can ask the terminal for its colors (#1158). It is sent again
  when the palette or the block's owner changes, only while the server's `block_creator.list`
  names `set_theme`, and for a block only once its stream said its first `resize`, which carries
  the theme Rex had for it. Clearing the palette sends that theme back as Rex announced it, or no
  arguments for the built-in colors, whether or not this client owns the block: the server keeps
  it for this client and shows it when the block is this client's. The same restore goes, palette
  or not, when the pane goes (its session is no longer shown, or it is only watched from then
  on); a pane that goes while the link is down owes it, and it goes once the next link's
  `block_creator.list` names `set_theme`. A restore counts once its answer comes, and only while
  no palette went after it; until then it is not sent again, and a link that drops sends the
  palette and an unanswered restore again. `not_found` on a restore needs no repeat (the block is
  gone), `method_not_found` or `revision_too_low` retires the method for the connection whatever
  pane asked, and any other error asks again at the next trigger. A restore still on its way when
  the pane goes is owed once, until its own answer says it ran or the next link sends it. A `set_theme` resets a program's OSC 4 colour overrides on the server, so
  those colours return to their defaults on other clients' next snapshot after a pane is left.
  Setting `terminalLooks` names each appearance slot's look, Light then Dark (an empty array for
  Server colors); the app sends it on connect and when the appearance changes. A `theme` message
  that says, whole, a palette this client sent for the block since its last restore, the applied
  palette or one of those looks is this device's: the pane draws it, but it is not recorded as
  what goes back, and while the block shows it clearing the palette or leaving the pane sends the
  recorded theme back.
- Clear and Reset Terminal (#647; see "Clear or reset a terminal"): both ask the server by block ID.
- Stashing panes. A stashed pane is a block of a minimized floating layer: hidden, still
  running. Each request is checked against the held view of the selected session right
  before it is sent, like a pane move. The app never sends what the server would refuse
  (a tab's last panes on screen stay), and the core refuses it too.
  - `{"op":"minimizePane","block":B}`. B is a tiled block or a floating block of a tab of
    the view, else nothing is sent. Some placed block of that tab must stay on screen: a
    tab's other tiled block, or a floating block of another layer. Else nothing is sent
    and one `bad_request` error, "the tab's last pane on screen stays", is reported. A
    floating B → `session.set_layer_state` `minimized` for B's layer (no `focus`). A tiled
    B → `session.float_block` with the usual bounds, pending `stash_floated`; its answer's
    `layer_id` → `session.set_layer_state` `minimized` for that layer. That float is
    noted as intent `float`'s is (`Core.floating`), and a tiled B that is asked to float
    already, by either intent, sends nothing: the pane floats and is not hidden. A failed float
    reports its error and sends nothing more; an answer without `layer_id` reports
    `internal`, "the pane floated but could not be minimized" (the pane stays floating).
  - `{"op":"restorePane","session":S,"window":W,"block":B,"focus":true}`. Shows the
    minimized layer that holds B (`session.set_layer_state` `normal`). Notifications send it
    without `focus`, so no pane takes focus; the capsule sends `focus: true`, which raises
    the layer and focuses it. `focus` is optional (default false) and is sent as the
    request's `focus`. Keys of `session.set_layer_state`: `session_id`, `layer_id`, `state`,
    `focus` (left out when not given, as for minimize).
  - `{"op":"minimizeFloating","window":W,"minimize":true|false}`. W is a tab of the
    selected session's view. `true` needs a tiled block in W, then sends one `minimized`
    request per floating layer of W; `false` sends one `normal` with `focus:false` per
    minimized layer of W. Otherwise nothing is sent.
- Moving a floating layer (#567, rules in `rex/FloatMove.zig`, below).
  - `{"op":"moveLayer","layer":L,"x":X,"y":Y}`. L is a floating layer the held view of the
    selected session draws; X and Y are where its box should start, fractions of the
    window. The core sends `session.resize_layer` with `bounds` `[x, y, w, h]`: w and h as
    the server gave them (`Floating.bounds`, never the Float the app holds) or as this
    device asked them last (below), x and y rounded to six decimal places and fitted into
    `0 … last(w)` and `0 … last(h)` (`FloatMove.moved`), so the whole box stays in the
    window. The server refuses bounds that leave it, and every client of the session
    shares them. Nothing is sent for a layer the view does not float (the tiled layer, a
    minimized one, one that is gone), a layer without bounds, or the place the layer is
    at, or was asked to, already. The request waits for the answer to one of the layer
    that is on its way (below). An x or y that is not a finite number parses as
    `unknown`. A layer with a split moves as one box: all its panes go with it.
- Resizing a floating layer (#571, rules in `rex/FloatResize.zig`, below).
  - `{"op":"resizeLayer","layer":L,"w":W,"h":H}`. L is a floating layer the held view of the
    selected session draws; W and H are the size its box should have, fractions of the
    window. The core sends `session.resize_layer` with `bounds` `[x, y, w, h]`: x and y as
    the server gave them (`Floating.bounds`) or as this device asked them last (below),
    the corner a resize keeps; w and h rounded to
    six decimal places, put on a stop when they are within `near` of it (the box ends at
    the window's end edge, or at its middle line) and kept no longer than `most(x)` and
    `most(y)` (`FloatResize.sized`), so the box ends inside the window. Nothing is sent
    for a layer the view does not float, a layer without bounds, a size that rounds to
    nothing, or the size the layer has, or was asked to have, already. The request waits
    for the answer to one of the layer that is on its way (below). A W or H that is not a
    finite number above 0 parses as `unknown`. The core holds no least size: that is in px of the pane
    area, and the rules the app asks apply it (`least`, `drag`, `step`). A layer with a
    split is resized as one box: the server grows and shrinks its panes with it, each by
    its share (measured against the workstation's Rex, 1.0.0-snapshot.2913).
  - The box last asked (`Core.asked`, #571). A move keeps the size and a resize keeps the
    place, and the request takes both, while the held view is older than a request by its
    way to the server and back. A resize let go right after a move would send the place
    the view still has, and the server would put the layer back there for every client.
    So the core keeps, by layer, the bounds of its last `session.resize_layer`, and the
    layer's next `moveLayer` or `resizeLayer` builds on them and not on the view's. The
    server answers the request with the session's `revision` (`{"revision":N}`, the same
    N when the layer had those bounds already), so the bounds are kept until the held
    view is as new as the answer: that view shows them, or what another client made of
    them since. A place or a size the view still has is a request while another is kept:
    it is the way back.
  - One request of a layer at a time (#571). The server takes the requests of one
    connection side by side. Measured against Rex 1.0.0-snapshot.2913 on one control
    connection: of 200 pairs of `session.resize_layer` for one layer sent back to back,
    170 were taken the later one first (its answer names the lower revision), and the
    earlier one's bounds were then the layer's; half a millisecond or more apart, none
    of 40 was. Two requests reach the server together when the link held the first one
    back (a lost packet, a relay, a change of network). So the core has one
    `session.resize_layer` of a layer on its way and sends the next when that one is
    answered. A `moveLayer` or `resizeLayer` meanwhile changes the box that waits, which
    is built on like one that was asked: of several, the last alone is sent, and the box
    on its way itself does not wait. The answer sends it, a refusal too (reported as any
    refused command is), as it was let go: a view does not, whatever it shows, since a
    view tells of no request. Another client's box that came meanwhile is written over,
    as it is by any request sent after it.
  - What ends what is kept. A view that does not float the layer on screen (minimized,
    gone, no bounds), another session's view, or none: the box that waits is dropped.
    A box whose answer came is kept with the session its request was sent in
    (`AskedBox.session`, #618), and only a view of that session ends it: one as new as
    the answer, or one that floats the layer no more. Another session's view, or none,
    leaves it, because back on the session the core first shows the view its follow
    held, which may be older than the answer: a resize let go on it before the newer view
    came would send the place that view still has, and the server would put the layer
    back there (#571's case after a round trip through another session). Another
    session's view that floats the layer ends it: the layer's tab went there, and its
    next request is that session's. The session gone from the list (destroyed, or outside
    the fence) ends it too. Like a pane's float (#607), a box whose answer came has no
    time of its own: the follow reads the session's view on every change, and selecting
    the session asks for a newer one when the follow knows of it. The request on its way
    is still waited for there and back, because it is on its way whatever is shown, and
    its answer asks nothing of a layer the held view does not float. The end of the link:
    everything, and nothing is asked again on the next one. An answer that has not come for `link_dead_ms` (50 s, after
    which a silent link is dropped; this one still talks, and the server answers every
    request): the writer wakes at that time and forgets everything of the layer
    (`loseAsked`, #675), and the state draws the view's box again. Should the layer's
    next `moveLayer` or `resizeLayer` come first, it finds the answer lost the same way,
    keeps nothing of the layer, builds on the view and is sent at once. Should the
    answer come that late, it is taken as any answer, but the box that waited is not
    asked: the screen went back to the server's box when the answer was counted as lost,
    and a size let go a minute before would be the layer's out of nowhere. A box let go
    just before the 50 s are over is dropped the same way, by the writer, the late
    answer or the layer's next move or resize: the core does not keep when a box was
    let go.
  - What is drawn (#675). The state draws a layer whose box is kept at the box its next
    request builds on (the box that waits, else the box asked), each of its panes where
    it is in the layer, while the held view is of the box's session and the answer is
    not lost. The held view itself is not changed: it stays the server's word, which
    ends what is kept. Without this, back on a session whose follow held a view older
    than the answer, the layer was drawn at its old box until the new view, a move or a
    resize preview started there, and the layer jumped when the view came. A view as new
    as the answer ends the box, and it draws the same box unless another client changed
    it since: the server's is drawn then. A refusal, a lost answer, or anything else that
    ends the box draws the view's box again. In the session it was asked in, the box is
    drawn while its request is on its way too, until the answer comes or is lost (up to
    50 s): the app's own place or size of the pane (#567, #571, #597) is over as soon as
    the state shows the box. Another session's view is drawn as it is:
    revisions are each session's own. The cards of other sessions draw their follows'
    views as they are.
- Pane moves. The app chose each one from a layout that may have changed since, so the
  core checks it against the held view right before it sends it. A move that fails the
  check sends nothing and reports one `conflict` error, "the layout changed; drag it
  again". Nothing is replayed after an error or on a new connection.
  - movePane → `session.move_block` (`protocol.moveTo`, no ratio). Both blocks are drawn
    in a tab of the selected session, the anchor is a tiled block, and they differ.
  - swapPanes → `session.swap_blocks`. Both blocks are drawn in a tab (the other may
    float), and they differ.
  - moveToNewTab (alias restoreInNewTab) → `session.new_window` at the end, unfocused,
    with a temporary anchor (`newDockTab`, a `sleep 60` that exits on its own); then
    `session.move_block` beside the anchor; then `block.close` of the anchor only
    (`keep_last` false). The block's tab must hold another block (tiled, floating or
    minimized), or the block floats in a tab without tiled panes. The only tiled pane of
    a tab is refused. One move to a new tab runs at a time; another meanwhile is dropped.
  - After a successful move the core sends `session.focus_block` for the moved block, so
    that its tab shows, unless another session was selected meanwhile.
  - undoMove: the app works out the inverse from the layout before the move. The core
    keeps the highest `revision` among the answers to the last move's requests. It
    refuses an Undo with `conflict`, "the layout changed; Undo is no longer possible",
    when no move completed on this connection and selection, or when the held view (or a
    revision the server has announced) is newer. Then it runs like a move with the same
    checks: swap → `session.swap_blocks`; beside → `session.move_block` with the old
    `ratio`; retab → the new tab flow, then `session.set_window_label` with `label` and
    `session.move_window` before `before`, each when given. An Undo, and the next move,
    end what can be undone: an Undo has no redo.
- Undo a close (#631). For `close`, `closeLastPane`, `closeWindow` and `closeSession`, and each close that
  `closeOtherTabs` and `closeOtherPanes` send, the core uses
  `protocol.CloseHold.negotiated` to request a hold when supported: the seconds of the setting
  `undoCloseSecs` (#793). [Interface › Closing › Undo Close lasts](settings-design.md#closing)
  saves `undoCloseLasts` on the phone. The default is one minute. Off sends 0,
  which asks for no hold and offers no undo. At revision 33 or later the time goes in `undoable_for_secs`
  (0 to 600); below it the only field is `undoable`, whose hold is always 60 s, so a longer time is asked
  for as that field and a shorter one is still kept by the core for the time chosen. The server keeps the
  programs running outside the view. `client.undo_close` on the same control connection restores the original IDs.
  The closes the core makes itself stay final with the plain builders: a forward's tunnel block, the
  sweep, and a dock tab's temporary anchor. Sending an undoable close suspends every Undo on that
  connection until its outstanding closes settle. Only a successful close replaces the previous hold;
  a refused close leaves it available if it has not expired, been consumed or otherwise ended.
  `undoCloseId` is the confirmed, actionable request (zero if none); `undoCloseAvailable` reflects it.
  `settledCloseId` identifies the last queued close once all closes through it have settled, even if
  that close failed. `confirmedCloseId` records the latest successful close independently of either
  field, including while a newer close waits and after the link drops. Android uses that success
  to discard superseded offers across remotes before removing a disconnected owner's receipts.
  IDs on different cores are never compared numerically: app-wide order is the order of user closes.
  Undo stops being available when sent, when each block the server held sent
  `block_closed` (at the end of the hold; a tab's blocks are taken from the view the core holds for its
  session), when their session is destroyed (a session kept for an undo is destroyed to every client all
  the same, so its own event ends nothing), and when the link ends (`clearLink`: a new connection's
  history is empty). A destroyed session sends no `block_closed`, nor does a tab whose blocks the core
  does not know: a kept close also ends the hold it was sent with, plus `undo_hold_grace_ms` (1 s) for the
  close's way there, after it was queued, the writer waking once for it (`Core.watchLink`). Changing the
  setting leaves the holds already sent as they are.
  - Android gets the ID of the close queued by its command synchronously (zero if none), not from a
    possibly older state delivery. Its app-wide offer matches both connection and ID; leaving the
    workspace only dismisses the notice. `{"op":"undoClose","request":42}` asks for close 42 only if
    it is still held under the core lock. The ID is local: `client.undo_close` still sends `{}`. The
    offer is consumed once (there is no redo). A successful answer names the session, window and block that came back.
    Android offers no undo after a `closeOtherTabs` or `closeOtherPanes` that closes more than one tab or pane, as
    the undo would bring back only the last of them; one that closes a single tab or pane is offered like that close.
    A destroyed session comes back attached to no client, and at revision 22 no event says it is back: the
    core asks for the list again, whose answer attaches it, and shows it again when it was the session
    shown and the person chose no session or tab since (`Core.explicit_selects`, `Core.undo_show`). The
    request's pending entry (`UndoAsk`) carries all of that itself: a close made after the undo was
    asked for replaces the kept one, and the answer leaves that one as it is, on success and on error.
    A returned pane's data stream opens again as any view change opens one
    (`reconcile` → `createEntry` → `data.connect`).
- Split sizes. Both ops send `session.resize_pane` (`protocol.resizePane`: `session_id`,
  `direction`, `before_block_id`, `after_block_id`, `ratio`). The server moves the
  innermost split in `direction` that has `before` on its left or top side and `after` on
  its right or bottom side; `vertical` is a split between top and bottom. Every answer
  raises the revision, even when nothing changed, and the server has no batch call.
  - `{"op":"resizePane","before":A,"after":B,"direction":"horizontal"|"vertical","ratio":R}`
    is the drag handle's request, sent as it is. Another `direction`, or R outside (0, 1),
    parses as `unknown` and sends nothing. A split of a floating layer takes it the same
    way (#572, measured on Rex 1.0.1): the layer keeps its bounds, its leaves' `rect`s
    follow the ratio. Two blocks of different layers are refused ("not in the same layer").
  - `{"op":"balanceSplits","window":W}` (Balance Splits, rule in `rex/Balance.zig`) aims
    every tiled pane of tab W at the same area. Each split's target is
    `leaves(first) / (leaves(first) + leaves(second))`, counting every tiled pane under a
    side whatever its direction, so at their targets N tiled panes get 1/N each. One
    `session.resize_pane` goes out per split more than 0.001 from its target, a parent
    before its children, with `before` the first side's last pane and `after` the second
    side's first pane; each ratio is the split's own share, so the order does not matter.
    A split within 0.001 of its target is left as it is, so areas can differ by that much.
    Floating panes are left out. Nothing is sent for a zoomed tab, a tab not in the held
    view, or a tab whose splits are all within 0.001.
    With setting `autoBalanceSplits` on (#666), the core runs the same balancing once after
    this phone's own `split`, `close` or `closeLastPane` of a tiled pane: it notes the tab
    with the request, and balances it when the request's success answer has come and the
    held view shows the change, in either order (the closed pane gone from the tab's tiled
    layout; the pane the split's answer names in `block_ids` in it). A refused request (in
    either order), the tab leaving the view, another session shown, a dropped link
    or the setting turned off drops the note. A layout change it did not ask for is left as
    it is.
    A split can come with a ratio of its own, as another device's `rex split --ratio` makes
    one (#859). The core remembers each split of the held view by its session and the
    server's `split_id`, from the first view that shows it, and whether it came at such a
    ratio: one that is neither the server's half, which a split has that asked for none, nor
    the even one (`Balance.ofItsOwn`). The memory is kept by session and survives a link
    loss: a view of another session leaves it as it is, and an entry goes when a later view
    of its session no longer has the split. A split this phone made itself is known another
    way: by the ids the server's answers name, `split_ids` of `session.new_split` and
    `created_split_id` of `session.move_block`, each kept with the session its request was
    sent in until a view shows it, and it is never told of, whatever ratio it first shows
    (#872). An entry goes when a later view of its session, at least at the revision the
    answer named, no longer has the split: one closed elsewhere before any view showed it
    is not kept past that view. A request that may have made a split and lost its answer
    with the link leaves, by its session, an ask that no view has shown yet: the next view
    of that session read on the new link takes every split it shows for the first time as
    this phone's own, and the asks of the session go with that view, taken or not. A split
    this phone made whose answer was lost is so never told of. The rule takes every split
    the window's first view shows, for the ask does not say which split this phone's
    request made: a split another device made and first seen in that window is taken as
    this phone's own too, and is never told of, whatever ratio it first shows. That price
    is accepted; a missing notice is the lesser fault, and a wrongful notice, for a split
    of this phone's own, is what must not happen. A made entry keeps precedence: the split
    it names is this phone's own without an ask, and every other split the same view shows
    for the first time is still taken as this phone's own. While an ask of that session
    stands, a view taken over from a follow that the connection before read may be older
    than the ask: that view decides nothing of it, and tells of nothing it shows for the
    first time; the asks wait for the view read after it. A session that is never shown
    again keeps its made entries and its asks until the core ends, at most one of each per
    split and request: connecting a different server drops them, with the requests that
    were still on its way (`clearModel`), for none of its splits comes back. One server can
    be saved under two addresses (`Endpoint.same` compares them as text): moving to another
    saved address of the same server drops the records too, although the server's splits
    come back, and a split whose answer came but that no view has shown yet is then judged
    by its ratio alone, which may tell of it once. When the
    balance after this phone's own split or close moves a split that came with a ratio of
    its own, the state's `balanceNoticeId` counts it, once per balance even where one
    balance moves several such splits, and each of them is told of once; the app shows a
    notice that says what happened and how to keep a ratio. Balance Splits itself tells
    nothing. A split left at the half or the even one, by Balance Splits or another device,
    is no longer one of its own.
- paste → terminal write of the bytes of `protocol.pasteInput`. The terminal has bracketed paste
  when its pane has mode 2004 set and its stream shows a live snapshot (the test the
  composer uses); a terminal the core does not mirror has not. With bracketed paste the
  text is framed, and the end mark `ESC[201~` is taken out of it, so the text cannot end
  the paste itself. Without it a text with no control character other than a tab is
  written as it is; one with a line break (`\n`, `\r`) or another control character
  (U+0000 to U+001F, U+007F to U+009F) is written as it is only with `confirmed: true`,
  else nothing is written and the error `paste_needs_confirm` is reported.
  `paneBracketedPaste` answers the same test for the app, which asks the user before it
  sends; the core reads the mode again when the command runs, so a mode that changed in
  between lets no unconfirmed line break through.
- Composer send (`Core.sendComposer`, the app's Compose and the palette's Insert Photo… and
  Insert File…, #656): the draft's files go one after another, each as a
  `com.superlogical.terminal.upload_begin` (`ref`, `name`, `size`) and its `rex.data.bytes.v1`
  stream; the server types each file's path, then a space, once the file has arrived. The
  text goes last as one terminal write (bracketed when the pane has bracketed paste), and
  Send stops there, with no Enter. Every name, size and the text are checked before the first
  file goes. A failure stops the send there, and the app gets how many files went and which
  one failed. Upload batches (`batch`, `index`, `count`, which both 1.0.1 and 1.0.2-preview.1
  take at revision 22) are not used: a batch types no path until its last file has arrived.
- Send and submit (#797) is the same send with Return after the text, so a long prompt is not
  left for the person to submit by hand. From revision 35 the text and Return go in one
  `com.superlogical.terminal.input` request, `args` being
  `{"parts":[{"text":"…"},{"key":"enter"}]}`: the `text` part holds the very bytes `composerInput`
  makes, paste marks and all, so the marks close before Return; a draft of files only has no
  `text` part. The server's own `paste` part is not used. Below revision 35 the core makes two
  `com.superlogical.terminal.write` calls: the text, then `\r`. Measured on 2026-12-08 on the
  loopback, with a program that reads its terminal raw; the evidence is in #797.
  - Rex Server 1.0.2-preview.2 (API 37): `text` `echo hello` and `key` `enter` answer
    `{"bytes_written":11}`, and the program reads `echo hello` and one CR.
  - A `paste` part of two lines and the composer's bytes of the same text as one `text` part
    both write 24 bytes to a terminal with bracketed paste: `ESC[200~`, the two lines, and
    `ESC[201~`, then CR. On a terminal without bracketed paste a `paste` part writes a CR for
    each line break, and a space in place of a control character (`0x03` came out as `0x20`),
    where the composer refuses such a text: so the bytes stay the composer's own.
  - The answer counts what was written, the text's bytes and Return's. The core takes the
    request as confirmed when `bytes_written` is greater than the text's own length (a file
    only, with Return alone: 1), and reports `Unconfirmed` otherwise.
  - A part must hold exactly one of `text`, `paste` and `key`. One with none, one with two, or
    no part at all is `bad_request` 400, and nothing is written.
  - At hello 34 the method fails with `revision_too_low` 400, "needs API revision 35", and
    nothing is written; at hello 35 it works. On Rex Server 1.0.1 (API 31) it is
    `method_not_found` 404, and the two `terminal.write` calls answer 10 and 1 for `echo hello`
    and `\r`. So the core sends `terminal.input` only where the welcome's `api_revision` is 35
    or more (`canTerminalInput`, the gate of "The announced control API revision" above), and
    a `terminal.input` that fails is never followed by the two writes: one that failed sent
    nothing, and one that timed out may have sent everything.
- Terminal size: see "Terminal size" below. Failed `session.own_block` and
  `com.superlogical.terminal.resize` requests are never reported to the host.
- Errors from requests → `host.onError(code, message)`. Not reported: a `closeWindow` or
  `closeSession`, or a close of `closeOtherTabs` or `closeOtherPanes`, answered `not_found` or `session_not_found` (the target is gone, which
  is what was asked for); a `client.undo_close` answered `not_found` (#631, nothing is held);
  a `session.attach` answered `session_not_found` (the session
  went while this client did not see it: its row goes and the core picks, see below);
  and a failed view request of a followed session. Any other error of the attach of the
  session shown is reported, and then no session is selected and none is shown in its
  place. A refused attach of a session that is not shown is not reported and not asked
  again on that connection, unless the user selects the session. An attach whose answer
  is lost (#602, below) is told as a lost view request is: `no_answer` for the shown
  session while no view is held, and it stays selected; nothing for one that is not shown.
  One notice at most a turn: an attach and a view request lost at once say it once.

### Input for a tab, a pane or a session on its way (#1353, #1361)

Until the server has made what `newWindow`, `split`, `newFloating` or `newSession` asked for, the pane before is on screen and has
the focus. A letter typed at once ran in that pane's shell, and the rest in the new one. So the core holds what is typed from the
intent on (`Core.held_input`, the rules in `rex/HeldInput.zig`) and sends it to the new pane.

- Held are `key`, `sendText` and `paste` for the pane that had the focus when the new one was asked for, and for the pane that has it
  now: the new one may be shown before the answer names it, and what the app types there must not pass what is held.
  Input for another pane goes at once. So does a key let go whose press came before the intent.
- It goes to the pane the answer named, or to the focused pane of the session it named, once a view shows it, in the order it was
  typed and before anything the app sends there itself (`settleHeldInput`). It is kept as events, not bytes: the new terminal's
  modes decide how each is written, and a paste of several lines it does not take as a paste is refused with
  `paste_needs_confirm`, as any other.
- The app gets the state that names the new pane a moment after the core has it, and sends what is typed meanwhile to the pane before.
  Until `hold_ms` is over that goes to the new pane as well, while the new pane has the focus (`HeldInput.arrived`).
- It never goes to the pane before. When the new one is not there within `HeldInput.hold_ms` (two seconds) of the intent, when the
  link ends, or when another new tab, pane or session is asked for first, it is dropped and an error says so. With nothing held
  nothing is said. After that the pane on screen takes its input again.
- A refusal is told at once, but comes before anyone can have seen it: what is typed goes on being held until the two seconds are
  over, and is dropped then with the server's reason (`HeldInput.refused`).
- Picking a tab, a pane or a session, and every intent that makes or closes one, ends the holding (`leaveHeldInput`): input from
  there on goes where it is addressed. What is held already still waits for its pane.
- What the keyboard composes, as a Hangul syllable, is in the app until it is committed (`TerminalEditorState.preedit`). The app
  sends it before each of the four intents (`HostConnection.finishTyping`): it is the pane before's. A syllable begun after the
  intent goes on when the new pane gets the focus (#1362): `inputWentOn` says that the new pane is the one asked for, and
  `TerminalInputView.refreshEditorTarget` then binds the editors to it and tells the keyboard nothing, for told of a cursor that
  moved, Gboard starts its composition over.
- In every other case what is composed goes to the pane that shows it (#1365): before an intent by which the person goes to another
  pane, tab or session (`HostConnection.navigated`), so that the core still holds it for a pane on its way, and as a menu, the
  sidebar or another screen covers the panes, the app is left, or Android ends the keyboard's connection
  (`TerminalInputView.sendLeftComposition`). It is dropped only when the connection is down, and when it was composed behind
  another window, as a dictation can be: the pane never showed that.
- A new session is shown a moment before its first pane is known. The app then goes on typing into the pane before (`heldPane`),
  as long as the core holds that for the new one. Without a held pane a workspace that shows none takes no input.

### Creates and their keys (#796)

A create is a request that makes something: `session.create`, `session.new_window`, `session.new_split`, `session.new_layer` and, for a
forward's dial tunnel, `session.new_block`. Each carries an `idempotency_key` of its own: 16 random bytes in lowercase hex, 32 characters
(`protocol.createKey`, from `Io.random`). No gate tells a server that knows no key: a server below 26 ignores the member,
and the request behaves as before.

- `Core.sendCreate` and `Core.sendCreateFor` queue the creates whose answer the person waits for: a new session (`newSession`), a tab
  (`newWindow`, also where the pane's directory was asked first), a split and a floating pane. They keep a copy of the payload
  (`creates_sent`) until its answer (`createAnswered`), with the remote the create was queued for and the time (`keptCreate`).
- A connection that ends without the answer (`clearLink`) keeps the create in `creates_again`, with the entry that handles its
  answer. Its remote is the one taken when the create was queued, not the one current when the link ends: `connect` names another
  remote under the lock and the old link's end is told only after it, so a create read there would go to the remote connected to
  now, which its first attempt never went to. The next connection sends each once more as its first requests (`sendCreatesAgain`,
  right after the bootstrap's answer and before `whoami`, the actions and any other request), in the order of the first attempts
  and with the key of the first attempt. The server answers with what it made then, so one session or pane is there, not two.
- A create is sent again only to a connection of revision `protocol.create_key_revision` (26) or higher, whose server honours
  the key: below it the member is ignored and the resend would be a second create. Only within `create_again_ms` (two minutes) of
  its first attempt: the server forgets a key in time (below), and a resend it no longer knows makes a second one. Only when the
  connection is to the remote the first attempt was queued for. Anything else is dropped, and so is one of a core that connects
  to no remote. A resend is not kept: one that loses its answer too goes as any request does, and nothing is sent a third time.
- Not kept, so not sent again: the `session.new_window` of a pane moved out to a new tab (`startDockTab`), whose move ends with the link;
  the `session.new_block` of a forward, whose listener on the phone ends with the attempt that failed; and `newLayerCheck`, which makes
  nothing. They carry a key all the same.
- A split sent again is not noted for `autoBalanceSplits`: the note of the first attempt is dropped with the link, as every note of a
  request on its way is, and nothing notes the resend.

Measured on 2026-12-08 on isolated servers on the loopback, stable 1.0.1 (API 31), preview 1.0.2-preview.1 (API 37) and preview
1.0.2-preview.2 (API 37), at hello 37 (each line the same on the three):

| Call | What the server did |
|---|---|
| `session.create` with key k1, then k1 again on another connection | One session: both answers name the same `session_id`. |
| `session.create` with key k2 | Another session. |
| `session.create` with k1 and another `label` | The session of k1: the key, not the payload, is remembered. |
| `session.new_window`, `session.new_split`, `session.new_layer`, `session.new_block`: one key twice, then another key | The same id twice, then another object: 2 windows, 3 blocks, 2 floating blocks and 2 blocks for three calls under two keys. |
| One key on `session.new_window`, then on `session.new_split` | The split is made: a key is the method's own. |
| A key of 128 bytes; of 129 and 256 bytes | Made; refused with `bad_request` 400: "idempotency_key is 129 bytes, and the limit is 128". |
| An empty key, twice | Two sessions: an empty key is no key. |
| `session.create` with a member the server was never told of | Made: an unknown member is ignored. |
| The connection ends after the create ran and before its answer was read; the next connection sends the same key | The answer names the first attempt's session. One session in all: the resend made none. |
| The first request never reached the server; the next connection sends the same key | One session in all, made by the resend. |
| The first attempt's answer and the resend's both lost, under one key | One session in all. |
| The same key 480 s and 540 s after the first create; 600 s after | Still the first session; at 600 s another session (both previews; not measured on stable). |

So a resend after about ten minutes makes a second object, as no resend would have: nothing bounds the wait, and the key is remembered
for between 9 and 10 minutes on both previews.

### Sessions and tabs

The core is attached to every session of its server, as Rex for Mac is, and shows one of
them, the selected one. It follows the windows of every other one, so that the state
lists each session's tabs.

- Attachments (`Core.attached`, by session id: `asked`, `attached` or `refused`):
  - A first connection's bootstrap lets the server pick one session. A reconnect's
    bootstrap names every session the core knows in `attach_session_ids`, the selected
    one first, then the others in list order; the server skips an id it no longer has.
    The answer lists them in `attached_sessions` in that order (`selected_session` is
    null then; run live). After a bootstrap that failed, the next one names the selected
    session only.
  - Every session of the list that the connection is not attached to is asked for with
    one `session.attach`, once per connection: after the bootstrap answer, after each
    list answer, and at a `session_created`.
  - An attach on its way (`asked`) is timed as the shown session's view request is
    (`Awaited`, #600, #602): it is lost once `Awaited.lost_ms` (15 s) went by and the server
    answered a request sent after it `Awaited.after_ms` (2 s) ago. At its time, with no
    such answer, the writer sends one `session.list`; that list counts for every request
    on its way, so attaches asked together ask one list, not one each. A lost attach is
    given up as a refused one: its entry is `refused`, its answer, should it come later,
    is dropped, nothing asks for it again by itself (a list answer neither), and selecting
    the session asks again. The shown session stays selected, as when its view request is
    lost: the server did not refuse it. It is told `no_answer` while no view is held, once
    a turn. With a view held (a fenced core's panes of the last connection,
    `resume_pending`) nothing is said: the panes keep waiting for an attach answer, and
    selecting the session or one of its tabs asks again also with that view, its answer
    resuming them. One
    not shown says nothing; its watched blocks keep waiting for their stream tickets
    (`retry`) until it is selected. Only the writer gives an attach up, and it wakes for
    one only while one is on its way.
  - The server holds an attachment as a mark, not a count (measured on
    1.0.0-snapshot.2913): a second `session.attach` on a connection attached already
    answers as the first, with the same client id and the current view; a change still
    brings each event once; one `session.detach` ends it. So a dropped answer leaves the
    server attached while the core holds `refused`: that session's events still come and
    are read as a session's that is not attached. With a fence, one that leaves the list
    then is forgotten without a `session.detach` (`syncAttachments` detaches only an
    attached one), its events coming until the link drops; one that leaves the fence by
    a new name or a new prefix is detached as any other (`unlist`, `setFence`).
  - A session that is destroyed, or leaves the list, is forgotten. No `session.detach`
    is sent for it. The only `session.detach` left is for a session that goes on
    existing outside a fence.
  - The set is the connection's: it is emptied when the link ends.
  - An attached client is listed in `session.list_clients` and is in line for the
    session's blocks. A client in line gets a block when its owner leaves, and the
    terminal then takes the size that client asked for last. So when a session stops
    being shown (another is selected, or the core is parked), the core sends one
    `session.disown_block` naming its panes' blocks: it leaves the line, as the
    `session.detach` of old made it, and stays attached. Measured live: with the phone
    out of the line a terminal the desktop owned at 200x50 kept that size when the
    desktop disconnected; in the line it went to the phone's 40x20. A session that was
    never shown has no size of this client, and nothing of it is given up. Tunnel
    blocks are not panes and stay claimed.

- How it follows: the bootstrap asks for `event_scope: "all"`, which brings every
  session's events. For each session other than the selected one the core holds a
  `Follow` (the view its bootstrap or attach answer carried, read again when a change
  names a newer revision) and, per tab whose lead block is a terminal, a
  `Lead` (title, program, directory, activity, prompt). Nothing of a followed session reaches
  the size rules, although the connection is attached to it, and its only panes and data
  streams are those of the blocks the app demands (below).
- Demanded blocks (`Core.demandBlocks`, #506): the app names the terminal blocks of the
  tabs of other sessions that it draws now (`Core.demanded`, block → session). Each one
  that the followed view of its session draws has an `Entry` with `watched` set: a pane
  and a data stream whose ticket is asked for in the block's own session, once that
  session is attached, and nothing else. No input goes to it, the size rules send
  nothing for it (no `session.own_block`, no `terminal.resize`), its ticket errors are
  not reported, and it has no record in `blocks`: its tab shows what its `Lead` knows.
  `reconcile` keeps these entries beside the selected session's, and `syncWatched` makes
  them match when the demand or a followed view changes. Selecting the session of a
  watched block makes it a pane on the same stream (`promote`), taken as a first surface
  takes one; selecting another session while a pane's block is demanded keeps it, looked
  at only (`demote`), and its block is given up with the session's other panes
  (`session.disown_block`), so that the size rules start over for it
  (`SizeRules.State.givenUp`). A pane that the shown session's view draws stays its pane
  when the demand names another session for the block (a tab on its way there); when
  that other session is shown next, the pane is its pane on the same stream, and its
  tickets name it (`Entry.session`). A new control connection restarts their streams as it
  restarts the selected session's.
- Requests: a follow starts from the view its bootstrap or attach answer carried (#516),
  so no `session.view` is asked for a session that is not shown while its attach is on
  its way, or after an answer brought the view. After that one `session.view` per
  `session_view_changed` of that session with a revision above the view held. While one
  is in flight, further events only raise the wanted revision and at most one more
  request follows the answer. An answer that held no view of the session, or a follow
  view request lost, is asked for once by the next list answer. An attach of a session
  that is not shown that is refused, or whose answer is lost (#602), brings no view:
  its follow asks for one at once. A list answer with the same
  sessions repeats nothing. A tab added, closed, renamed, reordered or made active in
  any session reaches the state this way.
- A new lead asks `com.superlogical.terminal.process`, `…program_status` and `…title`
  once. Afterwards `process_changed` asks `process` again, `program_status_changed` and
  `program_status_removed` ask `program_status` again, and `title_changed` carries the
  title itself. A block event of a block that leads no tab costs nothing. So `title`,
  `program`, `cwd`, `activity` and `attention` of the tabs of sessions that are not
  selected follow without a data stream.
- The bound, without a timer: per lead one request of each kind (`process`,
  `program_status`, `title`) is in flight at a time, and per followed session one
  `session.view`. An event that arrives meanwhile marks it stale, and one more request
  goes out when the answer arrives. So a burst of N events costs at most two requests
  of that kind, and a steady stream costs one request per round trip. The state is
  published only when an answer changes a field. Measured on the test server
  (2026-11-20): `seq 1 300000` in a terminal that is not shown sends 0 to 2
  `process_changed` and the core sends as many requests; 300 short programs in a row
  send 3 to 16 `process_changed` (the server coalesces them) and the core sends as many
  requests. With the bound taken out the counts are the same: on a LAN the answer comes
  back before the next event, so the bound is for slow links and for servers that
  coalesce less. A request whose answer is lost on a live link gives its turn back at its
  time (#613, below).
- `event_dropped` for a followed session reads its view again, and its lead block
  (all three methods) when the event names one. A session that leaves `session.list`
  without a `session_destroyed` is no longer followed.
- Selecting another session sends no `session.detach` and no `session.attach` when the
  connection is attached to it. The session shown until now is followed from the view
  and the block texts its panes held, so its tabs do not blink and nothing is asked
  again; its panes and their streams go, and its panes' blocks are given up
  (`session.disown_block`, above). The newly selected one takes the view it was
  followed with at once (`adopt`): its follow and leads end, its panes are made and
  their streams start, without waiting for the server. One `session.view` is asked with
  it, for what a follow does not keep: `block_owner_changed` of a session that is not
  shown is not read, so a pane made from a followed view counts as not owned until that
  answer, and its first surface takes it. A session whose attach is still on its way
  (`asked`) is shown when that answer brings its view; one that was refused, whose attach
  answer was lost, or is not attached, is asked for again.
- A `session.view` of the shown session can fail (an error answer is reported, except
  `session_not_found`) and leave it without its tabs. Selecting the shown session again
  while the core holds no view of it goes the way a newly selected session goes: attached,
  it installs the view a follow holds, if any, and sends one `session.view` unless one is
  on its way; with its attach on its way it waits for that answer; refused or not attached,
  it sends `session.attach`. With a view held, as while a fenced reconnect resumes it, it
  sends nothing, so taps cost no requests (#558). A home-screen shortcut's Try Again and a
  tap on a session header without tabs are such selections, and so is anything that
  selects one of the shown session's tabs (`selectWindow`, with or without the session:
  the sidebar's tab row first), which also sends its `session.focus_window`. The rule is `askShownAgain`, which #600 and #602
  extend (below). A dropped link needs none: the next bootstrap brings the shown
  session's view. A tap on a header with tabs folds them and selects nothing, and the
  overview's chip of the shown session sends nothing: neither asks again.
- The shown session is not left without its tabs in three more ways (#600):
  - A `session.view` of the shown session not answered for `view_lost_ms` (15 s) is lost
    once the server is known to have read it: it answered a request sent after it on the
    same link, which keeps the order of what it carries however long it stalled, and
    `view_after_ms` (2 s) went by since, for the server answers requests side by side. So
    a link back from a stall, which brings the events made meanwhile before the answer,
    does not lose it. At its time, with no such answer yet, the writer sends one
    `session.list` to learn it; a link that stays silent is the link watch's
    (`link_probe_ms`, `link_dead_ms`). A lost request is given up as a failed one, and
    selecting the session asks again. Without a view `no_answer` is reported, and its
    answer, should it come later, is dropped, so that what was said and what is shown
    agree. With one the screen is there, nothing is said, the next
    `session_view_changed` asks again, and its answer, should it come after all, is taken
    as an update (#613, below). So does selecting the session
    again, or picking one of its tabs, while a newer revision than the view's is known
    and no request is on its way (an update lost or refused). The writer wakes for it only
    while one is on its way (at its time, and once the server read it); with the view
    held nothing is timed. 15 s and 2 s are under a home-screen shortcut's wait (20 s),
    so the Try Again it offers then asks again. It is not sent again by itself: a server
    that loses answers on a live link would be asked over and over. The rule is
    `Awaited`'s (`view_lost_ms` and `view_after_ms` are its times), and a lost
    `session.attach` answer is timed by it too (#602, Attachments above), and so are the
    other requests that keep a mark until their answer (#613, below).
  - A follow's view of the shown session that comes while the core holds none of its
    own (its own request failed, or is on its way) is its own view at once, as when a
    session is selected with it (`adopt`), and one `session.view` is sent unless one is
    on its way. Its own answer, should it be older, is dropped as any older update is, so
    the floating layers' memory is not settled against an older view.
  - `session_view_changed` of the shown session, attached, while the core holds no view
    of it sends one `session.view` unless one is on its way. With its attach on its way,
    that answer brings the view and is read again when it is older than the change.
  - A pane notification opened while its session is shown without its tabs selects it
    again, as the shortcut's Try Again does; the rule that decides (`openStep`) is the
    app's.
- Requests that keep a mark until their answer are timed as the shown session's view
  request is (#613), in one table by request id (`Core.awaited`). What each waits for is
  its `pending` entry, and its time goes with its answer, its give-up, its target
  (`unawait`: a pane, a lead or a follow that goes, a pane only watched from then on) and
  the link. The writer alone gives one up, nothing is said, and none is sent again by
  itself:
  - A pane's `com.superlogical.terminal.write` (`Entry.write_inflight`), as sent. The
    server answers a write as soon as it holds it, whether the terminal reads or not (1 to
    2 ms for 64 writes of 64 KiB into a raw terminal that reads nothing, on
    1.0.0-snapshot.2913), so the answer was lost and not the bytes. Written again it could
    run a command twice. What was typed meanwhile, never sent, is written now, and the
    pane's stream shows what the terminal got. A write the server refused, its refusal
    lost, is the one case this cannot tell: that chunk is missing.
  - A `session.own_block` take (`SizeRules.State.take_inflight`), as a refused one:
    nothing takes the block again by itself, the pane's next use or show does.
  - A tab's `process`, `program_status` or `title` read (`Lead.Refresh`) and a followed
    session's `session.view` (`Follow.inflight`): read again if something changed
    meanwhile (for a follow also when a newer revision than its view is known), else at
    the next change. A follow's view counts as not asked on the connection then
    (`Follow.asked`): the next list asks for it again.
  - Their late answers are dropped, except a view request's that was given up without a
    word: the shown session's with a view held, a followed session's with a view or none.
    Its answer is taken as an update (`Pending.late_view`, `late_follow`), an older view
    than the one held dropped, and it clears no mark: a request sent after it waits for
    its own answer. A followed view taken so is the selected session's when its answer
    would have been (`adopt`, #600). One is kept per view, and it is forgotten when the
    answer to a request sent after it comes, when the view goes (another session shown,
    the follow ended or taken by `adopt`) and when the link drops. A request given up
    with `no_answer` drops its late answer, so that what was said and what is shown
    agree.
  - The writer wakes for them only while one is on its way: with none it waits as it did
    before.
- Intents that name a session:
  - `{"op":"newWindow","session":S}` and `{"op":"selectWindow","session":S,"window":W}`:
    when S is not the selected session, S is shown first as a selection shows it (no
    detach, no attach), then `session.new_window` / `session.focus_window` is queued on
    the same connection, after the `session.view` that showing asks. Whichever answer
    comes first, the panes end on the tab asked for: the view held is replaced by the
    `session.view` the method's `session_view_changed` asks for. Without `session` both
    act on the selected session, as before.
  - A `selectWindow` that names a session that is not shown is a pick (`Core.picked`):
    the state names W the active tab as soon as S is shown, although the view S was
    followed with, and a view the server read before it ran the focus, name the tab S
    had before. The focus answer's `revision` says which view holds the focus: a view at
    least that new is the server's word again (the core reads it if no event asked), and
    so is one that names W itself. A refused focus, a view without W, or another
    selection ends the pick at once, and the state names the tab the server named. A
    `selectWindow` in the shown session while a pick is not settled replaces the pick.
  - `{"op":"closeWindow","session":S,"window":W}`, `{"op":"closeSession","session":S}`,
    `{"op":"renameSession","session":S,"label":L}`,
    `{"op":"renameWindow","session":S,"window":W,"label":L}` and
    `{"op":"renameBlock","session":S,"block":B,"label":L}` are sent for S whichever
    session is selected, and select nothing. (The server takes them from a connection
    that called `session.bootstrap`, attached to S or not; run live for the first four, and
    `renameBlock` from a connection attached to S, #665.) An empty label restores the name
    the server made.
  - Each of them without a connection reports `not_connected`.
  - Tab moves: `{"op":"moveWindow","session":S,"window":W,"before":B}` puts tab W before tab
    B of S; without `before` it goes to the end. Without a connection it reports
    `not_connected`. It is one `session.move_window`, sent for S whichever session is
    selected, and selects nothing. The core does not check it against the held view: the app
    sends it from the order it shows, and the server refuses a tab that is gone (the error
    reaches `host.onError`, as a rename's does). The answer is `{"revision":N}`; the core
    takes N as a `session_view_changed` of S would be taken, so a newer N reads the view of
    S (selected or followed) at once and an N it already holds reads nothing. Measured on
    the real server: the answer was `{"revision":6}` and the server also sent one
    `session_view_changed` with that same revision. It adds nothing once the view is read;
    one that arrives while that read is in flight asks for one more read, as any event does.
    Never replayed on a reconnect.
  - Session moves: `{"op":"moveSession","session":S,"before":B}` puts session S before
    session B in the server's order; without `before` (or with `before: null`) it goes to
    the end. Without a connection it reports `not_connected`; with a fence, a session S
    that does not exist for this core is dropped without a request or error. It queues one
    `session.move` (`session_id`, and `before_session_id` when `before` is given) for S
    whichever session is selected, and selects nothing: the bootstrap's `event_scope` lets
    the connection move any session, attached or not. Server errors reach `host.onError`,
    and it is never replayed on a reconnect. The server's `session_moved` event has the
    core request `session.list` again so the session list reflects the new order.
- The selected session is destroyed (`session_destroyed`, by this client or another):
  the core shows the session after it in the list, else the one before it, else none
  (`neighbour`), and the state says so at once. After `park` it selects none.
- A session named before the first connect (`selectSession`, then `connect`) that the
  server no longer has, and a `session.attach` answered `session_not_found`: nothing is
  attached for it and the core shows the first listed session (there is no place in
  the list to take a neighbour from).
- `{"op":"park"}` (a parked remote): no selected session, no view of its own, and no
  panes or streams but those of demanded blocks. No `session.detach` is sent: every
  attachment stays, and so does the session list. Every session is followed, the one
  shown until now from the view its panes had (#518): the state lists the tabs of every
  session, at the cost of the requests a followed session has. The panes' blocks of the
  session it showed are given up (`session.disown_block`). A reconnect of a parked core
  names the sessions it knows and shows none. `selectSession`, `resumeSession`, or an
  intent that names a session to select, shows one again without an attach, at once when
  its view is held.
- A reconnect: the bootstrap names every known session, the selected one first; each
  followed session's view and each lead are asked for once on the new connection, since
  events sent while the link was down are gone. The tabs held stay in the state
  meanwhile.
- The fence, `{"op":"fence","prefix":"velo-test-3-"}`: with a prefix, a session
  exists for this core only when its label starts with the prefix, or this core created
  it since it started (the id its own `session.create` answered). A debug build of the
  app sends it, before `connect`, so that development on a shared server never touches a
  session someone else uses, including one made while the app runs; a release build
  sends none. The intent is accepted at any time and replaces the prefix; no prefix or
  `""` is no fence and changes nothing (the same requests and the same state as without
  the intent). The prefix is kept across connections. A session that does not exist:
  - is in no `sessions[]` of the state and is never the top-level `session`;
  - is never attached or shown: `selectSession` and every intent that names it are dropped (no
    request, no `onError`), and the pick and the neighbour rule work on the list without
    it, so they skip it in both directions and give none when no other is left;
  - is never followed: no `session.view`, no lead request, and every event of it is
    dropped without a request (a `session_label_changed` is read for its label only).
  The label decides whenever it is known (`session.list`, `session_created`,
  `session_label_changed`): a session renamed out of the prefix stops existing (it is
  detached, the one request that names it, and when it was the selected one the core
  picks as after its destruction), one renamed into it starts existing (the list is
  read again, and it is attached).
  No label is known at the bootstrap, so with a fence the bootstrap always asks for
  `attach_session_ids: []`, also with a selection. When its answer has brought the list,
  the core attaches every session that exists for it (`session.attach`, one each) and
  shows the selected one if it exists, else picks the first that does. The attach answer
  of the session shown confirms which panes survived. The core
  restarts each surviving stream once. Input entered on a held pane while the attach
  is pending stays with that pane. After attach, the core applies the size rules and
  queues any required `session.own_block` before sending that pane's buffered input.
  A pane removed by the attach answer or by a session switch loses its queued input.
  If the bootstrap reports an attachment to a different session, the core detaches
  it before creating a view or pane for it.

### Keyboard composition preview

The pane draws up to 256 bytes of uncommitted IME text locally, using Ghostty's cell widths.
The limit applies to the preview, not to the text sent on commit. The app sends Latin letters
that a keyboard composes only for its suggestions as they are typed, so the preview holds only
what the remote does not have yet: a Hangul syllable, kana, or a suggestion before its commit. Before displaying an edit,
the core asks for the block's `terminal.input_mode` and `terminal.process` in parallel. Neither
request contains the composition. A canonical read with echo off, or a foreground program named
`sudo`, `su`, `passwd` or `doas`, hides the preview. Bash readline disables both echo and canonical
input, so it can still show compositions. Missing or failed replies leave the preview hidden.

This is not a universal password detector. A different program that reads secrets in noncanonical
mode can look like a line editor. A slow or unsupported server can delay or suppress the preview;
neither condition prevents the keyboard from committing input.

### Terminal size (`rex/SizeRules.zig`)

A Rex terminal takes its size from the client that owns its block, and the server keeps
the size each client asked for last (`desired`) and applies it when that client becomes
the owner. So the device used last decides the size with takes alone, and there is no
timer. The rules give no block up; the core gives up the panes of a session it shows no
more (`session.disown_block`, see "Sessions and tabs"), and a pane that goes on then,
watched, forgets what this client took and asked for (`State.givenUp`): shown again it is
taken and sized as by a first surface, also when the overview closes on its tab. Kotlin reports events; the
core decides. `SizeRules.State` (one per terminal block, in `Entry.size`) holds the
decisions as a pure function `step(event, wanted, can_send) → {take, resize}`; `Core`
feeds it and sends what it returns through the request queue, the take before the size.

- Wanted size: `pane.fitGrid(w, h)` of the size the app gave the pane's surface last:
  columns and rows of the local cell (font size × pinch scale, line height) that fit the
  surface less the padding on both sides, at least 1 × 1, with the cell size in px.
- `paneSurface(block, window, w, h)` with an area, for a pane that is not shown: the pane
  is shown. The core sends `session.own_block` (`take`) unless this client owns the
  block, then `com.superlogical.terminal.resize` with the wanted size unless it is the
  size asked for last. A surface with a zero axis shows nothing: no take, no size, and a
  `fit` meanwhile waits for an area.
- `paneSurface` for a pane that is shown (the view changed size: keyboard, rotation,
  fold, split): the surface is replaced and its size kept; nothing is sent.
- `panePreview(block, window, w, h)` (the tab overview): the pane's surface is a preview.
  The pane has a surface but is not shown, exactly as after `paneSurface(block, null)`:
  nothing is sent, and a take or a size still owed is dropped. While it is a preview,
  `fit`, the settings, a touch, a key and `sendText` send no take and no size; typed
  input is still written to the terminal (`com.superlogical.terminal.write`), because
  whether keys reach a pane in the overview is the app's decision.
- `paneSurface` for a pane whose surface is a preview (the same window: the attach is in
  place, see docs/native-internal.md): the pane is shown, as by a first surface. A take
  unless this client owns the block, the wanted size unless it is the size asked for
  last. So into the overview and back with nothing changed sends nothing, unless another
  client took the terminal meanwhile: then this is a take. The app uses it for a tab that
  becomes the shown one (another card, a tab switch) and for a pane that was used on the
  way (a pinch changed its text size).
- `paneResume(block, window, w, h)` for a pane whose surface is a preview: the app says
  the overview closed on the tab it was opened from, and this pane was shown there.
  Looking at the overview is no use of a terminal, so a pane that was shown when its
  preview began, and has had a surface ever since, is shown again as it was: no take,
  also when another client has the terminal now, and the wanted size only when it is not
  the size asked for last (the pane area changed meanwhile). A take that was still owed
  when the preview began is owed again. The return is used once. For every other pane (it
  was never shown, or it lost its surface while it was a preview) the call is
  `paneSurface`. After it the pane is shown: a touch, a key or `sendText` takes as always.
- `paneSuspend(block)`: the pane's surface went away because the app left the screen (the
  screen went off, another app came to the front; Android destroys every surface then).
  The pane has no surface and is not shown, as after `paneSurface(block, null)`, but the
  rules remember that it was shown. `paneResume` for it, when the app is on the screen
  again, is the same return as from a preview: no take, also when a desktop client took
  the terminal while the phone was locked, and the wanted size only when it is not the
  size asked for last (the phone was folded meanwhile, or the link dropped and the server
  holds no size from the new connection). `paneSurface(block, null)` after a suspend (the
  pane was closed while the app was away) forgets the return. Without this the phone
  took every shown terminal back each time it was unlocked.
- The app calls `paneSuspend` and `paneResume` the same way when its own sidebar or
  screen covers the panes and gives them back (the sidebar where it takes the panes'
  place, Settings, the Tailscale screen, pairing). The pane's view is gone then and the
  pane is not, so the rules are the same: back with the size it had, the pane sends
  nothing, and back with another size (the window was rotated or folded meanwhile) it
  sends the size and no take. The app decides which panes come back (`PaneCover` in
  `ui/PaneCover.kt`): a pane of another tab or session, and one whose view went away
  without a cover, get `paneSurface`. Without this, opening and closing the compact
  sidebar took every shown terminal from the desktop.
- Intent `fit{block}` (the app: a surface size that has settled, a pinch that ended) and
  the settings `fontSize`, `fontLineHeight`, `panePaddingPx`, `display` (every shown pane):
  the wanted size is computed again and asked for when it differs from the size asked for
  last. `paneScale` alone sends nothing. `display{pxPerSp, panePaddingPx}` replaces the
  factor given to `create` and the padding together, so each pane is fitted once: the
  activity handles a `density` change itself and a font scale change keeps the cores, so
  the app sends the display's scale (Display size, Font size) when it changes. The app
  sends the padding only this way.
- Setting `cursor{style, force}` (#652): `style` is `block`, `bar` or `underline`, the shape
  where a program asks for none. Every pane, and each pane made later, sets it as Ghostty's
  default cursor style (`GHOSTTY_TERMINAL_OPT_DEFAULT_CURSOR_STYLE`, set again after a
  snapshot restore), so a program's `CSI n SP q` keeps its own shape until `CSI 0 SP q`.
  With `force` the renderer draws the chosen shape whatever the program asked for. A value
  with another shape or without `force` changes nothing.
- Touch down (`paneTouch` action 0, or intent `touch{block}` for a touch the app does not
  pass to `paneTouch`), a key that produces bytes, `sendText`: a take when this client
  does not own the block and the pane's surface is not a preview. No size is sent with
  it, because the server applies the one it holds; only a shown pane that asked for none
  on this connection asks with it.
- At most one take per block is in flight; a pane shown again while one is in flight
  takes after its answer if this client is not the owner then. The owner is read from
  `session.view` (`Block.owner`) and `block_owner_changed`, compared with the welcome's
  client id (`Core.client_id`). A take that succeeds makes this client the owner unless
  its answer names another client for the block.
- `paneSurface(block, null)`, and `panePreview(block, null)` which is the same call: the
  pane has no surface and is not shown. Nothing is sent and the size asked for last is
  kept.
- A reconnect claims nothing. It forgets the size asked for last, so the next show or
  `fit` asks again. A pane shown, or fitted, while the link was down is taken and sized
  when the session is attached again.
- While another client owns a shown block the pane draws the server's grid as before.

### Moving a floating layer (`rex/FloatMove.zig`)

Pure rules, no I/O and no state (#567). A floating layer's bounds are `[x, y, w, h]`,
fractions of its window. The server keeps only bounds inside the window. Measured against
Rex 1.0.1, it refuses an `x + w` that is 1e-8 above 1 (`[0.30000001, 0.3, 0.7, 0.7]`,
`bad_request`) and takes bounds whose sum is exactly 1 as doubles add
(`[0.3000000000000001, 0.3, 0.7, 0.7]`). What it does with a sum between the two was not
measured, so the core sends none: its sums are never above 1. A move changes x and y and
keeps the size. Each axis is judged alone.

- `last(size) f64`: the greatest start of a box `size` long: `1 - size`, with
  `last + size <= 1` as a double adds them. Rounding to nearest gives that by itself; a
  step down in `last` guards it and does not run. 0 for a box that fills the axis.
- `fit(position, size)`: `position` kept in `0 … last(size)`.
- `Place` (`start` 0, `centre` 1, `end` 2) and `at(place, size)`: 0, `last / 2`, `last`.
  Three places on each axis make the nine places of a box.
- `placeAt(position, size) ?Place`: the place within `near` (1e-4) of `position`, null
  between places. A box with no room is at its centre.
- `snap(position, size, reach)`: `position` fitted, and on the nearest place when that is
  no farther than `reach`. The reach is at most an eighth of the room, so at least half
  the way between two places is free.
- `gone(was, travel, slop) bool`: whether a finger has gone along an axis in the drag it
  is on: it `was`, or its travel there is farther than `slop` px, either way. The slop is
  the touch slop, how far a finger that means to stay wavers. With no slop said (0, or no
  number) any travel but 0 has gone. It is the one rule a move, a tear-off and a resize
  share (#592). An axis once gone stays gone until the finger lifts, as a pane torn off
  stays off (`torn`): the app keeps the answer for each axis of a drag and says it again
  as `was`. The rule itself keeps nothing.
- `drag(origin, size, travel, extent, reach, went, mirrored)`: where a finger's drag puts
  a box that started at `origin`. `travel`, `extent` and `reach` are px along the axis;
  `mirrored` is the x axis of a right-to-left layout, where the finger's way is the other
  way round. `went` is what `gone` says of the axis. An axis the finger has not gone
  along keeps the box where it began, fitted and on no place it was not on: a drag across
  is no move down, and a box that began within reach of a place and off it stays off it.
  From the moment the axis is gone the box is the whole travel from where it began and
  snaps as on any drag. So the box jumps there, once: by the slop (8 dp), and by up to
  the slop and the reach together (20 dp) when a place takes it from there. It does not
  go back when the finger comes back within the slop, so a finger that wavers around the
  slop does not shake the box, and a place it came onto is felt once. One case is left: a
  box that began the slop and the reach together (20 dp) short of a place has the slop's
  edge on the reach's edge, and a finger that wavers there goes onto the place and off it,
  with a step each time it comes on, as since #567. The memory is of the slop, not of the
  reach. A box that began on a place leaves it at the reach as before, since the reach
  (12 dp) is past the slop (8 dp); where the room is under eight slops the reach is the
  shorter and the box leaves at the slop. A mouse and a touchpad drag by the same slop as
  a finger.
- `step(position, size, forward)`: the next place toward the end or the start, the last
  one that way when none is farther. `settle(position, size)`: the nearest place.
- `placeOnScreen` and `stepOnScreen`: the same by the screen's left and right, for a
  `mirrored` axis.
- `tidy(value)`: six decimal places. `moved(bounds, x, y) [4]f64`: what `Core.moveLayer`
  sends.

JNI (`FloatMoveNative`, `io.github.yhzion.velo`, in `jni.zig`): `gone(was: Boolean, travel:
Float, slop: Float): Boolean`, `drag(origin: Float, size:
Float, travel: Float, extent: Float, reach: Float, went: Boolean, mirrored: Boolean): Float`,
`place(position: Float, size: Float, mirrored: Boolean): Int` (the place's code as the
screen shows it, left or top 0, or -1 between places), `step(position: Float, size: Float,
toFar: Boolean, mirrored: Boolean): Float` and `settle(position: Float, size: Float): Float`.
The app reaches them through `ui.FloatMoveRules` (`ui.NativeFloatMoveRules` in
`ui/FloatMove.kt`). A floating pane's handle (`ui/PaneHandle.kt`) reports the finger: a drag
that passes the touch slop before the long press. The app says the same slop to `gone`
(`LocalViewConfiguration`'s `touchSlop`, in px) at each step of a drag, keeps what it
said of each axis until the drag is over (`ui.DragAxes`, one for a move, a tear-off and a
resize each, begun with no axis gone), and says that to `drag`. A tear-off's is kept from
where the finger went down: an axis it went along before the pane came off is gone when
it does. `WindowPanes` draws the layer's panes
where `drag` puts its box, feels each place it comes onto (`Feel.Step`), and on release
sends `moveLayer`. The place sent is the one where the finger lifted (#596): the lift is
the drag's last step, for a move, a tear-off and a resize alike. The system's last move
event need not be there. Measured on the emulator, a quick drag's last move was a place
the system predicted 8 ms ahead of the finger (28 px past the lift), and a short
`input swipe`'s was up to 102 px short of it; the lift carried the finger's own place
each time. No speed is added to it. The box moved is as large as it is drawn: a resize on its way has changed
how far it may go. The place stays drawn until the state has the layer elsewhere, or for
1500 ms when the server refused it, as a split's ratio does. The wait is `WindowPanes`'s
own, so it ends when the handle is gone too (the connection down, the overview open). It
is a wait for a state that says nothing of the layer: when the state changes the layer's
box and the value is still on its way, the wait starts over (`FloatKeeps.seen`), because
the core sends a layer's next box only with the answer to the one before, which is what
the state then shows. It starts over once for each value (#593): the core holds one box
of a layer behind a request, so the change after a held value's let go is the answer it
waited for, and a value the server refused, or the core dropped, is over a wait after the
first change, whatever moves the layer after that. Two orders spend that one new wait
before the value went out, and the value is then over 1500 ms after that change: another
client changes the layer between the let go and the state's answer to the request before;
or three values are let go in a row, the third between the answer to the first and the
state that shows the first. A third order has no new wait at all (#607): the server
refuses the request before the value, so no state changes the layer's box, and the core
sends the value on that refusal (`layer_box`); its wait is what is left of the 1500 ms
from its let go. Starting it over there would need the core to tell the app that a held
value went out, which is state the core does not keep, and the server seldom refuses the
box of a layer that is still there (the core fits it in the tab). The value is drawn
again once the state has it, so the pane is at the server's box in between only where
the way to the server and back is longer than about 750 ms. A
place and a size wait the same way (`FloatKeeps`, of which `FloatMoves` and `FloatSizes`
are the two): each compares its own part of the state's box alone, so a move and a resize
let go one after the other each stay until the state has its own; the state's answer to
an earlier value is on the way to a later one and does not end its wait (it is the value
within `FloatNear`, the rules' `near`, since the core tidies what it sends); and letting go
where the state still has the layer is a request while another value is on its way. A
part of the box that was sent twice, a value and the way back to it, counts as the first
of the two while the state has it. A
screen reader's actions on the handle (Move Pane Up, Down, Left, Right) send `step` on
their axis and `settle` on the other, so the pane lands on one of the nine.

#### Tearing a tiled pane off its layout (#573)

The same file holds what a drag of a tiled pane's handle needs before it becomes that move.
Measured against the workstation's Rex (1.0.0-snapshot.2913): `session.float_block` takes `bounds` and puts the new floating
layer there (`[0.3, 0.021804, 0.7, 0.7]` came back the same in `session.view`), judges them
as a move's (a sum 1e-8 above 1 and a negative start are `bad_request`), answers
`{layer_id, revision}`, refuses a block that floats already, floats a tab's last tiled
block too, and leaves the focus where it was.

- `floated`: the bounds a pane floats at when no place is asked for, `[0.15, 0.15, 0.7,
  0.7]`. `floated_size`: that size, the same each way.
- `tear_dp` (24) and `torn(was, dx, dy, density) bool`: the pane is off once the finger is
  more than `tear_dp` from where it went down, and then stays off (`was`) wherever the
  finger goes.
- `give(along, across, limit)`: how far the pane is drawn from its place on one axis
  before it is off: the finger's way with the overview card's resistance (0.55), never as
  far as `limit`. The app gives the gap between panes as the limit, so no pane's surface
  is drawn over another's.
- `under(finger, extent, size, along, inset, mirrored)`: where the box starts so that the
  point `along` of its length (the handle's middle across, 0 down) and `inset` px from it
  is under the finger. Not fitted: `drag` fits it, and the finger's way back brings the
  handle under the finger again.
- `tornTo(x, y) [4]f64`: what `Core` sends for a `float` with a place: `moved(floated, x, y)`.

JNI (`FloatMoveNative`): `floated(): Float` (the size), `torn(was: Boolean, dx: Float, dy:
Float, density: Float): Boolean`, `give(along: Float, across: Float, limit: Float): Float`
and `under(finger: Float, extent: Float, size: Float, along: Float, inset: Float, mirrored:
Boolean): Float`, behind the same `ui.FloatMoveRules`. A tiled pane's handle reports the
finger as a floating one's does (`ui/PaneHandle.kt`, `PaneHandleTear`), where the pane's
menu offers Float (`offersTearOff`, `ui/FloatTear.kt`). Before the pane is off its card is
drawn `give` from its place, and a finger that lifts there sends nothing. Off
(`Feel.ThresholdOn`, once), a picture of its terminal is drawn in a box of `floated` size
where `drag` puts it from `under`, over the tiled layout, which stays as it is: no terminal
is resized for a gesture that may be cut short. It feels each place (`Feel.Step`) and on
release sends `float` with x and y, once. The picture stays until the state lays the pane
out no more, or for the move's 1500 ms when the server refused it; the wait is
`WindowPanes`'s own (`FloatTears.outwait`). A second finger ends it with nothing sent
(`Feel.ThresholdOff` when the pane was off and the state still lays it out: a pane another
client floated or closed meanwhile goes back nowhere, and is not felt). While the pane is
off, its dimmed tiled place and its picture take the touches that begin on them, and the
picture has no handle and no grip: the new layer has no id before the state has it, so no
`moveLayer` and no `resizeLayer` can follow the tear before a view shows the layer. (The
band of a divider that does not name the pane, in a nested split, is the one touch that
begins over the dimmed place and is not the place's alone: a drag across that divider
moves it, #1297.) The core
keeps no asked box for it either (`Core.asked` is by layer id, and only for a layer the held
view floats): the layer's first move or resize builds on the view that first shows it.

Until that view the state still tiles the pane, so three ways to a second request stay
open, and each is closed where the request would be made, since the server refuses it
(400): the rail's menu and the palette still offer `Float` and `Float and Minimize`, a
screen reader still reaches the handle's menu under the dimmed place, and the touch band
of a divider beside the pane reaches over that place. The core sends no second
`session.float_block` for a pane it asked to float (`Core.floating`, by block id, for
every `float` and for the float of a `minimizePane`, not the tear's alone). What it notes
of the pane is the wait for that request (`Wait`, which a layer's box in `Core.asked`
keeps too: for both a view as new as the answer shows it and an answer is lost by the
same time, #597), and the session the pane was asked in (`FloatNote`, #607): only a view
of that session tells whether the pane floats. A layer's box keeps its session the same
way (`AskedBox`, #618): another session's view, or none, ends neither. Only a Float
asked in the pane's session is held back (`floatAsked`); asked in another session, where
the pane's tab went meanwhile, it is sent and noted there.

- The answer, matched by its request's id: a refusal, an answer without a revision, and
  one the held view of the pane's session is as new as end the note. So does one that
  comes while that view does not tile the pane. Else the note waits for a view of the
  session.
- A view of the pane's session as new as the answer, or one that tiles the pane no more:
  over, once the answer came. Another session's view, or none, leaves the note (#607):
  back on the session the core first shows the view its follow held, which may be older
  than the answer and tile the pane still, and a Float pressed before the newer view came
  would be refused. Another session's view that draws the pane ends it: the pane's tab
  went there (`session.transfer_window` needs no view of the session it leaves). While
  the request is on its way the pane stays noted whatever is shown, there and back, as a
  layer's request does.
- The pane's session gone from the list (destroyed, or outside the fence): over, once
  the answer came. A pane closed while its session was away is tiled by no view of it.
- The end of the link: everything.
- An answer that has not come for `link_dead_ms` (50 s, on a link that still talks): the
  writer wakes at that time and forgets the note (`loseFloating`, #680), and the state
  draws the pane as the view has it again. Should the pane's next `float` or
  `minimizePane` come first, it finds the answer lost the same way and is sent. The late
  answer is then the answer to no request that is waited for, and leaves the newer note
  alone.
  Once the answer came there is no such time: the note waits for a view of the session.
  Should the view asked on the way back be lost, a Float on the older view sends nothing
  and tells nothing until a view comes; the late answer of a view given up (#613) and
  selecting the session again (`askShownAgain`) bring it.
- What is drawn (#680). The note keeps the box the pane was asked to float in (where it
  was torn to, or the usual place; none for the float of a `minimizePane`, which its
  answer minimizes), and whether another session, or none, was shown since it was made
  (`FloatNote.left`, set when the selection leaves the session). On its own session the
  app draws the tear until the view (`FloatTears`), and the state draws the pane as the
  view has it. Back on the session that picture is gone with the tab, and the view the
  follow held may tile the pane still: the state's copy of the view (`drawnView`) then
  takes the pane out of its tab's layout as the server does (the split that held it is
  its other side, every other split keeps its ratio) and floats it on top in the box,
  with no layer named, so that nothing moves or resizes it before the view names its
  layer. Panes torn off one tab go on top in the order they were asked (`FloatNote.asked`,
  the request's id), and a tab whose zoomed pane floats is zoomed no more, while another
  pane zoomed stays so: as measured on the server. Before, the pane was drawn tiled until the view, and jumped to its place then.
  Whatever ends the note (a refusal, a view of the session as new as the answer, the
  pane's tab gone to another session, a lost answer) draws the pane as the view has it
  again. A note whose answer is lost is drawn so from that time, whatever publishes the
  state. Another session's view is drawn as it is.

And a divider beside a pane that is off its layout is not drawn and takes no drag
(`LayoutTree`), whether the handles are drawn or went with the overview: the server
refuses a resize of two panes of different layers. It is hidden once the pane is off,
not while it only gives. Those are the dividers that name the pane (the split's `before`
or `after`). In a nested split the divider of a split around it names another pane and
stays: its band may lie over the dimmed place and takes a drag there, which the server
takes, being of two tiled panes. Any other command on the pane (close, zoom, split, a
move to a tab) goes out as for a tiled pane, and the server judges it by the layout it
has.

### Resizing a floating layer (`rex/FloatResize.zig`)

Pure rules, no I/O and no state (#571), beside the move's. A resize by the corner grip keeps
x and y, the corner opposite the grip, and changes w and h. Each axis is judged alone: a box
that starts at `origin` is from the least size to `most(origin)` long. The server has no
least size of its own: measured against the workstation's Rex (1.0.0-snapshot.2913),
`[0.15, 0.15, 1e-12, 1e-12]` is taken,
and only a size of 0 or below is refused. It answers the bounds a layer has already with
the same revision.

- `most(origin) f64`: the greatest size of a box that starts at `origin`, so that
  `origin + most <= 1` as a double adds them (`FloatMove.last`, the two the other way
  round).
- `least_width` (160) and `least_height` (120), in dp: the least floating pane. Its grip
  (48 dp at the end corner) lies below the strip of its handle (48 dp from the top) and
  beside the handle's target (48 dp wide, in the middle), so the two share no touch, and
  a terminal has some columns and rows. `least(extent, density, down) f64`: that size as
  a fraction of an axis `extent` px long, where a dp is `density` px; the whole axis when
  that is shorter. With the keyboard up the pane area is short, and the same dp is a
  larger share of it.
- `fit(origin, size, least)`: `size` kept from the least to `most(origin)`. Where the
  least does not fit after `origin`, the box has all the room and no other size.
- `Stop` (`middle` 0, `end` 1) and `at(stop, origin, least) ?f64`: the size that puts the
  box's moving edge on the window's middle line (`0.5 - origin`) or on its end edge
  (`most(origin)`). Null for the middle line when the box starts past it or would be
  smaller than the least.
- `stopAt(origin, size, least) ?Stop`: the stop within `near` (1e-4) of the edge, null
  off both. The least is a limit, not a stop.
- `snap(origin, size, least, reach)`: `size` fitted, and on the nearest stop when that is
  no farther than `reach`. The reach is at most an eighth of the way from the least to
  the most.
- `drag(origin, size, travel, extent, reach, went, least, mirrored)`: the size a finger's
  drag of the grip gives a box that was `size` long. `travel`, `extent` and `reach` are
  px along the axis; `mirrored` is the x axis of a right-to-left layout, where the grip
  is at the left and the finger's way to the right makes the box smaller. `went`: the
  finger has gone along the axis in this drag, by the rule a move has (`FloatMove.gone`,
  #592): it is past the touch slop there, either way, or was before. An axis the finger
  has not gone along gives `size` itself, to the bit: a drag across is no change of the
  height, whatever the least and the stops are. A finger that goes across wavers, and a
  box that began within reach of a stop and off it stays off it. From the moment the axis
  is gone the size is the whole travel from the one it was and the edge snaps as on any
  drag, toward a stop and away from it: it jumps by the slop there, once, as a moved box
  does, and does not go back when the finger comes back within the slop. A box that was
  smaller than the least (another client's, or the area got short: with the keyboard up
  on a phone held sideways the least may be all the room) is not brought up to it at a
  touch. It follows the finger from the size it was and gets no smaller, and from the
  least on it is fitted and snapped like any other.
- `step(origin, size, least, larger)`: the next of the box's sizes that is larger or
  smaller: the least, the one that ends at the middle line, the most. `size` itself, to
  the bit, when none is farther that way, so the app sees that nothing changed.
- `sized(bounds, w, h) ?[4]f64`: what `Core.resizeLayer` sends, null when a side is left
  no size.

JNI (`FloatResizeNative`, `io.github.yhzion.velo`, in `jni.zig`): `least(extent: Float,
density: Float, down: Boolean): Float`, `drag(origin: Float, size: Float, travel: Float,
extent: Float, reach: Float, went: Boolean, least: Float, mirrored: Boolean): Float`, `stop(origin: Float,
size: Float, least: Float): Int` (the stop's code, or -1 off both) and `step(origin: Float,
size: Float, least: Float, larger: Boolean): Float`. The app reaches them through
`ui.FloatResizeRules` (`ui.NativeFloatResizeRules` in `ui/FloatResize.kt`). The grip
(`ui/PaneGrip.kt`) is an arc round the end corner of the selected floating pane (bottom
right; bottom left in a right-to-left layout), inside the pane's edge, with a touch target
of 48 dp around it; a layer with a split has one, at its box's end corner. A tiled pane, a
zoomed pane, a preview and a floating pane that does not take the keys have none. A drag of
it past the touch slop asks `drag` on each axis with the layer's place as the origin, and
with what the move's `gone` said of the axis in this drag;
`Modifier.floatBox` draws the layer's panes at the size that gives while the finger is down,
each pane with its share of the layer's box, and feels each stop the edge comes onto
(`Feel.Step`, the move's). On release the app sends `resizeLayer`, with the size the box
had where the finger lifted (#596, as a move's place). The size stays drawn
until the state has had another size for the layer, or for 1500 ms when the server refused
it, as a place does (`FloatSizes`, beside `FloatMoves`): the tab's panes time the wait, so
it ends though the grip went (the connection dropped, the overview opened). The grip's
target is kept from the system's gestures (`systemGestureExclusion`): a pane that ends at
the tab's end edge has it in the reach of the back gesture where the rail is at the other
side, and the system takes a drag from there while its bars show (the keyboard up). The
terminal is fitted to the pane
when its surface has kept its size for a moment, as after any change of a pane's size. A
screen reader's actions on the grip (Make Pane Wider, Narrower, Taller, Shorter) send `step`
on their axis, and the grip says the pane's size as its share of the pane area ("70% wide,
70% tall").

### Home-screen shortcuts (`rex/Shortcut.zig`)

A shortcut's address and what opening it does (#545, #671); pure, tests in the file
(`zig build test -Dtest-filter=address`, `-Dtest-filter="new tab"`). The address names ids
alone, so a renamed remote or session keeps its shortcuts: `velo-shortcut://open/<remote>/<session>[/<tab>]`
shows a session or a tab, and `velo-shortcut://new/<remote>[/<session>]` opens a new tab.
`open` answers one step for the remote's state. A new tab's goes to the shortcut's session,
else the one the remote shows, else, on a remote that lists no session, a new session
(`newSession`), as the workspace's New Tab does; a remote that lists sessions but shows none
(a parked one) is waited for until one shows. It selects that session until its tabs are
known, then answers `newTab` with what it asks for (`asked`: the session and its tabs then);
the app keeps that for the attempt and sends one `{"op":"newWindow","session":S}`. The
opening ends when S shows a tab that was not among them. Try Again and a choice of a closed
session's others are new attempts, which ask again. JNI (`ShortcutNative`): `address`,
`newTabAddress(remote, session?)`, `parse`, `open`,
`lateMs`; the app reaches them through `ShortcutRules` (`HomeShortcuts.kt`).

## `input/RailSide.zig` (Input)

The rail side rules (#297): where the workspace rail is and what moves it. Pure decisions,
no I/O and no state; the app keeps the settings (`railPosition`, `railSwitchAction`,
`railOnLeft`) and asks what they mean. Its tests are in the file (`zig build test
-Dtest-filter=RailSide`).

- `Position` (`left` 0, `right` 1, `dynamic` 2) and `Action` (`double_tap_rail` 0,
  `long_press_sidebar` 1, `shake` 2); the codes cross JNI, and `fromCode` reads an unknown
  one as the default (`right`, `double_tap_rail`).
- `effectiveOnLeft(position, saved_on_left)`: left is the left, right the right, dynamic
  the side saved last.
- `flip(position, on_left)`: dynamic changes only the side; left and right become the
  other fixed position and keep the side dynamic saved. The command palette and the
  switch actions both use it. `Flipped.pack` puts the result in one integer for JNI (the
  position's code in `position_mask`, 0xFF, and `left_bit`, 0x100, for the left), and
  `Flipped.unpack` reads it back.
- `activeAction(position, action, shake_available)`: null unless dynamic; a shake without
  a motion sensor is `double_tap_rail`. `activeActionCode` is the same for JNI, with
  `no_action` (-1) for null. `shownAction(action, shake_available)`: what the Switch action
  button shows, the same substitution; the saved value is not changed.
- `unselectable(action, shake_available)`: why the Switch action menu cannot pick an action
  (`Unselectable`: `none` 0, `no_motion_sensor` 1); only a shake without a sensor cannot be
  picked. `selectable` is `unselectable == .none`, and an action is selectable exactly when
  `shownAction` shows it as itself.
- `savesPick(saved, picked, shake_available)`: whether a pick in the Switch action menu is
  saved: only a selectable action other than the one the button shows for the saved one. So a
  saved shake shown as the double tap on a device without a sensor stays saved.
- `enter(from, to, saved_on_left)`: the side to save as the Rail position changes. Entering
  `dynamic` from a fixed position saves the side the rail is on then; every other change keeps
  the saved side.
- `Sensor` (`unknown`, `none`, `present`): what the app knows of the shake's sensor.
  `Sensor.fromCode` reads the code `shakeSensor` gave (0 none, any positive code a sensor) or
  `Sensor.unknown_code` (-1, any negative code) before the app has it, and `feels` is the
  `shake_available` the rules take: true unless the device is known to have none. A sensor not
  known yet counts as one, so the answer changes nothing on a device that has one.

JNI (`RailNative`, `io.github.yhzion.velo`, in `jni_rail.zig`): `effectiveOnLeft(position: Int,
savedOnLeft: Boolean): Boolean`, `flip(position: Int, onLeft: Boolean): Int` (the position's
code in bits 0-7, bit 8 set for the left), `activeAction(position: Int, action: Int,
shakeSensor: Int): Int` (-1 for none), `shownAction(action: Int, shakeSensor: Int): Int`,
`unselectable(action: Int, shakeSensor: Int): Int` (the `Unselectable` code), `savesPick(saved:
Int, picked: Int, shakeSensor: Int): Boolean`, `enter(from: Int, to: Int, savedOnLeft: Boolean):
Boolean`. A `shakeSensor` is the sensor's code or -1 (`RailNative.SENSOR_UNKNOWN`), read with
`Sensor.fromCode(...).feels()`. The app reaches them through `ui.RailRules` (`ui.NativeRailRules`,
which unpacks with `ui.unpackRailFlip` and `ui.railActionOfCode`); a JVM test passes its own, and
`AppController` takes one (`railRules`).

## `input/DoubleTap.zig` (Input)

The double tap on the rail's free strip (#300), the Dynamic rail's `double_tap_rail` action.
Pure judgment: no I/O, no clock and no global state. The caller feeds every pointer's change
with its own monotonic ms timestamps, and all state is in one `Detector` (default `.{}` is idle,
following no pointer). It only watches: the app tells it every touch on the strip and takes none
of them, so the strip's scroll, its fling and the window wheel run as before. Its tests are in the
file (`zig build test -Dtest-filter=DoubleTap`, and `-Dtest-filter=feed` for the pointers).

- `Config`, the thresholds (defaults are Android's `ViewConfiguration` at 1 px/dp; the app
  passes the device's scaled values): `double_tap_timeout_ms` 300, `double_tap_min_time_ms`
  40 (`DOUBLE_TAP_MIN_TIME`), `double_tap_slop_px` 100, `touch_slop_px` 8,
  `long_press_timeout_ms` 400.
- `Change`, one pointer's change as the platform reports it: its `ChangeKind` (`down`, `move`
  for any change of a pointer that stays down, `up`), the pointer's id, a `Point` (x, y px and
  `t_ms`), how many pointers of the event are down after it (`pressed`), and whether a handler
  before the strip took it (`consumed`).
- `Detector.feed(cfg, change)` reads a change as an `Event` and steps by it. A pointer that lands
  alone (`pressed` 1) while none is followed is followed. A pointer that lands while another is
  down is `extra_pointer`, and the followed one stays. The followed pointer's `move` and `up` are
  its own, and its lift taken before the strip (`consumed`, a cancelled gesture) is `cancel`. Any
  other pointer's moves and lift are no event.
- `Event`, five kinds: `down`, `move` and `up` of the followed finger, `cancel`, and
  `extra_pointer` (another finger joined).
- `Detector.step(cfg, event)` gives `Result.double_tap` only on the lift of a clean second
  tap, and then is idle again; otherwise `none`. A third tap starts a new first tap.
- A tap is clean when it lifts sooner than `long_press_timeout_ms` after its press (`<`)
  and stays within `touch_slop_px` of its press, by straight-line distance, at every move
  and at the lift (`<=`). A finger that went past the slop and came back is still rejected.
- The second press lands from `double_tap_min_time_ms` to `double_tap_timeout_ms` after the
  first lift (both `<=`), and within `double_tap_slop_px` of the first press (`<=`).
- Rejections: a drag, a long press, `extra_pointer` and `cancel` at any point make the
  detector idle. A second press too late, too far or too soon instead becomes a new first
  tap; a press sooner than the minimum time is one contact the screen bounced, so the bounce
  counts as one tap. Timestamps that run backwards, and a negative or NaN threshold, reject.
  Durations are computed in i128, so no timestamp overflows.
- Codes that cross JNI: `ChangeKind` (`down` 0, `move` 1, `up` 2), read by `changeFromCode`,
  which gives null for an unknown code (the caller skips it); and `resultCode` (`none` 0,
  `double_tap` 1).

JNI (`RailNative`, `io.github.yhzion.velo`, in `jni_rail.zig`): the detector lives in the core and
the app holds only its handle. `tapNew(): Long` makes one with `std.heap.c_allocator` (0: it could
not be made). `tapStep(handle: Long, kind: Int, pointer: Long, x: Float, y: Float, tMs: Long,
pressed: Int, consumed: Boolean, doubleTapTimeoutMs: Long, doubleTapMinTimeMs: Long,
doubleTapSlopPx: Float, touchSlopPx: Float, longPressTimeoutMs: Long): Int` feeds it one change
and gives the result's code; handle 0 and an unknown kind give 0. `tapFree(handle: Long)` frees it, and handle 0 is nothing to
free. Every `tapNew` handle is freed once with `tapFree`. The app reaches them through
`ui.RailTapJudge` (`ui.NativeRailTapJudge`, which sets its handle to 0 on `close`); a JVM
test passes its own, and `AppController` takes a maker (`railTaps`).

## `input/RailShake.zig` (Input)

Pure horizontal wrist-shake detector and accelerometer helpers for the Dynamic rail (#301), with no I/O, no clock and no global state. The caller rotates raw sensor axes into screen axes (`toScreen`), strips static gravity on devices without `TYPE_LINEAR_ACCELERATION` (`GravityFilter.apply`), and feeds linear acceleration samples to `Detector.offer`.

- `Detector.offer(ax, ay, az, t_ns) → bool`: consumes one screen-aligned linear acceleration sample in m/s² at `t_ns` ns and returns true on the sample that completes a horizontal back-and-forth shake: three alternating peaks of dominant `|ax|` (+, -, + or -, +, -), each within `reversal_window_ns` of the last sample of the peak before. A move to one side and stop has only two (it sets off and stops), so it is no shake. After a trigger the detector is quiet for `cooldown_ns`, and until `|ax|` has stayed below `threshold` for `settle_ns`: a shake kept up triggers once. A NaN or infinite sample, or one stamped before the latest, is dropped and changes nothing. `Detector.reset()` clears the shake under way, the quiet and the latest time.
- `Config` defaults: `threshold = 10.0` m/s² (~1 g; the motion figures behind it are assumed, not measured), `dominance_ratio = 1.5` (`|ax|` at least 1.5× each of `|ay|` and `|az|`, keeping motion within ~34° of screen X), `reversal_window_ns = 400 ms`, `cooldown_ns = 750 ms`, `settle_ns = 400 ms` (the reversal window: a still gap that long would end a shake too).
- `GravityFilter.apply(ax, ay, az, t_ns) → [3]f32`: first-order high-pass filter seeded from the first sample so a resting device reads zero immediately in any orientation, then tracking gravity with `exp(-dt / tau_ns)` so behavior stays consistent across variable sampling intervals. Default `tau_ns = 300 ms` (~0.53 Hz cutoff, `alpha ≈ 0.94` at 50 Hz; a shake's first half-cycle from rest keeps 79–86% of its peak at 2.5–4 Hz). NaN and infinite samples read zero and leave the estimate alone. `GravityFilter.reset()` clears the estimate.
- `toScreen(rotation: u2, x, y) → [2]f32`: maps device-frame `(x, y)` to screen-aligned `{ screen_x, screen_y }` for Android `Display.getRotation()` values 0 (0°), 1 (90°), 2 (180°) and 3 (270°).

## `input/KeyLayout.zig` (Input)

The key bar's two layouts and every edit to them (#379). Pure, std only, with no state: each
function takes the saved strings and gives the string to save, or `null` when nothing changes
(also when an edit writes the grid it read: a lone key moved to the extra column of its row), so a
gesture that does nothing never saves a derived grid. Names in results are slices of the input
strings. Its tests are in the file (`zig build test -Dtest-filter=KeyLayout`).

- Saved strings: the one row (`keyBar`) is names joined by `,` (blank fields, repeats and names with `;`
  dropped on reading); the grid (`keyBarGrid`) is row 1 and row 2 joined by `;`, cells by
  `,`, an empty cell as an empty field. A name is any non-blank text without `,` or `;`; unknown
  names are kept. A grid with no column is `;`.
- `Group` (`enum(u8)`: `escape` 0, `base` 1, `modifier` 2, `navigation` 3) and
  `group(name) Group`: Esc; Ctrl, Alt, Shift; the arrows, Home, End, PgUp, PgDn; every other key
  is `base`.
- `usesGrid(upright, one_row_fits) bool`: `upright and !one_row_fits`.
- One row: `readRow`, `writeRow`, and the edits `rowMove(saved, from, to)` (remove, then insert
  at `to` of the row after; past the end is the end), `rowInsert(saved, key, at)` (a key on the
  bar moves), `rowToggle(saved, key)` (remove, else `/` first, before a trailing Backspace, else
  last), `rowRemove(saved, key)`, `rowStep(saved, index, later)` (one place; null at the end it
  faces). The bar keeps one key at least (#383): `rowToggle` and `rowRemove` give null for its
  only key, and so do `Grid.toggle` and `Grid.remove` (false) in the grid, for the grid's only key.
- `keepArmed(armed, shown)`: the armed modifiers (`,`-joined) that stay armed when the bar shows
  the keys of `shown`; a latch on a key the layout in use no longer shows lets go, so that nothing
  unlit reaches the next key (#380). Null when every armed key is still shown.
- `Grid` (two `ArrayList(?[]const u8)` rows of equal length; `columns`, `has`, `at`, `count`, `find`,
  `trim`, and the edits `move`, `place`, `toggle`, `remove`, `step`), `Cell` (`row` 0 or 1,
  `column`; `column == columns` is the extra column), `Direction` (`enum(u8)`: `up` 0, `down` 1,
  `left` 2, `right` 3).
- `derive(keys) Grid`: row 1 takes `ceil(n/2)`, row 2 the rest and one empty cell when `n` is odd.
  `parseGrid(saved) ?Grid` (null when not two rows of equal length, a blank name, or a key in two
  cells; columns empty in both rows trimmed), `readGrid(saved: ?[]const u8, one_row) Grid` (the
  saved grid, else derived), `writeGrid(*Grid)` (trims first).
- Grid edits on the grid in use (`readGrid`): `gridMove(saved, one_row, from, to)` (to an empty
  cell: the old one empties; onto a key: swap; to the extra column: a new column),
  `gridPlace(saved, one_row, key, to)` (a key there leaves the bar; the key's old cell empties),
  `gridToggle(saved, one_row, key)` (remove, else the first empty cell in reading order, else row
  1 of a new column), `gridRemove(saved, one_row, key)`, `gridStep(saved, one_row, from, dir)`
  (swap with a key there; null off the edge). Every write trims columns empty in both rows.
- `Geometry` (`cell_width`, `cell_height`, `gap`, `padding`, `columns`, `rows`, `scroll`, `width`,
  `extra`), `Drop` (`off`, `cell: Cell`, `extra: usize` row) and `dropTarget(geo, x, y) Drop`:
  off outside the visible width or the height; else the nearest cell along each axis (a gap
  belongs to the nearer cell, its middle to the later one; the padding to the cell beside it),
  or the extra column past the last when `extra`. `packDrop(Drop) i32`: `-1` off, else the column
  in bits 0-15, the row in bits 16-23, bit 24 for the extra column.

JNI (`KeyLayoutNative`, `io.github.yhzion.velo`, in `jni.zig`): strings cross as saved; a grid
argument is null while none is saved; an edit returns the `String?` to save (null for no change
or no memory); a negative row, column or index is no cell.
`usesGrid(upright, oneRowFits): Boolean`, `group(key): Int`, `dropTarget(x, y, cellWidth,
cellHeight, gap, padding, columns, rows, scroll, width, extra): Int` (`packDrop`),
`rowMove(oneRow, from, to)`, `rowInsert(oneRow, key, at)`, `rowToggle(oneRow, key)`,
`rowRemove(oneRow, key)`, `rowStep(oneRow, index, later)`, `keepArmed(armed, shown): String?`,
`grid(grid, oneRow): Array<String>?`
(row 1 then row 2, `""` for an empty cell), `gridMove(grid, oneRow, fromRow, fromColumn, toRow,
toColumn)`, `gridPlace(grid, oneRow, key, row, column)`, `gridToggle(grid, oneRow, key)`,
`gridRemove(grid, oneRow, key)`, `gridStep(grid, oneRow, row, column, direction)`.
The app reaches them through `ui.KeyLayoutRules` (`ui.NativeKeyLayoutRules` in
`ui/KeyLayoutRules.kt`, via `LocalKeyLayoutRules`, with `KeyCapGroup`, `GridCell`, `GridMove`,
`KeyGrid`, `BarGeometry`, `BarDrop`); a JVM test passes its own (`FakeKeyLayoutRules`). `Settings`
keeps `keyBarGrid` (null while none is saved) and `twoRowWidth` (dp, null until known).

## `input/KeyStroke.zig` (Input)

What happened to a key of the key bar (#384): the one source of every key's moments, which the
feel (`KeyFeel.zig`) plays and the key sound (#385) and the alignment of the senses (#386) take.
Pure, std only, with no state of its own: the caller keeps one `State` for each key and passes it
back. Its tests are in the file (`zig build test -Dtest-filter=KeyStroke`).

- `State` (`enum(u8)`): `idle` 0, `held` 1 (a finger holds the key and the bar has not sent it),
  `held_sent` 2 (a hold sent it, so no send follows the finger's leaving), `released` 3 (the
  finger just left and the bar sends the key next; that send is not told again).
- `Event` (`enum(u8)`): `down` 0, `up` 1, `cancel` 2 (the touch became a scroll, left the key or
  was taken away), `sent` 3, `sent_repeat` 4.
- `Moment` (`enum(u8)`): `down` 0, `up` 1, `cancel` 2, `repeat` 3, `click` 4 (a key sent with no
  finger, as a screen reader or a keyboard does).
- `step(state, event, repeats) Step` (`{ state, moment: ?Moment }`): a finger's key is told as it
  lands and as it leaves and not again when the bar sends it; each key a hold sends is a repeat
  (a hold sends it at the long-press timeout, then at each repeat); a key that does not repeat and
  is sent while held is a click; a touch taken away tells only `cancel`.

JNI (`KeyStrokeNative`, `io.github.yhzion.velo`, in `jni.zig`): `step(state: Int, event: Int,
repeats: Boolean): Int`, the state in bits 0-7 and the moment plus one in bits 8-15 (0 for none).
The app keeps each key's state in `ui.KeyStrokes` (`KeyStrokeRules`, `NativeKeyStrokeRules`,
`LocalKeyStrokeRules`; `KeyMoment`, `StrokeEvent`) and hands each moment to its outputs, which
take a `KeyStroke(key, group, moment, latched)`; a JVM test passes `FakeKeyStrokeRules`.

## `input/ArrowStick.zig` (Input)

The key bar's Arrows key (#669): one key for the four arrows, held like a joystick. Where the
finger lands is the stick's centre, and within the dead zone around it (the caller passes
Android's touch slop) nothing is sent. Slid out of it, the finger points to the arrow of the larger
axis of its offset, sideways on a diagonal itself. Held there, the key sends that arrow the
hold's delay after the finger left the dead zone, then once each interval, as a held arrow key does;
Up and Down and Left and Right have their own intervals (#792). Slid to another arrow, it sends
that one from the next place on the beat; back in the dead zone it stops, and the next slide out is
a new hold. A finger that lifts outside the dead zone sends the arrow it lifts toward, once, unless
that arrow is the last one the hold sent since the finger left the dead zone: before the hold sent
anything that is a flick, and right after a turn to an arrow the beat had no place for yet it is
that turn's one send; a lift on the arrow the hold sent sends nothing more. A send at least
`min(interval, repeat_interval_ms)` ms late (60 ms for every interval the settings offer) starts the
beat anew, so the places missed are skipped and a slow interval never bunches two sends together.
Pure, std only, with no state of its
own. Its tests are in the file (`zig build test -Dtest-filter=ArrowStick`).

- `Arrow` (`enum(u3)`): `up` 1, `down` 2, `left` 3, `right` 4, with 0 for none. `Event`
  (`enum(u3)`): `down` 0, `move` 1, `up` 2, `cancel` 3, `due` 4 (the time a step named came).
- `Timing`: `delay_ms` from the finger's leaving the dead zone to the first send, then
  `vertical_ms` between sends toward Up or Down and `horizontal_ms` between sends toward Left or
  Right (`interval(arrow)` gives the one of the arrow's axis). The settings' Joystick part gives
  them (#792); until the person chooses, the delay is Android's long-press timeout and both
  intervals are the 60 ms of every held key.
- `step(state, event, dx, dy, slop, now_ms, timing) Step`: the next state, the arrow to `send` and
  whether it is sent as a tap (`flick`), the arrow whose run of sends ends (`stop`), and `wake()`,
  when to tell `due` if nothing else comes first. A send within `min(interval, repeat_interval_ms)`
  of its place keeps the beat; a later one starts it anew, so the places missed are not sent all at
  once and a slow interval does not widen that grace.
- `toward(dx, dy, slop) ?Arrow`: the arrow an offset from the landing point points to.

JNI (on `object VeloCore`, in `jni.zig`; it needs no core): `arrowStick(state: Long, event: Int,
dx: Float, dy: Float, slop: Float, nowMillis: Long, delayMillis: Long, verticalMillis: Long,
horizontalMillis: Long): Long`. A step crosses as
`pack` gives it: the arrow pointed to in bits 0-2, a finger on the key in bit 3, the hold's run in
bit 4, the last arrow it sent in bits 5-7, the arrow to send in bits 8-10, sent as a tap in bit 11,
the arrow whose sends end in bits 12-14, whether there is a wake in bit 15, and the hold's next
send in ms from bit 16 (signed, 48 bits). `ui.KeyBar` gives the Arrows cap its own pointer input
(`ArrowStickRules`, `NativeArrowStickRules`, `LocalArrowStickRules`, `ArrowStep`, `ArrowStickEvent`):
it takes the finger in the first pass, so the cap sees no tap and the bar no scroll, times each event on
`LocalUptimeMillis`, waits for the wake, and sends the arrows through `onKey`, a hold's as repeats
and a lift's as a tap. The hold's timing is `LocalJoystickTiming`'s (`ui.JoystickRepeat`): the
settings' `joystickTiming`, or the phone's long-press timeout and 60 ms in a preview (#792). A screen reader hears the cap by its name with Up, Down, Left and Right as
its actions, and no click. A JVM test passes `FakeArrowStickRules` with the answers it chooses.

## `input/ModifierLock.zig` (Input)

The key bar's modifiers, Ctrl, Alt and Shift (#654): a tap arms one for the next key, and a second
tap on the same one within Android's double-tap timeout locks it for every key until it is tapped
again. A tap on a locked modifier lets it go fully, and a quick tap after that arms it for one key,
as a phone keyboard's Shift lock does. Pure, std only, with no state of its own: the caller keeps one `State` for its bar and
passes it back with each change, the times in ms at which each tap's finger came down and left,
and the timeout. Its tests are in the file
(`zig build test -Dtest-filter=ModifierLock`).

- `Key` (`enum(u2)`): `ctrl` 0, `alt` 1, `shift` 2. `Hold` (`enum(u2)`): `idle` 0, `armed` 1
  (it goes with the next key), `locked` 2 (it goes with every key).
- `tap(state, key, down_ms, up_ms, timeout_ms) State`: a locked modifier lets go; a tap that comes
  down within the timeout of the last tap's leaving, on the same modifier, locks it (as Android
  judges a double tap); any other tap arms an idle modifier or lets an armed one go, and may be the
  first of a double tap. A tap that locks or unlocks begins none.
- `used(state) State`: a key used the modifiers: the armed ones let go, the locked ones stay, and
  the next tap is a first tap (Ctrl, C and Ctrl again soon after arms Ctrl and locks nothing).
- `intervened(state) State`: a macro sent its own keys. End the double tap but keep every hold.
- `only(state, keep) State`: a layout that no longer shows a modifier lets it go, armed or locked.

JNI (on `object VeloCore`, in `jni.zig`; they need no core): `modifierTap(state: Long, key: Int,
downMillis: Long, upMillis: Long, doubleTapMillis: Long): Long`, `modifierUsed(state: Long): Long`, `modifierIntervened(state: Long): Long` and
`modifierOnly(state: Long, keys: Int): Long`. A state crosses as `pack` gives it: each modifier's
hold in two bits from bit 2 × its code, the last tap's modifier code plus one in bits 6-7 (0 for
none) and the time its finger left from bit 8; a set of modifiers as the bits of their codes. The
app keeps a bar's state in `ui.BarModifiers` (`ModifierLockRules`, `NativeModifierLockRules`,
`LocalModifierLockRules`, `ModifierState`), which times a tap as its finger lands and leaves and
hands the next key's meta state to `TerminalInputView.stickyMeta`; every key the bar or a keyboard
sends ends a possible double tap (`used` for ordinary keys, `intervened` for macros). A JVM test passes
`FakeModifierLockRules`.

## `input/KeyFeel.zig` (Input)

Which feel each touch of the key bar and each moment of its editor gets (#384, #401). A key is
felt twice, like a real key: as the finger lands and as it lifts. Pure, std only, with no state:
the caller names the preset, the group, the moment and what the device can play, and plays the
answer as it is told. Its tests are in the file (`zig build test -Dtest-filter=KeyFeel`).

- `Preset` (`enum(u8)`): `hand` 0 (default), `water` 1, `felt` 2, `red` 3, `blue` 4, `domes` 5.
  Their names are the values of the stored `keySound` setting, so that one choice sets sound and
  touch together. An unknown code is `hand`.
- `Moment` (`enum(u8)`): the five of `KeyStroke.Moment` with the same codes (a compile-time check),
  then the editor's `lift` 5, `cross` 6, `drop` 7, `remove` 8.
- `feel(preset, group, moment, latched, sdk, supported) Answer`: nothing (`none`), a feedback
  constant (`constant`) or a composition of at most two steps (`compose`). Each row of the table
  has two columns. The rich one plays on Android 12 (API 31) and up when the device can play
  every primitive of the row: `PRIMITIVE_CLICK`, `THUD`, `TICK` and `LOW_TICK` in `Step`s, or for
  the editor a newer constant (a row whose rich column is a constant, such as cross, drop and
  remove, plays it on a device that plays `click` at all). The plain one is a `HapticFeedbackConstants` constant played
  through the view, for a device without primitives or an older Android; it has no strength and no
  character, so it is the same for every preset. A constant newer than the API in use stands down
  to an older one (`Constant.standIn`).
- Rows. Down: a step or two by the key's group (`escape`, `base`, `modifier`, `navigation`); the
  plain column `KEYBOARD_PRESS`. Up: one step; plain `KEYBOARD_RELEASE`. A modifier's up is the
  catch (`latch`: two steps, the second `latch_delay_ms` = 35 ms after the first; plain
  `TOGGLE_ON`) when it was not latched, else the release of the latch (`unlatch`; plain
  `TOGGLE_OFF`). Repeat: one step; plain `CLOCK_TICK`. Click (no finger): a modifier's catch or
  unlatch as above, any other key as a down. Cancel: nothing. Editor: lift is `THUD` 0.6 (plain
  `LONG_PRESS`); cross is `SEGMENT_TICK` (plain `CLOCK_TICK`); drop is `CONFIRM`; remove is `REJECT`
  (plain `LONG_PRESS`).
- Presets. Every preset's steps are in `specs`, the one place to tune them, as
  `[primitive, scale, start]`: the start is ms after the moment on the sound's own clock, so that a
  second beat lands with the sound's, and null means right behind the step before it. The numbers
  are the reference's (`presets.js`); a test holds `specs` to a copy written out again. Hand: a
  click of 1.0 (Esc), 0.7 (other keys, modifiers), 0.55 (navigation); a tick of 0.3 up; the catch
  is a click of 0.8 then a tick of 0.5; the unlatch a tick of 0.6; the repeat a low tick of 0.4.
  Water is a step gentler everywhere, felt only low ticks, red lighter clicks and ticks. Blue
  and domes press with two steps (blue: a tick, then the click behind it; domes: a click, then a
  low tick behind it).
- `Strength` (`enum(u8)`, 14 names: `press`, `press_escape`, `press_navigation`, `press_modifier`,
  `release`, `catch_click`, `catch_tick`, `unlatch`, `repeat`, `lift`, `follow`, `follow_escape`,
  `follow_navigation`, `follow_modifier`): each step of a row is named, so that a debug build can
  try other strengths by their names, and the catch's delay by `latch_delay` in ms
  (`-e feel press=0.8,latch_delay=40` on `KeyBarPreviewActivity`), whatever the preset.
- `delayOf(steps, i, lengths)`: Android's pause before step `i`, for a device whose primitives last
  `lengths` (`Primitive.lengthIn`, a byte each in ms, 0 when the device did not say): the step's
  start minus when the one before ends, never less than nothing, and the whole start when the
  device did not say. It is always a pause. Android 16's delay from the start of the step before
  (`DELAY_TYPE_RELATIVE_START_OFFSET`) is not used: Android drops a step that would start before the
  one before it ends (measured on the emulator, API 37, whose primitives all last 100 ms: the
  catch's tick 35 ms after the click's start never played). On such a device the second step comes
  late, right behind the first.
- `pack(answer, lengths, out) usize`: the answer as it crosses JNI, `[0]` for nothing, `[1,
  constant]` for a constant, and `[2, …]` for a composition with four numbers for each step: its
  primitive, its scale in thousandths, the pause before it in ms and its `Strength` code.

JNI (`KeyFeelNative`, `io.github.yhzion.velo`, in `jni.zig`): `feel(preset: Int, group: Int,
moment: Int, latched: Boolean, sdk: Int, supported: Int, lengths: Int): IntArray?` (an unknown
group is `base`; an unknown moment or a negative API is nothing). `supported` has bit `code` for
each primitive the device plays; `lengths` has the device's length of each primitive in a byte,
click, thud, tick, low tick from the lowest. The app reaches it through `ui.KeyFeelRules`
(`ui.NativeKeyFeelRules` in `ui/KeyFeel.kt`, which keeps its answers; a JVM test passes
`FakeKeyFeelRules` with the answers it chooses). `KeyFeelPlayer` plays an answer through a
`HapticOutput` (`DeviceHapticOutput`: a constant by `View.performHapticFeedback`, a composition by
`Vibrator.vibrate` with `USAGE_TOUCH` on API 33 and up, else a sonification `AudioAttributes`) when
**Haptic feedback** and Android's touch-vibration setting both allow it; it asks which primitives the
device plays, and how long, once off the main thread (until the answer comes a press plays its
constant). The workspace gives `KeyBar`'s `onTouch` and `onKey` to `KeyStrokes` (`rememberKeyStrokes`), which tells each moment to the feel player; the settings editor plays from
`rememberKeyEditorFeel()` (Lift, Step, Confirm and Remove as `lift`, `cross`, `drop` and
`remove`).

## Audio: the key sounds (Audio, `input/KeySound.zig`)

The key bar's sounds (#385, #400): what each key is heard as, and the output that plays it. The
sound is one of the six key feel presets (`Family`: `hand`, `water`, `felt`, `red`, `blue`,
`domes`, the stored `keySound` values, with the same names and codes as `KeyFeel.Preset`; a test
holds the two together), so that a preset's sound and its touch are one key's. Everything is
synthesized at run time (modal synthesis, no recordings). The reference is the design canvas's
`Sound` board: the pebbles' code is its `pebble.js`, all six families are in `presets.js`, and
every number of a recipe is checked against it by a test. Its tests are in each file
(`zig build test -Dtest-filter=KeySynth`, `KeyMixer`, `KeyPlayer`, `KeyStream`, `KeyGate`,
`KeySound`), and `pr-check-native.yml` runs `zig test -fsanitize-thread -lc
src/audio/KeyPlayer.zig`, the thread sanitizer over the queue and the callback.

| File | Does |
|---|---|
| `audio/KeySynth.zig` | Renders the eleven voices of one family into f32 buffers (`Bank`), two renderings of each. Pure, no clock |
| `audio/KeyMixer.zig` | Overlapping voices (`Mixer`), the volume (`Volume`, `masterGain`), the repeat level curve |
| `audio/KeyQueue.zig` | A lock-free queue from one thread to one other (`Spsc`) |
| `audio/KeyPlayer.zig` | What the audio callback runs (`Player.fill`): takes the queued presses, mixes, writes the device's channel layout |
| `audio/KeyStream.zig` | The AAudio stream and its thread; the exported functions behind `KeySoundNative` |
| `audio/KeyGate.zig` | When a sound may be heard, and whether the output is fast enough |
| `input/KeySound.zig` | Which voice each moment of a key's stroke makes, and the repeat ticks' run |

### `audio/KeySynth.zig`

- `Family` (`enum(u8)`, codes 0 to 5 as above; `fromCode`, `fromName`, `ofSetting` falls back to
  `hand`; `trimDb`) and `Voice` (`enum(u8)`: `base` 0, `nav` 1, `esc` 2, `mod_down` 3,
  `mod_latch` 4, `mod_unlatch` 5, `space` 6, `enter` 7, `release` 8, `tick_a` 9, `tick_b` 10).
  Names and codes cross JNI and the settings and never change once shipped. All families share
  the length and level of a voice (`durationMs`, `nominalLevelDb`).
- A voice is made of struck things. A `Stone` is two layers: a short burst of band-limited noise
  (the surfaces meeting) and a few damped sine modes (the thing ringing), both swelling from
  nothing (`rise_ms`, `1 − e^(−t/rise)`) so that nothing clicks except where a recipe means a
  click. After the layers: tanh saturation (`drive`), a 300 Hz second-order high-pass, the
  family's low-pass (`lowpass_hz`), a 10 ms squared fade, and normalisation to −3 dBFS
  (`peak_dbfs`).
- `recipe(family, voice)` is the one place that says how a voice is built, and the one place
  to add a family: also `Family`, `trimDb`, the reference tables (`expected_families`,
  `*_voices`, `reference_renderings`) and the volume test's gain rows in `KeyMixer.zig`. The
  three pebbles are `pebble(stones.x, voice)`: one base stone, a key's stone being the base
  scaled by a size (`Sizes`: frequencies and noise bands divide by it; decays, rises and settle
  times multiply by it, so a bigger key is lower, slower and rounder). The three switches are
  `keySwitch(switches.x, voice)`: what bottoms out is struck like a stone; a clicky switch has its
  click first, and a wide key has its stabiliser's wire ticking after it.

| Family | Name | Character | Base f0 | Output low-pass | `trim_db` |
|---|---|---|---|---|---|
| `hand` (default) | Pebbles in hand | dry, round "tok" | 660 Hz | 4.5 kHz | 5.2 |
| `water` | Pebbles by water | clear note whose pitch eases down | 610 Hz | 3.2 kHz | 3.6 |
| `felt` | Pebbles on felt | muffled, low "tuk" | 560 Hz | 2 kHz | 6.5 |
| `red` | Red switches | linear: one hard, clean landing | 1150 Hz | 6 kHz | 7.6 |
| `blue` | Blue switches | clicky: click at 0 ms, landing 6 ms later | 1300 Hz | 7 kHz | 7.9 |
| `domes` | Capacitive domes | one deep, rounded knock plus the slider's plastic | 520 Hz | 3.8 kHz | 8.2 |

`trim_db` makes every family as loud as the others at one volume: every voice is rendered to the
same peak, but a family whose stones ring shorter carries less energy at that peak. It is the
A-weighted energy of the family's base key against the sound #385 first shipped with, measured
on the canvas's buffers. The modifier's catch is two small sounds, the second `latch_second_ms` = 35 ms after the first;
that is the same 35 ms as the haptic catch's second beat (`KeyFeel.latch_delay_ms`), and a test
holds the two together. Space is two sounds as well (a second stone, or a switch's stabiliser
wire a few ms after).

- Voices: `base` 70 ms 0 dB, `nav` 55 ms 0 dB, `esc` 85 ms +1 dB, `mod_down` 70 ms 0 dB,
  `mod_latch` 55 ms −12 dB, `mod_unlatch` 40 ms −10 dB, `space` 90 ms 0 dB, `enter` 90 ms +1 dB,
  `release` 40 ms −10 dB, `tick_a`/`tick_b` 18 ms −16 dB (grain B 6% lower; the mixer eases them
  to −24 dB).
- Rules that tests hold, so that tuning by ear cannot undo them: under 1% of a voice's energy
  below 300 Hz (the high-pass, after the tanh: a phone's speaker plays nothing there and the
  energy only rattles it); a silent last sample (order: tanh, filters, then the fade); 90% of a press's
  energy in the first 40 ms; the clicky switch's click 6 ms before its landing and no other
  family clicking; the catch's second sound at 35 ms; the Zig renderer equal to the reference's
  (the RMS of each millisecond of seven voices of each family at 48 kHz, to 1e-6).
- The core follows the reference (`presets.js`) value for value, and no number is kept different
  (the recipe test); every stone draws a jitter of its own.
- Supported sample rates are 16 to 192 kHz (every mode of every family stays under 6.3 kHz, below
  the lowest rate's Nyquist). `variants_per_voice` = 2, `default_seed` = 7.

### `audio/KeyMixer.zig`

- `Mixer`: at most `max_voices` = 16 overlapping voices; a new one takes over from the oldest, and
  that one fades out over `steal_fade_ms` = 2.5 ms instead of stopping dead (`max_steal_tails` = 4
  can fade at once). Each press varies pitch by ±1.5% (`rate_jitter_max`) and level by ±1.5 dB
  (`level_jitter_db_max`), alternates strictly between a voice's two renderings, and pans by the
  key's place across the bar, at most ±20% (`max_pan`, equal power). The variation is always on:
  it is not a setting. One thread only, the audio thread; there is no lock.
- `Volume` (`enum(u8)`: `soft` 0, `medium` 1 default, `loud` 2; the stored `keySoundVolume`
  values) and `levelDb`: −18, −12, −6 dB, on the canvas's level control where the owner found
  them by ear; its 0 dB is `board_gain` = 0.48. `masterGain(family, volume) = 0.48 ×
  10^((level + trim)/20)`, a table lookup. Change a step by editing the three lines of
  `levelDb`. `max_master_gain` = 4 stops an extreme value from overflowing.
- Repeat ticks (`triggerRepeatAt(elapsed_ms, alternate_b, pan)`): −16 dB, easing to −24 dB over 600 ms
  of holding (`repeat_start_db`, `repeat_end_db`, `repeat_ease_ms`); `triggerRepeat` assumes the
  app's 60 ms beat (`repeat_interval_ms`).
- `retire` and `renderWith(new, previous)` change the family while the stream runs: the voices that
  began on the old bank fade out on it, the new ones play from the new, until `retiring` is false.

### `audio/KeyQueue.zig`, `audio/KeyPlayer.zig`

- `KeyQueue.Spsc(T, capacity)`: one producer (`push`, false when full), one consumer (`pop`,
  `clear`), power-of-two capacity, atomics only.
- `Player` is what the audio callback runs. Callers by thread: the producer (one at a time) calls
  `play`, `playAfter` (a voice some ms later, as the preview's lift) and `repeatTick`, which only
  queue a `Command`; any thread calls `setVolume`; the audio thread calls `fill` and nothing else
  (no lock, no allocation, no system call); the stream's owner calls `attach` and `detach` while no
  `fill` can run, and `change`, `plays` and `withdraw` while fills run.
- `queue_capacity` = 64. A full queue drops the new command: a sound a burst late is worse than
  one missed. One `fill` takes at most that many commands, so a producer that keeps pushing
  cannot keep the callback from rendering (found under the thread sanitizer).
- Changing family without stopping the stream: the stream's thread renders a new `Bank` and
  offers it (`change`); the callback takes it by an atomic swap at the start of its next run; what
  was sounding fades on the old bank (2.5 ms); when the last old voice is done the callback says so
  (`plays`), and only then does the thread free the old bank. `voiceOf(code)` takes the nine press
  codes; the repeat ticks have no code of their own.
- `fill` writes the channel layout the device gave (mono, stereo, or more by a scratch buffer of
  `scratch_frames` = 256).

### `audio/KeyStream.zig`

- One AAudio stream (`AAUDIO_PERFORMANCE_MODE_LOW_LATENCY`, float, two channels asked, usage
  `ASSISTANCE_SONIFICATION`, so that it follows the system's sonification volume and not the media
  volume), two bursts of buffer (`buffer_bursts`), fed by `KeyPlayer.fill` from its data
  callback. Threads: any thread asks (`open`, `close`, `setFamily`, `preview`: they note what is
  wanted and return at once); `play` and `repeatTick` queue a command (a lock makes the one
  producer); the stream's thread `velo-keysound`, one for the process, alone opens, starts, stops
  and closes the stream and renders voices (opening waits on the audio service and rendering takes
  tens of milliseconds); AAudio's thread runs the callback. `onError` (the output device went away)
  only marks the stream lost: AAudio forbids closing it there, so the stream's thread closes it and
  opens another on the device that is there now.
- `State` (`closed` 0, `open` 1, `failed` 2: a stream was wanted and would not open, tried again at
  the next `open`; `slow` 3). Nothing here is fatal: with no output device (an emulator started
  without audio) the state is `failed`.
- A change of family waits at most `change_wait_ms` = 250 ms for the callback to take the new
  voices and then to finish with the old ones. A callback that does not come in that time is not
  coming: the stream is closed, the old voices are freed, and a new stream is opened
  (`afterChange`); what is wanted after that is read afresh.
- `preview()` (the settings' preview of a sound, the Try your key feel bar's sibling): once the stream's
  thread has the family's voices, a base key's press in the middle of the bar and, `KeyStroke.tap_ms`
  = 110 ms later, its lift (`tapInto`; the core queues both at once, so that a late thread cannot
  stretch the tap).
- `slow`: a new stream is asked for its output delay (from AAudio timestamps, `latencyMicros`)
  up to five times, 300 ms apart (`KeyGate.judge`); above 50 ms (Bluetooth, an output with no fast
  path) the state is `slow`: the stream stays open, plays nothing, and every press, tick and
  preview is refused until another stream is judged. A stream that never says is taken as fast.
- `report()` gives state, sample rate, channels, frames per burst, buffer frames, capacity,
  performance mode, xruns and the output delay in µs (−1 unknown). `voicesStarted()` counts the
  voices the callback started; when a stream closes logcat says `keysound: stream closed; N voices
  started and M frames written since the process began`.

### `audio/KeyGate.zig`

- `audible(foreground, enabled, ringer_mode, bar_shown, previewing)`: the stream is open exactly
  while all of these hold: the app is in front, **Key sounds** is on, the ringer is normal
  (`ringer_normal` = 2; silent, vibrate and not known yet, `ringer_unknown` = −1, are all quiet),
  and there is something to play for: a key bar on screen or a sound being tried. With neither the
  stream is closed, since it would only write silence and keep the audio hardware awake.
- `preview_linger_ms` = 2000: after a sound is tried the stream stays open that long with no
  bar, so that the next try finds it open.
- `slow_above_us` = 50 000, `judge_tries` = 5, `judge_wait_ms` = 300, `judged_within_ms` = 1800 (every
  try and one wait to spare). `Judging` is one stream's judging as the stream's thread keeps it
  (`begin`, `pending`, `take`); a verdict, once reached, stays until a new stream.
- The gate lives in the core so that the app and a test ask the same thing; the app passes the facts
  (`KeySounds.kt`, below).

### `input/KeySound.zig`

- `Stone.of(name)`: Space and Enter have a stone of their own; every other key's is its group's
  (`KeyLayout.group`).
- `sound(stone, moment, latched) Sound` (`none`, `voice`, `tick`): down is the stone's press; up is
  a modifier's catch (`mod_latch`) when it was not latched and its unlatch (`mod_unlatch`) when it
  was, and every other key's `release`; repeat is a tick; cancel is nothing; click (no finger) is
  a modifier's catch or unlatch and any other key's press. The moments are `KeyStroke`'s, the same
  that the feel plays, so that a key is felt and heard as one event.
- `tick(hold, now_ms) Tick`: the run of a held key's repeat grains as one number the caller keeps
  for the key (`no_hold` = −1 to start): the time of the first grain in the upper bits, and in the
  lowest bit whether the next is the second of a pair (A and B alternate from the first). It tells
  how long ago the first grain was, which is what makes them quieter. The caller forgets a key's
  run when anything but another repeat happens to it.
- `pack(sound)` crosses JNI as a voice's own code (0 and up), `code_none` −1 or `code_tick` −2;
  `soundCode(name, moment, latched)` is `sound` for the key named, a moment's code as it crosses
  JNI, and nothing for an unknown moment or one of the editor's.

JNI (`KeySoundNative`, `io.github.yhzion.velo`, in `jni.zig`; its prefix is exported by the
version script): `audible` (the five facts), `previewLingerMillis`, `family(name)`,
`volume(name)` (a setting's stored name to its code; an unknown text is the default's),
`setFamily(code)`, `setVolume(code)`, `preview()`, `voice(key, moment, latched)`, `open()`,
`close()`, `play(voice, barPosition)`, `tick(hold, nowMs, barPosition)`, `judgedWithinMillis`,
`state()`, `frames()`, `voices()`, `report()`. A key's `barPosition` is its horizontal place across
the bar, 0 at the left edge and 1 at the right. `open` and `close` only ask: the stream comes up on
the core's thread. The app reaches them through `KeySounds` (`KeySounds.kt`: `stroke(stroke,
barPosition)`, `barShown(owner, shown)`, `preview(preset, volume)`, `settingChanged()`, and the
read-only Compose states `ringerMode` and `outputSlow`), which asks `KeySoundCore` (`NativeKeySoundCore`
in production, `FakeKeySoundCore` in a JVM test: a Robolectric test that builds an `AppController`
passes it as the fifth argument, since a key bar on screen makes the gate ask the core). Every
output of a moment is told in the same order: the vibration first, the sound after
(`rememberKeyStrokes`). `Settings` keeps `keySounds`, `keySound` and `keySoundVolume` with
`saveKeySounds`, `saveKeySound` and `saveKeySoundVolume`.

### `input/TypingFeel.zig` (Input)

For [Keyboard › Software keyboard › Key feel & sounds](settings-design.md#key-feel--sounds) (#402), the core decides which controls are dimmed, what is said of a phone or an audio output that keeps the key sounds silent, what the line under the Try your key feel bar says, and whether a change of setting is answered with a tap of the bar's Tab key. Pure, std only, no state; it reads `KeyStroke.tap_ms`; its `ringer_silent` 0 and `ringer_vibrate` 1 are Android's, and its tests read `KeyGate.ringer_normal`. The note and the gate judge by the same facts (the ringer mode as the gate reads it, and whether the stream was judged too slow), so the group never says the keys sound while the gate keeps them silent. Its tests are in the file (`zig build test -Dtest-filter=TypingFeel`).

- `group(haptics, key_sounds, ringer_mode, output_slow) Group`: `volume_dimmed` = Key sounds off; `feel_dimmed` = both senses off; `note` and `hint`. The Try your key feel bar is never dimmed.
- `Note` (`enum(u8)`: `none` 0, `vibrate` 1, `muted` 2, `paused` 3), said under Key sounds only while it is on. A vibrating or silent phone comes first (`AudioManager.RINGER_MODE_VIBRATE` 1, `SILENT` 0); a mode not read yet or unknown says nothing of the phone, and then a slow output is `paused`.
- `Hint` (`enum(u8)`: `press` 0, `vibrate` 1, `muted` 2, `only_move` 3, `paused` 4): `only_move` when both senses are off, else by the note.
- `Change` (`enum(u8)`: `feel` 0, `volume` 1, `haptics` 2, `key_sounds` 3) and `tap(change, on, haptics, key_sounds, tab_held)`: a feel pick answers while either sense is on, a volume pick while Key sounds is on, a switch only as it is turned on; nothing while a finger holds the Tab key. `tap_ms` = `KeyStroke.tap_ms` (110 ms), so the answering tap and the sound's preview keep one beat.
- `pack(Group)` crosses JNI in one int: `volume_dimmed` bit 0, `feel_dimmed` bit 1, the note in bits 2 to 3, the hint in bits 4 to 6.

JNI (`TypingFeelNative`): `group(haptics, keySounds, ringerMode, outputSlow): Int`, `tap(change, on, haptics, keySounds, tabHeld): Boolean`, `tapMillis(): Int`. The app reaches them through `ui.TypingFeelRules` (`NativeTypingFeelRules`, `LocalTypingFeelRules`; `SilenceNote`, `TryHint`, `TypingChange`, `TypingGroup`); a JVM test passes `FakeTypingFeelRules`.

## `sidebar/RemoteTap.zig` (Sidebar)

The sidebar's remote row rules (#314, #315): what a tap on a remote's row does, and what the line
under a remote with no listed session shows. Pure decisions, no I/O and no state; the app keeps
the fold state and the filter's text and asks what they mean. Its tests are in the file
(`zig build test -Dtest-filter=RemoteTap`).

- `Tap` (`enum(u8)`): `none` 0 (the removed active remote), `collapse` 1 (fold or unfold what is
  listed under the row), `select` 2 (select the remote so the workspace shows its connection
  screen or its SSH question).
- `Row`: `{ connected: bool, listed: u32, needs_answer: bool, removed: bool }`, where `listed`
  counts the sessions the row lists when unfolded with the filter's text applied (a folded row
  counts what it would list).
- `tap(row: Row) Tap`: `removed` returns `.none`; else `needs_answer` returns `.select` (the SSH
  question shows only on the workspace, even while sessions are listed); else `connected` returns
  `.collapse` (a connected remote always lists sessions, "No matching tab", or New Session); else
  `listed > 0` returns `.collapse`, otherwise `.select`.
- `EmptyRow` (`enum(u8)`): `none` 0 (no line), `new_session` 1 (the New Session button),
  `no_match` 2 ("No matching tab").
- `Empty`: `{ connected: bool, folded: bool, sessions: u32, listed: u32, filtering: bool }`, where
  `sessions` is how many sessions the server lists regardless of the filter and `listed` is how
  many remain after filtering.
- `emptyRow(e: Empty) EmptyRow`: `!e.connected or e.folded or e.listed > 0` returns `.none`; else
  `e.sessions == 0 and !e.filtering` returns `.new_session`, otherwise `.no_match`.

JNI (`SidebarNative`, `io.github.yhzion.velo`, in `jni.zig`): `remoteTap(connected: Boolean,
listed: Int, needsAnswer: Boolean, removed: Boolean): Int` (the `Tap` code) and
`emptyRow(connected: Boolean, folded: Boolean, sessions: Int, listed: Int, filtering: Boolean):
Int` (the `EmptyRow` code); any negative count is read as 0 (`sidebarCount`). The app reaches
them through `ui.RemoteTapRules` (`ui.NativeRemoteTapRules` in `ui/SidebarModel.kt`, via
`LocalRemoteTapRules`, mapping codes with `RemoteTap.ofCode` and `EmptyRow.ofCode`); a JVM test
passes its own (`FakeRemoteTapRules`).

## `sidebar/Reorder.zig` (Sidebar)

The sidebar's reorder rules, shared by a remote's sessions (#316) and the saved remotes (#317).
Pure, std only, with no state: a row is its 0-based index among its siblings, and a move names
the row it goes before in the order it leaves, or the end (as `session.move` names
`before_session_id`). Kotlin tracks the gesture and list layout; these rules decide every place.
Its tests are in the file (`zig build test -Dtest-filter=Reorder`).

- `Place` (`union(enum)`): `before: usize` (just before that index in the order it leaves) or
  `end` (after every row).
- `Row`: `{ top: f32, height: f32 }` (one row of a group as it lay when a row was lifted, in px
  along the list).
- `step(len: usize, index: usize, up: bool) ?Place`: Move Up (`up` true, toward index 0) or Move
  Down (`up` false) of `index` among `len` rows. Returns `null` when `index >= len`, at index 0
  moving up, or at `index + 1 >= len` moving down; moving up returns `.{ .before = index - 1 }`;
  moving down returns `.{ .before = index + 2 }` if `index + 2 < len`, else `.end`.
- `before(len: usize, moving: usize, target: usize) ?Place`: the move a drop makes when `moving`
  lands at `target` in the order after the move. Returns `null` when `moving >= len`,
  `target >= len`, or `target == moving`; `target < moving` returns `.{ .before = target }`;
  `target > moving` returns `.{ .before = target + 1 }` if `target + 1 < len`, else `.end`.
- `moved(out: []usize, moving: usize, place: Place) void`: writes the order after moving `moving`
  to `place` into `out` (`out.len` elements, indices of the order it leaves), following the
  server's rule (remove `moving`, insert before `place` or last). Out-of-range `moving`,
  out-of-range `.before`, or `.before == moving` leaves the identity order `0..out.len`.
- `slot(rows: []const Row, lifted: usize, current: usize, middle: f32) usize`: the index
  `rows[lifted]` lands at while its middle is at `middle` px, starting from `current` (clamped to
  `rows.len - 1`). Each candidate target's middle is `row.top + half` for `target <= lifted` and
  `row.top + row.height - half` for `target > lifted` (`half = rows[lifted].height / 2`). The slot
  advances or steps back only once `middle` passes the halfway point between adjacent target
  middles by `margin = rows[lifted].height / 4`, jumping multiple slots in one call when `middle`
  moves that far. Empty `rows` returns 0; `lifted >= rows.len` returns clamped `current`.
- `within(rows: []const Row, lifted: usize, middle: f32) f32`: clamps `middle` between the lifted
  row's first-place middle and last-place middle so it stays within its group. Returns `middle`
  unchanged when `lifted >= rows.len` (including empty `rows`).
- `scrollArmed(armed: bool, dx: f32, dy: f32, slop: f32) bool`: whether a lifted row or key may
  scroll its list yet (#392). Not until the finger has moved `slop` (the touch slop) from where it
  lifted the row, so that a long press that lands inside an edge band does not slide the list
  from under a finger that has gone nowhere; once armed it stays armed, wherever the finger goes
  next, back to where it began included.
- `autoScroll(armed: bool, drift: f32, slop: f32, y: f32, top: f32, bottom: f32, edge: f32, max:
  f32, first: f32, last: f32) f32`: how many px the list scrolls this frame while holding the
  finger at `y` (negative toward start, positive toward end, 0 between). Returns 0 unless `armed`,
  `edge > 0`, `max > 0`, and `bottom > top`. It does not scroll toward an edge the finger is
  leaving either, which would move the list against the finger: `drift` is how far the finger has
  come along the list in the last moment (the caller's, about a tenth of a second, below 0 toward
  the start), and moving more than a quarter of `slop` away from the edge whose band it is in is
  leaving it. At rest there, or moving toward the edge or across the list, it scrolls as follows.
  Within `edge` of `top` (taking the nearer edge when `from_top <= from_bottom`), scales by
  `depth = clamp(1 - inside / edge, 0, 1)` up to `-max`, stopping when `first >= top` and clamping
  the last step to `first - top`. Within `edge` of `bottom` (the top of the Filter band), scales
  up to `+max`, stopping when `last <= bottom` and clamping the last step to `last - bottom`.
- `liftable(activity: bool, filtering: bool, keepable: bool, count: usize) bool`: returns
  `!activity and !filtering and keepable and count > 1`. A long press cannot lift while Activity
  is on, while the filter has text, while the order cannot be kept (a session needs its remote
  connected; a saved remote is always keepable), or with one row. Move Up and Move Down still work
  while filtering.
- `Keep` (`enum(u8)`): `stay`, `top`, `bottom` (how the list shows a row Move Up or Move Down
  moved, #334).
- `keepInView(top: f32, height: f32, view_top: f32, view_bottom: f32) Keep`: for a moved row whose
  top is `top` px along the list after the move and `height` px tall, in a view from `view_top`
  to `view_bottom` (the Filter band's top). Returns `stay` unless `view_bottom > view_top`; `top`
  when `top < view_top`; with a NaN `height` (never laid out), `top` when `top >= view_bottom` and
  `stay` otherwise; when `top + height > view_bottom`, `top` if the row is taller than the view
  and `bottom` otherwise; else `stay`. A row the list did not lay out has a `top` of minus
  infinity (before the view) or plus infinity (after it). A NaN `top` stays.

JNI (`ReorderNative`, `io.github.yhzion.velo`, in `jni.zig`): a `?Place` crosses as one `Int`:
`>= 0` for `.before`, `PLACE_END` (`-1`, `place_end` in `jni.zig`) for `.end`, and `PLACE_NONE`
(`-2`, `place_none` in `jni.zig`) for `null` / no move. Negative `index`/`moving`/`target`/`lifted`
map to `maxInt(usize)` (out of range).
`step(count: Int, index: Int, up: Boolean): Int` (`PLACE_NONE` if `count < 0`),
`before(count: Int, moving: Int, target: Int): Int` (`PLACE_NONE` if `count < 0`),
`moved(count: Int, moving: Int, place: Int): IntArray?` (negative `count` is 0; negative `place`
other than `PLACE_END` is out of range and leaves the order unchanged; null on allocation failure),
`slot(tops: FloatArray, heights: FloatArray, lifted: Int, current: Int, middle: Float): Int`
(uses `min(tops.size, heights.size)`; negative `current` is 0; returns `max(current, 0)` on
allocation failure),
`within(tops: FloatArray, heights: FloatArray, lifted: Int, middle: Float): Float` (returns
`middle` on allocation failure),
`scrollArmed(armed: Boolean, dx: Float, dy: Float, slop: Float): Boolean`,
`autoScroll(armed: Boolean, drift: Float, slop: Float, y: Float, top: Float, bottom: Float,
edge: Float, max: Float, first: Float, last: Float): Float`,
`liftable(activity: Boolean, filtering: Boolean, keepable: Boolean, count: Int): Boolean`
(negative `count` is 0),
`keepInView(top: Float, height: Float, viewTop: Float, viewBottom: Float): Int` (`0` stay,
`1` top, `2` bottom; `KEEP_TOP` and `KEEP_BOTTOM` in `ReorderNative`).
The app reaches them through `ui.ReorderRules` (`ui.NativeReorderRules` in `ui/Reorder.kt`, via
`LocalReorderRules`, with `RowPlace`, `RowSpan`, `RowDrag`, `KeepInView`, and `ui/SessionOrder.kt` /
`ui/RemoteOrder.kt` translating indices to session or remote IDs); a JVM test passes its own
(`FakeReorderRules`). The editors under [Keyboard › Bar & shortcuts › Key bar](settings-design.md#key-bar) and their page ask the
same `scrollArmed` and `autoScroll` (#392), so that a held key scrolls the page, and the bar it was
lifted from, the way a held row scrolls the sidebar. `RowDrag` and `KeyDrag` keep `Lift.armed`,
which the first `scrollArmed` turns on once the finger is a touch slop from `Lift.pressed` (where
it lifted the row or key); they pass it with the platform's touch slop and the finger's drift
(`FingerTrail`) as `armed`, `slop` and `drift`.

## `sidebar/RemoteIcon.zig` (Sidebar)

The icons a saved remote (`Remote.icon`) and This Device (`Settings.deviceIcon`) can show (#318):
twelve icons on a 24 grid. Pure, std only; Kotlin maps an id to its drawable
(`res/drawable/ic_remote_<id>.xml` via `remoteIconDrawableOf` in `ui/RemoteIcons.kt`). Its tests
are in the file (`zig build test -Dtest-filter=RemoteIcon`).

- `Icon` (`enum(u8)`), in picker order (four columns, three rows; codes `0..11`):
  `laptop` (0, `"Laptop"`), `desktop` (1, `"Desktop"`), `mini` (2, `"Mini PC"`),
  `tower` (3, `"Tower"`), `phone` (4, `"Phone"`), `tablet` (5, `"Tablet"`),
  `server` (6, `"Server"`), `storage` (7, `"Storage"`), `board` (8, `"Board"`),
  `container` (9, `"Container"`), `cloud` (10, `"Cloud"`), `globe` (11, `"Globe"`).
- `count: i32` (12), `remote_default: Icon = .laptop`, `device_default: Icon = .phone`.
- `Icon.id(self) []const u8` (`@tagName(self)`), `Icon.label(self) []const u8` (picker label and
  screen-reader name), `Icon.fromCode(value: i32) ?Icon` (`null` outside `0..count - 1`), and
  `Icon.code(self) i32` (`@intFromEnum(self)`).
- `parseOr(value: []const u8, fallback: Icon) Icon` (exact `std.meta.stringToEnum` match, else
  `fallback`), `parse(value: []const u8) Icon` (fallback `remote_default`, `.laptop`), and
  `parseDevice(value: []const u8) Icon` (fallback `device_default`, `.phone`).
- Rex for Mac `RemoteHostIcon` mapping: `fromRex(name: []const u8) ?Icon` and
  `rexName(icon: Icon) ?[]const u8` map seven names (`macbook` ↔ `laptop`,
  `desktopComputer` ↔ `desktop`, `macMini` ↔ `mini`, `macStudio` ↔ `tower`,
  `serverRack` ↔ `server`, `cloud` ↔ `cloud`, `globe` ↔ `globe`). Unknown names and the other five
  Velo icons (`phone`, `tablet`, `storage`, `board`, `container`) return `null`.
- The picker's grid (#330), which a screen reader is told: `Place` (`{ row: i32, column: i32 }`),
  `gridRows(columns: i32) i32` (rows with `columns` cells to a row, a short last row included; 0
  for `columns <= 0`), `gridColumns(columns: i32) i32` (`min(columns, count)`; 0 for
  `columns <= 0`), and `gridPlace(index: i32, columns: i32) ?Place` (`index / columns`,
  `index % columns`: rows fill from the start; `null` for `columns <= 0` or `index` outside
  `0..count - 1`).

JNI (`RemoteIconNative`, `io.github.yhzion.velo`, in `jni.zig`): `count(): Int`,
`id(code: Int): String` (unknown `code` falls back to `remote_default`, `"laptop"`),
`label(code: Int): String` (unknown `code` falls back to `remote_default`, `"Laptop"`), and
`parse(value: String, forDevice: Boolean): Int` (returns the icon's code, falling back to
`device_default` when `forDevice` is true and `remote_default` otherwise, including on UTF-8
conversion failure), `gridRows(columns: Int): Int`, `gridColumns(columns: Int): Int`,
`gridRow(index: Int, columns: Int): Int`, and `gridColumn(index: Int, columns: Int): Int` (the
two halves of `gridPlace`; `-1` for no place). `fromRex` and `rexName` are pure Zig helpers not
exported over JNI. The app reaches them through `ui.RemoteIconRules` (`ui.NativeRemoteIconRules`
in `ui/RemoteIcons.kt`, via `LocalRemoteIconRules`, reading the list once; `grid(columns)` returns
`IconGrid(rows, places, columns)`); a JVM test passes its own (`FakeRemoteIconRules`).

## `sidebar/Folds.zig` (Sidebar)

The sidebar's folds that Velo keeps (#668): a remote or session folded with its chevron stays folded
across the sidebar's closing and across restarts until it is unfolded, and a fold goes once what it
folds is gone. Pure, std only; nothing is kept between calls. Its tests are in the file
(`zig build test -Dtest-filter=SidebarFolds`).

- `kept(gpa, input) ![]u8`: input
  `{"remotes":[{"remote":"<saved remote id>","sessions":["session:…"]|null}],"folded":{"remotes":["<id>"],"sessions":[{"remote":"<id>","session":"session:…"}]}}`,
  output `{"remotes":[…],"sessions":[{"remote":…,"session":…}]}`, in the folds' order. `remotes`
  holds every saved remote; `sessions: null` is a list not known yet (offline, disconnected,
  connecting, reconnecting). A remote's fold stays while the remote is saved. A session's fold stays
  while its remote is saved and that remote's list holds it or is not known. A session is its
  remote's: one server saved under two addresses lists the same ids on both. Input of another shape
  is an error.

JNI (on `object VeloCore`, in `jni.zig`; it needs no core): `keptFolds(input: String): String?`,
null for input of another shape. The app keeps the folds in `Settings.sidebarFolds`
(`ui.SidebarFolds` of `ui.Folds`; preferences `foldedRemotes` and `foldedSessions`, a session as
its remote's id and the server's id with a space between them) and asks the rule through
`ui.SidebarFoldRules` (`NativeSidebarFoldRules`, `LocalSidebarFoldRules`; the JSON is written by
`foldsInput` and read by `foldsOutput`) as the sidebar opens, and again whenever the saved remotes
or what is known of their sessions change while it is open. A remote's list counts as known only
while its status is `connected`: the core sets that status as it takes the server's session list. A
JVM test passes `FakeSidebarFoldRules`.

## `sidebar/TabSwipe.zig` (Sidebar)

A tab row's swipe in the sidebar (#309, #662): a left swipe past the reveal point shows Rename and Close at the
row's end, one that goes on past the full point closes the tab when it is let go there, a right swipe past the
reveal point hides the buttons, and a shorter drag leaves the row as it was. Pure, std only. Its tests are in the
file (`zig build test -Dtest-filter=TabSwipe`).

- `Row`: `{ shown: bool, reveal: f32, width: f32 }`: the row shows its buttons, the reveal point (40 dp in px),
  the row's width in px (0 while not known). A drag is in px, left negative.
- `fullPoint(row) f32`: `full_fraction` (0.6) of the width, never nearer than twice the reveal point; infinity for
  a width not known, so such a row never closes.
- `place(row, drag) Place`: `close` 2 at or past the full point to the left, else `buttons` 1 at or past the
  reveal point to the left, else `hidden` 0 at or past it to the right, else as the row is (`shown`).
- `feel(row, before, after) Feel`: `on` 1 when the place rises (hidden, buttons, close), `off` 2 when it falls,
  else `none` 0: each point is felt both ways.
- `step(row, from, to) Step` (`place` at `to`, `feel` from `from` to `to`); `code(step) u8` is the place's code plus
  four times the feel's.

JNI (on `object VeloCore`, in `jni.zig`; it needs no core): `tabSwipe(shown: Boolean, fromPx: Float, toPx: Float,
revealPx: Float, widthPx: Float): Int`, the `code`. The app reaches it through `ui.TabSwipeRules`
(`NativeTabSwipeRules`, `LocalTabSwipeRules`; `tabSwipeStep` reads the code into `TabSwipeStep`): the row asks at
each move of the drag, with the row's width, feels the crossing (`Feel.ThresholdOn`/`ThresholdOff`) and draws the
place, and at its end shows or hides the buttons or closes the tab through `SidebarActions.closeTab`. Only a row
with Close by swipe (not the shown tab's, which has its X) on a connected remote closes or feels. A JVM test passes
`FakeTabSwipeRules`.

## `rex/GlobalTabs.zig` (Overview and rail wheel)

One order of every tab of every session of every connected remote (#504, #507): the order the
overview's row and grid and the rail's window wheel walk, and the feel between two places in it;
and what the card of a tab of another session does there (#511). Pure decisions, no I/O and no
state; the app builds the input from each remote's state. Its tests are in the file
(`zig build test -Dtest-filter=GlobalTabs`).

- `order(gpa, input) ![]u8`: input `{"remotes":[{"remote","connected","sessions":[{"session",
  "tabs":["window:…"]|null}]}],"shown":{"remote","session","tab"|null}|null,"newTabs":bool}`,
  output `{"slots":[{"remote","session","tab"|null,"group"}],"shown":<index>|-1}`. Remotes keep
  the given (sidebar) order, sessions and tabs theirs. A remote that is not connected and a
  session whose tabs are not known add no slots. With `newTabs` each session ends with its New
  Tab slot (`tab: null`); the wheel asks without them. `group` counts the sessions that have
  slots, from 0, across remotes. `shown` is the shown tab's slot; a shown session without a tab
  is its New Tab slot with `newTabs`, else -1.
- `Feel` (`enum(u8)`): `tick` 0, `boundary` 1. `feel(from_group, to_group) Feel`: `tick` inside a
  group, `boundary` across groups. A pull past an end of the walk is the core's too
  (`rex/EndPull.zig`, below); the app keeps only the end's haptic (`wheelEndFeedback`).
- `cardWants(on_screen, rested, wanted) bool` (#511): whether the card of a tab of another session
  wants the streams of its panes. On screen, it asks once the row, the grid or the drum has rested
  with it there, and keeps them while it stays on screen; off screen it wants none. A throw opens
  no stream for the cards it only passes.
- `CardFace` (`enum(u8)`): `tile` 0, `covered` 1, `panes` 2. `cardFace(wanted, ready, drawn)
  CardFace`: the tile while the card wants nothing or a pane lacks its screen (`ready`:
  `Core.paneReady` of each); the tile over the panes until each has put a frame of it on its
  surface (`drawn`: `Core.paneSwaps` went on); then the panes. No remembered screen.
- `CardLook` (`packed struct(u8)`): `ready` 1, `drawn` 2, `fresh` 4. `cardLook(was, all_ready,
  remade, advanced) CardLook`: one look at the card's panes. Not all ready: nothing. Ready
  for the first time, or a pane `remade` (its count of frames went back: another pane of the
  block, with no surface): `fresh`, so the card makes its views anew and counts frames from now.
  Then `drawn` once each pane `advanced`.

JNI (`GlobalTabsNative`, `io.github.yhzion.velo`, in `jni.zig`): `order(json: String): String?`
(null for input of the wrong shape), `feel(fromGroup: Int, toGroup: Int): Int`,
`cardWants(onScreen: Boolean, rested: Boolean, wanted: Boolean): Boolean`,
`cardFace(wanted: Boolean, ready: Boolean, drawn: Boolean): Int` and
`cardLook(was: Int, allReady: Boolean, remade: Boolean, advanced: Boolean): Int`. The app
reaches them through `ui.GlobalTabRules` (`ui.NativeGlobalTabRules` in `ui/GlobalTabs.kt`;
`GlobalSlot`, `GlobalOrder`, `PassFeel`, `CardFace`, `CardLook`); `globalInput(rows, stateOf, activeId, newTabs)` builds
the input, sending the active remote as connected whatever its status. `passFeedback(feel, sdk)`
in `ui/WindowWheel.kt` turns a feel into the haptic constant. The card (`OtherTabCard` in
`ui/GlobalCards.kt`) asks its remote's `HostConnection.wantStreams` by `cardWants`, looks at its
panes by `cardLook` (`CardFrames` holds the counts between two looks) and draws by `cardFace`, its
panes as previews: nothing is taken and no size is asked for. What it asked for is kept in a
`CardHold`, which outlives the card's composition by the card's rest (120 ms): a card the stage
composes anew keeps its streams, and shows its tile until its panes have drawn on its new views. A JVM test passes
`FakeGlobalTabRules`.

## `rex/EndPull.zig` (a pull past an end)

One rule for a pull past an end (#524, epic #504): the rail's window wheel (#304) and the
overview's row (#508) feel an end once per pull, and again only once the pull has come back. Pure
decisions, no I/O and no state: the caller keeps the state (`EndPull`) and hands it back each
step. The callers grew up apart and differ in what coming back means, and `Rearm` holds both,
each handing its own: the wheel's finger need only come back within a fixed margin of the end,
even a little past it (`within`); the row must come back inside the end as far as it had pulled,
its pull counted for no more than twice the way to the feel (`as_far_as_pulled`). They differ in
the other end too: the row's pull starts anew there and is felt by that step, while the wheel's
`felt` stands until a step has come back within the margin. The wheel decides from where the
finger now stands past the end, the row from the pull it has accumulated past that end; the
wheel's end is felt strictly past its threshold, the row's on reaching it. Nothing is owed on a
release: the callers reset in Kotlin (the row's fields are written anew by `throwRow`/`holdRow`,
the wheel is a new object each long press). Its tests are in the file
(`zig build test -Dtest-filter=EndPull`).

JNI (`EndPullNative`, `io.github.yhzion.velo`, in `jni.zig`): `wheel(felt: Boolean, over: Float,
threshold: Float, rearm: Float): Long` and `row(pulled: Float, felt: Boolean, over: Float,
back: Float, threshold: Float): Long`, one step of the rule each. The answer packs what the
caller keeps and whether the step felt the end: the pull's over-past as a float's bits in bits
0-31, felt for the pull in bit 32, felt by this step in bit 33 (`EndPullAnswer.unpack`). The app
keeps the px and the haptics: `WindowWheel.drag` (`ui/WindowWheel.kt`) and `OverviewState.endPull`
(`ui/Overview.kt`) call it, `wheelEndFeedback` and `RowFeel.End` make the feel. JVM tests run the
shadow (`ShadowEndPullNative`).

## `rex/PaneReply.zig` (a pane notification's reply)

Whether a pane notification can be answered, and what sending the answer does (#32, #303): pure,
tests in the file (`zig build test -Dtest-filter=PaneReply`). A plan comes only for a blocked
status record with a report time: a Claude Code `question` whose message lists 2-8 choices
(`answer: … (A · B)`) and a Claude Code or Codex `permission`. Nothing else gets one: omp's
menu takes no number keys and its messages list no choices, and Codex questions were not
measured. Buttons are the phone's (a question's reply field; a permission's Approve, which waits
for the phone's unlock, and Deny) and a watch's (each question choice as its own button, then the
reply field). Keys are measured: a choice is its number, a free answer is the "Type something"
entry, the text and Enter, a Claude Approve is 1, a Codex Approve is y, and a Deny is Esc.
`clean` makes the answer one typed line: line breaks and tabs become a space, other control
characters go, and the ends are trimmed. `check` compares the app's own record with the
notification: a changed or no longer blocked prompt stops the answer at once, and a recordless
prompt leaves it to the server's check. The written shape and the answers are JSON;
`check` answers `ReplyCheck`'s code.

JNI (`PaneReplyNative`, `io.github.yhzion.velo`, in `jni.zig`): `plan(input: String): String?`,
`buttons(input: String): String`, `wear(input: String): String`, `keys(input: String):
String?`, `check(input: String): Int` and `clean(text: String): String`. The app reaches them
through `ReplyRules` (`PaneReply.kt`, `NativeReplyRules`); a JVM test passes `FakeReplyRules`.

## `rex/PaneMove.zig` (the geometry of a pane's move)

Where a tab's panes lie and where a dragged pane would land (#780): pure, tests in the file
(`zig build test -Dtest-filter=PaneMove`). `rects` walks the tab's layout tree as `LayoutTree`
draws it: the first side gets `(size - gap) * ratio` (the ratio clamped to 0.05..0.95), then
the gap, then the rest; `column` splits across, anything else down; a split with one side gone
walks the side it has; a zoomed tab gives the zoomed pane the whole of the card, and nothing
when its tree does not hold it; a tab without a layout gives no rectangles; RTL mirrors every
x. Floating panes never cross: they have no rectangle, and the callers draw them from their own
boxes. `place` reads a release over the visual rectangles: the first rectangle that holds the
point decides; the dragged pane's own rectangle and one of no length are no place; the central
box (0.3..0.7 of each axis) is a swap with that pane; elsewhere the edge nearest relative to
the pane's size wins, ties in the order left, right, above, below; the answer carries the half
or the whole pane as the highlight. `dir` is the server's word for a screen edge, left and
right exchanged in RTL. The tree, the point, the rectangles and the place cross as JSON; the
app hands the tree it draws — its own lifted or zoom-cleared variant during a move, so the
core keeps none of it and the answers match what is on screen while a move has not landed.

JNI (`PaneMoveNative`, `io.github.yhzion.velo`, in `jni.zig`): `rects(input: String): String`,
`placeAt(input: String): String?` and `wireDir(edge: String, rtl: Boolean): String`. The app
reaches them through `PaneMoveRules` (`ui/PaneMove.kt`, `NativePaneMoveRules`,
`LocalPaneMoveRules` in composition); a JVM test passes `FakePaneMoveRules`.

## Terminal notifications and bells (#658)

On the existing session event stream, `com.superlogical.terminal` reports `desktop_notification`
with `{title, body}` (OSC 9 or 777), and `bell` with `{}`. Only a pane in the shown session's
view can deliver either. For a block not yet in that view, the core keeps the last admitted event
per name, with notification-length text. Each new view delivers the events for blocks it contains;
only a view at least as new as the latest known revision discards the rest.
The core admits one event per name per pane per 100 ms; neither
event is a status record or needs a new request. The opt-in Android channel replaces the previous
notification for that pane. With sound enabled, a desktop notice rings only when it posts and
its pane is not visible in the foreground. A bell rings with sound enabled, independently of
the notification switch; that switch marks the tab only if the pane is not visible in the foreground. A bell never posts. Background
sound requires Android notification access for the kind.
Tab mute suppresses both posting and playing, not the mark.

## Program copy (`clipboard_written`, #650)

A program that copies with OSC 52 (tmux, Neovim, Codex, Claude Code) makes the server send a
`block_event` `clipboard_written` with `{id, bytes, text}`, or `{id, bytes}` alone for a copy
above about 48 KB. `Core.handleBlockEvent` takes it for a pane of the selected session; the
rules for reading a copy are `PaneEvents.ClipboardRead`.

- [Remote Hosts › Permissions › Programs may copy to this phone](settings-design.md#permissions)
  saves `programCopy` for all connections. It defaults to off. When enabled, only the
  visible, focused pane of the active tab can write the phone's clipboard. Previews, minimized
  panes and hidden panes are excluded. Copies from any other pane, tab or session leave even
  a read in progress untouched. The separate Links and questions from Rex switch in each
  [saved host's details](settings-design.md#saved) applies per host.
- With `text`, the text goes to the app as a pane report of its own, `{"copy":…}`.
- Without it, the core reads the copy with `com.superlogical.terminal.clipboard_read`
  (`{session_id, block_id, args: {id, offset}}`), from offset 0, each next offset the UTF-8
  byte count returned so far. An answer is `{id, data, total, eof}`; `id` and `total` must be
  the event's `id` and `bytes`, and `eof` must come exactly with the last byte. A copy above
  `max_copy_bytes` (256 KiB) is not read.
- A failed or mismatched answer, a newer copy in the shown, focused pane, the switch going off
  or the link dropping ends the read, and nothing is written. The switch and the pane's focus
  are checked again when the last answer arrives. The app writes the clipboard only when the
  switch is on, the remote is the one on screen and Velo is resumed: Velo writes nothing while
  the person is not looking at it.

## `rex/UrlOpen.zig` (Open URL from Rex)

The rules for `client.url.open` (#546): the action a Rex user performs to open a link on the
phone — a web link, a file of the remote or a mail link (#791) — as `rex open` does. Pure
decisions, no I/O; its tests are in the file and in `rex/test_core.zig` (`zig build test
-Dtest-filter=UrlOpen`, `-Dtest-filter="Core: "`).

The server passes a `client.perform` request on from any of its clients as a
`client_perform_requested` event (`call_id`, `action`, `args`, `session_id`, `block_id`), and
waits for `client.reply`. It checks neither the session nor the block, and it asks a client
that declared no action too. So `Core.performRequested` answers every request:

- Off (the default, one switch for each remote since #557), and for any other action:
  `not_supported`, at once. Nothing is declared.
- On for this remote (setting `remoteControl`, the remote's Details in Velo): the core declares
  its actions with `client.keymap` once per connection (`Actions.keymap_payload`, thirteen
  since #804: this one and twelve others, `rex/Actions.zig` below). The server keeps a declared
  list until the client ends, and an empty list does not clear it; a request that comes after
  the switch went off is answered `not_supported` by the core.
- `read(url)`: a web link is `http` or `https`. Refused, not guessed at: every other scheme
  (`intent:`, `content:`, `javascript:`, `tel:` …), a user name before the host, a backslash,
  a space or control character, a host with characters beyond ASCII letters, digits, `-`, `.`
  and `_`, an address that is not four decimal numbers, an IPv6 address other than `[::1]`, a
  port that is not 1 to 65535, more than 8192 bytes. Also a link-local address
  (`169.254.0.0/16`, and `fe80::/10` by its own reason), and a character that turns the
  direction of text (Unicode `Bidi_Control`, raw in the link): a web link's too, since a link
  that means one writes it percent-encoded.
- What `read` does not see: it asks no name server. A private address (`10/8`, `172.16/12`,
  `192.168/16`) opens as a web link, and so does a name that DNS resolves to the phone's own
  loopback (`127.0.0.1.nip.io`), without the forward question.
- `Context`: a request that names a session this core does not list (another client's, or one
  outside the debug fence), or a pane a current view of that session does not have, is refused.
  A request that names neither passes (`unnamed`), also from a client outside the fence: the
  check is one of consistency, not of who asks.
- A link to the remote's loopback (`localhost`, `*.localhost`, `127.*`, `0.0.0.0`, `[::1]`)
  needs a pane of the remote on screen (`Core.forwardPane`): a parked core refuses it.
- A `file:` link (#791), as `rex open notes.pdf` sends it (measured on 2026-12-08, with the
  CLI 1.0.0-snapshot.2913 against Rex Server 1.0.1: the absolute path,
  `file:///home/u/notes.pdf`, a space as `%20`; a file that does not exist is not sent): a file
  of the remote itself, with no machine named or `localhost` (`file:///path`, `file:/path`,
  `file://localhost/path`). Refused: another machine's name (`file://build-box/x`, as an ssh
  session inside the terminal prints for another machine's file), a machine written with a port
  or a user name, a path that is not absolute, and a percent escape that is not two hex digits
  or that stands for a control character, a backslash or a character that turns the direction of
  text. The app shows the decoded path in its question and asks the remote for it, and a raw one
  of those characters is refused; an escaped space opens. Like a loopback link it needs a pane
  of the remote on screen, which its download goes through (`Core.downloadBegin`).
- A `mailto:` link (#791): anything after `mailto:`, without `//` (read two ways). The phone's
  mail app opens it as written. It needs no pane.
- `Pace`: one link opens in `quiet_ms` (3 s) for a core, so for a remote. A request that
  would open a link within the quiet time of a link that opened is answered `refused`
  (`Verdict.hold`), and it starts the quiet time anew: a loop of requests opens one link, also
  when Velo stays on screen beside another app in split screen. A request refused for another
  reason does not count, and neither does one the person declined.
- `Gate` (#559): nothing opens for a request that came while Velo was off the phone's screen,
  or whose caller stopped waiting. A request carries no time, the server takes none back
  when its caller's wait runs out (ten seconds for `rex open`), and the phone may read one
  long after it was sent: Android holds back the network of an app behind another one, the
  server's TCP sends the request again, and it arrives when Velo is in front. So the time
  the core read a request says nothing. The gate leans on the count the server keeps of the
  events it sends a connection (`seq`, without gaps): an answer carries the count of the
  moment the server made it. A mark is a `server.whoami` sent for that count alone
  (`Core.sendUrlMark`): the server made the events up to the count before it read the mark.
  The order of arrival says less. Measured against a server (1.0.0-snapshot.2913): it works
  on the requests of one connection side by side, so an answer may come before an older one.
  - The app tells each core whether Velo is on screen (`setting{onScreen}`, from
    `AppController.resumedActivities`). Off screen, a request that would open a link is
    answered `refused` at once (`was_away`). A host that never said so opens nothing.
  - When Velo comes to the screen, the core sends a mark; over a link that is not ready yet,
    once it is (`Core.applyBootstrap`): the server may know the client before that and have
    sent it a request. Until the mark's answer every request is `refused`, and after it each
    one the server made up to the answer's count (`Gate.there`). A mark that could not be
    sent leaves Velo not there, and the core sends another after the next request it reads
    (`Gate.again`).
  - Requests to one client wait in a line at the server, which makes the next one when the
    one before ends. So after a request read while Velo was not there the gate stays shut
    (`Gate.refused`) until the server said that request ended (`client_performed`,
    `Gate.ended`) and answered a mark the core sends then: the request behind it was asked
    while Velo was away too. The end is the request's by its count, above the request's own
    (`Gate.drained`, #563): an end with a lower count is another request's, as the end of one
    the server refused by itself is (an unknown action, args that do not fit), and it ends
    nothing. Velo leaving with a request unfinished, which the core keeps or the person is
    asked about, drains the line the same way (`Gate.left`, from `Core` when
    `setting{onScreen}` turns false with `url_kept` or `url_call` set): the request behind it
    is made once it ends, and was asked while Velo was away. Measured, per path and version:
    after a refusal, on 1.0.0-snapshot.2913 (2026-12-05, the work of #559) and on 1.0.1
    (2026-12-08), and after a timeout, on 1.0.1, the next request's count was at or below
    the answer of a mark sent at that end, every run; a mark sent together with the refusal
    itself was usually answered before the server made the next request (on 1.0.1, 32 of 34
    over three measurements; on the snapshot, 20 of 20). The line is
    empty, and the gate opens, when such a mark is
    answered with no request since. A server that sends the next request without a
    `client_performed` does not tell (`Gate.told`): with it the mark follows each such
    request at once, and after a refusal on that branch — whether Velo was away or back on
    screen — one request more is refused whatever its count (`Gate.once`, #563, #766), for
    the one that waited behind it may be made after a mark: away from the screen, after any
    mark (the one sent when Velo comes back included — no mark goes out with a refusal made
    away); on the screen, after the mark sent back to back with the refusal. While Velo is
    on screen, the refusal of that one extra request does not arm `once` again, so fresh
    requests open after its mark settles.
  - A request read before the link is ready, before the bootstrap's answer, can be neither
    answered nor handed on. Its answer is kept (`Core.url_reply_held`) and sent once the link
    is (`Core.applyBootstrap`), so its caller does not wait out its limit (#563). The mark
    owed after such a request cannot be sent either: `Core.sendScreenMark` tells the gate
    (`Gate.unsent`), which asks for it again with the link.
  - A request that would open a link stays with the core (`Core.keepAction`, which keeps the
  other actions' requests the same way), which sends a
    mark after it. The server says when a request ends with a `client_performed` event (the
    event scope `all` brings it; it names the client, the action and the requester, and no
    call). One for this client, this action and the kept request's requester means the
    request is over (`Core.performEnded`): nothing opens, and it is answered `refused`
    (`too_late`) all the same, which the server drops for a call that ended. So does the
    next request, since the server sends a client one at a time. Else the app gets the
    request (`Core.urlPassed`) once the mark is answered and the events up to the answer's
    count are read (`Gate.answered`, `Gate.caught`): an answer that came before an event
    made earlier waits for it. Every link costs one round trip to the server more.
  - A dropped link ends the kept request and the marks: the server answers for a client
    that went away, and a new link counts its events anew.
  - What this leans on, and which way it fails. Three facts about the server; for each, what
    its own API page writes (`/llms.txt`, the page the server builds from its API), what was
    measured against a running one, and which way the gate fails without it. The page was
    read on 2026-12-08 from the servers named; it is the same text, byte for byte, from
    1.0.1 and 1.0.0-snapshot.2913, and says the same in 1.0.2-preview.1. 1.0.0-preview.2 was
    not reachable from here: that `client_performed` is documented there is what #560 read
    in its `rex api describe client.perform`, not a reading made again.
    - The count of an answer covers the events made before the server read the request. The
      page writes a response's `seq` as the count of the last event queued for the connection
      when the server started the request, or 0, and an event made while the request runs
      takes a higher count, as the page says itself. A mark is a `server.whoami`, which the
      server starts and answers in one step, so the events made before it was read are the
      ones queued before it started, and the answer's count covers them. Measured on 1.0.1
      (2026-12-08): after an event arrived at the client, a mark sent at once was answered
      with that event's count or higher, 30 of 30; and the answer of a `client.perform` held
      open for seconds kept the count of the request's start while events made meanwhile were
      handed to the client first, 10 of 10 — the page's rule, and no more than it, which is
      why the marks are `server.whoami` and nothing slower. If a server answered a mark with
      a count below an event it had made before it read the mark, a request made before the
      mark could pass for one made after it (`Gate.there` reads the floor too low): a late
      request could open. An answer without a count reads as 0, and an event without one too
      (#563): the order of arrival would decide as it does for a count written too low, and
      the gate stays shut until an event with a count does.
    - The gate needs the next request in the server's line to be made with the end of the
      one before: the mark the core sends when it reads that end (`Core.performEnded`) must
      reach a server that has already made the request that waited behind it, so that
      request's count comes at or below the mark's answer, and `there` refuses it as one
      asked while Velo was away. The page (the same three versions) writes that requests to
      one client wait in line and are answered one at a time in the order they arrived, and
      that a queued request is sent when it reaches the front of the line; what it leaves
      open is whether the server has already sent that request by the time it reads a mark
      sent at the end of the one before. Measured, with the mark sent when the core read the
      first request's `client_performed`: after a refusal, on 1.0.0-snapshot.2913
      (2026-12-05, the work of #559) and on 1.0.1 (2026-12-08), and after a timeout, on
      1.0.1, the next request's count was the mark answer's or below every run — 20 of 20 on
      the snapshot, 12 of 12 on 1.0.1 after the refusal (the answer's count the next
      request's own in each run), 10 of 10 after the timeout, nine times with the end's
      event at the client first and once with the request first; on the refusal path the
      order never came by itself in twelve runs. A mark also goes out back to back with a
      refusal itself: when the next request arrives before the one before's end, the core
      reads it while it still waits for that end, `read` marks the server as one that does
      not tell it (`told` false), and — while Velo is on the screen — the core refuses that
      request, sends the mark right after its answer (`owed`, `again`), and arms `once`
      (#766) just as it does away from the screen (where no mark goes out). The server usually
      answers such a mark before it makes the request behind it: with the branch not taken, 10
      of 10 on 1.0.1 (2026-12-08) and 20 of 20 on 1.0.0-snapshot.2913 (2026-12-05, the work of
      #559); on the branch taken, 12 of 12 in the run below and 10 of 12 in the run before
      it. The two exceptions of that earlier run are the safe way: the request behind was
      made before the mark was read, its count came at or below the answer, and `there`
      refuses it. And the branch itself is real on 1.0.1 — the timeout runs saw the next
      request arrive before the end once in ten (its count 12, the end's 13). Measured on
      the branch, with the end held back so it was taken in every run (a hold on the
      measurement's own relay; 12 rounds, a rule step for each of the three answers a
      round): the mark sent back to back with the second request's refusal was answered
      before the server made the third, 12 of 12 on 1.0.1, and the third request's count
      came above the mark's answer every run. Before #766 (`once` armed only while away),
      whether that third request opened depended on the order at the client: if the third
      request arrived after the mark's answer (observed in round 0 of 12, and 3 of 24 held
      rounds across three runs), it passed `there` and opened; if it arrived first, the gate
      refused it while it waited for the answer (`settling`). Since #766, `Gate.refused` arms
      `once` on the `told` false branch while Velo is on screen too, so that third request is
      refused either way; if the late `client_performed` of the first request has restored
      `told`, that refusal starts a drain as any refused request does and its end reopens the
      gate, and otherwise `once` is not armed again on the refusal of that one extra request,
      so fresh requests open once the following mark settles. Were the server to
      read the end's mark first and make the next request only after it, that request's
      count would come above the mark's answer the same way: asked while Velo was away, it
      would pass `there` as a fresh one, and its link would open — here too the gate fails
      open, for `ended` has already cleared the drain and set `told` true again. The
      one-refusal-more road — `once`, armed by the gate after a refusal on the `told` false
      branch and when Velo leaves with a request unfinished (`Gate.told`, #563, #766) — covers
      a server that never sends `client_performed` and the late-end race on screen by refusing
      one request more instead.
    - A request's `client_performed` reaches the client that was asked when the request times
      out. The page (the same three versions) writes the event for a call that ends "whether
      or not the client performed the action", with an outcome of `timeout`, to connections
      with the event scope `all`, which the bootstrap of this core asks for. Measured on
      1.0.1 (2026-12-08): a `client.url.open` the client never answered — asked by a script
      client thirteen times, three alone and ten with a second request waiting in line, and
      once by the CLI as `rex open` asks it — reached the client that was asked as a
      `client_performed` of outcome `timeout` 10.0 s after the request, every time (10.001
      to 10.012 s over the fourteen runs; the caller's default limit); where the probe
      answered after that, the late `client.reply` failed `not_found`, as the page writes.
      If the event did not reach the client, the caller's
      timeout would go unseen: a request read late, with Velo on screen the whole time,
      could open.

A request that passes goes to the app (`Host.onUrlOpen`, JSON from `handoff`: `call`, `url`,
and for a loopback link `loopback{scheme,host,port,rest}` and `block`, the pane the forward is
made for; for a file link `file{path}` — the path with its percent escapes decoded, the path
the remote is asked for — and `block`, the pane the download goes through; for a mail link
`mail:true`). The app opens a web link as a tap on one does, in the browser or the app the phone
uses for it, and puts a loopback link through the same forward question as a tap on one
(`ui/UrlOpens.kt`, `forwardTap`). A file link and a mail link bring another app to the front
for a link the person did not tap, so each asks first, with the kind of question the forward
gets (`UrlOpens.takeFile`, `takeMail`), and the request is answered with the person's answer.
Open on a file runs the same download as a tap on such a link (`RemoteFileOpener.open`), with
the same question before an app package, and how the download ended answers the request; Open
on a mail link opens it as a tap on one does. It answers with the intent
`urlOpened{call,outcome,detail?}`, and `outcome` words the `client.reply` by the kind of link
the core holds (`opened`; `declined`, `away`, `busy`, `no_file` → `refused`; `off` →
`not_supported`; `no_app`, `blocked`, `forward_failed`, `download_failed` → `internal`).
`declined` says the port was not forwarded for a loopback link, and that the link was declined
for the others; `no_app` names what no app on the phone opens; `download_failed` carries the
app's own words, as `forward_failed` does. `away` is also the
answer when the workspace leaves the screen under the question, as when the phone turns to
another remote (`UrlOpens.left`), and `off` is the app's own look at the switch
(`urlOpenStop`). `Host.onUrlOpen` returns false when the app did not take the handoff (it
could not be passed on, or the app could not read it): the core answers `internal` at once
(`untaken`). The core holds one call: a newer request takes its place, and a dropped link
ends it, since the server answers for a client that went away.

## `rex/Actions.zig` (the other actions Rex asks of this phone)

What this client declares to the server, and the rules of the actions that are not a link
(#803). Pure decisions, no I/O; its tests are in the file and in `rex/test_core.zig`
(`zig build test -Dtest-filter=Actions`, `-Dtest-filter="Core: "`). `decide` answers a request
by its action's rule: a link goes to `UrlOpen.decide`, and every request reads the same gates
first, in the link's order (the switch off is `not_supported`, a host that takes no action is
`not_supported`, and a session or a pane the request names and this core does not have is
`refused`).

The `client.keymap` payload (`keymap_payload`) declares thirteen actions, each with its name, a
title, a description and the schema of its arguments:

| Action | Title | Arguments |
| --- | --- | --- |
| `client.url.open` | Open URL | `url`, a required string |
| `session.select` | Go to Session | `session` or `session_id`, strings: either, not both |
| `client.keyboard.show` | Show Keyboard | none |
| `client.keyboard.hide` | Hide Keyboard | none |
| `client.tab.unread` | Mark as Unread | `window_id` (string) and `unread` (boolean), both optional |
| `client.tab.mute` | Mute Tab | `window_id` (string) and `muted` (boolean), both optional |
| `client.navigate.back` | Navigate Back | none |
| `client.navigate.forward` | Navigate Forward | none |
| `client.scroll.top` | Scroll to Top | none |
| `client.scroll.bottom` | Scroll to Bottom | none |
| `client.shells.list` | List Shells | none |
| `client.tab.new.shell` | New Tab with Shell | `shell`, a required string |
| `client.host.disconnect` | Disconnect Host | `host`, an optional string |

What Rex publishes of these names is followed. Its reference of iOS actions
(`https://www.superlogical.com/rex/docs/reference/ios-actions`, read on 2026-12-08) lists
`client.keyboard.show` and `client.keyboard.hide` without arguments, and `session.select` as
"Go to Session", with `session_id` (required there: the identifier the server assigned) and an
optional `window_id`. Velo's `session.select` takes `session`, an id or a label (#803), and
reads `session_id` as the same, so that a request written either way reaches this phone.
`client.tab.unread` and `client.tab.mute` are "Mark as Unread" and "Mute Tab" of its reference
of Mac actions (`https://www.superlogical.com/rex/docs/reference/mac-actions`, read on
2026-12-09), which take an optional `window_id` (the selected tab without one) and an optional
boolean the phone toggles when it is left out; the Mac reference also takes a `block_id` for
the pane to mark, which Velo does not declare. The same reference names the two places' steps
"Navigate Back" and "Navigate Forward" (there they step through panes; Velo's are the places
history, #804), the two scrolls "Scroll to Top" and "Scroll to Bottom" of the focused pane, and
`client.host.disconnect` as "Disconnect Host…" with an optional `host`, "a saved host's name or
identifier"; Velo takes the address the host is saved with, and none names the remote the
request came through. `client.shells.list` and `client.tab.new.shell` are named in Rex's
changelog (R21.12) and take none and `shell` here.
Measured against a server (1.0.1, 2026-12-08; an isolated instance, two WebSocket clients and
the `rex` CLI):

- The server checks a request's `args` against the schema the target client declared, and
  answers `bad_request` itself for one that does not fit (`"session" must be string, not
  integer`; `client.url.open` without `url`), with a `client_performed` event of that outcome.
  An argument the schema does not name is passed on.
- The `rex` CLI refuses an argument the target did not declare before it sends anything
  (`rex -C <velo> do session.select session=<id> window_id=<w>`: `no argument named
  "window_id"; the action takes session?, session_id?`), and sends no `args` at all for an
  action that declares none.
- Once a client declared its actions, the server answers `not_supported` itself for an action
  that is not listed (`"probe-A" does not offer "session.rename"`): the client is not asked.

- `session.select` shows a session of this remote on the phone, as a tap on it in the sidebar
  does. The session is looked for among the sessions this core lists (`Core.sessions`): by its
  id first, else by a label that one session alone has (`sessionNamed`). Refused, not guessed
  at: a `window_id` (Velo shows a session as it was last shown), both names at once, a name
  that is not a string, no name at all, an id or a label that no session has, and a label that
  two sessions share.
- `client.keyboard.show` and `client.keyboard.hide` need a pane of this remote on screen
  (`Core.forwardPane`, as a loopback link does): a parked core has none.
- `client.tab.unread` and `client.tab.mute` act on the tab their `window_id` names, among the
  tabs this core knows across the sessions it shows or follows (`Core.knownTabs`), else on the
  tab shown (`Core.shownTab`, the selected session's active tab). Refused, not guessed at: a
  tab that is not there, a `window_id` that is not a string, an `unread` or a `muted` that is
  not a boolean (what it would leave them at is the phone's to know), and no tab named while
  none is shown. An empty `window_id` names none: the tab shown is the one. Whether the tab
  was named rides in the handoff (`"named"`), and the app answers an unnamed one `failed`
  while it shows another remote: the tab shown is the tab on screen only for the remote drawn.
- `client.navigate.back` and `client.navigate.forward` are the two steps of the places history
  the phone keeps, and read the common gates alone. `client.scroll.top` and
  `client.scroll.bottom` act on the pane on screen, and need one as the keyboard does; a pane
  that is already at the end the request asks for is answered `performed` as the keyboard's
  is, and `failed` says no pane is there.
  `client.shells.list` is the app's to answer: it needs nothing of the core.
- `client.tab.new.shell` takes the `shell` the request names, which the app looks for among the
  entries its remote saves (a value first, else a name that one entry alone has): refused with
  no shell named, one that is empty or not a string, and answered by the app when it saves no
  such entry. A remote that is not drawn is shown first, as New Tab with… is at the sidebar,
  so a parked remote's tab is started all the same. `client.host.disconnect` takes the `host`
  the request names by its address, or
  none for the remote the request came through; which hosts are saved is the app's to know, and
  an address that is not a string is refused.
- A request that its rule lets through is kept and marked like a link (`Core.keepAction`,
  #559): the app gets it once the server answered the mark, unless the request ended before.
  Only a link counts for the quiet time.

A request that passes goes to the app (`Host.onAction`, JSON from `handoff`: `call`, `action`,
and for `session.select` the `session`, by its id; for a tab action the `window`, with
`unread` or `muted` left out when it toggles and `named` saying whether the request named the
tab; for `client.tab.new.shell` the `shell`; for
`client.host.disconnect` the `host`, empty for the remote the request came through). The app
looks once more (`ui/RemoteActions.kt`): at the switch and the screen
(`AppController.receiveAction`, `actionStop`), at whether it lists the session or the tab, and,
for the keyboard and the scroll, at the remote being the one drawn with a terminal that takes
them now. A session is shown with `goToPlace`, as the sidebar shows one, of whichever of the
app's remotes; the keyboard and the scroll are the drawn remote's alone; a tab is marked or
muted as the tab menu's items do, its id on any remote, the unnamed one refused for another; the places history steps as Previous place and Next place do;
a tab is started with the saved shell, a remote that is not drawn shown first, as New Tab with… is at the sidebar; a saved host is disconnected as Disconnect at the phone
does, the host the request came through answered before its connection closes. It answers with
the intent `actionPerformed{call,outcome,detail?,result?}`, and `outcome` words the
`client.reply` (`performed`; `away`, `failed` → `refused`, `failed` with the app's own
`detail`; `off` → `not_supported`). A list's answer (`client.shells.list`) rides in `result`,
which the core puts in the reply's result, and a performed action that answers nothing keeps it
null. `Host.onAction` returns false when the app did not take the
handoff: the core answers `internal` at once (`untaken`). The answers the core gives a kept
request it ends itself are worded for its action (`Core.words`): `UrlOpen`'s for a link,
`Actions`' (`was_away`, `too_late`) for the others, and the end event that says a kept request
is over has to name its own action (`Core.performEnded`).

## The question for Rex

The paragraph below is drafted for the repository owner to pass to Rex (its issue tracker or
support), unchanged if it stands. Velo's own reading is written above and in
`docs/native-core.md`; nothing has been posted to Rex.

> We are Velo, an Android client of the Rex server (api revision 31). Our app answers
> `client.url.open` requests, and to keep a request safe that was sent while the phone's
> screen was off, or whose caller stopped waiting, it leans on three orderings we measured
> on 1.0.1 but cannot find in the API documentation as guarantees. Could you tell us whether
> each is a guarantee we may build on, and if not, what we should read instead?
>
> 1. A response's `seq` is documented as the last event queued for the connection when the
>    server started the request. Our gate needs a little more: a `server.whoami` is started
>    and answered in one step, and we read its answer's `seq` as covering every event the
>    server made for our connection before it read the mark. Is that so, even if an event is
>    queued in the moment between reading the request and making its answer? If not, a
>    request the server made before our mark could carry a `seq` above the mark's answer, and
>    we would have to refuse every link-opening request for one round trip after each mark.
> 2. Requests to one client wait in line, documented. When one request ends, the server
>    makes the next one, and our gate sends a `server.whoami` the moment it reads the first
>    request's `client_performed`; the gate keeps the request behind refused only if, by the
>    time the server reads that mark, it has already made the next queued request — the next
>    request's `seq` then comes at or below the mark's answer, and we refuse it as one that
>    was asked while the screen was off. Measured on 1.0.1, that is the order we saw (after
>    a refusal 12 of 12, after a timeout 10 of 10). The order that would hurt is the other
>    one: could the server read that mark first and make the next queued request only after
>    it? If so, that request carries a `seq` above the mark's answer, and our gate as it
>    stands would pass it as a fresh request and open its link though it was asked while the
>    screen was off. Closing it would take refusing the request behind every such end
>    whatever its count — which our gate does today only on servers that never send
>    `client_performed`, and in two cases: after a refusal while the screen was off, and
>    when we leave the screen with a request still unfinished.
> 3. When a `client.perform` times out, does the `client_performed` event (outcome
>    `timeout`) always reach the client that was asked, over a connection with the event
>    scope `all`, at the moment of the timeout? We end a kept `client.url.open` on that
>    event; without it, a request whose caller gave up could still be read late by our app
>    and open a link. If it is not guaranteed, we would have to treat every request as
>    possibly timed out for up to the 30 s maximum wait, and open nothing that arrives in
>    that window without the person's confirmation.
>
> Measured details, if they help: on 1.0.1, marks answered with the count of the events
> before them (30 of 30), the next queued request's count at or below the answer of a mark
> sent at the one before's end (after a refusal 12 of 12, after a timeout 10 of 10),
> timeouts ending with the event at the target client 10.001–10.012 s after the request
> (14 of 14), a late `client.reply` answered `not_found`.

## `rex/Prompt.zig` (Questions from Rex actions)

The rules for a question a Rex action puts to the person (#657): an action from the server's
configuration file (`rex.action{…}`) that calls `rex.ui.input` or `rex.ui.pick` waits for the
answer. Pure decisions, no I/O; its tests are in `rex/test_core.zig`
(`zig build test -Dtest-filter=question`).

The server asks every connected client whose `kind` is `app` and that offers revision 17 or later,
with a `client_prompt_requested` event (`call_id`, `action`,
`timeout_ms`, `prompt{kind,title,placeholder,value,confirm,multiple,allow_other,items[{id,title,
subtitle,icon,detail,selected}]}`). Velo's hello says `app`, so it is asked whatever the switch
says. `Core.promptRequested` answers or hands on every question (`Prompt.read`):

- Off for this remote (setting `remoteControl`, the remote's Details in Velo, #557), off the
  phone's screen (`UrlOpen.Gate.there`), a kind other than `input` and `pick`, a question it
  cannot read, or a host without `onPrompt`:
  `client.reply` with `error.code` `not_supported`, at once. That takes only this phone out of
  the question; the other apps keep showing it.
- Else the app gets it (`Host.onPrompt`, JSON: `call`, `action`, `kind`, `title`,
  `placeholder`, `value`, `confirm`, `multiple`, `allowOther`, `items[{id,title,subtitle,icon,
  detail,selected}]`), and the core keeps the question (`Prompt.Open`), due `timeout_ms` after
  it came. The app shows it in the command palette (`ui/ScriptPrompts.kt`) and answers with the intent
  `promptAnswered{call,answer}`, where `answer` is `{"text"}`, `{"ids":[…]}` or
  `{"cancelled":true}`. `Prompt.reply` checks it as the server does and sends `client.reply`
  with that `result`: one id of a single pick, any of a multiple pick in the question's order,
  text only for an input or a pick with `allow_other`. An answer that does not fit is not sent,
  and the question stays open. Closing the palette answers `{"cancelled":true}`, which ends the
  question on every device. For a pick, `value` seeds the editable filter once. The same
  title and subtitle search feeds the rows and the action. Enter or IME Go reads the
  current edit, even before the next frame. A single pick takes the first match's ID.
  With no match it accepts trimmed, nonblank text only when allowed. Filtering a multiple
  pick preserves hidden checks and their original order.
- The app declines a question it has no workspace on screen to show in (intent
  `promptDeclined{call}`, or `Host.onPrompt` returning false): `not_supported`.
- The phone shows one question, and a newer one never takes its place: the person may be answering
  it. A second one of the same remote is refused by the core (`Prompt.Facts.asking`, #1385), and one
  of another remote by the app (`promptDeclined{call,busy:true}`), both with `conflict`
  (`Prompt.busy`). Up to 1.1.0-preview.4 a server asks no app that shows a question of its own and
  tells the second action `busy` itself; 1.1.0-snapshot.3811 asks, at every revision. For
  `conflict` it tells the action `busy` where no other app shows the question. 1.0.1 and preview.4
  say `failed` with Velo's message there. For `not_supported` all three say `unsupported`, which
  means that no app can show questions.
- `client_prompt_ended` (`call_id`, `reason`) for the kept question, as when another device
  answered it first: the app hears `{"call","ended":true}` and closes it, and a later answer is
  not sent. So does its due time (`Prompt.left`, checked by the writer in `Core.watchLink`, which
  wakes for it), turning the switch off, which also answers `not_supported`, and a dropped link:
  the server takes a client that went away out of the question and sends no end for it.

Measured against Rex 1.0.1 (API 31) and 1.0.2-preview.1 (API 37), at hello 31 and 37, with two
apps and an action run by `client.action` (`probe/prompt-657.ts` in the #629 campaign): each
app gets the question with a `call_id` of its connection's own count (both read `"1"`); the
first `{"ids":["b"]}` returns `"b"` to the script, and the
other app gets `client_prompt_ended` `{"reason":"answered"}`; a reply after that fails
`not_found`; `{"text"}` returns the text; `{"cancelled":true}` returns nothing to the script;
an id the question did not offer, or two ids or none for a single pick, fails `bad_request`
and leaves the question open; `not_supported` from one app leaves it with the other. An
action that a client loads with `client.set_script` is not offered, and `rex.ui.pick` in a
script run by `rex do` returns `nil, "unsupported"`: only the configuration file's actions ask.

Exports `Java_io_github_yhzion_velo_core_VeloCore_{start,connect,disconnect,requestState,wake,destroy,selectSession,
command,demandBlocks,key,paneSurface,panePreview,paneResume,paneSuspend,paneScale,panePan,paneTouch,paneCopy,
paneBracketedPaste,paneHasSelection,paneClearSelection,paneSwaps,paneReady}` and `JNI_OnLoad`
(caches `JavaVM`). Signatures per `app/src/main/java/io/github/yhzion/velo/core/VeloCore.kt`.
`start` keeps a global ref to the listener and method IDs for `onState(long,boolean,String)`,
`onReconnectToken(String,String)` (the address that issued the token, the token), `onError(String,String,String)` (code, message, fix),
`onUrlOpen(String)Z`, `onAction(String)Z` and `onPrompt(String)Z` (`rex/UrlOpen.zig`,
`rex/Actions.zig`, `rex/Prompt.zig`),
`rasterizeGlyph([BZZIII)[B`. Callbacks attach the calling native thread
(`AttachCurrentThread`, detach via a pthread key destructor). `paneSurface`,
`panePreview` and `paneResume` convert `Surface` with `ANativeWindow_fromSurface` (Pane owns and releases
that reference).
`onState(gen, full, json)` sends a full snapshot first and on `requestState`. Otherwise
JNI sends only changed groups: scalars (including hosts and nullable selection), sessions,
windows, or blocks. A present group replaces its predecessor, including null IDs and empty
collections. The core still serializes the model once to compare group bytes. Generations
count changes in callback order. A missing baseline or generation gap needs a new full
snapshot; post `requestState` outside the callback, which holds the host delivery lock.
The command-line probe continues to print full snapshots.
`onPaneReport(String)` carries watch reports, the core's program copy, `{"copy":…}` (#650), and the
list it read again for a pane whose ports the app follows, `{"portsChanged":…}` (#799).
A write completion instead calls
`onPaneWrite(tag, result, message)`. The tag identifies the pending write; the result
is `sent`, `changed`, `not_sent`, or `unconfirmed`. Neither side encodes the reply as JSON.
The tab, or session, that the `newWindow` or `newSession` intent made is told as
`onCreated(session, window, tag)`: the id its answer named, no window for a session, and the number
the intent was sent with (`tag`, -1 when it had none), before the state that shows it (#634). A
tab made for a pane moved out to one is not told.
`onPaneScrolled(block, back)` says when a pane with a surface starts or stops showing its history, once per change.
`Pane` keeps the flag (`noteScrollLocked`) wherever the viewport or the live screen moves: a pan, a jump, copy mode, a
search's match, a snapshot, a resize, output. It is told on the thread that moved the viewport, with the core's and the
pane's locks held, so the app only notes it (`core/PaneScrolls.kt`). `paneSurface` and `paneResume` set the watcher and
`detachSurface` drops it.

`sys/glyphs.zig` implements `pane.GlyphSource` over `rasterizeGlyph`: the returned `byte[]`
is a 4-byte little-endian header (`w: u16`, `offset_x: i16`) and then tightly packed pixels
(A8 when len == w*h, RGBA when len == w*h*4), copied into a per-thread buffer. `w` may be
wider than the cells and `offset_x` shifts the bitmap from the cell's left edge: the
overhang of an italic glyph (#352).
Its `Glyphs` has its own allocation and its own global reference to the listener, and
lives until its last holder drops it: the `Handle`, or the link of a render thread that
outlived the `Handle` (#178, `docs/native-internal.md`).
JNI types come from a HOST translate-c of NDK `jni.h` (it includes only `stdarg.h` and
`stdint.h`; verified to translate: 1298 lines) added as module `jni_c`; `ANativeWindow_fromSurface`
and `__android_log_write` are declared `extern`.

Also `Java_io_github_yhzion_velo_TailnetNative_*` (`sys/tailnet.zig`),
`Java_io_github_yhzion_velo_SshNative_{init,questions,answer,setIdentities,generateKey,decryptKey,installKeyForLogin,remembered,forgetSocket,forget,setRoute}`
(`sys/ssh.zig`; Kotlin `object SshNative` in `io.github.yhzion.velo`),
`Java_io_github_yhzion_velo_core_VeloCore_{questionPollMs,firstDialWaits,dialsWhenSshReady,reconnectingSince}`
(`rex/SshQuestionPoll.zig`; on Kotlin `object VeloCore`, and they need no core),
`Java_io_github_yhzion_velo_core_VeloCore_qrCodes` (`net/QrCode.zig`; on Kotlin `object VeloCore`, no core),
`Java_io_github_yhzion_velo_core_VeloCore_hostLinks` (`rex/HostLinks.zig`; on Kotlin `object VeloCore`, no core),
`Java_io_github_yhzion_velo_core_VeloCore_keptFolds` (`sidebar/Folds.zig`; on Kotlin `object VeloCore`, and it needs no core),
`Java_io_github_yhzion_velo_core_VeloCore_fullPath` (`rex/model.zig`, #1335; on Kotlin `object VeloCore`, and it needs no core),
`Java_io_github_yhzion_velo_core_VeloCore_tabSwipe` (`sidebar/TabSwipe.zig`; on Kotlin `object VeloCore`, and it needs no core),
`Java_io_github_yhzion_velo_core_VeloCore_arrowStick` (`input/ArrowStick.zig`; on Kotlin `object VeloCore`, and it
needs no core),
`Java_io_github_yhzion_velo_core_VeloCore_{modifierTap,modifierUsed,modifierIntervened,modifierOnly}` (`input/ModifierLock.zig`; on
Kotlin `object VeloCore`, and they need no core),
`Java_io_github_yhzion_velo_RailNative_{effectiveOnLeft,flip,activeAction,shownAction,unselectable,savesPick,enter,tapNew,tapStep,tapFree,shakeSensor,shakeStart,shakeRotate,shakeStop}`
(`input/RailSide.zig`, `input/DoubleTap.zig`, `sys/shake.zig`; Kotlin `object RailNative` in `io.github.yhzion.velo`),
`Java_io_github_yhzion_velo_SidebarNative_{remoteTap,emptyRow}` (`sidebar/RemoteTap.zig`; Kotlin
`object SidebarNative` in `io.github.yhzion.velo`),
`Java_io_github_yhzion_velo_GlobalTabsNative_{order,feel,cardWants,cardFace,cardLook}` (`rex/GlobalTabs.zig`; Kotlin
`object GlobalTabsNative` in `io.github.yhzion.velo`),
`Java_io_github_yhzion_velo_FloatMoveNative_{drag,place,step,settle}` (`rex/FloatMove.zig`; Kotlin
`object FloatMoveNative` in `io.github.yhzion.velo`),
`Java_io_github_yhzion_velo_FloatResizeNative_{least,drag,stop,step}` (`rex/FloatResize.zig`; Kotlin
`object FloatResizeNative` in `io.github.yhzion.velo`),
`Java_io_github_yhzion_velo_EndPullNative_{wheel,row}` (`rex/EndPull.zig`; Kotlin
`object EndPullNative` in `io.github.yhzion.velo`),
`Java_io_github_yhzion_velo_RemoteIconNative_{count,id,label,parse,gridRows,gridColumns,gridRow,gridColumn}` (`sidebar/RemoteIcon.zig`;
Kotlin `object RemoteIconNative` in `io.github.yhzion.velo`),
`Java_io_github_yhzion_velo_ReorderNative_{step,before,moved,slot,within,scrollArmed,autoScroll,liftable,keepInView}`
(`sidebar/Reorder.zig`; Kotlin `object ReorderNative` in `io.github.yhzion.velo`), and
`Java_io_github_yhzion_velo_KeyLayoutNative_{usesGrid,group,dropTarget,rowMove,rowInsert,rowToggle,rowRemove,rowStep,keepArmed,grid,gridMove,gridPlace,gridToggle,gridRemove,gridStep}`
(`input/KeyLayout.zig`; Kotlin `object KeyLayoutNative` in `io.github.yhzion.velo`),
`Java_io_github_yhzion_velo_KeyStrokeNative_step` (`input/KeyStroke.zig`; Kotlin `object KeyStrokeNative`),
`Java_io_github_yhzion_velo_KeyFeelNative_feel` (`input/KeyFeel.zig`; Kotlin `object KeyFeelNative`),
`Java_io_github_yhzion_velo_TypingFeelNative_{group,tap,tapMillis}`
(`input/TypingFeel.zig`; Kotlin `object TypingFeelNative`), and `Java_io_github_yhzion_velo_KeySoundNative_{audible,previewLingerMillis,family,volume,setFamily,setVolume,preview,voice,open,close,play,tick,judgedWithinMillis,state,frames,voices,report}`
(`audio/KeyStream.zig`, `audio/KeyGate.zig`, `input/KeySound.zig`; Kotlin `object KeySoundNative`). The build's
version script exports the prefixes of these objects, the key sounds' (`KeySoundNative`) and `JNI_OnLoad` only.

The RailNative functions that take no JNIEnv (all but the four `shake*`) are in `jni_rail.zig`,
which `jni.zig` references in a `comptime` block so the library exports them. They spell JNI's
types as plain Zig ones (`jint` i32, `jlong` i64, `jfloat` f32, `jboolean` u8, `?*anyopaque` for
the unused `JNIEnv*` and `jclass`), and `jni.zig` checks at compile time that these have jni.h's
sizes and signs. That way `tests.zig` (test-core, which needs no NDK) reaches the file and calls
the exported functions as the VM does: every code, and `tapStep`'s thresholds each on its own
edge, so arguments swapped inside a Zig function fail a test. test-jni's root (`sys/test_jni.zig`)
cannot reach `input/`. The Kotlin side is checked apart: the JVM test `RailNativeSignatureTest`
compares each `external fun` of `RailNative` (its JNI types from the compiled class, its
parameter names from the source) with the `export fn` in `jni_rail.zig` and `jni.zig`, in order,
with the return type; and the app calls each function whose values share a type with named
arguments, so the compiler keeps each value in its place.

## `sys/shake.zig` (the shake that moves the rail)

The NDK sensor queue read on a thread of the core (#301), so the samples (50 a second) never
reach the JVM. NDK calls are `extern "android"` (sensor.h, looper.h); `ASensorEvent` is declared
with its 104-byte layout checked at compile time. One thread at most, for the process:

- Sensor: `TYPE_LINEAR_ACCELERATION` (10), else `TYPE_ACCELEROMETER` (1) through
  `GravityFilter`, from `ASensorManager_getInstanceForPackage` with the process name of
  `/proc/self/cmdline` (null, the caller's UID, when it cannot be read).
- `start(env, listener, rotation)`: stops a running thread, then spawns `velo-shake`, which
  `ALooper_prepare(ALLOW_NON_CALLBACKS)`s, creates the queue with ident 1, turns the sensor on at
  20 ms with no batching in one call (`ASensorEventQueue_registerSensor`), and acquires its
  looper; `start` waits for that and returns
  whether the sensor is on. The thread waits in `ALooper_pollOnce(-1)`, reads batches of 16 with
  `ASensorEventQueue_getEvents`, and calls the listener's `onShake()` (attached with
  `jni.attach`) for each sample `Detector.offer` completes.
- `rotate(rotation)`: an atomic the thread reads per batch. `stop(env)`: sets the stop flag,
  `ALooper_wake`s the looper, joins, releases the looper and drops the listener's global ref.
- Pure parts, host-tested in the file (`tests.zig`): `choose`, `rotationOf`, `packageOf`, and
  `Feel.sample` (gravity out in device axes, then `toScreen`, then `Detector.offer`).

JNI (`RailNative`): `shakeSensor(): Int` (0 none, 1 linear acceleration, 2 accelerometer; any
thread, and `ui.NativeRailShake.askSensor` calls it on a thread of its own at start-up),
`shakeStart(listener: ui.RailShakeListener, rotation: Int): Boolean`, `shakeRotate(rotation: Int)`,
`shakeStop()`. The app reaches them through `ui.RailShakeSource` (`ui.NativeRailShake`, which
posts each shake to the main thread and drops one posted before a stop); a JVM test passes its own.

## `sys/Dots.zig` (the live caption's working dots)

The three working dots at the end of the live caption, drawn by the core (#1253) on a surface
Kotlin hands over, so hwui, the app's main thread and RenderThread are not woken while a program
works. Kotlin keeps the dots of the sidebar's rows and the overview's cards, which draw into the
window (`ui/TabMarks.kt`).

- A `Drawer` is one surface: a thread (`velo-dots`) with its own EGL context (`Gl`), a frame at
  once and one every `step_ms` by the monotonic clock, until `stop` signals it or the window takes
  no frame (a surface that is gone returns from the swap at once). The thread gives the window's
  reference up last; `stop` joins it, so nothing is drawn on the surface after it returns.
- The frame: the surface's own size (`eglQuerySurface`), each dot as high as the surface and as
  far from its neighbours as the others, a pixel covered by its distance from the centre over one
  pixel (as Skia's antialiasing covers it), the accent over the backdrop at `frame`'s alphas, mixed
  as the values are stored (as the canvas mixed them before).
- Pure parts, host-tested in the file (`tests.zig`): `phase`, `alpha` (`workingDotAlpha`),
  `place`, `frame` (the alphas rounded to 8 bits, as `Paint.setAlpha` takes them) and
  `packColours`. The EGL and GLES declarations are `term/gl.zig`, taken through `pane`.

JNI (`DotsNative`): `start(surface: Surface, stepMs: Int, intervalMs: Int, accentArgb: Int,
backdropArgb: Int): Long`, `colours(handle: Long, accentArgb: Int, backdropArgb: Int)`,
`stop(handle: Long)`. Kotlin gives the two times (`DotStepMs`, `DotIntervalMs`), and the surface's
reference crosses to the core at `start`. `DotsNativeInstrumentation` reads on a device what the
core draws on a surface it can read back (an `ImageReader`'s).

## `sys/ssh.zig` (the app's SSH pool)

Package rexssh in `libtailscale.so` (`native/tailscale/ssh.go`), one pool per process,
loaded with `dlopen` on first use (the library `sys/tailnet.zig` loads). Every core gets
`dialer()`: `rexssh_dial(sd, locator, 0, …)` with the tailnet node's handle while it is
Running (`tailnet.runningNode()`), else -1, and no time limit of the core's own (a
question waits for the user as long as its dialog is up; the pool bounds every other wait
itself, below). `explain(gpa, rc, json, failed_init, problem)` is the pure mapping of a
failed dial, host-tested in the same file;
`failed_init` is what the last `SshNative.init` left (`initDone`: any result but 0 and
`EEXIST` is a failure):

| `rexssh_dial` | Error | Problem code |
|---|---|---|
| -1 with JSON | `SshDialFailed` | the JSON's code, sentence, fix |
| -1 without readable JSON | `SshDialFailed` | `unreachable`, "The SSH connection failed." |
| `EPERM` (no `SshNative.init` yet) | `SshNotReady` | `ssh_not_ready`, "SSH is still starting on this phone. Try again in a moment." |
| `EPERM` after an init that failed | `SshUnavailable` | `ssh_unavailable`, "SSH couldn't start on this phone. Restart Velo to try again." |
| other errno | `SshDialFailed` | `internal`, "The phone could not open the SSH connection (error N)." |
| library or symbol missing | `SshUnavailable` | `ssh_unavailable`, "SSH needs the app's native library." |

The waits of a login are the pool's own (`native/tailscale/rexssh/pool.go`), and the core
adds none:

- The TCP connect, the banner and the key exchange end within `connectTimeout`, 10 s, and
  never get less than `handshakeFloor`, 5 s. What follows the host key question, the rest of
  the key exchange and the first method, waits `loginStepTimeout` (below): the host key
  question is no hold of the person's, so it does not start the longer wait.
- A question has no time of its own (#786): the host key's, a password's and a prompt's wait
  for the user until answered or declined, and end when the app closes the login (`Forget`:
  a Disconnect, a removed remote). A Retry question is withdrawn when its connection ended.
- After a password or a prompt the login waits `afterQuestionTimeout`, 5 minutes, for the
  host, and so does it at two places where a host holds a login without asking anything: the
  method after the keys (pam_duo's push sends nothing in its first keyboard-interactive round
  until the person approves) and after a banner, before any answer (Tailscale's check mode
  sends its link so and then blocks on the approval; a regular sshd's Banner counts too, and a
  host that sends one and then stalls is waited for). The key stage itself keeps the short wait.
- The key stage keeps `loginStepTimeout`, 45 s (OpenSSH's `ServerAliveInterval ×
  ServerAliveCountMax`): nothing is asked while the keys go out. A stream's channel open
  has `channelTimeout`, 30 s.
- A login that gives up at `afterQuestionTimeout` ends as `answer_stalled`, which the core
  does not retry: a second login would send the answer, and a second push or link with it. So
  do a login that held the login after its own banner and one that waited for the first round
  of the method after the keys. The remote shows the pool's sentence with Reconnect, and the
  login that follows asks its password and prompt questions with `after_stall`, so Kotlin
  asks the user instead of sending a saved password. A host that went silent without saying
  anything, after its key or during the keys, ends as `closed_before_login`, which the core
  retries (the network may have gone away).
- A login reached through jump hosts (`native/tailscale/rexssh/route.go`, #887) gives each
  hop's TCP connect, handshake and each `direct-tcpip` channel the same times. A hop's login
  asks its questions under the hop's own login, and its failure keeps its code with a sentence
  that names the jump host; a hop that refuses the channel to the next one, or leaves it
  unanswered, is `unreachable`.
- A login whose route carries a SOCKS5 or HTTP CONNECT proxy (`native/tailscale/rexssh/proxy.go`,
  #888) dials its first connection (the target, or the first jump host when jumps are also set)
  through the proxy, resolving the target hostname on the proxy. When the proxy authenticates,
  the pool asks `proxy_password` (never stored on disk) and keeps an accepted password in memory
  until the login connects, is forgotten, changes route, or fails auth so retries and other logins
  sharing the proxy do not re-prompt; unreachable, timed-out or CONNECT-refusing proxies fail with
  `unreachable`, refused auth (or a SOCKS5 password over 255 bytes) with `password_refused`, and a
  malformed proxy in the stored route fails with `malformed`.

JNI (`SshNative`): `init(stateDir): Int`, `questions(): String?`, `answer(id: Long,
answer: String, ok: Boolean): Boolean`, `setIdentities(pems: Array<String>): Int` (in
offer order, phone key first; the JNI writes the JSON array `rexssh_set_identities` takes,
`identitiesJson`; a key that does not parse is left out and the others set, as OpenSSH skips
a bad identity, and the result is then 1000+N, N the place of the first left out),
`generateKey(comment): Array<String>?` (`[pem, publicLine]`),
`decryptKey(pem, passphrase: String?, pemOut: Array<String?>): Int`, `installKeyForLogin(locator, loginId: Long,
publicLine, timeoutMs): Int` (only on the live handshake that issued the answered password question; never redials), `remembered(locator): String?` (`{"socket","refused_until"}`),
`forgetSocket(locator): Int`, `forget(locator): Int`, `setRoute(locator, json: String): Int` (the jump hosts and proxy a
login is reached through, as the app's record `{"jumps": [...], "proxy": ...}` has them; "" its own address, #887, #888).
An Int is 0, an errno value of
`ssh.go`, -1 without the pool, or 1000+N from `setIdentities`; a string argument that is null or holds U+0000 is
`EINVAL`, one there was no memory for `ENOMEM` (`sys/jni.zig` `CText`, host-tested against a
fake JNIEnv in `sys/test_jni.zig`). Copies of keys, passphrases and passwords are zeroed
after use: `CText` for the arguments, `newSecretString` for the private keys handed back
(`generateKey`, `decryptKey`), whose UTF-16 copy is never reallocated and is zeroed before
it is freed.

## `rex/SshQuestionPoll.zig` (when the SSH pool's questions are read)

The rules for reading the pool's question queue (#580), and for a remote's first dial that
waits for the app's node or the pool. Pure decisions, no I/O and no clock; tests in the file
(`zig build test -Dtest-filter=SshQuestionPoll`). Kotlin keeps the timer and the calls
(`AppController.pollSshQuestions`, the thin wrappers in `SshQuestions.kt`).

- `pollMs(remotes, asking, now)`: 300 ms while the user is asking or an SSH login dials for
  the first time (`idle`, `connecting`), and for 30 s after one entered `reconnecting`; 5 s
  while SSH logins only fail and retry; no read when every SSH login is connected, stopped
  until Reconnect, or waiting to start. The app asks again when a first dial's wait ends
  (#569, `HostConnection.dial`).
- `firstDialWaits(ssh, node_starting, ssh_ready)`, `dialsWhenSshReady(ssh, node_starting)`,
  `reconnectingSince(previous, status, now)`.

JNI (`VeloCore`, `wire`): a remote crosses as one Int (its status's code in the low three
bits: other 0, idle 1, connecting 2, connected 3, reconnecting 4; then ssh 8, stopped 16,
waiting 32) and the Long time it entered `reconnecting`. A time below 0 is none; the poll
comes back 0 for no read. `questionPollMs` reads the arrays 16 remotes at a time onto the
stack (`Poll.add`), with no allocation: the timer asks every 300 ms while a login dials.
Kotlin's side of the values (`SshPollWire`) is held to this file by
`SshQuestionPollSignatureTest`.

## `net/QrCode.zig` (what a scanned QR code holds)

The pairing screens' scanner asks it before an address is normalised (#659, `RemoteAddressInput.scan`).
`kind(code)`: an `https://` address `Endpoint.parse` accepts (the code of `rex server tailscale pair`);
a pairing link, `rex://pair?…` (Rex for Mac's "Pair from Another Device", `server.pairing.open`);
an install link, any `http(s)://` page on `apps.apple.com` or `itunes.apple.com`, also written with
the root's trailing dot (Rex's App Store code); otherwise other. Spaces around a code, and the
letter case of its scheme and host, do not count. `pick(codes)` takes one camera frame: the first
address, else a pairing link's refusal, else an install link's, else the plain one. `qrCodes`
returns the address's index, or -1 (no address), -2 (App Store code), -3 (pairing link); Kotlin's
`QrRefusal` has the sentences. A `rex://` link from another app or a tap in a terminal is asked
about here too (`isPairingLink`, #1329), so that both know the same pairing links. Tests in the file (`zig build test -Dtest-filter=QrCode`); the JVM
tests' `ShadowVeloCore` answers only the frames of its `stand_in` rows, which those tests check
against the rule.

## `rex/HostLinks.zig` (the links in a host's login message)

A host may write a message while its SSH login waits, such as the page where the person approves
it. The dialog that shows it asks `hostLinks(message)` which parts of it may be tapped (#1328).
`find` lists the URLs that `term/Links.zig` finds in the text (`nextUrl`) and keeps the ones
`UrlOpen.read` calls a web link: `http` and `https`, no user name before the host, no loopback, no
host beyond ASCII. An address that goes on after its last link character is no link, as a tap would
open only a part of it (`isCut`): one before "…" (`hostNoticeText` ends a long message with it), before
a letter with a mark, a Greek or a Cyrillic one (`/café`), before other text beyond ASCII whose word
holds a mark of an address or an ASCII letter or digit, and before an ASCII mark that a letter, a digit
or `/` follows (`/a|b`). Korean written right after an address (`https://example.org에서`) leaves it a
link. The result is a list of Ints: the place of the link that the Open button opens, or -1, then each link's
start and end in UTF-16 units. Open is for a message whose only `https` address is a link. Tests in
the file (`zig build test -Dtest-filter=HostLinks`); the JVM tests' `ShadowVeloCore` answers only
the messages of its `stand_in` rows, which those tests check against the rule.

## `net/LocalNet.zig` (a remote on the phone's local network)

Android 17 stops an app's traffic to the phone's own local network until the
person allows it (`ACCESS_LOCAL_NETWORK`, in the nearby-devices group), and a
TCP connection that waits for the leave only times out (#716). The rule follows
what Android gates, read from its Connectivity module
(`ConnectivityService.updateLocalNetworkAddresses`): per network, the subnets of
the network's own addresses that lie in 10/8, 172.16/12, 192.168/16, 169.254/16
or 100.64/10, every on-link IPv6 subnet, and multicast and broadcast. Android's
local network leaves VPN connections out (the developer page "Local network
definition"), so the app hands over no VPN's own subnet, however wide its prefix
(`localSubnets` in `LocalNetwork.kt`). A private address the phone reaches
through another VPN, on its route or on its own subnet, is on none of the
phone's local subnets, so it is reached without the leave (#995), and so is a
`.local` name the network's DNS server answers for.

`LocalNet.lookupName` names what the app looks up first: a name ending in
`.local`, or a number written another way than an IP address. `LocalNet.local`
judges the remote's address, or the addresses its name resolved to, against the
phone's subnets (`address/length`, one a line). A `.local` name nothing answers
for waits: that is one mDNS would find, which Android stops too. The loopback, a
Unix socket, any other name and every public address are not local. Tests in
the file (`zig build test -Dtest-filter=LocalNet`), remotes behind another VPN
among them.

`VeloCore.localNetworkLookup` and `VeloCore.localNetwork` answer through JNI,
`NativeLocalNetworkRules` wraps them, and `LocalNetworkAccess` reads the
permission beside them, on Android 17 and later only. Without the leave it reads
the phone's networks' link addresses and looks the name up on its own thread
(`SystemNetworks`, five seconds at most for a lookup), and answers on the main
thread. `HostConnection.dial` asks `CoreEnv.localNetwork` first and dials on the
answer to its last check: a remote that waits takes the status `local_network`,
which every surface reads as "Local network access is off"
(`ConnectionPhase.LocalNetwork`) with no Reconnect, and which `apply` keeps over
the core's own status while the remote waits. The empty pane area and the
pairing screen say why and offer "Allow Local Access" (the system's question)
and, once it was asked, "Open Settings". `AppController.localNetworkAnswered`
dials what waited when the leave is given, as it does when the app is back on
the phone.

## `sys/tailnet.zig` (the app's Tailscale node)

One node per process, shared by every core: libtailscale (tsnet as a C library) at the
commit pinned in `native/tailscale/go.mod`, built by `native/tailscale/build.sh` (Gradle
tasks `tailscale_<abi>`, output `app/build/tailscale/jniLibs`, not committed) together with
`native/tailscale/android.go` (an interface getter, since Android denies apps
`net.Interfaces`, and `tailscale_setenv`). `libvelocore` loads it with `dlopen` on the
first start. For a custom origin, `start(dir, hostname, controlUrl, logoutOnly, sendLogs)` calls
`tailscale_set_control_url` before starting. Kotlin reuses the same state directory for every
start, clearing its previous identity before a different origin can use it. The adapter
sets the node's environment (`NodeEnv.apply`, through `tailscale_setenv`), then calls
`tailscale_start` and returns; there is no `tailscale_up` thread. At every start it sets
`TS_LOGS_DIR=dir` and `TS_USE_CACHED_NETMAP=false`. `TS_NO_LOGS_NO_SUPPORT=true` it sets only
while `sendLogs` is false, the person's switch "Send logs to Tailscale" being off: the node
then sends nothing to Tailscale, and a tailnet with network flow logging turned on turns it
away. With the switch on it sets the variable empty instead, which the pinned tailscale.com
reads as none (`envknob.Bool`), so the node sends its logs and joins that tailnet. The
environment is the library's for the life of the process, which is why a start with the
switch on sets the variable too, and does not leave it: without it, a node that ran with the
switch off would keep sending none until the process ended.
Without the cached network map the backend says Running only once
the control plane has sent the map. With a cached map the backend could report Running too
early and let a dial leave through the system network. The node's log and process stderr go to logcat
(`velocore`, `tailscale: …`). Every core gets `dialer()`: while the backend is Running (by a
status at most 5 s old, read again when older), `Conn` dials the locator's host and port (IPv6 in brackets) with
`tailscale_dial_timeout` (10 s at most, or the time the connection's bound leaves the dial:
`Conn.dial_timeout_ms`) and uses the returned socket; otherwise the system
network. The sweep (`Tailnet.rexOn`) asks each online peer for `/llms.txt` on 443 and, when
that did not answer with Rex's protocol reference, on 7297 (`candidatePorts`), within one
budget per peer. JNI:
`Java_io_github_yhzion_velo_TailnetNative_{start,stop,logout,statusJson,lockStatusJson,get200,candidatePorts}`
(`app/…/Tailnet.kt`).
A confirmed logout uses the enabled node or starts the saved node in logout-only mode. That
mode permits status and logout, never ordinary dials, SSH or discovery GETs. Both paths wait
for evidence of a control map: Running, NeedsMachineAuth, or Stopped with the required-logging
health warning (not a generic Stopped status). Only then do they call `tailscale_logout`.
If the switch changes during logout, a later confirmation for that login waits for the result:
success satisfies it without another temporary start; failure permits a retry.
The pinned tsnet FileStore replaces `tailscaled.state` atomically. Before calling logout,
Velo copies one open revision to a private file in the same directory, syncs it, and renames
it to the checkpoint. This needs no hard-link permission. If publication fails, Velo makes no
logout call. After closing the node it discards the checkpoint on success or restores it by
rename on failure. An interrupted staging copy is discarded, never restored.
A leftover checkpoint is recovered before the next start for that origin. Only success releases
the matching login. The switch stays as it was.

### Android pane notifications

Open a pane's menu and choose **Pane notifications…**. **Needs your response**
and **Work completed** are independent switches, both initially off. Android 13
and later ask for notification permission on enable. The pane keeps its switches
if permission is denied. The menu links to Android settings when the app or its
notification channel is blocked.

The phone saves the remote row ID, session ID, window ID and block ID. Each host
filters its existing control stream for subscribed terminals, including inactive
splits and parked hosts. The filter reads individual program status records so
a blocked child cannot hide a different child's completion. On subscription and
after reconnect, the phone reads current records once as a silent baseline.
The core sends the baseline and any live reports received during the read together.
Matching records in the baseline retain their place in the live event sequence.
Before delivering live reports, the core verifies the saved tab against the session view. A missing or
outdated view triggers a location check, including on parked hosts. These checks
use the control connection without opening a terminal stream. The phone posts
only live transitions into enabled states. [Rex terminal events](https://www.superlogical.com/rex/docs/reference/events#terminal-events)

The process can post while the app is in the background or the screen is locked
if its control socket still receives events. Lock-screen visibility follows
Android settings. Tailnet's blocked-network callback pauses discovery while
Android withholds network access. The app has no cloud relay or background
service. Finishing the task releases the cores. Process death, suspension,
network restrictions and a disconnected socket can lose transitions. Reconnect
restores the subscriptions and processes future live reports.

A notification opens its saved remote and waits for the exact session, tab and
focused pane. When the view identifies it in a minimized layer, the app restores
that layer before focusing the target. If the pane was removed or the connection
cannot show it, the user can return to the workspace explicitly. A disconnect
keeps an open Compose draft visible and read-only. A focus change from another
client blocks input to the other pane. Tapping a notification during composition
defers navigation until the user sends or closes the original draft.

A row of the sidebar's Activity list opens the pane that reported (#642) through
the same steps (`PaneOpen.open`): it selects the tab, restores or unzooms as the
view needs, and focuses that pane. A pane that left its tab only selects the tab.
