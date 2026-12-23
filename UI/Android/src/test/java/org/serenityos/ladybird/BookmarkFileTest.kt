/**
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookmarkFileTest {
    private val now = 1_800_000_000_000

    @Test
    fun readsWhatItWrites() {
        val bookmarks = listOf(
            Bookmark("https://example.com/?a=1&b=\"2\"&lt;=3", "Fish & <chips> \"to go\" &amp;", 1_700_000_000_000),
            Bookmark("http://example.org/", "Ελληνικά 日本語 😀", 1_600_000_000_000),
            Bookmark("https://example.net/", "", 1_500_000_000_000),
        )
        assertEquals(bookmarks, BookmarkFile.read(BookmarkFile.write(bookmarks), now))
        assertEquals(emptyList<Bookmark>(), BookmarkFile.read(BookmarkFile.write(emptyList()), now))
    }

    @Test
    fun readsTheFoldersOfOtherBrowsers() {
        val icon = "data:image/png;base64," + "A".repeat(200_000)
        val html = """
            <!DOCTYPE NETSCAPE-Bookmark-file-1>
            <DL><p>
                <DT><H3 ADD_DATE="1700000000" PERSONAL_TOOLBAR_FOLDER="true">Bookmarks bar</H3>
                <DL><p>
                    <DT><A HREF="https://a.example/" ADD_DATE="1700000001" ICON="$icon">It&#39;s
                        A</A>
                    <DT><H3>Nested</H3>
                    <DL><p>
                        <dt><a add_date='1700000002000' href='https://b.example/?x=1&amp;y=2'>B &#x1F600;</a>
                        <DD>A description
                    </DL><p>
                </DL><p>
                <DT><A HREF="https://a.example/" ADD_DATE="1700000003">A again</A>
                <DT><A HREF="place:sort=8">Most visited</A>
                <DT><A HREF="javascript:alert(1)">Script</A>
                <DT><A HREF="https://c.example/">C</A>
            </DL><p>
        """.trimIndent()
        assertEquals(
            listOf(
                Bookmark("https://a.example/", "It's A", 1_700_000_001_000),
                Bookmark("https://b.example/?x=1&y=2", "B 😀", 1_700_000_002_000),
                Bookmark("https://c.example/", "C", now),
            ),
            BookmarkFile.read(html, now),
        )
    }

    @Test
    fun refusesOtherPages() {
        assertNull(BookmarkFile.read("<!DOCTYPE html><a href=\"https://example.com/\">A link</a>", now))
        assertNull(BookmarkFile.read("", now))
    }

    @Test
    fun readsThousands() {
        val bookmarks = List(20_000) { Bookmark("https://example.com/$it", "Page $it", 1_700_000_000_000) }
        assertEquals(bookmarks, BookmarkFile.read(BookmarkFile.write(bookmarks), now))
    }
}
