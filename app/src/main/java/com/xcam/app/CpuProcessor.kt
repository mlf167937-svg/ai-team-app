package com.xcam.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint

/** Pemroses cadangan tanpa GPU: berjalan di semua HP. */
object CpuProcessor {

    fun process(src: Bitmap, look: Look): Bitmap {
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix(look.matrix))
        }
        Canvas(out).drawBitmap(src, 0f, 0f, paint)
        if (look.glare || look.sharp > 0f) post(out, w, h, look)
        return out
    }

    private fun post(bmp: Bitmap, w: Int, h: Int, look: Look) {
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        if (look.glare) {
            val lut = IntArray(256) { if (it < 165) it else (165 + (it - 165) * .5f).toInt() }
            for (i in px.indices) {
                val c = px[i]
                px[i] = (0xFF shl 24) or
                    (lut[(c shr 16) and 255] shl 16) or
                    (lut[(c shr 8) and 255] shl 8) or
                    lut[c and 255]
            }
        }

        if (look.sharp > 0f) {
            val s = px.copyOf()
            val ai = (look.sharp * 256f).toInt()
            val ki = 256 + 4 * ai
            for (y in 1 until h - 1) {
                var i = y * w + 1
                for (x in 1 until w - 1) {
                    val c = s[i]
                    val l = s[i - 1]
                    val r = s[i + 1]
                    val u = s[i - w]
                    val d = s[i + w]
                    val rr = (ki * ((c shr 16) and 255) -
                        ai * (((l shr 16) and 255) + ((r shr 16) and 255) + ((u shr 16) and 255) + ((d shr 16) and 255))) shr 8
                    val gg = (ki * ((c shr 8) and 255) -
                        ai * (((l shr 8) and 255) + ((r shr 8) and 255) + ((u shr 8) and 255) + ((d shr 8) and 255))) shr 8
                    val bb = (ki * (c and 255) -
                        ai * ((l and 255) + (r and 255) + (u and 255) + (d and 255))) shr 8
                    px[i] = (0xFF shl 24) or
                        (rr.coerceIn(0, 255) shl 16) or
                        (gg.coerceIn(0, 255) shl 8) or
                        bb.coerceIn(0, 255)
                    i++
                }
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }
}
