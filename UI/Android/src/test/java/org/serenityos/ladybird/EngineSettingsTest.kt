/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EngineSettingsTest {
    private fun parse(text: String) = EngineSettings.DnsServer.parse(text, dnssec = false)

    private fun server(address: String, port: Int, overTls: Boolean) = EngineSettings.DnsServer(address, port, overTls, dnssec = false)

    @Test
    fun readsDnsServers() {
        assertEquals(server("1.1.1.1", 853, true), parse(" 1.1.1.1 "))
        assertEquals(server("1.1.1.1", 853, true), parse("1.1.1.1:853"))
        assertEquals(server("192.168.0.1", 53, false), parse("192.168.0.1:53"))
        assertEquals(server("dns.example.org", 853, true), parse("dns.example.org"))
        assertEquals(server("2606:4700:4700::1111", 853, true), parse("2606:4700:4700::1111"))
        assertEquals(server("2606:4700:4700::1111", 853, true), parse("[2606:4700:4700::1111]"))
        assertEquals(server("fd00::1", 53, false), parse("[fd00::1]:53"))
    }

    @Test
    fun showsDnsServersAsItReadsThem() {
        for (address in listOf("1.1.1.1:853", "192.168.0.1:53", "[2606:4700:4700::1111]:853", "[fd00::1]:53"))
            assertEquals(address, parse(address)!!.address)
    }

    @Test
    fun refusesWhatIsNoDnsServer() {
        for (text in listOf("", " ", ":53", "1.1.1.1:", "1.1.1.1:0", "1.1.1.1:65536", "1.1.1.1:dns", "[fd00::1", "[fd00::1]53", "[]:53", "https://dns.example.org", "a b"))
            assertNull(text, parse(text))
    }
}
