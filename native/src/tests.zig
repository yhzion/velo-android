//! Root of the host unit tests for net/, rex/ and input/ (`zig build test`). It lives in src/
//! so that rex/Core.zig can reach ../net: a module only imports files below the
//! directory of its root file. term/ has its own root (term/test_pane.zig).
test {
    _ = @import("net/test_net.zig");
    _ = @import("net/test_endpoint.zig");
    _ = @import("net/test_tls.zig");
    // Its own tests: an import from Conn.zig alone does not run them.
    _ = @import("net/TlsClient.zig");
    _ = @import("rex/test_model.zig");
    _ = @import("rex/test_core.zig");
    _ = @import("rex/Download.zig");
    // Its own tests: an import from Core.zig alone does not run them.
    _ = @import("rex/TabMetadata.zig");
    // Its pure part only: the rest needs the Android library.
    _ = @import("sys/ssh.zig");
    // Its pure part only: the node needs the Android library.
    _ = @import("sys/tailnet.zig");
    _ = @import("rex/Tunnel.zig");
    _ = @import("input/RailSide.zig");
    _ = @import("input/DoubleTap.zig");
    // Pure horizontal shake detection and gravity filtering for the Dynamic rail (#301).
    _ = @import("input/RailShake.zig");
    // Its pure part only: the sensor thread needs the Android library.
    _ = @import("sys/shake.zig");
}
