import { createHash, Buffer } from '#hash-primitives'

/** Canonical, length-prefixed metadata only; matches the workflow fingerprint contract. */
export function fingerprint(...fields) {
  const hash = createHash('sha256')
  for (const field of fields) {
    const bytes = Buffer.from(field)
    const length = Buffer.alloc(4); length.writeUInt32BE(bytes.length)
    hash.update(length); hash.update(bytes)
  }
  return hash.digest('hex')
}
