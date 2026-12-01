package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.runtime.Immutable

/**
 * Global appearance tiers aligned with Apple Music UI Spec §1.1:
 * - [SYSTEM]: follows Android dark mode (`Light` / standard `iOS Dark`)
 * - [LIGHT]: crisp white canvas with `#FA233B` Apple Music red
 * - [DARK]: standard iOS dark (`#1C1C1E` / `#2C2C2E`) with `#FB5C74`
 * - [OLED_BLACK]: pure `#000000` canvas & `#0C0C0E` cards for OLED battery savings
 */
@Immutable
enum class AmThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
    OLED_BLACK,
}
