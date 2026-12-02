package org.example.qvackeyboard.runtime

import org.example.qvackeyboard.core.Outcome

/** Pure, nonthrowing compatibility check for one requested logical model.
 * Catalog inspection cannot start a worker or make another entry unusable. */
internal fun interface ModelQualification {
    fun check(model: ApprovedModel): Outcome<Unit>
}
