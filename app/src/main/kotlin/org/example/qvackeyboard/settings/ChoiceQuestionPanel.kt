package org.example.qvackeyboard.settings

import android.content.Context
import android.view.View
import android.widget.*
import org.example.qvackeyboard.core.ParameterChoice
import org.example.qvackeyboard.core.OperationId
import org.example.qvackeyboard.R

/** One ephemeral bounded question, outside persistence and editor/input ownership. */
internal class ChoiceQuestionPanel(context: Context) {
    val view = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
    private val title = TextView(context)
    private val selector = Spinner(context)
    private val confirm = Button(context).apply { setText(R.string.continue_action) }
    private var key: Pair<OperationId, Long>? = null
    init { view.addView(title); view.addView(selector); view.addView(confirm) }
    fun show(operation: OperationId, prompt: String, choices: List<ParameterChoice>, ticket: Long,
        placeholder: Int = R.string.language_once, confirmLabel: Int = R.string.continue_action, answer: (String) -> Unit) {
        val next = operation to ticket
        if (key == next) return
        key = next
        title.text = prompt
        selector.visibility = View.VISIBLE
        selector.contentDescription = prompt
        selector.adapter = ArrayAdapter(view.context, android.R.layout.simple_spinner_dropdown_item,
            listOf(view.context.getString(placeholder)) + choices.map { it.label })
        selector.setSelection(0)
        confirm.setText(confirmLabel)
        confirm.isEnabled = false
        selector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) { confirm.isEnabled = false }
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                confirm.isEnabled = position > 0
            }
        }
        confirm.setOnClickListener {
            choices.getOrNull(selector.selectedItemPosition - 1)?.let { confirm.isEnabled = false; answer(it.value) }
        }
        view.visibility = View.VISIBLE
    }
    fun showInsertion(operation: OperationId, ticket: Long, candidate: String, insert: () -> Unit) {
        val next = operation to ticket
        if (key == next) return
        key = next
        title.text = candidate
        selector.onItemSelectedListener = null
        selector.visibility = View.GONE
        confirm.setText(R.string.agent_insert_text)
        confirm.isEnabled = true
        confirm.setOnClickListener { confirm.isEnabled = false; insert() }
        view.visibility = View.VISIBLE
    }

    fun hide() { key = null; view.visibility = View.GONE; confirm.setOnClickListener(null); selector.onItemSelectedListener = null }
}
