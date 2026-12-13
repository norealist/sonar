package com.sonar.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackQueueSortTest {

    private val trackA = Track(
        id = "1",
        title = "Bravo",
        artist = "Zack",
        album = "Album 1",
        durationMs = 1000L,
        uri = "content://1",
        createdAt = 300L,
    )

    private val trackB = Track(
        id = "2",
        title = "Alpha",
        artist = "Adam",
        album = "Album 2",
        durationMs = 2000L,
        uri = "content://2",
        createdAt = 100L,
    )

    private val trackC = Track(
        id = "3",
        title = "Charlie",
        artist = "Adam",
        album = "Album 3",
        durationMs = 3000L,
        uri = "content://3",
        createdAt = 200L,
    )

    private val list = listOf(trackA, trackB, trackC)

    @Test
    fun sortByNameAscending() {
        val sorted = list.sortedWithMode(LibrarySortMode.NAME_ASC)
        assertEquals(listOf("Alpha", "Bravo", "Charlie"), sorted.map { it.title })
    }

    @Test
    fun sortByNameDescending() {
        val sorted = list.sortedWithMode(LibrarySortMode.NAME_DESC)
        assertEquals(listOf("Charlie", "Bravo", "Alpha"), sorted.map { it.title })
    }

    @Test
    fun sortByArtistAscending() {
        val sorted = list.sortedWithMode(LibrarySortMode.ARTIST_ASC)
        assertEquals(listOf("Alpha", "Charlie", "Bravo"), sorted.map { it.title })
    }

    @Test
    fun sortByArtistDescending() {
        val sorted = list.sortedWithMode(LibrarySortMode.ARTIST_DESC)
        assertEquals(listOf("Bravo", "Alpha", "Charlie"), sorted.map { it.title })
    }

    @Test
    fun sortByCreatedAscending() {
        val sorted = list.sortedWithMode(LibrarySortMode.CREATED_ASC)
        assertEquals(listOf("Alpha", "Charlie", "Bravo"), sorted.map { it.title })
    }

    @Test
    fun sortByCreatedDescending() {
        val sorted = list.sortedWithMode(LibrarySortMode.CREATED_DESC)
        assertEquals(listOf("Bravo", "Charlie", "Alpha"), sorted.map { it.title })
    }

    @Test
    fun tracksForPlaylistFiltersFavoritesAndCustomPlaylists() {
        val snapshot = LibrarySnapshot(
            tracks = list,
            favoriteTrackIds = setOf("1", "3"),
            playlists = listOf(Playlist(id = "chill", name = "Chill", trackIds = listOf("2"))),
        )

        assertEquals(listOf("1", "2", "3"), snapshot.tracksForPlaylist(ALL_TRACKS_PLAYLIST_ID).map { it.id })
        assertEquals(listOf("1", "3"), snapshot.tracksForPlaylist(FAVORITES_PLAYLIST_ID).map { it.id })
        assertEquals(listOf("2"), snapshot.tracksForPlaylist("chill").map { it.id })
    }
}
