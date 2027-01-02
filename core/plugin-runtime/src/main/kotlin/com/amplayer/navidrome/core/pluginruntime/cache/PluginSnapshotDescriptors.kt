package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import java.time.Instant
import java.time.ZoneId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

internal class PluginSnapshotDescriptors(
    private val clockMs: () -> Long,
    private val zoneIdProvider: () -> ZoneId,
) {
    val homeFeed = SnapshotSlotDescriptor(
        slot = SnapshotSlot.HOME_FEED,
        serializer = SnapshotHomeFeedDto.serializer(),
        ttlKind = CacheResourceKind.HOME_DYNAMIC_FEED,
        toDto = { feed: PluginHomeShelfFeed, sanitize -> feed.toDto(sanitize) },
        toDomain = { pluginId, dto -> dto.toDomain(ServerId.forPlugin(pluginId)) },
    )

    val dailyRecommendSongs = SnapshotSlotDescriptor(
        slot = SnapshotSlot.DAILY_RECOMMEND_SONGS,
        serializer = SnapshotDailyRecommendSongsDto.serializer(),
        ttlKind = CacheResourceKind.HOME_DYNAMIC_FEED,
        toDto = { daily: PluginDailyRecommendSongs, sanitize -> daily.toDto(sanitize) },
        toDomain = { pluginId, dto -> dto.toDomain(ServerId.forPlugin(pluginId)) },
        postCheckFreshness = { loaded ->
            val zone = zoneIdProvider()
            val savedDay = Instant.ofEpochMilli(loaded.savedAtEpochMs).atZone(zone).minusHours(4L).toLocalDate()
            val nowDay = Instant.ofEpochMilli(clockMs()).atZone(zone).minusHours(4L).toLocalDate()
            if (savedDay == nowDay) loaded else loaded.copy(isFresh = false)
        },
    )

    val userPlaylists = SnapshotSlotDescriptor(
        slot = SnapshotSlot.USER_PLAYLISTS,
        serializer = SnapshotUserPlaylistsDto.serializer(),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        shouldSave = { page: PluginUserPlaylistsPage -> page.page == 1 },
        toDto = { page, sanitize -> page.toDto(sanitize) },
        toDomain = { pluginId, dto -> dto.toDomain(ServerId.forPlugin(pluginId)) },
    )

    val savedAlbums = SnapshotSlotDescriptor(
        slot = SnapshotSlot.SAVED_ALBUMS,
        serializer = SnapshotCatalogPageDto.serializer(SnapshotAlbumDto.serializer()),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        shouldSave = { page: PluginCatalogPage<Album> -> page.page == 1 },
        toDto = { page, sanitize ->
            SnapshotCatalogPageDto(items = page.items.map { it.toDto(sanitize) }, isEnd = page.isEnd)
        },
        toDomain = { pluginId, dto ->
            val sid = ServerId.forPlugin(pluginId)
            PluginCatalogPage(items = dto.items.mapNotNull { it.toDomain(sid) }.toImmutableList(), page = 1, isEnd = dto.isEnd)
        },
    )

    val followedArtists = SnapshotSlotDescriptor(
        slot = SnapshotSlot.FOLLOWED_ARTISTS,
        serializer = SnapshotCatalogPageDto.serializer(SnapshotArtistDto.serializer()),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        shouldSave = { page: PluginCatalogPage<Artist> -> page.page == 1 },
        toDto = { page, sanitize ->
            SnapshotCatalogPageDto(items = page.items.map { it.toDto(sanitize) }, isEnd = page.isEnd)
        },
        toDomain = { pluginId, dto ->
            val sid = ServerId.forPlugin(pluginId)
            PluginCatalogPage(items = dto.items.mapNotNull { it.toDomain(sid) }.toImmutableList(), page = 1, isEnd = dto.isEnd)
        },
    )

    val likedSongs = SnapshotSlotDescriptor(
        slot = SnapshotSlot.LIKED_SONGS,
        serializer = SnapshotCatalogPageDto.serializer(SnapshotSongDto.serializer()),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        shouldSave = { page: PluginCatalogPage<Song> -> page.page == 1 },
        toDto = { page, sanitize ->
            SnapshotCatalogPageDto(items = page.items.map { it.toDto(sanitize) }, isEnd = page.isEnd)
        },
        toDomain = { pluginId, dto ->
            val sid = ServerId.forPlugin(pluginId)
            PluginCatalogPage(items = dto.items.mapNotNull { it.toDomain(sid) }.toImmutableList(), page = 1, isEnd = dto.isEnd)
        },
    )

    val likedSongIds = SnapshotSlotDescriptor(
        slot = SnapshotSlot.LIKED_SONG_IDS,
        serializer = ListSerializer(String.serializer()),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        toDto = { ids: ImmutableSet<String>, _ -> ids.toList() },
        toDomain = { _, list -> list.toImmutableSet() },
    )

    val subscribedPodcasts = SnapshotSlotDescriptor(
        slot = SnapshotSlot.SUBSCRIBED_PODCASTS,
        serializer = SnapshotCatalogPageDto.serializer(SnapshotPodcastDto.serializer()),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        shouldSave = { page: PluginCatalogPage<Podcast> -> page.page == 1 },
        toDto = { page, sanitize ->
            SnapshotCatalogPageDto(items = page.items.map { it.toDto(sanitize) }, isEnd = page.isEnd)
        },
        toDomain = { pluginId, dto ->
            val sid = ServerId.forPlugin(pluginId)
            PluginCatalogPage(items = dto.items.mapNotNull { it.toDomain(sid) }.toImmutableList(), page = 1, isEnd = dto.isEnd)
        },
    )

    val episodeResume = SnapshotSlotDescriptor(
        slot = SnapshotSlot.EPISODE_RESUME,
        serializer = ListSerializer(SnapshotEpisodeResumeDto.serializer()),
        ttlKind = null,
        toDto = { map: Map<String, EpisodeResumeProgress>, _ ->
            map.values
                .sortedByDescending { it.updatedAtMs }
                .take(PluginSnapshotCacheStore.MAX_EPISODE_RESUME_ENTRIES)
                .map { it.toDto() }
        },
        toDomain = { _, dtos ->
            LinkedHashMap<String, EpisodeResumeProgress>(dtos.size).apply {
                for (dto in dtos) {
                    val domain = dto.toDomain() ?: continue
                    put(domain.episodeId, domain)
                    if (size >= PluginSnapshotCacheStore.MAX_EPISODE_RESUME_ENTRIES) break
                }
            }
        },
    )

    val recentCollections = SnapshotSlotDescriptor(
        slot = SnapshotSlot.RECENT_COLLECTIONS,
        serializer = ListSerializer(SnapshotShelfItemDto.serializer()),
        ttlKind = null,
        toDto = { list: ImmutableList<PluginShelfItem>, sanitize -> list.map { it.toDto(sanitize) } },
        toDomain = { pluginId, dtos ->
            val sid = ServerId.forPlugin(pluginId)
            dtos.mapNotNull { it.toDomain(sid) }
                .take(PluginSnapshotCacheStore.MAX_RECENT_COLLECTIONS)
                .toImmutableList()
        },
    )
}
