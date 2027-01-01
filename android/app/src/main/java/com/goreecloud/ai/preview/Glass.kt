package com.goreecloud.ai.preview

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * GoreeCloud UI's frosted Cloud Lens on Android: what is really behind a control, blurred, under a tint strong
 * enough that words on it stay readable over anything. Without it the same surface is simply solid.
 */
internal val LocalGlass = staticCompositionLocalOf { false }

/** Blurring needs Android 12. Stronger contrast or fewer blur effects in Android's own settings turn it off. */
internal fun glassAllowed(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 31) return false
    val resolver = context.contentResolver
    fun on(read: () -> Int) = try { read() == 1 } catch (_: RuntimeException) { false }
    return !on { Settings.Secure.getInt(resolver, "high_text_contrast_enabled", 0) } && !on { Settings.Global.getInt(resolver, "disable_window_blurs", 0) }
}

/** The page behind the glass, kept as a drawing that several pieces of glass can use. */
internal class Backdrop(internal val layer: GraphicsLayer) { internal var at by mutableStateOf(Offset.Zero) }

@Composable
internal fun rememberBackdrop(): Backdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { Backdrop(layer) }
}

/** Marks a page as what the glass shows. The glass itself must be a neighbor, never inside. */
@Composable
internal fun Modifier.behindGlass(backdrop: Backdrop): Modifier = if (!LocalGlass.current) this else
    onGloballyPositioned { backdrop.at = it.positionInWindow() }.drawWithContent {
        backdrop.layer.record { this@drawWithContent.drawContent() }
        drawLayer(backdrop.layer)
    }

/** [tint] carries how much of the page shows through. [solid] replaces both where there is no glass. */
@Composable
internal fun Modifier.frosted(backdrop: Backdrop?, shape: Shape, tint: Color, solid: Color, rim: Color = Color.Transparent): Modifier {
    if (backdrop == null || !LocalGlass.current) return clip(shape).background(solid)
    val radius = with(LocalDensity.current) { 26.dp.toPx() }
    val line = with(LocalDensity.current) { 1.dp.toPx() }
    val pane = rememberGraphicsLayer()
    val blur = remember(radius) { BlurEffect(radius, radius, TileMode.Mirror) }
    var at by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { at = it.positionInWindow() }.clip(shape).drawBehind {
        val from = backdrop.at - at
        pane.renderEffect = blur
        pane.record { translate(from.x, from.y) { drawLayer(backdrop.layer) } }
        // Solid first, so a page with see-through parts can never leave words without a ground.
        drawRect(solid)
        drawLayer(pane)
        drawRect(tint)
        if (rim != Color.Transparent) drawRect(rim, size = size.copy(height = line))
    }
}
