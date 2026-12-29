/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeasonTest {
    private fun season(date: String, country: String = "NL") = Season.of(LocalDate.parse(date), country)

    @Test
    fun knowsWhenEasterIs() {
        val western = listOf("2024-03-31", "2025-04-20", "2026-04-05", "2027-03-28", "2028-04-16", "2029-04-01", "2030-04-21", "2038-04-25")
        val orthodox = listOf("2024-05-05", "2025-04-20", "2026-04-12", "2027-05-02", "2028-04-16", "2029-04-08", "2030-04-28", "2038-04-25")
        for (easter in western.map(LocalDate::parse))
            assertEquals(easter, Season.westernEaster(easter.year))
        for (easter in orthodox.map(LocalDate::parse))
            assertEquals(easter, Season.orthodoxEaster(easter.year))
    }

    @Test
    fun lastsFromPalmSundayToEasterMonday() {
        assertNull(season("2027-03-20"))
        assertEquals(Season.EASTER, season("2027-03-21"))
        assertEquals(Season.EASTER, season("2027-03-28"))
        assertEquals(Season.EASTER, season("2027-03-29"))
        assertNull(season("2027-03-30"))
    }

    @Test
    fun followsTheEasterOfTheCountry() {
        assertNull(season("2027-03-28", "GR"))
        assertEquals(Season.EASTER, season("2027-05-02", "GR"))
        assertEquals(Season.EASTER, season("2027-05-02", "gr"))
        assertNull(season("2027-05-02"))
        assertEquals(Season.EASTER, season("2027-03-28", ""))
    }

    @Test
    fun christmasLastsUntilEpiphany() {
        assertNull(season("2026-11-30"))
        assertEquals(Season.CHRISTMAS, season("2026-12-01"))
        assertEquals(Season.CHRISTMAS, season("2027-01-06", "GR"))
        assertNull(season("2027-01-07"))
    }
}
