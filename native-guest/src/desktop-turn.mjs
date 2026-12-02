import { closeWorkspaceWatch } from '../../workspace-agent/src/mobile-api.mjs'
import { helloFrame } from './protocol.cjs'

// A direct link can appear after the initial snapshot. Only an authored response
// verifies activity for this draft, including when replication takes an indirect path.
function watchForProvider(client, provider, api, publish) {
  let watcher
  let active = true
  const stop = () => {
    if (!active) return
    active = false
    void closeWorkspaceWatch(watcher)
  }
  async function observe() {
    let reportedMissing = false
    try {
      watcher = api.watchProviderPresence(client, provider)
      while (active) {
        const frame = await watcher.next()
        if (!active || frame.done) break
        if (frame.value === true) { publish('DIRECT_PEER_SEEN'); break }
        if (frame.value === false && !reportedMissing) {
          reportedMissing = true
          publish('DIRECT_PEER_UNSEEN')
        }
      }
    } catch { /* Presence is optional; the run still watches for an authenticated reply. */ }
    finally { stop() }
  }
  void observe()
  return stop
}

export async function sendDesktopTurn({ channel, host, workspace, budget, api, savedCheck, fresh = false, recordDisposition }) {
  let delegate
  let stopWatching
  let reportProgress = false
  const progress = (stage) => {
    if (reportProgress) channel.send({ type: 'progress', stage })
  }
  const onStatus = (event) => {
    if (event === 'AGENT_REQUEST_SUBMITTING') {
      // The RPC can commit even if its receipt never reaches the phone.
      recordDisposition('UNCONFIRMED')
      progress('SUBMITTING')
    }
    if (event === 'AGENT_RUN_TERMINAL') recordDisposition('TERMINAL')
    if (event === 'AGENT_REQUEST_SUBMITTED') {
      progress('QUEUED')
      const { providerKey } = delegate.description
      // The run already exists. Losing the optional direct dial must never
      // cancel it or create a second chat while normal replication is possible.
      let dialing = false
      // Core announces the parent workspace topic. The chat lives in its project.
      try { dialing = host.connectProvider(workspace.discoveryMesh, providerKey) }
      catch { /* The swarm can close concurrently with cancellation. */ }
      if (!dialing) console.warn('QBoard: direct desktop dial unavailable; workspace replication continues')
      if (reportProgress) stopWatching = watchForProvider(host.client, providerKey, api, progress)
    }
    if (event === 'AGENT_PROVIDER_ACTIVE') {
      stopWatching?.()
      progress('RESPONDING')
    }
    if (event === 'AWAITING_DESKTOP_APPROVAL') progress('APPROVAL_REQUESTED')
  }
  try {
    delegate = await workspace.inspect({ policyWaitMillis: Math.min(budget, 18_000), savedCheck, onStatus })
    const advertised = helloFrame(delegate.description)
    channel.send({ ...advertised, savedChat: fresh ? null : await delegate.savedChat() })
    const request = await channel.read(budget)
    if (request.type === 'cancel') return { type: 'cancelled' }
    if (request.type !== 'execute' || !Number.isSafeInteger(request.remaining) || request.remaining < 1 || request.remaining > budget)
      throw new Error('INVALID_REQUEST')

    if (fresh && request.input?.preferences?.chat !== 'fresh') throw new Error('INVALID_REQUEST')

    reportProgress = request.progress === true
    recordDisposition('NOT_SUBMITTED')
    progress('PREPARING')
    await workspace.confirmSelectedRoute(advertised.description)
    // The runner verifies the approved agent/project before reading a chat
    // and again after readiness, immediately before the single submission.
    const task = delegate.start(request.input, advertised.description, request.remaining, request.reviewed)
    try {
      return await Promise.race([
        task.result.then((completion) => ({ type: 'result', completion })),
        channel.read(request.remaining).then(async (cancel) => {
          if (cancel.type !== 'cancel') throw new Error('INVALID_REQUEST')
          await delegate.cancelPending()
          return { type: 'cancelled' }
        })
      ])
    } finally { await task.release() }
  } finally {
    stopWatching?.()
    await delegate?.cancelPending()
  }
}
