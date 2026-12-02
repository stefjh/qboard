/** Store one validated record by atomic replacement; the caller supplies its schema and error code. */
export function privateJsonRecord(fs, directory, filename, validate, failureCode) {
  const unavailable = () => { throw new Error(failureCode) }
  const file = `${directory}/${filename}`
  const unlink = async (target) => {
    try { await fs.unlink(target) } catch (error) { if (error?.code !== 'ENOENT') throw error }
  }
  const read = async () => {
    try {
      const stat = await fs.lstat(file)
      if (!stat.isFile() || stat.isSymbolicLink() || stat.size > 4096) unavailable()
      const value = JSON.parse(await fs.readFile(file, 'utf8'))
      if (!value || Array.isArray(value) || typeof value !== 'object') unavailable()
      return validate(value)
    } catch (error) {
      if (error?.code === 'ENOENT') return null
      unavailable()
    }
  }
  return {
    read,
    async save(value, stillCurrent = () => true) {
      try {
        const dir = await fs.mkdtemp(`${file}.`)
        const next = `${dir}/pointer`
        try {
          const encoded = JSON.stringify(validate(value))
          await fs.writeFile(next, encoded, { mode: 0o600, flag: 'wx' })
          if (!stillCurrent()) unavailable()
          await fs.rename(next, file)
          if (JSON.stringify(await read()) !== encoded) unavailable()
        } finally { try { await unlink(next) } finally { await fs.rmdir(dir) } }
      } catch { unavailable() }
    }
  }
}
