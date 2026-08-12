package com.example.panorama

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import android.hardware.camera2.CameraCharacteristics
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.panorama.databinding.ActivityMainBinding
import com.example.panorama.jni.StitchingEngine
import com.example.panorama.sensor.SensorTracker
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), SensorTracker.SensorListener {

    private lateinit var binding: ActivityMainBinding
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var cameraControl: CameraControl? = null
    private var cameraInfo: CameraInfo? = null
    private var currentCameraSelector: CameraSelector? = null
    private lateinit var cameraExecutor: ExecutorService

    // Sensors
    private lateinit var sensorTracker: SensorTracker

    // Panorama state
    private var isRecording = false
    private var isCapturing = false
    private var currentZoomRatio = 1.0f
    private val capturedPaths = mutableListOf<String>()
    private val capturedTargets = mutableListOf<Float>()
    private var nextTargetAngle: Float? = null

    // Sounds
    private val mediaActionSound = MediaActionSound()

    companion object {
        private const val TAG = "PanoramaMain"
        private const val PERMISSIONS_REQUEST_CODE = 101
        private val REQUIRED_PERMISSIONS = mutableListOf(
            Manifest.permission.CAMERA
        ).apply {
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }.toTypedArray()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraExecutor = Executors.newSingleThreadExecutor()
        sensorTracker = SensorTracker(this).apply {
            listener = this@MainActivity
        }

        // Check and request permissions
        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(
                this, REQUIRED_PERMISSIONS, PERMISSIONS_REQUEST_CODE
            )
        }

        setupUI()
    }

    private fun allPermissionsGranted() = REQUIRED_PERMISSIONS.all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun setupUI() {
        // Shutter / Capture Button
        binding.btnCaptureFrame.setOnClickListener {
            if (!isRecording) {
                startPanorama()
            }
        }

        // Cancel Button
        binding.btnCancel.setOnClickListener {
            cancelPanorama()
        }

        // Done / Confirm Button
        binding.btnDone.setOnClickListener {
            finishAndStitchPanorama()
        }

        // Zoom Switcher Buttons (0.6x and 1.0x)
        binding.btnZoom06.setOnClickListener {
            setZoom(0.6f)
        }

        binding.btnZoom10.setOnClickListener {
            setZoom(1.0f)
        }

        // Initialize shutter sound
        mediaActionSound.load(MediaActionSound.SHUTTER_CLICK)
    }

    private data class CameraConfig(
        val selector: CameraSelector,
        val zoomRatioToSet: Float
    )

    private fun getMinFocalLength(info: CameraInfo): Float {
        return try {
            val camera2Info = Camera2CameraInfo.from(info)
            val lengths = camera2Info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            lengths?.minOrNull() ?: Float.MAX_VALUE
        } catch (e: Exception) {
            Float.MAX_VALUE
        }
    }

    private fun getBestCameraConfig(targetRatio: Float): CameraConfig {
        val provider = cameraProvider ?: return CameraConfig(CameraSelector.DEFAULT_BACK_CAMERA, targetRatio)
        val backCameras = provider.availableCameraInfos.filter {
            it.lensFacing == CameraSelector.LENS_FACING_BACK
        }

        if (backCameras.isEmpty()) {
            return CameraConfig(CameraSelector.DEFAULT_BACK_CAMERA, targetRatio)
        }

        // Find default back camera info
        val defaultBackInfo = backCameras.firstOrNull { info ->
            try {
                CameraSelector.DEFAULT_BACK_CAMERA.filter(listOf(info)).isNotEmpty()
            } catch (e: Exception) {
                false
            }
        } ?: backCameras.first()

        val defaultMinZoom = defaultBackInfo.zoomState.value?.minZoomRatio ?: 1.0f

        // If target ratio is < 1.0f (e.g. 0.6f)
        if (targetRatio < 1.0f) {
            // Case 1: Default back camera natively supports zoom < 1.0 (Logical multi-camera)
            if (defaultMinZoom <= targetRatio || defaultMinZoom <= 0.65f) {
                val clampedRatio = targetRatio.coerceAtLeast(defaultMinZoom)
                return CameraConfig(CameraSelector.DEFAULT_BACK_CAMERA, clampedRatio)
            }

            // Case 2: Separate physical ultra-wide lens
            val defaultFocalLength = getMinFocalLength(defaultBackInfo)

            val ultraWideInfo = backCameras.minByOrNull { info ->
                getMinFocalLength(info)
            }

            val ultraWideFocalLength = if (ultraWideInfo != null) getMinFocalLength(ultraWideInfo) else Float.MAX_VALUE

            if (ultraWideInfo != null && ultraWideInfo != defaultBackInfo &&
                (ultraWideFocalLength < defaultFocalLength * 0.9f || (ultraWideInfo.zoomState.value?.minZoomRatio ?: 1.0f) < defaultMinZoom)
            ) {
                val selector = CameraSelector.Builder()
                    .addCameraFilter { infos -> infos.filter { it == ultraWideInfo } }
                    .build()
                val minZoom = ultraWideInfo.zoomState.value?.minZoomRatio ?: 1.0f
                val ratioToSet = if (minZoom <= targetRatio) targetRatio else minZoom
                return CameraConfig(selector, ratioToSet)
            }

            // Fallback: If no ultra-wide physical camera found, clamp on default back camera
            return CameraConfig(CameraSelector.DEFAULT_BACK_CAMERA, targetRatio.coerceAtLeast(defaultMinZoom))
        } else {
            // Target ratio >= 1.0f (e.g. 1.0f)
            val clampedRatio = targetRatio.coerceAtLeast(defaultMinZoom)
            return CameraConfig(CameraSelector.DEFAULT_BACK_CAMERA, clampedRatio)
        }
    }

    private fun bindCamera(selector: CameraSelector, zoomRatio: Float) {
        val provider = cameraProvider ?: return

        try {
            // Preview
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }

            // ImageCapture - Maximize Quality
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .build()

            // Unbind use cases before rebinding
            provider.unbindAll()

            // Bind use cases to camera
            val camera = provider.bindToLifecycle(
                this, selector, preview, imageCapture
            )

            cameraControl = camera.cameraControl
            cameraInfo = camera.cameraInfo
            currentCameraSelector = selector

            // Set zoom ratio on camera control
            cameraControl?.setZoomRatio(zoomRatio)

        } catch (exc: Exception) {
            Log.e(TAG, "Use case binding failed", exc)
        }
    }

    private fun setZoom(ratio: Float) {
        if (isRecording) return // Disable lens switching during panorama

        currentZoomRatio = ratio

        val config = getBestCameraConfig(ratio)

        if (currentCameraSelector != config.selector) {
            bindCamera(config.selector, config.zoomRatioToSet)
        } else {
            cameraControl?.setZoomRatio(config.zoomRatioToSet)
        }

        // Update zoom button styling
        if (ratio == 0.6f) {
            binding.btnZoom06.setBackgroundResource(R.drawable.zoom_button_selected)
            binding.btnZoom10.setBackgroundResource(android.R.color.transparent)
        } else {
            binding.btnZoom10.setBackgroundResource(R.drawable.zoom_button_selected)
            binding.btnZoom06.setBackgroundResource(android.R.color.transparent)
        }

        Toast.makeText(this, "Zoom réglé sur ${ratio}x", Toast.LENGTH_SHORT).show()
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()
            setZoom(currentZoomRatio)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startPanorama() {
        if (isRecording) return

        isRecording = true
        isCapturing = false
        capturedPaths.clear()
        capturedTargets.clear()
        capturedTargets.add(0f) // Initial frame at relative 0
        nextTargetAngle = null

        // Clear previous thumbnails
        binding.thumbnailLayout.removeAllViews()

        // Update UI
        binding.btnCancel.visibility = View.VISIBLE
        binding.btnDone.visibility = View.VISIBLE
        binding.zoomControlsCard.alpha = 0.5f // Visual cue zoom disabled
        binding.btnZoom06.isEnabled = false
        binding.btnZoom10.isEnabled = false

        // Snap initial photo immediately
        captureFrame()

        // Start tracking gyroscope
        sensorTracker.startTracking()
        binding.guideOverlay.startRecording()

        Toast.makeText(this, "Panorama commencé. Tournez lentement !", Toast.LENGTH_LONG).show()
    }

    private fun cancelPanorama() {
        if (!isRecording) return

        // Stop sensor and graphics guide
        sensorTracker.stopTracking()
        binding.guideOverlay.stopRecording()

        // Delete temporary frame files
        for (path in capturedPaths) {
            val file = File(path)
            if (file.exists()) {
                file.delete()
            }
        }

        // Reset state
        isRecording = false
        isCapturing = false
        capturedPaths.clear()
        capturedTargets.clear()

        // Reset UI
        binding.btnCancel.visibility = View.GONE
        binding.btnDone.visibility = View.GONE
        binding.zoomControlsCard.alpha = 1.0f
        binding.btnZoom06.isEnabled = true
        binding.btnZoom10.isEnabled = true
        binding.thumbnailLayout.removeAllViews()
        binding.guideOverlay.updateOrientation(0f, 0f, 0f)

        Toast.makeText(this, "Panorama annulé", Toast.LENGTH_SHORT).show()
    }

    private fun captureFrame() {
        if (isCapturing) return
        isCapturing = true

        val capture = imageCapture ?: run {
            isCapturing = false
            return
        }

        // Create temporary photo file
        val fileIndex = capturedPaths.size
        val photoFile = File(cacheDir, "pano_frame_${fileIndex}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    val path = photoFile.absolutePath
                    capturedPaths.add(path)

                    // Add thumbnail to dynamic container
                    addThumbnailToContainer(path)

                    // Play shutter sound
                    mediaActionSound.play(MediaActionSound.SHUTTER_CLICK)

                    isCapturing = false
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.e(TAG, "Photo capture failed: ${exception.message}", exception)
                    isCapturing = false
                }
            }
        )
    }

    private fun addThumbnailToContainer(path: String) {
        val size = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            60f,
            resources.displayMetrics
        ).toInt()

        val imageView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                setMargins(8, 0, 8, 0)
            }
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            setBackgroundResource(R.drawable.glass_card_bg)
        }

        // Scale bitmap locally to avoid OutOfMemory errors
        val options = BitmapFactory.Options().apply {
            inSampleSize = 8
        }
        val bitmap = BitmapFactory.decodeFile(path, options)
        imageView.setImageBitmap(bitmap)

        binding.thumbnailLayout.addView(imageView)

        // Smooth scroll to the end
        binding.thumbnailContainer.post {
            binding.thumbnailContainer.fullScroll(View.FOCUS_RIGHT)
        }
    }

    private fun finishAndStitchPanorama() {
        if (!isRecording) return

        if (capturedPaths.size < 2) {
            Toast.makeText(this, "Veuillez capturer au moins 2 images !", Toast.LENGTH_SHORT).show()
            return
        }

        // Stop updates
        sensorTracker.stopTracking()
        binding.guideOverlay.stopRecording()

        // Show blurred processing overlay
        binding.loadingOverlay.visibility = View.VISIBLE

        // Stitch in background thread
        CoroutineScope(Dispatchers.Main).launch {
            val result = withContext(Dispatchers.Default) {
                runStitching()
            }

            binding.loadingOverlay.visibility = View.GONE

            if (result != null) {
                // Open final stitched image in standard photos app
                Toast.makeText(this@MainActivity, "Panorama sauvegardé dans Google Photos !", Toast.LENGTH_LONG).show()
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(result, "image/jpeg")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
            } else {
                Toast.makeText(
                    this@MainActivity,
                    "Échec de l'assemblage. Essayez de pivoter plus lentement et d'assurer une superposition correcte.",
                    Toast.LENGTH_LONG
                ).show()
            }

            // Cleanup
            cancelPanorama()
        }
    }

    private suspend fun runStitching(): Uri? {
        val tempOutput = File(cacheDir, "pano_result_${System.currentTimeMillis()}.jpg")
        val paths = capturedPaths.toTypedArray()

        Log.d(TAG, "Starting JNI stitching of ${paths.size} files into ${tempOutput.absolutePath}")

        val statusCode = StitchingEngine.stitchImages(paths, tempOutput.absolutePath)
        Log.d(TAG, "JNI Stitcher completed with exit code: $statusCode")

        if (statusCode == 0 && tempOutput.exists() && tempOutput.length() > 0) {
            // Save to Public MediaStore
            return saveToMediaStore(tempOutput)
        }
        
        // Clean temporary result if failed
        if (tempOutput.exists()) {
            tempOutput.delete()
        }
        return null
    }

    private fun saveToMediaStore(sourceFile: File): Uri? {
        val filename = "PANO_${System.currentTimeMillis()}.jpg"
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Panorama")
            }
        }

        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)

        uri?.let {
            try {
                resolver.openOutputStream(it)?.use { outputStream ->
                    sourceFile.inputStream().use { inputStream ->
                        inputStream.copyTo(outputStream)
                    }
                }
                Log.d(TAG, "Panorama successfully saved to gallery: $uri")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to copy panorama to MediaStore", e)
                return null
            }
        }
        return uri
    }

    // --- Sensor Listeners ---

    override fun onOrientationChanged(yawDegrees: Float, pitchDegrees: Float, rollDegrees: Float) {
        binding.guideOverlay.updateOrientation(yawDegrees, pitchDegrees, rollDegrees)
    }

    override fun onTargetSnapped(targetAngle: Float) {
        if (!isRecording) return

        // Auto-snap a photo
        captureFrame()

        capturedTargets.add(targetAngle)

        // Determine next target angle
        val isRight = targetAngle > 0f
        nextTargetAngle = if (isRight) {
            targetAngle + 15f
        } else {
            targetAngle - 15f
        }

        // Update graphics guide
        binding.guideOverlay.updateTargets(capturedTargets, nextTargetAngle)
    }

    // --- Permissions callback ---

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSIONS_REQUEST_CODE) {
            if (allPermissionsGranted()) {
                startCamera()
            } else {
                Toast.makeText(
                    this,
                    "Les permissions caméra et stockage sont requises pour cette application.",
                    Toast.LENGTH_LONG
                ).show()
                finish()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        sensorTracker.stopTracking()
        mediaActionSound.release()
    }
}
