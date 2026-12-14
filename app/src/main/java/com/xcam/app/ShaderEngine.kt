package com.xcam.app

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Uniform numeric parameter exposed by a shader manifest. */
data class ShaderParameter(
    val name: String,
    val type: String,
    val defaultValue: Float,
    val minValue: Float = 0f,
    val maxValue: Float = 1f
)

data class ShaderManifest(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val minGlesVersion: String,
    val entryPoint: String,
    val parameters: List<ShaderParameter> = emptyList()
)

data class ShaderBundle(
    val manifest: ShaderManifest,
    val fragmentSource: String,
    val vertexSource: String?,
    val previewBytes: ByteArray? = null,
    val custom: Boolean
)

enum class ShaderCompatibilityLevel(val label: String) {
    GPU_AND_CPU("GPU + CPU"), GPU_ONLY("OpenGL ES only"), CPU_ONLY("CPU only"), UNSUPPORTED("Not compatible")
}

data class ShaderPreset(
    val manifest: ShaderManifest,
    val cpuFilterIndex: Int?,
    val fragmentSource: String,
    val compatibility: ShaderCompatibilityLevel = ShaderCompatibilityLevel.GPU_AND_CPU
)

/** Each preset contains an executable GLES fragment shader and a corresponding CPU preset. */
object ShaderRepository {
    private fun shader(effect: String) = """
        precision mediump float;
        varying vec2 vTexCoord;
        uniform sampler2D uTexture;
        uniform float uIntensity;
        void main() {
            vec3 c = texture2D(uTexture, vTexCoord).rgb;
            vec3 outColor = c;
            $effect
            gl_FragColor = vec4(clamp(mix(c, outColor, clamp(uIntensity, 0.0, 1.0)), 0.0, 1.0), 1.0);
        }
    """.trimIndent()

    val builtIns: List<ShaderPreset> = listOf(
        ShaderPreset(ShaderManifest("xcam_ptgi_hrr", "XCAM PTGI HRR", "1.0", "RexStudio", "Natural photographic rendering, smooth highlight rolloff, balanced shadows and restrained micro-contrast.", "2.0", "built-in"), 0, shader("outColor = (c + 0.025 * (1.0-c)) / (1.0 + 0.045*c);")),
        ShaderPreset(ShaderManifest("xcam_cinematic_bsl", "XCAM Cinematic BSL", "1.0", "RexStudio", "Cinematic tonal response with natural skin color and controlled shadow depth.", "2.0", "built-in"), 6, shader("outColor = mix(c * vec3(0.985,0.995,1.012), c * vec3(1.012,1.002,0.988), smoothstep(0.18,0.82,dot(c,vec3(0.2126,0.7152,0.0722))));")),
        ShaderPreset(ShaderManifest("xcam_natural_hdr", "XCAM Natural HDR", "1.0", "RexStudio", "Natural highlight compression and gentle shadow balancing for SDR photos.", "2.0", "built-in"), 7, shader("vec3 lifted = c + 0.045*(1.0-c)*(1.0-c); outColor = lifted / (1.0 + 0.08*lifted);")),
        ShaderPreset(ShaderManifest("xcam_film_neutral", "XCAM Film Neutral", "1.0", "RexStudio", "Neutral film-inspired color, soft tonal curve and balanced blacks.", "2.0", "built-in"), 8, shader("vec3 soft = (c - 0.5) * 0.94 + 0.5; outColor = mix(vec3(dot(soft,vec3(0.2126,0.7152,0.0722))), soft, 0.96) * vec3(1.006,1.0,0.992);")),
        ShaderPreset(ShaderManifest("xcam_natural_portrait", "XCAM Natural Portrait", "1.0", "RexStudio", "Skin-friendly natural color and soft highlight transition; no face retouching.", "2.0", "built-in"), 14, shader("vec3 soft = c / (1.0 + 0.035*c); outColor = mix(c, soft, 0.8);")),
        ShaderPreset(ShaderManifest("xcam_night_clean", "XCAM Night Clean", "1.0", "RexStudio", "Protected highlights and restrained tonal shaping for low-light photographs.", "2.0", "built-in"), 0, shader("outColor = c / (1.0 + 0.06*max(dot(c,vec3(0.2126,0.7152,0.0722))-0.55,0.0));")),
        ShaderPreset(ShaderManifest("xcam_clarity_soft", "XCAM Clarity Soft", "1.0", "RexStudio", "Gentle local contrast and detail enhancement without aggressive sharpening.", "2.0", "built-in"), 10, shader("vec2 px = vec2(1.0/1024.0); vec3 n = texture2D(uTexture,vTexCoord+vec2(px.x,0.0)).rgb + texture2D(uTexture,vTexCoord-vec2(px.x,0.0)).rgb + texture2D(uTexture,vTexCoord+vec2(0.0,px.y)).rgb + texture2D(uTexture,vTexCoord-vec2(0.0,px.y)).rgb; vec3 avg = n*0.25; outColor = c + clamp(c-avg,vec3(-0.08),vec3(0.08))*0.18;")),
        ShaderPreset(ShaderManifest("xcam_warm_film", "XCAM Warm Film", "1.0", "RexStudio", "Subtle warm film tone with controlled temperature and natural mid-tones.", "2.0", "built-in"), 8, shader("outColor = c * vec3(1.018,1.005,0.982);"))
    )

    private fun customRoot(context: Context) = File(context.filesDir, "XCAM/shaders").apply { mkdirs() }

    fun custom(context: Context): List<ShaderBundle> = customRoot(context).listFiles()?.asSequence()
        ?.filter { it.isDirectory }
        ?.mapNotNull { directory ->
            try {
                val manifestFile = File(directory, "manifest.json")
                val fragment = File(directory, "fragment.glsl")
                if (!manifestFile.isFile || !fragment.isFile) return@mapNotNull null
                ShaderBundle(
                    ShaderImporter.parseManifest(manifestFile.readText()),
                    fragment.readText(),
                    File(directory, "vertex.glsl").takeIf { it.isFile }?.readText(),
                    File(directory, "preview.png").takeIf { it.isFile }?.readBytes(),
                    true
                )
            } catch (_: Exception) { null }
        }?.toList().orEmpty()

    fun getCustom(context: Context, id: String): ShaderBundle? = custom(context).firstOrNull { it.manifest.id == id }

    fun remove(context: Context, id: String): Boolean {
        if (!id.matches(Regex("[a-zA-Z0-9_]{1,48}"))) return false
        val directory = File(customRoot(context), id)
        return directory.canonicalFile.parentFile == customRoot(context).canonicalFile && directory.deleteRecursively()
    }

    internal fun persist(context: Context, bundle: ShaderBundle) {
        val root = customRoot(context)
        val target = File(root, bundle.manifest.id)
        val temp = File(root, ".${bundle.manifest.id}.tmp")
        temp.deleteRecursively()
        check(temp.mkdirs()) { "Tidak dapat membuat direktori shader" }
        try {
            File(temp, "manifest.json").writeText(ShaderImporter.manifestToJson(bundle.manifest).toString())
            File(temp, "fragment.glsl").writeText(bundle.fragmentSource)
            bundle.vertexSource?.let { File(temp, "vertex.glsl").writeText(it) }
            bundle.previewBytes?.let { File(temp, "preview.png").writeBytes(it) }
            val backup = File(root, ".${bundle.manifest.id}.bak")
            backup.deleteRecursively()
            if (target.exists()) check(target.renameTo(backup)) { "Tidak dapat membuat backup shader lama" }
            if (!temp.renameTo(target)) {
                backup.renameTo(target)
                error("Tidak dapat menyimpan paket shader")
            }
            backup.deleteRecursively()
        } catch (error: Throwable) {
            temp.deleteRecursively()
            throw error
        }
    }
}

object ShaderValidator {
    private const val MAX_SOURCE_BYTES = 384 * 1024
    fun validate(manifest: ShaderManifest, vertex: String?, fragment: String) {
        require(manifest.id.matches(Regex("[A-Za-z0-9_]{1,48}"))) { "ID shader tidak valid" }
        require(manifest.name.isNotBlank() && manifest.name.length <= 64) { "Nama shader tidak valid" }
        require(manifest.version.isNotBlank() && manifest.version.length <= 24 && manifest.author.length <= 80) { "Metadata shader tidak valid" }
        require(manifest.description.length <= 500) { "Deskripsi terlalu panjang" }
        require(manifest.entryPoint == "shaders/fragment.glsl") { "Entry point harus shaders/fragment.glsl" }
        require(manifest.minGlesVersion in setOf("2.0", "3.0", "3.1", "3.2")) { "minGlesVersion tidak didukung" }
        require(fragment.toByteArray().size in 32..MAX_SOURCE_BYTES) { "Ukuran fragment shader tidak valid" }
        require(vertex == null || vertex.toByteArray().size <= MAX_SOURCE_BYTES) { "Ukuran vertex shader terlalu besar" }
        require(Regex("uniform\\s+sampler2D\\s+uTexture\\s*;").containsMatchIn(fragment)) { "Fragment shader harus menyediakan uniform sampler2D uTexture" }
        require(Regex("uniform\\s+float\\s+uIntensity\\s*;").containsMatchIn(fragment)) { "Fragment shader harus menyediakan uniform float uIntensity" }
        require(Regex("varying\\s+vec2\\s+vTexCoord\\s*;").containsMatchIn(fragment)) { "Fragment shader harus menerima varying vec2 vTexCoord" }
        require(!fragment.contains("#include") && !fragment.contains("samplerExternalOES")) { "Directive include dan sampler kamera eksternal tidak didukung" }
        val allSource = fragment + "\n" + vertex.orEmpty()
        require(!Regex("\\bwhile\\b|\\bdo\\s*\\{").containsMatchIn(allSource)) { "Loop while/do tidak diizinkan pada shader import" }
        require(manifest.parameters.size <= 16) { "Maksimal 16 parameter uniform" }
        manifest.parameters.forEach { p ->
            require(p.name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")) && p.name !in setOf("uTexture", "uIntensity") && !p.name.startsWith("gl_")) { "Nama uniform tidak valid" }
            require(p.type == "float") { "Parameter saat ini hanya mendukung tipe float" }
            require(Regex("uniform\\s+float\\s+${Regex.escape(p.name)}\\s*;").containsMatchIn(fragment)) { "Uniform ${p.name} tidak ditemukan sebagai float di fragment shader" }
            require(p.minValue.isFinite() && p.maxValue.isFinite() && p.defaultValue.isFinite() && p.minValue <= p.defaultValue && p.defaultValue <= p.maxValue) { "Rentang parameter ${p.name} tidak valid" }
        }
        require(manifest.parameters.map { it.name }.distinct().size == manifest.parameters.size) { "Nama parameter tidak boleh duplikat" }
        val loops = Regex("for\\s*\\(\\s*int\\s+[A-Za-z_][A-Za-z0-9_]*\\s*=\\s*0\\s*;[^;]*<\\s*([0-9]+)\\s*;").findAll(allSource).toList()
        require(Regex("\\bfor\\s*\\(").findAll(allSource).count() == loops.size && loops.all { (it.groupValues[1].toIntOrNull() ?: 999) <= 64 }) {
            "Loop shader harus berupa for-loop statis dengan batas maksimal 64 iterasi"
        }
        if (vertex != null) {
            require(Regex("attribute\\s+vec2\\s+aPosition\\s*;").containsMatchIn(vertex) &&
                Regex("attribute\\s+vec2\\s+aTexCoord\\s*;").containsMatchIn(vertex) &&
                Regex("varying\\s+vec2\\s+vTexCoord\\s*;").containsMatchIn(vertex)) {
                "Vertex shader harus menyediakan attribute vec2 aPosition/aTexCoord dan varying vec2 vTexCoord"
            }
        }
    }
}

object ShaderCompiler {
    fun compileAndValidate(bundle: ShaderBundle): String {
        ShaderValidator.validate(bundle.manifest, bundle.vertexSource, bundle.fragmentSource)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((bundle.manifest.minGlesVersion + bundle.vertexSource.orEmpty() + bundle.fragmentSource + bundle.manifest.parameters.joinToString { it.name }).toByteArray())
            .joinToString("") { "%02x".format(it) }
        ShaderCache.get(digest)?.let { return it }
        val device = GlProcessor.queryDeviceInfo() ?: error("OpenGL ES EGL context tidak tersedia")
        val actualVersion = Regex("OpenGL ES ([0-9]+\\.[0-9]+)").find(device.version)?.groupValues?.getOrNull(1)
            ?: error("Versi OpenGL ES aktual tidak dapat dibaca")
        val actualParts = actualVersion.split(".").map { it.toIntOrNull() ?: 0 }
        val requiredParts = bundle.manifest.minGlesVersion.split(".").map { it.toIntOrNull() ?: 0 }
        val meetsMinimum = actualParts[0] > requiredParts[0] ||
            (actualParts[0] == requiredParts[0] && (actualParts.getOrElse(1) { 0 } >= requiredParts.getOrElse(1) { 0 }))
        require(meetsMinimum) { "Shader membutuhkan OpenGL ES ${bundle.manifest.minGlesVersion}, perangkat menjalankan $actualVersion" }
        val requiredExtensions = Regex("(?m)^\\s*#extension\\s+(GL_[A-Za-z0-9_]+)\\s*:\\s*(?:require|enable)")
            .findAll(bundle.fragmentSource + "\\n" + bundle.vertexSource.orEmpty()).map { it.groupValues[1] }.toSet()
        val missing = requiredExtensions.filterNot { device.extensions.split(' ').contains(it) }
        require(missing.isEmpty()) { "Extension GLES tidak tersedia: ${missing.joinToString()}" }
        val message = GlProcessor.validateCustomShader(bundle.vertexSource, bundle.fragmentSource, bundle.manifest.parameters.map { it.name })
            ?: "Shader gagal dikompilasi"
        require(message.startsWith("Shader berhasil")) { message }
        ShaderCache.put(digest, message)
        return message
    }
}

object ShaderCache {
    private val compileResults = LruCache<String, String>(32)
    fun get(key: String): String? = compileResults.get(key)
    fun put(key: String, value: String) { compileResults.put(key, value) }
}

object ShaderImporter {
    private const val MAX_ARCHIVE_BYTES = 8 * 1024 * 1024
    private const val MAX_EXPANDED_BYTES = 2 * 1024 * 1024
    private val allowedEntries = setOf("manifest.json", "preview.png", "shaders/fragment.glsl", "shaders/vertex.glsl")

    data class ImportResult(val bundle: ShaderBundle, val compileMessage: String)

    fun importShader(context: Context, uri: Uri): ImportResult {
        val displayName = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }.orEmpty()
        require(displayName.endsWith(".xshader", ignoreCase = true)) { "Pilih file dengan ekstensi .xshader" }
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                require(total <= MAX_ARCHIVE_BYTES) { "Arsip shader lebih besar dari 8 MB" }
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        } ?: error("File shader tidak dapat dibuka")

        val entries = linkedMapOf<String, ByteArray>()
        var expanded = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var count = 0
            while (true) {
                val entry = zip.nextEntry ?: break
                count++
                require(count <= allowedEntries.size + 2) { "Terlalu banyak file di dalam paket" }
                val name = entry.name.replace('\\', '/')
                require(!name.startsWith('/') && !name.contains("../") && !name.contains("..\\") && !name.contains(":") && !name.contains("\u0000")) {
                    "Path ZIP tidak aman"
                }
                if (entry.isDirectory) {
                    require(name == "shaders/") { "Direktori tak dikenal di paket" }
                    zip.closeEntry()
                    continue
                }
                require(name in allowedEntries) { "File tidak dikenal di paket: $name" }
                require(!entries.containsKey(name)) { "File duplikat dalam paket" }
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val read = zip.read(buffer)
                    if (read < 0) break
                    expanded += read
                    require(expanded <= MAX_EXPANDED_BYTES) { "Ukuran hasil ekstraksi melebihi batas" }
                    output.write(buffer, 0, read)
                }
                entries[name] = output.toByteArray()
                zip.closeEntry()
            }
        }
        val manifestBytes = entries["manifest.json"] ?: error("manifest.json tidak ditemukan")
        val fragmentBytes = entries["shaders/fragment.glsl"] ?: error("shaders/fragment.glsl tidak ditemukan")
        val manifest = parseManifest(manifestBytes.toString(Charsets.UTF_8))
        require(ShaderManager.findBuiltin(manifest.id) == null) { "ID shader tersebut dipakai preset bawaan XCAM" }
        val fragment = fragmentBytes.toString(Charsets.UTF_8)
        val vertex = entries["shaders/vertex.glsl"]?.toString(Charsets.UTF_8)
        val previewBytes = entries["preview.png"]
        if (previewBytes != null) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(previewBytes, 0, previewBytes.size, bounds)
            require(bounds.outWidth in 1..2048 && bounds.outHeight in 1..2048) { "preview.png tidak valid atau terlalu besar" }
        }
        val bundle = ShaderBundle(manifest, fragment, vertex, previewBytes, true)
        ShaderValidator.validate(manifest, vertex, fragment)
        val message = ShaderCompiler.compileAndValidate(bundle)
        require(message.startsWith("Shader berhasil")) { message }
        ShaderRepository.persist(context, bundle)
        return ImportResult(bundle, message)
    }

    fun parseManifest(json: String): ShaderManifest {
        require(json.toByteArray().size <= 32 * 1024) { "manifest.json terlalu besar" }
        val obj = JSONObject(json)
        val params = mutableListOf<ShaderParameter>()
        val array = obj.optJSONArray("parameters") ?: JSONArray()
        for (i in 0 until array.length()) {
            val p = array.getJSONObject(i)
            params += ShaderParameter(
                p.getString("name"), p.optString("type", "float"), p.optDouble("default", 0.5).toFloat(),
                p.optDouble("min", 0.0).toFloat(), p.optDouble("max", 1.0).toFloat()
            )
        }
        return ShaderManifest(
            obj.getString("id"), obj.getString("name"), obj.optString("version", "1.0"),
            obj.optString("author", "Unknown"), obj.optString("description", "Custom XCAM shader"),
            obj.optString("minGlesVersion", "2.0"), obj.optString("entryPoint", "shaders/fragment.glsl"), params
        )
    }

    fun manifestToJson(manifest: ShaderManifest): JSONObject = JSONObject().apply {
        put("id", manifest.id); put("name", manifest.name); put("version", manifest.version)
        put("author", manifest.author); put("description", manifest.description)
        put("minGlesVersion", manifest.minGlesVersion); put("entryPoint", manifest.entryPoint)
        put("parameters", JSONArray().apply {
            manifest.parameters.forEach { p -> put(JSONObject().apply {
                put("name", p.name); put("type", p.type); put("default", p.defaultValue)
                put("min", p.minValue); put("max", p.maxValue)
            }) }
        })
    }

    fun export(context: Context, bundle: ShaderBundle, destination: Uri) {
        context.contentResolver.openOutputStream(destination, "wt")?.use { raw ->
            ZipOutputStream(raw).use { zip ->
                fun add(name: String, data: ByteArray) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry()
                }
                add("manifest.json", manifestToJson(bundle.manifest).toString(2).toByteArray())
                add("shaders/fragment.glsl", bundle.fragmentSource.toByteArray())
                bundle.vertexSource?.let { add("shaders/vertex.glsl", it.toByteArray()) }
                bundle.previewBytes?.let { add("preview.png", it) }
            }
        } ?: error("File tujuan tidak dapat ditulis")
    }
}

object ShaderManager {
    fun builtIns(): List<ShaderPreset> = ShaderRepository.builtIns
    fun custom(context: Context): List<ShaderBundle> = ShaderRepository.custom(context)
    fun findBuiltin(id: String): ShaderPreset? = ShaderRepository.builtIns.firstOrNull { it.manifest.id == id }
}

object ShaderCompatibility {
    fun forBuiltin(preset: ShaderPreset) = preset.compatibility
    fun forCustom(bundle: ShaderBundle, gpuAvailable: Boolean) =
        if (gpuAvailable) ShaderCompatibilityLevel.GPU_ONLY else ShaderCompatibilityLevel.UNSUPPORTED
}

object ShaderRenderer {
    fun render(
        src: android.graphics.Bitmap,
        bundle: ShaderBundle,
        intensity: Float,
        parameterValues: Map<String, Float> = emptyMap()
    ): android.graphics.Bitmap? = GlProcessor.processCustom(
        src, bundle.vertexSource, bundle.fragmentSource, intensity,
        bundle.manifest.parameters.associate { it.name to (parameterValues[it.name] ?: it.defaultValue).coerceIn(it.minValue, it.maxValue) }
    )
}
