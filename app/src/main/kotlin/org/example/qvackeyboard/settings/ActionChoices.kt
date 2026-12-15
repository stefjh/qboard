package org.example.qvackeyboard.settings

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.example.qvackeyboard.R
import org.example.qvackeyboard.presentation.PresetLabels
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.settings.panels.PresetPresentation

/** Closed selector stays compact; the picker explains mechanics even for misleading custom names. */
internal class ActionChoices(context: Context, presets: List<PromptPreset>, labels: PresetLabels) :
    CompactChoices(context, presets.map(labels::name)) {
    private val presets = presets.map { it.detached() }
    private class Row(val title: TextView, val detail: TextView)
    override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = (convertView as? LinearLayout)?.takeIf { it.tag is Row } ?: LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val gap = (8 * resources.displayMetrics.density).toInt()
            setPadding(gap, gap, gap, gap)
            minimumHeight = resources.getDimensionPixelSize(R.dimen.keyboard_touch_target)
            val title = TextView(context).apply { textSize = 14f; setTextColor(context.getColor(R.color.keyboard_text)) }
            val detail = TextView(context).apply { textSize = 12f; setTextColor(context.getColor(R.color.keyboard_muted)) }
            addView(title); addView(detail); tag = Row(title, detail)
        }
        val fields = row.tag as Row
        fields.title.text = getItem(position)
        fields.detail.setText(PresetPresentation.behavior(presets[position]))
        return row
    }
}
