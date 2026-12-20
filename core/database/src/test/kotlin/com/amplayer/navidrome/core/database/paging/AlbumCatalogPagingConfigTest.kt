package com.amplayer.navidrome.core.database.paging

import com.amplayer.navidrome.core.database.repository.RemoteCatalogSyncDelegate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumCatalogPagingConfigTest {

    @Test
    fun albumCatalogPagingConfigEnablesPlaceholdersToPreventScrollResetOnRoomInvalidation() {
        val config = RemoteCatalogSyncDelegate.albumCatalogPagingConfig()
        assertTrue(
            "Album PagingConfig must enable placeholders so Room invalidations keep exact indices",
            config.enablePlaceholders,
        )
        assertEquals(AlbumRemoteMediator.DEFAULT_PAGE_SIZE, config.pageSize)
        assertEquals(AlbumRemoteMediator.DEFAULT_PAGE_SIZE, config.initialLoadSize)
    }
}
