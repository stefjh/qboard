import {
  AgentConversation,
  ConfiguredAgentDelegate,
  awaitWorkspace,
  bounded,
  coreApi,
  reopenWorkspace,
  requireKeyboardAgentPolicy,
  workspaceInvitation,
} from '../../workspace-agent/src/mobile-api.mjs'

import { awaitDesktop, verifyAccount } from './account-device.mjs'
import { activeDeviceMember, awaitProjectWriter, projectRoute } from './project-api.mjs'

const fail = (code) => { throw new Error(code) }

/** Only one shared workspace may exist in the guest store. An account or
 * compute invitation never reaches joinMesh, even if labelled as a workspace. */
export class NativeWorkspace {
  constructor(client, decodeInvite, conversationStore = null, api = coreApi, connectProvider = null, binding = null, initialWorkspaceIds = null, providerConnected = null, discovery = null) {
    this.binding = binding
    this.discovery = discovery
    this.initialWorkspaceIds = initialWorkspaceIds
    this.providerConnected = providerConnected
    this.client = client; this.decode = decodeInvite
    this.api = api
    this.connectProvider = connectProvider
    this.conversation = conversationStore ? new AgentConversation(client, conversationStore, api) : null
  }

  static forHost(host, decodeInvite, conversationStore = null, api = coreApi, binding = null) {
    return new NativeWorkspace(host.client, decodeInvite, conversationStore, api,
      (mesh, key) => host.connectProvider?.(mesh, key), binding, host.initialWorkspaceIds?.bind(host), host.providerConnected?.bind(host), host.discovery)
  }

  async records(requestedId) {
    const rows = await this.api.workspaces(this.client)
    if (!Array.isArray(rows) || rows.length > 256) fail('WORKSPACE_NOT_READY')
    const records = rows.filter((row) => !row.account && !row.compute && row.workspace === true)
    if (this.binding) return records.filter(row => row.id === this.binding.workspace)
    const initial = new Set(await this.initialWorkspaceIds?.())
    if (initial.has(requestedId)) fail('WORKSPACE_INVITE_REQUIRED')
    const invited = records.filter(row => !initial.has(row.id))
    if (invited.length > 1) fail('NATIVE_WORKSPACE_EXISTS')
    return invited
  }

  async join(raw, deadline = Date.now() + 120_000) {
    const { invite, mesh } = workspaceInvitation(raw, this.decode)
    const [existing] = await this.records(mesh)
    if (existing && existing.id !== mesh) fail('NATIVE_WORKSPACE_EXISTS')
    // Only consume new routing hints after the exact saved workspace has matched.
    const hints = this.discovery ? this.decode(invite).additionalNodes : undefined
    const admissionDeadline = Date.now() + 70_000
    await bounded(async () => {
      if (existing) {
        await reopenWorkspace(this.client, existing, this.api)
        this.discovery?.offer(mesh, hints)
      } else await this.api.joinWorkspace(this.client, invite)
      const row = await awaitWorkspace(this.client, mesh, 70_000, 'WORKSPACE_ADMISSION_TIMEOUT', this.api)
      if (!row.workspace) fail('WORKSPACE_PROJECT_REQUIRED')
      await this.awaitMember(mesh, admissionDeadline)
      await this.discovery?.remember(mesh, hints)
    }, 75_000, 'WORKSPACE_ADMISSION_TIMEOUT')
    // Desktop can add this member to a project only after workspace admission.
    // Keep the original connection open for the grant, including on the first scan.
    return this.inspectSaved(deadline)
  }

  inspectSaved(deadline) {
    // Reserve time for the final snapshot and for closing the worker.
    const policyWaitMillis = Math.max(0, Math.min(deadline - Date.now() - 5000, 55_000))
    return this.inspect({ policyWaitMillis, savedCheck: true })
  }

  async awaitMember(meshId, deadline) {
    // Opening a replica precedes admission. Wait for this device and its active
    // member in that replica before proceeding to the project/agent checks.
    const id = await this.api.ownDeviceId(this.client)
    for (;;) {
      const [devices, members] = await Promise.all([
        this.api.devices(this.client, meshId), this.api.members(this.client, meshId)
      ])
      if (activeDeviceMember(id, devices, members)) return
      const remaining = deadline - Date.now()
      if (remaining <= 0) fail('WORKSPACE_ADMISSION_TIMEOUT')
      await new Promise(resolve => setTimeout(resolve, Math.min(500, remaining)))
    }
  }

  async inspect(options = {}) {
    const { policyWaitMillis, savedCheck = false } = options
    if (!policyWaitMillis || (!this.binding && !savedCheck)) return this.inspectNow(options)
    // Core opens the saved store before all three catalogs (member, agent and
    // project) have synced. A project-only watcher can miss an update to another
    // catalog. Retry read-only snapshots and request one dial per identified peer.
    const deadline = Date.now() + policyWaitMillis
    let provider, dialed = false, seen = false
    const discover = savedCheck ? (mesh, key) => {
      if (key !== provider) { provider = key; dialed = false; seen = false }
      if (!seen) seen = this.providerConnected?.(key) === true
      if (!dialed) dialed = this.connectProvider?.(mesh, key) === true
    } : undefined
    for (;;) {
      try {
        // During account adoption the account topic can be live before the
        // workspace catalog exists. Dial only the desktop already approved by the user.
        if (this.binding && savedCheck) discover(this.binding.account, this.binding.provider)
        return await this.inspectNow({ ...options, policyWaitMillis: 0, discover })
      }
      catch (error) {
        if (!['WORKSPACE_NOT_READY', 'WORKSPACE_PROJECT_REQUIRED', 'WORKSPACE_AGENT_NOT_READY'].includes(error?.message)) throw error
        const remaining = deadline - Date.now()
        if (remaining <= 0) {
          if (savedCheck && error.message === 'WORKSPACE_PROJECT_REQUIRED' && provider) {
            const connected = seen || this.providerConnected?.(provider)
            if (connected === false) fail('WORKSPACE_PROJECT_PEER_UNCONFIRMED')
            if (error.projectIncludesPhone === true) fail('WORKSPACE_PROJECT_OWNER_MISSING')
            if (connected === true && error.projectIncludesPhone === false && !this.binding) fail('WORKSPACE_PROJECT_GRANT_UNSEEN')
          }
          throw error
        }
        await new Promise(resolve => setTimeout(resolve, Math.min(savedCheck ? 1000 : 400, remaining)))
      }
    }
  }

  async openSelectedRecord(expectedWorkspace = null) {
    if (this.binding) {
      await verifyAccount(this.client, this.binding, this.api)
      await this.discovery?.restore(this.binding.workspace)
    }
    const [record] = await this.records()
    if (!record) fail('WORKSPACE_NOT_READY')
    if (expectedWorkspace !== null && record.id !== expectedWorkspace) fail('PROVIDER_CHANGED')
    await reopenWorkspace(this.client, record, this.api)
    return record
  }

  async confirmSelectedRoute(pin) {
    const record = await this.openSelectedRecord(this.discoveryMesh)
    if (pin.mesh === record.id) fail('PROVIDER_CHANGED')
  }

  async inspectNow({ policyWaitMillis = 0, onStatus, discover } = {}) {
    const record = await this.openSelectedRecord()
    this.discoveryMesh = record.id
    // Desktop 0.22 can admit the member to a writable project while the
    // workspace root remains read-only. Core validates membership on project reads.
    if (!this.binding) await this.discovery?.restore(record.id)
    const awaitReady = async (project, stillCurrent, requestDeadline) => {
      if (this.binding) {
        await awaitDesktop(this, this.binding, stillCurrent, requestDeadline)
        await this.discovery?.connected(record.id)
      }
      const writerBudget = Math.max(0, Math.min(18_000, requestDeadline - Date.now()))
      await awaitProjectWriter(this.client, project, stillCurrent, writerBudget, this.api)
    }
    const route = await projectRoute(this.client, record.id, { waitMillis: policyWaitMillis, binding: this.binding, api: this.api, awaitReady,
      onProvider: discover ? key => discover(record.id, key) :
        policyWaitMillis ? key => this.connectProvider?.(record.id, key) : undefined })
    const { pin, toolPolicy } = route.initial
    requireKeyboardAgentPolicy(toolPolicy)
    if (this.providerConnected?.(pin.providerKey)) await this.discovery?.connected(record.id)
    return new ConfiguredAgentDelegate(this.client, pin, onStatus, this.conversation, route.api, route.initial.otherMembers)
  }

  async leave() {
    const [record] = await this.records()
    if (record) await this.api.leaveWorkspace(this.client, record.id)
    if ((await this.records()).length !== 0) fail('WORKSPACE_NOT_READY')
    await this.discovery?.clear()
    return Boolean(record)
  }
}
