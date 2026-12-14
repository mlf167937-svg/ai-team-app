package com.xcam.app

import android.graphics.Bitmap

/** Pemilih backend nyata: OpenGL ES dengan fallback eksplisit ke CPU, atau CPU langsung. */
object ImageProcessor {
    class Result(
        val bitmap: Bitmap,
        val engine: String,
        val fallbackReason: String? = null
    )

    fun run(src: Bitmap, look: Look, renderer: Renderer): Result {
        if (renderer == Renderer.CPU) {
            return Result(CpuProcessor.process(src, look), "CPU Renderer")
        }
        val gpu = GlProcessor.process(src, look)
        if (gpu != null) return Result(gpu, GlProcessor.activeBackendLabel())
        val fallback = CpuProcessor.process(src, look)
        return Result(
            fallback,
            "CPU fallback",
            "OpenGL ES gagal pada context, shader, alokasi, atau batas tekstur; pemrosesan foto dialihkan ke CPU."
        )
    }
}
