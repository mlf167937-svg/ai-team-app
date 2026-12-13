package com.xcam.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** CPU renderer dengan buffer baris bergulir agar tidak membuat IntArray sebesar foto. */
object CpuProcessor {

    fun process(src: Bitmap, look: Look): Bitmap {
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(ColorMatrix(look.matrix))
            }
            Canvas(out).drawBitmap(src, 0f, 0f, paint)
            if (look.glare || look.sharp > 0f || look.noiseReduction > 0f || look.hdr || look.glow > 0f) {
                post(out, look)
            }
            return out
        } catch (error: Throwable) {
            if (!out.isRecycled) out.recycle()
            throw error
        }
    }

    private fun post(bitmap: Bitmap, look: Look) {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 3 || h < 3) return

        val above = IntArray(w)
        val middle = IntArray(w)
        val below = IntArray(w)
        val output = IntArray(w)
        bitmap.getPixels(above, 0, w, 0, 0, w, 1)
        bitmap.getPixels(middle, 0, w, 0, 1, w, 1)

        val nr = look.noiseReduction.coerceIn(0f, .6f)
        val sharp = look.sharp.coerceIn(0f, .45f)
        val glow = look.glow.coerceIn(0f, .35f)

        for (y in 1 until h - 1) {
            bitmap.getPixels(below, 0, w, 0, y + 1, w, 1)
            middle.copyInto(output)
            for (x in 1 until w - 1) {
                val c = middle[x]
                val l = middle[x - 1]
                val r = middle[x + 1]
                val u = above[x]
                val d = below[x]
                val avgR = (((l shr 16) and 255) + ((r shr 16) and 255) + ((u shr 16) and 255) + ((d shr 16) and 255)) * .25f
                val avgG = (((l shr 8) and 255) + ((r shr 8) and 255) + ((u shr 8) and 255) + ((d shr 8) and 255)) * .25f
                val avgB = ((l and 255) + (r and 255) + (u and 255) + (d and 255)) * .25f
                val cr = (c shr 16) and 255
                val cg = (c shr 8) and 255
                val cb = c and 255
                val avgLum = .2126f * avgR + .7152f * avgG + .0722f * avgB
                val lum = .2126f * cr + .7152f * cg + .0722f * cb
                val edge = abs(lum - avgLum)
                val denoise = nr * (1f - (edge / 44f).coerceIn(0f, 1f))
                var rr = cr + (avgR - cr) * denoise
                var gg = cg + (avgG - cg) * denoise
                var bb = cb + (avgB - cb) * denoise

                // Edge-aware unsharp mask: detail dipertahankan, halo dibatasi.
                rr += (cr - avgR) * sharp
                gg += (cg - avgG) * sharp
                bb += (cb - avgB) * sharp

                if (look.glare) {
                    rr = compressHighlight(rr)
                    gg = compressHighlight(gg)
                    bb = compressHighlight(bb)
                }
                if (look.hdr) {
                    rr = toneMap(rr)
                    gg = toneMap(gg)
                    bb = toneMap(bb)
                }
                if (glow > 0f) {
                    val bright = ((avgLum - 172f) / 83f).coerceIn(0f, 1f) * glow
                    rr += (avgR - rr).coerceAtLeast(0f) * bright
                    gg += (avgG - gg).coerceAtLeast(0f) * bright
                    bb += (avgB - bb).coerceAtLeast(0f) * bright
                }
                output[x] = (0xFF shl 24) or
                    (rr.roundToInt().coerceIn(0, 255) shl 16) or
                    (gg.roundToInt().coerceIn(0, 255) shl 8) or
                    bb.roundToInt().coerceIn(0, 255)
            }
            bitmap.setPixels(output, 0, w, 0, y, w, 1)
            middle.copyInto(above)
            below.copyInto(middle)
        }
    }

    private fun compressHighlight(value: Float): Float =
        if (value <= 168f) value else 168f + (value - 168f) * .58f

    private fun toneMap(value: Float): Float {
        val v = (value / 255f).coerceIn(0f, 1f)
        // Mild toe/shoulder curve, retaining natural mid-tones.
        val lifted = v + .035f * (1f - v) * (1f - v)
        return (lifted / (1f + .12f * lifted) * 255f).coerceIn(0f, 255f)
    }
}
