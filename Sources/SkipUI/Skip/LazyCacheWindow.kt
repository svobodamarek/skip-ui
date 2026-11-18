// Copyright 2023–2026 Skip
// SPDX-License-Identifier: MPL-2.0
package skip.ui

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable

/// How lazy stacks and lists keep and prepare rows around the viewport.
///
/// A row of a bridged SwiftUI list is expensive to compose: its body runs in
/// Swift and every view and modifier crosses JNI. Compose's default prefetch
/// composes one row ahead, and only when a whole row fits into the idle time of
/// one frame; an expensive row never fits, so it was composed in the frame that
/// needed it and that frame was late. A row that left the viewport was composed
/// again when the scroll came back.
///
/// With a cache window, rows stay composed for a distance behind the viewport and
/// are composed for a distance ahead of it. Pausable composition lets that work
/// stop at the frame deadline and continue in the next idle time, so preparing a
/// row no longer has to fit into one frame.
///
/// The distances are fractions of the viewport. For measuring, the adb shell can
/// override them without a rebuild (restart the app afterwards):
/// `setprop debug.skipui.lazy.ahead 0.5`, `debug.skipui.lazy.behind`, and
/// `debug.skipui.lazy.pausable 0`. A window of `0` and `0` restores the default
/// one-row prefetch.
@OptIn(ExperimentalFoundationApi::class)
internal object LazyCacheWindowSettings {
    val window: LazyLayoutCacheWindow?

    init {
        val ahead = floatProperty("debug.skipui.lazy.ahead", 1.0f)
        val behind = floatProperty("debug.skipui.lazy.behind", 1.0f)
        ComposeFoundationFlags.isPausableCompositionInPrefetchEnabled = floatProperty("debug.skipui.lazy.pausable", 1.0f) != 0.0f
        window = if (ahead > 0.0f || behind > 0.0f) LazyLayoutCacheWindow(aheadFraction = ahead, behindFraction = behind) else null
    }

    private fun floatProperty(name: String, default: Float): Float {
        return try {
            val systemProperties = Class.forName("android.os.SystemProperties")
            val value = systemProperties.getMethod("get", String::class.java).invoke(null, name) as? String
            value?.toFloatOrNull() ?: default
        } catch (_: Throwable) {
            default
        }
    }
}

/// The list state of a lazy stack or list: `rememberLazyListState` with the
/// cache window above.
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberCachingLazyListState(initialFirstVisibleItemIndex: Int = 0): LazyListState {
    val window = LazyCacheWindowSettings.window
    return if (window != null) {
        rememberLazyListState(cacheWindow = window, initialFirstVisibleItemIndex = initialFirstVisibleItemIndex)
    } else {
        rememberLazyListState(initialFirstVisibleItemIndex = initialFirstVisibleItemIndex)
    }
}

/// For a list that starts at its end (`defaultScrollAnchor(.bottom)`): while the list has no
/// rows, or rests at its end, asks for the end at the next measure.
///
/// A conversation's list is composed before its messages have been read, with no rows, and the
/// measure of an empty list puts it back at its first row. The messages then arrived at the
/// first row: a screen of the oldest ones was composed and shown, and the newest ones were
/// composed only when the list was scrolled to its end a frame later. A third of a second,
/// twice the rows, and the wrong end of the conversation on screen first.
///
/// The same when rows change under a list that rests at its end. A list keeps its first
/// visible row in place by that row's key, which it only knows for the rows near the viewport:
/// when a thousand older rows arrive above (the rest of a conversation's history behind its
/// first page) the row is no longer where the list looks for it, and the list stays at the
/// same position in a different conversation. Asked for its end before that measure, it
/// never shows anything else; a new last row is on screen in the frame it arrives in.
///
/// A request past the last row is brought back to it by the measure, which fills the viewport
/// upward from there.
internal fun positionEmptyListAtEnd(state: LazyListState) {
    androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
        val isEmpty = state.layoutInfo.totalItemsCount == 0
        if (isEmpty || (!state.canScrollForward && !state.isScrollInProgress)) {
            state.requestScrollToItem(index = 1000000000)
        }
    }
}
