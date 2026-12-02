package org.example.qvackeyboard.runtime

/** Only exact same-app private-worker identity is eligible, never a display name or guessed PID. */
internal data class WorkerProcess(val pid: Int, val uid: Int, val processName: String)
internal fun selectPrivateWorker(rows: List<WorkerProcess>, ownUid: Int, ownPid: Int, name: String): WorkerProcess? =
    rows.filter { it.uid == ownUid && it.pid != ownPid && it.processName == name }.singleOrNull()
