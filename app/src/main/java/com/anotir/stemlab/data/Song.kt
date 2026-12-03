package com.anotir.stemlab.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

enum class SongStatus { QUEUED, PROCESSING, READY, FAILED }

@Entity(tableName = "songs")
data class Song(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val status: SongStatus,
    val stage: String? = null,
    val progress: Float = 0f,
    val durationMs: Long = 0L,
    val error: String? = null,
    val processingMs: Long = 0L,
    /** [com.anotir.stemlab.separation.EngineType] name. */
    @ColumnInfo(defaultValue = "FAST") val engine: String = "FAST",
    /** Detected key: pitch class 0..11, or -1 if not analysed yet. */
    @ColumnInfo(defaultValue = "-1") val keyRoot: Int = -1,
    @ColumnInfo(defaultValue = "0") val keyMinor: Boolean = false,
    /** True as soon as some stems can be played, even while the rest is still being separated. */
    @ColumnInfo(defaultValue = "0") val playable: Boolean = false,
)

class Converters {
    @TypeConverter fun fromStatus(s: SongStatus): String = s.name
    @TypeConverter fun toStatus(s: String): SongStatus = SongStatus.valueOf(s)
}

@Dao
interface SongDao {
    @Query("SELECT * FROM songs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<Song>>

    @Query("SELECT * FROM songs WHERE id = :id")
    fun observe(id: String): Flow<Song?>

    @Query("SELECT * FROM songs WHERE id = :id")
    suspend fun get(id: String): Song?

    @Insert
    suspend fun insert(song: Song)

    @Query("UPDATE songs SET status = :status, stage = :stage, progress = :progress, error = :error WHERE id = :id")
    suspend fun updateState(id: String, status: SongStatus, stage: String?, progress: Float, error: String?)

    @Query("UPDATE songs SET durationMs = :durationMs WHERE id = :id")
    suspend fun updateDuration(id: String, durationMs: Long)

    @Query("UPDATE songs SET processingMs = :ms WHERE id = :id")
    suspend fun updateProcessingTime(id: String, ms: Long)

    @Query("UPDATE songs SET playable = :playable WHERE id = :id")
    suspend fun setPlayable(id: String, playable: Boolean)

    @Query("UPDATE songs SET keyRoot = :root, keyMinor = :minor WHERE id = :id")
    suspend fun setKey(id: String, root: Int, minor: Boolean)

    @Query("UPDATE songs SET engine = :engine WHERE id = :id")
    suspend fun setEngine(id: String, engine: String)

    @Query("UPDATE songs SET title = :title WHERE id = :id")
    suspend fun rename(id: String, title: String)

    @Query("DELETE FROM songs WHERE id = :id")
    suspend fun delete(id: String)
}

@Database(entities = [Song::class], version = 4, exportSchema = true)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun songs(): SongDao

    companion object {
        fun create(context: Context) =
            Room.databaseBuilder(context, AppDatabase::class.java, "stemlab.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()

        /** v2 adds the separation engine; songs separated before it used Spleeter ("FAST"). */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE songs ADD COLUMN engine TEXT NOT NULL DEFAULT 'FAST'")
            }
        }

        /** v3 stores the detected musical key. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE songs ADD COLUMN keyRoot INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE songs ADD COLUMN keyMinor INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v4 lets partially separated songs be opened; finished songs are playable. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE songs ADD COLUMN playable INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE songs SET playable = 1 WHERE status = 'READY'")
            }
        }
    }
}
