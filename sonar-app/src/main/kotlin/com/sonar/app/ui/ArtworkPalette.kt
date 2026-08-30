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
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class SonarThemePalette(
    val backgroundSurface: Color = Color(0xFF131518),
    val surfaceContainer: Color = Color(0xFF1E2228),
    val buttonControl: Color = SonarGreen,
    val accentVibrant: Color = SonarGreen,
    val textTrackInfo: Color = Color(0xFFB4EAEE),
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

data class ColorCluster(
    val h: Float,
    val s: Float,
    val l: Float,
    val count: Int,
    val areaRatio: Float,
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
 * SONAR DYNAMIC PALETTE EXTRACTION (v2.0)
 *
 * Pipeline:
 * 1. Preprocessing & Edge Pruning: Downscale to 64x64 + 8% border crop (54x54 canvas)
 * 2. 15-bit RGB555 Color Quantization & Frequency Histogram
 * 3. Noise Filtering (drop clusters < 3% area) & Centroid HSL Transform
 * 4. Semantic Cluster Selection (Monochrome check, Dom1, Dom2 >= 25 deg, Vibrant)
 * 5. Role-based HSL Calibration without raw RGB pass-through
 */
fun extractArtworkPalette(bitmap: Bitmap): SonarThemePalette {
    // STAGE 1: Preprocessing & Edge Pruning
    val scaled = Bitmap.createScaledBitmap(bitmap, 64, 64, true)
    val margin = (64 * 0.08f).roundToInt() // 5 px margin from each edge
    val innerSize = 64 - margin * 2        // 54 px inner canvas
    val pixels = IntArray(innerSize * innerSize)
    scaled.getPixels(pixels, 0, innerSize, margin, margin, innerSize, innerSize)
    return extractPaletteFromPixels(pixels)
}

fun extractPaletteFromPixels(pixels: IntArray): SonarThemePalette {
    // STAGE 2: 15-bit RGB555 Quantization & Population Bucketing
    val counts = IntArray(32768)
    val rSums = LongArray(32768)
    val gSums = LongArray(32768)
    val bSums = LongArray(32768)

    for (pixel in pixels) {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        val key = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
        counts[key]++
        rSums[key] += r.toLong()
        gSums[key] += g.toLong()
        bSums[key] += b.toLong()
    }

    // STAGE 3: Noise Filtering & HSL Transform (Threshold: >= 3% Area Ratio)
    val totalPixels = pixels.size.toFloat()
    val minCount = (totalPixels * 0.03f).roundToInt().coerceAtLeast(1)

    val clusters = mutableListOf<ColorCluster>()
    for (key in 0 until 32768) {
        val count = counts[key]
        if (count >= minCount) {
            val r = (rSums[key] / count).toInt()
            val g = (gSums[key] / count).toInt()
            val b = (bSums[key] / count).toInt()
            val hsl = sonarRgbToHsl(r, g, b)
            clusters.add(ColorCluster(hsl[0], hsl[1], hsl[2], count, count / totalPixels))
        }
    }

    // Fallback if image was extremely noisy and all buckets fell below 3%
    if (clusters.isEmpty()) {
        val topKeys = (0 until 32768).filter { counts[it] > 0 }.sortedByDescending { counts[it] }.take(3)
        for (key in topKeys) {
            val count = counts[key]
            val r = (rSums[key] / count).toInt()
            val g = (gSums[key] / count).toInt()
            val b = (bSums[key] / count).toInt()
            val hsl = sonarRgbToHsl(r, g, b)
            clusters.add(ColorCluster(hsl[0], hsl[1], hsl[2], count, count / totalPixels))
        }
    }

    if (clusters.isEmpty()) return neutralMonochromeTheme()

    // STAGE 4: Semantic Cluster Classification & Energy Ranking

    // 1. Shadow & Highlight Filtering:
    // Pixels with L < 0.14 (night shadows/pitch black) and L > 0.93 (white specular highlights)
    // or S < 0.12 (monochrome noise) must NOT dictate the base chromatic Hue of the theme.
    val chromaticCandidates = clusters.filter { it.l in 0.14f..0.93f && it.s >= 0.12f }
    if (chromaticCandidates.isEmpty()) {
        return neutralMonochromeTheme()
    }

    // 2. Chroma-Weighted Population Ranking:
    // Score = (Cluster_Area_Ratio) * (Saturation ^ 1.3) * (1.0 - |Lightness - 0.5|)
    fun computeChromaScore(c: ColorCluster): Float {
        val satFactor = c.s.toDouble().pow(1.3).toFloat()
        val lightBalance = 1.0f - abs(c.l - 0.5f)
        return c.areaRatio * satFactor * lightBalance
    }

    // Dom1: Cluster with highest Chroma Score
    val dom1 = chromaticCandidates.maxByOrNull { computeChromaScore(it) } ?: chromaticCandidates.first()

    // Dom2: 2nd highest Chroma Score cluster with circular Hue diff >= 25°
    val dom2Candidate = chromaticCandidates
        .filter { it != dom1 && circularHueDistance(it.h, dom1.h) >= 25f }
        .maxByOrNull { computeChromaScore(it) }

    val dom2 = dom2Candidate ?: dom1.copy(h = (dom1.h + 30f) % 360f, s = dom1.s.coerceAtLeast(0.50f))

    // 3. Vibrant Selection Protected from Micro-Sparks:
    // Vibrant_Score = Saturation * sqrt(Cluster_Area_Ratio)
    fun computeVibrantScore(c: ColorCluster): Float {
        return c.s * sqrt(c.areaRatio)
    }

    val vibrant = chromaticCandidates.maxByOrNull { computeVibrantScore(it) } ?: dom1

    // STAGE 5: Role-based HSL Calibration (Zero raw RGB pass-through)
    val bgSurface = hslToColor(
        hue = dom1.h,
        saturation = dom1.s.coerceAtMost(0.30f),
        lightness = dom1.l.coerceIn(0.10f, 0.13f),
    )

    val surfaceContainer = hslToColor(
        hue = dom1.h,
        saturation = dom1.s.coerceAtMost(0.25f),
        lightness = dom1.l.coerceIn(0.16f, 0.19f),
    )

    val buttonControl = hslToColor(
        hue = dom2.h,
        saturation = dom2.s.coerceAtLeast(0.50f),
        lightness = dom2.l.coerceIn(0.40f, 0.50f),
    )

    val accentVibrant = hslToColor(
        hue = vibrant.h,
        saturation = vibrant.s.coerceAtLeast(0.75f),
        lightness = vibrant.l.coerceIn(0.52f, 0.58f),
    )

    val textTrackInfo = hslToColor(
        hue = vibrant.h,
        saturation = 0.70f,
        lightness = 0.82f, // Guaranteed WCAG >= 7:1 ratio against backgroundSurface
    )

    return SonarThemePalette(
        backgroundSurface = bgSurface,
        surfaceContainer = surfaceContainer,
        buttonControl = buttonControl,
        accentVibrant = accentVibrant,
        textTrackInfo = textTrackInfo,
        textPrimary = Color.White,
        textSecondary = Color.White.copy(alpha = 0.70f),
        controlPlayPausePill = Color.White,
        controlPlayPauseIcon = Color(0xFF111318),
        controlInactive = Color.White.copy(alpha = 0.15f),
    )
}

fun neutralMonochromeTheme(): SonarThemePalette = SonarThemePalette(
    backgroundSurface = hslToColor(220f, 0.08f, 0.11f),
    surfaceContainer = hslToColor(220f, 0.08f, 0.17f),
    buttonControl = hslToColor(220f, 0.10f, 0.45f),
    accentVibrant = hslToColor(220f, 0.12f, 0.75f),
    textTrackInfo = hslToColor(220f, 0.05f, 0.85f),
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
