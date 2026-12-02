package org.example.qvackeyboard.settings.panels

import android.content.Context
import android.view.View
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.example.qvackeyboard.R

/** Local packaged notices. Reads use the page's lifetime and never open a network or WebView. */
internal class AboutPanel(context: Context, ui: SettingsWidgets, scope: CoroutineScope) {
    val view = ui.column().apply {
        addView(ui.text(context.getString(R.string.about_title), true))
        addView(ui.text(context.getString(R.string.about_independent)))
        for ((title, asset) in listOf(
            R.string.about_privacy to "privacy.txt",
            R.string.about_license to "licenses/QBoard-LICENSE.txt",
            R.string.about_notices to "licenses/QBoard-NOTICE.txt",
            R.string.about_font to "licenses/Geist-OFL.txt",
            R.string.about_runtime_license to "qvac/LICENSE",
            R.string.about_runtime_notices to "qvac/NOTICE",
            R.string.about_core_license to "licenses/qvac-core-LICENSE.txt",
            R.string.about_core_notices to "licenses/qvac-core-NOTICE.txt",
            R.string.about_guest_notices to "licenses/qvac-guest-NOTICES.txt",
            R.string.about_guest_changes to "licenses/qvac-core-MODIFICATIONS.txt",
            R.string.about_mpl to "licenses/MPL-2.0.txt",
            R.string.about_mpl_sources to "licenses/QVAC-MPL-NOTICES.txt",
        )) {
            // SDK-free checks do not package the optional runtime documents.
            if (!runCatching { context.assets.open(asset).use { } }.isSuccess) continue
            val body = ui.text("").apply { setTextIsSelectable(true) }
            val panel = ui.column().apply { visibility = View.GONE }
            val pageLabel = ui.text("")
            var document: NoticeDocument? = null
            var loading = false
            var page = 0
            val previous = ui.button(context.getString(R.string.notice_previous)) {}
            val next = ui.button(context.getString(R.string.notice_next)) {}
            fun render() {
                val ready = document ?: return
                body.text = ready.page(page)
                pageLabel.text = context.getString(R.string.notice_page, page + 1, ready.pages)
                previous.isEnabled = page > 0; next.isEnabled = page + 1 < ready.pages
            }
            previous.setOnClickListener { page--; render() }
            next.setOnClickListener { page++; render() }
            panel.addView(pageLabel); panel.addView(body); panel.addView(previous); panel.addView(next)
            addView(ui.button(context.getString(title)) {
                if (panel.visibility == View.VISIBLE) panel.visibility = View.GONE
                else {
                    panel.visibility = View.VISIBLE
                    if (document != null) render()
                    else if (!loading) scope.launch {
                        loading = true
                        previous.isEnabled = false; next.isEnabled = false
                        body.setText(R.string.notice_loading)
                        try {
                            document = withContext(Dispatchers.IO) {
                                NoticeDocument(context.assets.open(asset).bufferedReader().use { it.readText() })
                            }
                            render()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { body.setText(R.string.about_notice_unavailable) }
                        finally { loading = false }
                    }
                }
            })
            addView(panel)
        }
    }
}
