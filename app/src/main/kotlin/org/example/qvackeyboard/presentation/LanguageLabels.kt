package org.example.qvackeyboard.presentation

import android.content.Context
import java.util.Locale

internal fun languageLabel(context: Context, tag: String): String =
    Locale.forLanguageTag(tag).getDisplayLanguage(context.resources.configuration.locales[0] ?: Locale.getDefault())
