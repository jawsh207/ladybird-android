/**
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashReportsTest {
    @Test
    fun takesAddressesOut() {
        assertEquals("Loading [address] failed", CrashReports.withoutAddresses("Loading https://user:pw@secret.example/path?q=1#x failed"))
        assertEquals("[address] [address] [address]", CrashReports.withoutAddresses("HTTP://A.example data:text/html,hi mailto:me@secret.example"))
        assertEquals("(dat=[address]", CrashReports.withoutAddresses("(dat=content://media/external/file/12)"))
        val stack = "#1 0x2a liblagom-ipc.so (IPC::Transport::wait_until_readable+48)"
        assertEquals(stack, CrashReports.withoutAddresses(stack))
    }

    @Test
    fun takesHostsOut() {
        assertEquals("Unable to resolve [name] at [name]", CrashReports.withoutHosts("Unable to resolve www.secret-site.example at 192.168.1.20"))
        assertEquals("[name]: not found", CrashReports.withoutHosts("παράδειγμα.ελ: not found"))
        assertEquals("CrashReport.cpp:12 libc.so", CrashReports.withoutHosts("CrashReport.cpp:12 libc.so"))
    }

    @Test
    fun keepsOnlyMessagesAboutTheCode() {
        val report = CrashReports.describe(IllegalStateException("typed secret", NullPointerException("null at https://secret.example/")))
        assertFalse(report.contains("secret"))
        assertTrue(report.startsWith("java.lang.IllegalStateException\n  at org.serenityos.ladybird.CrashReportsTest."))
        assertTrue(report.contains("Caused by: java.lang.NullPointerException: null at [address]\n"))
    }

    @Test
    fun readsNativeCrashes() {
        val frame = message(1 to 0x1234L, 4 to "crash()".toByteArray(), 5 to 8L, 6 to "/data/app/x/libladybird.so".toByteArray(), 8 to "abcd".toByteArray())
        val other = message(1 to 7L, 2 to message(2 to "other".toByteArray()))
        val crashed = message(1 to 300L, 2 to message(2 to "main".toByteArray(), 4 to frame))
        val signal = message(1 to 11L, 2 to "SIGSEGV".toByteArray(), 3 to 1L, 4 to "SEGV_MAPERR".toByteArray())
        val tombstone = message(6 to 300L, 10 to signal, 16 to other, 16 to crashed, 18 to "log with a secret".toByteArray())
        assertEquals("Signal: 11 (SIGSEGV), code 1 (SEGV_MAPERR)\nThread: main\n#0 0x1234 libladybird.so (crash()+8) abcd\n", Tombstone.describe(tombstone, 10))
        assertEquals(null, Tombstone.describe(ByteArray(0), 10))
    }

    @Test
    fun fillsInAnIssue() {
        fun body(address: String) = java.net.URLDecoder.decode(address.substringAfter("&body="), "UTF-8")
        val report = "Vedalia crash report\n\nWhat: a page crashed\nA & B + C #1 50%\n"
        val address = CrashReports.issueAddress(report)
        assertTrue(address.startsWith("https://github.com/kleops9/ladybird-android/issues/new?title=Crash%20report%3A%20a%20page%20crashed&body="))
        assertEquals("What I was doing: \n\n```\n${report.trimEnd()}\n```\n", body(address))

        val long = CrashReports.issueAddress(report + "#0 0x1234 (a::b)\n".repeat(2000))
        assertTrue(java.net.URLEncoder.encode(long, "UTF-8").length in 7000..8000)
        assertTrue(body(long).endsWith("(a::b)\n[The rest didn't fit]\n```\n"))
    }

    private fun message(vararg fields: Pair<Int, Any>) = ByteArrayOutputStream().apply {
        fun varint(number: Long) {
            var rest = number
            while (rest > 0x7f) {
                write((rest and 0x7f or 0x80).toInt())
                rest = rest ushr 7
            }
            write(rest.toInt())
        }
        for ((field, value) in fields) {
            if (value is ByteArray) {
                varint(field * 8L + 2)
                varint(value.size.toLong())
                write(value)
            } else {
                varint(field * 8L)
                varint(value as Long)
            }
        }
    }.toByteArray()
}
