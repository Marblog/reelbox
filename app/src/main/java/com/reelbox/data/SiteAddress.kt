package com.reelbox.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "site_address")
data class SiteAddress(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val siteId: String,
    val baseUrl: String,
    val isActive: Boolean = false,
    val lastStatus: String = "",
    val lastCheckTime: Long = 0,
)

@Entity(tableName = "favorite")
data class Favorite(
    @PrimaryKey val pageUrl: String,
    val siteId: String,
    val title: String,
    val cover: String?,
    val time: Long,
)

@Entity(tableName = "history")
data class History(
    @PrimaryKey val pageUrl: String,
    val siteId: String,
    val title: String,
    val cover: String?,
    val time: Long,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
)

@Entity(tableName = "download_task")
data class DownloadTask(
    @PrimaryKey val fileName: String,
    val title: String,
    val url: String,
    val referer: String?,
    val status: String, // RUNNING, PAUSED, FAILED, COMPLETED
    val progress: Int = 0,
    val error: String? = null,
    val time: Long = System.currentTimeMillis(),
)

@Dao
interface SiteAddressDao {
    @Query("SELECT * FROM site_address WHERE siteId = :siteId ORDER BY isActive DESC, id DESC")
    fun observe(siteId: String): Flow<List<SiteAddress>>

    @Query("SELECT * FROM site_address WHERE siteId = :siteId AND isActive = 1 LIMIT 1")
    suspend fun active(siteId: String): SiteAddress?

    @Query("SELECT * FROM site_address WHERE siteId = :siteId AND isActive = 0 ORDER BY id DESC")
    suspend fun others(siteId: String): List<SiteAddress>

    @Insert
    suspend fun insert(a: SiteAddress): Long

    @Query("UPDATE site_address SET isActive = (id = :id) WHERE siteId = :siteId")
    suspend fun setActive(siteId: String, id: Long)

    @Delete
    suspend fun delete(a: SiteAddress)
}

@Dao
interface LibraryDao {
    @Query("SELECT * FROM favorite ORDER BY time DESC")
    fun favorites(): Flow<List<Favorite>>

    @Query("SELECT COUNT(*) > 0 FROM favorite WHERE pageUrl = :url")
    fun isFavorite(url: String): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addFavorite(f: Favorite)

    @Query("DELETE FROM favorite WHERE pageUrl = :url")
    suspend fun removeFavorite(url: String)

    @Query("SELECT * FROM history ORDER BY time DESC LIMIT 200")
    fun history(): Flow<List<History>>

    @Query("SELECT * FROM history WHERE pageUrl = :url LIMIT 1")
    suspend fun getHistory(url: String): History?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addHistory(h: History)

    @Query("UPDATE history SET positionMs = :positionMs, durationMs = :durationMs, time = :time WHERE pageUrl = :url")
    suspend fun updateProgress(url: String, positionMs: Long, durationMs: Long, time: Long = System.currentTimeMillis())

    @Query("DELETE FROM history")
    suspend fun clearHistory()
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM download_task ORDER BY time DESC")
    fun observeAll(): Flow<List<DownloadTask>>

    @Query("SELECT * FROM download_task WHERE fileName = :fileName LIMIT 1")
    suspend fun get(fileName: String): DownloadTask?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: DownloadTask)

    @Query("UPDATE download_task SET status = :status, progress = :progress, error = :error WHERE fileName = :fileName")
    suspend fun updateState(fileName: String, status: String, progress: Int, error: String? = null)

    @Query("DELETE FROM download_task WHERE fileName = :fileName")
    suspend fun delete(fileName: String)
}

@Database(entities = [SiteAddress::class, Favorite::class, History::class, DownloadTask::class], version = 3, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun siteAddressDao(): SiteAddressDao
    abstract fun libraryDao(): LibraryDao
    abstract fun downloadDao(): DownloadDao

    companion object {
        private val M1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (t in listOf("favorite", "history")) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `$t` (`pageUrl` TEXT NOT NULL, `siteId` TEXT NOT NULL, `title` TEXT NOT NULL, `cover` TEXT, `time` INTEGER NOT NULL, PRIMARY KEY(`pageUrl`))")
                }
            }
        }
        private val M2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `history` ADD COLUMN `positionMs` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `history` ADD COLUMN `durationMs` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `download_task` (" +
                        "`fileName` TEXT NOT NULL, `title` TEXT NOT NULL, `url` TEXT NOT NULL, " +
                        "`referer` TEXT, `status` TEXT NOT NULL, `progress` INTEGER NOT NULL, " +
                        "`error` TEXT, `time` INTEGER NOT NULL, PRIMARY KEY(`fileName`))"
                )
            }
        }

        fun create(c: Context) = Room.databaseBuilder(c, AppDb::class.java, "reelbox.db")
            .addMigrations(M1_2, M2_3)
            .build()
    }
}
