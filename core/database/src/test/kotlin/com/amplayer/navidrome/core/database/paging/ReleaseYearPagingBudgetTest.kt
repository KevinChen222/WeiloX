package com.amplayer.navidrome.core.database.paging

import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseYearPagingBudgetTest {
    @Test fun coldPageFitsViewportAndAppendStartsAfterActualCount() {
        val pageSize = AlbumReleaseYearRemoteMediator.DEFAULT_SYNC_PAGE_SIZE
        val first = releaseYearRequestSize(0, pageSize)
        assertEquals(50, first)
        assertEquals(100, releaseYearRequestSize(first, pageSize))
        assertEquals(25, releaseYearRequestSize(0, 25))
    }
}
