package com.xcam.app

import android.graphics.Bitmap

/** Resolusi sumber dipertahankan. GPU gagal/terbatas ukuran tekstur -> CPU, bukan resize diam-diam. */
object ImageProcessor {
    class Result(
        val bitmap: Bitmap,
        val engine: String,
        val fallbackReason: String? = null
    )

    fun run(src: Bitmap, look: Look, renderer: Renderer): Result {
        when (renderer) {
            Renderer.CPU -> return Result(CpuProcessor.process(src, look), "CPU")
            Renderer.VULKAN -> {
                val out = CpuProcessor.process(src, look)
                return Result(out, "CPU fallback", "Backend Vulkan foto belum tersedia di build ini")
            }
            Renderer.ZINK -> {
                val out = CpuProcessor.process(src, look)
                return Result(out, "CPU fallback", "Zink tidak dapat dipilih sebagai backend terpisah oleh aplikasi ini")
            }
            Renderer.AUTO, Renderer.OPENGL -> Unit
        }

        val gpu = GlProcessor.process(src, look)
        if (gpu != null) return Result(gpu, "OpenGL ES 2.0")

        val fallback = CpuProcessor.process(src, look)
        val reason = when (renderer) {
            Renderer.OPENGL -> "Inisialisasi GPU, shader, alokasi, atau batas tekstur gagal"
            else -> "GPU tidak kompatibel/stabil untuk foto ini; dialihkan ke CPU"
        }
        return Result(fallback, "CPU fallback", reason)
    }
}
