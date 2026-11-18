// Copyright 2023–2026 Skip
// SPDX-License-Identifier: MPL-2.0
package skip.ui

import android.content.res.Configuration
import androidx.compose.material3.ColorScheme

/// The Material color scheme last built for light and for dark, with the configuration it
/// was built under. See `ColorScheme.asMaterialTheme()`: Material compares schemes by
/// identity, so the same colors have to come as the same object.
///
/// Keyed on the configuration and not on the context: the scheme is read from system
/// resources (the wallpaper's palette) and the app's accent color, and a change of either
/// arrives as a new configuration. A dialog has a configuration object of its own, equal to
/// the activity's, so configurations are compared by value.
internal object MaterialColorSchemeCache {
    private class Entry(val configuration: Configuration, val scheme: ColorScheme)

    private var light: Entry? = null
    private var dark: Entry? = null

    fun scheme(isDark: Boolean, configuration: Configuration): ColorScheme? {
        val entry = (if (isDark) dark else light) ?: return null
        return if (entry.configuration === configuration || entry.configuration == configuration) entry.scheme else null
    }

    fun store(scheme: ColorScheme, isDark: Boolean, configuration: Configuration) {
        val entry = Entry(configuration, scheme)
        if (isDark) dark = entry else light = entry
    }
}
