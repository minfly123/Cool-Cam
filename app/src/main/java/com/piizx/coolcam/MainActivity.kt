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
                return true
            }
        })
        binding.previewView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            true
        }
    }

    private fun setupUiActions() {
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
        }
        binding.btnZoom05.setOnClickListener { animateZoomTo(0.6f) }
        binding.btnZoom1.setOnClickListener { animateZoomTo(1.0f) }
        binding.btnZoom2.setOnClickListener { animateZoomTo(2.0f) }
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
        binding.btnLivePhoto.text = if (livePhotoEnabled) "● LIVE PHOTO" else "LIVE OFF"
        binding.btnLivePhoto.alpha = if (livePhotoEnabled) 1f else 0.62f
    }

    private fun updateToolLabels() {
        binding.btnTimer.text = if (timerSeconds == 0) "TIMER OFF" else "TIMER ${timerSeconds}s"
        binding.btnAspect.text = aspectLabels[aspectIndex]
        binding.btnGrid.alpha = if (gridEnabled) 1f else 0.65f
        binding.btnLevel.alpha = if (levelEnabled) 1f else 0.65f
        binding.btnQuality.text = if (qualityCapture) "QUALITY +" else "QUICK"
    }

    private fun showToolsPanel() {
        val labels = arrayOf(
            "FLASH  •  Lampu kilat",
            "LIVE PHOTO  •  Foto bergerak",
            "STABILIZATION  •  Stabilisasi video",
            "ASPECT  •  Rasio bingkai",
            "HDR / QUALITY  •  Prioritas kualitas",
            "EXPOSURE  •  Kompensasi cahaya",
            "GRID  •  Panduan komposisi",
            "TIMER  •  3 atau 10 detik",
            "LEVEL  •  Garis horizon",
            "GLASS  •  Gaya antarmuka",
            "WATERMARK  •  Identitas foto",
            "ABOUT  •  Tentang Cool-Cam"
        )
        val actions = arrayOf(
            { binding.btnFlash.performClick() },
            { binding.btnLivePhoto.performClick() },
            { binding.btnStabilization.performClick() },
            { binding.btnAspect.performClick() },
            { binding.btnQuality.performClick() },
            { showExposurePanel() },
            { binding.btnGrid.performClick() },
            { binding.btnTimer.performClick() },
            { binding.btnLevel.performClick() },
            { showGlassOptions() },
            { binding.btnWatermark.performClick() },
            { binding.btnAbout.performClick() }
        )
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(22, 10, 22, 10)
        }
        val dialog = AlertDialog.Builder(this).setTitle("COOL-CAM TOOLS").setView(container).setNegativeButton("TUTUP", null).create()
        labels.forEachIndexed { index, label ->
            val button = android.widget.TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(android.graphics.Color.WHITE)
                setPadding(16, 15, 16, 15)
                background = getDrawable(R.drawable.bg_glass_pill)
                isClickable = true
                isFocusable = true
                setOnClickListener { dialog.dismiss(); actions[index]() }
            }
            val params = android.widget.LinearLayout.LayoutParams(-1, -2)
            params.bottomMargin = 8
            container.addView(button, params)
        }
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawableResource(R.drawable.bg_tools_dialog)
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
            }
            start()
        }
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
                val state = camera?.cameraInfo?.zoomState?.value
                if (state != null) {
                    currentZoom = currentZoom.coerceIn(state.minZoomRatio, state.maxZoomRatio)
                    camera?.cameraControl?.setZoomRatio(currentZoom)
                    binding.tvZoomReadout.text = String.format(Locale.US, "%.1fx", currentZoom)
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
            val name = mediaName("CoolCam_")
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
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
                        Toast.makeText(this@MainActivity, "Foto tersimpan di Pictures/CoolCam", Toast.LENGTH_SHORT).show()
                        if (livePhotoEnabled) startMotionClip()
                    }
                    override fun onError(error: ImageCaptureException) {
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

    // Beta implementation: a short motion clip is saved beside each still image.
    // A true pre/post-shutter Live Photo container and gallery playback are planned separately.
    private fun startMotionClip() {
        val capture = videoCapture ?: return
        if (activeRecording != null) return
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, mediaName("CoolCam_Live_"))
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/CoolCam")
        }
        val output = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values).build()
        activeRecording = capture.output.prepareRecording(this, output)
            .start(ContextCompat.getMainExecutor(this)) { event ->
                if (event is VideoRecordEvent.Finalize) {
                    activeRecording = null
                    if (event.hasError()) Toast.makeText(this, "Klip gerak gagal disimpan", Toast.LENGTH_SHORT).show()
                }
            }
        handler.postDelayed({ activeRecording?.stop() }, 2500L)
    }

    private fun toggleVideoRecording() {
        if (activeRecording != null) {
            activeRecording?.stop()
            activeRecording = null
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
        activeRecording = capture.output.prepareRecording(this, output)
            .start(ContextCompat.getMainExecutor(this)) { event ->
                if (event is VideoRecordEvent.Finalize) {
                    activeRecording = null
                    if (event.hasError()) Toast.makeText(this, "Rekaman gagal: ${event.error}", Toast.LENGTH_SHORT).show()
                    else Toast.makeText(this, "Video tersimpan", Toast.LENGTH_SHORT).show()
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
        activeRecording?.stop()
        super.onDestroy()
    }
}
