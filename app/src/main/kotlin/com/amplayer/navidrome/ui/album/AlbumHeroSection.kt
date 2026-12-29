package com.amplayer.navidrome.ui.album

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButtonGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.AlbumCacheConfirmOutcome
import com.amplayer.navidrome.ui.artwork.AlbumDetailInkPalette
import com.amplayer.navidrome.ui.artwork.LocalAlbumHeroAnimatedHandoffProgress
import com.amplayer.navidrome.ui.AlbumMetadataFormatter
import com.amplayer.navidrome.ui.DetailCornerChromeMetrics
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.albumCoverSwipeDismiss
import com.amplayer.navidrome.ui.player.NowPlayingIcons
import com.amplayer.navidrome.ui.resolveAlbumCacheConfirmOutcome
import com.amplayer.navidrome.ui.showNotice
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.Text as MochiText

internal const val ALBUM_HERO_COVER_WIDTH_FRACTION: Float = 0.677f
internal val ALBUM_CONTENT_HORIZONTAL_PADDING = 20.dp
internal val ALBUM_HERO_TOP_OFFSET =
    DetailCornerChromeMetrics.TopOffset + DetailCornerChromeMetrics.ControlHeight + 24.dp
internal val ALBUM_ACTION_BUTTON_HEIGHT = 48.dp
internal val ALBUM_PLAY_BUTTON_WIDTH = 160.dp
internal val ALBUM_HERO_METADATA_TOP_SPACING = 5.dp
internal val ALBUM_HERO_METADATA_MIN_HEIGHT = 14.dp

/**
 * Reserves the metadata row slot while songs are still loading (`!hasSongs`) or whenever any
 * metadata chip (genre, year, quality badge) is present, preventing Play/Shuffle vertical jumps
 * on cold entry.
 */
internal fun shouldReserveAlbumHeroMetadataSlot(
    hasSongs: Boolean,
    hasGenre: Boolean,
    hasYear: Boolean,
    hasQualityBadges: Boolean,
): Boolean = !hasSongs || hasGenre || hasYear || hasQualityBadges

@Composable
internal fun AlbumHeroSection(
    album: Album,
    songs: List<Song>,
    heroCoverSize: Dp,
    heroPainter: Painter?,
    heroShadowPainter: AmGaussianShadowPainter,
    ambientPalette: ArtworkPalette,
    inkPalette: AlbumDetailInkPalette,
    albumQualityBadge: AudioQualityBadge?,
    normalizedDescription: String?,
    downloadedSongIds: ImmutableSet<String>,
    isZoomTransitioning: Boolean,
    zoomController: AlbumZoomController?,
    isListSettledAtTop: () -> Boolean,
    viewportWidthPx: () -> Float,
    viewportHeightPx: () -> Float,
    albumRootCoordsProvider: () -> LayoutCoordinates?,
    hideHeroArtworkProvider: (() -> Boolean)?,
    hideHeroShadowProvider: (() -> Boolean)?,
    heroShadowStrengthProvider: () -> Float,
    onHeroArtworkLocalBoundsChanged: ((Rect) -> Unit)?,
    onOpenArtworkViewer: () -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onPlayAlbum: (Album, List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    onDownloadAlbum: ((Album, List<Song>) -> Unit)?,
    contextMenu: AmContextMenuState?,
    appMenuBackdrop: LiquidBackdrop?,
    toastController: WeiloToastController,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val primaryInk = inkPalette.primaryInk
    val artistInk = inkPalette.artistInk
    val metaInk = inkPalette.metaInk
    val descriptionInk = inkPalette.descriptionInk
    val secondaryInk = inkPalette.secondaryInk
    val actionCircleFill = inkPalette.actionCircleFill
    val actionCircleBorder = inkPalette.actionCircleBorder

    DisposableEffect(
        zoomController,
        zoomController?.openSessionId,
        album.serverId,
        album.id,
    ) {
        zoomController?.setHeroArtworkComposed(true)
        onDispose {
            zoomController?.setHeroArtworkComposed(false)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(
                start = ALBUM_CONTENT_HORIZONTAL_PADDING,
                end = ALBUM_CONTENT_HORIZONTAL_PADDING,
                top = ALBUM_HERO_TOP_OFFSET,
                bottom = if (normalizedDescription != null) 20.dp else 22.dp,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Centered G2 cover, seeded from the decoded transition or memory-cache painter.
        // Supports 2D cover-area swipe/fling-to-dismiss when opened via Album Zoom.
        val heroBorderColor = inkPalette.heroBorderColor
        val heroShadowBaseAlpha = inkPalette.heroShadowBaseAlpha
        val animatedHandoffProvider = LocalAlbumHeroAnimatedHandoffProgress.current
        val latestIsZoomTransitioning by rememberUpdatedState(isZoomTransitioning)
        val latestHeroCoverArtId by rememberUpdatedState(album.coverArtId)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .albumCoverSwipeDismiss(
                    controller = zoomController,
                    isAtListTop = isListSettledAtTop,
                    viewportWidthPx = viewportWidthPx,
                    viewportHeightPx = viewportHeightPx,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(heroCoverSize)
                    .testTag("album_detail_hero_artwork")
                    .pointerInput(album.serverId, album.id, album.coverArtId) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (!latestIsZoomTransitioning && !latestHeroCoverArtId.isNullOrBlank()) {
                                    onOpenArtworkViewer()
                                }
                            },
                        )
                    }
                    .onGloballyPositioned { heroCoords ->
                        val root = albumRootCoordsProvider()
                        if (onHeroArtworkLocalBoundsChanged != null && root != null && root.isAttached && heroCoords.isAttached) {
                            val localRect = root.localBoundingBoxOf(sourceCoordinates = heroCoords, clipBounds = false)
                            if (!localRect.isEmpty) onHeroArtworkLocalBoundsChanged(localRect)
                        }
                    }
                    .graphicsLayer {
                        val snap = animatedHandoffProvider?.let { AnimatedArtworkTransitionMath.evaluateHandoff(it()) }
                        val staticAlpha = snap?.staticArtworkAlpha ?: 1f
                        alpha = if (hideHeroArtworkProvider?.invoke() == true) 0f else staticAlpha
                        val dissolveProgress = (1f - staticAlpha).coerceIn(0f, 1f)
                        val scale = 1f + 0.08f * dissolveProgress
                        scaleX = scale; scaleY = scale
                    }
                    .drawBehind {
                        if (hideHeroArtworkProvider?.invoke() == true || hideHeroShadowProvider?.invoke() == true) return@drawBehind
                        val snap = animatedHandoffProvider?.let { AnimatedArtworkTransitionMath.evaluateHandoff(it()) }
                        val strength = (heroShadowStrengthProvider().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f }) * (snap?.staticCardChromeAlpha ?: 1f)
                        if (strength <= 0.002f) return@drawBehind
                        heroShadowPainter.draw(
                            drawScope = this, rect = Rect(0f, 0f, size.width, size.height),
                            cornerRadiusPx = AmArtworkRadii.DetailHeroDp.dp.toPx() * (snap?.staticCardCornerFactor ?: 1f),
                            blurRadiusPx = 22.dp.toPx() * strength, offsetYPx = 10.dp.toPx() * strength, alpha = heroShadowBaseAlpha * strength,
                        )
                    }
                    .graphicsLayer {
                        val cf = animatedHandoffProvider?.let { AnimatedArtworkTransitionMath.evaluateHandoff(it()).staticCardCornerFactor } ?: 1f
                        shape = if (cf >= 0.999f) AmHardwareShapes.DetailHero else RoundedCornerShape((AmArtworkRadii.DetailHeroDp * cf).dp)
                        clip = true
                    }
                    .then(if (heroPainter == null) Modifier.background(colors.artworkPlaceholder, AmHardwareShapes.DetailHero) else Modifier)
                    .drawWithCache {
                        val outline = AmHardwareShapes.DetailHero.createOutline(size, layoutDirection, this)
                        val baseCornerPx = AmArtworkRadii.DetailHeroDp.dp.toPx()
                        val stroke = Stroke(width = 0.5.dp.toPx())
                        onDrawWithContent {
                            drawContent()
                            val snap = animatedHandoffProvider?.let { AnimatedArtworkTransitionMath.evaluateHandoff(it()) }
                            val strength = (heroShadowStrengthProvider().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f }) * (snap?.staticCardChromeAlpha ?: 1f)
                            val borderAlpha = heroBorderColor.alpha * strength
                            if (borderAlpha > 0.001f) {
                                val cf = snap?.staticCardCornerFactor ?: 1f
                                if (cf >= 0.999f) drawOutline(outline = outline, color = heroBorderColor.copy(alpha = borderAlpha), style = stroke)
                                else drawRoundRect(color = heroBorderColor.copy(alpha = borderAlpha), cornerRadius = CornerRadius(baseCornerPx * cf), style = stroke)
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (heroPainter == null) {
                    Image(
                        painter = rememberVectorPainter(WeiloMochiIcons.musicalNotes(selected = false)),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(secondaryInk),
                        modifier = Modifier.size(52.dp),
                    )
                } else {
                    Image(
                        painter = heroPainter,
                        contentDescription = album.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(22.dp))

        MochiText(
            text = album.title,
            style = AmTheme.typography.title2.copy(
                fontSize = 23.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                textAlign = TextAlign.Center,
            ),
            color = primaryInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            minFontScale = 0.85f,
        )

        Spacer(modifier = Modifier.height(3.dp))

        val artistInteractionSource = remember { MutableInteractionSource() }
        Text(
            text = album.displayArtist,
            style = AmTheme.typography.title3.copy(
                fontSize = 20.sp,
                lineHeight = 25.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = (-0.2).sp,
                textAlign = TextAlign.Center,
            ),
            color = artistInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .testTag("album_detail_artist")
                .automationTarget("library.album.detail.artist", AutomationTargetType.BUTTON, label = album.displayArtist, enabled = album.effectiveArtists.isNotEmpty(), onClick = { onGoToArtists(album.serverId, album.effectiveArtists) })
                .clip(AmHardwareShapes.SearchField)
                .weiloTrackRowPressFeedback(shape = AmHardwareShapes.SearchField, interactionSource = artistInteractionSource, tint = artistInk, enabled = album.effectiveArtists.isNotEmpty())
                .clickable(interactionSource = artistInteractionSource, indication = null, enabled = album.effectiveArtists.isNotEmpty()) {
                    onGoToArtists(album.serverId, album.effectiveArtists)
                }
                .padding(horizontal = 10.dp, vertical = 2.dp),
        )

        val qualityBadges = remember(album, songs, albumQualityBadge) {
            AlbumMetadataFormatter.resolveAlbumQualityBadges(songs, albumQualityBadge, album)
        }
        val qualityItems = remember(context, qualityBadges) {
            qualityBadges.mapNotNull { badge ->
                AlbumMetadataFormatter.resolveQualityLabel(context, badge)?.let { badge to it }
            }
        }
        val hasQualityBadges = qualityItems.isNotEmpty()
        val maxHeaderGenres = AlbumMetadataFormatter.resolveAlbumHeaderMaxGenres(qualityItems.size)
        val fallbackSongGenres = remember(songs) { songs.flatMap { it.genres } }
        val genreLabel = remember(album.genres, fallbackSongGenres, maxHeaderGenres) {
            AlbumMetadataFormatter.formatDisplayGenres(
                albumGenres = album.genres,
                fallbackSongGenres = fallbackSongGenres,
                maxGenres = maxHeaderGenres,
            )
        }
        val yearLabel = album.year?.takeIf { it > 0 }?.let { stringResource(R.string.bm_year_label, it) }
        val hasMetadataContent = genreLabel != null || yearLabel != null || hasQualityBadges
        val showMetadataSlot = shouldReserveAlbumHeroMetadataSlot(
            hasSongs = songs.isNotEmpty(),
            hasGenre = genreLabel != null,
            hasYear = yearLabel != null,
            hasQualityBadges = hasQualityBadges,
        )
        if (showMetadataSlot) {
            Spacer(modifier = Modifier.height(ALBUM_HERO_METADATA_TOP_SPACING))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = ALBUM_HERO_METADATA_MIN_HEIGHT),
                contentAlignment = Alignment.Center,
            ) {
                if (hasMetadataContent) {
                    val metaStyle = AmTheme.typography.caption1.copy(
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().testTag("album_detail_metadata"),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (genreLabel != null) {
                            Text(
                                text = genreLabel, style = metaStyle, color = metaInk,
                                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (yearLabel != null || hasQualityBadges) {
                                Text(AlbumMetadataFormatter.METADATA_DOT_SEPARATOR, style = metaStyle, color = metaInk, maxLines = 1, softWrap = false)
                            }
                        }
                        if (yearLabel != null) {
                            Text(
                                text = if (hasQualityBadges) "$yearLabel${AlbumMetadataFormatter.METADATA_DOT_SEPARATOR}" else yearLabel,
                                style = metaStyle, color = metaInk, maxLines = 1, softWrap = false,
                            )
                        }
                        qualityItems.forEachIndexed { index, (badge, qualityLabel) ->
                            if (index > 0) {
                                Text(AlbumMetadataFormatter.METADATA_DOT_SEPARATOR, style = metaStyle, color = metaInk, maxLines = 1, softWrap = false)
                            }
                            when {
                                badge is AudioQualityBadge.DolbyAtmos -> {
                                    val fontScale = LocalDensity.current.fontScale
                                    val atmosMetrics = remember(fontScale) {
                                        NowPlayingIcons.computeDolbyAtmosWordmarkMetrics(
                                            referenceFontSizeSp = 11.0f, fontScale = fontScale,
                                            heightToFontRatio = 1.07f, extraBaselineBiasFraction = 0.035f,
                                        )
                                    }
                                    Image(
                                        painter = rememberVectorPainter(NowPlayingIcons.DolbyAtmosWordmark),
                                        contentDescription = qualityLabel,
                                        colorFilter = ColorFilter.tint(metaInk),
                                        modifier = Modifier
                                            .size(width = atmosMetrics.widthDp.dp, height = atmosMetrics.heightDp.dp)
                                            .offset(y = atmosMetrics.verticalOffsetDp.dp),
                                    )
                                }
                                badge.isLossless -> {
                                    Image(
                                        painter = rememberVectorPainter(NowPlayingIcons.Lossless),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(metaInk),
                                        modifier = Modifier.size(width = 16.dp, height = 8.5.dp),
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(qualityLabel, style = metaStyle, color = metaInk, maxLines = 1, softWrap = false)
                                }
                                else -> Text(qualityLabel, style = metaStyle, color = metaInk, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Action Bar: centered [48dp shuffle] [160x48dp Play] [48dp +/check] inside one MochiButtonGroup
        val playEnabled = songs.isNotEmpty()
        val actionHighlightColor = inkPalette.actionHighlightColor
        val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
        val secondaryActionColors = remember(
            baseTonal,
            actionCircleFill,
            actionCircleBorder,
            primaryInk,
            actionHighlightColor,
        ) {
            baseTonal.copy(
                container = actionCircleFill,
                content = primaryInk,
                outline = actionCircleBorder,
                glow = actionHighlightColor.copy(alpha = 0.20f),
                disabledContainer = actionCircleFill.copy(
                    alpha = (actionCircleFill.alpha * 0.7f).coerceAtLeast(0.04f),
                ),
                disabledContent = primaryInk.copy(alpha = 0.45f),
            )
        }
        val playColors = remember(baseTonal, inkPalette) {
            baseTonal.copy(
                container = inkPalette.playContainer,
                content = inkPalette.playContent,
                outline = inkPalette.playOutline,
                glow = inkPalette.playGlow,
                disabledContainer = inkPalette.playDisabledContainer,
                disabledContent = inkPalette.playDisabledContent,
            )
        }
        val playInk = if (playEnabled) inkPalette.playContent else inkPalette.playDisabledContent
        val secondaryIconInk = if (playEnabled) primaryInk else primaryInk.copy(alpha = 0.45f)
        val playLabel = stringResource(R.string.bm_play)
        val shuffleLabel = stringResource(R.string.bm_shuffle)
        val allDownloaded = songs.isNotEmpty() && songs.all { it.id in downloadedSongIds }
        val showDownloadButton = !album.serverId.isLocalFolderId && onDownloadAlbum != null
        val downloadedDesc = stringResource(R.string.bm_album_downloaded_a11y)
        val downloadAlbumDesc = stringResource(R.string.bm_album_download_a11y)
        WeiloMochiButtonGroup(spacing = 14.dp) {
            AlbumHeroShuffleButton(
                contentDescription = shuffleLabel,
                enabled = playEnabled,
                colors = secondaryActionColors,
                iconInk = secondaryIconInk,
                onClick = { onPlayAlbum(album, songs, 0, true) },
            )

            AlbumHeroPlayButton(
                label = playLabel,
                enabled = playEnabled,
                colors = playColors,
                iconInk = playInk,
                onClick = { onPlayAlbum(album, songs, 0, false) },
            )

            if (showDownloadButton) {
                AlbumHeroDownloadButton(
                    allDownloaded = allDownloaded,
                    contentDescription = if (allDownloaded) {
                        downloadedDesc
                    } else {
                        downloadAlbumDesc
                    },
                    enabled = playEnabled,
                    colors = secondaryActionColors,
                    iconInk = secondaryIconInk,
                    onClick = {
                        val outcome = resolveAlbumCacheConfirmOutcome(
                            isLocalFolder = album.serverId.isLocalFolderId,
                            allDownloaded = allDownloaded,
                            hasSongs = songs.isNotEmpty(),
                            canDownload = onDownloadAlbum != null,
                        )
                        if (outcome == AlbumCacheConfirmOutcome.START_DOWNLOAD) {
                            onDownloadAlbum?.invoke(album, songs)
                        }
                        outcome.showNotice(
                            toastController = toastController, context = context,
                        )
                    },
                )
            }
        }

        if (normalizedDescription != null) {
            Spacer(modifier = Modifier.height(18.dp))
            AlbumDescriptionBlock(
                description = normalizedDescription,
                textColor = descriptionInk,
                actionColor = primaryInk,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun AlbumHeroShuffleButton(
    contentDescription: String,
    enabled: Boolean,
    colors: ui.feice.mochi.basic.MochiButtonColors,
    iconInk: Color,
    onClick: () -> Unit,
) {
    WeiloMochiIconButton(
        onClick = onClick,
        contentDescription = contentDescription,
        enabled = enabled,
        size = ALBUM_ACTION_BUTTON_HEIGHT,
        style = MochiButtonStyle.Tonal,
        yieldToScroll = true,
        colors = colors,
        modifier = Modifier
            .testTag("album_shuffle_button")
            .automationTarget("library.album.detail.shuffle", AutomationTargetType.BUTTON, label = contentDescription, enabled = enabled, onClick = onClick),
    ) {
        Image(
            painter = rememberVectorPainter(AlbumDetailIcons.Shuffle),
            contentDescription = null,
            colorFilter = ColorFilter.tint(iconInk),
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun AlbumHeroPlayButton(
    label: String,
    enabled: Boolean,
    colors: ui.feice.mochi.basic.MochiButtonColors,
    iconInk: Color,
    onClick: () -> Unit,
) {
    WeiloMochiButton(
        onClick = onClick,
        enabled = enabled,
        style = MochiButtonStyle.Filled,
        yieldToScroll = true,
        minHeight = ALBUM_ACTION_BUTTON_HEIGHT,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        colors = colors,
        modifier = Modifier
            .width(ALBUM_PLAY_BUTTON_WIDTH).height(ALBUM_ACTION_BUTTON_HEIGHT)
            .testTag("album_play_button")
            .automationTarget("library.album.detail.play", AutomationTargetType.BUTTON, label = label, enabled = enabled, onClick = onClick)
            .semantics { contentDescription = label },
    ) {
        Image(
            painter = rememberVectorPainter(AlbumDetailIcons.Play),
            contentDescription = null,
            colorFilter = ColorFilter.tint(iconInk),
            modifier = Modifier.size(19.dp),
        )
        Text(
            text = label,
            style = AmTheme.typography.headline.copy(
                fontSize = 16.5.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = iconInk,
        )
    }
}

@Composable
private fun AlbumHeroDownloadButton(
    allDownloaded: Boolean,
    contentDescription: String,
    enabled: Boolean,
    colors: ui.feice.mochi.basic.MochiButtonColors,
    iconInk: Color,
    onClick: () -> Unit,
) {
    WeiloMochiIconButton(
        onClick = onClick,
        contentDescription = contentDescription,
        enabled = enabled,
        size = ALBUM_ACTION_BUTTON_HEIGHT,
        style = MochiButtonStyle.Tonal,
        yieldToScroll = true,
        colors = colors,
        modifier = Modifier.testTag("album_download_button"),
    ) {
        Image(
            painter = rememberVectorPainter(
                if (allDownloaded) AlbumDetailIcons.Checkmark else AlbumDetailIcons.Add,
            ),
            contentDescription = null,
            colorFilter = ColorFilter.tint(iconInk),
            modifier = Modifier.size(24.dp),
        )
    }
}

/**
 * Pixel-calibrated Album Detail vector icons matching the reference geometry, stroke weights,
 * solid shuffle arrowheads, and optical proportions.
 */
@Immutable
internal object AlbumDetailIcons {
    private const val VIEWPORT = 24f

    internal const val ACTION_STROKE_WIDTH: Float = 2.45f

    /** Bold crossing S-curves with solid rounded triangular arrowheads matching the reference shuffle glyph. */
    val Shuffle: ImageVector by lazy {
        iconBuilder("AlbumShuffle").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = ACTION_STROKE_WIDTH,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Continuous S-curve (bottom-left -> top-right)
                moveTo(2.8f, 16.7f)
                horizontalLineTo(5.6f)
                curveTo(10.0f, 16.7f, 11.2f, 7.3f, 15.6f, 7.3f)
                horizontalLineTo(17.4f)
                // Split crossing S-curve (top-left -> bottom-right)
                moveTo(2.8f, 7.3f)
                horizontalLineTo(5.6f)
                curveTo(7.1f, 7.3f, 8.2f, 8.2f, 9.2f, 9.6f)
                moveTo(12.6f, 14.4f)
                curveTo(13.6f, 15.8f, 14.7f, 16.7f, 16.2f, 16.7f)
                horizontalLineTo(17.4f)
            }
            path(fill = SolidColor(Color.Black)) {
                addSolidRightArrowhead(baseX = 16.4f, tipX = 21.6f, cy = 7.3f, halfH = 3.25f)
                addSolidRightArrowhead(baseX = 16.4f, tipX = 21.6f, cy = 16.7f, halfH = 3.25f)
            }
        }.build()
    }

    /** Bold rounded `+` glyph calibrated to [Shuffle]'s exact `2.45f` stroke weight and optical span. */
    val Add: ImageVector by lazy {
        iconBuilder("AlbumAdd").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = ACTION_STROKE_WIDTH,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12.0f, 5.2f)
                verticalLineTo(18.8f)
                moveTo(5.2f, 12.0f)
                horizontalLineTo(18.8f)
            }
        }.build()
    }

    /** Bold rounded checkmark calibrated to [Shuffle]'s exact `2.45f` stroke weight and optical span. */
    val Checkmark: ImageVector by lazy {
        iconBuilder("AlbumCheckmark").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = ACTION_STROKE_WIDTH,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5.2f, 12.6f)
                lineTo(9.8f, 17.2f)
                lineTo(19.0f, 7.2f)
            }
        }.build()
    }

    /** Plump rounded solid Play triangle calibrated to the reference pill button. */
    val Play: ImageVector by lazy {
        iconBuilder("AlbumPlay").apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(5.4f, 4.45f)
                arcTo(1.75f, 1.75f, 0f, false, true, 8.08f, 2.96f)
                lineTo(19.65f, 10.51f)
                arcTo(1.75f, 1.75f, 0f, false, true, 19.65f, 13.49f)
                lineTo(8.08f, 21.04f)
                arcTo(1.75f, 1.75f, 0f, false, true, 5.4f, 19.55f)
                close()
            }
        }.build()
    }

    private fun iconBuilder(name: String): ImageVector.Builder = ImageVector.Builder(
        name = name,
        defaultWidth = VIEWPORT.dp,
        defaultHeight = VIEWPORT.dp,
        viewportWidth = VIEWPORT,
        viewportHeight = VIEWPORT,
    )

    private fun PathBuilder.addSolidRightArrowhead(
        baseX: Float,
        tipX: Float,
        cy: Float,
        halfH: Float,
    ) {
        val r = 0.65f
        moveTo(baseX, cy - halfH + r)
        arcTo(r, r, 0f, false, true, baseX + r * 1.45f, cy - halfH + r * 0.25f)
        lineTo(tipX - r * 0.9f, cy - r * 0.65f)
        arcTo(r, r, 0f, false, true, tipX - r * 0.9f, cy + r * 0.65f)
        lineTo(baseX + r * 1.45f, cy + halfH - r * 0.25f)
        arcTo(r, r, 0f, false, true, baseX, cy + halfH - r)
        close()
    }
}
