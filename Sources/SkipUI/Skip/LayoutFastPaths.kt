// Copyright 2023–2026 Skip
// SPDX-License-Identifier: MPL-2.0
package skip.ui

/// Layout modifiers that have a cheaper way for the common case, each with a switch to
/// measure it against the general way: `adb shell setprop <name> 0`, then restart the app.
internal object LayoutFastPaths {
    /// `debug.skipui.padding.fast 0`: every padding goes through `PaddingLayout` again.
    val padding: Boolean = property("debug.skipui.padding.fast") != "0"

    private fun property(name: String): String? = try {
        val systemProperties = Class.forName("android.os.SystemProperties")
        systemProperties.getMethod("get", String::class.java).invoke(null, name) as? String
    } catch (_: Throwable) {
        null
    }
}
