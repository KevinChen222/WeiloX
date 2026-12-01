package com.amplayer.navidrome.core.designsystem.cover

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.delay

/**
 * Apple Music style square album/artist artwork container using Kyant0/Capsule G2 continuous
 * corners and a crisp 0.5dp inner hairline border drawn on top of the decoded image
 * (Light `Black 8%` / Dark `White 12%`) so pure white covers never blend into white surfaces
 * and pure black covers never melt into OLED black backgrounds.
 */
@Composable
fun AmCoverArtwork(
    request: SubsonicCoverRequest?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp,
    shape: Shape = ContinuousRoundedRectangle(cornerRadius),
    placeholderColor: Color = AmTheme.colors.artworkPlaceholder,
    borderColor: Color = AmTheme.colors.artworkBorder,
    enforceSquare: Boolean = true,
    placeholderContent: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    var retryAttempt by remember(request) { mutableIntStateOf(0) }
    var pendingRetry by remember(request) { mutableStateOf(false) }

    if (pendingRetry) {
        LaunchedEffect(request, retryAttempt) {
            delay(400L)
            pendingRetry = false
            retryAttempt += 1
        }
    }

    val imageRequest = remember(context, request, retryAttempt) {
        request?.toCoilImageRequest(context)
    }

    Box(
        modifier = (if (enforceSquare) modifier.aspectRatio(1f) else modifier)
            .clip(shape)
            .background(placeholderColor, shape)
            .drawWithContent {
                drawContent()
                // Drawing a 1dp stroke centered on the clipped outline produces an exact 0.5dp
                // inner hairline over the artwork for any G2 ContinuousRoundedRectangle/Capsule.
                val outline = shape.createOutline(size, layoutDirection, this)
                drawOutline(
                    outline = outline,
                    color = borderColor,
                    style = Stroke(width = 1.dp.toPx()),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (placeholderContent != null) {
            placeholderContent()
        }
        if (imageRequest != null) {
            key(request, retryAttempt) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    onSuccess = { pendingRetry = false },
                    onError = {
                        if (retryAttempt < 1) {
                            pendingRetry = true
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
