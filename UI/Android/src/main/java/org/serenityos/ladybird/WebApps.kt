/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest

/** A site installed as an app, from its web app manifest (https://w3c.github.io/manifest/). */
data class WebApp(
    /** The manifest's id, which tells apart the apps of a site. */
    val id: String,
    val name: String,
    val shortName: String,
    val startUrl: String,
    /** The addresses that belong to the app: those of the same origin whose path starts as this one's. */
    val scope: String,
    val themeColor: Int?,
    val backgroundColor: Int?,
) {
    fun isInScope(url: String): Boolean {
        val page = Uri.parse(url)
        val scopeUri = Uri.parse(scope)
        return WebApps.origin(page) == WebApps.origin(scopeUri) && (page.path ?: "/").ifEmpty { "/" }.startsWith(scopeUri.path ?: "/")
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("shortName", shortName)
        .put("startUrl", startUrl)
        .put("scope", scope)
        .apply {
            themeColor?.let { put("themeColor", it) }
            backgroundColor?.let { put("backgroundColor", it) }
        }

    companion object {
        fun fromJson(o: JSONObject): WebApp? = runCatching {
            WebApp(
                o.getString("id"),
                o.getString("name"),
                o.optString("shortName").ifEmpty { o.getString("name") },
                o.getString("startUrl"),
                o.getString("scope"),
                if (o.has("themeColor")) o.getInt("themeColor") else null,
                if (o.has("backgroundColor")) o.getInt("backgroundColor") else null,
            )
        }.getOrNull()
    }
}

/** The apps installed from sites, and their icons, kept in the app's private storage. */
class WebApps(context: Context) {
    private val file = JsonFile(File(context.filesDir, "web-apps.json"), isPrecious = true)
    private val iconDirectory = File(context.filesDir, "web-app-icons")
    private val apps = mutableMapOf<String, WebApp>()

    init {
        file.read(WebApp::fromJson).forEach { apps[it.id] = it }
        // The icons had names that two apps could share.
        for (id in apps.keys) {
            val oldIcon = File(iconDirectory, "%08x.png".format(id.hashCode()))
            if (oldIcon.exists())
                oldIcon.renameTo(iconFile(id))
        }
    }

    operator fun get(id: String): WebApp? = apps[id]

    fun add(app: WebApp, icon: Bitmap?) {
        apps[app.id] = app
        file.write(apps.values.map { it.toJson() })
        if (icon != null) {
            iconDirectory.mkdirs()
            runCatching { iconFile(app.id).outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        }
    }

    /** The icon that Android shows for the app among recent apps. */
    fun icon(id: String): Bitmap? = runCatching { BitmapFactory.decodeFile(iconFile(id).path) }.getOrNull()

    private fun iconFile(id: String) = File(iconDirectory, "${keyOf(id)}.png")

    /** What a manifest says about the app, with its icons still to be fetched. */
    class Manifest(val app: WebApp, val icons: List<Icon>)

    class Icon(val url: String, val size: Int, val isMaskable: Boolean, val isAny: Boolean)

    companion object {
        private const val MAXIMUM_MANIFEST_BYTES = 512 * 1024
        private const val MAXIMUM_ICON_BYTES = 4 * 1024 * 1024
        /** Adaptive icons are 108 dp, of which the launcher shows the middle 72 dp or less. */
        const val ICON_SIZE = 432

        /** A short name for the app with this id. No site can make up an id that has the name of another's. */
        fun keyOf(id: String): String =
            MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }

        /** Whether the page's connection is secure, as only such sites may be installed. The device itself counts. */
        fun isSecure(url: String): Boolean {
            val uri = Uri.parse(url)
            val host = uri.host?.lowercase() ?: return false
            return when (uri.scheme?.lowercase()) {
                "https" -> true
                "http" -> host == "localhost" || host.endsWith(".localhost") || host == "127.0.0.1" || host == "[::1]" || host == "::1"
                else -> false
            }
        }

        fun origin(uri: Uri): String? {
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host?.lowercase() ?: return null
            val port = if (uri.port == -1) (if (scheme == "https") 443 else 80) else uri.port
            return "$scheme://$host:$port"
        }

        private fun resolve(base: String, relative: String): String? = runCatching {
            val url = URL(URL(base), relative)
            if (url.protocol != "http" && url.protocol != "https") null else url.toString()
        }.getOrNull()

        private fun withoutFragment(url: String) = url.substringBefore('#')

        /** The manifest's app, or null if it isn't a JSON object. Follows the steps of "processing a manifest". */
        fun parse(text: String, manifestUrl: String, documentUrl: String): Manifest? {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
            val document = Uri.parse(documentUrl)

            // start_url must be of the document's origin, or the app starts at the document.
            var startUrl = json.optStringOrNull("start_url")?.let { resolve(manifestUrl, it) }
            if (startUrl == null || origin(Uri.parse(startUrl)) != origin(document))
                startUrl = documentUrl
            startUrl = withoutFragment(startUrl)
            val start = Uri.parse(startUrl)

            // The id is of the start's origin; it tells apart several apps of one site.
            var id = json.optStringOrNull("id")?.let { resolve("${start.scheme}://${start.encodedAuthority}/", it) }
            if (id == null || origin(Uri.parse(id)) != origin(start))
                id = startUrl
            id = withoutFragment(id)

            // The scope must hold the start; by default it's the start's directory.
            val defaultScope = "${start.scheme}://${start.encodedAuthority}${(start.encodedPath ?: "/").substringBeforeLast('/', "")}/"
            var scope = json.optStringOrNull("scope")?.let { resolve(manifestUrl, it) }?.let { withoutFragment(it).substringBefore('?') }
            if (scope == null || origin(Uri.parse(scope)) != origin(start) || !(start.path ?: "/").startsWith(Uri.parse(scope).path ?: "/"))
                scope = defaultScope

            val name = json.optStringOrNull("name")?.trim()?.takeIf { it.isNotEmpty() }
            val shortName = json.optStringOrNull("short_name")?.trim()?.takeIf { it.isNotEmpty() }
            val appName = name ?: shortName ?: BrowserStore.hostOf(startUrl)

            val icons = mutableListOf<Icon>()
            json.optJSONArray("icons")?.let { array ->
                for (i in 0 until array.length()) {
                    val icon = array.optJSONObject(i) ?: continue
                    val src = icon.optStringOrNull("src")?.let { resolve(manifestUrl, it) } ?: continue
                    // Android can't draw SVG images.
                    val type = icon.optString("type").lowercase()
                    if (type.contains("svg") || Uri.parse(src).path?.lowercase()?.endsWith(".svg") == true)
                        continue
                    val purposes = icon.optString("purpose").lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.ifEmpty { listOf("any") }
                    val sizes = icon.optString("sizes").lowercase().split(Regex("\\s+")).mapNotNull { size ->
                        if (size == "any") Int.MAX_VALUE else size.split('x').takeIf { it.size == 2 }?.let { (w, h) -> minOf(w.toIntOrNull() ?: 0, h.toIntOrNull() ?: 0) }
                    }
                    icons.add(Icon(src, sizes.maxOrNull() ?: 0, "maskable" in purposes, "any" in purposes))
                }
            }

            val app = WebApp(id, appName, shortName ?: appName, startUrl, scope, parseColor(json.optStringOrNull("theme_color")), parseColor(json.optStringOrNull("background_color")))
            return Manifest(app, icons)
        }

        private fun JSONObject.optStringOrNull(key: String): String? = (opt(key) as? String)

        /** An opaque CSS color: #rgb, #rrggbb, rgb() or a color's name, which is all that manifests use. */
        fun parseColor(value: String?): Int? {
            val text = value?.trim()?.lowercase() ?: return null
            val color = runCatching {
                when {
                    text.startsWith("#") -> {
                        val hex = text.substring(1)
                        when (hex.length) {
                            3, 4 -> Color.rgb(hex[0].digitToInt(16) * 17, hex[1].digitToInt(16) * 17, hex[2].digitToInt(16) * 17)
                                .takeIf { hex.length == 3 || hex[3].digitToInt(16) == 15 }
                            6, 8 -> (0xFF000000.toInt() or hex.substring(0, 6).toInt(16)).takeIf { hex.length == 6 || hex.substring(6) == "ff" }
                            else -> null
                        }
                    }
                    text.startsWith("rgb") -> {
                        val parts = text.substringAfter('(').substringBefore(')').split(Regex("[\\s,/]+")).filter { it.isNotEmpty() }
                        if (parts.size == 3 || (parts.size == 4 && parts[3].trimEnd('%').toFloat() >= if (parts[3].endsWith("%")) 100f else 1f)) {
                            val (r, g, b) = parts.take(3).map { if (it.endsWith("%")) (it.trimEnd('%').toFloat() * 2.55f).toInt() else it.toFloat().toInt() }
                            Color.rgb(r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
                        } else {
                            null
                        }
                    }
                    text.all { it in 'a'..'z' } && text != "transparent" -> Color.parseColor(text)
                    else -> null
                }
            }.getOrNull()
            return color
        }

        /** Whether the host is one of the device, its network or the carrier's, which pages may not reach. */
        private fun isLocalHost(host: String): Boolean {
            val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return true
            return addresses.any { address ->
                address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress || address.isAnyLocalAddress ||
                    address.isMulticastAddress ||
                    (address is Inet6Address && (address.address[0].toInt() and 0xFE) == 0xFC) ||
                    (address.address.size == 4 && address.address[0].toInt() == 100 && (address.address[1].toInt() and 0xC0) == 64)
            }
        }

        /**
         * Fetches a manifest or an icon, without cookies, as a page's own fetch of them would be. It may not reach the
         * device or the local network unless the page itself is there, as the browser keeps pages from those.
         */
        private fun download(url: String, documentUrl: String, maximumBytes: Int, accept: String): ByteArray? {
            var target = url
            val documentHost = Uri.parse(documentUrl).host?.lowercase()
            repeat(5) {
                val uri = Uri.parse(target)
                val scheme = uri.scheme?.lowercase()
                val host = uri.host?.lowercase() ?: return null
                if (scheme != "https" && !(scheme == "http" && host == documentHost))
                    return null
                if (host != documentHost && isLocalHost(host))
                    return null
                val connection = URL(target).openConnection() as HttpURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 10_000
                    connection.useCaches = false
                    connection.setRequestProperty("User-Agent", WebViewImplementation.userAgent(true))
                    connection.setRequestProperty("Accept", accept)
                    val status = connection.responseCode
                    if (status in 300..399) {
                        target = connection.getHeaderField("Location")?.let { resolve(target, it) } ?: return null
                        return@repeat
                    }
                    if (status !in 200..299)
                        return null
                    val output = ByteArrayOutputStream()
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0)
                                break
                            output.write(buffer, 0, read)
                            if (output.size() > maximumBytes)
                                return null
                        }
                    }
                    return output.toByteArray()
                } catch (e: Exception) {
                    return null
                } finally {
                    connection.disconnect()
                }
            }
            return null
        }

        /** Fetches and reads the manifest. Call off the main thread. */
        fun fetchManifest(manifestUrl: String, documentUrl: String): Manifest? {
            val bytes = download(manifestUrl, documentUrl, MAXIMUM_MANIFEST_BYTES, "application/manifest+json, application/json") ?: return null
            return parse(bytes.toString(Charsets.UTF_8).removePrefix("﻿"), manifestUrl, documentUrl)
        }

        /**
         * The app's icon, drawn for the launcher to cut to its shape: a maskable icon fills it, and another icon is
         * put on the app's background color. Null if no icon could be fetched. Call off the main thread.
         */
        fun fetchIcon(manifest: Manifest, documentUrl: String): Bitmap? {
            // The smallest icon that is big enough, else the biggest. Maskable icons are made to be cut to a shape.
            fun best(icons: List<Icon>) = icons.filter { it.size >= 192 }.minByOrNull { it.size } ?: icons.maxByOrNull { it.size }
            val candidates = listOfNotNull(best(manifest.icons.filter { it.isMaskable }), best(manifest.icons.filter { it.isAny }))
            for (icon in candidates) {
                val bytes = download(icon.url, documentUrl, MAXIMUM_ICON_BYTES, "image/png, image/webp, image/*") ?: continue
                val bitmap = decode(bytes) ?: continue
                return compose(bitmap, icon.isMaskable, manifest.app.backgroundColor)
            }
            return null
        }

        private fun decode(bytes: ByteArray): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0)
                return null
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= ICON_SIZE)
                sample *= 2
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }

        private fun compose(icon: Bitmap, isMaskable: Boolean, backgroundColor: Int?): Bitmap {
            val bitmap = Bitmap.createBitmap(ICON_SIZE, ICON_SIZE, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            val side: Float
            if (isMaskable) {
                // A maskable icon keeps what matters within the middle 80%, which the launcher's 72 of 108 dp show.
                canvas.drawColor(icon.getPixel(0, 0) or 0xFF000000.toInt())
                side = ICON_SIZE * 72f / 108f / 0.8f
            } else {
                canvas.drawColor(backgroundColor ?: Color.WHITE)
                side = ICON_SIZE * 0.5f
            }
            val left = (ICON_SIZE - side) / 2
            canvas.drawBitmap(icon, null, RectF(left, left, left + side, left + side), paint)
            return bitmap
        }
    }
}
