// Copyright 2023–2026 Skip
// SPDX-License-Identifier: MPL-2.0
package skip.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil

/// Compose the given content with a drop shadow on all non-transparent pixels.
///
/// The content is composed once. Its drawing is recorded into a layer that is
/// drawn twice: tinted with the shadow color (and blurred) at the shadow's
/// offset, then as itself on top.
///
/// The shadow was a second composition of the content: every view under a
/// `.shadow` was built, measured and drawn twice, and the copy was blurred in an
/// offscreen layer on every frame even for a radius below one pixel. A list
/// whose rows have a shadow (a chat bubble) paid that for each row it composed
/// and for each row on each scrolled frame.
@Composable fun Shadowed(context: ComposeContext, color: Color, offsetX: Dp, offsetY: Dp, blurRadius: Dp, content: @Composable (ComposeContext) -> Unit) {
    val density = LocalDensity.current
    val offsetXPx = with(density) { offsetX.toPx() }.toInt().toFloat()
    val offsetYPx = with(density) { offsetY.toPx() }.toInt().toFloat()
    val blurRadiusPx = with(density) { blurRadius.toPx() }
    // A blur below one pixel changes nothing that can be seen and still costs a filter pass per frame
    val blurs = blurRadiusPx >= 1f
    // Room around the content for the blur to spread into
    val spreadPx = if (blurs) ceil(blurRadiusPx * 2f).toInt() + 2 else 0

    val contentLayer = rememberGraphicsLayer()
    val shadowLayer = rememberGraphicsLayer()
    val shadowFilter = remember(color) { ColorFilter.colorMatrix(shadowColorMatrix(color)) }
    val shadowBlur = remember(blurs, blurRadiusPx) { if (blurs) BlurEffect(blurRadiusPx, blurRadiusPx, TileMode.Decal) else null }

    // `content(modifier:)` copies the context: the caller's must keep its own modifier
    val contentContext = context.content(modifier = context.modifier.drawWithContent {
        contentLayer.record {
            this@drawWithContent.drawContent()
        }
        shadowLayer.record(size = IntSize(size.width.toInt() + spreadPx * 2, size.height.toInt() + spreadPx * 2)) {
            translate(left = spreadPx.toFloat(), top = spreadPx.toFloat()) {
                drawLayer(contentLayer)
            }
        }
        shadowLayer.colorFilter = shadowFilter
        shadowLayer.renderEffect = shadowBlur
        translate(left = offsetXPx - spreadPx, top = offsetYPx - spreadPx) {
            drawLayer(shadowLayer)
        }
        drawLayer(contentLayer)
    })
    content(contentContext)
}

/// Return a color matrix with which to paint our content as a shadow of the given color.
private fun shadowColorMatrix(color: Color): ColorMatrix {
    return ColorMatrix().apply {
        set(0, 0, 0f) // Do not preserve original R
        set(1, 1, 0f) // Do not preserve original G
        set(2, 2, 0f) // Do not preserve original B

        set(0, 4, color.red * 255) // Use given color's R
        set(1, 4, color.green * 255) // Use given color's G
        set(2, 4, color.blue * 255) // Use given color's B
        set(3, 3, color.alpha) // Multiply original alpha by shadow color alpha
    }
}
