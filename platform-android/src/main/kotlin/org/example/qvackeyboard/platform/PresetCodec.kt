package org.example.qvackeyboard.platform

import java.io.DataInputStream
import java.io.DataOutputStream
import org.example.qvackeyboard.core.*

internal object PresetCodec {
    private const val VERSION_1 = 0x51425031
    private const val VERSION_2 = 0x51425032
    private const val MAX_PRESETS = 32

    class Decoded(val items: List<PromptPreset>, val legacy: Boolean)

    fun read(input: DataInputStream): Decoded {
        val legacy = when (input.readInt()) {
            VERSION_1 -> true
            VERSION_2 -> false
            else -> error("Unknown preset format")
        }
        val count = input.readInt()
        require(count in 0..MAX_PRESETS)
        val items = List(count) {
            val id = PresetId(input.readUTF())
            val revision = input.readLong()
            val name = PrivateText(input.readUTF())
            val processing = readProcessing(input, legacy)
            val parameters = if (legacy) emptyList() else {
                val parameterCount = input.readInt()
                require(parameterCount in 0..8)
                List(parameterCount) { readParameter(input) }
            }
            PromptPreset(id, revision, name, processing, parameters).also(PresetValidation::requireValid)
        }
        require(input.read() == -1)
        require(items.distinctBy { it.id }.size == count)
        return Decoded(items, legacy)
    }

    fun write(out: DataOutputStream, items: List<PromptPreset>) {
        require(items.size <= MAX_PRESETS && items.distinctBy { it.id }.size == items.size)
        items.forEach(PresetValidation::requireValid)
        out.writeInt(VERSION_2)
        out.writeInt(items.size)
        for (preset in items) {
            out.writeUTF(preset.id.value)
            out.writeLong(preset.revision)
            out.writeUTF(preset.name.value)
            writeProcessing(out, preset.processing)
            out.writeInt(preset.parameters.size)
            preset.parameters.forEach { writeParameter(out, it) }
        }
    }

    private fun readProcessing(input: DataInputStream, legacy: Boolean): PresetProcessing {
        // V1 stored a boolean for pass-through versus transform.
        val tag = if (legacy) {
            if (input.readBoolean()) 1 else 0
        } else {
            input.readInt()
        }
        return when (tag) {
            0 -> PresetProcessing.PassThrough
            1 -> PresetProcessing.Transform(PrivateText(input.readUTF()))
            2 -> PresetProcessing.Translate(input.readUTF(), input.readUTF())
            else -> error("Unknown preset processing")
        }
    }

    private fun writeProcessing(out: DataOutputStream, processing: PresetProcessing) {
        when (processing) {
            PresetProcessing.PassThrough -> out.writeInt(0)
            is PresetProcessing.Transform -> {
                out.writeInt(1)
                out.writeUTF(processing.instruction.value)
            }
            is PresetProcessing.Translate -> {
                out.writeInt(2)
                out.writeUTF(processing.sourceParameter)
                out.writeUTF(processing.targetParameter)
            }
        }
    }

    private fun readParameter(input: DataInputStream): PresetParameter {
        val id = input.readUTF()
        val label = input.readUTF()
        val defaultValue = input.readUTF()
        val choiceCount = input.readInt()
        require(choiceCount in 1..32)
        val choices = List(choiceCount) { ParameterChoice(input.readUTF(), input.readUTF()) }
        return PresetParameter(id, label, choices, defaultValue)
    }

    private fun writeParameter(out: DataOutputStream, parameter: PresetParameter) {
        out.writeUTF(parameter.id)
        out.writeUTF(parameter.label)
        out.writeUTF(parameter.defaultValue)
        out.writeInt(parameter.choices.size)
        for (choice in parameter.choices) {
            out.writeUTF(choice.value)
            out.writeUTF(choice.label)
        }
    }
}
