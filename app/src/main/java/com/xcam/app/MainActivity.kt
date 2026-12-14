package com.xcam.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Size
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnNextLayout
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import com.xcam.app.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private class Ratio(val label: String, val w: Int, val h: Int, val capture: Int)

    private val ratios = listOf(
        Ratio("4:3", 3, 4, AspectRatio.RATIO_4_3),
        Ratio("16:9", 9, 16, AspectRatio.RATIO_16_9),
        Ratio("1:1", 1, 1, AspectRatio.RATIO_4_3)
    )

    private data class PhotoOutputOptions(
        val saveOriginal: Boolean,
        val watermark: Boolean,
        val watermarkOpacity: Int,
        val watermarkSize: Int,
        val liveTransition: Boolean
    )

    private data class GalleryMedia(
        val uri: Uri,
        val displayName: String,
        val mime: String,
        val isVideo: Boolean,
        val dateAdded: Long,
        val sizeBytes: Long,
        val width: Int,
        val height: Int,
        val durationMs: Long = 0L,
        val liveId: String? = null
    )

    private data class GalleryItem(val photo: GalleryMedia?, val video: GalleryMedia?) {
        val isLive: Boolean get() = photo != null && video != null && photo.liveId != null && photo.liveId == video.liveId
        val timestamp: Long get() = maxOf(photo?.dateAdded ?: 0L, video?.dateAdded ?: 0L)
        val title: String get() = if (isLive) "Live Photo · ${photo?.liveId ?: video?.liveId}" else photo?.displayName ?: video?.displayName ?: "Media"
    }

    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())
    private var galleryRefreshCallback: (() -> Unit)? = null
    private val galleryThumbCache = object : LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var capabilities: RendererCapabilities? = null

    private var front = false
    private var torch = false
    private var videoMode = false
    private var busy = false
    private var gridOn = false
    private var timer = 0
    private var ratioIdx = 0
    private var filter = 0
    private var enhance = true
    private var night = false
    private var glare = false
    private var renderer = Renderer.OPENGL
    private var selectedShaderId = "xcam_ptgi_hrr"
    private var shaderIntensity = 80
    private var customShaderParameters = mutableMapOf<String, Float>()
    private var pendingShaderExport: ShaderBundle? = null

    private var noiseReduction = 42
    private var detailEnhancement = 45
    private var sharpness = 30
    private var hdrEnhancement = true
    private var naturalColor = true
    private var compareOriginal = false

    private var livePhotoEnabled = false
    private var livePhotoAudio = false
    private var livePhotoTransition = true
    private var livePhotoBound = false
    private var pendingLivePhotoId: String? = null
    private var liveStopRunnable: Runnable? = null

    private var liquidGlass = true
    private var animations = true
    private var watermarkEnabled = true
    private var watermarkOpacity = 78
    private var watermarkSize = 100

    private var lastUri: Uri? = null
    private var lastMediaIsVideo = false
    private var lastOriginalUri: Uri? = null
    private var lastLiveVideoUri: Uri? = null
    private var lastLivePhotoId: String? = null
    private var countdownRunnable: Runnable? = null

    private lateinit var chipEnhance: TextView
    private lateinit var chipNight: TextView
    private lateinit var chipGlare: TextView
    private lateinit var chipLivePhoto: TextView
    private val filterChips = mutableListOf<TextView>()

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[Manifest.permission.CAMERA] == true || hasCamera()) startCamera()
        else toast("Izin kamera diperlukan")
    }

    private val galleryPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        prefs.edit().putBoolean("gallery_permission_prompted", true).apply()
        // Keep XCAM's own MediaStore items visible even when broader media access is declined.
        showGalleryContent()
    }

    private val importShaderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val imported = runCatching {
                    withContext(Dispatchers.IO) {
                        val result = ShaderImporter.importShader(this@MainActivity, uri)
                        val mirrored = XcamStorage.mirrorShader(this@MainActivity, result.bundle)
                        result to mirrored
                    }
                }
                imported.onSuccess { (result, mirrored) ->
                    val storageNote = if (mirrored) "tersimpan di XCAM/shaders" else "tersimpan di penyimpanan privat aplikasi; pilih folder XCAM di Settings untuk menyalin ke penyimpanan bersama"
                    toast("${result.bundle.manifest.name} berhasil diimpor · $storageNote · ${result.compileMessage}")
                    openShaderCenter()
                }.onFailure { error -> toast("Import shader ditolak: ${error.message ?: error.javaClass.simpleName}") }
            }
        }
    }

    private val exportShaderLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val bundle = pendingShaderExport
        pendingShaderExport = null
        if (uri != null && bundle != null) lifecycleScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { ShaderImporter.export(this@MainActivity, bundle, uri) } }
            toast(if (result.isSuccess) "Paket shader diekspor" else "Export shader gagal: ${result.exceptionOrNull()?.message}")
        }
    }

    private val storageTreeLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    XcamStorage.onTreeSelected(this@MainActivity, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
            }
            toast(if (result.isSuccess) "Folder XCAM siap: photos, videos, shaders, config" else "Folder XCAM tidak dapat diakses: ${result.exceptionOrNull()?.message}")
            savePrefs()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        prefs = getSharedPreferences("xcam", MODE_PRIVATE)
        loadPrefs()
        savePrefs()
        buildChips()
        bindUi()
        applyLiquidGlass()
        updateShutter()
        updateTopState()
        loadLastThumb()

        lifecycleScope.launch(Dispatchers.Default) {
            val found = RendererCapabilities.detect(this@MainActivity)
            withContext(Dispatchers.Main) {
                if (!isFinishing) {
                    capabilities = found
                    savePrefs()
                }
            }
        }

        b.root.doOnLayout {
            fitPreview()
            if (hasCamera()) startCamera()
            else permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    // ---------------------------------------------------------------- preferences

    private fun loadPrefs() {
        filter = prefs.getInt("filter", 0).coerceIn(0, FILTERS.lastIndex)
        enhance = prefs.getBoolean("enhance", true)
        gridOn = prefs.getBoolean("grid", false)
        ratioIdx = prefs.getInt("ratio", 0).coerceIn(0, ratios.lastIndex)
        renderer = when (prefs.getString("renderer_name", null)) {
            "CPU" -> Renderer.CPU
            "OPENGL", "AUTO", "VULKAN", "ZINK" -> Renderer.OPENGL
            else -> if (prefs.getInt("renderer", 0) == 4) Renderer.CPU else Renderer.OPENGL
        }
        selectedShaderId = prefs.getString("selected_shader", "xcam_ptgi_hrr") ?: "xcam_ptgi_hrr"
        shaderIntensity = prefs.getInt("shader_intensity", 80).coerceIn(0, 100)
        customShaderParameters = runCatching {
            val json = JSONObject(prefs.getString("shader_parameters", "{}") ?: "{}")
            buildMap { json.keys().forEach { key -> put(key, json.optDouble(key, 0.5).toFloat()) } }.toMutableMap()
        }.getOrDefault(mutableMapOf())
        noiseReduction = prefs.getInt("noise_reduction", 42).coerceIn(0, 100)
        detailEnhancement = prefs.getInt("detail_enhancement", 45).coerceIn(0, 100)
        sharpness = prefs.getInt("sharpness", 30).coerceIn(0, 100)
        hdrEnhancement = prefs.getBoolean("hdr_enhancement", true)
        naturalColor = prefs.getBoolean("natural_color", true)
        compareOriginal = prefs.getBoolean("compare_original", false)
        livePhotoEnabled = prefs.getBoolean("live_photo", false)
        livePhotoAudio = prefs.getBoolean("live_audio", false)
        livePhotoTransition = prefs.getBoolean("live_transition", true)
        liquidGlass = prefs.getBoolean("liquid_glass", true)
        animations = prefs.getBoolean("animations", true)
        watermarkEnabled = prefs.getBoolean("watermark", true)
        watermarkOpacity = prefs.getInt("watermark_opacity", 78).coerceIn(10, 100)
        watermarkSize = prefs.getInt("watermark_size", 100).coerceIn(50, 160)
    }

    private fun savePrefs() {
        prefs.edit()
            .putInt("filter", filter)
            .putBoolean("enhance", enhance)
            .putBoolean("grid", gridOn)
            .putInt("ratio", ratioIdx)
            .putInt("renderer", renderer.ordinal)
            .putString("renderer_name", renderer.name)
            .putInt("noise_reduction", noiseReduction)
            .putInt("detail_enhancement", detailEnhancement)
            .putInt("sharpness", sharpness)
            .putBoolean("hdr_enhancement", hdrEnhancement)
            .putBoolean("natural_color", naturalColor)
            .putBoolean("compare_original", compareOriginal)
            .putBoolean("live_photo", livePhotoEnabled)
            .putBoolean("live_audio", livePhotoAudio)
            .putBoolean("live_transition", livePhotoTransition)
            .putBoolean("liquid_glass", liquidGlass)
            .putBoolean("animations", animations)
            .putBoolean("watermark", watermarkEnabled)
            .putInt("watermark_opacity", watermarkOpacity)
            .putInt("watermark_size", watermarkSize)
            .putString("selected_shader", selectedShaderId)
            .putInt("shader_intensity", shaderIntensity)
            .putString("shader_parameters", JSONObject().apply { customShaderParameters.forEach { (key, value) -> put(key, value) } }.toString())
            .apply()
        val config = JSONObject().apply {
            put("selectedRenderer", renderer.name)
            put("activeRendererStatus", when {
                renderer == Renderer.CPU -> "CPU"
                capabilities?.glAvailable == true -> capabilities?.gl?.version ?: "OpenGL ES"
                else -> "CPU fallback if GPU probe/render fails"
            })
            put("detectedOpenGlVersion", capabilities?.gl?.version ?: JSONObject.NULL)
            put("gpuVendor", capabilities?.gl?.vendor ?: JSONObject.NULL)
            put("gpuRenderer", capabilities?.gl?.renderer ?: JSONObject.NULL)
            put("maximumTextureSize", capabilities?.gl?.maxTextureSize ?: 0)
            put("shaderCompatibility", capabilities?.glAvailable == true)
            put("selectedShader", selectedShaderId)
            put("shaderIntensity", shaderIntensity)
            put("shaderParameters", JSONObject().apply { customShaderParameters.forEach { (key, value) -> put(key, value) } })
            put("autoHd", enhance)
            put("noiseReduction", noiseReduction)
            put("detailEnhancement", detailEnhancement)
            put("sharpness", sharpness)
            put("hdrEnhancement", hdrEnhancement)
            put("naturalColor", naturalColor)
            put("watermarkEnabled", watermarkEnabled)
            put("watermarkOpacity", watermarkOpacity)
            put("watermarkSize", watermarkSize)
            put("livePhotoEnabled", livePhotoEnabled)
            put("livePhotoAudio", livePhotoAudio)
            put("liquidGlass", liquidGlass)
            put("animations", animations)
            put("storageTreeUri", prefs.getString(XcamStorage.PREF_TREE_URI, null) ?: JSONObject.NULL)
        }
        lifecycleScope.launch(Dispatchers.IO) { XcamStorage.writeConfig(this@MainActivity, config) }
    }

    private fun hasCamera() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    // ---------------------------------------------------------------- UI

    private fun chip(text: String, onClick: () -> Unit): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 13f
        tv.setPadding(dp(14), dp(7), dp(14), dp(7))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.marginEnd = dp(8)
        tv.layoutParams = lp
        tv.setOnClickListener { onClick() }
        return tv
    }

    private fun styleChip(tv: TextView, on: Boolean) {
        val bg = GradientDrawable()
        bg.cornerRadius = dp(18).toFloat()
        bg.setColor(if (on) 0xFFFFD60A.toInt() else 0x66787880)
        tv.background = bg
        tv.setTextColor(if (on) 0xFF000000.toInt() else Color.WHITE)
        tv.setTypeface(null, Typeface.BOLD)
    }

    private fun buildChips() {
        chipEnhance = chip("Auto HD") { enhance = !enhance; refreshLook(); savePrefs() }
        chipNight = chip("Malam") { night = !night; if (night) glare = false; refreshLook() }
        chipGlare = chip("Anti Silau") { glare = !glare; if (glare) night = false; refreshLook() }
        chipLivePhoto = chip("LIVE OFF") { toggleLivePhoto() }
        b.chipRow.addView(chipEnhance)
        b.chipRow.addView(chipNight)
        b.chipRow.addView(chipGlare)
        b.chipRow.addView(chipLivePhoto)
        FILTERS.forEachIndexed { index, preset ->
            val filterChip = chip(preset.name) { filter = index; selectedShaderId = ""; refreshLook(); savePrefs() }
            filterChips.add(filterChip)
            b.chipRow.addView(filterChip)
        }
        refreshLook()
    }

    private fun buildLook(filterIndex: Int) = LookBuilder.build(
        filter = filterIndex,
        enhance = enhance,
        night = night,
        glare = glare,
        noiseReduction = noiseReduction / 100f,
        detail = detailEnhancement / 100f,
        sharpness = sharpness / 100f,
        hdr = hdrEnhancement,
        naturalColor = naturalColor
    )

    private fun curLook() = buildLook(ShaderManager.findBuiltin(selectedShaderId)?.cpuFilterIndex ?: filter)

    private fun captureLook(selectedRenderer: Renderer): Look {
        val preset = ShaderManager.findBuiltin(selectedShaderId)
        return if (preset != null) buildLook(0) else curLook()
    }

    private fun cpuPresetLook(filterIndex: Int): Look = LookBuilder.build(
        filter = filterIndex, enhance = false, night = false, glare = false,
        noiseReduction = 0f, detail = 0f, sharpness = 0f, hdr = false, naturalColor = true
    )

    private fun refreshLook() {
        val paint = Paint()
        paint.colorFilter = ColorMatrixColorFilter(ColorMatrix(curLook().matrix))
        b.preview.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        styleChip(chipEnhance, enhance)
        styleChip(chipNight, night)
        styleChip(chipGlare, glare)
        chipLivePhoto.text = if (livePhotoEnabled) "LIVE 5s" else "LIVE OFF"
        styleChip(chipLivePhoto, livePhotoEnabled)
        filterChips.forEachIndexed { index, textView -> styleChip(textView, index == filter) }
        applyExposure()
    }

    private fun applyExposure() {
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) return
        val range = state.exposureCompensationRange
        val index = when {
            night -> (range.upper * .35f).roundToInt()
            glare -> (range.lower * .25f).roundToInt()
            else -> 0
        }
        cam.cameraControl.setExposureCompensationIndex(index.coerceIn(range.lower, range.upper))
    }

    private fun updateTopState() {
        b.btnTorch.setColorFilter(if (torch) 0xFFFFD60A.toInt() else Color.WHITE)
        b.btnGrid.setTextColor(if (gridOn) 0xFFFFD60A.toInt() else Color.WHITE)
        b.btnTimer.text = if (timer == 0) "TIMER" else "${timer}s"
        b.btnTimer.setTextColor(if (timer > 0) 0xFFFFD60A.toInt() else Color.WHITE)
        b.btnRatio.text = ratios[ratioIdx].label
        b.gridView.visibility = if (gridOn) View.VISIBLE else View.GONE
    }

    private fun updateShutter() {
        val dot = GradientDrawable()
        val rec = recording != null
        dot.setColor(if (videoMode || pendingLivePhotoId != null) 0xFFFF3B30.toInt() else Color.WHITE)
        if (rec) {
            dot.cornerRadius = dp(8).toFloat()
            b.shutterDot.layoutParams = b.shutterDot.layoutParams.apply { width = dp(30); height = dp(30) }
        } else {
            dot.cornerRadius = dp(31).toFloat()
            b.shutterDot.layoutParams = b.shutterDot.layoutParams.apply { width = dp(62); height = dp(62) }
        }
        b.shutterDot.background = dot
        b.modePhoto.setTextColor(if (!videoMode) 0xFFFFD60A.toInt() else 0xD9FFFFFF.toInt())
        b.modeVideo.setTextColor(if (videoMode) 0xFFFFD60A.toInt() else 0xD9FFFFFF.toInt())
        b.btnFlip.alpha = if (rec) .4f else 1f
        b.thumb.alpha = if (rec) .4f else 1f
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun bindUi() {
        b.btnTorch.setOnClickListener {
            val cam = camera ?: return@setOnClickListener
            if (!cam.cameraInfo.hasFlashUnit()) {
                toast("Senter tidak tersedia")
                return@setOnClickListener
            }
            torch = !torch
            cam.cameraControl.enableTorch(torch)
            updateTopState()
        }
        b.btnGrid.setOnClickListener { gridOn = !gridOn; updateTopState(); savePrefs() }
        b.btnTimer.setOnClickListener {
            timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 }
            updateTopState()
        }
        b.btnRatio.setOnClickListener {
            if (recording != null || busy) return@setOnClickListener
            ratioIdx = (ratioIdx + 1) % ratios.size
            updateTopState()
            savePrefs()
            fitPreview()
            b.preview.doOnNextLayout { bindCamera() }
        }
        b.btnSettings.setOnClickListener { showSettings() }
        b.btnFlip.setOnClickListener {
            if (recording != null || busy) return@setOnClickListener
            front = !front
            torch = false
            updateTopState()
            bindCamera()
        }
        b.modePhoto.setOnClickListener { setMode(false) }
        b.modeVideo.setOnClickListener { setMode(true) }
        b.shutter.setOnClickListener { onShutter() }
        b.thumb.setOnClickListener { openLast() }

        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val cam = camera ?: return true
                val zoom = cam.cameraInfo.zoomState.value ?: return true
                cam.cameraControl.setZoomRatio((zoom.zoomRatio * detector.scaleFactor).coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio))
                return true
            }
        })
        val tap = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(event: MotionEvent): Boolean {
                focusAt(event.x, event.y)
                return true
            }
        })
        b.preview.setOnTouchListener { _, event ->
            scale.onTouchEvent(event)
            if (!scale.isInProgress) tap.onTouchEvent(event)
            true
        }
    }

    private fun applyLiquidGlass() {
        val panelColor = if (liquidGlass) 0xD9181B23.toInt() else 0xFF08090B.toInt()
        val strokeColor = if (liquidGlass) 0x38FFFFFF else 0x00000000
        b.topBar.background = panelDrawable(panelColor, if (liquidGlass) 18 else 0, strokeColor)
        b.bottomPanel.background = panelDrawable(panelColor, if (liquidGlass) 24 else 0, strokeColor)
        b.chipScroll.background = panelDrawable(if (liquidGlass) 0xB5161921.toInt() else 0xFF08090B.toInt(), if (liquidGlass) 16 else 0, strokeColor)
        b.preview.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        refreshLook()
    }

    private fun panelDrawable(color: Int, radius: Int, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            if (strokeColor != 0) setStroke(dp(1), strokeColor)
        }

    private fun toggleLivePhoto() {
        if (recording != null || busy) return
        livePhotoEnabled = !livePhotoEnabled
        savePrefs()
        refreshLook()
        if (!videoMode) bindCamera()
        if (livePhotoEnabled) toast("Live Photo: klip 5 detik, lalu foto utama")
    }

    private fun showSettings() {
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(16))
        }
        scroll.addView(content)

        addSection(content, "PHOTO QUALITY")
        addSwitch(content, "Auto HD", "Enhancement klasik yang mempertahankan tekstur; bukan model AI.", enhance) {
            enhance = it; refreshLook(); savePrefs()
        }
        addSwitch(content, "HDR Enhancement", "Tone mapping pada JPEG; tidak berarti HDR sensor atau Ultra HDR.", hdrEnhancement) {
            hdrEnhancement = it; refreshLook(); savePrefs()
        }
        addSlider(content, "Detail Enhancement", detailEnhancement) { detailEnhancement = it; refreshLook(); savePrefs() }
        addSlider(content, "Noise Reduction", noiseReduction) { noiseReduction = it; refreshLook(); savePrefs() }
        addSlider(content, "Sharpness", sharpness) { sharpness = it; refreshLook(); savePrefs() }
        addSwitch(content, "Natural Color", "Menahan saturasi berlebihan dan menjaga tampilan warna natural.", naturalColor) {
            naturalColor = it; refreshLook(); savePrefs()
        }
        addSwitch(content, "Original Photo Comparison", "Simpan JPEG kamera asli terpisah dari hasil enhancement.", compareOriginal) {
            compareOriginal = it; savePrefs()
        }
        addInfo(content, "Output saat ini: JPEG kualitas 96. Ultra HDR/JPEG_R belum dibuat oleh pipeline bitmap ini.")

        addSection(content, "RENDERER")
        val rendererButton = Button(this).apply {
            isAllCaps = false
            text = "Renderer: ${renderer.label}"
        }
        content.addView(rendererButton, matchWidthWrap())
        rendererButton.setOnClickListener { showRendererPicker(rendererButton) }
        addInfo(content, capabilities?.summary() ?: "GPU dan CPU probe sedang dijalankan di background.")
        addInfo(content, when {
            renderer == Renderer.CPU -> "Renderer aktif: CPU Renderer — Automatic CPU Optimization"
            capabilities?.glAvailable == true -> "Renderer aktif: OpenGL ES — shader test berhasil; fallback CPU tetap tersedia bila render foto gagal."
            else -> "Renderer dipilih: OpenGL ES. GPU belum lulus probe; foto berikutnya akan memakai CPU fallback dengan alasan yang ditampilkan."
        })

        addSection(content, "SHADERS")
        addInfo(content, "Preset aktif: ${ShaderManager.findBuiltin(selectedShaderId)?.manifest?.name ?: ShaderRepository.custom(this).firstOrNull { it.manifest.id == selectedShaderId }?.manifest?.name ?: "Legacy look"}")
        addSlider(content, "Shader Intensity", shaderIntensity) { shaderIntensity = it; savePrefs() }
        val shaderButton = Button(this).apply { text = "Open Shader Center"; isAllCaps = false }
        content.addView(shaderButton, matchWidthWrap())
        shaderButton.setOnClickListener { openShaderCenter() }
        addInfo(content, "8 built-in presets · .xshader import · GPU/CPU compatibility · tutorial.")

        addSection(content, "GALLERY & STORAGE")
        val galleryButton = Button(this).apply { text = "Open XCAM Gallery"; isAllCaps = false }
        content.addView(galleryButton, matchWidthWrap())
        galleryButton.setOnClickListener { showGallery() }
        val folderButton = Button(this).apply { text = "Connect Shared XCAM Folder"; isAllCaps = false }
        content.addView(folderButton, matchWidthWrap())
        folderButton.setOnClickListener { storageTreeLauncher.launch(null) }
        addInfo(content, XcamStorage.folderStatus(this))
        addInfo(content, "Foto/video: MediaStore XCAM/photos dan XCAM/videos. Hubungkan folder bersama agar struktur folder XCAM tersedia dan shader/config dapat dicerminkan ke XCAM/shaders serta XCAM/config; data shader tetap aman di penyimpanan privat bila akses tidak diberikan.")

        addSection(content, "LIVE PHOTO")
        addSwitch(content, "Enable Live Photo", "Rekam klip pendamping 5 detik, lalu ambil foto utama.", livePhotoEnabled) {
            livePhotoEnabled = it; savePrefs(); refreshLook(); if (!videoMode) bindCamera()
        }
        addInfo(content, "Duration: 5 seconds · video dan foto memakai ID waktu yang sama.")
        addSwitch(content, "Live Photo Audio", "Audio hanya direkam bila diaktifkan dan izin mikrofon tersedia.", livePhotoAudio) {
            livePhotoAudio = it; savePrefs()
        }
        addSwitch(content, "Smooth Transition", "Fade ringan pada thumbnail ketika foto Live Photo selesai diproses.", livePhotoTransition) {
            livePhotoTransition = it; savePrefs()
        }
        addInfo(content, if (livePhotoBound) "Kamera mendukung kombinasi foto + video untuk Live Photo." else "Live Photo belum terikat pada kamera saat ini; beberapa perangkat tidak mendukung kombinasi use-case ini.")

        addSection(content, "APPEARANCE")
        addSwitch(content, "Liquid Glass UI", "Panel gelap semi-transparan dengan sudut membulat.", liquidGlass) {
            liquidGlass = it; applyLiquidGlass(); savePrefs()
        }
        addSwitch(content, "Animations", "Mengaktifkan transisi fokus dan thumbnail.", animations) { animations = it; savePrefs() }

        addSection(content, "WATERMARK")
        addSwitch(content, "Enable Watermark", "XCAM By @RexStudio · kiri bawah · hanya pada foto final.", watermarkEnabled) {
            watermarkEnabled = it; savePrefs()
        }
        addSlider(content, "Watermark Opacity", watermarkOpacity) { watermarkOpacity = it.coerceIn(10, 100); savePrefs() }
        addSlider(content, "Watermark Size", ((watermarkSize - 50) * 100 / 110).coerceIn(0, 100)) {
            watermarkSize = (50 + it * 110 / 100).coerceIn(50, 160); savePrefs()
        }

        addSection(content, "CAMERA CAPABILITIES")
        val cam = camera
        addInfo(content, buildString {
            append("Flash: ").append(if (cam?.cameraInfo?.hasFlashUnit() == true) "available" else "not available")
            val zoom = cam?.cameraInfo?.zoomState?.value
            if (zoom != null) append("\nZoom: ").append(String.format(Locale.US, "%.1f×–%.1f×", zoom.minZoomRatio, zoom.maxZoomRatio))
            val exposure = cam?.cameraInfo?.exposureState
            if (exposure != null) append("\nExposure compensation: ").append(if (exposure.isExposureCompensationSupported) "supported" else "not supported")
            append("\nCapture mode: CameraX MAXIMIZE_QUALITY")
        })

        AlertDialog.Builder(this)
            .setTitle("XCAM 2.1 Settings")
            .setView(scroll)
            .setPositiveButton("Done", null)
            .show()
    }

    private fun showRendererPicker(button: Button) {
        val info = capabilities
        val gpuAvailable = info?.glAvailable == true
        val labels = arrayOf(
            "OpenGL ES — Automatic GPU Compatibility${if (info == null) " · probing" else if (gpuAvailable) " · compatible" else " · probe failed / CPU fallback"}",
            "CPU Renderer — Automatic CPU Optimization"
        )
        AlertDialog.Builder(this)
            .setTitle("XCAM Renderer")
            .setSingleChoiceItems(labels, if (renderer == Renderer.OPENGL) 0 else 1) { dialog, which ->
                renderer = if (which == 0) Renderer.OPENGL else Renderer.CPU
                if (renderer == Renderer.CPU && selectedShaderId.isNotBlank() && ShaderManager.findBuiltin(selectedShaderId) == null) {
                    selectedShaderId = "xcam_ptgi_hrr"
                    toast("Custom GLSL hanya berjalan pada OpenGL ES; preset CPU XCAM dipilih.")
                }
                savePrefs()
                button.text = "Renderer: ${renderer.label}"
                dialog.dismiss()
                toast(if (renderer == Renderer.OPENGL && !gpuAvailable) {
                    if (info == null) "Probe GPU belum selesai. Sampai lolos uji, foto akan memakai CPU fallback." else "GPU belum lolos uji. XCAM akan fallback ke CPU dan menampilkan alasannya."
                } else "Renderer aktif: ${renderer.label}")
                refreshLook()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openShaderCenter() {
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(16))
        }
        scroll.addView(content)

        val importButton = Button(this).apply { text = "Import Shader (.xshader)"; isAllCaps = false }
        content.addView(importButton, matchWidthWrap())
        importButton.setOnClickListener { importShaderLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*")) }
        val tutorialButton = Button(this).apply { text = "Import & Tutorial"; isAllCaps = false }
        content.addView(tutorialButton, matchWidthWrap())
        tutorialButton.setOnClickListener { showShaderTutorial() }
        addInfo(content, "Renderer saat ini: ${renderer.label}. Shader kustom membutuhkan OpenGL ES dan tidak akan dieksekusi oleh CPU.")

        addSection(content, "BUILT-IN SHADERS")
        ShaderManager.builtIns().forEach { preset ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = panelDrawable(0xFF171B23.toInt(), 14, 0x3344D9E8)
            }
            val title = TextView(this).apply {
                text = preset.manifest.name + if (selectedShaderId == preset.manifest.id) "  ✓ ACTIVE" else ""
                textSize = 14f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            }
            val description = TextView(this).apply {
                text = preset.manifest.description + "\nCompatibility: ${preset.compatibility.label}"
                textSize = 11f; setTextColor(0xFFB9C2CF.toInt()); setPadding(0, dp(3), 0, dp(6))
            }
            row.addView(title); row.addView(description)
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val select = Button(this).apply { text = "Apply"; isAllCaps = false }
            val preview = Button(this).apply { text = "Preview"; isAllCaps = false }
            val details = Button(this).apply { text = "Details"; isAllCaps = false }
            actions.addView(select, LinearLayout.LayoutParams(0, dp(44), 1f))
            actions.addView(preview, LinearLayout.LayoutParams(0, dp(44), 1f))
            actions.addView(details, LinearLayout.LayoutParams(0, dp(44), 1f))
            row.addView(actions)
            val reset = Button(this).apply { text = "Reset"; isAllCaps = false }
            actions.addView(reset, LinearLayout.LayoutParams(0, dp(44), 1f))
            select.setOnClickListener {
                selectedShaderId = preset.manifest.id
                filter = 0
                savePrefs(); refreshLook()
                toast("${preset.manifest.name} diterapkan · CPU equivalent tersedia")
            }
            reset.setOnClickListener {
                selectedShaderId = preset.manifest.id
                filter = 0
                shaderIntensity = 80
                savePrefs(); refreshLook()
                toast("${preset.manifest.name}: intensitas direset ke 80%")
            }
            preview.setOnClickListener { showShaderPreview(ShaderBundle(preset.manifest, preset.fragmentSource, null, null, false), preset.cpuFilterIndex) }
            details.setOnClickListener {
                AlertDialog.Builder(this).setTitle(preset.manifest.name)
                    .setMessage("${preset.manifest.description}\n\nGPU: GLSL ES 1.00+\nCPU: preset ekuivalen tersedia\nIntensity: ${shaderIntensity}%\n\nPTGI HRR adalah nama preset visual XCAM, bukan klaim ray tracing atau AI.")
                    .setPositiveButton("OK", null).show()
            }
            content.addView(row, matchWidthWrap())
            (row.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = dp(8)
        }

        addSection(content, "IMPORTED CUSTOM SHADERS")
        val custom = ShaderManager.custom(this)
        if (custom.isEmpty()) addInfo(content, "Belum ada custom shader. Import paket .xshader untuk menambahkannya.")
        custom.forEach { bundle ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = panelDrawable(0xFF171B23.toInt(), 14, 0x3344D9E8)
            }
            val title = TextView(this).apply {
                text = bundle.manifest.name + if (selectedShaderId == bundle.manifest.id) "  ✓ ACTIVE" else ""
                textSize = 14f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
            }
            val gpuStatus = when {
                capabilities == null -> "GPU probe pending"
                capabilities?.glAvailable == true -> "GPU EGL + shader test passed"
                else -> "GPU probe failed · render unavailable"
            }
            val detail = TextView(this).apply {
                text = "${bundle.manifest.author} · v${bundle.manifest.version}\nOpenGL ES only · min GLES ${bundle.manifest.minGlesVersion} · $gpuStatus\n${bundle.manifest.description}"
                textSize = 11f; setTextColor(0xFFB9C2CF.toInt()); setPadding(0, dp(3), 0, dp(6))
            }
            row.addView(title); row.addView(detail)
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val apply = Button(this).apply { text = "Apply"; isAllCaps = false }
            val preview = Button(this).apply { text = "Preview"; isAllCaps = false }
            val more = Button(this).apply { text = "Manage"; isAllCaps = false }
            val reset = Button(this).apply { text = "Reset"; isAllCaps = false }
            listOf(apply, preview, more, reset).forEach { actions.addView(it, LinearLayout.LayoutParams(0, dp(44), 1f)) }
            row.addView(actions)
            apply.setOnClickListener {
                when {
                    renderer != Renderer.OPENGL -> toast("${bundle.manifest.name} hanya mendukung OpenGL ES. Pilih OpenGL ES di Settings.")
                    capabilities == null -> toast("Probe GPU belum selesai. Coba Apply kembali setelah informasi GPU muncul.")
                    capabilities?.glAvailable != true -> toast("GPU tidak lulus uji EGL/shader. Custom GLSL tidak diaktifkan; gunakan preset CPU XCAM.")
                    else -> {
                        selectedShaderId = bundle.manifest.id
                        filter = 0
                        savePrefs(); refreshLook()
                        toast("${bundle.manifest.name} dipilih; GLSL akan diterapkan saat render foto.")
                    }
                }
            }
            preview.setOnClickListener { showShaderPreview(bundle, null) }
            more.setOnClickListener { showCustomShaderActions(bundle) }
            reset.setOnClickListener {
                bundle.manifest.parameters.forEach { parameter -> customShaderParameters[parameter.name] = parameter.defaultValue }
                shaderIntensity = 80
                savePrefs()
                toast("${bundle.manifest.name}: intensitas dan parameter dikembalikan ke default")
            }
            content.addView(row, matchWidthWrap())
            (row.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = dp(8)
        }

        addSection(content, "SHADER CONTROL")
        addSlider(content, "Shader Intensity", shaderIntensity) { shaderIntensity = it; savePrefs() }
        val reset = Button(this).apply { text = "Reset to XCAM PTGI HRR"; isAllCaps = false }
        content.addView(reset, matchWidthWrap())
        reset.setOnClickListener {
            selectedShaderId = "xcam_ptgi_hrr"; filter = 0; shaderIntensity = 80
            savePrefs(); refreshLook(); toast("Preset XCAM PTGI HRR dipulihkan")
        }

        AlertDialog.Builder(this).setTitle("XCAM Shader Center")
            .setView(scroll).setPositiveButton("Done", null).show()
    }

    private fun showCustomShaderActions(bundle: ShaderBundle) {
        val options = arrayOf("Shader Details", "Adjust Parameters", "Preview Shader", "Export .xshader", "Remove Custom Shader")
        AlertDialog.Builder(this).setTitle(bundle.manifest.name).setItems(options) { _, index ->
            when (index) {
                0 -> AlertDialog.Builder(this).setTitle("Shader Details").setMessage(
                    "${bundle.manifest.name}\nID: ${bundle.manifest.id}\nAuthor: ${bundle.manifest.author}\nVersion: ${bundle.manifest.version}\nMinimum GLES: ${bundle.manifest.minGlesVersion}\nCompatibility: OpenGL ES only\n\n${bundle.manifest.description}\n\nVertex contract: aPosition, aTexCoord, vTexCoord\nFragment contract: uTexture, vTexCoord, uIntensity\nCPU execution: not supported"
                ).setPositiveButton("OK", null).show()
                1 -> showCustomShaderParameters(bundle)
                2 -> showShaderPreview(bundle, null)
                3 -> {
                    pendingShaderExport = bundle
                    val safeName = bundle.manifest.name.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40)
                    exportShaderLauncher.launch("$safeName.xshader")
                }
                4 -> AlertDialog.Builder(this).setTitle("Remove shader?")
                    .setMessage("${bundle.manifest.name} akan dihapus dari custom shader XCAM. Preset bawaan tidak terpengaruh.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove") { _, _ ->
                        if (ShaderRepository.remove(this, bundle.manifest.id)) {
                            if (selectedShaderId == bundle.manifest.id) selectedShaderId = "xcam_ptgi_hrr"
                            savePrefs(); refreshLook(); toast("Custom shader dihapus")
                            openShaderCenter()
                        } else toast("Shader tidak dapat dihapus")
                    }.show()
            }
        }.show()
    }

    private fun showCustomShaderParameters(bundle: ShaderBundle) {
        if (bundle.manifest.parameters.isEmpty()) {
            toast("Shader ini tidak mendeklarasikan parameter tambahan.")
            return
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(12)) }
        scroll.addView(content)
        bundle.manifest.parameters.forEach { parameter ->
            val current = customShaderParameters[parameter.name] ?: parameter.defaultValue
            val range = (parameter.maxValue - parameter.minValue).takeIf { it > 0f } ?: 1f
            val progress = (((current - parameter.minValue) / range) * 100f).roundToInt().coerceIn(0, 100)
            addSlider(content, parameter.name, progress) { value ->
                customShaderParameters[parameter.name] = parameter.minValue + range * value / 100f
                savePrefs()
            }
            addInfo(content, "${parameter.minValue} – ${parameter.maxValue} · default ${parameter.defaultValue}")
        }
        AlertDialog.Builder(this).setTitle("${bundle.manifest.name} · Parameters")
            .setView(scroll).setPositiveButton("Done", null).setNegativeButton("Reset") { _, _ ->
                bundle.manifest.parameters.forEach { customShaderParameters[it.name] = it.defaultValue }
                savePrefs()
            }.show()
    }

    private fun showShaderTutorial() {
        val text = TextView(this).apply {
            text = """
                Cara Import Custom Shader

                1. Siapkan file shader dengan format .xshader (paket ZIP).
                2. Buka XCAM → Settings → Custom Shaders.
                3. Tekan Import Shader dan pilih file dari penyimpanan.
                4. XCAM memeriksa manifest, ukuran, path ZIP, source GLSL, dan minimum GLES.
                5. XCAM membuat EGL context lalu menguji compile dan link shader.
                6. Jika valid, shader tersimpan di XCAM/shaders dan daftar Custom Shaders.
                7. Tekan Preview untuk mencoba pada foto terakhir atau gambar contoh.
                8. Tekan Apply untuk memilih shader. Shader diterapkan saat render foto.

                Struktur paket:
                MyShader.xshader
                ├── manifest.json
                ├── preview.png (opsional)
                └── shaders/
                    ├── fragment.glsl
                    └── vertex.glsl (opsional)

                Contract GLSL:
                - Fragment: varying vec2 vTexCoord
                - Fragment: uniform sampler2D uTexture
                - Fragment: uniform float uIntensity (0.0–1.0)
                - Vertex custom: aPosition, aTexCoord, vTexCoord
                - Parameter manifest: uniform float saja
                - Shader hasil import disimpan di area privat XCAM terlebih dahulu. Jika folder bersama XCAM telah dipilih di Settings, paket juga disalin ke XCAM/shaders.

                CPU compatibility:
                GLSL tidak dijalankan oleh CPU. Custom shader hanya tampil sebagai OpenGL ES only. Jika GPU tidak kompatibel, XCAM memberi tahu dan memakai fallback CPU tanpa mengaku shader berhasil.

                Keamanan:
                XCAM tidak mengeksekusi script atau file biner dari paket. File ZIP yang tidak dikenal, path traversal, loop while/do, source terlalu besar, dan shader yang gagal compile akan ditolak.
            """.trimIndent()
            textSize = 13f; setTextColor(Color.WHITE); setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val scroll = ScrollView(this).apply { addView(text) }
        AlertDialog.Builder(this).setTitle("Import & Tutorial")
            .setView(scroll).setPositiveButton("Import Shader") { _, _ ->
                importShaderLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*"))
            }.setNegativeButton("Close", null).show()
    }

    private fun showShaderPreview(bundle: ShaderBundle, cpuFilterIndex: Int?) {
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.BLACK) }
        val info = TextView(this).apply { text = "Rendering preview…"; setTextColor(Color.WHITE); textSize = 12f; setPadding(dp(8), dp(6), dp(8), dp(6)) }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(image, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(340)))
            addView(info, matchWidthWrap())
        }
        val dialog = AlertDialog.Builder(this).setTitle("Shader Preview · ${bundle.manifest.name}")
            .setView(layout).setPositiveButton("Close", null).create()
        dialog.show()
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.Default) {
                var source: Bitmap? = null
                var output: Bitmap? = null
                var status = ""
                try {
                    source = withContext(Dispatchers.IO) {
                        val uri = lastUri?.takeIf { !lastMediaIsVideo }
                        if (uri != null) contentResolver.loadThumbnail(uri, Size(640, 640), null)
                        else bundle.previewBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: makePreviewBitmap()
                    }
                    if (source == null) return@withContext null
                    if (bundle.custom && renderer != Renderer.OPENGL) {
                        status = "Tidak kompatibel dengan CPU. Shader GLSL tidak dijalankan; pilih OpenGL ES untuk preview."
                    } else if (renderer == Renderer.OPENGL) {
                        output = ShaderRenderer.render(source!!, bundle, shaderIntensity / 100f, customShaderParameters)
                        status = if (output != null) "Intensity ${shaderIntensity}% · OpenGL ES fragment shader berhasil dirender."
                            else "Render GPU gagal. Preview menampilkan foto sumber; shader tidak diterapkan."
                    } else {
                        val effected = CpuProcessor.process(source!!, buildLook(cpuFilterIndex ?: 0))
                        output = CpuProcessor.blend(source!!, effected, shaderIntensity / 100f)
                        if (!effected.isRecycled) effected.recycle()
                        status = "Intensity ${shaderIntensity}% · CPU preset equivalent."
                    }
                    val displayed = output ?: source
                    Triple(displayed, status, output != null)
                } catch (error: Throwable) {
                    output?.takeIf { it !== source && !it.isRecycled }?.recycle()
                    output = null
                    status = "Preview gagal: ${error.message ?: "renderer tidak tersedia"}. Foto sumber tetap aman."
                    Triple(source, status, false)
                } finally {
                    source?.takeIf { it !== output && !it.isRecycled }?.recycle()
                }
            }
            if (dialog.isShowing) {
                if (outcome?.first != null) {
                    image.setImageBitmap(outcome.first)
                    info.text = outcome.second
                    dialog.setOnDismissListener { outcome.first?.takeIf { !it.isRecycled }?.recycle() }
                } else info.text = outcome?.second ?: "Preview gagal: gambar sumber tidak tersedia."
            } else outcome?.first?.takeIf { !it.isRecycled }?.recycle()
        }
    }

    private fun makePreviewBitmap(): Bitmap {
        val width = 640; val height = 420
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            val r = (35 + 180f * x / width).toInt().coerceIn(0, 255)
            val g = (28 + 165f * y / height).toInt().coerceIn(0, 255)
            val b = (78 + 110f * (1f - x.toFloat() / width)).toInt().coerceIn(0, 255)
            pixels[y * width + x] = Color.rgb(r, g, b)
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return bitmap
    }

    private fun addSection(parent: LinearLayout, title: String) {
        val view = TextView(this).apply {
            text = title
            textSize = 12f
            setTextColor(0xFFFFD60A.toInt())
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(18), 0, dp(7))
        }
        parent.addView(view, matchWidthWrap())
    }

    private fun addInfo(parent: LinearLayout, text: String) {
        val view = TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(0xFFB9BDC7.toInt())
            setPadding(dp(2), dp(4), dp(2), dp(7))
        }
        parent.addView(view, matchWidthWrap())
    }

    private fun addSwitch(parent: LinearLayout, title: String, description: String, initial: Boolean, onChanged: (Boolean) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, dp(5))
        }
        val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val label = TextView(this).apply { text = title; textSize = 14f; setTextColor(Color.WHITE) }
        val detail = TextView(this).apply { text = description; textSize = 11f; setTextColor(0xFF9DA3AF.toInt()) }
        labels.addView(label)
        labels.addView(detail)
        row.addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val toggle = SwitchCompat(this).apply {
            isChecked = initial
            setOnCheckedChangeListener { _, checked -> onChanged(checked) }
        }
        row.addView(toggle)
        parent.addView(row, matchWidthWrap())
    }

    private fun addSlider(parent: LinearLayout, title: String, initial: Int, onChanged: (Int) -> Unit) {
        val label = TextView(this).apply {
            text = "$title · $initial%"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(0, dp(6), 0, 0)
        }
        val seek = SeekBar(this).apply {
            max = 100
            progress = initial.coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    label.text = "$title · $progress%"
                    if (fromUser) onChanged(progress)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        parent.addView(label, matchWidthWrap())
        parent.addView(seek, matchWidthWrap())
    }

    private fun matchWidthWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    private fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        val point = b.preview.meteringPointFactory.createPoint(x, y)
        cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
        val ring = b.focusRing
        ring.x = b.preview.x + x - ring.width / 2f
        ring.y = b.preview.y + y - ring.height / 2f
        ring.animate().cancel()
        ring.alpha = 1f
        val duration = if (animations) 300L else 0L
        ring.animate().alpha(0f).setStartDelay(if (animations) 700 else 0).setDuration(duration).start()
    }

    // ---------------------------------------------------------------- camera

    private fun fitPreview() {
        val ratio = ratios[ratioIdx]
        val availableWidth = b.root.width - b.root.paddingLeft - b.root.paddingRight
        val availableHeight = b.bottomPanel.top - b.topBar.bottom
        if (availableWidth <= 0 || availableHeight <= 0) return
        val width = min(availableWidth.toFloat(), availableHeight * ratio.w / ratio.h.toFloat())
        val height = width * ratio.h / ratio.w
        val params = b.preview.layoutParams as ConstraintLayout.LayoutParams
        params.width = width.roundToInt()
        params.height = height.roundToInt()
        b.preview.layoutParams = params
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            provider = future.get()
            b.preview.doOnLayout { bindCamera() }
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindCamera(allowLivePhoto: Boolean = true) {
        val cameraProvider = provider ?: return
        cameraProvider.unbindAll()
        recording = null
        livePhotoBound = false
        val ratio = ratios[ratioIdx]
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (!cameraProvider.hasCamera(selector)) {
            toast("Kamera tidak tersedia")
            front = !front
            return
        }

        val preview = Preview.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy(ratio.capture, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                    .build()
            ).build()
        preview.setSurfaceProvider(b.preview.surfaceProvider)

        val wantsLivePhoto = allowLivePhoto && livePhotoEnabled && !videoMode
        val group = UseCaseGroup.Builder().addUseCase(preview)
        if (!videoMode) {
            val captureBuilder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy(ratio.capture, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                        .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                        .build()
                )
            // Kamera tetap menggunakan auto exposure/AWB dan continuous AF standar sensor.
            Camera2Interop.Extender(captureBuilder).apply {
                setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            }
            imageCapture = captureBuilder.build()
            group.addUseCase(imageCapture!!)
        } else {
            imageCapture = null
        }

        if (videoMode || wantsLivePhoto) {
            val recorder = Recorder.Builder()
                .setQualitySelector(
                    QualitySelector.fromOrderedList(
                        listOf(Quality.FHD, Quality.HD, Quality.SD),
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                    )
                ).build()
            videoCapture = VideoCapture.withOutput(recorder)
            group.addUseCase(videoCapture!!)
        } else {
            videoCapture = null
        }
        b.preview.viewPort?.let { group.setViewPort(it) }

        try {
            camera = cameraProvider.bindToLifecycle(this, selector, group.build())
            livePhotoBound = wantsLivePhoto
        } catch (error: Exception) {
            if (wantsLivePhoto) {
                toast("Kamera tidak mendukung foto + video bersamaan; Live Photo dinonaktifkan untuk sesi ini.")
                bindCamera(allowLivePhoto = false)
            } else {
                toast("Gagal membuka kamera: ${error.message}")
            }
            return
        }
        camera?.cameraInfo?.zoomState?.observe(this) { state ->
            b.zoomLabel.text = String.format(Locale("id"), "%.1f×", state.zoomRatio)
        }
        if (torch) camera?.cameraControl?.enableTorch(true)
        applyExposure()
        updateShutter()
    }

    private fun setMode(video: Boolean) {
        if (recording != null || busy || videoMode == video) return
        videoMode = video
        updateShutter()
        bindCamera()
    }

    // ---------------------------------------------------------------- shutter / timer

    private fun onShutter() {
        if (countdownRunnable != null) { cancelCountdown(); return }
        if (videoMode && recording != null) { recording?.stop(); return }
        if (pendingLivePhotoId != null) { toast("Live Photo sedang merekam klip 5 detik"); return }
        if (busy) return
        if (timer > 0) startCountdown(timer) { doCapture() } else doCapture()
    }

    private fun doCapture() {
        if (videoMode) startRecording()
        else if (livePhotoEnabled) startLivePhoto()
        else shoot()
    }

    private fun startCountdown(seconds: Int, done: () -> Unit) {
        var remaining = seconds
        b.countdown.visibility = View.VISIBLE
        val runnable = object : Runnable {
            override fun run() {
                if (remaining <= 0) {
                    cancelCountdown()
                    done()
                    return
                }
                b.countdown.text = remaining.toString()
                remaining--
                main.postDelayed(this, 1000)
            }
        }
        countdownRunnable = runnable
        runnable.run()
    }

    private fun cancelCountdown() {
        countdownRunnable?.let { main.removeCallbacks(it) }
        countdownRunnable = null
        b.countdown.visibility = View.GONE
    }

    // ---------------------------------------------------------------- still capture / Auto HD

    private fun shoot(livePhotoId: String? = null) {
        val capture = imageCapture ?: run {
            toast("Photo capture tidak tersedia")
            return
        }
        lastOriginalUri = null
        if (livePhotoId == null) {
            lastLiveVideoUri = null
            lastLivePhotoId = null
        }
        busy = true
        b.shutter.alpha = .5f
        if (livePhotoId == null) {
            b.flashView.alpha = .8f
            b.flashView.animate().alpha(0f).setDuration(160).start()
        }
        val tempFile = File(cacheDir, "cap_${System.currentTimeMillis()}.jpg")
        val selectedRenderer = renderer
        val look = captureLook(selectedRenderer)
        val shaderId = selectedShaderId
        val selectedShaderIntensity = shaderIntensity / 100f
        val selectedParameters = customShaderParameters.toMap()
        val options = PhotoOutputOptions(compareOriginal, watermarkEnabled, watermarkOpacity, watermarkSize, livePhotoTransition)
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(tempFile).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    lifecycleScope.launch {
                        val message = try {
                            withContext(Dispatchers.Default) {
                                processAndSave(tempFile, look, selectedRenderer, livePhotoId, options, shaderId, selectedShaderIntensity, selectedParameters)
                            }
                        } catch (error: Throwable) {
                            "Gagal memproses: ${error.message ?: error.javaClass.simpleName}"
                        } finally {
                            tempFile.delete()
                        }
                        if (livePhotoId != null && message.startsWith("Gagal")) {
                            lastLiveVideoUri = null
                            lastLivePhotoId = null
                        }
                        busy = false
                        b.shutter.alpha = 1f
                        toast(message)
                    }
                }

                override fun onError(error: ImageCaptureException) {
                    tempFile.delete()
                    if (livePhotoId != null) {
                        lastLiveVideoUri = null
                        lastLivePhotoId = null
                    }
                    busy = false
                    b.shutter.alpha = 1f
                    toast("Gagal mengambil foto: ${error.message}")
                }
            }
        )
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    /** Decode full-size terlebih dahulu; hanya mengurangi resolusi setelah OOM terdeteksi. */
    private suspend fun processAndSave(
        sourceFile: File,
        look: Look,
        selectedRenderer: Renderer,
        livePhotoId: String?,
        options: PhotoOutputOptions,
        shaderId: String?,
        selectedShaderIntensity: Float,
        selectedShaderParameters: Map<String, Float>
    ): String {
        val startedAt = System.currentTimeMillis()
        val outputId = livePhotoId ?: stamp()
        var originalUri: Uri? = null
        if (options.saveOriginal) {
            originalUri = copyOriginalToMediaStore(sourceFile, outputId, livePhotoId != null)
                ?: return "Gagal menyimpan foto original untuk perbandingan"
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return "Gagal membaca ukuran foto"

        var sampleSize = 1
        var decoded: Bitmap? = null
        var processed: ImageProcessor.Result? = null
        var inFlightResult: ImageProcessor.Result? = null
        while (sampleSize <= 64 && processed == null) {
            try {
                decoded = BitmapFactory.decodeFile(
                    sourceFile.path,
                    BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                ) ?: throw IllegalStateException("Decoder foto gagal")

                val rotation = ExifInterface(sourceFile.path).rotationDegrees
                if (rotation != 0) {
                    val rotated = Bitmap.createBitmap(
                        decoded!!, 0, 0, decoded!!.width, decoded!!.height,
                        Matrix().apply { postRotate(rotation.toFloat()) }, true
                    )
                    if (rotated !== decoded) decoded!!.recycle()
                    decoded = rotated
                }
                var result = ImageProcessor.run(decoded!!, look, selectedRenderer)
                inFlightResult = result
                val builtin = shaderId?.let { ShaderManager.findBuiltin(it) }
                val custom = if (builtin == null && !shaderId.isNullOrBlank()) ShaderRepository.getCustom(this, shaderId) else null
                val bundle = builtin?.let { ShaderBundle(it.manifest, it.fragmentSource, null, null, false) } ?: custom
                if (builtin != null && selectedRenderer == Renderer.CPU) {
                    val presetBitmap = CpuProcessor.process(result.bitmap, cpuPresetLook(builtin.cpuFilterIndex ?: 0))
                    val blended = CpuProcessor.blend(result.bitmap, presetBitmap, selectedShaderIntensity)
                    if (!presetBitmap.isRecycled) presetBitmap.recycle()
                    if (result.bitmap !== decoded && !result.bitmap.isRecycled) result.bitmap.recycle()
                    result = ImageProcessor.Result(blended, "CPU Renderer + ${builtin.manifest.name} (CPU equivalent)", null)
                } else if (bundle != null && selectedRenderer == Renderer.OPENGL) {
                    val shaderBitmap = ShaderRenderer.render(result.bitmap, bundle, selectedShaderIntensity, selectedShaderParameters)
                    if (shaderBitmap != null) {
                        if (result.bitmap !== decoded && !result.bitmap.isRecycled) result.bitmap.recycle()
                        result = ImageProcessor.Result(shaderBitmap, "${result.engine} + ${bundle.manifest.name}", result.fallbackReason)
                    } else if (builtin != null) {
                        // If the custom pass fails, use the mapped CPU equivalent rather than claiming GPU success.
                        val baseBitmap = CpuProcessor.process(decoded!!, buildLook(0))
                        val presetBitmap = CpuProcessor.process(baseBitmap, cpuPresetLook(builtin.cpuFilterIndex ?: 0))
                        val cpuBitmap = CpuProcessor.blend(baseBitmap, presetBitmap, selectedShaderIntensity)
                        if (!baseBitmap.isRecycled) baseBitmap.recycle()
                        if (!presetBitmap.isRecycled) presetBitmap.recycle()
                        if (!result.bitmap.isRecycled && result.bitmap !== decoded) result.bitmap.recycle()
                        result = ImageProcessor.Result(cpuBitmap, "CPU fallback + ${builtin.manifest.name} (CPU equivalent)", "OpenGL preset shader gagal dirender; preset CPU equivalent dipakai.")
                    } else {
                        if (!result.bitmap.isRecycled && result.bitmap !== decoded) result.bitmap.recycle()
                        result = ImageProcessor.Result(
                            CpuProcessor.process(decoded!!, look), "CPU fallback",
                            "Custom GLSL gagal dirender pada GPU; shader tidak diterapkan dan foto disimpan melalui jalur CPU dasar."
                        )
                    }
                } else if (bundle != null && selectedRenderer == Renderer.CPU && custom != null) {
                    result = ImageProcessor.Result(
                        result.bitmap, result.engine,
                        "${result.fallbackReason?.plus(" · ").orEmpty()}Custom GLSL hanya mendukung OpenGL ES; shader tidak diterapkan pada CPU."
                    )
                }
                processed = result
                inFlightResult = null
            } catch (memory: OutOfMemoryError) {
                inFlightResult?.bitmap?.takeIf { it !== decoded && !it.isRecycled }?.recycle()
                inFlightResult = null
                decoded?.takeIf { !it.isRecycled }?.recycle()
                decoded = null
                sampleSize *= 2
            } catch (error: Throwable) {
                inFlightResult?.bitmap?.takeIf { it !== decoded && !it.isRecycled }?.recycle()
                inFlightResult = null
                decoded?.takeIf { !it.isRecycled }?.recycle()
                decoded = null
                throw error
            }
        }
        val result = processed ?: throw OutOfMemoryError("RAM tidak cukup untuk memproses foto setelah fallback resolusi")
        val finalBitmap = result.bitmap
        if (decoded != null && finalBitmap !== decoded && !decoded!!.isRecycled) decoded!!.recycle()

        try {
            if (options.watermark) {
                applyWatermark(finalBitmap, options.watermarkOpacity, options.watermarkSize)
            }
            val path = if (livePhotoId != null) "Pictures/XCAM/photos/livephoto" else "Pictures/XCAM/photos"
            val finalName = if (livePhotoId != null) "XCAM_LIVE_$outputId.jpg" else "XCAM_$outputId.jpg"
            val finalUri = saveBitmapToMediaStore(finalBitmap, finalName, path)
                ?: return "Gagal menyimpan foto final"
            val thumbnail = Bitmap.createScaledBitmap(
                finalBitmap,
                192,
                (192f * finalBitmap.height / finalBitmap.width).roundToInt().coerceAtLeast(1),
                true
            )
            val (width, height) = finalBitmap.width to finalBitmap.height
            withContext(Dispatchers.Main) {
                lastUri = finalUri
                lastMediaIsVideo = false
                if (livePhotoId != null) lastLivePhotoId = livePhotoId
                if (options.saveOriginal) lastOriginalUri = originalUri
                b.thumb.alpha = if (livePhotoId != null && options.liveTransition && animations) 0f else 1f
                b.thumb.setImageBitmap(thumbnail)
                if (livePhotoId != null && options.liveTransition && animations) {
                    b.thumb.animate().alpha(1f).setDuration(320).start()
                }
            }
            if (livePhotoId != null) writeLivePhotoMetadata(livePhotoId, finalUri, lastLiveVideoUri)
            val elapsed = (System.currentTimeMillis() - startedAt) / 1000.0
            val scaledNote = if (sampleSize > 1) " · RAM fallback 1/$sampleSize" else ""
            val fallbackNote = result.fallbackReason?.let { " · $it" } ?: ""
            return "Tersimpan ${width}×$height · ${result.engine}$fallbackNote$scaledNote · ${String.format(Locale.US, "%.1f", elapsed)} dtk"
        } finally {
            if (!finalBitmap.isRecycled) finalBitmap.recycle()
            if (decoded != null && decoded !== finalBitmap && !decoded!!.isRecycled) decoded!!.recycle()
        }
    }

    private fun applyWatermark(bitmap: Bitmap, opacity: Int, size: Int) {
        val canvas = Canvas(bitmap)
        val shortSide = min(bitmap.width, bitmap.height).toFloat()
        val watermarkTextSize = (shortSide * .027f * size.coerceIn(50, 160) / 100f).coerceAtLeast(14f)
        val margin = shortSide * .032f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = (opacity.coerceIn(10, 100) * 255 / 100)
            textAlign = Paint.Align.LEFT
            this.textSize = watermarkTextSize
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setShadowLayer(watermarkTextSize * .16f, 0f, watermarkTextSize * .06f, 0x99000000.toInt())
        }
        canvas.drawText("XCAM By @RexStudio", margin, bitmap.height - margin, paint)
    }

    private fun copyOriginalToMediaStore(source: File, id: String, isLivePhoto: Boolean): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, if (isLivePhoto) "XCAM_LIVE_${id}_ORIGINAL.jpg" else "XCAM_${id}_ORIGINAL.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/XCAM/photos/originals")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            contentResolver.openOutputStream(uri)?.use { output -> source.inputStream().use { it.copyTo(output) } }
                ?: throw IllegalStateException("Output original tidak tersedia")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            uri
        } catch (_: Exception) {
            contentResolver.delete(uri, null, null)
            null
        }
    }

    private fun saveBitmapToMediaStore(bitmap: Bitmap, displayName: String, relativePath: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            val saved = contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it) } ?: false
            if (!saved) throw IllegalStateException("JPEG encoder gagal")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            uri
        } catch (_: Exception) {
            contentResolver.delete(uri, null, null)
            null
        }
    }

    private fun writeLivePhotoMetadata(id: String, photoUri: Uri, videoUri: Uri?) {
        try {
            val directory = File(filesDir, "livephotos").apply { mkdirs() }
            val metadata = JSONObject().apply {
                put("id", id)
                put("durationMs", 5000)
                put("photoUri", photoUri.toString())
                put("videoUri", videoUri?.toString() ?: JSONObject.NULL)
                put("audioEnabled", livePhotoAudio)
                put("timestampBasis", "shared capture session ID; device timestamp precision varies")
            }
            File(directory, "$id.json").writeText(metadata.toString())
        } catch (_: Exception) {
            // Media file save must succeed even if the optional local index cannot be written.
        }
    }

    // ---------------------------------------------------------------- video / Live Photo

    private fun startLivePhoto() {
        if (!livePhotoBound) {
            toast("Live Photo tidak didukung oleh kombinasi kamera ini; matikan Live Photo atau gunakan foto biasa.")
            return
        }
        val id = stamp()
        // Prevent the previous still image from being accidentally paired with this new motion clip.
        lastUri = null
        lastMediaIsVideo = false
        lastOriginalUri = null
        lastLiveVideoUri = null
        lastLivePhotoId = null
        pendingLivePhotoId = id
        updateShutter()
        startRecording(id)
    }

    @SuppressLint("MissingPermission")
    private fun startRecording(livePhotoId: String? = null) {
        if (livePhotoId == null) {
            lastOriginalUri = null
            lastLiveVideoUri = null
            lastLivePhotoId = null
        }
        val capture = videoCapture ?: run {
            toast("Video capture tidak tersedia")
            pendingLivePhotoId = null
            updateShutter()
            return
        }
        val live = livePhotoId != null
        val displayName = if (live) "XCAM_LIVE_$livePhotoId.mp4" else "XCAM_${stamp()}.mp4"
        val relativePath = "Movies/XCAM/videos"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, relativePath)
        }
        val options = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values)
            .build()
        var prepare = capture.output.prepareRecording(this, options)
        val microphoneGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val shouldRecordAudio = microphoneGranted && if (live) livePhotoAudio else true
        if (shouldRecordAudio) prepare = prepare.withAudioEnabled()
        else if (live && livePhotoAudio) toast("Izin mikrofon tidak tersedia; Live Photo direkam tanpa audio.")

        recording = prepare.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    b.recTime.visibility = View.VISIBLE
                    b.recTime.text = if (live) "LIVE 00:00 / 00:05" else "00:00"
                    updateShutter()
                    if (live && livePhotoId != null) {
                        val stopTask = Runnable {
                            if (pendingLivePhotoId == livePhotoId) recording?.stop()
                        }
                        liveStopRunnable = stopTask
                        main.postDelayed(stopTask, 5_000L)
                    }
                }
                is VideoRecordEvent.Status -> {
                    val seconds = event.recordingStats.recordedDurationNanos / 1_000_000_000L
                    b.recTime.text = if (live) "LIVE 00:0${seconds.coerceAtMost(5)} / 00:05" else
                        String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60)
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    liveStopRunnable?.let { main.removeCallbacks(it) }
                    liveStopRunnable = null
                    b.recTime.visibility = View.GONE
                    updateShutter()
                    val completedLiveId = pendingLivePhotoId
                    pendingLivePhotoId = null
                    if (event.hasError()) {
                        toast(if (completedLiveId != null) "Klip Live Photo gagal disimpan" else "Video gagal disimpan")
                    } else if (completedLiveId != null) {
                        lastLiveVideoUri = event.outputResults.outputUri
                        lastLivePhotoId = completedLiveId
                        toast("Klip 5 detik tersimpan; mengambil foto utama…")
                        shoot(completedLiveId)
                    } else {
                        toast("Video tersimpan di Movies/XCAM")
                        setThumbFromUri(event.outputResults.outputUri, isVideo = true)
                    }
                }
                else -> Unit
            }
        }
        updateShutter()
    }

    private fun setThumbFromUri(uri: Uri, isVideo: Boolean = false) {
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                try { contentResolver.loadThumbnail(uri, Size(192, 192), null) } catch (_: Exception) { null }
            }
            if (bitmap != null) {
                lastUri = uri
                lastMediaIsVideo = isVideo
                b.thumb.setImageBitmap(bitmap)
            }
        }
    }

    // ---------------------------------------------------------------- gallery

    private suspend fun queryGalleryItems(): List<GalleryItem> = withContext(Dispatchers.IO) {
        fun queryImages(): List<GalleryMedia> {
            val list = mutableListOf<GalleryMedia>()
            val projection = arrayOf(
                MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.SIZE, MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT, MediaStore.Images.Media.RELATIVE_PATH
            )
            val selection = "((${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?) OR (${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?)) AND ${MediaStore.Images.Media.DISPLAY_NAME} NOT LIKE ?"
            val args = arrayOf("Pictures/XCAM/photos/%", "XCAM/photos/%", "%_ORIGINAL.%")
            contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, projection, selection, args,
                "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val name = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val mime = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val date = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val size = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val width = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
                val height = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
                while (cursor.moveToNext() && list.size < 500) {
                    val displayName = cursor.getString(name) ?: "XCAM photo"
                    val liveId = Regex("^XCAM_LIVE_(.+)\\.jpe?g$", RegexOption.IGNORE_CASE).find(displayName)?.groupValues?.getOrNull(1)
                    list += GalleryMedia(
                        ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(id)),
                        displayName, cursor.getString(mime) ?: "image/jpeg", false,
                        cursor.getLong(date), cursor.getLong(size), cursor.getInt(width), cursor.getInt(height), 0L, liveId
                    )
                }
            }
            return list
        }
        fun queryVideos(): List<GalleryMedia> {
            val list = mutableListOf<GalleryMedia>()
            val projection = arrayOf(
                MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.MIME_TYPE, MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.SIZE, MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT, MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.RELATIVE_PATH
            )
            val selection = "(${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?) OR (${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?)"
            val args = arrayOf("Movies/XCAM/videos/%", "XCAM/videos/%")
            contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection, selection, args,
                "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { cursor ->
                val id = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val name = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val mime = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                val date = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val size = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val width = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                val height = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                val duration = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                while (cursor.moveToNext() && list.size < 500) {
                    val displayName = cursor.getString(name) ?: "XCAM video"
                    val liveId = Regex("^XCAM_LIVE_(.+)\\.mp4$", RegexOption.IGNORE_CASE).find(displayName)?.groupValues?.getOrNull(1)?.removePrefix("LIVE_")
                    list += GalleryMedia(
                        ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cursor.getLong(id)),
                        displayName, cursor.getString(mime) ?: "video/mp4", true,
                        cursor.getLong(date), cursor.getLong(size), cursor.getInt(width), cursor.getInt(height), cursor.getLong(duration), liveId
                    )
                }
            }
            return list
        }

        val photos = queryImages()
        val videos = queryVideos()
        val liveIds = (photos.mapNotNull { it.liveId } + videos.mapNotNull { it.liveId }).toSet()
        val consumedPhotos = mutableSetOf<Uri>()
        val consumedVideos = mutableSetOf<Uri>()
        val items = mutableListOf<GalleryItem>()
        liveIds.forEach { liveId ->
            val photo = photos.firstOrNull { it.liveId == liveId }
            val video = videos.firstOrNull { it.liveId == liveId }
            if (photo != null) consumedPhotos += photo.uri
            if (video != null) consumedVideos += video.uri
            items += GalleryItem(photo, video)
        }
        photos.filter { it.uri !in consumedPhotos }.forEach { items += GalleryItem(it, null) }
        videos.filter { it.uri !in consumedVideos }.forEach { items += GalleryItem(null, it) }
        items.sortedByDescending { it.timestamp }
    }

    private fun galleryPermissionsToRequest(): Array<String> {
        val requested = when {
            Build.VERSION.SDK_INT >= 34 -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            Build.VERSION.SDK_INT >= 33 -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO
            )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        return requested.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }.toTypedArray()
    }

    private fun galleryAccessStatus(): String {
        return when {
            Build.VERSION.SDK_INT >= 34 -> {
                val images = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
                val videos = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
                val selected = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
                when {
                    images && videos -> "Full photo & video access"
                    selected -> "Selected media access · XCAM media remains available"
                    else -> "No broad media access · XCAM media remains available"
                }
            }
            Build.VERSION.SDK_INT >= 33 -> {
                val images = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
                val videos = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
                when {
                    images && videos -> "Full photo & video access"
                    images -> "Photo access only"
                    videos -> "Video access only"
                    else -> "No broad media access · XCAM media remains available"
                }
            }
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED -> "Shared storage read access enabled"
            else -> "No broad storage access · XCAM media remains available"
        }
    }

    private fun showGallery() {
        val missing = galleryPermissionsToRequest()
        val alreadyAsked = prefs.getBoolean("gallery_permission_prompted", false)
        if (missing.isNotEmpty() && !alreadyAsked) {
            // Request the Android-version-appropriate permissions once. The XCAM gallery
            // remains usable for media created by XCAM even if the user declines.
            prefs.edit().putBoolean("gallery_permission_prompted", true).apply()
            galleryPermissionLauncher.launch(missing)
        } else {
            showGalleryContent()
        }
    }

    private fun showGalleryContent() {
        lifecycleScope.launch {
            val items = queryGalleryItems()
            val root = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(0xFF0B0D11.toInt())
                setPadding(dp(18), dp(12), dp(18), dp(8))
            }

            // Restrained, iOS-inspired library header: large title, quiet metadata, one clear action.
            val header = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(8), dp(2), dp(18))
            }
            val heading = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            val eyebrow = TextView(this@MainActivity).apply {
                text = "XCAM · YOUR MOMENTS"
                textSize = 10f
                letterSpacing = .13f
                setTextColor(0xFF7E8A98.toInt())
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            }
            val title = TextView(this@MainActivity).apply {
                text = "Library"
                textSize = 30f
                setTextColor(0xFFF5F7FA.toInt())
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                includeFontPadding = false
            }
            heading.addView(eyebrow)
            heading.addView(title)
            header.addView(heading, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val close = TextView(this@MainActivity).apply {
                text = "Done"
                textSize = 14f
                setTextColor(0xFF69D6E2.toInt())
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
                setPadding(dp(14), dp(10), dp(4), dp(10))
            }
            header.addView(close)
            root.addView(header)

            val metaRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(2), 0, dp(2), dp(12))
            }
            val countText = TextView(this@MainActivity).apply {
                textSize = 12f
                setTextColor(0xFFAAB4C0.toInt())
                setTypeface(Typeface.DEFAULT, Typeface.NORMAL)
            }
            val accessText = TextView(this@MainActivity).apply {
                text = galleryAccessStatus()
                textSize = 10f
                setTextColor(0xFF74808E.toInt())
                gravity = android.view.Gravity.END
                maxWidth = dp(150)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                isClickable = true
                setOnClickListener {
                    val settingsIntent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    runCatching { startActivity(settingsIntent) }
                }
            }
            metaRow.addView(countText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            metaRow.addView(accessText)
            root.addView(metaRow)

            val tabs = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                background = panelDrawable(0xFF171B22.toInt(), 15, 0)
                setPadding(dp(4), dp(4), dp(4), dp(4))
            }
            val allButton = TextView(this@MainActivity).apply { text = "All" }
            val photoButton = TextView(this@MainActivity).apply { text = "Photos" }
            val videoButton = TextView(this@MainActivity).apply { text = "Videos" }
            listOf(allButton, photoButton, videoButton).forEach { tab ->
                tab.textSize = 13f
                tab.gravity = android.view.Gravity.CENTER
                tab.setPadding(dp(8), dp(10), dp(8), dp(10))
                tab.setTypeface(Typeface.DEFAULT, Typeface.NORMAL)
                tabs.addView(tab, LinearLayout.LayoutParams(0, dp(38), 1f))
            }
            root.addView(tabs, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            })

            val scroll = ScrollView(this@MainActivity).apply {
                isFillViewport = true
                clipToPadding = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            }
            val scrollContent = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(1), 0, dp(22))
            }
            val sectionRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(2), 0, dp(2), dp(10))
            }
            val sectionTitle = TextView(this@MainActivity).apply {
                text = "RECENTS"
                textSize = 10f
                letterSpacing = .14f
                setTextColor(0xFF8793A1.toInt())
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            }
            val sortLabel = TextView(this@MainActivity).apply {
                text = "Newest first"
                textSize = 10f
                setTextColor(0xFF687482.toInt())
            }
            sectionRow.addView(sectionTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            sectionRow.addView(sortLabel)
            scrollContent.addView(sectionRow)

            val grid = GridLayout(this@MainActivity).apply {
                columnCount = 3
                alignmentMode = GridLayout.ALIGN_MARGINS
                useDefaultMargins = false
            }
            scrollContent.addView(grid, matchWidthWrap())

            val emptyState = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                setPadding(dp(24), dp(54), dp(24), dp(54))
                visibility = View.GONE
            }
            val emptyGlyph = TextView(this@MainActivity).apply {
                text = "▧"
                textSize = 42f
                setTextColor(0xFF46515E.toInt())
                gravity = android.view.Gravity.CENTER
            }
            val emptyTitle = TextView(this@MainActivity).apply {
                text = "Nothing here yet"
                textSize = 17f
                setTextColor(0xFFE6EBF0.toInt())
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
                setPadding(0, dp(10), 0, dp(5))
            }
            val emptyDescription = TextView(this@MainActivity).apply {
                text = "Your XCAM photos and videos will appear here."
                textSize = 12f
                setTextColor(0xFF818D9A.toInt())
                gravity = android.view.Gravity.CENTER
            }
            emptyState.addView(emptyGlyph)
            emptyState.addView(emptyTitle)
            emptyState.addView(emptyDescription)
            scrollContent.addView(emptyState, matchWidthWrap())

            val moreButton = TextView(this@MainActivity).apply {
                text = "Load more"
                textSize = 13f
                setTextColor(0xFF8BDDE5.toInt())
                gravity = android.view.Gravity.CENTER
                background = panelDrawable(0xFF171F27.toInt(), 14, 0x333FC4D2)
                setPadding(dp(16), dp(13), dp(16), dp(13))
                visibility = View.GONE
            }
            scrollContent.addView(moreButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            })
            scroll.addView(scrollContent)
            root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

            val footer = TextView(this@MainActivity).apply {
                text = "XCAM 2.1  ·  Photos stay organized in your XCAM library"
                textSize = 10f
                setTextColor(0xFF56616E.toInt())
                gravity = android.view.Gravity.CENTER
                setPadding(0, dp(10), 0, dp(8))
            }
            root.addView(footer)

            val dialog = AlertDialog.Builder(this@MainActivity).setView(root).create()
            var activeMode = "all"
            var pageSize = 36

            fun styleTab(mode: String) {
                listOf(allButton to "all", photoButton to "photos", videoButton to "videos").forEach { (tab, tabMode) ->
                    val active = tabMode == mode
                    tab.background = if (active) panelDrawable(0xFF2A3540.toInt(), 11, 0x224ED1DC) else panelDrawable(Color.TRANSPARENT, 11, 0)
                    tab.setTextColor(if (active) 0xFFF4F8FA.toInt() else 0xFF8793A0.toInt())
                    tab.setTypeface(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
                }
            }

            fun renderGrid(mode: String, resetPage: Boolean = false) {
                if (resetPage || mode != activeMode) pageSize = 36
                activeMode = mode
                grid.removeAllViews()
                val filtered = items.filter { item -> when (mode) {
                    "photos" -> item.photo != null
                    "videos" -> item.video != null && item.photo == null
                    else -> true
                } }
                countText.text = "${filtered.size} ${if (filtered.size == 1) "item" else "items"}"
                emptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
                grid.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
                emptyTitle.text = if (items.isEmpty()) "Nothing here yet" else "No ${if (mode == "photos") "photos" else "videos"}"
                emptyDescription.text = if (items.isEmpty()) "Your XCAM photos and videos will appear here." else "Try another tab to see your XCAM media."

                val columns = 3
                val horizontalSpace = resources.displayMetrics.widthPixels - dp(36)
                val cellSize = ((horizontalSpace - dp(8) * columns) / columns).coerceAtLeast(dp(82))
                filtered.take(pageSize).forEachIndexed { index, item ->
                    val cell = FrameLayout(this@MainActivity).apply {
                        background = panelDrawable(0xFF171D25.toInt(), 13, 0x1FFFFFFF)
                        clipToOutline = true
                        setOnClickListener { showGalleryItemActions(item) }
                        contentDescription = item.title
                    }
                    val image = ImageView(this@MainActivity).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(0xFF171D25.toInt())
                    }
                    cell.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                    val label = TextView(this@MainActivity).apply {
                        text = when {
                            item.isLive -> "LIVE"
                            item.video != null -> "▶  VIDEO"
                            else -> "PHOTO"
                        }
                        textSize = 8.5f
                        letterSpacing = .06f
                        setTextColor(Color.WHITE)
                        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                        setPadding(dp(7), dp(4), dp(7), dp(4))
                        background = panelDrawable(0xD910141B.toInt(), 8, 0x22FFFFFF)
                    }
                    val labelParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.START)
                    labelParams.setMargins(dp(6), dp(6), dp(6), dp(6))
                    cell.addView(label, labelParams)
                    val params = GridLayout.LayoutParams(GridLayout.spec(index / columns), GridLayout.spec(index % columns)).apply {
                        width = cellSize
                        height = cellSize
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    }
                    grid.addView(cell, params)

                    val primary = item.photo ?: item.video
                    if (primary != null) lifecycleScope.launch {
                        val bitmap = withContext(Dispatchers.IO) {
                            val cached = galleryThumbCache.get(primary.uri.toString())
                            cached ?: try {
                                contentResolver.loadThumbnail(primary.uri, Size(256, 256), null)?.also {
                                    galleryThumbCache.put(primary.uri.toString(), it)
                                }
                            } catch (_: Exception) { null }
                        }
                        if (bitmap != null && image.parent != null) image.setImageBitmap(bitmap)
                    }
                }
                moreButton.visibility = if (filtered.size > pageSize) View.VISIBLE else View.GONE
                moreButton.text = "Load more  ·  ${filtered.size - pageSize} remaining"
                styleTab(mode)
            }

            allButton.setOnClickListener { renderGrid("all", true) }
            photoButton.setOnClickListener { renderGrid("photos", true) }
            videoButton.setOnClickListener { renderGrid("videos", true) }
            moreButton.setOnClickListener { pageSize += 36; renderGrid(activeMode) }
            close.setOnClickListener { dialog.dismiss() }
            renderGrid("all", true)
            val refreshGallery = { renderGrid(activeMode, true) }
            galleryRefreshCallback = refreshGallery
            dialog.setOnDismissListener { if (galleryRefreshCallback === refreshGallery) galleryRefreshCallback = null }
            dialog.show()
            dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
            dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            dialog.window?.setDimAmount(0.0f)
            dialog.window?.statusBarColor = 0xFF0B0D11.toInt()
            dialog.window?.navigationBarColor = 0xFF0B0D11.toInt()
        }
    }

    private fun showGalleryItemActions(item: GalleryItem) {
        val choices = when {
            item.isLive -> arrayOf("Play Live Photo", "Open still photo", "Play motion video", "Share photo", "Share video", "Export photo", "Export video", "Export Live Photo package", "Photo information", "Delete Live Photo pair")
            item.video != null -> arrayOf("Play video", "Share video", "Export video", "Video information", "Delete video")
            else -> arrayOf("View photo", "Share photo", "Export photo", "Compare original", "Photo information", "Delete photo")
        }
        AlertDialog.Builder(this).setTitle(item.title).setItems(choices) { _, which ->
            when (choices[which]) {
                "Play Live Photo" -> {
                    val photo = item.photo; val video = item.video
                    if (photo != null && video != null) previewLivePhoto(photo.uri, video.uri) else toast("Pasangan Live Photo tidak lengkap")
                }
                "Open still photo", "View photo" -> item.photo?.let { showGalleryPhotoPreview(it) }
                "Play motion video", "Play video" -> item.video?.let { showVideoPlayer(it) }
                "Share photo" -> item.photo?.let { shareUri(it.uri, it.mime) }
                "Share video" -> item.video?.let { shareUri(it.uri, it.mime) }
                "Export photo" -> item.photo?.let { exportGalleryMedia(it) }
                "Export video" -> item.video?.let { exportGalleryMedia(it) }
                "Export Live Photo package" -> exportGalleryLivePackage(item)
                "Compare original" -> item.photo?.let { openOriginalComparison(it) }
                "Photo information" -> item.photo?.let { showMediaInfo(it) }
                "Video information" -> item.video?.let { showMediaInfo(it) }
                "Delete photo" -> item.photo?.let { confirmDeleteGalleryItem(item) }
                "Delete video", "Delete Live Photo pair" -> confirmDeleteGalleryItem(item)
            }
        }.show()
    }

    private fun showVideoPlayer(media: GalleryMedia) {
        val player = VideoView(this)
        player.setVideoURI(media.uri)
        player.setMediaController(android.widget.MediaController(this).apply { setAnchorView(player) })
        val layout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(player, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(300), android.view.Gravity.CENTER))
        }
        val dialog = AlertDialog.Builder(this).setTitle(media.displayName)
            .setView(layout).setPositiveButton("Close", null).create()
        dialog.setOnDismissListener { player.stopPlayback() }
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.94f).toInt(), dp(390))
        player.start()
    }

    /** Full-screen gallery preview with bounded pinch zoom and panning on a decoded thumbnail. */
    private fun showGalleryPhotoPreview(media: GalleryMedia) {
        val image = ImageView(this).apply {
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.MATRIX
            contentDescription = media.displayName
        }
        val frame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        val dialog = AlertDialog.Builder(this).setTitle(media.displayName)
            .setView(frame).setPositiveButton("Close", null).create()
        val matrix = Matrix()
        var loaded: Bitmap? = null
        var zoom = 1f
        var lastX = 0f
        var lastY = 0f
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val next = (zoom * detector.scaleFactor).coerceIn(1f, 5f)
                val applied = next / zoom
                zoom = next
                matrix.postScale(applied, applied, detector.focusX, detector.focusY)
                image.imageMatrix = matrix
                return true
            }
        })
        image.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lastX = event.x; lastY = event.y }
                MotionEvent.ACTION_MOVE -> if (!scaleDetector.isInProgress && zoom > 1f) {
                    matrix.postTranslate(event.x - lastX, event.y - lastY)
                    image.imageMatrix = matrix
                    lastX = event.x; lastY = event.y
                }
            }
            true
        }
        dialog.setOnDismissListener { loaded?.takeIf { !it.isRecycled }?.recycle(); loaded = null }
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                try { contentResolver.loadThumbnail(media.uri, Size(2048, 2048), null) } catch (_: Exception) { null }
            }
            if (!dialog.isShowing || bitmap == null) {
                bitmap?.takeIf { !it.isRecycled }?.recycle()
                return@launch
            }
            loaded = bitmap
            image.setImageBitmap(bitmap)
            image.doOnLayout {
                val fit = min(it.width.toFloat() / bitmap.width, it.height.toFloat() / bitmap.height).coerceAtMost(1f)
                matrix.reset()
                matrix.setScale(fit, fit)
                matrix.postTranslate((it.width - bitmap.width * fit) / 2f, (it.height - bitmap.height * fit) / 2f)
                image.imageMatrix = matrix
            }
        }
    }

    private fun showMediaInfo(media: GalleryMedia) {
        val date = java.text.DateFormat.getDateTimeInstance().format(Date(media.dateAdded * 1000L))
        val details = buildString {
            append(media.displayName).append("\n")
            append("MIME: ").append(media.mime).append("\n")
            append("Date: ").append(date).append("\n")
            append("Size: ").append(String.format(Locale.US, "%.2f MB", media.sizeBytes / 1048576.0)).append("\n")
            if (media.width > 0) append("Resolution: ").append(media.width).append(" × ").append(media.height).append("\n")
            if (media.isVideo) append("Duration: ").append(String.format(Locale.US, "%.1f seconds", media.durationMs / 1000.0)).append("\n")
            if (media.liveId != null) append("Live Photo Session: ").append(media.liveId)
        }
        AlertDialog.Builder(this).setTitle("Media information").setMessage(details).setPositiveButton("OK", null).show()
    }

    private fun confirmDeleteGalleryItem(item: GalleryItem) {
        AlertDialog.Builder(this).setTitle("Delete media?")
            .setMessage(if (item.isLive) "Foto dan video pasangan Live Photo akan dihapus bersama." else "File media ini akan dihapus dari galeri perangkat.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    val deleted = withContext(Dispatchers.IO) {
                        var count = 0
                        item.photo?.let { count += contentResolver.delete(it.uri, null, null) }
                        item.video?.let { count += contentResolver.delete(it.uri, null, null) }
                        (item.photo?.liveId ?: item.video?.liveId)?.let { File(filesDir, "livephotos/$it.json").delete() }
                        count
                    }
                    toast(if (deleted > 0) "Media dihapus" else "Media tidak dapat dihapus")
                    galleryRefreshCallback?.invoke()
                }
            }.show()
    }

    private fun exportGalleryMedia(media: GalleryMedia) {
        lifecycleScope.launch {
            val exported = withContext(Dispatchers.IO) {
                val name = "XCAM_EXPORT_${media.displayName.substringAfterLast('/') }"
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, media.mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/XCAM")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val destination = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@withContext null
                try {
                    contentResolver.openInputStream(media.uri)?.use { input ->
                        contentResolver.openOutputStream(destination)?.use { output -> input.copyTo(output) }
                            ?: throw IllegalStateException("Download output tidak tersedia")
                    } ?: throw IllegalStateException("Media sumber tidak tersedia")
                    values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    contentResolver.update(destination, values, null, null)
                    destination
                } catch (_: Exception) {
                    contentResolver.delete(destination, null, null); null
                }
            }
            toast(if (exported != null) "Diekspor ke Download/XCAM" else "Export gagal")
        }
    }

    private fun exportGalleryLivePackage(item: GalleryItem) {
        val photo = item.photo; val video = item.video
        if (photo == null || video == null) { toast("Pasangan Live Photo tidak lengkap"); return }
        lifecycleScope.launch {
            val output = withContext(Dispatchers.IO) {
                val id = photo.liveId ?: video.liveId ?: stamp()
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "XCAM_LIVE_$id.zip")
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/XCAM")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val destination = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@withContext null
                try {
                    contentResolver.openOutputStream(destination)?.use { raw ->
                        ZipOutputStream(raw).use { zip ->
                            listOf(photo to "photo.jpg", video to "motion.mp4").forEach { (media, entryName) ->
                                zip.putNextEntry(ZipEntry(entryName))
                                contentResolver.openInputStream(media.uri)?.use { it.copyTo(zip) } ?: error("Source tidak dapat dibuka")
                                zip.closeEntry()
                            }
                            val manifest = JSONObject().put("sessionId", id).put("photo", photo.displayName).put("video", video.displayName)
                            zip.putNextEntry(ZipEntry("livephoto.json")); zip.write(manifest.toString(2).toByteArray()); zip.closeEntry()
                        }
                    } ?: error("ZIP output tidak tersedia")
                    values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    contentResolver.update(destination, values, null, null)
                    destination
                } catch (_: Exception) { contentResolver.delete(destination, null, null); null }
            }
            toast(if (output != null) "Live Photo package diekspor ke Download/XCAM" else "Export package gagal")
        }
    }

    private fun openOriginalComparison(media: GalleryMedia) {
        val originalName = media.displayName.removeSuffix(".jpg").removeSuffix(".jpeg") + "_ORIGINAL.jpg"
        lifecycleScope.launch {
            val original = withContext(Dispatchers.IO) {
                contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Images.Media._ID),
                    "${MediaStore.Images.Media.DISPLAY_NAME} = ?", arrayOf(originalName), null)?.use { cursor ->
                    if (cursor.moveToFirst()) ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0)) else null
                }
            }
            if (original != null) {
                val layout = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
                val left = ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                val right = ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                layout.addView(left, LinearLayout.LayoutParams(0, dp(280), 1f))
                layout.addView(right, LinearLayout.LayoutParams(0, dp(280), 1f))
                val dialog = AlertDialog.Builder(this@MainActivity).setTitle("Original / Enhanced")
                    .setView(layout).setPositiveButton("Close", null).create()
                dialog.show()
                val pair = withContext(Dispatchers.IO) {
                    try { contentResolver.loadThumbnail(original, Size(480, 480), null) to contentResolver.loadThumbnail(media.uri, Size(480, 480), null) }
                    catch (_: Exception) { null to null }
                }
                if (dialog.isShowing) {
                    left.setImageBitmap(pair.first); right.setImageBitmap(pair.second)
                    dialog.setOnDismissListener { pair.first?.takeIf { !it.isRecycled }?.recycle(); pair.second?.takeIf { !it.isRecycled }?.recycle() }
                } else {
                    pair.first?.takeIf { !it.isRecycled }?.recycle(); pair.second?.takeIf { !it.isRecycled }?.recycle()
                }
            } else toast("Foto original tidak ditemukan. Aktifkan Original Photo Comparison untuk capture berikutnya.")
        }
    }

    private fun loadLastThumb() {
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                try {
                    contentResolver.query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.Images.Media._ID),
                        "((${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?) OR (${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?)) AND ${MediaStore.Images.Media.DISPLAY_NAME} NOT LIKE ?",
                        arrayOf("Pictures/XCAM/photos/%", "XCAM/photos/%", "%_ORIGINAL.%"),
                        "${MediaStore.Images.Media.DATE_ADDED} DESC"
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0)
                        ) else null
                    }
                } catch (_: Exception) { null }
            }
            if (uri != null) setThumbFromUri(uri)
        }
    }

    private fun openLast() {
        val media = lastUri ?: run { toast("Belum ada foto atau video"); return }
        val choices = mutableListOf<String>()
        if (lastMediaIsVideo) {
            choices.add("Putar video")
            choices.add("Bagikan video")
        } else {
            choices.add("Lihat foto utama")
            choices.add("Bagikan foto utama")
        }
        if (lastOriginalUri != null) choices.add("Lihat foto original")
        if (lastLiveVideoUri != null) {
            choices.add("Preview Live Photo")
            choices.add("Putar klip Live Photo 5 detik")
            choices.add("Bagikan klip Live Photo")
            choices.add("Export paket Live Photo (.zip)")
        }
        AlertDialog.Builder(this)
            .setTitle("XCAM · Media tersimpan")
            .setItems(choices.toTypedArray()) { _, selected ->
                when (choices[selected]) {
                    "Putar video" -> openUri(media, "video/mp4")
                    "Bagikan video" -> shareUri(media, "video/mp4")
                    "Lihat foto utama" -> lastUri?.let { uri -> showGalleryPhotoPreview(GalleryMedia(uri, "XCAM photo", "image/jpeg", false, 0L, 0L, 0, 0)) }
                    "Bagikan foto utama" -> shareUri(media, "image/jpeg")
                    "Lihat foto original" -> lastOriginalUri?.let { openUri(it, "image/*") }
                    "Preview Live Photo" -> previewLivePhoto()
                    "Putar klip Live Photo 5 detik" -> lastLiveVideoUri?.let { openUri(it, "video/mp4") }
                    "Bagikan klip Live Photo" -> lastLiveVideoUri?.let { shareUri(it, "video/mp4") }
                    "Export paket Live Photo (.zip)" -> exportLivePhotoPackage()
                }
            }
            .setNegativeButton("Tutup", null)
            .show()
    }


    /** Memutar klip gerak, lalu melakukan fade ke foto utama; pengguna dapat pause/resume/replay. */
    private fun previewLivePhoto(photoUriOverride: Uri? = null, videoUriOverride: Uri? = null) {
        val photoUri = photoUriOverride ?: lastUri?.takeIf { !lastMediaIsVideo }
        val videoUri = videoUriOverride ?: lastLiveVideoUri
        if (photoUri == null || videoUri == null) {
            toast("Pasangan Live Photo belum lengkap")
            return
        }

        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val videoView = VideoView(this)
        val stillView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            alpha = 0f
        }
        frame.addView(videoView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        frame.addView(stillView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
        }
        val playPause = Button(this).apply { text = "Pause"; isAllCaps = false }
        val replay = Button(this).apply { text = "Replay"; isAllCaps = false }
        controls.addView(playPause, LinearLayout.LayoutParams(0, dp(48), 1f))
        controls.addView(replay, LinearLayout.LayoutParams(0, dp(48), 1f))

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(360)))
            addView(controls, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("XCAM Live Photo · 5s")
            .setView(layout)
            .setPositiveButton("Done", null)
            .create()
        var completed = false
        var stillBitmap: Bitmap? = null

        fun showStill() {
            completed = true
            stillView.visibility = View.VISIBLE
            stillView.alpha = 0f
            stillView.animate().cancel()
            stillView.animate().alpha(1f).setDuration(if (animations && livePhotoTransition) 280L else 0L).start()
            playPause.text = "Replay"
        }

        videoView.setOnPreparedListener {
            videoView.start()
            playPause.text = "Pause"
        }
        videoView.setOnCompletionListener { showStill() }
        videoView.setOnErrorListener { _, _, _ ->
            toast("Klip Live Photo tidak dapat diputar; foto utama tetap tersedia.")
            showStill()
            true
        }
        playPause.setOnClickListener {
            if (completed) {
                stillView.visibility = View.GONE
                stillView.alpha = 0f
                completed = false
                videoView.seekTo(0)
                videoView.start()
                playPause.text = "Pause"
            } else if (videoView.isPlaying) {
                videoView.pause()
                playPause.text = "Resume"
            } else {
                videoView.start()
                playPause.text = "Pause"
            }
        }
        replay.setOnClickListener {
            stillView.visibility = View.GONE
            stillView.alpha = 0f
            completed = false
            videoView.seekTo(0)
            videoView.start()
            playPause.text = "Pause"
        }
        dialog.setOnDismissListener { videoView.stopPlayback(); stillBitmap?.takeIf { !it.isRecycled }?.recycle(); stillBitmap = null }
        dialog.show()
        dialog.window?.setLayout(dp(360), LinearLayout.LayoutParams.WRAP_CONTENT)
        videoView.setVideoURI(videoUri)

        lifecycleScope.launch {
            val photo = withContext(Dispatchers.IO) {
                try { contentResolver.loadThumbnail(photoUri, Size(1200, 1200), null) }
                catch (_: Exception) { null }
            }
            if (dialog.isShowing && photo != null) {
                stillBitmap = photo
                stillView.setImageBitmap(photo)
            } else photo?.takeIf { !it.isRecycled }?.recycle()
            if (dialog.isShowing && stillBitmap != null) {
                if (completed) {
                    stillView.alpha = 1f
                    stillView.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun shareUri(uri: Uri, mime: String) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Bagikan dari XCAM"))
        } catch (_: Exception) {
            toast("Tidak dapat membagikan file ini")
        }
    }

    private fun exportLivePhotoPackage() {
        val photoUri = lastUri?.takeIf { !lastMediaIsVideo }
        val videoUri = lastLiveVideoUri
        val id = lastLivePhotoId
        if (photoUri == null || videoUri == null || id == null) {
            toast("Pasangan Live Photo belum lengkap")
            return
        }
        lifecycleScope.launch {
            val packageUri = withContext(Dispatchers.IO) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "XCAM_LIVE_$id.zip")
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/XCAM")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val destination = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext null
                try {
                    contentResolver.openOutputStream(destination)?.use { raw ->
                        ZipOutputStream(raw).use { zip ->
                            fun addMedia(uri: Uri, entryName: String) {
                                contentResolver.openInputStream(uri)?.use { input ->
                                    zip.putNextEntry(ZipEntry(entryName))
                                    input.copyTo(zip)
                                    zip.closeEntry()
                                } ?: throw IllegalStateException("Media source tidak dapat dibuka")
                            }
                            addMedia(photoUri, "photo.jpg")
                            addMedia(videoUri, "motion.mp4")
                            val manifest = JSONObject().apply {
                                put("id", id)
                                put("durationMs", 5000)
                                put("photoUri", photoUri.toString())
                                put("videoUri", videoUri.toString())
                                put("timestampBasis", "shared session ID; exact sensor sync is device-dependent")
                            }
                            zip.putNextEntry(ZipEntry("livephoto.json"))
                            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
                            zip.closeEntry()
                        }
                    } ?: throw IllegalStateException("File tujuan tidak dapat dibuka")
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    contentResolver.update(destination, values, null, null)
                    destination
                } catch (_: Exception) {
                    contentResolver.delete(destination, null, null)
                    null
                }
            }
            if (packageUri != null) {
                toast("Paket Live Photo diekspor ke Download/XCAM")
                openUri(packageUri, "application/zip")
            } else {
                toast("Gagal mengekspor paket Live Photo")
            }
        }
    }

    private fun openUri(uri: Uri, mime: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            toast("Tidak ada aplikasi yang dapat membuka media ini")
        }
    }

    override fun onDestroy() {
        cancelCountdown()
        liveStopRunnable?.let { main.removeCallbacks(it) }
        if (recording != null) recording?.stop()
        provider?.unbindAll()
        galleryThumbCache.evictAll()
        super.onDestroy()
    }
}
