package io.github.yhzion.velo.ui

import androidx.compose.runtime.saveable.SaverScope
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.Remote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the settings' search finds and where each find goes (#918). */
class SettingsSearchTest {
    private val settings = Settings(FakePrefs())
    private val ssh = Remote("r1", "Lab", "ssh://me@lab.example")
    private val ssh2 = Remote("r2", "", "ssh://me@build.example")
    private val web = Remote("r3", "Home", "https://home.example")

    private fun first(query: String, saved: List<Remote> = emptyList(), tailnet: TailnetState = TailnetState.Off) =
        searchSettings(query, settings, saved, tailnet).first()
    private fun find(query: String, saved: List<Remote>) = searchSettings(query, settings, saved, TailnetState.Off)

    @Test fun eachOfTheWordsPeopleLookForFindsItsSettingFirstAndItsPage() {
        assertEquals(SettingsRoute(SettingsCategory.Workspace, setting = "workspace-undo-close"), first("undo").route)
        assertEquals("Undo Close lasts", first("undo").title)
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar, setting = "keyboard-joystick-delay"), first("joystick").route)
        assertEquals(SettingsRoute(SettingsCategory.Remotes, setting = "remotes-program-copy"), first("clipboard").route)
        assertEquals("Cursor", first("cursor").title)
        assertEquals(SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Cursor, setting = "appearance-cursor-style"), first("cursor").route)
        assertEquals(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, setting = "remote-details-advanced", remoteId = "r1"),
            first("proxy", listOf(ssh)).route)
        assertEquals("Line height", first("line height").title)
        assertEquals(BOLD_BRIGHT, first("bold").title)
    }

    @Test fun edgeFindsOnlyTheChannelAndTapKeepsItsOriginalResults() {
        for (saved in listOf(emptyList(), listOf(ssh, web))) {
            for (query in listOf("edg", "Edge", "Edge updates")) {
                assertEquals(query, listOf(settingRoute("updates-channel")), find(query, saved).map { it.route })
            }
            assertEquals(listOf("Tap gestures", "Double tap", "Triple tap", "Switch action",
                "Open keyboard from its button only"), find("tap", saved).map { it.title })
        }
    }

    @Test fun compactSearchCanCrossOriginalFieldsButNotNewHeadingsAndAliases() {
        // Take both sides of a boundary as typed, including partial words.
        fun touching(left: String, right: String, title: String, expected: Boolean) {
            for (end in 1..left.length) for (start in 1..right.length) {
                val query = left.takeLast(end) + right.take(start)
                if (query.length < 4) continue
                assertEquals("$title for $query", expected, find(query, emptyList()).any { it.title == title })
            }
        }
        touching("closed", "General", "Notify me about updates", false)
        touching("font", "Appearance", "Font", false)
        touching("크기", "display", "Size", false)
        touching("closed", "About", "Notify me about updates", true)
        touching("크기", "interface", "Size", true)
        touching("bar", "Long", "Key bar", true)
        touching("Tailscale", "For", "Control server", true)
        assertEquals(listOf("Key bar"), find("Keyboard›KeybarLong-press", emptyList()).map { it.title })
    }

    @Test fun colorSchemeAndItsChoicesFindTheInterfaceRowInBothLanguages() {
        val route = SettingsRoute(SettingsCategory.Workspace, setting = "appearance-color-scheme")
        for (query in listOf("Color scheme", "Interface › Appearance › Color scheme", "Appearance Color scheme",
            "색상 모드", "색상모드", "외관 색상 모드", "인터페이스 색상모드", "앱 색상", "Auto", "Light", "Dark", "light mode", "dark mode", "system default",
            "자동", "라이트", "다크", "밝은 모드", "어두운 모드", "시스템 설정", "인터페이스 › 외관 › 색상 모드")) {
            val hit = first(query)
            assertEquals(query, route, hit.route)
            assertEquals("Color scheme", hit.title)
            assertEquals("Interface › Appearance", hit.place)
        }
        assertEquals(settingRoute("appearance-size"), first("Interface › Appearance › Size").route)
        assertEquals("Light", first("Light", listOf(ssh.copy(label = "Light"))).title)
    }

    @Test fun aPendingColorSchemeJumpRestoresOnInterfaceWithTheOriginalSearch() {
        val session = SettingsSession(SettingsRoute(), 7).apply {
            query = "색상 모드"
            go(first(query).route)
        }
        val saved = with(SettingsSession.Saver) { SaverScope { true }.save(session) }!!
        val restored = SettingsSession.Saver.restore(saved)!!
        assertEquals(SettingsCategory.Workspace, restored.category)
        assertNull(restored.level)
        assertEquals("색상 모드", restored.query)
        assertEquals("appearance-color-scheme", restored.shown.pendingTag)
    }

    @Test fun programIconOptionsHaveSearchableEnglishAndKoreanTitles() {
        for (query in listOf("Show colored icons", "컬러 아이콘 표시", "monochrome", "흑백")) {
            assertEquals(SettingsRoute(SettingsCategory.Workspace, SettingsLevel.CustomizeTabs, setting = "appearance-icon-color"), first(query).route)
        }
        for (query in listOf("Shell icon color", "셸 아이콘 색상", "Shell icon theme", "셸 아이콘 테마", "default artwork", "테마 색상")) {
            assertEquals(SettingsRoute(SettingsCategory.Workspace, SettingsLevel.CustomizeTabs, setting = "appearance-shell-theme"), first(query).route)
        }
    }

    @Test fun manualPaneColorsHaveNoSearchDestinationAndShellIconColorIsStillAvailable() {
        for (query in listOf("Highlight color", "Custom color", "강조색", "사용자 지정 색", "Appearance › Highlightcolor", "Hue")) {
            assertTrue(query, find(query, emptyList()).none {
                it.title == "Highlight color" || it.title == "Custom color" || it.route.setting?.startsWith("appearance-highlight") == true
            })
        }
        assertEquals("appearance-shell-theme", first("강조색").route.setting)
        // Tint with theme is found too: its Server-colors note names the colors it does not take (#1115).
        assertEquals(listOf("Color scheme", "Tint with theme", "Show colored icons", "Shell icon color"),
            find("Appearance color", emptyList()).take(4).map { it.title })
    }

    @Test fun theFormerAppearanceCategoryCanFollowTheTitleAndSpacesCanRepeat() {
        for (category in listOf("Appearance", "외관")) {
            for ((name, title) in listOf("Pane style" to "Pane style", "패널 스타일" to "Pane style", "Shell icon color" to "Shell icon color")) {
                val expected = find("$category $name", emptyList())
                val spaced = name.replace(" ", "  ")
                for (query in listOf("$name $category", "$category $spaced", "$category  $spaced", "  $spaced  $category  ")) {
                    val hits = find(query, emptyList())
                    assertEquals(query, title, hits.first().title)
                    assertEquals(query, expected.map { it.key }.sorted(), hits.map { it.key }.sorted())
                }
            }
        }
        assertEquals("Color scheme", first("color  Appearance").title)
        assertEquals("Shell icon color", first("강조  외관").title)
    }

    private fun assertDestination(query: String, title: String, route: SettingsRoute, saved: List<Remote>) {
        val hit = requireNotNull(find(query, saved).firstOrNull()) { query }
        val session = SettingsSession(SettingsRoute(), 0).apply { go(hit.route) }
        assertEquals(query, route.category, session.category)
        assertEquals(query, route.level, session.level)
        assertEquals(query, route.remoteId, session.remoteId)
        assertEquals(query, route.setting, session.shown.tag)
        assertEquals(query, route.setting == null, session.top != null)
        assertEquals(query, title, hit.title)
        assertEquals(query, route, hit.route)
    }

    @Test fun thePanesHeadingAndPaneStyleLeadToTheInterfaceRow() {
        val route = settingRoute("appearance-pane-style")
        for (saved in listOf(emptyList(), listOf(ssh, web))) {
            for (query in listOf("Panes Pane style", "Pane  style  Panes", "Panes › Pane style",
                "Interface › Panes › Pane style", "Interface›Panes›Panestyle")) {
                assertDestination(query, "Pane style", route, saved)
            }
        }
        assertEquals(listOf("Show colored icons", "Shell icon color"), find("Appearance Custom", emptyList()).map { it.title })
        assertEquals("Show colored icons", first("Panes color").title)
    }

    @Test fun exactNavigationPathsOpenThePageTopAndKeepEquallyNamedHostsFirst() {
        for (page in SettingsNavigationEntries) for (name in listOf(page.title, page.ko)) {
            val path = "${page.place} › $name"
            for (query in setOf(path, path.replace(" ", ""), "$name ${page.category.title}")) {
                val route = SettingsRoute(page.category, page.level)
                assertDestination(query, page.title, route, listOf(ssh, web))
                val hosts = listOf(ssh.copy(label = query), web.copy(label = query))
                val hits = find(query, hosts)
                assertEquals(query, hosts.map { it.id }, hits.take(2).map { it.route.remoteId })
                assertEquals(query, route, hits[2].route)
            }
        }
    }

    @Test fun aRemoteDetailCanBeQualifiedByTheSavedHeadingOrTheActualHost() {
        val route = SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails,
            setting = "remote-details-host-key", remoteId = ssh.id)
        for (query in listOf("Remote Hosts Host key", "Saved Host key", "호스트키 원격", "Lab Host key",
            "Host key Lab", "RemoteHosts›Lab›Hostkey", "Remote Hosts › Lab › 호스트 키")) {
            assertDestination(query, "Host key", route, listOf(web, ssh, ssh2))
        }
        assertDestination("Remote Hosts › Saved › Host key", "Host key", settingRoute("remotes-add-remote-row"), listOf(web))
    }

    private fun inBothOrders(vararg hosts: Remote, check: (List<Remote>) -> Unit) {
        for (order in listOf(hosts.toList(), hosts.reversed())) {
            val store = HostStore(FakePrefs())
            for (host in order) requireNotNull(store.saveRemote(host.label, host.url))
            check(store.remotes())
        }
    }

    private fun assertDetail(saved: List<Remote>, label: String, query: String, title: String, tag: String) {
        val id = saved.single { it.label == label }.id
        assertDestination(query, title, SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails,
            remoteId = id, setting = tag), saved)
    }

    @Test fun aSavedNameKeepsItsInternalSpacesInEitherDirection() {
        for ((a, b) in listOf("Build 1" to "Build1", "Build 1" to "Build  1", "서울 서버" to "서울서버")) {
            inBothOrders(ssh.copy(label = a), ssh2.copy(label = b)) { saved ->
                for (name in listOf(b, a)) {
                    val typed = name.uppercase()
                    for (query in listOf("Remote Hosts › $typed › Proxy", "$typed 프록시", "Proxy $typed",
                        "프록시›RemoteHosts›$typed", "$typed › Proxy", "프록시 › $typed")) {
                        assertDetail(saved, name, query, "Proxy", "remote-details-advanced")
                    }
                }
            }
        }
        inBothOrders(web.copy(label = "Build 1"), web.copy(label = "Build1", url = "https://other.example")) { saved ->
            assertDetail(saved, "Build1", "Remote Hosts › Build1 › 새 탭 시작 명령", "New Tab with", "remote-details-tab-starts")
            assertDetail(saved, "Build 1", "New Tab with Build 1", "New Tab with", "remote-details-tab-starts")
        }
    }

    @Test fun aNamedWebHostCannotBorrowAnSshSettingFromAnotherSpelling() {
        for ((a, b) in listOf("Build 1" to "Build1", "Build1" to "Build 1", "서울 서버" to "서울서버")) {
            inBothOrders(ssh.copy(label = a), web.copy(label = b)) { saved ->
                for (query in listOf("Remote Hosts › $b › Proxy", "$b 프록시", "Proxy $b", "Host key $b Remote Hosts",
                    "호스트키 › Remote Hosts › $b", "$b socks", "지문 $b", "$b Prox", "Remote Hosts $b Prox",
                    "Remote Hosts › $b › fingerprint", "Prox › $b › Remote Hosts", "지문 › Remote Hosts › $b")) {
                    val hits = find(query, saved)
                    assertTrue("$query: $hits", hits.none { it.route.remoteId != null || it.route.setting == "remotes-add-remote-row" })
                }
                assertDetail(saved, a, "$a Proxy", "Proxy", "remote-details-advanced")
                assertDetail(saved, a, "Remote Hosts › $a › 지문", "Host key", "remote-details-host-key")
            }
        }
    }

    @Test fun aCompleteRemoteLocationAndTitleBeatWordsInOtherRows() {
        inBothOrders(web, ssh) { saved ->
            for (query in listOf("Remote Hosts Lab Host key", "Host key Lab Remote Hosts", "Host key Remote Hosts Lab",
                "Remote  Hosts  Lab  호스트키", "원격 Lab 호스트 키", "호스트 키 Lab 원격",
                "Host key › Lab › Remote Hosts", "Host key › Remote Hosts › Lab")) {
                assertDetail(saved, "Lab", query, "Host key", "remote-details-host-key")
            }
            for (query in listOf("RemoteHostsLabHostkey", "Remote HostsLab Host key", "Remote Hosts LabHost key",
                "Remote Hosts Lab Host key zebra", "Remote Hosts › Lab › Host key › Proxy")) {
                assertTrue(query, find(query, saved).isEmpty())
            }
            assertEquals(REMOTE_OPEN_LINKS, first("Remote Hosts Lab Host ke", saved).title)
        }
    }

    @Test fun onlyTheWholeHostAtTheRequestedPositionCanDisplaceAnAlias() {
        for ((short, long) in listOf("Build" to "Build 1", "1" to "Build 1", "서울" to "서울 서버", "서버" to "서울 서버")) {
            val joined = long.replace(" ", "")
            inBothOrders(web.copy(label = short), ssh.copy(label = long)) { saved ->
                for (query in listOf("$long Host key", "Host key $long", "Remote Hosts $long Host key",
                    "Host key $long Remote Hosts", "RemoteHosts›$joined›Hostkey", "호스트 키 › $joined", "$joined Host key")) {
                    assertDetail(saved, long, query, "Host key", "remote-details-host-key")
                }
                for (query in listOf("$short Proxy", "Proxy $short", "Remote Hosts › $short › Host key", "$short socks")) {
                    assertTrue(query, find(query, saved).none { it.route.remoteId != null })
                }
            }
        }
    }

    @Test fun completingTheTitleKeepsTheWholeHostEvenWhenItStartsWithACategory() {
        for (name in listOf("원격 개발", "Remotes 개발", "Remote  Hosts 개발", "Remote Hosts › 개발")) {
            inBothOrders(ssh.copy(label = name), ssh2.copy(label = "개발")) { saved ->
                val other = saved.single { it.label == "개발" }.id
                for (query in listOf("$name › Prox", "$name › Proxy", "프록시›$name", "${name.uppercase()} Proxy",
                    "Remote Hosts › $name › Proxy", "Proxy $name Remote Hosts", "Remote Hosts › $name Proxy")) {
                    assertDetail(saved, name, query, "Proxy", "remote-details-advanced")
                    assertTrue(query, find(query, saved).none { it.route.remoteId == other })
                }
            }
        }
    }

    @Test fun aCategoryInAWebHostsNameCannotRedirectAnEditOrAnSshAction() {
        inBothOrders(web.copy(label = "원격 개발"), ssh.copy(label = "개발")) { saved ->
            for (query in listOf("원격 개발 › 새 탭 시작 명령", "New Tab with › 원격 개발", "원격 개발 New Tab with")) {
                assertDetail(saved, "원격 개발", query, "New Tab with", "remote-details-tab-starts")
            }
            for (query in listOf("원격 개발 › Proxy", "프록시 › 원격 개발", "원격 개발 socks",
                "Remote Hosts › 원격 개발 Proxy", "Proxy 원격 개발 › Remote Hosts", "원격 개발 proxy socks")) {
                assertTrue(query, find(query, saved).isEmpty())
            }
        }
    }

    @Test fun typingAnotherWordOfAHostKeepsItsPageAndItsCategoryResults() {
        for ((short, name) in listOf("Lab" to "Lab North", "Build" to "Build 12", "개발" to "개발 장비")) {
            inBothOrders(web.copy(label = short), ssh.copy(label = name)) { saved ->
                val id = saved.single { it.label == name }.id
                for (end in short.length + 2..name.length) {
                    val prefix = name.take(end)
                    assertDestination(prefix, name, SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails,
                        remoteId = id), saved)
                    for (query in listOf("Remote Hosts $prefix", "$prefix 원격", "Remote Hosts › $prefix",
                        prefix.replace(" ", "  "), "Remote Hosts " + prefix.replace(" ", "  "))) {
                        assertTrue(query, find(query, saved).any { it.route.remoteId == id })
                    }
                }
                assertDetail(saved, name, "Remote Hosts $name", REMOTE_OPEN_LINKS, "remote-details-open-links")
            }
        }
    }

    @Test fun aCategoryAndFieldStaySearchableDespiteHostsNamedAfterTheirWords() {
        for (name in listOf("Remote", "Hosts", "Remote Hosts", "Remotes", "원격", "Host", "key", "Proxy")) {
            inBothOrders(web.copy(label = name), ssh) { saved ->
                val lab = saved.single { it.label == "Lab" }.id
                for (query in listOf("Remote Hosts Proxy", "Proxy REMOTE   HOSTS", "Remote Hosts › Proxy",
                    "Remotes 프록시", "원격 Proxy", "Proxy 원격")) {
                    assertDetail(saved, "Lab", query, "Proxy", "remote-details-advanced")
                }
                for (query in listOf("Remote Hosts Host key", "호스트키 Remote Hosts", "Host key 원격")) {
                    assertDetail(saved, "Lab", query, "Host key", "remote-details-host-key")
                }
                for (query in listOf("Remote Hosts Prox", "지문 원격", "Remote Hosts socks", "Host ke Remote Hosts")) {
                    assertTrue(query, find(query, saved).any { it.route.remoteId == lab })
                }
                assertTrue(find("Remote Hosts proxy socks", saved).any { it.route.remoteId == lab })
            }
        }
    }

    @Test fun aRepeatedCategoryOrAnExplicitTitleCanIdentifyAnOtherwiseAmbiguousHost() {
        inBothOrders(web.copy(label = "Remote Hosts"), ssh) { saved ->
            assertDetail(saved, "Lab", "Remote Hosts Proxy", "Proxy", "remote-details-advanced")
            assertTrue(find("Remote Hosts › Remote Hosts › Proxy", saved).isEmpty())
        }
        inBothOrders(ssh.copy(label = "Proxy"), ssh2.copy(label = "Host key")) { saved ->
            assertDetail(saved, "Proxy", "Proxy › Host key", "Host key", "remote-details-host-key")
            assertDetail(saved, "Host key", "Host key › Proxy", "Proxy", "remote-details-advanced")
        }
        for (name in listOf("Hosts", "Proxy")) {
            inBothOrders(web.copy(label = name), ssh.copy(label = "$name East")) { saved ->
                val sibling = saved.single { it.label != name }.id
                for (query in listOf("Remote Hosts $name Prox", "Prox $name Remote Hosts", "$name › Proxy")) {
                    assertTrue(query, find(query, saved).none { it.route.remoteId == sibling })
                }
            }
        }
    }

    @Test fun aLocationAloneStillListsOtherMatchingHosts() {
        inBothOrders(ssh, ssh2.copy(label = "Lab › SSH")) { saved ->
            val ids = find("Remote Hosts › Lab", saved).filter { it.title == "Proxy" }.map { it.route.remoteId }
            assertEquals(saved.map { it.id }, ids)
            assertDetail(saved, "Lab", "Remote Hosts › Lab › Proxy", "Proxy", "remote-details-advanced")
            assertDetail(saved, "Lab › SSH", "Remote Hosts › Lab › SSH › Proxy", "Proxy", "remote-details-advanced")
        }
    }

    @Test fun wordsFromDifferentDetailFieldsKeepTheNamedEditorEvenAfterReordering() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val sibling = requireNotNull(store.saveRemote("Lab North", ssh.url))
        val target = requireNotNull(store.saveRemote("Lab", web.url))
        for (move in listOf(false, true)) {
            if (move) store.moveRemote(target.id, sibling.id)
            prefs.flush()
            prefs.crash()
            val saved = HostStore(prefs).remotes()
            assertEquals(if (move) target.id else sibling.id, saved.first().id)
            val place = find("New Tab with", saved).single { it.route.remoteId == target.id }.place
            for ((term, title, tag) in listOf(
                Triple("new tab sh", "New Tab with", "remote-details-tab-starts"),
                Triple("새 탭 startup shell", "New Tab with", "remote-details-tab-starts"),
                Triple("open web links", REMOTE_OPEN_LINKS, "remote-details-open-links"),
                Triple("링크 keyboard 질문 web", REMOTE_OPEN_LINKS, "remote-details-open-links"),
            )) {
                for (q in listOf("$place › $term", "Lab $term", "$term Lab", "$term › $place", "$term Lab 원격")) {
                    assertDetail(saved, "Lab", q, title, tag)
                    assertTrue(q, find(q, saved).none { it.route.remoteId == sibling.id })
                }
            }
        }
    }

    @Test fun everyDetailTextCanContributeTokensToTheSameSearch() {
        val saved = listOf(ssh2.copy(label = "Lab East"), ssh)
        for (entry in SettingsCatalog.filter { it.perRemote != null }) {
            val fields = listOfNotNull(entry.title, entry.ko, entry.words, entry.subtitle, entry.sectionWords) + entry.notes
            for (field in fields) {
                val term = "${entry.ko} $field"
                for (q in listOf("Lab $term", "$term Lab", "Remote Hosts › Lab › $term")) {
                    val hits = find(q, saved)
                    assertTrue(q, hits.any { it.route.remoteId == ssh.id && it.title == entry.title })
                    assertTrue(q, hits.none { it.route.remoteId == ssh2.id })
                }
            }
        }
    }

    @Test fun aDetailCannotBorrowTokensFromAnotherLabelOrEscapeToAnSshSibling() {
        inBothOrders(web.copy(label = "Lab"), ssh.copy(label = "Lab North")) { saved ->
            for (term in listOf("SSH 프록시", "proxy password", "host key finger", "점프 hop SSH", "지문 forget password")) {
                for (q in listOf("Lab $term", "$term Lab", "RemoteHosts›Lab›$term", "$term › Lab › Remote Hosts")) {
                    assertTrue(q, find(q, saved).none { it.route.remoteId != null || it.route.setting == "remotes-add-remote-row" })
                }
            }
            for (q in listOf("Lab › North", "Remote Hosts › Lab › North shell", "North shell › Lab", "Lab › Lab")) {
                assertTrue(q, find(q, saved).none { it.route.remoteId != null })
            }
        }
    }

    @Test fun theDisplayedPlaceKeepsTheWholeHostEvenWhenItsLastWordsNameASetting() {
        for (name in listOf("Prod Proxy", "Prod Host key", "Prod 새 탭 시작 명령", "Prod › Proxy", "Prod›Proxy", "Prod  Proxy")) {
            inBothOrders(web.copy(label = "Prod"), ssh.copy(label = name)) { saved ->
                val target = saved.single { it.label == name }
                val place = find("New Tab with", saved).single { it.route.remoteId == target.id }.place
                assertEquals(place, target.id, first(place, saved).route.remoteId)
                assertEquals(name, target.id, first(name, saved).route.remoteId)
                assertDetail(saved, name, "$place › new tab shell", "New Tab with", "remote-details-tab-starts")
                assertDetail(saved, name, "SSH 프록시 › $place", "Proxy", "remote-details-advanced")
            }
        }
    }

    @Test fun aLiteralPrefixSurvivesACompleteShorterHostAndField() {
        for (name in listOf("Lab Proxy East", "Lab new tab shell 2", "Lab Host key West", "Lab 새 탭 시작 명령 A")) {
            inBothOrders(web.copy(label = "Lab"), ssh.copy(label = name)) { saved ->
                val id = saved.single { it.label == name }.id
                for (end in 5..name.length) {
                    val prefix = name.take(end).trimEnd()
                    for (q in listOf(prefix, "Remote Hosts › $prefix", "Remote Hosts $prefix", "$prefix 원격")) {
                        assertTrue(q, find(q, saved).any { it.route.remoteId == id })
                    }
                }
                assertTrue(find("Remote Hosts › Lab › Proxy", saved).none { it.route.remoteId != null })
            }
        }
    }

    @Test fun literalCaseAndSpacingWinBeforeAliasesAndBeforeCheckingTheProtocol() {
        inBothOrders(ssh.copy(label = "QA"), ssh2.copy(label = "Q A"), web.copy(label = "qa")) { saved ->
            for (q in listOf("qa Proxy", "Remote Hosts › qa › SSH proxy", "proxy password qa")) {
                assertTrue(q, find(q, saved).none { it.route.remoteId != null })
            }
            for (name in listOf("qa", "QA", "Q A")) {
                val id = saved.single { it.label == name }.id
                assertEquals(name, id, first(name, saved).route.remoteId)
                assertEquals(name, id, first("Remote Hosts › $name", saved).route.remoteId)
                assertDetail(saved, name, "$name new tab shell", "New Tab with", "remote-details-tab-starts")
            }
        }
        inBothOrders(web.copy(label = "Build 1"), ssh.copy(label = "Build1 DR")) { saved ->
            assertDetail(saved, "Build 1", "RemoteHosts›BUILD1›open web links", REMOTE_OPEN_LINKS, "remote-details-open-links")
            assertTrue(find("Build1 SSH proxy", saved).none { it.route.remoteId != null })
        }
    }

    @Test fun categoryWordsAndTitleWordsDoNotTakeOverStandaloneQueries() {
        val saved = listOf(ssh, web.copy(label = "Remote"), ssh2.copy(label = "Hosts"))
        for (term in listOf("SSH proxy", "proxy password", "host key fingerprint", "새 탭 shell", "open web links")) {
            for (q in listOf("Remote Hosts $term", "$term Remote Hosts", "Remote Hosts › $term")) {
                assertTrue(q, find(q, saved).any { it.route.remoteId == ssh.id })
            }
        }
        for (name in listOf("Proxy", "Host key", "Remote", "Hosts", "Remote Hosts", "원격", "App")) {
            val hosts = listOf(ssh.copy(label = "$name East"), web.copy(label = name))
            val place = "Remote Hosts › $name"
            assertTrue(place, find(place, hosts).any { it.route.remoteId == web.id })
            assertDetail(hosts, name, "$place › new tab shell", "New Tab with", "remote-details-tab-starts")
            assertTrue(find("$place › proxy password", hosts).none { it.route.remoteId != null })
        }
    }

    @Test fun explicitDetailBoundariesSurviveCompetingNamesAndADeletedHost() {
        val north = ssh2.copy(label = "Lab North")
        val term = "new tab shell"
        val saved = listOf(north, ssh.copy(label = term), web.copy(label = "Lab"),
            Remote("r4", "Lab › $term East", "ssh://me@east.example"),
            Remote("r5", "Lab › new tab", "ssh://me@west.example"),
            Remote("r6", "shell › Lab", "ssh://me@other.example"))
        for (q in listOf("Lab › $term", "$term › Lab", "Remote Hosts › Lab › $term", "$term › Remote Hosts › Lab")) {
            assertDetail(saved, "Lab", q, "New Tab with", "remote-details-tab-starts")
            assertEquals(q, setOf(web.id), find(q, saved).mapNotNull { it.route.remoteId }.toSet())
            assertTrue(q, find(q, listOf(north)).none { it.route.remoteId != null })
        }
    }

    @Test fun anUnbrokenHostTokenKeepsItsOwnChevronInAWordSearch() {
        inBothOrders(web.copy(label = "Remote›Lab"), ssh) { saved ->
            assertDetail(saved, "Remote›Lab", "New Tab with REMOTE›LAB", "New Tab with", "remote-details-tab-starts")
            val other = saved.single { it.label == "Lab" }.id
            assertTrue(find("Host ke REMOTE›LAB Remote Hosts", saved).none { it.route.remoteId == other })
        }
    }

    @Test fun aTrailingHostWinsOverAFieldWordThatAlsoMatchesAnotherName() {
        val saved = listOf(ssh.copy(label = "Proxy"), ssh2.copy(label = "Host key"), web.copy(label = "App"))
        assertDetail(saved, "Host key", "proxy password Host key", "Proxy", "remote-details-advanced")
        assertDetail(saved, "Host key", "Remote Hosts › Host key › host key finger", "Host key", "remote-details-host-key")
        assertTrue(find("Remote Hosts › App › proxy password", saved).none { it.route.remoteId != null })
    }

    @Test fun aHostCannotTakePartOfAWholeTitleOrTurnItsHeadingIntoADescription() {
        for ((name, q) in listOf("Hosts" to "SSH Jump hosts", "Host" to "SSH Add jump host",
            "호스트" to "SSH 점프 호스트", "Proxy" to "Saved Proxy", "프록시" to "프록시 Saved")) {
            val saved = listOf(web.copy(label = name), ssh)
            assertEquals(q, find(q, listOf(ssh)).first().route, first(q, saved).route)
            assertTrue(q, find(q, saved).any { it.route.remoteId == ssh.id })
            assertTrue(find("Remote Hosts › $name › SSH proxy", saved).none { it.route.remoteId != null })
        }
    }

    @Test fun aLongerNameCannotTakeWordsFromACompleteDetailTitle() {
        val name = "Lab 7"
        val details = SettingsCatalog.filter { it.perRemote != null }
        fun verify(entry: SettingEntry, title: String, long: String, rest: String, reversed: Boolean) {
            val anotherTitle = details.any { rest == it.title || rest == it.ko }
            for ((target, other) in listOf(ssh to web, web to ssh)) {
                inBothOrders(target.copy(label = name), other.copy(label = long)) { saved ->
                    val id = saved.single { it.label == name }.id
                    for (typed in listOf(name, name.lowercase(), name.uppercase())) for (gap in listOf(" ", "  ", " › ", "›")) {
                        val q = if (reversed) "$title$gap$typed" else "$typed$gap$title"
                        val hits = find(q, saved)
                        if (target == ssh || entry.perRemote == PerRemote.Any) {
                            assertTrue("$q ($long): $hits", hits.any {
                                it.title == entry.title && it.route.remoteId == id && it.route.setting == entry.tag
                            })
                        } else {
                            // The SSH host is eligible only if it independently has a whole title.
                            assertTrue(q, hits.none { it.route.setting == "remotes-add-remote-row" || it.route.remoteId == id })
                            if (!anotherTitle || '›' in gap) assertTrue("$q ($long): $hits", hits.none { it.route.remoteId != null })
                        }
                    }
                }
            }
        }
        for (entry in details) for (title in listOf(entry.title, entry.ko)) {
            for (cut in title.indices.filter { title[it] == ' ' }) {
                val left = title.take(cut)
                val right = title.drop(cut + 1)
                verify(entry, title, "$name $left", right, reversed = false)
                verify(entry, title, "$right $name", left, reversed = true)
            }
        }
    }

    @Test fun automaticWebHostNamesCannotTakeTheLastWordOfAProxyField() {
        for (name in listOf("host", "port", "username")) {
            inBothOrders(ssh, web.copy(label = "", url = "https://$name.example")) { saved ->
                val lab = saved.single { it.label == "Lab" }
                val other = saved.single { it.label == name }
                for (query in listOf("Proxy $name", "proxy $name", "Proxy  $name", "프록시 $name")) {
                    val proxy = find(query, saved).filter { it.title == "Proxy" }
                    assertEquals(query, listOf(lab.id), proxy.map { it.route.remoteId })
                    assertEquals(query, "remote-details-advanced", proxy.single().route.setting)
                    val fallback = find(query, listOf(other)).single { it.title == "Proxy" }
                    assertEquals(query, settingRoute("remotes-add-remote-row"), fallback.route)
                }
                for (query in listOf("$name › Proxy", "Proxy › $name", "Remote Hosts › $name › Proxy")) {
                    assertTrue(query, find(query, saved).none { it.route.remoteId != null || it.route.setting == "remotes-add-remote-row" })
                }
            }
        }
    }

    @Test fun aStandaloneControlKeepsAllEligibleHostsEvenWhenPartOfItNamesOne() {
        fun checkControl(title: String, vararg controls: String) {
            for (control in controls) {
                for (name in listOf(control.substringBeforeLast(' '), control.substringAfterLast(' '))) {
                    val sshHosts = listOf(ssh, ssh2.copy(label = name))
                    val expected = if (title == TAB_STARTS_TITLE) sshHosts + web else sshHosts
                    val hits = find(control, sshHosts + web).filter { it.title == title }
                    assertEquals("$control ($name)", expected.map { it.id }, hits.map { it.route.remoteId })
                    val literal = find(control, sshHosts + web.copy(label = control))
                    assertTrue(control, literal.any { it.route.remoteId == web.id && it.route.setting == null })
                }
            }
        }
        checkControl("Proxy", "Proxy port", "프록시 username")
        checkControl("Jump hosts", "Jump host", "점프 호스트")
        checkControl("New Tab with", "New Tab with Shell", "새 탭 시작 명령 Command")
        checkControl("Host key", "Host key Forget", "호스트 키 Forget")
    }

    @Test fun aJoinedTitleFollowedByAHostNameStillTargetsThatHost() {
        inBothOrders(ssh, ssh2.copy(label = "Forget"), web.copy(label = "Shell")) { saved ->
            assertDetail(saved, "Forget", "Hostkey Forget", "Host key", "remote-details-host-key")
            assertDetail(saved, "Shell", "NewTab with Shell", TAB_STARTS_TITLE, "remote-details-tab-starts")
        }
    }

    @Test fun completeEditorLabelsKeepTheHostBeforeTheFieldInEitherLanguage() {
        fun checkFields(title: String, tag: String, vararg fields: String) {
            for (field in fields) {
                val long = "Lab ${field.substringBeforeLast(' ')}"
                for ((target, other) in listOf(ssh to web, web to ssh)) {
                    inBothOrders(target.copy(label = "Lab"), other.copy(label = long)) { saved ->
                        for (q in listOf("Lab $field", "lab ${field.lowercase()}", "Remote Hosts › Lab › $field")) {
                            if (target == ssh || title == "New Tab with") {
                                assertDetail(saved, "Lab", q, title, tag)
                            } else {
                                assertTrue(q, find(q, saved).none { it.route.remoteId != null || it.route.setting == "remotes-add-remote-row" })
                            }
                        }
                    }
                }
            }
        }
        checkFields("Proxy", "remote-details-advanced", "Proxy host", "Proxy port", "Proxy username",
            "프록시 host", "프록시 port", "프록시 username")
        checkFields("Jump hosts", "remote-details-advanced", "Jump host", "점프 호스트")
        checkFields("New Tab with", "remote-details-tab-starts", "New Tab with Shell", "New Tab with Command",
            "새 탭 시작 명령 Shell", "새 탭 시작 명령 Command")
        checkFields("Host key", "remote-details-host-key", "Host key Forget", "호스트 키 Forget")
    }

    @Test fun aFieldFirstCanAlsoNameAWholeRowOnAnotherHostUntilAnArrowFixesTheBoundary() {
        inBothOrders(ssh, ssh2.copy(label = "username Lab"), web.copy(label = "LAB")) { saved ->
            fun owners(q: String) = find(q, saved).filter { it.title == "Proxy" }.map { it.place.substringAfterLast(" › ") }.toSet()
            assertEquals(setOf("Lab", "username Lab"), owners("Proxy username lab"))
            assertEquals(setOf("username Lab"), owners("Proxy username LAB"))
            assertEquals(setOf("Lab"), owners("Proxy username › Remote Hosts › Lab"))
            assertEquals(setOf("username Lab"), owners("Proxy › username Lab"))
            assertTrue(owners("Proxy username › LAB").isEmpty())
        }
    }

    @Test fun partialLabelsKeywordsAndNotesStillUseTheLongerHost() {
        for ((group, word) in listOf("Proxy" to "user", "프록시" to "password", "Host key" to "fingerprint",
            "호스트 키" to "지문", "New Tab with" to "sh", "새 탭" to "shell")) {
            val longer = ssh2.copy(label = "Lab $group")
            val saved = listOf(ssh, longer)
            assertEquals(word, setOf(longer.id), find("Lab $group $word", saved).mapNotNull { it.route.remoteId }.toSet())
            assertTrue(find("Lab › $group $word", saved).any { it.route.remoteId == ssh.id })
        }
    }

    @Test fun completeTitlesUseTheBestSpellingBeforeFilteringByProtocol() {
        val longer = Remote("r4", "CI 7 Host", "ssh://me@long.example")
        inBothOrders(ssh.copy(label = "CI 7"), web.copy(label = "Ci 7"), ssh2.copy(label = "CI7"), longer) { saved ->
            fun owners(query: String) = find(query, saved).mapNotNull { it.route.remoteId }.toSet()
            val id = saved.single { it.label == "CI 7" }.id
            assertEquals(setOf(id), owners("ci 7 host key"))
            assertEquals(setOf(id), owners("CI 7 host key"))
            assertTrue(owners("Ci 7 host key").isEmpty())
            assertDetail(saved, "CI7", "ci7 host key", "Host key", "remote-details-host-key")
            // With two spaces, only compact aliases match. Keep the longer host.
            val longId = saved.single { it.label == longer.label }.id
            assertEquals(setOf(longId), owners("ci  7 host key"))
        }
    }

    @Test fun equallyCompleteReadingsKeepEachTitleWithItsOwnHost() {
        // The Korean names of Add jump host and Jump hosts share the first two words.
        inBothOrders(ssh, ssh2.copy(label = "추가 Lab")) { saved ->
            val hits = find("점프 호스트 추가 Lab", saved)
            for ((name, title) in listOf("Lab" to "Add jump host", "추가 Lab" to "Jump hosts")) {
                val id = saved.single { it.label == name }.id
                assertTrue(hits.any { it.title == title && it.route.remoteId == id && it.place.endsWith("› $name") })
            }
            assertEquals(hits.size, hits.distinctBy { it.key }.size)
        }
        inBothOrders(ssh.copy(label = "Proxy"), ssh2.copy(label = "New Tab with")) { saved ->
            val hits = find("Proxy New Tab with", saved)
            for (remote in saved) {
                val title = saved.single { it != remote }.label
                assertTrue(hits.any { it.title == title && it.route.remoteId == remote.id })
            }
            assertDetail(saved, "Proxy", "Proxy › New Tab with", "New Tab with", "remote-details-tab-starts")
        }
        inBothOrders(web.copy(label = "New Tab with"), ssh.copy(label = "Proxy")) { saved ->
            val hits = find("New Tab with Proxy", saved)
            val compatible = saved.single { it.label == "Proxy" }
            assertTrue(hits.any { it.title == "New Tab with" && it.route.remoteId == compatible.id })
            assertTrue(hits.none { it.route.remoteId != null && it.route.remoteId != compatible.id })
            assertTrue(find("New Tab with › Proxy", saved).none { it.route.remoteId != null })
        }
    }

    @Test fun completeTitlesRespectLiteralSpellingAndIncompleteTermsKeepTheLongerHost() {
        val short = web.copy(label = "Lab 7")
        val long = ssh.copy(label = "Lab 7 Host")
        for (alias in listOf("LAB 7", "Lab7", "Lab  7")) {
            inBothOrders(short, long, ssh2.copy(label = alias)) { saved ->
                for (q in listOf("Lab 7 Host key", "Lab 7 HOST KEY", "Lab 7 › Host key")) {
                    assertTrue(q, find(q, saved).none { it.route.remoteId != null || it.route.setting == "remotes-add-remote-row" })
                }
                assertDetail(saved, alias, "$alias Host key", "Host key", "remote-details-host-key")
                val id = saved.single { it.label == long.label }.id
                for (q in listOf("Lab 7 Hos", "Lab 7 Host", "Lab 7 Host ke", "Lab 7 Host key finger")) {
                    assertTrue(q, find(q, saved).any { it.route.remoteId == id })
                }
                assertTrue(find("Lab 7 › Host key finger", saved).none { it.route.remoteId != null })
            }
        }
    }

    @Test fun aFullKoreanBreadcrumbNamesTheRowWhileAPagePrefixKeepsItsOriginalOrder() {
        settings.saveTapGestures(true)
        for (query in listOf("키보드 › Tap gestures › 두 번 탭", "키보드›탭제스처›두번탭")) {
            assertDestination(query, "Double tap", settingRoute("keyboard-double-tap"), emptyList())
        }
        assertEquals("Key feel & sounds", first("Keyboard›Keyfeel").title)
        assertDestination("Keyboard›Keyfeel&sounds›Keyfeel", "Key feel", settingRoute("keyboard-feel"), emptyList())
    }

    @Test fun eachExactTitleWithItsHeadingOrPathOpensTheNamedDestinationFirst() {
        for (entry in SettingsCatalog + SettingsNavigationEntries) {
            val route = entry.needs(settings, TailnetState.Off)?.route ?: SettingsRoute(entry.category, entry.level,
                setting = entry.tag, remoteId = ssh.id.takeIf { entry.perRemote != null })
            for (name in setOf(entry.title, entry.ko, entry.ko.replace(" ", ""))) {
                for (heading in entry.place.split(" › ") + entry.formerCategory?.split(", ").orEmpty()) {
                    assertDestination("$heading $name", entry.title, route, listOf(ssh))
                    assertDestination("$name $heading", entry.title, route, listOf(ssh))
                }
                // A root row has no page separator to search for.
                if ('›' in entry.path) {
                    val path = "${entry.place} › $name"
                    assertDestination(path, entry.title, route, listOf(ssh))
                    assertDestination(path.replace(" ", ""), entry.title, route, listOf(ssh))
                }
            }
        }
    }

    @Test fun oldPathsFindThePageInBothLanguagesWithoutRepeatingItsTitleOnScreen() {
        val pages = mapOf(
            "Keyboard" to listOf("Key bar", "Macros", "Key feel & sounds", "Tap gestures"),
            "Notifications" to listOf("Alert types"),
            "Appearance" to listOf("Cursor", "Font"),
            "Remotes" to listOf("Tailscale", SSH_KEY_ROW),
            "About" to listOf("Updates", "Open source licenses"),
        )
        for ((category, titles) in pages) for (title in titles) {
            val entry = SettingsCatalog.single { it.title == title }
            val expected = first(title)
            for (name in listOf(title, entry.ko)) for (separator in listOf(" › ", "›", "  ›  ")) {
                val query = "$category$separator$name"
                val hits = find(query, emptyList())
                assertEquals(query, expected, hits.firstOrNull())
                assertEquals(query, 1, hits.count { it.key == expected.key })
            }
        }
        assertEquals("Keyboard", first("Keyboard › 매크로").place)
        assertEquals("Terminal", first("Appearance › Cursor").place)
        assertEquals("Interface › Panes", first("외관 › 패널 스타일").place)
        assertEquals(first("Macros"), first("키보드 › 매크로"))
        assertEquals(first("Alert types"), first("알림 › 알림 종류"))
        assertEquals(first("Font"), first("Appearance › Terminal font"))
        assertEquals("Color scheme", first("Appearance › color").title)
        assertEquals("Shell icon color", first("Appearance › 강조").title)
        assertTrue(find("Keyboard › 매크로 zebra", emptyList()).isEmpty())
        assertTrue(find("Notifications › Macros", emptyList()).isEmpty())
        assertTrue(find("Keyboard › Open keyboard when a session connects", emptyList()).isEmpty())
    }

    @Test fun everyOldPagePathFindsOnlyItsOwnEntriesInOrderInEitherLanguage() {
        val pages = mapOf(
            listOf("Appearance", "외관") to listOf(SettingsLevel.Font, SettingsLevel.Cursor),
            listOf("Keyboard", "키보드") to listOf(SettingsLevel.KeyBar, SettingsLevel.Macros, SettingsLevel.KeyFeel, SettingsLevel.TapGestures),
            listOf("Notifications", "알림") to listOf(SettingsLevel.AlertTypes),
            listOf("Remotes", "원격") to listOf(SettingsLevel.Device, SettingsLevel.SshKey),
            listOf("About", "정보") to listOf(SettingsLevel.Updates, SettingsLevel.Licenses),
        )
        for ((categories, levels) in pages) for (level in levels) {
            val entries = SettingsCatalog.filter { it.level == level }
            val page = entries.first()
            val names = mutableSetOf(level.title, page.title, page.ko)
            if (level == SettingsLevel.Font) names += "터미널 글꼴"
            val expected = entries.map { entry ->
                find(entry.title, listOf(ssh, web)).first { it.title == entry.title && (it.route.setting == entry.tag || it.hint != null) }
            }
            for (category in categories) for (name in names) {
                for (title in setOf(name, name.replace(" ", ""), name.replace(" ", "  "))) {
                    for (separator in listOf(" › ", "›", " ›", "› ", "  ›  ")) {
                        val query = category + separator + title
                        assertEquals(query, expected, find(query, listOf(ssh, web)))
                    }
                }
            }
        }
    }

    @Test fun compactOldPathsKeepTheirChildrenAndDoNotChangePlainSearch() {
        assertTrue(find("Appearance › Highlightcolor", emptyList()).isEmpty())
        assertEquals(listOf("Font", ImportFont, "Text style"), find("Appearance›Terminalfont", emptyList()).map { it.title })
        assertEquals(listOf(SSH_KEY_ROW, KeyPageAction.Import.label, KeyPageAction.Replace.label),
            find("원격 › SSH키", emptyList()).map { it.title })
        assertTrue(find("Remotes › Terminalfont", emptyList()).isEmpty())
        assertTrue(find("Appearance › Terminalfont zebra", emptyList()).isEmpty())
        assertTrue(find("Appearance Terminalfont", emptyList()).isEmpty())
        assertEquals("Color scheme", first("Appearance color").title)
    }

    @Test fun anOldPagePathCanAlsoNameASavedRemoteAndItsSettings() {
        for (name in listOf("Remotes › Tailscale", "Keyboard › Macros", "원격 › SSH 키", "Appearance›Terminalfont")) {
            val store = HostStore(FakePrefs())
            val lab = requireNotNull(store.saveRemote(name, ssh.url))
            val hits = find(name, store.remotes())
            assertEquals(name, SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = lab.id), hits.first().route)
            assertEquals(name, find(name, emptyList()), hits.filter { it.route.remoteId == null })
            assertEquals(name, SettingsCatalog.filter { it.perRemote != null }.map { it.tag },
                hits.filter { it.route.remoteId == lab.id }.drop(1).map { it.route.setting })
            assertEquals(name, hits.size, hits.distinctBy { it.key }.size)
        }
    }

    @Test fun theSavedHeadingCannotSupplyASeparatorMissingFromTheRemoteName() {
        val saved = listOf(ssh.copy(label = "SSH server"), web.copy(label = "Macros"))
        for (separator in listOf(" › ", "›", " ›", "› ", "  ›   ")) {
            for (query in listOf("Remotes${separator}SSH key", "Remotes${separator}SSH", "Keyboard${separator}Macros",
                "Keyboard${separator}Mac", "원격${separator}SSH 키")) {
                assertEquals(query, find(query, emptyList()), find(query, saved))
            }
        }
    }

    @Test fun aSeparatorInTheRemoteNameStillMatchesPrefixesAndDetailWords() {
        val server = ssh.copy(label = "Remotes › SSH server")
        val page = "Remotes › SSH"
        val hits = find(page, listOf(server))
        assertEquals("remote@" + server.id, hits.first().key)
        assertEquals(7, hits.count { it.route.remoteId == server.id })
        // With separate words the host supplies "› SSH" and the detail supplies "key".
        val named = listOf(ssh.copy(label = "Lab › SSH"))
        assertEquals(listOf("remote-details-open-links", "remote-details-host-key"),
            find("$page key", named).filter { it.route.remoteId != null }.map { it.route.setting })
        assertTrue(find("Remotes›SSH key", named).none { it.route.remoteId != null })

        val korean = listOf(ssh.copy(label = "원격 › SSH 키"))
        assertTrue(find("Remotes › SSH키", korean).none { it.route.remoteId != null })
        assertEquals(7, find("원격 › SSH키", korean).count { it.route.remoteId == ssh.id })
    }

    @Test fun aCompactPathCanContinueIntoTheFirstWordsOfARowNote() {
        val paths = listOf(
            Triple("Keyboard", "Keybar", "Long-press") to "keyboard-layout",
            Triple("Keyboard", "Keybar", "This") to "keyboard-layout",
            Triple("Keyboard", "Keybar", "Joystick") to "keyboard-joystick-delay",
            Triple("Keyboard", "Keyfeel&sounds", "Pebbles") to "keyboard-feel",
            Triple("Keyboard", "Keyfeel&sounds", "Your") to "keyboard-key-sounds",
            Triple("Keyboard", "Tapgestures", "Enter") to "keyboard-tap-gestures",
            Triple("Remotes", "SSHkey", "On") to "page:ssh",
        )
        for ((key, tag) in paths) for (separator in listOf(" › ", "›", " ›", "› ", "  ›   ")) {
            val (category, page, note) = key
            for (length in 1..note.length) {
                val query = category + separator + page + "  " + note.take(length)
                val expectedRoute = if (tag == "page:ssh") SettingsRoute(SettingsCategory.Remotes, SettingsLevel.SshKey) else settingRoute(tag)
                assertEquals(query, listOf(expectedRoute), find(query, listOf(ssh, web)).map { it.route })
            }
        }
        assertEquals(listOf(first("Joystick")), find("Keyboard›KeybarJoystickisoff", emptyList()))
        assertTrue(find("Keyboard › Keybar Joystick zebra", emptyList()).isEmpty())
    }

    @Test fun compactOldPathsKeepTheirResultsWhileTypingAcrossAWordBoundary() {
        val paths = listOf("Appearance" to "Terminal font", "Remotes" to "SSH key")
        for ((category, title) in paths) {
            val expected = find("$category › $title", listOf(ssh, web))
            val compact = title.replace(" ", "")
            for (length in title.indexOf(' ') + 1 until compact.length) {
                for (separator in listOf(" › ", "›", " ›", "› ", "  ›   ")) {
                    val query = category + separator + compact.take(length)
                    assertEquals(query, expected, find(query, listOf(ssh, web)))
                }
            }
        }
        assertTrue(find("Appearance Terminalfon", emptyList()).isEmpty())
        assertTrue(find("Remotes › Terminalfon", emptyList()).isEmpty())
        assertTrue(find("Appearance › Terminalfon zebra", emptyList()).isEmpty())
    }

    @Test fun theKoreanWordsFindTheSameSettings() {
        assertEquals("workspace-undo-close", first("되돌리기").route.setting)
        assertEquals("keyboard-joystick-delay", first("조이스틱").route.setting)
        assertEquals("remotes-program-copy", first("클립보드").route.setting)
        assertEquals(SettingsLevel.Cursor, first("커서").route.level)
        assertEquals(SettingsLevel.KeyFeel, first("키 감").route.level)
        assertEquals("remote-details-advanced", first("프록시", listOf(ssh)).route.setting)
    }

    @Test fun theFolderOfNewSessionsIsFoundInEnglishAndKorean() {
        for (query in listOf("Default folder", "default folder", "start folder", "cwd", "working directory", "full path",
            "기본 폴더", "기본폴더", "새 세션 기본 폴더", "시작 폴더", "새 세션 폴더", "작업 디렉터리")) {
            assertEquals(query, settingRoute("terminal-default-folder"), first(query).route)
        }
        assertEquals("Terminal › New Sessions", first("default folder").place)
    }

    @Test fun whetherACloseAsksFirstIsFoundInEnglishAndKorean() {
        for (query in listOf("Confirm before closing", "ask before closing", "close confirmation", "never ask", "Always confirm",
            "confirm", "닫기 전 확인", "닫기전확인", "닫기 확인", "닫을 때 묻기", "세션 닫기", "닫기 자동")) {
            assertEquals(query, settingRoute("workspace-confirm-close"), first(query).route)
        }
        // Both rows of the group say where it is.
        for (query in listOf("confirm before closing", "undo close")) assertEquals(query, "Interface › Closing", first(query).place)
        // The rows beside it stay first for their own words, and it is listed after them.
        assertEquals(settingRoute("workspace-undo-close"), first("undo close").route)
        assertEquals(settingRoute("workspace-last-tab"), first("마지막 탭 닫기").route)
        for (query in listOf("close tab", "close session")) {
            assertEquals(query, listOf(settingRoute("workspace-last-tab"), settingRoute("workspace-confirm-close")), find(query, emptyList()).map { it.route }.take(2))
        }
        assertEquals(settingRoute("appearance-color-scheme"), first("자동").route)
    }

    @Test fun theRemotesSpeakerAndMicrophoneAreFoundByTheirNamesAndTheAppsOwnSoundsStayFirst() {
        for (query in listOf("rex speaker", "스피커")) assertEquals(query, settingRoute("remotes-program-sound"), first(query).route)
        for (query in listOf("rex microphone", "마이크")) assertEquals(query, settingRoute("remotes-program-microphone"), first(query).route)
        for (query in listOf("sound", "소리")) {
            assertEquals(query, SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel), first(query).route)
        }
    }

    @Test fun theEnglishAndKoreanSearchesOpenTheEditorsAndRowsNamedByRexLinks() {
        for (query in listOf("Font", "글꼴")) {
            assertEquals(query, SettingsRoute(SettingsLevel.Font.category, SettingsLevel.Font), first(query).route)
        }
        for (query in listOf("Thickness", "커서 두께")) {
            assertEquals(query, SettingsRoute(SettingsLevel.Cursor.category, SettingsLevel.Cursor, setting = "appearance-cursor-thickness"),
                first(query).route)
        }
        for (query in listOf("closing last tab", "마지막 탭 닫기")) {
            assertEquals(query, settingRoute("workspace-last-tab"), first(query).route)
        }
    }

    @Test fun aHiddenRowIsFoundWithWhatItWaitsForAndGoesThere() {
        for (query in listOf("switch action", "전환 동작")) {
            settings.saveRailPosition(RailPosition.Right)
            val hidden = first(query)
            assertEquals(query, "Switch action", hidden.title)
            assertEquals(query, "Shown when Rail position is Dynamic", hidden.hint)
            assertEquals(query, settingRoute("workspace-rail-position"), hidden.route)

            settings.saveRailPosition(RailPosition.Dynamic)
            val shown = first(query)
            assertEquals(query, hidden.title, shown.title)
            assertNull(query, shown.hint)
            assertEquals(query, settingRoute("workspace-rail-switch-action"), shown.route)
        }
    }

    @Test fun aRemotesOwnSettingIsListedForEachRemoteThatHasItAndForNoneWithoutOne() {
        val proxies = find("proxy", listOf(ssh, web, ssh2)).filter { it.title == "Proxy" }
        assertEquals(listOf("r1", "r2"), proxies.map { it.route.remoteId })
        assertEquals(listOf("Remote Hosts › Lab", "Remote Hosts › ssh://me@build.example"), proxies.map { it.place })

        val none = find("proxy", listOf(web)).single { it.title == "Proxy" }
        assertEquals("In an SSH remote's details", none.hint)
        assertEquals(SettingsRoute(SettingsCategory.Remotes, setting = "remotes-add-remote-row"), none.route)

        val links = find("open links", listOf(web)).single()
        assertEquals("r3", links.route.remoteId)
    }

    @Test fun aSavedRemoteIsFoundByItsNameAndAddressAndOpensItsDetails() {
        val hit = find("lab", listOf(ssh, web)).single { it.key.startsWith("remote@") }
        assertEquals(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = "r1"), hit.route)
        assertEquals("Home", find("home.example", listOf(ssh, web)).single().title)
    }

    @Test fun wordsThatNameNothingFindNothingAndEveryWordMustBeFound() {
        assertTrue(find("zebra", emptyList()).isEmpty())
        assertTrue(find("cursor zebra", emptyList()).isEmpty())
        assertTrue(find("   ", emptyList()).isEmpty())
    }

    @Test fun everySettingIsUnderItsPagesCategoryAndHasAKoreanName() {
        for (entry in SettingsCatalog) {
            entry.level?.let { assertEquals(entry.title, it.category, entry.category) }
            assertTrue(entry.title, entry.ko.any { it in '\uAC00'..'\uD7A3' })
        }
    }

    @Test fun theControlServerGoesToTheRowThatStandsForItInTheNodesState() {
        val there = SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device, setting = CONTROL_SERVER)
        fun hint(state: TailnetState) = first("headscale", tailnet = state).also {
            assertEquals("Control server", it.title)
            assertEquals(there, it.route)
        }.hint
        assertEquals("Under Advanced, before you log in", hint(TailnetState.Off))
        assertEquals("Under Advanced, before you log in", hint(TailnetState.NeedsLogin("https://login.example")))
        // Logging in for the first time: the card offers no Advanced until the node asks or is turned off.
        assertEquals("Under Advanced, while the node is off or asks you to log in", hint(TailnetState.Starting))
        assertEquals("Under Advanced, while the node is off or asks you to log in", hint(TailnetState.NeedsLogs))

        settings.tailnetControl.signedIn()
        assertEquals("Tailscale's own server: log out to change it", hint(TailnetState.Running("phone", emptyList())))
        assertEquals("Tailscale's own server: log out to change it", hint(TailnetState.Starting))
    }

    @Test fun aControlServerOfYourOwnIsItsRow() {
        settings.tailnetControl.select("https://hs.example")
        settings.tailnetControl.signedIn()
        val hit = first("headscale")
        assertNull(hit.hint)
        assertEquals(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.Device, setting = "tailscale-control-server"), hit.route)
    }

    @Test fun aSettingIsFoundByTheLinesItsPageWritesAboutIt() {
        assertEquals("tailscale-send-logs", first("send logs").route.setting)
        assertEquals("tailscale-send-logs", first("network flow logs").route.setting)
        assertEquals("updates-auto-check", first("12 hours").route.setting)
        assertEquals("remotes-program-copy", first("tmux").route.setting)
        assertEquals("tailscale-node", first("phone's network").route.setting)
        assertEquals("keyboard-joystick-delay", first("first arrow").route.setting)
        assertEquals("remote-details-open-links", first("mute its tabs", listOf(ssh)).route.setting)
        assertEquals("tailscale-name", first("node name").route.setting)
        assertEquals("tailscale-icon", first("sidebar icon").route.setting)
        assertEquals(SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Font, setting = "font-import-button"), first("Import font…").route)
        assertEquals(SettingsRoute(SettingsCategory.Terminal, SettingsLevel.Font, setting = "font-slot"), first("text style").route)
        assertEquals(SettingsLevel.SshKey, first("authorized_keys").route.level)
    }

    @Test fun aSettingsExactEnglishOrKoreanNameFindsItFirst() {
        // A kind's three rows share their words (활동 소리): the exact name of one of them names that row.
        assertEquals("alert-work-completed-sound", first("작업 완료 활동 소리").route.setting)
        assertEquals("alert-work-completed-notification", first("작업 완료 백그라운드 알림").route.setting)
        assertEquals("alert-work-completed", first("작업 완료").route.setting)
        assertEquals("alert-work-completed-sound", first("Activity sound, Work completed").route.setting)
        val saved = listOf(ssh)
        for (entry in SettingsCatalog + SettingsNavigationEntries) {
            assertEquals(entry.title, entry.title, first(entry.title, saved).title)
            assertEquals(entry.ko, entry.title, first(entry.ko, saved).title)
        }
    }

    @Test fun aKeyFeelIsFoundByItsNameAndLineAndGoesToTheFeelsNotToHaptics() {
        val feels = SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel, setting = "keyboard-feel")
        assertEquals(feels, first("key feel").route)
        assertEquals(feels, first("Pebbles in hand").route)
        assertEquals(feels, first("smooth stones meeting").route)
        assertEquals("keyboard-key-sounds", first("on vibrate").route.setting)
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyFeel), first("key feel & sounds").route)
    }

    @Test fun theRemoteFieldsAndStatusNotesRemainSearchable() {
        assertEquals("remote-details-advanced", first("proxy username", listOf(ssh)).route.setting)
        assertEquals(CONTROL_SERVER, first("log out before").route.setting)
        assertEquals("tailscale-node", first("paused while velo").route.setting)
    }

    @Test fun aSavedHighlightSearchFallsBackToInterfaceWithoutOpeningAnotherEditor() {
        for (tag in listOf("appearance-highlight-custom", "appearance-highlight-picker")) {
            for (category in listOf("Appearance", "Workspace")) {
                val saved = arrayListOf(category, "Highlight", null, null, "Custom color", 7, tag)
                val restored = SettingsSession.Saver.restore(saved)!!
                assertEquals(SettingsCategory.Workspace, restored.category)
                assertNull(restored.level)
                assertNull(restored.shown.tag)
                assertEquals("Custom color", restored.query)
            }
        }
    }

    @Test fun aButtonThatChangesASettingAndTheLinesUnderItAreFoundAndGoToItsRow() {
        val sshKey = { tag: String -> SettingsRoute(SettingsCategory.Remotes, SettingsLevel.SshKey, setting = tag) }
        assertEquals(sshKey("ssh-replace-key"), first("replace key").route)
        assertEquals(sshKey("ssh-replace-key"), first("hosts that know only").route)
        assertEquals(sshKey("ssh-import-key"), first("import key").route)
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.Macros, setting = "keyboard-create-macro-row"),
            first("save up to 32 macros").route)
        // Split one row again forgets two rows the person arranged: before there are any, its find names the Layout row.
        val before = first("split one row again")
        assertEquals("Shown after you move a key in Two rows", before.hint)
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar, setting = "keyboard-layout"), before.route)
        settings.saveKeyBarGrid("A,B;C,")
        val after = first("split one row again")
        assertNull(after.hint)
        assertEquals(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar, setting = SplitAgainRow), after.route)
    }

    @Test fun eachCopyCommandGoesToItsOwnRow() {
        assertEquals("about-copy-version", first("copy version").route.setting)
        assertEquals("about-copy-debug", first("copy debug").route.setting)
        // Nothing the search finds names no row while its page has rows to name: only pages open at their top.
        for (entry in SettingsCatalog) if (entry.tag == null) assertTrue(entry.title, entry.level != null)
    }

    @Test fun theOldCapsuleTagsAndBothSearchesReachMinimizedWindows() {
        val minimized = settingRoute("workspace-minimized")
        val oldRoutes = listOf(
            SettingsRoute(SettingsCategory.Workspace, setting = "appearance-capsule-corner"),
            SettingsRoute(setting = "appearance-minimized"),
        )
        for (route in oldRoutes) {
            val session = SettingsSession(route, 0)
            assertEquals(route.setting, minimized, SettingsRoute(session.category, session.level, setting = session.shown.tag))
        }
        for (query in listOf("capsule", "캡슐")) {
            assertEquals(query, minimized, first(query).route)
        }
    }

    @Test fun oldCategoryAndControlNamesWorkTogetherInEitherLanguage() {
        settings.saveRailPosition(RailPosition.Dynamic)
        val cases = listOf(
            Triple("Workspace Rail position", "작업 공간 레일 위치", "workspace-rail-position"),
            Triple("Workspace Switch action", "작업 공간 전환 동작", "workspace-rail-switch-action"),
            Triple("Workspace Overview Layout", "작업 공간 전체 보기 배치", "workspace-overview"),
            Triple("Workspace Show New Tab card", "작업 공간 새 탭 카드 표시", "workspace-overview-new-tab-card"),
            Triple("Workspace Show New Session chip", "작업 공간 새 세션 칩 표시", "workspace-overview-new-session-chip"),
            Triple("Workspace Session on last tab closed", "작업 공간 마지막 탭 닫기", "workspace-last-tab"),
            Triple("Workspace Minimized windows", "작업 공간 최소화된 창", "workspace-minimized"),
            Triple("Workspace Balance splits", "작업 공간 분할 균형", "workspace-auto-balance"),
            Triple("Workspace Undo Close", "작업 공간 닫기 되돌리기", "workspace-undo-close"),
            Triple("Workspace Keep screen on", "작업 공간 화면 켜짐 유지", "workspace-keep-screen-on"),
            Triple("Appearance colored icons", "외관 컬러 아이콘", "appearance-icon-color"),
            Triple("Appearance Shell icon color", "외관 셸 아이콘 색상", "appearance-shell-theme"),
            Triple("Appearance Pane style", "외관 패널 스타일", "appearance-pane-style"),
            Triple("Appearance Font size", "외관 글꼴 크기", "appearance-font-size"),
            Triple("Remotes Import key", "원격 키 가져오기", "ssh-import-key"),
            Triple("Remotes clipboard", "원격 클립보드", "remotes-program-copy"),
            Triple("About Check for updates automatically", "정보 업데이트 자동 확인", "updates-auto-check"),
        )
        for ((english, korean, tag) in cases) {
            for (query in listOf(english, korean)) {
                assertEquals(query, listOf(settingRoute(tag)), find(query, emptyList()).map { it.route })
            }
        }
    }

    @Test fun koreanCategoryAndRowCanEachOmitSpacesIndependently() {
        val queries = mapOf(
            "작업공간 배치" to "workspace-overview",
            "작업 공간 배치" to "workspace-overview",
            "작업공간 새 탭 카드 표시" to "workspace-overview-new-tab-card",
            "외관 글꼴크기" to "appearance-font-size",
            "터미널 글꼴크기" to "appearance-font-size",
        )
        val routes = queries.keys.associateWith { query -> find(query, emptyList()).map { it.route } }
        assertEquals(queries.mapValues { listOf(settingRoute(it.value)) }, routes)
        assertTrue(find("작업공간 전체보기 zebra", emptyList()).isEmpty())
        assertTrue(find("Appearance fontsize", emptyList()).isEmpty())
    }

    @Test fun koreanRowNamesIncludingAnEnglishWordCanOmitSpacesAfterTheCategory() {
        val queries = mapOf(
            "원격 SSH키" to SettingsRoute(SettingsCategory.Remotes, SettingsLevel.SshKey),
            "원격 Rex의링크와질문" to SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails,
                setting = "remote-details-open-links", remoteId = ssh.id),
            "원격 Tailscale에로그보내기" to settingRoute("tailscale-send-logs"),
            "정보 GitHub소스코드" to settingRoute("about-source"),
        )
        val routes = queries.keys.associateWith { query -> find(query, listOf(ssh)).map { it.route } }
        assertEquals(queries.mapValues { listOf(it.value) }, routes)
        assertTrue(find("정보 GitHub소스코드 zebra", emptyList()).isEmpty())
        assertTrue(find("정보 GitHub소스코드github", emptyList()).isEmpty())
    }

    @Test fun formerCategoriesAndCurrentHeadingsFindOneResultPerControl() {
        val cases = mapOf(
            "Appearance Typography 글꼴 크기" to "appearance-font-size",
            "Appearance Colors 텍스트 대비" to "appearance-text-contrast",
            "Appearance Tab icons 흑백" to "appearance-icon-color",
            "Workspace Toolbar 레일 위치" to "workspace-rail-position",
            "Workspace Overview 배치" to "workspace-overview",
            "Workspace Closing tabs 마지막 탭" to "workspace-last-tab",
            "Workspace Floating windows 캡슐" to "workspace-minimized",
            "Workspace Splits focus 분할" to "workspace-auto-balance",
            "Workspace This device 화면 켜짐" to "workspace-keep-screen-on",
            "About App version 업데이트 자동" to "updates-auto-check",
            "Remotes Permissions 클립보드" to "remotes-program-copy",
            "Remotes SSH 키 교체" to "ssh-replace-key",
        )
        for ((query, tag) in cases) assertEquals(query, settingRoute(tag), find(query, emptyList()).single().route)
        for ((words, level) in listOf("탭 사용자화" to SettingsLevel.CustomizeTabs, "패널 사용자화" to SettingsLevel.CustomizePanes)) {
            assertEquals(level, first(words).route.level)
            assertEquals(level, first(level.title).route.level)
        }
        assertEquals(settingRoute("workspace-auto-balance"), SettingsRoute(setting = "appearance-auto-balance").resolved())
    }

    @Test fun aRowOrPageOverridesAnOutdatedCategory() {
        assertEquals(SettingsRoute(SettingsCategory.About, setting = "workspace-keep-screen-on"),
            SettingsRoute(SettingsCategory.Workspace, setting = "appearance-keep-screen-on").resolved())
        // A page's own category wins over the one the route names.
        assertEquals(SettingsCategory.Keyboard, SettingsRoute(SettingsCategory.Workspace, SettingsLevel.KeyBar).resolved().category)
    }
}
