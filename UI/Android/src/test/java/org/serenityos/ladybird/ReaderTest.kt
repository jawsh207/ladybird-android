/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ReaderTest {
    @Test
    fun quotesForAScript() {
        for (text in listOf("", "Grüße \"🐞\"\n\\", "</script>", "<!-- <script>", "a < b", "\\<")) {
            val quoted = Reader.quote(text)
            assertFalse(quoted, quoted.contains('<'))
            assertEquals(text, JSONTokener(quoted).nextValue())
        }
    }
}
