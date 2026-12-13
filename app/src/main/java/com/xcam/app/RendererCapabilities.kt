package com.xcam.app

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Hanya melaporkan kemampuan yang dapat diverifikasi melalui API publik atau EGL runtime. */
class RendererCapabilities private constructor(
    val gl: GlProcessor.DeviceInfo?,
    val vulkanHardwareLevel: Int?,
    val vulkanHardwareVersion: Int?,
    val zinkDetected: Boolean
) {
    val glAvailable: Boolean get() = gl != null
    val vulkanReportedByAndroid: Boolean get() = vulkanHardwareLevel != null || vulkanHardwareVersion != null

    fun summary(): String = buildString {
        append("GPU: ").append(gl?.renderer ?: "OpenGL ES tidak dapat diinisialisasi")
        append("\nVendor: ").append(gl?.vendor ?: "Tidak diketahui")
        append("\nAPI: ").append(gl?.version ?: "Tidak tersedia")
        append("\nVulkan hardware feature: ").append(
            when {
                vulkanHardwareVersion != null -> "terdeteksi (versi feature $vulkanHardwareVersion)"
                vulkanHardwareLevel != null -> "terdeteksi (level feature $vulkanHardwareLevel)"
                else -> "tidak dilaporkan Android"
            }
        )
        append("\nZink: ").append(if (zinkDetected) "nama driver terdeteksi di EGL; bukan backend terpisah" else "tidak terdeteksi")
        append("\nAndroid: ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(')')
    }

    companion object {
        fun detect(context: Context): RendererCapabilities {
            val glInfo = GlProcessor.queryDeviceInfo()
            val features = context.packageManager.systemAvailableFeatures
            val vkLevel = features.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL }?.version
            val vkVersion = features.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }?.version
            val driverText = "${glInfo?.renderer.orEmpty()} ${glInfo?.vendor.orEmpty()}"
            val zink = driverText.contains("zink", ignoreCase = true)
            return RendererCapabilities(glInfo, vkLevel, vkVersion, zink)
        }
    }
}
