package org.example.qvackeyboard.platform

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import org.example.qvackeyboard.workflows.ModelImportSource
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch

/** A document provider may block before returning a stream. Cancellation owns that open request too. */
class AndroidModelImportSource(resolver: ContentResolver, uri: Uri) : ModelImportSource {
    private val cancellation = CancellationSignal()
    private val source = OwnedDocumentImportSource({
        val descriptor = resolver.openAssetFileDescriptor(uri, "r", cancellation)
            ?: throw IOException("Model document unavailable")
        object : ImportDocument {
            override fun stream(): InputStream = descriptor.createInputStream()
            override fun close() = descriptor.close()
        }
    }, cancellation::cancel)
    override fun open() = source.open()
    override fun close() = source.close()
}

internal interface ImportDocument : AutoCloseable {
    fun stream(): InputStream
}

/** Never hold the ownership lock across provider calls. Late-acquired handles must close before open returns. */
internal class OwnedDocumentImportSource(private val openDocument: () -> ImportDocument,
    private val cancelOpen: () -> Unit) : ModelImportSource {
    private class CloseAttempt {
        val owner = Thread.currentThread()
        val finished = CountDownLatch(1)
        @Volatile var failure: Throwable? = null
    }
    private val lock = Any()
    private var started = false
    private var closed = false
    private val openFinished = CountDownLatch(1)
    private val handles = mutableListOf<AutoCloseable>()
    private var closing: CloseAttempt? = null

    override fun open(): InputStream {
        synchronized(lock) { check(!started && !closed); started = true }
        try {
            val opened = openDocument()
            val accepted = synchronized(lock) { handles.add(opened); !closed }
            if (!accepted) { release(opened); throw IOException("Model document open cancelled") }
            val stream = opened.stream()
            val retained = synchronized(lock) { handles.add(stream); !closed }
            if (!retained) { release(stream); throw IOException("Model document open cancelled") }
            return stream
        } finally { openFinished.countDown() }
    }

    private fun release(handle: AutoCloseable) {
        val claimed = synchronized(lock) {
            val index = handles.indexOfFirst { it === handle }
            if (index < 0) false else { handles.removeAt(index); true }
        }
        if (claimed) try { handle.close() }
        catch (failure: Throwable) { synchronized(lock) { handles.add(handle) }; throw failure }
    }

    override fun close() {
        val (attempt, perform) = synchronized(lock) {
            closed = true
            val existing = closing
            if (existing != null && existing.finished.count != 0L) existing to false
            else if (existing != null && existing.failure == null && handles.isEmpty()) return
            else CloseAttempt().also { closing = it } to true
        }
        if (!perform) {
            if (attempt.owner === Thread.currentThread()) return
            attempt.finished.await()
            attempt.failure?.let { throw it }
            return
        }
        // All concurrent callers observe the same completion. A later explicit
        // cleanup can retry failed handles; a failed close never becomes a no-op success.
        var failure: Throwable? = null
        fun tryClose(block: () -> Unit) {
            try { block() } catch (error: Throwable) {
                val previous = failure
                if (previous == null) failure = error else if (previous !== error) previous.addSuppressed(error)
            }
        }
        fun drain() {
            val owned = synchronized(lock) { handles.toList().asReversed() }
            owned.forEach { handle -> tryClose { release(handle) } }
        }
        try {
            tryClose(cancelOpen)
            drain()
            // Signal first, then await opening without the lock. This also covers
            // handles returned after cancellation and a failed late-handle close.
            if (synchronized(lock) { started }) tryClose { openFinished.await() }
            drain()
        } finally { attempt.failure = failure; attempt.finished.countDown() }
        failure?.let { throw it }
    }
}
