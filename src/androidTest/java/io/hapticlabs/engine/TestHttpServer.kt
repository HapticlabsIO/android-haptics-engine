package io.hapticlabs.engine

import java.io.BufferedReader
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Serves [content] over http on the loopback interface, including range requests, as media
 * players stream with them.
 */
class TestHttpServer(private val content: ByteArray) : AutoCloseable {
    // Not InetAddress.getLoopbackAddress(), which is ::1 on Android
    private val serverSocket = ServerSocket(0, 0, InetAddress.getByName(HOST))

    /** Where the content is served */
    val url = "http://$HOST:${serverSocket.localPort}/media.mp4"

    /** How many requests the server has answered */
    val requestCount = AtomicInteger()

    /** The request lines of the requests the server has answered, like "GET /media.mp4 HTTP/1.1" */
    val requestLines = CopyOnWriteArrayList<String>()

    init {
        thread(isDaemon = true) {
            while (true) {
                val socket = try {
                    serverSocket.accept()
                } catch (e: IOException) {
                    // Closed
                    break
                }
                thread(isDaemon = true) { serve(socket) }
            }
        }
    }

    override fun close() {
        serverSocket.close()
    }

    private fun serve(socket: Socket) = socket.use {
        val reader = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        try {
            while (true) {
                val requestLine = reader.readLine() ?: return
                if (requestLine.isNotEmpty()) {
                    respond(requestLine, readHeaders(reader), it.getOutputStream())
                }
            }
        } catch (e: IOException) {
            // The client disconnected
        }
    }

    private fun readHeaders(reader: BufferedReader): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = reader.readLine() ?: return headers
            if (line.isEmpty()) {
                return headers
            }
            val (name, value) = line.split(":", limit = 2)
            headers[name.trim().lowercase()] = value.trim()
        }
    }

    private fun respond(requestLine: String, headers: Map<String, String>, output: OutputStream) {
        requestCount.incrementAndGet()
        requestLines += requestLine

        // Only "bytes=<first>-" and "bytes=<first>-<last>"
        val range = headers["range"]?.removePrefix("bytes=")?.split("-")?.let { (first, last) ->
            first.toInt()..(last.toIntOrNull()?.coerceAtMost(content.lastIndex) ?: content.lastIndex)
        }
        val body = range?.let { content.copyOfRange(it.first, it.last + 1) } ?: content
        val status = if (range == null) "200 OK" else "206 Partial Content"
        val responseHeaders = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: video/mp4\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Accept-Ranges: bytes\r\n")
            range?.let { append("Content-Range: bytes ${it.first}-${it.last}/${content.size}\r\n") }
            append("\r\n")
        }
        output.write(responseHeaders.toByteArray(Charsets.ISO_8859_1))
        if (!requestLine.startsWith("HEAD")) {
            output.write(body)
        }
        output.flush()
    }

    private companion object {
        const val HOST = "127.0.0.1"
    }
}
