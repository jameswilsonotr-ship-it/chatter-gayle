package io.voxbunny.chatterbox.engine

import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager

data class HardwareTelemetrySnapshot(
    val socModel: String,
    val cpuCores: Int,
    val nativeHeapMb: Int,
    val jvmHeapMb: Int,
    val thermalStatusLabel: String,
    val thermalSeverity: Int,
) {
    val totalRamMb: Int get() = nativeHeapMb + jvmHeapMb
}

class HardwareTelemetryCollector(private val context: Context) {

    fun snapshot(): HardwareTelemetrySnapshot {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val (thermalLabel, severity) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null) {
            when (val status = powerManager.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "NONE" to 0
                PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT" to 1
                PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE" to 2
                PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE" to 3
                PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL" to 4
                PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY" to 5
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN" to 6
                else -> "STATUS_$status" to 1
            }
        } else {
            "NONE" to 0
        }

        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && Build.SOC_MODEL.isNotBlank()) {
            Build.SOC_MODEL
        } else {
            Build.HARDWARE.ifBlank { Build.MODEL }
        }

        val nativeMb = (Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)).toInt()
        val rt = Runtime.getRuntime()
        val jvmMb = ((rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)).toInt()

        return HardwareTelemetrySnapshot(
            socModel = soc,
            cpuCores = rt.availableProcessors(),
            nativeHeapMb = nativeMb,
            jvmHeapMb = jvmMb,
            thermalStatusLabel = thermalLabel,
            thermalSeverity = severity,
        )
    }
}
