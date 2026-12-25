/**
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

/**
 * Reads the signal and the crashed thread's stack from Android's record of a native crash, a protocol buffer:
 * https://android.googlesource.com/platform/system/core/+/main/debuggerd/proto/tombstone.proto
 */
object Tombstone {
    // Of the message Tombstone
    private const val TID = 6
    private const val SIGNAL_INFO = 10
    private const val ABORT_MESSAGE = 14
    private const val THREADS = 16

    fun describe(bytes: ByteArray, maxFrames: Int): String? {
        var tid = 0L
        var signal: Message? = null
        var abortMessage: String? = null
        val threads = mutableMapOf<Long, Message>()
        Message(bytes, 0, bytes.size).forEach { field, number, message ->
            when (field) {
                TID -> tid = number
                SIGNAL_INFO -> signal = message
                ABORT_MESSAGE -> abortMessage = message?.text()
                THREADS -> message?.let { entry ->
                    entry.message(2)?.let { threads[entry.number(1)] = it }
                }
            }
        }
        val crashed = threads[tid] ?: return null
        return buildString {
            signal?.let { append("Signal: ${it.number(1)} (${it.string(2)}), code ${it.number(3)} (${it.string(4)})\n") }
            abortMessage?.let { append("Abort message: ${it.take(500)}\n") }
            append("Thread: ${crashed.string(2)}\n")
            var count = 0
            crashed.forEach { field, _, frame ->
                if (field != 4 || frame == null || count >= maxFrames)
                    return@forEach
                append("#$count 0x${frame.number(1).toString(16)} ${frame.string(6).substringAfterLast('/')}")
                frame.string(4).ifEmpty { null }?.let { append(" ($it+${frame.number(5)})") }
                frame.string(8).ifEmpty { null }?.let { append(" $it") }
                append('\n')
                ++count
            }
        }
    }

    private class Message(private val bytes: ByteArray, private val start: Int, private val end: Int) {
        fun text() = String(bytes, start, end - start)

        fun number(wanted: Int): Long {
            var found = 0L
            forEach { field, number, message -> if (field == wanted && message == null) found = number }
            return found
        }

        fun message(wanted: Int): Message? {
            var found: Message? = null
            forEach { field, _, message -> if (field == wanted && message != null) found = message }
            return found
        }

        fun string(wanted: Int) = message(wanted)?.text().orEmpty()

        /** Calls [action] with each field: its number, and either its value or the bytes it holds. */
        inline fun forEach(action: (field: Int, number: Long, message: Message?) -> Unit) {
            val reader = Reader(bytes, start, end)
            while (!reader.isAtEnd()) {
                val key = reader.varint()
                val field = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> action(field, reader.varint(), null)
                    1 -> action(field, reader.fixed(8), null)
                    2 -> {
                        val length = reader.varint()
                        val from = reader.skip(length)
                        action(field, 0, Message(bytes, from, from + length.toInt()))
                    }
                    5 -> action(field, reader.fixed(4), null)
                    else -> throw IllegalArgumentException("Not a protocol buffer")
                }
            }
        }
    }

    private class Reader(private val bytes: ByteArray, private var at: Int, private val end: Int) {
        fun isAtEnd() = at >= end

        fun skip(length: Long): Int {
            require(length in 0..(end - at).toLong())
            val from = at
            at += length.toInt()
            return from
        }

        fun varint(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                require(at < end && shift < 64)
                val byte = bytes[at++].toLong()
                value = value or ((byte and 0x7f) shl shift)
                if (byte and 0x80 == 0L)
                    return value
                shift += 7
            }
        }

        fun fixed(size: Int): Long {
            val from = skip(size.toLong())
            return (0 until size).fold(0L) { value, i -> value or ((bytes[from + i].toLong() and 0xff) shl (8 * i)) }
        }
    }
}
