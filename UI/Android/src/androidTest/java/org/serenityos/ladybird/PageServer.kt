package org.serenityos.ladybird

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Serves a test's pages on the device's loopback address, so the tests don't need the internet. A page tells the test
 * what it sees by calling report(name, value), which the script /test.js defines, and the test waits for that.
 *
 * Each test gets a port of its own, unless it needs its pages at the same address again after a restart.
 */
internal class PageServer(port: Int = 0) : Closeable {
    private class Resource(val type: String, val body: ByteArray, val cookie: String? = null)

    private val socket = ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
    private val resources = ConcurrentHashMap<String, Resource>()
    private val slowResources = ConcurrentHashMap<String, Pair<Int, ByteArray>>()
    private val reports = ConcurrentHashMap<String, LinkedBlockingQueue<String>>()
    private val userAgents = ConcurrentHashMap<String, String>()

    init {
        serve("/test.js", "text/javascript", SCRIPT.toByteArray())
        thread(isDaemon = true, name = "PageServer") {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { client.use { runCatching { answer(it) } } }
            }
        }
    }

    fun url(path: String) = "http://127.0.0.1:${socket.localPort}$path"

    fun serve(path: String, type: String, body: ByteArray) {
        resources[path] = Resource(type, body)
    }

    /** Serves what only those get who send [cookie], as a site does for those who are logged in. */
    fun serveWithCookie(path: String, type: String, cookie: String, body: ByteArray) {
        resources[path] = Resource(type, body, cookie)
    }

    /** Serves a file that takes about [seconds] to arrive. */
    fun serveSlowly(path: String, seconds: Int, body: ByteArray) {
        slowResources[path] = Pair(seconds, body)
    }

    /** Serves a page that fills the screen with [color], and reports its path as "shown" each time it's shown. */
    fun servePage(path: String, title: String, color: String = "white", head: String = "", body: String = "") = serve(path, "text/html; charset=utf-8", """
        <!DOCTYPE html>
        <html><head><title>$title</title><meta name="viewport" content="width=device-width">
        <style>html, body { margin: 0; height: 100%; background: $color; }</style>
        <script src="/test.js"></script>
        <script>addEventListener("pageshow", () => report("shown", location.pathname));</script>
        $head</head><body>$body</body></html>
    """.trimIndent().toByteArray())

    /** Waits until a page reports [value] as [name], and passes over what it reported before that. */
    fun waitForReport(name: String, value: String, timeoutSeconds: Long = REPORT_TIMEOUT_SECONDS) {
        val passedOver = mutableListOf<String>()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        while (true) {
            val report = reportsOf(name).poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
                ?: throw AssertionError("The page didn't report '$value' as '$name' within $timeoutSeconds s, but $passedOver")
            if (report == value)
                return
            passedOver.add(report)
        }
    }

    /** Waits for what a page reports next as [name]. */
    fun nextReport(name: String, timeoutSeconds: Long = REPORT_TIMEOUT_SECONDS): String =
        reportsOf(name).poll(timeoutSeconds, TimeUnit.SECONDS) ?: throw AssertionError("The page didn't report '$name' within $timeoutSeconds s")

    /** The User-Agent that [path] was last asked for with. */
    fun userAgentFor(path: String) = userAgents[path]

    private fun reportsOf(name: String) = reports.getOrPut(name) { LinkedBlockingQueue() }

    private fun answer(client: Socket) {
        val reader = client.getInputStream().bufferedReader()
        val requestLine = reader.readLine() ?: return
        val target = requestLine.split(' ').getOrNull(1) ?: return
        val path = target.substringBefore('?')
        if (path == "/report") {
            val query = target.substringAfter('?').split('&').associate {
                it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            reportsOf(query.getValue("name")).add(query.getValue("value"))
            respond(client, "204 No Content", "text/plain", ByteArray(0))
            return
        }
        val headers = generateSequence { reader.readLine()?.ifEmpty { null } }.toList()
        fun header(name: String) = headers.filter { it.startsWith("$name:", ignoreCase = true) }.map { it.substringAfter(':').trim() }
        header("User-Agent").firstOrNull()?.let { userAgents[path] = it }
        val cookies = header("Cookie").flatMap { it.split(';') }.map { it.trim() }
        slowResources[path]?.let { (seconds, body) ->
            client.getOutputStream().run {
                write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                for (part in body.toList().chunked((body.size + seconds * 4 - 1) / (seconds * 4))) {
                    write(part.toByteArray())
                    flush()
                    Thread.sleep(250)
                }
            }
            return
        }
        val resource = resources[path]
        if (resource?.cookie != null && resource.cookie !in cookies)
            respond(client, "403 Forbidden", "text/plain", "Log in first".toByteArray())
        else if (resource != null)
            respond(client, "200 OK", resource.type, resource.body)
        else
            respond(client, "404 Not Found", "text/plain", ByteArray(0))
    }

    private fun respond(client: Socket, status: String, type: String, body: ByteArray) {
        val head = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        client.getOutputStream().run {
            write(head.toByteArray())
            write(body)
            flush()
        }
    }

    override fun close() = socket.close()

    private companion object {
        /** The first page of a fresh install starts every process of the browser, which takes a slow emulator a while. */
        const val REPORT_TIMEOUT_SECONDS = 60L
        val SCRIPT = """
            function report(name, value) {
                fetch("/report?name=" + encodeURIComponent(name) + "&value=" + encodeURIComponent(value));
            }
        """.trimIndent()
    }
}
