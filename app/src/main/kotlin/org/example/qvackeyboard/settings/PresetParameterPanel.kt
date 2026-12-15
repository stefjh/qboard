package org.example.qvackeyboard.settings

import android.content.Context
import android.view.View
import android.widget.*
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.R
import org.example.qvackeyboard.presentation.PresetLabels

/** The same bounded form renders any preset. Read visible values only at submission. */
internal class PresetParameterPanel(
    private val context: Context,
    private val presetLabels: PresetLabels,
    private val changed: () -> Unit,
) {
    val view = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val selectors = linkedMapOf<String, Pair<PresetParameter, CompactSpinner>>()
    private val labels = linkedMapOf<String, TextView>()
    private fun updateWidth() {
        view.minimumWidth = selectors.entries.maxOfOrNull { (id, pair) ->
            val label = labels.getValue(id)
            kotlin.math.ceil(label.paint.measureText(label.text.toString())).toInt() + label.paddingLeft + label.paddingRight + pair.second.requiredWidth()
        } ?: 0
        view.requestLayout()
    }
    fun bind(preset: PromptPreset?, saved: Map<String, String>) {
        val kind = preset?.processing as? PresetProcessing.Translate
        selectors.clear(); labels.clear(); view.removeAllViews()
        preset?.parameters?.forEach { p ->
            val row = LinearLayout(context)
            val title = presetLabels.parameter(preset, p)
            val label = TextView(context).apply { text = title; textSize = 12f; setTextColor(context.getColor(R.color.keyboard_text)) }
            labels[p.id] = label
            row.addView(label)
            val choices = listOf(context.getString(R.string.parameter_choose)) +
                p.choices.map { presetLabels.choice(preset, p, it) }
            val spinner = CompactSpinner(context).apply {
                contentDescription = title
                if (kind != null && p.id == kind.sourceParameter) {
                    contentDescription = context.getString(R.string.translation_source_description, title)
                    tooltipText = context.getString(R.string.translation_source_help)
                } else if (kind != null && p.id == kind.targetParameter) {
                    contentDescription = context.getString(R.string.translation_target_description, title)
                    tooltipText = context.getString(R.string.translation_target_help)
                }
                adapter = CompactChoices(context, choices)
                setSelection(p.choices.indexOfFirst { it.value == saved[p.id] }.let { if (it < 0) 0 else it + 1 })
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                    override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) { updateWidth(); changed() }
                }
            }
            selectors[p.id] = p to spinner
            row.addView(spinner, LinearLayout.LayoutParams(0, context.resources.getDimensionPixelSize(R.dimen.keyboard_touch_target), 1f))
            view.addView(row)
        }
        updateWidth()
        view.visibility = if (selectors.isEmpty()) View.GONE else View.VISIBLE
    }
    fun values(): Map<String, String> = selectors.mapValues { (_, pair) ->
        pair.first.choices.getOrNull(pair.second.selectedItemPosition - 1)?.value.orEmpty()
    }
    fun choiceLabel(id: String): String? = selectors[id]?.second?.let { spinner ->
        if (spinner.selectedItemPosition > 0) spinner.selectedItem as? String else null
    }
    fun enabled(enabled: Boolean) { selectors.values.forEach { it.second.isEnabled = enabled } }
}
