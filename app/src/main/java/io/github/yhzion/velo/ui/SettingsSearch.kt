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
import io.github.yhzion.velo.TabStart
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.SendLogsExplanation
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.ui.SettingsCategory.About
import io.github.yhzion.velo.ui.SettingsCategory.Keyboard
import io.github.yhzion.velo.ui.SettingsCategory.Notifications
import io.github.yhzion.velo.ui.SettingsCategory.Remotes
import io.github.yhzion.velo.ui.SettingsCategory.Terminal
import io.github.yhzion.velo.ui.SettingsCategory.Workspace
import io.github.yhzion.velo.ui.theme.MinTouch
import io.github.yhzion.velo.ui.theme.SearchField
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.choiceFocus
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

// Keep the old category names together when a control moves to a different page.
private const val AppearanceWords = "Appearance, 외관"
private const val WorkspaceWords = "Workspace, 작업 공간"
private const val RemotesWords = "Remotes, 원격"
private const val AboutWords = "About, 정보"

/**
 * A setting as the search finds it: its [title] and [ko] name, the words it is looked for with ([words], English and
 * Korean), [sectionWords] for the new headings, its [subtitle], other fixed lines on its page ([notes]), and
 * where it is: a [category], the page under it ([level]) and its row ([tag]; null for a page itself, opened at its
 * top). [needs] says what the row waits for with these settings while the node is in its state, null while it is on
 * its page; the search then names that and goes there. A setting [perRemote] is each saved remote's own: the search
 * lists it once per remote, in that remote's details.
 */
internal class SettingEntry(
    val title: String, val ko: String, val category: SettingsCategory, val level: SettingsLevel? = null,
    val tag: String? = null, words: String = "", val subtitle: String? = null,
    val needs: (Settings, TailnetState) -> Prerequisite? = { _, _ -> null }, val perRemote: PerRemote? = null,
    val notes: List<String> = emptyList(),
    section: String? = null, subsection: String? = null, val sectionWords: String? = null,
    val formerCategory: String? = when (category) {
        Workspace -> WorkspaceWords
        Terminal -> "$AppearanceWords, 터미널"
        Remotes -> RemotesWords
        About -> AboutWords
        else -> null
    },
    choices: List<String> = emptyList(),
) {
    // A complete choice should beat a substring of another title.
    val words = if (choices.isEmpty()) words else words + ", " + choices.joinToString(", ")
    // A section is a heading, never an extra Back step. Skip a page's own name on its result.
    private val heading = section ?: when (level) {
        SettingsLevel.Device -> "This device"
        SettingsLevel.SshKey -> "SSH"
        SettingsLevel.Updates -> "App version"
        SettingsLevel.Licenses -> "About"
        else -> when (category) {
            Remotes -> "Saved"
            About -> "About"
            else -> null
        }
    }
    val place = listOfNotNull(category.title, heading, level?.title?.takeUnless { it.isEmpty() || it == title }, subsection).joinToString(" › ")
    // A breadcrumb query still names the page itself, even when the result shows only its parent.
    val path = if (level?.title == title) "$place › $title" else place

    // Only a title or named choice and its own headings qualify. A keyword, hint or child's
    // location can still match, but cannot stand in for the destination.
    private val names = (listOfNotNull(title, ko, level?.title?.takeIf { tag == null }) + choices).map { it.compact() }
    private val locations = buildSet {
        for (aliases in listOfNotNull(formerCategory, sectionWords)) {
            for (alias in aliases.split(", ")) add(alias.compact())
        }
        val parts = place.compact().split('›')
        for (start in parts.indices) for (end in start + 1..parts.size) {
            val location = parts.subList(start, end).joinToString("›")
            add(location)
            add(location.replace("›", ""))
        }
    }

    fun namesDestination(query: String): Boolean {
        fun here(location: String) = location in locations || oldPagePaths[location]?.contains(this) == true
        if ('›' in query) {
            // Root rows without a breadcrumb cannot supply a separator.
            return '›' in path && (query.substringAfterLast('›') in names && here(query.substringBeforeLast('›')) ||
                query.substringBefore('›') in names && here(query.substringAfter('›')))
        }
        return names.any { name ->
            query == name || query.startsWith(name) && here(query.removePrefix(name)) ||
                query.endsWith(name) && here(query.removeSuffix(name))
        }
    }
}

/** [prerequisite], while [on] is false with the settings: the row waits for it. */
private fun until(prerequisite: Prerequisite, on: (Settings) -> Boolean): (Settings, TailnetState) -> Prerequisite? =
    { s, _ -> prerequisite.takeUnless { on(s) } }

private val railDynamic = Prerequisite("Shown when Rail position is Dynamic", "workspace-rail-position", Workspace)
private val tapsOn = Prerequisite("Shown when Use tap gestures is on", "keyboard-tap-gestures", Keyboard, SettingsLevel.TapGestures)
private val soundsOn = Prerequisite("Shown when Play activity sounds is on", "notifications-sounds", Notifications)
private val stayOn = Prerequisite("Shown when Stay connected in the background is on", "notifications-stay-connected", Notifications)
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

private val proxyFields = listOf(PROXY_HOST, PROXY_PORT, PROXY_USERNAME)

/** Every setting the search finds, in the order of the pages. */
internal val SettingsCatalog: List<SettingEntry> = listOf(
    SettingEntry("Size", "크기", Workspace, tag = "appearance-size", formerCategory = AppearanceWords, sectionWords = "display", words = "interface size, ui size, scale, 화면 크기, 인터페이스", section = "Appearance"),
    SettingEntry("Color scheme", "색상 모드", Workspace, tag = "appearance-color-scheme", section = "Appearance",
        sectionWords = "인터페이스, 외관", choices = listOf("Auto", "Light", "Dark", "자동", "라이트", "다크"),
        words = "app color, colour scheme, light mode, dark mode, system default, 앱 색상, 색상 구성표, 밝은 모드, 어두운 모드, 시스템 설정, 기기 설정"),
    SettingEntry("Tint with theme", "테마 색 적용", Workspace, tag = "appearance-tint-with-theme", section = "Appearance",
        sectionWords = "인터페이스, 외관", subtitle = TintCaption, words = "tint, look, surfaces, 틴트, 물들이기",
        notes = listOf(TintServerColorsNote)),
    SettingEntry("Rail position", "레일 위치", Workspace, tag = "workspace-rail-position", subtitle = RailCaption,
        sectionWords = "layout, 도구 막대", words = "rail, sidebar, left, right, dynamic, 레일, 사이드바, 왼쪽, 오른쪽", section = "Toolbar"),
    SettingEntry("Switch action", "전환 동작", Workspace, tag = "workspace-rail-switch-action", subtitle = SwitchCaption, sectionWords = "layout, 도구 막대", words = "rail, shake, double tap, hold, long press, 길게 누르기, 사이드바 버튼, 레일, 흔들기",
        needs = until(railDynamic) { it.railPosition == RailPosition.Dynamic }, section = "Toolbar"),
    SettingEntry("Show colored icons", "컬러 아이콘 표시", Workspace, SettingsLevel.CustomizeTabs, tag = "appearance-icon-color",
        formerCategory = AppearanceWords, sectionWords = "$WorkspaceWords, 탭 사용자화, 도구 막대", words = "program icons, tab, colour, monochrome, always, active panes, active tabs, never, 프로그램 아이콘, 탭, 색상, 활성 패널, 흑백", section = "Toolbar", subsection = "Tab icons"),
    SettingEntry("Shell icon color", "셸 아이콘 색상", Workspace, SettingsLevel.CustomizeTabs, tag = "appearance-shell-theme",
        formerCategory = AppearanceWords, sectionWords = "$WorkspaceWords, 탭 사용자화, 도구 막대", words = "program icons, terminal, default artwork, text color, accent color, shell icon theme, 셸 아이콘 테마, theme colors, theme accent, 프로그램 아이콘, 쉘, 터미널, 테마 색상, 강조색", section = "Toolbar", subsection = "Tab icons"),
    SettingEntry("Layout", "배치", Workspace, tag = "workspace-overview", subtitle = OverviewCaption, sectionWords = "layout, overview, 전체 보기", words = "overview, 전체 보기, layout, row, grid, 탭 미리보기, 탭 목록, 그리드", section = "Overview"),
    SettingEntry("Show New Tab card", "새 탭 카드 표시", Workspace, tag = "workspace-overview-new-tab-card", sectionWords = "overview, 전체 보기", words = "overview, 전체 보기, new tab, card, 새 탭, 카드", section = "Overview"),
    SettingEntry("Show New Session chip", "새 세션 칩 표시", Workspace, tag = "workspace-overview-new-session-chip", sectionWords = "overview, 전체 보기", words = "overview, 전체 보기, new session, chip, plus, 새 세션, 칩", section = "Overview"),
    SettingEntry("Session on last tab closed", "마지막 탭 닫기", Workspace, SettingsLevel.CustomizeTabs, tag = "workspace-last-tab", subtitle = LastTabCaption, sectionWords = "tabs & splits, 탭 사용자화, 도구 막대", words = "close tab, session, closing last tab, 탭 닫기", section = "Toolbar", subsection = "Closing tabs"),
    SettingEntry(FourFingerSetting, "네 손가락 전체 화면", Workspace, SettingsLevel.CustomizeTabs, tag = FourFingerTag,
        subtitle = FourFingerHint, words = "fullscreen, four fingers, pinch, spread, gesture, 제스처, 펼치기, 오므리기",
        section = "Toolbar", subsection = "Gestures"),
    SettingEntry("Pane style", "패널 스타일", Workspace, tag = "appearance-pane-style", formerCategory = AppearanceWords, sectionWords = "display", words = "padding, compact, comfortable, 패널, 페인, 여백", section = "Panes"),
    SettingEntry("Balance splits after opening or closing", "분할 균형 맞추기", Workspace, SettingsLevel.CustomizePanes, tag = "workspace-auto-balance", subtitle = BalanceCaption,
        sectionWords = "tabs & splits, 패널 사용자화, 분할 및 포커스", words = "split, balance, panes, 자동, 분할, 균형", section = "Panes", subsection = "Splits & focus"),
    SettingEntry("Minimized windows", "최소화된 창", Workspace, SettingsLevel.CustomizePanes, tag = "workspace-minimized", sectionWords = "layout, 패널 사용자화, 플로팅 창", words = "capsule, corner, minimize, 캡슐, 모서리, 위치, 최소화", section = "Panes", subsection = "Floating windows"),
    // It was never under Workspace, and its caption names Undo Close: that old name with those words is the next row's alone.
    SettingEntry(CONFIRM_CLOSE, "닫기 전 확인", Workspace, tag = "workspace-confirm-close", formerCategory = null,
        subtitle = ConfirmCloseCaption, choices = listOf("Never", "Automatic", "Always", "안 함", "자동", "항상"),
        words = "ask before closing, close confirmation, warning, prompt, never ask, always confirm, running program, close tab, close pane, close session, 닫을 때 묻기, 닫기 확인, 경고, 실행 중인 프로그램, 탭 닫기, 패널 닫기, 세션 닫기",
        section = "Closing"),
    SettingEntry("Undo Close lasts", "닫기 되돌리기 시간", Workspace, tag = "workspace-undo-close",
        sectionWords = "tabs & splits", words = "undo, restore, reopen, 되돌리기, 실행 취소, 복원", section = "Closing"),

    SettingEntry("Font", "글꼴", Terminal, SettingsLevel.Font, words = "terminal font, typeface, 폰트, 서체, 터미널 글꼴", section = "Typography"),
    SettingEntry(ImportFont, "글꼴 가져오기", Terminal, SettingsLevel.Font, "font-import-button", words = "ttf, otf, ttc, 폰트 가져오기", section = "Typography"),
    SettingEntry("Text style", "글꼴 스타일", Terminal, SettingsLevel.Font, "font-slot",
        words = "bold, italic, bold italic, font style, face, 굵게, 기울임, 스타일", section = "Typography"),
    SettingEntry("Font size", "글꼴 크기", Terminal, tag = "appearance-font-size", words = "text size, zoom, 글자 크기", section = "Typography"),
    SettingEntry("Line height", "줄 간격", Terminal, tag = "appearance-line-height", words = "line spacing, leading, 행간", section = "Typography"),
    SettingEntry(SettingsLevel.TerminalPalette.title, "터미널 팔레트", Terminal, SettingsLevel.TerminalPalette,
        words = "terminal colors, colors, colour, look, looks, theme, ANSI, preset, adjust, server colors, foreground, background, cursor, selection, hex, contrast, 터미널 색상, 테마, 색", section = "Colors"),
    SettingEntry(TEXT_CONTRAST, "텍스트 대비 개선", Terminal, tag = "appearance-text-contrast", subtitle = TEXT_CONTRAST_LINE,
        words = "contrast, readability, 대비, 가독성", section = "Colors"),
    SettingEntry(BOLD_BRIGHT, "굵은 글씨에 밝은 색", Terminal, tag = "appearance-bold-bright", words = "bold, bright, theme, 굵게, 밝은 색", section = "Colors"),
    SettingEntry("Cursor", "커서", Terminal, SettingsLevel.Cursor, "appearance-cursor-style", words = "caret, 캐럿"),
    SettingEntry("Cursor style", "커서 모양", Terminal, SettingsLevel.Cursor, "appearance-cursor-style",
        words = "cursor, block, bar, underline, 블록, 막대, 밑줄"),
    SettingEntry("Force style", "커서 모양 고정", Terminal, SettingsLevel.Cursor, "appearance-force-cursor-style",
        subtitle = FORCE_STYLE_LINE, words = "cursor, 커서"),
    SettingEntry("Thickness", "커서 두께", Terminal, SettingsLevel.Cursor, "appearance-cursor-thickness", words = "cursor width, 커서"),
    SettingEntry("Rounded corners", "둥근 모서리", Terminal, SettingsLevel.Cursor, "appearance-cursor-rounded",
        subtitle = CURSOR_ROUNDED_LINE, words = "cursor, round, 커서"),
    SettingEntry("Smooth movement", "부드러운 이동", Terminal, SettingsLevel.Cursor, "appearance-cursor-smooth",
        subtitle = CURSOR_SMOOTH_LINE, words = "cursor, animation, glide, reduce motion, 커서, 애니메이션"),
    SettingEntry(DEFAULT_FOLDER, "기본 폴더", Terminal, tag = "terminal-default-folder", section = "New Sessions",
        words = "new session, start folder, working directory, cwd, path, home folder, 새 세션, 시작 폴더, 작업 디렉터리, 경로, 홈 폴더",
        notes = listOf(DEFAULT_FOLDER_HELP)),

    SettingEntry("Key bar", "키 바", Keyboard, SettingsLevel.KeyBar, "keyboard-layout", words = "keys, extra keys, toolbar, 키바, 단축키",
        notes = listOf(OneRowHint, TwoRowsStartHint, TwoRowsHint)),
    SettingEntry("Layout", "키 바 줄 배치", Keyboard, SettingsLevel.KeyBar, "keyboard-layout", words = "key bar layout, one row, two rows, 키 배열, 한 줄, 두 줄",
        notes = KeyBarLayout.entries.map(::usedLayoutNote) + SidebarLayoutNote),
    SettingEntry("Joystick", "조이스틱", Keyboard, SettingsLevel.KeyBar, "keyboard-joystick-delay", words = "arrows, arrow keys, 화살표, 방향키", notes = listOf(NoJoystick)),
    SettingEntry("Repeat delay", "반복 지연", Keyboard, SettingsLevel.KeyBar, "keyboard-joystick-delay", words = "joystick, arrows, 조이스틱",
        subtitle = JoystickDelayCaption),
    SettingEntry("Up and Down", "위아래 반복 간격", Keyboard, SettingsLevel.KeyBar, "keyboard-joystick-vertical", words = "joystick, 조이스틱",
        subtitle = JoystickVerticalCaption),
    SettingEntry("Left and Right", "좌우 반복 간격", Keyboard, SettingsLevel.KeyBar, "keyboard-joystick-horizontal", words = "joystick, 조이스틱",
        subtitle = JoystickHorizontalCaption),
    SettingEntry("Draw keys on their own surface", "키를 별도 표면에 그리기", Keyboard, SettingsLevel.KeyBar, "keyboard-bar-surface",
        subtitle = KeyBarSurfaceCaption, words = "advanced, surface, latency, 고급, 지연"),
    SettingEntry(SplitAgainLabel, "한 줄 다시 나누기", Keyboard, SettingsLevel.KeyBar, SplitAgainRow,
        words = "two rows, reset, forget, start over, 두 줄, 초기화", needs = until(twoRowsEdited) { it.keyBarGrid != null }),
    SettingEntry("Macros", "매크로", Keyboard, SettingsLevel.Macros, words = "macro, shortcut, sequence, 단축 동작"),
    SettingEntry("Create macro…", "매크로 만들기", Keyboard, SettingsLevel.Macros, "keyboard-create-macro-row", words = "macro, new, 새 매크로",
        notes = listOf(MacrosLimitNote)),
    SettingEntry("Open keyboard when a session connects", "세션이 연결되면 키보드 열기", Keyboard, tag = "keyboard-keep-open",
        subtitle = ConnectCaption, words = "keep keyboard open, soft keyboard, ime, 키보드 열기, 키보드 유지"),
    SettingEntry("Open keyboard from its button only", "버튼으로만 키보드 열기", Keyboard, tag = "keyboard-button-only",
        subtitle = KeyboardButtonOnlyCaption, words = "keyboard button, manual, ime, 수동"),
    SettingEntry(FullScreenKeyboardSetting, "전체 화면에서 키보드 표시", Keyboard, tag = FullScreenKeyboardTag,
        subtitle = FullScreenKeyboardHint, words = "fullscreen keyboard, ime, key bar, 소프트 키보드, 키 바", section = "Software keyboard"),
    SettingEntry("Key feel & sounds", "키감과 소리", Keyboard, SettingsLevel.KeyFeel, words = "key feel, feel, sound, haptics, 키감, 소리, 진동"),
    SettingEntry("Key feel", "키감", Keyboard, SettingsLevel.KeyFeel, "keyboard-feel", words = "feel, pebbles, switches, domes, 조약돌, 스위치, 적축, 청축, 무접점, 돔",
        notes = KeyFeelPreset.entries.flatMap { listOf(it.label, it.line) } + FeelOffNote),
    SettingEntry("Haptic feedback", "햅틱 피드백", Keyboard, SettingsLevel.KeyFeel, "keyboard-haptics", subtitle = HapticsCaption,
        words = "vibration, haptics, 진동"),
    SettingEntry("Key sounds", "키 소리", Keyboard, SettingsLevel.KeyFeel, "keyboard-key-sounds", subtitle = KeySoundsCaption,
        words = "click, typing sound, 타자 소리", notes = SilenceNote.entries.mapNotNull { it.words }),
    SettingEntry("Volume", "키 소리 음량", Keyboard, SettingsLevel.KeyFeel, "keyboard-volume", words = "soft, medium, loud, 작게, 보통, 크게, 볼륨"),
    SettingEntry("Tap gestures", "탭 제스처", Keyboard, SettingsLevel.TapGestures, "keyboard-tap-gestures",
        subtitle = TapDelay, words = "gesture, use tap gestures, double tap, triple tap, 제스처", notes = listOf(EnterWarning, NoTapKeys)),
    SettingEntry("Double tap", "두 번 탭", Keyboard, SettingsLevel.TapGestures, "keyboard-double-tap", words = "tap gesture, 더블 탭",
        needs = until(tapsOn) { it.tapGestures }),
    SettingEntry("Triple tap", "세 번 탭", Keyboard, SettingsLevel.TapGestures, "keyboard-triple-tap", words = "tap gesture, 트리플 탭",
        needs = until(tapsOn) { it.tapGestures }),

    SettingEntry("Show background notifications", "백그라운드 알림 표시", Notifications, tag = "notifications-background",
        words = "notifications, alerts, permission, 알림, 권한"),
    SettingEntry("Play activity sounds", "활동 소리 재생", Notifications, tag = "notifications-sounds", words = "sound, chime, 소리",
        notes = activitySilenceNotes("notifications-sounds")),
    SettingEntry("Activity sound volume", "활동 소리 음량", Notifications, tag = "notifications-volume", words = "activity volume, 볼륨",
        notes = activitySilenceNotes("notifications-volume"), needs = until(soundsOn) { it.activitySounds }),
    SettingEntry("Alert types", "알림 종류", Notifications, SettingsLevel.AlertTypes, words = "alerts, kinds, 알림"),
    *alertKind(PaneAlertKind.Blocked, "응답 필요").toTypedArray(),
    *alertKind(PaneAlertKind.Done, "작업 완료").toTypedArray(),
    *alertKind(PaneAlertKind.Error, "작업 실패").toTypedArray(),
    *alertKind(PaneAlertKind.Working, "작업 시작").toTypedArray(),
    *alertKind(PaneAlertKind.Terminal, "터미널 알림").toTypedArray(),
    SettingEntry("Stay connected in the background", "백그라운드에서 연결 유지", Notifications, tag = "notifications-stay-connected",
        subtitle = STAY_CONNECTED_LINE, words = "background, keep alive, 백그라운드, 연결 유지"),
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
    SettingEntry(KeyPageAction.Import.label, "키 가져오기", Remotes, SettingsLevel.SshKey, KeyPageAction.Import.tag,
        words = "import, private key, key file, 개인 키, 키 파일"),
    SettingEntry(KeyPageAction.Replace.label, "키 교체", Remotes, SettingsLevel.SshKey, KeyPageAction.Replace.tag, subtitle = REPLACE_KEY_NOTE,
        words = "new key, regenerate, phone key, 새 키, 키 바꾸기"),
    SettingEntry(AddRemoteCommand, "원격 추가", Remotes, tag = "remotes-add-remote-row",
        words = "add host, server, pair, qr code, new remote, 서버 추가, 페어링"),
    SettingEntry(RESTORE_FORWARD, "포트 자동 복구", Remotes, tag = REMOTES_SAVED, subtitle = RESTORE_FORWARD_LINE,
        words = "port forward, port forwarding, forwarded ports, localhost, 포트 전달, 포트 포워딩, 자동 복구"),
    SettingEntry(REMOTE_OPEN_LINKS, "Rex의 링크와 질문", Remotes, SettingsLevel.RemoteDetails, "remote-details-open-links",
        subtitle = REMOTE_OPEN_LINKS_LINE, words = "open links, rex open, remote control, 링크", perRemote = PerRemote.Any),
    SettingEntry(TAB_STARTS_TITLE, "새 탭 시작 명령", Remotes, SettingsLevel.RemoteDetails, "remote-details-tab-starts", words = "tab starts, startup command, 새 탭",
        perRemote = PerRemote.Any, notes = listOf(TAB_STARTS_NOTE)),
    SettingEntry("Proxy", "프록시", Remotes, SettingsLevel.RemoteDetails, "remote-details-advanced", words = "socks, socks5, http proxy",
        perRemote = PerRemote.Ssh, notes = listOf(ROUTE_NOTE) + proxyFields + listOf(PROXY_MISSING_NOTE, PROXY_SIGNIN_NOTE)),
    SettingEntry("Add jump host", "점프 호스트 추가", Remotes, SettingsLevel.RemoteDetails, "remote-details-advanced",
        words = "jump, bastion, hop, proxyjump, user@host, 경유 호스트", perRemote = PerRemote.Ssh, notes = listOf(ROUTE_NOTE)),
    SettingEntry("Jump hosts", "점프 호스트", Remotes, SettingsLevel.RemoteDetails, "remote-details-advanced",
        words = "jump, bastion, proxyjump, 경유 호스트", perRemote = PerRemote.Ssh, notes = listOf(ROUTE_NOTE)),
    SettingEntry("Host key", "호스트 키", Remotes, SettingsLevel.RemoteDetails, "remote-details-host-key", words = "fingerprint, known hosts, forget, 지문",
        perRemote = PerRemote.Ssh, notes = listOf(HOST_KEY_FORGET_TEXT)),
    // Settings M1 had it under Terminal (#1081): the old place still finds it (#1150).
    SettingEntry(REMOTE_PROGRAM_COPY, "프로그램의 클립보드 복사 허용", Remotes, tag = "remotes-program-copy", subtitle = REMOTE_PROGRAM_COPY_LINE,
        sectionWords = "권한, Terminal, 터미널", words = "clipboard, copy, osc 52, remote control, 클립보드, 복사", notes = listOf(REMOTE_PROGRAM_COPY_NOTE), section = "Permissions"),
    SettingEntry(REMOTE_PROGRAM_SOUND, "프로그램의 소리 재생 허용", Remotes, tag = "remotes-program-sound", subtitle = REMOTE_PROGRAM_SOUND_LINE,
        sectionWords = "권한", words = "speaker, audio, rex speaker, rex audio, play sound, 스피커, 소리, 오디오", section = "Permissions"),
    SettingEntry(REMOTE_PROGRAM_MICROPHONE, "프로그램의 마이크 사용 허용", Remotes, tag = "remotes-program-microphone", subtitle = REMOTE_PROGRAM_MICROPHONE_LINE,
        sectionWords = "권한", words = "mic, record, voice, dictation, rex microphone, rex audio, 마이크, 녹음, 음성", section = "Permissions"),

    SettingEntry("Keep screen on while using Velo", "화면 켜짐 유지", About, tag = "workspace-keep-screen-on",
        formerCategory = WorkspaceWords, sectionWords = "phone, 이 기기", words = "screen on, sleep, timeout, display, 화면, 절전", section = "This device"),
    SettingEntry("Updates", "업데이트", About, SettingsLevel.Updates, words = "update, upgrade, new version, 새 버전"),
    SettingEntry("Check for updates automatically", "업데이트 자동 확인", About, SettingsLevel.Updates, "updates-auto-check",
        subtitle = AUTO_CHECK_LINE, words = "update, automatic, 자동"),
    SettingEntry("Notify me about updates", "업데이트 알림", About, SettingsLevel.Updates, "updates-notify",
        subtitle = NOTIFY_LINE, words = "update, notification, 알림"),
    SettingEntry("Channel", "업데이트 채널", About, SettingsLevel.Updates, "updates-channel", words = "stable, preview, edge, beta, 릴리스"),
    SettingEntry("Open source licenses", "오픈 소스 라이선스", About, SettingsLevel.Licenses, words = "licenses, notices, 라이선스"),
    SettingEntry("Source code on GitHub", "GitHub 소스 코드", About, tag = "about-source", words = "github, source, repository, 소스"),
    SettingEntry("Copy version info", "버전 정보 복사", About, tag = "about-copy-version", words = "version, report, 버전"),
    SettingEntry("Copy debug info", "디버그 정보 복사", About, tag = "about-copy-debug", words = "logs, report, bug, 디버그, 로그"),
)

// These two hits open navigation pages. They add no stored setting or row to the existing catalog.
internal val SettingsNavigationEntries = listOf(
    SettingEntry(SettingsLevel.CustomizeTabs.title, "탭 사용자화", Workspace, SettingsLevel.CustomizeTabs,
        section = "Toolbar", words = "탭 사용자 지정, 탭 설정"),
    SettingEntry(SettingsLevel.CustomizePanes.title, "패널 사용자화", Workspace, SettingsLevel.CustomizePanes,
        section = "Panes", words = "패널 사용자 지정, 페인 사용자화, 패널 설정"),
)
private val searchable = SettingsCatalog + SettingsNavigationEntries
private const val DestinationScore = 1
private const val PathScore = 4

private val oldPageCategories = buildMap {
    for (level in SettingsLevel.entries) {
        val categories = when (level) {
            SettingsLevel.Font, SettingsLevel.Cursor -> AppearanceWords
            SettingsLevel.KeyBar, SettingsLevel.Macros, SettingsLevel.KeyFeel, SettingsLevel.TapGestures -> "Keyboard, 키보드"
            SettingsLevel.AlertTypes -> "Notifications, 알림"
            SettingsLevel.Device, SettingsLevel.SshKey -> RemotesWords
            SettingsLevel.Updates, SettingsLevel.Licenses -> AboutWords
            else -> continue
        }
        put(level, categories.split(", "))
    }
}

private val oldPlaces = oldPageCategories.mapValues { (level, names) -> "${names.first()} › ${level.title}" }
private val oldCategories = oldPageCategories.values.flatten().map { it.lowercase() }.toSet()

private fun String.compact() = lowercase().replace(" ", "")

// A space-free query can continue from an old page title into its notes ("Keybar Joy").
// Keep the original field order. New headings and aliases are searched separately so
// a subtitle ending in "closed" followed by "General" cannot supply "edge".
private val compactCatalog = SettingsCatalog.associateWith { entry ->
    val place = oldPlaces[entry.level] ?: entry.formerCategory?.substringBefore(',') ?: entry.category.title
    val fields = listOfNotNull(entry.title, entry.ko, entry.words, entry.subtitle, place) + entry.notes
    fields.joinToString("") { it.compact() }
}

// A complete old breadcrumb names the page and its children in catalog order.
// Match it as a unit: a word in another heading (e.g. Terminal in Font size)
// does not make that setting a child of Terminal font.
private val oldPagePaths = buildMap {
    val byLevel = SettingsCatalog.groupBy { it.level }
    for ((level, categories) in oldPageCategories) {
        val entries = byLevel.getValue(level)
        val page = entries.first()
        val names = if (level == SettingsLevel.Font) listOf(level.title, "터미널 글꼴", page.title, page.ko)
            else listOf(level.title, page.ko)
        for (category in categories) for (name in names) {
            put("$category›$name".compact(), entries)
        }
    }
}

// A location alone is still a search. Otherwise keep each host paired with
// its own detail, even when no pair survives the protocol check.
private class RemoteQuery(
    val location: List<Remote> = emptyList(), val scopes: Map<Remote, HostMatch>? = null,
)

private val details = SettingsCatalog.filter { it.perRemote != null }
private val detailTitles = buildMap {
    for (entry in details) {
        put(entry.title.compact(), entry)
        put(entry.ko.compact(), entry)
    }
}

// Only complete, searchable editor labels can also fix a host boundary.
// Keep the field's own wording with either indexed name of its group.
// Notes such as the proxy password explanation remain ordinary search text.
private val detailControls = buildMap {
    fun group(title: String, labels: List<String>) {
        val entry = detailTitles.getValue(title.compact())
        for (label in labels) {
            val field = label.removePrefix("$title ")
            put("$title $field".lowercase(), entry)
            put("${entry.ko} $field".lowercase(), entry)
        }
    }
    group("Proxy", proxyFields)
    group(TAB_STARTS_TITLE, TabStart.Kind.entries.map(::tabStartKindLabel))
    group(SshDetail.HostKey.label, listOf(FORGET))
    put(JUMP_HOST.lowercase(), detailTitles.getValue("Jump hosts".compact()))
}
private val compactControls = detailControls.mapKeys { it.key.compact() }

// A term can come from any field of the same row. The location and the
// host are already accounted for, so neither can supply a missing word.
private val detailFields = details.associateWith { entry ->
    (listOfNotNull(entry.title, entry.ko, entry.words, entry.sectionWords, entry.subtitle) + entry.notes)
        .map { it.compact() }
}
private val detailKeywords = details.map { entry ->
    "${entry.title} ${entry.ko} ${entry.words}".lowercase().split(' ', ',').toSet()
}

private fun String.detailRows(): Set<SettingEntry> {
    val phrase = compact()
    val terms = lowercase().split(' ').filter { it.isNotEmpty() }
    return details.filterTo(mutableSetOf()) { entry ->
        val fields = detailFields.getValue(entry)
        fields.any { phrase in it } || terms.all { term -> fields.any { term in it } }
    }
}

// A self-contained field phrase or whole keywords ("Host key fingerprint")
// can be a general search even with a saved host named after one of its words.
private fun String.standaloneDetail(host: String): Boolean {
    val phrase = compact()
    if (details.any { it.namesDestination(phrase) }) return true
    if (detailFields.values.any { fields -> fields.any { phrase in it } }) return true
    val terms = lowercase().split(' ').filter { it.isNotEmpty() }
    if (detailKeywords.any { it.containsAll(terms) }) return true

    // "SSH Jump hosts" already describes Jump hosts. A label "Hosts"
    // cannot take the last word of that title away from the general search.
    val name = host.compact()
    return detailTitles.any { (title, row) ->
        title.length > name.length &&
            (title.startsWith(name) && phrase.startsWith(title) || title.endsWith(name) && phrase.endsWith(title)) &&
            row in detailRows()
    }
}

private val remoteCategories = RemotesWords.split(", ") + Remotes.title
private val compactCategories = remoteCategories.map { it.compact() }
private val categoryPattern = remoteCategories.joinToString("|") { it.split(' ').joinToString(" *", transform = Regex::escape) }
private val categoryStart = Regex("^(?:$categoryPattern)(?: *› *| +)", RegexOption.IGNORE_CASE)
private val categoryEnd = Regex("(?: *› *| +)(?:$categoryPattern)$", RegexOption.IGNORE_CASE)
private val detailBoundary = Regex(" *› *| +")
// A heading can also stand alone ("Saved › Proxy") or follow the category.
private val remoteHeadings = SettingsCatalog.filter { it.category == Remotes }
    .flatMap { it.place.compact().split('›').drop(1) }.toSet()

private fun String.afterCategory() = categoryStart.find(this)?.let { substring(it.range.last + 1) }
private fun String.beforeCategory() = categoryEnd.find(this)?.let { substring(0, it.range.first) }

private fun String.continuesWord(typed: String): Boolean {
    val label = replace(detailBoundary, " ")
    return label.startsWith(typed, ignoreCase = true) && label.getOrNull(typed.length)?.isLetterOrDigit() == true
}

private class HostMatch(
    val name: String, val hosts: List<Remote>, val wholeName: Boolean, location: String, term: String,
    val arrow: Boolean, val reversed: Boolean,
) {
    val wholeToken = '›' in name && name in location.split(' ')
    val phrase = term.compact()
    val title = detailTitles[phrase]
    // A field can fix a whole host's boundary. Leave compact-only aliases
    // to the usual longest-name and keyword ranking.
    val exact = title ?: if (wholeName) compactControls[phrase] else null
    val rows = term.detailRows().ifEmpty { setOfNotNull(exact) }
    val startsWithTitle = detailTitles.keys.any(phrase::startsWith)
}

/**
 * Resolve a host independently of protocol.
 *
 * 1. Browse a complete name or category › name without splitting it, even
 *    when it contains a chevron or ends in a setting title. A category plus
 *    a field alone stays a general search, with matching hosts still visible.
 * 2. Keep an unbroken host token ("Remote›Lab") intact. Otherwise a
 *    chevron separates whole segments before any split on spaces. Never
 *    use another host for a missing or unsupported detail.
 * 3. Preserve name prefixes while typing. Without chevrons, keep every
 *    whole name + complete title or control before trying a longer name with
 *    a partial field. Only then resolve fuzzy matches at each end.
 */
private fun remoteQuery(text: String, saved: List<Remote>): RemoteQuery? {
    val plain = '›' !in text
    if (saved.isEmpty() || (' ' !in text && plain)) return null
    // "Proxy port" searches all eligible hosts even if one is named "port".
    // Keep word boundaries here: "Hostkey Forget" can name the host "Forget".
    if (plain && text.lowercase().replace(detailBoundary, " ") in detailControls) return null
    val labels = saved.groupBy(::remoteName)
    val folded = saved.groupBy { remoteName(it).lowercase() }
    val joined = saved.groupBy { remoteName(it).compact() }
    fun lookup(name: String) = labels[name] ?: folded[name.lowercase()] ?: joined[name.compact()]

    if (text.lowercase() in folded) return null
    val start = categoryStart.find(text)?.range
    val end = categoryEnd.find(text)?.range
    val locations = listOfNotNull(start?.let { text.substring(it.last + 1) }, end?.let { text.substring(0, it.first) })
    val searches = listOf(text) + locations
    if (searches.any { it.compact() in detailTitles || it.compact() in compactCategories }) return null
    for (location in locations) lookup(location)?.let { return RemoteQuery(it) }

    // "Lab Prox" can still be "Lab Proxy East".
    val prefixes = searches.filter { q ->
        val prefix = q.compact()
        joined.keys.any { it.startsWith(prefix) }
    }
    if (plain && prefixes.isNotEmpty()) return null

    val matches = mutableListOf<HostMatch>()
    var explicit = false
    fun consider(location: String, term: String, arrow: Boolean, reversed: Boolean) {
        if ('›' in term || term.isEmpty() || term.compact() in compactCategories) return
        if (location.compact() in compactCategories) return
        if (arrow && location.compact().substringAfterLast('›') !in remoteHeadings && term.compact() !in remoteHeadings) {
            explicit = true
        }
        val names = listOfNotNull(location, location.afterCategory(), if (reversed) location.beforeCategory() else null)
        for (name in names) {
            val hosts = lookup(name) ?: continue
            if (arrow) explicit = true
            val match = HostMatch(name, hosts, name.lowercase() in folded, location, term, arrow, reversed)
            if (match.rows.isNotEmpty()) matches += match
            // A category can be part of the name ("원격 개발"). Stripping
            // it at this same boundary doesn't identify a second host.
            if (plain && name == location && match.wholeName) break
        }
    }
    for (gap in detailBoundary.findAll(text)) {
        // Neither "Remote" nor "Hosts" can consume half of the category.
        if (start != null && gap.range.last < start.last || end != null && gap.range.first > end.first) continue
        val left = text.substring(0, gap.range.first)
        val right = text.substring(gap.range.last + 1)
        val arrow = '›' in gap.value
        consider(left, right, arrow, false)
        consider(right, left, arrow, true)
    }

    // "lab host key" names Lab's Host key even with a host called Lab Host.
    // lookup prefers exact spelling. Exclude aliases that only match without spaces.
    // Two complete readings can name different rows on different hosts.
    if (plain) {
        val complete = matches.filter { it.exact != null && it.wholeName }
        if (complete.isNotEmpty()) return RemoteQuery(scopes = buildMap {
            for (match in complete) {
                // "Lab Add jump host" still names Lab's entire Add jump host
                // row. A field inside that title cannot move "Add" to the host.
                if (match.title == null && complete.any {
                    it.title != null && it.reversed == match.reversed && match.phrase in it.phrase
                }) continue
                for (host in match.hosts) put(host, match)
            }
        })
    }

    // Resolve each end independently. Keep the longest matching name
    // before comparing field phrases and aliases across directions.
    val boundary = compareBy<HostMatch> { !it.wholeName }
        .thenByDescending { it.wholeToken }.thenByDescending { it.arrow }
    val candidates = matches.groupBy { it.reversed }.values.map { direction ->
        direction.minWith(boundary.thenByDescending { it.name.length })
    }
    val best = candidates.minWithOrNull(boundary.thenBy { it.name !in labels }
        .thenBy { it.exact == null }.thenByDescending { it.startsWithTitle }.thenBy { it.reversed })

    // After an explicit separator keep an unfinished word in "Lab › Nor…".
    for (q in prefixes) {
        val prefix = q.compact()
        if (best?.arrow != true) return null
        val typed = q.replace(detailBoundary, " ")
        if (best.exact == null && labels.keys.any { it.compact().startsWith(prefix) && it.continuesWord(typed) }) return null
    }
    if (best == null) return if (explicit) RemoteQuery(scopes = emptyMap()) else null
    if (!best.arrow && best.exact == null && searches.any { it.standaloneDetail(best.name) }) return null
    return RemoteQuery(scopes = best.hosts.associateWith { best })
}

/** The setting whose row is [tag] (the page's own, not a saved remote's); null for a tag no setting has. */
internal fun catalogEntry(tag: String): SettingEntry? = SettingsCatalog.firstOrNull { it.tag == tag && it.perRemote == null }

internal fun isSettingOnPage(tag: String, category: SettingsCategory?, level: SettingsLevel?): Boolean =
    SettingsCatalog.any { it.tag == tag && it.category == category && it.level == level }

/** The page and row of the setting [tag], as the catalog places it. */
internal fun settingRoute(tag: String): SettingsRoute {
    val entry = requireNotNull(catalogEntry(tag)) { "No setting has the tag $tag" }
    return SettingsRoute(entry.category, entry.level, setting = tag)
}

/** A setting the search found: its [title], where it is ([place]), what it waits for ([hint]), and where picking it goes. */
internal data class SettingsHit(val key: String, val title: String, val place: String, val hint: String?, val route: SettingsRoute)

/** Titles that appear on more than one page, so their search rows need a page in the key. */
private val repeatedSettingTitles: Set<String> = SettingsCatalog
    .filter { it.perRemote == null }
    .groupBy { it.title }
    .filterValues { it.size > 1 }
    .keys

private fun SettingEntry.hit(settings: Settings, tailnet: TailnetState): SettingsHit {
    val waits = needs(settings, tailnet)
    val key = keyOf(title).let { base ->
        if (title in repeatedSettingTitles) "$base-${keyOf(category.title)}" else base
    }
    return SettingsHit(key, title, place, waits?.hint,
        waits?.route ?: SettingsRoute(category, level, setting = tag))
}

/**
 * The settings [query] finds, the best first: an exact English or Korean name, a name qualified by its location,
 * a prefix, then a substring, then other words, the lines written about it and the place. Every word of the
 * query must be found. A row hidden behind another setting, with these [settings] and the node in [tailnet]
 * ([SettingEntry.needs]), is found with that setting's hint, and goes to it. A saved remote's own settings are listed
 * for each remote in [saved], and none is chosen for the person when there is none.
 */
internal fun searchSettings(query: String, settings: Settings, saved: List<Remote>, tailnet: TailnetState): List<SettingsHit> {
    val text = query.trim()
    val words = text.lowercase()
    if (words.isEmpty()) return emptyList()
    val path = '›' in words
    val compact = if (path) words.replace(" ", "") else null
    val page = compact?.let(oldPagePaths::get)
    // A joined word can straddle the spaces in the former page title ("Terminalfon").
    // Only add missing hits while typing. Keep ordinary keyword matches and their scores.
    val partial = if (compact != null && page == null)
        oldPagePaths.filterKeys { it.startsWith(compact) }.values.flatten().toSet() else emptySet()
    // While typing an old breadcrumb keep its original page and child order.
    val destination = if (partial.isEmpty()) compact ?: words.compact() else null
    // Keep the separator as a required token even in a partial path.
    val tokens = (if (path) words.replace("›", " › ") else words).split(' ').filter { it.isNotEmpty() }
    // For old breadcrumbs, a saved name must supply the separator itself. Preserve
    // the original word boundaries too: "Remotes›SSH" was a single search term.
    val oldPath = compact?.substringBefore('›') in oldCategories
    val remoteTokens = if (oldPath) words.split(' ').filter { it.isNotEmpty() } else tokens
    // A second chevron can separate a host from a detail even under "원격".
    val named = if (oldPath && words.count { it == '›' } == 1) null else remoteQuery(text, saved)
    val scoped = named?.scopes
    val hosts = when {
        named == null -> saved
        // An unsupported exact title rules out that host, including its
        // incidental keyword hits. It never reopens the search on a sibling.
        scoped != null -> scoped.keys.filter {
            scoped.getValue(it).exact?.perRemote != PerRemote.Ssh || isSshLocator(it.url)
        }
        else -> {
            // Keep longer matching locations while browsing. A shorter name
            // cannot supply half the caption and a detail the other half.
            val caption = remoteName(named.location.first()).compact()
            saved.filter {
                val name = remoteName(it).compact()
                it in named.location || name != caption && caption in name
            }
        }
    }
    val ssh = hosts.filter { isSshLocator(it.url) }
    val found = mutableListOf<Pair<Int, SettingsHit>>()
    fun offerRemote(
        title: String, ko: String, others: List<String>, joined: String, exact: Boolean = false,
        scopedRank: Int? = null, hit: () -> SettingsHit,
    ) {
        val rank = scopedRank ?: score(words, remoteTokens, title, ko, others, joined, exact, joinKorean = !oldPath)
        if (rank != null) found += rank to hit()
    }
    for (entry in searchable) {
        // A complete path fixes the catalog results, but can also be a saved remote's name.
        if (page != null && entry.perRemote == null) {
            if (entry in page) found += PathScore to entry.hit(settings, tailnet)
            continue
        }
        // The unchanged categories have no former name supplying their Korean path prefix.
        val category = if (path) when (entry.category) {
            Keyboard -> "키보드"
            Notifications -> "알림"
            else -> entry.formerCategory
        } else entry.formerCategory
        val joined = compactCatalog[entry].orEmpty()
        val exact = destination != null && !(oldPath && entry.perRemote != null) && entry.namesDestination(destination)
        val others = if (oldPath && entry.perRemote != null)
            listOfNotNull(entry.words, entry.subtitle, RemotesWords.substringBefore(',')) + entry.notes
        else listOfNotNull(entry.words, entry.sectionWords, entry.subtitle, if (path) entry.path else entry.place, category) + entry.notes
        val remotes = when (entry.perRemote) {
            null -> null
            PerRemote.Any -> hosts
            PerRemote.Ssh -> ssh
        }
        when {
            remotes == null -> {
                val rank = score(words, tokens, entry.title, entry.ko, others, joined, exact)
                if (rank != null || entry in partial) found += (rank ?: PathScore) to entry.hit(settings, tailnet)
            }
            remotes.isEmpty() && named != null -> continue
            remotes.isEmpty() -> offerRemote(entry.title, entry.ko, others, joined, exact) {
                val hint = if (entry.perRemote == PerRemote.Ssh) "In an SSH remote's details" else "In a saved remote's details"
                SettingsHit(keyOf(entry.title), entry.title, Remotes.title, hint, settingRoute("remotes-add-remote-row"))
            }
            else -> for (remote in remotes) {
                val scope = scoped?.get(remote)
                if (scope != null && entry !in scope.rows) continue
                val name = remoteName(remote)
                val rank = when {
                    named == null -> null
                    scope != null && (scope.exact == null || scope.exact == entry) -> DestinationScore
                    scoped == null && remote in named.location && entry == details.first() -> DestinationScore
                    else -> null
                }
                offerRemote(entry.title, entry.ko, others + name, joined + name.compact(), exact, rank) {
                    SettingsHit(keyOf(entry.title) + "@" + remote.id, entry.title, "${Remotes.title} › $name", null,
                        SettingsRoute(Remotes, SettingsLevel.RemoteDetails, remoteId = remote.id, setting = entry.tag))
                }
            }
        }
    }
    // A bare name keeps its page. Break case-insensitive ties by spelling.
    val pages = if (scoped != null) emptyList() else saved.sortedBy { remoteName(it) != text }
    for (remote in pages) {
        val name = remoteName(remote)
        val others = listOf(remote.url, "remote, host, server, 원격, 서버")
        offerRemote(name, "", others, name.compact() + others.joinToString("") { it.compact() }) {
            SettingsHit("remote@" + remote.id, name, Remotes.title, null, SettingsRoute(Remotes, SettingsLevel.RemoteDetails, remoteId = remote.id))
        }
    }
    return found.sortedBy { it.first }.map { it.second }
}

/** How a saved remote is named: its label, else its address. */
internal fun remoteName(remote: Remote): String = remote.label.ifBlank { remote.url }

private fun keyOf(title: String) = title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

/**
 * How well [words] name a setting called [title] and, in Korean, [ko], whose [others] are its other words; null when
 * they do not. A literal name (including a saved host) beats a qualified title, then a prefix, then a substring.
 */
private fun score(
    words: String, tokens: List<String>, title: String, ko: String, others: List<String>, joined: String, exact: Boolean, joinKorean: Boolean = true,
): Int? {
    val names = listOf(title.lowercase(), ko.lowercase()).filter { it.isNotEmpty() }
    if (words in names) return 0
    // A compact path may join words within each segment. Plain searches
    // still have to match the original fields before their rank changes.
    if (exact && '›' in words) return DestinationScore
    val fields = names + others.map { it.lowercase() }
    val all = fields.joinToString(" ")
    val compact = words.replace(" ", "")
    if (!tokens.all { it in all } && compact !in joined && fields.none { compact in it.replace(" ", "") }) {
        if (!joinKorean) return null
        // Korean names can include English words (SSH 키). A joined token must still
        // come from one field. Rank the original names and words below.
        for (token in tokens) {
            if (token in all) continue
            if (token.none { it in '가'..'힣' } || !token.all { it in '가'..'힣' || it in 'a'..'z' }) return null
            if (fields.none { token in it.replace(" ", "") }) return null
        }
    }
    return when {
        exact -> DestinationScore
        names.any { it.startsWith(words) } -> 2
        names.any { name -> tokens.all { it in name } } -> 3
        else -> PathScore
    }
}

/** The settings' search field, over the categories: its words are the [session]'s, so folding the screen keeps them. */
@Composable
internal fun SettingsSearchField(session: SettingsSession, modifier: Modifier = Modifier) {
    SearchField(session.query, { session.query = it }, modifier.testTag("settings-search"), placeholder = "Search settings", compactHint = "Search",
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
    val shape = rounded(VeloTheme.radii.small)
    Column(modifier.testTag("settings-search-results"), verticalArrangement = Arrangement.spacedBy(space.s4)) {
        if (hits.isEmpty()) Text("No settings match", Modifier.fillMaxWidth().testTag("settings-search-empty")
            .padding(horizontal = space.s12, vertical = space.s8).semantics { liveRegion = LiveRegionMode.Polite },
            style = type.caption, color = c.secondary)
        for (hit in hits) key(hit.key) {
            Column(
                Modifier.testTag("settings-search-hit-${hit.key}").fillMaxWidth().heightIn(min = VeloTheme.sizes.row.coerceAtLeast(MinTouch))
                    .clip(shape).choiceFocus(shape).clickable(role = Role.Button) { onPick(hit) }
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
