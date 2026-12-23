//! Links.find: the link in a line of terminal text at a byte offset. Part of the term tests
//! (imported by test_pane.zig).
const std = @import("std");
const Links = @import("Links.zig");

/// The link around the first occurrence of `tap` in `text`.
fn at(text: []const u8, tap: []const u8) ?Links.Match {
    const i = std.mem.indexOf(u8, text, tap) orelse @panic("tap text not in line");
    return Links.find(text, i);
}

fn expectLink(text: []const u8, tap: []const u8, kind: Links.Kind, target: []const u8) !void {
    const m = at(text, tap) orelse return error.NoLink;
    try std.testing.expectEqual(kind, m.kind);
    try std.testing.expectEqualStrings(target, text[m.start..m.target_end]);
}

fn expectNone(text: []const u8, tap: []const u8) !void {
    try std.testing.expectEqual(@as(?Links.Match, null), at(text, tap));
}

test "a web URL ends before the sentence's closing punctuation" {
    try expectLink("see https://example.com/a?b=1. next", "example", .url, "https://example.com/a?b=1");
    try expectLink("go to https://example.com/a, then", "https", .url, "https://example.com/a");
    try expectNone("see https://example.com/a?b=1. next", ". next");
}

test "a URL keeps its own balanced parentheses and drops an unbalanced closer" {
    try expectLink("(https://en.wikipedia.org/wiki/Foo_(bar))", "wiki/", .url, "https://en.wikipedia.org/wiki/Foo_(bar)");
    try expectLink("[docs](https://x.com/y)", "x.com", .url, "https://x.com/y");
}

test "a URL starts at its scheme, not at the text glued before it" {
    try expectLink("foo:https://x.com/a", "x.com", .url, "https://x.com/a");
    try expectLink("<https://x.com/a>", "x.com", .url, "https://x.com/a");
    try expectLink("\"https://x.com/a\"", "x.com", .url, "https://x.com/a");
}

test "mail links and other schemes are URLs" {
    try expectLink("write to mailto:a@example.com today", "a@example", .url, "mailto:a@example.com");
    try expectLink("ssh://me@host:22/x", "host", .url, "ssh://me@host:22/x");
    try expectLink("vscode://file/home/me/a.kt", "file/", .url, "vscode://file/home/me/a.kt");
}

test "a URL to this machine's loopback is a localhost link" {
    try expectLink("  ➜  Local:   http://localhost:5173/", "localhost", .localhost, "http://localhost:5173/");
    try expectLink("https://127.0.0.1:8443/x", "127", .localhost, "https://127.0.0.1:8443/x");
    try expectLink("http://[::1]:3000", "::1", .localhost, "http://[::1]:3000");
    try expectLink("http://0.0.0.0:8000/", "0.0.0.0", .localhost, "http://0.0.0.0:8000/");
    try expectLink("http://app.localhost:3000/", "app", .localhost, "http://app.localhost:3000/");
    try expectLink("http://localhostess.com/", "ess", .url, "http://localhostess.com/");
}

test "a bare loopback address with a port is a localhost link without its scheme" {
    const text = "Serving HTTP on 0.0.0.0 port 8000 (http://0.0.0.0:8000/) ... listening on localhost:3000.";
    const m = at(text, "localhost:3000") orelse return error.NoLink;
    try std.testing.expectEqual(Links.Kind.localhost, m.kind);
    try std.testing.expect(m.scheme_missing);
    try std.testing.expectEqualStrings("localhost:3000", text[m.start..m.target_end]);
    try expectLink(text, "0.0.0.0:8000", .localhost, "http://0.0.0.0:8000/");
    try std.testing.expect(!at(text, "0.0.0.0:8000").?.scheme_missing);
    try expectNone(text, "0.0.0.0 port");
}

test "file URLs are file links" {
    try expectLink("file:///home/me/shot.png", "shot", .file, "file:///home/me/shot.png");
}

test "paths are file links" {
    try expectLink("wrote /tmp/out/report.pdf", "report", .file, "/tmp/out/report.pdf");
    try expectLink("see ~/shots/a.png", "shots", .file, "~/shots/a.png");
    try expectLink("run ./build.sh now", "build", .file, "./build.sh");
    try expectLink("../up/x.txt", "up", .file, "../up/x.txt");
    try expectLink("M  app/src/main/Foo.kt", "Foo", .file, "app/src/main/Foo.kt");
    try expectLink("README.md  build.zig  docs", "build.zig", .file, "build.zig");
}

test "a path loses quotes, an option name and closing punctuation" {
    try expectLink("open \"src/a.kt\".", "src", .file, "src/a.kt");
    try expectLink("--out=dist/app.js", "dist", .file, "dist/app.js");
    try expectLink("(see docs/x.md)", "docs", .file, "docs/x.md");
}

test "a path's line and column are kept apart from the path" {
    const text = "src/app.kt:12:3: error: nope";
    const m = at(text, "app") orelse return error.NoLink;
    try std.testing.expectEqual(Links.Kind.file, m.kind);
    try std.testing.expectEqualStrings("src/app.kt", text[m.start..m.target_end]);
    try std.testing.expectEqualStrings("src/app.kt:12:3", text[m.start..m.end]);
    try std.testing.expectEqual(@as(u32, 12), m.line);
    try std.testing.expectEqual(@as(u32, 3), m.col);
    const n = at("main.zig:7 ok", "main") orelse return error.NoLink;
    try std.testing.expectEqual(@as(u32, 7), n.line);
    try std.testing.expectEqual(@as(u32, 0), n.col);
}

test "words, numbers and versions are not links" {
    try expectNone("hello world", "hello");
    try expectNone("version 1.2.3 ok", "1.2");
    try expectNone("ratio 1/2", "1/2");
    try expectNone("e.g. this", "e.g");
    try expectNone("git@github.com:foo/bar.git", "foo");
    try expectNone("a  b", " ");
}

test "text other than ASCII stays in a URL, CJK punctuation ends it" {
    try expectLink("링크 https://ko.wikipedia.org/wiki/한글 입니다", "wiki", .url, "https://ko.wikipedia.org/wiki/한글");
    try expectLink("주소는「https://x.com/a」입니다", "x.com", .url, "https://x.com/a");
}

test "Korean written right after a link is not part of it" {
    try expectLink("https://github.com/a/b에서 확인", "github", .url, "https://github.com/a/b");
    try expectLink("http://localhost:3000에서 열림", "localhost", .localhost, "http://localhost:3000");
    try expectLink("src/app.kt에서 고쳤습니다", "app", .file, "src/app.kt");
    try expectLink("README.md를 보세요", "README", .file, "README.md");
    try expectNone("https://github.com/a/b에서 확인", "에서");
    // A segment that starts with Korean stays: it is the link's own text.
    try expectLink("https://ko.wikipedia.org/wiki/한글?q=가나", "wiki", .url, "https://ko.wikipedia.org/wiki/한글?q=가나");
}

/// `path` is found from every byte of `shown`, which is the path and any `:line:col` after it.
fn expectWhole(text: []const u8, shown: []const u8, path: []const u8) !void {
    const start = std.mem.indexOf(u8, text, shown) orelse @panic("path not in line");
    for (start..start + shown.len) |i| {
        const m = Links.find(text, i) orelse return error.NoLink;
        try std.testing.expectEqual(Links.Kind.file, m.kind);
        try std.testing.expectEqualStrings(path, text[m.start..m.target_end]);
        try std.testing.expectEqualStrings(shown, text[m.start..m.end]);
    }
}

/// Every byte of `text` finds the one of `links` it is in, as they follow each other in the line, and any other byte
/// finds none.
fn expectLinks(text: []const u8, links: []const []const u8) !void {
    errdefer std.debug.print("in '{s}'\n", .{text});
    var from: usize = 0;
    for (links) |link| {
        const start = std.mem.indexOfPos(u8, text, from, link) orelse @panic("link not in line");
        for (from..start) |i| try std.testing.expectEqual(@as(?Links.Match, null), Links.find(text, i));
        from = start + link.len;
        for (start..from) |i| {
            const m = Links.find(text, i) orelse return error.NoLink;
            try std.testing.expectEqualStrings(link, text[m.start..m.end]);
            try std.testing.expectEqual(start, m.start);
        }
    }
    for (from..text.len) |i| try std.testing.expectEqual(@as(?Links.Match, null), Links.find(text, i));
}

test "a spaced path is found whole from any part of it" {
    for ([_][]const u8{
        "/home/My Docs/a.txt",
        "~/My Docs/a.txt",
        "/home/me/My Docs/src/a.js",
        "~/Library/Application Support/Code/User/settings.json",
        "~/Library/Mobile Documents/com~apple~CloudDocs/a.pdf",
        "/mnt/c/Program Files/Windows NT/Accessories/wordpad.exe",
        "/home/me/2026 Reports/R&D_C++-1.txt",
        "/home/me/내 문서/a.txt",
        "/home/me/My 문서/보고서.pdf",
        "/opt/Tools (old)/a.txt",
        "/home/me/My Docs/a.c",
    }) |path| {
        var buf: [128]u8 = undefined;
        for ([_][2][]const u8{ .{ "", "" }, .{ "cat ", "" }, .{ "", " 120 lines" }, .{ "tar: ", ": Cannot stat" }, .{ "see ", "." }, .{ "[", "]" }, .{ "- ", " and" } }) |around| {
            const text = try std.fmt.bufPrint(&buf, "{s}{s}{s}", .{ around[0], path, around[1] });
            try expectLinks(text, &.{path});
        }
    }
    try expectLinks("Files /home/me/My Docs/a.txt and /home/me/Other Docs/b.txt differ", &.{ "/home/me/My Docs/a.txt", "/home/me/Other Docs/b.txt" });
    try expectLinks("/home/me/My Docs/a.txt src/a.txt differ: byte 1, line 1", &.{ "/home/me/My Docs/a.txt", "src/a.txt" });
    try expectLinks("-rw-r--r-- 1 me me 120 Dec 23 10:00 /home/me/My Docs/a.txt", &.{"/home/me/My Docs/a.txt"});
}

test "a path alone on its line may hold words that tell too little in a sentence" {
    for ([_][]const u8{
        "/home/me/My File.txt",
        "~/Downloads/Invoice 2024.pdf",
        "/home/me/Report (1).pdf",
        "/home/me/Team Meeting Notes.pdf",
        "/home/me/My Big Docs/a.txt",
        "/mnt/c/Program Files (x86)/Steam/steam.exe",
        "/home/me/내 문서/새 보고서.pdf",
        "/home/me/Main Loop.c",
    }) |path| {
        var buf: [128]u8 = undefined;
        try expectLinks(path, &.{path});
        // The pane fills a row with blanks to its edge.
        try expectLinks(try std.fmt.bufPrint(&buf, "  {s}     ", .{path}), &.{path});
    }
    try expectWhole("/home/me/My File.txt:12", "/home/me/My File.txt:12", "/home/me/My File.txt");
    try expectLinks("/home/me/My File.txt is new", &.{ "/home/me/My", "File.txt" });
    try expectLinks("cat /home/me/My File.txt", &.{ "/home/me/My", "File.txt" });
    try expectLinks("/home/me/My Big Docs/a.txt is new", &.{ "/home/me/My", "Docs/a.txt" });
    try expectLinks("/home/me/My Docs/Team Notes.pdf is new", &.{ "/home/me/My", "Docs/Team", "Notes.pdf" });
    try expectLinks("/home/me/Me see Notes.txt", &.{ "/home/me/Me", "Notes.txt" });
}

test "a spaced path ends in a file's name" {
    try expectLinks("~/My Docs/Makefile", &.{ "~/My", "Docs/Makefile" });
    try expectLinks("~/Library/Application Support/", &.{ "~/Library/Application", "Support/" });
    try expectLinks("/mnt/c/Program Files/Windows is here", &.{ "/mnt/c/Program", "Files/Windows" });
    try expectLinks("~/Code/Velo Feature/Links", &.{ "~/Code/Velo", "Feature/Links" });
    try expectLinks("~/Code/Velo Release/2.x", &.{ "~/Code/Velo", "Release/2.x" });
    try expectLinks("/opt/Rex CI/CD done", &.{ "/opt/Rex", "CI/CD" });
    try expectLinks("GET /api/Users HTTP/1.1", &.{ "/api/Users", "HTTP/1.1" });
    try expectLinks("/home/me/자료 읽기/쓰기 권한", &.{ "/home/me/자료", "읽기/쓰기" });
}

test "a spaced path keeps its line apart and loses the sentence's punctuation" {
    try expectWhole("/home/My Docs/a.kt:12:3: error: nope", "/home/My Docs/a.kt:12:3", "/home/My Docs/a.kt");
    const m = at("/home/My Docs/a.kt:12:3: error: nope", "My") orelse return error.NoLink;
    try std.testing.expectEqual(@as(u32, 12), m.line);
    try std.testing.expectEqual(@as(u32, 3), m.col);
    try expectWhole("    at Object.<anonymous> (/home/My Docs/app.js:3:1)", "/home/My Docs/app.js:3:1", "/home/My Docs/app.js");
    try expectLinks("/home/me/My Docs/main.c:5:10: fatal error: foo/bar.h: No such file", &.{ "/home/me/My Docs/main.c:5:10", "foo/bar.h" });
    try expectLinks("(see /home/My Docs/a.txt).", &.{"/home/My Docs/a.txt"});
    try expectLinks("path=/home/My Docs/a.txt, then", &.{"/home/My Docs/a.txt"});
    try expectLinks("/home/a.txt,/home/My Docs/b.txt", &.{ "/home/a.txt", "/home/My Docs/b.txt" });
    // Punctuation or a line after the first name ends the path there.
    try expectLinks("/home/Me, Docs/a.txt", &.{ "/home/Me", "Docs/a.txt" });
    try expectLinks("(/home/Me) Docs/a.txt", &.{ "/home/Me", "Docs/a.txt" });
    try expectLinks("/home/Me:12 Docs/a.txt", &.{ "/home/Me:12", "Docs/a.txt" });
    try expectLinks("/home/Me/ Docs/a.txt", &.{ "/home/Me/", "Docs/a.txt" });
    try expectLinks("/home/My Docs/a.txt: See/b.txt", &.{ "/home/My Docs/a.txt", "See/b.txt" });
    try expectLinks("/home/My Docs/Notes. See/b.txt", &.{ "/home/My", "Docs/Notes", "See/b.txt" });
}

test "a spaced path ends at CJK punctuation and at Korean written right after it" {
    try expectLinks("파일「/home/My Docs/a.txt」입니다", &.{"/home/My Docs/a.txt"});
    try expectLinks("/home/My Docs/a.txt、次", &.{"/home/My Docs/a.txt"});
    try expectLinks("> /home/me/내 문서/a.txt를 열어 주세요", &.{"/home/me/내 문서/a.txt"});
    try expectLinks("~/Velo에서 Docs/x.md를 고쳤습니다", &.{ "~/Velo", "Docs/x.md" });
}

test "two paths side by side, words and options after a path stay apart" {
    try expectLinks("cat /home/a.txt /home/b.txt", &.{ "/home/a.txt", "/home/b.txt" });
    try expectLinks("cat /home/Me /home/You/B.txt", &.{ "/home/Me", "/home/You/B.txt" });
    try expectLinks("cat /home/Me ~/You/B.txt", &.{ "/home/Me", "~/You/B.txt" });
    try expectLinks("/usr/bin/ls -l", &.{"/usr/bin/ls"});
    try expectLinks("/opt/tools/Ls -Dir/a.txt", &.{ "/opt/tools/Ls", "-Dir/a.txt" });
    try expectLinks("see /home/a.txt for details", &.{"/home/a.txt"});
    try expectLinks("/home/me and /home/you", &.{ "/home/me", "/home/you" });
    try expectLinks("/home/Me And Others", &.{"/home/Me"});
    try expectLinks("/home/App.kt Bar.kt", &.{ "/home/App.kt", "Bar.kt" });
    try expectLinks("/src/Main.c Docs/notes.txt", &.{ "/src/Main.c", "Docs/notes.txt" });
}

test "only a path from the root or the home folder goes on after a space" {
    try expectLinks("src/My Docs/a.txt", &.{ "src/My", "Docs/a.txt" });
    try expectLinks("./My Docs/a.txt", &.{ "./My", "Docs/a.txt" });
    try expectLinks("//see/Me Docs/a.txt", &.{ "//see/Me", "Docs/a.txt" });
}

test "only one space joins two words of a path" {
    try expectLinks("/home/My  Docs/a.txt", &.{ "/home/My", "Docs/a.txt" });
    try expectLinks("/home/My\tDocs/a.txt", &.{ "/home/My", "Docs/a.txt" });
    try expectLinks("/home/My | Docs/a.txt", &.{ "/home/My", "Docs/a.txt" });
    try expectLinks("/home/My \"Docs/a.txt\"", &.{ "/home/My", "Docs/a.txt" });
}

test "words in small letters after a path stay apart from it" {
    try expectLinks("see /etc/hosts backup/hosts.txt", &.{ "/etc/hosts", "backup/hosts.txt" });
    try expectLinks("see /etc/hosts Backup/list.txt", &.{ "/etc/hosts", "Backup/list.txt" });
    try expectLinks("see /srv/Data notes/a.txt", &.{ "/srv/Data", "notes/a.txt" });
    try expectLinks("/usr/local/Etc (i.e. here)", &.{"/usr/local/Etc"});
}

test "a size, a version or an abbreviation after a path is no file name" {
    try expectLinks("/mnt/Data 10.5T", &.{ "/mnt/Data", "10.5T" });
    try expectLinks("/opt/Python 3.x", &.{"/opt/Python"});
    try expectLinks("/opt/Rex 1.0.4", &.{"/opt/Rex"});
    try expectLinks("/home/Me U.S.", &.{"/home/Me"});
    try expectLinks("/home/Me Dr.Smith-Jones", &.{"/home/Me"});
    try expectLinks("/home/Me Site.photography", &.{"/home/Me"});
}

test "a program's argument is no part of its path" {
    try expectLinks("/usr/bin/Rscript Docs/a.txt", &.{ "/usr/bin/Rscript", "Docs/a.txt" });
    try expectLinks("/usr/sbin/Tool Docs/a.txt", &.{ "/usr/sbin/Tool", "Docs/a.txt" });
    try expectLinks("/usr/libexec/Tool Docs/a.txt", &.{ "/usr/libexec/Tool", "Docs/a.txt" });
    try expectLinks("/Applications/Preview.app/Contents/MacOS/Preview Plan.pdf", &.{ "/Applications/Preview.app/Contents/MacOS/Preview", "Plan.pdf" });
    // One name below the root is an option or a route of a server.
    try expectLinks("nmake /F Docs/a.txt", &.{ "/F", "Docs/a.txt" });
}

test "a command's argument stays apart from the next one" {
    for ([_][]const u8{ "cp", "mv", "ln", "diff", "cmp", "rsync", "scp", "install", "cp -r", "tar -C", "ld -o  " }) |command| {
        var buf: [128]u8 = undefined;
        const text = try std.fmt.bufPrint(&buf, "$ {s} ~/Notes Docs/README.md", .{command});
        try expectLinks(text, &.{ "~/Notes", "Docs/README.md" });
    }
    try expectLinks("--out=/home/Me Docs/a.txt", &.{ "/home/Me", "Docs/a.txt" });
    // Marks and words that are neither an option nor such a command.
    for ([_][]const u8{ "-", "--", "---", "->", "scpd", "cp:" }) |mark| {
        var buf: [128]u8 = undefined;
        const text = try std.fmt.bufPrint(&buf, "{s} /home/My Docs/a.txt", .{mark});
        try expectLinks(text, &.{"/home/My Docs/a.txt"});
    }
}

test "a file's whole name without an extension ends its path" {
    try expectLinks("wc ~/Makefile Docs/README.md", &.{ "~/Makefile", "Docs/README.md" });
    try expectLinks("see /srv/app/Dockerfile Docs/a.txt", &.{ "/srv/app/Dockerfile", "Docs/a.txt" });
    try expectLinks("/srv/app/Gemfile Notes.txt", &.{ "/srv/app/Gemfile", "Notes.txt" });
    // "File" itself is no such name, and quotes hold a path whatever its name is.
    try expectLinks("/mnt/share/File 2.wav", &.{"/mnt/share/File 2.wav"});
    try expectLinks("file '/mnt/share/file 2.wav'", &.{"/mnt/share/file 2.wav"});
    try expectLinks("file '/mnt/share/Makefile 2.txt'", &.{"/mnt/share/Makefile 2.txt"});
}

test "a name written again after a path is a second path" {
    try expectLinks("/src/Notes Notes.bak", &.{ "/src/Notes", "Notes.bak" });
    try expectLinks("see /srv/Data Backup/Data.tar", &.{ "/srv/Data", "Backup/Data.tar" });
    try expectLinks("see /srv/Data Data/Old/a.txt", &.{ "/srv/Data", "Data/Old/a.txt" });
}

test "lists, settings, patterns and addresses after a path are no names" {
    try expectLinks("/home/Me A=B/c.txt", &.{ "/home/Me", "B/c.txt" });
    try expectLinks("/home/Me One.txt,Two.txt", &.{ "/home/Me", "One.txt", "Two.txt" });
    try expectLinks("/home/Me Docs/*.txt", &.{ "/home/Me", "Docs/*.txt" });
    try expectLinks("/home/Me* Docs/a.txt", &.{ "/home/Me*", "Docs/a.txt" });
    try expectLinks("/var/mail/Me You@example.com", &.{ "/var/mail/Me", "You@example.com" });
    try expectLinks("/home/Me Docs(a.txt", &.{ "/home/Me", "Docs(a.txt" });
    try expectLinks("/home/Me HTTPS://x.com/a.txt", &.{ "/home/Me", "HTTPS://x.com/a.txt" });
}

test "lines with a path and more words find at every byte what they did when a space always ended a path" {
    const lines = [_]struct { []const u8, []const []const u8 }{
        // Commands, processes and settings.
        .{ "cp /tmp/build src/a.txt", &.{ "/tmp/build", "src/a.txt" } },
        .{ "/usr/bin/python3 src/main.py", &.{ "/usr/bin/python3", "src/main.py" } },
        .{ "ExecStart=/usr/bin/node dist/server.js", &.{ "/usr/bin/node", "dist/server.js" } },
        .{ "cp -r ~/Documents Backup/2026", &.{ "~/Documents", "Backup/2026" } },
        .{ "cp ~/Makefile Docs/Makefile.bak", &.{ "~/Makefile", "Docs/Makefile.bak" } },
        .{ "cp /etc/hosts notes.txt", &.{ "/etc/hosts", "notes.txt" } },
        .{ "cp /etc/app.conf src/app.conf", &.{ "/etc/app.conf", "src/app.conf" } },
        .{ "cp /etc/hosts $HOME/x.txt", &.{ "/etc/hosts", "$HOME/x.txt" } },
        .{ "cp /home/me/app ./src/a.kt", &.{ "/home/me/app", "./src/a.kt" } },
        .{ "cp /home/me/app .github/workflows/ci.yml", &.{ "/home/me/app", ".github/workflows/ci.yml" } },
        .{ "rsync -a /srv/www/ backup/www/", &.{ "/srv/www/", "backup/www/" } },
        .{ "/usr/bin/npx @scope/pkg", &.{ "/usr/bin/npx", "@scope/pkg" } },
        .{ "/usr/bin/gcc -I/usr/include/x -c src/a.c", &.{ "/usr/bin/gcc", "-I/usr/include/x", "src/a.c" } },
        .{ "/usr/bin/env NODE_PATH=dist/lib node", &.{ "/usr/bin/env", "dist/lib" } },
        .{ "/usr/bin/curl https://example.com/a.txt", &.{ "/usr/bin/curl", "https://example.com/a.txt" } },
        .{ "~/bin/deploy web/app:latest", &.{"~/bin/deploy"} },
        // Prompts.
        .{ "~/src/velo feature/links ?1", &.{ "~/src/velo", "feature/links" } },
        .{ "~/src/velo (feature/links)>", &.{ "~/src/velo", "feature/links" } },
        .{ "~/src/velo [feature/links]", &.{ "~/src/velo", "feature/links" } },
        .{ "~/src/app $ scripts/run.sh", &.{ "~/src/app", "scripts/run.sh" } },
        .{ "/app # bin/start.sh", &.{ "/app", "bin/start.sh" } },
        .{ "~/My Docs $ ls -l", &.{"~/My"} },
        // Comments, a lone slash and a program's own commands.
        .{ "// src/app/main.ts", &.{"src/app/main.ts"} },
        .{ "/* src/styles/main.css */", &.{"src/styles/main.css"} },
        .{ "ls / src/a.c", &.{"src/a.c"} },
        .{ "> /review src/main.kt", &.{ "/review", "src/main.kt" } },
        // Output that names a path and says something of it.
        .{ "\"GET /api/users HTTP/1.1\" 200 612", &.{ "/api/users", "HTTP/1.1" } },
        .{ "/dev/sda1 I/O error", &.{ "/dev/sda1", "I/O" } },
        .{ "/dev/sda1 /boot/efi vfat rw 0 0", &.{ "/dev/sda1", "/boot/efi" } },
        .{ "/home 120G/500G", &.{ "/home", "120G/500G" } },
        .{ "/var/backup 2026/12/23", &.{"/var/backup"} },
        .{ "/etc/hosts 읽기/쓰기 실패", &.{ "/etc/hosts", "읽기/쓰기" } },
        .{ "Moved /tmp/build to dist/app.js.", &.{ "/tmp/build", "dist/app.js" } },
        .{ "/etc/hosts is not in src/a.txt", &.{ "/etc/hosts", "src/a.txt" } },
        .{ "/etc/nginx/nginx.conf:12:include conf.d/app.conf;", &.{"conf.d/app.conf"} },
        .{ "/home/me/My Docs/a.txt:12:some text", &.{"/home/me/My"} },
        .{ "/home/me/a.kt:12 docs/b.txt", &.{ "/home/me/a.kt:12", "docs/b.txt" } },
        .{ "/home/me/app main.kt:12:3: error", &.{ "/home/me/app", "main.kt:12:3" } },
        .{ "/home/me/photo: image/png", &.{ "/home/me/photo", "image/png" } },
        .{ "/etc/hosts, src/a.c", &.{ "/etc/hosts", "src/a.c" } },
        .{ "/etc/hosts; src/run.sh", &.{ "/etc/hosts", "src/run.sh" } },
        .{ "/bin -> usr/bin", &.{ "/bin", "usr/bin" } },
        .{ "/home/me/a  docs/b.txt", &.{ "/home/me/a", "docs/b.txt" } },
        .{ "~/velo에서 docs/x.md를 고쳤습니다", &.{ "~/velo", "docs/x.md" } },
        .{ "/etc/hosts와 src/a.kt를 고쳤습니다", &.{ "/etc/hosts", "src/a.kt" } },
        // Addresses, and paths that do not start at the root or the home folder.
        .{ "https://x.com/a docs/b.txt", &.{ "https://x.com/a", "docs/b.txt" } },
        .{ "https://x.com/My Docs/a.txt", &.{ "https://x.com/My", "Docs/a.txt" } },
        .{ "localhost:3000/a docs/b.txt", &.{ "localhost:3000/a", "docs/b.txt" } },
        .{ "file:///home/My Docs/a.txt", &.{ "file:///home/My", "Docs/a.txt" } },
        .{ "modified:   My Docs/a.txt", &.{"Docs/a.txt"} },
        .{ "C:/Users/me/My Docs/a.txt", &.{"Docs/a.txt"} },
        .{ "C:\\Users\\me\\My Docs\\report.txt", &.{"report.txt"} },
        .{ "\"C:\\\\Users\\\\me\\\\My Docs\\\\report.txt\"", &.{"report.txt"} },
        .{ "user@host:~/My Docs/a.txt", &.{"Docs/a.txt"} },
        // One blank at the edge of the text, and text too short for anything.
        .{ "/tmp/abc ", &.{"/tmp/abc"} },
        .{ "/tmp/Abc ", &.{"/tmp/Abc"} },
        .{ " Docs/a.txt", &.{"Docs/a.txt"} },
        .{ " ", &.{} },
        .{ "/", &.{} },
        .{ "", &.{} },
    };
    for (lines) |line| try expectLinks(line[0], line[1]);
}

test "a quoted path may hold spaces" {
    for ([_][2][]const u8{ .{ "\"", "\"" }, .{ "'", "'" }, .{ "`", "`" }, .{ "‘", "’" }, .{ "“", "”" } }) |q| {
        for ([_][]const u8{
            "/home/u/my notes.pdf",
            "~/New folder/a",
            "/Users/me/Screenshot 2026-12-23 at 10.15.22.png",
            "/music/Some Artist - A Title [Live].mp3",
            "/home/me/Doe, John/a.pdf",
            "/usr/share/.NET Framework 4.6.xml",
            "/home/me/my main.c",
            "/c/Program Files",
        }) |path| {
            var buf: [128]u8 = undefined;
            const text = try std.fmt.bufPrint(&buf, "rm: {s}{s}{s}: gone", .{ q[0], path, q[1] });
            try expectWhole(text, path, path);
        }
    }
    try expectWhole("\"/home/me/Sam's song.ogg\"", "/home/me/Sam's song.ogg", "/home/me/Sam's song.ogg");
    try expectWhole("File \"/home/me/My docs/a.py:12\"", "/home/me/My docs/a.py:12", "/home/me/My docs/a.py");
    // Every byte between the quotes, and neither the quotes nor a word around them.
    try expectLinks("cat: '/home/me/My File.txt': No such file or directory", &.{"/home/me/My File.txt"});
    try expectLinks("  File \"/home/me/My Docs/app.py\", line 12, in <module>", &.{"/home/me/My Docs/app.py"});
    try expectLinks("open() \"/usr/share/nginx/html/my file.txt\" failed (2: No such file or directory)", &.{"/usr/share/nginx/html/my file.txt"});
    try expectLinks("'/home/me/Downloads/report (1).pdf'", &.{"/home/me/Downloads/report (1).pdf"});
    try expectLinks("make: Entering directory '/home/me/My Big Docs/app'", &.{"/home/me/My Big Docs/app"});
    try expectLinks("cat: can't open '/etc/my file.txt': No such file or directory", &.{"/etc/my file.txt"});
    try expectLinks("cp '/home/me/My File.txt' '/srv/b c/d.txt'", &.{ "/home/me/My File.txt", "/srv/b c/d.txt" });
}

test "a path in the quotes of JSON may hold spaces, also when they are escaped" {
    try expectLinks("{\"src\":\"/home/me/My File.txt\",\"dst\":\"/srv/b c/d.txt\"}", &.{ "/home/me/My File.txt", "/srv/b c/d.txt" });
    try expectLinks("{\"cmd\":\"cat \\\"/home/me/My File.txt\\\"\",\"ok\":true}", &.{"/home/me/My File.txt"});
}

test "a quoted command or sentence stays as it is without quotes" {
    try expectLinks("run '/home/tool /home/b.txt'", &.{ "/home/tool", "/home/b.txt" });
    try expectLinks("run '/home/tool ~/b.txt'", &.{ "/home/tool", "~/b.txt" });
    try expectLinks("run '/home/tool ./b.txt'", &.{ "/home/tool", "./b.txt" });
    try expectLinks("run '/home/tool -l in.txt'", &.{ "/home/tool", "in.txt" });
    try expectLinks("run '/usr/bin/python3 scripts/run.py'", &.{ "/usr/bin/python3", "scripts/run.py" });
    try expectLinks("run '/home/me/run.sh in.txt'", &.{ "/home/me/run.sh", "in.txt" });
    try expectLinks("run '/home/tool a=b in.txt'", &.{ "/home/tool", "in.txt" });
    try expectLinks("run '/home/tool; rm in.txt'", &.{ "/home/tool", "in.txt" });
    try expectLinks("run '/home/tool <in.txt'", &.{ "/home/tool", "in.txt" });
    try expectLinks("run '/home/tool in*.txt'", &.{ "/home/tool", "in*.txt" });
    try expectLinks("run '/home/tool in?.txt'", &.{ "/home/tool", "in?.txt" });
    try expectLinks("run '/home/tool $in.txt'", &.{ "/home/tool", "$in.txt" });
    try expectLinks("run '/home/tool  in.txt'", &.{ "/home/tool", "in.txt" });
    try expectLinks("run '/home/me/ in.txt'", &.{ "/home/me/", "in.txt" });
    // Quotes after `-c` hold a command, whatever its words look like.
    try expectLinks("sh -c '/home/me/build src/main.c'", &.{ "/home/me/build", "src/main.c" });
    try expectLinks("sh -c \"/home/me/build src/main.c\"", &.{ "/home/me/build", "src/main.c" });
    try expectLinks("tar -xc '/home/me/My docs/a.txt'", &.{"/home/me/My docs/a.txt"});
    try expectLinks("say '/home/one.txt,/home/two.txt'", &.{ "/home/one.txt", "/home/two.txt" });
    try expectLinks("say '/home/me: no in.txt'", &.{ "/home/me", "in.txt" });
    try expectLinks("say '/home/me is missing'", &.{"/home/me"});
    try expectLinks("say '/home/Me Not found'", &.{"/home/Me"});
    try expectLinks("say '/home/Me not Found'", &.{"/home/Me"});
    try expectLinks("say '/home/me Missing'", &.{"/home/me"});
    try expectLinks("say '/home/me is in the U.S'", &.{"/home/me"});
    try expectLinks("sed '/start here/d'", &.{ "/start", "here/d" });
    // No quote closes it, or the mark before it is no opening quote.
    try expectLinks("say '/home/me/my notes.pdf", &.{ "/home/me/my", "notes.pdf" });
    try expectLinks("x'/home/me/my notes.pdf'", &.{ "/home/me/my", "notes.pdf" });
    // The quotes tell no more than the words do: what they hold is read as without them.
    try expectWhole("say '/home/My Docs/a.txt is missing'", "/home/My Docs/a.txt", "/home/My Docs/a.txt");
    try expectWhole("say \"/home/My Docs/a.txt.\"", "/home/My Docs/a.txt", "/home/My Docs/a.txt");
}

test "words in small letters in quotes stay apart from a path, as a command's and a sentence's do" {
    try expectLinks("\"/app/node_modules/.bin/eslint src/App.tsx\"", &.{ "/app/node_modules/.bin/eslint", "src/App.tsx" });
    try expectLinks("\"/app/node_modules/.bin/eslint Config.json\"", &.{ "/app/node_modules/.bin/eslint", "Config.json" });
    try expectLinks("\"~/.claude/hooks/format src/a.ts\"", &.{ "~/.claude/hooks/format", "src/a.ts" });
    try expectLinks("\"/opt/node/run dist/server.js\"", &.{ "/opt/node/run", "dist/server.js" });
    try expectLinks("\"/opt/node/run @scope/a.js\"", &.{ "/opt/node/run", "@scope/a.js" });
    try expectLinks("'/etc/hosts is newer than docs/x.md'", &.{ "/etc/hosts", "docs/x.md" });
    try expectLinks("'/etc/hosts is newer than Docs/x.md'", &.{ "/etc/hosts", "Docs/x.md" });
    try expectLinks("'/etc/hosts and src/a.c'", &.{ "/etc/hosts", "src/a.c" });
    try expectLinks("'/etc/nginx is missing nginx.conf'", &.{ "/etc/nginx", "nginx.conf" });
    try expectLinks("'/home/me/Makefile is older than src/a.c'", &.{ "/home/me/Makefile", "src/a.c" });
    try expectLinks("'/home/me/my docs/a.txt'", &.{ "/home/me/my", "docs/a.txt" });
    try expectLinks("'/home/me/my file c/d.txt'", &.{ "/home/me/my", "c/d.txt" });
    try expectLinks("'/opt/node/run 8080 app.js'", &.{ "/opt/node/run", "app.js" });
    try expectLinks("'/srv/b c/D notes.txt'", &.{ "/srv/b", "c/D", "notes.txt" });
    // A capital right before the word makes it one name, and so does one before a file's own name.
    try expectLinks("'/home/me/My docs/a.txt'", &.{"/home/me/My docs/a.txt"});
    try expectLinks("'/music/Queen - We are the champions.mp3'", &.{"/music/Queen - We are the champions.mp3"});
    // No program is named with one letter.
    try expectLinks("'/srv/b c/d.txt'", &.{"/srv/b c/d.txt"});
}

test "a Korean name with a particle ends its path" {
    try expectLinks("/home/me/프로젝트에서 문서/설계.md를 고쳤습니다", &.{ "/home/me/프로젝트에서", "문서/설계.md" });
    try expectLinks("~/문서/회의록과 보고서/a.md를", &.{ "~/문서/회의록과", "보고서/a.md" });
    for ([_][]const u8{ "에서", "에", "와", "과", "를", "을", "는", "은", "의", "로", "으로", "이", "가", "도", "만", "까지", "부터" }) |particle| {
        var buf: [128]u8 = undefined;
        const first = try std.fmt.bufPrint(buf[64..], "~/문서/계획{s}", .{particle});
        const text = try std.fmt.bufPrint(buf[0..64], "{s} 새것/a.md", .{first});
        try expectLinks(text, &.{ first, "새것/a.md" });
    }
    for ([_][]const u8{
        "~/내 문서/a.txt",
        "~/문서/가 나/a.txt", // a syllable of its own is a name
        "~/문서/漢이 나/a.txt",
        "~/문서/éé이 나/a.txt",
        "~/문서/계획 새것/a.txt",
    }) |path| try expectLinks(path, &.{path});
    // The quotes tell that it is one path.
    try expectLinks("'~/문서/회의록과 보고서/a.md'", &.{"~/문서/회의록과 보고서/a.md"});
}

test "a path in an address is a part of the address, whatever follows a space" {
    const next = "https://x.com/login?next=/app/Home";
    try expectLinks(next ++ " Docs/a.txt", &.{ next, "Docs/a.txt" });
    try expectLinks("https://x.com/maps/a,/b/C Docs/a.txt", &.{ "https://x.com/maps/a,/b/C", "Docs/a.txt" });
    try expectLinks("localhost:3000/a?b=/app/Home Docs/a.txt", &.{ "localhost:3000/a?b=/app/Home", "Docs/a.txt" });
    try expectNone(next ++ " Docs/a.txt", " Docs");
}

test "a long line of hostile text is not read again for each of its words" {
    const line = 26_000;
    for ([_][]const u8{
        "\"id\":1234,\"name\":\"value\",",
        "‘a ",
        "‘/a ",
        "\"/a ",
        "'/a/b ",
        "/a/B ",
        "/a/B B/C ",
        "/a/B C ",
        "/a/B,",
        "(",
        "/a/B)",
        "/a/B(C ",
        "B ",
        "\"/a b ",
        "'/a/B C ",
        "=/a/B C",
        "/",
        "/a/한글에 ",
        " ",
        "~/A/B ",
        "\"/",
    }) |part| for ([_][]const u8{ "", "-", "‘/a/B " }) |head| {
        var text: std.ArrayList(u8) = .empty;
        defer text.deinit(std.testing.allocator);
        try text.appendSlice(std.testing.allocator, head);
        while (text.items.len < line) try text.appendSlice(std.testing.allocator, part);
        for ([_]usize{ 0, text.items.len / 2, text.items.len - 1 }) |i| {
            Links.looked = 0;
            _ = Links.find(text.items, i);
            // Every word in reach reads the longest path once. Reading the line for each word takes 67,000,000.
            std.testing.expect(Links.looked <= 600_000) catch |err| {
                std.debug.print("{d} bytes read for \"{s}{s}…\" at {d}\n", .{ Links.looked, head, part, i });
                return err;
            };
        }
    };
}

test "a word that starts no path, or is too long for one, is not read for a path with spaces" {
    const long = "/a/" ++ @as([2000]u8, @splat('b')) ++ " ";
    for ([_][]const u8{ "\"id\":1234,\"name\":\"value\" ", "‘a ", "B ", "\"src/a ", long }) |part| {
        var text: std.ArrayList(u8) = .empty;
        defer text.deinit(std.testing.allocator);
        for (0..8) |_| try text.appendSlice(std.testing.allocator, part);
        for (0..text.items.len) |i| {
            Links.looked = 0;
            _ = Links.find(text.items, i);
            try std.testing.expectEqual(0, Links.looked);
        }
    }
}

test "a path longer than any on a line is not looked for" {
    const long = "/home/" ++ @as([500]u8, @splat('a')) ++ "/" ++ @as([500]u8, @splat('b'));
    try expectLinks("'" ++ long ++ "/My File.txt'", &.{long ++ "/My File.txt"});
    try expectLinks("'" ++ long ++ "/My Longer Name.txt'", &.{ long ++ "/My", "Name.txt" });
    try expectLinks(long ++ "/My Docs/a.txt", &.{long ++ "/My Docs/a.txt"});
    try expectLinks(long ++ "/My Docs/Older.txt", &.{ long ++ "/My", "Docs/Older.txt" });
}

test "quotes around more than one path leave its links as they were" {
    const lines = [_]struct { []const u8, []const []const u8 }{
        .{ "error: \"could not open /etc/hosts for reading\"", &.{"/etc/hosts"} },
        .{ "it's /etc/hosts and it's src/a.c", &.{ "/etc/hosts", "src/a.c" } },
        .{ "3f2a  ubuntu  \"/bin/sh -c 'npm run…\"  2 hours ago", &.{"/bin/sh"} },
        .{ "\"cmd\": \"/usr/bin/node dist/server.js --port 3000\"", &.{ "/usr/bin/node", "dist/server.js" } },
        .{ "FILES=\"/etc/hosts /etc/passwd\"", &.{ "/etc/hosts", "/etc/passwd" } },
        .{ "{\"msg\":\"/etc/hosts not found\"}", &.{"/etc/hosts"} },
        .{ "cp \"/tmp/a b\" /home/me/c \"/tmp/d\"", &.{ "/tmp/a", "/home/me/c", "/tmp/d" } },
        .{ "cp \"$SRC\"/docs/a.txt \"$OUT\"/b.txt", &.{ "/docs/a.txt", "/b.txt" } },
        .{ "[\"/usr/bin/node\", \"dist/server.js\"]", &.{ "/usr/bin/node", "dist/server.js" } },
        .{ "cat '/etc/hosts and src/a.c", &.{ "/etc/hosts", "src/a.c" } },
        .{ "\"/etc/hosts │ docs/x.md\"", &.{ "/etc/hosts", "docs/x.md" } },
        .{ "\"see docs/x.md\" 'see README.md'", &.{ "docs/x.md", "README.md" } },
        .{ " M \"My Docs/a.txt\" 'My File.txt'", &.{ "Docs/a.txt", "File.txt" } },
    };
    for (lines) |line| try expectLinks(line[0], line[1]);
}

test "a character cut at the end of the text is no part of a link" {
    try expectLink("src/a.kt\xe2\x94", "src", .file, "src/a.kt");
    try expectLink("https://x.com/a\xed\x95", "x.com", .url, "https://x.com/a");
    try expectNone("src/a.kt \xf0\x9f\x92", "\xf0");
}
