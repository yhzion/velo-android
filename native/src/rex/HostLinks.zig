//! The web links in a message a host wrote while its login waits (#1328), such as the page where
//! the person approves an SSH login. Pure, no I/O.
//!
//! The host is not trusted, and the phone's browser opens what it wrote. So a link is an `http` or
//! `https` address that the browser reads as the person does (`UrlOpen.read`), and that stands
//! whole in the message. Every other address stays text: another scheme, a user name before the
//! host, the phone's own loopback, an address cut short.
const std = @import("std");
const Links = @import("pane").Links;
const UrlOpen = @import("UrlOpen.zig");

/// Nothing for the Open button to open.
const none = -1;

/// The links of `message` as they cross to the app: first the place in the list of the link that
/// the Open button opens, or `none`, then the start and the end of each link, counted as Kotlin
/// counts a string (UTF-16 units). Open is for a message whose only `https` address is a link: with
/// two that differ, the button could not say which it opens. Caller frees.
pub fn find(gpa: std.mem.Allocator, message: []const u8) ![]i32 {
    var found: std.ArrayList(i32) = .empty;
    errdefer found.deinit(gpa);
    try found.append(gpa, none);
    var secure: ?[]const u8 = null; // the first `https` address
    var at: usize = 0;
    var units: i32 = 0; // of `message[0..at]`
    while (Links.nextUrl(message, at)) |m| {
        const url = message[m.start..m.end];
        const start = units + try utf16Len(message[at..m.start]);
        const end = start + try utf16Len(url);
        const opens = isWeb(url) and !isCut(message, m.start, m.end);
        if (std.ascii.startsWithIgnoreCase(url, "https:")) {
            if (secure) |first| {
                if (!std.mem.eql(u8, first, url)) found.items[0] = none;
            } else {
                secure = url;
                if (opens) found.items[0] = @intCast((found.items.len - 1) / 2);
            }
        }
        if (opens) try found.appendSlice(gpa, &.{ start, end });
        at = m.end;
        units = end;
    }
    return found.toOwnedSlice(gpa);
}

fn isWeb(url: []const u8) bool {
    return switch (UrlOpen.read(url)) {
        .target => |target| target == .web,
        .refused => false,
    };
}

const sentence_marks = ".,;:!?)]";

/// Whether the address `message[start..end]` goes on after its last link character, so that a tap
/// would open only a part of it. A guess: when unsure it is cut, and stays text.
fn isCut(message: []const u8, start: usize, end: usize) bool {
    const rest = std.mem.trimStart(u8, message[end..], sentence_marks);
    if (rest.len == 0) return false;
    if (std.ascii.isAscii(rest[0])) {
        // `/wiki/한글2` ends before the 2; `/a|b/approve` before a mark that no link holds.
        if (std.ascii.isAlphanumeric(rest[0])) return true;
        if (std.ascii.isWhitespace(rest[0]) or rest.len == 1) return false;
        if (!std.ascii.isAlphanumeric(rest[1]) and rest[1] != '/') return false;
        // The mark closes what one right before the address opened: `<https://example.org/a>`.
        const opening: u8 = if (rest[0] == '>') '<' else rest[0];
        const quoted = std.mem.indexOfScalar(u8, "\"'`>", rest[0]) != null and start > 0 and message[start - 1] == opening;
        return !quoted;
    }
    // The pool ends a message of more than 8 KiB with "…" (`hostNoticeText`), as a host does with
    // an address it shortens.
    if (std.mem.startsWith(u8, rest, "…")) return true;
    // `Links` ends an address at a letter beyond ASCII after an ASCII one: `/café`, or a letter that
    // imitates another, `https://bаnk.example`. Korean, Japanese and Chinese write on after an
    // address without a space (`https://example.org에서`), but then in their own letters alone.
    const len = std.unicode.utf8ByteSequenceLength(rest[0]) catch return true;
    if (rest.len < len or goesOnAddress(std.unicode.utf8Decode(rest[0..len]) catch return true)) return true;
    const word = std.mem.trimEnd(u8, rest[0 .. std.mem.indexOfAny(u8, rest, " \t\r\n") orelse rest.len], sentence_marks);
    for (word) |b| if (std.ascii.isAlphanumeric(b) or std.mem.indexOfScalar(u8, "./:@?=&#%", b) != null) return true;
    return false;
}

/// Whether the character `cp` beyond ASCII, right after an address, belongs to it: no script that
/// writes on without a space has it, or it does not show.
fn goesOnAddress(cp: u21) bool {
    return switch (cp) {
        0x00AD, 0x200B...0x200F, 0x202A...0x202E, 0x2060...0x206F, 0xFEFF => true, // not seen
        0x00C0...0x10FF, 0x1200...0x1FFF => true, // letters with marks, Greek, Cyrillic, and so on
        0x2100...0x214F, 0xFF10...0xFF19, 0xFF21...0xFF3A, 0xFF41...0xFF5A, 0x1D400...0x1D7FF => true, // other forms of ASCII letters
        else => false,
    };
}

fn utf16Len(text: []const u8) !i32 {
    return @intCast(try std.unicode.calcUtf16LeLen(text));
}

const testing = std.testing;

/// Checks the links found in `message`: the addresses, and the one Open opens.
fn expectFound(message: []const u8, links: []const []const u8, open: ?usize) !void {
    const found = try find(testing.allocator, message);
    defer testing.allocator.free(found);
    const units = try std.unicode.utf8ToUtf16LeAlloc(testing.allocator, message);
    defer testing.allocator.free(units);
    try testing.expectEqual(1 + 2 * links.len, found.len);
    for (links, 0..) |link, i| {
        const start: usize = @intCast(found[1 + 2 * i]);
        const end: usize = @intCast(found[2 + 2 * i]);
        const text = try std.unicode.utf16LeToUtf8Alloc(testing.allocator, units[start..end]);
        defer testing.allocator.free(text);
        try testing.expectEqualStrings(link, text);
    }
    try testing.expectEqual(if (open) |i| @as(i32, @intCast(i)) else none, found[0]);
}

test "a host's message without a web address has no link" {
    try expectFound("", &.{}, null);
    try expectFound("Read this on your other device", &.{}, null);
    try expectFound("Log in at example.org/approve", &.{}, null);
    try expectFound("Log in at www.example.org/approve", &.{}, null);
    try expectFound("Go to https:// and approve", &.{}, null);
}

test "a host's one https address is a link, and Open opens it" {
    try expectFound("# To authenticate, visit: https://login.example.com/a/1b2c", &.{"https://login.example.com/a/1b2c"}, 0);
    try expectFound("Approve:\nhttps://example.org/approve?code=1&x=%20#top\nor wait", &.{"https://example.org/approve?code=1&x=%20#top"}, 0);
    try expectFound("HTTPS://Example.org/approve", &.{"HTTPS://Example.org/approve"}, 0);
    // The same address again is still one.
    try expectFound("https://example.org/a or https://example.org/a", &.{ "https://example.org/a", "https://example.org/a" }, 0);
}

test "a host's http address is a link that Open does not open" {
    try expectFound("Approve at http://example.org/approve", &.{"http://example.org/approve"}, null);
    try expectFound("http://example.org/a or https://example.org/b", &.{ "http://example.org/a", "https://example.org/b" }, 1);
    try expectFound("https://example.org/a , ssh://me@h , mailto:a@example.org", &.{"https://example.org/a"}, 0);
}

test "Open has no address to choose between two" {
    try expectFound("https://example.org/a https://example.org/b", &.{ "https://example.org/a", "https://example.org/b" }, null);
    // An address that is no link counts too: the person sees two.
    try expectFound("https://example.org/a https://me@example.org/b", &.{"https://example.org/a"}, null);
    try expectFound("https://me@example.org/b https://example.org/a", &.{"https://example.org/a"}, null);
}

test "punctuation around a host's link is no part of it" {
    try expectFound("Go to https://example.org/a.", &.{"https://example.org/a"}, 0);
    try expectFound("(see https://example.org/a_(b)), then wait", &.{"https://example.org/a_(b)"}, 0);
    try expectFound("<https://example.org/a>", &.{"https://example.org/a"}, 0);
    try expectFound("<a href=\"https://example.org/a\"/>", &.{"https://example.org/a"}, 0);
    try expectFound("\"https://example.org/a\"", &.{"https://example.org/a"}, 0);
    try expectFound("see:https://example.org/a", &.{"https://example.org/a"}, 0);
    try expectFound("링크 https://example.org/wiki/한글 입니다", &.{"https://example.org/wiki/한글"}, 0);
    try expectFound("https://example.org/a에서 승인", &.{"https://example.org/a"}, 0);
    try expectFound("승인: 「https://example.org」입니다. https://example.org에서.", &.{ "https://example.org", "https://example.org" }, 0);
}

test "a host's link to anything but a web page stays text" {
    for ([_][]const u8{
        "ssh://example.org",
        "file:///etc/passwd",
        "javascript:alert(1)",
        "javascript://example.org/%0aalert(1)",
        "intent://example.org#Intent;scheme=https;end",
        // An address inside another one is no link of its own.
        "intent://example.org/#Intent;scheme=https;S.browser_fallback_url=https://evil.example/;end",
        "rex://pair?a=https://evil.example/",
        "nothttps://example.org/a",
        "ftp://example.org/a",
        "content://example.org/x",
        "mailto:a@example.org",
        "tel:+15550100",
        "rex://pair?t=x",
        "https:example.org",
        "https://",
    }) |message| try expectFound(message, &.{}, null);
}

test "a host's address that reads as another one stays text" {
    for ([_][]const u8{
        "https://bank.example@evil.example/",
        "https://localhost:8443/approve",
        "http://127.0.0.1/approve",
        "https://2130706433/",
        "https://bаnk.example/", // a Cyrillic а
        "https://example.org한.evil.example",
        "https://example.org:99999/",
        "https://example.org/\u{202e}gpj.a", // turned, it reads "a.jpg"
    }) |message| try expectFound(message, &.{}, null);
    // A browser reads a backslash as a slash and goes to the first host, the one the link shows.
    try expectFound("https://bank.example\\@evil.example/a", &.{"https://bank.example"}, 0);
}

test "an address that goes on after a character no link holds stays text" {
    for ([_][]const u8{
        "https://example.org/approve?user=josé&code=1",
        "https://example.org/café?code=12",
        "https://example.org/café",
        "https://bаnk", // a Cyrillic а
        "https://example.org/aλ",
        "https://example.org/Việt",
        "https://example.org/a\u{301}b",
        "https://example.org/a\u{200b}b",
        "https://example.org/a\u{ff42}",
        "https://example.org/a|b/approve",
        "https://example.org/a'b/approve",
        "https://example.org/a{b}/approve",
        "https://example.org/a^/approve",
        "https://example.org/a.|b",
        "https://example.org/a\"b/approve",
        "https://example.org/wiki/한글2?code=1",
        "https://example.org/a에?code=1",
        "https://example.org/a에=1",
        "https://example.org/a에&b",
        "https://example.org/a에#b",
        "https://example.org/a에%20",
        "https://example.org/a–b",
        "https://example.org/a에?이름=값",
        "https://example.org/a에&이름",
        "https://example.org/a에#이름",
        "https://example.org/a에%값",
        "https://example.org/a에=값",
        "https://example.org/a\u{200b}승인",
        "https://example.org/a\u{202e}승인",
        "see https://example.org/a\"b/approve",
    }) |message| try expectFound(message, &.{}, null);
    for ([_][]const u8{
        "https://example.org/a에서 승인",
        "https://example.org/a에서.",
        "https://example.org/a👍",
        "https://example.org/a\tb",
        "https://example.org/a\r\nb",
        "https://example.org/a | b",
        "'https://example.org/a'/>",
        "`https://example.org/a`b",
        "<https://example.org/a>b",
    }) |message| try expectFound(message, &.{"https://example.org/a"}, 0);
}

test "an address cut at the end of a host's message stays text" {
    // The pool ends a message of more than 8 KiB with "…" (`hostNoticeText`).
    try expectFound("Approve at https://example.org/appr…", &.{}, null);
    try expectFound("Approve at https://example.org/a.…", &.{}, null);
    try expectFound("https://example.org/help https://example.org/appr…", &.{"https://example.org/help"}, null);
    try expectFound("https://example.org/a and more …", &.{"https://example.org/a"}, 0);
    try expectFound("Approve: https://example.org/a/1\nzzzz…", &.{"https://example.org/a/1"}, 0);
}

/// The messages the JVM tests' stand-in answers for `hostLinks` (`HostLinksTable` in app/src/test,
/// fidelity/), read from this file, one row to a line in this shape, and nothing else; the test
/// below checks each against [find]. So a stand-in cannot answer what the rule does not. The only
/// escape in a message is `\n`.
const stand_in = struct {
    const messages = [_]struct { message: []const u8, found: []const i32 }{
        .{ .message = "Read this on your other device", .found = &.{-1} },
        .{ .message = "Approve on your other device:\nhttps://example.org/approve", .found = &.{ 0, 30, 57 } },
        .{ .message = "🔑 승인: https://example.org/approve.", .found = &.{ 0, 7, 34 } },
        .{ .message = "HTTPS://Example.org/approve", .found = &.{ 0, 0, 27 } },
        .{ .message = "Approve at https://example.org/approve/0123456789abcdef0123456789abcdef0123456789abcdef", .found = &.{ 0, 11, 87 } },
        .{ .message = "Approve at http://example.org/approve", .found = &.{ -1, 11, 37 } },
        .{ .message = "Approve at https://example.org/approve (help: http://example.org/help)", .found = &.{ 0, 11, 38, 46, 69 } },
        .{ .message = "Approve at https://example.org/approve or https://example.org/other", .found = &.{ -1, 11, 38, 42, 67 } },
        .{ .message = "Try ssh://example.org or intent://example.org or https://bank.example@example.org", .found = &.{-1} },
        .{ .message = "https://a.example/1", .found = &.{ 0, 0, 19 } },
        .{ .message = "https://b.example/2", .found = &.{ 0, 0, 19 } },
        .{ .message = "https://b.example/3", .found = &.{ 0, 0, 19 } },
        .{ .message = "01\n02\n03\n04\n05\n06\n07\n08\n09\n10\n11\n12\n13\n14\n15\n16\n17\n18\n19\n20\n21\n22\n23\n24\n25\n26\n27\n28\n29\n30\n31\n32\n33\n34\n35\n36\n37\n38\n39\nhttps://example.org/approve", .found = &.{ 0, 117, 144 } },
    };
};

test "the JVM tests' stand-in finds a host's links as the rule does" {
    for (stand_in.messages) |row| {
        const found = try find(testing.allocator, row.message);
        defer testing.allocator.free(found);
        try testing.expectEqualSlices(i32, row.found, found);
    }
}
