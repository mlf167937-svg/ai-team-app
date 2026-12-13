package com.xcam.app

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pemroses foto di GPU memakai OpenGL ES 2.0 (offscreen, tanpa layar).
 * Satu pass shader: penajaman ringan + matriks warna + kompresi highlight.
 * Mengembalikan null jika GPU/driver gagal, sehingga pemanggil bisa pindah ke CPU.
 */
object GlProcessor {

    private const val VS = """
        attribute vec2 p;
        varying vec2 v;
        void main(){ v = p * 0.5 + 0.5; gl_Position = vec4(p, 0.0, 1.0); }
    """

    private const val FS = """
        precision highp float;
        varying vec2 v;
        uniform sampler2D t;
        uniform vec2 px;
        uniform mat3 cm;
        uniform vec3 off;
        uniform float sharp;
        uniform float glare;
        void main(){
            vec3 c = texture2D(t, v).rgb;
            vec3 n = texture2D(t, v + vec2(px.x, 0.0)).rgb
                   + texture2D(t, v - vec2(px.x, 0.0)).rgb
                   + texture2D(t, v + vec2(0.0, px.y)).rgb
                   + texture2D(t, v - vec2(0.0, px.y)).rgb;
            vec3 s = clamp(c * (1.0 + 4.0 * sharp) - sharp * n, 0.0, 1.0);
            vec3 o = clamp(cm * s + off, 0.0, 1.0);
            vec3 hi = vec3(0.65) + (o - 0.65) * 0.5;
            o = mix(o, hi, step(0.65, o) * glare);
            gl_FragColor = vec4(clamp(o, 0.0, 1.0), 1.0);
        }
    """

    fun process(src: Bitmap, look: Look): Bitmap? {
        var dpy = EGL14.EGL_NO_DISPLAY
        var ctx = EGL14.EGL_NO_CONTEXT
        var surf = EGL14.EGL_NO_SURFACE
        val tex = IntArray(2)
        val fbo = IntArray(1)
        var prog = 0
        try {
            dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val ver = IntArray(2)
            if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) return null
            val cfgAttr = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val cfgs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            if (!EGL14.eglChooseConfig(dpy, cfgAttr, 0, cfgs, 0, 1, num, 0) || num[0] < 1) return null
            ctx = EGL14.eglCreateContext(
                dpy, cfgs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            )
            surf = EGL14.eglCreatePbufferSurface(
                dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
            )
            if (ctx == EGL14.EGL_NO_CONTEXT || surf == EGL14.EGL_NO_SURFACE) return null
            if (!EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) return null

            val maxTex = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
            var bmp = src
            val longSide = maxOf(src.width, src.height)
            if (maxTex[0] in 1 until longSide) {
                val k = maxTex[0].toFloat() / longSide
                bmp = Bitmap.createScaledBitmap(src, (src.width * k).toInt(), (src.height * k).toInt(), true)
            }
            val w = bmp.width
            val h = bmp.height

            prog = link(VS, FS)
            GLES20.glUseProgram(prog)

            GLES20.glGenTextures(2, tex, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
            texParams()
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[1])
            texParams()
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)

            GLES20.glGenFramebuffers(1, fbo, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[1], 0)
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) return null
            GLES20.glViewport(0, 0, w, h)

            // Android ColorMatrix (baris-utama, 4x5) -> mat3 kolom-utama + offset
            val m = look.matrix
            val mat3 = FloatArray(9)
            for (j in 0..2) for (i in 0..2) mat3[j * 3 + i] = m[i * 5 + j]
            GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(prog, "cm"), 1, false, mat3, 0)
            GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "off"), m[4] / 255f, m[9] / 255f, m[14] / 255f)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "px"), 1f / w, 1f / h)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "sharp"), look.sharp)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "glare"), if (look.glare) 1f else 0f)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
            GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "t"), 0)

            val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
            quad.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
            val loc = GLES20.glGetAttribLocation(prog, "p")
            GLES20.glEnableVertexAttribArray(loc)
            GLES20.glVertexAttribPointer(loc, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) return null
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            buf.position(0)
            out.copyPixelsFromBuffer(buf)
            if (bmp !== src) bmp.recycle()
            return out
        } catch (e: Throwable) {
            return null
        } finally {
            try {
                if (tex[0] != 0) GLES20.glDeleteTextures(2, tex, 0)
                if (fbo[0] != 0) GLES20.glDeleteFramebuffers(1, fbo, 0)
                if (prog != 0) GLES20.glDeleteProgram(prog)
            } catch (_: Throwable) {
            }
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf)
                if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
                EGL14.eglTerminate(dpy)
            }
        }
    }

    private fun texParams() {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun compile(type: Int, code: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, code)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(s)
            GLES20.glDeleteShader(s)
            error("shader: $log")
        }
        return s
    }

    private fun link(vs: String, fs: String): Int {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) error("link: " + GLES20.glGetProgramInfoLog(p))
        return p
    }
}
