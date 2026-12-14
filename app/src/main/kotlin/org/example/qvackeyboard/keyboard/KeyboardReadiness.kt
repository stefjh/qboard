package org.example.qvackeyboard.keyboard

import kotlinx.coroutines.CancellationException
import org.example.qvackeyboard.R
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

/** A malformed saved manual choice must leave the repair controls available, without adopting a substitute. */
internal fun previewSpeechModel(settings: VoiceSettings, config: VoiceConfiguration): Outcome<LocalModelDescriptor?> =
    try { Outcome.Success(settings.speechModel(config)) }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { Outcome.Failed(FailureCode.STORAGE_FAILED) }

internal enum class InputControl(val voiceAction: Boolean = false) {
    LISTEN, SELECTION, ASK_AGENT(true),
}

/** These destinations open local settings only. A click never runs a remote check or submits input. */
internal enum class KeyboardSettingsPage(val button: Int) {
    VOICE(R.string.keyboard_fix_voice), TEXT(R.string.keyboard_fix_text),
    MODELS(R.string.keyboard_fix_models), AGENT(R.string.keyboard_fix_agent),
}

internal sealed interface ReadinessFix {
    data object Retry : ReadinessFix
    data class Model(val model: LocalModelDescriptor) : ReadinessFix
    data class Settings(val page: KeyboardSettingsPage) : ReadinessFix
}

internal data class ReadinessIssue(val message: Int, val fix: ReadinessFix? = null,
    val installation: ModelInstallation? = null) {
    val blocking: Boolean get() = this != Checking
    companion object { val Checking = ReadinessIssue(R.string.keyboard_checking_requirements) }
}

internal fun agentRepair(code: FailureCode): ReadinessIssue? = when (code) {
    FailureCode.PROVIDER_CHANGED, FailureCode.DELEGATION_POLICY_REJECTED,
    FailureCode.WORKSPACE_NOT_READY, FailureCode.WORKSPACE_AGENT_NOT_READY ->
        ReadinessIssue(R.string.keyboard_agent_recheck, ReadinessFix.Settings(KeyboardSettingsPage.AGENT))
    else -> null
}

internal data class SpeechReadiness(val model: LocalModelDescriptor? = null,
    val issue: ReadinessIssue? = ReadinessIssue.Checking, val language: LanguagePreference.Explicit? = null) {
    /** A failed check must never reuse an earlier language or invent Auto for a new recording. */
    fun inputPlan(limits: ProcessingLimits): VoiceInputPlan? {
        if (issue != null || model == null || language == null) return null
        return VoiceInputPlan(language, ModelSelection.Selected(model.id), limits)
    }
}

/** The action selects its prerequisites. Presence of a configured model or provider is not a prerequisite by itself. */
internal data class KeyboardReadiness(
    val required: InferenceRequirements = InferenceRequirements(false, false),
    val speech: SpeechReadiness = SpeechReadiness(),
    val text: ReadinessIssue? = ReadinessIssue.Checking,
    val translation: ReadinessIssue? = ReadinessIssue.Checking,
) {
    /** A later-stage failure cannot invalidate a prerequisite already verified for this generation. */
    fun failPending(): KeyboardReadiness {
        val failed = ReadinessIssue(R.string.keyboard_readiness_failed, ReadinessFix.Retry)
        fun finish(issue: ReadinessIssue?) = if (issue == ReadinessIssue.Checking) failed else issue
        return copy(speech = speech.copy(issue = finish(speech.issue)), text = finish(text), translation = finish(translation))
    }

    fun blocker(control: InputControl, processing: PresetProcessing?, values: Map<String, String>, microphoneGranted: Boolean): ReadinessIssue? {
        if (!control.voiceAction) {
            val translation = processing as? PresetProcessing.Translate
            if (translation != null) {
                if (values[translation.sourceParameter].isNullOrBlank()) return ReadinessIssue(R.string.keyboard_choose_source)
                if (values[translation.targetParameter].isNullOrBlank()) return ReadinessIssue(R.string.keyboard_choose_target)
            }
        }
        if (control != InputControl.SELECTION && !microphoneGranted)
            return ReadinessIssue(R.string.keyboard_microphone_required, ReadinessFix.Settings(KeyboardSettingsPage.VOICE))
        return issue(control)
    }

    fun issue(control: InputControl): ReadinessIssue? {
        if (control != InputControl.SELECTION && speech.issue != null) return speech.issue
        if (control.voiceAction) return null
        if (required.translation && translation != null) return translation
        return text.takeIf { required.text }
    }
}

/** Shared presentation checks consume capabilities, never an Application or runtime implementation. */
internal class KeyboardReadinessChecks(private val models: LocalModelManagement, private val settings: ModelSettings,
    private val planText: (ModelSelection, ProcessingLimits) -> Outcome<InferencePlan>) {
    /** Home setup and keyboard use the same recommendation and artifact verification. */
    suspend fun checkSpeechReadiness(): SpeechReadiness {
        val config = try { settings.voiceConfiguration() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return invalidVoiceSettings() }
        if (config.language == null) return SpeechReadiness(issue = ReadinessIssue(R.string.keyboard_spoken_language_required,
            ReadinessFix.Settings(KeyboardSettingsPage.VOICE)))
        val model = when (val preview = previewSpeechModel(settings, config)) {
            is Outcome.Failed -> return invalidVoiceSettings()
            is Outcome.Success -> preview.value
        }
        return try {
            when {
                model == null -> SpeechReadiness(issue = ReadinessIssue(R.string.keyboard_model_unsupported,
                    ReadinessFix.Settings(KeyboardSettingsPage.VOICE)))
                else -> SpeechReadiness(model, verificationIssue(model,
                    ReadinessIssue(R.string.keyboard_speech_required, ReadinessFix.Model(model))), config.language)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { SpeechReadiness(issue = modelCheckFailed()) }
    }

    /** Stage the checks so a slow text/translation model never hides speech readiness. */
    suspend fun checkKeyboardReadiness(required: InferenceRequirements,
        limits: ProcessingLimits, publish: (KeyboardReadiness) -> Boolean) {
        suspend fun checkModel(model: LocalModelDescriptor, message: Int): ReadinessIssue? =
            verificationIssue(model, ReadinessIssue(message, ReadinessFix.Model(model)))
        suspend fun check(block: suspend () -> ReadinessIssue?): ReadinessIssue? = try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { modelCheckFailed() }
        val initial = KeyboardReadiness(required)
        val speech = checkSpeechReadiness()
        val speechChecked = initial.copy(speech = speech)
        if (!publish(speechChecked)) return

        val translation = if (required.translation) check {
            val pack = settings.translationCatalog.firstOrNull()
            if (pack == null) modelCheckFailed()
            else checkModel(pack, R.string.keyboard_translation_required)
        } else null
        val translationChecked = speechChecked.copy(translation = translation)
        if (!publish(translationChecked)) return

        fun missingText(fix: ReadinessFix) = when {
            required.manualSourceAvoidsText -> ReadinessIssue(R.string.keyboard_translation_choose_language, fix)
            required.translation -> ReadinessIssue(R.string.keyboard_translation_text_required, fix)
            else -> ReadinessIssue(R.string.keyboard_text_required, fix)
        }
        val text = if (required.text) check {
            when (val plan = planText(ModelSelection.Recommended, limits)) {
                is Outcome.Failed -> if (plan.code == FailureCode.MODEL_MISSING)
                    missingText(ReadinessFix.Settings(KeyboardSettingsPage.MODELS))
                else ReadinessIssue(ProblemPresentation.message(SessionProblem.Failed(plan.code)),
                    ReadinessFix.Settings(KeyboardSettingsPage.TEXT))
                is Outcome.Success -> {
                    val route = plan.value.selection.text as? TextRoutePlan.Local
                    val id = (route?.model as? ModelSelection.Selected)?.model
                    val model = settings.textCatalog.singleOrNull { it.id == id }
                    if (route == null) null else if (model == null) modelCheckFailed()
                    else verificationIssue(model, missingText(ReadinessFix.Model(model)))
                }
            }
        } else null
        publish(translationChecked.copy(text = text))
    }

    private suspend fun verificationIssue(model: LocalModelDescriptor, missing: ReadinessIssue): ReadinessIssue? =
        when (models.verification(model.id)) {
            ModelInstallation.VERIFIED -> null
            ModelInstallation.MISSING -> missing.copy(installation = ModelInstallation.MISSING)
            ModelInstallation.INTEGRITY_MISMATCH -> ReadinessIssue(R.string.model_integrity_repair,
                ReadinessFix.Model(model), ModelInstallation.INTEGRITY_MISMATCH)
            ModelInstallation.INCOMPATIBLE -> ReadinessIssue(R.string.model_incompatible_runtime,
                ReadinessFix.Model(model), ModelInstallation.INCOMPATIBLE)
        }

    private fun modelCheckFailed() = ReadinessIssue(R.string.keyboard_model_check_failed,
        ReadinessFix.Settings(KeyboardSettingsPage.MODELS))

    private fun invalidVoiceSettings() = SpeechReadiness(issue = ReadinessIssue(R.string.keyboard_voice_settings_invalid,
        ReadinessFix.Settings(KeyboardSettingsPage.VOICE)))
}
