#!/usr/bin/env python3
"""Sums up a key press measuring run (key-onsets.sh, #386; docs/perf.md "Key press feel").

key-onsets.py RUN.csv [RUN.csv ...]

For each key group and moment: how many, the spread of the three starts (the latest less the earliest)
at p50, p90 and its most, how many sounds came before the face was seen, when each sense started after
the touch (p50), and the delays the core's table is made of: from a frame's time to its being shown
(display), from asking for a vibration to the phone moving (motor), and from asking for a sound to its
first frame being heard (audio). For a hold's repeats: how far apart the vibration and the sound
start, and how far apart one repeat is from the next. Standard library only.
"""
import csv
import sys
from collections import defaultdict


def pct(values, p):
    """The p-th quantile, nearest rank below; None for none."""
    if not values:
        return None
    s = sorted(values)
    return s[min(len(s) - 1, max(0, int((len(s) - 1) * p)))]


def fmt(v):
    return "-" if v is None else f"{v:.1f}"


def num(row, key):
    v = row.get(key, "")
    return float(v) if v not in ("", None) else None


def ns(row, key):
    v = row.get(key, "")
    return int(v) if v not in ("", None) else None


GROUPS = ["Escape", "Base", "Modifier", "Navigation"]
MOMENTS = ["Down", "Up", "Cancel"]


def summarise(path):
    rows = list(csv.DictReader(open(path)))
    if not rows:
        print(f"{path}: no rows")
        return True
    mode = rows[0]["mode"]
    print(f"{path}: mode {mode}, {len(rows)} moments")
    print(f"{'group':<11}{'moment':<7}{'n':>4} {'spread p50':>10} {'p90':>6} {'max':>6} {'sound<seen':>11}"
          f" {'seen':>6} {'felt':>6} {'heard':>6}   {'display p50':>11} {'p90':>6} {'motor p10':>9} {'p50':>6} {'p90':>6}"
          f" {'audio p50':>9} {'p90':>6}")
    by = defaultdict(list)
    for r in rows:
        by[(r["group"], r["moment"])].append(r)
    for moment in MOMENTS:
        everyone = []
        for group in GROUPS:
            rs = by.get((group, moment), [])
            if not rs:
                continue
            everyone += rs
            line(group, moment, rs)
        if everyone:
            line("all", moment, everyone)
    ok = True
    for moment in ("Down", "Up"):
        rs = [r for r in rows if r["moment"] == moment]
        spreads = [v for v in (num(r, "spread_ms") for r in rs) if v is not None]
        first = sum(1 for r in rs if r["sound_first"] == "true")
        p90 = pct(spreads, 0.9)
        passed = p90 is not None and p90 <= 10.0 and first == 0
        ok = ok and passed
        print(f"{moment}: spread p90 {fmt(p90)} ms, {first} of {len(rs)} heard before seen: {'pass' if passed else 'FAIL'}")
    repeats([r for r in rows if r["moment"] == "Repeat"])
    return ok


def line(group, moment, rs):
    spreads = [v for v in (num(r, "spread_ms") for r in rs) if v is not None]
    first = sum(1 for r in rs if r["sound_first"] == "true")
    judged = sum(1 for r in rs if r["sound_first"] in ("true", "false"))
    col = lambda k: [v for v in (num(r, k) for r in rs) if v is not None]
    print(f"{group:<11}{moment:<7}{len(rs):>4} {fmt(pct(spreads, .5)):>10} {fmt(pct(spreads, .9)):>6} {fmt(max(spreads) if spreads else None):>6}"
          f" {f'{first}/{judged}':>11} {fmt(pct(col('seen_ms'), .5)):>6} {fmt(pct(col('felt_ms'), .5)):>6} {fmt(pct(col('heard_ms'), .5)):>6}"
          f"   {fmt(pct(col('display_ms'), .5)):>11} {fmt(pct(col('display_ms'), .9)):>6} {fmt(pct(col('motor_ms'), .1)):>9}"
          f" {fmt(pct(col('motor_ms'), .5)):>6} {fmt(pct(col('motor_ms'), .9)):>6} {fmt(pct(col('audio_ms'), .5)):>9} {fmt(pct(col('audio_ms'), .9)):>6}")


def repeats(rs):
    """A hold's repeats show nothing, and their vibrations run into each other (one every 60 ms), so the
    accelerometer cannot tell where each starts: each vibration is taken as asked for, and the sound as
    placed. Each repeat's ask comes the motor's start ahead of its sound when the two are planned
    together."""
    if not rs:
        return
    lead, asked, heard = [], [], []
    for r in rs:
        a, h = ns(r, "vibration_asked_ns"), ns(r, "sound_heard_ns")
        if a is not None and h is not None and h >= 0:
            lead.append((h - a) / 1e6)
        if a is not None:
            asked.append(a)
        if h is not None and h >= 0:
            heard.append(h)
    steps = lambda ts: [(b - a) / 1e6 for a, b in zip(ts, ts[1:])]
    span = lambda xs: f"p50 {fmt(pct(xs, .5))} (min {fmt(min(xs) if xs else None)}, max {fmt(max(xs) if xs else None)})"
    print(f"Repeat: {len(rs)} repeats; sound after its vibration was asked for {span(lead)} ms;"
          f" sound to sound {span(steps(sorted(heard)))} ms; vibration asked to vibration asked {span(steps(sorted(asked)))} ms")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    results = [summarise(p) for p in sys.argv[1:]]
    sys.exit(0 if all(results) else 1)
