package com.xcam.app

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.util.Locale

/** Conservative device profile for CPU fallback and diagnostics. */
data class CpuRuntimeProfile(
    val logicalCores: Int,
    val availableProcessors: Int,
    val memoryClassMb: Int,
    val maxHeapMb: Int,
    val supportedAbis: List<String>,
    val recommendedWorkers: Int,
    val lowMemory: Boolean
) {
    fun summary(): String = buildString {
        append("Logical cores: ").append(logicalCores)
        append("\nAvailable processors: ").append(availableProcessors)
        append("\nApp memory class: ").append(memoryClassMb).append(" MB")
        append("\nRuntime max heap: ").append(maxHeapMb).append(" MB")
        append("\nABI: ").append(supportedAbis.joinToString().ifBlank { "unknown" })
        append("\nRecommended workers: ").append(recommendedWorkers)
        append("\nMemory profile: ").append(if (lowMemory) "conservative" else "balanced")
    }

    companion object {
        fun detect(context: Context): CpuRuntimeProfile {
            val runtime = Runtime.getRuntime()
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val logical = runtime.availableProcessors().coerceAtLeast(1)
            val available = runtime.availableProcessors().coerceAtLeast(1)
            val memoryClass = activityManager.memoryClass.coerceAtLeast(16)
            val heap = (runtime.maxMemory() / (1024L * 1024L)).toInt().coerceAtLeast(16)
            val lowMemory = activityManager.isLowRamDevice || memoryClass <= 192 || heap <= 256
            val workers = if (lowMemory) 1 else (available - 1).coerceIn(1, 3)
            return CpuRuntimeProfile(
                logical, available, memoryClass, heap,
                (Build.SUPPORTED_ABIS?.toList() ?: listOf(Build.CPU_ABI)).map { it.lowercase(Locale.US) },
                workers, lowMemory
            )
        }
    }
}
