import { bounded, coreApi, fileConversationStore, keyHex32, privateJsonRecord } from '../../workspace-agent/src/mobile-api.mjs'

const key = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value)
const fail = code => { throw new Error(code) }

export function deviceInvitation(raw, decode) {
  if (typeof raw !== 'string' || raw.length > 16384 || !/^qvac:\/\/device\/[a-z0-9]+$/i.test(raw.trim()))
    fail('WORKSPACE_INVITE_REQUIRED')
  const invite = raw.trim().toLowerCase()
  let decoded
  try { decoded = decode(invite) } catch { fail('WORKSPACE_INVITE_REQUIRED') }
  if (!decoded || decoded.memberInvite !== false || decoded.workspace || decoded.compute || decoded.recovery ||
      !keyHex32(decoded.baseKey) || !keyHex32(decoded.memberId) || !keyHex32(decoded.deviceSeed) ||
      !(decoded.deviceProof instanceof Uint8Array) || !decoded.deviceProof.length) fail('WORKSPACE_INVITE_REQUIRED')
  return { invite, account: keyHex32(decoded.baseKey), member: keyHex32(decoded.memberId), nodes: decoded.additionalNodes }
}

export async function requireInvitingOwner(client, workspace, provider, expectedMember, api = coreApi) {
  const devices = await api.devices(client, workspace)
  if (!Array.isArray(devices) || devices.length > 256 ||
      !devices.some(d => !d.revoked && keyHex32(d.id) === provider && keyHex32(d.memberId) === expectedMember))
    fail('PROVIDER_CHANGED')
}

export function checkedBinding(binding) {
  if (!binding || Object.keys(binding).length !== 5 ||
      ![binding.account, binding.workspace, binding.project, binding.provider].every(key) ||
      new Set([binding.account, binding.workspace, binding.project]).size !== 3 ||
      typeof binding.agent !== 'string' || !binding.agent.length || binding.agent.length > 512 ||
      /[\x00-\x1f\x7f]/.test(binding.agent)) fail('PROVIDER_CHANGED')
  return binding
}

// Separate Core identity and conversation pointer. Only public routing IDs persist.
export function deviceStorage(fs, memberPath) {
  const path = memberPath + '-device'
  const pointer = privateJsonRecord(fs, path, 'project-binding.json', checkedBinding, 'PROVIDER_CHANGED')
  return { path, conversation: fileConversationStore(fs, path),
    read: pointer.read,
    async hasReplica() {
      try { await fs.lstat(path); return true }
      catch (error) {
        if (error?.code === 'ENOENT') return false
        throw new Error('STORAGE_FAILED')
      }
    },
    async save(binding) {
      await fs.mkdir(path, { recursive: true, mode: 0o700 })
      await pointer.save(binding)
    } }
}

/** Core creates the account topic during redemption. A cold worker may need a
 * direct dial to the verified desktop while Core is still waiting for a peer. */
export async function joinAccountDevice(host, api, binding, invitation, timeout) {
  const current = await api.accountState(host.client)
  if (current.meshId === binding.account && current.writable) return
  let timer
  const dial = () => {
    try {
      if (host.connectProvider?.(binding.account, binding.provider)) clearInterval(timer)
    } catch {
      clearInterval(timer)
      console.warn('QBoard account-device direct dial unavailable; Core join continues')
    }
  }
  try {
    timer = setInterval(dial, 400)
    await bounded(() => api.joinWorkspace(host.client, invitation.invite), timeout, 'ACCOUNT_DEVICE_JOIN_UNCONFIRMED')
    // Keep only bounded routing hints from the invitation Core actually redeemed.
    // Its unmodified contents, device proof and seed never go in the hint cache.
    await host.discovery?.remember(binding.workspace, invitation.nodes)
  } finally { clearInterval(timer) }
}

/** A saved grant survives the settings worklet. Its authenticated Noise connection
 * does not. Wait for the approved device in this worklet's connected-peer set. */
export async function awaitDesktop(host, binding, stillCurrent, requestDeadline) {
  const deadline = Math.min(requestDeadline, Date.now() + 120_000)
  const topics = [binding.account, binding.workspace, binding.project]
  let dialing = false
  while (stillCurrent()) {
    const remaining = deadline - Date.now()
    if (remaining <= 0) break
    if (host.providerConnected(binding.provider) === true) return
    // These topics share one swarm. A cold start can expose the catalog
    // before it exposes any topic. Once registered, the swarm owns its retries.
    if (!dialing) dialing = topics.some(mesh => host.connectProvider(mesh, binding.provider) === true)
    await new Promise(resolve => setTimeout(resolve, Math.min(400, remaining)))
  }
  fail('PROVIDER_OFFLINE')
}

export async function verifyAccount(client, binding, api = coreApi) {
  const account = await api.accountState(client)
  if (account.meshId !== binding.account || !account.writable) fail('WORKSPACE_NOT_READY')
}

export async function requireDesktopMember(client, binding, api = coreApi) {
  await verifyAccount(client, binding, api)
  const [ownId, devices] = await Promise.all([api.ownDeviceId(client), api.devices(client, binding.account)])
  if (!Array.isArray(devices) || devices.length > 256) fail('PROVIDER_CHANGED')
  const active = id => devices.find(d => keyHex32(d.id) === id && !d.revoked)
  const phone = active(keyHex32(ownId)), desktop = active(binding.provider)
  // Device rows can replicate separately. An explicitly revoked row is final;
  // an absent row is not yet evidence about either device's membership.
  for (const id of [keyHex32(ownId), binding.provider]) {
    const row = devices.find(d => keyHex32(d.id) === id)
    if (row?.revoked) fail('PROVIDER_CHANGED')
    if (!row || !keyHex32(row.memberId)) fail('WORKSPACE_NOT_READY')
  }
  if (!phone || !desktop || phone === desktop || !keyHex32(phone.memberId) ||
      keyHex32(phone.memberId) !== keyHex32(desktop.memberId) ||
      !['linux', 'darwin', 'win32', 'windows', 'macos'].includes(desktop.platform)) fail('PROVIDER_CHANGED')
}
