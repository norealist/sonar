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

        // Verify backgroundSurface calibration: exact concept darkSurface: S <= 0.25, L = 0.28
        val bgR = (palette.backgroundSurface.red * 255).toInt()
        val bgG = (palette.backgroundSurface.green * 255).toInt()
        val bgB = (palette.backgroundSurface.blue * 255).toInt()
        val bgHsl = sonarRgbToHsl(bgR, bgG, bgB)

        assertTrue("backgroundSurface saturation should be <= 0.25, was ${bgHsl[1]}", bgHsl[1] <= 0.26f)
        assertTrue("backgroundSurface lightness should be ~0.28, was ${bgHsl[2]}", bgHsl[2] in 0.26f..0.30f)

        // Verify surfaceContainer calibration: S <= 0.22, L ~ 0.34
        val contR = (palette.surfaceContainer.red * 255).toInt()
        val contG = (palette.surfaceContainer.green * 255).toInt()
        val contB = (palette.surfaceContainer.blue * 255).toInt()
        val contHsl = sonarRgbToHsl(contR, contG, contB)

        assertTrue("surfaceContainer saturation should be <= 0.22, was ${contHsl[1]}", contHsl[1] <= 0.23f)
        assertTrue("surfaceContainer lightness should be in [0.32 .. 0.36], was ${contHsl[2]}", contHsl[2] in 0.32f..0.36f)

        // Verify buttonControl calibration: S >= 0.45, L in [0.44 .. 0.65]
        val btnR = (palette.buttonControl.red * 255).toInt()
        val btnG = (palette.buttonControl.green * 255).toInt()
        val btnB = (palette.buttonControl.blue * 255).toInt()
        val btnHsl = sonarRgbToHsl(btnR, btnG, btnB)

        assertTrue("buttonControl saturation should be >= 0.45, was ${btnHsl[1]}", btnHsl[1] >= 0.44f)
        assertTrue("buttonControl lightness should be in [0.44 .. 0.65], was ${btnHsl[2]}", btnHsl[2] in 0.42f..0.66f)

        // Verify accentVibrant calibration: S >= 0.55, L in [0.44 .. 0.65]
        val accR = (palette.accentVibrant.red * 255).toInt()
        val accG = (palette.accentVibrant.green * 255).toInt()
        val accB = (palette.accentVibrant.blue * 255).toInt()
        val accHsl = sonarRgbToHsl(accR, accG, accB)

        assertTrue("accentVibrant saturation should be >= 0.55, was ${accHsl[1]}", accHsl[1] >= 0.54f)
        assertTrue("accentVibrant lightness should be in [0.44 .. 0.65], was ${accHsl[2]}", accHsl[2] in 0.42f..0.66f)

        // Verify textTrackInfo calibration: S = 0.65, L ~ 0.85
        val txtR = (palette.textTrackInfo.red * 255).toInt()
        val txtG = (palette.textTrackInfo.green * 255).toInt()
        val txtB = (palette.textTrackInfo.blue * 255).toInt()
        val txtHsl = sonarRgbToHsl(txtR, txtG, txtB)

        assertTrue("textTrackInfo lightness should be >= 0.80 for WCAG contrast, was ${txtHsl[2]}", txtHsl[2] >= 0.80f)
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

    @Test
    fun testShadowFilteringIgnoresDarkMatrixNoise() {
        val total = 54 * 54
        val pixels = IntArray(total)

        // 70% deep dark shadow (L ~ 0.05 < 0.14) with olive tint (RGB 15, 20, 5)
        val shadowPixel = (0xFF shl 24) or (15 shl 16) or (20 shl 8) or 5
        // 30% sky blue (L ~ 0.50, S ~ 0.80, Hue ~ 200 deg)
        val bluePixel = (0xFF shl 24) or (25 shl 16) or (150 shl 8) or 230

        val shadowCount = (total * 0.70f).toInt()
        for (i in 0 until total) {
            pixels[i] = if (i < shadowCount) shadowPixel else bluePixel
        }

        val palette = extractPaletteFromPixels(pixels)

        val bgR = (palette.backgroundSurface.red * 255).toInt()
        val bgG = (palette.backgroundSurface.green * 255).toInt()
        val bgB = (palette.backgroundSurface.blue * 255).toInt()
        val bgHsl = sonarRgbToHsl(bgR, bgG, bgB)

        // Hue should be derived from the sky blue (~190 - 220 deg), not the dark olive shadow!
        assertTrue("Background hue should be blue (~200 deg), was ${bgHsl[0]}", bgHsl[0] in 180f..230f)
    }

    @Test
    fun testChromaWeightedPopulationRankingBeatsDullRocks() {
        val total = 54 * 54
        val pixels = IntArray(total)

        // 25% vibrant crimson sky (S = 0.80, L = 0.50, Hue ~ 340 deg) -> RGB(230, 25, 90)
        val crimsonPixel = (0xFF shl 24) or (230 shl 16) or (25 shl 8) or 90
        // 50% dull desaturated gray-brown rocks (S = 0.15, L = 0.50, Hue ~ 30 deg) -> RGB(145, 125, 110)
        val dullRockPixel = (0xFF shl 24) or (145 shl 16) or (125 shl 8) or 110
        // 25% dark background
        val darkPixel = (0xFF shl 24) or (10 shl 16) or (10 shl 8) or 10

        val crimsonCount = (total * 0.25f).toInt()
        val rockCount = (total * 0.50f).toInt()

        for (i in 0 until total) {
            pixels[i] = when {
                i < crimsonCount -> crimsonPixel
                i < crimsonCount + rockCount -> dullRockPixel
                else -> darkPixel
            }
        }

        val palette = extractPaletteFromPixels(pixels)

        val bgR = (palette.backgroundSurface.red * 255).toInt()
        val bgG = (palette.backgroundSurface.green * 255).toInt()
        val bgB = (palette.backgroundSurface.blue * 255).toInt()
        val bgHsl = sonarRgbToHsl(bgR, bgG, bgB)

        // 25% vibrant crimson should beat 50% dull rocks due to Chroma Score (S^1.3 weighting)!
        assertTrue("Background hue should be crimson/magenta (> 300 deg or < 20 deg), was ${bgHsl[0]}", bgHsl[0] > 300f || bgHsl[0] < 20f)
    }

    @Test
    fun testVibrantSelectionProtectedFromMicroSparks() {
        val total = 54 * 54
        val pixels = IntArray(total)

        // 20% saturated sunset orange cloud (S = 0.75, L = 0.50, Hue ~ 35 deg) -> RGB(240, 140, 15)
        // Score = 0.75 * sqrt(0.20) ~ 0.335
        val sunsetPixel = (0xFF shl 24) or (240 shl 16) or (140 shl 8) or 15
        // 3.5% tiny bright yellow micro-spark (S = 1.0, L = 0.50, Hue ~ 60 deg) -> RGB(255, 255, 0)
        // Score = 1.0 * sqrt(0.035) ~ 0.187
        val sparkPixel = (0xFF shl 24) or (255 shl 16) or (255 shl 8) or 0
        // Rest dark
        val darkPixel = (0xFF shl 24) or (20 shl 16) or (20 shl 8) or 20

        val sunsetCount = (total * 0.20f).toInt()
        val sparkCount = (total * 0.035f).toInt()

        for (i in 0 until total) {
            pixels[i] = when {
                i < sunsetCount -> sunsetPixel
                i < sunsetCount + sparkCount -> sparkPixel
                else -> darkPixel
            }
        }

        val palette = extractPaletteFromPixels(pixels)

        val btnR = (palette.buttonControl.red * 255).toInt()
        val btnG = (palette.buttonControl.green * 255).toInt()
        val btnB = (palette.buttonControl.blue * 255).toInt()
        val btnHsl = sonarRgbToHsl(btnR, btnG, btnB)

        // Sunset orange (20-45 deg) should win over tiny spark (60 deg) for primary buttonControl
        assertTrue("Primary buttonControl should select sunset orange (~30 deg), was ${btnHsl[0]}", btnHsl[0] in 15f..50f)
    }

    @Test
    fun testGradientsDoNotFallbackToGray() {
        val total = 54 * 54
        val pixels = IntArray(total)

        // Smooth subtle gradient across 2916 pixels - practically no duplicate RGB values!
        for (i in 0 until total) {
            val t = i.toFloat() / total.toFloat()
            val r = (30 + 30 * t).toInt()
            val g = (80 + 60 * t).toInt()
            val b = (180 + 60 * t).toInt()
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        val palette = extractPaletteFromPixels(pixels)

        val bgR = (palette.backgroundSurface.red * 255).toInt()
        val bgG = (palette.backgroundSurface.green * 255).toInt()
        val bgB = (palette.backgroundSurface.blue * 255).toInt()
        val bgHsl = sonarRgbToHsl(bgR, bgG, bgB)

        // The extracted background must be vibrant blue (~200-230 deg), NOT slate gray fallback (220 deg with sat 0.08)!
        assertTrue("Extracted hue should be blue (~215 deg), was ${bgHsl[0]}", bgHsl[0] in 190f..235f)
        assertTrue("Extracted saturation must be >= 0.15, was ${bgHsl[1]}", bgHsl[1] >= 0.15f)
    }
}
