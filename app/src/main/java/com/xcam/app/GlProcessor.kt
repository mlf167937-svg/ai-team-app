package com.xcam.app

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.EGLContext
import android.opengl.GLES20
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** Offscreen OpenGL ES 2.0 renderer. Null berarti caller wajib memakai fallback. */
object GlProcessor {
    data class DeviceInfo(val vendor: String, val renderer: String, val version: String, val maxTextureSize: Int) {
        val summary: String get() = "$renderer · $version · max texture $maxTextureSize"
    }

    private data class EglSession(val display: EGLDisplay, val context: EGLContext, val surface: EGLSurface)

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
        uniform float noise;
        uniform float hdr;
        uniform float glow;

        float lum(vec3 c){ return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
        vec3 tone(vec3 c){
            vec3 lifted = c + 0.035 * (1.0-c) * (1.0-c);
            return clamp(lifted / (1.0 + 0.12 * lifted), 0.0, 1.0);
        }
        void main(){
            vec3 c = texture2D(t, v).rgb;
            vec3 n = texture2D(t, v + vec2(px.x, 0.0)).rgb
                   + texture2D(t, v - vec2(px.x, 0.0)).rgb
                   + texture2D(t, v + vec2(0.0, px.y)).rgb
                   + texture2D(t, v - vec2(0.0, px.y)).rgb;
            vec3 avg = n * 0.25;
            float edge = abs(lum(c) - lum(avg));
            float nr = noise * (1.0 - smoothstep(0.025, 0.18, edge));
            vec3 denoised = mix(c, avg, nr);
            vec3 s = clamp(denoised + (denoised - avg) * sharp, 0.0, 1.0);
            vec3 o = clamp(cm * s + off, 0.0, 1.0);
            if (glare > 0.5) o = mix(o, min(o, vec3(0.66) + (o-0.66)*0.58), step(vec3(0.66), o));
            if (hdr > 0.5) o = tone(o);
            float bloom = max(lum(avg) - 0.68, 0.0) * glow;
            o += max(avg-o, vec3(0.0)) * bloom;
            gl_FragColor = vec4(clamp(o, 0.0, 1.0), 1.0);
        }
    """

    fun queryDeviceInfo(): DeviceInfo? {
        val session = createSession() ?: return null
        return try {
            val vendor = GLES20.glGetString(GLES20.GL_VENDOR).orEmpty().ifBlank { "Unknown GPU vendor" }
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER).orEmpty().ifBlank { "Unknown GPU" }
            val version = GLES20.glGetString(GLES20.GL_VERSION).orEmpty().ifBlank { "OpenGL ES" }
            val max = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, max, 0)
            DeviceInfo(vendor, renderer, version, max[0])
        } catch (_: Throwable) {
            null
        } finally {
            destroySession(session)
        }
    }

    fun process(src: Bitmap, look: Look): Bitmap? {
        var session: EglSession? = null
        val textures = IntArray(2)
        val framebuffer = IntArray(1)
        var program = 0
        var output: Bitmap? = null
        try {
            session = createSession() ?: return null
            val maxTexture = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTexture, 0)
            val w = src.width
            val h = src.height
            if (maxTexture[0] <= 0 || maxOf(w, h) > maxTexture[0]) return null

            program = link(VS, FS)
            GLES20.glUseProgram(program)
            GLES20.glGenTextures(2, textures, 0)

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[0])
            textureParameters()
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, src, 0)

            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[1])
            textureParameters()
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)

            GLES20.glGenFramebuffers(1, framebuffer, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer[0])
            GLES20.glFramebufferTexture2D(
                GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, textures[1], 0
            )
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) return null

            GLES20.glViewport(0, 0, w, h)
            val matrix = look.matrix
            val mat3 = FloatArray(9)
            for (column in 0..2) for (row in 0..2) mat3[column * 3 + row] = matrix[row * 5 + column]
            GLES20.glUniformMatrix3fv(GLES20.glGetUniformLocation(program, "cm"), 1, false, mat3, 0)
            GLES20.glUniform3f(
                GLES20.glGetUniformLocation(program, "off"),
                matrix[4] / 255f, matrix[9] / 255f, matrix[14] / 255f
            )
            GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "px"), 1f / w, 1f / h)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "sharp"), look.sharp)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "glare"), if (look.glare) 1f else 0f)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "noise"), look.noiseReduction)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "hdr"), if (look.hdr) 1f else 0f)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "glow"), look.glow)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[0])
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "t"), 0)

            val vertices: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer()
            vertices.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
            val position = GLES20.glGetAttribLocation(program, "p")
            GLES20.glEnableVertexAttribArray(position)
            GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, vertices)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glFinish()
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) return null

            val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            if (GLES20.glGetError() != GLES20.GL_NO_ERROR) return null

            val rendered = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            output = rendered
            val row = IntArray(w)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val red = pixels.get().toInt() and 255
                    val green = pixels.get().toInt() and 255
                    val blue = pixels.get().toInt() and 255
                    val alpha = pixels.get().toInt() and 255
                    row[x] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
                }
                // GL row 0 corresponds to the first bitmap row after this quad's UV mapping.
                rendered.setPixels(row, 0, w, 0, y, w, 1)
            }
            return rendered
        } catch (_: OutOfMemoryError) {
            output?.recycle()
            return null
        } catch (_: Throwable) {
            output?.recycle()
            return null
        } finally {
            try {
                if (textures[0] != 0 || textures[1] != 0) GLES20.glDeleteTextures(2, textures, 0)
                if (framebuffer[0] != 0) GLES20.glDeleteFramebuffers(1, framebuffer, 0)
                if (program != 0) GLES20.glDeleteProgram(program)
            } catch (_: Throwable) {
            }
            session?.let { destroySession(it) }
        }
    }

    private fun createSession(): EglSession? {
        var display: EGLDisplay? = null
        var context: EGLContext? = null
        var surface: EGLSurface? = null
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) return null
            val versions = IntArray(2)
            if (!EGL14.eglInitialize(display, versions, 0, versions, 1)) return null
            val configAttributes = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            if (!EGL14.eglChooseConfig(display, configAttributes, 0, configs, 0, 1, count, 0) || count[0] < 1) {
                EGL14.eglTerminate(display)
                return null
            }
            context = EGL14.eglCreateContext(
                display, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            )
            surface = EGL14.eglCreatePbufferSurface(
                display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
            )
            if (context == EGL14.EGL_NO_CONTEXT || surface == EGL14.EGL_NO_SURFACE ||
                !EGL14.eglMakeCurrent(display, surface, surface, context)
            ) {
                if (surface != null && surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != null && context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
                return null
            }
            return EglSession(display!!, context!!, surface!!)
        } catch (_: Throwable) {
            try {
                if (display != null && display != EGL14.EGL_NO_DISPLAY) {
                    if (surface != null && surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                    if (context != null && context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                    EGL14.eglTerminate(display)
                }
            } catch (_: Throwable) {
            }
            return null
        }
    }

    private fun destroySession(session: EglSession) {
        try {
            EGL14.eglMakeCurrent(session.display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(session.display, session.surface)
            EGL14.eglDestroyContext(session.display, session.context)
            EGL14.eglTerminate(session.display)
        } catch (_: Throwable) {
        }
    }

    private fun textureParameters() {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        check(shader != 0) { "OpenGL tidak dapat membuat shader" }
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            error("Shader compile gagal: $log")
        }
        return shader
    }

    private fun link(vertex: String, fragment: String): Int {
        val vertexShader = compile(GLES20.GL_VERTEX_SHADER, vertex)
        val fragmentShader = try {
            compile(GLES20.GL_FRAGMENT_SHADER, fragment)
        } catch (e: Throwable) {
            GLES20.glDeleteShader(vertexShader)
            throw e
        }
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)
        GLES20.glDeleteShader(vertexShader)
        GLES20.glDeleteShader(fragmentShader)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            error("Shader link gagal: $log")
        }
        return program
    }
}
