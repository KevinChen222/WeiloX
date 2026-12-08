package com.amplayer.navidrome.core.playback.cache

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.ResolvedMediaUrl
import com.amplayer.navidrome.core.subsonic.ServerRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
class SubsonicResolvingDataSourceFactoryTest {

    @Test
    fun resolveCandidatesNonBlocking_usesBackgroundSyncedCacheWithoutCallingSuspendProvider() {
        val serverId = ServerId("srv-cache")
        val repo = FakeServerRepository(
            secrets = mapOf(serverId to "top-secret-key"),
        )
        val dispatcher = StandardTestDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val failOnSuspendProvider = object : CoverArtUrlProvider {
            override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? =
                error("Suspend coverArtUrlProvider must not be called on playback open path")

            override suspend fun buildStreamUrl(
                serverId: ServerId,
                songId: String,
                transcodeProfile: TranscodeProfile,
                timeOffsetSec: Int?,
                estimateContentLength: Boolean,
            ): String? = error("Suspend coverArtUrlProvider must not be called on playback open path")

            override suspend fun buildStreamCandidates(
                serverId: ServerId,
                songId: String,
                transcodeProfile: TranscodeProfile,
                timeOffsetSec: Int?,
                estimateContentLength: Boolean,
            ): List<ResolvedMediaUrl> =
                error("Suspend buildStreamCandidates must not be called on playback open path")
        }

        val factory = SubsonicResolvingDataSourceFactory(
            upstreamFactory = DataSource.Factory { RecordingDataSource() },
            coverArtUrlProvider = failOnSuspendProvider,
            serverRepository = repo,
            scope = scope,
        )

        val request = PlaybackStreamRequest(
            serverId = serverId,
            songId = "song-42",
            transcodeProfile = TranscodeProfile.WiFiDefault,
            timeOffsetSec = 15,
            estimateContentLength = true,
        )

        try {
            // Before servers emit: returns empty immediately (non-blocking) without touching suspend provider.
            assertTrue(factory.resolveCandidatesNonBlocking(request).isEmpty())

            val server = ServerConfig(
                id = serverId,
                name = "Home NAS",
                primaryUrl = "https://lan.example.com/navidrome",
                fallbackUrls = listOf("https://wan.example.com/navidrome"),
                username = "alice",
                authMode = AuthMode.OPEN_SUBSONIC_API_KEY,
                endpoints = listOf(
                    ServerEndpoint(id = "ep-lan", url = "https://lan.example.com/navidrome", enabled = true),
                    ServerEndpoint(id = "ep-wan", url = "https://wan.example.com/navidrome", enabled = true),
                ),
                routeMode = EndpointRouteMode.AUTO,
            )
            repo.setServers(listOf(server))
            dispatcher.scheduler.runCurrent()

            val candidates = factory.resolveCandidatesNonBlocking(request)
            assertEquals(listOf("ep-lan", "ep-wan"), candidates.map { it.endpointId })
            val parsed = candidates.first().url.toHttpUrl()
            assertEquals("song-42", parsed.queryParameter("id"))
            assertEquals("raw", parsed.queryParameter("format"))
            assertEquals("0", parsed.queryParameter("maxBitRate"))
            assertEquals("15", parsed.queryParameter("timeOffset"))
            assertEquals("true", parsed.queryParameter("estimateContentLength"))
            assertEquals("top-secret-key", parsed.queryParameter("apiKey"))

            // Promoting active failover endpoint in routeRuntimeStates reorders candidates synchronously.
            repo.setRouteRuntimeStates(
                mapOf(
                    serverId to ServerRouteRuntimeState(
                        serverId = serverId,
                        mode = EndpointRouteMode.AUTO,
                        activeEndpointId = "ep-wan",
                    ),
                ),
            )
            assertEquals(
                listOf("ep-wan", "ep-lan"),
                factory.resolveCandidatesNonBlocking(request).map { it.endpointId },
            )

            // LOCK_PINNED restricts candidates strictly to the locked endpoint.
            repo.setServers(
                listOf(
                    server.copy(
                        routeMode = EndpointRouteMode.LOCK_PINNED,
                        preferredEndpointId = "ep-lan",
                    ),
                ),
            )
            dispatcher.scheduler.runCurrent()
            assertEquals(
                listOf("ep-lan"),
                factory.resolveCandidatesNonBlocking(request).map { it.endpointId },
            )

            // Removing server from repository prunes cached auth immediately.
            repo.setServers(emptyList())
            dispatcher.scheduler.runCurrent()
            assertTrue(factory.resolveCandidatesNonBlocking(request).isEmpty())
        } finally {
            scope.cancel()
            dispatcher.scheduler.runCurrent()
        }
    }

    @Test
    fun resolveCandidatesNonBlocking_returnsEmptyAndThrowsIoExceptionOnColdCacheMiss() {
        val serverId = ServerId("srv-missing")
        val factory = SubsonicResolvingDataSourceFactory(
            upstreamFactory = DataSource.Factory { RecordingDataSource() },
            coverArtUrlProvider = object : CoverArtUrlProvider {
                override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
                override suspend fun buildStreamUrl(
                    serverId: ServerId,
                    songId: String,
                    transcodeProfile: TranscodeProfile,
                    timeOffsetSec: Int?,
                    estimateContentLength: Boolean,
                ): String? = null
            },
            serverRepository = null,
        )
        val request = PlaybackStreamRequest(serverId, "song-1", TranscodeProfile.WiFiDefault)
        val error = runCatching {
            factory.executeOpenWithFailover(request, factory.resolveCandidatesNonBlocking(request)) { 1L }
        }.exceptionOrNull()
        assertNotNull(error)
        assertTrue(error is IOException)
    }

    private class RecordingDataSource : BaseDataSource(true) {
        override fun open(dataSpec: DataSpec): Long = 0L
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = null
        override fun close() = Unit
    }

    private class FakeServerRepository(
        private val secrets: Map<ServerId, String>,
    ) : ServerRepository {
        private val _servers = MutableStateFlow<ImmutableList<ServerConfig>>(persistentListOf())
        private val _routeStates = MutableStateFlow<Map<ServerId, ServerRouteRuntimeState>>(emptyMap())

        override val servers: Flow<ImmutableList<ServerConfig>> = _servers
        override val activeServer: Flow<ServerConfig?> = _servers.map { it.firstOrNull { s -> s.isActive } ?: it.firstOrNull() }
        override val routeRuntimeStates: StateFlow<Map<ServerId, ServerRouteRuntimeState>> = _routeStates

        fun setServers(list: List<ServerConfig>) {
            _servers.value = list.toImmutableList()
        }

        fun setRouteRuntimeStates(states: Map<ServerId, ServerRouteRuntimeState>) {
            _routeStates.value = states
        }

        override suspend fun saveLocalFolderServer(
            name: String,
            folderUri: String,
            existingId: ServerId?,
        ): Result<ServerConfig> = Result.failure(UnsupportedOperationException())

        override suspend fun setActiveServer(serverId: ServerId) = Unit
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = secrets[serverId]
    }
}
