package com.reelbox.data

import android.content.Context
import androidx.room.*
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

@Dao
interface SiteAddressDao {
    @Query("SELECT * FROM site_address WHERE siteId = :siteId ORDER BY isActive DESC, id DESC")
    fun observe(siteId: String): Flow<List<SiteAddress>>
    @Query("SELECT * FROM site_address WHERE siteId = :siteId AND isActive = 1 LIMIT 1")
    suspend fun active(siteId: String): SiteAddress?
    @Insert suspend fun insert(a: SiteAddress): Long
    @Query("UPDATE site_address SET isActive = (id = :id) WHERE siteId = :siteId")
    suspend fun setActive(siteId: String, id: Long)
    @Delete suspend fun delete(a: SiteAddress)
}

@Database(entities = [SiteAddress::class], version = 1, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun siteAddressDao(): SiteAddressDao
    companion object {
        fun create(c: Context) = Room.databaseBuilder(c, AppDb::class.java, "reelbox.db").build()
    }
}
