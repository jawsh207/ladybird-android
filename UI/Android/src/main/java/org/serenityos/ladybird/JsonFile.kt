/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * A list of records in a small JSON file. Neither a full disk nor a damaged file is worth a crash: the file stays as it
 * was if a new list can't be written, and a record that can't be read is left out.
 *
 * A [isPrecious] file has what the user made and can't get back otherwise, such as the bookmarks. It reaches the disk
 * before it replaces the last one, and is set aside if it's damaged, rather than overwritten with the next change.
 */
class JsonFile(private val file: File, private val isPrecious: Boolean = false) {
    /** The records that [parse] makes something of, or none if there is no file or nothing in it can be read. */
    fun <T : Any> read(parse: (JSONObject) -> T?): List<T> {
        if (!file.exists())
            return emptyList()
        val array = try {
            JSONArray(file.readText())
        } catch (e: Exception) {
            Log.w(TAG, "${file.name} is damaged: ${e.javaClass.simpleName}")
            if (isPrecious)
                file.renameTo(File(file.path + ".damaged"))
            return emptyList()
        }
        return (0 until array.length()).mapNotNull { index ->
            runCatching { array.optJSONObject(index)?.let(parse) }.getOrNull()
        }
    }

    /** Replaces the list, and returns whether that worked. */
    fun write(records: List<JSONObject>): Boolean {
        val temporary = File(file.path + ".tmp")
        try {
            temporary.outputStream().use { output ->
                output.write(JSONArray(records).toString().toByteArray())
                if (isPrecious)
                    output.fd.sync()
            }
            if (!temporary.renameTo(file))
                throw IOException("The file can't be replaced")
            return true
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't save ${file.name}: ${e.message}")
            temporary.delete()
            return false
        }
    }

    /**
     * Replaces the list by one that the user took something out of, which mustn't come back: if the new list can't be
     * written, the old one goes, and all that it had with it.
     */
    fun writeWithout(records: List<JSONObject>): Boolean = write(records) || (file.delete() && write(records))

    private companion object {
        const val TAG = "Ladybird"
    }
}
