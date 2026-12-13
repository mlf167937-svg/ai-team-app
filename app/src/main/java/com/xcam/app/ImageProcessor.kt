package com.xcam.app

import android.graphics.Bitmap

/** Memilih mesin pemroses sesuai pilihan pengguna, dengan cadangan CPU. */
object ImageProcessor {

    private const val CPU_MAX_SIDE = 3200

    class Result(val bitmap: Bitmap, val engine: String)

    fun run(src: Bitmap, look: Look, renderer: Renderer): Result {
        if (renderer != Renderer.CPU) {
            val g = GlProcessor.process(src, look)
            if (g != null) return Result(g, "OpenGL ES")
        }
        val side = maxOf(src.width, src.height)
        val s = if (side > CPU_MAX_SIDE) {
            val k = CPU_MAX_SIDE.toFloat() / side
            Bitmap.createScaledBitmap(src, (src.width * k).toInt(), (src.height * k).toInt(), true)
        } else src
        val out = CpuProcessor.process(s, look)
        if (s !== src) s.recycle()
        val label = if (renderer == Renderer.GL) "CPU (GPU gagal)" else "CPU"
        return Result(out, label)
    }
}
