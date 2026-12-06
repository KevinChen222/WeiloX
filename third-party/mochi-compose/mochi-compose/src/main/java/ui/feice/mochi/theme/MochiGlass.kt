// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 液态玻璃样式：标准、厚实和毛玻璃。厚实沿用标准的折射、边光、投影，磨砂更厚、透出的背景更少，
 * 照 iOS 27 菜单、警告框的玻璃（FlClash 在模拟器上的拟合）。
 */
public enum class MochiGlassStyle {
    /** 标准玻璃：8pt 模糊、外折射、边缘渗色、按尺寸出现的投影和环形阴影；面色分浅色、深色两套。栏和栏里的控件用 */
    Regular,

    /**
     * 厚实玻璃：12pt 模糊；浅色透出 45% 的背景、饱和度翻倍、提亮一成，深色把白压到中灰、黑抬到 32/255，色相和彩度不变。
     * 选择列表（菜单）、警告框用
     */
    Thick,

    /** Blurred in place with diffuse highlights, rim lighting and shadows. */
    Frosted,
}

/**
 * 液态玻璃材质。基于 Apache-2.0 的 `io.github.kyant0:backdrop:1.0.6` 渲染管线在 Android 13+ 提供
 * 背景活力（vibrancy）、硬件高斯模糊、边缘透镜折射、定向高光描边、环境投影、半透明面色与按压光晕，
 * 并可通过 [ui.feice.mochi.effect.glass.LocalMochiGlassTuning] 进行光学参数统一校准。
 *
 * - [style]：[MochiGlassStyle.Regular]、[MochiGlassStyle.Thick] 或 [MochiGlassStyle.Frosted]
 * - [tint]：染色（iOS 的 `.tint(_:)`），null 不染；透明度即染色层不透明度
 * - [adaptive]：可选按背后亮度自适应内容极性
 * - [spacing]：多块玻璃容器（`MochiGlassGroup`）元素间距参考值，默认 8dp
 * - [fallback]：没有背景来源或系统版本低于 Android 12 时的静态磨砂回退色；null 时按样式和深浅色取默认
 *
 * Android 12 提供硬件模糊与半透明面色降级；Android 10–11（API 29–30）绘制静态半透磨砂 [fallback]。
 */
@Immutable
public data class MochiGlass(
    val style: MochiGlassStyle = MochiGlassStyle.Regular,
    val tint: Color? = null,
    val adaptive: Boolean = true,
    val spacing: Dp = 8.dp,
    val fallback: Color? = null,
) {
    /** 没有背景时的纯色 */
    public fun fallbackColor(dark: Boolean): Color = fallback ?: when {
        style == MochiGlassStyle.Thick -> if (dark) Color(0xF02C2C2E) else Color(0xF2F5F5F7)
        dark -> Color(0xE62C2C2E)
        else -> Color(0xEBF5F5F7)
    }
}

/**
 * 内置档位：两种样式，加上系统蓝染色。深色玻璃不用染色，跟着主题的深色走。
 */
public object MochiGlassDefaults {
    /** 标准玻璃（栏、菜单、面板、弹窗、栏里的控件） */
    public val Regular: MochiGlass = MochiGlass()

    /** 厚实玻璃（选择列表、警告框） */
    public val Thick: MochiGlass = MochiGlass(style = MochiGlassStyle.Thick)

    /** 系统蓝染色的标准玻璃（强调按钮） */
    public val TintedBlue: MochiGlass = MochiGlass(tint = Color(0xFF0A84FF))
}

/**
 * 整套玻璃材质：栏、控件、面板用 [glass]，选择列表（菜单）和警告框用更实的 [menu]；[scrollEdge] 是滚动边缘效果。
 */
public fun mochiGlassMaterials(
    glass: MochiGlass = MochiGlassDefaults.Regular,
    menu: MochiGlass = if (glass.style == MochiGlassStyle.Frosted) glass else MochiGlassDefaults.Thick,
    scrollEdge: MochiScrollEdge? = MochiScrollEdge.Default,
): MochiMaterials = MochiMaterials(
    bar = glass,
    scrollEdge = scrollEdge,
    control = glass,
    menu = menu,
    alert = menu,
    sheet = glass,
)
