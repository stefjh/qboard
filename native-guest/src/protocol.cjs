'use strict'

// Private Android host-to-worklet protocol. The Kotlin codec is checked against
// the same wire fixtures; vendor Core RPC has its own adapter and version.
const VERSION = 1
const SCOPE = 'native-agent-v1'
const MAX_FRAME = 327680
const MAX_BUDGET_MILLIS = 7200000
const MODES = Object.freeze(['ask', 'ask-fresh', 'join', 'join-device', 'check', 'leave'])
const codes = new Set(['WORKSPACE_INVITE_REQUIRED', 'WORKSPACE_NOT_READY', 'AGENT_NOT_UNIQUE', 'WORKSPACE_PROJECT_REQUIRED', 'WORKSPACE_PROJECT_AMBIGUOUS', 'WORKSPACE_PROJECT_PEER_UNCONFIRMED', 'WORKSPACE_PROJECT_GRANT_UNSEEN', 'WORKSPACE_PROJECT_WRITE_PENDING', 'WORKSPACE_PROJECT_OWNER_MISSING', 'NATIVE_WORKSPACE_EXISTS',
  'ACCOUNT_DEVICE_SOURCE_UNCONFIRMED', 'ACCOUNT_DEVICE_JOIN_UNCONFIRMED', 'ACCOUNT_DEVICE_PROJECT_PENDING', 'WORKSPACE_ADMISSION_TIMEOUT', 'STORAGE_FAILED', 'WORKSPACE_AGENT_NOT_READY', 'WORKSPACE_WORKER_START_FAILED',
  'DESKTOP_RUN_ENDED', 'DELEGATION_POLICY_REJECTED', 'AGENT_CONVERSATION_UNAVAILABLE', 'AGENT_CHAT_REFERENCE_UNSAVED', 'PROVIDER_CHANGED', 'REMOTE_STATE_UNKNOWN', 'INVALID_REQUEST', 'INVALID_OUTPUT',
  'RUNTIME_BUSY', 'PROVIDER_OFFLINE', 'REMOTE_PROTOCOL_FAILED'])

const failureCode = (error) => error?.message === 'AGENT_NOT_AVAILABLE' ? 'PROVIDER_CHANGED'
  : codes.has(error?.message) ? error.message : 'WORKSPACE_NOT_READY'

function helloFrame(description, otherMembers = null) {
  return { ...(otherMembers === null ? {} : { otherMembers }), type: 'hello', scope: SCOPE, peer: description.providerKey, description }
}

module.exports = { VERSION, SCOPE, MAX_FRAME, MAX_BUDGET_MILLIS, MODES, failureCode, helloFrame }
