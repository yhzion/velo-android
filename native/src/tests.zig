//! Root of the host unit tests for net/, rex/, input/ and jni_rail.zig (`zig build test`). It lives in src/
//! so that rex/Core.zig can reach ../net: a module only imports files below the
//! directory of its root file. term/ has its own root (term/test_pane.zig).
test {
    _ = @import("net/Ports.zig");
    _ = @import("net/test_net.zig");
    _ = @import("net/test_reach.zig");
    _ = @import("net/test_endpoint.zig");
    // What a scanned QR code holds: an address, a pairing link or an install link (#659).
    _ = @import("net/QrCode.zig");
    // Whether a remote's address is on the phone's own local network (#716).
    _ = @import("net/LocalNet.zig");
    // An account in an https or http address, on every connection (#641).
    _ = @import("net/test_account.zig");
    _ = @import("net/test_tls.zig");
    // Its own tests: an import from Conn.zig alone does not run them.
    _ = @import("net/TlsClient.zig");
    // Its own tests: a name resolved within a deadline (#632).
    _ = @import("net/Lookup.zig");
    _ = @import("rex/test_model.zig");
    // Reconnect tokens by the address that issued each (#632).
    _ = @import("rex/Tokens.zig");
    _ = @import("rex/test_core.zig");
    _ = @import("rex/test_size_rules.zig");
    _ = @import("rex/test_theme_rules.zig");
    _ = @import("rex/Download.zig");
    _ = @import("rex/Blocks.zig");
    // Its own tests: what the pane menu offers of a block (#1388).
    _ = @import("rex/BlockActions.zig");
    _ = @import("rex/RowMenu.zig");
    // An archive into a shell's folder: the archive check, the fs stream, the helper and its answers (#1057).
    _ = @import("rex/ShellUpload.zig");
    // Its own tests: an import from Core.zig alone does not run them.
    _ = @import("rex/TabMetadata.zig");
    // Its own tests: the rule Balance Splits sends.
    _ = @import("rex/Balance.zig");
    // Where a floating layer may be moved to, and the places it snaps to (#567).
    _ = @import("rex/FloatMove.zig");
    // How small and how large a floating layer may get, and the lines its edge snaps to (#571).
    _ = @import("rex/FloatResize.zig");
    // Its pure part only: the rest needs the Android library.
    _ = @import("sys/ssh.zig");
    // When the SSH pool's questions are read, and when a first dial waits (#580).
    _ = @import("rex/SshQuestionPoll.zig");
    _ = @import("rex/PaneOpen.zig");
    // The web links in a message a host wrote while its login waits (#1328).
    _ = @import("rex/HostLinks.zig");
    // The reply rules of a pane notification, its buttons and keys (#303).
    _ = @import("rex/PaneReply.zig");
    _ = @import("rex/HeldInput.zig");
    // The geometry of a pane's move: a tab's pane rectangles, and where a drop lands (#780).
    _ = @import("rex/PaneMove.zig");
    // Its pure part only: the node needs the Android library.
    _ = @import("sys/tailnet.zig");
    _ = @import("rex/Tunnel.zig");
    _ = @import("input/RailSide.zig");
    _ = @import("input/DoubleTap.zig");
    // The RailNative functions that take no JNIEnv, called as the VM calls them. They are here,
    // not in test-jni (sys/test_jni.zig): that root sits in sys/ and cannot reach input/, and they
    // need no `jni_c`, so they are tested without the NDK too.
    _ = @import("jni_rail.zig");
    // Pure horizontal shake detection and gravity filtering for the Dynamic rail (#301).
    _ = @import("input/RailShake.zig");
    // Its pure part only: the sensor thread needs the Android library.
    _ = @import("sys/shake.zig");
    // Its pure part only: the drawing needs EGL. The live caption's working dots (#1253).
    _ = @import("sys/Dots.zig");
    // The key lift's boost finds its NDK functions with dlsym, so it is tested without the library too (#419).
    _ = @import("sys/KeyBoost.zig");
    // The sidebar's remote row rules (#314, #315).
    _ = @import("sidebar/RemoteTap.zig");
    _ = @import("sidebar/RemoteIcon.zig");
    _ = @import("sidebar/Reorder.zig");
    // The sidebar's folds Velo keeps, and the ones it forgets (#668).
    _ = @import("sidebar/Folds.zig");
    // A tab row's swipe: show Rename and Close, hide them, or close the tab (#662).
    _ = @import("sidebar/TabSwipe.zig");
    // The key bar's two layouts and every edit to them (#379).
    _ = @import("input/KeyLayout.zig");
    // Key sounds: the synthesizer and the mixer that plays its voices (#385).
    _ = @import("audio/KeySynth.zig");
    _ = @import("audio/KeyMixer.zig");
    // Which feel each touch of the key bar and each moment of its editor gets (#384).
    _ = @import("input/KeyFeel.zig");
    // What happened to a key: the one source of its moments for every sense (#384).
    _ = @import("input/KeyStroke.zig");
    // Key sounds: the way to the audio callback and what it runs, the rule for when they sound,
    // and the pure part of the output stream (the stream itself needs libaaudio) (#385).
    _ = @import("audio/KeyQueue.zig");
    _ = @import("audio/KeyPlayer.zig");
    _ = @import("audio/KeyGate.zig");
    _ = @import("audio/KeyStream.zig");
    // Which sound each moment of a key's stroke makes (#385).
    _ = @import("input/KeySound.zig");
    // What the Typing group of the Keyboard settings shows and answers with (#402).
    _ = @import("input/TypingFeel.zig");
    // When each sense of a key's moment starts: the face, the vibration and the sound together (#386).
    _ = @import("input/KeyOnset.zig");
    // The key bar's Arrows key: one key for the four arrows, held like a joystick (#669).
    _ = @import("input/ArrowStick.zig");
    // The key bar's modifiers: armed for the next key, or locked by a double tap (#654).
    _ = @import("input/ModifierLock.zig");
    // One order of every tab of every connected remote, and the feel between two places (#507).
    _ = @import("rex/GlobalTabs.zig");
    // A pull past an end: felt once, felt again after coming back (#524).
    _ = @import("rex/EndPull.zig");
    // A home-screen shortcut's address and what opening it does next (#545).
    _ = @import("rex/Shortcut.zig");
    // Whether a remote's Rex server is older than the latest Stable (#620).
    _ = @import("rex/ServerVersion.zig");
    // Which links a Rex user may open on the phone, and what each request is answered (#546).
    _ = @import("rex/UrlOpen.zig");
    // The other actions Rex users ask of the phone, and the list the client declares (#803).
    _ = @import("rex/Actions.zig");
    _ = @import("rex/test_terminal_alert.zig");
}
