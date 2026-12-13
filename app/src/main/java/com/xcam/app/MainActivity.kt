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
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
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
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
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
import androidx.activity.result.contract.ActivityResultContracts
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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private class Ratio(val label: String, val w: Int, val h: Int, val capture: Int)

    private val ratios = listOf(
        Ratio("4:3", 3, 4, AspectRatio.RATIO_4_3),
        Ratio("16:9", 9, 16, AspectRatio.RATIO_16_9),
        Ratio("1:1", 1, 1, AspectRatio.RATIO_4_3)
    )

    private lateinit var b: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null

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
    private var lastUri: Uri? = null
    private var countdownRunnable: Runnable? = null

    private lateinit var chipEnhance: TextView
    private lateinit var chipNight: TextView
    private lateinit var chipGlare: TextView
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
        updateShutter()
        updateTopState()
        loadLastThumb()

        b.root.doOnLayout {
            fitPreview()
            if (hasCamera()) startCamera()
            else permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
    }

    // ---------------------------------------------------------------- prefs

    private fun loadPrefs() {
        filter = prefs.getInt("filter", 0).coerceIn(0, FILTERS.size - 1)
        enhance = prefs.getBoolean("enhance", true)
        gridOn = prefs.getBoolean("grid", false)
        ratioIdx = prefs.getInt("ratio", 0).coerceIn(0, ratios.size - 1)
        renderer = Renderer.values().getOrElse(prefs.getInt("renderer", 0)) { Renderer.AUTO }
    }

    private fun savePrefs() {
        prefs.edit()
            .putInt("filter", filter).putBoolean("enhance", enhance).putBoolean("grid", gridOn)
            .putInt("ratio", ratioIdx).putInt("renderer", renderer.ordinal).apply()
    }

    private fun hasCamera() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------- UI

    private fun chip(text: String, onClick: () -> Unit): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 13f
        tv.setPadding(dp(14), dp(7), dp(14), dp(7))
        val lp = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
        )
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
        tv.setTextColor(if (on) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        tv.setTypeface(null, android.graphics.Typeface.BOLD)
    }

    private fun buildChips() {
        chipEnhance = chip("Enhance") { enhance = !enhance; refreshLook(); savePrefs() }
        chipNight = chip("Malam") { night = !night; if (night) glare = false; refreshLook() }
        chipGlare = chip("Silau") { glare = !glare; if (glare) night = false; refreshLook() }
        b.chipRow.addView(chipEnhance)
        b.chipRow.addView(chipNight)
        b.chipRow.addView(chipGlare)
        FILTERS.forEachIndexed { i, f ->
            val c = chip(f.name) { filter = i; refreshLook(); savePrefs() }
            filterChips.add(c)
            b.chipRow.addView(c)
        }
        refreshLook()
    }

    private fun curLook() = LookBuilder.build(filter, enhance, night, glare)

    /** Preview memakai filter lewat layer hardware (GPU) — ringan. */
    private fun refreshLook() {
        val paint = Paint()
        paint.colorFilter = ColorMatrixColorFilter(ColorMatrix(curLook().matrix))
        b.preview.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        styleChip(chipEnhance, enhance)
        styleChip(chipNight, night)
        styleChip(chipGlare, glare)
        filterChips.forEachIndexed { i, c -> styleChip(c, i == filter) }
        applyExposure()
    }

    /** Mode Malam/Silau juga menggeser eksposur sensor bila didukung. */
    private fun applyExposure() {
        val cam = camera ?: return
        val st = cam.cameraInfo.exposureState
        if (!st.isExposureCompensationSupported) return
        val r = st.exposureCompensationRange
        val idx = when {
            night -> (r.upper * .6f).roundToInt()
            glare -> (r.lower * .4f).roundToInt()
            else -> 0
        }
        cam.cameraControl.setExposureCompensationIndex(idx.coerceIn(r.lower, r.upper))
    }

    private fun updateTopState() {
        b.btnTorch.setColorFilter(if (torch) 0xFFFFD60A.toInt() else 0xFFFFFFFF.toInt())
        b.btnGrid.setTextColor(if (gridOn) 0xFFFFD60A.toInt() else 0xFFFFFFFF.toInt())
        b.btnTimer.text = if (timer == 0) "TIMER" else "${timer}s"
        b.btnTimer.setTextColor(if (timer > 0) 0xFFFFD60A.toInt() else 0xFFFFFFFF.toInt())
        b.btnRatio.text = ratios[ratioIdx].label
        b.gridView.visibility = if (gridOn) View.VISIBLE else View.GONE
    }

    private fun updateShutter() {
        val dot = GradientDrawable()
        val rec = recording != null
        dot.setColor(if (videoMode) 0xFFFF3B30.toInt() else 0xFFFFFFFF.toInt())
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

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun bindUi() {
        b.btnTorch.setOnClickListener {
            val c = camera ?: return@setOnClickListener
            if (!c.cameraInfo.hasFlashUnit()) { toast("Senter tidak tersedia"); return@setOnClickListener }
            torch = !torch
            c.cameraControl.enableTorch(torch)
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
            if (recording != null) return@setOnClickListener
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
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val c = camera ?: return true
                val z = c.cameraInfo.zoomState.value ?: return true
                c.cameraControl.setZoomRatio((z.zoomRatio * d.scaleFactor).coerceIn(z.minZoomRatio, z.maxZoomRatio))
                return true
            }
        })
        val tap = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean { focusAt(e.x, e.y); return true }
        })
        b.preview.setOnTouchListener { _, ev ->
            scale.onTouchEvent(ev)
            if (!scale.isInProgress) tap.onTouchEvent(ev)
            true
        }
    }

    private fun showSettings() {
        val items = Renderer.values().map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Mesin pemroses foto")
            .setSingleChoiceItems(items, renderer.ordinal) { d, i ->
                renderer = Renderer.values()[i]
                savePrefs()
                toast("Renderer: ${renderer.label}")
                d.dismiss()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun focusAt(x: Float, y: Float) {
        val c = camera ?: return
        val pt = b.preview.meteringPointFactory.createPoint(x, y)
        c.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt).build())
        val ring = b.focusRing
        ring.x = b.preview.x + x - ring.width / 2f
        ring.y = b.preview.y + y - ring.height / 2f
        ring.animate().cancel()
        ring.alpha = 1f
        ring.animate().alpha(0f).setStartDelay(700).setDuration(300).start()
    }

    // ---------------------------------------------------------------- kamera

    /** Ukuran preview = potongan terbesar yang muat di antara bar atas dan panel bawah. */
    private fun fitPreview() {
        val r = ratios[ratioIdx]
        val availW = b.root.width - b.root.paddingLeft - b.root.paddingRight
        val availH = b.bottomPanel.top - b.topBar.bottom
        if (availW <= 0 || availH <= 0) return
        val w = min(availW.toFloat(), availH * r.w / r.h.toFloat())
        val h = w * r.h / r.w
        val lp = b.preview.layoutParams as ConstraintLayout.LayoutParams
        lp.width = w.roundToInt()
        lp.height = h.roundToInt()
        b.preview.layoutParams = lp
    }

    private fun startCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            provider = f.get()
            b.preview.doOnLayout { bindCamera() }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val p = provider ?: return
        p.unbindAll()
        recording = null
        val r = ratios[ratioIdx]
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (!p.hasCamera(selector)) { toast("Kamera tidak tersedia"); front = !front; return }

        val preview = Preview.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy(r.capture, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                    .build()
            ).build()
        preview.setSurfaceProvider(b.preview.surfaceProvider)

        val group = UseCaseGroup.Builder().addUseCase(preview)
        if (videoMode) {
            val rec = Recorder.Builder()
                .setQualitySelector(
                    QualitySelector.fromOrderedList(
                        listOf(Quality.FHD, Quality.HD, Quality.SD),
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                    )
                ).build()
            videoCapture = VideoCapture.withOutput(rec)
            imageCapture = null
            group.addUseCase(videoCapture!!)
        } else {
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy(r.capture, AspectRatioStrategy.FALLBACK_RULE_AUTO))
                        .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                        .build()
                ).build()
            videoCapture = null
            group.addUseCase(imageCapture!!)
        }
        b.preview.viewPort?.let { group.setViewPort(it) }

        try {
            camera = p.bindToLifecycle(this, selector, group.build())
        } catch (e: Exception) {
            toast("Gagal membuka kamera: ${e.message}")
            return
        }
        camera?.cameraInfo?.zoomState?.observe(this) {
            b.zoomLabel.text = String.format(Locale("id"), "%.1f×", it.zoomRatio)
        }
        if (torch) camera?.cameraControl?.enableTorch(true)
        applyExposure()
    }

    private fun setMode(video: Boolean) {
        if (recording != null || busy || videoMode == video) return
        videoMode = video
        updateShutter()
        bindCamera()
    }

    // ------------------------------------------------------- shutter / timer

    private fun onShutter() {
        if (countdownRunnable != null) { cancelCountdown(); return }
        if (videoMode && recording != null) { recording?.stop(); return }
        if (busy) return
        if (timer > 0) startCountdown(timer) { doCapture() } else doCapture()
    }

    private fun doCapture() { if (videoMode) startRecording() else shoot() }

    private fun startCountdown(sec: Int, done: () -> Unit) {
        var n = sec
        b.countdown.visibility = View.VISIBLE
        val r = object : Runnable {
            override fun run() {
                if (n <= 0) { cancelCountdown(); done(); return }
                b.countdown.text = n.toString()
                n--
                main.postDelayed(this, 1000)
            }
        }
        countdownRunnable = r
        r.run()
    }

    private fun cancelCountdown() {
        countdownRunnable?.let { main.removeCallbacks(it) }
        countdownRunnable = null
        b.countdown.visibility = View.GONE
    }

    // ------------------------------------------------------------------ foto

    private fun shoot() {
        val ic = imageCapture ?: return
        busy = true
        b.shutter.alpha = .5f
        b.flashView.alpha = .8f
        b.flashView.animate().alpha(0f).setDuration(160).start()
        val tmp = File(cacheDir, "cap_${System.currentTimeMillis()}.jpg")
        val look = curLook()
        val rd = renderer
        ic.takePicture(
            ImageCapture.OutputFileOptions.Builder(tmp).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(o: ImageCapture.OutputFileResults) {
                    lifecycleScope.launch {
                        val msg = try {
                            withContext(Dispatchers.Default) { processAndSave(tmp, look, rd) }
                        } catch (e: Throwable) {
                            "Gagal memproses: ${e.message}"
                        }
                        tmp.delete()
                        busy = false
                        b.shutter.alpha = 1f
                        toast(msg)
                    }
                }

                override fun onError(e: ImageCaptureException) {
                    busy = false
                    b.shutter.alpha = 1f
                    toast("Gagal mengambil foto: ${e.message}")
                }
            })
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /** Berjalan di thread latar: decode -> putar -> proses (GPU/CPU) -> simpan ke Galeri. */
    private suspend fun processAndSave(f: File, look: Look, rd: Renderer): String {
        val t0 = System.currentTimeMillis()
        val bo = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bo)
        var s = 1
        while (maxOf(bo.outWidth, bo.outHeight) / s > 4096) s *= 2
        var bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
            ?: return "Gagal membaca foto"

        val deg = ExifInterface(f.path).rotationDegrees
        if (deg != 0) {
            val rot = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg.toFloat()) }, true)
            if (rot !== bmp) bmp.recycle()
            bmp = rot
        }

        val res = ImageProcessor.run(bmp, look, rd)
        if (res.bitmap !== bmp) bmp.recycle()

        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "XCAM_${stamp()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/XCAM")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
            ?: return "Gagal menyimpan foto"
        contentResolver.openOutputStream(uri)?.use { res.bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        cv.clear()
        cv.put(MediaStore.Images.Media.IS_PENDING, 0)
        contentResolver.update(uri, cv, null, null)

        val th = Bitmap.createScaledBitmap(res.bitmap, 160, (160f * res.bitmap.height / res.bitmap.width).roundToInt().coerceAtLeast(1), true)
        val (w, h) = res.bitmap.width to res.bitmap.height
        res.bitmap.recycle()
        withContext(Dispatchers.Main) { lastUri = uri; b.thumb.setImageBitmap(th) }
        val sec = (System.currentTimeMillis() - t0) / 1000.0
        return "Tersimpan ${w}×$h · ${res.engine} · ${String.format(Locale.US, "%.1f", sec)} dtk"
    }

    // ----------------------------------------------------------------- video

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        val vc = videoCapture ?: return
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "XCAM_${stamp()}")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/XCAM")
        }
        val opts = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(cv).build()
        var pr = vc.output.prepareRecording(this, opts)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            pr = pr.withAudioEnabled()
        }
        recording = pr.start(ContextCompat.getMainExecutor(this)) { ev ->
            when (ev) {
                is VideoRecordEvent.Start -> {
                    b.recTime.visibility = View.VISIBLE
                    b.recTime.text = "00:00"
                    updateShutter()
                }
                is VideoRecordEvent.Status -> {
                    val s = ev.recordingStats.recordedDurationNanos / 1_000_000_000L
                    b.recTime.text = String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    b.recTime.visibility = View.GONE
                    updateShutter()
                    if (ev.hasError()) toast("Video gagal disimpan")
                    else {
                        toast("Video tersimpan di Movies/XCAM")
                        setThumbFromUri(ev.outputResults.outputUri)
                    }
                }
                else -> Unit
            }
        }
    }

    // ---------------------------------------------------------------- galeri

    private fun setThumbFromUri(uri: Uri) {
        lifecycleScope.launch {
            val bm = withContext(Dispatchers.IO) {
                try { contentResolver.loadThumbnail(uri, Size(192, 192), null) } catch (e: Exception) { null }
            }
            if (bm != null) { lastUri = uri; b.thumb.setImageBitmap(bm) }
        }
    }

    private fun loadLastThumb() {
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                try {
                    contentResolver.query(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.Images.Media._ID),
                        "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
                        arrayOf("Pictures/XCAM%"),
                        "${MediaStore.Images.Media.DATE_ADDED} DESC"
                    )?.use { c ->
                        if (c.moveToFirst()) ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0)) else null
                    }
                } catch (e: Exception) { null }
            }
            if (uri != null) setThumbFromUri(uri)
        }
    }

    private fun openLast() {
        val u = lastUri ?: run { toast("Belum ada foto"); return }
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(u, contentResolver.getType(u) ?: "image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) { toast("Tidak ada aplikasi galeri") }
    }

    override fun onDestroy() {
        cancelCountdown()
        super.onDestroy()
    }
}
