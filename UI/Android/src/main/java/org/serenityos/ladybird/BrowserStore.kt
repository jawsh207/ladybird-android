/**
 * Copyright (c) 2025, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.content.Context
import org.json.JSONObject
import java.io.File

data class HistoryEntry(val url: String, var title: String, var lastVisit: Long, var visitCount: Int)
data class Bookmark(val url: String, var title: String, val added: Long)
data class ClosedTabEntry(val url: String, val title: String, val closed: Long, val tabId: Long)

/** History, bookmarks, settings and the open tabs, kept as small JSON files in the app's private storage. */
class BrowserStore(context: Context) {
    private val dir = context.filesDir
    private val prefs = context.getSharedPreferences("browser", Context.MODE_PRIVATE)

    val history = mutableListOf<HistoryEntry>()
    val bookmarks = mutableListOf<Bookmark>()

    /** The tabs the user closed, most recent first, for reopening them later. Incognito tabs never go here. */
    val closedTabs = mutableListOf<ClosedTabEntry>()

    private val historyFile = JsonFile(File(dir, "history.json"))
    private val bookmarksFile = JsonFile(File(dir, "bookmarks.json"), isPrecious = true)
    private val closedTabsFile = JsonFile(File(dir, "closed_tabs.json"))
    private val tabsFile = JsonFile(File(dir, "tabs.json"))
    private val tabGroupsFile = JsonFile(File(dir, "tab_groups.json"))

    init {
        historyFile.read { HistoryEntry(it.getString("url"), it.optString("title"), it.optLong("lastVisit"), it.optInt("visitCount", 1)) }
            .let(history::addAll)
        bookmarksFile.read { Bookmark(it.getString("url"), it.optString("title"), it.optLong("added")) }
            .let(bookmarks::addAll)
        closedTabsFile.read { ClosedTabEntry(it.getString("url"), it.optString("title"), it.optLong("closed"), it.optLong("tabId", -1)) }
            .let(closedTabs::addAll)
    }

    // --- Settings ---

    var searchEngine: String
        get() = prefs.getString("searchEngine", null) ?: "DuckDuckGo"
        set(value) = prefs.edit().putString("searchEngine", value).apply()

    /** 0 = follow the system, 1 = dark, 2 = light (same values as WebViewImplementation.COLOR_SCHEME_*). */
    var theme: Int
        get() = prefs.getInt("theme", 0)
        set(value) = prefs.edit().putInt("theme", value).apply()

    /** Shows the address bar under the page instead of above it. */
    var addressBarAtBottom: Boolean
        get() = prefs.getBoolean("addressBarAtBottom", false)
        set(value) = prefs.edit().putBoolean("addressBarAtBottom", value).apply()

    /** The buttons between the address and the tab switcher's button, which are only the same if both are none. */
    var firstToolbarButton: ToolbarButton
        get() = ToolbarButton.of(prefs.getString("firstToolbarButton", null)) ?: ToolbarButton.NEW_TAB
        set(value) = prefs.edit().putString("firstToolbarButton", value.key).apply()
    var secondToolbarButton: ToolbarButton
        get() = ToolbarButton.of(prefs.getString("secondToolbarButton", null)) ?: ToolbarButton.NONE
        set(value) = prefs.edit().putString("secondToolbarButton", value.key).apply()

    var desktopSiteByDefault: Boolean
        get() = prefs.getBoolean("desktopSite", false)
        set(value) = prefs.edit().putBoolean("desktopSite", value).apply()

    /** Rasterize pages on the CPU instead of the GPU. The engine reads it when the app starts. */
    var cpuPainting: Boolean
        get() = prefs.getBoolean(KEY_CPU_PAINTING, false)
        set(value) = prefs.edit().putBoolean(KEY_CPU_PAINTING, value).apply()

    /** Lets pages draw with WebGL. The engine reads it when the app starts. */
    var webgl: Boolean
        get() = prefs.getBoolean("webgl", true)
        set(value) = prefs.edit().putBoolean("webgl", value).apply()

    /** Uses HTTPS where a page or an address asks for HTTP, and asks before going on without it. */
    var httpsFirst: Boolean
        get() = prefs.getBoolean("httpsFirst", true)
        set(value) = prefs.edit().putBoolean("httpsFirst", value).apply()

    // Protections that the engine's processes start with, so that a change takes effect when the app starts anew.

    /** Keeps pages of the internet from devices on the local network. */
    var guardLocalNetwork: Boolean
        get() = prefs.getBoolean("guardLocalNetwork", true)
        set(value) = prefs.edit().putBoolean("guardLocalNetwork", value).apply()

    /** Refuses certificates that aren't publicly logged. */
    var certificateTransparency: Boolean
        get() = prefs.getBoolean("certificateTransparency", true)
        set(value) = prefs.edit().putBoolean("certificateTransparency", value).apply()

    /**
     * Keeps the processes of pages from making new code, which leaves JavaScript and WebAssembly to their interpreters.
     * On by default, as in GrapheneOS's Vanadium: the optimizing JITs are where many engine exploits are found.
     */
    var forbidNewCode: Boolean
        get() = prefs.getBoolean("forbidNewCode", true)
        set(value) = prefs.edit().putBoolean("forbidNewCode", value).apply()

    /** Keeps the processes of pages, images and the network from the app's files and the rest of the system. */
    var sandbox: Boolean
        get() = prefs.getBoolean("sandbox", true)
        set(value) = prefs.edit().putBoolean("sandbox", value).apply()

    /** Has the phone check the engine's accesses to memory, where it can. */
    var memoryTagging: Boolean
        get() = prefs.getBoolean("memoryTagging", false)
        set(value) = prefs.edit().putBoolean("memoryTagging", value).apply()

    /** Starts without the tabs of the last time. */
    var closeTabsOnExit: Boolean
        get() = prefs.getBoolean("closeTabsOnExit", false)
        set(value) = prefs.edit().putBoolean("closeTabsOnExit", value).apply()

    /** Opens links from other apps in incognito tabs. */
    var openExternalLinksInIncognito: Boolean
        get() = prefs.getBoolean("externalLinksInIncognito", false)
        set(value) = prefs.edit().putBoolean("externalLinksInIncognito", value).apply()

    /**
     * A secret that the app's own home screen shortcuts carry. The activity is open to every app, and any of them could
     * say its link comes from a shortcut, which opens outside of incognito, or as an installed site.
     */
    val shortcutToken: String
        get() = prefs.getString("shortcutToken", null)
            ?: java.util.UUID.randomUUID().toString().also { prefs.edit().putString("shortcutToken", it).commit() }

    /** Whether the app asked to post notifications, for the one that closes the incognito tabs. Asked only once. */
    var askedToNotifyOfIncognitoTabs: Boolean
        get() = prefs.getBoolean("askedToNotifyOfIncognitoTabs", false)
        set(value) = prefs.edit().putBoolean("askedToNotifyOfIncognitoTabs", value).apply()

    /** The same for the notification of downloads. */
    var askedToNotifyOfDownloads: Boolean
        get() = prefs.getBoolean("askedToNotifyOfDownloads", false)
        set(value) = prefs.edit().putBoolean("askedToNotifyOfDownloads", value).apply()

    /** When the app last ended by a crash whose report it offered (CrashReports.kt). */
    var crashSeen: Long
        get() = prefs.getLong("crashSeen", 0)
        // Written at once, as the app may crash again right after.
        set(value) {
            prefs.edit().putLong("crashSeen", value).commit()
        }

    /** How often in a row the app didn't get through its start (SafeStart.kt). */
    var failedStarts: Int
        get() = prefs.getInt("failedStarts", 0)
        set(value) {
            prefs.edit().putInt("failedStarts", value).commit()
        }

    /** What became of the safe start that the user chose, until the app starts well: one of [SafeStart]'s states. */
    var safeStart: Int
        get() = prefs.getInt("safeStart", SafeStart.NONE)
        set(value) {
            prefs.edit().putInt("safeStart", value).commit()
        }

    /** Whether the shortcuts made before they carried [shortcutToken] have it now. */
    var shortcutsHaveToken: Boolean
        get() = prefs.getBoolean("shortcutsHaveToken", false)
        set(value) = prefs.edit().putBoolean("shortcutsHaveToken", value).apply()

    /** Whether Global Privacy Control, which the engine leaves off, was turned on once. Then it's up to the user. */
    var turnedOnGlobalPrivacyControl: Boolean
        get() = prefs.getBoolean("turnedOnGlobalPrivacyControl", false)
        set(value) = prefs.edit().putBoolean("turnedOnGlobalPrivacyControl", value).apply()

    /** Whether the scrollbars, which the engine always shows, were set to hide at rest once. Then about:settings decides. */
    var turnedOffRestingScrollbars: Boolean
        get() = prefs.getBoolean("turnedOffRestingScrollbars", false)
        set(value) = prefs.edit().putBoolean("turnedOffRestingScrollbars", value).apply()

    var showFrameRate: Boolean
        get() = prefs.getBoolean("showFrameRate", false)
        set(value) = prefs.edit().putBoolean("showFrameRate", value).apply()

    // --- History ---

    fun recordVisit(url: String, title: String) {
        if (!isRecordable(url))
            return
        val now = System.currentTimeMillis()
        val existing = history.find { it.url == url }
        if (existing != null) {
            // Title updates for the page we just recorded shouldn't count as another visit.
            if (now - existing.lastVisit > 2000)
                existing.visitCount++
            existing.lastVisit = now
            if (title.isNotBlank())
                existing.title = title
            history.remove(existing)
            history.add(0, existing)
        } else {
            history.add(0, HistoryEntry(url, title, now, 1))
            if (history.size > MAX_HISTORY)
                history.removeAt(history.lastIndex)
        }
        saveHistory()
    }

    fun removeHistory(entry: HistoryEntry) {
        history.remove(entry)
        saveHistory(forgets = true)
    }

    fun clearHistory() {
        history.clear()
        saveHistory(forgets = true)
        forgetClosedTabs { true }
    }

    /** Forgets the pages last visited at or after [since], in milliseconds since the epoch. */
    fun clearHistorySince(since: Long) {
        history.removeAll { it.lastVisit >= since }
        saveHistory(forgets = true)
        forgetClosedTabs { it.closed >= since }
    }

    fun mostVisited(count: Int): List<HistoryEntry> {
        // One tile per site, most visited first.
        val seenHosts = HashSet<String>()
        return history.sortedByDescending { it.visitCount }
            .filter { seenHosts.add(hostOf(it.url)) }
            .take(count)
    }

    // --- Recently closed tabs ---

    fun recordClosedTab(url: String, title: String, tabId: Long) {
        if (!isRecordable(url))
            return
        // A page closed again moves to the top rather than showing twice.
        closedTabs.removeAll { it.url == url }
        closedTabs.add(0, ClosedTabEntry(url, title, System.currentTimeMillis(), tabId))
        while (closedTabs.size > MAX_CLOSED_TABS)
            closedTabs.removeAt(closedTabs.lastIndex)
        saveClosedTabs()
    }

    /** Forgets the tabs that came back, by undoing their closing or reopening them from the list. */
    fun forgetClosedTabs(predicate: (ClosedTabEntry) -> Boolean) {
        if (closedTabs.removeAll(predicate))
            saveClosedTabs(forgets = true)
    }

    private fun saveClosedTabs(forgets: Boolean = false) {
        closedTabsFile.save(forgets, closedTabs.map { JSONObject().put("url", it.url).put("title", it.title).put("closed", it.closed).put("tabId", it.tabId) })
    }

    /** Saves a list, whose old one mustn't stay behind if the user had something in it forgotten. */
    private fun JsonFile.save(forgets: Boolean, records: List<JSONObject>) = if (forgets) writeWithout(records) else write(records)

    private fun saveHistory(forgets: Boolean = false) {
        historyFile.save(forgets, history.map { JSONObject().put("url", it.url).put("title", it.title).put("lastVisit", it.lastVisit).put("visitCount", it.visitCount) })
    }

    // --- Bookmarks ---

    fun isBookmarked(url: String) = bookmarks.any { it.url == url }

    fun toggleBookmark(url: String, title: String): Boolean {
        val existing = bookmarks.find { it.url == url }
        if (existing != null)
            bookmarks.remove(existing)
        else
            bookmarks.add(0, Bookmark(url, title, System.currentTimeMillis()))
        saveBookmarks()
        return existing == null
    }

    /** Adds those of [added] whose address has no bookmark yet after the others, and returns how many. */
    fun addBookmarks(added: List<Bookmark>): Int {
        val known = bookmarks.mapTo(HashSet()) { it.url }
        val new = added.filter { known.add(it.url) }
        if (new.isNotEmpty()) {
            bookmarks.addAll(new)
            saveBookmarks()
        }
        return new.size
    }

    fun removeBookmark(bookmark: Bookmark) {
        bookmarks.remove(bookmark)
        saveBookmarks()
    }

    fun changeBookmark(bookmark: Bookmark, title: String, url: String) {
        val index = bookmarks.indexOf(bookmark)
        if (index < 0)
            return
        bookmarks[index] = bookmark.copy(title = title, url = url)
        saveBookmarks()
    }

    fun moveBookmark(from: Int, to: Int) {
        bookmarks.add(to, bookmarks.removeAt(from))
        saveBookmarks()
    }

    private fun saveBookmarks() {
        bookmarksFile.write(bookmarks.map { JSONObject().put("url", it.url).put("title", it.title).put("added", it.added) })
    }

    // --- Suggestions ---

    data class Suggestion(val title: String, val url: String, val isBookmark: Boolean)

    fun suggestions(query: String, limit: Int): List<Suggestion> {
        val q = query.trim().lowercase()
        if (q.isEmpty())
            return emptyList()
        fun matches(url: String, title: String) = stripScheme(url).lowercase().contains(q) || title.lowercase().contains(q)
        val results = LinkedHashMap<String, Suggestion>()
        bookmarks.filter { matches(it.url, it.title) }.forEach { results.putIfAbsent(it.url, Suggestion(it.title, it.url, true)) }
        history.filter { matches(it.url, it.title) }
            .sortedWith(compareByDescending<HistoryEntry> { stripScheme(it.url).lowercase().startsWith(q) || hostOf(it.url).startsWith(q) }.thenByDescending { it.visitCount })
            .forEach { results.putIfAbsent(it.url, Suggestion(it.title, it.url, false)) }
        return results.values.take(limit)
    }

    // --- Open tabs ---

    data class SavedTab(val url: String, val title: String, val webAppId: String? = null, val groupId: Long? = null)

    data class SavedTabGroup(val id: Long, val name: String, val color: Int)

    fun saveTabs(tabs: List<SavedTab>, activeIndex: Int, groups: List<SavedTabGroup>) {
        tabsFile.write(tabs.map { tab ->
            JSONObject().put("url", tab.url).put("title", tab.title).apply {
                tab.webAppId?.let { put("webApp", it) }
                tab.groupId?.let { put("group", it) }
            }
        })
        tabGroupsFile.write(groups.map { JSONObject().put("id", it.id).put("name", it.name).put("color", it.color) })
        prefs.edit().putInt("activeTab", activeIndex).apply()
    }

    fun loadTabs(): Pair<List<SavedTab>, Int> {
        val tabs = tabsFile.read {
            SavedTab(it.getString("url"), it.optString("title"), it.optString("webApp").ifEmpty { null }, if (it.has("group")) it.optLong("group") else null)
        }
        return Pair(tabs, prefs.getInt("activeTab", 0))
    }

    fun loadTabGroups(): List<SavedTabGroup> =
        tabGroupsFile.read { SavedTabGroup(it.getLong("id"), it.optString("name"), it.optInt("color")) }

    companion object {
        private const val MAX_HISTORY = 2000
        private const val MAX_CLOSED_TABS = 25
        private const val KEY_CPU_PAINTING = "cpuPainting"

        /** The theme setting, for before the store exists: [theme]'s value, from the same preferences. */
        fun themeOf(context: Context) = context.getSharedPreferences("browser", Context.MODE_PRIVATE).getInt("theme", 0)

        fun isRecordable(url: String) = url.startsWith("http://") || url.startsWith("https://")

        fun stripScheme(url: String) = url.removePrefix("https://").removePrefix("http://").removePrefix("www.").removeSuffix("/")

        /** The origin of a web page's address, written the way the engine writes origins. */
        fun originOf(url: String): String? {
            val uri = android.net.Uri.parse(url)
            val scheme = uri.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
            val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val port = uri.port.takeIf { it != -1 && it != (if (scheme == "https") 443 else 80) }
            return "$scheme://$host${port?.let { ":$it" } ?: ""}"
        }

        fun hostOf(url: String): String = try {
            android.net.Uri.parse(url).host?.removePrefix("www.") ?: url
        } catch (e: Exception) {
            url
        }
    }
}
