# Terminal fonts

Velo defaults to stock JetBrains Mono and uses D2Coding for Hangul. Basic Powerline symbols still work, but Nerd Font icons are no longer bundled. On upgrade, a saved JetBrains Mono choice switches to the stock font; a saved Jetendard choice uses D2Coding.

To restore Nerd icons in the terminal, import your own font once on each device:

1. Obtain a Nerd Font Mono from its publisher. Extract the download and save the Regular `.ttf` file on your device (for example, `JetBrainsMonoNerdFontMono-Regular.ttf` in Downloads).
2. In Velo, open **Settings → Appearance → Font**, then tap **Import font…**.
3. In the Android file picker, open **Downloads** (or the folder where you saved the file) and tap the font file, not the ZIP. Velo copies and selects the font. To switch back to it later, open **Font** and select the imported row.

The picker takes one TTF, OTF, or TTC file at a time. Leave the text style on **Normal** to select the base family. **Automatic** uses that family's usual bold or italic design, including the existing fallback when the family lacks one.

To use separate files, open the text style menu and choose **Bold**, **Italic**, or **Bold italic**. Select a face or import the file for that slot. The terminal uses that design as-is, even if you pick an upright face for italic text. Each slot can return to **Automatic** independently without changing the base font or cell size.
