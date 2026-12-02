package org.example.qvackeyboard.settings

import android.content.res.ColorStateList
import android.view.View
import android.widget.Button
import android.widget.TextView
import org.example.qvackeyboard.R
import org.example.qvackeyboard.workflows.RouteExposure

/** Paints metadata only; retains neither input nor inference ownership. */
class ExposureBadgeRenderer(private val badge: TextView) {
    private var rendered: RouteExposure? = null
    fun render(route: RouteExposure): ExposureStyle {
        val style = ExposurePresentation.style(route.assessment)
        if (rendered != route) {
            val context = badge.context
            val label = route.label ?: context.getString(R.string.exposure_server_label)
            badge.text = context.getString(style.badge, label)
            badge.setTextColor(context.getColor(style.accent))
            val detail = context.getString(R.string.exposure_badge_description, badge.text, context.getString(style.detail))
            badge.contentDescription = detail
            badge.tooltipText = detail
            rendered = route
        }
        return style
    }
}

class KeyboardExposureRenderer(private val surface: View, badge: TextView, private val listen: Button) {
    private val badges = ExposureBadgeRenderer(badge)
    private var band: org.example.qvackeyboard.core.ExposureBand? = null
    fun render(route: RouteExposure): ExposureStyle {
        val style = badges.render(route)
        if (band != route.assessment.band) {
            val context = surface.context
            surface.setBackgroundColor(context.getColor(style.background))
            listen.backgroundTintList = ColorStateList.valueOf(context.getColor(style.accent))
            listen.compoundDrawableTintList = ColorStateList.valueOf(context.getColor(style.onAccent))
            listen.setTextColor(context.getColor(style.onAccent))
            band = route.assessment.band
        }
        return style
    }
}
