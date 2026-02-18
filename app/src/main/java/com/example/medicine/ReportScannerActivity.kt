package com.example.medicine

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.provider.MediaStore
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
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
import kotlinx.parcelize.Parcelize
import java.io.File
import java.util.regex.Pattern

@Parcelize
data class ScannedItem(val name: String, val expiry: String) : Parcelable

class ReportScannerActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private var capturedImageUri: Uri? = null
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            gravity = android.view.Gravity.CENTER
//            backgroundColor = 0xFFF8F9FA.toInt()
        }

        statusText = TextView(this).apply {
            text = "AI Bill Scanner\nAlign columns for better accuracy"
            textSize = 18f
            gravity = android.view.Gravity.CENTER
            setPadding(0, 0, 0, 48)
            setTextColor(0xFF212529.toInt())
        }

        progressBar = ProgressBar(this).apply { visibility = View.GONE }

        val btnScan = Button(this).apply {
            text = "Take Bill Photo"
            setOnClickListener { if (checkPerm()) takePhoto() }
        }

        layout.addView(statusText)
        layout.addView(progressBar)
        layout.addView(btnScan)
        setContentView(layout)
    }

    private fun checkPerm() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    private fun takePhoto() {
        val file = File(getExternalFilesDir(null), "bill_${System.currentTimeMillis()}.jpg")
        capturedImageUri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        launcher.launch(capturedImageUri)
    }

    private val launcher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        if (success) processBill()
    }

    private fun processBill() {
        progressBar.visibility = View.VISIBLE
        statusText.text = "Agent identifying medicine table..."

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val bitmap = MediaStore.Images.Media.getBitmap(contentResolver, capturedImageUri)
                val image = InputImage.fromBitmap(bitmap, 0)
                val visionText = recognizer.process(image).let { 
                    while (!it.isComplete) { Thread.sleep(50) }
                    it.result
                }

                val items = intelligentTableParser(visionText)

                withContext(Dispatchers.Main) {
                    progressBar.visibility = View.GONE
                    if (items.isEmpty()) {
                        statusText.text = "No medicine entries found. Ensure 'Product' and 'Expiry' columns are clear."
                    } else {
                        val intent = Intent().apply {
                            putParcelableArrayListExtra("scannedItems", ArrayList(items))
                        }
                        setResult(Activity.RESULT_OK, intent)
                        finish()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    statusText.text = "Error: ${e.message}"
                    progressBar.visibility = View.GONE
                }
            }
        }
    }

    private fun intelligentTableParser(visionText: Text): List<ScannedItem> {
        val items = mutableListOf<ScannedItem>()
        val allLines = visionText.textBlocks.flatMap { it.lines }
            .sortedBy { it.boundingBox?.top ?: 0 }

        if (allLines.isEmpty()) return items

        val rows = mutableListOf<MutableList<Text.Line>>()
        for (line in allLines) {
            val y = line.boundingBox?.top ?: 0
            val h = line.boundingBox?.height() ?: 20
            val existingRow = rows.find { row ->
                val rowY = row[0].boundingBox?.top ?: 0
                Math.abs(y - rowY) < (h * 0.7)
            }
            if (existingRow != null) existingRow.add(line) else rows.add(mutableListOf(line))
        }

        val datePattern = Pattern.compile("(\\d{1,2}[/\\-.]\\d{1,2}[/\\-.]\\d{2,4})|(\\d{1,2}[/\\-.]\\d{2,4})")
        val headerKeywords = listOf("ITEM", "DESCRIPTION", "PRODUCT", "NAME", "EXP", "EXPIRY", "BATCH", "QTY", "PRICE", "MRP", "RATE", "AMOUNT")

        for (rowLines in rows) {
            rowLines.sortBy { it.boundingBox?.left ?: 0 }
            val rowText = rowLines.joinToString(" ") { it.text }.uppercase()
            if (headerKeywords.count { rowText.contains(it) } > 3) continue

            var rowDate = ""
            var dateIndex = -1
            for (i in rowLines.indices) {
                val matcher = datePattern.matcher(rowLines[i].text)
                if (matcher.find()) {
                    rowDate = normalizeDate(matcher.group())
                    dateIndex = i
                    break
                }
            }

            if (rowDate.isNotEmpty()) {
                val nameCandidates = rowLines.filterIndexed { index, line -> 
                    index != dateIndex && line.text.length > 2 && line.text.any { it.isLetter() }
                }
                if (nameCandidates.isNotEmpty()) {
                    val bestName = nameCandidates.maxByOrNull { it.boundingBox?.width() ?: 0 }?.text ?: ""
                    if (bestName.length > 3) items.add(ScannedItem(bestName, rowDate))
                }
            }
        }
        return items.distinctBy { it.name + it.expiry }
    }

    private fun normalizeDate(raw: String): String {
        val parts = raw.split(Regex("[/\\-.]"))
        return when (parts.size) {
            2 -> "01/${parts[0].padStart(2, '0')}/20${parts[1].takeLast(2)}"
            3 -> "${parts[0].padStart(2, '0')}/${parts[1].padStart(2, '0')}/20${parts[2].takeLast(2)}"
            else -> raw
        }
    }
}
