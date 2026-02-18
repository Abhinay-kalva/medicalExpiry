package com.example.medicine

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var dao: MedicineDao
    private lateinit var listView: ListView
    private lateinit var adapter: MedicineAdapter
    private val medicines = mutableListOf<Medicine>()

    private val stripScannerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val name = result.data?.getStringExtra("medicineName") ?: ""
            val expiry = result.data?.getStringExtra("expiryDate") ?: ""
            findViewById<EditText>(R.id.etName).setText(name)
            findViewById<EditText>(R.id.etExpiry).setText(expiry)
        }
    }

    private val reportScannerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val scannedItems = result.data?.getParcelableArrayListExtra<ScannedItem>("scannedItems")
            if (scannedItems != null) {
                showPreviewDialog(scannedItems)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        dao = MedicineDatabase.getDatabase(this).medicineDao()
        listView = findViewById(R.id.listView)
        adapter = MedicineAdapter(medicines) { medicine -> showDeleteDialog(medicine) }
        listView.adapter = adapter

        findViewById<Button>(R.id.btnSave).setOnClickListener { saveManualEntry() }
        findViewById<LinearLayout>(R.id.btnStripScan).setOnClickListener {
            stripScannerLauncher.launch(Intent(this, StripScannerActivity::class.java))
        }
        findViewById<LinearLayout>(R.id.btnReportScan).setOnClickListener {
            reportScannerLauncher.launch(Intent(this, ReportScannerActivity::class.java))
        }

        loadMedicines()
        scheduleWork()
    }

    private fun parseDateSafely(dateStr: String): Date? {
        val formats = listOf("dd/MM/yyyy", "MM/yyyy", "M/yyyy", "MM-yyyy", "M-yyyy", "MM.yyyy", "M.yyyy")
        for (format in formats) {
            try {
                val sdf = SimpleDateFormat(format, Locale.getDefault())
                sdf.isLenient = false
                val date = sdf.parse(dateStr)
                if (date != null) {
                    // Logic: If it's just month/year, set to 01 as the date
                    if (!format.startsWith("dd")) {
                        val cal = Calendar.getInstance()
                        cal.time = date
                        cal.set(Calendar.DAY_OF_MONTH, 1) // Always treat as 1st of the month
                        return cal.time
                    }
                    return date
                }
            } catch (e: Exception) {}
        }
        return null
    }

    private fun saveManualEntry() {
        val name = findViewById<EditText>(R.id.etName).text.toString().trim()
        val expiryStr = findViewById<EditText>(R.id.etExpiry).text.toString().trim()
        val qtyStr = findViewById<EditText>(R.id.etQty).text.toString().trim()

        if (name.isEmpty() || expiryStr.isEmpty() || qtyStr.isEmpty()) {
            Toast.makeText(this, "Please fill all fields", Toast.LENGTH_SHORT).show()
            return
        }

        val expiryDate = parseDateSafely(expiryStr)
        if (expiryDate == null) {
            Toast.makeText(this, "Invalid date format. Use MM/YYYY or DD/MM/YYYY", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            lifecycleScope.launch {
                dao.insert(Medicine(name = name, expiryDate = expiryDate.time, quantity = qtyStr.toInt()))
                clearFields()
                loadMedicines()
                Toast.makeText(this@MainActivity, "Saved!", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearFields() {
        findViewById<EditText>(R.id.etName).text.clear()
        findViewById<EditText>(R.id.etExpiry).text.clear()
        findViewById<EditText>(R.id.etQty).text.clear()
    }

    private fun showPreviewDialog(items: ArrayList<ScannedItem>) {
        val listView = ListView(this)
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_2, android.R.id.text1, items.map { "${it.name}\nExp: ${it.expiry}" })
        listView.adapter = adapter

        AlertDialog.Builder(this)
            .setTitle("Confirm Scanned Items")
            .setView(listView)
            .setPositiveButton("Add All") { _, _ -> saveScannedItems(items) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveScannedItems(items: List<ScannedItem>) {
        lifecycleScope.launch {
            items.forEach { item ->
                val date = parseDateSafely(item.expiry)
                if (date != null) {
                    dao.insert(Medicine(name = item.name, expiryDate = date.time, quantity = 1))
                }
            }
            loadMedicines()
            Toast.makeText(this@MainActivity, "Added ${items.size} items", Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadMedicines() {
        lifecycleScope.launch {
            medicines.clear()
            medicines.addAll(dao.getAll())
            medicines.sortBy { it.expiryDate }
            adapter.notifyDataSetChanged()
        }
    }

    private fun showDeleteDialog(medicine: Medicine) {
        AlertDialog.Builder(this)
            .setTitle("Delete")
            .setMessage("Remove ${medicine.name}?")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    dao.deleteById(medicine.id)
                    loadMedicines()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun scheduleWork() {
        val workRequest = PeriodicWorkRequestBuilder<ExpiryWorker>(1, TimeUnit.DAYS).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("expiryCheck", ExistingPeriodicWorkPolicy.KEEP, workRequest)
    }

    private class MedicineAdapter(
        private val medicines: List<Medicine>,
        private val onDelete: (Medicine) -> Unit
    ) : BaseAdapter() {
        private val sdf = SimpleDateFormat("MM/yyyy", Locale.getDefault())
        override fun getCount(): Int = medicines.size
        override fun getItem(position: Int): Medicine = medicines[position]
        override fun getItemId(position: Int): Long = medicines[position].id.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val context = parent.context
            val view = convertView ?: View.inflate(context, R.layout.medicine_list_item, null)
            val medicine = medicines[position]
            
            val nameText = view.findViewById<TextView>(R.id.tvName)
            val expiryText = view.findViewById<TextView>(R.id.tvExpiry)
            val daysLeftText = view.findViewById<TextView>(R.id.tvDaysLeft)

            nameText.text = medicine.name
            expiryText.text = "Expires: ${sdf.format(Date(medicine.expiryDate))}"

            val daysLeft = ((medicine.expiryDate - System.currentTimeMillis()) / (1000 * 60 * 60 * 24)).toInt()
            
            daysLeftText.text = when {
                daysLeft < 0 -> "Expired"
                daysLeft == 0 -> "Expires Today"
                else -> "$daysLeft Days Left"
            }
            
            daysLeftText.setTextColor(when {
                daysLeft < 0 -> Color.RED
                daysLeft <= 30 -> Color.parseColor("#FF8C00") // Orange
                else -> Color.parseColor("#28A745") // Green
            })

            view.setOnClickListener { onDelete(medicine) }
            return view
        }
    }
}
