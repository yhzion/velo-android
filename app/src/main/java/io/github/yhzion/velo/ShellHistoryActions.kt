package io.github.yhzion.velo

/** Obtained from a shell integration, never from a printed prompt. Epoch changes on focus loss,
 * reconnect and each new command line, including a transition away and back. */
internal data class ShellPrompt(val pane: PaneAddress, val epoch: Long, val revision: Long, val empty: Boolean)
internal data class ShellHistoryPage(val newestFirst: List<String>, val olderCursor: Long?)

/** The port is bound to one shell process. Pages use a stable history snapshot, newest first.
 * submitIfCurrent must compare the same prompt and empty edit buffer at the actual input boundary.
 * A PTY text writer alone cannot implement this interface. */
internal interface ShellHistoryPort {
    fun current(): ShellPrompt?
    fun read(prompt: ShellPrompt, before: Long?, limit: Int): ShellHistoryPage?
    fun submitIfCurrent(expected: ShellPrompt, singleLineWithEnter: String): PaneWriteResult
}

internal class ShellHistoryActions private constructor(private val source: ShellHistoryPort, val prompt: ShellPrompt) {
    private val commands = mutableListOf<String>()
    private val seen = hashSetOf<String>()
    private var before: Long? = null
    var hasMore = true
        private set
    private var closed = false
    val size get() = commands.size
    fun option(index: Int): String? = if (closed) null else commands.getOrNull(index)

    /** One bounded read, including for a duplicate-only page. Rotating cached entries performs no I/O. */
    fun readOlder() {
        if (closed || !hasMore) return
        if (source.current() != prompt) return cancel()
        val page = source.read(prompt, before, PAGE) ?: return cancel()
        val next = page.olderCursor
        if (page.newestFirst.size > PAGE || (next != null && (next < 0 || before?.let { next >= it } == true))) return cancel()
        for (command in page.newestFirst) {
            if (eligible(command) && seen.add(command)) commands.add(command)
        }
        before = next
        hasMore = next != null
    }

    fun cancel() { closed = true; hasMore = false; commands.clear(); seen.clear() }

    fun confirm(index: Int): PaneWriteResult {
        val command = option(index) ?: return PaneWriteResult.Changed
        cancel()
        if (source.current() != prompt) return PaneWriteResult.Changed
        return source.submitIfCurrent(prompt, command + "\r")
    }

    companion object {
        const val PAGE = 32
        fun open(source: ShellHistoryPort): ShellHistoryActions? {
            val p = source.current()?.takeIf { it.empty && it.epoch > 0 && it.revision > 0 } ?: return null
            return ShellHistoryActions(source, p).also { it.readOlder() }.takeUnless { it.closed }
        }

        // readline interprets tabs, escapes and embedded newlines as keys. Leave them to manual input.
        private fun eligible(s: String) = s.isNotBlank() && s.length <= 65522 && s.none {
            it.isISOControl() || it == '\u2028' || it == '\u2029' || it == '\u0000'
        } && s.toByteArray().size <= 65522
    }
}
