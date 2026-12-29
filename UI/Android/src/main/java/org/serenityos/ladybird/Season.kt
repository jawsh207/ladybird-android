/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import java.time.LocalDate
import java.time.Month

/** The times of the year when the tab counter wears something. */
enum class Season {
    /** From the first of December until Epiphany. */
    CHRISTMAS,

    /** From Palm Sunday until Easter Monday. */
    EASTER;

    companion object {
        /** Countries where most people, or the public holidays, follow the Orthodox Easter. */
        private val ORTHODOX_COUNTRIES = setOf(
            "BG", "BY", "CY", "ER", "ET", "GE", "GR", "MD", "ME", "MK", "RO", "RS", "RU", "UA"
        )

        /** The season on [date] in [country], a two-letter code such as "GR". Without one, Easter is the Western one. */
        fun of(date: LocalDate, country: String): Season? {
            if (date.month == Month.DECEMBER || (date.month == Month.JANUARY && date.dayOfMonth <= 6))
                return CHRISTMAS
            val easter = if (country.uppercase(java.util.Locale.ROOT) in ORTHODOX_COUNTRIES) orthodoxEaster(date.year) else westernEaster(date.year)
            return EASTER.takeIf { date in easter.minusDays(7)..easter.plusDays(1) }
        }

        /** Easter Sunday in the Gregorian calendar, by the "anonymous" algorithm. */
        fun westernEaster(year: Int): LocalDate {
            val a = year % 19
            val b = year / 100
            val c = year % 100
            val g = (8 * b + 13) / 25
            val h = (19 * a + b - b / 4 - g + 15) % 30
            val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
            val m = (a + 11 * h + 22 * l) / 451
            val n = h + l - 7 * m + 114
            return LocalDate.of(year, n / 31, n % 31 + 1)
        }

        /** Orthodox Easter Sunday: Meeus's algorithm gives it in the Julian calendar, which is days behind ours. */
        fun orthodoxEaster(year: Int): LocalDate {
            val d = (19 * (year % 19) + 15) % 30
            val e = (2 * (year % 4) + 4 * (year % 7) - d + 34) % 7
            val n = d + e + 114
            val daysBehind = year / 100 - year / 400 - 2
            return LocalDate.of(year, n / 31, n % 31 + 1).plusDays(daysBehind.toLong())
        }
    }
}
