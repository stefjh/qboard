/** Inspect ELF program headers without requiring a machine-specific readelf. */
function readElf(bytes) {
  if (bytes.length < 64 || !bytes.subarray(0, 6).equals(Buffer.from([127, 69, 76, 70, 2, 1])) ||
      bytes.readUInt16LE(18) !== 183) throw new Error('Unexpected native guest ELF')
  const u64 = (at) => {
    const value = Number(bytes.readBigUInt64LE(at))
    if (!Number.isSafeInteger(value)) throw new Error('Invalid ELF offset')
    return value
  }
  const begin = u64(32); const stride = bytes.readUInt16LE(54); const count = bytes.readUInt16LE(56)
  const end = begin + stride * count
  if (begin < 64 || stride !== 56 || count < 1 || count > 256 || end > bytes.length) throw new Error('Invalid ELF program headers')
  const segments = Array.from({ length: count }, (_, i) => {
    const at = begin + i * stride
    return { type: bytes.readUInt32LE(at), offset: u64(at + 8), address: u64(at + 16), size: u64(at + 32) }
  })
  return { begin, end, segments, u64 }
}

/** Android loads program segments; stripping only changes the unused section
 * table and its header fields. Compare all program headers and file-backed
 * segment bytes (including dynamic records), never just the build ID or SONAME. */
export function equivalentElfLoads(left, right) {
  const a = readElf(left); const b = readElf(right)
  const header = b => {
    const copy = Buffer.from(b.subarray(0, 64))
    copy.fill(0, 40, 48) // e_shoff
    return copy.fill(0, 58, 64) // e_shentsize, e_shnum, e_shstrndx
  }
  if (!header(left).equals(header(right)) ||
      !left.subarray(a.begin, a.end).equals(right.subarray(b.begin, b.end)) ||
      !a.segments.some(segment => segment.type === 1)) return false
  return a.segments.every(({ offset, size }) => {
    const end = offset + size
    if (size === 0) return true
    if (end > left.length || end > right.length) throw new Error('Truncated ELF segment')
    // Program headers normally map from offset zero; compare that header
    // separately with the known, non-runtime fields masked as above.
    const start = Math.max(64, offset)
    return left.subarray(start, end).equals(right.subarray(start, end))
  })
}

/** Loader identity may collide even when two output filenames differ. */
export function addonSoname(bytes) {
  const { segments, u64 } = readElf(bytes)
  const dynamic = segments.find((segment) => segment.type === 2)
  if (!dynamic || dynamic.offset + dynamic.size > bytes.length) throw new Error('Missing ELF dynamic table')
  const tags = new Map()
  for (let at = dynamic.offset; at + 16 <= dynamic.offset + dynamic.size; at += 16) {
    const tag = u64(at)
    if (tag === 0) break
    if ([5, 10, 14].includes(tag)) tags.set(tag, u64(at + 8))
  }
  if (!tags.has(14)) return null
  const strings = tags.get(5); const size = tags.get(10); const index = tags.get(14)
  const load = segments.find((segment) => segment.type === 1 && strings >= segment.address && strings + size <= segment.address + segment.size)
  if (!load || index >= size) throw new Error('Invalid ELF strings')
  const base = load.offset + strings - load.address
  const end = bytes.indexOf(0, base + index)
  if (end <= base + index || end >= base + size) throw new Error('Invalid ELF SONAME')
  return bytes.toString('ascii', base + index, end)
}
