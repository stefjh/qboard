package org.example.qvackeyboard.runtime

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import io.tether.qvac.sdk.barekit.QvacWorkerService

/** Owns the sole auto-create binding used by the pinned Android transport. */
internal class SdkWorkerBinding(context: Context) : ContextWrapper(context.applicationContext) {
    private var connection: ServiceConnection? = null

    // AndroidServiceTransport resolves applicationContext before binding. Keep
    // this narrow wrapper on that path so local detach is independent of its RPCs.
    override fun getApplicationContext(): Context = this

    @Synchronized
    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
        require(service.component?.className == QvacWorkerService::class.java.name)
        check(connection == null)
        connection = conn
        return try {
            super.bindService(service, conn, flags)
        } catch (failure: Exception) {
            detach()
            throw failure
        }
    }

    @Synchronized
    override fun unbindService(conn: ServiceConnection) {
        if (connection !== conn) return
        try {
            super.unbindService(conn)
        } catch (_: IllegalArgumentException) {
            // Android already dropped this binding or never registered it.
        }
        connection = null
    }

    @Synchronized
    fun detach() { connection?.let(::unbindService) }
}
