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
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ExecutionException

class BarcodeScannerActivity : AppCompatActivity() {

    private lateinit var cameraProviderFuture: ListenableFuture<ProcessCameraProvider>
    private var isProcessing = false
    private var imageAnalysis: ImageAnalysis? = null
    private var lastScanTime = 0L
    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(
                Barcode.FORMAT_QR_CODE,
                Barcode.FORMAT_EAN_13,
                Barcode.FORMAT_EAN_8,
                Barcode.FORMAT_UPC_A,
                Barcode.FORMAT_UPC_E,
                Barcode.FORMAT_CODE_128,
                Barcode.FORMAT_CODE_39,
                Barcode.FORMAT_CODE_93,
                Barcode.FORMAT_CODABAR,
                Barcode.FORMAT_ITF,
                Barcode.FORMAT_AZTEC,
                Barcode.FORMAT_DATA_MATRIX,
                Barcode.FORMAT_PDF417
            )
            .build()
    )
    private lateinit var previewView: PreviewView
    private lateinit var instructionText: TextView
    private var latestImageProxy: ImageProxy? = null

    companion object {
        private const val CAMERA_PERMISSION_REQUEST_CODE = 100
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
            text = "Scan Barcode/QR"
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
        instructionText.text = "Point camera at barcode/QR code - scanning automatically..."
        cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            try {
                val cameraProvider = cameraProviderFuture.get()
                startScanner(cameraProvider, previewView)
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

    private fun startScanner(cameraProvider: ProcessCameraProvider, previewView: PreviewView) {
        val preview = Preview.Builder()
            .build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

        // Use higher resolution for better small QR code detection
        imageAnalysis = ImageAnalysis.Builder()
            .setTargetResolution(android.util.Size(1920, 1080)) // Higher resolution for small codes
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build().also {
            it.setAnalyzer(ContextCompat.getMainExecutor(this)) { imageProxy ->
                if (!isProcessing) {
                    latestImageProxy?.close()
                    latestImageProxy = imageProxy
                    // Auto-scan every 300ms for faster detection
                    val currentTime = System.currentTimeMillis()
                    if (currentTime - lastScanTime > 300) {
                        lastScanTime = currentTime
                        processImage(imageProxy)
                    }
                } else {
                    imageProxy.close()
                }
            }
        }

        // Bind camera with preview and analysis for better small code detection
        val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
        cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageAnalysis)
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
        // Use higher quality for small QR codes
        val inputImage = InputImage.fromMediaImage(image, imageProxy.imageInfo.rotationDegrees)

        scanner.process(inputImage)
            .addOnSuccessListener { barcodes ->
                if (barcodes.isNotEmpty()) {
                    for (barcode in barcodes) {
                        val value = barcode.rawValue ?: barcode.displayValue
                        value?.let {
                            val intent = Intent()
                            intent.putExtra("barcode", it)
                            setResult(Activity.RESULT_OK, intent)
                            finish()
                            return@addOnSuccessListener
                        }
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

