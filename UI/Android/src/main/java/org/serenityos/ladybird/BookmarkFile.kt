/**
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

/**
 * The HTML file that browsers export their bookmarks to and import them from, which began with Netscape: a list of links
 * in nested folders. The app has no folders, so it writes none and takes the links out of those of other browsers.
 */
object BookmarkFile {
    fun write(bookmarks: List<Bookmark>): String = buildString {
        append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
        append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
        append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n")
        for (bookmark in bookmarks)
            append("    <DT><A HREF=\"${escape(bookmark.url)}\" ADD_DATE=\"${bookmark.added / 1000}\">${escape(bookmark.title)}</A>\n")
        append("</DL><p>\n")
    }

    /**
     * The web pages among the bookmarks of [html], in its order and each address once, or null if it's no file of
     * bookmarks. [now] is when those without a date were added.
     */
    fun read(html: String, now: Long): List<Bookmark>? {
        // Any other page has links as well, which aren't bookmarks.
        if (!html.contains("NETSCAPE-Bookmark-file", ignoreCase = true) && !html.contains("<DT>", ignoreCase = true))
            return null
        val bookmarks = LinkedHashMap<String, Bookmark>()
        for (link in LINK.findAll(html)) {
            val attributes = ATTRIBUTE.findAll(link.groupValues[1]).associate { it.groupValues[1].lowercase() to unescape(it.groupValues[2].ifEmpty { it.groupValues[3] }) }
            // Some browsers list their own pages and scripts too.
            val url = attributes["href"]?.trim()?.takeIf { BrowserStore.isRecordable(it) } ?: continue
            val title = unescape(link.groupValues[2]).replace(WHITESPACE, " ").trim()
            bookmarks.putIfAbsent(url, Bookmark(url, title, attributes["add_date"]?.toLongOrNull()?.let { toMilliseconds(it) } ?: now))
        }
        return bookmarks.values.toList()
    }

    /** Dates are in seconds, but some programs write milliseconds or microseconds. */
    private fun toMilliseconds(date: Long): Long? = when {
        date <= 0 -> null
        date < 100_000_000_000 -> date * 1000
        date < 100_000_000_000_000 -> date
        else -> date / 1000
    }

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun unescape(text: String) = ENTITY.replace(text) { entity ->
        val name = entity.groupValues[1]
        val codePoint = when {
            name.startsWith("#x", ignoreCase = true) -> name.drop(2).toIntOrNull(16)
            name.startsWith("#") -> name.drop(1).toIntOrNull()
            else -> NAMED_ENTITIES[name]
        }
        if (codePoint != null && Character.isValidCodePoint(codePoint)) String(Character.toChars(codePoint)) else entity.value
    }

    // The quoted values are taken whole: an icon is often among them, as a data URL of many thousands of characters.
    private val LINK = Regex("""<a\s((?:[^>"']++|"[^"]*+"|'[^']*+')*+)>([^<]*+)""", RegexOption.IGNORE_CASE)
    private val ATTRIBUTE = Regex("""([a-z_-]++)\s*+=\s*+(?:"([^"]*+)"|'([^']*+)')""", RegexOption.IGNORE_CASE)
    private val ENTITY = Regex("&(#x[0-9a-f]{1,6}|#[0-9]{1,7}|[a-z]{2,5});", RegexOption.IGNORE_CASE)
    private val WHITESPACE = Regex("\\s+")
    private val NAMED_ENTITIES = mapOf("amp" to '&'.code, "lt" to '<'.code, "gt" to '>'.code, "quot" to '"'.code, "apos" to '\''.code, "nbsp" to 0xA0)
}
