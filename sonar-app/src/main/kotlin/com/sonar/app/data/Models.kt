package com.sonar.app.data

import android.net.Uri

const val DEFAULT_PLAYLIST_NAME = "Избранное"
const val ALL_TRACKS_PLAYLIST_ID = "__all__"
const val FAVORITES_PLAYLIST_ID = "__favorites__"

data class Playlist(
    val id: String,
    val name: String,
    val trackIds: List<String> = emptyList(),
    val isSystem: Boolean = false,
) {
    companion object
}

data class Track(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long = 0L,
    val artworkPath: String? = null,
    val codec: String? = null,
    val bitrateKbps: Int? = null,
    val sampleRate: Int? = null,
    val sourceBitDepth: Int? = null,
    val createdAt: Long = System.currentTimeMillis(),
) {
    companion object

    val contentUri: Uri
        get() = Uri.parse(uri)
}

data class LibrarySnapshot(
    val tracks: List<Track> = emptyList(),
    val favoriteTrackIds: Set<String> = emptySet(),
    val playlists: List<Playlist> = emptyList(),
) {
    fun tracksForPlaylist(playlistId: String): List<Track> = when (playlistId) {
        ALL_TRACKS_PLAYLIST_ID -> tracks
        FAVORITES_PLAYLIST_ID -> tracks.filter { it.id in favoriteTrackIds }
        else -> {
            val ids = playlists.firstOrNull { it.id == playlistId }?.trackIds?.toSet() ?: emptySet()
            tracks.filter { it.id in ids }
        }
    }
}

enum class RepeatMode {
    OFF,
    ALL,
    ONE,
}

enum class SubControlMode {
    SHUFFLE,
    REPEAT,
}

enum class AppScreen {
    LIBRARY,
    PLAYER,
    ARTIST,
    SETTINGS,
    ABOUT,
}

enum class Sheet {
    QUEUE,
    SLEEP_TIMER,
}

enum class LibrarySortMode {
    ARTIST_ASC,
    ARTIST_DESC,
    NAME_ASC,
    NAME_DESC,
    CREATED_DESC,
    CREATED_ASC,
}

fun List<Track>.sortedWithMode(mode: LibrarySortMode): List<Track> = when (mode) {
    LibrarySortMode.NAME_ASC -> sortedBy { it.title.lowercase() }
    LibrarySortMode.NAME_DESC -> sortedByDescending { it.title.lowercase() }
    LibrarySortMode.ARTIST_ASC -> sortedWith(compareBy<Track> { it.artist.lowercase() }.thenBy { it.title.lowercase() })
    LibrarySortMode.ARTIST_DESC -> sortedWith(compareByDescending<Track> { it.artist.lowercase() }.thenBy { it.title.lowercase() })
    LibrarySortMode.CREATED_DESC -> sortedByDescending { it.createdAt }
    LibrarySortMode.CREATED_ASC -> sortedBy { it.createdAt }
}

enum class AppLanguage(val code: String) {
    SYSTEM("system"),
    RU("ru"),
    EN("en"),
}

data class AppSettings(
    val highResolutionOutput: Boolean = false,
    val resumeAfterFocusLoss: Boolean = true,
    val volume: Float = 1f,
    val libraryGrid: Boolean = false,
    val gridColumns: Int = 4,
    val artistGrid: Boolean = true,
    val subControlMode: SubControlMode = SubControlMode.SHUFFLE,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val shuffle: Boolean = false,
    val selectedTrackId: String? = null,
    val selectedIndex: Int = 0,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val hapticFeedback: Boolean = true,
    val sortMode: LibrarySortMode = LibrarySortMode.ARTIST_ASC,
)

data class SleepTimerState(
    val expiresAtEpochMs: Long? = null,
) {
    val isActive: Boolean
        get() = expiresAtEpochMs != null

    fun remainingMs(now: Long = System.currentTimeMillis()): Long =
        (expiresAtEpochMs?.minus(now) ?: 0L).coerceAtLeast(0L)
}

data class AppError(
    val code: Int? = null,
    val message: String,
)
