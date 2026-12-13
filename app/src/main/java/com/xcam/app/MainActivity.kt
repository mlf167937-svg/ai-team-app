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
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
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

    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())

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
    private var renderer = Renderer.AUTO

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        prefs = getSharedPreferences("xcam", MODE_PRIVATE)
        loadPrefs()
        buildChips()
        bindUi()
        applyLiquidGlass()
        updateShutter()
        updateTopState()
        loadLastThumb()

        lifecycleScope.launch(Dispatchers.Default) {
            val found = RendererCapabilities.detect(this@MainActivity)
            withContext(Dispatchers.Main) { if (!isFinishing) capabilities = found }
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
        renderer = prefs.getString("renderer_name", null)?.let { name ->
            Renderer.values().firstOrNull { it.name == name }
        } ?: when (prefs.getInt("renderer", 0)) {
            1 -> Renderer.OPENGL // migrasi pilihan versi 1.x
            2 -> Renderer.CPU
            else -> Renderer.AUTO
        }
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
            .apply()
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
            val filterChip = chip(preset.name) { filter = index; refreshLook(); savePrefs() }
            filterChips.add(filterChip)
            b.chipRow.addView(filterChip)
        }
        refreshLook()
    }

    private fun curLook() = LookBuilder.build(
        filter = filter,
        enhance = enhance,
        night = night,
        glare = glare,
        noiseReduction = noiseReduction / 100f,
        detail = detailEnhancement / 100f,
        sharpness = sharpness / 100f,
        hdr = hdrEnhancement,
        naturalColor = naturalColor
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
        addInfo(content, capabilities?.summary() ?: "GPU probe belum selesai. Informasi renderer akan tersedia setelah deteksi perangkat.")
        addInfo(content, "Auto Best: OpenGL ES bila EGL/shader/ukuran tekstur valid; selain itu CPU. Vulkan/Zink tidak dipaksa karena backend foto khusus belum tersedia.")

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
            .setTitle("XCAM 2.0 Settings")
            .setView(scroll)
            .setPositiveButton("Done", null)
            .show()
    }

    private fun showRendererPicker(button: Button) {
        val info = capabilities ?: RendererCapabilities.detect(this).also { capabilities = it }
        val vulkanStatus = if (info.vulkanReportedByAndroid) "terdeteksi, backend belum tersedia" else "tidak terdeteksi"
        val zinkStatus = if (info.zinkDetected) "terdeteksi sebagai driver EGL, bukan backend terpisah" else "tidak terdeteksi"
        val labels = arrayOf(
            "Auto Best Renderer",
            "Vulkan Renderer — $vulkanStatus",
            "OpenGL ES Renderer",
            "Zink Renderer — $zinkStatus",
            "CPU Fallback"
        )
        AlertDialog.Builder(this)
            .setTitle("Manual Renderer Selection")
            .setSingleChoiceItems(labels, when (renderer) {
                Renderer.AUTO -> 0
                Renderer.VULKAN -> 1
                Renderer.OPENGL -> 2
                Renderer.ZINK -> 3
                Renderer.CPU -> 4
            }) { dialog, which ->
                when (which) {
                    0 -> renderer = Renderer.AUTO
                    1 -> {
                        toast(if (info.vulkanReportedByAndroid) "Vulkan feature terdeteksi, tetapi backend pemrosesan foto Vulkan belum ada." else "Perangkat tidak melaporkan dukungan Vulkan.")
                        dialog.dismiss()
                        return@setSingleChoiceItems
                    }
                    2 -> {
                        if (!info.glAvailable) {
                            toast("OpenGL ES tidak dapat diinisialisasi pada perangkat ini.")
                            dialog.dismiss()
                            return@setSingleChoiceItems
                        }
                        renderer = Renderer.OPENGL
                    }
                    3 -> {
                        toast(if (info.zinkDetected) "Zink terdeteksi di bawah stack EGL, tetapi tidak tersedia sebagai backend pilihan terpisah." else "Zink tidak terdeteksi.")
                        dialog.dismiss()
                        return@setSingleChoiceItems
                    }
                    4 -> renderer = Renderer.CPU
                }
                savePrefs()
                button.text = "Renderer: ${renderer.label}"
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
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
        val look = curLook()
        val selectedRenderer = renderer
        val options = PhotoOutputOptions(compareOriginal, watermarkEnabled, watermarkOpacity, watermarkSize, livePhotoTransition)
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(tempFile).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    lifecycleScope.launch {
                        val message = try {
                            withContext(Dispatchers.Default) {
                                processAndSave(tempFile, look, selectedRenderer, livePhotoId, options)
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
        options: PhotoOutputOptions
    ): String {
        val startedAt = System.currentTimeMillis()
        val outputId = livePhotoId ?: stamp()
        var originalUri: Uri? = null
        if (options.saveOriginal) {
            originalUri = copyOriginalToMediaStore(sourceFile, outputId)
                ?: return "Gagal menyimpan foto original untuk perbandingan"
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return "Gagal membaca ukuran foto"

        var sampleSize = 1
        var decoded: Bitmap? = null
        var processed: ImageProcessor.Result? = null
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
                processed = ImageProcessor.run(decoded!!, look, selectedRenderer)
            } catch (memory: OutOfMemoryError) {
                decoded?.takeIf { !it.isRecycled }?.recycle()
                decoded = null
                sampleSize *= 2
            } catch (error: Throwable) {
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
            val path = if (livePhotoId != null) "Pictures/XCAM/LivePhoto" else "Pictures/XCAM"
            val finalUri = saveBitmapToMediaStore(finalBitmap, "XCAM_$outputId.jpg", path)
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

    private fun copyOriginalToMediaStore(source: File, id: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "XCAM_${id}_ORIGINAL.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/XCAM/Originals")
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
        val relativePath = if (live) "Movies/XCAM/LivePhoto" else "Movies/XCAM"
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

    private fun loadLastThumb() {
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                try {
                    contentResolver.query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.Images.Media._ID),
                        "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Images.Media.RELATIVE_PATH} NOT LIKE ?",
                        arrayOf("Pictures/XCAM/%", "Pictures/XCAM/Originals/%"),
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
                    "Lihat foto utama" -> openUri(media, "image/*")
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
    private fun previewLivePhoto() {
        val photoUri = lastUri?.takeIf { !lastMediaIsVideo }
        val videoUri = lastLiveVideoUri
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
        dialog.setOnDismissListener { videoView.stopPlayback() }
        dialog.show()
        dialog.window?.setLayout(dp(360), LinearLayout.LayoutParams.WRAP_CONTENT)
        videoView.setVideoURI(videoUri)

        lifecycleScope.launch {
            val photo = withContext(Dispatchers.IO) {
                try { contentResolver.loadThumbnail(photoUri, Size(1200, 1200), null) }
                catch (_: Exception) { null }
            }
            if (dialog.isShowing && photo != null) {
                stillView.setImageBitmap(photo)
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
        super.onDestroy()
    }
}
