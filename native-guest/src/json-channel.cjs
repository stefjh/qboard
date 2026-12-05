'use strict'

const bytes = require('b4a')
const { MAX_FRAME, VERSION } = require('./protocol.cjs')
/** Bounded UTF-8 newline framing for the private worklet; no model policy here. */
class JsonChannel {
  constructor(stream) {
    this.stream = stream; this.partial = null; this.used = 0; this.queue = []; this.waiter = null; this.ended = false
    this.data = (chunk) => {
      let offset = 0
      while (offset < chunk.length && !this.ended) {
        const newline = chunk.indexOf(10, offset)
        const end = newline < 0 ? chunk.length : newline
        const part = chunk.subarray(offset, end)
        // The delimiter belongs to the frame, even when it arrives in the next read.
        if (this.used + part.length >= MAX_FRAME) return this.close()
        if (newline < 0 || this.used) {
          this.partial ??= bytes.alloc(MAX_FRAME)
          this.partial.set(part, this.used)
          this.used += part.length
        }
        if (newline < 0) break
        if (this.queue.length >= 2) return this.close()
        const frame = this.used ? this.partial.subarray(0, this.used) : part
        const text = bytes.toString(frame, 'utf8')
        if (!bytes.equals(bytes.from(text, 'utf8'), frame)) return this.close()
        this.queue.push(text)
        this.used = 0
        offset = newline + 1
        this.flush()
      }
    }
    this.finish = () => { this.ended = true; this.flush() }
    stream.on('data', this.data); stream.on('close', this.finish); stream.on('error', this.finish)
  }
  flush() {
    if (!this.waiter || !this.ended && !this.queue.length) return
    const { resolve, reject } = this.waiter; this.waiter = null
    if (this.ended) reject(new Error('PROVIDER_OFFLINE'))
    else resolve(this.queue.shift())
  }
  async line(timeout) {
    if (this.waiter) throw new Error('RUNTIME_BUSY')
    let timer
    try {
      return await new Promise((resolve, reject) => {
        this.waiter = { resolve, reject }
        timer = setTimeout(() => { this.close() }, timeout)
        this.flush()
      })
    } finally { clearTimeout(timer) }
  }
  async read(timeout) {
    const value = JSON.parse(await this.line(timeout))
    if (!value || value.v !== VERSION || typeof value.type !== 'string') throw new Error('REMOTE_PROTOCOL_FAILED')
    return value
  }
  send(value) {
    const data = bytes.from(JSON.stringify({ ...value, v: VERSION }) + '\n')
    if (this.ended || data.length > MAX_FRAME) throw new Error('REMOTE_PROTOCOL_FAILED')
    this.stream.write(data)
  }
  close() { this.stream.destroy(); this.finish() }
  release() {
    this.close()
    this.stream.removeListener('data', this.data)
    this.stream.removeListener('close', this.finish)
    this.stream.removeListener('error', this.finish)
  }
}

module.exports = { JsonChannel }
