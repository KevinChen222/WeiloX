package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * Redacted result of an on-demand in-process scrobble outbox flush.
 */
enum class ScrobbleFlushOutcome(val wireName: String) {
    COMPLETE("complete"),
    MORE("more"),
    RETRY("retry"),
    OFFLINE("offline"),
    NO_TARGETS("no_targets"),
}

/**
 * Public host surface allowing automation and diagnostics to trigger an immediate in-process
 * scrobble outbox delivery drain without waiting for WorkManager backoff windows.
 */
interface ScrobbleOutboxFlusher {
    suspend fun flush(serverIds: List<ServerId>): ScrobbleFlushOutcome
}

internal class DefaultScrobbleOutboxFlusher(
    private val delivery: OfflineSyncDelivery,
    private val settingsRepository: PlaybackSettingsRepository,
    private val networkStreamPolicy: NetworkStreamPolicy,
) : ScrobbleOutboxFlusher {

    override suspend fun flush(serverIds: List<ServerId>): ScrobbleFlushOutcome {
        val uniqueIds = serverIds.distinct()
        if (uniqueIds.isEmpty()) return ScrobbleFlushOutcome.NO_TARGETS
        val canSendNow = suspend {
            !settingsRepository.settings.first().offlineMode &&
                networkStreamPolicy.hasNetwork.first()
        }
        if (!canSendNow()) return ScrobbleFlushOutcome.OFFLINE
        return when (delivery.drain(uniqueIds, canSendNow)) {
            OfflineSyncDelivery.Outcome.COMPLETE -> ScrobbleFlushOutcome.COMPLETE
            OfflineSyncDelivery.Outcome.MORE -> ScrobbleFlushOutcome.MORE
            OfflineSyncDelivery.Outcome.RETRY -> ScrobbleFlushOutcome.RETRY
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal object PlaybackScrobbleFlusherModule {

    @Provides
    @Singleton
    fun provideScrobbleOutboxFlusher(
        delivery: OfflineSyncDelivery,
        settingsRepository: PlaybackSettingsRepository,
        networkStreamPolicy: NetworkStreamPolicy,
    ): ScrobbleOutboxFlusher = DefaultScrobbleOutboxFlusher(
        delivery = delivery,
        settingsRepository = settingsRepository,
        networkStreamPolicy = networkStreamPolicy,
    )
}
