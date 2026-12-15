package org.example.qvackeyboard.presentation

import android.content.Context
import org.example.qvackeyboard.R
import org.example.qvackeyboard.core.LocalModelDescriptor

internal fun modelDescription(context: Context, model: LocalModelDescriptor): String {
    val resource = when (model.id.value) {
        "transcribepsy2-0.6b-q4" -> R.string.model_description_transcribepsy2_0_6b_q4
        "transcribepsy2-250m-eu-sub-q4" -> R.string.model_description_transcribepsy2_250m_eu_sub_q4
        "transcribepsy-eu-full-q8" -> R.string.model_description_transcribepsy_eu_full_q8
        "transcribepsy-eu-q8" -> R.string.model_description_transcribepsy_eu_q8
        "whisper-tiny-q8-probe" -> R.string.model_description_whisper_tiny_q8_probe
        "whisper-base-q8" -> R.string.model_description_whisper_base_q8
        "whisper-tiny-en-q8" -> R.string.model_description_whisper_tiny_en_q8
        "parakeet-tdt-v3-q8" -> R.string.model_description_parakeet_tdt_v3_q8
        "moss-transcribe-diarize-q8" -> R.string.model_description_moss_transcribe_diarize_q8
        "qwen3-5-0-8b-q4" -> R.string.model_description_qwen3_5_0_8b_q4
        "qwen3-5-2b-q4" -> R.string.model_description_qwen3_5_2b_q4
        "translatepsy-euronano-base-memory" -> R.string.model_description_translatepsy_euronano_base_memory
        else -> return model.description
    }
    return context.getString(resource)
}
