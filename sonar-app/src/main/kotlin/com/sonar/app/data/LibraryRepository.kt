package com.sonar.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

interface LibraryRepository {
    val snapshot: StateFlow<LibrarySnapshot>

    suspend fun addTracks(tracks: List<Track>)
    suspend fun removeTrack(trackId: String)
    suspend fun setFavorite(trackId: String, favorite: Boolean)
}

class InMemoryLibraryRepository(
    initial: LibrarySnapshot = LibrarySnapshot(),
) : LibraryRepository {
    private val mutable = MutableStateFlow(initial)
    override val snapshot: StateFlow<LibrarySnapshot> = mutable.asStateFlow()

    override suspend fun addTracks(tracks: List<Track>) {
        val byId = LinkedHashMap<String, Track>()
        mutable.value.tracks.forEach { byId[it.id] = it }
        tracks.forEach { byId[it.id] = it }
        mutable.value = mutable.value.copy(tracks = byId.values.toList())
    }

    override suspend fun removeTrack(trackId: String) {
        mutable.value = mutable.value.copy(
            tracks = mutable.value.tracks.filterNot { it.id == trackId },
            favoriteTrackIds = mutable.value.favoriteTrackIds - trackId,
            playlists = mutable.value.playlists.map { playlist ->
                playlist.copy(trackIds = playlist.trackIds.filterNot { it == trackId })
            },
        )
    }

    override suspend fun setFavorite(trackId: String, favorite: Boolean) {
        mutable.value = mutable.value.copy(
            favoriteTrackIds = if (favorite) mutable.value.favoriteTrackIds + trackId else mutable.value.favoriteTrackIds - trackId,
        )
    }
}

class PersistentLibraryRepository private constructor(context: Context) : LibraryRepository {
    companion object {
        @Volatile
        private var instance: PersistentLibraryRepository? = null

        fun getInstance(context: Context): PersistentLibraryRepository =
            instance ?: synchronized(this) {
                instance ?: PersistentLibraryRepository(context.applicationContext).also { instance = it }
            }
    }

    private val preferences = context.applicationContext.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val delegate = InMemoryLibraryRepository(load())

    override val snapshot: StateFlow<LibrarySnapshot> = delegate.snapshot

    override suspend fun addTracks(tracks: List<Track>) {
        delegate.addTracks(tracks)
        persistTracksAndFavorites()
    }

    override suspend fun removeTrack(trackId: String) {
        delegate.removeTrack(trackId)
        persistTracksAndFavorites()
    }

    override suspend fun setFavorite(trackId: String, favorite: Boolean) {
        delegate.setFavorite(trackId, favorite)
        val favoritesJson = withContext(Dispatchers.Default) {
            JSONArray(delegate.snapshot.value.favoriteTrackIds.toList()).toString()
        }
        preferences.edit().putString("favorites", favoritesJson).apply()
    }

    private suspend fun persistTracksAndFavorites() {
        val state = delegate.snapshot.value
        val (tracksJson, favoritesJson, playlistsJson) = withContext(Dispatchers.Default) {
            Triple(
                JSONArray(state.tracks.map { it.toJson() }).toString(),
                JSONArray(state.favoriteTrackIds.toList()).toString(),
                JSONArray(state.playlists.map { it.toJson() }).toString(),
            )
        }
        preferences.edit()
            .putString("tracks", tracksJson)
            .putString("favorites", favoritesJson)
            .putString("playlists", playlistsJson)
            .apply()
    }

    private fun load(): LibrarySnapshot {
        val tracks = runCatching {
            val array = JSONArray(preferences.getString("tracks", "[]"))
            List(array.length()) { index -> Track.fromJson(array.getJSONObject(index)) }
        }.getOrDefault(emptyList())
        val favorites = runCatching {
            val array = JSONArray(preferences.getString("favorites", "[]"))
            List(array.length()) { index -> array.getString(index) }.toSet()
        }.getOrDefault(emptySet())
        val playlists = runCatching {
            val array = JSONArray(preferences.getString("playlists", "[]"))
            List(array.length()) { index -> Playlist.fromJson(array.getJSONObject(index)) }
        }.getOrDefault(emptyList())
        return LibrarySnapshot(tracks, favorites, playlists)
    }
}

private fun Playlist.toJson() = JSONObject().apply {
    put("id", id)
    put("name", name)
    put("trackIds", JSONArray(trackIds))
    put("isSystem", isSystem)
}

private fun Playlist.Companion.fromJson(value: JSONObject): Playlist {
    val idsArray = value.optJSONArray("trackIds") ?: JSONArray()
    return Playlist(
        id = value.getString("id"),
        name = value.getString("name"),
        trackIds = List(idsArray.length()) { index -> idsArray.getString(index) },
        isSystem = value.optBoolean("isSystem", false),
    )
}

private fun Track.toJson() = JSONObject().apply {
    put("id", id)
    put("uri", uri)
    put("title", title)
    put("artist", artist)
    put("album", album)
    put("durationMs", durationMs)
    put("artworkPath", artworkPath)
    put("codec", codec)
    put("bitrateKbps", bitrateKbps)
    put("sampleRate", sampleRate)
    put("sourceBitDepth", sourceBitDepth)
    put("createdAt", createdAt)
}

private fun Track.Companion.fromJson(value: JSONObject) = Track(
    id = value.getString("id"),
    uri = value.getString("uri"),
    title = value.getString("title"),
    artist = value.getString("artist"),
    album = value.getString("album"),
    durationMs = value.optLong("durationMs"),
    artworkPath = value.optString("artworkPath").takeIf { it.isNotBlank() && it != "null" },
    codec = value.optString("codec").takeIf { it.isNotBlank() && it != "null" },
    bitrateKbps = value.optInt("bitrateKbps").takeIf { it > 0 },
    sampleRate = value.optInt("sampleRate").takeIf { it > 0 },
    sourceBitDepth = value.optInt("sourceBitDepth").takeIf { it > 0 },
    createdAt = value.optLong("createdAt", System.currentTimeMillis()),
)
