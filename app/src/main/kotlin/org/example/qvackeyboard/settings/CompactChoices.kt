package org.example.qvackeyboard.settings

import android.content.Context
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import org.example.qvackeyboard.R

/** Shared compact spinner presentation; full labels remain in the dropdown. */
internal open class CompactChoices(context: Context, labels: List<String>) :
    ArrayAdapter<String>(context, android.R.layout.simple_spinner_dropdown_item, labels) {
    override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
        super.getDropDownView(position, convertView, parent).also {
            (it as TextView).apply {
                setSingleLine(false)
                ellipsize = null
                setTextColor(context.getColor(R.color.keyboard_text))
                minHeight = resources.getDimensionPixelSize(R.dimen.keyboard_touch_target)
            }
        }
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
        super.getView(position, convertView, parent).also {
            (it as TextView).apply {
                textSize = 13f
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(context.getColor(R.color.keyboard_text))
                val gap = (4 * resources.displayMetrics.density).toInt()
                setPadding(gap, 0, gap, 0)
            }
        }
}
