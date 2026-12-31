/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.SharedMemory
import android.system.OsConstants
import android.util.Log
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Decodes the icon of a site in an isolated process, which has no permissions and no access to the app's files, so that
 * an image that takes over Android's decoder, or that needs too much memory, only harms that process.
 */
class IconDecoder : Service() {
    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != TRANSACTION_DECODE || reply == null)
                return super.onTransact(code, data, reply, flags)
            SharedMemory.CREATOR.createFromParcel(data).use { input ->
                SharedMemory.CREATOR.createFromParcel(data).use { output ->
                    val maximumSide = data.readInt()
                    val icon = runCatching { decodeHere(input, maximumSide) }.getOrNull()
                    icon?.copyPixelsToBuffer(output.mapReadWrite())
                    reply.writeInt(icon?.width ?: 0)
                    reply.writeInt(icon?.height ?: 0)
                }
            }
            return true
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    private fun decodeHere(input: SharedMemory, maximumSide: Int): Bitmap? {
        val bytes = ByteArray(input.size).also { input.mapReadOnly().get(it) }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longestSide = maxOf(bounds.outWidth, bounds.outHeight)
        if (minOf(bounds.outWidth, bounds.outHeight) <= 0)
            return null
        var sample = 1
        while (longestSide / (sample * 2) >= maximumSide)
            sample *= 2
        val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null

        // NB: The image can have another format than the app reads, such as with 16 bits for each color.
        //     Its sides are rounded too, which would add up for a long one.
        val scale = minOf(1f, maximumSide.toFloat() / longestSide)
        val width = (bounds.outWidth * scale).roundToInt().coerceIn(1, maximumSide)
        val height = (bounds.outHeight * scale).roundToInt().coerceIn(1, maximumSide)
        val icon = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(icon).drawBitmap(image, null, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
        return icon
    }

    companion object {
        private const val TAG = "LadybirdIcons"
        private const val TRANSACTION_DECODE = IBinder.FIRST_CALL_TRANSACTION
        private const val TIMEOUT_SECONDS = 15L
        private const val BYTES_PER_PIXEL = 4

        /**
         * The image, scaled down to have sides of [maximumSide] at most, or null if it can't be decoded. Call off the main
         * thread.
         */
        fun decode(context: Context, bytes: ByteArray, maximumSide: Int): Bitmap? {
            if (bytes.isEmpty())
                return null
            val result = CompletableFuture<Bitmap?>()
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    result.complete(
                        try {
                            decodeIn(service, bytes, maximumSide)
                        } catch (e: Exception) {
                            Log.w(TAG, "Could not decode an icon: $e")
                            null
                        }
                    )
                }

                override fun onServiceDisconnected(name: ComponentName) { result.complete(null) }
                override fun onBindingDied(name: ComponentName) { result.complete(null) }
                override fun onNullBinding(name: ComponentName) { result.complete(null) }
            }
            return try {
                // A process of its own for each icon, so that one site's can't change another's.
                val isBound = context.bindIsolatedService(
                    Intent(context, IconDecoder::class.java),
                    Context.BIND_AUTO_CREATE,
                    "icon${UUID.randomUUID().toString().replace("-", "")}",
                    { Thread(it, "IconDecoder").start() },
                    connection,
                )
                if (isBound) result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) else null
            } catch (e: Exception) {
                Log.w(TAG, "Could not decode an icon: $e")
                null
            } finally {
                runCatching { context.unbindService(connection) }
            }
        }

        private fun decodeIn(service: IBinder, bytes: ByteArray, maximumSide: Int): Bitmap? {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                SharedMemory.create("icon", bytes.size).use { input ->
                    SharedMemory.create("pixels", maximumSide * maximumSide * BYTES_PER_PIXEL).use { output ->
                        input.mapReadWrite().let {
                            it.put(bytes)
                            SharedMemory.unmap(it)
                        }
                        input.setProtect(OsConstants.PROT_READ)
                        input.writeToParcel(data, 0)
                        output.writeToParcel(data, 0)
                        data.writeInt(maximumSide)
                        if (!service.transact(TRANSACTION_DECODE, data, reply, 0))
                            return null

                        // NB: Whatever the process answers, the app only takes it for the colors of an icon.
                        val width = reply.readInt()
                        val height = reply.readInt()
                        if (width !in 1..maximumSide || height !in 1..maximumSide)
                            return null
                        val pixels = output.mapReadOnly()
                        try {
                            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
                        } finally {
                            SharedMemory.unmap(pixels)
                        }
                    }
                }
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }
}
