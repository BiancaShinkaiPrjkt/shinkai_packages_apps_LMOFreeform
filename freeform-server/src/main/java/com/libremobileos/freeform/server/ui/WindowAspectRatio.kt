package com.libremobileos.freeform.server.ui

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Optional aspect ratio presets for a freeform window. Ratios describe landscape windows;
 * portrait windows use the inverse automatically.
 */
enum class AspectRatioMode(
    val label: String,
    val shortLabel: String,
    val ratio: Float
) {
    ORIGINAL("Original / Auto", "Auto", 0f),
    RATIO_16_9("16:9", "16:9", 16f / 9f),
    RATIO_16_10("16:10", "16:10", 16f / 10f),
    RATIO_4_3("4:3", "4:3", 4f / 3f),
    RATIO_1_1("1:1", "1:1", 1f),
    RATIO_20_9("20:9", "20:9", 20f / 9f),
    RATIO_21_9("21:9", "21:9", 21f / 9f),
    RATIO_18_9("18:9", "18:9", 18f / 9f),
    RATIO_19_5_9("19.5:9", "19.5:9", 19.5f / 9f),
    RATIO_3_2("3:2", "3:2", 3f / 2f),
    FREE("Free", "Free", -1f);

    val isPreset: Boolean
        get() = ratio > 0f
}

data class WindowSize(val width: Int, val height: Int)

data class WindowBounds(
    val minWidth: Int,
    val minHeight: Int,
    val maxWidth: Int,
    val maxHeight: Int
)

/**
 * Single source of truth for aspect ratio math. The stored ratio is always width / height for a
 * landscape window. Portrait windows use its inverse, so no caller has to swap dimensions twice.
 */
object AspectRatioCalculator {
    const val MIN_DIMENSION = 25

    fun widthHeightRatio(mode: AspectRatioMode, targetPortrait: Boolean): Float? {
        if (!mode.isPreset) return null
        if (mode.ratio == 1f) return 1f
        return if (targetPortrait) 1f / mode.ratio else mode.ratio
    }

    fun fromArea(
        mode: AspectRatioMode,
        targetPortrait: Boolean,
        area: Double,
        bounds: WindowBounds
    ): WindowSize? {
        val ratio = widthHeightRatio(mode, targetPortrait) ?: return null
        if (!area.isFinite() || area <= 0.0) return null
        val width = sqrt(area * ratio)
        val height = sqrt(area / ratio)
        return fitRatio(ratio, width, height, bounds)
    }

    fun fromResize(
        mode: AspectRatioMode,
        targetPortrait: Boolean,
        proposedWidth: Int,
        proposedHeight: Int,
        widthDriven: Boolean,
        bounds: WindowBounds
    ): WindowSize? {
        val ratio = widthHeightRatio(mode, targetPortrait) ?: return null
        val width: Double
        val height: Double
        if (widthDriven) {
            width = proposedWidth.toDouble()
            height = width / ratio
        } else {
            height = proposedHeight.toDouble()
            width = height * ratio
        }
        return fitRatio(ratio, width, height, bounds)
    }

    fun previewSize(
        mode: AspectRatioMode,
        targetPortrait: Boolean,
        boxWidth: Int,
        boxHeight: Int
    ): WindowSize? {
        val ratio = widthHeightRatio(mode, targetPortrait) ?: return null
        val safeWidth = boxWidth.coerceAtLeast(1)
        val safeHeight = boxHeight.coerceAtLeast(1)
        val widthFromHeight = safeHeight * ratio
        return if (widthFromHeight <= safeWidth) {
            WindowSize(widthFromHeight.roundToInt().coerceAtLeast(1), safeHeight)
        } else {
            WindowSize(safeWidth, (safeWidth / ratio).roundToInt().coerceAtLeast(1))
        }
    }

    private fun fitRatio(
        ratio: Float,
        desiredWidth: Double,
        desiredHeight: Double,
        bounds: WindowBounds
    ): WindowSize {
        val minWidth = bounds.minWidth.coerceAtLeast(1)
        val minHeight = bounds.minHeight.coerceAtLeast(1)
        val maxWidth = bounds.maxWidth.coerceAtLeast(minWidth)
        val maxHeight = bounds.maxHeight.coerceAtLeast(minHeight)

        var width = desiredWidth.takeIf { it.isFinite() && it > 0.0 }
            ?: (minWidth.toDouble() * ratio)
        var height = width / ratio

        val fitScale = min(1.0, min(maxWidth / width, maxHeight / height))
        width *= fitScale
        height = width / ratio

        if (width < minWidth || height < minHeight) {
            val upScale = max(minWidth / width, minHeight / height)
            val availableScale = min(maxWidth / width, maxHeight / height)
            val scale = min(upScale, availableScale)
            if (scale > 1.0) {
                width *= scale
                height = width / ratio
            }
        }

        var integerWidth = width.roundToInt().coerceIn(minWidth, maxWidth)
        var integerHeight = (integerWidth / ratio).roundToInt()

        if (integerHeight > maxHeight) {
            integerHeight = maxHeight
            integerWidth = (integerHeight * ratio).roundToInt().coerceIn(minWidth, maxWidth)
        } else if (integerHeight < minHeight) {
            integerHeight = minHeight
            integerWidth = (integerHeight * ratio).roundToInt().coerceIn(minWidth, maxWidth)
        }

        if (integerWidth > maxWidth) {
            integerWidth = maxWidth
            integerHeight = (integerWidth / ratio).roundToInt().coerceIn(minHeight, maxHeight)
        } else if (integerWidth < minWidth) {
            integerWidth = minWidth
            integerHeight = (integerWidth / ratio).roundToInt().coerceIn(minHeight, maxHeight)
        }

        return WindowSize(integerWidth, integerHeight)
    }
}
