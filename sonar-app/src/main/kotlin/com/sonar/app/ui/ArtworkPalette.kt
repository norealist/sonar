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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

data class SonarThemePalette(
    val backgroundSurface: Color = Color(0xFF131518),
    val surfaceContainer: Color = Color(0xFF1E2228),
    val buttonControl: Color = SonarGreen,
    val accentVibrant: Color = SonarGreen,
    val textTrackInfo: Color = Color(0xFFB4EAEE),
    val buttonSecondary: Color = Color(0xFF2A3430),
    val buttonShuffle: Color = buttonSecondary,
    val buttonRepeat: Color = buttonSecondary,
    val scrubberColor: Color = Color(0xFF8BE8C5),
    val artworkGlow: Color = SonarGreen,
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

data class ExtractedIttenPalette(
    val theme: SonarThemePalette,
    val baseHueRgb: Float,
    val baseSat: Float,
    val isMonochrome: Boolean,
)

object SonarPaletteCache {
    private const val THUMB_CACHE_KB = 32 * 1024 // 32 MB (~120-200 256px thumbnails)
    private const val FULL_CACHE_KB = 24 * 1024  // 24 MB (sliding 4-track 900px player window)
    private const val PALETTE_CACHE_SIZE = 160
    const val THUMB_MAX_PX = 256
    const val PLAYER_MAX_PX = 900

    val thumbBitmapCache = object : LruCache<String, Bitmap>(THUMB_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    val fullBitmapCache = object : LruCache<String, Bitmap>(FULL_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    val paletteCache = LruCache<String, SonarThemePalette>(PALETTE_CACHE_SIZE)
    // Backward-compatible alias pointing to full cache
    val bitmapCache: LruCache<String, Bitmap> get() = fullBitmapCache

    fun getBitmap(key: String, maxDimensionPx: Int): Bitmap? =
        if (maxDimensionPx <= THUMB_MAX_PX) {
            thumbBitmapCache.get(key) ?: fullBitmapCache.get(key)
        } else {
            fullBitmapCache.get(key)
        }

    fun putBitmap(key: String, maxDimensionPx: Int, bitmap: Bitmap) {
        if (maxDimensionPx <= THUMB_MAX_PX) {
            thumbBitmapCache.put(key, bitmap)
        } else {
            fullBitmapCache.put(key, bitmap)
        }
    }

    fun hasThumbRamBudget(): Boolean = thumbBitmapCache.size() < (THUMB_CACHE_KB * 85) / 100

    fun evictFullBitmapsExcept(keepIds: Set<String>) {
        val keys = fullBitmapCache.snapshot().keys
        for (key in keys) {
            if (key !in keepIds) {
                fullBitmapCache.remove(key)
            }
        }
    }
}

private object ArtworkDiskCache {
    private const val DISK_MAX_PX = 1024
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<File?>>()

    private fun dir(context: Context): File = File(context.applicationContext.cacheDir, "artwork")

    private fun hashKey(trackId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(trackId.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun imageFileFor(context: Context, trackId: String): File = File(dir(context), "${hashKey(trackId)}.jpg")

    fun noneMarkerFor(context: Context, trackId: String): File = File(dir(context), "${hashKey(trackId)}.none")

    fun existingCachedFile(context: Context, track: Track): File? {
        track.artworkPath?.let { path ->
            val file = File(path)
            if (file.isFile && file.length() > 0L) return file
        }
        val cached = imageFileFor(context, track.id)
        if (cached.isFile && cached.length() > 0L) return cached
        return null
    }

    fun saveArtworkBytes(context: Context, trackId: String, pictureBytes: ByteArray?): File? {
        val cacheDir = dir(context).apply { mkdirs() }
        val target = imageFileFor(context, trackId)
        val noneMarker = noneMarkerFor(context, trackId)
        if (pictureBytes == null || pictureBytes.isEmpty()) {
            runCatching { noneMarker.createNewFile() }
            return null
        }

        val bitmap = decodeSampledByteArray(pictureBytes, DISK_MAX_PX) ?: return null
        val temp = File(cacheDir, "${target.name}.tmp")
        return try {
            FileOutputStream(temp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            if (noneMarker.exists()) noneMarker.delete()
            target
        } catch (_: Throwable) {
            temp.delete()
            null
        } finally {
            bitmap.recycle()
        }
    }

    suspend fun getOrExtractFile(context: Context, track: Track): File? {
        existingCachedFile(context, track)?.let { return it }
        if (noneMarkerFor(context, track.id).exists()) return null

        val created = CompletableDeferred<File?>()
        val active = inFlight.putIfAbsent(track.id, created)
        if (active != null) {
            return active.await()
        }

        return try {
            val extracted = withContext(Dispatchers.IO) {
                existingCachedFile(context, track)?.let { return@withContext it }
                if (noneMarkerFor(context, track.id).exists()) return@withContext null

                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context.applicationContext, Uri.parse(track.uri))
                    saveArtworkBytes(context, track.id, retriever.embeddedPicture)
                } catch (_: Throwable) {
                    null
                } finally {
                    runCatching { retriever.release() }
                }
            }
            created.complete(extracted)
            extracted
        } catch (t: Throwable) {
            created.complete(null)
            null
        } finally {
            inFlight.remove(track.id, created)
        }
    }
}

fun persistTrackArtworkBytes(context: Context, trackId: String, pictureBytes: ByteArray?): String? =
    ArtworkDiskCache.saveArtworkBytes(context, trackId, pictureBytes)?.absolutePath

/**
 * Computes ordered queue indices for the 4-slot player artwork sliding window:
 * - Forward:  [0, +1, -1, -2] (current, preloaded next, prev, prev-prev)
 * - Backward: [0, -1, +1, +2] (current, preloaded prev, next, next-next)
 */
fun resolvePlayerWindowIndices(
    queueSize: Int,
    currentIndex: Int,
    forward: Boolean,
): List<Int> {
    if (queueSize <= 0 || currentIndex !in 0 until queueSize) return emptyList()
    val offsets = if (forward) intArrayOf(0, 1, -1, -2) else intArrayOf(0, -1, 1, 2)
    val result = ArrayList<Int>(offsets.size)
    for (offset in offsets) {
        val wrapped = ((currentIndex + offset) % queueSize + queueSize) % queueSize
        if (wrapped !in result) result.add(wrapped)
    }
    return result
}

/**
 * Warms the disk artwork cache for any track and populates the 256px thumbnail RAM cache
 * as long as RAM budget allows (preventing large libraries from evicting top items).
 */
suspend fun preloadLibraryTrackThumb(context: Context, track: Track) {
    val file = ArtworkDiskCache.getOrExtractFile(context, track) ?: return
    if (SonarPaletteCache.thumbBitmapCache.get(track.id) == null && SonarPaletteCache.hasThumbRamBudget()) {
        withContext(Dispatchers.IO) {
            decodeSampledFile(file.absolutePath, SonarPaletteCache.THUMB_MAX_PX)?.let { bmp ->
                SonarPaletteCache.thumbBitmapCache.put(track.id, bmp)
            }
        }
    }
}

/**
 * Maintains the 4-slot high-res player artwork window in RAM:
 * evicts anything outside the window and preloads missing covers + Itten palettes in priority order.
 */
suspend fun preloadPlayerWindowArtwork(
    context: Context,
    orderedWindowTracks: List<Track>,
    keepIds: Set<String>,
) {
    SonarPaletteCache.evictFullBitmapsExcept(keepIds)
    for (track in orderedWindowTracks) {
        val hasBitmap = SonarPaletteCache.fullBitmapCache.get(track.id) != null
        val hasPalette = SonarPaletteCache.paletteCache.get(track.id) != null
        if (!hasBitmap || !hasPalette) {
            loadTrackArtwork(
                context = context,
                track = track,
                extractPalette = true,
                maxDimensionPx = SonarPaletteCache.PLAYER_MAX_PX,
            )
        }
    }
}

private fun calculateInSampleSize(width: Int, height: Int, maxDimensionPx: Int): Int {
    var inSampleSize = 1
    val maxSide = maxOf(width, height)
    while (maxSide / (inSampleSize * 2) >= maxDimensionPx) {
        inSampleSize *= 2
    }
    return inSampleSize
}

private fun decodeSampledFile(path: String, maxDimensionPx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val opts = BitmapFactory.Options().apply {
        inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)
    }
    return BitmapFactory.decodeFile(path, opts)
}

private fun decodeSampledByteArray(bytes: ByteArray, maxDimensionPx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val opts = BitmapFactory.Options().apply {
        inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

suspend fun loadTrackArtwork(
    context: Context,
    track: Track?,
    extractPalette: Boolean = true,
    maxDimensionPx: Int = SonarPaletteCache.PLAYER_MAX_PX,
): LoadedArtwork = withContext(Dispatchers.IO) {
    val key = track?.id
    val cachedBitmap = key?.let { SonarPaletteCache.getBitmap(it, maxDimensionPx) }
    val bitmap = cachedBitmap ?: track?.let { currentTrack ->
        val cachedFile = ArtworkDiskCache.getOrExtractFile(context, currentTrack)
        cachedFile?.let { decodeSampledFile(it.absolutePath, maxDimensionPx) }
    }
    if (bitmap != null && key != null && cachedBitmap == null) {
        SonarPaletteCache.putBitmap(key, maxDimensionPx, bitmap)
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
fun rememberTrackArtwork(
    track: Track?,
    extractPalette: Boolean = true,
    maxDimensionPx: Int = SonarPaletteCache.PLAYER_MAX_PX,
): LoadedArtwork {
    val context = LocalContext.current
    val trackId = track?.id
    val syncBitmap = remember(trackId, maxDimensionPx) {
        trackId?.let { SonarPaletteCache.getBitmap(it, maxDimensionPx) }
    }
    val syncPalette = remember(trackId, extractPalette) {
        if (extractPalette) trackId?.let(SonarPaletteCache.paletteCache::get) else null
    }
    val initialLoaded = remember(trackId, extractPalette, maxDimensionPx) {
        LoadedArtwork(
            bitmap = syncBitmap,
            palette = syncPalette ?: SonarThemePalette(),
            paletteReady = !extractPalette || syncPalette != null,
        )
    }
    var artwork by remember(trackId, extractPalette, maxDimensionPx) { mutableStateOf(initialLoaded) }
    LaunchedEffect(trackId, extractPalette, maxDimensionPx) {
        if (artwork.bitmap != null && (!extractPalette || artwork.paletteReady)) {
            return@LaunchedEffect
        }
        val loaded = loadTrackArtwork(context, track, extractPalette, maxDimensionPx)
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
 * SONAR ITTEN RYB MONOCHROME + ANALOGOUS TRIAD PALETTE ARCHITECTURE (v4.0)
 *
 * 1. Safety & Geometry:
 *    - Memory Guard: Ensure Software ARGB_8888 Bitmap
 *    - Perimeter Pruning: Strip 8% margins on all 4 sides (removes vinyl edges, NCS/Monstercat logos)
 *    - Micro-Scale: Bilinear resize to exact 24 x 24 resolution (576 total pixels)
 *
 * 2. Quantization & Key Hue Selection:
 *    - 24-Index Median Cut (Dither: None)
 *    - Monochrome Check: max(S) < 0.08 -> neutral slate monochrome theme
 *    - Discard extreme dark/bright noise: L < 0.07 OR L > 0.94 OR (R < 18 AND G < 18 AND B < 18)
 *    - Pick a single representative base color (H0, S0) weighted by population & chroma
 *
 * 3. Itten RYB Color Wheel Harmony:
 *    - Monochrome Core (all derived from H0):
 *      * backgroundSurface, surfaceContainer, buttonControl (Next/Prev),
 *        textTrackInfo, artworkGlow, and scrubberColor (brighter than artworkGlow)
 *    - Analogous Triad on Itten's 12-sector RYB wheel (H_ryb - 30°, H_ryb, H_ryb + 30°):
 *      * Like (accentVibrant): H_ryb (center, highest saturation in the triad)
 *      * Shuffle (buttonShuffle): H_ryb - 30° (moderate saturation)
 *      * Repeat (buttonRepeat): H_ryb + 30° (moderate saturation)
 */
fun extractArtworkPalette(bitmap: Bitmap): SonarThemePalette =
    extractIttenPaletteDetails(bitmap).theme

fun extractIttenPaletteDetails(bitmap: Bitmap): ExtractedIttenPalette {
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

    // 1.3 Scale cap for palette quantization: 160px max dimension preserves edge details
    // while keeping memory & CPU ~30x faster than raw 1000px+ bitmaps.
    val croppedW = cropped.width
    val croppedH = cropped.height
    val maxAnalysisSide = 160
    val analysisBitmap = if (maxOf(croppedW, croppedH) > maxAnalysisSide) {
        val scale = maxAnalysisSide.toFloat() / maxOf(croppedW, croppedH).toFloat()
        val targetW = (croppedW * scale).roundToInt().coerceAtLeast(1)
        val targetH = (croppedH * scale).roundToInt().coerceAtLeast(1)
        Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
    } else {
        cropped
    }
    val w = analysisBitmap.width
    val h = analysisBitmap.height
    val pixels = IntArray(w * h)
    analysisBitmap.getPixels(pixels, 0, w, 0, 0, w, h)

    return extractIttenPaletteDetailsFromPixels(pixels, mutateInPlace = true)
}

private class MedianCutBox(
    private val pixels: IntArray,
    private val scratch: IntArray,
    private val start: Int,
    private val end: Int,
) {
    var minR = 255; var maxR = 0
    var minG = 255; var maxG = 0
    var minB = 255; var maxB = 0

    init {
        for (i in start until end) {
            val p = pixels[i]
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

    val size: Int get() = end - start
    val rangeR: Int get() = maxR - minR
    val rangeG: Int get() = maxG - minG
    val rangeB: Int get() = maxB - minB
    val maxRange: Int get() = maxOf(rangeR, rangeG, rangeB)

    fun split(): Pair<MedianCutBox, MedianCutBox>? {
        if (size <= 1 || maxRange == 0) return null

        val shift = when {
            rangeR >= rangeG && rangeR >= rangeB -> 16
            rangeG >= rangeB -> 8
            else -> 0
        }

        val counts = IntArray(256)
        for (i in start until end) {
            counts[(pixels[i] shr shift) and 0xFF]++
        }
        var offset = start
        for (v in 0 until 256) {
            val c = counts[v]
            counts[v] = offset
            offset += c
        }
        for (i in start until end) {
            val p = pixels[i]
            val bucket = (p shr shift) and 0xFF
            scratch[counts[bucket]++] = p
        }
        System.arraycopy(scratch, start, pixels, start, size)

        val mid = start + size / 2
        return Pair(
            MedianCutBox(pixels, scratch, start, mid),
            MedianCutBox(pixels, scratch, mid, end),
        )
    }

    fun toSlot(): QuantizedSlot {
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        for (i in start until end) {
            val p = pixels[i]
            sumR += (p shr 16) and 0xFF
            sumG += (p shr 8) and 0xFF
            sumB += p and 0xFF
        }
        val count = size.coerceAtLeast(1)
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

fun medianCutQuantize(
    pixels: IntArray,
    targetBins: Int = 24,
    mutateInPlace: Boolean = false,
): List<QuantizedSlot> {
    if (pixels.isEmpty()) return emptyList()

    val working = if (mutateInPlace) pixels else pixels.copyOf()
    val scratch = IntArray(working.size)
    val initialBox = MedianCutBox(working, scratch, 0, working.size)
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

fun extractPaletteFromPixels(
    pixels: IntArray,
    mutateInPlace: Boolean = false,
): SonarThemePalette = extractIttenPaletteDetailsFromPixels(pixels, mutateInPlace).theme

fun extractIttenPaletteDetailsFromPixels(
    pixels: IntArray,
    mutateInPlace: Boolean = false,
): ExtractedIttenPalette {
    if (pixels.isEmpty()) {
        return ExtractedIttenPalette(neutralMonochromeTheme(), 220f, 0.08f, isMonochrome = true)
    }

    // STAGE 2: QUANTIZATION (24-INDEX CLUT)
    val slots = medianCutQuantize(pixels, targetBins = 24, mutateInPlace = mutateInPlace)
    if (slots.isEmpty()) {
        return ExtractedIttenPalette(neutralMonochromeTheme(), 220f, 0.08f, isMonochrome = true)
    }

    // Monochrome check: If artwork is pure grayscale (max S < 0.08), return neutral slate theme
    val maxSat = slots.maxOfOrNull { it.s } ?: 0f
    if (maxSat < 0.08f) {
        return ExtractedIttenPalette(neutralMonochromeTheme(), 220f, 0.08f, isMonochrome = true)
    }

    // STAGE 3: NOISE FILTERING & KEY BASE HUE SELECTION
    // Exclude near-black void and blown-out white glare
    val validSlots = slots.filter { slot ->
        slot.l in 0.07f..0.94f && !(slot.r < 18 && slot.g < 18 && slot.b < 18)
    }
    val candidates = if (validSlots.isNotEmpty()) validSlots else slots
    val totalPopulation = candidates.sumOf { it.population }.coerceAtLeast(1)

    // Pick single key base slot balancing area dominance and chromatic presence
    val baseSlot = candidates.maxByOrNull { slot ->
        val areaRatio = slot.population.toFloat() / totalPopulation.toFloat()
        val chromaBoost = slot.s * slot.s + 0.04f
        val lightnessBalance = 1f - abs(slot.l - 0.5f) * 0.55f
        areaRatio * chromaBoost * lightnessBalance
    } ?: return ExtractedIttenPalette(neutralMonochromeTheme(), 220f, 0.08f, isMonochrome = true)

    val baseHueRgb = baseSlot.h
    val baseSat = baseSlot.s
    val baseHueRyb = rgbHueToIttenRyb(baseHueRgb)

    // STAGE 4: MONOCHROME CORE (Everything else in the player shares H0)
    val bgSurface = hslToColor(
        hue = baseHueRgb,
        saturation = baseSat.coerceAtMost(0.24f),
        lightness = 0.24f,
    )

    val surfaceContainer = hslToColor(
        hue = baseHueRgb,
        saturation = baseSat.coerceAtMost(0.22f),
        lightness = 0.30f,
    )

    val buttonNextPrev = calibratedHslColor(
        hue = baseHueRgb,
        saturation = baseSat.coerceIn(0.22f, 0.42f),
        targetLightness = 0.50f,
        forDarkGlyph = true,
    )

    val textTrackCount = hslToColor(
        hue = baseHueRgb,
        saturation = baseSat.coerceIn(0.35f, 0.60f),
        lightness = 0.82f,
    )

    // Artwork glow (under artwork) vs Scrubber (progress bar, visibly brighter)
    val artworkGlow = hslToColor(
        hue = baseHueRgb,
        saturation = baseSat.coerceIn(0.38f, 0.62f),
        lightness = 0.54f,
    )

    val scrubberColor = hslToColor(
        hue = baseHueRgb,
        saturation = baseSat.coerceAtLeast(0.55f),
        lightness = 0.72f,
    )

    // STAGE 5: ITTEN RYB ANALOGOUS TRIAD (Like, Shuffle, Repeat)
    // Analogous triad at ±16° RYB:
    //   * Like (center): lowered saturation (~5-10% softer than before, still most saturated in triad)
    //   * Shuffle (Secondary A): H_ryb + 16° with Pastel HSV preset (S ~ 50%, V ~ 68-72%)
    //   * Repeat  (Secondary B): H_ryb - 16° with Pastel HSV preset (S ~ 50%, V ~ 68-72%)
    val shuffleHueRgb = ittenRybToRgbHue(baseHueRyb + 16f)
    val repeatHueRgb = ittenRybToRgbHue(baseHueRyb - 16f)

    val likeSat = (baseSat - 0.08f).coerceIn(0.65f, 0.72f)
    val buttonFavorite = calibratedHslColor(
        hue = baseHueRgb,
        saturation = likeSat,
        targetLightness = 0.54f,
        forDarkGlyph = false,
    )

    val pastelSatHsv = if (baseSat >= 0.40f) {
        0.50f
    } else {
        (0.20f + baseSat * 0.75f).coerceIn(0.24f, 0.50f)
    }

    val buttonShuffle = calibratedPastelHsvColor(
        hue = shuffleHueRgb,
        saturationHsv = pastelSatHsv,
        targetValueHsv = 0.68f,
    )

    val buttonRepeat = calibratedPastelHsvColor(
        hue = repeatHueRgb,
        saturationHsv = pastelSatHsv,
        targetValueHsv = 0.68f,
    )

    val theme = SonarThemePalette(
        backgroundSurface = bgSurface,
        surfaceContainer = surfaceContainer,
        buttonControl = buttonNextPrev,
        accentVibrant = buttonFavorite,
        textTrackInfo = textTrackCount,
        buttonSecondary = buttonShuffle,
        buttonShuffle = buttonShuffle,
        buttonRepeat = buttonRepeat,
        scrubberColor = scrubberColor,
        artworkGlow = artworkGlow,
        textPrimary = Color.White,
        textSecondary = Color.White.copy(alpha = 0.70f),
        controlPlayPausePill = Color.White,
        controlPlayPauseIcon = Color(0xFF111318),
        controlInactive = Color.White.copy(alpha = 0.15f),
    )
    return ExtractedIttenPalette(
        theme = theme,
        baseHueRgb = baseHueRgb,
        baseSat = baseSat,
        isMonochrome = false,
    )
}

fun neutralMonochromeTheme(): SonarThemePalette {
    val bg = hslToColor(220f, 0.08f, 0.24f)
    val container = hslToColor(220f, 0.08f, 0.30f)
    val control = hslToColor(220f, 0.10f, 0.50f)
    val fav = hslToColor(220f, 0.14f, 0.54f)
    val shuffle = hslToColor(220f, 0.08f, 0.48f)
    val repeat = hslToColor(220f, 0.08f, 0.44f)
    val text = hslToColor(220f, 0.05f, 0.82f)
    val glow = hslToColor(220f, 0.10f, 0.54f)
    val scrubber = hslToColor(220f, 0.12f, 0.72f)
    return SonarThemePalette(
        backgroundSurface = bg,
        surfaceContainer = container,
        buttonControl = control,
        accentVibrant = fav,
        textTrackInfo = text,
        buttonSecondary = shuffle,
        buttonShuffle = shuffle,
        buttonRepeat = repeat,
        scrubberColor = scrubber,
        artworkGlow = glow,
        textPrimary = Color.White,
        textSecondary = Color.White.copy(alpha = 0.70f),
        controlPlayPausePill = Color.White,
        controlPlayPauseIcon = Color(0xFF111318),
        controlInactive = Color.White.copy(alpha = 0.15f),
    )
}

private val ITTEN_RGB_ANCHORS = floatArrayOf(
    0f,   // 0°   RYB: Red
    15f,  // 30°  RYB: Red-Orange
    30f,  // 60°  RYB: Orange
    45f,  // 90°  RYB: Yellow-Orange
    60f,  // 120° RYB: Yellow
    90f,  // 150° RYB: Yellow-Green
    120f, // 180° RYB: Green
    180f, // 210° RYB: Blue-Green
    240f, // 240° RYB: Blue
    260f, // 270° RYB: Blue-Violet
    280f, // 300° RYB: Violet
    320f, // 330° RYB: Red-Violet
    360f, // 360° RYB: Red
)

private val ITTEN_RYB_ANCHORS = floatArrayOf(
    0f, 30f, 60f, 90f, 120f, 150f, 180f, 210f, 240f, 270f, 300f, 330f, 360f
)

/**
 * Converts standard RGB/HSL hue [0..360) to Itten's 12-sector RYB wheel hue [0..360).
 */
fun rgbHueToIttenRyb(rgbHue: Float): Float {
    val h = ((rgbHue % 360f) + 360f) % 360f
    return interpolateWheel(h, ITTEN_RGB_ANCHORS, ITTEN_RYB_ANCHORS) % 360f
}

/**
 * Converts Itten's 12-sector RYB wheel hue [0..360) back to standard RGB/HSL hue [0..360).
 */
fun ittenRybToRgbHue(rybHue: Float): Float {
    val h = ((rybHue % 360f) + 360f) % 360f
    return interpolateWheel(h, ITTEN_RYB_ANCHORS, ITTEN_RGB_ANCHORS) % 360f
}

private fun interpolateWheel(value: Float, fromAnchors: FloatArray, toAnchors: FloatArray): Float {
    for (i in 0 until fromAnchors.lastIndex) {
        val x0 = fromAnchors[i]
        val x1 = fromAnchors[i + 1]
        if (value in x0..x1) {
            val t = if (x1 > x0) (value - x0) / (x1 - x0) else 0f
            return toAnchors[i] + t * (toAnchors[i + 1] - toAnchors[i])
        }
    }
    return value
}

/**
 * Builds a Pastel HSV color (S ~ 50%, V ~ 68-75%) with compressed contrast range
 * and gentle luminance floor so dark icons (#111318) remain readable across all hues.
 */
private fun calibratedPastelHsvColor(
    hue: Float,
    saturationHsv: Float,
    targetValueHsv: Float,
): Color {
    var v = targetValueHsv.coerceIn(0.58f, 0.78f)
    repeat(8) {
        val rgb = sonarHsvToRgb(hue, saturationHsv, v)
        val lum = relativeLuminance(rgb[0], rgb[1], rgb[2])
        if (lum >= 0.145f) return Color(rgb[0], rgb[1], rgb[2])
        v = (v + 0.025f).coerceAtMost(0.80f)
    }
    val rgb = sonarHsvToRgb(hue, saturationHsv, v)
    return Color(rgb[0], rgb[1], rgb[2])
}

fun sonarHsvToRgb(h: Float, s: Float, v: Float): IntArray {
    val hue = ((h % 360f) + 360f) % 360f
    val sat = s.coerceIn(0f, 1f)
    val value = v.coerceIn(0f, 1f)
    val c = value * sat
    val x = c * (1f - abs((hue / 60f) % 2f - 1f))
    val m = value - c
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

/**
 * Adjusts HSL lightness slightly when needed so bright yellow/cyan or deep blue/violet hues
 * keep clean icon contrast for either dark (#111318) or white glyphs.
 */
private fun calibratedHslColor(
    hue: Float,
    saturation: Float,
    targetLightness: Float,
    forDarkGlyph: Boolean,
): Color {
    var l = targetLightness.coerceIn(0.25f, 0.75f)
    repeat(12) {
        val rgb = sonarHslToRgb(hue, saturation, l)
        val lum = relativeLuminance(rgb[0], rgb[1], rgb[2])
        if (forDarkGlyph) {
            // Ensure luminance >= 0.19 (~4.2:1 against #111318)
            if (lum >= 0.19f) return Color(rgb[0], rgb[1], rgb[2])
            l = (l + 0.025f).coerceAtMost(0.75f)
        } else {
            // Ensure luminance <= 0.28 (~3.1:1 against #FFFFFF for large heart icon)
            if (lum <= 0.28f) return Color(rgb[0], rgb[1], rgb[2])
            l = (l - 0.025f).coerceAtLeast(0.32f)
        }
    }
    return hslToColor(hue, saturation, l)
}

private fun relativeLuminance(r: Int, g: Int, b: Int): Float {
    fun linear(c: Int): Float {
        val v = c / 255f
        return if (v <= 0.04045f) v / 12.92f else Math.pow(((v + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
    }
    return 0.2126f * linear(r) + 0.7152f * linear(g) + 0.0722f * linear(b)
}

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
