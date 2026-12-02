package org.example.qvackeyboard.settings

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.Spinner
import org.example.qvackeyboard.R

/** Explicit arrow/padding and selected-label sizing avoid framework theme padding surprises. */
class CompactSpinner @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : Spinner(context, attrs, android.R.attr.spinnerStyle, Spinner.MODE_DROPDOWN) {
    init {
        background = context.getDrawable(R.drawable.keyboard_selector)
        setPopupBackgroundResource(R.color.keyboard_surface)
        setPadding(dp(4), 0, dp(20), 0)
        minimumHeight = context.resources.getDimensionPixelSize(R.dimen.keyboard_touch_target)
        minimumWidth = minimumHeight
        dropDownWidth = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    fun requiredWidth(): Int {
        val selected = adapter?.takeIf { selectedItemPosition in 0 until it.count }
            ?.getView(selectedItemPosition, null, this) ?: return minimumWidth
        selected.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        return maxOf(minimumWidth, selected.measuredWidth + paddingLeft + paddingRight)
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(View.resolveSize(requiredWidth(), widthMeasureSpec), measuredHeight.coerceAtLeast(minimumHeight))
    }
}
