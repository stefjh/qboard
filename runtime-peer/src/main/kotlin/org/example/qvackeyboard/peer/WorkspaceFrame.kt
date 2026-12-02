package org.example.qvackeyboard.peer

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer

private const val NEWLINE: Byte = 10

internal fun workspaceFrame(body: String): ByteArray {
    require('\n' !in body)
    return (body + "\n").toByteArray(Charsets.UTF_8).also { require(it.size <= PeerProtocol.MAX_FRAME) }
}

/** Bare IPC can split a line or deliver several lines in one read. Only progress may precede a terminal reply. */
internal suspend fun readWorkspaceResponse(next: suspend () -> ByteArray, terminal: (String) -> Boolean): String {
    val bytes = ByteArrayOutputStream()
    while (true) {
        val chunk = next()
        if (chunk.isEmpty()) throw IOException("Worker channel unavailable")
        var start = 0
        for (i in chunk.indices) {
            if (chunk[i] != NEWLINE) continue
            if (i - start >= PeerProtocol.MAX_FRAME - bytes.size()) throw IOException("Worker frame too large")
            bytes.write(chunk, start, i - start)
            val line = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
            if (terminal(line)) {
                if (i != chunk.lastIndex) throw IOException("Unexpected worker frame")
                return line
            }
            bytes.reset()
            start = i + 1
        }
        if (chunk.size - start >= PeerProtocol.MAX_FRAME - bytes.size()) throw IOException("Worker frame too large")
        bytes.write(chunk, start, chunk.size - start)
    }
}

internal suspend fun readWorkspaceFrame(next: suspend () -> ByteArray): String = readWorkspaceResponse(next) { true }
