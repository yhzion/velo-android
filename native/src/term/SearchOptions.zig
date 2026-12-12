//! Bounded incremental pane search engine for case-sensitive, regex, and whole-word options (#928).
//!
//! Mask 0 (no options) continues to use libghostty-vt's native `GhosttySearch` directly in `Pane.zig`.
//! Any non-zero mask (`opt_case | opt_regex | opt_word`) runs here:
//!
//! - Logical lines: soft wraps join into one logical line and matches may span them; hard line breaks
//!   separate lines and a match never crosses one.
//! - Ordering: newest-to-oldest (bottom-most / right-most first), matching Ghostty's `k of n` order.
//! - Incremental chunking without streaming starvation: matches live in three O(1)-append segments:
//!   `active_matches` (the live active tail, ~24-50 rows), `hist_streamed` (newly scrolled history
//!   since the scan began, oldest-to-newest), and `hist_backfill` (older history scanned upward toward
//!   row 0, newest-to-oldest). Two `GhosttyTrackedGridRef` anchors pin the scanned history boundaries
//!   so streamed terminal writes only rescan the active area plus newly scrolled rows — never
//!   restarting the whole scrollback scan. Unchanged generation + unchanged needle/options performs
//!   zero scan work and zero recompilation (`stats.scan_calls`, `stats.rows_scanned`,
//!   `stats.compile_count`).
//! - Per-tick sizing: `Limits.rows_per_tick = 5120` (formatted in 1024-row sub-chunks) keeps each
//!   pane-lock hold bounded to a few milliseconds while finishing a 20k-line scrollback in 4-5 ticks
//! - Regex engine: pinned PCRE2 main at 9ad4a2e956 (10.50.0-DEV, after 10.49) 8-bit without JIT
//!   (`SUPPORT_JIT` off), compiled with
//!   `PCRE2_UTF | PCRE2_UCP | PCRE2_DOLLAR_ENDONLY | PCRE2_NEVER_BACKSLASH_C` (plus
//!   `PCRE2_CASELESS` when `opt_case` is off) so `\C` can never split a UTF-8 code unit,
//!   and bounded by explicit compile limits (pattern length, compiled size, parens nesting,
//!   variable lookbehind) and match limits (`match_limit`, `depth_limit`, `heap_limit`).
//! - Word boundary predicate: a Unicode code point is a word character iff it is a Unicode letter
//!   (`\p{L}`: General Categories Lu, Ll, Lt, Lm, Lo — including Hangul syllables, Hangul Jamo, CJK,
//!   Latin, Greek, Cyrillic), a Unicode number (`\p{N}`: Nd, Nl, No), or LOW LINE `_` (U+005F).
//!   Punctuation and whitespace are non-word. Evaluated inline for ASCII (`[A-Za-z0-9_]`) and via
//!   PCRE2's Unicode 17.0.0 UCD (`^[\p{L}\p{N}_]`) for non-ASCII code points so literal+Word and
//!   regex+Word obey the exact same predicate. A match `[start, end)` passes Word iff `start` sits at
//!   a logical-line edge or immediately after a non-word code point AND `end` sits at a logical-line
//!   edge or immediately before a non-word code point (for zero-length regex matches, both sides are
//!   checked).
const std = @import("std");
const c = @import("c");
const pcre2 = @import("pcre2");
const PaneMod = @import("Pane.zig");
const SearchHit = PaneMod.SearchHit;

pub const opt_case: u32 = 1 << 0;
pub const opt_regex: u32 = 1 << 1;
pub const opt_word: u32 = 1 << 2;
pub const opt_mask: u32 = opt_case | opt_regex | opt_word;

pub const Error = error{
    InvalidPattern,
    SearchUnavailable,
    OutOfMemory,
};

/// Resource bounds for regex compilation, backtracking, match storage, and per-tick scan work.
/// Exposed on `OptionsSearch.limits` as a deterministic test seam.
pub const Limits = struct {
    max_pattern_length: usize = 4096,
    max_pattern_compiled_length: usize = 65536,
    parens_nest_limit: u32 = 64,
    max_varlookbehind: u32 = 64,
    match_limit: u32 = 50_000,
    depth_limit: u32 = 1_000,
    heap_limit: u32 = 2048, // KiB
    max_matches: usize = 500_000,
    /// Rows processed per `find` tick: 5120 rows completes a 20k-row scrollback in 4 ticks while
    /// keeping each lock hold to a few milliseconds (formatted in 1024-row sub-chunks).
    rows_per_tick: u32 = 5120,
    /// Maximum rows formatted into `chunk_buf` in one `GhosttyFormatter` call.
    sub_chunk_rows: u32 = 1024,
    /// Work budget charged for each line that hits a PCRE2 match/depth/heap limit, so adversarial
    /// input across many lines yields after a handful of lines instead of holding the pane lock.
    limit_hit_row_cost: u32 = 1024,
};

/// Deterministic work counters used by tests and benchmarks to verify caching, tick counts, and
/// streaming non-starvation.
pub const Stats = struct {
    scan_calls: u64 = 0,
    rows_scanned: u64 = 0,
    compile_count: u64 = 0,
    limit_hits: u64 = 0,
    full_restarts: u64 = 0,
};

pub const StepOutcome = struct {
    count: u32 = 0,
    position: u32 = 0,
    pending: bool = false,
    selected_hit: ?SearchHit = null,
    navigated: bool = false,
};

const AbsHit = struct {
    start_x: u16,
    end_x: u16,
    start_y: u64,
    end_y: u64,

    fn fromScreen(hit: SearchHit, evicted_total: u64) AbsHit {
        return .{
            .start_x = hit.start.x,
            .end_x = hit.end.x,
            .start_y = @as(u64, hit.start.y) + evicted_total,
            .end_y = @as(u64, hit.end.y) + evicted_total,
        };
    }

    fn toScreen(self: AbsHit, evicted_total: u64) ?SearchHit {
        if (self.start_y < evicted_total or self.end_y < evicted_total) return null;
        return .{
            .start = .{ .x = self.start_x, .y = @intCast(self.start_y - evicted_total) },
            .end = .{ .x = self.end_x, .y = @intCast(self.end_y - evicted_total) },
        };
    }
};

const ByteSpan = struct {
    start: usize,
    end: usize,
};

const LineMatch = struct {
    line_idx: usize,
    start: usize,
    end: usize,
};

const RowSpan = struct {
    start_y: u32,
    end_y: u32,
};

const FastCell = struct {
    byte_start: usize,
    byte_end: usize,
    x: u16,
    y: u32,
    width: u8,
};

const ExactCell = struct {
    byte_start: usize,
    at: c.GhosttyPointCoordinate,
    width: u8,
};

const SavedScreen = struct {
    active_matches: std.ArrayList(SearchHit) = .empty,
    hist_streamed: std.ArrayList(AbsHit) = .empty,
    hist_streamed_head: usize = 0,
    hist_backfill: std.ArrayList(AbsHit) = .empty,
    evicted_total: u64 = 0,
    max_hit_row_span: u32 = 0,
    has_scan: bool = false,
    has_history: bool = false,
    history_bot_ref: c.GhosttyTrackedGridRef = null,
    history_top_ref: c.GhosttyTrackedGridRef = null,
    history_bot_abs: u64 = 0,
    cur_hist_bot_y: u32 = 0,
    scan_cols: u16 = 0,
    scan_cursor_row: u32 = 0,
    seen_non_blank: bool = false,
    complete: bool = false,
    selected_idx: ?usize = null,
    selected_start_ref: c.GhosttyTrackedGridRef = null,
    selected_end_ref: c.GhosttyTrackedGridRef = null,
    had_tracked_selection: bool = false,

    fn deinit(self: *SavedScreen, gpa: std.mem.Allocator) void {
        self.active_matches.deinit(gpa);
        self.active_matches = .empty;
        self.hist_streamed.deinit(gpa);
        self.hist_streamed = .empty;
        self.hist_backfill.deinit(gpa);
        self.hist_backfill = .empty;
        freeTracked(&self.history_bot_ref);
        freeTracked(&self.history_top_ref);
        freeTracked(&self.selected_start_ref);
        freeTracked(&self.selected_end_ref);
    }
};

fn freeTracked(slot: *c.GhosttyTrackedGridRef) void {
    if (slot.* != null) {
        c.ghostty_tracked_grid_ref_free(slot.*);
        slot.* = null;
    }
}

const word_wrap_prefix = "(?<![\\p{L}\\p{N}_])(?:";
const word_wrap_suffix = ")(?![\\p{L}\\p{N}_])";
const word_char_pattern = "^[\\p{L}\\p{N}_]";
const empty_subject: [1]u8 = .{0};

pub const OptionsSearch = struct {
    limits: Limits = .{},
    stats: Stats = .{},

    active: bool = false,
    needle: std.ArrayList(u8) = .empty,
    options: u32 = 0,
    invalid_pattern: bool = false,
    /// Set when a PCRE2 resource limit stopped a scan. Cleared only by a new needle or mask, so a
    /// refused search returns Unavailable without rescanning or painting partial matches (#928).
    limit_failed: bool = false,
    matches_empty: bool = false,

    compiled: ?*pcre2.pcre2_code_8 = null,
    compiled_word_wrapped: bool = false,
    match_data: ?*pcre2.pcre2_match_data_8 = null,
    match_ctx: ?*pcre2.pcre2_match_context_8 = null,

    word_char_re: ?*pcre2.pcre2_code_8 = null,
    word_match_data: ?*pcre2.pcre2_match_data_8 = null,

    formatter: c.GhosttyFormatter = null,

    dirty: bool = false,
    complete: bool = false,
    has_scan: bool = false,
    scan_gen: u64 = 0,
    scan_screen: c.GhosttyTerminalScreen = c.GHOSTTY_TERMINAL_SCREEN_PRIMARY,
    scan_cols: u16 = 0,
    scan_cursor_row: u32 = 0,
    seen_non_blank: bool = false,

    // Three-segment match store (newest-to-oldest order is:
    // active_matches[0..], hist_streamed[len-1..head], hist_backfill[0..]).
    active_matches: std.ArrayList(SearchHit) = .empty,
    hist_streamed: std.ArrayList(AbsHit) = .empty,
    hist_streamed_head: usize = 0,
    hist_backfill: std.ArrayList(AbsHit) = .empty,
    evicted_total: u64 = 0,
    max_hit_row_span: u32 = 0,

    // Tracked anchors pinning the already-scanned immutable scrollback interval [top..bot].
    has_history: bool = false,
    history_bot_ref: c.GhosttyTrackedGridRef = null,
    history_top_ref: c.GhosttyTrackedGridRef = null,
    history_bot_abs: u64 = 0,
    cur_hist_bot_y: u32 = 0,

    selected_idx: ?usize = null,
    selected_start_ref: c.GhosttyTrackedGridRef = null,
    selected_end_ref: c.GhosttyTrackedGridRef = null,
    had_tracked_selection: bool = false,

    saved_primary: ?SavedScreen = null,

    // Reusable per-chunk scratch buffers to avoid allocation churn across ticks.
    chunk_buf: std.ArrayList(u8) = .empty,
    raw_chunk_buf: std.ArrayList(u8) = .empty,
    chunk_hits: std.ArrayList(SearchHit) = .empty,
    fmt_lines: std.ArrayList([]const u8) = .empty,
    line_matches: std.ArrayList(LineMatch) = .empty,
    logical_rows: std.ArrayList(RowSpan) = .empty,
    cps_buf: std.ArrayList(u32) = .empty,
    cp_bytes_buf: std.ArrayList(usize) = .empty,
    fast_cells_buf: std.ArrayList(FastCell) = .empty,
    exact_text_buf: std.ArrayList(u8) = .empty,
    exact_cells_buf: std.ArrayList(ExactCell) = .empty,
    exact_spans_buf: std.ArrayList(ByteSpan) = .empty,
    pending_spaces_buf: std.ArrayList(c.GhosttyPointCoordinate) = .empty,

    /// Tear down the active search state and any terminal-bound handles (`GhosttyFormatter`,
    /// `GhosttyTrackedGridRef`). Keeps reusable word-char PCRE2 matcher and scratch buffers for
    /// future searches until `deinit`.
    pub fn close(self: *OptionsSearch, gpa: std.mem.Allocator) void {
        self.active = false;
        self.options = 0;
        self.invalid_pattern = false;
        self.matches_empty = false;
        self.needle.clearRetainingCapacity();
        self.freeCompiledPattern();
        self.freeFormatter();
        self.clearHistoryAnchors();
        self.clearTrackedSelection();
        self.clearSavedPrimary(gpa);
        self.clearMatchSegments();
        self.dirty = false;
        self.complete = false;
        self.has_scan = false;
        self.scan_gen = 0;
        self.scan_cols = 0;
        self.scan_cursor_row = 0;
        self.seen_non_blank = false;
    }

    /// Release all heap memory and C handles. Must run before `ghostty_terminal_free`.
    pub fn deinit(self: *OptionsSearch, gpa: std.mem.Allocator) void {
        self.close(gpa);
        if (self.match_ctx) |ctx| {
            pcre2.pcre2_match_context_free_8(ctx);
            self.match_ctx = null;
        }
        if (self.word_match_data) |md| {
            pcre2.pcre2_match_data_free_8(md);
            self.word_match_data = null;
        }
        if (self.word_char_re) |re| {
            pcre2.pcre2_code_free_8(re);
            self.word_char_re = null;
        }
        self.needle.deinit(gpa);
        self.active_matches.deinit(gpa);
        self.hist_streamed.deinit(gpa);
        self.hist_backfill.deinit(gpa);
        self.chunk_buf.deinit(gpa);
        self.raw_chunk_buf.deinit(gpa);
        self.chunk_hits.deinit(gpa);
        self.fmt_lines.deinit(gpa);
        self.line_matches.deinit(gpa);
        self.logical_rows.deinit(gpa);
        self.cps_buf.deinit(gpa);
        self.cp_bytes_buf.deinit(gpa);
        self.fast_cells_buf.deinit(gpa);
        self.exact_text_buf.deinit(gpa);
        self.exact_cells_buf.deinit(gpa);
        self.exact_spans_buf.deinit(gpa);
        self.pending_spaces_buf.deinit(gpa);
    }

    fn freeCompiledPattern(self: *OptionsSearch) void {
        if (self.match_data) |md| {
            pcre2.pcre2_match_data_free_8(md);
            self.match_data = null;
        }
        if (self.compiled) |code| {
            pcre2.pcre2_code_free_8(code);
            self.compiled = null;
        }
        self.compiled_word_wrapped = false;
    }

    fn freeFormatter(self: *OptionsSearch) void {
        if (self.formatter != null) {
            c.ghostty_formatter_free(self.formatter);
            self.formatter = null;
        }
    }

    fn clearHistoryAnchors(self: *OptionsSearch) void {
        freeTracked(&self.history_bot_ref);
        freeTracked(&self.history_top_ref);
        self.has_history = false;
        self.history_bot_abs = 0;
        self.cur_hist_bot_y = 0;
    }

    fn clearTrackedSelection(self: *OptionsSearch) void {
        freeTracked(&self.selected_start_ref);
        freeTracked(&self.selected_end_ref);
        self.had_tracked_selection = false;
    }

    fn clearSavedPrimary(self: *OptionsSearch, gpa: std.mem.Allocator) void {
        if (self.saved_primary) |*saved| {
            saved.deinit(gpa);
            self.saved_primary = null;
        }
    }

    fn clearMatchSegments(self: *OptionsSearch) void {
        self.active_matches.clearRetainingCapacity();
        self.hist_streamed.clearRetainingCapacity();
        self.hist_streamed_head = 0;
        self.hist_backfill.clearRetainingCapacity();
        self.evicted_total = 0;
        self.max_hit_row_span = 0;
        self.selected_idx = null;
    }

    pub fn totalMatches(self: *const OptionsSearch) usize {
        return self.active_matches.items.len +
            (self.hist_streamed.items.len - self.hist_streamed_head) +
            self.hist_backfill.items.len;
    }

    fn hitAt(self: *const OptionsSearch, idx: usize) ?SearchHit {
        const n_act = self.active_matches.items.len;
        if (idx < n_act) return self.active_matches.items[idx];
        const str_idx = idx - n_act;
        const n_str = self.hist_streamed.items.len - self.hist_streamed_head;
        if (str_idx < n_str) {
            return self.hist_streamed.items[self.hist_streamed.items.len - 1 - str_idx].toScreen(self.evicted_total);
        }
        const bf_idx = str_idx - n_str;
        if (bf_idx < self.hist_backfill.items.len) {
            return self.hist_backfill.items[bf_idx].toScreen(self.evicted_total);
        }
        return null;
    }

    /// Called by `Pane.write` when ordinary output arrives on the active screen. Never scans
    /// scrollback in the write path: only marks state dirty for the next `find`.
    pub fn markDirty(self: *OptionsSearch) void {
        if (!self.active or self.invalid_pattern) return;
        self.dirty = true;
    }

    /// Called by `Pane.resize` when reflow invalidates coordinates. Clears active selection and
    /// any saved primary coordinates so the next `find` rescans cleanly.
    pub fn onResize(self: *OptionsSearch, gpa: std.mem.Allocator) void {
        if (!self.active) return;
        self.clearSavedPrimary(gpa);
        if (self.invalid_pattern) return;
        self.dirty = true;
        self.complete = false;
        self.has_scan = false;
        self.clearHistoryAnchors();
        self.clearMatchSegments();
        self.clearTrackedSelection();
    }

    /// Called by `Pane.write` when `CSI ?1049 h/l` switches between primary and alternate screens.
    /// Preserves primary screen results across an alternate-screen visit and returns any restored
    /// selected hit so `Pane` can update `search_hit` immediately.
    pub fn onScreenSwitch(self: *OptionsSearch, gpa: std.mem.Allocator, new_screen: c.GhosttyTerminalScreen) ?SearchHit {
        if (!self.active or self.invalid_pattern) return null;
        if (new_screen == c.GHOSTTY_TERMINAL_SCREEN_ALTERNATE and self.scan_screen == c.GHOSTTY_TERMINAL_SCREEN_PRIMARY) {
            self.clearSavedPrimary(gpa);
            self.saved_primary = .{
                .active_matches = self.active_matches,
                .hist_streamed = self.hist_streamed,
                .hist_streamed_head = self.hist_streamed_head,
                .hist_backfill = self.hist_backfill,
                .evicted_total = self.evicted_total,
                .max_hit_row_span = self.max_hit_row_span,
                .has_scan = self.has_scan,
                .has_history = self.has_history,
                .history_bot_ref = self.history_bot_ref,
                .history_top_ref = self.history_top_ref,
                .history_bot_abs = self.history_bot_abs,
                .cur_hist_bot_y = self.cur_hist_bot_y,
                .scan_cols = self.scan_cols,
                .scan_cursor_row = self.scan_cursor_row,
                .seen_non_blank = self.seen_non_blank,
                .complete = self.complete,
                .selected_idx = self.selected_idx,
                .selected_start_ref = self.selected_start_ref,
                .selected_end_ref = self.selected_end_ref,
                .had_tracked_selection = self.had_tracked_selection,
            };
            self.active_matches = .empty;
            self.hist_streamed = .empty;
            self.hist_streamed_head = 0;
            self.hist_backfill = .empty;
            self.evicted_total = 0;
            self.max_hit_row_span = 0;
            self.has_scan = false;
            self.has_history = false;
            self.history_bot_ref = null;
            self.history_top_ref = null;
            self.history_bot_abs = 0;
            self.cur_hist_bot_y = 0;
            self.scan_cursor_row = 0;
            self.seen_non_blank = false;
            self.selected_idx = null;
            self.selected_start_ref = null;
            self.selected_end_ref = null;
            self.had_tracked_selection = false;
            self.scan_screen = new_screen;
            self.dirty = true;
            self.complete = false;
            return null;
        }
        if (new_screen == c.GHOSTTY_TERMINAL_SCREEN_PRIMARY and self.scan_screen == c.GHOSTTY_TERMINAL_SCREEN_ALTERNATE) {
            self.clearHistoryAnchors();
            self.clearTrackedSelection();
            self.scan_screen = new_screen;
            if (self.saved_primary) |saved| {
                if (self.limit_failed) {
                    // The refused scan must not come back as a painted highlight when the primary
                    // screen returns; drop the saved primary segments with it (#928).
                    var drop = saved;
                    drop.active_matches.deinit(gpa);
                    drop.hist_streamed.deinit(gpa);
                    drop.hist_backfill.deinit(gpa);
                    self.saved_primary = null;
                    self.clearMatchSegments();
                    self.clearHistoryAnchors();
                    self.clearTrackedSelection();
                    self.has_scan = false;
                    self.dirty = true;
                    self.complete = false;
                    return null;
                }
                self.active_matches.deinit(gpa);
                self.hist_streamed.deinit(gpa);
                self.hist_backfill.deinit(gpa);
                self.active_matches = saved.active_matches;
                self.hist_streamed = saved.hist_streamed;
                self.hist_streamed_head = saved.hist_streamed_head;
                self.hist_backfill = saved.hist_backfill;
                self.evicted_total = saved.evicted_total;
                self.max_hit_row_span = saved.max_hit_row_span;
                self.has_scan = saved.has_scan;
                self.has_history = saved.has_history;
                self.history_bot_ref = saved.history_bot_ref;
                self.history_top_ref = saved.history_top_ref;
                self.history_bot_abs = saved.history_bot_abs;
                self.cur_hist_bot_y = saved.cur_hist_bot_y;
                self.scan_cols = saved.scan_cols;
                self.scan_cursor_row = saved.scan_cursor_row;
                self.seen_non_blank = saved.seen_non_blank;
                self.complete = saved.complete;
                self.selected_idx = saved.selected_idx;
                self.selected_start_ref = saved.selected_start_ref;
                self.selected_end_ref = saved.selected_end_ref;
                self.had_tracked_selection = saved.had_tracked_selection;
                self.saved_primary = null;
                // Mark dirty so the next `find` refreshes the active area if trailing bytes were
                // written right after `\x1b[?1049l`, while keeping scanned scrollback intact.
                self.dirty = true;
                if (self.resolveTrackedHit()) |hit| return hit;
                if (self.selected_idx) |idx| return self.hitAt(idx);
                return null;
            }
            self.clearMatchSegments();
            self.has_scan = false;
            self.dirty = true;
            self.complete = false;
            return null;
        }
        self.scan_screen = new_screen;
        self.dirty = true;
        self.complete = false;
        self.has_scan = false;
        return null;
    }

    /// Collect all cached hits overlapping the currently visible viewport `[vp_top, vp_top + rows)`
    /// into `out` in newest-to-oldest order. Performs zero terminal scanning.
    pub fn collectViewportHits(self: *const OptionsSearch, gpa: std.mem.Allocator, term: c.GhosttyTerminal, out: *std.ArrayList(SearchHit)) !void {
        out.clearRetainingCapacity();
        if (!self.active or self.invalid_pattern or self.limit_failed or self.totalMatches() == 0) return;
        var bar: c.GhosttyTerminalScrollbar = .{};
        if (c.ghostty_terminal_get(term, c.GHOSTTY_TERMINAL_DATA_SCROLLBAR, &bar) != c.GHOSTTY_SUCCESS) return;
        var rows: u16 = 0;
        if (c.ghostty_terminal_get(term, c.GHOSTTY_TERMINAL_DATA_ROWS, &rows) != c.GHOSTTY_SUCCESS or rows == 0) return;

        const vp_top: u64 = bar.offset;
        const vp_end: u64 = bar.offset + rows;
        const span_pad: u64 = self.max_hit_row_span;

        // 1. active_matches (descending by start.y, screen coords).
        try collectViewportFromDescScreen(gpa, self.active_matches.items, vp_top, vp_end, span_pad, out);

        // 2. hist_streamed (ascending by start_y, monotonic coords -> scan matching window in reverse).
        const streamed = self.hist_streamed.items[self.hist_streamed_head..];
        if (streamed.len > 0) {
            const abs_top = vp_top + self.evicted_total;
            const abs_end = vp_end + self.evicted_total;
            // First index where start_y >= abs_end (exclusive upper bound).
            var lo: usize = 0;
            var hi: usize = streamed.len;
            while (lo < hi) {
                const mid = lo + (hi - lo) / 2;
                if (streamed[mid].start_y < abs_end) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            var i = lo;
            while (i > 0) {
                i -= 1;
                const ah = streamed[i];
                if (ah.start_y + span_pad < abs_top) break;
                if (ah.end_y >= abs_top and ah.start_y < abs_end) {
                    if (ah.toScreen(self.evicted_total)) |h| try out.append(gpa, h);
                }
            }
        }

        // 3. hist_backfill (descending by start_y, monotonic coords).
        const backfill = self.hist_backfill.items;
        if (backfill.len > 0) {
            const abs_top = vp_top + self.evicted_total;
            const abs_end = vp_end + self.evicted_total;
            var lo: usize = 0;
            var hi: usize = backfill.len;
            while (lo < hi) {
                const mid = lo + (hi - lo) / 2;
                if (backfill[mid].start_y >= abs_end) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            var i = lo;
            while (i < backfill.len) : (i += 1) {
                const ah = backfill[i];
                if (ah.start_y + span_pad < abs_top) break;
                if (ah.end_y >= abs_top and ah.start_y < abs_end) {
                    if (ah.toScreen(self.evicted_total)) |h| try out.append(gpa, h);
                }
            }
        }
    }

    fn collectViewportFromDescScreen(
        gpa: std.mem.Allocator,
        hits: []const SearchHit,
        vp_top: u64,
        vp_end: u64,
        span_pad: u64,
        out: *std.ArrayList(SearchHit),
    ) !void {
        if (hits.len == 0) return;
        var lo: usize = 0;
        var hi: usize = hits.len;
        while (lo < hi) {
            const mid = lo + (hi - lo) / 2;
            if (@as(u64, hits[mid].start.y) >= vp_end) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        var i = lo;
        while (i < hits.len) : (i += 1) {
            const h = hits[i];
            if (@as(u64, h.start.y) + span_pad < vp_top) break;
            if (@as(u64, h.end.y) >= vp_top and @as(u64, h.start.y) < vp_end) {
                try out.append(gpa, h);
            }
        }
    }

    /// Run one bounded step of an option-enabled search (`options & opt_mask != 0`).
    /// Caller holds `Pane.lock`.
    pub fn step(
        self: *OptionsSearch,
        gpa: std.mem.Allocator,
        term: c.GhosttyTerminal,
        pane_gen: u64,
        active_screen: c.GhosttyTerminalScreen,
        needle: []const u8,
        options: u32,
        direction: i32,
    ) Error!StepOutcome {
        const opts = options & opt_mask;
        std.debug.assert(needle.len > 0 and opts != 0);

        try self.configure(gpa, needle, opts);
        if (self.invalid_pattern) return error.InvalidPattern;
        if (self.limit_failed) return error.SearchUnavailable;

        const gen_changed = !self.has_scan or self.dirty or self.scan_gen != pane_gen or self.scan_screen != active_screen;

        // Idle refresh with unchanged generation + unchanged needle/options + complete scan:
        // zero scanning work, zero formatting, zero regex execution.
        if (gen_changed or !self.complete) {
            try self.scanTick(gpa, term, pane_gen, active_screen, gen_changed);
        }

        // Reconcile a tracked selection surviving across writes/rescans.
        if (self.had_tracked_selection and self.selected_idx == null) {
            if (self.resolveTrackedHit()) |tracked_hit| {
                if (self.findMatchIndex(tracked_hit)) |idx| {
                    self.selected_idx = idx;
                } else if (self.complete or self.scan_cursor_row <= tracked_hit.start.y) {
                    // We scanned past the old match's row and it no longer matches.
                    self.clearTrackedSelection();
                }
            } else {
                // Tracked cell was evicted or discarded.
                self.clearTrackedSelection();
            }
        }

        const count = self.totalMatches();
        const awaiting_tracked = self.had_tracked_selection and self.selected_idx == null and !self.complete;
        const navigate = count > 0 and (direction != 0 or (self.selected_idx == null and !awaiting_tracked));

        if (navigate) {
            const next_idx: usize = if (self.selected_idx) |cur| blk: {
                if (direction < 0) {
                    break :blk if (cur == 0) count - 1 else cur - 1;
                } else if (direction > 0) {
                    break :blk if (cur + 1 >= count) 0 else cur + 1;
                } else {
                    break :blk cur;
                }
            } else blk: {
                // Nothing selected yet: direction < 0 selects oldest; direction >= 0 selects newest.
                break :blk if (direction < 0) count - 1 else 0;
            };
            self.selected_idx = next_idx;
            if (self.hitAt(next_idx)) |hit| self.trackSelection(term, hit);
        }

        var selected_hit: ?SearchHit = null;
        var position: u32 = 0;
        if (self.selected_idx) |idx| {
            if (idx < count) {
                selected_hit = self.hitAt(idx);
                if (selected_hit != null) position = @intCast(idx + 1);
            }
        } else if (awaiting_tracked) {
            // Keep highlighting the tracked cell until the scan passes its row so there is no flicker.
            selected_hit = self.resolveTrackedHit();
        }

        return .{
            .count = @intCast(@min(count, std.math.maxInt(u32))),
            .position = position,
            .pending = !self.complete,
            .selected_hit = selected_hit,
            .navigated = navigate and selected_hit != null,
        };
    }

    fn configure(self: *OptionsSearch, gpa: std.mem.Allocator, needle: []const u8, opts: u32) Error!void {
        const unchanged = self.active and self.options == opts and std.mem.eql(u8, self.needle.items, needle);
        if (unchanged) {
            return;
        }

        self.freeCompiledPattern();
        self.clearHistoryAnchors();
        self.clearTrackedSelection();
        self.clearSavedPrimary(gpa);
        self.clearMatchSegments();
        self.dirty = true;
        self.complete = false;
        self.has_scan = false;
        self.scan_gen = 0;
        self.scan_cols = 0;
        self.scan_cursor_row = 0;
        self.seen_non_blank = false;
        self.invalid_pattern = false;
        self.limit_failed = false;
        self.matches_empty = false;

        self.needle.clearRetainingCapacity();
        try self.needle.appendSlice(gpa, needle);
        self.options = opts;
        self.active = true;

        // A failure that is not a syntax error (OOM, a missing compiled pattern) leaves `active`
        // false so the next call reconfigures instead of reporting zero matches until the needle
        // changes. A syntax error keeps `active` true: `invalid_pattern` is the stable state and
        // `step` returns before any scan (#928).
        if ((opts & opt_word) != 0) {
            self.ensureWordMatcher() catch |err| {
                self.active = false;
                return err;
            };
        }
        if ((opts & opt_regex) != 0) {
            self.compileRegex(gpa, needle, opts) catch |err| {
                if (err != error.InvalidPattern) self.active = false;
                return err;
            };
        }
    }

    fn ensureWordMatcher(self: *OptionsSearch) Error!void {
        if (self.word_char_re != null and self.word_match_data != null) return;
        var err_code: c_int = 0;
        var err_offset: usize = 0;
        const flags: u32 = pcre2.PCRE2_UTF | pcre2.PCRE2_UCP | pcre2.PCRE2_ANCHORED;
        const code = pcre2.pcre2_compile_8(
            word_char_pattern.ptr,
            word_char_pattern.len,
            flags,
            &err_code,
            &err_offset,
            null,
        ) orelse return error.SearchUnavailable;
        const md = pcre2.pcre2_match_data_create_8(1, null) orelse {
            pcre2.pcre2_code_free_8(code);
            return error.OutOfMemory;
        };
        self.word_char_re = code;
        self.word_match_data = md;
    }

    fn compileRegex(self: *OptionsSearch, gpa: std.mem.Allocator, needle: []const u8, opts: u32) Error!void {
        if (!std.unicode.utf8ValidateSlice(needle)) {
            self.invalid_pattern = true;
            return error.InvalidPattern;
        }
        if (self.match_ctx == null) {
            self.match_ctx = pcre2.pcre2_match_context_create_8(null) orelse return error.OutOfMemory;
        }
        self.applyMatchLimits();

        const cctx = pcre2.pcre2_compile_context_create_8(null) orelse return error.OutOfMemory;
        defer pcre2.pcre2_compile_context_free_8(cctx);
        _ = pcre2.pcre2_set_max_pattern_length_8(cctx, self.limits.max_pattern_length);
        _ = pcre2.pcre2_set_max_pattern_compiled_length_8(cctx, self.limits.max_pattern_compiled_length);
        _ = pcre2.pcre2_set_parens_nest_limit_8(cctx, self.limits.parens_nest_limit);
        _ = pcre2.pcre2_set_max_varlookbehind_8(cctx, self.limits.max_varlookbehind);

        var flags: u32 = pcre2.PCRE2_UTF | pcre2.PCRE2_UCP | pcre2.PCRE2_DOLLAR_ENDONLY | pcre2.PCRE2_NEVER_BACKSLASH_C;
        if ((opts & opt_case) == 0) flags |= pcre2.PCRE2_CASELESS;

        self.stats.compile_count += 1;

        // Always validate the raw user pattern standalone first so syntax errors like `a)(b`
        // cannot accidentally become valid when wrapped for whole-word matching.
        var err_code: c_int = 0;
        var err_offset: usize = 0;
        const raw_code = pcre2.pcre2_compile_8(
            needle.ptr,
            needle.len,
            flags,
            &err_code,
            &err_offset,
            cctx,
        ) orelse {
            self.invalid_pattern = true;
            return error.InvalidPattern;
        };

        var final_code = raw_code;
        errdefer pcre2.pcre2_code_free_8(final_code);
        var wrapped_ok = false;

        if ((opts & opt_word) != 0) {
            const wrapped = try std.mem.concat(gpa, u8, &.{ word_wrap_prefix, needle, word_wrap_suffix });
            defer gpa.free(wrapped);
            _ = pcre2.pcre2_set_max_pattern_length_8(cctx, self.limits.max_pattern_length + word_wrap_prefix.len + word_wrap_suffix.len);
            _ = pcre2.pcre2_set_max_pattern_compiled_length_8(cctx, self.limits.max_pattern_compiled_length + 1024);
            _ = pcre2.pcre2_set_parens_nest_limit_8(cctx, self.limits.parens_nest_limit + 2);
            if (pcre2.pcre2_compile_8(
                wrapped.ptr,
                wrapped.len,
                flags,
                &err_code,
                &err_offset,
                cctx,
            )) |wrapped_code| {
                pcre2.pcre2_code_free_8(raw_code);
                final_code = wrapped_code;
                wrapped_ok = true;
            }
            // If wrapping failed (e.g. pattern used `(?x)` with a trailing `# comment`), keep the
            // validated standalone `raw_code`; the match loop enforces `hasWordBoundaries`.
        }

        const md = pcre2.pcre2_match_data_create_from_pattern_8(final_code, null) orelse return error.OutOfMemory;

        self.compiled = final_code;
        self.compiled_word_wrapped = wrapped_ok;
        self.match_data = md;

        // Probe once whether the pattern can match an empty logical line `""`.
        const rc = pcre2.pcre2_match_8(
            final_code,
            &empty_subject,
            0,
            0,
            pcre2.PCRE2_NO_UTF_CHECK,
            md,
            self.match_ctx,
        );
        self.matches_empty = rc >= 0;
    }

    fn applyMatchLimits(self: *OptionsSearch) void {
        const ctx = self.match_ctx orelse return;
        _ = pcre2.pcre2_set_match_limit_8(ctx, self.limits.match_limit);
        _ = pcre2.pcre2_set_depth_limit_8(ctx, self.limits.depth_limit);
        _ = pcre2.pcre2_set_heap_limit_8(ctx, self.limits.heap_limit);
    }

    fn pinTracked(slot: *c.GhosttyTrackedGridRef, term: c.GhosttyTerminal, pt: c.GhosttyPointCoordinate) bool {
        const gpoint: c.GhosttyPoint = .{ .tag = c.GHOSTTY_POINT_TAG_SCREEN, .value = .{ .coordinate = pt } };
        if (slot.* != null) {
            return c.ghostty_tracked_grid_ref_set(slot.*, term, gpoint) == c.GHOSTTY_SUCCESS;
        }
        return c.ghostty_terminal_grid_ref_track(term, gpoint, slot) == c.GHOSTTY_SUCCESS;
    }

    fn pruneEvicted(self: *OptionsSearch) void {
        while (self.hist_backfill.items.len > 0) {
            const last = self.hist_backfill.items[self.hist_backfill.items.len - 1];
            if (last.start_y < self.evicted_total) {
                self.hist_backfill.items.len -= 1;
            } else {
                break;
            }
        }
        while (self.hist_streamed_head < self.hist_streamed.items.len) {
            const first = self.hist_streamed.items[self.hist_streamed_head];
            if (first.start_y < self.evicted_total) {
                self.hist_streamed_head += 1;
            } else {
                break;
            }
        }
        if (self.hist_streamed_head > 0 and self.hist_streamed_head * 2 >= self.hist_streamed.items.len) {
            const remaining = self.hist_streamed.items.len - self.hist_streamed_head;
            if (remaining > 0) {
                std.mem.copyForwards(AbsHit, self.hist_streamed.items[0..remaining], self.hist_streamed.items[self.hist_streamed_head..]);
            }
            self.hist_streamed.items.len = remaining;
            self.hist_streamed_head = 0;
        }
    }

    fn scanTick(
        self: *OptionsSearch,
        gpa: std.mem.Allocator,
        term: c.GhosttyTerminal,
        pane_gen: u64,
        active_screen: c.GhosttyTerminalScreen,
        gen_changed: bool,
    ) Error!void {
        var total_rows_usize: usize = 0;
        var active_rows_u16: u16 = 0;
        var cols: u16 = 0;
        if (c.ghostty_terminal_get(term, c.GHOSTTY_TERMINAL_DATA_TOTAL_ROWS, &total_rows_usize) != c.GHOSTTY_SUCCESS or
            c.ghostty_terminal_get(term, c.GHOSTTY_TERMINAL_DATA_ROWS, &active_rows_u16) != c.GHOSTTY_SUCCESS or
            c.ghostty_terminal_get(term, c.GHOSTTY_TERMINAL_DATA_COLS, &cols) != c.GHOSTTY_SUCCESS)
        {
            return error.SearchUnavailable;
        }
        const total_rows: u32 = @intCast(@min(total_rows_usize, std.math.maxInt(u32)));
        if ((self.options & opt_regex) != 0) self.applyMatchLimits();

        self.stats.scan_calls += 1;

        if (total_rows == 0 or cols == 0) {
            self.clearHistoryAnchors();
            self.clearMatchSegments();
            self.has_scan = true;
            self.scan_gen = pane_gen;
            self.scan_screen = active_screen;
            self.scan_cols = cols;
            self.scan_cursor_row = 0;
            self.dirty = false;
            self.complete = true;
            return;
        }

        // Split immutable scrollback `[0 .. split_y)` from the mutable active tail `[split_y .. total_rows)`.
        // Never split a soft-wrapped logical line across `split_y`.
        var split_y: u32 = total_rows -| @as(u32, active_rows_u16);
        while (split_y > 0 and rowWraps(term, split_y - 1)) : (split_y -= 1) {}

        // Decide whether we can incrementally preserve previously scanned scrollback history.
        const dims_changed = !self.has_scan or self.scan_cols != cols or self.scan_screen != active_screen;
        var history_survived = false;
        if (!dims_changed and self.has_history) {
            var bot_pt: c.GhosttyPointCoordinate = undefined;
            if (c.ghostty_tracked_grid_ref_point(self.history_bot_ref, c.GHOSTTY_POINT_TAG_SCREEN, &bot_pt) == c.GHOSTTY_SUCCESS and
                bot_pt.y < split_y and
                !rowWraps(term, bot_pt.y) and
                @as(u64, bot_pt.y) <= self.history_bot_abs and
                (self.history_bot_abs - @as(u64, bot_pt.y)) >= self.evicted_total)
            {
                const new_evicted = self.history_bot_abs - @as(u64, bot_pt.y);
                if (new_evicted > self.evicted_total) {
                    self.evicted_total = new_evicted;
                    self.pruneEvicted();
                }
                self.cur_hist_bot_y = bot_pt.y;
                var top_pt: c.GhosttyPointCoordinate = undefined;
                if (c.ghostty_tracked_grid_ref_point(self.history_top_ref, c.GHOSTTY_POINT_TAG_SCREEN, &top_pt) == c.GHOSTTY_SUCCESS and
                    top_pt.y <= bot_pt.y)
                {
                    self.scan_cursor_row = top_pt.y;
                } else {
                    // The oldest pinned row scrolled off the top of scrollback: everything still
                    // above `bot_pt.y` was already scanned.
                    self.scan_cursor_row = 0;
                    _ = pinTracked(&self.history_top_ref, term, .{ .x = 0, .y = 0 });
                }
                history_survived = true;
            }
        }

        if (dims_changed or (self.has_history and !history_survived)) {
            if (self.has_scan) self.stats.full_restarts += 1;
            self.clearHistoryAnchors();
            self.clearMatchSegments();
            self.scan_cols = cols;
            self.scan_screen = active_screen;
            self.scan_cursor_row = split_y;
            self.seen_non_blank = false;
            self.has_scan = true;
        } else if (!self.has_history and gen_changed) {
            // Prior scan had no history (terminal was <= active_rows); scrollback may have grown now.
            self.scan_cursor_row = split_y;
        }

        // If terminal content changed, clear `selected_idx` while keeping `selected_start_ref` so
        // `step()` reconciles the tracked hit's new index after active/streamed segments update.
        if (gen_changed) {
            self.selected_idx = null;
        }

        const budget = @max(self.limits.rows_per_tick, 1);
        const sub_chunk = @max(self.limits.sub_chunk_rows, 64);
        var budget_used: u32 = 0;

        // 1. Refresh mutable active tail `[split_y .. total_rows - 1]` when content changed.
        if (gen_changed) {
            self.active_matches.clearRetainingCapacity();
            if (split_y < total_rows) {
                var cur_end: u32 = total_rows;
                while (cur_end > split_y) {
                    const y1 = cur_end - 1;
                    const want = @min(cur_end - split_y, sub_chunk);
                    var y0 = cur_end - want;
                    while (y0 > split_y and rowWraps(term, y0 - 1)) : (y0 -= 1) {}
                    const lim_before = self.stats.limit_hits;
                    self.chunk_hits.clearRetainingCapacity();
                    const remaining_cap = self.limits.max_matches -| self.totalMatches();
                    try self.scanChunkInto(gpa, term, cols, y0, y1, remaining_cap, &self.chunk_hits);
                    std.mem.reverse(SearchHit, self.chunk_hits.items);
                    for (self.chunk_hits.items) |h| {
                        self.recordSpan(h);
                        try self.active_matches.append(gpa, h);
                    }
                    const lim_delta = self.stats.limit_hits - lim_before;
                    const cost = (y1 - y0 + 1) +| @as(u32, @intCast(@min(lim_delta * self.limits.limit_hit_row_cost, std.math.maxInt(u32))));
                    budget_used +|= cost;
                    cur_end = y0;
                }
            }
        }

        // 2. Scan newly scrolled immutable history `[cur_hist_bot_y + 1 .. split_y - 1]` (oldest to
        // newest) into `hist_streamed` without touching already-scanned history.
        while (self.has_history and self.cur_hist_bot_y + 1 < split_y and budget_used < budget) {
            if (self.totalMatches() >= self.limits.max_matches) {
                self.cur_hist_bot_y = split_y - 1;
                _ = pinTracked(&self.history_bot_ref, term, .{ .x = 0, .y = self.cur_hist_bot_y });
                self.history_bot_abs = @as(u64, self.cur_hist_bot_y) + self.evicted_total;
                break;
            }
            const y0 = self.cur_hist_bot_y + 1;
            const avail = split_y - y0;
            const want = @min(avail, @min(sub_chunk, budget - budget_used));
            var y1 = y0 + want - 1;
            while (y1 + 1 < split_y and rowWraps(term, y1)) : (y1 += 1) {}

            const lim_before = self.stats.limit_hits;
            self.chunk_hits.clearRetainingCapacity();
            const remaining_cap = self.limits.max_matches -| self.totalMatches();
            try self.scanChunkInto(gpa, term, cols, y0, y1, remaining_cap, &self.chunk_hits);
            for (self.chunk_hits.items) |h| {
                self.recordSpan(h);
                try self.hist_streamed.append(gpa, AbsHit.fromScreen(h, self.evicted_total));
            }
            self.cur_hist_bot_y = y1;
            _ = pinTracked(&self.history_bot_ref, term, .{ .x = 0, .y = y1 });
            self.history_bot_abs = @as(u64, y1) + self.evicted_total;

            const lim_delta = self.stats.limit_hits - lim_before;
            const cost = (y1 - y0 + 1) +| @as(u32, @intCast(@min(lim_delta * self.limits.limit_hit_row_cost, std.math.maxInt(u32))));
            budget_used +|= cost;
        }

        // 3. Backfill older unscanned history `[0 .. scan_cursor_row - 1]` (newest to oldest) into
        // `hist_backfill`. Progress continues across streaming writes without restarting.
        while (self.scan_cursor_row > 0 and budget_used < budget) {
            if (self.totalMatches() >= self.limits.max_matches) {
                self.scan_cursor_row = 0;
                break;
            }
            const y1 = self.scan_cursor_row - 1;
            const want = @min(self.scan_cursor_row, @min(sub_chunk, budget - budget_used));
            var y0 = self.scan_cursor_row - want;
            while (y0 > 0 and rowWraps(term, y0 - 1)) : (y0 -= 1) {}

            const lim_before = self.stats.limit_hits;
            self.chunk_hits.clearRetainingCapacity();
            const remaining_cap = self.limits.max_matches -| self.totalMatches();
            try self.scanChunkInto(gpa, term, cols, y0, y1, remaining_cap, &self.chunk_hits);
            std.mem.reverse(SearchHit, self.chunk_hits.items);
            for (self.chunk_hits.items) |h| {
                self.recordSpan(h);
                try self.hist_backfill.append(gpa, AbsHit.fromScreen(h, self.evicted_total));
            }

            if (!self.has_history) {
                if (pinTracked(&self.history_bot_ref, term, .{ .x = 0, .y = y1 })) {
                    self.has_history = true;
                    self.cur_hist_bot_y = y1;
                    self.history_bot_abs = @as(u64, y1) + self.evicted_total;
                }
            }
            if (self.has_history) {
                _ = pinTracked(&self.history_top_ref, term, .{ .x = 0, .y = y0 });
            }
            self.scan_cursor_row = y0;

            const lim_delta = self.stats.limit_hits - lim_before;
            const cost = (y1 - y0 + 1) +| @as(u32, @intCast(@min(lim_delta * self.limits.limit_hit_row_cost, std.math.maxInt(u32))));
            budget_used +|= cost;
        }

        self.scan_gen = pane_gen;
        self.dirty = false;
        const stream_caught_up = !self.has_history or (self.cur_hist_bot_y + 1 >= split_y);
        self.complete = (self.scan_cursor_row == 0) and stream_caught_up;
    }

    fn recordSpan(self: *OptionsSearch, hit: SearchHit) void {
        const span = hit.end.y -| hit.start.y;
        if (span > self.max_hit_row_span) self.max_hit_row_span = span;
    }

    fn ensureFormatter(self: *OptionsSearch, term: c.GhosttyTerminal) Error!c.GhosttyFormatter {
        if (self.formatter != null) return self.formatter;
        var f: c.GhosttyFormatter = null;
        if (c.ghostty_formatter_terminal_new(null, &f, term) != c.GHOSTTY_SUCCESS) return error.OutOfMemory;
        const fmt: c.GhosttyFormatterFormat = c.GHOSTTY_FORMATTER_FORMAT_PLAIN;
        const yes = true;
        _ = c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_EMIT, &fmt);
        _ = c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_UNWRAP, &yes);
        _ = c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_TRIM, &yes);
        self.formatter = f;
        return f;
    }

    fn formatChunk(self: *OptionsSearch, gpa: std.mem.Allocator, term: c.GhosttyTerminal, cols: u16, y0: u32, y1: u32) Error!bool {
        const start_ref = gridRefAt(term, .{ .x = 0, .y = y0 }) orelse return false;
        const end_ref = gridRefAt(term, .{ .x = cols - 1, .y = y1 }) orelse return false;
        const f = try self.ensureFormatter(term);
        const yes = true;
        _ = c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_UNWRAP, &yes);
        var sel: c.GhosttySelection = .{
            .start = start_ref,
            .end = end_ref,
            .rectangle = false,
        };
        if (c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_SELECTION, &sel) != c.GHOSTTY_SUCCESS) return false;
        return formatIntoBuf(gpa, f, &self.chunk_buf);
    }

    /// Re-format the already-selected chunk with `UNWRAP = false` into `raw_chunk_buf`.
    /// If byte-identical to the unwrapped `chunk_buf`, no row inside `[y0 .. y1]` soft-wrapped.
    fn chunkHasNoWraps(self: *OptionsSearch, gpa: std.mem.Allocator, chunk: []const u8) Error!bool {
        const f = self.formatter orelse return false;
        const no = false;
        _ = c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_UNWRAP, &no);
        const ok = try formatIntoBuf(gpa, f, &self.raw_chunk_buf);
        const yes = true;
        _ = c.ghostty_formatter_set(f, c.GHOSTTY_FORMATTER_OPT_UNWRAP, &yes);
        if (!ok) return false;
        return std.mem.eql(u8, self.raw_chunk_buf.items, chunk);
    }

    fn formatIntoBuf(gpa: std.mem.Allocator, f: c.GhosttyFormatter, buf: *std.ArrayList(u8)) Error!bool {
        buf.clearRetainingCapacity();
        if (buf.capacity == 0) {
            try buf.ensureTotalCapacity(gpa, 4096);
        }
        var written: usize = 0;
        var r = c.ghostty_formatter_format_buf(f, buf.items.ptr, buf.capacity, &written);
        if (r == c.GHOSTTY_OUT_OF_SPACE) {
            try buf.ensureTotalCapacity(gpa, written);
            r = c.ghostty_formatter_format_buf(f, buf.items.ptr, buf.capacity, &written);
        }
        if (r != c.GHOSTTY_SUCCESS) return false;
        buf.items.len = written;
        return true;
    }

    /// Scan rows `[y0 .. y1]` (inclusive, aligned on logical line boundaries) and append hits in
    /// oldest-to-newest order into `out`.
    fn scanChunkInto(
        self: *OptionsSearch,
        gpa: std.mem.Allocator,
        term: c.GhosttyTerminal,
        cols: u16,
        y0: u32,
        y1: u32,
        max_hits: usize,
        out: *std.ArrayList(SearchHit),
    ) Error!void {
        self.stats.rows_scanned += @as(u64, y1 - y0 + 1);
        if (max_hits == 0) return;

        const formatted_ok = try self.formatChunk(gpa, term, cols, y0, y1);
        if (!formatted_ok) {
            try self.scanRangeExact(gpa, term, cols, y0, y1, max_hits, out);
            return;
        }

        const chunk = self.chunk_buf.items;
        const had_content_below = self.seen_non_blank;
        if (chunk.len > 0) self.seen_non_blank = true;

        // Fast whole-chunk rejection: skip splitting and `rowWraps` when no match can exist.
        if (!self.matches_empty) {
            if (chunk.len == 0) return;
            if ((self.options & opt_regex) == 0) {
                const needle = self.needle.items;
                if (std.mem.findScalar(u8, needle, '\n') != null) return;
                if ((self.options & opt_case) != 0) {
                    if (std.mem.find(u8, chunk, needle) == null) return;
                } else {
                    if (std.ascii.findIgnoreCase(chunk, needle) == null) return;
                }
            }
        } else if (chunk.len == 0 and !had_content_below) {
            return;
        }

        self.fmt_lines.clearRetainingCapacity();
        if (chunk.len > 0) {
            var it = std.mem.splitScalar(u8, chunk, '\n');
            while (it.next()) |line| {
                try self.fmt_lines.append(gpa, line);
            }
        }

        self.line_matches.clearRetainingCapacity();
        for (self.fmt_lines.items, 0..) |line, line_idx| {
            if (self.line_matches.items.len >= max_hits) break;
            try self.matchLine(gpa, line, line_idx, max_hits - self.line_matches.items.len);
        }

        if (self.line_matches.items.len == 0 and !(self.matches_empty and had_content_below)) {
            return;
        }

        const chunk_rows: usize = @as(usize, y1 - y0) + 1;
        var no_wraps = self.fmt_lines.items.len == chunk_rows;
        if (no_wraps) {
            for (self.fmt_lines.items) |line| {
                if (line.len == 0) {
                    no_wraps = false;
                    break;
                }
            }
        }
        if (!no_wraps) {
            no_wraps = try self.chunkHasNoWraps(gpa, chunk);
        }

        self.logical_rows.clearRetainingCapacity();
        if (no_wraps) {
            try self.logical_rows.ensureTotalCapacity(gpa, chunk_rows);
            for (0..chunk_rows) |offset| {
                const y: u32 = y0 + @as(u32, @intCast(offset));
                self.logical_rows.appendAssumeCapacity(.{ .start_y = y, .end_y = y });
            }
        } else {
            var row = y0;
            while (row <= y1) {
                const start_y = row;
                while (row < y1 and rowWraps(term, row)) : (row += 1) {}
                try self.logical_rows.append(gpa, .{ .start_y = start_y, .end_y = row });
                row += 1;
            }
        }
        const num_logical = self.logical_rows.items.len;
        const any_wrap_in_chunk = num_logical < chunk_rows;

        if (self.fmt_lines.items.len > num_logical) {
            try self.scanLogicalRowsExact(gpa, term, cols, self.logical_rows.items, max_hits, out);
            return;
        }

        const mode_2027 = graphemeModeEnabled(term);
        var mi: usize = 0;
        while (mi < self.line_matches.items.len and out.items.len < max_hits) {
            const line_idx = self.line_matches.items[mi].line_idx;
            var mj = mi + 1;
            while (mj < self.line_matches.items.len and self.line_matches.items[mj].line_idx == line_idx) : (mj += 1) {}
            const span_group = self.line_matches.items[mi..mj];
            mi = mj;

            const rspan = self.logical_rows.items[line_idx];
            const line_text = self.fmt_lines.items[line_idx];
            try self.mapLineMatches(gpa, term, cols, mode_2027, any_wrap_in_chunk, rspan, line_text, span_group, max_hits, out);
        }

        if (self.matches_empty and had_content_below and self.fmt_lines.items.len < num_logical) {
            for (self.logical_rows.items[self.fmt_lines.items.len..]) |rspan| {
                if (out.items.len >= max_hits) break;
                try out.append(gpa, .{
                    .start = .{ .x = 0, .y = rspan.start_y },
                    .end = .{ .x = 0, .y = rspan.start_y },
                });
            }
        }
    }

    fn mapLineMatches(
        self: *OptionsSearch,
        gpa: std.mem.Allocator,
        term: c.GhosttyTerminal,
        cols: u16,
        mode_2027: bool,
        any_wrap_in_chunk: bool,
        rspan: RowSpan,
        line_text: []const u8,
        matches: []const LineMatch,
        max_hits: usize,
        out: *std.ArrayList(SearchHit),
    ) Error!void {
        if (line_text.len == 0) {
            for (matches) |_| {
                if (out.items.len >= max_hits) break;
                try out.append(gpa, .{
                    .start = .{ .x = 0, .y = rspan.start_y },
                    .end = .{ .x = 0, .y = rspan.start_y },
                });
            }
            return;
        }

        // Fast path A: pure printable ASCII on a single physical row. Every byte is 1 narrow cell
        // (`col == byte_offset`), verified on the first match when the chunk had any soft wrap.
        if (rspan.start_y == rspan.end_y and line_text.len <= cols and isPureAscii(line_text)) {
            var verified = !any_wrap_in_chunk;
            if (!verified) {
                const first_off = if (matches[0].start < line_text.len) matches[0].start else line_text.len - 1;
                verified = verifyCellMatches(term, .{ .x = @intCast(first_off), .y = rspan.start_y }, line_text[first_off .. first_off + 1]);
            }
            if (verified) {
                for (matches) |m| {
                    if (out.items.len >= max_hits) break;
                    const sx: u16 = @intCast(if (m.start < line_text.len) m.start else @min(line_text.len, cols - 1));
                    const ex: u16 = if (m.end > m.start) @intCast(m.end - 1) else sx;
                    try out.append(gpa, .{
                        .start = .{ .x = sx, .y = rspan.start_y },
                        .end = .{ .x = ex, .y = rspan.start_y },
                    });
                }
                return;
            }
        }

        // Fast path B: wrapped or non-ASCII line. Predict cell layout with Ghostty's own width
        // tables, then verify every match's boundary cells against the real grid; on any mismatch,
        // fall back to exact cell-by-cell extraction for `[rspan.start_y .. rspan.end_y]`.
        if (try self.buildFastCells(gpa, line_text, cols, rspan.start_y, rspan.end_y, mode_2027)) {
            const cells = self.fast_cells_buf.items;
            if (cells.len > 0) {
                const saved_len = out.items.len;
                var all_verified = true;
                for (matches) |m| {
                    if (out.items.len >= max_hits) break;
                    const hit = mapSpanWithFastCells(cells, line_text, cols, m.start, m.end, &all_verified, term);
                    if (!all_verified) break;
                    try out.append(gpa, hit);
                }
                if (all_verified) return;
                out.items.len = saved_len;
            }
        }

        try self.scanLogicalLineExact(gpa, term, cols, rspan, max_hits, out);
    }

    fn buildFastCells(
        self: *OptionsSearch,
        gpa: std.mem.Allocator,
        line_text: []const u8,
        cols: u16,
        start_y: u32,
        end_y: u32,
        mode_2027: bool,
    ) !bool {
        self.cps_buf.clearRetainingCapacity();
        self.cp_bytes_buf.clearRetainingCapacity();
        self.fast_cells_buf.clearRetainingCapacity();

        var bi: usize = 0;
        while (bi < line_text.len) {
            const seq_len = std.unicode.utf8ByteSequenceLength(line_text[bi]) catch return false;
            if (bi + seq_len > line_text.len) return false;
            const cp = std.unicode.utf8Decode(line_text[bi .. bi + seq_len]) catch return false;
            try self.cps_buf.append(gpa, cp);
            try self.cp_bytes_buf.append(gpa, bi);
            bi += seq_len;
        }
        try self.cp_bytes_buf.append(gpa, line_text.len);

        const cps = self.cps_buf.items;
        const cp_bytes = self.cp_bytes_buf.items;
        var ci: usize = 0;
        var col: u32 = 0;
        var row: u32 = start_y;

        while (ci < cps.len) {
            var width_u8: u8 = 1;
            var consumed: usize = 1;
            if (mode_2027) {
                consumed = c.ghostty_unicode_grapheme_width(cps.ptr + ci, cps.len - ci, &width_u8);
                if (consumed == 0) consumed = 1;
            } else {
                width_u8 = c.ghostty_unicode_codepoint_width(cps[ci]);
            }
            const byte_start = cp_bytes[ci];
            const byte_end = cp_bytes[ci + consumed];
            ci += consumed;

            if (width_u8 == 0) {
                if (self.fast_cells_buf.items.len > 0) {
                    self.fast_cells_buf.items[self.fast_cells_buf.items.len - 1].byte_end = byte_end;
                    continue;
                }
                width_u8 = 1;
            }

            if (col + width_u8 > cols) {
                col = 0;
                row += 1;
                if (row > end_y) return false;
            }
            try self.fast_cells_buf.append(gpa, .{
                .byte_start = byte_start,
                .byte_end = byte_end,
                .x = @intCast(col),
                .y = row,
                .width = width_u8,
            });
            col += width_u8;
        }
        return true;
    }

    fn mapSpanWithFastCells(
        cells: []const FastCell,
        line_text: []const u8,
        cols: u16,
        m_start: usize,
        m_end: usize,
        ok: *bool,
        term: c.GhosttyTerminal,
    ) SearchHit {
        if (m_end == m_start) {
            if (m_start >= line_text.len) {
                const last = cells[cells.len - 1];
                if (!verifyCellMatches(term, .{ .x = last.x, .y = last.y }, line_text[last.byte_start..last.byte_end])) {
                    ok.* = false;
                    return .{ .start = .{ .x = 0, .y = 0 }, .end = .{ .x = 0, .y = 0 } };
                }
                const next_x: u32 = @as(u32, last.x) + last.width;
                const pt: c.GhosttyPointCoordinate = if (next_x < cols)
                    .{ .x = @intCast(next_x), .y = last.y }
                else
                    .{ .x = last.x, .y = last.y };
                return .{ .start = pt, .end = pt };
            }
            const sc = cells[fastCellOf(cells, m_start)];
            const pt: c.GhosttyPointCoordinate = .{ .x = sc.x, .y = sc.y };
            if (!verifyCellMatches(term, pt, line_text[sc.byte_start..sc.byte_end])) {
                ok.* = false;
            }
            return .{ .start = pt, .end = pt };
        }

        const sc = cells[fastCellOf(cells, m_start)];
        const ec = cells[fastCellOf(cells, m_end - 1)];
        const start_pt: c.GhosttyPointCoordinate = .{ .x = sc.x, .y = sc.y };
        const end_pt: c.GhosttyPointCoordinate = .{ .x = ec.x, .y = ec.y };
        if (!verifyCellMatches(term, start_pt, line_text[sc.byte_start..sc.byte_end])) {
            ok.* = false;
            return .{ .start = start_pt, .end = end_pt };
        }
        if ((end_pt.x != start_pt.x or end_pt.y != start_pt.y) and
            !verifyCellMatches(term, end_pt, line_text[ec.byte_start..ec.byte_end]))
        {
            ok.* = false;
        }
        return .{ .start = start_pt, .end = end_pt };
    }

    fn fastCellOf(cells: []const FastCell, byte_offset: usize) usize {
        var lo: usize = 0;
        var hi: usize = cells.len;
        while (lo + 1 < hi) {
            const mid = lo + (hi - lo) / 2;
            if (cells[mid].byte_start <= byte_offset) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    fn exactCellOf(cells: []const ExactCell, byte_offset: usize) usize {
        var lo: usize = 0;
        var hi: usize = cells.len;
        while (lo + 1 < hi) {
            const mid = lo + (hi - lo) / 2;
            if (cells[mid].byte_start <= byte_offset) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    fn scanRangeExact(
        self: *OptionsSearch,
        gpa: std.mem.Allocator,
        term: c.GhosttyTerminal,
        cols: u16,
        y0: u32,
        y1: u32,
        max_hits: usize,
        out: *std.ArrayList(SearchHit),
    ) Error!void {
        self.logical_rows.clearRetainingCapacity();
        var row = y0;
        while (row <= y1) {
            const start_y = row;
            while (row < y1 and rowWraps(term, row)) : (row += 1) {}
            try self.logical_rows.append(gpa, .{ .start_y = start_y, .end_y = row });
            row += 1;
        }
        try self.scanLogicalRowsExact(gpa, term, cols, self.logical_rows.items, max_hits, out);
    }

    fn scanLogicalRowsExact(
        self: *OptionsSearch,
        gpa: std.mem.Allocator,
        term: c.GhosttyTerminal,
        cols: u16,
        rows: []const RowSpan,
        max_hits: usize,
        out: *std.ArrayList(SearchHit),
    ) Error!void {
        for (rows) |rspan| {
            if (out.items.len >= max_hits) break;
            try self.scanLogicalLineExact(gpa, term, cols, rspan, max_hits, out);
        }
    }

    fn scanLogicalLineExact(
        self: *OptionsSearch,
        gpa: std.mem.Allocator,
        term: c.GhosttyTerminal,
        cols: u16,
        rspan: RowSpan,
        max_hits: usize,
        out: *std.ArrayList(SearchHit),
    ) Error!void {
        self.exact_text_buf.clearRetainingCapacity();
        self.exact_cells_buf.clearRetainingCapacity();
        self.pending_spaces_buf.clearRetainingCapacity();

        var row = rspan.start_y;
        while (row <= rspan.end_y) : (row += 1) {
            var col: u16 = 0;
            while (col < cols) : (col += 1) {
                const pt: c.GhosttyPointCoordinate = .{ .x = col, .y = row };
                const ref = gridRefAt(term, pt) orelse break;
                var raw: c.GhosttyCell = undefined;
                var wide: c.GhosttyCellWide = undefined;
                if (c.ghostty_grid_ref_cell(&ref, &raw) != c.GHOSTTY_SUCCESS or
                    c.ghostty_cell_get(raw, c.GHOSTTY_CELL_DATA_WIDE, &wide) != c.GHOSTTY_SUCCESS) break;
                if (wide == c.GHOSTTY_CELL_WIDE_SPACER_TAIL or wide == c.GHOSTTY_CELL_WIDE_SPACER_HEAD) continue;
                const w: u8 = if (wide == c.GHOSTTY_CELL_WIDE_WIDE) 2 else 1;

                var stack: [8]u32 = undefined;
                var points: []u32 = &stack;
                var count: usize = 0;
                var res = c.ghostty_grid_ref_graphemes(&ref, points.ptr, points.len, &count);
                if (res == c.GHOSTTY_OUT_OF_SPACE) {
                    points = try gpa.alloc(u32, count);
                    res = c.ghostty_grid_ref_graphemes(&ref, points.ptr, points.len, &count);
                }
                defer if (points.ptr != &stack) gpa.free(points);
                if (res != c.GHOSTTY_SUCCESS) continue;

                // Match GhosttyFormatter's trim=true semantics: buffer blank/space cells and emit
                // them only when non-space text follows later on the same logical line.
                if (count == 0 or (count == 1 and points[0] == ' ')) {
                    try self.pending_spaces_buf.append(gpa, pt);
                    continue;
                }
                for (self.pending_spaces_buf.items) |sp| {
                    try self.exact_cells_buf.append(gpa, .{
                        .byte_start = self.exact_text_buf.items.len,
                        .at = sp,
                        .width = 1,
                    });
                    try self.exact_text_buf.append(gpa, ' ');
                }
                self.pending_spaces_buf.clearRetainingCapacity();

                try self.exact_cells_buf.append(gpa, .{
                    .byte_start = self.exact_text_buf.items.len,
                    .at = pt,
                    .width = w,
                });
                for (points[0..count]) |cp| {
                    var utf8: [4]u8 = undefined;
                    const len = std.unicode.utf8Encode(@intCast(cp), &utf8) catch continue;
                    try self.exact_text_buf.appendSlice(gpa, utf8[0..len]);
                }
            }
        }

        const line = self.exact_text_buf.items;
        if (line.len > 0) self.seen_non_blank = true;
        if (line.len == 0 and !(self.matches_empty and self.seen_non_blank)) return;

        self.exact_spans_buf.clearRetainingCapacity();
        const remaining = max_hits -| out.items.len;
        if (remaining == 0) return;
        try self.matchLineSpans(gpa, line, &self.exact_spans_buf, remaining);

        const cells = self.exact_cells_buf.items;
        for (self.exact_spans_buf.items) |sp| {
            if (out.items.len >= max_hits) break;
            if (cells.len == 0) {
                try out.append(gpa, .{
                    .start = .{ .x = 0, .y = rspan.start_y },
                    .end = .{ .x = 0, .y = rspan.start_y },
                });
                continue;
            }
            if (sp.end == sp.start) {
                if (sp.start >= line.len) {
                    const last = cells[cells.len - 1];
                    const next_x: u32 = @as(u32, last.at.x) + last.width;
                    const pt: c.GhosttyPointCoordinate = if (next_x < cols)
                        .{ .x = @intCast(next_x), .y = last.at.y }
                    else
                        last.at;
                    try out.append(gpa, .{ .start = pt, .end = pt });
                } else {
                    const pt = cells[exactCellOf(cells, sp.start)].at;
                    try out.append(gpa, .{ .start = pt, .end = pt });
                }
            } else {
                const start_pt = cells[exactCellOf(cells, sp.start)].at;
                const end_pt = cells[exactCellOf(cells, sp.end - 1)].at;
                try out.append(gpa, .{ .start = start_pt, .end = end_pt });
            }
        }
    }

    fn matchLine(self: *OptionsSearch, gpa: std.mem.Allocator, line: []const u8, line_idx: usize, max_count: usize) Error!void {
        if (max_count == 0) return;
        self.exact_spans_buf.clearRetainingCapacity();
        try self.matchLineSpans(gpa, line, &self.exact_spans_buf, max_count);
        for (self.exact_spans_buf.items) |sp| {
            try self.line_matches.append(gpa, .{
                .line_idx = line_idx,
                .start = sp.start,
                .end = sp.end,
            });
        }
    }

    fn matchLineSpans(self: *OptionsSearch, gpa: std.mem.Allocator, line: []const u8, out: *std.ArrayList(ByteSpan), max_count: usize) Error!void {
        if ((self.options & opt_regex) == 0) {
            try self.matchLineLiteral(gpa, line, out, max_count);
        } else {
            try self.matchLineRegex(gpa, line, out, max_count);
        }
    }

    fn matchLineLiteral(self: *OptionsSearch, gpa: std.mem.Allocator, line: []const u8, out: *std.ArrayList(ByteSpan), max_count: usize) Error!void {
        const needle = self.needle.items;
        if (needle.len == 0 or needle.len > line.len) return;
        if (std.mem.findScalar(u8, needle, '\n') != null) return;
        const case_sensitive = (self.options & opt_case) != 0;
        const whole_word = (self.options & opt_word) != 0;

        var pos: usize = 0;
        while (pos + needle.len <= line.len and out.items.len < max_count) {
            const idx = (if (case_sensitive)
                std.mem.findPos(u8, line, pos, needle)
            else
                std.ascii.findIgnoreCasePos(line, pos, needle)) orelse break;
            const end = idx + needle.len;
            if (!whole_word or self.hasWordBoundaries(line, idx, end)) {
                try out.append(gpa, .{ .start = idx, .end = end });
            }
            // Advance by one code point past the match start (overlapping literal scan), matching
            // libghostty-vt's sliding_window.zig (`data_offset = start - prune + 1`) so Case only
            // changes case sensitivity relative to mask 0 (#928).
            pos = nextCodepointOffset(line, idx);
        }
    }

    fn matchLineRegex(self: *OptionsSearch, gpa: std.mem.Allocator, line: []const u8, out: *std.ArrayList(ByteSpan), max_count: usize) Error!void {
        const code = self.compiled orelse return;
        const md = self.match_data orelse return;
        const whole_word = (self.options & opt_word) != 0;
        const subject_ptr: [*]const u8 = if (line.len > 0) line.ptr else &empty_subject;

        var offset: usize = 0;
        var prev_was_empty = false;
        while (offset <= line.len and out.items.len < max_count) {
            var flags: u32 = pcre2.PCRE2_NO_UTF_CHECK;
            if (prev_was_empty) {
                flags |= pcre2.PCRE2_NOTEMPTY_ATSTART | pcre2.PCRE2_ANCHORED;
            }
            const rc = pcre2.pcre2_match_8(
                code,
                subject_ptr,
                line.len,
                offset,
                flags,
                md,
                self.match_ctx,
            );
            if (rc == pcre2.PCRE2_ERROR_NOMATCH) {
                if (prev_was_empty) {
                    prev_was_empty = false;
                    if (offset >= line.len) break;
                    offset = nextCodepointOffset(line, offset);
                    continue;
                }
                break;
            }
            if (rc < 0) {
                if (rc == pcre2.PCRE2_ERROR_MATCHLIMIT or
                    rc == pcre2.PCRE2_ERROR_DEPTHLIMIT or
                    rc == pcre2.PCRE2_ERROR_HEAPLIMIT)
                {
                    // A resource limit stopped the scan, so the count is incomplete. Reporting the
                    // hits found so far (often none) would read as "No matches", and keeping the
                    // segments would repaint them when the viewport scrolls. Clear every segment and
                    // cache the refusal until the needle or mask changes (#928).
                    self.stats.limit_hits += 1;
                    self.clearMatchSegments();
                    self.clearHistoryAnchors();
                    self.clearTrackedSelection();
                    self.limit_failed = true;
                    return error.SearchUnavailable;
                }
                break;
            }

            const ovec = pcre2.pcre2_get_ovector_pointer_8(md);
            const m_start = ovec[0];
            const m_end = ovec[1];
            const pcre2_unset: usize = std.math.maxInt(usize);
            if (m_start == pcre2_unset or m_end == pcre2_unset or m_start > m_end or m_end > line.len) break;

            // Enforce the exact word boundary rule even when `compiled_word_wrapped` is true
            // (protects against `\K` resetting the match start inside a pattern) or when wrapping
            // fell back to the standalone pattern.
            if (whole_word and !self.hasWordBoundaries(line, m_start, m_end)) {
                prev_was_empty = false;
                if (m_start >= line.len) break;
                offset = nextCodepointOffset(line, m_start);
                continue;
            }

            try out.append(gpa, .{ .start = m_start, .end = m_end });
            if (m_end == m_start) {
                offset = m_end;
                prev_was_empty = true;
            } else {
                offset = m_end;
                prev_was_empty = false;
            }
        }
    }

    /// True iff `[m_start, m_end)` sits at a logical-line edge or beside a non-word code point on
    /// both sides. For a zero-length match (`m_start == m_end`), both sides are checked.
    pub fn hasWordBoundaries(self: *OptionsSearch, line: []const u8, m_start: usize, m_end: usize) bool {
        if (prevCodepointSlice(line, m_start)) |prev| {
            if (self.isWordSlice(prev)) return false;
        }
        if (nextCodepointSlice(line, m_end)) |next| {
            if (self.isWordSlice(next)) return false;
        }
        return true;
    }

    /// Exact word-character predicate: Unicode Letter (`\p{L}`), Unicode Number (`\p{N}`), or `_`.
    fn isWordSlice(self: *OptionsSearch, cp_utf8: []const u8) bool {
        if (cp_utf8.len == 0) return false;
        if (cp_utf8.len == 1 and cp_utf8[0] < 0x80) {
            return isAsciiWord(cp_utf8[0]);
        }
        const re = self.word_char_re orelse return false;
        const md = self.word_match_data orelse return false;
        const rc = pcre2.pcre2_match_8(
            re,
            cp_utf8.ptr,
            cp_utf8.len,
            0,
            pcre2.PCRE2_NO_UTF_CHECK,
            md,
            null,
        );
        return rc >= 0;
    }

    fn trackSelection(self: *OptionsSearch, term: c.GhosttyTerminal, hit: SearchHit) void {
        const start_ok = pinTracked(&self.selected_start_ref, term, hit.start);
        const end_ok = pinTracked(&self.selected_end_ref, term, hit.end);
        if (start_ok and end_ok) {
            self.had_tracked_selection = true;
        } else {
            self.clearTrackedSelection();
        }
    }

    fn resolveTrackedHit(self: *const OptionsSearch) ?SearchHit {
        if (!self.had_tracked_selection or self.selected_start_ref == null or self.selected_end_ref == null) return null;
        var hit: SearchHit = undefined;
        if (c.ghostty_tracked_grid_ref_point(self.selected_start_ref, c.GHOSTTY_POINT_TAG_SCREEN, &hit.start) != c.GHOSTTY_SUCCESS) return null;
        if (c.ghostty_tracked_grid_ref_point(self.selected_end_ref, c.GHOSTTY_POINT_TAG_SCREEN, &hit.end) != c.GHOSTTY_SUCCESS) return null;
        return hit;
    }

    fn findMatchIndex(self: *const OptionsSearch, target: SearchHit) ?usize {
        // 1. active_matches (descending by start.y).
        const active = self.active_matches.items;
        if (active.len > 0) {
            var lo: usize = 0;
            var hi: usize = active.len;
            while (lo < hi) {
                const mid = lo + (hi - lo) / 2;
                if (active[mid].start.y > target.start.y) lo = mid + 1 else hi = mid;
            }
            var i = lo;
            while (i < active.len and active[i].start.y == target.start.y) : (i += 1) {
                if (std.meta.eql(active[i], target)) return i;
            }
        }

        const abs_target = AbsHit.fromScreen(target, self.evicted_total);
        const n_act = active.len;

        // 2. hist_streamed (ascending by start_y).
        const streamed = self.hist_streamed.items[self.hist_streamed_head..];
        if (streamed.len > 0) {
            var lo: usize = 0;
            var hi: usize = streamed.len;
            while (lo < hi) {
                const mid = lo + (hi - lo) / 2;
                if (streamed[mid].start_y < abs_target.start_y) lo = mid + 1 else hi = mid;
            }
            var i = lo;
            while (i < streamed.len and streamed[i].start_y == abs_target.start_y) : (i += 1) {
                if (std.meta.eql(streamed[i], abs_target)) {
                    return n_act + (streamed.len - 1 - i);
                }
            }
        }

        // 3. hist_backfill (descending by start_y).
        const backfill = self.hist_backfill.items;
        if (backfill.len > 0) {
            var lo: usize = 0;
            var hi: usize = backfill.len;
            while (lo < hi) {
                const mid = lo + (hi - lo) / 2;
                if (backfill[mid].start_y > abs_target.start_y) lo = mid + 1 else hi = mid;
            }
            var i = lo;
            while (i < backfill.len and backfill[i].start_y == abs_target.start_y) : (i += 1) {
                if (std.meta.eql(backfill[i], abs_target)) {
                    return n_act + streamed.len + i;
                }
            }
        }
        return null;
    }
};

fn isAsciiWord(b: u8) bool {
    return (b >= 'a' and b <= 'z') or
        (b >= 'A' and b <= 'Z') or
        (b >= '0' and b <= '9') or
        b == '_';
}

fn isPureAscii(bytes: []const u8) bool {
    for (bytes) |b| {
        if (b < 0x20 or b >= 0x7f) return false;
    }
    return true;
}

fn nextCodepointOffset(bytes: []const u8, offset: usize) usize {
    if (offset >= bytes.len) return bytes.len;
    const len = std.unicode.utf8ByteSequenceLength(bytes[offset]) catch 1;
    return @min(offset + len, bytes.len);
}

fn prevCodepointSlice(bytes: []const u8, offset: usize) ?[]const u8 {
    if (offset == 0 or offset > bytes.len) return null;
    var start = offset - 1;
    var steps: usize = 0;
    while (start > 0 and steps < 3 and (bytes[start] & 0xC0) == 0x80) {
        start -= 1;
        steps += 1;
    }
    return bytes[start..offset];
}

fn nextCodepointSlice(bytes: []const u8, offset: usize) ?[]const u8 {
    if (offset >= bytes.len) return null;
    const len = std.unicode.utf8ByteSequenceLength(bytes[offset]) catch 1;
    const end = @min(offset + len, bytes.len);
    return bytes[offset..end];
}

fn gridRefAt(term: c.GhosttyTerminal, pt: c.GhosttyPointCoordinate) ?c.GhosttyGridRef {
    var ref: c.GhosttyGridRef = .{};
    const point: c.GhosttyPoint = .{ .tag = c.GHOSTTY_POINT_TAG_SCREEN, .value = .{ .coordinate = pt } };
    if (c.ghostty_terminal_grid_ref(term, point, &ref) != c.GHOSTTY_SUCCESS) return null;
    return ref;
}

fn rowWraps(term: c.GhosttyTerminal, y: u32) bool {
    const ref = gridRefAt(term, .{ .x = 0, .y = y }) orelse return false;
    var raw_row: c.GhosttyRow = undefined;
    var wraps = false;
    if (c.ghostty_grid_ref_row(&ref, &raw_row) != c.GHOSTTY_SUCCESS or
        c.ghostty_row_get(raw_row, c.GHOSTTY_ROW_DATA_WRAP, &wraps) != c.GHOSTTY_SUCCESS) return false;
    return wraps;
}

fn graphemeModeEnabled(term: c.GhosttyTerminal) bool {
    var query: c.GhosttyTerminalModeConfig = .{
        .mode = c.ghostty_mode_new(2027, false),
        .value = false,
    };
    return c.ghostty_terminal_get(term, c.GHOSTTY_TERMINAL_DATA_MODE, &query) == c.GHOSTTY_SUCCESS and query.value;
}

fn verifyCellMatches(term: c.GhosttyTerminal, pt: c.GhosttyPointCoordinate, expected_utf8: []const u8) bool {
    const ref = gridRefAt(term, pt) orelse return false;
    var raw: c.GhosttyCell = undefined;
    var wide: c.GhosttyCellWide = undefined;
    if (c.ghostty_grid_ref_cell(&ref, &raw) != c.GHOSTTY_SUCCESS or
        c.ghostty_cell_get(raw, c.GHOSTTY_CELL_DATA_WIDE, &wide) != c.GHOSTTY_SUCCESS) return false;
    if (wide == c.GHOSTTY_CELL_WIDE_SPACER_TAIL or wide == c.GHOSTTY_CELL_WIDE_SPACER_HEAD) return false;

    var cps: [16]u32 = undefined;
    var count: usize = 0;
    const res = c.ghostty_grid_ref_graphemes(&ref, &cps, cps.len, &count);
    if (res != c.GHOSTTY_SUCCESS) return false;
    if (count == 0) return std.mem.eql(u8, expected_utf8, " ");

    var encoded: [64]u8 = undefined;
    var pos: usize = 0;
    for (cps[0..count]) |cp| {
        if (pos + 4 > encoded.len) return false;
        const n = std.unicode.utf8Encode(@intCast(cp), encoded[pos..]) catch return false;
        pos += n;
    }
    return std.mem.eql(u8, expected_utf8, encoded[0..pos]);
}
