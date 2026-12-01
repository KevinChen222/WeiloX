package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album
import kotlinx.collections.immutable.ImmutableList

/**
 * Compatibility facade retained for legacy unit tests referencing [mergeStage1ListenNow] /
 * [mergeStage2ListenNow].
 *
 * Production code now uses the domain-split ViewModels directly:
 * - [ServerSessionViewModel] (server lifecycle, TOFU onboarding, local folder manifest)
 * - [LibraryBrowseViewModel] (Listen Now, Paging 3 library browse, route-scoped details, playback actions)
 * - [UiSettingsViewModel] (theme, custom font, blur/backdrop preferences, audio engine settings)
 */
@Deprecated(
    message = "Split by domain into ServerSessionViewModel, LibraryBrowseViewModel, and UiSettingsViewModel.",
)
object M1LibraryViewModel {
    const val HOME_SECTION_PAGE_SIZE: Int = LibraryBrowseViewModel.HOME_SECTION_PAGE_SIZE
    const val HOME_HERO_LIMIT: Int = LibraryBrowseViewModel.HOME_HERO_LIMIT

    internal fun mergeStage1ListenNow(
        current: ListenNowSectionsState,
        newest: ImmutableList<Album>,
        recent: ImmutableList<Album>,
    ): ListenNowSectionsState = LibraryBrowseViewModel.mergeStage1ListenNow(
        current = current,
        newest = newest,
        recent = recent,
    )

    internal fun mergeStage2ListenNow(
        current: ListenNowSectionsState,
        newest: ImmutableList<Album>,
        recent: ImmutableList<Album>,
        frequent: ImmutableList<Album>,
        starred: ImmutableList<Album>,
        random: ImmutableList<Album>,
    ): ListenNowSectionsState = LibraryBrowseViewModel.mergeStage2ListenNow(
        current = current,
        newest = newest,
        recent = recent,
        frequent = frequent,
        starred = starred,
        random = random,
    )
}
