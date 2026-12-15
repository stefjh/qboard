package org.example.qvackeyboard.presentation

import org.example.qvackeyboard.R
import org.example.qvackeyboard.core.PresetId
import org.example.qvackeyboard.core.PresetProcessing
import org.example.qvackeyboard.core.PrivateText
import org.example.qvackeyboard.core.PromptPreset
import org.junit.Test

class PresetLabelsTest {
    @Test
    fun savedStockNameUsesTheResourceAndARenamedActionKeepsItsOwnName() {
        val bundled = PromptPreset(PresetId("starter-1"), 1, PrivateText("Dictate"), PresetProcessing.PassThrough)
        val loaded = bundled.copy(name = PrivateText(bundled.name.value))
        check(stockNameResource(loaded, bundled.name.value) == R.string.action_name_dictate)

        val renamed = loaded.copy(name = PrivateText("My dictation"))
        check(stockNameResource(renamed, bundled.name.value) == null)
    }
}
