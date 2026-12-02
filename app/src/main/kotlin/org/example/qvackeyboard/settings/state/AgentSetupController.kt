package org.example.qvackeyboard.settings.state

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

internal enum class AgentSetupOperation { CHECK, JOIN, LINK_DEVICE, CANCELLING, SAVE, REVOKE, DISCARD_DEVICE }
internal class AgentSetupProposal

internal sealed interface AgentSetupMessage {
    data object Checking : AgentSetupMessage
    data object Joining : AgentSetupMessage
    data object LinkingDevice : AgentSetupMessage
    data class DeviceLinked(val inspection: WorkspaceInspection) : AgentSetupMessage
    data object DeviceApprovalSaved : AgentSetupMessage
    data class Checked(val inspection: WorkspaceInspection) : AgentSetupMessage
    data object DeviceInterrupted : AgentSetupMessage
    data object Cancelled : AgentSetupMessage
    data object Saved : AgentSetupMessage
    data object DeviceReplicaRemoved : AgentSetupMessage
    data object LocalPairingErased : AgentSetupMessage
    data object Left : AgentSetupMessage
    data object DisconnectUnconfirmed : AgentSetupMessage
    data class Failed(val code: FailureCode, val linkingDevice: Boolean = false) : AgentSetupMessage
}
internal data class AgentSetupState(val saved: Outcome<ApprovedAgent?>? = null,
    val operation: AgentSetupOperation? = null, val proposal: AgentSetupProposal? = null,
    val deviceLinkRetryAvailable: Boolean = false, val consent: Boolean = false, val guideExpanded: Boolean = false, val message: AgentSetupMessage? = null) {
    val busy get() = operation != null
    val checking get() = operation == AgentSetupOperation.CHECK || operation == AgentSetupOperation.JOIN || operation == AgentSetupOperation.LINK_DEVICE
    val canSave get() = !busy && proposal != null && consent
    val canPairDevice get() = !busy && (hasApproval || deviceLinkRetryAvailable)
    val hasApproval get() = (saved as? Outcome.Success)?.value != null
}

/** Page-owned, UI-thread orchestration. Enrollment proposes metadata; only an
 * explicit consent to that exact proposal can issue a persisted input grant. */
internal class AgentSetupController(private val owner: CoroutineScope, private val settings: AgentApprovalRepository,
    private val inspect: suspend () -> Outcome<WorkspaceReview>, private val leave: suspend () -> Outcome<WorkspaceRemoval>,
    private val approvalName: ApprovalName, private val discardDevice: suspend () -> Outcome<Unit>,
    redeem: (suspend () -> Outcome<WorkspaceReview>)? = null,
    hasScanNotice: Boolean = false, linkDevice: Boolean = false,
    private val stopPairing: suspend () -> Unit = {}, private val releaseReview: () -> Unit = {}) {
    private val mutableState = MutableStateFlow(AgentSetupState(guideExpanded =
        settings.approved() == null && redeem == null && !hasScanNotice))
    val state = mutableState.asStateFlow()
    private var reviewed: WorkspaceReview? = null
    private var active: Any? = null
    private var verification: Job? = null

    init {
        owner.launch {
            var loaded = false
            settings.state.collect { approval ->
                val saved = approval.saved
                ensureActive()
                val hideGuide = !loaded && saved != null && (saved as? Outcome.Success)?.value != null
                if (saved != null) loaded = true
                mutableState.value = state.value.copy(saved = saved, deviceLinkRetryAvailable = approval.deviceLinkRetryTarget != null,
                    guideExpanded = if (hideGuide) false else state.value.guideExpanded)
            }
        }
        owner.launch { settings.load() }
        redeem?.let { verify(if (linkDevice) AgentSetupOperation.LINK_DEVICE else AgentSetupOperation.JOIN, it) }
    }

    fun toggleGuide() {
        if (owner.isActive) mutableState.value = state.value.copy(guideExpanded = !state.value.guideExpanded)
    }
    fun consent(expected: AgentSetupProposal?, accepted: Boolean) {
        if (owner.isActive && !state.value.busy && expected != null && state.value.proposal === expected)
            mutableState.value = state.value.copy(consent = accepted)
    }
    fun check() {
        if (!owner.isActive || state.value.busy) return
        releaseReview()
        verify(AgentSetupOperation.CHECK, inspect)
    }
    fun cancel() {
        if (!owner.isActive || !state.value.checking) return
        val kind = state.value.operation
        val stopped = verification
        val message = if (kind == AgentSetupOperation.LINK_DEVICE) AgentSetupMessage.DeviceInterrupted
            else AgentSetupMessage.Cancelled
        val ticket = begin(AgentSetupOperation.CANCELLING, message)
        owner.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                stopped?.cancel()
                if (kind != AgentSetupOperation.CHECK) {
                    stopPairing()
                    releaseReview()
                }
                stopped?.join()
            } finally { finish(ticket) }
        }
    }

    private fun verify(kind: AgentSetupOperation, operation: suspend () -> Outcome<WorkspaceReview>) {
        if (!owner.isActive || state.value.busy) return
        val ticket = begin(kind, when (kind) {
            AgentSetupOperation.LINK_DEVICE -> AgentSetupMessage.LinkingDevice
            AgentSetupOperation.JOIN -> AgentSetupMessage.Joining
            else -> AgentSetupMessage.Checking
        })
        mutableState.value = state.value.copy(guideExpanded = false)
        // Cancellation must enter finally even before a queued dispatcher runs.
        verification = owner.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val result = operation()
                ensureActive()
                if (!isCurrent(ticket)) return@launch
                when (result) {
                    is Outcome.Failed -> report(AgentSetupMessage.Failed(result.code, kind == AgentSetupOperation.LINK_DEVICE))
                    is Outcome.Success -> {
                        reviewed = result.value
                        mutableState.value = state.value.copy(proposal = AgentSetupProposal(),
                            message = if (kind == AgentSetupOperation.LINK_DEVICE) AgentSetupMessage.DeviceLinked(result.value.inspection)
                                else AgentSetupMessage.Checked(result.value.inspection))
                    }
                }
            } catch (cancelled: CancellationException) {
                if (isCurrent(ticket)) {
                    report(if (kind == AgentSetupOperation.LINK_DEVICE) AgentSetupMessage.DeviceInterrupted else AgentSetupMessage.Cancelled)
                }
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent(ticket)) report(AgentSetupMessage.Failed(FailureCode.REMOTE_PROTOCOL_FAILED, kind == AgentSetupOperation.LINK_DEVICE))
            } finally { finish(ticket) }
        }
    }

    fun save(expected: AgentSetupProposal?) {
        if (expected == null || !owner.isActive || !state.value.canSave || state.value.proposal !== expected) return
        val exact = reviewed ?: return
        val linkedDevice = state.value.message is AgentSetupMessage.DeviceLinked
        val ticket = begin(AgentSetupOperation.SAVE, null)
        owner.launch {
            try {
                val result = exact.approve(approvalName)
                ensureActive()
                if (isCurrent(ticket)) report(when (result) {
                    is Outcome.Success -> {
                        releaseReview()
                        if (linkedDevice) AgentSetupMessage.DeviceApprovalSaved else AgentSetupMessage.Saved
                    }
                    is Outcome.Failed -> AgentSetupMessage.Failed(result.code)
                })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (isCurrent(ticket)) report(AgentSetupMessage.Failed(FailureCode.STORAGE_FAILED)) }
            finally { finish(ticket) }
        }
    }

    fun discardIncompleteDevice() {
        if (!owner.isActive || state.value.busy || !state.value.deviceLinkRetryAvailable) return
        val ticket = begin(AgentSetupOperation.DISCARD_DEVICE, null)
        owner.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                releaseReview()
                val result = discardDevice()
                if (isCurrent(ticket)) report(when (result) {
                    is Outcome.Success -> AgentSetupMessage.DeviceReplicaRemoved
                    is Outcome.Failed -> AgentSetupMessage.Failed(result.code)
                })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (isCurrent(ticket)) report(AgentSetupMessage.Failed(FailureCode.STORAGE_FAILED)) }
            finally { finish(ticket) }
        }
    }

    fun revoke() {
        if (!owner.isActive || state.value.busy) return
        val ticket = begin(AgentSetupOperation.REVOKE, null)
        owner.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                releaseReview()
                val departure = leave()
                ensureActive()
                if (isCurrent(ticket)) report(when (departure) {
                    is Outcome.Success -> when (departure.value) {
                        WorkspaceRemoval.MEMBER_LEAVE_ACKNOWLEDGED -> AgentSetupMessage.Left
                        WorkspaceRemoval.LOCAL_ONLY -> AgentSetupMessage.LocalPairingErased
                    }
                    is Outcome.Failed -> if (departure.code == FailureCode.STORAGE_FAILED)
                        AgentSetupMessage.Failed(departure.code) else AgentSetupMessage.DisconnectUnconfirmed
                })
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (isCurrent(ticket)) report(AgentSetupMessage.Failed(FailureCode.STORAGE_FAILED)) }
            finally { finish(ticket) }
        }
    }

    private fun begin(operation: AgentSetupOperation, message: AgentSetupMessage?): Any {
        reviewed = null
        val ticket = Any().also { active = it }
        mutableState.value = state.value.copy(operation = operation, proposal = null, consent = false,
            message = message ?: state.value.message)
        return ticket
    }
    private fun isCurrent(ticket: Any) = owner.isActive && active === ticket
    private fun report(message: AgentSetupMessage) { mutableState.value = state.value.copy(message = message) }
    private fun finish(ticket: Any) {
        if (!isCurrent(ticket)) return
        active = null
        mutableState.value = state.value.copy(operation = null)
    }
}
