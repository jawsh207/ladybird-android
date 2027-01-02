/**
 * Copyright (c) 2025, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

/**
 * The browser's downloads, in the public Downloads folder. The Hub downloads files, and [importFile] moves them there.
 * What data: URLs hold is written there straight away. Versions before had Android's DownloadManager download links, and
 * their files are still in the list.
 */
class Downloads(private val context: Context) {
    data class Entry(
        /** DownloadManager id, or -1 for a file that the browser wrote. */
        val id: Long,
        val fileName: String,
        val url: String,
        val mimeType: String,
        val started: Long,
        /** For files written directly: their content:// URI. */
        val contentUri: String? = null,
        /** Downloads of incognito tabs are forgotten when the browser closes. Their files stay. */
        val isPrivate: Boolean = false,
    )

    enum class State { Pending, Running, Paused, Done, Failed }

    data class Status(val state: State, val bytesSoFar: Long, val totalBytes: Long)

    private val manager = context.getSystemService(DownloadManager::class.java)
    private val file = JsonFile(File(context.filesDir, "downloads.json"))
    private val unfinishedImports = unfinishedImports(context)
    val entries = mutableListOf<Entry>()

    init {
        file.read { Entry(it.getLong("id"), it.getString("fileName"), it.getString("url"), it.optString("mimeType"), it.optLong("started"), it.optString("contentUri").ifEmpty { null }) }
            .let(entries::addAll)
    }

    /** Writes what a data: address holds into the Downloads folder, or throws with a message suitable for the user. */
    fun saveDataUrl(url: String, isPrivate: Boolean): Entry {
        // data:[<mediatype>][;base64],<data>
        val comma = url.indexOf(',')
        require(comma > 0) { "This data: URL is malformed" }
        val header = url.substring(5, comma)
        val payload = percentDecode(url.substring(comma + 1))
        val bytes = if (header.endsWith(";base64", ignoreCase = true)) Base64.decode(payload, Base64.DEFAULT) else payload

        val name = fileNameForDataUrl(url)
        val type = mimeTypeOfDataUrl(url)
        val uri = createFile(name, type) { it.write(bytes) }
        val entry = Entry(-1, name, "data:", type, System.currentTimeMillis(), uri.toString(), isPrivate)
        add(entry)
        return entry
    }

    fun entryFor(downloadId: Long) = entries.find { it.id == downloadId && it.id >= 0 }

    fun status(entry: Entry): Status? {
        if (entry.id < 0)
            return Status(State.Done, 0, 0)
        manager.query(DownloadManager.Query().setFilterById(entry.id)).use { cursor ->
            if (!cursor.moveToFirst())
                return null
            val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val soFar = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val state = when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> State.Done
                DownloadManager.STATUS_FAILED -> State.Failed
                DownloadManager.STATUS_PAUSED -> State.Paused
                DownloadManager.STATUS_RUNNING -> State.Running
                else -> State.Pending
            }
            return Status(state, soFar, total)
        }
    }

    /** Drops entries whose file was removed outside the browser (for example in the Files app). */
    fun prune() {
        val before = entries.size
        entries.removeAll { it.id >= 0 && status(it) == null }
        if (entries.size != before)
            save()
    }

    fun intentToOpen(entry: Entry): Intent? {
        val uri = (if (entry.id >= 0) manager.getUriForDownloadedFile(entry.id) else entry.contentUri?.let(Uri::parse)) ?: return null
        val type = (if (entry.id >= 0) manager.getMimeTypeForDownloadedFile(entry.id) else null) ?: entry.mimeType.ifEmpty { "*/*" }
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, type)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Opens a finished download in an app that can show it. Returns false if none can. */
    fun open(entry: Entry): Boolean {
        val intent = intentToOpen(entry) ?: return false
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    /** Removes the entry and deletes its file. */
    fun delete(entry: Entry) {
        deleteFile(entry)
        entries.remove(entry)
        save()
    }

    /** Removes every entry and deletes their files, stopping the downloads that haven't finished. */
    fun deleteAll() {
        entries.forEach { deleteFile(it) }
        entries.clear()
        save()
    }

    private fun deleteFile(entry: Entry) {
        if (entry.id >= 0)
            runCatching { manager.remove(entry.id) }
        else
            entry.contentUri?.let { runCatching { context.contentResolver.delete(Uri.parse(it), null, null) } }
    }

    /** Has [importFile] still to move this file that the Hub downloaded, even if the app ends before it did. */
    fun startImport(source: File, url: String, isPrivate: Boolean) =
        UnfinishedImports.Import(source, url, isPrivate).also(unfinishedImports::add)

    /** The files that [importFile] was still moving when the app last ended. Only the first call returns them. */
    fun takeImportsLeftByLastRun(): List<UnfinishedImports.Import> = unfinishedImports.takeLeftByLastRun()

    /**
     * Moves a file that the Hub downloaded into the public Downloads folder, and returns its entry for [add]. This takes a
     * while for a large file, so call it off the main thread.
     */
    fun importFile(import: UnfinishedImports.Import): Entry {
        try {
            val source = import.source
            val name = sanitize(source.name)
            val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(source.extension.lowercase()) ?: ""
            // The app may have ended after it copied some of the file, or all of it.
            val lastCopy = import.contentUri?.let(Uri::parse)
            val uri = if (lastCopy != null && isComplete(lastCopy)) {
                lastCopy
            } else {
                lastCopy?.let { runCatching { context.contentResolver.delete(it, null, null) } }
                createFile(name, type, { unfinishedImports.setContentUri(import, it.toString()) }) { output ->
                    source.inputStream().use { it.copyTo(output) }
                }
            }
            source.delete()
            return Entry(-1, name, import.url, type, System.currentTimeMillis(), uri.toString(), import.isPrivate)
        } finally {
            unfinishedImports.remove(import)
        }
    }

    /** Records a file that [importFile] moved. */
    fun add(entry: Entry) {
        entries.add(0, entry)
        save()
    }

    private fun isComplete(uri: Uri) = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.Downloads.IS_PENDING), null, null, null)?.use { it.moveToFirst() && it.getInt(0) == 0 }
    }.getOrNull() ?: false

    /** Writes a file into the public Downloads folder, where others see it once it's complete. */
    private fun createFile(name: String, type: String, onCreated: (Uri) -> Unit = {}, write: (OutputStream) -> Unit): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            if (type.isNotEmpty())
                put(MediaStore.Downloads.MIME_TYPE, type)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error(context.getString(R.string.file_create_failed))
        try {
            onCreated(uri)
            resolver.openOutputStream(uri)?.use(write) ?: error(context.getString(R.string.file_write_failed))
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            // Half a file would only take up the space that there may be too little of.
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return uri
    }

    private fun save() {
        file.write(entries.filter { !it.isPrivate }.take(MAX_ENTRIES).map {
            JSONObject().put("id", it.id).put("fileName", it.fileName).put("url", it.url).put("mimeType", it.mimeType)
                .put("started", it.started).put("contentUri", it.contentUri ?: "")
        })
    }

    companion object {
        private const val MAX_ENTRIES = 200

        private var unfinishedImports: UnfinishedImports? = null

        @Synchronized
        private fun unfinishedImports(context: Context) = unfinishedImports
            ?: UnfinishedImports(File(context.filesDir, UNFINISHED_IMPORTS_FILE)).also { unfinishedImports = it }

        internal const val UNFINISHED_IMPORTS_FILE = "unfinished-imports.json"

        /** The name that [saveDataUrl] gives the file. */
        fun fileNameForDataUrl(url: String): String {
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeTypeOfDataUrl(url))
            return "download" + (extension?.let { ".$it" } ?: "")
        }

        private fun mimeTypeOfDataUrl(url: String) = url.substring(5).substringBefore(',').substringBefore(';').ifEmpty { "text/plain" }

        /** Whether opening the file can install an app: the kinds that Android's installer and app stores open. */
        fun installsApp(fileName: String, mimeType: String) =
            mimeType.equals("application/vnd.android.package-archive", ignoreCase = true) ||
                fileName.substringAfterLast('.', "").lowercase() in setOf("apk", "apks", "apkm", "xapk", "aab")

        /** The bytes that a part of an address stands for, which needn't be text. A "%" without two digits is itself. */
        fun percentDecode(text: String): ByteArray {
            val bytes = text.toByteArray()
            val decoded = ByteArrayOutputStream(bytes.size)
            var i = 0
            while (i < bytes.size) {
                val high = if (bytes[i] == '%'.code.toByte() && i + 2 < bytes.size) Character.digit(bytes[i + 1].toInt(), 16) else -1
                val low = if (high >= 0) Character.digit(bytes[i + 2].toInt(), 16) else -1
                if (low >= 0) {
                    decoded.write(high * 16 + low)
                    i += 3
                } else {
                    decoded.write(bytes[i].toInt())
                    i++
                }
            }
            return decoded.toByteArray()
        }

        private fun sanitize(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "_").trim().ifEmpty { "download" }.take(120)

        fun formatBytes(bytes: Long): String = when {
            bytes < 0 -> "?"
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
            bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
            else -> "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))
        }
    }
}
