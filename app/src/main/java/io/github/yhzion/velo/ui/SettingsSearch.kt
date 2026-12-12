package io.github.yhzion.velo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.github.yhzion.velo.PaneAlertKind
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.SendLogsExplanation
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.ui.SettingsCategory.About
import io.github.yhzion.velo.ui.SettingsCategory.Appearance
import io.github.yhzion.velo.ui.SettingsCategory.Keyboard
import io.github.yhzion.velo.ui.SettingsCategory.Notifications
import io.github.yhzion.velo.ui.SettingsCategory.Remotes
import io.github.yhzion.velo.ui.SettingsCategory.Workspace
import io.github.yhzion.velo.ui.theme.MinTouch
import io.github.yhzion.velo.ui.theme.SearchField
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rounded

// Settings search (#918): the settings of the six categories and of the pages under them, found by their name, by
// their Korean name, by the words people look for them with, by the line under their row and by the fixed lines their
// page writes about them, as the settings' search field lists them. It holds settings and the controls that change
// them (a switch, a choice, a button such as Replace key…), with their titles, the lines under them and their fixed
// hints; not values, statuses, errors, the choices of a menu or a field's typed words. What SettingsSearchReachTest
// checks of this is written over that test.

/**
 * What a setting's row waits for while it is not on its page: the [hint] said in the row's place, and the row that
 * brings it ([tag], on the page [level] of [category]), where the search goes instead.
 */
internal class Prerequisite(val hint: String, val tag: String, val category: SettingsCategory, val level: SettingsLevel? = null) {
    val route get() = SettingsRoute(category, level, setting = tag)
}

/** Which saved remotes have a setting in their details: every remote, or the ssh ones. */
internal enum class PerRemote { Any, Ssh }

/**
 * A setting as the search finds it: its [title] and [ko] name, the words it is looked for with ([words], English and
 * Korean), its [subtitle], the other fixed lines its page writes about it ([notes]: a caption, a hint, a warning), and
 * where it is: a [category], the page under it ([level]) and its row ([tag]; null for a page itself, opened at its
 * top). [needs] says what the row waits for with these settings while the node is in its state, null while it is on
 * its page; the search then names that and goes there. A setting [perRemote] is each saved remote's own: the search
 * lists it once per remote, in that remote's details.
 */
internal class SettingEntry(
    val title: String, val ko: String, val category: SettingsCategory, val level: SettingsLevel? = null,
    val tag: String? = null, val words: String = "", val subtitle: String? = null,
    val needs: (Settings, TailnetState) -> Prerequisite? = { _, _ -> null }, val perRemote: PerRemote? = null,
    val notes: List<String> = emptyList(),
)

/** [prerequisite], while [on] is false with the settings: the row waits for it. */
private fun until(prerequisite: Prerequisite, on: (Settings) -> Boolean): (Settings, TailnetState) -> Prerequisite? =
    { s, _ -> prerequisite.takeUnless { on(s) } }

/**
 * The tag each Workspace row has until Workspace has a page of its own (#919): the rows still sit on the Appearance
 * page under their old tags, so a jump marks the row by the tag it carries today.
 */
private val workspaceRowsToday = mapOf(
    "workspace-overview" to "appearance-overview",
    "workspace-rail-position" to "appearance-rail-position",
    "workspace-rail-switch-action" to "appearance-rail-switch-action",
    "workspace-minimized" to "appearance-minimized",
    "workspace-last-tab" to "appearance-last-tab",
    "workspace-undo-close" to "appearance-undo-close",
    "workspace-auto-balance" to "appearance-auto-balance",
    "workspace-keep-screen-on" to "appearance-keep-screen-on",
)

/** The tag the row of the setting [tag] carries on its page today. */
internal fun rowTagToday(tag: String): String = workspaceRowsToday[tag] ?: tag

private val railDynamic = Prerequisite("Shown when Rail position is Dynamic", "workspace-rail-position", Workspace)
private val tapsOn = Prerequisite("Shown when Use tap gestures is on", "keyboard-tap-gestures", Keyboard, SettingsLevel.TapGestures)
private val soundsOn = Prerequisite("Shown when Play activity sounds is on", "notifications-sounds", Notifications)
private val stayOn = Prerequisite("Shown when Stay connected in the background is on", "notifications-stay-connected", Notifications)
private val customHighlight = Prerequisite("Shown when Custom is chosen", "appearance-highlight-custom", Appearance, SettingsLevel.Highlight)
private val loggedIn = Prerequisite("Shown after you log in to Tailscale", "tailscale-node", Remotes, SettingsLevel.Device)
private val twoRowsEdited = Prerequisite("Shown after you move a key in Two rows", "keyboard-layout", Keyboard, SettingsLevel.KeyBar)

/**
 * What the control server waits for: nothing while a server of the person's own is its row; else the row that stands
 * for it on the Tailscale page ([controlServerRow]), which the same tag marks, and what that row means for it.
 */
private fun controlServerNeeds(s: Settings, state: TailnetState): Prerequisite? {
    val hint = when (controlServerRow(s, state)) {
        ControlServerRow.Field -> return null
        ControlServerRow.LogOut -> "Tailscale's own server: log out to change it"
        ControlServerRow.Advanced -> "Under Advanced, before you log in"
        ControlServerRow.Node -> "Under Advanced, while the node is off or asks you to log in"
    }
    return Prerequisite(hint, CONTROL_SERVER, Remotes, SettingsLevel.Device)
}

// Each alert row's own words, so a name shared with its kind's other rows (활동 소리) names none of them first.
private const val KindWords = "alert type, 알림 종류"
private const val NoticeWords = "background notification, notification, 백그라운드 알림, 알림"
private const val SoundWords = "activity sound, sound, 활동 소리, 소리"

/**
 * A kind of alert and its two switches, each found by what a screen reader says of it ("Activity sound, Work
 * completed") and going to its own row. Terminal notifications' notification switch is said by the kind's own name, so
 * the kind's entry goes to that switch rather than to the kind's heading.
 */
private fun alertKind(kind: PaneAlertKind, ko: String): List<SettingEntry> {
    val id = alertTagId(kind)
    val sound = SettingEntry("Activity sound, ${kind.label}", "$ko 활동 소리", Notifications, SettingsLevel.AlertTypes, "alert-$id-sound",
        words = SoundWords)
    if (kind == PaneAlertKind.Terminal) {
        return listOf(SettingEntry(kind.label, ko, Notifications, SettingsLevel.AlertTypes, "alert-$id-notification", words = NoticeWords), sound)
    }
    return listOf(
        SettingEntry(kind.label, ko, Notifications, SettingsLevel.AlertTypes, "alert-$id", words = KindWords),
        SettingEntry("Background notification, ${kind.label}", "$ko 백그라운드 알림", Notifications, SettingsLevel.AlertTypes,
            "alert-$id-notification", words = NoticeWords),
        sound,
    )
}

/** Every setting the search finds, in the order of the pages. */
internal val SettingsCatalog: List<SettingEntry> = listOf(
    SettingEntry("Size", "크기", Appearance, tag = "appearance-size", words = "interface size, ui size, scale, 화면 크기, 인터페이스"),
    SettingEntry("Pane style", "창 스타일", Appearance, tag = "appearance-pane-style", words = "padding, compact, comfortable, 여백"),
    SettingEntry("Highlight color", "강조 색", Appearance, SettingsLevel.Highlight, words = "accent, active pane, colour, 활성 창, 색상, 하이라이트"),
    SettingEntry("Custom color", "사용자 지정 색", Appearance, SettingsLevel.Highlight, "appearance-highlight-picker",
        words = "custom, highlight, color picker, saturation, brightness, 사용자 지정, 색상 선택",
        notes = listOf("Hue", "Hex", HighlightLowContrastNote), needs = until(customHighlight) { it.paneHighlight.isCustom }),
    SettingEntry("Font", "글꼴", Appearance, SettingsLevel.Font, words = "terminal font, typeface, import font, 폰트, 서체"),
    SettingEntry("Text style", "글꼴 스타일", Appearance, SettingsLevel.Font, "font-slot",
        words = "bold, italic, bold italic, font style, face, 굵게, 기울임, 스타일"),
    SettingEntry("Font size", "글꼴 크기", Appearance, tag = "appearance-font-size", words = "text size, zoom, 글자 크기"),
    SettingEntry("Line height", "줄 간격", Appearance, tag = "appearance-line-height", words = "line spacing, leading, 행간"),
    SettingEntry(TEXT_CONTRAST, "텍스트 대비 개선", Appearance, tag = "appearance-text-contrast", subtitle = TEXT_CONTRAST_LINE,
        words = "contrast, readability, 대비, 가독성"),
    SettingEntry(BOLD_BRIGHT, "굵은 글씨에 밝은 색", Appearance, tag = "appearance-bold-bright", words = "bold, bright, theme, 굵게, 밝은 색"),
    SettingEntry("Cursor", "커서", Appearance, SettingsLevel.Cursor, "appearance-cursor-style", words = "caret, 캐럿"),
    SettingEntry("Cursor style", "커서 모양", Appearance, SettingsLevel.Cursor, "appearance-cursor-style",
        words = "cursor, block, bar, underline, 블록, 막대, 밑줄"),
    SettingEntry("Force style", "커서 모양 고정", Appearance, SettingsLevel.Cursor, "appearance-force-cursor-style",
        subtitle = "Keep this cursor when a program asks for another", words = "cursor, 커서"),
    SettingEntry("Thickness", "커서 두께", Appearance, SettingsLevel.Cursor, "appearance-cursor-thickness", words = "cursor width, 커서"),
    SettingEntry("Rounded corners", "둥근 모서리", Appearance, SettingsLevel.Cursor, "appearance-cursor-rounded",
        subtitle = "Round the corners of the cursor's block, bar and underline", words = "cursor, round, 커서"),
    SettingEntry("Smooth movement", "부드러운 이동", Appearance, SettingsLevel.Cursor, "appearance-cursor-smooth",
        subtitle = "Glide between cells; Reduce Motion turns it off", words = "cursor, animation, glide, reduce motion, 커서, 애니메이션"),

    SettingEntry("Overview", "전체 보기", Workspace, tag = "workspace-overview", words = "overview layout, grid, windows, 개요, 창 목록"),
    SettingEntry("Rail position", "레일 위치", Workspace, tag = "workspace-rail-position",
        words = "rail, sidebar, left, right, dynamic, 레일, 사이드바, 왼쪽, 오른쪽"),
    SettingEntry("Switch action", "전환 동작", Workspace, tag = "workspace-rail-switch-action", words = "rail, shake, double tap, 레일, 흔들기",
        needs = until(railDynamic) { it.railPosition == RailPosition.Dynamic }),
    SettingEntry("Minimized windows", "최소화된 창", Workspace, tag = "workspace-minimized", words = "capsule, corner, minimize, 캡슐, 최소화"),
    SettingEntry("Closing last tab", "마지막 탭 닫기", Workspace, tag = "workspace-last-tab", words = "close tab, session, 탭 닫기"),
    SettingEntry("Undo Close lasts", "닫기 취소 시간", Workspace, tag = "workspace-undo-close",
        words = "undo, restore, reopen, 되돌리기, 실행 취소, 복원"),
    SettingEntry("Balance splits after opening or closing", "분할 균형 맞추기", Workspace, tag = "workspace-auto-balance",
        words = "split, balance, panes, 분할, 균형"),
    SettingEntry("Keep screen on while using Velo", "화면 켜짐 유지", Workspace, tag = "workspace-keep-screen-on",
        words = "screen on, sleep, timeout, display, 화면, 절전"),

    SettingEntry("Key bar", "키 바", Keyboard, SettingsLevel.KeyBar, "keyboard-layout", words = "keys, extra keys, toolbar, 키바, 단축키",
        notes = listOf(OneRowHint, TwoRowsStartHint, TwoRowsHint)),
    SettingEntry("Layout", "키 배열", Keyboard, SettingsLevel.KeyBar, "keyboard-layout", words = "key bar layout, one row, two rows, 한 줄, 두 줄",
        notes = KeyBarLayout.entries.map(::usedLayoutNote) + SidebarLayoutNote),
    SettingEntry("Joystick", "조이스틱", Keyboard, SettingsLevel.KeyBar, "keyboard-joystick-delay", words = "arrows, arrow keys, 화살표, 방향키", notes = listOf(NoJoystick)),
    SettingEntry("Repeat delay", "반복 지연", Keyboard, SettingsLevel.KeyBar, "keyboard-joystick-delay", words = "joystick, arrows, 조이스틱",
        subtitle = JoystickDelayCaption),
    SettingEntry("Up and Down", "위아래 간격", Keyboard, SettingsLevel.KeyBar, "keyboard-joystick-vertical", words = "joystick, 조이스틱",
        subtitle = JoystickVerticalCaption),
    SettingEntry("Left and Right", "좌우 간격", Keyboard, SettingsLevel.KeyBar, "keyboard-joystick-horizontal", words = "joystick, 조이스틱",
        subtitle = JoystickHorizontalCaption),
    SettingEntry("Draw keys on their own surface", "키를 별도 표면에 그리기", Keyboard, SettingsLevel.KeyBar, "keyboard-bar-surface",
        subtitle = KeyBarSurfaceCaption, words = "advanced, surface, latency, 고급, 지연"),
    SettingEntry(SplitAgainLabel, "한 줄 다시 나누기", Keyboard, SettingsLevel.KeyBar, SplitAgainRow,
        words = "two rows, reset, forget, start over, 두 줄, 초기화", needs = until(twoRowsEdited) { it.keyBarGrid != null }),
    SettingEntry("Macros", "매크로", Keyboard, SettingsLevel.Macros, words = "macro, shortcut, sequence, 단축 동작"),
    SettingEntry("Create macro", "매크로 만들기", Keyboard, SettingsLevel.Macros, "keyboard-create-macro-row", words = "macro, new, 새 매크로",
        notes = listOf(MacrosLimitNote)),
    SettingEntry("Open keyboard when a session connects", "세션이 연결되면 키보드 열기", Keyboard, tag = "keyboard-keep-open",
        subtitle = ConnectCaption, words = "keep keyboard open, soft keyboard, ime, 키보드 열기, 키보드 유지"),
    SettingEntry("Open keyboard from its button only", "버튼으로만 키보드 열기", Keyboard, tag = "keyboard-button-only",
        subtitle = KeyboardButtonOnlyCaption, words = "keyboard button, manual, ime, 수동"),
    SettingEntry("Key feel & sounds", "키감과 소리", Keyboard, SettingsLevel.KeyFeel, words = "key feel, feel, sound, haptics, 키감, 소리, 진동"),
    SettingEntry("Key feel", "키감", Keyboard, SettingsLevel.KeyFeel, "keyboard-feel", words = "feel, pebbles, switches, domes, 조약돌, 스위치",
        notes = KeyFeelPreset.entries.flatMap { listOf(it.label, it.line) } + FeelOffNote),
    SettingEntry("Haptic feedback", "햅틱 피드백", Keyboard, SettingsLevel.KeyFeel, "keyboard-haptics", subtitle = HapticsCaption,
        words = "vibration, haptics, 진동"),
    SettingEntry("Key sounds", "키 소리", Keyboard, SettingsLevel.KeyFeel, "keyboard-key-sounds", subtitle = KeySoundsCaption,
        words = "click, typing sound, 타자 소리", notes = SilenceNote.entries.mapNotNull { it.words }),
    SettingEntry("Volume", "키 소리 음량", Keyboard, SettingsLevel.KeyFeel, "keyboard-volume", words = "soft, medium, loud, 볼륨"),
    SettingEntry("Tap gestures", "탭 제스처", Keyboard, SettingsLevel.TapGestures, "keyboard-tap-gestures",
        subtitle = TapDelay, words = "gesture, use tap gestures, double tap, triple tap, 제스처", notes = listOf(EnterWarning, NoTapKeys)),
    SettingEntry("Double tap", "두 번 탭", Keyboard, SettingsLevel.TapGestures, "keyboard-double-tap", words = "tap gesture, 더블 탭",
        needs = until(tapsOn) { it.tapGestures }),
    SettingEntry("Triple tap", "세 번 탭", Keyboard, SettingsLevel.TapGestures, "keyboard-triple-tap", words = "tap gesture, 트리플 탭",
        needs = until(tapsOn) { it.tapGestures }),

    SettingEntry("Show background notifications", "백그라운드 알림 표시", Notifications, tag = "notifications-background",
        words = "notifications, alerts, permission, 알림, 권한"),
    SettingEntry("Play activity sounds", "활동 소리 재생", Notifications, tag = "notifications-sounds", words = "sound, chime, 소리"),
    SettingEntry("Sound volume", "알림 소리 음량", Notifications, tag = "notifications-volume", words = "activity volume, 볼륨",
        needs = until(soundsOn) { it.activitySounds }),
    SettingEntry("Alert types", "알림 종류", Notifications, SettingsLevel.AlertTypes, words = "alerts, kinds, 알림"),
    *alertKind(PaneAlertKind.Blocked, "응답 필요").toTypedArray(),
    *alertKind(PaneAlertKind.Done, "작업 완료").toTypedArray(),
    *alertKind(PaneAlertKind.Error, "작업 실패").toTypedArray(),
    *alertKind(PaneAlertKind.Working, "작업 시작").toTypedArray(),
    *alertKind(PaneAlertKind.Terminal, "터미널 알림").toTypedArray(),
    SettingEntry("Stay connected in the background", "백그라운드에서 연결 유지", Notifications, tag = "notifications-stay-connected",
        subtitle = "Android shows a quiet notification while Velo stays connected.", words = "background, keep alive, 백그라운드, 연결 유지"),
    SettingEntry("Battery", "배터리", Notifications, tag = "notifications-battery-row",
        words = "battery optimization, allow background running, unrestricted, 배터리 최적화", needs = until(stayOn) { it.stayConnected }),

    SettingEntry("Tailscale", "테일스케일", Remotes, SettingsLevel.Device, words = "vpn, tailnet, this device, node, 이 기기, 노드"),
    SettingEntry("Connect through Velo's own Tailscale node", "Velo 자체 Tailscale 노드로 연결", Remotes, SettingsLevel.Device, "tailscale-node",
        subtitle = NodeOffExplanation, words = "tailscale, tailnet, vpn, node, on, off, 테일스케일, 노드, 켜기", notes = listOf(TailnetPausedLine)),
    SettingEntry("Control server", "제어 서버", Remotes, SettingsLevel.Device, CONTROL_SERVER,
        words = "tailscale, headscale, login server, 로그인 서버", needs = ::controlServerNeeds, notes = listOf(ControlServerHelp)),
    SettingEntry("Send logs to Tailscale", "Tailscale에 로그 보내기", Remotes, SettingsLevel.Device, "tailscale-send-logs",
        subtitle = SendLogsExplanation, words = "tailscale, logs, flow logs, telemetry, 로그, 테일스케일", notes = listOf(SEND_LOGS_RESTART_NOTE, SEND_LOGS_NODE_OFF_NOTE, SEND_LOGS_SAVED_NOTE)),
    SettingEntry("Node name", "노드 이름", Remotes, SettingsLevel.Device, "tailscale-name",
        words = "rename, this node, device name, machine name, magicdns, 이름 바꾸기, 기기 이름"),
    SettingEntry("Sidebar icon", "사이드바 아이콘", Remotes, SettingsLevel.Device, "tailscale-icon",
        words = "this device, icon, change icon, 아이콘, 이 기기"),
    SettingEntry(SSH_KEY_ROW, "SSH 키", Remotes, SettingsLevel.SshKey, words = "ssh, key, fingerprint, public key, 공개 키, 지문",
        notes = listOf(AUTHORIZED_KEYS_TEXT)),
    SettingEntry("Log out", "로그아웃", Remotes, SettingsLevel.Device, "tailscale-log-out",
        words = "sign out, log out of tailscale, every remote disconnects, 로그아웃, 로그 아웃",
        notes = listOf(tailnetQuestion(TailnetAction.LogOut, "").text), needs = until(loggedIn) { it.tailnetControlLocked }),
    SettingEntry(KeyPageAction.Import.label, "키 가져오기", Remotes, SettingsLevel.SshKey, "ssh-import-key",
        words = "import, private key, key file, 개인 키, 키 파일"),
    SettingEntry(KeyPageAction.Replace.label, "키 교체", Remotes, SettingsLevel.SshKey, "ssh-replace-key", subtitle = REPLACE_KEY_NOTE,
        words = "new key, regenerate, phone key, 새 키, 키 바꾸기"),
    SettingEntry("Add Remote", "원격 추가", Remotes, tag = "remotes-add-remote-row",
        words = "add host, server, pair, qr code, new remote, 서버 추가, 페어링", notes = listOf(AddRemoteCommand)),
    SettingEntry(REMOTE_PROGRAM_COPY, "프로그램이 이 폰에 복사", Remotes, tag = "remotes-program-copy", subtitle = REMOTE_PROGRAM_COPY_LINE,
        words = "clipboard, copy, osc 52, remote control, 클립보드, 복사", notes = listOf(REMOTE_PROGRAM_COPY_NOTE)),
    SettingEntry(REMOTE_OPEN_LINKS, "Rex의 링크와 질문", Remotes, SettingsLevel.RemoteDetails, "remote-details-open-links",
        subtitle = REMOTE_OPEN_LINKS_LINE, words = "open links, rex open, remote control, 링크", perRemote = PerRemote.Any),
    SettingEntry(TAB_STARTS_TITLE, "새 탭 시작 명령", Remotes, SettingsLevel.RemoteDetails, "remote-details-tab-starts", words = "tab starts, startup command, 새 탭",
        perRemote = PerRemote.Any, notes = listOf(TAB_STARTS_NOTE)),
    SettingEntry("Proxy", "프록시", Remotes, SettingsLevel.RemoteDetails, "remote-details-advanced", words = "socks, socks5, http proxy",
        perRemote = PerRemote.Ssh, notes = listOf(ROUTE_NOTE, PROXY_HOST, PROXY_PORT, PROXY_USERNAME, PROXY_MISSING_NOTE, PROXY_SIGNIN_NOTE)),
    SettingEntry("Add jump host", "점프 호스트 추가", Remotes, SettingsLevel.RemoteDetails, "remote-details-advanced",
        words = "jump, bastion, hop, proxyjump, user@host, 경유 호스트", perRemote = PerRemote.Ssh, notes = listOf(ROUTE_NOTE)),
    SettingEntry("Jump hosts", "점프 호스트", Remotes, SettingsLevel.RemoteDetails, "remote-details-advanced",
        words = "jump, bastion, proxyjump, 경유 호스트", perRemote = PerRemote.Ssh, notes = listOf(ROUTE_NOTE)),
    SettingEntry("Host key", "호스트 키", Remotes, SettingsLevel.RemoteDetails, "remote-details-host-key", words = "fingerprint, known hosts, forget, 지문",
        perRemote = PerRemote.Ssh, notes = listOf(HOST_KEY_FORGET_TEXT)),

    SettingEntry("Updates", "업데이트", About, SettingsLevel.Updates, words = "update, upgrade, new version, 새 버전"),
    SettingEntry("Check for updates automatically", "업데이트 자동 확인", About, SettingsLevel.Updates, "updates-auto-check",
        subtitle = "When Velo opens, at most every 12 hours", words = "update, automatic, 자동"),
    SettingEntry("Notify me about updates", "업데이트 알림", About, SettingsLevel.Updates, "updates-notify",
        subtitle = "An Android notification, even when Velo is closed", words = "update, notification, 알림"),
    SettingEntry("Channel", "업데이트 채널", About, SettingsLevel.Updates, "updates-channel", words = "stable, preview, edge, beta, 릴리스"),
    SettingEntry("Open source licenses", "오픈 소스 라이선스", About, SettingsLevel.Licenses, words = "licenses, notices, 라이선스"),
    SettingEntry("Source code on GitHub", "GitHub 소스 코드", About, tag = "about-source", words = "github, source, repository, 소스"),
    SettingEntry("Copy version info", "버전 정보 복사", About, tag = "about-copy-version", words = "version, report, 버전"),
    SettingEntry("Copy debug info", "디버그 정보 복사", About, tag = "about-copy-debug", words = "logs, report, bug, 디버그, 로그"),
)

/** The setting whose row is [tag] (the page's own, not a saved remote's); null for a tag no setting has. */
internal fun catalogEntry(tag: String): SettingEntry? = SettingsCatalog.firstOrNull { it.tag == tag && it.perRemote == null }

/** The page and row of the setting [tag], as the catalog places it. */
internal fun settingRoute(tag: String): SettingsRoute {
    val entry = requireNotNull(catalogEntry(tag)) { "No setting has the tag $tag" }
    return SettingsRoute(entry.category, entry.level, setting = tag)
}

/** A setting the search found: its [title], where it is ([place]), what it waits for ([hint]), and where picking it goes. */
internal data class SettingsHit(val key: String, val title: String, val place: String, val hint: String?, val route: SettingsRoute)

/**
 * The settings [query] finds, the best first: a name, English or Korean, that is the words, then one that starts with
 * them, then one holding them, then the other words, the lines written about it and the place. Every word of the
 * query must be found. A row hidden behind another setting, with these [settings] and the node in [tailnet]
 * ([SettingEntry.needs]), is found with that setting's hint, and goes to it. A saved remote's own settings are listed
 * for each remote in [saved], and none is chosen for the person when there is none.
 */
internal fun searchSettings(query: String, settings: Settings, saved: List<Remote>, tailnet: TailnetState): List<SettingsHit> {
    val words = query.trim().lowercase()
    if (words.isEmpty()) return emptyList()
    val found = mutableListOf<Pair<Int, SettingsHit>>()
    fun offer(title: String, ko: String, others: List<String?>, hit: () -> SettingsHit) {
        score(words, title, ko, others.filterNotNull())?.let { found += it to hit() }
    }
    for (entry in SettingsCatalog) {
        val place = placeOf(entry.category, entry.level)
        val others = listOf(entry.words, entry.subtitle, place) + entry.notes
        val remotes = when (entry.perRemote) {
            null -> null
            PerRemote.Any -> saved
            PerRemote.Ssh -> saved.filter { isSshLocator(it.url) }
        }
        when {
            remotes == null -> offer(entry.title, entry.ko, others) {
                val waits = entry.needs(settings, tailnet)
                SettingsHit(keyOf(entry.title), entry.title, place, waits?.hint,
                    waits?.route ?: SettingsRoute(entry.category, entry.level, setting = entry.tag))
            }
            remotes.isEmpty() -> offer(entry.title, entry.ko, others) {
                val hint = if (entry.perRemote == PerRemote.Ssh) "In an SSH remote's details" else "In a saved remote's details"
                SettingsHit(keyOf(entry.title), entry.title, Remotes.title, hint, settingRoute("remotes-add-remote-row"))
            }
            else -> for (remote in remotes) {
                val name = remoteName(remote)
                offer(entry.title, entry.ko, others + name) {
                    SettingsHit(keyOf(entry.title) + "@" + remote.id, entry.title, "${Remotes.title} › $name", null,
                        SettingsRoute(Remotes, SettingsLevel.RemoteDetails, remoteId = remote.id, setting = entry.tag))
                }
            }
        }
    }
    for (remote in saved) {
        val name = remoteName(remote)
        offer(name, "", listOf(remote.url, "remote, host, server, 원격, 서버")) {
            SettingsHit("remote@" + remote.id, name, Remotes.title, null, SettingsRoute(Remotes, SettingsLevel.RemoteDetails, remoteId = remote.id))
        }
    }
    return found.sortedBy { it.first }.map { it.second }
}

/** How a saved remote is named: its label, else its address. */
internal fun remoteName(remote: Remote): String = remote.label.ifBlank { remote.url }

private fun placeOf(category: SettingsCategory, level: SettingsLevel?): String =
    if (level == null || level == SettingsLevel.RemoteDetails) category.title else "${category.title} › ${level.title}"

private fun keyOf(title: String) = title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

/**
 * How well [words] name a setting called [title] and, in Korean, [ko], whose [others] are its other words; null when
 * they do not. Either name that is the words comes first, then one that starts with them, then one holding them.
 */
private fun score(words: String, title: String, ko: String, others: List<String>): Int? {
    val names = listOf(title.lowercase(), ko.lowercase()).filter { it.isNotEmpty() }
    val tokens = words.split(' ').filter { it.isNotEmpty() }
    val all = (names + others.map { it.lowercase() }).joinToString(" ")
    if (!tokens.all { it in all } && words.replace(" ", "") !in all.replace(" ", "")) return null
    return when {
        names.any { it == words } -> 0
        names.any { it.startsWith(words) } -> 1
        names.any { name -> tokens.all { it in name } } -> 2
        else -> 3
    }
}

/** The settings' search field, over the categories: its words are the [session]'s, so folding the screen keeps them. */
@Composable
internal fun SettingsSearchField(session: SettingsSession, modifier: Modifier = Modifier) {
    SearchField(session.query, { session.query = it }, modifier.testTag("settings-search"), placeholder = "Search settings",
        inputModifier = Modifier.testTag("settings-search-input"))
}

/**
 * What the search found, in the categories' place: each setting's name, where it is, and what it waits for; a tap
 * goes there ([onPick]). With nothing found it says so, and a screen reader hears it as the words change.
 */
@Composable
internal fun SettingsSearchResults(hits: List<SettingsHit>, onPick: (SettingsHit) -> Unit, modifier: Modifier = Modifier) {
    val c = VeloTheme.surface
    val space = VeloTheme.space
    val type = VeloTheme.type
    Column(modifier.testTag("settings-search-results"), verticalArrangement = Arrangement.spacedBy(space.s4)) {
        if (hits.isEmpty()) Text("No settings match", Modifier.fillMaxWidth().testTag("settings-search-empty")
            .padding(horizontal = space.s12, vertical = space.s8).semantics { liveRegion = LiveRegionMode.Polite },
            style = type.caption, color = c.secondary)
        for (hit in hits) key(hit.key) {
            Column(
                Modifier.testTag("settings-search-hit-${hit.key}").fillMaxWidth().heightIn(min = VeloTheme.sizes.row.coerceAtLeast(MinTouch))
                    .clip(rounded(VeloTheme.radii.nav)).clickable(role = Role.Button) { onPick(hit) }
                    .padding(horizontal = space.s12, vertical = space.s8),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(hit.title, Modifier.testTag("settings-search-hit-${hit.key}-title"), style = type.body, color = c.text)
                Text(hit.place, style = type.caption, color = c.secondary)
                hit.hint?.let { Text(it, Modifier.testTag("settings-search-hit-${hit.key}-hint"), style = type.caption, color = c.secondary) }
            }
        }
    }
}
