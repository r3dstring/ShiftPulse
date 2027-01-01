package com.shiftpulse.app

import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Classifies Excel cell fill RGB values (from OOXML styles or rasterized roster screenshots)
 * into operational duty areas:
 * - Yellow -> Field Duty
 * - Blue / Cyan -> Intermediate Area
 * - Pink / Magenta / Orchid -> Product Area
 */
object AreaColorClassifier {

    /**
     * Standard OOXML legacy 64-entry indexed color table (ECMA-376 Part 1, 18.8.27).
     */
    val standardIndexedPalette = intArrayOf(
        0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
        0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
        0x800000, 0x008000, 0x000080, 0x808000, 0x800080, 0x008080, 0xC0C0C0, 0x808080,
        0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF, 0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF,
        0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF, 0x800080, 0x800000, 0x008080, 0x0000FF,
        0x00CCFF, 0xCCFFFF, 0xCCFFCC, 0xFFFF99, 0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99,
        0x3366FF, 0x33CCCC, 0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696,
        0x003366, 0x339966, 0x003300, 0x333300, 0x993300, 0x993366, 0x333399, 0x333333
    )

    fun classifyWorkingArea(rgb: Int?, shiftCode: String?): DutyArea {
        if (rgb == null) return DutyArea.NONE
        if (shiftCode != null && ShiftCatalog.isNonWorkingCode(shiftCode)) return DutyArea.NONE

        val hsv = FloatArray(3)
        Color.RGBToHSV((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF, hsv)
        val h = hsv[0]
        val s = hsv[1]
        val v = hsv[2]

        // Reject white, black, and neutral gray backgrounds
        if (s < 0.14f || v < 0.28f) return DutyArea.NONE

        return when {
            // Yellow (pure #FFFF00 = 60 deg, light yellow #FFF9C4 = 54 deg, warm yellow #FFE699 = 45 deg)
            // When shift code is already known to be a working shift, accept 42..74 deg; otherwise keep strict 49..73 deg to avoid orange WO.
            (shiftCode != null && h in 42f..74f) || (shiftCode == null && h in 49f..74f) -> DutyArea.FIELD
            // Blue / Cyan (#00B0F0 = 196 deg, sky blue #5B9BD5 = 208 deg, royal/cornflower <= 255 deg)
            h in 172f..255f -> DutyArea.INTERMEDIATE
            // Pink / Magenta / Orchid (#D966D9 = 300 deg, hot pink = 330 deg, pastel rose = 348 deg)
            h in 275f..358f || (h < 10f && s <= 0.55f && v >= 0.72f) -> DutyArea.PRODUCT
            else -> DutyArea.NONE
        }
    }

    /**
     * Used during image OCR when a cell's glyph was missed:
     * vivid orange cells indicate Weekly Off ("WO"), vivid green cells indicate Leave ("L").
     */
    fun inferMissedShiftFromColor(rgb: Int?): String? {
        if (rgb == null) return null
        val hsv = FloatArray(3)
        Color.RGBToHSV((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF, hsv)
        val h = hsv[0]
        val s = hsv[1]
        val v = hsv[2]
        if (s < 0.28f || v < 0.30f) return null

        return when {
            h in 18f..47f && s >= 0.45f -> "WO"
            h in 78f..162f && s >= 0.30f -> "L"
            else -> null
        }
    }

    /**
     * Applies OOXML color tint transformation in HLS space (ECMA-376 18.8.3).
     */
    fun applyTint(rgb: Int, tint: Double): Int {
        if (abs(tint) < 1e-6) return rgb and 0xFFFFFF
        val r = ((rgb shr 16) and 0xFF) / 255.0
        val g = ((rgb shr 8) and 0xFF) / 255.0
        val b = (rgb and 0xFF) / 255.0

        val cMax = max(r, max(g, b))
        val cMin = min(r, min(g, b))
        val delta = cMax - cMin

        val l0 = (cMax + cMin) / 2.0
        val s = if (delta == 0.0) 0.0 else delta / (1.0 - abs(2.0 * l0 - 1.0))
        val h = when {
            delta == 0.0 -> 0.0
            cMax == r -> 60.0 * (((g - b) / delta) % 6.0)
            cMax == g -> 60.0 * (((b - r) / delta) + 2.0)
            else -> 60.0 * (((r - g) / delta) + 4.0)
        }.let { if (it < 0.0) it + 360.0 else it }

        val l = if (tint < 0.0) {
            l0 * (1.0 + tint)
        } else {
            l0 * (1.0 - tint) + tint
        }.coerceIn(0.0, 1.0)

        val c = (1.0 - abs(2.0 * l - 1.0)) * s
        val x = c * (1.0 - abs((h / 60.0) % 2.0 - 1.0))
        val m = l - c / 2.0

        val (r1, g1, b1) = when {
            h < 60.0 -> Triple(c, x, 0.0)
            h < 120.0 -> Triple(x, c, 0.0)
            h < 180.0 -> Triple(0.0, c, x)
            h < 240.0 -> Triple(0.0, x, c)
            h < 300.0 -> Triple(x, 0.0, c)
            else -> Triple(c, 0.0, x)
        }

        val rOut = ((r1 + m) * 255.0).roundToInt().coerceIn(0, 255)
        val gOut = ((g1 + m) * 255.0).roundToInt().coerceIn(0, 255)
        val bOut = ((b1 + m) * 255.0).roundToInt().coerceIn(0, 255)
        return (rOut shl 16) or (gOut shl 8) or bOut
    }
}
