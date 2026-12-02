package org.example.qvackeyboard.peer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** Both identities belong to one phone pairing. A partial erase must never make
 * the older member identity available when a new worker selects its store. */
internal class WorkspacePairingFiles(parent: Path) {
    val member: Path = parent.resolve("qvac-native-guest")
    private val device = parent.resolve("qvac-native-guest-device")
    private val pending = parent.resolve("qvac-native-guest-erase-pending")

    private val pendingDevice = parent.resolve("qvac-native-guest-device-erase-pending")

    fun absent() = Files.notExists(member, NOFOLLOW_LINKS) && Files.notExists(device, NOFOLLOW_LINKS)

    /** The worker owns both stores. A device store can represent the desktop account,
     * so never use that identity (or fall back to its member store) to leave remotely. */
    suspend fun forget(leaveMember: suspend () -> Boolean): Boolean {
        try {
            val memberOnly = withContext(Dispatchers.IO) {
                markErase(pending)
                Files.isDirectory(member, NOFOLLOW_LINKS) && Files.notExists(device, NOFOLLOW_LINKS)
            }
            return memberOnly && leaveMember()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { finishPendingErase() }
        }
    }

    fun discardDevice() {
        markErase(pendingDevice)
        finishPendingErase()
    }

    private fun markErase(marker: Path) {
        // The worker serializes all operations. Leave this marker on I/O failure
        // or process death so a later check completes the same explicit removal.
        try { Files.createFile(marker) } catch (_: FileAlreadyExistsException) { }
    }

    fun finishPendingErase() {
        if (!Files.notExists(pendingDevice, NOFOLLOW_LINKS)) {
            removeTree(device)
            Files.delete(pendingDevice)
        }
        if (Files.notExists(pending, NOFOLLOW_LINKS)) return
        removeTree(member)
        removeTree(device)
        Files.delete(pending)
    }

    private fun removeTree(root: Path) {
        if (Files.notExists(root, NOFOLLOW_LINKS)) return
        // walkFileTree's default does not follow links, including a symlink at root.
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }
}
