package com.example.medicine


import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.coroutineScope

class ExpiryWorker(
    context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result = coroutineScope {
        val dao = MedicineDatabase.getDatabase(applicationContext).medicineDao()
        val medicines = dao.getAll()
        val now = System.currentTimeMillis()

        for (m in medicines) {
            val daysLeft = (m.expiryDate - now) / (1000 * 60 * 60 * 24)
            if (daysLeft == 60L || daysLeft == 7L) {
                NotificationUtil.show(
                    applicationContext,
                    "Expiry Alert",
                    "${m.name} expires in $daysLeft days (Qty: ${m.quantity})"
                )
            }
        }
        Result.success()
    }
}
