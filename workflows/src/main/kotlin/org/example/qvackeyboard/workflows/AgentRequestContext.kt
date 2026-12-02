package org.example.qvackeyboard.workflows

import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/** One phone-clock snapshot for a draft and all of its clarifications. The
 * desktop's location must not silently change what the user meant by tomorrow. */
data class AgentRequestContext(val instant: Instant, val timeZone: ZoneId) {
    val localDateTime: String = instant.atZone(timeZone).toOffsetDateTime().toString()

    init { require(instant.atZone(timeZone).year in 1970..9999 && timeZone.id.length <= 128) }

    override fun toString() = "AgentRequestContext([phone-time])"

    companion object {
        fun capture(clock: Clock = Clock.systemDefaultZone()) = AgentRequestContext(clock.instant(), clock.zone)
    }
}
