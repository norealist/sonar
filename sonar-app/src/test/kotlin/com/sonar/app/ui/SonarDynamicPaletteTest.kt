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

    private fun colorHsl(color: androidx.compose.ui.graphics.Color): FloatArray {
        val r = (color.red * 255f).toInt().coerceIn(0, 255)
        val g = (color.green * 255f).toInt().coerceIn(0, 255)
        val b = (color.blue * 255f).toInt().coerceIn(0, 255)
        return sonarRgbToHsl(r, g, b)
    }

    @Test
    fun testIttenRybConversionAndRoundTrip() {
        assertEquals(0f, rgbHueToIttenRyb(0f), 0.5f)
        assertEquals(60f, rgbHueToIttenRyb(30f), 0.5f)   // Orange
        assertEquals(120f, rgbHueToIttenRyb(60f), 0.5f)  // Yellow
        assertEquals(180f, rgbHueToIttenRyb(120f), 0.5f) // Green
        assertEquals(240f, rgbHueToIttenRyb(240f), 0.5f) // Blue
        assertEquals(300f, rgbHueToIttenRyb(280f), 0.5f) // Violet

        for (deg in 0 until 360 step 5) {
            val ryb = rgbHueToIttenRyb(deg.toFloat())
            val back = ittenRybToRgbHue(ryb)
            assertTrue(
                "RYB roundtrip failed for $deg deg -> ryb=$ryb -> back=$back",
                circularHueDistance(deg.toFloat(), back) < 0.5f,
            )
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
        assertEquals(expected.buttonShuffle, palette.buttonShuffle)
        assertEquals(expected.buttonRepeat, palette.buttonRepeat)
        assertEquals(expected.scrubberColor, palette.scrubberColor)
        assertEquals(expected.artworkGlow, palette.artworkGlow)
        assertEquals(expected.textTrackInfo, palette.textTrackInfo)
    }

    @Test
    fun testMonochromeCoreConsistencyAndScrubberBrighterThanGlow() {
        val total = 24 * 24
        // Deep royal blue cover -> RGB(20, 70, 200)
        val bluePixel = (0xFF shl 24) or (20 shl 16) or (70 shl 8) or 200
        val pixels = IntArray(total) { bluePixel }

        val palette = extractPaletteFromPixels(pixels)

        val bgHsl = colorHsl(palette.backgroundSurface)
        val contHsl = colorHsl(palette.surfaceContainer)
        val ctrlHsl = colorHsl(palette.buttonControl)
        val txtHsl = colorHsl(palette.textTrackInfo)
        val glowHsl = colorHsl(palette.artworkGlow)
        val scrubHsl = colorHsl(palette.scrubberColor)

        val baseH = bgHsl[0]
        assertTrue("surfaceContainer should share monochrome hue $baseH, was ${contHsl[0]}", circularHueDistance(baseH, contHsl[0]) < 6f)
        assertTrue("buttonControl should share monochrome hue $baseH, was ${ctrlHsl[0]}", circularHueDistance(baseH, ctrlHsl[0]) < 6f)
        assertTrue("textTrackInfo should share monochrome hue $baseH, was ${txtHsl[0]}", circularHueDistance(baseH, txtHsl[0]) < 6f)
        assertTrue("artworkGlow should share monochrome hue $baseH, was ${glowHsl[0]}", circularHueDistance(baseH, glowHsl[0]) < 6f)
        assertTrue("scrubberColor should share monochrome hue $baseH, was ${scrubHsl[0]}", circularHueDistance(baseH, scrubHsl[0]) < 6f)

        assertTrue("backgroundSurface saturation should be <= 0.24, was ${bgHsl[1]}", bgHsl[1] <= 0.26f)
        assertTrue("backgroundSurface lightness should be ~0.24, was ${bgHsl[2]}", bgHsl[2] in 0.22f..0.26f)
        assertTrue("surfaceContainer lightness should be ~0.30, was ${contHsl[2]}", contHsl[2] in 0.28f..0.32f)
        assertTrue("textTrackInfo lightness should be ~0.82, was ${txtHsl[2]}", txtHsl[2] in 0.80f..0.85f)

        assertTrue(
            "scrubberColor (L=${scrubHsl[2]}) must be brighter than artworkGlow (L=${glowHsl[2]})",
            scrubHsl[2] > glowHsl[2] + 0.10f,
        )
    }

    @Test
    fun testIttenAnalogousTriadAndLikeMostSaturated() {
        val total = 24 * 24
        // Pure crimson/red-orange cover -> RGB(220, 60, 40)
        val pixel = (0xFF shl 24) or (220 shl 16) or (60 shl 8) or 40
        val pixels = IntArray(total) { pixel }

        val palette = extractPaletteFromPixels(pixels)

        val likeHsl = colorHsl(palette.accentVibrant)
        val shuffleHsl = colorHsl(palette.buttonShuffle)
        val repeatHsl = colorHsl(palette.buttonRepeat)

        assertTrue(
            "Like saturation (${likeHsl[1]}) must be strictly higher than Shuffle (${shuffleHsl[1]})",
            likeHsl[1] > shuffleHsl[1] + 0.10f,
        )
        assertTrue(
            "Like saturation (${likeHsl[1]}) must be strictly higher than Repeat (${repeatHsl[1]})",
            likeHsl[1] > repeatHsl[1] + 0.10f,
        )

        val likeRyb = rgbHueToIttenRyb(likeHsl[0])
        val shuffleRyb = rgbHueToIttenRyb(shuffleHsl[0])
        val repeatRyb = rgbHueToIttenRyb(repeatHsl[0])

        val expectedShuffleRyb = (likeRyb + 16f) % 360f
        val expectedRepeatRyb = (likeRyb - 16f + 360f) % 360f

        assertTrue(
            "Like saturation (${likeHsl[1]}) should stay softly reduced in [0.64 .. 0.74]",
            likeHsl[1] in 0.64f..0.74f,
        )
        assertTrue(
            "Shuffle RYB ($shuffleRyb) should be ~16 deg above Like RYB ($likeRyb) (Secondary A)",
            circularHueDistance(shuffleRyb, expectedShuffleRyb) < 6f,
        )
        assertTrue(
            "Repeat RYB ($repeatRyb) should be ~16 deg below Like RYB ($likeRyb) (Secondary B)",
            circularHueDistance(repeatRyb, expectedRepeatRyb) < 6f,
        )
    }

    @Test
    fun testBaseHueIgnoresNearBlackVoid() {
        val total = 576 // 24 x 24 canvas
        val pixels = IntArray(total)

        // 70% near-black void (L = 0.04 < 0.07, R,G,B < 18)
        val blackVoidPixel = (0xFF shl 24) or (10 shl 16) or (10 shl 8) or 10
        // 30% sky blue (L ~ 0.50, S ~ 0.80, Hue ~ 200 deg)
        val bluePixel = (0xFF shl 24) or (25 shl 16) or (150 shl 8) or 230

        val blackCount = (total * 0.70f).toInt()
        for (i in 0 until total) {
            pixels[i] = if (i < blackCount) blackVoidPixel else bluePixel
        }

        val palette = extractPaletteFromPixels(pixels)
        val bgHsl = colorHsl(palette.backgroundSurface)

        // Background hue should be derived from the sky blue (~190 - 220 deg), near-black was excluded!
        assertTrue("Background hue should be blue (~200 deg), was ${bgHsl[0]}", bgHsl[0] in 180f..230f)
    }

    @Test
    fun testChromaticAccentBeatsDarkGrayBackground() {
        val total = 576
        val pixels = IntArray(total)

        // 80% near-neutral dark gray
        val grayPixel = (0xFF shl 24) or (34 shl 16) or (36 shl 8) or 35
        // 20% vivid neon crimson
        val crimsonPixel = (0xFF shl 24) or (235 shl 16) or (25 shl 8) or 75

        val countGray = (total * 0.80f).toInt()
        for (i in 0 until total) {
            pixels[i] = if (i < countGray) grayPixel else crimsonPixel
        }

        val palette = extractPaletteFromPixels(pixels)
        val bgHsl = colorHsl(palette.backgroundSurface)

        assertTrue(
            "Key monochrome hue should pick crimson (~340-360/0-10 deg) instead of gray noise, was ${bgHsl[0]}",
            bgHsl[0] > 320f || bgHsl[0] < 20f,
        )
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
        val bgHsl = colorHsl(palette.backgroundSurface)

        // The extracted background must be vibrant blue (~200-230 deg), NOT slate gray fallback!
        assertTrue("Extracted hue should be blue (~215 deg), was ${bgHsl[0]}", bgHsl[0] in 190f..235f)
        assertTrue("Extracted saturation must be >= 0.15, was ${bgHsl[1]}", bgHsl[1] >= 0.15f)
    }

    @Test
    fun testArtistPaletteUsesDarkIttenBackgroundAndShufflePastelDeezer() {
        val total = 24 * 24
        // Warm peach/terracotta tone matching #E6CBBC hue (~21.5 deg)
        val warmPixel = (0xFF shl 24) or (200 shl 16) or (120 shl 8) or 80
        val pixels = IntArray(total) { warmPixel }

        val theme = extractPaletteFromPixels(pixels)
        val artistPalette = extractArtistPaletteFromPixels(pixels)

        val bgHsl = colorHsl(artistPalette.background)
        assertEquals("Artist background should keep dark L ~ 0.34", 0.34f, bgHsl[2], 0.03f)
        assertTrue("Artist background should share base hue (~21 deg), was ${bgHsl[0]}", bgHsl[0] in 15f..30f)
        assertEquals("Artist Deezer button should match Itten Pastel Shuffle color", theme.buttonShuffle, artistPalette.deezer)
    }

    @Test
    fun testBoxBlurPixelsSmoothsHardEdge() {
        val w = 24
        val h = 24
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            if (x < w / 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }

        boxBlurPixels(pixels, w, h, radius = 4)

        val midLeft = (pixels[12 * w + 11] ushr 16) and 0xFF
        val midRight = (pixels[12 * w + 12] ushr 16) and 0xFF
        assertTrue("Hard edge should smooth across center (left=$midLeft, right=$midRight)", midLeft in 60..195 && midRight in 60..195)
    }

    @Test
    fun testPlayerWindowIndicesForwardAndBackward() {
        // Forward from index 5 in 10-track queue: [0, +1, -1, -2] -> [5, 6, 4, 3]
        assertEquals(
            listOf(5, 6, 4, 3),
            resolvePlayerWindowIndices(queueSize = 10, currentIndex = 5, forward = true),
        )
        // Backward from index 5 in 10-track queue: [0, -1, +1, +2] -> [5, 4, 6, 7]
        assertEquals(
            listOf(5, 4, 6, 7),
            resolvePlayerWindowIndices(queueSize = 10, currentIndex = 5, forward = false),
        )
        // Wrap-around at index 0 forward -> [0, 1, 9, 8]
        assertEquals(
            listOf(0, 1, 9, 8),
            resolvePlayerWindowIndices(queueSize = 10, currentIndex = 0, forward = true),
        )
        // Small 2-track queue deduplicates cleanly
        assertEquals(
            listOf(1, 0),
            resolvePlayerWindowIndices(queueSize = 2, currentIndex = 1, forward = true),
        )
    }
}
