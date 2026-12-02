package org.example.qvackeyboard.settings

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ToggleButton
import org.example.qvackeyboard.R

/** Layout/overflow only. Actions invoke the original controls, never duplicate their state or workflow. */
class AdaptiveKeyboardToolbar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {
    private lateinit var primary: View
    private lateinit var parameters: View
    private lateinit var secondary: LinearLayout
    private lateinit var mandatory: View
    private lateinit var overflow: View
    private var mode = ToolbarLayoutPolicy.Mode.INLINE
    private var firstRowHeight = 0
    private var menu: PopupMenu? = null

    override fun onFinishInflate() {
        super.onFinishInflate()
        primary = findViewById(R.id.keyboard_flow)
        parameters = findViewById(R.id.keyboard_parameters)
        secondary = findViewById(R.id.keyboard_secondary_actions)
        mandatory = findViewById(R.id.keyboard_cancel)
        overflow = findViewById(R.id.keyboard_overflow)
        overflow.setOnClickListener { showOverflow() }
    }
    private fun showOverflow() {
        menu?.dismiss()
        menu = PopupMenu(context, overflow).also { popup ->
            for (index in 0 until secondary.childCount) {
                val button = secondary.getChildAt(index) as? Button ?: continue
                if (button.visibility != View.VISIBLE) continue
                popup.menu.add(button.text.takeIf { it.isNotBlank() } ?: button.contentDescription).apply {
                    isEnabled = button.isEnabled
                    if (button is ToggleButton) { isCheckable = true; isChecked = button.isChecked }
                    setOnMenuItemClickListener {
                        // State may change while the menu is open (recording/cancel).
                        if (button.isEnabled && button.visibility == View.VISIBLE) button.performClick()
                        true
                    }
                }
            }
            popup.show()
        }
    }
    private fun natural(view: View, includeHidden: Boolean = false): Int {
        if (!includeHidden && view.visibility == View.GONE) return 0
        view.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        return view.measuredWidth
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val p = natural(primary)
        val params = natural(parameters)
        val actions = natural(secondary, true)
        val required = natural(mandatory)
        val more = natural(overflow, true)
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED)
            p + params + actions + required + paddingLeft + paddingRight else MeasureSpec.getSize(widthMeasureSpec)
        val available = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        mode = ToolbarLayoutPolicy.choose(available, p, params, actions, more, required)
        val collapsed = mode != ToolbarLayoutPolicy.Mode.INLINE
        if (!collapsed) { menu?.dismiss(); menu = null }
        secondary.visibility = if (collapsed) View.GONE else View.VISIBLE
        overflow.visibility = if (collapsed) View.VISIBLE else View.GONE
        val actionWidth = if (collapsed) more else actions
        primary.measure(MeasureSpec.makeMeasureSpec(minOf(p, (available - actionWidth - required).coerceAtLeast(0)), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        val remaining = (available - primary.measuredWidth - actionWidth - required).coerceAtLeast(0)
        parameters.measure(MeasureSpec.makeMeasureSpec(if (mode == ToolbarLayoutPolicy.Mode.WRAPPED_PARAMETERS) available else remaining,
            MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        firstRowHeight = maxOf(primary.measuredHeight,
            if (collapsed) overflow.measuredHeight else secondary.measuredHeight,
            if (mandatory.visibility == View.GONE) 0 else mandatory.measuredHeight,
            if (mode == ToolbarLayoutPolicy.Mode.WRAPPED_PARAMETERS) 0 else parameters.measuredHeight)
        val height = paddingTop + firstRowHeight + paddingBottom +
            if (mode == ToolbarLayoutPolicy.Mode.WRAPPED_PARAMETERS) parameters.measuredHeight else 0
        setMeasuredDimension(View.resolveSize(width, widthMeasureSpec), View.resolveSize(height, heightMeasureSpec))
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        fun place(view: View, x: Int, width: Int = view.measuredWidth) {
            val y = paddingTop + (firstRowHeight - view.measuredHeight) / 2
            view.layout(x, y, x + width, y + view.measuredHeight)
        }
        place(primary, paddingLeft)
        if (mode == ToolbarLayoutPolicy.Mode.WRAPPED_PARAMETERS) {
            val y = paddingTop + firstRowHeight
            parameters.layout(paddingLeft, y, right - left - paddingRight, y + parameters.measuredHeight)
        } else place(parameters, paddingLeft + primary.measuredWidth)
        var x = right - left - paddingRight
        val actions = if (mode == ToolbarLayoutPolicy.Mode.INLINE) secondary else overflow
        x -= actions.measuredWidth; place(actions, x)
        if (mandatory.visibility != View.GONE) { x -= mandatory.measuredWidth; place(mandatory, x) }
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        if (visibility != View.VISIBLE) { menu?.dismiss(); menu = null }
        super.onWindowVisibilityChanged(visibility)
    }
    override fun onDetachedFromWindow() { menu?.dismiss(); menu = null; super.onDetachedFromWindow() }
}
