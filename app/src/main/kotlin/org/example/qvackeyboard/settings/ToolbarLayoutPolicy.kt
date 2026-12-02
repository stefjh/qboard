package org.example.qvackeyboard.settings

/** Content widths, not phone models or font-scale breakpoints, determine fallback. */
internal object ToolbarLayoutPolicy {
    enum class Mode { INLINE, OVERFLOW, WRAPPED_PARAMETERS }
    fun choose(available: Int, primary: Int, parameters: Int, secondary: Int, overflow: Int, mandatory: Int): Mode {
        require(listOf(available, primary, parameters, secondary, overflow, mandatory).all { it >= 0 })
        if (primary.toLong() + parameters + secondary + mandatory <= available) return Mode.INLINE
        if (parameters == 0 || primary.toLong() + parameters + overflow + mandatory <= available) return Mode.OVERFLOW
        return Mode.WRAPPED_PARAMETERS
    }
}
