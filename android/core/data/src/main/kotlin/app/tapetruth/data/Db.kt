package app.tapetruth.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

enum class SyncStatus { PENDING, COMPLETE, FAILED }

@Entity(tableName = "inspection")
data class InspectionEntity(
    @PrimaryKey val id: String,
    val plate: String,
    val lat: Double?,
    val lng: Double?,
    val capturedAtMs: Long,
    val overallVerdict: String,
    val thresholdVersion: String,
    val correctsId: String?,
    val record: String,          // exact signed bytes
    val recordHash: String,
    val signature: String,
    val deviceId: String,
    val syncStatus: SyncStatus = SyncStatus.PENDING,
    val syncError: String? = null,
    val serverReceivedAt: String? = null,
)

@Entity(
    tableName = "measurement",
    foreignKeys = [ForeignKey(entity = InspectionEntity::class, parentColumns = ["id"], childColumns = ["inspectionId"])],
    indices = [Index("inspectionId")],
)
data class MeasurementEntity(
    @PrimaryKey val id: String,
    val inspectionId: String,
    val side: String,
    val tapeColour: String,
    val ratio: Double?,
    val estRa: Double?,
    val verdict: String,
    val reason: String?,
    val frameOffPath: String,
    val frameOnPath: String,
)

data class InspectionWithMeasurements(
    @Embedded val inspection: InspectionEntity,
    @Relation(parentColumn = "id", entityColumn = "inspectionId") val measurements: List<MeasurementEntity>,
)

/** Append-only: no query here changes a record's content; only its sync bookkeeping. */
@Dao
interface InspectionDao {
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertInspection(i: InspectionEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertMeasurements(m: List<MeasurementEntity>)

    @Transaction
    suspend fun insert(i: InspectionEntity, m: List<MeasurementEntity>) { insertInspection(i); insertMeasurements(m) }

    @Transaction
    @Query("""SELECT * FROM inspection WHERE plate LIKE '%' || :plate || '%'
              AND (:verdict IS NULL OR overallVerdict = :verdict) ORDER BY capturedAtMs DESC""")
    fun observe(plate: String, verdict: String?): Flow<List<InspectionWithMeasurements>>

    @Transaction
    @Query("SELECT * FROM inspection WHERE syncStatus = 'PENDING' ORDER BY capturedAtMs")
    suspend fun pending(): List<InspectionWithMeasurements>

    @Query("SELECT COUNT(*) FROM inspection WHERE syncStatus != 'COMPLETE'")
    fun unsyncedCount(): Flow<Int>

    @Query("UPDATE inspection SET syncStatus = 'PENDING', syncError = NULL WHERE syncStatus = 'FAILED'")
    suspend fun retryFailed()

    @Query("UPDATE inspection SET syncStatus = :status, syncError = :error, serverReceivedAt = :receivedAt WHERE id = :id")
    suspend fun updateSync(id: String, status: SyncStatus, error: String?, receivedAt: String?)
}

@Database(entities = [InspectionEntity::class, MeasurementEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun inspections(): InspectionDao
}
