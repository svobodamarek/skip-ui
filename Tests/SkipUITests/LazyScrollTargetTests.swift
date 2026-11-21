// Copyright 2026 Skip
// SPDX-License-Identifier: MPL-2.0
#if SKIP
import SwiftUI
import XCTest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlin.math.abs

final class LazyScrollTargetTests: SkipUITestCase {
    // SKIP INSERT: @get:org.junit.Rule val composeRule = createComposeRule()

    func testTailInsideLazyContentCanBeReachedByScrollViewReader() {
        composeRule.setContent { fixture(tailInside: true).Compose() }
        composeRule.onNodeWithText("Row 0").assertIsDisplayed()
        composeRule.onNodeWithText("Latest").performClick()
        composeRule.onNodeWithText("Row 29").assertIsDisplayed()
    }

    func testSiblingTailIsNotARegisteredLazyScrollTarget() {
        composeRule.setContent { fixture(tailInside: false).Compose() }
        composeRule.onNodeWithText("Row 0").assertIsDisplayed()
        composeRule.onNodeWithText("Latest").performClick()
        composeRule.onNodeWithText("Row 0").assertIsDisplayed()
        composeRule.onNodeWithText("Row 29").assertDoesNotExist()
    }

    func testProxyCapturedBeforeLazyRegistrationUsesTheMountedReader() {
        let captured = java.util.concurrent.atomic.AtomicReference<ScrollViewProxy?>(nil)
        composeRule.setContent {
            fixture(tailInside: true, captured: { proxy in
                _ = captured.compareAndSet(nil, proxy)
            }).Compose()
        }
        composeRule.onNodeWithText("Row 0").assertIsDisplayed()
        composeRule.runOnIdle {
            let proxy: ScrollViewProxy = captured.get()!
            proxy.scrollTo("tail", anchor: UnitPoint.bottom)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Row 29").assertIsDisplayed()
    }

    func testInitialTaskCanReachTailWithoutAnotherUserAction() {
        composeRule.setContent { fixture(tailInside: true, scrollOnMount: true).Compose() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Row 29").assertIsDisplayed()
    }

    func testVerticalAnchorPositionsMeasuredRow() {
        composeRule.setContent { fixture(tailInside: true).Compose() }
        composeRule.onNodeWithText("Center row").performClick()
        let viewport = composeRule.onNodeWithTag("scroll-viewport").fetchSemanticsNode().boundsInRoot
        let centered = composeRule.onNodeWithTag("anchor-row-14").fetchSemanticsNode().boundsInRoot
        XCTAssertTrue(abs(centered.center.y - viewport.center.y) <= Float(1), "Centered row: \(centered) in \(viewport)")

        composeRule.onNodeWithText("Move row to bottom").performClick()
        let bottom = composeRule.onNodeWithTag("anchor-row-14").fetchSemanticsNode().boundsInRoot
        XCTAssertTrue(abs(bottom.bottom - viewport.bottom) <= Float(1), "Bottom row: \(bottom) in \(viewport)")
    }

    func testVerticalAnchorWaitsForAnOversizedRowsFinalHeight() {
        composeRule.setContent { fixture(tailInside: true, shrinkTarget: true).Compose() }
        composeRule.onNodeWithText("Center row").performClick()
        let viewport = composeRule.onNodeWithTag("scroll-viewport").fetchSemanticsNode().boundsInRoot
        composeRule.waitUntil(timeoutMillis: 3000) {
            let rows = composeRule.onAllNodesWithTag("anchor-row-14").fetchSemanticsNodes()
            guard let target = rows.firstOrNull() else { return false }
            let bounds = target.boundsInRoot
            let finalHeight = Float(68) * composeRule.density.density
            return abs(bounds.height - finalHeight) <= Float(1) &&
                abs(bounds.center.y - viewport.center.y) <= Float(1)
        }
    }

    func testPendingRequestIsLatestOnlyAndRetiredReaderCannotResumeIt() {
        let reader = ScrollViewReaderState()
        var received: [String] = []
        reader.scrollTo("superseded")
        reader.scrollTo("latest", anchor: UnitPoint.center)
        reader.update(ScrollToIDAction(key: nil, action: { _, _ in received.append("invalid") }))
        XCTAssertTrue(received.isEmpty)
        reader.update(ScrollToIDAction(key: "first-list", action: { id, anchor in
            received.append("first:" + (id as! String))
            XCTAssertEqual(anchor, UnitPoint.center)
        }))
        XCTAssertEqual(received, ["first:latest"])
        reader.update(ScrollToIDAction(key: "replacement-list", action: { id, _ in received.append("replacement:" + (id as! String)) }))
        reader.scrollTo("current")
        XCTAssertEqual(received, ["first:latest", "replacement:current"])
        reader.update(ScrollToIDAction(key: nil, action: { _, _ in received.append("invalid") }))
        reader.scrollTo("discarded")
        reader.retire()
        reader.update(ScrollToIDAction(key: "late-list", action: { _, _ in received.append("resurrected") }))
        reader.scrollTo("stale-proxy")
        XCTAssertEqual(received, ["first:latest", "replacement:current"])
    }

    private struct ResizingAnchorRow: View {
        @State var height = 480.0

        var body: some View {
            Text("Row 14")
                .frame(height: height)
                .task {
                    try? await Task.sleep(nanoseconds: 80_000_000)
                    height = 68
                }
        }
    }

    private func fixture(tailInside: Bool, captured: ((ScrollViewProxy) -> Void)? = nil,
                         scrollOnMount: Bool = false, shrinkTarget: Bool = false) -> some View {
        ScrollViewReader { proxy in
            captured?(proxy)
            return VStack {
                HStack {
                    Button("Latest") { proxy.scrollTo("tail", anchor: .bottom) }
                    Button("Center row") { proxy.scrollTo(14, anchor: .center) }
                    Button("Move row to bottom") { proxy.scrollTo(14, anchor: .bottom) }
                }
                ScrollView {
                    VStack(spacing: 0) {
                        LazyVStack(spacing: 2) {
                            ForEach(0..<30, id: \.self) { index in
                                Group {
                                    if index == 14 && shrinkTarget {
                                        ResizingAnchorRow()
                                    } else {
                                        Text("Row \(index)").frame(height: Double(index == 14 ? 68 : 40))
                                    }
                                }
                                .accessibilityIdentifier("anchor-row-\(index)")
                                .id(index)
                            }
                            if tailInside { Color.clear.frame(height: 1).id("tail") }
                        }
                        if !tailInside { Color.clear.frame(height: 1).id("tail") }
                    }
                }.frame(width: 320, height: 220)
                    .accessibilityIdentifier("scroll-viewport")
                    .task { if scrollOnMount { proxy.scrollTo("tail", anchor: .bottom) } }
            }
        }
    }
}
#endif
