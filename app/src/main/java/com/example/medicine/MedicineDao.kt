package com.example.medicine

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface MedicineDao {

    @Insert
    suspend fun insert(medicine: Medicine)

    @Query("SELECT * FROM medicines ORDER BY expiryDate ASC")
    suspend fun getAll(): List<Medicine>

    @Query("DELETE FROM medicines WHERE id = :id")
    suspend fun deleteById(id: Int)
}