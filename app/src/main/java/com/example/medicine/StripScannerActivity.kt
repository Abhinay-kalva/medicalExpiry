package com.example.medicine

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.*
import java.util.regex.Pattern

class StripScannerActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private var capturedImageUri: Uri? = null
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            gravity = android.view.Gravity.CENTER
            setBackgroundColor(0xFFFFFFFF.toInt())
        }

        statusText = TextView(this).apply {
            text = "Scan Medicine Strip\n(Identify Name and Expiry)"
            textSize = 18f
            gravity = android.view.Gravity.CENTER
            setPadding(0, 0, 0, 48)
        }

        progressBar = ProgressBar(this).apply { visibility = View.GONE }

        val btnCapture = Button(this).apply {
            text = "Capture Tablet Strip"
            setOnClickListener { 
                if (checkPerm()) {
                    takePhoto()
                } else {
                    requestPerm()
                }
            }
        }

        layout.addView(statusText)
        layout.addView(progressBar)
        layout.addView(btnCapture)
        setContentView(layout)
    }

    private fun checkPerm() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestPerm() {
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 101)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            takePhoto()
        } else {
            Toast.makeText(this, "Camera permission required", Toast.LENGTH_SHORT).show()
        }
    }

    private fun takePhoto() {
        try {
            val file = File(getExternalFilesDir(null), "strip_${System.currentTimeMillis()}.jpg")
            capturedImageUri = FileProvider.getUriForFile(this, "com.example.medicine.fileprovider", file)
            launcher.launch(capturedImageUri)
        } catch (e: Exception) {
            Toast.makeText(this, "Camera error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private val launcher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        if (success) processStrip()
    }

    private fun processStrip() {
        progressBar.visibility = View.VISIBLE
        statusText.text = "Agent Analyzing Packaging..."

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val bitmap = MediaStore.Images.Media.getBitmap(contentResolver, capturedImageUri)
                val image = InputImage.fromBitmap(bitmap, 0)
                val visionText = withContext(Dispatchers.Default) {
                    val task = recognizer.process(image)
                    while (!task.isComplete) { Thread.sleep(50) }
                    task.result
                }

                val details = extractStripDetailsImproved(visionText)

                withContext(Dispatchers.Main) {
                    progressBar.visibility = View.GONE
                    val intent = Intent().apply {
                        putExtra("medicineName", details.first)
                        putExtra("expiryDate", details.second)
                    }
                    setResult(Activity.RESULT_OK, intent)
                    finish()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    statusText.text = "Analysis Error: ${e.message}"
                    progressBar.visibility = View.GONE
                }
            }
        }
    }

    private fun extractStripDetailsImproved(visionText: Text): Pair<String, String> {
        var bestName = ""
        var bestExpiry = ""
        
        val allLines = visionText.textBlocks.flatMap { it.lines }
        val nameCounts = mutableMapOf<String, Int>()
        
        var maxLineHeight = 0
        allLines.forEach { line ->
            val h = line.boundingBox?.height() ?: 0
            if (h > maxLineHeight) maxLineHeight = h
        }

        val candidates = mutableListOf<NameCandidate>()
        val noise = listOf("TABLET", "CAPSULE", "MG", "ML", "Composition", "Warning", "Schedule", "Store", "Keep", "Batch", "Lot", "MFD", "MRP", "Mfg", "Exp", "B.No", "Lic", "No.", "Marketed", "By", "India", "ROAD", "ESTATE", "DIST", "INDUSTRIAL")

        val dateCandidates = mutableListOf<String>()

        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val txt = line.text.trim()
                val upper = txt.uppercase()
                
                // Expiry Extraction - Find all potential dates
                val date = extractExpiryFromText(txt)
                if (date.isNotEmpty()) dateCandidates.add(date)

                // Name Logic
                if (upper.length < 3) continue
                if (noise.any { upper.contains(it.uppercase()) }) continue
                
                val cleanTxt = cleanMedicineName(txt)
                if (cleanTxt.length < 3) continue

                nameCounts[cleanTxt] = (nameCounts[cleanTxt] ?: 0) + 1
                candidates.add(NameCandidate(cleanTxt, line.boundingBox?.height() ?: 0))
            }
        }

        // Rank name by visual prominence and frequency
        bestName = candidates.maxByOrNull { candidate ->
            val freq = nameCounts[candidate.name] ?: 1
            val hScore = if (maxLineHeight > 0) (candidate.height.toDouble() / maxLineHeight) * 100 else 0.0
            hScore + (freq * 50)
        }?.name ?: ""

        // Pick best expiry (priority to those found near keywords if we had that logic, 
        // but here we just take the first valid one found)
        bestExpiry = dateCandidates.firstOrNull() ?: ""

        return Pair(bestName, bestExpiry)
    }

    private fun extractExpiryFromText(txt: String): String {
        val upper = txt.uppercase()
        val monthsMap = mapOf(
            "JAN" to "01", "FEB" to "02", "MAR" to "03", "APR" to "04", "MAY" to "05", "JUN" to "06",
            "JUL" to "07", "AUG" to "08", "SEP" to "09", "OCT" to "10", "NOV" to "11", "DEC" to "12"
        )

        // 1. Check for Textual Months (e.g., DEC 27)
        for ((monthName, monthNum) in monthsMap) {
            if (upper.contains(monthName)) {
                val yearMatch = Pattern.compile("(\\d{2,4})").matcher(upper.substring(upper.indexOf(monthName)))
                if (yearMatch.find()) {
                    var year = yearMatch.group(1) ?: ""
                    if (year.length == 2) year = "20$year"
                    return "$monthNum/$year"
                }
            }
        }

        // 2. Check for Numeric Patterns (MM/YY or MM/YYYY)
        // We look for patterns like 12/2027, 05-24, 08.2026
        val datePattern = Pattern.compile("(\\d{1,2})[/\\-.](\\d{2,4})")
        val m = datePattern.matcher(txt)
        while (m.find()) {
            val month = m.group(1)?.toIntOrNull() ?: 0
            if (month in 1..12) {
                var year = m.group(2) ?: ""
                if (year.length == 2) year = "20$year"
                if (year.length == 4) return "${month.toString().padStart(2, '0')}/$year"
            }
        }

        return ""
    }

    private fun cleanMedicineName(name: String): String {
        val filters = listOf("(?i)\\btablet\\b", "(?i)\\bcapsule\\b", "(?i)\\bmg\\b", "(?i)\\bml\\b", "(?i)\\bexp\\b", "(?i)\\bbatch\\b")
        var cleaned = name
        filters.forEach { cleaned = cleaned.replace(Regex(it), "") }
        return cleaned.replace(Regex("[^a-zA-Z0-9\\s]"), "").replace(Regex("\\s+"), " ").trim()
    }

    data class NameCandidate(val name: String, val height: Int)
}
