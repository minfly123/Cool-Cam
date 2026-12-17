package com.piizx.coolcam

import android.Manifest
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.animation.DecelerateInterpolator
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

    private enum class CamMode { PHOTO, VIDEO, PORTRAIT }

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
    private val handler = Handler(Looper.getMainLooper())

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val camOk = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (camOk) startCamera()
        else Toast.makeText(this, "Izin kamera diperlukan untuk Cool Cam", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupUiActions()
        ensurePermissionsAndStart()
        updateLivePhotoButton()
    }

    private fun setupUiActions() {
        binding.btnInfo.setOnClickListener {
            InfoDialogFragment().show(supportFragmentManager, "InfoDialog")
        }
        binding.btnOpenGallery.setOnClickListener {
            startActivity(Intent(this, CoolCamGalleryActivity::class.java))
        }
        binding.btnFlash.setOnClickListener {
            flashMode = when (flashMode) {
                ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
                ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
                else -> ImageCapture.FLASH_MODE_OFF
            }
            imageCapture?.flashMode = flashMode
            binding.btnFlash.text = when (flashMode) {
                ImageCapture.FLASH_MODE_ON -> "FLASH ON"
                ImageCapture.FLASH_MODE_AUTO -> "FLASH AUTO"
                else -> "FLASH OFF"
            }
        }
        binding.btnLivePhoto.setOnClickListener {
            livePhotoEnabled = !livePhotoEnabled
            updateLivePhotoButton()
            Toast.makeText(this, if (livePhotoEnabled) "Live Photo aktif" else "Live Photo nonaktif", Toast.LENGTH_SHORT).show()
        }
        binding.btnZoom05.setOnClickListener { animateZoomTo(0.5f) }
        binding.btnZoom1.setOnClickListener { animateZoomTo(1.0f) }
        binding.btnZoom2.setOnClickListener { animateZoomTo(2.0f) }
        binding.btnModePhoto.setOnClickListener { switchMode(CamMode.PHOTO) }
        binding.btnModeVideo.setOnClickListener { switchMode(CamMode.VIDEO) }
        binding.btnModePortrait.setOnClickListener { switchMode(CamMode.PORTRAIT) }
        binding.btnSwitchLens.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            startCamera()
        }
        binding.btnShutter.setOnClickListener {
            if (currentMode == CamMode.VIDEO) toggleVideoRecording() else takePhoto()
        }
    }

    private fun updateLivePhotoButton() {
        binding.btnLivePhoto.text = if (livePhotoEnabled) "● LIVE ON" else "LIVE OFF"
        binding.btnLivePhoto.alpha = if (livePhotoEnabled) 1f else 0.65f
    }

    private fun switchMode(mode: CamMode) {
        if (activeRecording != null) {
            Toast.makeText(this, "Hentikan rekaman terlebih dahulu", Toast.LENGTH_SHORT).show()
            return
        }
        currentMode = mode
        val active = ContextCompat.getColor(this, R.color.ios_blue)
        val idle = ContextCompat.getColor(this, R.color.ink_secondary)
        binding.btnModePhoto.setTextColor(if (mode == CamMode.PHOTO) active else idle)
        binding.btnModeVideo.setTextColor(if (mode == CamMode.VIDEO) active else idle)
        binding.btnModePortrait.setTextColor(if (mode == CamMode.PORTRAIT) active else idle)
        binding.btnLivePhoto.visibility = if (mode == CamMode.PHOTO) android.view.View.VISIBLE else android.view.View.GONE
        if (mode == CamMode.PORTRAIT) {
            Toast.makeText(this, "Mode Potret dasar — efek bokeh belum tersedia di perangkat ini", Toast.LENGTH_LONG).show()
        }
    }

    private fun animateZoomTo(targetZoom: Float) {
        val state = camera?.cameraInfo?.zoomState?.value ?: return
        val target = targetZoom.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        zoomAnimator?.cancel()
        zoomAnimator = ValueAnimator.ofFloat(currentZoom, target).apply {
            duration = 240L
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
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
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
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HIGHEST))
                    .build()
                videoCapture = VideoCapture.withOutput(recorder)
                camera = provider.bindToLifecycle(this, selector, preview, imageCapture, videoCapture)
                animateZoomTo(currentZoom)
            } catch (e: Exception) {
                Toast.makeText(this, "Kamera tidak mendukung kombinasi fitur ini: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun mediaName(prefix: String) =
        prefix + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())

    private fun takePhoto() {
        val capture = imageCapture ?: return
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
                    Toast.makeText(this@MainActivity, "Foto tersimpan", Toast.LENGTH_SHORT).show()
                    if (livePhotoEnabled) startMotionClip()
                }
                override fun onError(error: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "Gagal mengambil foto: ${error.message}", Toast.LENGTH_SHORT).show()
                }
            })
    }

    // Motion companion: a short video saved beside the still photo.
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
                    if (event.hasError()) Toast.makeText(this, "Klip Live Photo gagal disimpan", Toast.LENGTH_SHORT).show()
                }
            }
        handler.postDelayed({
            activeRecording?.stop()
        }, 3000L)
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

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        zoomAnimator?.cancel()
        activeRecording?.stop()
        super.onDestroy()
    }
}
