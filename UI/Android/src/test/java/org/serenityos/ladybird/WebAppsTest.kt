/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAppsTest {
    @Test
    fun tellsAppsApart() {
        val first = "https://app.example.com/"
        val second = "https://evil.example/ywvmyzt"
        // Java's hash, which used to name them, is the same for both.
        assertEquals(first.hashCode(), second.hashCode())
        assertNotEquals(WebApps.keyOf(first), WebApps.keyOf(second))
        assertEquals(WebApps.keyOf(first), WebApps.keyOf(first))
        assertTrue(WebApps.keyOf(first).matches(Regex("[0-9a-f]{64}")))
    }
}
