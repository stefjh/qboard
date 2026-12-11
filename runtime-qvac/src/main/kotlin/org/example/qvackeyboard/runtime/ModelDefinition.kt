package org.example.qvackeyboard.runtime

import org.example.qvackeyboard.core.LocalModelLicense
import org.example.qvackeyboard.core.ModelId

/** A physical file identity, independent of a selectable model or SDK engine.
 * Storage verifies these bytes; a logical multi-file pack cannot be passed as a file. */
internal data class ModelArtifact(
    val bytes: Long,
    val sha256: String,
    val source: String,
    val fileSuffix: String = ".bin",
) {
    companion object {
        const val MAX_BYTES = 2L * 1024 * 1024 * 1024
        private val digest = Regex("[0-9a-f]{64}")
        private val suffixes = setOf(".bin", ".gguf", ".intgemm.alphas.bin", ".spm")
        fun requireIdentity(bytes: Long, sha256: String, suffix: String) {
            require(bytes in 1..MAX_BYTES && digest.matches(sha256) && suffix in suffixes)
        }
    }
}

/** A null catalog name identifies a local checkpoint pinned by the bundled speech catalog. */
internal data class QvacModelBinding(val engine: String, val catalogName: String?)

/** A selectable catalog entry may own one file or a complete pack of files. */
internal interface ApprovedModel {
    val id: ModelId
    val name: String
    val description: String
    val license: LocalModelLicense?
    val artifacts: List<ModelArtifact>
    /** A pack is installed component by component, never from an arbitrary archive. */
    val importArtifact: ModelArtifact? get() = null
    val bytes: Long get() = artifacts.sumOf { it.bytes }
}
