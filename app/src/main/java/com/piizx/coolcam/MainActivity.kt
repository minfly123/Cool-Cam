package com.piizx.coolcam

import android.Manifest
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaMuxer
import android.media.MediaFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import com.piizx.coolcam.databinding.ActivityMainBinding
import com.piizx.coolcam.gallery.CoolCamGalleryActivity
import com.piizx.coolcam.ui.InfoDialogFragment
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private enum class CamMode(val label: String) {
        TIME_LAPSE("TIME-LAPSE"), SLO_MO("SLO-MO"), CINEMATIC("CINEMATIC"),
        VIDEO("VIDEO"), PHOTO("FOTO"), PORTRAIT("POTRET"), PRO("PRO"), FILTERS("FILTER")
    }

    private lateinit var binding: ActivityMainBinding
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var livePhotoRecording: Recording? = null
    private var liveSegmentFile: File? = null
    private var liveSegmentStartNanos = 0L
    private var livePreRollWanted = false
    private var pendingLiveBaseName: String? = null
    private var pendingLiveShutterUs = 0L
    private var pendingLivePhotoUri: Uri? = null
    private var pendingLiveClipFile: File? = null
    private var liveRotationRunnable: Runnable? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var currentMode = CamMode.PHOTO
    private var currentZoom = 1.0f
    private var zoomAnimator: ValueAnimator? = null
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var livePhotoEnabled = true
    private var gridEnabled = false
    private var levelEnabled = false
    private var timerSeconds = 0
    private var aspectIndex = 0
    private var qualityCapture = true
    private var exposureIndex = 0
    private val aspectLabels = arrayOf("4:3", "16:9", "1:1")
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var scaleDetector: ScaleGestureDetector
    private lateinit var sensorManager: SensorManager
    private var rotationSensor: Sensor? = null
    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private val levelSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!levelEnabled || event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            SensorManager.getOrientation(rotationMatrix, orientationAngles)
            binding.cameraGuides.rollDegrees = Math.toDegrees(orientationAngles[2].toDouble()).toFloat()
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val camOk = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (camOk) startCamera()
        else Toast.makeText(this, "Izin kamera diperlukan untuk Cool-Cam", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        setupGestures()
        setupUiActions()
        renderMode()
        ensurePermissionsAndStart()
        updateLivePhotoButton()
        updateToolLabels()
    }

    private fun setupGestures() {
        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val state = camera?.cameraInfo?.zoomState?.value ?: return false
                val target = (currentZoom * detector.scaleFactor).coerceIn(state.minZoomRatio, state.maxZoomRatio)
                currentZoom = target
                camera?.cameraControl?.setZoomRatio(target)
                binding.tvZoomReadout.text = String.format(Locale.US, "%.1fx", target)
                syncZoomSlider(target)
                return true
            }
        })
        binding.previewView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            true
        }
    }

    private fun setupUiActions() {
        fun applyIcon(view: android.widget.TextView, iconRes: Int, label: String) {
            view.text = label
            view.textSize = 8.5f
            view.gravity = android.view.Gravity.CENTER
            view.compoundDrawablePadding = 1
            view.setCompoundDrawablesWithIntrinsicBounds(null, getDrawable(iconRes), null, null)
        }
        applyIcon(binding.btnFlash, R.drawable.ic_flash, "FLASH")
        applyIcon(binding.btnLivePhoto, R.drawable.ic_live, "LIVE")
        applyIcon(binding.btnAspect, R.drawable.ic_crop, "4:3")
        applyIcon(binding.btnGlass, R.drawable.ic_filter, "FILTER")
        applyIcon(binding.btnTools, R.drawable.ic_filter, "TOOLS")
        applyIcon(binding.btnOpenGallery, R.drawable.ic_gallery, "")
        applyIcon(binding.btnSwitchLens, R.drawable.ic_switch, "")
        binding.btnInfo.setOnClickListener {
            InfoDialogFragment().show(supportFragmentManager, "InfoDialog")
        }
        binding.btnOpenGallery.setOnClickListener {
            startActivity(Intent(this, CoolCamGalleryActivity::class.java))
        }
        binding.btnTools.setOnClickListener { showToolsPanel() }
        binding.btnFlash.setOnClickListener {
            flashMode = when (flashMode) {
                ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
                ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
                else -> ImageCapture.FLASH_MODE_OFF
            }
            imageCapture?.flashMode = flashMode
            binding.btnFlash.text = when (flashMode) {
                ImageCapture.FLASH_MODE_ON -> "⚡ ON"
                ImageCapture.FLASH_MODE_AUTO -> "⚡ AUTO"
                else -> "⚡ OFF"
            }
        }
        binding.btnLivePhoto.setOnClickListener {
            livePhotoEnabled = !livePhotoEnabled
            updateLivePhotoButton()
            refreshLivePreRoll()
        }
        binding.btnZoom05.setOnClickListener { animateZoomTo(0.6f) }
        binding.btnZoom1.setOnClickListener { animateZoomTo(1.0f) }
        binding.btnZoom2.setOnClickListener { animateZoomTo(2.0f) }
        binding.zoomSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val state = camera?.cameraInfo?.zoomState?.value ?: return
                val fraction = progress / 1000f
                val ratio = state.minZoomRatio *
                    Math.pow((state.maxZoomRatio / state.minZoomRatio).toDouble(), fraction.toDouble()).toFloat()
                zoomAnimator?.cancel()
                currentZoom = ratio
                camera?.cameraControl?.setZoomRatio(ratio)
                binding.tvZoomReadout.text = String.format(Locale.US, "%.1fx", ratio)
            }
            override fun onStartTrackingTouch(bar: SeekBar?) { zoomAnimator?.cancel() }
            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
        })
        binding.btnSwitchLens.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            startCamera()
        }
        binding.btnShutter.setOnClickListener {
            if (isVideoMode()) toggleVideoRecording() else takePhoto()
        }
        binding.modeTimeLapse.setOnClickListener { selectMode(CamMode.TIME_LAPSE) }
        binding.modeSlowMo.setOnClickListener { selectMode(CamMode.SLO_MO) }
        binding.modeCinematic.setOnClickListener { selectMode(CamMode.CINEMATIC) }
        binding.modeVideo.setOnClickListener { selectMode(CamMode.VIDEO) }
        binding.modePhoto.setOnClickListener { selectMode(CamMode.PHOTO) }
        binding.modePortrait.setOnClickListener { selectMode(CamMode.PORTRAIT) }
        binding.modePro.setOnClickListener { selectMode(CamMode.PRO) }
        binding.modeFilters.setOnClickListener { selectMode(CamMode.FILTERS) }
        binding.btnTimer.setOnClickListener {
            timerSeconds = when (timerSeconds) { 0 -> 3; 3 -> 10; else -> 0 }
            updateToolLabels()
            Toast.makeText(this, if (timerSeconds == 0) "Timer mati" else "Timer ${timerSeconds} detik", Toast.LENGTH_SHORT).show()
        }
        binding.btnAspect.setOnClickListener {
            aspectIndex = (aspectIndex + 1) % aspectLabels.size
            updateToolLabels()
            Toast.makeText(this, "Rasio ${aspectLabels[aspectIndex]} dipilih (framing preview)", Toast.LENGTH_SHORT).show()
        }
        binding.btnExposure.setOnClickListener { showExposurePanel() }
        binding.btnGrid.setOnClickListener {
            gridEnabled = !gridEnabled
            binding.cameraGuides.gridEnabled = gridEnabled
            updateToolLabels()
        }
        binding.btnLevel.setOnClickListener {
            levelEnabled = !levelEnabled
            binding.cameraGuides.levelEnabled = levelEnabled
            updateToolLabels()
        }
        binding.btnQuality.setOnClickListener {
            if (activeRecording != null) {
                Toast.makeText(this, "Hentikan rekaman sebelum mengubah kualitas", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            qualityCapture = !qualityCapture
            updateToolLabels()
            if (camera != null) startCamera()
            Toast.makeText(this, if (qualityCapture) "Mode kualitas tinggi aktif" else "Mode respons cepat aktif", Toast.LENGTH_SHORT).show()
        }
        binding.btnGlass.setOnClickListener { showGlassOptions() }
        binding.btnStabilization.setOnClickListener {
            Toast.makeText(this, "Stabilisasi mengikuti dukungan perangkat dan CameraX. Pengaturan lanjutan menyusul.", Toast.LENGTH_LONG).show()
        }
        binding.btnWatermark.setOnClickListener {
            Toast.makeText(this, "Watermark Studio akan ditambahkan pada tahap editor foto.", Toast.LENGTH_LONG).show()
        }
        binding.btnAbout.setOnClickListener {
            InfoDialogFragment().show(supportFragmentManager, "InfoDialog")
        }
    }

    private fun selectMode(mode: CamMode) {
        if (activeRecording != null) {
            Toast.makeText(this, "Hentikan rekaman terlebih dahulu", Toast.LENGTH_SHORT).show()
            return
        }
        currentMode = mode
        renderMode()
        refreshLivePreRoll()
        when (mode) {
            CamMode.CINEMATIC -> Toast.makeText(this, "Cinematic: efek depth real-time masih dalam pengembangan.", Toast.LENGTH_LONG).show()
            CamMode.SLO_MO -> Toast.makeText(this, "Slow Motion memakai kualitas video tertinggi yang didukung perangkat; FPS khusus menyusul.", Toast.LENGTH_LONG).show()
            CamMode.TIME_LAPSE -> Toast.makeText(this, "Time-Lapse: interval otomatis akan ditambahkan pada tahap berikutnya.", Toast.LENGTH_LONG).show()
            CamMode.FILTERS -> Toast.makeText(this, "Filter live dan color grading sedang disiapkan.", Toast.LENGTH_LONG).show()
            else -> Unit
        }
    }

    private fun renderMode() {
        val views = mapOf(
            CamMode.TIME_LAPSE to binding.modeTimeLapse,
            CamMode.SLO_MO to binding.modeSlowMo,
            CamMode.CINEMATIC to binding.modeCinematic,
            CamMode.VIDEO to binding.modeVideo,
            CamMode.PHOTO to binding.modePhoto,
            CamMode.PORTRAIT to binding.modePortrait,
            CamMode.PRO to binding.modePro,
            CamMode.FILTERS to binding.modeFilters
        )
        val active = ContextCompat.getColor(this, R.color.ios_blue)
        val idle = android.graphics.Color.WHITE
        views.forEach { (mode, view) ->
            view.setTextColor(if (mode == currentMode) active else idle)
            view.alpha = if (mode == currentMode) 1f else 0.78f
            view.textSize = if (mode == currentMode) 12f else 11f
        }
        binding.btnLivePhoto.visibility = if (currentMode == CamMode.PHOTO) View.VISIBLE else View.GONE
        binding.btnShutter.contentDescription = if (isVideoMode()) "Mulai atau hentikan rekaman video" else "Ambil foto"
        binding.tvAppBrand.text = "COOL-CAM  •  ${currentMode.label}"
    }

    private fun isVideoMode() = currentMode == CamMode.VIDEO ||
        currentMode == CamMode.SLO_MO || currentMode == CamMode.TIME_LAPSE || currentMode == CamMode.CINEMATIC

    private fun updateLivePhotoButton() {
        binding.btnLivePhoto.text = if (livePhotoEnabled) "LIVE" else "OFF"
        binding.btnLivePhoto.alpha = if (livePhotoEnabled) 1f else 0.62f
    }

    private fun updateToolLabels() {
        binding.btnTimer.text = if (timerSeconds == 0) "TIMER OFF" else "TIMER ${timerSeconds}s"
        binding.btnAspect.text = aspectLabels[aspectIndex]
        binding.btnGrid.alpha = if (gridEnabled) 1f else 0.65f
        binding.btnLevel.alpha = if (levelEnabled) 1f else 0.65f
        binding.btnQuality.text = if (qualityCapture) "HDR" else "HDR OFF"
    }

    private fun showToolsPanel() {
        val labels = arrayOf(
            "FLASH", "LIVE", "RASIO",
            "HDR", "EKSPOSUR", "PANDUAN",
            "TIMER", "FILTER", "GLASS",
            "ALAT", "WATERMARK", "TENTANG"
        )
        val iconResources = intArrayOf(
            R.drawable.ic_flash, R.drawable.ic_live, R.drawable.ic_crop,
            R.drawable.ic_tune, R.drawable.ic_exposure, R.drawable.ic_grid,
            R.drawable.ic_timer, R.drawable.ic_filter, R.drawable.ic_filter,
            R.drawable.ic_tune, R.drawable.ic_watermark, R.drawable.ic_info
        )
        val actions = arrayOf<() -> Unit>(
            { binding.btnFlash.performClick() },
            { binding.btnLivePhoto.performClick() },
            { binding.btnAspect.performClick() },
            { binding.btnQuality.performClick() },
            { showExposurePanel() },
            {
                gridEnabled = !gridEnabled
                binding.cameraGuides.gridEnabled = gridEnabled
                updateToolLabels()
            },
            { binding.btnTimer.performClick() },
            { selectMode(CamMode.FILTERS) },
            { showGlassOptions() },
            { binding.btnStabilization.performClick() },
            { binding.btnWatermark.performClick() },
            { binding.btnAbout.performClick() }
        )

        val grid = android.widget.GridLayout(this).apply {
            columnCount = 3
            setPadding(12, 18, 12, 18)
        }
        val dialog = AlertDialog.Builder(this)
            .setView(grid)
            .setNegativeButton("TUTUP", null)
            .create()

        labels.forEachIndexed { index, label ->
            val tile = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                setPadding(4, 8, 4, 8)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog.dismiss()
                    actions[index]()
                }
            }
            val icon = android.widget.ImageView(this).apply {
                setImageResource(iconResources[index])
                scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                setPadding(15, 15, 15, 15)
                background = getDrawable(R.drawable.bg_glass_pill)
                elevation = 1f
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    (56 * resources.displayMetrics.density).toInt(),
                    (56 * resources.displayMetrics.density).toInt()
                )
            }
            val caption = android.widget.TextView(this).apply {
                text = label
                textSize = 10f
                setTextColor(android.graphics.Color.WHITE)
                gravity = android.view.Gravity.CENTER
                setPadding(0, 8, 0, 2)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            tile.addView(icon)
            tile.addView(caption)
            val params = android.widget.GridLayout.LayoutParams().apply {
                width = 0
                height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = android.widget.GridLayout.spec(index % 3, 1f)
                rowSpec = android.widget.GridLayout.spec(index / 3)
                setMargins(3, 5, 3, 5)
            }
            grid.addView(tile, params)
        }

        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawableResource(R.drawable.bg_tools_dialog)
            dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.92f).toInt(),
                android.view.WindowManager.LayoutParams.WRAP_CONTENT
            )
            dialog.window?.setGravity(android.view.Gravity.CENTER)
        }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(R.drawable.bg_tools_dialog)
    }

    private fun showGlassOptions() {
        val choices = arrayOf("Liquid Glass", "Soft Blur", "Minimal")
        AlertDialog.Builder(this)
            .setTitle("Glass Style")
            .setSingleChoiceItems(choices, 0) { dialog, which ->
                val alpha = when (which) { 0 -> 0.92f; 1 -> 0.78f; else -> 0.58f }
                binding.topGlassBar.alpha = alpha
                binding.bottomGlassDock.alpha = alpha
                binding.zoomPill.alpha = alpha
                dialog.dismiss()
            }
            .setNegativeButton("BATAL", null)
            .show()
    }

    private fun showExposurePanel() {
        val maxIndex = camera?.cameraInfo?.exposureState?.exposureCompensationRange?.upper ?: 4
        val minIndex = camera?.cameraInfo?.exposureState?.exposureCompensationRange?.lower ?: -4
        val seek = SeekBar(this).apply {
            max = (maxIndex - minIndex).coerceAtLeast(1)
            progress = (exposureIndex - minIndex).coerceIn(0, max)
        }
        val wrapper = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(24, 12, 24, 8)
            addView(android.widget.TextView(this@MainActivity).apply {
                text = "Kompensasi exposure: ${exposureIndex}"
                setTextColor(android.graphics.Color.WHITE)
                textSize = 14f
            })
            addView(seek)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                exposureIndex = (minIndex + progress).coerceIn(minIndex, maxIndex)
                camera?.cameraControl?.setExposureCompensationIndex(exposureIndex)
                (wrapper.getChildAt(0) as android.widget.TextView).text = "Kompensasi exposure: ${exposureIndex}"
            }
            override fun onStartTrackingTouch(bar: SeekBar?) = Unit
            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
        })
        AlertDialog.Builder(this).setTitle("EXPOSURE").setView(wrapper).setPositiveButton("SELESAI", null).show()
    }

    private fun animateZoomTo(targetZoom: Float) {
        val state = camera?.cameraInfo?.zoomState?.value ?: return
        val target = targetZoom.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        zoomAnimator?.cancel()
        zoomAnimator = ValueAnimator.ofFloat(currentZoom, target).apply {
            duration = 300L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                currentZoom = it.animatedValue as Float
                camera?.cameraControl?.setZoomRatio(currentZoom)
                binding.tvZoomReadout.text = String.format(Locale.US, "%.1fx", currentZoom)
                syncZoomSlider(currentZoom)
            }
            start()
        }
    }

    private fun syncZoomSlider(zoom: Float) {
        val state = camera?.cameraInfo?.zoomState?.value ?: return
        val range = (state.maxZoomRatio / state.minZoomRatio).coerceAtLeast(1.0001f)
        val fraction = (kotlin.math.ln((zoom / state.minZoomRatio).coerceAtLeast(1f)) /
            kotlin.math.ln(range)).coerceIn(0f, 1f)
        binding.zoomSlider.progress = (fraction * 1000f).toInt()
    }

    private fun ensurePermissionsAndStart() {
        val needed = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.READ_MEDIA_IMAGES)
            needed.add(Manifest.permission.READ_MEDIA_VIDEO)
        } else needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        val missing = needed.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) startCamera() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.surfaceProvider = binding.previewView.surfaceProvider }
            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            try {
                provider.unbindAll()
                imageCapture = ImageCapture.Builder()
                    .setFlashMode(flashMode)
                    .setCaptureMode(if (qualityCapture) ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                val recorder = Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.HIGHEST)).build()
                videoCapture = VideoCapture.withOutput(recorder)
                camera = provider.bindToLifecycle(this, selector, preview, imageCapture, videoCapture)
                refreshLivePreRoll()
                val state = camera?.cameraInfo?.zoomState?.value
                if (state != null) {
                    currentZoom = currentZoom.coerceIn(state.minZoomRatio, state.maxZoomRatio)
                    camera?.cameraControl?.setZoomRatio(currentZoom)
                    binding.tvZoomReadout.text = String.format(Locale.US, "%.1fx", currentZoom)
                    syncZoomSlider(currentZoom)
                }
                camera?.cameraControl?.setExposureCompensationIndex(exposureIndex)
            } catch (e: Exception) {
                Toast.makeText(this, "Kamera tidak mendukung kombinasi fitur ini: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun mediaName(prefix: String) =
        prefix + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val doCapture = {
            val shutterNanos = SystemClock.elapsedRealtimeNanos()
            val isLiveCapture = livePhotoEnabled && livePhotoRecording != null && liveSegmentStartNanos > 0L
            val name = mediaName("CoolCam_") + if (isLiveCapture) "MP" else ""
            if (isLiveCapture) {
                pendingLiveBaseName = name
                pendingLivePhotoUri = null
                pendingLiveClipFile = null
                pendingLiveShutterUs = ((shutterNanos - liveSegmentStartNanos).coerceAtLeast(0L)) / 1000L
                liveRotationRunnable?.let { handler.removeCallbacks(it) }
                handler.postDelayed({ livePhotoRecording?.stop() }, 1500L)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CoolCam")
            }
            val output = ImageCapture.OutputFileOptions.Builder(
                contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
            ).build()
            capture.takePicture(output, ContextCompat.getMainExecutor(this),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                        if (pendingLiveBaseName == name) {
                            pendingLivePhotoUri = result.savedUri
                            completePendingMotionPhoto(name)
                        } else {
                            Toast.makeText(this@MainActivity, "Foto tersimpan di Pictures/CoolCam", Toast.LENGTH_SHORT).show()
                        }
                    }
                    override fun onError(error: ImageCaptureException) {
                        if (pendingLiveBaseName == name) {
                            pendingLiveBaseName = null
                            pendingLivePhotoUri = null
                            pendingLiveClipFile?.delete()
                            pendingLiveClipFile = null
                            livePhotoRecording?.stop()
                        }
                        Toast.makeText(this@MainActivity, "Gagal mengambil foto: ${error.message}", Toast.LENGTH_SHORT).show()
                    }
                })
        }
        if (timerSeconds > 0) {
            binding.tvCountdown.visibility = View.VISIBLE
            var remaining = timerSeconds
            val tick = object : Runnable {
                override fun run() {
                    binding.tvCountdown.text = remaining.toString()
                    if (remaining <= 0) {
                        binding.tvCountdown.visibility = View.GONE
                        doCapture()
                    } else {
                        remaining--
                        handler.postDelayed(this, 1000L)
                    }
                }
            }
            handler.post(tick)
        } else doCapture()
    }

    private fun refreshLivePreRoll() {
        val shouldRun = livePhotoEnabled && currentMode == CamMode.PHOTO && videoCapture != null && activeRecording == null
        if (!shouldRun) {
            livePreRollWanted = false
            liveRotationRunnable?.let { handler.removeCallbacks(it) }
            if (pendingLiveBaseName == null) livePhotoRecording?.stop()
            return
        }
        livePreRollWanted = true
        if (livePhotoRecording == null) startLivePreRollSegment()
    }

    private fun startLivePreRollSegment() {
        if (!livePreRollWanted || livePhotoRecording != null || pendingLiveBaseName != null) return
        val capture = videoCapture ?: return
        val file = File(cacheDir, "live_preroll_${SystemClock.elapsedRealtime()}.mp4")
        liveSegmentFile = file
        liveSegmentStartNanos = SystemClock.elapsedRealtimeNanos()
        val output = FileOutputOptions.Builder(file).build()
        livePhotoRecording = capture.output.prepareRecording(this, output)
            .start(ContextCompat.getMainExecutor(this)) { event ->
                if (event is VideoRecordEvent.Finalize) {
                    livePhotoRecording = null
                    val source = liveSegmentFile
                    liveSegmentFile = null
                    val baseName = pendingLiveBaseName
                    if (baseName != null && source != null) {
                        val shutterUs = pendingLiveShutterUs
                        Thread {
                            val clip = trimLiveClipToFile(source, baseName, shutterUs)
                            runOnUiThread {
                                if (clip != null && pendingLiveBaseName == baseName) {
                                    pendingLiveClipFile = clip
                                    completePendingMotionPhoto(baseName)
                                } else {
                                    clip?.delete()
                                    if (pendingLiveBaseName == baseName) {
                                        pendingLiveBaseName = null
                                        pendingLivePhotoUri = null
                                        pendingLiveClipFile = null
                                        Toast.makeText(this, "Motion Photo gagal diproses", Toast.LENGTH_SHORT).show()
                                    }
                                }
                                if (livePreRollWanted) handler.postDelayed({ startLivePreRollSegment() }, 250L)
                            }
                        }.start()
                    } else {
                        source?.delete()
                        if (livePreRollWanted) handler.postDelayed({ startLivePreRollSegment() }, 250L)
                    }
                }
            }
        liveRotationRunnable = Runnable {
            if (pendingLiveBaseName == null) livePhotoRecording?.stop()
        }
        handler.postDelayed(liveRotationRunnable!!, 9000L)
    }

    private fun completePendingMotionPhoto(baseName: String) {
        val photoUri = pendingLivePhotoUri ?: return
        val clipFile = pendingLiveClipFile ?: return
        if (pendingLiveBaseName != baseName) return

        pendingLiveBaseName = null
        pendingLivePhotoUri = null
        pendingLiveClipFile = null

        Thread {
            val success = embedMotionPhoto(photoUri, clipFile, baseName)
            clipFile.delete()
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (success) "Motion Photo tersimpan sebagai satu foto" else "Motion Photo gagal digabung",
                    Toast.LENGTH_LONG
                ).show()
            }
        }.start()
    }

    private fun trimLiveClipToFile(source: File, baseName: String, shutterUs: Long): File? {
        val trimmed = File(cacheDir, "${baseName}_motion.mp4")
        var extractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        return try {
            val mediaExtractor = MediaExtractor()
            extractor = mediaExtractor
            mediaExtractor.setDataSource(source.absolutePath)
            val videoTrack = (0 until mediaExtractor.trackCount).firstOrNull {
                mediaExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return null
            val format = mediaExtractor.getTrackFormat(videoTrack)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else Long.MAX_VALUE
            val startUs = (shutterUs - 1_500_000L).coerceAtLeast(0L)
            val endUs = (shutterUs + 1_500_000L).coerceAtMost(durationUs)
            mediaExtractor.selectTrack(videoTrack)
            mediaExtractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            muxer = MediaMuxer(trimmed.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outputTrack = muxer.addTrack(format)
            muxer.start()
            val buffer = ByteBuffer.allocate(2 * 1024 * 1024)
            val info = android.media.MediaCodec.BufferInfo()
            var firstPts = -1L
            var written = 0
            while (true) {
                buffer.clear()
                val size = mediaExtractor.readSampleData(buffer, 0)
                if (size < 0) break
                val pts = mediaExtractor.sampleTime
                if (pts > endUs) break
                if (pts >= startUs || firstPts < 0L) {
                    if (firstPts < 0L) firstPts = pts
                    info.set(0, size, (pts - firstPts).coerceAtLeast(0L), mediaExtractor.sampleFlags)
                    muxer.writeSampleData(outputTrack, buffer, info)
                    written++
                }
                if (!mediaExtractor.advance()) break
            }
            muxer.stop()
            muxer.release()
            muxer = null
            mediaExtractor.release()
            extractor = null
            if (written == 0 || !trimmed.exists() || trimmed.length() == 0L) null else trimmed
        } catch (_: Exception) {
            trimmed.delete()
            null
        } finally {
            try { muxer?.release() } catch (_: Exception) { }
            try { extractor?.release() } catch (_: Exception) { }
            source.delete()
        }
    }

    private fun embedMotionPhoto(photoUri: Uri, motionFile: File, baseName: String): Boolean {
        val original = File(cacheDir, "${baseName}_still.jpg")
        val combined = File(cacheDir, "${baseName}_motion_photo.jpg")
        return try {
            contentResolver.openInputStream(photoUri)?.use { input ->
                FileOutputStream(original).use { output -> input.copyTo(output) }
            } ?: return false

            val xmp = """<?xpacket begin="﻿" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
   xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
   xmlns:Container="http://ns.google.com/photos/1.0/container/"
   xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
   GCamera:MotionPhoto="1"
   GCamera:MotionPhotoVersion="1"
   GCamera:MicroVideo="1"
   GCamera:MicroVideoVersion="1"
   GCamera:MicroVideoOffset="${motionFile.length()}"
   GCamera:MicroVideoPresentationTimestampUs="-1">
   <Container:Directory>
    <rdf:Seq>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
     </rdf:li>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${motionFile.length()}"/>
     </rdf:li>
    </rdf:Seq>
   </Container:Directory>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""
            val xmpPayload = ("http://ns.adobe.com/xap/1.0/\u0000" + xmp).toByteArray(Charsets.UTF_8)
            val segmentLength = xmpPayload.size + 2
            if (segmentLength > 65535) return false

            FileOutputStream(combined).use { out ->
                FileInputStream(original).use { photo ->
                    val soi = ByteArray(2)
                    if (photo.read(soi) != 2 || soi[0] != 0xFF.toByte() || soi[1] != 0xD8.toByte()) {
                        return false
                    }
                    out.write(soi)
                    out.write(0xFF)
                    out.write(0xE1)
                    out.write((segmentLength shr 8) and 0xFF)
                    out.write(segmentLength and 0xFF)
                    out.write(xmpPayload)
                    photo.copyTo(out)
                }
                FileInputStream(motionFile).use { it.copyTo(out) }
            }

            contentResolver.openOutputStream(photoUri, "wt")?.use { output ->
                FileInputStream(combined).use { it.copyTo(output) }
            } ?: return false
            true
        } catch (_: Exception) {
            false
        } finally {
            original.delete()
            combined.delete()
        }
    }

    private fun toggleVideoRecording() {
        if (activeRecording != null) {
            activeRecording?.stop()
            activeRecording = null
            return
        }
        if (livePhotoRecording != null) {
            livePreRollWanted = false
            liveRotationRunnable?.let { handler.removeCallbacks(it) }
            livePhotoRecording?.stop()
            handler.postDelayed({ toggleVideoRecording() }, 300L)
            return
        }
        val capture = videoCapture ?: return
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, mediaName("CoolCamVid_"))
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/CoolCam")
        }
        val output = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values).build()
        livePreRollWanted = false
        activeRecording = capture.output.prepareRecording(this, output)
            .start(ContextCompat.getMainExecutor(this)) { event ->
                if (event is VideoRecordEvent.Finalize) {
                    activeRecording = null
                    if (event.hasError()) Toast.makeText(this, "Rekaman gagal: ${event.error}", Toast.LENGTH_SHORT).show()
                    else Toast.makeText(this, "Video tersimpan", Toast.LENGTH_SHORT).show()
                    refreshLivePreRoll()
                }
            }
    }

    override fun onResume() {
        super.onResume()
        rotationSensor?.let {
            sensorManager.registerListener(levelSensorListener, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        sensorManager.unregisterListener(levelSensorListener)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        zoomAnimator?.cancel()
        livePreRollWanted = false
        livePhotoRecording?.stop()
        activeRecording?.stop()
        super.onDestroy()
    }
}
