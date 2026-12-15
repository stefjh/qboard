package org.example.qvackeyboard.presentation

import android.content.Context
import org.example.qvackeyboard.R
import java.util.Locale

/** Use the resource-selected locale for language names, including the English fallback. */
internal fun languageLabel(context: Context, tag: String): String =
    Locale.forLanguageTag(tag).getDisplayLanguage(Locale.forLanguageTag(context.getString(R.string.interface_locale_tag)))
