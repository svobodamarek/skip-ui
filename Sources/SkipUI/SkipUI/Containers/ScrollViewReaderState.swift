// Copyright 2026 Skip
// SPDX-License-Identifier: MPL-2.0
#if !SKIP_BRIDGE && SKIP
/// Imperative proxy lifetime, owned by one mounted ScrollViewReader. This is
/// deliberately not snapshot state: commands must not invalidate composition.
final class ScrollViewReaderState {
    private struct Request {
        let id: Any
        let anchor: UnitPoint?
    }

    private var active = true
    private var action: ScrollToIDAction?
    private var pending: Request?

    func scrollTo(_ id: Any, anchor: UnitPoint? = nil) {
        guard active else { return }
        guard let action else {
            // Before lazy registration, only the latest request is meaningful.
            pending = Request(id: id, anchor: anchor)
            return
        }
        action.action(id, anchor)
    }

    func update(_ action: ScrollToIDAction) {
        guard active else { return }
        guard action.key != nil else {
            self.action = nil
            return
        }
        self.action = action
        if let request = pending {
            pending = nil
            action.action(request.id, request.anchor)
        }
    }

    func retire() {
        active = false
        action = nil
        pending = nil
    }
}
#endif
