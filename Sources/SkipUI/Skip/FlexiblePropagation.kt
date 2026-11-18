// Copyright 2023–2026 Skip
// SPDX-License-Identifier: MPL-2.0
package skip.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier

/// How strongly a flexible value asks its container to expand. A container keeps the strongest
/// value its content has asked for, so that two children cannot take turns lowering and raising it.
internal fun flexibleExpansionRank(value: Float?): Int {
    return when (value) {
        null -> 0
        Float.flexibleFill -> 4
        Float.flexibleSpace -> 3
        Float.flexibleUnknownWithSpace -> 2
        Float.flexibleUnknownNonExpanding -> 1
        else -> 0
    }
}

internal fun flexibleMergedMax(current: Float?, proposed: Float?): Float? {
    return if (flexibleExpansionRank(proposed) > flexibleExpansionRank(current)) proposed else current
}

/// One axis of a flexible container: what its content has asked for, and what the container in
/// turn asks of its own container.
///
/// A container learns from composing its content whether that content expands or wraps, keeps it
/// in state and is composed again with a modifier that says so to its own container. That
/// container then learns it in the same way, a frame later, and so on outward: content nested
/// five containers deep took five further compositions, each of a larger part of the tree, and
/// every text is such content. The rows of a list paid that when they scrolled in.
///
/// Here a container tells its own container at once what it will tell it when it is composed
/// again. Every container on the way out learns it during the first composition, and all of them
/// are composed again together, once.
internal class FlexiblePropagation {
    var fixed = false
    var ideal: Float? = null
    var min: Float? = null
    var max: Float? = null
    var inScrollAxis = false
    /// The enclosing container's provider, as this container's own modifier calls it.
    var parent: (@Composable (Float?, Float?, Float?) -> Modifier)? = null
    /// The strongest value the content has asked for. Not state: it is read and written while composing.
    var pending: Float? = null

    private data class Request(val ideal: Float?, val min: Float?, val max: Float?)

    /// What `ComposeFlexibleContainer` passes to the enclosing provider when its content's value is `content`.
    private fun request(content: Float?): Request? {
        if (fixed) return null
        if (max?.isFlexibleExpanding != true && content?.isFlexibleExpanding == true && inScrollAxis) {
            val minValue = if (min?.isFlexibleNonExpandingMin == true) min else null
            val maxValue = if (max?.isFlexibleNonExpandingMax == true) max else null
            return Request(null, minValue, maxValue)
        }
        val value = max ?: content
        return if (ideal != null || min != null || value != null) Request(ideal, min, value) else null
    }

    /// Whether this container's first composition has been applied.
    var composed = false
    /// Whether this container has started composing.
    var started = false
    /// Whether the container's value is a prediction its content has yet to confirm: until
    /// its first composition has been applied.
    var predicting = false

    /// Tells the enclosing container what this one asks for by itself, before its content has
    /// asked for anything: what its own modifier tells it when it is made without a prediction.
    /// Not restartable (like `note`): it reads no state, and a scope of its own for each call
    /// was a tenth of the scopes of a list row.
    @Composable
    @NonRestartableComposable
    fun announce() {
        val parent = parent ?: return
        val own = request(pending) ?: return
        parent(own.ideal, own.min, own.max)
    }

    /// Content asked for `proposed`.
    @Composable
    @NonRestartableComposable
    fun note(state: MutableState<Float?>, proposed: Float) {
        // A container making its own modifier from a prediction: not something content asked for
        if (FlexiblePredictions.peeking) return
        val merged = flexibleMergedMax(pending, proposed)
        if (merged != pending) {
            val before = request(pending)
            pending = merged
            val after = request(merged)
            val parent = parent
            if (parent != null && after != null && after != before) {
                // Only for what it records; the modifier it returns is made again when this container is.
                parent(after.ideal, after.min, after.max)
            }
        }
        if (flexibleExpansionRank(proposed) > flexibleExpansionRank(current(state))) {
            SideEffect { state.value = flexibleMergedMax(state.value, proposed) }
        }
    }

    /// Whether the content has asked for nothing yet. A value the container only started
    /// from (a prediction, see `FlexibleSite`) is not something it was asked.
    fun isUnset(state: MutableState<Float?>): Boolean {
        return pending == null && (predicting || current(state) == null)
    }

    /// The container's value, read without making the content that asks depend on it. The
    /// content's own result does not depend on the value; read as state, it composed the
    /// asking view again (its Swift bodies with it) whenever the container learned something,
    /// which is once for every new row of a list.
    private fun current(state: MutableState<Float?>): Float? {
        return Snapshot.withoutReadObservation { state.value }
    }
}

/// Where a flexible container sits in what is being composed: the path to it from the root of
/// its screen or of its list row, as the position of each container among its siblings and what
/// each was asked to be.
///
/// A container learns from composing its content whether it expands, and is then composed
/// again to say so to its own container (see `FlexiblePropagation`): every new row of a list
/// was composed twice, and the second time cost as much as the first. Rows of a list are built
/// alike. The container at the same place in the row before learned the same thing, so a new
/// container starts from what that one learned (`FlexiblePredictions`) and is composed once.
/// What it started from is checked when its content has been composed, and corrected, with a
/// second composition as before, when the content asked for something else.
internal class FlexibleSite(val hash: Int) {
    /// Set by a lazy container: every item starts the same path, whichever item it is.
    var itemRoots = false
    private var children = 0

    fun child(shape: Int): FlexibleSite {
        val ordinal = if (itemRoots) 0 else ++children
        return FlexibleSite((hash * 31 + ordinal) * 31 + shape)
    }
}

internal fun flexibleChildSite(enclosing: FlexibleSite?, shape: Int): FlexibleSite {
    return enclosing?.child(shape) ?: FlexibleSite(31 + shape)
}

/// What a container was asked to be, as far as it tells containers at the same place apart.
internal fun flexibleShape(axis: Int, eraseAxis: Boolean, scrolls: Boolean, fixedWidth: Boolean, widthIdeal: Float?, widthMin: Float?, widthMax: Float?, fixedHeight: Boolean, heightIdeal: Float?, heightMin: Float?, heightMax: Float?): Int {
    var hash = axis
    hash = hash * 31 + (if (eraseAxis) 1 else 0)
    hash = hash * 31 + (if (scrolls) 1 else 0)
    hash = hash * 31 + (if (fixedWidth) 1 else 0)
    hash = hash * 31 + (widthIdeal?.hashCode() ?: 0)
    hash = hash * 31 + (widthMin?.hashCode() ?: 0)
    hash = hash * 31 + (widthMax?.hashCode() ?: 0)
    hash = hash * 31 + (if (fixedHeight) 1 else 0)
    hash = hash * 31 + (heightIdeal?.hashCode() ?: 0)
    hash = hash * 31 + (heightMin?.hashCode() ?: 0)
    hash = hash * 31 + (heightMax?.hashCode() ?: 0)
    return hash
}

internal class FlexiblePrediction(val width: Float?, val height: Float?)

/// What the content of the container last composed at each site asked for during its first
/// composition. `adb shell setprop debug.skipui.flexible.predict 0` turns predictions off.
internal object FlexiblePredictions {
    val enabled: Boolean = try {
        val systemProperties = Class.forName("android.os.SystemProperties")
        (systemProperties.getMethod("get", String::class.java).invoke(null, "debug.skipui.flexible.predict") as? String) != "0"
    } catch (_: Throwable) {
        true
    }
    private val learned = HashMap<Int, FlexiblePrediction>()

    /// While a container makes its own modifier from a prediction, the enclosing container is
    /// not told: it is told only what the content really asks for.
    var peeking = false

    fun get(site: Int): FlexiblePrediction? {
        return if (enabled) learned[site] else null
    }

    fun put(site: Int, width: Float?, height: Float?) {
        if (!enabled) return
        val existing = learned[site]
        if (existing != null && existing.width == width && existing.height == height) return
        if (learned.size > 20000) learned.clear()
        learned[site] = FlexiblePrediction(width, height)
    }
}

/// A container's value, read without making what reads it depend on it.
internal fun flexibleCurrent(state: MutableState<Float?>): Float? {
    return Snapshot.withoutReadObservation { state.value }
}
