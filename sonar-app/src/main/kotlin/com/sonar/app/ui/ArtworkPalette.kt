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

data class SampledColor(
    val h: Float,
    val s: Float,
    val l: Float,
    val score: Float,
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
    if (pixels.isEmpty()) return neutralMonochromeTheme()

    // Sample pixels across canvas
    // Sampling with step 4 matches original concept (i += 16 in RGBA byte array = every 4th pixel)
    val sampledPixels = ArrayList<SampledColor>(pixels.size / 4 + 1)
    for (i in pixels.indices step 4) {
        val pixel = pixels[i]
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        val hsl = sonarRgbToHsl(r, g, b)
        val h = hsl[0]
        val s = hsl[1]
        val l = hsl[2]

        // Reject dark shadows (L < 0.12), white specular highlights (L > 0.88), and gray noise (S <= 0.15)
        if (l in 0.12f..0.88f && s > 0.15f) {
            val score = s * 1.5f + (1.0f - abs(l - 0.5f))
            sampledPixels.add(SampledColor(h, s, l, score))
        }
    }

    // Secondary fallback pass for moody/muted albums (e.g. pastel/slate/earthy covers with S in 0.08..0.15)
    if (sampledPixels.isEmpty()) {
        for (i in pixels.indices step 4) {
            val pixel = pixels[i]
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            val hsl = sonarRgbToHsl(r, g, b)
            val h = hsl[0]
            val s = hsl[1]
            val l = hsl[2]

            if (l in 0.10f..0.90f && s > 0.08f) {
                val score = s * 1.5f + (1.0f - abs(l - 0.5f))
                sampledPixels.add(SampledColor(h, s, l, score))
            }
        }
    }

    if (sampledPixels.isEmpty()) {
        return neutralMonochromeTheme()
    }

    // Cluster into 24 Hue Bins (each 15 degrees)
    // This accumulates scores across gradients and broad color regions,
    // ensuring vibrant art areas win over tiny single-pixel anomalies
    class HueBucket {
        var count = 0
        var totalScore = 0f
        var bestColor: SampledColor? = null
    }

    val buckets = Array(24) { HueBucket() }
    for (color in sampledPixels) {
        val bin = (((color.h % 360f) / 15f).toInt()).coerceIn(0, 23)
        val bucket = buckets[bin]
        bucket.count++
        bucket.totalScore += color.score
        if (bucket.bestColor == null || color.score > bucket.bestColor!!.score) {
            bucket.bestColor = color
        }
    }

    val activeBuckets = buckets.filter { it.count > 0 }
    if (activeBuckets.isEmpty()) {
        return neutralMonochromeTheme()
    }

    // Primary: Winning bucket with highest accumulated chromatic score
    val winningBucket = activeBuckets.maxByOrNull { it.totalScore } ?: activeBuckets.first()
    val primary = winningBucket.bestColor ?: sampledPixels.first()

    // Secondary: Highest scoring bucket with circular hue distance >= 54°
    val secondaryCandidate = activeBuckets
        .filter { it != winningBucket && it.bestColor != null && circularHueDistance(it.bestColor!!.h, primary.h) >= 54f }
        .maxByOrNull { it.totalScore }
        ?.bestColor

    val secondary = secondaryCandidate
        ?: sampledPixels.sortedByDescending { it.score }.getOrNull(sampledPixels.size / 2)
        ?: primary.copy(h = (primary.h + 60f) % 360f)

    // STAGE 5: Exact Concept Role Calibration
    // darkSurface = hslToHex(primary.hsl.h, Math.min(primary.hsl.s, 0.25), 0.28)
    val bgSurface = hslToColor(
        hue = primary.h,
        saturation = primary.s.coerceAtMost(0.25f),
        lightness = 0.28f,
    )

    val surfaceContainer = hslToColor(
        hue = primary.h,
        saturation = primary.s.coerceAtMost(0.22f),
        lightness = 0.34f,
    )

    // buttonControl (--m3-expressive-green): primary with guaranteed legibility for dark icon
    val buttonControl = hslToColor(
        hue = primary.h,
        saturation = primary.s.coerceAtLeast(0.45f),
        lightness = primary.l.coerceIn(0.44f, 0.65f),
    )

    // accentVibrant (--m3-expressive-pink): secondary with punchy saturation
    val accentVibrant = hslToColor(
        hue = secondary.h,
        saturation = secondary.s.coerceAtLeast(0.55f),
        lightness = secondary.l.coerceIn(0.44f, 0.65f),
    )

    val textTrackInfo = hslToColor(
        hue = primary.h,
        saturation = 0.65f,
        lightness = 0.85f, // WCAG high contrast against L=0.28 background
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
    backgroundSurface = hslToColor(220f, 0.08f, 0.28f),
    surfaceContainer = hslToColor(220f, 0.08f, 0.34f),
    buttonControl = hslToColor(220f, 0.10f, 0.55f),
    accentVibrant = hslToColor(220f, 0.12f, 0.70f),
    textTrackInfo = hslToColor(220f, 0.05f, 0.88f),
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
