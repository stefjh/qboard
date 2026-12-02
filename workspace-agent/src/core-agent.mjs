import { bounded as deadline, closeWorkspaceWatch } from './enrollment.mjs'
import { validAgentMessage, validAgentQuestion } from './agent-question.mjs'
import { safeId, validChatId, coreApi, validateAgentPin } from './core-api.mjs'
import { verifiedRounds, verifiedFinalText } from './round-evidence.mjs'

export { validateAgentPin } from './core-api.mjs'
const fail = (code) => { throw new Error(code) }
export async function inspectAgent(engine, mesh, agentId, requirePolicy = () => {}, api = coreApi) {
  const { pin, toolPolicy } = await api.agentContext(engine, mesh, agentId)
  requirePolicy(toolPolicy)
  return pin
}

const bounded = (work, milliseconds, code = 'AGENT_TIMEOUT') => deadline(work, milliseconds, code)

const recordedWorkspace = (row) => row && !row.account && !row.compute &&
  typeof row.id === 'string' && /^[a-f0-9]{64}$/.test(row.id)

/** Core reports writable=false until a saved workspace is opened. Reopening the
 * exact recorded workspace uses its existing membership, not the invitation. */
export async function reopenWorkspace(engine, record, api = coreApi) {
  if (!recordedWorkspace(record)) fail('WORKSPACE_STATUS_INVALID')
  if (record.open === true) return
  try { await bounded(() => api.openWorkspace(engine, record.id), 15000) }
  catch { fail('WORKSPACE_OPEN_FAILED') }
}

/** Configured agent run lifecycle shared by the terminal proof and mobile guest.
 * Never create/copy an agent, run a harness, auto-approve, replay, or manage models.
 * Preflight is not an atomic server grant: use only the intended test workspace.
 */
export class CoreAgentRunner {
  constructor(engine, approved, onStatus = () => {}, requirePolicy = () => {}, chatTitle = 'QBoard keyboard', api = coreApi) {
    this.engine = engine
    this.pin = validateAgentPin(approved)
    this.status = onStatus
    this.requirePolicy = requirePolicy
    this.chatTitle = chatTitle
    this.api = api
    this.active = null
  }
  toString() { return 'CoreAgentRunner([configured])' }
  toJSON() { return { type: 'CoreAgentRunner', private: true } }
  [Symbol.for('nodejs.util.inspect.custom')]() { return this.toString() }

  async verify() {
    const actual = await bounded(() => inspectAgent(this.engine, this.pin.mesh, this.pin.agent, this.requirePolicy, this.api), 15000)
    if (actual.policy !== this.pin.policy || actual.providerKey !== this.pin.providerKey ||
        actual.model !== this.pin.model) fail('AGENT_POLICY_CHANGED')
  }

  async execute(text, timeoutMillis = 180000, { present = (question) => question, conversation = null, expectedChat = null, fresh = false, reviewed } = {}) {
    if (this.active) fail('RUNTIME_BUSY')
    if (!validAgentQuestion(text) ||
        !Number.isInteger(timeoutMillis) || timeoutMillis < 1 || timeoutMillis > 7200000) fail('INVALID_REQUEST')
    const message = present(text)
    // The transcript and total submitted envelope have independent limits.
    if (!validAgentMessage(message) || (reviewed && reviewed.text !== message)) fail('INVALID_REQUEST')
    const owned = { canceled: false, submitted: false, settled: false, run: null, watcher: null, stopSent: false }
    this.active = owned
    const requestDeadline = Date.now() + timeoutMillis
    try {
      return await bounded(async () => {
        await this.verify()
        if (owned.canceled) fail('REMOTE_STATE_UNKNOWN')
        const stillCurrent = () => !owned.canceled
        const target = await conversation?.prepare(this.pin, stillCurrent, expectedChat, fresh)
        if (owned.canceled) fail('REMOTE_STATE_UNKNOWN')
        if (reviewed && reviewed.chat !== (target?.chatId ?? null)) fail('AGENT_CONVERSATION_UNAVAILABLE')
        if (this.api.awaitReady) {
          await this.api.awaitReady(stillCurrent, requestDeadline)
          if (owned.canceled) fail('REMOTE_STATE_UNKNOWN')
        }
        if (conversation || this.api.awaitReady) {
          await this.verify()
          if (owned.canceled) fail('REMOTE_STATE_UNKNOWN')
        }
        if (Date.now() >= requestDeadline) fail('AGENT_TIMEOUT')
        this.status('AGENT_REQUEST_SUBMITTING')
        owned.submitted = true
        const run = await this.api.submit(this.engine, { mesh: this.pin.mesh, agent: this.pin.agent,
          chatId: target?.chatId, title: this.chatTitle, text: message })
        if (!validChatId(run?.chatId) || !safeId(run?.runId) || (target && run.chatId !== target.chatId)) fail('REMOTE_STATE_UNKNOWN')
        owned.run = { chatId: run.chatId, runId: run.runId }
        if (!owned.canceled) this.status('AGENT_REQUEST_SUBMITTED')
        // The send may have committed before its RPC reply. A late reply must
        // identify and stop that exact run, never publish a second request.
        if (owned.canceled) { await this.stop(owned); fail('REMOTE_STATE_UNKNOWN') }
        if (conversation && !target) {
          try { await conversation.rememberSubmission(this.pin, run.chatId, stillCurrent) }
          catch (error) {
            // A receipt already exists. Refuse a retargeted chat, but keep
            // observing the exact run if only private reference storage failed.
            if (error.message !== 'AGENT_CHAT_REFERENCE_UNSAVED' || owned.canceled) fail('REMOTE_STATE_UNKNOWN')
            await this.collect(owned, target)
            fail('AGENT_CHAT_REFERENCE_UNSAVED')
          }
          if (owned.canceled) fail('REMOTE_STATE_UNKNOWN')
        }
        return await this.collect(owned, target)
      }, timeoutMillis)
    } catch (error) {
      owned.canceled = true
      if (error?.message === 'AGENT_TIMEOUT' && owned.submitted) fail('REMOTE_STATE_UNKNOWN')
      throw error
    } finally {
      owned.canceled = true
      if (!owned.settled && owned.submitted) await this.stop(owned)
      if (owned.watcher) {
        try { await bounded(() => owned.watcher.return?.(), 2000) }
        catch { this.status('WATCH_RELEASE_UNCONFIRMED') }
      }
      if (this.active === owned) this.active = null
    }
  }

  async cancelPending() {
    if (!this.active) return
    this.active.canceled = true
    await this.stop(this.active)
  }

  async stop(owned) {
    if (owned.stopSent || !owned.run) return
    owned.stopSent = true
    try {
      await bounded(() => this.api.stopRun(this.engine, this.pin.mesh, owned.run), 2000)
    } catch { /* A lost reply cannot establish whether the desktop stopped. */ }
    this.status('REMOTE_STOP_UNCONFIRMED')
  }

  async collect(owned, target) {
    const range = { ...(target?.after > 0 ? { gt: target.after } : {}), limit: 16385 }
    owned.watcher = this.api.watchRun(this.engine, this.pin.mesh, owned.run.chatId, range)
    let approvalShown = false
    let providerSeen = false
    for (;;) {
      if (owned.canceled) fail('REMOTE_STATE_UNKNOWN')
      const frame = await owned.watcher.next()
      if (owned.canceled) fail('REMOTE_STATE_UNKNOWN')
      if (frame.done || !Array.isArray(frame.value) || frame.value.length > 16384)
        fail('AGENT_STREAM_FAILED')
      // The subscription starts at the saved chat's pre-submit tail. Switch
      // records belong to the chat itself, so inspect them before filtering by run.
      if (frame.value.some(chunk => chunk.kind === 'agent-switch')) fail('AGENT_PROVIDER_CHANGED')
      const own = frame.value.filter(chunk => chunk.runId === owned.run.runId)
      if (own.some((chunk) => chunk.authored && chunk.providerKey !== this.pin.providerKey)) fail('AGENT_PROVIDER_CHANGED')
      const completedRounds = verifiedRounds(own, this.pin)
      if (!providerSeen && own.some((chunk) => chunk.authored && chunk.providerKey === this.pin.providerKey)) {
        providerSeen = true
        this.status('AGENT_PROVIDER_ACTIVE')
      }
      if (!approvalShown && own.some((chunk) => chunk.approvalPending)) {
        approvalShown = true
        this.status('AWAITING_DESKTOP_APPROVAL')
      }
      const status = own.findLast((chunk) => chunk.completion)?.completion
      if (!status) continue
      owned.settled = true
      this.status('AGENT_RUN_TERMINAL')
      if (status.state !== 'completed') fail('AGENT_RUN_FAILED')
      if (status.model !== this.pin.model) fail('AGENT_PROVIDER_CHANGED')
      if (status.stopReason && !['eos', 'stopSequence'].includes(status.stopReason)) fail('AGENT_OUTPUT_INVALID')
      const answer = verifiedFinalText(own, completedRounds)
      if (!answer.trim()) fail('AGENT_OUTPUT_INVALID')
      // Keep private text out of object inspection and serialization.
      return Object.freeze({ answerText: () => answer, conversationId: () => owned.run.chatId })
    }
  }
}
