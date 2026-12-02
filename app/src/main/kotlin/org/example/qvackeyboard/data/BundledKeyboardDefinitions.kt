package org.example.qvackeyboard.data

import org.json.JSONArray
import org.json.JSONObject
import org.example.qvackeyboard.core.PresetId

/** Public bundled configuration only. Malformed schema must not silently seed different actions. */
internal class BundledKeyboardDefinitions(private val read: (String) -> String) {
    private val presets by lazy { JSONObject(read("starter-presets.json")).also { check(it.getInt("schema") == 1) } }
    val starters by lazy {
        val rows = presets.getJSONArray("presets")
        (0 until rows.length()).map { PresetJson.preset(rows.getJSONObject(it)) }
    }
    val upgrades by lazy {
        val rows = presets.optJSONArray("upgrades") ?: JSONArray()
        (0 until rows.length()).map { i ->
            val change = rows.getJSONObject(i)
            PresetJson.preset(change.getJSONObject("before")) to
                starters.single { it.id.value == change.getString("afterId") }
        }
    }
    val modifierRoles by lazy {
        val rows = JSONObject(read("keyboard-presentation.json")).getJSONArray("modifiers")
        (0 until rows.length()).associate { rows.getJSONObject(it).let { row ->
            PresetId(row.getString("presetId")) to row.getString("label")
        } }
    }
}
