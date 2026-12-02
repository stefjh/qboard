package org.example.qvackeyboard.data

import org.json.JSONArray
import org.json.JSONObject
import org.example.qvackeyboard.core.*

internal object PresetJson {
    fun parameters(array: JSONArray): List<PresetParameter> {
        require(array.length() <= 8)
        return (0 until array.length()).map { i ->
            val p = array.getJSONObject(i); val choices = p.getJSONArray("choices")
            require(choices.length() in 1..32)
            PresetParameter(p.getString("id"), p.getString("label"), (0 until choices.length()).map { j ->
                val c = choices.getJSONObject(j); ParameterChoice(c.getString("value"), c.getString("label"))
            }, p.optString("default", ""))
        }
    }
    fun parameters(items: List<PresetParameter>): JSONArray = JSONArray().apply {
        items.forEach { p -> put(JSONObject().put("id", p.id).put("label", p.label).put("default", p.defaultValue)
            .put("choices", JSONArray().apply { p.choices.forEach { put(JSONObject().put("value", it.value).put("label", it.label)) } })) }
    }
    fun preset(x: JSONObject) = PromptPreset(PresetId(x.getString("id")), 1, PrivateText(x.getString("name")),
        when (x.getString("processing")) {
            "transcription" -> PresetProcessing.PassThrough
            "prompt" -> PresetProcessing.Transform(PrivateText(x.getString("instruction")))
            "translation" -> PresetProcessing.Translate(x.getString("sourceParameter"), x.getString("targetParameter"))
            else -> error("Unknown processing option")
        }, parameters(x.optJSONArray("parameters") ?: JSONArray())).also(PresetParameters::validate)
}
