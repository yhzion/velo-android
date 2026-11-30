//! A fixed-size queue from one thread to one other, with no lock and no allocation (#385). The
//! key sounds use it to hand a key press from the thread that saw it to the audio callback: that
//! callback runs on a real-time thread and must never wait for a lock.
//!
//! Exactly one thread may `push` (the producer) and exactly one may `pop` (the consumer). Two
//! producers, or two consumers, corrupt it; callers that have several of either serialise them
//! with a lock of their own on that side. Pure Zig (std only).
const std = @import("std");

/// A queue of at most `capacity` values of `T`. `capacity` is a power of two, so an index wraps
/// with a mask and the positions can run on for ever without a modulo.
pub fn Spsc(comptime T: type, comptime capacity: usize) type {
    if (capacity == 0 or !std.math.isPowerOfTwo(capacity)) {
        @compileError("the capacity of a KeyQueue.Spsc must be a power of two");
    }
    return struct {
        const Self = @This();

        pub const len: usize = capacity;
        const mask: usize = capacity - 1;

        items: [capacity]T = undefined,
        /// How many values were ever popped. Only the consumer writes it.
        head: std.atomic.Value(usize) = .init(0),
        /// How many values were ever pushed. Only the producer writes it.
        tail: std.atomic.Value(usize) = .init(0),

        /// Producer only. False when the queue is full: the value is not taken.
        pub fn push(self: *Self, item: T) bool {
            const tail = self.tail.load(.monotonic);
            if (tail -% self.head.load(.acquire) >= capacity) return false;
            self.items[tail & mask] = item;
            // The consumer reads the slot only after it sees this.
            self.tail.store(tail +% 1, .release);
            return true;
        }

        /// Consumer only. The oldest value, or null when the queue is empty.
        pub fn pop(self: *Self) ?T {
            const head = self.head.load(.monotonic);
            if (head == self.tail.load(.acquire)) return null;
            const item = self.items[head & mask];
            // The producer reuses the slot only after it sees this.
            self.head.store(head +% 1, .release);
            return item;
        }

        /// Consumer only. Throws away everything queued so far.
        pub fn clear(self: *Self) void {
            while (self.pop() != null) {}
        }
    };
}

const testing = std.testing;

test "KeyQueue: first in first out, full refuses, empty gives null" {
    var q: Spsc(u32, 4) = .{};
    try testing.expectEqual(@as(?u32, null), q.pop());

    for (0..4) |i| try testing.expect(q.push(@intCast(i)));
    // Full: the fifth value is refused and nothing queued is lost.
    try testing.expect(!q.push(99));
    for (0..4) |i| try testing.expectEqual(@as(?u32, @intCast(i)), q.pop());
    try testing.expectEqual(@as(?u32, null), q.pop());

    // One slot freed is one slot to push into.
    for (0..4) |i| try testing.expect(q.push(@intCast(i)));
    try testing.expectEqual(@as(?u32, 0), q.pop());
    try testing.expect(q.push(4));
    try testing.expect(!q.push(5));
    for (1..5) |i| try testing.expectEqual(@as(?u32, @intCast(i)), q.pop());
}

test "KeyQueue: the positions wrap around the buffer, and past the end of usize" {
    var q: Spsc(u32, 8) = .{};
    // Many times around the buffer, never more than three queued.
    var next_in: u32 = 0;
    var next_out: u32 = 0;
    for (0..1000) |_| {
        for (0..3) |_| {
            try testing.expect(q.push(next_in));
            next_in += 1;
        }
        for (0..3) |_| {
            try testing.expectEqual(@as(?u32, next_out), q.pop());
            next_out += 1;
        }
    }

    // The counters themselves wrap: started just below the top of usize, the queue still holds
    // exactly its capacity and gives the values back in order.
    var wrap: Spsc(u32, 8) = .{};
    wrap.head.store(std.math.maxInt(usize) - 2, .monotonic);
    wrap.tail.store(std.math.maxInt(usize) - 2, .monotonic);
    for (0..8) |i| try testing.expect(wrap.push(@intCast(i)));
    try testing.expect(!wrap.push(8));
    for (0..8) |i| try testing.expectEqual(@as(?u32, @intCast(i)), wrap.pop());
    try testing.expectEqual(@as(?u32, null), wrap.pop());
}

test "KeyQueue: clear empties it and leaves it usable" {
    var q: Spsc(u8, 4) = .{};
    for (0..3) |i| try testing.expect(q.push(@intCast(i)));
    q.clear();
    try testing.expectEqual(@as(?u8, null), q.pop());
    for (0..4) |i| try testing.expect(q.push(@intCast(i + 10)));
    try testing.expectEqual(@as(?u8, 10), q.pop());
}

const stress_count: u32 = 200_000;

/// Pushes 0 up to `stress_count`, or until `stop`: a test that fails stops it and joins it.
fn stressProducer(q: *Spsc(u32, 16), stop: *std.atomic.Value(bool)) void {
    var i: u32 = 0;
    while (i < stress_count and !stop.load(.acquire)) {
        if (q.push(i)) i += 1 else std.atomic.spinLoopHint();
    }
}

test "KeyQueue: one thread pushing and one popping lose nothing and keep the order" {
    var q: Spsc(u32, 16) = .{};
    var stop = std.atomic.Value(bool).init(false);
    const producer = try std.Thread.spawn(.{}, stressProducer, .{ &q, &stop });
    // On every way out, a failed expectation too: the producer uses `q`, which lives here.
    defer {
        stop.store(true, .release);
        producer.join();
    }
    var expected: u32 = 0;
    while (expected < stress_count) {
        if (q.pop()) |value| {
            try testing.expectEqual(expected, value);
            expected += 1;
        } else {
            std.atomic.spinLoopHint();
        }
    }
    try testing.expectEqual(@as(?u32, null), q.pop());
}
