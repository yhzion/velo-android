# JNI entry points and callbacks are looked up by name from the Zig core.
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.core.VeloCore {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.TailnetNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.SshNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.RailNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.SidebarNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.RemoteIconNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.ReorderNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.KeyLayoutNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.KeyBoostNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.KeyFeelNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.KeyStrokeNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.KeySoundNative {
    native <methods>;
}
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.TypingFeelNative {
    native <methods>;
}
-keep interface io.github.yhzion.velo.core.CoreListener { <methods>; }
-keepclassmembers class * implements io.github.yhzion.velo.core.CoreListener {
    public void onState(long, boolean, java.lang.String);
    public void onPaneReport(java.lang.String);
    public void onPaneWrite(java.lang.String, java.lang.String, java.lang.String);
    public void onPaneScreen(java.lang.String, java.lang.String);
    public boolean onUrlOpen(java.lang.String);
    public boolean onAction(java.lang.String);
    public void onReconnectToken(java.lang.String, java.lang.String);
    public byte[] rasterizeGlyph(byte[], boolean, boolean, int, int, int);
    public void onPaneScrolled(java.lang.String, boolean);
}
-keep interface io.github.yhzion.velo.ui.RailShakeListener { <methods>; }
-keepclassmembers class * implements io.github.yhzion.velo.ui.RailShakeListener {
    public void onShake();
}
# One order of every tab (#507): GlobalTabsNative entry points are looked up by name.
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.GlobalTabsNative {
    native <methods>;
}
# A session or a tab from a home-screen shortcut (#545): ShortcutNative entry points are looked up by name.
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.ShortcutNative {
    native <methods>;
}
# A remote's server version (#620): ServerVersionNative entry points are looked up by name.
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.ServerVersionNative {
    native <methods>;
}
# Opening a pane from its notification (#603): PaneOpenNative entry points are looked up by name.
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.PaneOpenNative {
    native <methods>;
}
# The pane's reply buttons (#303): PaneReplyNative entry points are looked up by name.
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.PaneReplyNative {
    native <methods>;
}
# Moving a floating pane (#567): FloatMoveNative entry points are looked up by name.
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.FloatMoveNative {
    native <methods>;
}
# Resizing a floating pane (#571): FloatResizeNative entry points are looked up by name.
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.FloatResizeNative {
    native <methods>;
}
# A pull past an end (#524): EndPullNative entry points are looked up by name.
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.EndPullNative {
    native <methods>;
}
# The geometry of a pane's move (#780): PaneMoveNative entry points are looked up by name.
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.PaneMoveNative {
    native <methods>;
}
# The live caption's working dots (#1253): DotsNative entry points are looked up by name.
-keepclasseswithmembernames,includedescriptorclasses class io.github.yhzion.velo.DotsNative {
    native <methods>;
}
