package org.example.qvackeyboard.runtime

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.*

/** This app's private worker only. Confirm ESRCH; an empty process list is not proof of termination. */
internal class PrivateWorkerTermination private constructor(private val worker: WorkerProcess, private val manager: ActivityManager) {
    suspend fun stopAndConfirm() = withContext(Dispatchers.IO) {
        if (isDead()) return@withContext
        val current = manager.runningAppProcesses?.map { WorkerProcess(it.pid, it.uid, it.processName) }.orEmpty()
        check(worker in current && worker.uid == Process.myUid() && worker.pid != Process.myPid())
        Process.killProcess(worker.pid)
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (!isDead()) {
            check(SystemClock.elapsedRealtime() < deadline)
            delay(25)
        }
    }
    fun isAlive(): Boolean = !isDead()

    private fun isDead(): Boolean = try {
        Os.kill(worker.pid, 0)
        false
    } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ESRCH) true else throw error
    }
    companion object {
        fun attach(context: Context): PrivateWorkerTermination {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val rows = manager.runningAppProcesses?.map { WorkerProcess(it.pid, it.uid, it.processName) }.orEmpty()
            val worker = selectPrivateWorker(rows, Process.myUid(), Process.myPid(), "${context.packageName}:qvac_worker")
            return PrivateWorkerTermination(requireNotNull(worker), manager)
        }
    }
}
