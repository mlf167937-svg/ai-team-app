package com.xcam.app

import android.graphics.ColorMatrix

/** Backend foto yang benar-benar dijalankan aplikasi. Vulkan/Zink ditampilkan terpisah
 * sebagai kemampuan perangkat, tetapi tidak dipilih tanpa backend pemrosesan yang nyata. */
enum class Renderer(val label: String) {
    AUTO("Auto Best Renderer"),
    VULKAN("Vulkan Renderer"),
    OPENGL("OpenGL ES Renderer"),
    ZINK("Zink Renderer"),
    CPU("CPU Fallback")
}

/** Parameter preset warna. Glow diproses oleh jalur shader/CPU, bukan sekadar label UI. */
class Filt(
    val name: String,
    val sat: Float = 1f,
    val con: Float = 1f,
    val bri: Float = 1f,
    val tint: FloatArray = floatArrayOf(1f, 1f, 1f),
    val sepia: Float = 0f,
    val glow: Float = 0f
)

val FILTERS = listOf(
    Filt("Normal"),
    Filt("Colorful", sat = 1.18f, con = 1.04f),
    Filt("B&W", sat = 0f, con = 1.12f),
    Filt("Vintage", sat = 1.05f, con = .96f, bri = 1.01f, tint = floatArrayOf(1f, .96f, .9f), sepia = .28f),
    Filt("Cool", tint = floatArrayOf(.96f, .985f, 1.025f)),
    Filt("Warm", tint = floatArrayOf(1.025f, .99f, .955f)),
    Filt("Cinematic", sat = 1.04f, con = 1.08f, tint = floatArrayOf(1.01f, .99f, 1.02f)),
    Filt("Natural HDR", con = 1.02f),
    Filt("Film Look", sat = .92f, con = .98f, bri = 1.015f, tint = floatArrayOf(1.015f, .99f, .96f)),
    Filt("Soft Glow", bri = 1.015f, glow = .22f),
    Filt("Clarity", con = 1.09f),
    Filt("Vibrance", sat = 1.12f),
    Filt("Warm Tone", tint = floatArrayOf(1.025f, .985f, .94f)),
    Filt("Cool Tone", tint = floatArrayOf(.95f, .98f, 1.03f)),
    Filt("Natural Portrait", sat = .96f, con = .99f, bri = 1.015f)
)

/** Look merupakan parameter pemrosesan deterministik, bukan hasil model AI. */
class Look(
    val matrix: FloatArray,
    val sharp: Float,
    val glare: Boolean,
    val noiseReduction: Float,
    val hdr: Boolean,
    val glow: Float
)

object LookBuilder {
    fun build(
        filter: Int,
        enhance: Boolean,
        night: Boolean,
        glare: Boolean,
        noiseReduction: Float = .22f,
        detail: Float = .45f,
        sharpness: Float = .28f,
        hdr: Boolean = true,
        naturalColor: Boolean = true
    ): Look {
        val f = FILTERS[filter.coerceIn(0, FILTERS.lastIndex)]
        var sat = f.sat
        var con = f.con
        var bri = f.bri
        val t = f.tint.clone()
        var sharp = sharpness.coerceIn(0f, 1f) * .28f
        var nr = noiseReduction.coerceIn(0f, 1f) * .42f

        if (enhance) {
            // Auto HD adalah enhancement klasik berbasis sinyal; tidak memakai/menyatakan AI.
            bri *= 1.018f
            con *= 1.018f
            if (naturalColor) sat *= 1.012f
            sharp = (sharp + detail.coerceIn(0f, 1f) * .16f).coerceAtMost(.42f)
            nr = (nr + .08f).coerceAtMost(.55f)
        }
        if (night) {
            bri *= 1.035f
            con *= 1.015f
            t[2] *= .99f
            sharp *= .65f
        }
        if (glare) {
            bri *= .985f
            con *= 1.035f
            sat *= .99f
        }
        if (naturalColor) sat = 1f + (sat - 1f) * .82f

        val cm = ColorMatrix()
        cm.setSaturation(sat)
        if (f.sepia > 0f) {
            val identity = floatArrayOf(
                1f, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                0f, 0f, 1f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
            val sepia = floatArrayOf(
                .393f, .769f, .189f, 0f, 0f,
                .349f, .686f, .168f, 0f, 0f,
                .272f, .534f, .131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
            val m = FloatArray(20) { (1f - f.sepia) * identity[it] + f.sepia * sepia[it] }
            cm.postConcat(ColorMatrix(m))
        }
        cm.postConcat(ColorMatrix().apply { setScale(t[0] * bri, t[1] * bri, t[2] * bri, 1f) })
        val offset = 255f * .5f * (1f - con)
        cm.postConcat(
            ColorMatrix(
                floatArrayOf(
                    con, 0f, 0f, 0f, offset,
                    0f, con, 0f, 0f, offset,
                    0f, 0f, con, 0f, offset,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        return Look(cm.array.clone(), sharp, glare, if (enhance) nr else nr * .45f, hdr, f.glow)
    }
}
