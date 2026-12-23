//! Links in terminal text: what a tap on a line of output points at.
//!
//! `find` reads one logical line (the rows a soft wrap joined) and the byte offset of the
//! tapped cell. It finds the run of characters around the tap that links can be made of,
//! then looks in that run for, in this order: a URL with a scheme, a loopback address with a
//! port and no scheme (`localhost:3000`), and a file path. Closing punctuation of the sentence
//! around a link is not part of it. A space ends a link, but for a path that surely goes on after
//! it (`findSpaced`). Nothing here checks that a path exists: the caller asks the machine the
//! terminal runs on.
const std = @import("std");
const builtin = @import("builtin");

/// The bytes read for paths that hold spaces. Only tests count them: a line can hold 26,000 bytes,
/// and a finger that comes down waits for the answer.
pub var looked: usize = 0;

fn look(bytes: usize) void {
    if (builtin.is_test) looked += bytes;
}

pub const Kind = enum {
    /// A URL to open as it is: web, mail, or a scheme another app handles.
    url,
    /// An http(s) URL to this machine's loopback, which only the terminal's machine can reach.
    localhost,
    /// A `file:` URL or a path on the terminal's machine.
    file,
};

pub const Match = struct {
    /// Bytes of the link in the line, for marking it: `text[start..end]`.
    start: usize,
    end: usize,
    /// The link's target is `text[start..target_end]`: a path's `:line:col` is left out.
    target_end: usize,
    kind: Kind,
    /// A bare loopback address (`localhost:3000`): the target needs `http://` before it.
    scheme_missing: bool = false,
    /// A path's line and column after it (`a.kt:12:3`); 0 when it has none.
    line: u32 = 0,
    col: u32 = 0,
};

/// The link around the byte `at` of `text`, if any.
pub fn find(text: []const u8, at: usize) ?Match {
    if (at >= text.len) return null;
    const run = runAround(text, at) orelse return findSpaced(text, at); // on a space
    if (findUrl(text, run, at)) |m| return m;
    if (findLoopback(text, run, at)) |m| return m;
    return findSpaced(text, at) orelse findPath(text, run, at);
}

/// The first URL with a scheme in `text` at or after the byte `from`, for a text whose links are
/// all wanted (a host's login message). Ask again from its end for the next one.
pub fn nextUrl(text: []const u8, from: usize) ?Match {
    var start = from;
    while (nextRun(text, start)) |run| : (start = run.end) {
        if (findUrl(text, run, null)) |m| return m;
    }
    return null;
}

/// How a link target given whole (an OSC 8 hyperlink) is opened.
pub fn classify(uri: []const u8) Kind {
    const colon = std.mem.indexOfScalar(u8, uri, ':') orelse return .file;
    const scheme = uri[0..colon];
    if (std.ascii.eqlIgnoreCase(scheme, "file")) return .file;
    if ((std.ascii.eqlIgnoreCase(scheme, "http") or std.ascii.eqlIgnoreCase(scheme, "https")) and
        std.mem.startsWith(u8, uri[colon + 1 ..], "//") and isLoopbackHost(hostOf(uri[colon + 3 ..])))
        return .localhost;
    return .url;
}

const Run = struct { start: usize, end: usize };

/// What a character is to a run of link characters.
const Class = enum { separator, ascii_alnum, ascii_other, letter };

fn classOf(bytes: []const u8) Class {
    if (!linkChar(bytes)) return .separator;
    if (bytes.len > 1) return .letter;
    return if (isAlnum(bytes[0])) .ascii_alnum else .ascii_other;
}

/// The run of link characters that holds `at`, or null when `at` is on a separator.
fn runAround(text: []const u8, at: usize) ?Run {
    var from: usize = 0;
    while (nextRun(text, from)) |run| : (from = run.end) {
        if (at < run.end) return if (at >= run.start) run else null;
    }
    return null;
}

/// The first run of link characters at or after `from`, where a run starts. A letter beyond ASCII
/// right after an ASCII letter or digit, or the other way round, also ends a run: Korean writes
/// its particles onto the word before (`https://x.com/a에서`, `README.md를`). After `/`, `?` or
/// `=` such letters stay: they are the link's own text (`/wiki/한글`).
fn nextRun(text: []const u8, from: usize) ?Run {
    var start = from;
    var prev: Class = .separator;
    var i = from;
    while (i < text.len) {
        const len = std.unicode.utf8ByteSequenceLength(text[i]) catch 1;
        const next = @min(i + len, text.len);
        const class = classOf(text[i..next]);
        const glued = (prev == .ascii_alnum and class == .letter) or (prev == .letter and class == .ascii_alnum);
        if (class == .separator or glued) {
            if (i > start) return .{ .start = start, .end = i };
            start = next;
        }
        prev = class;
        i = next;
    }
    return if (start < text.len) .{ .start = start, .end = text.len } else null;
}

/// One encoded character that a link can contain. Beyond ASCII only letters count, so the
/// borders and bullets that programs draw around a link end it. So does a character cut at the end
/// of the text.
fn linkChar(bytes: []const u8) bool {
    if (bytes.len == 1) return switch (bytes[0]) {
        'A'...'Z', 'a'...'z', '0'...'9' => true,
        '-', '.', '_', '~', ':', '/', '?', '#', '[', ']', '@', '!', '$', '&', '(', ')', '*', '+', ',', ';', '=', '%' => true,
        else => false,
    };
    if (!std.unicode.utf8ValidateSlice(bytes)) return false;
    const cp = std.unicode.utf8Decode(bytes) catch return false;
    return switch (cp) {
        0x00C0...0x024F, // Latin letters with marks
        0x0300...0x036F, // combining marks
        0x0370...0x052F, // Greek, Cyrillic
        0x0590...0x08FF, // Hebrew, Arabic
        0x0900...0x0DFF, // Indic scripts
        0x0E00...0x0EFF, // Thai, Lao
        0x1100...0x11FF, // Hangul jamo
        0x3040...0x30FF, // kana
        0x3130...0x318F, // Hangul compatibility jamo
        0x3400...0x9FFF, // CJK ideographs
        0xAC00...0xD7AF, // Hangul syllables
        => true,
        else => false,
    };
}

fn isAlnum(b: u8) bool {
    return std.ascii.isAlphanumeric(b);
}

/// Sentence punctuation after a link, and closers it did not open: `text[start..end]` without them.
fn trimEnd(text: []const u8, start: usize, end: usize) usize {
    var e = end;
    while (e > start) {
        const last = text[e - 1];
        const drop = switch (last) {
            '.', ',', ';', ':', '!', '?' => true,
            ')' => std.mem.count(u8, text[start..e], ")") > std.mem.count(u8, text[start..e], "("),
            ']' => std.mem.count(u8, text[start..e], "]") > std.mem.count(u8, text[start..e], "["),
            else => false,
        };
        if (!drop) break;
        e -= 1;
    }
    return e;
}

/// Schemes whose URLs have no `//` that still read as links.
const opaque_schemes = [_][]const u8{ "mailto", "tel", "sms", "file", "news", "magnet" };

/// The URL of `run` that holds `at`; without `at`, the first one.
fn findUrl(text: []const u8, run: Run, at: ?usize) ?Match {
    var p = run.start;
    while (p < run.end) : (p += 1) {
        if (!std.ascii.isAlphabetic(text[p]) or (p > run.start and isAlnum(text[p - 1]))) continue;
        var colon = p + 1;
        while (colon < run.end and (isAlnum(text[colon]) or text[colon] == '+' or text[colon] == '.' or text[colon] == '-')) colon += 1;
        if (colon >= run.end or text[colon] != ':') continue;
        const scheme = text[p..colon];
        const slashes = std.mem.startsWith(u8, text[colon + 1 .. run.end], "//");
        if (!slashes and !isOpaque(scheme)) continue;
        const body = colon + 1 + @as(usize, if (slashes) 2 else 0);
        const end = trimEnd(text, p, run.end);
        if (end <= body) continue;
        if (at) |i| if (i < p or i >= end) continue;
        return .{ .start = p, .end = end, .target_end = end, .kind = classify(text[p..end]) };
    }
    return null;
}

fn isOpaque(scheme: []const u8) bool {
    for (opaque_schemes) |s| if (std.ascii.eqlIgnoreCase(scheme, s)) return true;
    return false;
}

/// The host of a URL's authority (`user@host:port/…` → `host`, `[::1]:80` → `::1`).
fn hostOf(authority_and_rest: []const u8) []const u8 {
    const end = std.mem.indexOfAny(u8, authority_and_rest, "/?#") orelse authority_and_rest.len;
    var auth = authority_and_rest[0..end];
    if (std.mem.lastIndexOfScalar(u8, auth, '@')) |i| auth = auth[i + 1 ..];
    if (auth.len > 0 and auth[0] == '[') {
        const close = std.mem.indexOfScalar(u8, auth, ']') orelse return auth[1..];
        return auth[1..close];
    }
    return auth[0 .. std.mem.indexOfScalar(u8, auth, ':') orelse auth.len];
}

fn isLoopbackHost(host: []const u8) bool {
    if (std.ascii.eqlIgnoreCase(host, "localhost") or std.mem.eql(u8, host, "::1") or std.mem.eql(u8, host, "0.0.0.0")) return true;
    if (host.len > ".localhost".len and std.ascii.endsWithIgnoreCase(host, ".localhost")) return true;
    if (!std.mem.startsWith(u8, host, "127.")) return false;
    for (host) |b| if (!std.ascii.isDigit(b) and b != '.') return false;
    return true;
}

const loopback_prefixes = [_][]const u8{ "localhost:", "127.0.0.1:", "0.0.0.0:", "[::1]:" };

fn findLoopback(text: []const u8, run: Run, at: usize) ?Match {
    var p = run.start;
    while (p < run.end) : (p += 1) {
        if (p > run.start and isAlnum(text[p - 1])) continue;
        const prefix = for (loopback_prefixes) |pre| {
            if (std.ascii.startsWithIgnoreCase(text[p..run.end], pre)) break pre;
        } else continue;
        var e = p + prefix.len;
        const digits = e;
        while (e < run.end and std.ascii.isDigit(text[e])) e += 1;
        if (e == digits) continue;
        if (e < run.end and text[e] == '/') e = trimEnd(text, p, run.end);
        if (at < p or at >= e) continue;
        return .{ .start = p, .end = e, .target_end = e, .kind = .localhost, .scheme_missing = true };
    }
    return null;
}

fn findPath(text: []const u8, run: Run, at: usize) ?Match {
    // An option's value or one item of a list: `--out=dist/app.js`, `a.kt,b.kt`.
    var start = run.start;
    var end = run.end;
    var i = run.start;
    while (i < run.end) : (i += 1) {
        if (text[i] != '=' and text[i] != ',') continue;
        if (i < at) start = i + 1 else {
            end = i;
            break;
        }
    }
    while (start < end and (text[start] == '(' or text[start] == '[')) start += 1;
    end = trimEnd(text, start, end);
    if (start >= end or at < start or at >= end) return null;

    const m = withPosition(text, start, end);
    return if (isPath(text[start..m.target_end])) m else null;
}

/// The path `text[start..end]`, its line and column kept apart: `path:line` or `path:line:col`.
fn withPosition(text: []const u8, start: usize, end: usize) Match {
    var m: Match = .{ .start = start, .end = end, .target_end = end, .kind = .file };
    var numbers: [2]u32 = .{ 0, 0 };
    var count: usize = 0;
    var e = end;
    while (count < 2) {
        var d = e;
        while (d > start and std.ascii.isDigit(text[d - 1])) d -= 1;
        if (d == e or d <= start + 1 or text[d - 1] != ':') break;
        numbers[count] = std.fmt.parseInt(u32, text[d..e], 10) catch break;
        count += 1;
        e = d - 1;
    }
    if (count > 0) {
        m.target_end = e;
        m.line = numbers[count - 1];
        m.col = if (count == 2) numbers[0] else 0;
    }
    return m;
}

fn isPath(path: []const u8) bool {
    if (std.mem.indexOfScalar(u8, path, ':') != null) return false;
    if (!hasLetter(path)) return false;
    if (std.mem.indexOfScalar(u8, path, '/') != null) return true;
    // A bare name with an extension: `build.zig`, not `e.g` or `1.2`.
    const dot = std.mem.lastIndexOfScalar(u8, path, '.') orelse return false;
    const name = path[0..dot];
    const ext = path[dot + 1 ..];
    if (!isExtension(ext)) return false;
    // `.env` is a name; `x.c` is too short to tell from an abbreviation.
    return name.len >= 2 or (name.len == 0 and ext.len >= 2);
}

/// Up to eight letters and digits, a letter among them.
fn isExtension(ext: []const u8) bool {
    if (ext.len > 8) return false;
    var letter = false;
    for (ext) |b| {
        if (!isAlnum(b)) return false;
        if (std.ascii.isAlphabetic(b)) letter = true;
    }
    return letter;
}

/// The longest path with spaces, in bytes, as macOS has it. Every search for one ends there, so that
/// a long line of hostile text is not read again for each of its words.
const max_spaced = 1024;

/// The path around `at` that holds spaces: one between quotes (`quotedPath`), or one that goes on
/// after a space (`joinedPath`). Null for a path without a space, which `findPath` reads.
fn findSpaced(text: []const u8, at: usize) ?Match {
    var from: usize = 0;
    while (nextRun(text, from)) |run| : (from = run.end) {
        if (run.start > at) break;
        if (run.end + max_spaced < at) continue;
        const m = quotedPath(text, run.start) orelse joinedPath(text, run) orelse continue;
        if (at >= m.start and at < m.end) return m;
    }
    return null;
}

/// The path that starts in `run` and goes on over single spaces (`/home/My Docs/a.txt`). A wrong
/// join costs more than a missed one: it takes the tap from two links that worked. So nothing is
/// joined to a command's argument, the words at a space must read as one name (`mayGoOn`,
/// `goesOn`), and the last one must end in a file's name. In 3 million lines of manuals, logs and
/// documents, a word in small letters after a path was nearly always its argument, the next path
/// or the rest of a sentence. Two paths with capitals still read as one: `wc ~/Notes Docs/a.md`.
fn joinedPath(text: []const u8, run: Run) ?Match {
    // The last item of a list or the value of an option, as in `findPath`.
    var start = run.start;
    for (run.start..run.end) |i| {
        if (text[i] == '=' or text[i] == ',') start = i + 1;
    }
    while (start < run.end and (text[start] == '(' or text[start] == '[')) start += 1;
    if (!isRooted(text[start..run.end]) or run.end - start > max_spaced) return null;
    if (run.end == text.len or text[run.end] != ' ') return null;
    look(run.end - start);
    if (trimEnd(text, start, run.end) != run.end or isArgument(text[0..start])) return null;
    // A path inside an address: `https://x.com/login?next=/app/Home`.
    if (findUrl(text, run, start) != null or findLoopback(text, run, start) != null) return null;

    var end = run.end;
    var before = nameOf(text[start..end]);
    var folders = true; // every word after a space holds a `/`
    var found: ?Match = null;
    while (mayGoOn(text[start..end]) and isName(before) and end < text.len and text[end] == ' ') {
        const word = nextRun(text, end + 1) orelse break;
        if (word.start != end + 1 or word.end - start > max_spaced) break;
        look(word.end - start);
        const m = withPosition(text, start, trimEnd(text, start, word.end));
        const next = text[word.start..m.target_end];
        if (!goesOn(before, next)) break;
        // Another word tells too little: `My File.txt`, but also `~/Makefile README.md`. It counts
        // where the line holds the path and nothing else, as `find` prints it.
        folders = folders and std.mem.indexOfScalar(u8, next, '/') != null;
        if (isFileName(next) and (folders or isBlank(text[0..start]) and isBlank(text[m.end..]))) found = m;
        // Punctuation or a line number after the word ends the path.
        if (m.target_end != word.end) break;
        end = word.end;
        before = nameOf(next);
    }
    return found;
}

fn isBlank(text: []const u8) bool {
    return std.mem.indexOfNone(u8, text, " ") == null;
}

/// Commands that are given more than one path.
const path_commands = [_][]const u8{ "cp", "mv", "ln", "diff", "cmp", "rsync", "scp", "install" };

/// Whether the path after `text` is a command's argument, which another may follow: the word before
/// it is an option or such a command.
fn isArgument(text: []const u8) bool {
    const near = text[text.len -| max_spaced..];
    look(near.len);
    const line = std.mem.trimEnd(u8, near, " ");
    const word = line[if (std.mem.lastIndexOfScalar(u8, line, ' ')) |i| i + 1 else 0..];
    if (std.mem.startsWith(u8, word, "-") and hasLetter(word)) return true;
    for (path_commands) |c| if (std.mem.eql(u8, word, c)) return true;
    return false;
}

/// The marks that open and close a quoted path; the first are quotes inside a JSON string.
const quotes = [_][2][]const u8{ .{ "\\\"", "\\\"" }, .{ "\"", "\"" }, .{ "'", "'" }, .{ "`", "`" }, .{ "‘", "’" }, .{ "“", "”" } };

/// The path from `start` to the quote that closes the one right before it, when it holds a space.
/// Quotes also hold commands and sentences: null for a word that starts as an argument does, for a
/// word in small letters that may be one (`mayBeArgument`), for a character of the shell or of a
/// pattern, and when the last word does not end a path.
fn quotedPath(text: []const u8, start: usize) ?Match {
    if (!isRooted(text[start..])) return null;
    const open, const close = for (quotes) |q| {
        if (std.mem.endsWith(u8, text[0..start], q[0])) break q;
    } else return null;
    // After a letter it is an apostrophe or the end of another quote.
    if (start > open.len and isAlnum(text[start - open.len - 1])) return null;
    // A command: `sh -c '/home/me/build src/main.c'`.
    if (std.mem.endsWith(u8, text[0 .. start - open.len], " -c ")) return null;
    const near = text[start..@min(text.len, start + max_spaced + close.len)];
    look(near.len);
    const end = start + (std.mem.indexOf(u8, near, close) orelse return null);
    if (trimEnd(text, start, end) != end) return null;
    const m = withPosition(text, start, end);
    const path = text[start..m.target_end];
    if (!isQuotable(path)) return null;

    var space: ?usize = std.mem.indexOfScalar(u8, path, ' ') orelse return null;
    var word: []const u8 = "";
    var capitals = true;
    while (space) |i| {
        if (!mayGoOn(path[0..i])) return null;
        space = std.mem.indexOfScalarPos(u8, path, i + 1, ' ');
        word = path[i + 1 .. space orelse path.len];
        if (word.len == 0 or std.mem.indexOfScalar(u8, "/~.", word[0]) != null) return null;
        // An option; a dash alone stands between two names.
        if (word[0] == '-' and word.len > 1) return null;
        const only = space == null and std.mem.indexOfScalar(u8, path[0..i], ' ') == null;
        if (mayBeArgument(nameOf(path[0..i]), word, only)) return null;
        capitals = capitals and isCapitalized(nameOf(path[0..i])) and isCapitalized(word);
    }
    // `'/c/Program Files'` is a folder; `'/home/me is missing'` is a sentence.
    return if (capitals or isFileName(word) or std.mem.indexOfScalar(u8, word, '/') != null) m else null;
}

/// Whether `word`, after the name `before` in quotes, may be a command's argument or a word of a
/// sentence as well as the rest of the name. A word that starts as a name does (`startsName`) is the
/// rest of it, and so is one after a capital: `My docs/a.txt`. Without a capital nothing tells
/// `my file.txt` from `run file.txt`: the `only` word after a space counts as a file's own name, but
/// one in a folder only after a single letter, which names no program: `b c/d.txt`, not
/// `run dist/server.js`.
fn mayBeArgument(before: []const u8, word: []const u8, only: bool) bool {
    if (startsName(word) or word[0] == '-' or word[0] == '[') return false;
    if (std.mem.indexOfScalar(u8, word, '/') == null) return !(hasCapital(before) or (only and isFileName(word)));
    // `Makefile is older than src/a.c`: the capital must stand right before the word.
    const last = before[if (std.mem.lastIndexOfScalar(u8, before, ' ')) |i| i + 1 else 0..];
    return !(hasCapital(last) or (only and before.len == 1));
}

fn hasCapital(text: []const u8) bool {
    for (text) |b| if (std.ascii.isUpper(b)) return true;
    return false;
}

/// Whether a path between quotes may hold all of `path`: no mark of the shell, of a pattern or of
/// a sentence's colon.
fn isQuotable(path: []const u8) bool {
    var i: usize = 0;
    while (i < path.len) {
        const len = std.unicode.utf8ByteSequenceLength(path[i]) catch return false;
        const char = path[i..@min(i + len, path.len)];
        if (!linkChar(char) and path[i] != ' ' and path[i] != '\'') return false;
        if (std.mem.indexOfScalar(u8, ":=;*?$", path[i]) != null) return false;
        i += len;
    }
    return true;
}

/// Folders of programs: what follows a program's path is its argument.
const program_folders = [_][]const u8{ "bin", ".bin", "sbin", "libexec", "MacOS" };

/// Whether a space after `path` can stand inside its last name: the path is from the root or the
/// home folder, and that name is no file with an extension and no program.
fn mayGoOn(path: []const u8) bool {
    if (!isRooted(path)) return false;
    const name = nameOf(path);
    const folder = path[0 .. path.len - name.len - 1];
    // One name below the root is rather an option or a route: `/F Makefile.vc`.
    if (folder.len == 0 or name.len == 0) return false;
    for (program_folders) |f| if (std.mem.eql(u8, nameOf(folder), f)) return false;
    return !isExtension(extensionOf(name));
}

/// Whether `path` starts at the root or in the home folder, and is no comment (`//`).
fn isRooted(path: []const u8) bool {
    return (std.mem.startsWith(u8, path, "/") and !std.mem.startsWith(u8, path, "//")) or std.mem.startsWith(u8, path, "~/");
}

/// Korean particles that a sentence writes onto the name before them.
const particles = [_][]const u8{ "에서", "에", "와", "과", "를", "을", "는", "은", "의", "로", "으로", "이", "가", "도", "만", "까지", "부터" };

/// Whether `name` ends in a particle after another Hangul syllable: `프로젝트에서`. The next path
/// follows it. A name can end in the same syllable (`회의`): then its space stays the end.
fn hasParticle(name: []const u8) bool {
    for (particles) |particle| {
        if (!std.mem.endsWith(u8, name, particle)) continue;
        const stem = name[0 .. name.len - particle.len];
        if (stem.len < 3) continue;
        const end = stem[stem.len - 3 ..];
        if (end[0] & 0xF0 != 0xE0) continue; // not one letter of three bytes, as Hangul is
        const last = std.unicode.utf8Decode(end) catch continue;
        if (last >= 0xAC00 and last <= 0xD7A3) return true;
    }
    return false;
}

/// Whether `next`, one space after the name `before`, reads as the rest of that name and what is
/// below it: `Docs/a.txt`.
fn goesOn(before: []const u8, next: []const u8) bool {
    if (!isName(next)) return false;
    // A file's whole name without an extension: `Makefile`, `Dockerfile`.
    if (std.mem.endsWith(u8, before, "file")) return false;
    if (hasParticle(before)) return false;
    if (std.mem.count(u8, next, "(") != std.mem.count(u8, next, ")")) return false;
    // The same name again is a second path: `Makefile Makefile.bak`, `Data Backup/Data.tar`.
    var names = std.mem.splitScalar(u8, next, '/');
    while (names.next()) |name| {
        const stem = name[0 .. std.mem.lastIndexOfScalar(u8, name, '.') orelse name.len];
        if (std.mem.eql(u8, stem, before)) return false;
    }
    return true;
}

/// What follows the last `/` of `path`.
fn nameOf(path: []const u8) []const u8 {
    return path[if (std.mem.lastIndexOfScalar(u8, path, '/')) |i| i + 1 else 0..];
}

/// What follows the last dot of `name`; empty when it has none or only starts with one (`.config`).
fn extensionOf(name: []const u8) []const u8 {
    const dot = std.mem.lastIndexOfScalar(u8, name, '.') orelse return "";
    return if (dot == 0) "" else name[dot + 1 ..];
}

/// Whether `word` ends in a file's name: its extension is no part of a size, a version or an
/// abbreviation (`10.5T`, `Release/2.x`, `U.S`).
fn isFileName(word: []const u8) bool {
    const name = nameOf(word);
    const ext = extensionOf(name);
    if (ext.len == 0 or !std.ascii.isAlphabetic(ext[0]) or !isExtension(ext)) return false;
    // One letter is enough after a longer name, as in `isPath`, and for a file in a folder: `Docs/a.c`.
    const stem = name[0 .. name.len - ext.len - 1];
    return ext.len >= 2 or (hasLetter(stem) and (stem.len >= 2 or name.len < word.len));
}

/// Whether `word` reads as a part of a name: it holds only what names hold, and starts as one
/// does: with a capital, a digit, a letter beyond ASCII, whose case is not read, or a bracket
/// (`(x86)`).
fn isName(word: []const u8) bool {
    for (word) |b| {
        if (b < 0x80 and !isAlnum(b) and std.mem.indexOfScalar(u8, "/-_.~+&()", b) == null) return false;
    }
    return startsName(word);
}

fn startsName(word: []const u8) bool {
    return word.len > 0 and (word[0] >= 0x80 or word[0] == '(' or std.ascii.isUpper(word[0]) or std.ascii.isDigit(word[0]));
}

/// A capital and small letters, as in `Files`; an abbreviation has none (`HTTP`).
fn isCapitalized(word: []const u8) bool {
    if (word.len == 0 or !std.ascii.isUpper(word[0])) return false;
    for (word) |b| if (std.ascii.isLower(b)) return true;
    return false;
}

fn hasLetter(text: []const u8) bool {
    for (text) |b| if (std.ascii.isAlphabetic(b) or b >= 0x80) return true;
    return false;
}
