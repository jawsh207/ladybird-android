/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadsTest {
    @Test
    fun decodesTheBytesOfDataAddresses() {
        assertArrayEquals(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 0, 0xff.toByte()), Downloads.percentDecode("%89P%00%fF"))
        assertEquals("a+b c Grüße 🐞", Downloads.percentDecode("a+b%20c Gr%C3%BC%C3%9Fe 🐞").decodeToString())
        assertEquals("100% %zz %4", Downloads.percentDecode("100% %zz %4").decodeToString())
        assertEquals("", Downloads.percentDecode("").decodeToString())
        assertEquals("A", Downloads.percentDecode("%41").decodeToString())
    }
}
