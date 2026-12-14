package com.xcam.app

import android.content.Context

/** GPU capabilities are only marked available after EGL context creation and shader compile/link. */
class RendererCapabilities private constructor(
    val gl: GlProcessor.DeviceInfo?,
    val cpu: CpuRuntimeProfile
) {
    val glAvailable: Boolean get() = gl?.shaderCompatible == true

    fun summary(): String = buildString {
        append("GPU vendor: ").append(gl?.vendor ?: "Unavailable")
        append("\nGPU renderer: ").append(gl?.renderer ?: "OpenGL ES unavailable")
        append("\nOpenGL ES version: ").append(gl?.version ?: "Not available")
        append("\nGLSL version: ").append(gl?.glslVersion ?: "Not available")
        append("\nMaximum texture size: ").append(gl?.maxTextureSize ?: 0)
        append("\nFragment precision: ").append(gl?.fragmentPrecision ?: "Not available")
        append("\nShader compatibility: ").append(if (glAvailable) "EGL context + shader draw/readback passed" else "Not compatible / probe failed")
        append("\nGLES extensions: ").append(gl?.extensions?.ifBlank { "None reported" } ?: "Not available")
        append("\nCPU profile:\n").append(cpu.summary())
    }

    companion object {
        fun detect(context: Context): RendererCapabilities =
            RendererCapabilities(GlProcessor.queryDeviceInfo(), CpuRuntimeProfile.detect(context))
    }
}
