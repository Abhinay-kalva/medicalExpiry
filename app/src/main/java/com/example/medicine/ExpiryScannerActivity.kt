package com.example.medicine
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.ExecutionException

class ExpiryScannerActivity : AppCompatActivity() {

    private var isProcessing = false
    private var imageAnalysis: ImageAnalysis? = null
    private var lastScanTime = 0L
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private lateinit var previewView: PreviewView
    private lateinit var instructionText: TextView
    private var latestImageProxy: ImageProxy? = null

    companion object {
        private const val CAMERA_PERMISSION_REQUEST_CODE = 101
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 0)
        }

        previewView = PreviewView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        instructionText = TextView(this).apply {
            text = "Requesting camera permission..."
            textSize = 16f
            setPadding(32, 16, 32, 16)
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0xCC000000.toInt())
            gravity = android.view.Gravity.CENTER
        }

        val buttonLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16, 16, 16, 16)
            gravity = android.view.Gravity.CENTER
        }

        val scanButton = Button(this).apply {
            text = "Scan Now"
            textSize = 16f
            setPadding(32, 16, 32, 16)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                setMargins(8, 0, 8, 0)
            }
            setOnClickListener {
                manualScan()
            }
        }

        val cancelButton = Button(this).apply {
            text = "Cancel"
            textSize = 16f
            setPadding(32, 16, 32, 16)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                setMargins(8, 0, 8, 0)
            }
            setOnClickListener { finish() }
        }

        buttonLayout.addView(scanButton)
        buttonLayout.addView(cancelButton)

        layout.addView(instructionText)
        layout.addView(previewView)
        layout.addView(buttonLayout)

        setContentView(layout)

        // Check and request camera permission
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) 
            == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.CAMERA),
                CAMERA_PERMISSION_REQUEST_CODE
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                instructionText.text = "Camera permission denied. Please grant permission in settings."
                Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startCamera() {
        instructionText.text = "Point camera at expiry date (DD/MM/YYYY) - scanning automatically..."
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            try {
                val cameraProvider = cameraProviderFuture.get()
                startOCR(cameraProvider, previewView)
            } catch (e: ExecutionException) {
                e.printStackTrace()
                instructionText.text = "Error: ${e.message}"
                Toast.makeText(this, "Failed to start camera: ${e.message}", Toast.LENGTH_LONG).show()
            } catch (e: InterruptedException) {
                e.printStackTrace()
                instructionText.text = "Error: Camera interrupted"
                Toast.makeText(this, "Camera interrupted", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startOCR(cameraProvider: ProcessCameraProvider, previewView: PreviewView) {
        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }

        imageAnalysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build().also {
            it.setAnalyzer(ContextCompat.getMainExecutor(this)) { imageProxy ->
                if (!isProcessing) {
                    latestImageProxy?.close()
                    latestImageProxy = imageProxy
                    // Auto-scan every 1.5 seconds
                    val currentTime = System.currentTimeMillis()
                    if (currentTime - lastScanTime > 1500) {
                        lastScanTime = currentTime
                        processImage(imageProxy)
                    }
                } else {
                    imageProxy.close()
                }
            }
        }

        cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalysis)
    }

    private fun manualScan() {
        latestImageProxy?.let { processImage(it) }
    }

    private fun processImage(imageProxy: ImageProxy) {
        if (isProcessing) {
            return
        }

        val image = imageProxy.image ?: return

        isProcessing = true
        val input = InputImage.fromMediaImage(image, imageProxy.imageInfo.rotationDegrees)

        recognizer.process(input)
            .addOnSuccessListener { text ->
                // Try multiple date formats
                val patterns = listOf(
                    Regex("\\d{2}/\\d{2}/\\d{4}"),  // DD/MM/YYYY
                    Regex("\\d{2}-\\d{2}-\\d{4}"),  // DD-MM-YYYY
                    Regex("\\d{2}\\.\\d{2}\\.\\d{4}"),  // DD.MM.YYYY
                    Regex("\\d{4}/\\d{2}/\\d{2}"),  // YYYY/MM/DD
                    Regex("\\d{4}-\\d{2}-\\d{2}")   // YYYY-MM-DD
                )

                for (pattern in patterns) {
                    val match = pattern.find(text.text)
                    if (match != null) {
                        var dateStr = match.value
                        // Convert YYYY-MM-DD or YYYY/MM/DD to DD/MM/YYYY if needed
                        if (dateStr.contains("-") && dateStr.length == 10) {
                            val parts = dateStr.split("-")
                            if (parts.size == 3 && parts[0].length == 4) {
                                dateStr = "${parts[2]}/${parts[1]}/${parts[0]}"
                            }
                        } else if (dateStr.contains("/") && dateStr.length == 10) {
                            val parts = dateStr.split("/")
                            if (parts.size == 3 && parts[0].length == 4) {
                                dateStr = "${parts[2]}/${parts[1]}/${parts[0]}"
                            }
                        }
                        
                        val intent = Intent()
                        intent.putExtra("expiry", dateStr)
                        setResult(Activity.RESULT_OK, intent)
                        finish()
                        return@addOnSuccessListener
                    }
                }
                isProcessing = false
            }
            .addOnFailureListener { e ->
                isProcessing = false
                e.printStackTrace()
            }
    }

    override fun onDestroy() {
        super.onDestroy()
        imageAnalysis?.clearAnalyzer()
    }
}
