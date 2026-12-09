# Terminal fonts

Velo defaults to stock JetBrains Mono and uses D2Coding for Hangul. It also bundles OpenMono, OpenMono Nerd and Iosevka. OpenMono Nerd has the Nerd Font icons, one cell each. OpenMono and Iosevka draw many symbols two cells wide, and the rasterizer fits each into one cell, so it appears at half size unless the color emoji font draws it. In Iosevka 1,392 glyphs are two cells wide, among them all its arrows, the em dash, the ellipsis, 94 of its 96 geometric shapes, 95 of its 102 Dingbats (the check marks ✓ ✔ ✗ ✘ among them), 46 of its 85 Miscellaneous Symbols (the stars ★ ☆ among them), 86 of its 217 Miscellaneous Technical symbols (⏺ ⏵ ⎇ ⌘ ⏎ among them) and all 160 Enclosed Alphanumerics (① ② ⑴), while box drawing and block elements stay one cell wide. Iosevka is upstream's Default-spacing build; the Terminal variant upstream also publishes, which it describes as the one for terminal use, keeps only 23 glyphs two cells wide, all long arrows. Basic Powerline symbols work in every bundled font. On upgrade, a saved JetBrains Mono choice switches to the stock font; a saved Jetendard choice uses D2Coding.

Tab and session titles in the sidebar (tab rows, Activity rows and session headers), in the overview (card names and the session strip) and in the caption under the panes draw Nerd Font icons, such as the one in omp's title, with OpenMono Nerd whatever the terminal font is. Every other character of a title keeps the interface font. Everywhere else (menus, dialogs, the rail's wheel, the minimized-pane capsule, the minimap, home-screen shortcuts and what a screen reader says) a tab's name leaves its icons out.

To use another Nerd Font, import your own font once on each device:

1. Obtain a Nerd Font Mono from its publisher. Extract the download and save the Regular `.ttf` file on your device (for example, `JetBrainsMonoNerdFontMono-Regular.ttf` in Downloads).
2. In Velo, open **Settings → Appearance → Font**, then tap **Import font…**.
3. In the Android file picker, open **Downloads** (or the folder where you saved the file) and tap the font file, not the ZIP. Velo copies and selects the font. To switch back to it later, open **Font** and select the imported row.

The picker takes one TTF, OTF, or TTC file at a time. Leave the text style on **Normal** to select the base family. **Automatic** uses that family's usual bold or italic design, including the existing fallback when the family lacks one.

To use separate files, open the text style menu and choose **Bold**, **Italic**, or **Bold italic**. Select a face or import the file for that slot. The terminal uses that design as-is, even if you pick an upright face for italic text. Each slot can return to **Automatic** independently without changing the base font or cell size.
