package com.sonar.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SonarDynamicPaletteTest {

    @Test
    fun testCircularHueDistance() {
        assertEquals(0f, circularHueDistance(0f, 360f), 0.01f)
        assertEquals(20f, circularHueDistance(10f, 350f), 0.01f)
        assertEquals(20f, circularHueDistance(350f, 10f), 0.01f)
        assertEquals(180f, circularHueDistance(0f, 180f), 0.01f)
        assertEquals(30f, circularHueDistance(45f, 75f), 0.01f)
        assertEquals(90f, circularHueDistance(100f, 190f), 0.01f)
    }

    @Test
    fun testRgbToHslConversion() {
        // Pure Red
        val redHsl = sonarRgbToHsl(255, 0, 0)
        assertEquals(0f, redHsl[0], 1.0f)
        assertEquals(1.0f, redHsl[1], 0.01f)
        assertEquals(0.5f, redHsl[2], 0.01f)

        // Pure Green
        val greenHsl = sonarRgbToHsl(0, 255, 0)
        assertEquals(120f, greenHsl[0], 1.0f)
        assertEquals(1.0f, greenHsl[1], 0.01f)
        assertEquals(0.5f, greenHsl[2], 0.01f)

        // Pure Blue
        val blueHsl = sonarRgbToHsl(0, 0, 255)
        assertEquals(240f, blueHsl[0], 1.0f)
        assertEquals(1.0f, blueHsl[1], 0.01f)
        assertEquals(0.5f, blueHsl[2], 0.01f)

        // Black & White
        val blackHsl = sonarRgbToHsl(0, 0, 0)
        assertEquals(0f, blackHsl[1], 0.01f)
        assertEquals(0f, blackHsl[2], 0.01f)

        val whiteHsl = sonarRgbToHsl(255, 255, 255)
        assertEquals(0f, whiteHsl[1], 0.01f)
        assertEquals(1.0f, whiteHsl[2], 0.01f)
    }

    @Test
    fun testHslToRgbRoundTrip() {
        val testColors = listOf(
            Triple(0f, 1f, 0.5f),      // Pure red
            Triple(60f, 1f, 0.5f),     // Yellow
            Triple(120f, 1f, 0.5f),    // Pure green
            Triple(180f, 1f, 0.5f),    // Cyan
            Triple(240f, 1f, 0.5f),    // Pure blue
            Triple(300f, 1f, 0.5f),    // Magenta
            Triple(210f, 0.5f, 0.45f), // Slate blue
        )

        for ((h, s, l) in testColors) {
            val rgb = sonarHslToRgb(h, s, l)
            val hslRound = sonarRgbToHsl(rgb[0], rgb[1], rgb[2])
            assertEquals("Hue roundtrip failed for ($h, $s, $l)", h, hslRound[0], 3.0f)
            assertEquals("Saturation roundtrip failed for ($h, $s, $l)", s, hslRound[1], 0.05f)
            assertEquals("Lightness roundtrip failed for ($h, $s, $l)", l, hslRound[2], 0.05f)
        }
    }

    @Test
    fun testMonochromeDetectionFallback() {
        val total = 54 * 54
        // All pixels are shades of gray with saturation = 0
        val pixels = IntArray(total) {
            val v = (it % 200) + 20
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }

        val palette = extractPaletteFromPixels(pixels)
        val expected = neutralMonochromeTheme()

        assertEquals(expected.backgroundSurface, palette.backgroundSurface)
        assertEquals(expected.surfaceContainer, palette.surfaceContainer)
        assertEquals(expected.buttonControl, palette.buttonControl)
        assertEquals(expected.accentVibrant, palette.accentVibrant)
        assertEquals(expected.textTrackInfo, palette.textTrackInfo)
    }

    @Test
    fun testRoleBasedHslCalibrationClamps() {
        val total = 54 * 54
        val pixels = IntArray(total)

        // 70% deep royal blue (Dom1 candidate) -> RGB(16, 48, 144)
        val bluePixel = (0xFF shl 24) or (16 shl 16) or (48 shl 8) or 144
        // 20% bright amber/orange (Dom2 candidate, hue diff ~ 190 deg) -> RGB(240, 140, 10)
        val orangePixel = (0xFF shl 24) or (240 shl 16) or (140 shl 8) or 10
        // 10% vivid hot magenta (Vibrant candidate, max sat) -> RGB(255, 0, 128)
        val magentaPixel = (0xFF shl 24) or (255 shl 16) or (0 shl 8) or 128

        val countDom1 = (total * 0.70f).toInt()
        val countDom2 = (total * 0.20f).toInt()

        for (i in 0 until total) {
            pixels[i] = when {
                i < countDom1 -> bluePixel
                i < countDom1 + countDom2 -> orangePixel
                else -> magentaPixel
            }
        }

        val palette = extractPaletteFromPixels(pixels)

        // Verify backgroundSurface calibration: S <= 0.30, L in [0.10 .. 0.13]
        val bgR = (palette.backgroundSurface.red * 255).toInt()
        val bgG = (palette.backgroundSurface.green * 255).toInt()
        val bgB = (palette.backgroundSurface.blue * 255).toInt()
        val bgHsl = sonarRgbToHsl(bgR, bgG, bgB)

        assertTrue("backgroundSurface saturation should be <= 0.30, was ${bgHsl[1]}", bgHsl[1] <= 0.32f)
        assertTrue("backgroundSurface lightness should be in [0.10 .. 0.13], was ${bgHsl[2]}", bgHsl[2] in 0.09f..0.14f)

        // Verify surfaceContainer calibration: S <= 0.25, L in [0.16 .. 0.19]
        val contR = (palette.surfaceContainer.red * 255).toInt()
        val contG = (palette.surfaceContainer.green * 255).toInt()
        val contB = (palette.surfaceContainer.blue * 255).toInt()
        val contHsl = sonarRgbToHsl(contR, contG, contB)

        assertTrue("surfaceContainer saturation should be <= 0.25, was ${contHsl[1]}", contHsl[1] <= 0.27f)
        assertTrue("surfaceContainer lightness should be in [0.16 .. 0.19], was ${contHsl[2]}", contHsl[2] in 0.15f..0.20f)

        // Verify buttonControl calibration: S >= 0.50, L in [0.40 .. 0.50]
        val btnR = (palette.buttonControl.red * 255).toInt()
        val btnG = (palette.buttonControl.green * 255).toInt()
        val btnB = (palette.buttonControl.blue * 255).toInt()
        val btnHsl = sonarRgbToHsl(btnR, btnG, btnB)

        assertTrue("buttonControl saturation should be >= 0.50, was ${btnHsl[1]}", btnHsl[1] >= 0.48f)
        assertTrue("buttonControl lightness should be in [0.40 .. 0.50], was ${btnHsl[2]}", btnHsl[2] in 0.38f..0.52f)

        // Verify accentVibrant calibration: S >= 0.75, L in [0.52 .. 0.58]
        val accR = (palette.accentVibrant.red * 255).toInt()
        val accG = (palette.accentVibrant.green * 255).toInt()
        val accB = (palette.accentVibrant.blue * 255).toInt()
        val accHsl = sonarRgbToHsl(accR, accG, accB)

        assertTrue("accentVibrant saturation should be >= 0.75, was ${accHsl[1]}", accHsl[1] >= 0.73f)
        assertTrue("accentVibrant lightness should be in [0.52 .. 0.58], was ${accHsl[2]}", accHsl[2] in 0.50f..0.60f)

        // Verify textTrackInfo calibration: S = 0.70, L in [0.80 .. 0.85]
        val txtR = (palette.textTrackInfo.red * 255).toInt()
        val txtG = (palette.textTrackInfo.green * 255).toInt()
        val txtB = (palette.textTrackInfo.blue * 255).toInt()
        val txtHsl = sonarRgbToHsl(txtR, txtG, txtB)

        assertTrue("textTrackInfo lightness should be >= 0.80 for WCAG contrast, was ${txtHsl[2]}", txtHsl[2] >= 0.78f)
    }

    @Test
    fun testNoiseFilterDropsTinyClusters() {
        val total = 54 * 54
        val pixels = IntArray(total)

        // 98% dominant green
        val greenPixel = (0xFF shl 24) or (20 shl 16) or (180 shl 8) or 30
        // 1% noise red (< 3% threshold)
        val redNoisePixel = (0xFF shl 24) or (250 shl 16) or (10 shl 8) or 10
        // 1% noise blue (< 3% threshold)
        val blueNoisePixel = (0xFF shl 24) or (10 shl 16) or (10 shl 8) or 250

        val noiseCount = (total * 0.01f).toInt()
        for (i in 0 until total) {
            pixels[i] = when {
                i < noiseCount -> redNoisePixel
                i < noiseCount * 2 -> blueNoisePixel
                else -> greenPixel
            }
        }

        val palette = extractPaletteFromPixels(pixels)

        // Dom1 is green (~120 deg)
        val bgR = (palette.backgroundSurface.red * 255).toInt()
        val bgG = (palette.backgroundSurface.green * 255).toInt()
        val bgB = (palette.backgroundSurface.blue * 255).toInt()
        val bgHsl = sonarRgbToHsl(bgR, bgG, bgB)

        // The hue should be around the green range (90 - 150 deg), noise was ignored
        assertTrue("Background hue should be green around 120 deg, was ${bgHsl[0]}", bgHsl[0] in 90f..150f)
    }
}
