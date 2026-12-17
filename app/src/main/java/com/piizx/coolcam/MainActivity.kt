package com.piizx.coolcam

import android.Manifest
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val camOk = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (camOk) {
            startCamera()
        } else {
            Toast.makeText(this, "Izin kamera diperlukan untuk Cool Cam", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupUiActions()
        ensurePermissionsAndStart()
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
                ImageCapture.FLASH_MODE_ON -> "FLASH: ON"
                ImageCapture.FLASH_MODE_AUTO -> "FLASH: AUTO"
                else -> "FLASH: OFF"
            }
        }

        binding.btnZoom05.setOnClickListener { animateZoomTo(0.5f) }
        binding.btnZoom1.setOnClickListener { animateZoomTo(1.0f) }
        binding.btnZoom2.setOnClickListener { animateZoomTo(2.0f) }

        binding.btnModePhoto.setOnClickListener { switchMode(CamMode.PHOTO) }
        binding.btnModeVideo.setOnClickListener { switchMode(CamMode.VIDEO) }
        binding.btnModePortrait.setOnClickListener { switchMode(CamMode.PORTRAIT) }

        binding.btnSwitchLens.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            startCamera()
        }

        binding.btnShutter.setOnClickListener {
            if (currentMode == CamMode.VIDEO) {
                toggleVideoRecording()
            } else {
                takePhoto()
            }
        }
    }

    private fun switchMode(mode: CamMode) {
        currentMode = mode
        val activeColor = ContextCompat.getColor(this, R.color.ios_blue)
        val idleColor = ContextCompat.getColor(this, R.color.ink_secondary)

        binding.btnModePhoto.setTextColor(if (mode == CamMode.PHOTO) activeColor else idleColor)
        binding.btnModeVideo.setTextColor(if (mode == CamMode.VIDEO) activeColor else idleColor)
        binding.btnModePortrait.setTextColor(if (mode == CamMode.PORTRAIT) activeColor else idleColor)

        if (mode == CamMode.PORTRAIT) {
            Toast.makeText(this, "Portrait mode aktif", Toast.LENGTH_SHORT).show()
        }
        startCamera()
    }

    private fun animateZoomTo(targetZoom: Float) {
        val zoomState = camera?.cameraInfo?.zoomState?.value ?: return
        val clamped = targetZoom.coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
        zoomAnimator?.cancel()
        zoomAnimator = ValueAnimator.ofFloat(currentZoom, clamped).apply {
            duration = 260L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val value = anim.animatedValue as Float
                currentZoom = value
                camera?.cameraControl?.setZoomRatio(value)
                binding.tvZoomReadout.text = String.format(Locale.US, "%.1fx", value)
            }
            start()
        }
    }

    private fun ensurePermissionsAndStart() {
        val needed = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.READ_MEDIA_IMAGES)
            needed.add(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startCamera()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = binding.previewView.surfaceProvider
            }

            val selector = CameraSelector.Builder()
                .requireLensFacing(lensFacing)
                .build()

            try {
                provider.unbindAll()
                if (currentMode == CamMode.VIDEO) {
                    val recorder = Recorder.Builder()
                        .setQualitySelector(QualitySelector.from(Quality.HIGHEST))
                        .build()
                    videoCapture = VideoCapture.withOutput(recorder)
                    camera = provider.bindToLifecycle(this, selector, preview, videoCapture)
                } else {
                    imageCapture = ImageCapture.Builder()
                        .setFlashMode(flashMode)
                        .build()
                    camera = provider.bindToLifecycle(this, selector, preview, imageCapture)
                }
                animateZoomTo(currentZoom)
            } catch (e: Exception) {
                Toast.makeText(this, "Gagal membuka kamera: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val name = "CoolCam_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CoolCam")
            }
        }
        val output = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ).build()

        capture.takePicture(
            output,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    Toast.makeText(this@MainActivity, "Tersimpan ke Galeri Cool Cam", Toast.LENGTH_SHORT).show()
                }

                override fun onError(exception: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "Gagal ambil foto: ${exception.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun toggleVideoRecording() {
        val currentRec = activeRecording
        if (currentRec != null) {
            currentRec.stop()
            activeRecording = null
            Toast.makeText(this, "Video tersimpan ke Galeri Cool Cam", Toast.LENGTH_SHORT).show()
            return
        }

        val vidCap = videoCapture ?: return
        val name = "CoolCamVid_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/CoolCam")
            }
        }
        val options = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values)
            .build()

        val hasAudio = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        var pending = vidCap.output.prepareRecording(this, options)
        if (hasAudio) {
            pending = pending.withAudioEnabled()
        }

        activeRecording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            if (event is VideoRecordEvent.Finalize && event.hasError()) {
                Toast.makeText(this, "Rekam video error: ${event.error}", Toast.LENGTH_SHORT).show()
            }
        }
        Toast.makeText(this, "Merekam video...", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        zoomAnimator?.cancel()
        super.onDestroy()
    }
}
