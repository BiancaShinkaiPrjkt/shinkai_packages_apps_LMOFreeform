package com.libremobileos.freeform.server.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AspectRatioCalculatorTest {
    private val presets = AspectRatioMode.values().filter { it.isPreset }
    private val wideBounds = WindowBounds(25, 25, 5000, 5000)

    @Test
    fun originalAndFreeHaveNoRatio() {
        listOf(AspectRatioMode.ORIGINAL, AspectRatioMode.FREE).forEach { mode ->
            assertNull(AspectRatioCalculator.widthHeightRatio(mode, false))
            assertNull(AspectRatioCalculator.fromArea(mode, false, 480_000.0, wideBounds))
            assertNull(
                AspectRatioCalculator.fromResize(mode, false, 800, 450, true, wideBounds)
            )
            assertNull(AspectRatioCalculator.previewSize(mode, false, 42, 30))
        }
    }

    @Test
    fun portraitUsesReciprocalRatio() {
        presets.forEach { mode ->
            val landscape = AspectRatioCalculator.widthHeightRatio(mode, false)!!
            val portrait = AspectRatioCalculator.widthHeightRatio(mode, true)!!
            assertEquals(1f, landscape * portrait, 0.0001f)
            if (mode == AspectRatioMode.RATIO_1_1) {
                assertEquals(1f, landscape, 0.0001f)
                assertEquals(1f, portrait, 0.0001f)
            }
        }
    }

    @Test
    fun everyPresetKeepsRatioAndBoundsInBothOrientations() {
        presets.forEach { mode ->
            listOf(false, true).forEach { portrait ->
                val size = AspectRatioCalculator.fromArea(
                    mode,
                    portrait,
                    480_000.0,
                    wideBounds
                )!!
                assertTrue("$mode portrait=$portrait ${size.width}x${size.height}",
                    size.width in 25..5000 && size.height in 25..5000)
                assertEquals(
                    "$mode portrait=$portrait",
                    AspectRatioCalculator.widthHeightRatio(mode, portrait)!!,
                    size.width.toFloat() / size.height,
                    0.02f
                )
            }
        }
    }

    @Test
    fun everyPresetKeepsRatioWhileResizingInBothOrientations() {
        presets.forEach { mode ->
            listOf(false, true).forEach { portrait ->
                listOf(true, false).forEach { widthDriven ->
                    val size = AspectRatioCalculator.fromResize(
                        mode,
                        portrait,
                        800,
                        300,
                        widthDriven,
                        wideBounds
                    )!!
                    assertEquals(
                        "$mode portrait=$portrait widthDriven=$widthDriven",
                        AspectRatioCalculator.widthHeightRatio(mode, portrait)!!,
                        size.width.toFloat() / size.height,
                        0.02f
                    )
                }
            }
        }
    }

    @Test
    fun squarePresetIsSquareInBothOrientations() {
        listOf(false, true).forEach { portrait ->
            val size = AspectRatioCalculator.fromArea(
                AspectRatioMode.RATIO_1_1,
                portrait,
                900.0,
                wideBounds
            )!!
            assertEquals(30, size.width)
            assertEquals(30, size.height)
        }
    }

    @Test
    fun resizeUsesDrivingAxis() {
        val widthDriven = AspectRatioCalculator.fromResize(
            AspectRatioMode.RATIO_16_9,
            false,
            600,
            100,
            true,
            wideBounds
        )!!
        val heightDriven = AspectRatioCalculator.fromResize(
            AspectRatioMode.RATIO_16_9,
            false,
            600,
            100,
            false,
            wideBounds
        )!!
        assertEquals(16f / 9f, widthDriven.width.toFloat() / widthDriven.height, 0.01f)
        assertEquals(16f / 9f, heightDriven.width.toFloat() / heightDriven.height, 0.01f)
        assertEquals(100, heightDriven.height)
    }

    @Test
    fun oversizedAreaIsClampedToBounds() {
        val bounds = WindowBounds(100, 100, 800, 600)
        val size = AspectRatioCalculator.fromArea(
            AspectRatioMode.RATIO_16_9,
            false,
            10_000_000.0,
            bounds
        )!!
        assertTrue(size.width in 100..800)
        assertTrue(size.height in 100..600)
        assertEquals(16f / 9f, size.width.toFloat() / size.height, 0.02f)
    }

    @Test
    fun tinyAreaStillHonorsMinimumBounds() {
        val bounds = WindowBounds(100, 100, 800, 600)
        val size = AspectRatioCalculator.fromArea(
            AspectRatioMode.RATIO_16_9,
            false,
            1.0,
            bounds
        )!!
        assertTrue(size.width >= 100)
        assertTrue(size.height >= 100)
        assertEquals(16f / 9f, size.width.toFloat() / size.height, 0.03f)
    }

    @Test
    fun previewsFitInsideThePreviewBox() {
        val boxWidth = 42
        val boxHeight = 30
        presets.forEach { mode ->
            listOf(false, true).forEach { portrait ->
                val size = AspectRatioCalculator.previewSize(
                    mode,
                    portrait,
                    boxWidth,
                    boxHeight
                )!!
                assertTrue("$mode portrait=$portrait ${size.width}x${size.height}",
                    size.width in 1..boxWidth && size.height in 1..boxHeight)
                val ratio = AspectRatioCalculator.widthHeightRatio(mode, portrait)!!
                assertEquals(
                    "$mode portrait=$portrait",
                    ratio,
                    size.width.toFloat() / size.height,
                    0.08f
                )
            }
        }
    }
}
