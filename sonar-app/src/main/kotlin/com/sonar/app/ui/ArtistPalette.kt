package com.sonar.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import kotlin.math.roundToInt

data class ArtistPalette(
    val background: Color = Color(0xFF282E36),
    val darkSurface: Color = Color(0xFF1A1E24),
    val deezer: Color = Color(0xFF717C8C),
)

data class ArtistArtwork(
    val bitmap: Bitmap?,
    val palette: ArtistPalette,
    val blurredBitmap: Bitmap? = null,
    val tilePalette: ArtistTilePalette? = null,
)

data class ArtistTilePalette(
    val surface: Color,
    val border: Color,
)

private object ArtistTilePaletteCache {
    val paletteCache = LruCache<String, ArtistTilePalette>(160)
    val artworkCache = LruCache<String, ArtistArtwork>(64)
}

@Composable
fun rememberArtistArtwork(
    assetPath: String,
    fallbackTrack: Track? = null,
    cachedFilePath: String? = null,
    includeBlur: Boolean = false,
    includeTilePalette: Boolean = false,
): ArtistArtwork {
    val context = LocalContext.current
    val cacheKey = "$assetPath|${fallbackTrack?.id ?: ""}|${cachedFilePath ?: ""}|$includeBlur|$includeTilePalette"
    val cachedArtwork = remember(cacheKey) { ArtistTilePaletteCache.artworkCache.get(cacheKey) }
    var artwork by remember(cacheKey) {
        mutableStateOf(
            cachedArtwork ?: ArtistArtwork(
                bitmap = null,
                palette = ArtistPalette(),
                tilePalette = if (includeTilePalette) ArtistTilePaletteCache.paletteCache.get(cacheKey) else null,
            ),
        )
    }
    LaunchedEffect(cacheKey) {
        if (artwork.bitmap != null) return@LaunchedEffect
        val loaded = cachedFilePath?.let { loadCachedArtistArtwork(it, includeBlur, includeTilePalette, cacheKey) }
            ?.takeIf { it.bitmap != null }
            ?: loadArtistArtwork(context, assetPath, includeBlur, includeTilePalette, cacheKey)
                .takeIf { it.bitmap != null }
            ?: loadFallbackArtistArtwork(context, fallbackTrack, includeBlur, includeTilePalette, cacheKey)
        if (loaded.bitmap != null) {
            ArtistTilePaletteCache.artworkCache.put(cacheKey, loaded)
            artwork = loaded
        }
    }
    return artwork
}

private suspend fun loadArtistArtwork(
    context: Context,
    assetPath: String,
    includeBlur: Boolean,
    includeTilePalette: Boolean,
    cacheKey: String,
): ArtistArtwork = withContext(Dispatchers.IO) {
    val bitmap = runCatching { context.assets.open(assetPath).use(BitmapFactory::decodeStream) }.getOrNull()
    buildArtistArtwork(bitmap, includeBlur, includeTilePalette, cacheKey)
}

private suspend fun loadCachedArtistArtwork(
    path: String,
    includeBlur: Boolean,
    includeTilePalette: Boolean,
    cacheKey: String,
): ArtistArtwork = withContext(Dispatchers.IO) {
    val bitmap = runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
    buildArtistArtwork(bitmap, includeBlur, includeTilePalette, cacheKey)
}

private suspend fun loadFallbackArtistArtwork(
    context: Context,
    track: Track?,
    includeBlur: Boolean,
    includeTilePalette: Boolean,
    cacheKey: String,
): ArtistArtwork = withContext(Dispatchers.IO) {
    val maxPx = if (includeTilePalette && !includeBlur) SonarPaletteCache.THUMB_MAX_PX else SonarPaletteCache.PLAYER_MAX_PX
    val bitmap = track?.let { loadTrackArtwork(context, it, extractPalette = false, maxDimensionPx = maxPx).bitmap }
    buildArtistArtwork(bitmap, includeBlur, includeTilePalette, cacheKey)
}

private suspend fun buildArtistArtwork(
    bitmap: Bitmap?,
    includeBlur: Boolean,
    includeTilePalette: Boolean,
    cacheKey: String,
): ArtistArtwork {
    if (bitmap == null) return ArtistArtwork(null, ArtistPalette())
    return withContext(Dispatchers.Default) {
        val tilePalette = if (includeTilePalette) {
            ArtistTilePaletteCache.paletteCache.get(cacheKey) ?: extractArtistTilePalette(bitmap).also {
                ArtistTilePaletteCache.paletteCache.put(cacheKey, it)
            }
        } else {
            null
        }
        ArtistArtwork(
            bitmap = bitmap,
            palette = if (includeTilePalette) ArtistPalette() else extractArtistPalette(bitmap),
            blurredBitmap = if (includeBlur) createArtistBlurBitmap(bitmap) else null,
            tilePalette = tilePalette,
        )
    }
}

fun extractArtistTilePalette(bitmap: Bitmap): ArtistTilePalette {
    val sample = Bitmap.createScaledBitmap(bitmap, 40, 40, true)
    val pixels = IntArray(sample.width * sample.height)
    sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)

    var red = 0
    var green = 0
    var blue = 0
    var count = 0
    pixels.filterIndexed { index, _ -> index % 4 == 0 }.forEach { pixel ->
        val r = android.graphics.Color.red(pixel)
        val g = android.graphics.Color.green(pixel)
        val b = android.graphics.Color.blue(pixel)
        val hsl = sonarRgbToHsl(r, g, b)
        if (hsl[1] > .12f && hsl[2] > .12f && hsl[2] < .88f) {
            red += r
            green += g
            blue += b
            count++
        }
    }

    val averageRed = if (count > 0) red / count else 38
    val averageGreen = if (count > 0) green / count else 32
    val averageBlue = if (count > 0) blue / count else 42
    val hsl = sonarRgbToHsl(averageRed, averageGreen, averageBlue)
    val surfaceColor = hslToColor(hsl[0], maxOf(hsl[1], .35f), .15f)
    val borderColor = hslToColor(hsl[0], maxOf(hsl[1], .55f), .48f).copy(alpha = .6f)

    return ArtistTilePalette(
        surface = surfaceColor,
        border = borderColor,
    )
}

/**
 * Extracts Artist screen palette using the shared Itten RYB engine:
 * - background: darker monochrome base (L = 0.34, e.g. #E6CBBC -> #7D4B2F)
 * - darkSurface: deep container shade for track cards (L = 0.16)
 * - deezer: Pastel Itten Secondary A (+16° RYB, identical to player shuffle/repeat)
 */
fun extractArtistPalette(bitmap: Bitmap): ArtistPalette =
    artistPaletteFromItten(extractIttenPaletteDetails(bitmap))

fun extractArtistPaletteFromPixels(
    pixels: IntArray,
    mutateInPlace: Boolean = false,
): ArtistPalette = artistPaletteFromItten(extractIttenPaletteDetailsFromPixels(pixels, mutateInPlace))

private fun artistPaletteFromItten(details: ExtractedIttenPalette): ArtistPalette {
    if (details.isMonochrome) {
        return ArtistPalette(
            background = hslToColor(220f, 0.08f, 0.28f),
            darkSurface = hslToColor(220f, 0.08f, 0.16f),
            deezer = details.theme.buttonShuffle,
        )
    }
    return ArtistPalette(
        background = hslToColor(details.baseHueRgb, details.baseSat.coerceAtMost(0.45f), 0.34f),
        darkSurface = hslToColor(details.baseHueRgb, details.baseSat.coerceAtMost(0.35f), 0.16f),
        deezer = details.theme.buttonShuffle,
    )
}

/**
 * Generates a pre-blurred copy of the artist hero artwork using 3-pass separable box blur
 * (approximating a smooth wide-radius Gaussian blur across all Android API levels).
 */
fun createArtistBlurBitmap(source: Bitmap, maxDimension: Int = 180, radius: Int = 12): Bitmap {
    val software = if (source.config == Bitmap.Config.HARDWARE) {
        source.copy(Bitmap.Config.ARGB_8888, false) ?: source
    } else {
        source
    }
    val srcW = software.width.coerceAtLeast(1)
    val srcH = software.height.coerceAtLeast(1)
    val scale = maxDimension.toFloat() / maxOf(srcW, srcH).toFloat()
    val w = if (scale < 1f) (srcW * scale).roundToInt().coerceAtLeast(24) else srcW
    val h = if (scale < 1f) (srcH * scale).roundToInt().coerceAtLeast(24) else srcH
    val scaled = if (w != srcW || h != srcH) {
        Bitmap.createScaledBitmap(software, w, h, true)
    } else {
        software
    }
    val pixels = IntArray(w * h)
    scaled.getPixels(pixels, 0, w, 0, 0, w, h)
    boxBlurPixels(pixels, w, h, radius)
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}

/**
 * 3-pass separable box blur with edge clamping (approximates Gaussian blur).
 */
fun boxBlurPixels(pixels: IntArray, width: Int, height: Int, radius: Int) {
    if (width <= 0 || height <= 0 || radius <= 0 || pixels.size < width * height) return
    val temp = IntArray(width * height)
    val window = radius * 2 + 1

    repeat(3) {
        // Horizontal pass: pixels -> temp
        for (y in 0 until height) {
            val rowOffset = y * width
            var sumR = 0
            var sumG = 0
            var sumB = 0
            var sumA = 0
            for (k in -radius..radius) {
                val p = pixels[rowOffset + k.coerceIn(0, width - 1)]
                sumA += (p ushr 24) and 0xFF
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (x in 0 until width) {
                temp[rowOffset + x] =
                    ((sumA / window) shl 24) or
                    ((sumR / window) shl 16) or
                    ((sumG / window) shl 8) or
                    (sumB / window)

                val outX = (x - radius).coerceIn(0, width - 1)
                val inX = (x + radius + 1).coerceIn(0, width - 1)
                val pOut = pixels[rowOffset + outX]
                val pIn = pixels[rowOffset + inX]
                sumA += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                sumR += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                sumG += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                sumB += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }

        // Vertical pass: temp -> pixels
        for (x in 0 until width) {
            var sumR = 0
            var sumG = 0
            var sumB = 0
            var sumA = 0
            for (k in -radius..radius) {
                val p = temp[k.coerceIn(0, height - 1) * width + x]
                sumA += (p ushr 24) and 0xFF
                sumR += (p ushr 16) and 0xFF
                sumG += (p ushr 8) and 0xFF
                sumB += p and 0xFF
            }
            for (y in 0 until height) {
                pixels[y * width + x] =
                    ((sumA / window) shl 24) or
                    ((sumR / window) shl 16) or
                    ((sumG / window) shl 8) or
                    (sumB / window)

                val outY = (y - radius).coerceIn(0, height - 1)
                val inY = (y + radius + 1).coerceIn(0, height - 1)
                val pOut = temp[outY * width + x]
                val pIn = temp[inY * width + x]
                sumA += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                sumR += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                sumG += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                sumB += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }
}
