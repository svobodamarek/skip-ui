// Copyright 2026 Skip
// SPDX-License-Identifier: MPL-2.0
package skip.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot

/// Reports where a view is for `onGlobalFrameChange`, at most once every `interval` while it
/// keeps moving, and always once after it has stopped.
///
/// Layout says where a view is on every frame it moves. Every row of a scrolling list moves on
/// every frame, and each report crosses into Swift: with fifteen rows on screen at 120 Hz that
/// was 7% of the main thread, time the list needs to prepare the rows that come next. What the
/// reports are for (which rows are on screen) does not need them more often than this.
///
/// `adb shell setprop debug.skipui.frame.throttle 0` reports every change again.
internal class GlobalFrameChangeReporter {
    var token: Int? = null
    var scale = 1.0
    /// The bounds reported last.
    var bounds: Rect? = null
    private var coordinates: LayoutCoordinates? = null
    private var report: ((Double, Double, Double, Double) -> Unit)? = null
    private var reportedAt = 0L
    private var isTrailingPending = false
    private var isDisposed = false

    fun positioned(coordinates: LayoutCoordinates, report: (Double, Double, Double, Double) -> Unit) {
        this.coordinates = coordinates
        this.report = report
        val now = SystemClock.uptimeMillis()
        val elapsed = now - reportedAt
        if (elapsed >= interval) {
            reportNow(now)
        } else if (!isTrailingPending) {
            isTrailingPending = true
            handler.postDelayed({
                isTrailingPending = false
                if (!isDisposed) reportNow(SystemClock.uptimeMillis())
            }, interval - elapsed)
        }
    }

    /// The bounds as they are now, for a caller that reports them again under a new token.
    fun currentBounds(): Rect? {
        val coordinates = coordinates
        if (coordinates != null && coordinates.isAttached) {
            val current = coordinates.boundsInRoot()
            if (current != Rect.Zero) {
                bounds = current
            }
        }
        return bounds
    }

    fun dispose() {
        isDisposed = true
        bounds = null
        coordinates = null
        report = null
    }

    private fun reportNow(now: Long) {
        val coordinates = coordinates ?: return
        if (!coordinates.isAttached) return
        val current = coordinates.boundsInRoot()
        if (current != Rect.Zero && current != bounds) {
            bounds = current
            reportedAt = now
            report?.invoke(current.left / scale, current.top / scale, current.width / scale, current.height / scale)
        }
    }

    companion object {
        private val handler = Handler(Looper.getMainLooper())
        val interval: Long = if (property("debug.skipui.frame.throttle") == "0") 0L else 32L

        private fun property(name: String): String? = try {
            val systemProperties = Class.forName("android.os.SystemProperties")
            systemProperties.getMethod("get", String::class.java).invoke(null, name) as? String
        } catch (_: Throwable) {
            null
        }
    }
}
