/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PickedFilesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun takesOnlyFilesOfOtherApps() {
        fun isAccepted(address: String) = PickedFiles.isFromAnotherApp(context, Uri.parse(address))
        assertTrue(isAccepted("content://media/external/file/1"))
        assertTrue(isAccepted("content://10@media/external/file/1"))
        assertFalse(isAccepted(Uri.fromFile(File(context.filesDir, "history.json")).toString()))
        assertFalse(isAccepted("android.resource://${context.packageName}/raw/readability"))
        assertFalse(isAccepted("content://${context.packageName}.files/images/a.png"))
        assertFalse(isAccepted("content://0@${context.packageName}.files/images/a.png"))
        assertFalse(isAccepted("/data/local/tmp/a"))
    }
}
