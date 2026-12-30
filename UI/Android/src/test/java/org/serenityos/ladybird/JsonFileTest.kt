/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JsonFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun file(name: String) = File(folder.root, name)

    private fun urlsIn(file: JsonFile) = file.read { it.getString("url") }

    private fun records(vararg urls: String) = urls.map { JSONObject().put("url", it) }

    @Test
    fun keepsRecords() {
        val file = JsonFile(file("list.json"))
        assertEquals(emptyList<String>(), urlsIn(file))
        assertTrue(file.write(records("https://a.example/", "https://b.example/Ω")))
        assertTrue(file.write(records("https://b.example/Ω", "https://c.example/")))
        assertEquals(listOf("https://b.example/Ω", "https://c.example/"), urlsIn(JsonFile(file("list.json"))))
        assertEquals(listOf("list.json"), folder.root.list()!!.toList())
    }

    @Test
    fun keepsTheLastListWhenTheNextCannotBeWritten() {
        val file = JsonFile(file("list.json"))
        assertTrue(file.write(records("https://a.example/")))
        // In the way of the new list, as a full disk would be.
        val obstacle = file("list.json.tmp").apply { mkdir() }
        File(obstacle, "x").writeText("")
        assertFalse(file.write(records("https://b.example/")))
        assertEquals(listOf("https://a.example/"), urlsIn(file))
        assertFalse(JsonFile(file("missing/list.json")).write(records("https://b.example/")))
    }

    @Test
    fun forgetsTheLastListWhenItHasWhatTheUserTookOut() {
        val file = JsonFile(file("history.json"))
        assertTrue(file.write(records("https://a.example/", "https://b.example/")))
        assertTrue(file.writeWithout(records("https://b.example/")))
        assertEquals(listOf("https://b.example/"), urlsIn(file))
        val obstacle = file("history.json.tmp").apply { mkdir() }
        File(obstacle, "x").writeText("")
        assertFalse(file.writeWithout(emptyList()))
        assertEquals(emptyList<String>(), urlsIn(file))
    }

    @Test
    fun leavesOutRecordsThatCannotBeRead() {
        file("list.json").writeText("""[{"url": "https://a.example/"}, {"title": "No address"}, 5, null, {"url": "https://b.example/"}]""")
        assertEquals(listOf("https://a.example/", "https://b.example/"), urlsIn(JsonFile(file("list.json"))))
    }

    @Test
    fun setsAsideADamagedFileThatIsPrecious() {
        val damaged = """[{"url": "https://a.exam"""
        file("list.json").writeText(damaged)
        val file = JsonFile(file("list.json"), isPrecious = true)
        assertEquals(emptyList<String>(), urlsIn(file))
        assertTrue(file.write(records("https://b.example/")))
        assertEquals(damaged, file("list.json.damaged").readText())
        assertEquals(listOf("https://b.example/"), urlsIn(file))

        // Others hold what the user visited, which mustn't stay behind once the user clears it.
        file("history.json").writeText(damaged)
        assertEquals(emptyList<String>(), urlsIn(JsonFile(file("history.json"))))
        assertFalse(file("history.json.damaged").exists())
    }
}
