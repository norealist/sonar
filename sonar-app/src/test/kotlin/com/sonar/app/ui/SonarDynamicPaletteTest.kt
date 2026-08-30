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

        // Verify accentVibrant calibration: S >= 0.65, L in [0.48 .. 0.62]
        val accR = (palette.accentVibrant.red * 255).toInt()
        val accG = (palette.accentVibrant.green * 255).toInt()
        val accB = (palette.accentVibrant.blue * 255).toInt()
        val accHsl = sonarRgbToHsl(accR, accG, accB)

        assertTrue("accentVibrant saturation should be >= 0.65, was ${accHsl[1]}", accHsl[1] >= 0.64f)
        assertTrue("accentVibrant lightness should be in [0.48 .. 0.62], was ${accHsl[2]}", accHsl[2] in 0.47f..0.63f)

        // Verify textTrackInfo calibration: S = 0.60, L ~ 0.82
        val txtR = (palette.textTrackInfo.red * 255).toInt()
        val txtG = (palette.textTrackInfo.green * 255).toInt()
        val txtB = (palette.textTrackInfo.blue * 255).toInt()
        val txtHsl = sonarRgbToHsl(txtR, txtG, txtB)

        assertTrue("textTrackInfo lightness should be >= 0.80 for WCAG contrast, was ${txtHsl[2]}", txtHsl[2] in 0.80f..0.84f)
    }

    @Test
    fun testDominant1IgnoresExtremeBlackAndWhiteVoid() {
        val total = 576 // 24 x 24 canvas
        val pixels = IntArray(total)

        // 70% pitch black void (L = 0.02 < 0.08) with slight noise
        val blackVoidPixel = (0xFF shl 24) or (5 shl 16) or (5 shl 8) or 5
        // 30% sky blue (L ~ 0.50, S ~ 0.80, Hue ~ 200 deg)
        val bluePixel = (0xFF shl 24) or (25 shl 16) or (150 shl 8) or 230

        val blackCount = (total * 0.70f).toInt()
        for (i in 0 until total) {
            pixels[i] = if (i < blackCount) blackVoidPixel else bluePixel
        }

        val palette = extractPaletteFromPixels(pixels)

        val bgR = (palette.backgroundSurface.red * 255).toInt()
        val bgG = (palette.backgroundSurface.green * 255).toInt()
        val bgB = (palette.backgroundSurface.blue * 255).toInt()
        val bgHsl = sonarRgbToHsl(bgR, bgG, bgB)

        // Hue should be derived from the sky blue (~190 - 220 deg), ignoring the black void L < 0.08!
        assertTrue("Background hue should be blue (~200 deg), was ${bgHsl[0]}", bgHsl[0] in 180f..230f)
    }

    @Test
    fun testVibrantAccentPicksMaxSaturationAboveNoiseGate() {
        val total = 576
        val pixels = IntArray(total)

        // 80% dominant green background
        val greenPixel = (0xFF shl 24) or (30 shl 16) or (160 shl 8) or 40
        // 18% rich sunset orange cloud (S ~ 0.80, L = 0.50, Hue ~ 35 deg) -> Pop = 103 (>= 6 px gate)
        val orangePixel = (0xFF shl 24) or (245 shl 16) or (120 shl 8) or 15
        // 2% tiny neon spark (pop = 11 px, S ~ 0.95, L = 0.50, Hue ~ 300 deg magenta)
        val magentaSparkPixel = (0xFF shl 24) or (250 shl 16) or (10 shl 8) or 240

        val greenCount = (total * 0.80f).toInt()
        val orangeCount = (total * 0.18f).toInt()

        for (i in 0 until total) {
            pixels[i] = when {
                i < greenCount -> greenPixel
                i < greenCount + orangeCount -> orangePixel
                else -> magentaSparkPixel
            }
        }

        val palette = extractPaletteFromPixels(pixels)

        val accR = (palette.accentVibrant.red * 255).toInt()
        val accG = (palette.accentVibrant.green * 255).toInt()
        val accB = (palette.accentVibrant.blue * 255).toInt()
        val accHsl = sonarRgbToHsl(accR, accG, accB)

        // Vibrant accent picks the highest saturation slot passing population >= 6 and L in [0.20 .. 0.85]
        assertTrue("Vibrant accent saturation should be high (>= 0.65), was ${accHsl[1]}", accHsl[1] >= 0.64f)
        assertTrue("Vibrant accent lightness should be clamped in [0.48 .. 0.62], was ${accHsl[2]}", accHsl[2] in 0.47f..0.63f)
    }

    @Test
    fun testDominant2Requires45DegreeHueDelta() {
        val total = 576
        val pixels = IntArray(total)

        // 60% cyan Dom1 (Hue ~ 180 deg) -> RGB(20, 200, 200)
        val cyanPixel = (0xFF shl 24) or (20 shl 16) or (200 shl 8) or 200
        // 25% teal candidate with Hue delta only 15 deg (Hue ~ 165 deg) -> RGB(20, 200, 150)
        val tealPixel = (0xFF shl 24) or (20 shl 16) or (200 shl 8) or 150
        // 15% coral candidate with Hue delta 150 deg (Hue ~ 30 deg, >= 45 deg) -> RGB(240, 100, 40)
        val coralPixel = (0xFF shl 24) or (240 shl 16) or (100 shl 8) or 40

        val countCyan = (total * 0.60f).toInt()
        val countTeal = (total * 0.25f).toInt()

        for (i in 0 until total) {
            pixels[i] = when {
                i < countCyan -> cyanPixel
                i < countCyan + countTeal -> tealPixel
                else -> coralPixel
            }
        }

        val palette = extractPaletteFromPixels(pixels)

        val btnR = (palette.buttonControl.red * 255).toInt()
        val btnG = (palette.buttonControl.green * 255).toInt()
        val btnB = (palette.buttonControl.blue * 255).toInt()
        val btnHsl = sonarRgbToHsl(btnR, btnG, btnB)

        // Dom2 must satisfy |H - Dom1.H| >= 45 deg, so coral (Hue ~ 25 deg) wins over teal!
        assertTrue("Dom2 buttonControl should select coral (~25 deg) with delta >= 45 deg, was ${btnHsl[0]}", btnHsl[0] in 10f..40f)
    }

    @Test
    fun testGradientsDoNotFallbackToGray() {
        val total = 576 // 24 x 24 canvas
        val pixels = IntArray(total)

        // Smooth subtle gradient across 576 pixels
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

    @Test
    fun testDarkPixelsAreSmoothlyPenalizedNotDropped() {
        val total = 576
        val pixels = IntArray(total)

        // 60% dark moody purple (L ~ 0.12 > 0.05, S ~ 0.70, Hue ~ 280 deg) -> RGB(50, 10, 60)
        // With L=0.12, lightnessFactor = 0.12 / 0.20 = 0.60 (smoothly penalized, NOT dropped!)
        val darkPurplePixel = (0xFF shl 24) or (50 shl 16) or (10 shl 8) or 60
        // 40% near-neutral gray (S = 0.04 <= 0.08) -> RGB(80, 80, 85)
        val grayPixel = (0xFF shl 24) or (80 shl 16) or (80 shl 8) or 85

        val purpleCount = (total * 0.60f).toInt()
        for (i in 0 until total) {
            pixels[i] = if (i < purpleCount) darkPurplePixel else grayPixel
        }

        val palette = extractPaletteFromPixels(pixels)

        val bgR = (palette.backgroundSurface.red * 255).toInt()
        val bgG = (palette.backgroundSurface.green * 255).toInt()
        val bgB = (palette.backgroundSurface.blue * 255).toInt()
        val bgHsl = sonarRgbToHsl(bgR, bgG, bgB)

        // Background hue should be purple (~270-290 deg) because dark purple was kept and calibrated to L=0.28!
        assertTrue("Background hue should be purple (~280 deg), was ${bgHsl[0]}", bgHsl[0] in 260f..300f)
        assertTrue("Background saturation should be kept (>= 0.10), was ${bgHsl[1]}", bgHsl[1] >= 0.10f)
    }
}
