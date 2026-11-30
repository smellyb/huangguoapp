package com.huangguo.app.data.repository

import com.huangguo.app.core.database.DownloadEpisodeEntity
import com.huangguo.app.core.database.FollowedDramaEntity
import com.huangguo.app.core.database.HuangguoDatabase
import com.huangguo.app.core.database.LikedEpisodeEntity
import com.huangguo.app.core.database.SearchHistoryEntity
import com.huangguo.app.core.database.WatchHistoryEntity
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.DramaCategory
import com.huangguo.app.data.model.Episode
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

class LibraryRepository(
    private val db: HuangguoDatabase,
    private val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
) {
    val followedFlow: Flow<List<FollowedDramaEntity>> = db.followedDramaDao().observeAll()
    val watchHistoryFlow: Flow<List<WatchHistoryEntity>> = db.watchHistoryDao().observeAll()
    val searchHistoryFlow: Flow<List<SearchHistoryEntity>> = db.searchHistoryDao().observeAll()
    val likedKeysFlow: Flow<List<String>> = db.likedEpisodeDao().observeKeys()
    val downloadsFlow: Flow<List<DownloadEpisodeEntity>> = db.downloadEpisodeDao().observeAll()

    suspend fun toggleFollow(drama: Drama): Boolean {
        val existing = db.followedDramaDao().getById(drama.id)
        return if (existing != null) {
            db.followedDramaDao().deleteById(drama.id)
            false
        } else {
            val now = System.currentTimeMillis()
            db.followedDramaDao().upsert(
                FollowedDramaEntity(
                    dramaId = drama.id,
                    title = drama.title,
                    posterUrl = drama.posterUrl,
                    category = drama.category.displayName,
                    genresJson = json.encodeToString(ListSerializer(String.serializer()), drama.genres),
                    totalEpisodes = drama.totalEpisodes,
                    updatedEpisodes = drama.updatedEpisodes,
                    status = drama.status,
                    tagline = drama.tagline,
                    studio = drama.studio,
                    synopsis = drama.synopsis,
                    addedAt = now,
                    updatedAt = now
                )
            )
            true
        }
    }

    suspend fun refreshFollowedSnapshots(dramas: List<Drama>) {
        if (dramas.isEmpty()) return
        val updates = mutableListOf<FollowedDramaEntity>()
        val historyUpdates = mutableListOf<WatchHistoryEntity>()
        val now = System.currentTimeMillis()

        for (drama in dramas) {
            db.followedDramaDao().getById(drama.id)?.let { existing ->
                updates += existing.copy(
                    title = drama.title.ifBlank { existing.title },
                    posterUrl = drama.posterUrl.ifBlank { existing.posterUrl },
                    category = drama.category.displayName,
                    genresJson = if (drama.genres.isNotEmpty()) {
                        json.encodeToString(ListSerializer(String.serializer()), drama.genres)
                    } else existing.genresJson,
                    totalEpisodes = maxOf(existing.totalEpisodes, drama.totalEpisodes),
                    updatedEpisodes = maxOf(existing.updatedEpisodes, drama.updatedEpisodes),
                    status = drama.status,
                    tagline = drama.tagline.ifBlank { existing.tagline },
                    studio = drama.studio.ifBlank { existing.studio },
                    synopsis = drama.synopsis.ifBlank { existing.synopsis },
                    updatedAt = now
                )
            }
            db.watchHistoryDao().getById(drama.id)?.let { hist ->
                historyUpdates += hist.copy(
                    title = drama.title.ifBlank { hist.title },
                    posterUrl = drama.posterUrl.ifBlank { hist.posterUrl },
                    category = drama.category.displayName,
                    totalEpisodes = maxOf(hist.totalEpisodes, drama.totalEpisodes),
                    updatedEpisodes = maxOf(hist.updatedEpisodes, drama.updatedEpisodes),
                    status = drama.status
                )
            }
        }

        if (updates.isNotEmpty()) db.followedDramaDao().upsertAll(updates)
        if (historyUpdates.isNotEmpty()) db.watchHistoryDao().upsertAll(historyUpdates)
    }

    suspend fun recordProgress(
        drama: Drama,
        episodeNumber: Int,
        progressSeconds: Double,
        durationSeconds: Double
    ) {
        val now = System.currentTimeMillis()
        db.watchHistoryDao().upsert(
            WatchHistoryEntity(
                dramaId = drama.id,
                episodeNumber = episodeNumber.coerceAtLeast(1),
                progressSeconds = progressSeconds.coerceAtLeast(0.0),
                durationSeconds = durationSeconds.coerceAtLeast(1.0),
                updatedAt = now,
                title = drama.title,
                posterUrl = drama.posterUrl,
                category = drama.category.displayName,
                totalEpisodes = drama.totalEpisodes,
                updatedEpisodes = drama.updatedEpisodes,
                genresJson = json.encodeToString(ListSerializer(String.serializer()), drama.genres),
                status = drama.status
            )
        )
    }

    suspend fun removeHistoryItem(dramaId: String) = db.watchHistoryDao().deleteById(dramaId)
    suspend fun clearHistory() = db.watchHistoryDao().clearAll()

    suspend fun addSearchTerm(term: String) {
        val clean = term.trim()
        if (clean.isEmpty()) return
        db.searchHistoryDao().upsert(SearchHistoryEntity(clean, System.currentTimeMillis()))
    }

    suspend fun removeSearchTerm(term: String) = db.searchHistoryDao().deleteTerm(term)
    suspend fun clearSearchHistory() = db.searchHistoryDao().clearAll()

    suspend fun toggleLikeEpisode(dramaId: String, episodeNumber: Int): Boolean {
        val key = "$dramaId:$episodeNumber"
        return if (db.likedEpisodeDao().exists(key) > 0) {
            db.likedEpisodeDao().delete(key)
            false
        } else {
            db.likedEpisodeDao().insert(LikedEpisodeEntity(key, System.currentTimeMillis()))
            true
        }
    }

    fun followedEntityToDrama(entity: FollowedDramaEntity): Drama {
        val genres = runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), entity.genresJson)
        }.getOrDefault(emptyList())
        val epCount = maxOf(entity.totalEpisodes, entity.updatedEpisodes, 1)
        return Drama(
            id = entity.dramaId,
            title = entity.title,
            tagline = entity.tagline.ifBlank { genres.take(3).joinToString(" · ") },
            category = DramaCategory.fromName(entity.category),
            genres = genres,
            posterUrl = entity.posterUrl,
            heroUrl = entity.posterUrl,
            status = entity.status,
            totalEpisodes = epCount,
            updatedEpisodes = maxOf(entity.updatedEpisodes, 1),
            studio = entity.studio,
            synopsis = entity.synopsis,
            detailLoaded = false,
            episodes = (1..epCount).map { Episode(it, "第 $it 集", 90, entity.posterUrl.ifEmpty { null }) }
        )
    }

    fun historyEntityToDrama(entity: WatchHistoryEntity): Drama {
        val genres = runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), entity.genresJson)
        }.getOrDefault(emptyList())
        val epCount = maxOf(entity.totalEpisodes, entity.updatedEpisodes, entity.episodeNumber, 1)
        return Drama(
            id = entity.dramaId,
            title = entity.title.ifBlank { "短剧 ${entity.dramaId}" },
            tagline = genres.take(3).joinToString(" · "),
            category = DramaCategory.fromName(entity.category),
            genres = genres,
            posterUrl = entity.posterUrl,
            heroUrl = entity.posterUrl,
            status = entity.status,
            totalEpisodes = epCount,
            updatedEpisodes = maxOf(entity.updatedEpisodes, entity.episodeNumber, 1),
            detailLoaded = false,
            episodes = (1..epCount).map { Episode(it, "第 $it 集", 90, entity.posterUrl.ifEmpty { null }) }
        )
    }

    companion object {
        /**
         * Determines whether a followed drama has genuine unseen episodes without fabricating numbers.
         */
        fun detectFollowUpdateBadge(
            liveDrama: Drama?,
            snapshot: FollowedDramaEntity,
            history: WatchHistoryEntity?
        ): String? {
            val latestEp = maxOf(
                liveDrama?.updatedEpisodes ?: 0,
                liveDrama?.totalEpisodes ?: 0,
                snapshot.updatedEpisodes
            )
            if (history != null) {
                return if (latestEp > history.episodeNumber) "有新集 · 更新至第 ${latestEp} 集" else null
            }
            if (liveDrama != null && liveDrama.updatedEpisodes > snapshot.updatedEpisodes && snapshot.updatedEpisodes > 0) {
                return "已更新至第 ${liveDrama.updatedEpisodes} 集"
            }
            return null
        }
    }
}
