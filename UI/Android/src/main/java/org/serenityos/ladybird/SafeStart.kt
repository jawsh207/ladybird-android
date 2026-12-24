/**
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.content.Context
import java.io.File

/**
 * After two starts in a row that failed, the crash report's screen offers to start without the GPU, whose driver is what
 * differs most between phones. That stays so, as the setting for it says, if the app starts then. If it doesn't, the GPU
 * wasn't the cause: the setting goes back, and only the report is left to offer.
 */
object SafeStart {
    const val NONE = 0
    const val TRYING = 1
    const val DID_NOT_HELP = 2

    private const val FAILED_STARTS = 2

    /** The report has a process of its own, and preferences don't reach another one that has read them already. */
    private fun request(context: Context) = File(context.noBackupFilesDir, "safe-start")

    /** The user chose the safe start, for the browser's process to find as it starts. */
    fun choose(context: Context) {
        runCatching { request(context).writeText("") }
    }

    /** Called as the app starts, before the engine reads the setting. */
    fun apply(context: Context, store: BrowserStore) {
        if (!request(context).delete())
            return
        store.safeStart = TRYING
        store.cpuPainting = true
    }

    fun onFailedStart(store: BrowserStore) {
        ++store.failedStarts
        if (store.safeStart == TRYING) {
            store.safeStart = DID_NOT_HELP
            store.cpuPainting = false
        }
    }

    fun onStarted(store: BrowserStore) {
        store.failedStarts = 0
        store.safeStart = NONE
    }

    fun isOffered(store: BrowserStore) =
        store.failedStarts >= FAILED_STARTS && store.safeStart == NONE && !store.cpuPainting
}
