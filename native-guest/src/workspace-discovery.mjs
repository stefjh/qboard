// Core 1.0 encodes at most three IPv4 DHT nodes in a workspace invitation.
// These are discovery hints. Device identity and project approval are checked by Core and QBoard.
const key = 'qboard.workspace-discovery.v1'
const maxAge = 7 * 24 * 60 * 60 * 1000

function nodes(value) {
  if (!Array.isArray(value) || value.length > 3) return []
  const result = []
  for (const node of value) {
    if (typeof node?.host !== 'string' || node.host.length > 15 || !Number.isInteger(node.port) ||
        node.port < 1 || node.port > 65535) continue
    const parts = node.host.split('.')
    if (parts.length !== 4 || parts.some(p => !/^\d{1,3}$/.test(p) || String(Number(p)) !== p || Number(p) > 255)) continue
    const [a, b] = parts.map(Number)
    if (a === 0 || a === 127 || a >= 224 || (a === 169 && b === 254)) continue
    if (!result.some(n => n.host === node.host && n.port === node.port)) result.push({ host: node.host, port: node.port })
  }
  return result
}

export class WorkspaceDiscovery {
  constructor(local, swarms) {
    this.local = local
    this.swarms = swarms
    this.restored = new Set()
    this.refreshed = new Set()
  }

  // Core owns one swarm per worker. Some project replicas open without an
  // announced topic. Dialling an authenticated device key needs the swarm,
  // while refreshing a topic needs that exact topic's registration.
  swarmFor(mesh) {
    return (this.swarms.get(mesh) ?? this.swarms.values().next().value)?.swarm
  }

  dial(mesh, peerKey, fromHex) {
    return dialDiscoveredPeer(this.swarmFor(mesh), peerKey, fromHex)
  }

  offer(mesh, value) {
    const network = this.swarms.get(mesh)
    const selected = nodes(value)
    const swarm = this.swarmFor(mesh)
    if (!swarm || !selected.length) return
    try {
      for (const node of selected) swarm.dht.addNode(node)
      // The topic may already have finished its first lookup using the old routes.
      // Ask the existing topic to search again within the current foreground check.
      network?.swarm.status(network.topic)?.refresh().catch(() => console.warn('QBoard workspace discovery refresh unavailable'))
    } catch { console.warn('QBoard workspace discovery hints unavailable') }
  }

  async restore(mesh) {
    if (this.restored.has(mesh) || !this.swarmFor(mesh)) return
    this.restored.add(mesh)
    let saved
    try { saved = await this.local.get(key) }
    catch { console.warn('QBoard workspace discovery cache unreadable'); return }
    if (saved?.mesh === mesh && Number.isSafeInteger(saved.at) && saved.at <= Date.now() &&
        Date.now() - saved.at <= maxAge) this.offer(mesh, saved.nodes)
  }

  async remember(mesh, value) {
    const selected = nodes(value)
    if (!selected.length) return
    try { await this.local.set(key, { mesh, at: Date.now(), nodes: selected }) }
    catch { console.warn('QBoard workspace discovery cache unwritable') }
  }

  async connected(mesh) {
    const swarm = this.swarmFor(mesh)
    if (!swarm || this.refreshed.has(mesh)) return
    this.refreshed.add(mesh)
    await this.remember(mesh, swarm.dht.toArray({ limit: 3 }))
  }

  async clear() {
    await this.local.set(key, null)
  }
}

export function dialDiscoveredPeer(swarm, peerKey, fromHex) {
  if (!swarm || typeof peerKey !== 'string' || !/^[a-f0-9]{64}$/.test(peerKey)) return false
  // Hyperswarm already dials peers found on the workspace topic. In 4.17.2
  // joinPeer calls _upsertPeer(key, null), discarding a discovered relay list.
  const peer = swarm.peers?.get(peerKey)
  if (!peer?.explicit && !peer?.relayAddresses?.length) swarm.joinPeer(fromHex(peerKey))
  return true
}
