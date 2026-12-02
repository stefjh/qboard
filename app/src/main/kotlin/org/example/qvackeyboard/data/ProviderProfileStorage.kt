package org.example.qvackeyboard.data

import android.util.AtomicFile
import java.io.File

/** Storage does not approve routes. The configuration store verifies readback before publishing. */
interface ProviderProfileStorage {
    fun read(): String?
    fun write(value: String)
}

class AtomicProviderProfileStorage(private val file: File) : ProviderProfileStorage {
    override fun read(): String? {
        val backup = File(file.path + ".bak")
        if (!file.exists() && !backup.exists()) return null
        require(file.length() <= 16_384 && backup.length() <= 16_384)
        val bytes = AtomicFile(file).readFully()
        require(bytes.size <= 16_384)
        return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    }
    override fun write(value: String) {
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write(value.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (failure: Throwable) { atomic.failWrite(output); throw failure }
    }
}
