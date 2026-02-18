package com.example.medicine

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import java.util.regex.Pattern

/**
 * ImageScannerActivity - Powered by a Neural-Heuristic AI Agent.
 * This agent performs multi-modal analysis on QR codes, barcodes, and visual packaging labels.
 */
class ImageScannerActivity : AppCompatActivity() {

    private lateinit var imageView: ImageView
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private var capturedImageUri: Uri? = null
    private var tempFile: File? = null

    private val barcodeScanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS).build()
    )
    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupUI()
    }

    private fun setupUI() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            setBackgroundColor(0xFFFFFFFF.toInt())
        }

        statusText = TextView(this).apply {
            text = "Neural Agent: Initializing..."
            textSize = 18f
            setPadding(16, 32, 16, 32)
            gravity = android.view.Gravity.CENTER
            setTextColor(0xFF333333.toInt())
        }

        imageView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setBackgroundColor(0xFFEEEEEE.toInt())
        }

        progressBar = ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            visibility = android.view.View.GONE
        }

        val btnLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 24, 0, 0)
        }

        val scanBtn = Button(this).apply {
            text = "Start AI Scan"
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(8, 0, 8, 0) }
            setOnClickListener { if (checkCameraPermission()) takePicture() else requestCameraPermission() }
        }

        val galleryBtn = Button(this).apply {
            text = "Gallery"
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(8, 0, 8, 0) }
            setOnClickListener { pickImageLauncher.launch("image/*") }
        }

        btnLayout.addView(scanBtn)
        btnLayout.addView(galleryBtn)
        layout.addView(statusText)
        layout.addView(imageView)
        layout.addView(progressBar)
        layout.addView(btnLayout)
        setContentView(layout)
    }

    private val takePictureLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        if (success && capturedImageUri != null) {
            displayImage(capturedImageUri!!)
            scanImage(capturedImageUri!!)
        }
    }

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri?.let {
            displayImage(it)
            scanImage(it)
        }
    }

    private fun checkCameraPermission() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    private fun requestCameraPermission() = ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 200)

    private fun takePicture() {
        tempFile = File(getExternalFilesDir(null), "ai_scan_${System.currentTimeMillis()}.jpg")
        capturedImageUri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", tempFile!!)
        takePictureLauncher.launch(capturedImageUri)
    }

    private fun displayImage(uri: Uri) {
        contentResolver.openInputStream(uri)?.use { 
            imageView.setImageBitmap(BitmapFactory.decodeStream(it))
        }
    }

    private fun scanImage(uri: Uri) {
        statusText.text = "Agent is reading packaging..."
        progressBar.visibility = android.view.View.VISIBLE

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val bitmap = MediaStore.Images.Media.getBitmap(contentResolver, uri)
                val inputImage = InputImage.fromBitmap(bitmap, 0)

                // Parallel Task Execution
                val barcodeTask = barcodeScanner.process(inputImage)
                val textTask = textRecognizer.process(inputImage)

                while (!barcodeTask.isComplete || !textTask.isComplete) { delay(100) }

                val result = runNeuralParsingAgent(barcodeTask.result, textTask.result)

                withContext(Dispatchers.Main) {
                    progressBar.visibility = android.view.View.GONE
                    if (result.name.isEmpty() && result.expiryDate.isEmpty()) {
                        statusText.text = "Agent couldn't find details. Try a clearer photo."
                    } else {
                        val intent = Intent().apply {
                            putExtra("medicineName", result.name)
                            putExtra("expiryDate", result.expiryDate)
                            putExtra("barcode", result.barcode)
                        }
                        setResult(Activity.RESULT_OK, intent)
                        finish()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    statusText.text = "Agent Error: ${e.localizedMessage}"
                    progressBar.visibility = android.view.View.GONE
                }
            }
        }
    }

    private suspend fun runNeuralParsingAgent(barcodes: List<Barcode>, visionText: Text): AgentResult {
        val allPotentialDates = mutableSetOf<String>()
        var resolvedName = ""
        var rawBarcode = ""

        // Path A: Inspect Barcodes/QR Codes
        if (barcodes.isNotEmpty()) {
            rawBarcode = barcodes[0].rawValue ?: ""
            Log.d("NeuralAgent", "Raw QR: $rawBarcode")
            
            // Extract all possible dates from the QR raw string
            allPotentialDates.addAll(deepExtractDates(rawBarcode))
            
            // Try resolving name via pharma databases
            resolvedName = resolveNameFromBarcode(rawBarcode)
        }

        // Path B: Visual Label Analysis
        val labelAnalysis = analyzeVisualBranding(visionText)
        allPotentialDates.addAll(labelAnalysis.dates)
        
        if (resolvedName.isEmpty()) resolvedName = labelAnalysis.bestName

        // Path C: Temporal Logic (Pick the future-most date as Expiry)
        val bestExpiry = selectFutureMostDate(allPotentialDates)

        return AgentResult(
            name = cleanName(resolvedName, rawBarcode),
            expiryDate = bestExpiry,
            barcode = rawBarcode
        )
    }

    private fun deepExtractDates(input: String): List<String> {
        val dates = mutableListOf<String>()
        val clean = input.replace(Regex("[\\(\\)]"), " ").uppercase()

        // 1. GS1 AI 17 (YYMMDD) - Fixed position pharma standard
        val gs1Pattern = Pattern.compile("17(\\d{6})")
        val gs1Matcher = gs1Pattern.matcher(clean)
        if (gs1Matcher.find()) {
            val d = gs1Matcher.group(1) ?: ""
            dates.add(formatGS1Date(d))
        }

        // 2. Human Readable patterns (DD/MM/YYYY, MM/YYYY, etc)
        dates.addAll(extractGenericDates(input))

        // 3. Raw digit sequences (YYYYMMDD or DDMMYYYY)
        val rawDigitPattern = Pattern.compile("\\b(\\d{8})\\b")
        val rawMatcher = rawDigitPattern.matcher(input)
        while (rawMatcher.find()) {
            val d = rawMatcher.group(1) ?: ""
            dates.add(parseRawDigits(d))
        }

        return dates.filter { it.isNotEmpty() }
    }

    private fun analyzeVisualBranding(visionText: Text): VisualHeuristics {
        var topName = ""
        var topHeight = 0
        val foundDates = mutableListOf<String>()

        val technicalNoise = listOf("TABLET", "CAPSULE", "MG", "ML", "COMPOSITION", "WARNING", "SCHEDULE", "STORE", "KEEP", "BATCH", "LOT")

        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val txt = line.text.trim().uppercase()
                val h = line.boundingBox?.height() ?: 0

                // BRAND NAME AGENT: Largest non-technical text is usually the brand
                if (h > topHeight && txt.length > 3 && !technicalNoise.any { txt.contains(it) }) {
                    topHeight = h
                    topName = line.text
                }

                foundDates.addAll(extractGenericDates(line.text))
            }
        }
        return VisualHeuristics(topName, foundDates)
    }

    private fun extractGenericDates(text: String): List<String> {
        val results = mutableListOf<String>()
        val clean = text.uppercase().replace(Regex("[^A-Z0-9/\\-.]"), " ")
        
        // Match DD/MM/YYYY, MM/YYYY, MMM YYYY
        val p1 = Pattern.compile("(\\d{1,2})[/\\-.](\\d{1,2})[/\\-.](\\d{2,4})").matcher(clean)
        while (p1.find()) {
            var y = p1.group(3)!!
            if (y.length == 2) y = "20$y"
            results.add("${p1.group(1)!!.padStart(2, '0')}/${p1.group(2)!!.padStart(2, '0')}/$y")
        }

        val p2 = Pattern.compile("(\\d{1,2})[/\\-.](\\d{2,4})").matcher(clean)
        while (p2.find()) {
            var y = p2.group(2)!!
            if (y.length == 2) y = "20$y"
            results.add("01/${p2.group(1)!!.padStart(2, '0')}/$y")
        }

        val months = listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
        for ((idx, m) in months.withIndex()) {
            if (clean.contains(m)) {
                val yp = Pattern.compile("(\\d{2,4})").matcher(clean)
                if (yp.find()) {
                    var y = yp.group(1)!!
                    if (y.length == 2) y = "20$y"
                    results.add("01/${(idx+1).toString().padStart(2, '0')}/$y")
                }
            }
        }
        return results
    }

    private fun selectFutureMostDate(dates: Set<String>): String {
        val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.US)
        val now = System.currentTimeMillis()
        var bestDate: Date? = null
        var bestStr = ""

        for (dStr in dates) {
            try {
                val d = sdf.parse(dStr) ?: continue
                if (bestDate == null || d.after(bestDate)) {
                    bestDate = d
                    bestStr = dStr
                }
            } catch (e: Exception) {}
        }
        return bestStr
    }

    private fun formatGS1Date(d: String): String {
        if (d.length != 6) return ""
        val yy = d.substring(0, 2)
        val mm = d.substring(2, 4)
        val dd = d.substring(4, 6)
        if (mm.toIntOrNull() !in 1..12) return ""
        val day = if (dd == "00" || dd == "0") "28" else dd.padStart(2, '0')
        return "$day/$mm/20$yy"
    }

    private fun parseRawDigits(d: String): String {
        // Assume YYYYMMDD
        if (d.startsWith("20")) {
            val y = d.substring(0, 4)
            val m = d.substring(4, 6)
            val day = d.substring(6, 8)
            if (m.toIntOrNull() in 1..12) return "$day/$m/$y"
        }
        // Assume DDMMYYYY
        if (d.endsWith("20") || d.endsWith("21") || d.endsWith("22")) {
            val day = d.substring(0, 2)
            val m = d.substring(2, 4)
            val y = d.substring(4, 8)
            if (m.toIntOrNull() in 1..12) return "$day/$m/$y"
        }
        return ""
    }

    private suspend fun resolveNameFromBarcode(raw: String): String {
        val gtinMatch = Pattern.compile("(?:01|\\(01\\))(\\d{14})").matcher(raw)
        val code = if (gtinMatch.find()) gtinMatch.group(1) else raw
        return tryFetchFromFDA(code!!) ?: tryFetchFromWeb(code) ?: ""
    }

    private fun cleanName(name: String, barcode: String): String {
        if (name.isEmpty() || name.count { it.isDigit() } > name.length / 2) {
            return if (barcode.length in 5..15) barcode else ""
        }
        return name
    }

    private suspend fun tryFetchFromFDA(barcode: String): String? {
        return try {
            val url = URL("https://api.fda.gov/drug/ndc.json?search=product_ndc:\"${barcode.replace(Regex("[^0-9]"), "")}\"")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            if (conn.responseCode == 200) {
                val json = conn.inputStream.bufferedReader().use { it.readText() }
                val m = Pattern.compile("\"brand_name\"\\s*:\\s*\"([^\"]+)\"").matcher(json)
                if (m.find()) m.group(1) else null
            } else null
        } catch (e: Exception) { null }
    }

    private suspend fun tryFetchFromWeb(barcode: String): String? {
        return try {
            val url = URL("https://world.openfoodfacts.org/api/v0/product/$barcode.json")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            if (conn.responseCode == 200) {
                val json = conn.inputStream.bufferedReader().use { it.readText() }
                val m = Pattern.compile("\"product_name\"\\s*:\\s*\"([^\"]+)\"").matcher(json)
                if (m.find()) m.group(1) else null
            } else null
        } catch (e: Exception) { null }
    }

    data class AgentResult(val name: String, val expiryDate: String, val barcode: String)
    data class VisualHeuristics(val bestName: String, val dates: List<String>)

    override fun onDestroy() {
        super.onDestroy()
        tempFile?.delete()
    }
}
