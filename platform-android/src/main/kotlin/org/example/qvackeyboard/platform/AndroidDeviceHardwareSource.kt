package org.example.qvackeyboard.platform

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import org.example.qvackeyboard.workflows.DeviceHardware
import org.example.qvackeyboard.workflows.DeviceHardwareSource

class AndroidDeviceHardwareSource(context: Context) : DeviceHardwareSource {
    private val manager = context.getSystemService(ActivityManager::class.java)

    override fun read(): DeviceHardware {
        val memory = manager?.let { service ->
            val info = ActivityManager.MemoryInfo()
            service.getMemoryInfo(info)
            val bytes = if (Build.VERSION.SDK_INT >= 34 && info.advertisedMem > 0) info.advertisedMem else info.totalMem
            bytes.takeIf { it > 0 }
        }
        val processor = if (Build.VERSION.SDK_INT >= 31) {
            Build.SOC_MODEL.takeUnless { it.isBlank() || it.equals(Build.UNKNOWN, ignoreCase = true) }
        } else null
        return DeviceHardware("arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS,
            manager?.isLowRamDevice == true, memory, processor)
    }
}
