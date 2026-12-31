/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import java.io.File
import org.json.JSONObject

/**
 * The finished downloads that are being copied into the public Downloads folder. They're kept in a file, so that the next
 * start of the app goes on with those that it didn't get to finish. There must be one of these per process.
 */
class UnfinishedImports(file: File) {
    /** [contentUri] is that of the copy, once there is one. The [url] of a private download is only kept in memory. */
    class Import(val source: File, val url: String, val isPrivate: Boolean, var contentUri: String? = null)

    private val file = JsonFile(file)
    private val imports = mutableListOf<Import>()
    private var leftByLastRun: List<Import>

    init {
        leftByLastRun = this.file.read {
            Import(File(it.getString("source")), it.getString("url"), it.getBoolean("isPrivate"), it.optString("contentUri").ifEmpty { null })
        }
        imports.addAll(leftByLastRun)
    }

    /** What the app was still copying when it last ended. Only the first call returns it. */
    @Synchronized
    fun takeLeftByLastRun(): List<Import> = leftByLastRun.also { leftByLastRun = emptyList() }

    @Synchronized
    fun add(import: Import) {
        imports.add(import)
        save()
    }

    @Synchronized
    fun setContentUri(import: Import, contentUri: String?) {
        import.contentUri = contentUri
        save()
    }

    @Synchronized
    fun remove(import: Import) {
        imports.remove(import)
        save()
    }

    private fun save() {
        file.write(imports.map {
            JSONObject().put("source", it.source.path).put("url", if (it.isPrivate) "" else it.url).put("isPrivate", it.isPrivate)
                .put("contentUri", it.contentUri ?: "")
        })
    }
}
