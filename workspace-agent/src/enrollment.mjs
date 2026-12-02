import { coreApi } from './core-api.mjs'

export { workspaceInvitation } from './core-api.mjs'

/** Joined workspaces can have shared=false: that flag describes our own registry, not admission. */
export function joinedWorkspace(rows, exactId) {
  const selected = rows.find((row) => row.id === exactId)
  if (!selected || selected.account || selected.compute || !selected.writable) throw new Error('WORKSPACE_NOT_READY')
  return selected
}

export async function bounded(work, milliseconds, timeoutCode) {
  let timer
  try {
    return await Promise.race([work(), new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error(timeoutCode)), milliseconds)
    })])
  } finally { clearTimeout(timer) }
}

/** Admission is replicated asynchronously; one initial read is not evidence it failed. */
export async function awaitWorkspace(engine, exactId, timeout = 120000, timeoutCode = 'WORKSPACE_NOT_READY', api = coreApi) {
  const stream = api.watchWorkspaces(engine)
  try {
    return await bounded(async () => {
      for (;;) {
        const frame = await stream.next()
        if (frame.done) throw new Error('WORKSPACE_NOT_READY')
        const rows = frame.value
        if (!Array.isArray(rows) || rows.length > 256) throw new Error('WORKSPACE_NOT_READY')
        const row = rows.find((row) => row.id === exactId)
        if (row?.account || row?.compute) throw new Error('WORKSPACE_INVITE_REQUIRED')
        if (row?.workspace && row.open) return row
        if (row?.writable) return joinedWorkspace(rows, exactId)
      }
    }, timeout, timeoutCode)
  } finally { await closeWorkspaceWatch(stream) }
}

export async function closeWorkspaceWatch(watcher) {
  // Some iterators queue return() behind next(). Do not hide the admission
  // outcome behind a stuck watcher; the operation's Core owner closes it too.
  try { await bounded(() => watcher?.return?.(), 2000, 'WORKSPACE_WATCH_CLOSE_TIMEOUT') }
  catch { /* The enclosing Core session owns the transport. */ }
}
