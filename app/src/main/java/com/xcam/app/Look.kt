package com.xcam.app

import android.graphics.ColorMatrix

/** Pilihan mesin pemroses foto. */
enum class Renderer(val label: String) {
    AUTO("Otomatis (GPU, cadangan CPU)"),
    GL("OpenGL ES (GPU)"),
    CPU("CPU (paling kompatibel)")
}

/** Parameter satu filter. Semua dikalikan jadi satu matriks warna 4x5. */
class Filt(
    val name: String,
    val sat: Float = 1f,
    val con: Float = 1f,
    val bri: Float = 1f,
    val tint: FloatArray = floatArrayOf(1f, 1f, 1f),
    val sepia: Float = 0f
)

val FILTERS = listOf(
    Filt("Normal"),
    Filt("Colorful", sat = 1.45f, con = 1.08f, bri = 1.03f),
    Filt("B&W", sat = 0f, con = 1.2f, bri = 1.03f),
    Filt("Vintage", sat = 1.1f, con = .94f, bri = 1.04f, tint = floatArrayOf(1f, .94f, .87f), sepia = .45f),
    Filt("Cool", bri = 1.06f, tint = floatArrayOf(.82f, .9f, 1f)),
    Filt("Warm", bri = 1.06f, tint = floatArrayOf(1f, .9f, .76f)),
    Filt("Sinema", sat = 1.25f, con = 1.2f, tint = floatArrayOf(.94f, .9f, 1f))
)

/**
 * Hasil akhir "tampilan": satu matriks warna (dipakai preview, OpenGL, dan CPU
 * sehingga hasilnya konsisten), kekuatan penajaman, dan kompresi highlight.
 */
class Look(val matrix: FloatArray, val sharp: Float, val glare: Boolean)

object LookBuilder {
    // "Enhance" halus: sedikit lebih cerah & tajam, tanpa merusak warna asli.
    private const val EN_BRI = 1.05f
    private const val EN_CON = 1.04f
    private const val EN_SAT = 1.05f
    private const val EN_SHARP = 0.25f

    fun build(filter: Int, enhance: Boolean, night: Boolean, glare: Boolean): Look {
        val f = FILTERS[filter]
        var sat = f.sat
        var con = f.con
        var bri = f.bri
        val t = f.tint.clone()
        var sharp = 0f

        if (enhance) {
            bri *= EN_BRI; con *= EN_CON; sat *= EN_SAT; sharp = EN_SHARP
        }
        if (night) {
            bri *= 1.15f; con *= 1.04f
            t[2] *= .97f
            sharp = sharp.coerceAtMost(.1f)
        }
        if (glare) {
            bri *= .93f; con *= 1.1f; sat *= .95f
        }

        val cm = ColorMatrix()
        cm.setSaturation(sat)
        if (f.sepia > 0f) {
            val i = floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
            val s = floatArrayOf(.393f, .769f, .189f, 0f, 0f, .349f, .686f, .168f, 0f, 0f, .272f, .534f, .131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
            val m = FloatArray(20) { (1f - f.sepia) * i[it] + f.sepia * s[it] }
            cm.postConcat(ColorMatrix(m))
        }
        cm.postConcat(ColorMatrix().apply { setScale(t[0] * bri, t[1] * bri, t[2] * bri, 1f) })
        val o = 255f * .5f * (1f - con)
        cm.postConcat(
            ColorMatrix(
                floatArrayOf(
                    con, 0f, 0f, 0f, o,
                    0f, con, 0f, 0f, o,
                    0f, 0f, con, 0f, o,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        return Look(cm.array.clone(), sharp, glare)
    }
}
