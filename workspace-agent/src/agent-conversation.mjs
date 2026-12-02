import { privateJsonRecord } from './private-json-record.mjs'
import { safeId, validChatId, coreApi } from './core-api.mjs'

const unavailable = () => { throw new Error('AGENT_CONVERSATION_UNAVAILABLE') }
const key = (pin) => ({ mesh: pin.mesh, agent: pin.agent, provider: pin.providerKey })

/** Track the latest app-created chat. Never look up or adopt a chat by title. */
export class AgentConversation {
  constructor(engine, store, api = coreApi) { this.engine = engine; this.store = store; this.api = api }

  async savedChat(pin) {
    const saved = await this.store.read()
    if (saved === null) return null
    const identity = key(pin)
    if (!validChatId(saved.chatId)) unavailable()
    // A previous pairing must not disclose its conversation ID to the new route.
    if (Object.entries(identity).some(([field, value]) => saved[field] !== value)) return null
    return saved.chatId
  }

  async prepare(pin, stillCurrent, expectedChat = null, fresh = false) {
    const identity = key(pin)
    if (fresh && expectedChat !== null) unavailable()
    const saved = fresh ? null : await this.store.read()
    if (expectedChat !== null && saved?.chatId !== expectedChat) unavailable()
    if (!stillCurrent()) unavailable()
    // Core creates a fresh chat and its first request in the same sendMessage batch.
    if (saved === null) return null
    if (Object.keys(saved).length !== 4 || !validChatId(saved.chatId) || Object.keys(identity).some((name) => saved[name] !== identity[name]))
      unavailable()
    const chat = await this.checkedChat(pin, saved.chatId)
    // The desktop owns conversation history. Only observe this turn's new
    // chunks on the phone, while still correlating every result by run ID.
    const tail = await this.api.conversationTail(this.engine, pin.mesh, chat.id)
    if (!Array.isArray(tail) || tail.length > 1) unavailable()
    const after = tail.length ? tail[0] : 0
    if (!Number.isSafeInteger(after) || after < 0) unavailable()
    return { chatId: chat.id, after }
  }

  async checkedChat(pin, chatId) {
    if (!validChatId(chatId)) unavailable()
    let chat
    try { chat = await this.api.getChat(this.engine, pin.mesh, chatId) }
    catch { unavailable() }
    if (chat?.id !== chatId || chat.agent !== pin.agent || chat.deleted) unavailable()
    return chat
  }

  async rememberSubmission(pin, chatId, stillCurrent) {
    await this.checkedChat(pin, chatId)
    // A late send or readback must never replace a newer clarification pointer.
    if (!stillCurrent()) unavailable()
    try { await this.store.save({ ...key(pin), chatId }, stillCurrent) }
    catch { throw new Error('AGENT_CHAT_REFERENCE_UNSAVED') }
  }
}

function chatReference(value) {
  if (Object.keys(value).length !== 4 || !validChatId(value.chatId) || !safeId(value.agent) ||
      ![value.mesh, value.provider].every(id => typeof id === 'string' && /^[a-f0-9]{64}$/.test(id))) unavailable()
  return value
}

export function fileConversationStore(fs, directory) {
  return privateJsonRecord(fs, directory, 'qboard-conversation-v1.json', chatReference, 'AGENT_CONVERSATION_UNAVAILABLE')
}
