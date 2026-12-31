/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.serenityos.ladybird.UnfinishedImports.Import

class UnfinishedImportsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file get() = File(folder.root, "imports.json")

    /** What the next run of the app finds. */
    private fun leftOver() = UnfinishedImports(file).takeLeftByLastRun().map { listOf(it.source.name, it.url, it.isPrivate, it.contentUri) }

    @Test
    fun keepsWhatTheAppDidNotFinish() {
        val imports = UnfinishedImports(file)
        assertTrue(imports.takeLeftByLastRun().isEmpty())
        val finished = Import(File("/a.zip"), "https://a.example/", false).also(imports::add)
        val half = Import(File("/b.zip"), "https://b.example/", false).also(imports::add)
        imports.add(Import(File("/c.zip"), "https://c.example/", true))
        imports.setContentUri(half, "content://media/1")
        imports.remove(finished)
        assertEquals(listOf(listOf("b.zip", "https://b.example/", false, "content://media/1"), listOf("c.zip", "", true, null)), leftOver())
        assertFalse("The address of a private download is in the file", file.readText().contains("c.example"))
    }

    @Test
    fun keepsWhatIsLeftUntilItIsDone() {
        UnfinishedImports(file).add(Import(File("/a.zip"), "https://a.example/", false))
        val imports = UnfinishedImports(file)
        val left = imports.takeLeftByLastRun().single()
        assertTrue("The second activity would copy it again", imports.takeLeftByLastRun().isEmpty())
        // The app may end again before it's done with it.
        imports.add(Import(File("/b.zip"), "https://b.example/", false))
        assertEquals(listOf("a.zip", "b.zip"), leftOver().map { it.first() })
        imports.remove(left)
        assertEquals(listOf("b.zip"), leftOver().map { it.first() })
    }
}
