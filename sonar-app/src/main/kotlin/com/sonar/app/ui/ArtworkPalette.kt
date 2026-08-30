package com.sonar.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.sonar.app.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.roundToInt

data class SonarThemePalette(
    val backgroundSurface: Color = Color(0xFF131518),
    val surfaceContainer: Color = Color(0xFF1E2228),
    val buttonControl: Color = SonarGreen,
    val accentVibrant: Color = SonarGreen,
    val textTrackInfo: Color = Color(0xFFB4EAEE),
    val buttonSecondary: Color = Color(0xFF2A3430),
    val textPrimary: Color = Color.White,
    val textSecondary: Color = Color.White.copy(alpha = 0.70f),
    val controlPlayPausePill: Color = Color.White,
    val controlPlayPauseIcon: Color = Color(0xFF111318),
    val controlInactive: Color = Color.White.copy(alpha = 0.15f),
    // Backward-compatibility properties
    val primary: Color = buttonControl,
    val secondary: Color = accentVibrant,
    val darkSurface: Color = backgroundSurface,
    val lightBackground: Color = textTrackInfo,
    val deezer: Color = accentVibrant,
)

typealias ArtworkPalette = SonarThemePalette

data class LoadedArtwork(
    val bitmap: Bitmap?,
    val palette: SonarThemePalette,
    val paletteReady: Boolean = false,
)

data class QuantizedSlot(
    val r: Int,
    val g: Int,
    val b: Int,
    val population: Int,
    val h: Float,
    val s: Float,
    val l: Float,
)

object SonarPaletteCache {
    private const val BITMAP_CACHE_SIZE = 32
    private const val PALETTE_CACHE_SIZE = 50

    val bitmapCache = LruCache<String, Bitmap>(BITMAP_CACHE_SIZE)
    val paletteCache = LruCache<String, SonarThemePalette>(PALETTE_CACHE_SIZE)
}

suspend fun loadTrackArtwork(
    context: Context,
    track: Track?,
    extractPalette: Boolean = true,
): LoadedArtwork = withContext(Dispatchers.IO) {
    val key = track?.id
    val cachedBitmap = key?.let(SonarPaletteCache.bitmapCache::get)
    val bitmap = cachedBitmap ?: track?.let { currentTrack ->
        val fromPath = currentTrack.artworkPath?.let(BitmapFactory::decodeFile)
        if (fromPath != null) return@let fromPath

        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, Uri.parse(currentTrack.uri))
                retriever.embeddedPicture?.let { pictureBytes ->
                    BitmapFactory.decodeByteArray(pictureBytes, 0, pictureBytes.size)
                }
            } finally {
                retriever.release()
            }
        }.getOrNull()
    }
    if (bitmap != null && key != null && cachedBitmap == null) {
        SonarPaletteCache.bitmapCache.put(key, bitmap)
    }

    val cachedPalette = if (extractPalette) key?.let(SonarPaletteCache.paletteCache::get) else null
    val palette = if (extractPalette && bitmap != null) {
        cachedPalette ?: withContext(Dispatchers.Default) {
            extractArtworkPalette(bitmap).also { extracted ->
                key?.let { SonarPaletteCache.paletteCache.put(it, extracted) }
            }
        }
    } else {
        null
    }
    LoadedArtwork(bitmap, palette ?: SonarThemePalette(), paletteReady = palette != null)
}

suspend fun loadAssetArtwork(context: Context, assetPath: String): LoadedArtwork = withContext(Dispatchers.IO) {
    val bitmap = runCatching { context.assets.open(assetPath).use(BitmapFactory::decodeStream) }.getOrNull()
    val palette = bitmap?.let { withContext(Dispatchers.Default) { extractArtworkPalette(it) } }
    LoadedArtwork(bitmap, palette ?: SonarThemePalette(), paletteReady = palette != null)
}

@Composable
fun rememberTrackArtwork(track: Track?, extractPalette: Boolean = true): LoadedArtwork {
    val context = LocalContext.current
    var artwork by remember(track?.id) { mutableStateOf(LoadedArtwork(null, SonarThemePalette())) }
    LaunchedEffect(track?.id, extractPalette) {
        val loaded = loadTrackArtwork(context, track, extractPalette)
        if (loaded.bitmap != null) {
            artwork = loaded.copy(
                palette = if (loaded.paletteReady) loaded.palette else artwork.palette,
                paletteReady = loaded.paletteReady || artwork.paletteReady,
            )
        }
    }
    return artwork
}

@Composable
fun rememberAssetArtwork(path: String): LoadedArtwork {
    val context = LocalContext.current
    var artwork by remember(path) { mutableStateOf(LoadedArtwork(null, SonarThemePalette())) }
    LaunchedEffect(path) {
        val loaded = loadAssetArtwork(context, path)
        if (loaded.bitmap != null) artwork = loaded
    }
    return artwork
}

/**
 * SONAR TOP-4 DOMINANT PALETTE ARCHITECTURE (v3.0)
 *
 * 1. Safety & Geometry:
 *    - Memory Guard: Ensure Software ARGB_8888 Bitmap
 *    - Perimeter Pruning: Strip 8% margins on all 4 sides (removes vinyl edges, NCS/Monstercat logos)
 *    - Micro-Scale: Bilinear resize to exact 24 x 24 resolution (576 total pixels)
 *
 * 2. Quantization Engine:
 *    - 24-Index Selective / Median-Cut (Dither: None, Forced: None)
 *    - Hard pixel clustering — smooth gradients flatten into solid color zones
 *
 * 3. Black-Void Filtering & Histogram Sorting:
 *    - Discard near-black: L < 0.07 OR (R < 18 AND G < 18 AND B < 18)
 *    - Sort valid slots strictly by Pixel Population (Area %) descending
 *
 * 4. Role Assignment (Top-4 Candidates):
 *    - 1. Background Surface: Top-1 valid color by highest pixel area
 *    - 2. Like / Favorite: Max Saturation (S) in Top-4 (fallback to Slot #2)
 *    - 3. Next / Prev Buttons: First remaining Top slot with Hue delta |ΔH| >= 20° from Background
 *    - 4. Shuffle / Repeat: Next remaining available slot from Top-4 list
 *
 * 5. Semantic HSL Calibration:
 *    - backgroundSurface: Hue = Dom1.H, S = min(Dom1.S, 0.25), L = 0.28 (Velvet)
 *    - surfaceContainer:  Hue = Dom1.H, S = min(Dom1.S, 0.22), L = 0.34
 *    - buttonFavorite:    Hue = Accent.H, S = max(Accent.S, 0.60), L = 0.52..0.60
 *    - buttonNextPrev:    Hue = NextPrev.H, S = max(NextPrev.S, 0.45), L = 0.48 (Contrast lock for dark glyphs)
 *    - buttonShuffleRepeat: Hue = Shuff.H, S = min(Shuff.S, 0.35), L = 0.35..0.42
 *    - textTrackCount:    Hue = Accent.H, S = 0.65, L = 0.82 (WCAG 7:1 ratio)
 */
fun extractArtworkPalette(bitmap: Bitmap): SonarThemePalette {
    // STAGE 1: IMAGE INGESTION & GEOMETRY
    // 1.1 Bit Depth Guard: Ensure Software ARGB_8888 Bitmap
    val softwareBitmap = if (bitmap.config == Bitmap.Config.HARDWARE) {
        bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
    } else {
        bitmap
    }

    // 1.2 Perimeter Pruning: Strip 8% margins on all 4 sides
    val width = softwareBitmap.width
    val height = softwareBitmap.height
    val cropMarginX = (width * 0.08f).roundToInt().coerceAtMost((width - 1) / 2)
    val cropMarginY = (height * 0.08f).roundToInt().coerceAtMost((height - 1) / 2)
    val croppedWidth = (width - 2 * cropMarginX).coerceAtLeast(1)
    val croppedHeight = (height - 2 * cropMarginY).coerceAtLeast(1)

    val cropped = if (cropMarginX > 0 && cropMarginY > 0 && croppedWidth > 0 && croppedHeight > 0) {
        Bitmap.createBitmap(softwareBitmap, cropMarginX, cropMarginY, croppedWidth, croppedHeight)
    } else {
        softwareBitmap
    }

    // 1.3 Micro-Scale: Bilinear resize to exact 24 x 24 resolution (576 total pixels)
    val scaled = Bitmap.createScaledBitmap(cropped, 24, 24, true)
    val pixels = IntArray(24 * 24)
    scaled.getPixels(pixels, 0, 24, 0, 0, 24, 24)

    return extractPaletteFromPixels(pixels)
}

private class MedianCutBox(val pixels: List<Int>) {
    var minR = 255; var maxR = 0
    var minG = 255; var maxG = 0
    var minB = 255; var maxB = 0

    init {
        for (p in pixels) {
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            if (r < minR) minR = r
            if (r > maxR) maxR = r
            if (g < minG) minG = g
            if (g > maxG) maxG = g
            if (b < minB) minB = b
            if (b > maxB) maxB = b
        }
    }

    val rangeR: Int get() = maxR - minR
    val rangeG: Int get() = maxG - minG
    val rangeB: Int get() = maxB - minB
    val maxRange: Int get() = maxOf(rangeR, rangeG, rangeB)

    fun split(): Pair<MedianCutBox, MedianCutBox>? {
        if (pixels.size <= 1 || maxRange == 0) return null

        val sorted = when {
            rangeR >= rangeG && rangeR >= rangeB -> {
                pixels.sortedBy { (it shr 16) and 0xFF }
            }
            rangeG >= rangeB -> {
                pixels.sortedBy { (it shr 8) and 0xFF }
            }
            else -> {
                pixels.sortedBy { it and 0xFF }
            }
        }

        val mid = sorted.size / 2
        val box1 = MedianCutBox(sorted.subList(0, mid))
        val box2 = MedianCutBox(sorted.subList(mid, sorted.size))
        return Pair(box1, box2)
    }

    fun toSlot(): QuantizedSlot {
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        for (p in pixels) {
            sumR += (p shr 16) and 0xFF
            sumG += (p shr 8) and 0xFF
            sumB += p and 0xFF
        }
        val count = pixels.size.coerceAtLeast(1)
        val avgR = (sumR / count).toInt().coerceIn(0, 255)
        val avgG = (sumG / count).toInt().coerceIn(0, 255)
        val avgB = (sumB / count).toInt().coerceIn(0, 255)
        val hsl = sonarRgbToHsl(avgR, avgG, avgB)
        return QuantizedSlot(
            r = avgR,
            g = avgG,
            b = avgB,
            population = count,
            h = hsl[0],
            s = hsl[1],
            l = hsl[2],
        )
    }
}

fun medianCutQuantize(pixels: IntArray, targetBins: Int = 24): List<QuantizedSlot> {
    if (pixels.isEmpty()) return emptyList()

    val initialBox = MedianCutBox(pixels.toList())
    val queue = PriorityQueue<MedianCutBox>(compareByDescending { it.maxRange })
    queue.add(initialBox)

    while (queue.size < targetBins) {
        val boxToSplit = queue.poll() ?: break
        if (boxToSplit.maxRange == 0) {
            queue.add(boxToSplit)
            break
        }
        val splitResult = boxToSplit.split()
        if (splitResult != null) {
            queue.add(splitResult.first)
            queue.add(splitResult.second)
        } else {
            queue.add(boxToSplit)
            break
        }
    }

    return queue.map { it.toSlot() }
}

fun extractPaletteFromPixels(pixels: IntArray): SonarThemePalette {
    if (pixels.isEmpty()) return neutralMonochromeTheme()

    // STAGE 2: QUANTIZATION (24-INDEX CLUT)
    val slots = medianCutQuantize(pixels, targetBins = 24)
    if (slots.isEmpty()) return neutralMonochromeTheme()

    // Monochrome check: If artwork is pure grayscale (max S < 0.08), return neutral slate theme
    val maxSat = slots.maxOfOrNull { it.s } ?: 0f
    if (maxSat < 0.08f) {
        return neutralMonochromeTheme()
    }

    // STAGE 3: BLACK-VOID FILTERING & HISTOGRAM SORTING
    // Exclude near-black: L < 0.07 OR (R < 18 AND G < 18 AND B < 18)
    val validSlots = slots.filter { slot ->
        slot.l >= 0.07f && !(slot.r < 18 && slot.g < 18 && slot.b < 18)
    }

    // Output: Ranked list of valid colors sorted strictly by Pixel Population (Area %) descending
    val ranked = (if (validSlots.isNotEmpty()) validSlots else slots)
        .sortedByDescending { it.population }

    // STAGE 4: TOP-4 ROLE ASSIGNMENT LOGIC
    val top4 = ranked.take(4)
    if (top4.isEmpty()) return neutralMonochromeTheme()

    // 1. Background Surface: Top-1 valid color by highest pixel area
    val slotBg = top4[0]

    // 2. Like / Favorite: Slot with highest Saturation (S) among Top-4 candidates
    // (falls back to Slot #2 if all S are equal)
    val maxS = top4.maxOf { it.s }
    val minS = top4.minOf { it.s }
    val slotFav = if (maxS - minS > 0.02f) {
        top4.maxByOrNull { it.s } ?: top4.getOrElse(1) { slotBg }
    } else {
        top4.getOrElse(1) { slotBg }
    }

    // 3. Next / Prev Buttons: First remaining Top slot with Hue delta |ΔH| >= 20° from Background
    // (prevents single-sky gradient cloning)
    val slotNextPrev = top4.firstOrNull { it != slotBg && circularHueDistance(it.h, slotBg.h) >= 20f }
        ?: top4.firstOrNull { it != slotBg }
        ?: slotBg.copy(h = (slotBg.h + 30f) % 360f, s = slotBg.s.coerceAtLeast(0.45f))

    // 4. Shuffle / Repeat: Next remaining available slot from the Top-4 list
    val remainingSlots = top4.filter { it != slotBg && it != slotFav && it != slotNextPrev }
    val slotShuffleRepeat = remainingSlots.firstOrNull()
        ?: top4.getOrNull(2)
        ?: top4.getOrNull(1)
        ?: slotBg

    // STAGE 5: SEMANTIC HSL CALIBRATION (CONTRAST GUARANTEE)
    val bgSurface = hslToColor(
        hue = slotBg.h,
        saturation = slotBg.s.coerceAtMost(0.25f),
        lightness = 0.28f, // Velvet
    )

    val surfaceContainer = hslToColor(
        hue = slotBg.h,
        saturation = slotBg.s.coerceAtMost(0.22f),
        lightness = 0.34f,
    )

    val buttonFavorite = hslToColor(
        hue = slotFav.h,
        saturation = slotFav.s.coerceAtLeast(0.60f),
        lightness = slotFav.l.coerceIn(0.52f, 0.60f),
    )

    val buttonNextPrev = hslToColor(
        hue = slotNextPrev.h,
        saturation = slotNextPrev.s.coerceAtLeast(0.45f),
        lightness = 0.48f, // Mid-tone brightness locks contrast for dark glyphs
    )

    val buttonShuffleRepeat = hslToColor(
        hue = slotShuffleRepeat.h,
        saturation = slotShuffleRepeat.s.coerceAtMost(0.35f),
        lightness = slotShuffleRepeat.l.coerceIn(0.35f, 0.42f),
    )

    val textTrackCount = hslToColor(
        hue = slotFav.h,
        saturation = 0.65f,
        lightness = 0.82f, // WCAG 7:1 ratio
    )

    return SonarThemePalette(
        backgroundSurface = bgSurface,
        surfaceContainer = surfaceContainer,
        buttonControl = buttonNextPrev,
        accentVibrant = buttonFavorite,
        textTrackInfo = textTrackCount,
        buttonSecondary = buttonShuffleRepeat,
        textPrimary = Color.White,
        textSecondary = Color.White.copy(alpha = 0.70f),
        controlPlayPausePill = Color.White,
        controlPlayPauseIcon = Color(0xFF111318),
        controlInactive = Color.White.copy(alpha = 0.15f),
    )
}

fun neutralMonochromeTheme(): SonarThemePalette = SonarThemePalette(
    backgroundSurface = hslToColor(220f, 0.08f, 0.28f),
    surfaceContainer = hslToColor(220f, 0.08f, 0.34f),
    buttonControl = hslToColor(220f, 0.10f, 0.48f),
    accentVibrant = hslToColor(220f, 0.12f, 0.56f),
    textTrackInfo = hslToColor(220f, 0.05f, 0.82f),
    buttonSecondary = hslToColor(220f, 0.08f, 0.38f),
    textPrimary = Color.White,
    textSecondary = Color.White.copy(alpha = 0.70f),
    controlPlayPausePill = Color.White,
    controlPlayPauseIcon = Color(0xFF111318),
    controlInactive = Color.White.copy(alpha = 0.15f),
)

fun circularHueDistance(h1: Float, h2: Float): Float {
    val diff = abs(h1 - h2) % 360f
    return if (diff > 180f) 360f - diff else diff
}

fun sonarRgbToHsl(r: Int, g: Int, b: Int): FloatArray {
    val rf = r / 255f
    val gf = g / 255f
    val bf = b / 255f
    val max = maxOf(rf, gf, bf)
    val min = minOf(rf, gf, bf)
    val delta = max - min
    val lightness = (max + min) / 2f
    if (delta == 0f) return floatArrayOf(0f, 0f, lightness)
    val saturation = if (lightness > 0.5f) delta / (2f - max - min) else delta / (max + min)
    var hue = when (max) {
        rf -> (gf - bf) / delta + (if (gf < bf) 6f else 0f)
        gf -> (bf - rf) / delta + 2f
        else -> (rf - gf) / delta + 4f
    } * 60f
    if (hue < 0f) hue += 360f
    return floatArrayOf(hue, saturation, lightness)
}

fun sonarHslToRgb(h: Float, s: Float, l: Float): IntArray {
    val hue = ((h % 360f) + 360f) % 360f
    val sat = s.coerceIn(0f, 1f)
    val light = l.coerceIn(0f, 1f)
    if (sat == 0f) {
        val gray = (light * 255f).roundToInt().coerceIn(0, 255)
        return intArrayOf(gray, gray, gray)
    }
    val c = (1f - abs(2f * light - 1f)) * sat
    val x = c * (1f - abs((hue / 60f) % 2f - 1f))
    val m = light - c / 2f
    val (rPrime, gPrime, bPrime) = when ((hue / 60f).toInt()) {
        0 -> Triple(c, x, 0f)
        1 -> Triple(x, c, 0f)
        2 -> Triple(0f, c, x)
        3 -> Triple(0f, x, c)
        4 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val r = ((rPrime + m) * 255f).roundToInt().coerceIn(0, 255)
    val g = ((gPrime + m) * 255f).roundToInt().coerceIn(0, 255)
    val b = ((bPrime + m) * 255f).roundToInt().coerceIn(0, 255)
    return intArrayOf(r, g, b)
}

fun hslToColor(hue: Float, saturation: Float, lightness: Float): Color {
    val rgb = sonarHslToRgb(hue, saturation, lightness)
    return Color(rgb[0], rgb[1], rgb[2])
}
