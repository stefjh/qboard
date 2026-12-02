import b4a from 'b4a'
import { WorkspaceDiscovery } from './workspace-discovery.mjs'
import { Core } from './lib/core.js'
import { pinDesktopRunner } from './lib/core/send.js'
import { Client } from './lib/client.js'
import { duplexPair } from '@qvac/harness/transport'

/** Proposed upstream entry: an in-process, non-inference Core host for a mobile
 * client. The caller owns the private store and decides which invites to accept. */
export async function openMobileGuest({ storagePath, bootstrapNodes, binding = null }) {
  if (typeof storagePath !== 'string' || !storagePath) throw new Error('INVALID_REQUEST')
  pinDesktopRunner(binding)
  const [server, remote] = duplexPair()
  const workspaceSwarms = new Map()
  const network = { onMeshTopic({ meshId, swarm, topic }) { workspaceSwarms.set(meshId, { swarm, topic }) } }
  const core = new Core(() => server, { storagePath, bootstrapNodes, network, blobHttp: false, logger: null,
    autoDownloadModels: false, hostsModelSource: false,
    device: { name: 'QBoard Android', platform: 'android', capabilityProfile: 'tiny', recommendedModelName: '' } })
  const client = new Client(() => remote, { logger: null })
  let closing
  const close = () => closing ??= (async () => { try { await client.close() } finally { await core.close() } })()
  try {
    await core.ready()
    await client.ready()
    const discovery = new WorkspaceDiscovery(core.local, workspaceSwarms)
    return { client, close, discovery, async initialWorkspaceIds() {
      // Core persists this flag when minting the personal workspace. An invited
      // workspace can have the same name, member count and writability.
      return (await core.local.listMeshes()).filter(row => row.initial === true).map(row => b4a.toHex(row.key))
    }, providerConnected(key) {
      return core.peerDeviceIds.includes(key)
    }, connectProvider(meshId, providerKey) {
      // This worklet owns the swarm for one operation. Normal workspace replication
      // stays active while Hyperswarm tries the pinned desktop's Noise key.
      return discovery.dial(meshId, providerKey, key => b4a.from(key, 'hex'))
    } }
  } catch (error) { await close(); throw error }
}
