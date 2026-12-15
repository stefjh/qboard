package org.example.qvackeyboard.settings.panels

import org.example.qvackeyboard.R

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.*
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*

/** Apply tone on every transition so a repaired error cannot leave normal text red. */
internal fun TextView.showStatus(value: String, error: Boolean, normalColor: Int = R.color.keyboard_text) {
    val color = context.getColor(if (error) R.color.status_error else normalColor)
    if (currentTextColor != color) setTextColor(color)
    if (text != value) text = value
}

/** Only the next setup action is emphasized. Restore the theme when the step changes. */
internal class SetupHighlight {
    private var restore: (() -> Unit)? = null

    fun show(button: Button?) {
        restore?.invoke()
        restore = null
        if (button == null) return
        val background = button.backgroundTintList
        val text = button.textColors
        val font = button.typeface
        restore = {
            button.backgroundTintList = background
            button.setTextColor(text)
            button.typeface = font
        }
        button.backgroundTintList = ColorStateList.valueOf(button.context.getColor(R.color.keyboard_accent))
        button.setTextColor(button.context.getColor(R.color.keyboard_on_accent))
        button.typeface = Typeface.create(font, Typeface.BOLD)
    }
}

/** Shared native controls. Configuration text must never enter Android saved view state. */
internal class SettingsWidgets(
    private val context: Context,
    private val dispatch: (() -> Unit) -> Unit = { it() },
) {
    companion object {
        fun enabled(view: View, enabled: Boolean) {
            view.isEnabled = enabled
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) enabled(view.getChildAt(i), enabled)
        }
    }
    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun text(value: String, heading: Boolean = false) = TextView(context).apply {
        text = value; textSize = if (heading) 20f else 14f
        setPadding(0, dp(8), 0, dp(8))
    }
    fun button(label: String, action: () -> Unit) = Button(context).apply {
        text = label; isAllCaps = false; minHeight = dp(48)
        setOnClickListener { dispatch(action) }
    }
    fun field(label: String, value: String, limit: Int, multiline: Boolean = false, changed: ((String) -> Unit)? = null): Pair<LinearLayout, EditText> {
        val input = EditText(context).apply {
            id = View.generateViewId(); isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
            filters = arrayOf(InputFilter.LengthFilter(limit)); minHeight = dp(48)
            if (multiline) { minLines = 3; maxLines = 8 }
            setText(value)
            if (changed != null) addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { dispatch { changed(s.toString()) } }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        return column().apply {
            addView(text(label).apply { labelFor = input.id }); addView(input)
        } to input
    }
    fun choices(label: String, values: List<String>, selected: Int, changed: (Int) -> Unit): LinearLayout = column().apply {
        val spinner = Spinner(context).apply {
            id = View.generateViewId(); contentDescription = label
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, values)
            setSelection(selected.coerceIn(0, (values.size - 1).coerceAtLeast(0)))
            var current = selectedItemPosition
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val visible = selectedItemPosition
                    if (visible != current) {
                        current = visible
                        dispatch { changed(visible) }
                    }
                }
            }
        }
        addView(text(label).apply { labelFor = spinner.id }); addView(spinner)
    }
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
}
