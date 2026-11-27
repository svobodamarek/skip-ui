// Copyright 2026 Skip
// SPDX-License-Identifier: MPL-2.0
package skip.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.unit.IntSize

/**
 * Geometry dependencies belong to the property being read, not to proxy construction.
 * A moving parent changes the global frame without necessarily changing the measured size.
 * Keep one atomic layout sample, then use equality-checked projections so size-only content
 * does not subscribe to that movement. The frame is kept up to date from the first time
 * something reads it; a reader whose content only reads its size is not sampled as it moves.
 */
@Stable
internal class GeometryReaderState {
    private data class Layout(val size: IntSize, val frame: Rect)
    private val layout = mutableStateOf<Layout?>(null)
    private val positioned = derivedStateOf(structuralEqualityPolicy()) { layout.value != null }
    private val size = derivedStateOf(structuralEqualityPolicy()) { layout.value?.size ?: IntSize.Zero }
    private val frame = derivedStateOf(structuralEqualityPolicy()) { layout.value?.frame ?: Rect.Zero }
    private val insets = mutableStateOf(GeometryReaderInsets())
    private var coordinates: LayoutCoordinates? = null
    /// Whether anything has asked where the reader is. Until then only its size is kept up to
    /// date: a reader in a row of a scrolling list moves on every frame, and finding its bounds
    /// (a walk to the root) and writing them to state for every reader on every frame was 3% of
    /// the main thread, for content that reads the size alone.
    private var isFrameWanted = !isLazy

    val isPositioned: Boolean get() = positioned.value
    val sizePx: IntSize get() = size.value
    val globalFramePx: Rect
        get() {
            if (!isFrameWanted) {
                isFrameWanted = true
                // The frame kept so far is the one of the first layout: bring it up to date
                // for this first reader. Nothing has read it yet, so the write invalidates nothing.
                val coordinates = coordinates
                val current = Snapshot.withoutReadObservation { layout.value }
                if (coordinates != null && coordinates.isAttached && current != null) {
                    layout.value = Layout(current.size, coordinates.boundsInRoot())
                }
            }
            return frame.value
        }
    val insetsPx: GeometryReaderInsets get() = insets.value

    /// Measured size remains valid even when an ancestor clips the global bounding rectangle.
    fun update(coordinates: LayoutCoordinates) {
        val size = coordinates.size
        val current = Snapshot.withoutReadObservation { layout.value }
        if (!isFrameWanted && current != null) {
            if (current.size != size) {
                layout.value = Layout(size, current.frame)
            }
        } else {
            update(size, coordinates.boundsInRoot())
        }
        this.coordinates = coordinates
    }

    /** A captured layout has no live coordinates to resample on a later frame read. */
    fun update(size: IntSize, frame: Rect) {
        coordinates = null
        layout.value = Layout(size, frame)
    }

    /** Compare inset distances, while other safe-area consumers retain their absolute bounds. */
    fun updateSafeArea(area: SafeArea?) {
        insets.value = if (area == null) GeometryReaderInsets() else GeometryReaderInsets(
            top = area.safeBoundsPx.top - area.presentationBoundsPx.top,
            left = area.safeBoundsPx.left - area.presentationBoundsPx.left,
            bottom = area.presentationBoundsPx.bottom - area.safeBoundsPx.bottom,
            right = area.presentationBoundsPx.right - area.safeBoundsPx.right
        )
    }

    companion object {
        /// `adb shell setprop debug.skipui.geometry.lazy 0` keeps every reader's frame up to
        /// date on every frame again.
        val isLazy: Boolean = try {
            val systemProperties = Class.forName("android.os.SystemProperties")
            (systemProperties.getMethod("get", String::class.java).invoke(null, "debug.skipui.geometry.lazy") as? String) != "0"
        } catch (_: Throwable) {
            true
        }
    }
}

/** Physical inset distances; preserve the existing proxy's leading/left and trailing/right mapping. */
internal data class GeometryReaderInsets(
    val top: Float = 0f,
    val left: Float = 0f,
    val bottom: Float = 0f,
    val right: Float = 0f
)

/**
 * This Unit-returning composable owns the environment subscription independently of the reader
 * content. Like rememberUpdatedState, publish the current value before composing consumers,
 * including on the first pass. An absolute-bounds update with equal insets causes no state write
 * notification, and a real inset change invalidates only content that read safeAreaInsets.
 */
@Composable
internal fun UpdateGeometryReaderSafeArea(geometry: GeometryReaderState) {
    geometry.updateSafeArea(EnvironmentValues.shared._safeArea)
}
