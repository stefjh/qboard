import {
  bounded,
  closeWorkspaceWatch,
  coreApi,
  exclusion,
  fingerprint,
  keyHex32,
  keyboardToolPolicy,
  pinAgent,
} from '../../workspace-agent/src/mobile-api.mjs'

import { requireDesktopMember } from './account-device.mjs'

const fail = (code) => { throw new Error(code) }
const meshKey = (value) => typeof value === 'string' && /^[0-9a-f]{64}$/.test(value)

/** The workspace can advertise a project before its replica accepts writes.
 * Wait for the approved project itself. Only metadata reads are retried. */
export async function awaitProjectWriter(client, projectId, stillCurrent, budget = 18_000) {
  const pending = 'WORKSPACE_PROJECT_WRITE_PENDING'
  const deadline = Date.now() + budget
  let stopped = false
  try {
    await bounded(async () => {
      let justOpened = false
      while (!stopped && stillCurrent()) {
        const rows = await coreApi.workspaces(client)
        if (stopped || !stillCurrent()) fail(pending)
        const project = rows.find(row => row.id === projectId)
        if (project?.account || project?.compute || project?.workspace) fail('PROVIDER_CHANGED')
        if (project?.open && project.writable) return
        if (!project?.open && !justOpened) {
          // A scoped read opens an idle replica without switching the workspace.
          justOpened = true
          try { await client.listDevices({ meshId: projectId }) }
          catch (error) {
            // Core may drop a stale mesh row (100102) or still be joining (100115).
            if (!['100102', '100115'].includes(String(error?.code))) throw error
          }
          continue
        }
        justOpened = false
        const remaining = deadline - Date.now()
        if (remaining <= 0) break
        await new Promise(resolve => setTimeout(resolve, Math.min(400, remaining)))
      }
      fail(pending)
    }, budget, pending)
  } finally { stopped = true }
}

export function activeDeviceMember(id, devices, members) {
  const key = keyHex32(id)
  if (!key || !Array.isArray(devices) || devices.length > 256 ||
      !Array.isArray(members) || members.length > 128) fail('AGENT_POLICY_INVALID')
  const member = keyHex32(devices.find(d => !d.revoked && keyHex32(d.id) === key)?.memberId)
  return member && members.some(m => !m.removed && keyHex32(m.id) === member) ? member : null
}

function sharedDestination(projects, workspace, phone, provider) {
  if (!Array.isArray(projects) || projects.length > 2048) fail('AGENT_POLICY_INVALID')
  const shared = projects.filter(project => {
    if (!meshKey(project?.projectId) || project.projectId === workspace ||
        !Array.isArray(project.memberIds) || project.memberIds.length > 128 ||
        project.memberIds.some(id => !keyHex32(id))) fail('AGENT_POLICY_INVALID')
    const audience = project.memberIds.map(keyHex32)
    return audience.includes(phone) && audience.includes(provider)
  })
  if (!shared.length) {
    const error = new Error('WORKSPACE_PROJECT_REQUIRED')
    error.projectIncludesPhone = projects.some(p => p.memberIds.some(id => keyHex32(id) === phone))
    throw error
  }
  if (shared.length > 1) fail('WORKSPACE_PROJECT_AMBIGUOUS')
  return shared[0]
}

async function inspectProject(client, workspace, onProvider, binding) {
  if (binding) await requireDesktopMember(client, binding)
  const input = { meshId: workspace }
  const [catalog, inventory, membership, registered, self] = await Promise.all([
    client.listProjects(input), client.listAgents(input), client.listMembers(input),
    client.listDevices(input), client.deviceInfo({})
  ])
  const devices = registered?.devices
  if (!Array.isArray(inventory?.agents) || inventory.agents.length > 1024 ||
      !Array.isArray(devices) || devices.length > 256 || !keyHex32(self?.id)) fail('AGENT_POLICY_INVALID')
  const deviceMember = key => keyHex32(devices.find(d => keyHex32(d.id) === key && !d.revoked)?.memberId)
  const phone = activeDeviceMember(self.id, devices, membership?.members)
  if (!phone) fail('WORKSPACE_NOT_READY')
  // Device mode selects the already approved agent of the same member.
  // A workspace guest sees the shared copy belonging to the other member.
  const shared = inventory.agents.filter(a => a?.shared === true && (binding || !a.isDefault) && !exclusion(a) &&
    deviceMember(keyHex32(a.providerDeviceId)) === keyHex32(a.ownerMemberId) &&
    keyHex32(a.ownerMemberId) && (binding
      ? a.id === binding.agent && keyHex32(a.providerDeviceId) === binding.provider && keyHex32(a.ownerMemberId) === phone
      : keyHex32(a.ownerMemberId) !== phone))
  if (!shared.length) fail('WORKSPACE_AGENT_NOT_READY')
  if (shared.length > 1) fail('AGENT_NOT_UNIQUE')
  // Connectivity can change between approval and sending. The rest of the
  // definition, member identities and device identities remain part of the grant.
  const { hostReachable, ...agent } = shared[0]
  onProvider?.(keyHex32(agent.providerDeviceId))
  const projects = catalog?.projects
  if (!Array.isArray(projects) || projects.length > 2048) fail('AGENT_POLICY_INVALID')
  const project = sharedDestination(binding ? projects.filter(p => p.projectId === binding.project) : projects,
    workspace, phone, keyHex32(agent.ownerMemberId))
  const audience = project.memberIds.map(keyHex32).sort()
  const pin = pinAgent(project.projectId, agent, membership?.members, devices)
  const projectPolicy = fingerprint(workspace, pin.policy, JSON.stringify(audience))
  const policy = binding ? fingerprint('account-device-v1', binding.account, projectPolicy) : projectPolicy
  return { pin: { ...pin, policy },
    otherMembers: new Set(audience.filter(id => id !== phone && id !== keyHex32(agent.ownerMemberId))).size,
    toolPolicy: keyboardToolPolicy(agent) }
}

// Resolve the agent in the workspace and use the project mesh for every chat,
// chunk watch and cancellation. A stale approval must never redirect a draft.
export async function projectRoute(client, workspace, { waitMillis = 0, onProvider, binding } = {}) {
  let initial
  try { initial = await inspectProject(client, workspace, onProvider, binding) }
  catch (error) {
    if (!waitMillis || error?.message !== 'WORKSPACE_PROJECT_REQUIRED') throw error
    // Admission on Desktop and receipt of the project key on Android can be
    // separate events. Keep this worklet alive while the project listing syncs.
    const stream = client.projectsWatch({ meshId: workspace })[Symbol.asyncIterator]()
    let stopped = false
    try {
      initial = await bounded(async () => {
        while (!stopped && !(await stream.next()).done && !stopped) {
          try { return await inspectProject(client, workspace, undefined, binding) }
          catch (next) { if (next?.message !== 'WORKSPACE_PROJECT_REQUIRED') throw next }
        }
        throw error
      }, waitMillis, 'WORKSPACE_PROJECT_REQUIRED')
    } finally { stopped = true; await closeWorkspaceWatch(stream) }
  }
  const api = { ...coreApi, async agentContext(client, mesh, agent) {
    const current = await inspectProject(client, workspace, undefined, binding)
    if (current.pin.mesh !== mesh || current.pin.agent !== agent) fail('PROVIDER_CHANGED')
    return current
  } }
  return { mesh: initial.pin.mesh, initial, api }
}
