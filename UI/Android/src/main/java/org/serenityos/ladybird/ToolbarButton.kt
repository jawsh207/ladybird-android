/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

/**
 * What a button between the address and the tab switcher's button does. The user chooses up to two of them in the
 * settings, which keep them by their [key].
 */
enum class ToolbarButton(val key: String, val label: Int, val icon: Int) {
    NONE("none", R.string.address_bar_no_button, 0),
    NEW_TAB("newTab", R.string.new_tab, R.drawable.ic_add),
    NEW_INCOGNITO_TAB("newIncognitoTab", R.string.new_incognito_tab, R.drawable.ic_incognito),
    BACK("back", R.string.back, R.drawable.ic_arrow_back),
    FORWARD("forward", R.string.forward, R.drawable.ic_arrow_forward),
    RELOAD("reload", R.string.reload, R.drawable.ic_refresh),
    SHARE("share", R.string.share_selection, R.drawable.ic_share),
    FIND_IN_PAGE("findInPage", R.string.find_in_page, R.drawable.ic_find_in_page),
    READER_VIEW("readerView", R.string.reader_view, R.drawable.ic_list),
    BOOKMARKS("bookmarks", R.string.bookmarks, R.drawable.ic_star_border),
    HISTORY("history", R.string.history, R.drawable.ic_history),
    DOWNLOADS("downloads", R.string.downloads, R.drawable.ic_download);

    companion object {
        fun of(key: String?) = entries.find { it.key == key }
    }
}
