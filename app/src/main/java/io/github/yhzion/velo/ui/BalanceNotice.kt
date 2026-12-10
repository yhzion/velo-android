package io.github.yhzion.velo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import io.github.yhzion.velo.HostConnection

/**
 * What the notice of auto-balance says (#859): Balance splits after opening or closing evened out a split that came
 * with a ratio of its own, and how to keep such a ratio from now on. The ratio that was evened out does not come
 * back when the setting is turned off, so the words do not offer to keep it. The setting is named as its switch in
 * Settings → Appearance begins.
 */
internal const val BalanceNoticeText = "Evened out a split's own ratio. To keep such ratios, turn off Balance splits in Settings → Appearance."

/** One showing of the balance notice ([HeardNotices]): the core's count of it. */
private data class BalanceNoticeKey(val count: Long)

/**
 * The notice that auto-balance evened out a split that came with a ratio of its own (#859): [BalanceNoticeText] in a
 * [NoticeRow] that shows it whole, in as many lines as it takes. Three lines held it on a phone at the usual text
 * size and ended in an ellipsis at a large one, which took the words that say where to turn the setting off.
 * It shows while [HostConnection.balanceNotice] counts one, and [BalanceNoticeTimer] ends it. As the upload toast and
 * the error notice, it has no control, so it waits behind newer notices where they do not fit ([NoticeWait]), and a
 * screen reader reads it once, where it first shows ([liveNotice]).
 */
@Composable
internal fun BalanceNotice(conn: HostConnection, heard: HeardNotices? = null, waits: Boolean = false, modifier: Modifier = Modifier) {
    val count = conn.balanceNotice ?: return
    val key = BalanceNoticeKey(count)
    val wait = if (waits) rememberNoticeWait(heard, key) else null
    NoticeRow(modifier.waitsIn(wait), BalanceNoticeText, null, live = liveNotice(heard, key, wait), lines = Int.MAX_VALUE) {}
}

/**
 * Ends the balance notice after its time on screen, as [ErrorNoticeTimer] ends the error notice: 4 seconds without
 * the accessibility setting and longer with it, counted only while the notice shows and not while it waits behind a
 * newer one (#280). A later count is another notice, with a time of its own.
 */
@Composable
internal fun BalanceNoticeTimer(conn: HostConnection, heard: HeardNotices? = null) {
    val accessibility = LocalAccessibilityManager.current
    val count = conn.balanceNotice ?: return
    LaunchedEffect(conn, count, heard) {
        val mine = { key: Any -> key is BalanceNoticeKey && key.count == count }
        noticeTime(accessibility?.calculateRecommendedTimeoutMillis(4000L, containsText = true) ?: 4000L) { heard != null && heard.offScreen(mine) }
        conn.expireBalanceNotice(count)
    }
}
