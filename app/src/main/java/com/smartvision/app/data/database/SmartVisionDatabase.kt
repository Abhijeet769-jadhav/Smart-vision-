package com.smartvision.app.data.database

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "diagnostic_logs")
data class DiagnosticLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val epochMs: Long,
    val severity: String,
    val message: String,
    val isSimulated: Boolean
)

@Entity(tableName = "recent_destinations")
data class RecentDestinationEntity(
    @PrimaryKey val name: String,
    val subtitle: String,
    val latitude: Double,
    val longitude: Double,
    val lastUsedMs: Long
)

@Dao
interface DiagnosticLogDao {
    @Query("SELECT * FROM diagnostic_logs ORDER BY id DESC LIMIT :limit")
    fun observeRecentLogs(limit: Int = 200): Flow<List<DiagnosticLogEntity>>

    @Insert
    suspend fun insert(log: DiagnosticLogEntity)

    @Query("DELETE FROM diagnostic_logs")
    suspend fun clearAll()
}

@Dao
interface RecentDestinationDao {
    @Query("SELECT * FROM recent_destinations ORDER BY lastUsedMs DESC LIMIT 10")
    fun observeRecent(): Flow<List<RecentDestinationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(destination: RecentDestinationEntity)

    @Query("DELETE FROM recent_destinations")
    suspend fun clearAll()
}

@Database(
    entities = [DiagnosticLogEntity::class, RecentDestinationEntity::class],
    version = 1,
    exportSchema = false
)
abstract class SmartVisionDatabase : RoomDatabase() {
    abstract fun diagnosticLogDao(): DiagnosticLogDao
    abstract fun recentDestinationDao(): RecentDestinationDao
}
