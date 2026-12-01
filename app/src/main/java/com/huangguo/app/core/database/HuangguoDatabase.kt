package com.huangguo.app.core.database

import androidx.room.Database
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "followed_dramas")
data class FollowedDramaEntity(
    @PrimaryKey val dramaId: String,
    val title: String,
    val posterUrl: String,
    val category: String,
    val genresJson: String,
    val totalEpisodes: Int,
    val updatedEpisodes: Int,
    val status: String,
    val tagline: String,
    val studio: String,
    val synopsis: String,
    val addedAt: Long,
    val updatedAt: Long
)

@Entity(tableName = "watch_history")
data class WatchHistoryEntity(
    @PrimaryKey val dramaId: String,
    val episodeNumber: Int,
    val progressSeconds: Double,
    val durationSeconds: Double,
    val updatedAt: Long,
    val title: String,
    val posterUrl: String,
    val category: String,
    val totalEpisodes: Int,
    val updatedEpisodes: Int,
    val genresJson: String,
    val status: String
)

@Entity(tableName = "search_history")
data class SearchHistoryEntity(
    @PrimaryKey val term: String,
    val updatedAt: Long
)

@Entity(tableName = "liked_episodes")
data class LikedEpisodeEntity(
    @PrimaryKey val key: String, // "$dramaId:$episodeNumber"
    val likedAt: Long
)

@Entity(tableName = "download_episodes")
data class DownloadEpisodeEntity(
    @PrimaryKey val id: String, // "$dramaId:$episodeNumber"
    val dramaId: String,
    val episodeNumber: Int,
    val episodeTitle: String,
    val dramaTitle: String,
    val dramaPosterUrl: String,
    val streamUrl: String,
    val status: Int,
    val percent: Float,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val errorMessage: String? = null,
    val createdAt: Long,
    val updatedAt: Long
)

@Dao
interface FollowedDramaDao {
    @Query("SELECT * FROM followed_dramas ORDER BY addedAt DESC")
    fun observeAll(): Flow<List<FollowedDramaEntity>>

    @Query("SELECT * FROM followed_dramas WHERE dramaId = :dramaId LIMIT 1")
    suspend fun getById(dramaId: String): FollowedDramaEntity?

    @Query("SELECT * FROM followed_dramas WHERE dramaId IN (:dramaIds)")
    suspend fun getByIds(dramaIds: List<String>): List<FollowedDramaEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FollowedDramaEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<FollowedDramaEntity>)

    @Query("DELETE FROM followed_dramas WHERE dramaId = :dramaId")
    suspend fun deleteById(dramaId: String)
}

@Dao
interface WatchHistoryDao {
    @Query("SELECT * FROM watch_history ORDER BY updatedAt DESC LIMIT 50")
    fun observeAll(): Flow<List<WatchHistoryEntity>>

    @Query("SELECT * FROM watch_history WHERE dramaId = :dramaId LIMIT 1")
    suspend fun getById(dramaId: String): WatchHistoryEntity?

    @Query("SELECT * FROM watch_history WHERE dramaId IN (:dramaIds)")
    suspend fun getByIds(dramaIds: List<String>): List<WatchHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: WatchHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<WatchHistoryEntity>)

    @Query("DELETE FROM watch_history WHERE dramaId = :dramaId")
    suspend fun deleteById(dramaId: String)

    @Query("DELETE FROM watch_history")
    suspend fun clearAll()
}

@Dao
interface SearchHistoryDao {
    @Query("SELECT * FROM search_history ORDER BY updatedAt DESC LIMIT 12")
    fun observeAll(): Flow<List<SearchHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SearchHistoryEntity)

    @Query("DELETE FROM search_history WHERE term = :term")
    suspend fun deleteTerm(term: String)

    @Query("DELETE FROM search_history")
    suspend fun clearAll()
}

@Dao
interface LikedEpisodeDao {
    @Query("SELECT `key` FROM liked_episodes")
    fun observeKeys(): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM liked_episodes WHERE `key` = :key")
    suspend fun exists(key: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: LikedEpisodeEntity)

    @Query("DELETE FROM liked_episodes WHERE `key` = :key")
    suspend fun delete(key: String)
}

@Dao
interface DownloadEpisodeDao {
    @Query("SELECT * FROM download_episodes ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEpisodeEntity>>

    @Query("SELECT * FROM download_episodes ORDER BY createdAt DESC")
    suspend fun getAllOnce(): List<DownloadEpisodeEntity>

    @Query("SELECT * FROM download_episodes WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadEpisodeEntity?

    @Query("SELECT * FROM download_episodes WHERE dramaId = :dramaId ORDER BY episodeNumber ASC")
    fun observeByDrama(dramaId: String): Flow<List<DownloadEpisodeEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadEpisodeEntity)

    @Query("UPDATE download_episodes SET status = :status, percent = :percent, bytesDownloaded = :bytes, totalBytes = :total, errorMessage = :error, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateProgress(
        id: String,
        status: Int,
        percent: Float,
        bytes: Long,
        total: Long,
        error: String?,
        updatedAt: Long
    )

    @Query("DELETE FROM download_episodes WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM download_episodes WHERE dramaId = :dramaId")
    suspend fun deleteByDramaId(dramaId: String)
}

@Database(
    entities = [
        FollowedDramaEntity::class,
        WatchHistoryEntity::class,
        SearchHistoryEntity::class,
        LikedEpisodeEntity::class,
        DownloadEpisodeEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class HuangguoDatabase : RoomDatabase() {
    abstract fun followedDramaDao(): FollowedDramaDao
    abstract fun watchHistoryDao(): WatchHistoryDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun likedEpisodeDao(): LikedEpisodeDao
    abstract fun downloadEpisodeDao(): DownloadEpisodeDao
}
