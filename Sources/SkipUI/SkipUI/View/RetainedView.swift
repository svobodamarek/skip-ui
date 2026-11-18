// Copyright 2023–2026 Skip
// SPDX-License-Identifier: MPL-2.0
#if !SKIP_BRIDGE
#if SKIP
import androidx.compose.runtime.Composable
#endif

/// A view that is built and composed when it first appears and when `token`
/// changes, and left as it is otherwise: see RetainedContent.kt.
///
/// It stands for its content as one view. A container that composes it does
/// not look inside, so the content is not built (no Swift body runs, nothing
/// crosses the bridge) while the token is equal.
// SKIP @bridge
public struct RetainedView : View, Renderable {
    let token: Int64
    let followsBuilderReads: Bool
    let content: () -> any View

    // SKIP @bridge
    public init(bridgedToken: Int64, followsBuilderReads: Bool, bridgedContent: @escaping () -> any View) {
        self.token = bridgedToken
        self.followsBuilderReads = followsBuilderReads
        self.content = bridgedContent
    }

    #if SKIP
    @Composable override func Evaluate(context: ComposeContext, options: Int) -> kotlin.collections.List<Renderable> {
        return listOf(self)
    }

    @Composable override func Render(context: ComposeContext) {
        RenderRetained(token: token, followsBuilderReads: followsBuilderReads, content: content, context: context)
    }
    #else
    public var body: some View {
        stubView()
    }
    #endif
}

#endif
