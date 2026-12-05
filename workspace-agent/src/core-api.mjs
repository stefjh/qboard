import { fingerprint } from './fingerprint.mjs'

export const AGENT_CONSENT = 'workspace-history+configured-agent-tools+possible-late-execution'
const schema = 'qboard-agent-probe-1'
const terminal = new Set(['completed', 'failed', 'canceled'])
const authoredTypes = new Set(['content', 'thinking', 'tool-call', 'tool-result', 'approval-request', 'attachment', 'sources'])
export const safeId = (value) => typeof value === 'string' && value.length > 0 && value.length <= 512 && !/[\x00-\x1f\x7f]/.test(value)
// Chat references use UTF-16 length on both hosts. A non-control,
// non-separator character is required; opaque identifiers are never trimmed.
export const validChatId = value => typeof value === 'string' && value.length <= 512 &&
  /[^\p{Z}]/u.test(value) && !/[\x00-\x1f\x7f-\x9f]/.test(value)
const fail = (code) => { throw new Error(code) }

export const keyHex32 = (key) => key instanceof Uint8Array && key.byteLength === 32
  ? Array.from(key, (byte) => byte.toString(16).padStart(2, '0')).join('') : null

/** Missing vendor policy remains unknown, never an implicit tool permission. */
export function keyboardToolPolicy(agent) {
  const disabled = agent?.disabledToolsets
  return Object.freeze({
    disabledToolsetsPresent: Array.isArray(disabled),
    execDisabled: Array.isArray(disabled) && disabled.includes('exec'),
    mcpCallDisabled: Array.isArray(disabled) && disabled.includes('mcp-call')
  })
}

export function exclusion(agent) {
  if (!agent || !safeId(agent.id) || !keyHex32(agent.providerDeviceId)) return 'invalidIdentity'
  if (agent.deletedAt) return 'deleted'
  if (agent.orphaned) return 'orphaned'
  if (agent.lenderDeviceId) return 'computeLender'
  if (!safeId(agent.modelName) || agent.modelName.length > 200) return 'missingModel'
  return null
}

/** Hash the complete original Core record before projecting any domain facts.
 * Existing approvals include original field order and unknown vendor fields;
 * a normalized or reconstructed record would silently change that authority. */
export function pinAgent(mesh, agent, members, devices) {
  if (!/^[a-f0-9]{64}$/.test(mesh) || exclusion(agent)) fail('AGENT_NOT_AVAILABLE')
  if (!Array.isArray(members) || !members.length || members.length > 128 || members.some((m) => !keyHex32(m.id)) ||
      !Array.isArray(devices) || !devices.length || devices.length > 256 ||
      devices.some((d) => !keyHex32(d.id) || d.memberId && !keyHex32(d.memberId))) fail('AGENT_POLICY_INVALID')
  const providerKey = keyHex32(agent.providerDeviceId)
  const provider = devices.find((d) => keyHex32(d.id) === providerKey && !d.revoked)
  if (!provider || provider.memberId && !members.some((m) => keyHex32(m.id) === keyHex32(provider.memberId) && !m.removed))
    fail('AGENT_NOT_AVAILABLE')
  // Non-account members can receive an empty model inventory. Agent/provider
  // binding is checked here; inventory is not proof of installation or readiness.
  const audience = members.map((m) => [keyHex32(m.id), !!m.removed]).sort()
  const participants = devices.map((d) => [keyHex32(d.id), keyHex32(d.memberId), !!d.revoked]).sort()
  return Object.freeze({ schema, mesh, agent: agent.id, providerKey, model: agent.modelName,
    consent: AGENT_CONSENT, policy: fingerprint(JSON.stringify(agent), JSON.stringify(audience),
      JSON.stringify(participants), provider.appVersion ?? '', provider.appBuild ?? '') })
}

export function validateAgentPin(pin) {
  const fields = ['schema', 'mesh', 'agent', 'providerKey', 'model', 'consent', 'policy']
  if (!pin || Object.keys(pin).length !== fields.length ||
      pin.schema !== schema || pin.consent !== AGENT_CONSENT ||
      !/^[a-f0-9]{64}$/.test(pin.mesh) || !/^[a-f0-9]{64}$/.test(pin.providerKey) ||
      !/^[a-f0-9]{64}$/.test(pin.policy) || !safeId(pin.agent) || !safeId(pin.model) || pin.model.length > 200)
    fail('AGENT_PROFILE_INVALID')
  return Object.freeze({ schema: pin.schema, mesh: pin.mesh, agent: pin.agent,
    providerKey: pin.providerKey, model: pin.model, consent: pin.consent, policy: pin.policy })
}

/** Public Core encodes workspace IDs as the hex invitation base key. */
export function workspaceTarget(raw, decoded) {
  if (typeof raw !== 'string' || !raw.trim().startsWith('qvac://workspace/') ||
      !decoded?.memberInvite || decoded.compute || !keyHex32(decoded.baseKey))
    fail('WORKSPACE_INVITE_REQUIRED')
  return keyHex32(decoded.baseKey)
}

/** The native desktop can uppercase its QR; the vendor decoder owns the flags. */
export function workspaceInvitation(text, decode) {
  if (typeof text !== 'string' || text.length > 16384) fail('WORKSPACE_INVITE_REQUIRED')
  const invite = text.trim()
  if (!/^qvac:\/\/workspace\/[a-z0-9]+$/i.test(invite)) fail('WORKSPACE_INVITE_REQUIRED')
  const normalized = invite.toLowerCase()
  try { return { invite: normalized, mesh: workspaceTarget(normalized, decode(normalized)) } }
  catch { fail('WORKSPACE_INVITE_REQUIRED') }
}

function rows(value, maximum, code, project) {
  if (!Array.isArray(value) || value.length > maximum) fail(code)
  return value.map(project)
}

const workspaceRecord = (row) => Object.freeze({ id: row.meshId, account: !!row.account, compute: !!row.compute,
  workspace: row.workspace === true,
  writable: !!row.writable, open: row.open === true })
const workspaceRows = (value) => rows(value, 256, 'WORKSPACE_NOT_READY', workspaceRecord)
const chatRecord = (chat) => chat && Object.freeze({ id: chat.id, agent: chat.agentId, deleted: !!chat.deletedAt })
const runRecord = (run) => Object.freeze({ chatId: run?.chatId, runId: run?.runId })
const optionalKey = value => value == null ? null : keyHex32(value) ?? 'invalid'

function runChunk(chunk) {
  const state = chunk.type === 'run-status' ? chunk.runStatus?.state : undefined
  const record = chunk.modelRequest
  return Object.freeze({ runId: chunk.runId, kind: chunk.type, providerKey: keyHex32(chunk.originDeviceId),
    ...(chunk.type === 'model-request' ? { round: {
      id: safeId(chunk.id) ? chunk.id : null,
      agent: Array.isArray(record?.agents) && record.agents.length === 1 ? record.agents[0] : null,
      model: record?.options?.modelId, state: record?.state,
      host: optionalKey(record?.hostDeviceId), taker: optionalKey(record?.takenBy)
    } } : {}),
    ...(chunk.type === 'content' ? { parent: chunk.parentId } : {}),
    authored: authoredTypes.has(chunk.type) || terminal.has(state) ||
      (chunk.type === 'run-status' && state === 'executing'),
    approvalPending: chunk.type === 'approval-request' && chunk.approvalRequest?.status === 'pending',
    completion: terminal.has(state) ? Object.freeze({ state, model: chunk.runStatus.model,
      stopReason: chunk.runStatus.metrics?.stopReason }) : null,
    text: chunk.type === 'content' ? chunk.content?.text : undefined })
}

/** Only this adapter reads Core record fields. Callers consume bounded facts,
 * while the complete authenticated records remain available only for pinning. */
function rowsFrom(stream, key, project) {
  const iterator = stream[Symbol.asyncIterator]()
  return {
    async next() {
      const frame = await iterator.next()
      return frame.done ? frame : { done: false, value: project(frame.value?.[key]) }
    },
    return: () => iterator.return?.()
  }
}

export const coreApi = Object.freeze({
  watchProviderPresence(client, providerKey) {
    return rowsFrom(client.meshStatusWatch({}), 'peerDeviceIds', (ids) =>
      Array.isArray(ids) && ids.every((id) => typeof id === 'string') ? ids.includes(providerKey) : null)
  },
  async accountState(client) {
    const { meshId, writable } = await client.account({})
    return { meshId, writable }
  },
  async ownDeviceId(client) { return (await client.deviceInfo({})).id },
  async devices(client, meshId) { return (await client.listDevices({ meshId }))?.devices },
  async members(client, meshId) { return (await client.listMembers({ meshId }))?.members },
  async projectSnapshot(client, meshId) {
    const [catalog, inventory, members, devices, ownId] = await Promise.all([
      client.listProjects({ meshId }), client.listAgents({ meshId }),
      this.members(client, meshId), this.devices(client, meshId), this.ownDeviceId(client)
    ])
    // The grant hashes the full agent record except transient reachability. Member and
    // device identity fields are selected separately by pinAgent.
    return { projects: catalog?.projects, agents: inventory?.agents, members, devices, ownId }
  },
  watchProjects(client, meshId) { return client.projectsWatch({ meshId })[Symbol.asyncIterator]() },
  async workspaces(client) { return workspaceRows((await client.listMeshes({}))?.meshes) },
  watchWorkspaces(client) { return rowsFrom(client.meshesWatch(), 'meshes', workspaceRows) },
  joinWorkspace(client, invite) { return client.joinMesh({ invite }) },
  openWorkspace(client, meshId) { return client.openMesh({ meshId }) },
  cancelJoin(client) { return client.cancelMeshJoin({}) },
  leaveWorkspace(client, meshId) { return client.leaveMesh({ meshId }) },
  async agentContext(client, meshId, agentId) {
    const [agent, members, devices] = await Promise.all([
      client.getAgent({ meshId, agentId }), client.listMembers({ meshId }), client.listDevices({ meshId })
    ])
    return Object.freeze({ pin: pinAgent(meshId, agent, members?.members, devices?.devices),
      toolPolicy: keyboardToolPolicy(agent) })
  },
  async getChat(client, meshId, chatId) { return chatRecord(await client.getChat({ meshId, chatId })) },
  async conversationTail(client, meshId, chatId) {
    return rows((await client.listChunks({ meshId, chatId, reverse: true, limit: 1 }))?.chunks,
      1, 'AGENT_CONVERSATION_UNAVAILABLE', (chunk) => chunk?.seq)
  },
  async submit(client, { mesh, agent, chatId, title, text }) {
    return runRecord(await client.sendMessage({ meshId: mesh, agentId: agent, ...(chatId ? { chatId } : { title }),
      text, enhance: null, capability: null, capabilityArgs: null }))
  },
  watchRun(client, meshId, chatId, range) {
    return rowsFrom(client.chunksWatch({ meshId, chatId, ...range }), 'chunks',
      (value) => rows(value, 16384, 'AGENT_STREAM_FAILED', runChunk))
  },
  stopRun(client, meshId, { chatId, runId }) { return client.stopRun({ meshId, chatId, runId }) }
})
