package org.example.qvackeyboard.runtime

import kotlinx.serialization.json.*
import org.example.qvackeyboard.core.LocalModelLicense
import org.example.qvackeyboard.core.ModelId

internal class QvacCatalogs(
    val speech: List<ApprovedSpeechModel>,
    val text: List<ApprovedTextModel>,
    val translation: List<ApprovedTranslationModel>,
)

/** The release fixtures and Android decode identical assets through this boundary. */
internal object ModelCatalogReader {
    fun read(asset: (String) -> String): QvacCatalogs {
        fun document(name: String, version: Int) = Json.parseToJsonElement(asset(name)).jsonObject.also {
            require(it.integer("schema") == version)
        }
        val speech = document("qvac-models.json", 2)
        val recommended = ModelId(speech.text("recommended"))
        val recognizers = speech.rows("models").map(::recognizer)
        require(recognizers.any { it.id == recommended })
        val generators = document("qvac-text-models.json", 1).rows("models").map(::generator)
        val pack = translation(document("translation-model.json", 1))
        val ids = (recognizers + generators + pack).map { it.id }
        require(ids.distinct().size == ids.size)
        return QvacCatalogs(recognizers.sortedBy { it.id != recommended }, generators, listOf(pack))
    }

    private fun recognizer(row: JsonObject) = ApprovedSpeechModel(
        ModelId(row.text("id")), row.text("name"), row.artifact(), row.binding(allowLocalCheckpoint = true), row.languages(),
        row.positive("threads"), row.text("description"),
        when (row.text("audioEncoding")) {
            "s16le" -> SpeechAudioEncoding.PCM16
            "f32le" -> SpeechAudioEncoding.FLOAT32
            else -> error("Unsupported audio encoding")
        },
        when (row.text("languageRouting")) {
            "exact" -> SpeechLanguageRouting.EXACT
            "automatic" -> SpeechLanguageRouting.AUTOMATIC
            "englishOrOther" -> SpeechLanguageRouting.ENGLISH_OR_OTHER
            else -> error("Unsupported speech language routing")
        }, row.license(),
    )

    private fun generator(row: JsonObject) = ApprovedTextModel(
        ModelId(row.text("id")), row.text("name"), row.artifact(), row.binding(),
        row.text("description"), row.positive("contextTokens"), row.positive("threads"), row.license(),
    )

    private fun translation(row: JsonObject): ApprovedTranslationModel {
        val roles = mapOf("en-model" to ".intgemm.alphas.bin", "xx-model" to ".intgemm.alphas.bin",
            "en-vocab" to ".spm", "xx-vocab" to ".spm")
        val rows = row.rows("files")
        require(rows.size == roles.size)
        val files = rows.associate {
            val role = it.text("id")
            require(it.text("fileSuffix") == roles.getValue(role))
            role to it.artifact(translationPart = true)
        }
        require(files.keys == roles.keys)
        val languages = row.languages()
        require("en" in languages)
        return ApprovedTranslationModel(ModelId(row.text("id")), row.text("name"), row.text("description"),
            languages, files, row.license())
    }

    private fun JsonObject.artifact(translationPart: Boolean = false): ModelArtifact {
        val bytes = getValue("size").jsonPrimitive.also { require(!it.isString) }.long
        val digest = text("sha256")
        val source = text("source")
        val suffix = if ("fileSuffix" in this) text("fileSuffix") else ".bin"
        if (!translationPart) require(suffix == ".bin" || suffix == ".gguf")
        ModelArtifact.requireIdentity(bytes, digest, suffix)
        SdkModelCache.sdkReference(source)
        return ModelArtifact(bytes, digest, source, suffix)
    }

    private fun JsonObject.binding(allowLocalCheckpoint: Boolean = false): QvacModelBinding {
        val catalogName = if (allowLocalCheckpoint && this["sdkConstant"] == JsonNull) null else text("sdkConstant")
        return QvacModelBinding(text("engine"), catalogName)
    }
    private fun JsonObject.license() = LocalModelLicense(text("license"), text("licenseSource"))
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.textValue()
    private fun JsonPrimitive.textValue() = content.also { require(isString && it.isNotBlank()) }
    private fun JsonObject.integer(name: String) = getValue(name).jsonPrimitive.also { require(!it.isString) }.int
    private fun JsonObject.positive(name: String) = integer(name).also { require(it > 0) }
    private fun JsonObject.rows(name: String) = getValue(name).jsonArray.map { it.jsonObject }.also { require(it.isNotEmpty()) }
    private fun JsonObject.languages(): Set<String> {
        val values = getValue("languages").jsonArray.map { it.jsonPrimitive.textValue() }
        return values.toSet().also { require(it.isNotEmpty() && it.size == values.size) }
    }
}
