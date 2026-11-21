// Copyright 2023–2026 Skip
// SPDX-License-Identifier: MPL-2.0
#if !SKIP_BRIDGE
#if SKIP
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
#elseif canImport(CoreGraphics)
import struct CoreGraphics.CGFloat
#endif

#if SKIP
private func anchoredItemOffset(_ info: LazyListLayoutInfo, itemSize: Int, fraction: Double) -> Double {
    let remaining = max(0, info.viewportEndOffset - info.viewportStartOffset - itemSize)
    return Double(info.viewportStartOffset) + Double(remaining) * fraction
}
#endif

// SKIP @bridge
public struct LazyVStack : View, Renderable {
    let alignment: HorizontalAlignment
    let spacing: CGFloat?
    let content: ComposeBuilder

    public init(alignment: HorizontalAlignment = .center, spacing: CGFloat? = nil, pinnedViews: PinnedScrollableViews = [], @ViewBuilder content: () -> any View) {
        self.alignment = alignment
        self.spacing = spacing
        self.content = ComposeBuilder.from(content)
    }

    // SKIP @bridge
    public init(alignmentKey: String, spacing: CGFloat?, bridgedPinnedViews: Int, bridgedContent: any View) {
        self.alignment = HorizontalAlignment(key: alignmentKey)
        self.spacing = spacing
        self.content = ComposeBuilder.from { bridgedContent }
    }

    #if SKIP
    @Composable override func Render(context: ComposeContext) {
        LogWatchScope(what: "lazy stack")
        // Let any parent scroll view know about our builtin scrolling. If there is a parent scroll
        // view that didn't already know, abort and wait for recompose to avoid fatal nested scroll error
        PreferenceValues.shared.contribute(context: context, key: BuiltinScrollAxisSetPreferenceKey.self, value: Axis.Set.vertical)
        guard !EnvironmentValues.shared._scrollAxes.contains(Axis.Set.vertical) else {
            return
        }

        let columnAlignment = alignment.asComposeAlignment()
        let columnArrangement = Arrangement.spacedBy((spacing ?? 8.0).dp, alignment: androidx.compose.ui.Alignment.CenterVertically)
        let isScrollEnabled = EnvironmentValues.shared._scrollViewAxes.contains(.vertical)
        let scrollAxes: Axis.Set = isScrollEnabled ? Axis.Set.vertical : []
        let scrollTargetBehavior = EnvironmentValues.shared._scrollTargetBehavior

        let searchableState = EnvironmentValues.shared._searchableState
        let isSearchable = searchableState?.isOnNavigationStack == false

        let renderables = content.EvaluateLazyItems(level: 0, context: context)
        let itemCollector = remember { mutableStateOf(LazyItemCollector()) }
        ComposeContainer(axis: .vertical, scrollAxes: scrollAxes, modifier: context.modifier, fillWidth: true) { modifier in
            // Every item is built alike: a container in a new item starts from what the one at its
            // place in the item before learned (FlexibleSite in FlexiblePropagation.kt)
            EnvironmentValues.shared._flexibleSite?.itemRoots = true
            LogWatchScope(what: "lazy stack container content")
            IgnoresSafeAreaLayout(expandInto: [], checkEdges: [.bottom], modifier: modifier) { _, safeAreaEdges in
                LogWatchScope(what: "lazy stack safe area content")
                // Integrate with our scroll-to-top and ScrollViewReader
                // Rows stay composed behind the viewport and are prepared ahead of it: see LazyCacheWindow.kt
                // `defaultScrollAnchor(.bottom)`: the list starts at its end. Started at its first
                // row it composed a screen of its oldest rows, showed them for a moment, and
                // composed the newest ones only when it was scrolled to the end afterwards. An
                // index past the last row is brought back to it by the first measure, which
                // then fills the viewport upward from there.
                let startsAtEnd = EnvironmentValues.shared._defaultScrollAnchorIsBottom
                let listState = rememberCachingLazyListState(initialFirstVisibleItemIndex = startsAtEnd ? 1000000000 : (isSearchable ? 1 : 0))
                if startsAtEnd {
                    // A list that was composed empty: see positionEmptyListAtEnd in LazyCacheWindow.kt
                    positionEmptyListAtEnd(listState)
                }
                let flingBehavior = scrollTargetBehavior is ViewAlignedScrollTargetBehavior ? rememberSnapFlingBehavior(listState, SnapPosition.Start) : ScrollableDefaults.flingBehavior()
                let coroutineScope = rememberCoroutineScope()
                PreferenceValues.shared.contribute(context: context, key: ScrollToTopPreferenceKey.self, value: ScrollToTopAction(key: listState) {
                    coroutineScope.launch {
                        listState.animateScrollToItem(0)
                    }
                })
                let targetScroll = remember { mutableStateOf<Job?>(nil) }
                LaunchedEffect(listState) {
                    listState.interactionSource.interactions.collect { interaction in
                        if interaction is DragInteraction.Start { targetScroll.value?.cancel() }
                    }
                }
                let scrollToID = ScrollToIDAction(key: listState) { id, anchor in
                    guard let itemIndex = itemCollector.value.index(for: id) else { return }
                    let animated = Animation.isInWithAnimation
                    let fraction = anchor?.y
                    targetScroll.value?.cancel()
                    targetScroll.value = coroutineScope.launch {
                        for correction in 0..<4 {
                            guard itemCollector.value.index(for: id) == itemIndex else { return }
                            if fraction == nil || listState.layoutInfo.visibleItemsInfo.none({ $0.index == itemIndex }) {
                                if animated {
                                    listState.animateScrollToItem(itemIndex)
                                } else {
                                    listState.scrollToItem(itemIndex)
                                }
                            }
                            var info = listState.layoutInfo
                            guard let fraction, fraction.isFinite,
                                  var item = info.visibleItemsInfo.firstOrNull({ $0.index == itemIndex }) else { return }
                            // A newly composed row can briefly measure taller than the viewport.
                            // Keep the row visible while its height settles before moving into it.
                            if item.size > info.viewportEndOffset - info.viewportStartOffset {
                                let provisionalSize = item.size
                                _ = withTimeoutOrNull(250) {
                                    snapshotFlow { listState.layoutInfo }.first { next in
                                        next.visibleItemsInfo.firstOrNull({ $0.index == itemIndex })?.size != provisionalSize
                                    }
                                }
                                guard !listState.isScrollInProgress, itemCollector.value.index(for: id) == itemIndex else { return }
                                info = listState.layoutInfo
                                guard let measured = info.visibleItemsInfo.firstOrNull({ $0.index == itemIndex }) else { return }
                                item = measured
                            }
                            let offset = anchoredItemOffset(info, itemSize: item.size, fraction: fraction)
                            let scrollOffset = Int((-offset).rounded())
                            if animated {
                                listState.animateScrollToItem(itemIndex, scrollOffset)
                            } else {
                                listState.scrollToItem(itemIndex, scrollOffset)
                            }
                            guard fraction > 0, fraction < 1 else { return }
                            // An earlier row can resize after placement and shift the retained offset.
                            // A keyboard transition can change the viewport in the same way.
                            let drifted = withTimeoutOrNull(1500) {
                                snapshotFlow {
                                    let current = listState.layoutInfo
                                    guard let placed = current.visibleItemsInfo.firstOrNull({ $0.index == itemIndex }) else { return true }
                                    let desired = anchoredItemOffset(current, itemSize: placed.size, fraction: fraction)
                                    let delta = Double(placed.offset) - desired
                                    return (delta > 1 && listState.canScrollForward) || (delta < -1 && listState.canScrollBackward)
                                }.first { $0 }
                            }
                            guard drifted == true else { return }
                            // Wait for reflow before applying another offset to the same row.
                            delay(150)
                            guard itemCollector.value.index(for: id) == itemIndex else { return }
                            if correction == 3 {
                                if listState.layoutInfo.visibleItemsInfo.none({ $0.index == itemIndex }) {
                                    listState.scrollToItem(itemIndex)
                                }
                                return
                            }
                        }
                    }
                }
                PreferenceValues.shared.contribute(context: context, key: ScrollToIDPreferenceKey.self, value: scrollToID)
                if safeAreaEdges.contains(Edge.Set.bottom) {
                    PreferenceValues.shared.contribute(context: context, key: ToolbarPreferenceKey.self, value: ToolbarPreferences(scrollableState: listState, for: [ToolbarPlacement.bottomBar]))
                    PreferenceValues.shared.contribute(context: context, key: TabBarPreferenceKey.self, value: ToolbarBarPreferences(scrollableState: listState))
                }

                // `defaultScrollAnchor(.bottom)`: start at the end and stay there. The list keeps
                // its first visible row in place, so content that grows below it, a new last row
                // or a viewport the keyboard shortens would otherwise push the end out of sight.
                // A change with the first visible row unmoved is such a change, not a scroll.
                if EnvironmentValues.shared._defaultScrollAnchorIsBottom {
                    LaunchedEffect(listState) {
                        var wasAtEnd = true
                        var restingIndex = -1
                        var restingOffset = -1
                        snapshotFlow {
                            listOf(listState.layoutInfo.totalItemsCount, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, listState.canScrollForward ? 1 : 0, listState.isScrollInProgress ? 1 : 0, listState.layoutInfo.viewportEndOffset)
                        }
                        .distinctUntilChanged()
                        .collect { state in
                            let count = state[0]
                            let canScrollForward = state[3] == 1
                            let isScrolling = state[4] == 1
                            if !isScrolling {
                                let isUnmoved = restingIndex < 0 || (state[1] == restingIndex && state[2] == restingOffset)
                                if canScrollForward && wasAtEnd && isUnmoved && count > 0 {
                                    listState.scrollToItem(count - 1, 1000000)
                                } else {
                                    wasAtEnd = !canScrollForward
                                }
                                restingIndex = listState.firstVisibleItemIndex
                                restingOffset = listState.firstVisibleItemScrollOffset
                            }
                        }
                    }
                }

                // Observe scroll position changes and contribute them via preferences
                // In a composable of its own: the first visible index changes all the
                // time while scrolling, and a read here would compose this container and
                // every visible row again for each row scrolled (upstream skip-ui 4ac6fcc).
                ContributeScrollPosition(context: context, scrollState: listState, itemCollector: itemCollector.value) { listState.firstVisibleItemIndex }

                EnvironmentValues.shared.setValues {
                    $0.set_scrollTargetBehavior(nil)
                    return ComposeResult.ok
                } in: {
                    // Combine contentPadding with contentMargins additively
                    var contentPadding = EnvironmentValues.shared._contentPadding.asPaddingValues()
                    if let contentMargins = EnvironmentValues.shared._contentMargins?.asComposePaddingValues(for: .automatic) {
                        contentPadding = contentPadding.adding(contentMargins)
                    }
                    EnvironmentValues.shared.setValues {
                        $0.set_contentPadding(EdgeInsets())
                        return ComposeResult.ok
                    } in: {
                    LogWatchScope(what: "lazy stack column")
                    LazyColumn(state: listState, modifier: Modifier.fillMaxWidth(), verticalArrangement: columnArrangement, horizontalAlignment: columnAlignment, contentPadding: contentPadding, userScrollEnabled: isScrollEnabled, flingBehavior: flingBehavior) {
                        itemCollector.value.initialize(
                            startItemIndex: isSearchable ? 1 : 0,
                            item: { renderable, _ in
                                item {
                                    renderable.Render(context: context.content(scope: self))
                                }
                            },
                            indexedItems: { range, identifier, _, _, _, _, factory in
                                let count = range.endExclusive - range.start
                                let key: ((Int) -> String)? = identifier == nil ? nil : { lazyItemKey(identifier!, $0 + range.start) }
                                items(count: count, key: key) { index in
                                    let scopedContext = context.content(scope: self)
                                    factory(index + range.start, scopedContext).Render(context: scopedContext)
                                }
                            },
                            objectItems: { objects, identifier, _, _, _, _, factory in
                                let key: (Int) -> String = { composeBundleString(for: identifier(objects[$0])) }
                                items(count: objects.count, key: key) { index in
                                    let scopedContext = context.content(scope: self)
                                    factory(objects[index], scopedContext).Render(context: scopedContext)
                                }
                            },
                            objectBindingItems: { objectsBinding, identifier, _, _, _, _, _, factory in
                                let key: (Int) -> String = { composeBundleString(for: identifier(objectsBinding.wrappedValue[$0])) }
                                items(count: objectsBinding.wrappedValue.count, key: key) { index in
                                    let scopedContext = context.content(scope: self)
                                    factory(objectsBinding, index, scopedContext).Render(context: scopedContext)
                                }
                            },
                            sectionHeader: { content in
                                for renderable in content {
                                    item {
                                        renderable.Render(context: context.content(scope: self))
                                    }
                                }
                            },
                            sectionFooter: { content in
                                for renderable in content {
                                    item {
                                        renderable.Render(context: context.content(scope: self))
                                    }
                                }
                            }
                        )
                        if isSearchable {
                            item {
                                // We use the same logic in LazyVGrid
                                let modifier = Modifier
                                    .ignoreHorizontalContentPadding(
                                        start: contentPadding.asEdgeInsets().leading.dp,
                                        end: contentPadding.asEdgeInsets().trailing.dp
                                    )
                                    .padding(start: 16.dp, end: 16.dp, top: 16.dp, bottom: 8.dp)
                                    .fillMaxWidth()
                                SearchField(state: searchableState!, context: context.content(modifier: modifier, scope: self))
                            }
                        }
                        for renderable in renderables {
                            if let factory = renderable as? LazyItemFactory, factory.shouldProduceLazyItems() {
                                factory.produceLazyItems(collector: itemCollector.value, modifiers: listOf(), level: 0)
                            } else {
                                itemCollector.value.item(renderable, 0)
                            }
                        }
                    }
                    }
                }
            }
        }
    }
    #else
    public var body: some View {
        stubView()
    }
    #endif
}

#endif
