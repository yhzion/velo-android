# Velo #1051 · design review fixtures

Review target [#1050](https://github.com/yhzion/velo-android/pull/1050) at fc25af18b59141a51a5889353c533ce0cc33830a. See [#1051](https://github.com/yhzion/velo-android/issues/1051) for the scale, exceptions and baseline. All comparison drawings are original geometric teaching examples.

Run `python3 score.py` with Python 3.10+ to rebuild scores.csv from input.json. Run `python3 examples.py` to regenerate the eleven SVG sheets. No external dependencies for either command.

For fresh renders, install Pillow and NumPy and run `python3 measure.py /path/to/app/build/icon-sheets > candidate.json` from this directory. Use the same 13-column, 48 × 56 dp cells at 480 dpi and the Face, Plate, Mask PNGs with TSV keys. This measures pixels only. It deliberately retains the old review data. Re-evaluate form, group, review, mono, flags and notes by hand for every candidate. Keep classic as historical metadata. In a separate copy of this directory replace input.json with the reviewed candidate and run score.py. Compare against the original ID list. For cross-version consistency keep the baseline mass references fixed. Pass the checked evidence to gates.ready. Unresolved evidence must remain false.

## 1. Silhouette

![Silhouette good and bad examples](01.svg)

## 2. Scale and clearance

![Scale and clearance good and bad examples](02.svg)

## 3. Ink weight

![Ink weight good and bad examples](03.svg)

## 4. Optical alignment

![Optical alignment good and bad examples](04.svg)

## 5. Palette

![Palette good and bad examples](05.svg)

## 6. Contrast

![Contrast good and bad examples](06.svg)

## 7. Structure

![Structure good and bad examples](07.svg)

## 8. Small-size reading

![Small-size reading good and bad examples](08.svg)

## 9. Identity

![Identity good and bad examples](09.svg)

## 10. Family resemblance

![Family resemblance good and bad examples](10.svg)

## 11. Monochrome

![Monochrome good and bad examples](11.svg)
