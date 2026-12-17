# Velo Settings M2 visual checks
Evidence for [PR #1109](https://github.com/yhzion/velo-android/pull/1109), source commit `400637436094bf4ded29a2a8e3c8267f043f1122`. This branch contains only proof images, not source code or a release.

These original screenshots came from isolated Android emulators, not a physical Fold8. Both profiles used 360 dpi. Cover used 1248 × 1972 and 1972 × 1248 pixels; inner used 1848 × 2448 and 2448 × 1848. Comparisons use the M1 dark baseline and M2 Auto with Android light/dark, explicit Light against Android dark, and explicit Dark against Android light. Images with `verified-Light` are extra landscape views of search, the tab-icon menu, the start of the key-feel preview, and the key-bar editor. Where content continues below the viewport, a screenshot only verifies what is visible. The key-feel warning in the isolated emulator is not a sound or haptics validation.

The keyboard-focus fix was separately cross-checked in automated tests at five phases of repeat-link navigation in both layout-transition directions. That is not a hardware hinge, hardware keyboard, or TalkBack check.

Original PNG checksums are listed in `SHA256SUMS`.

The 20 Interface comparison frames and five supplemental images were byte-for-byte the same as the previous reviewed candidate. Three supplemental originals differ only at the blinking search caret.
