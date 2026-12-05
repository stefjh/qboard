import { bounded, coreApi, workspaceInvitation } from '../../workspace-agent/src/mobile-api.mjs'
import { checkedBinding, deviceInvitation, joinAccountDevice, requireInvitingOwner } from './account-device.mjs'

import { NativeWorkspace } from './workspace.mjs'
import { sendDesktopTurn } from './desktop-turn.mjs'
import { SCOPE as scope, MAX_BUDGET_MILLIS, MODES, failureCode, helloFrame } from './protocol.cjs'

// All operations close the selected store before their terminal frame can be sent.
async function withWorkspace(options, binding, use) {
  const { storagePath, accountStorage, openGuest, conversationStore, decodeInvite, api } = options
  let host
  try { host = await openGuest({ storagePath: binding ? accountStorage.path : storagePath, binding }) }
  catch { throw new Error('WORKSPACE_WORKER_START_FAILED') }
  try {
    const conversation = binding ? accountStorage.conversation : conversationStore
    const workspace = NativeWorkspace.forHost(host, decodeInvite, conversation, api, binding)
    return await use(workspace, host)
  } finally { await host.close() }
}

async function deviceBinding(options, target, invitation, binding, deadline) {
  if (!target || Object.keys(target).length !== 3) throw new Error('INVALID_REQUEST')
  if (binding) {
    if (binding.account !== invitation.account || binding.project !== target.project ||
        binding.agent !== target.agent || binding.provider !== target.provider) throw new Error('PROVIDER_CHANGED')
    return binding
  }

  // The parent workspace must come from the already approved member route.
  const member = await options.openGuest({ storagePath: options.storagePath })
  try {
    const prior = NativeWorkspace.forHost(member, options.decodeInvite, null, options.api)
    const pin = await (await prior.inspectSaved(Math.min(deadline, Date.now() + 35_000))).describe()
    if (pin.mesh !== target.project || pin.agent !== target.agent || pin.providerKey !== target.provider)
      throw new Error('PROVIDER_CHANGED')
    await requireInvitingOwner(member.client, prior.discoveryMesh, pin.providerKey, invitation.member, options.api)
    return checkedBinding({ ...target, workspace: prior.discoveryMesh, account: invitation.account })
  } finally { await member.close() }
}

async function enroll(channel, options, request, deadline) {
  const { mode, budget, accountStorage, decodeInvite, api } = options
  const inviteMesh = mode === 'join' ? workspaceInvitation(request.invite, decodeInvite).mesh : null
  let binding = await accountStorage?.read()
  let cancelled = false
  let linkStage
  const cancellation = channel.read(budget).then(frame => {
    if (frame.type !== 'cancel') throw new Error('INVALID_REQUEST')
    return { type: 'cancelled' }
  }).finally(() => { cancelled = true })
  cancellation.catch(() => {}) // The read can settle while the store is still opening.

  try {
    let invitation
    if (mode === 'join-device') {
      linkStage = 'ACCOUNT_DEVICE_SOURCE_UNCONFIRMED'
      invitation = deviceInvitation(request.invite, decodeInvite)
      const selected = await deviceBinding(options, request.target, invitation, binding, deadline)
      if (cancelled) return await cancellation
      if (!binding) {
        try { await accountStorage.save(selected) }
        catch { throw new Error('STORAGE_FAILED') }
      }
      binding = selected
      linkStage = 'ACCOUNT_DEVICE_JOIN_UNCONFIRMED'
    } else if (binding && inviteMesh !== binding.workspace) {
      throw new Error('NATIVE_WORKSPACE_EXISTS')
    }

    return await withWorkspace(options, binding, async (workspace, host) => {
      if (cancelled) return cancellation
      let joining = false
      async function redeem() {
        let adapter
        if (mode === 'join-device') {
          joining = true
          await joinAccountDevice(host, api, binding, invitation, Math.max(1, deadline - Date.now() - 6000))
          joining = false
          if (cancelled) return cancellation
          linkStage = 'ACCOUNT_DEVICE_PROJECT_PENDING'
          adapter = await workspace.inspectSaved(deadline)
        } else if (binding) {
          // A repeat workspace scan rechecks the linked device without redeeming a second invite.
          adapter = await workspace.inspectSaved(deadline)
        } else {
          joining = true
          adapter = await workspace.join(request.invite, deadline)
          joining = false
        }
        if (cancelled) return cancellation
        return helloFrame(await adapter.describe(), adapter.otherMembers)
      }
      try { return await Promise.race([redeem(), cancellation]) }
      finally {
        if (joining) {
          try { await bounded(() => api.cancelJoin(host.client), 1500, 'WORKSPACE_CANCEL_TIMEOUT') }
          catch { /* No confirmed stop. The store owner still closes the transport. */ }
        }
      }
    })
  } catch (error) {
    if (linkStage && failureCode(error) === 'WORKSPACE_NOT_READY') throw new Error(linkStage)
    throw error
  }
}

async function run(channel, recordDisposition, options) {
  const { accountStorage, budget, mode, api } = options
  const deadline = Date.now() + budget
  if (mode === 'ask' || mode === 'ask-fresh') {
    const binding = await accountStorage?.read()
    // Member-only sends can replicate to Desktop while assigning the turn to the phone.
    if (!binding) throw new Error('ACCOUNT_DEVICE_JOIN_UNCONFIRMED')
    return withWorkspace(options, binding, (workspace, host) =>
      sendDesktopTurn({ channel, workspace, host, api, budget, fresh: mode === 'ask-fresh', savedCheck: Boolean(binding), recordDisposition }))
  }

  channel.send({ type: 'ready', scope })
  const request = await channel.read(budget)
  if (request.type === 'cancel') return { type: 'cancelled' }
  if (request.type !== mode) throw new Error('INVALID_REQUEST')
  if (mode === 'leave') {
    // Even a partially linked account is a local replica, never a remote member departure.
    if (await accountStorage?.hasReplica()) return { type: 'left', scope, localDevice: true }
    return withWorkspace(options, null, async workspace =>
      ({ type: 'left', scope, memberLeaveAcknowledged: await workspace.leave() }))
  }
  if (mode === 'check') {
    const binding = await accountStorage?.read()
    return withWorkspace(options, binding, async workspace => {
      const adapter = await workspace.inspectSaved(deadline)
      return helloFrame(await adapter.describe(), adapter.otherMembers)
    })
  }
  return enroll(channel, options, request, deadline)
}

/** Shared private RPC boundary; the worker and isolated fixture provide host construction. */
export async function serveNativeGuest(channel, { api = coreApi, ...options }) {
  let disposition
  try {
    const { budget, mode } = options
    if (!Number.isSafeInteger(budget) || budget < 1 || budget > MAX_BUDGET_MILLIS || !MODES.includes(mode))
      throw new Error('INVALID_REQUEST')
    // Terminal frames acknowledge that the guest's owned store has closed.
    channel.send(await run(channel, value => { disposition = value }, { ...options, api }))
  } catch (error) {
    // Core errors can contain identifiers. Only the numeric code belongs in Android diagnostics.
    const number = error?.cause?.code ?? error?.code
    const detail = ['ask', 'ask-fresh'].includes(options.mode) && /^1\d{5}$/.test(String(number)) ? { coreCode: Number(number) } : {}
    try { channel.send({ type: 'failed', code: failureCode(error), ...(disposition && { disposition }), ...detail }) } catch { /* Already cancelled. */ }
  }
}
