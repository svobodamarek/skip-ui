// Copyright 2025–2026 Skip
#if !SKIP_BRIDGE

/// Support for bridged`SwiftUI.@Environment`.
///
/// The Compose side manages object lifecycles, so we hold references to the native value.
/// Environment values are not necessarily bridged or bridgable, so we use an opaque pointer.
/// This support object is placed in the Compose environment.
// SKIP @bridge
public final class EnvironmentSupport {
    /// Supply a Swift pointer to an object that holds the environment value and a block to release the object on finalize.
    // SKIP @bridge
    public init(valueHolder: Int64) {
        self.valueHolder = valueHolder
        self.builtinValue = nil
        self.comparison = nil
        self.isBuiltin = false
    }

    /// Optional native equality token for custom environment values. The
    /// opaque holder still owns the value read by native property wrappers.
    // SKIP @bridge
    public init(valueHolder: Int64, comparison: Any?) {
        self.valueHolder = valueHolder
        self.builtinValue = nil
        self.comparison = comparison
        self.isBuiltin = false
    }

    // SKIP @bridge
    public init(builtinValue: Any?) {
        self.builtinValue = builtinValue
        self.valueHolder = Int64(0)
        self.comparison = nil
        self.isBuiltin = true
    }

    #if SKIP
    deinit {
        if valueHolder != Int64(0) {
            valueHolder = Swift_release(valueHolder)
        }
    }

    /// - Seealso `SkipSwiftUI.Environment`
    // SKIP EXTERN
    private func Swift_release(Swift_valueHolder: Int64) -> Int64

    public override func equals(other: Any?) -> Bool {
        guard let other = other as? EnvironmentSupport else { return false }
        if isBuiltin || other.isBuiltin {
            // A builtin value (a color scheme, a size class) is a plain value, and two
            // supports that carry equal values are equal. Compared by identity, every
            // `.environment(\.colorScheme, ...)` counted as a change each time it was
            // composed, and composed every view that reads the color scheme again.
            return isBuiltin && other.isBuiltin && builtinValue == other.builtinValue
        }
        guard let comparison, let otherComparison = other.comparison else {
            return self === other
        }
        return comparison == otherComparison
    }

    public override func hashCode() -> Int {
        if isBuiltin {
            return builtinValue?.hashCode() ?? 0
        }
        return comparison?.hashCode() ?? System.identityHashCode(self)
    }

    /// A native value that cannot be compared (a closure, a struct that holds one): every
    /// time it is supplied it counts as a new value, whether or not it is.
    var isOpaque: Bool {
        return comparison == nil && !isBuiltin
    }
    #endif


    // SKIP @bridge
    public private(set) var valueHolder: Int64

    // SKIP @bridge
    public let builtinValue: Any?

    private let comparison: Any?
    private let isBuiltin: Bool
}

#endif
