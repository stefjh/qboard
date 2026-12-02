import { CoreAgentRunner, validateAgentPin } from './core-agent.mjs'
import { interactiveAnswerQuestion, interactiveChoiceAnswer, validAgentQuestion } from './agent-question.mjs'
import { agentRequestContext } from './agent-request-context.mjs'
import { coreApi, validChatId } from './core-api.mjs'

/** Phone scope is narrower than the terminal proof. Shell execution and generic
 * MCP are excluded; the desktop still owns its built-in skill and approval policy. */
export function requireKeyboardAgentPolicy({ execDisabled, mcpCallDisabled }) {
  if (!execDisabled || !mcpCallDisabled)
    throw new Error('DELEGATION_POLICY_REJECTED')
}

function readTurnOptions(value) {
  if (!value || Array.isArray(value) || Object.keys(value).sort().join(',') !== 'chat,instructions,style' ||
      !['ask', 'draft'].includes(value.style) || !['continue', 'fresh'].includes(value.chat) ||
      typeof value.instructions !== 'string' || [...value.instructions].length > 500 ||
      /[\x00-\x08\x0b-\x1f\x7f-\x9f]/.test(value.instructions))
    throw new Error('INVALID_REQUEST')
  return { preferences: { style: value.style, instructions: value.instructions }, fresh: value.chat === 'fresh' }
}

const failure = (error) => {
  switch (error?.message) {
    case 'PROVIDER_CHANGED':
    case 'AGENT_POLICY_CHANGED':
    case 'AGENT_PROVIDER_CHANGED':
    case 'AGENT_NOT_AVAILABLE': return 'PROVIDER_CHANGED'
    case 'DELEGATION_POLICY_REJECTED':
    case 'AGENT_CHAT_REFERENCE_UNSAVED':
    case 'AGENT_CONVERSATION_UNAVAILABLE':
    case 'WORKSPACE_NOT_READY':
    case 'WORKSPACE_AGENT_NOT_READY':
    case 'AGENT_NOT_UNIQUE':
    case 'WORKSPACE_PROJECT_REQUIRED':
    case 'WORKSPACE_PROJECT_AMBIGUOUS':
    case 'WORKSPACE_PROJECT_PEER_UNCONFIRMED':
    case 'WORKSPACE_PROJECT_WRITE_PENDING':
    case 'REMOTE_STATE_UNKNOWN':
    case 'INVALID_REQUEST':
    case 'RUNTIME_BUSY': return error.message
    case 'AGENT_RUN_FAILED': return 'DESKTOP_RUN_ENDED'
    case 'AGENT_OUTPUT_INVALID': return 'INVALID_OUTPUT'
    case 'PROVIDER_OFFLINE':
    case 'AGENT_TIMEOUT': return 'PROVIDER_OFFLINE'
    // A failed stream/send is not proof that a submitted action did not run.
    default: return 'REMOTE_STATE_UNKNOWN'
  }
}

/** Implements the paired exchange's describe/start/cancel contract without
 * exposing tools, routing, credentials, attachments or approval RPCs to Android. */
export class ConfiguredAgentDelegate {
  constructor(engine, savedPin, onStatus, conversation = null, api = coreApi, otherMembers = null) {
    this.otherMembers = otherMembers
    const pin = validateAgentPin(savedPin)
    this.runner = new CoreAgentRunner(engine, pin, onStatus, requireKeyboardAgentPolicy, 'QBoard keyboard', api)
    this.conversation = conversation
    this.description = Object.freeze({ mesh: pin.mesh, agent: pin.agent, providerKey: pin.providerKey,
      model: pin.model, policy: pin.policy })
  }
  async describe() {
    try { await this.runner.verify(); return this.description }
    catch (error) { throw new Error(failure(error)) }
  }
  async savedChat() { return this.conversation.savedChat(this.runner.pin) }

  start(input, expected, timeout, reviewed) {
    if (!this.conversation) throw new Error('AGENT_CONVERSATION_UNAVAILABLE')
    const keys = Object.keys(this.description)
    if (!expected || Object.keys(expected).length !== keys.length || keys.some((key) => expected[key] !== this.description[key]))
      throw new Error('PROVIDER_CHANGED')
    const expectedChat = input?.conversation ?? null
    const hasContinuation = !!input && Object.hasOwn(input, 'conversation')
    const hasPreferences = !!input && Object.hasOwn(input, 'preferences')
    if (!input || Object.keys(input).length !== (hasContinuation || hasPreferences ? 3 : 2) || !validAgentQuestion(input.question) ||
        (hasPreferences && hasContinuation) || (hasContinuation && !validChatId(expectedChat)) ||
        !Number.isSafeInteger(timeout) || timeout < 1 || timeout > 7200000)
      throw new Error('INVALID_REQUEST')
    const context = agentRequestContext(input.context)
    const { preferences, fresh } = hasPreferences ? readTurnOptions(input.preferences) : { fresh: false }
    const present = hasContinuation ? (choice) => interactiveChoiceAnswer(choice, context)
      : (question) => interactiveAnswerQuestion(question, preferences, context)
    if (!reviewed || Object.keys(reviewed).sort().join(',') !== 'chat,text' || typeof reviewed.text !== 'string' ||
        !(reviewed.chat === null || validChatId(reviewed.chat))) throw new Error('INVALID_REQUEST')
    const result = this.runner.execute(input.question, timeout, {
      present, conversation: this.conversation, expectedChat, fresh, reviewed
    }).then((answer) => {
      const text = answer.answerText().trim()
      if ([...text].length > 16384 || /[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f]/.test(text)) throw new Error('AGENT_OUTPUT_INVALID')
      return { text, conversation: answer.conversationId() }
    }).catch((error) => { throw new Error(failure(error), { cause: error }) })
    return { result, async release() { /* The runner releases its own Core stream. */ } }
  }
  async cancelPending() { await this.runner.cancelPending() }
}
