package org.example.qvackeyboard.data

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.example.qvackeyboard.data.AgentSettingsCodec.Record
import org.example.qvackeyboard.core.*
import org.example.qvackeyboard.workflows.*

/** Membership changes revoke persisted input consent before the native adapter can act. */
internal class WorkspaceAccess(
    private val storage: ProviderProfileStorage,
    private val native: WorkspaceEnrollment,
    private val applicationScope: CoroutineScope,
) : AgentApprovalRepository, WorkspaceReviewSource {
    private inner class Review(val epoch: Long, override val inspection: WorkspaceInspection) : WorkspaceReview {
        override suspend fun approve(name: ApprovalName) = saveReviewed(this, name)
    }

    private var latestReview: Review? = null // Accessed while membership is held.
    private val generation = AtomicLong()
    private val grantLock = Any()
    private var approvedGeneration = 0L
    private val records = Mutex()
    private val membership = Mutex()
    private val mutable = MutableStateFlow(AgentApprovalState())
    override val state = mutable.asStateFlow()
    override fun approved(): ApprovedAgent? = (state.value.saved as? Outcome.Success)?.value

    fun inputGrant(): AgentInputGrant? = synchronized(grantLock) {
        val issued = state.value.revision
        val snapshot = approved() ?: return@synchronized null
        fun current() = synchronized(grantLock) {
            issued == state.value.revision && approvedGeneration == generation.get() && snapshot.sameDestination(approved())
        }
        if (current()) AgentInputGrant(snapshot, ::current) else null
    }

    private fun publish(saved: Outcome<ApprovedAgent?>?, renew: Boolean = false, retryTarget: AgentCandidate? = null) = synchronized(grantLock) {
        val revision = mutable.value.revision
        mutable.value = AgentApprovalState(if (renew) revision + 1 else revision, saved, retryTarget)
    }

    private fun changeMembership(): Long = synchronized(grantLock) {
        val epoch = generation.incrementAndGet()
        publish(mutable.value.saved, renew = true)
        epoch
    }

    private suspend fun <T> record(block: () -> Outcome<T>): Outcome<T> = withContext(Dispatchers.IO) {
        records.withLock {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                Outcome.Failed(FailureCode.STORAGE_FAILED).also { publish(it, renew = true) }
            }
        }
    }

    private fun write(raw: String) {
        storage.write(raw)
        check(storage.read() == raw)
    }

    private suspend fun readApproval(): Outcome<Boolean> = record {
        val stored = AgentSettingsCodec.decodeRecord(storage.read())
        publish(Outcome.Success((stored as? Record.Approved)?.grant),
            retryTarget = (stored as? Record.AwaitingReview)?.takeIf { it.linkingDevice }?.previous?.candidate)
        Outcome.Success(stored == Record.Disconnecting)
    }

    override suspend fun load() {
        if (readApproval() == Outcome.Success(true)) membership.withLock { finishDisconnect() }
    }

    private suspend fun saveReviewed(review: Review, name: ApprovalName): Outcome<Unit> =
        membership.withLock {
            update(renewAt = review.epoch) { current ->
                if (latestReview !== review || generation.get() != review.epoch) {
                    return@update Outcome.Failed(FailureCode.PROVIDER_CHANGED)
                }
                val candidate = review.candidate
                val previous = current?.takeIf {
                    it.candidate.identity == candidate.identity && it.candidate.endpoint == candidate.endpoint
                }
                Outcome.Success(ApprovedAgent(candidate, name, previous?.timeout ?: RequestTimeoutSeconds.DEFAULT,
                    previous?.replies ?: AgentReplyPreferences.DEFAULT))
            }
        }

    override fun preferencesFor(expected: ApprovedAgent): AgentPreferenceWriter {
        val issued = synchronized(grantLock) { state.value.revision }
        return AgentPreferenceWriter { timeout, replies ->
            update { current ->
                if (issued != state.value.revision || approvedGeneration != generation.get() ||
                    approved() !== expected || current != expected) {
                    Outcome.Failed(FailureCode.PROVIDER_CHANGED)
                } else {
                    Outcome.Success(expected.copy(timeout = timeout, replies = replies))
                }
            }
        }
    }

    private suspend fun update(renewAt: Long? = null, change: (ApprovedAgent?) -> Outcome<ApprovedAgent?>): Outcome<Unit> = record {
        val previous = when (val stored = AgentSettingsCodec.decodeRecord(storage.read())) {
            is Record.Approved -> stored.grant
            is Record.AwaitingReview -> {
                if (renewAt == null) return@record Outcome.Failed(FailureCode.PROVIDER_CHANGED)
                stored.previous
            }
            Record.Disconnecting -> return@record Outcome.Failed(FailureCode.WORKSPACE_NOT_READY)
        }
        when (val next = change(previous)) {
            is Outcome.Failed -> next
            is Outcome.Success -> {
                write(AgentSettingsCodec.encode(next.value))
                synchronized(grantLock) {
                    if (renewAt != null) approvedGeneration = renewAt
                    publish(next, renew = renewAt != null)
                }
                Outcome.Success(Unit)
            }
        }
    }

    suspend fun leave(): Outcome<WorkspaceRemoval> {
        changeMembership()
        return applicationScope.async(start = CoroutineStart.UNDISPATCHED) { disconnect() }.await()
    }

    private suspend fun disconnect(): Outcome<WorkspaceRemoval> {
        val intent = record {
            // Invalidate a review admitted between the UI action and this durable intent.
            changeMembership()
            write(AgentSettingsCodec.disconnecting)
            publish(Outcome.Success(null))
            Outcome.Success(Unit)
        }
        if (intent is Outcome.Failed) return intent
        return membership.withLock { finishDisconnect() }
    }

    /** Called with membership held. A second waiter must not erase a later pairing. */
    private suspend fun finishDisconnect(): Outcome<WorkspaceRemoval> {
        when (val pending = readApproval()) {
            is Outcome.Failed -> return pending
            is Outcome.Success -> if (!pending.value) return Outcome.Success(WorkspaceRemoval.LOCAL_ONLY)
        }
        val removed = try { native.leave() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { Outcome.Failed(FailureCode.CONNECTION_FAILED) }
        if (removed is Outcome.Failed) {
            publish(removed)
            return removed
        }
        return record {
            write(AgentSettingsCodec.encode(null))
            publish(Outcome.Success(null))
            removed
        }
    }

    private suspend fun requireFreshConsent(linkingDevice: Boolean): Outcome<ApprovedAgent?> = record {
        val previous = when (val stored = AgentSettingsCodec.decodeRecord(storage.read())) {
            is Record.Approved -> stored.grant
            is Record.AwaitingReview -> stored.previous
            Record.Disconnecting -> return@record Outcome.Failed(FailureCode.WORKSPACE_NOT_READY)
        }
        write(AgentSettingsCodec.awaitingReview(previous, linkingDevice))
        publish(Outcome.Success(null), retryTarget = previous?.candidate?.takeIf { linkingDevice })
        Outcome.Success(previous)
    }

    private suspend fun review(
        changesMembership: Boolean,
        linkingDevice: Boolean = false,
        operation: suspend (ApprovedAgent?) -> Outcome<WorkspaceInspection>,
    ): Outcome<WorkspaceReview> {
        val epoch = if (changesMembership) changeMembership() else generation.get()
        return membership.withLock {
            val ready = finishDisconnect()
            if (ready is Outcome.Failed) return@withLock ready
            if (generation.get() != epoch) return@withLock Outcome.Failed(FailureCode.PROVIDER_CHANGED)
            latestReview = null
            val previous = if (changesMembership) requireFreshConsent(linkingDevice) else Outcome.Success(approved())
            val target = when (previous) {
                is Outcome.Failed -> return@withLock previous
                is Outcome.Success -> previous.value
            }
            if (generation.get() != epoch) return@withLock Outcome.Failed(FailureCode.PROVIDER_CHANGED)
            when (val result = operation(target)) {
                is Outcome.Failed -> result
                is Outcome.Success -> {
                    if (generation.get() != epoch) return@withLock Outcome.Failed(FailureCode.PROVIDER_CHANGED)
                    val reviewed = Review(epoch, result.value)
                    latestReview = reviewed
                    Outcome.Success(reviewed)
                }
            }
        }
    }

    override suspend fun discardIncompleteDevice(): Outcome<Unit> = membership.withLock {
        val target = record {
            val pending = AgentSettingsCodec.decodeRecord(storage.read()) as? Record.AwaitingReview
            if (pending?.linkingDevice != true || pending.previous == null)
                return@record Outcome.Failed(FailureCode.WORKSPACE_NOT_READY)
            changeMembership()
            latestReview = null
            Outcome.Success(pending.previous)
        }
        val previous = when (target) {
            is Outcome.Failed -> return@withLock target
            is Outcome.Success -> target.value
        }
        val removed = try { native.discardDeviceReplica() } finally {
            withContext(kotlinx.coroutines.NonCancellable) { readApproval() }
        }
        if (removed is Outcome.Failed) return@withLock removed
        record {
            // A concurrent full disconnect can already own the durable intent.
            val stored = AgentSettingsCodec.decodeRecord(storage.read())
            if (stored !is Record.AwaitingReview || stored.previous != previous)
                return@record Outcome.Failed(FailureCode.PROVIDER_CHANGED)
            write(AgentSettingsCodec.awaitingReview(previous))
            publish(Outcome.Success(null))
            Outcome.Success(Unit)
        }
    }

    override suspend fun inspect() = review(false) { native.inspect() }
    override suspend fun join(invitation: String) = review(true) { native.join(invitation) }
    override suspend fun pairDevice(invitation: String): Outcome<WorkspaceReview> {
        val previous = approved()?.candidate ?: state.value.deviceLinkRetryTarget
        return review(true, linkingDevice = true) { saved ->
            val target = saved?.candidate
            when {
                target == null -> Outcome.Failed(FailureCode.WORKSPACE_PROJECT_REQUIRED)
                previous != null && previous != target -> Outcome.Failed(FailureCode.PROVIDER_CHANGED)
                else -> native.pairDevice(invitation, target)
            }
        }
    }
}
