const fail = code => { throw new Error(code) }

// The terminal model label belongs to the run driver. A Desktop can select
// a different agent between rounds without changing that label.
export function verifiedRounds(chunks, pin) {
  const completed = new Set()
  for (const chunk of chunks) {
    if (chunk.kind !== 'model-request') continue
    const round = chunk.round
    if (!round || chunk.providerKey !== pin.providerKey || round.agent !== pin.agent ||
        round.model !== pin.model || !round.id ||
        (round.host !== null && round.host !== pin.providerKey) ||
        (round.taker !== null && round.taker !== pin.providerKey)) fail('AGENT_PROVIDER_CHANGED')
    if (round.state === 'done') {
      if (round.taker !== pin.providerKey) fail('AGENT_PROVIDER_CHANGED')
      completed.add(round.id)
    }
  }
  return completed
}

const utf8Size = (value) => {
  let bytes = 0
  for (const unit of value) {
    const cp = unit.codePointAt(0)
    bytes += cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4
  }
  return bytes
}

// Each tool result ends a narration segment. Bound every segment, including
// discarded narration, and count UTF-8 only once after rejoining split characters.
export function verifiedFinalText(chunks, completedRounds) {
  const maxBytes = 131072
  const parts = []
  let units = 0
  let verified = true
  const segment = () => {
    const text = parts.join('')
    if (utf8Size(text) > maxBytes) fail('AGENT_OUTPUT_INVALID')
    return text
  }
  for (const chunk of chunks) {
    if (chunk.kind === 'tool-result') {
      segment()
      parts.length = 0
      units = 0
      verified = true
    } else if (chunk.kind === 'content') {
      if (typeof chunk.text !== 'string') fail('AGENT_OUTPUT_INVALID')
      units += chunk.text.length
      // UTF-8 requires at least one byte per UTF-16 code unit.
      if (units > maxBytes) fail('AGENT_OUTPUT_INVALID')
      parts.push(chunk.text)
      if (chunk.text && !completedRounds.has(chunk.parent)) verified = false
    }
  }
  if (!verified || !completedRounds.size) fail('AGENT_PROVIDER_CHANGED')
  return segment()
}
