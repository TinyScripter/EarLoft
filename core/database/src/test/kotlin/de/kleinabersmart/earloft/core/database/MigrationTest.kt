package de.kleinabersmart.earloft.core.database

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), EarLoftDatabase::class.java)

    @Test
    fun `v2 to v3 keeps song sources and adds starredAt`() {
        helper.createDatabase(DB_NAME, 2).use { db ->
            db.execSQL("INSERT INTO sources (sourceId, type, name, priority, syncGeneration, lastFullSyncAt) VALUES ('nd', 'SUBSONIC', 'nd', 0, 1, 0)")
            db.execSQL(
                "INSERT INTO albums (albumId, title, sortTitle, normTitle, albumArtistDisplay, normAlbumArtist, isCompilation) " +
                    "VALUES (1, 'A', 'A', 'a', 'B', 'b', 0)",
            )
            db.execSQL(
                "INSERT INTO songs (songId, albumId, title, normTitle, artistDisplay, discNumber, trackNumber, durationMs, isFavorite, favoriteChangedAt, dateAdded) " +
                    "VALUES (1, 1, 'S', 's', 'B', 1, 1, 1000, 0, 0, 0)",
            )
            db.execSQL("INSERT INTO song_sources (uid, songId, sourceId, remoteId, seenInGeneration) VALUES ('nd:1', 1, 'nd', '1', 1)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 3, true).use { db ->
            db.query("SELECT uid, starredAt FROM song_sources").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("nd:1", cursor.getString(0))
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v3 to v4 adds an empty wear_selections table and keeps the library`() {
        helper.createDatabase(DB_NAME, 3).use { db ->
            db.execSQL("INSERT INTO sources (sourceId, type, name, priority, syncGeneration, lastFullSyncAt) VALUES ('nd', 'SUBSONIC', 'nd', 0, 1, 0)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 4, true).use { db ->
            db.query("SELECT COUNT(*) FROM sources").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
            db.execSQL("INSERT INTO wear_selections (`key`, kind, refId, addedAt) VALUES ('favorites', 'FAVORITES', NULL, 1)")
            db.query("SELECT kind, refId FROM wear_selections").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("FAVORITES", cursor.getString(0))
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v15 to v16 keeps existing podcasts as subscriptions`() {
        helper.createDatabase(DB_NAME, 15).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'T', '', '', 0, 0, 0)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 16, true).use { db ->
            db.query("SELECT subscribed FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v16 to v17 keeps existing podcasts active`() {
        helper.createDatabase(DB_NAME, 16).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'T', '', '', 0, 0, 0)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 17, true).use { db ->
            db.query("SELECT archived FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v17 to v18 adds an empty episode selection for the watch`() {
        helper.createDatabase(DB_NAME, 17).close()

        helper.runMigrationsAndValidate(DB_NAME, 18, true).use { db ->
            db.query("SELECT COUNT(*) FROM wear_books").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v18 to v19 drops the cast address and keeps the server`() {
        helper.createDatabase(DB_NAME, 18).use { db ->
            db.execSQL(
                "INSERT INTO sources (sourceId, type, name, baseUrl, username, priority, syncGeneration, lastFullSyncAt, enabled, castBaseUrl) " +
                    "VALUES ('s', 'SUBSONIC', 'Navidrome', 'https://music.example.com/', 'anna', 0, 3, 0, 1, 'http://192.168.0.10:4533/')",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 19, true).use { db ->
            db.query("SELECT name, baseUrl, syncGeneration FROM sources WHERE sourceId = 's'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Navidrome", cursor.getString(0))
                assertEquals("https://music.example.com/", cursor.getString(1))
                assertEquals(3, cursor.getInt(2))
            }
        }
    }

    @Test
    fun `v19 to v21 keeps podcasts and episodes, drops the feed validators and adds empty links`() {
        helper.createDatabase(DB_NAME, 19).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, etag, lastModified, lastRefreshAt, syncGeneration, autoDownload) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Logbook', '', '', '\"abc\"', 'Sat, 01 Nov 2026 10:00:00 GMT', 5, 2, 1)",
            )
            db.execSQL(
                "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                    "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                    "VALUES (7, 'f', 'EPISODE', 'guid-1', 'Episode 1', 'episode 1', 'Logbook', '', '', '', 60000, 0, 1, 1, 2)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 20, true).close()
        helper.runMigrationsAndValidate(DB_NAME, 21, true).use { db ->
            db.query("SELECT title, etag, lastModified, websiteUrl, syncGeneration FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Logbook", cursor.getString(0))
                // Without validators the next sync loads the feed fully and thus fetches the websites.
                assertTrue(cursor.isNull(1))
                assertTrue(cursor.isNull(2))
                assertTrue(cursor.isNull(3))
                assertEquals(2, cursor.getInt(4))
            }
            db.query("SELECT title, durationMs, webUrl, isbn FROM books WHERE bookId = 7").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Episode 1", cursor.getString(0))
                assertEquals(60_000, cursor.getInt(1))
                assertTrue(cursor.isNull(2))
                assertTrue(cursor.isNull(3))
            }
        }
    }

    @Test
    fun `v29 to v30 keeps chapters and reloads chapter lists and feeds`() {
        helper.createDatabase(DB_NAME, 29).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, etag, lastModified, lastRefreshAt, syncGeneration, autoDownload) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Lage', '', '', '\"abc\"', 'Sat, 01 Nov 2026 10:00:00 GMT', 5, 2, 0)",
            )
            for ((id, source) in listOf(7 to "'JSON'", 8 to "'FEED'", 9 to "NULL")) {
                db.execSQL(
                    "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                        "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration, chapterSource) " +
                        "VALUES ($id, 'f', 'EPISODE', 'guid-$id', 'Episode', 'episode', '', '', '', '', 60000, 0, 1, 1, 2, $source)",
                )
                db.execSQL("INSERT INTO book_chapters (bookId, chapterIndex, title, startMs, endMs) VALUES ($id, 0, 'Intro', 0, 60000)")
            }
        }

        helper.runMigrationsAndValidate(DB_NAME, 30, true).use { db ->
            db.query("SELECT bookId, chapterSource FROM books ORDER BY bookId").use { cursor ->
                val sources = buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1)) }
                // The chapter list is reloaded on next playback, now with image and website.
                assertEquals(listOf(7L to null, 8L to "FEED", 9L to null), sources)
            }
            db.query("SELECT COUNT(*), COUNT(imageUrl), COUNT(url) FROM book_chapters").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(3, cursor.getInt(0))
                assertEquals(0, cursor.getInt(1))
                assertEquals(0, cursor.getInt(2))
            }
            db.query("SELECT etag, lastModified FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(cursor.isNull(0))
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v31 to v32 keeps downloads as manual and feeds with the default number`() {
        helper.createDatabase(DB_NAME, 31).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Lage', '', '', 5, 2, 1)",
            )
            db.execSQL(
                "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                    "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                    "VALUES (7, 'f', 'EPISODE', 'guid-7', 'Episode', 'episode', '', '', '', '', 60000, 0, 1, 1, 2)",
            )
            db.execSQL(
                "INSERT INTO book_tracks (bookId, trackIndex, remoteFileId, startMs, durationMs, downloadState, filePath, fileSize) " +
                    "VALUES (7, 0, 'https://example.com/7.mp3', 0, 60000, 'DONE', '/x/episode-7.mp3', 100)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 32, true).use { db ->
            db.query("SELECT downloadState, autoDownload FROM book_tracks WHERE bookId = 7").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("DONE", cursor.getString(0))
                // Existing downloads count as manually downloaded: "Only the newest" doesn't delete them.
                assertEquals(0, cursor.getInt(1))
            }
            db.query("SELECT autoDownloadCount FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(cursor.isNull(0))
            }
        }
    }

    @Test
    fun `v33 to v34 keeps episodes unstarred`() {
        helper.createDatabase(DB_NAME, 33).use { db ->
            db.execSQL(
                "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                    "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                    "VALUES (7, 'f', 'EPISODE', 'guid-7', 'Episode', 'episode', '', '', '', '', 60000, 0, 1, 1, 2)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 34, true).use { db ->
            db.query("SELECT title, starredAt FROM books WHERE bookId = 7").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Episode", cursor.getString(0))
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v34 to v35 drops the feed validators so titles are read again`() {
        helper.createDatabase(DB_NAME, 34).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload, etag, lastModified) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'A &amp; B', '', '', 5, 2, 0, 'x', 'Mon, 01 Jan 2024 00:00:00 GMT')",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 35, true).use { db ->
            db.query("SELECT title, etag, lastModified FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("A &amp; B", cursor.getString(0))
                assertTrue(cursor.isNull(1) && cursor.isNull(2))
            }
        }
    }

    @Test
    fun `v39 to v40 keeps books without an end of availability`() {
        helper.createDatabase(DB_NAME, 39).use { db ->
            db.execSQL(
                "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                    "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                    "VALUES (3, 'abs', 'BOOK', 'li_3', 'Book', 'book', 'A', '', '', '', 60000, 0, 1, 1, 2)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 40, true).use { db ->
            db.query("SELECT title, availableUntil FROM books WHERE bookId = 3").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Book", cursor.getString(0))
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v40 to v41 keeps book files available`() {
        helper.createDatabase(DB_NAME, 40).use { db ->
            db.execSQL(
                "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                    "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                    "VALUES (3, 'ardsounds', 'BOOK', 'group:x', 'Book', 'book', 'A', '', '', '', 60000, 0, 1, 1, 2)",
            )
            db.execSQL(
                "INSERT INTO book_tracks (bookId, trackIndex, remoteFileId, startMs, durationMs, downloadState, fileSize, autoDownload) " +
                    "VALUES (3, 0, 'https://a.example/1.mp3', 0, 60000, 'DONE', 42, 0)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 41, true).use { db ->
            db.query("SELECT downloadState, unavailableSince FROM book_tracks WHERE bookId = 3").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("DONE", cursor.getString(0))
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v42 to v43 gives books finished before the time of their last change`() {
        helper.createDatabase(DB_NAME, 42).use { db ->
            for (id in 3..5) {
                db.execSQL(
                    "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                        "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                        "VALUES ($id, 'abs', 'BOOK', 'li_$id', 'Book', 'book', 'A', '', '', '', 60000, 0, 1, 1, 2)",
                )
            }
            // 3: finished before v42, 4: already with a timestamp, 5: not finished.
            db.execSQL(
                "INSERT INTO book_progress (bookId, positionMs, durationMs, finished, updatedAt, dirty, hidden, finishedAt) VALUES " +
                    "(3, 60000, 60000, 1, 100, 0, 0, NULL), (4, 60000, 60000, 1, 300, 0, 1, 200), (5, 1000, 60000, 0, 400, 0, 0, NULL)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 43, true).use { db ->
            db.query("SELECT bookId, finishedAt FROM book_progress ORDER BY bookId").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(100, cursor.getLong(1))
                assertTrue(cursor.moveToNext())
                assertEquals(200, cursor.getLong(1))
                assertTrue(cursor.moveToNext())
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v43 to v44 keeps book files without the id of their title`() {
        helper.createDatabase(DB_NAME, 43).use { db ->
            db.execSQL(
                "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                    "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                    "VALUES (3, 'ardsounds', 'BOOK', 'group:x', 'Book', 'book', 'A', '', '', '', 60000, 0, 1, 1, 2)",
            )
            db.execSQL(
                "INSERT INTO book_tracks (bookId, trackIndex, remoteFileId, startMs, durationMs, downloadState, fileSize, autoDownload) " +
                    "VALUES (3, 0, 'https://a.example/1.mp3', 0, 60000, 'DONE', 42, 0)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 44, true).use { db ->
            db.query("SELECT remoteFileId, downloadState, remoteItemId FROM book_tracks WHERE bookId = 3").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("https://a.example/1.mp3", cursor.getString(0))
                assertEquals("DONE", cursor.getString(1))
                assertTrue(cursor.isNull(2))
            }
        }
    }

    @Test
    fun `v45 to v46 sorts artists and albums without case and accents`() {
        helper.createDatabase(DB_NAME, 45).use { db ->
            for ((id, name) in listOf(1 to "Ärzte", 2 to "ZZ Top", 3 to "The Édith Band")) {
                db.execSQL(
                    "INSERT INTO albums (albumId, title, sortTitle, normTitle, albumArtistDisplay, normAlbumArtist, isCompilation) " +
                        "VALUES ($id, ?, ?, 'x', 'Band', 'band', 0)",
                    arrayOf(name, name),
                )
                db.execSQL("INSERT INTO artists (artistId, name, sortName, normName) VALUES ($id, ?, ?, 'x')", arrayOf(name, name))
            }
        }

        helper.runMigrationsAndValidate(DB_NAME, 46, true).use { db ->
            db.query("SELECT title, sortTitle FROM albums ORDER BY sortTitle COLLATE NOCASE").use { cursor ->
                val rows = buildList { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1)) }
                assertEquals(listOf("Ärzte" to "arzte", "The Édith Band" to "edithband", "ZZ Top" to "zztop"), rows)
            }
            db.query("SELECT name FROM artists ORDER BY sortName COLLATE NOCASE").use { cursor ->
                val names = buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                assertEquals(listOf("Ärzte", "The Édith Band", "ZZ Top"), names)
            }
        }
    }

    @Test
    fun `a database of beta 5 or beta 6 opens at the current version with its data`() {
        // Both releases have schema 46. An update from either goes through every step since then in one go, the way the app opens it.
        helper.createDatabase(DB_NAME, BETA_5_VERSION).use { db ->
            db.execSQL("INSERT INTO sources (sourceId, type, name, priority, syncGeneration, lastFullSyncAt) VALUES ('nd', 'SUBSONIC', 'Navidrome', 0, 3, 1000)")
            db.execSQL(
                "INSERT INTO albums (albumId, title, sortTitle, normTitle, albumArtistDisplay, normAlbumArtist, isCompilation) " +
                    "VALUES (1, 'Takk', 'takk', 'takk', 'Band', 'band', 0)",
            )
            db.execSQL(
                "INSERT INTO songs (songId, albumId, title, normTitle, artistDisplay, discNumber, trackNumber, durationMs, isFavorite, favoriteChangedAt, dateAdded) " +
                    "VALUES (1, 1, 'Gong', 'gong', 'Band', 1, 4, 1000, 1, 5, 0)",
            )
            db.execSQL("INSERT INTO song_sources (uid, songId, sourceId, remoteId, seenInGeneration) VALUES ('nd:1', 1, 'nd', '1', 3)")
            db.execSQL("INSERT INTO downloads (sourceUid, songId, state, bytesDone, filePath) VALUES ('nd:1', 1, 'DONE', 100, '/dl/1.flac')")
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload, subscribed) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Lage', '', '', 5, 2, 1, 1)",
            )
            db.execSQL(
                "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                    "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                    "VALUES (7, 'f', 'EPISODE', 'guid-7', 'Episode', 'episode', '', '', '', '', 60000, 0, 1, 1, 2)",
            )
            db.execSQL("INSERT INTO book_tracks (bookId, trackIndex, remoteFileId, startMs, durationMs) VALUES (7, 0, 'https://a.example/7.mp3', 0, 60000)")
            db.execSQL("INSERT INTO book_progress (bookId, positionMs, durationMs, finished, updatedAt, dirty) VALUES (7, 30000, 60000, 0, 9, 0)")
        }

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.databaseBuilder(context, EarLoftDatabase::class.java, DB_NAME).allowMainThreadQueries().build()
        try {
            runBlocking {
                assertEquals(1000L, database.sourceDao().get("nd")!!.lastFullSyncAt)
                assertEquals("DONE", database.downloadDao().get("nd:1")!!.state.name)
                assertTrue(database.downloadDao().getExcluded(listOf(1L)).isEmpty())
                assertTrue(database.podcastDao().feed("f")!!.keepUpdated)
                assertEquals(30_000L, database.bookDao().progress(7)!!.positionMs)
                assertTrue(database.smartPlaylistDao().getAll().isEmpty())
            }
            // Room opens it only at its own version, through every migration since 46.
            database.openHelper.readableDatabase.let { db ->
                db.query("SELECT title, isFavorite FROM songs WHERE songId = 1").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("Gong", cursor.getString(0))
                    assertEquals(1, cursor.getInt(1))
                }
                db.query("SELECT downloadFailure FROM book_tracks WHERE bookId = 7").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertTrue(cursor.isNull(0))
                }
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun `v46 to v47 keeps podcast feeds up to date`() {
        helper.createDatabase(DB_NAME, 46).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload, subscribed) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'P', '', '', 5, 2, 1, 1)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 47, true).use { db ->
            db.query("SELECT title, autoDownload, keepUpdated FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("P", cursor.getString(0))
                assertEquals(1, cursor.getInt(1))
                assertEquals(1, cursor.getInt(2))
            }
        }
    }

    @Test
    fun `v47 to v48 keeps book file downloads without a failure reason`() {
        helper.createDatabase(DB_NAME, 47).use { db ->
            db.execSQL(
                "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                    "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                    "VALUES (7, 'f', 'EPISODE', 'guid-7', 'Episode', 'episode', '', '', '', '', 60000, 0, 1, 1, 2)",
            )
            db.execSQL(
                "INSERT INTO book_tracks (bookId, trackIndex, remoteFileId, startMs, durationMs, downloadState, filePath, fileSize, autoDownload) " +
                    "VALUES (7, 0, 'https://a.example/7.mp3', 0, 60000, 'FAILED', NULL, 0, 1)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 48, true).use { db ->
            db.query("SELECT downloadState, autoDownload, downloadFailure FROM book_tracks WHERE bookId = 7").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("FAILED", cursor.getString(0))
                assertEquals(1, cursor.getInt(1))
                assertTrue(cursor.isNull(2))
            }
        }
    }

    @Test
    fun `v48 to v49 keeps songs and adds empty download exclusions that go with their song`() {
        helper.createDatabase(DB_NAME, 48).use { db ->
            db.execSQL(
                "INSERT INTO albums (albumId, title, sortTitle, normTitle, albumArtistDisplay, normAlbumArtist, isCompilation) " +
                    "VALUES (1, 'Album', 'album', 'album', 'Band', 'band', 0)",
            )
            db.execSQL(
                "INSERT INTO songs (songId, albumId, title, normTitle, artistDisplay, discNumber, trackNumber, durationMs, isFavorite, favoriteChangedAt, dateAdded) " +
                    "VALUES (1, 1, 'Song', 'song', 'Band', 1, 1, 1000, 1, 5, 0)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 49, true).use { db ->
            db.query("SELECT title, isFavorite FROM songs WHERE songId = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Song", cursor.getString(0))
                assertEquals(1, cursor.getInt(1))
            }
            db.query("SELECT COUNT(*) FROM download_exclusions").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL("INSERT INTO download_exclusions (songId, excludedAt) VALUES (1, 7)")
            db.execSQL("DELETE FROM songs WHERE songId = 1")
            db.query("SELECT COUNT(*) FROM download_exclusions").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v49 to v50 keeps podcasts and adds an empty sync ledger`() {
        helper.createDatabase(DB_NAME, 49).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload) " +
                    "VALUES ('f1', 'https://example.org/feed', 'Feed', '', '', 0, 0, 0)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 50, true).use { db ->
            db.query("SELECT url FROM podcast_feeds WHERE feedId = 'f1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("https://example.org/feed", cursor.getString(0))
            }
            db.query("SELECT COUNT(*) FROM sync_records").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL(
                "INSERT INTO sync_records (kind, `key`, changedAt, deleted, origin, payload, seq) " +
                    "VALUES ('FEED', 'https://example.org/feed', 1, 0, 'device', '{}', 1)",
            )
            db.query("SELECT pending, pendingSince FROM sync_records").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
                assertTrue(cursor.isNull(1))
            }
            db.execSQL(
                "INSERT INTO sync_cursors (channel, pushedSeq, state, firstSyncDone, lastSuccessAt, lastErrorAt) " +
                    "VALUES ('gpodder', 0, '', 0, 0, 0)",
            )
            db.query("SELECT pushedSeq, lastError FROM sync_cursors").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getLong(0))
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v50 to v51 keeps the listening days as counted here and lets other devices add their own`() {
        helper.createDatabase(DB_NAME, 50).use { db ->
            db.execSQL(
                "INSERT INTO listening_days (day, kind, groupKey, listenedMs, savedMs) VALUES (20000, 'EPISODE', 'https://example.org/feed', 60000, 5000)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 51, true).use { db ->
            db.query("SELECT listenedMs, savedMs, source FROM listening_days WHERE day = 20000").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(60000, cursor.getInt(0))
                assertEquals(5000, cursor.getInt(1))
                assertEquals("app", cursor.getString(2))
            }
            // The same day and podcast from another device is a row of its own.
            db.execSQL(
                "INSERT INTO listening_days (day, kind, groupKey, listenedMs, savedMs, source) " +
                    "VALUES (20000, 'EPISODE', 'https://example.org/feed', 30000, 0, 'device:abc')",
            )
            db.query("SELECT SUM(listenedMs) FROM listening_days WHERE day = 20000").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(90000, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v51 to v52 keeps song downloads without a failure reason`() {
        helper.createDatabase(DB_NAME, 51).use { db ->
            db.execSQL(
                "INSERT INTO sources (sourceId, type, name, baseUrl, username, priority, syncGeneration, lastFullSyncAt) " +
                    "VALUES ('s', 'NAVIDROME', 'S', 'https://s', 'u', 0, 1, 0)",
            )
            db.execSQL(
                "INSERT INTO albums (albumId, title, sortTitle, normTitle, albumArtistDisplay, normAlbumArtist, isCompilation) " +
                    "VALUES (1, 'Album', 'album', 'album', 'Band', 'band', 0)",
            )
            db.execSQL(
                "INSERT INTO songs (songId, albumId, title, normTitle, artistDisplay, discNumber, trackNumber, durationMs, isFavorite, favoriteChangedAt, dateAdded) " +
                    "VALUES (1, 1, 'Song', 'song', 'Band', 1, 1, 1000, 0, 0, 0)",
            )
            db.execSQL("INSERT INTO song_sources (uid, songId, sourceId, remoteId, seenInGeneration) VALUES ('s:1', 1, 's', '1', 1)")
            db.execSQL("INSERT INTO downloads (sourceUid, songId, state, bytesDone, pinnedBy) VALUES ('s:1', 1, 'FAILED', 0, 'manual')")
        }

        helper.runMigrationsAndValidate(DB_NAME, 52, true).use { db ->
            db.query("SELECT state, pinnedBy, failure FROM downloads WHERE sourceUid = 's:1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("FAILED", cursor.getString(0))
                assertEquals("manual", cursor.getString(1))
                assertTrue(cursor.isNull(2))
            }
        }
    }

    @Test
    fun `v52 to v53 keeps the podcast guids and finds subscriptions by them`() {
        helper.createDatabase(DB_NAME, 52).use { db ->
            val columns = "feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload, podcastGuid"
            db.execSQL("INSERT INTO podcast_feeds ($columns) VALUES ('f', 'https://example.org/feed', 'Feed', '', '', 0, 0, 0, 'abc')")
            db.execSQL("INSERT INTO podcast_feeds ($columns) VALUES ('g', 'https://example.org/other', 'Other', '', '', 0, 0, 0, NULL)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 53, true).use { db ->
            db.query("SELECT feedId FROM podcast_feeds WHERE podcastGuid = 'abc'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("f", cursor.getString(0))
                assertEquals(1, cursor.count)
            }
            db.query("EXPLAIN QUERY PLAN SELECT * FROM podcast_feeds WHERE podcastGuid = 'abc'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(cursor.getString(3), cursor.getString(3).contains("index_podcast_feeds_podcastGuid"))
            }
        }
    }

    @Test
    fun `v53 to v54 keeps the subscriptions and adds an empty podroll that the next full sync fills`() {
        helper.createDatabase(DB_NAME, 53).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload, podcastGuid, " +
                    "etag, lastModified) VALUES ('f', 'https://example.org/feed', 'Feed', '', '', 1, 3, 0, 'abc', 'e1', 'yesterday')",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 54, true).use { db ->
            db.query("SELECT title, syncGeneration, podcastGuid, etag, lastModified FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Feed", cursor.getString(0))
                assertEquals(3, cursor.getInt(1))
                assertEquals("abc", cursor.getString(2))
                // Without validators an unchanged feed is read fully once, so its podroll arrives.
                assertTrue(cursor.isNull(3))
                assertTrue(cursor.isNull(4))
            }
            db.query("SELECT COUNT(*) FROM podcast_podroll").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL("INSERT INTO podcast_podroll (feedId, position, feedGuid, feedUrl) VALUES ('f', 0, 'g', NULL)")
            db.query("SELECT resolvedAt, url FROM podcast_podroll").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v54 to v55 looks up again the recommendations found before`() {
        helper.createDatabase(DB_NAME, 54).use { db ->
            db.execSQL(
                "INSERT INTO podcast_podroll (feedId, position, feedGuid, feedUrl, title, url, resolvedAt) VALUES " +
                    "('f', 0, NULL, 'https://a.example/feed', 'A', 'https://a.example/feed', 5), " +
                    "('f', 1, 'g', 'https://b.example/feed', 'B', 'https://b.example/feed', 5), " +
                    "('f', 2, NULL, 'https://gone.example/feed', NULL, NULL, 5)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 55, true).use { db ->
            db.query("SELECT position, resolvedAt, title, urlGuid FROM podcast_podroll ORDER BY position").use { cursor ->
                val rows = buildList {
                    while (cursor.moveToNext()) add(Triple(cursor.getInt(0), cursor.getLong(1), cursor.getString(2)))
                    cursor.moveToFirst()
                    assertTrue(cursor.isNull(3))
                }
                // Found entries are looked up again for the feed's own id; one that was not found waits for its own retry.
                assertEquals(listOf(Triple(0, 0L, "A"), Triple(1, 0L, "B"), Triple(2, 5L, null)), rows)
            }
        }
    }

    @Test
    fun `v55 to v56 keeps playlists and adds empty smart playlists with a unique backup key`() {
        helper.createDatabase(DB_NAME, 55).use { db ->
            db.execSQL("INSERT INTO playlists (playlistId, name, updatedAt, backupKey, unknownSongs) VALUES (1, 'Running', 5, 'k1', 0)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 56, true).use { db ->
            db.query("SELECT name, backupKey FROM playlists WHERE playlistId = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Running", cursor.getString(0))
                assertEquals("k1", cursor.getString(1))
            }
            db.query("SELECT COUNT(*) FROM smart_playlists").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL("INSERT INTO smart_playlists (name, specJson, updatedAt, backupKey) VALUES ('Neu', '{}', 7, 's1')")
            db.query("SELECT smartPlaylistId, specJson FROM smart_playlists WHERE backupKey = 's1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
                assertEquals("{}", cursor.getString(1))
            }
            val duplicate = runCatching { db.execSQL("INSERT INTO smart_playlists (name, specJson, updatedAt, backupKey) VALUES ('Zwei', '{}', 8, 's1')") }
            assertTrue(duplicate.isFailure)
        }
    }

    @Test
    fun `v56 to v57 keeps audiobook servers and adds empty WebDAV book shares`() {
        helper.createDatabase(DB_NAME, 56).use { db ->
            db.execSQL(
                "INSERT INTO spoken_servers (serverId, name, baseUrl, syncGeneration, lastFullSyncAt) " +
                    "VALUES ('abs1', 'ABS', 'https://abs.example/', 3, 1700000000000)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 57, true).use { db ->
            db.query("SELECT name, lastFullSyncAt FROM spoken_servers WHERE serverId = 'abs1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("ABS", cursor.getString(0))
                assertEquals(1700000000000L, cursor.getLong(1))
            }
            db.query("SELECT COUNT(*) FROM webdav_book_servers").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL(
                "INSERT INTO webdav_book_servers (serverId, name, baseUrl, username, enabled, lastFullSyncAt) " +
                    "VALUES ('dav:1', 'NAS', 'https://nas.example/books/', 'u', 1, 0)",
            )
            db.query("SELECT name, username FROM webdav_book_servers WHERE serverId = 'dav:1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("NAS", cursor.getString(0))
                assertEquals("u", cursor.getString(1))
            }
        }
    }

    @Test
    fun `v57 to v58 marks nothing as explicit and has every feed read fully once`() {
        helper.createDatabase(DB_NAME, 57).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload, " +
                    "etag, lastModified) VALUES ('f', 'https://example.org/feed', 'Feed', '', '', 1, 3, 0, 'e1', 'yesterday')",
            )
            db.execSQL(
                "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                    "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                    "VALUES (7, 'f', 'EPISODE', 'guid-7', 'Episode', 'episode', '', '', '', '', 60000, 0, 1, 1, 2)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 58, true).use { db ->
            db.query("SELECT title, explicit, etag, lastModified FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Feed", cursor.getString(0))
                assertEquals(0, cursor.getInt(1))
                // Without validators an unchanged feed is read fully once, so its marks arrive.
                assertTrue(cursor.isNull(2))
                assertTrue(cursor.isNull(3))
            }
            db.query("SELECT title, explicit FROM books WHERE bookId = 7").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Episode", cursor.getString(0))
                assertEquals(0, cursor.getInt(1))
            }
        }
    }

    @Test
    fun `v58 to v59 keeps the subscriptions with the feed's title`() {
        helper.createDatabase(DB_NAME, 58).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload, " +
                    "etag, lastModified) VALUES ('f', 'https://example.org/feed', 'Feed', '', '', 1, 3, 0, 'e1', 'yesterday')",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 59, true).use { db ->
            db.query("SELECT title, customTitle, feedTitle, etag FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Feed", cursor.getString(0))
                assertTrue(cursor.isNull(1))
                assertTrue(cursor.isNull(2))
                // Nothing to read again: no own title exists yet.
                assertEquals("e1", cursor.getString(3))
            }
        }
    }

    @Test
    fun `v59 to v60 keeps the subscriptions without tags`() {
        helper.createDatabase(DB_NAME, 59).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload, " +
                    "etag, customTitle) VALUES ('f', 'https://example.org/feed', 'Feed', '', '', 1, 3, 1, 'e1', 'Mine')",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 60, true).use { db ->
            db.query("SELECT title, customTitle, autoDownload, etag, tags FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Feed", cursor.getString(0))
                assertEquals("Mine", cursor.getString(1))
                assertEquals(1, cursor.getInt(2))
                assertEquals("e1", cursor.getString(3))
                assertEquals("", cursor.getString(4))
            }
        }
    }

    @Test
    fun `v60 to v61 keeps the subscriptions, without a public feed until the next sync`() {
        helper.createDatabase(DB_NAME, 60).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload, " +
                    "etag, tags) VALUES ('f', 'ardsounds:urn:ard:show:abc', 'Show', '', '', 1, 3, 1, 'e1', 'Kids')",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 61, true).use { db ->
            db.query("SELECT url, title, etag, tags, publicFeedUrl FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("ardsounds:urn:ard:show:abc", cursor.getString(0))
                assertEquals("Show", cursor.getString(1))
                assertEquals("e1", cursor.getString(2))
                assertEquals("Kids", cursor.getString(3))
                assertTrue(cursor.isNull(4))
            }
        }
    }

    @Test
    fun `v61 to v62 keeps the listening history as this device's own`() {
        helper.createDatabase(DB_NAME, 61).use { db ->
            db.execSQL(
                "INSERT INTO albums (albumId, title, sortTitle, normTitle, albumArtistDisplay, normAlbumArtist, isCompilation) " +
                    "VALUES (1, 'Album', 'album', 'album', 'Band', 'band', 0)",
            )
            db.execSQL(
                "INSERT INTO songs (songId, albumId, title, normTitle, artistDisplay, discNumber, trackNumber, durationMs, isFavorite, favoriteChangedAt, dateAdded) " +
                    "VALUES (1, 1, 'Song', 'song', 'Band', 1, 1, 1000, 0, 0, 0)",
            )
            db.execSQL("INSERT INTO play_events (id, songId, playedAt, listenedMs) VALUES (7, 1, 1000, 60000)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 62, true).use { db ->
            db.query("SELECT id, songId, playedAt, listenedMs, deviceId FROM play_events").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(7, cursor.getLong(0))
                assertEquals(1, cursor.getLong(1))
                assertEquals(1000, cursor.getLong(2))
                assertEquals(60000, cursor.getLong(3))
                assertTrue(cursor.isNull(4))
                assertFalse(cursor.moveToNext())
            }
        }
    }

    @Test
    fun `v62 to v63 keeps smart playlists without keeping their songs, a stored choice goes with playlist and song`() {
        helper.createDatabase(DB_NAME, 62).use { db ->
            db.execSQL(
                "INSERT INTO albums (albumId, title, sortTitle, normTitle, albumArtistDisplay, normAlbumArtist, isCompilation) " +
                    "VALUES (1, 'Album', 'album', 'album', 'Band', 'band', 0)",
            )
            for (id in 1..2) {
                db.execSQL(
                    "INSERT INTO songs (songId, albumId, title, normTitle, artistDisplay, discNumber, trackNumber, durationMs, isFavorite, favoriteChangedAt, dateAdded) " +
                        "VALUES ($id, 1, 'Song $id', 'song $id', 'Band', 1, $id, 1000, 0, 0, 0)",
                )
            }
            db.execSQL("INSERT INTO smart_playlists (smartPlaylistId, name, specJson, updatedAt, backupKey) VALUES (3, 'Rock', '{}', 7, 's1')")
        }

        helper.runMigrationsAndValidate(DB_NAME, 63, true).use { db ->
            db.query("SELECT smartPlaylistId, name, specJson, updatedAt, backupKey, keepDownloaded, selectedAt FROM smart_playlists").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(3, cursor.getLong(0))
                assertEquals("Rock", cursor.getString(1))
                assertEquals("{}", cursor.getString(2))
                assertEquals(7, cursor.getLong(3))
                assertEquals("s1", cursor.getString(4))
                assertEquals(0, cursor.getInt(5))
                assertEquals(0, cursor.getLong(6))
                assertFalse(cursor.moveToNext())
            }
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL("INSERT INTO smart_playlist_selection (smartPlaylistId, songId, position) VALUES (3, 1, 0), (3, 2, 1)")
            db.execSQL("DELETE FROM songs WHERE songId = 1")
            db.query("SELECT songId FROM smart_playlist_selection").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(2, cursor.getLong(0))
                assertFalse(cursor.moveToNext())
            }
            db.execSQL("DELETE FROM smart_playlists WHERE smartPlaylistId = 3")
            db.query("SELECT COUNT(*) FROM smart_playlist_selection").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v63 to v64 keeps the subscriptions counting every episode as new`() {
        helper.createDatabase(DB_NAME, 63).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload, tags) " +
                    "VALUES ('f', 'https://example.org/feed', 'Feed', '', '', 1, 3, 0, 'Kids')",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 64, true).use { db ->
            db.query("SELECT title, tags, newFrom FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Feed", cursor.getString(0))
                assertEquals("Kids", cursor.getString(1))
                assertEquals(0, cursor.getLong(2))
            }
        }
    }

    @Test
    fun `v44 to v45 keeps the one genre of each song and has the servers synced again`() {
        helper.createDatabase(DB_NAME, 44).use { db ->
            db.execSQL(
                "INSERT INTO sources (sourceId, type, name, priority, syncGeneration, lastFullSyncAt) VALUES " +
                    "('nav', 'SUBSONIC', 'Navidrome', 2, 5, 1700000000000), ('local', 'LOCAL', 'Device', 1, 3, 1700000000000)",
            )
            db.execSQL(
                "INSERT INTO albums (albumId, title, sortTitle, normTitle, albumArtistDisplay, normAlbumArtist, isCompilation) " +
                    "VALUES (1, 'Album', 'Album', 'album', 'Band', 'band', 0)",
            )
            for ((id, genre) in listOf(1 to "'Österreichischer Pop '", 2 to "NULL", 3 to "' '")) {
                db.execSQL(
                    "INSERT INTO songs (songId, albumId, title, normTitle, artistDisplay, discNumber, trackNumber, durationMs, genre, " +
                        "isFavorite, favoriteChangedAt, dateAdded) VALUES ($id, 1, 'Song $id', 'song $id', 'Band', 1, $id, 1000, $genre, 0, 0, 0)",
                )
            }
            db.execSQL(
                "INSERT INTO song_sources (uid, songId, sourceId, remoteId, lastModified, seenInGeneration) VALUES " +
                    "('nav:1', 1, 'nav', '1', 42, 5), ('local:1', 1, 'local', '1', 43, 3)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 45, true).use { db ->
            db.query("SELECT songId, genre, genreKey, position FROM song_genres").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
                assertEquals("Österreichischer Pop", cursor.getString(1))
                // Like `Genre.key`, including umlauts (SQLite itself only lowercases A–Z).
                assertEquals("österreichischer pop", cursor.getString(2))
                assertEquals(0, cursor.getInt(3))
                assertFalse(cursor.moveToNext())
            }
            // The next full sync rewrites server songs, and it is due; local ones stay.
            db.query("SELECT uid, lastModified FROM song_sources ORDER BY uid").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(43, cursor.getInt(1))
                assertTrue(cursor.moveToNext())
                assertTrue(cursor.isNull(1))
            }
            db.query("SELECT sourceId, lastFullSyncAt FROM sources ORDER BY sourceId").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1700000000000, cursor.getLong(1))
                assertTrue(cursor.moveToNext())
                assertEquals(1, cursor.getLong(1))
            }
        }
    }

    @Test
    fun `v38 to v39 adds an empty author table`() {
        helper.createDatabase(DB_NAME, 38).close()

        helper.runMigrationsAndValidate(DB_NAME, 39, true).use { db ->
            db.execSQL("INSERT INTO spoken_authors (serverId, authorId, name, normName, description) VALUES ('abs', 'au1', 'A', 'a', NULL)")
            db.query("SELECT COUNT(*) FROM spoken_authors").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v37 to v38 puts the books into the one library of their server`() {
        helper.createDatabase(DB_NAME, 37).use { db ->
            db.execSQL(
                "INSERT INTO spoken_servers (serverId, name, baseUrl, libraryId, syncGeneration, lastFullSyncAt, enabled, openId) " +
                    "VALUES ('abs', 'ABS', 'https://abs.example', 'lib', 2, 5, 1, 0)",
            )
            for ((id, server) in listOf(3 to "abs", 4 to "local")) {
                db.execSQL(
                    "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                        "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                        "VALUES ($id, '$server', 'BOOK', 'li_$id', 'Book', 'book', 'A', '', '', '', 60000, 0, 1, 1, 2)",
                )
            }
        }

        helper.runMigrationsAndValidate(DB_NAME, 38, true).use { db ->
            db.query("SELECT bookId, libraryId FROM books ORDER BY bookId").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("lib", cursor.getString(1))
                assertTrue(cursor.moveToNext())
                assertTrue(cursor.isNull(1))
            }
            db.query("SELECT hiddenLibraries FROM spoken_servers").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("", cursor.getString(0))
            }
            db.query("SELECT COUNT(*) FROM spoken_libraries").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v36 to v37 keeps books without genres`() {
        helper.createDatabase(DB_NAME, 36).use { db ->
            db.execSQL(
                "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                    "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                    "VALUES (3, 'abs', 'BOOK', 'li_3', 'Book', 'book', 'A', '', '', '', 60000, 0, 1, 1, 2)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 37, true).use { db ->
            db.query("SELECT title, genres FROM books WHERE bookId = 3").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Book", cursor.getString(0))
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v35 to v36 keeps episodes without podcasting 2 0 details and reads feeds again`() {
        helper.createDatabase(DB_NAME, 35).use { db ->
            db.execSQL(
                "INSERT INTO podcast_feeds (feedId, url, title, author, description, lastRefreshAt, syncGeneration, autoDownload, etag) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'P', '', '', 5, 2, 0, 'x')",
            )
            db.execSQL(
                "INSERT INTO books (bookId, serverId, kind, remoteId, title, normTitle, author, narrator, series, description, durationMs, " +
                    "remoteUpdatedAt, addedAt, detailsLoaded, seenInGeneration) " +
                    "VALUES (7, 'f', 'EPISODE', 'guid-7', 'Episode', 'episode', '', '', '', '', 60000, 0, 1, 1, 2)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 36, true).use { db ->
            db.query("SELECT title, season, episodeType, transcriptUrl FROM books WHERE bookId = 7").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Episode", cursor.getString(0))
                assertTrue(cursor.isNull(1) && cursor.isNull(2) && cursor.isNull(3))
            }
            db.query("SELECT etag, podcastGuid, fundingUrl FROM podcast_feeds WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(cursor.isNull(0) && cursor.isNull(1) && cursor.isNull(2))
            }
            db.query("SELECT COUNT(*) FROM episode_persons").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    private companion object {
        const val DB_NAME = "migration-test"

        /** Schema of the releases 0.1.0-beta05 and beta06. */
        const val BETA_5_VERSION = 46
    }
}

/** `user.db`: auto-migrations v1 → v6 ([UserDatabase]); an old device's backup must remain readable on a new one. */
@RunWith(RobolectricTestRunner::class)
class UserMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), UserDatabase::class.java)

    @Test
    fun `v1 to v6 keeps servers and podcasts and adds the newer tables empty`() {
        helper.createDatabase(DB_NAME, 1).use { db ->
            db.execSQL(
                "INSERT INTO servers (sourceId, type, name, baseUrl, username, priority, enabled) " +
                    "VALUES ('nav', 'SUBSONIC', 'Navidrome', 'https://nav.example/', 'anna', 2, 1)",
            )
            db.execSQL(
                "INSERT INTO podcasts (feedId, url, title, author, autoDownload, newestFirst, continuous, notifyNew) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Logbook', '', 1, 0, 1, 1)",
            )
        }

        for (version in 2..6) helper.runMigrationsAndValidate(DB_NAME, version, true).close()
        helper.runMigrationsAndValidate(DB_NAME, 6, true).use { db ->
            db.query("SELECT name, baseUrl, username, priority FROM servers WHERE sourceId = 'nav'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Navidrome", cursor.getString(0))
                assertEquals("https://nav.example/", cursor.getString(1))
                assertEquals("anna", cursor.getString(2))
                assertEquals(2, cursor.getInt(3))
            }
            db.query("SELECT title, autoDownload FROM podcasts WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Logbook", cursor.getString(0))
                assertEquals(1, cursor.getInt(1))
            }
            for (table in listOf("book_progress", "playlists", "playlist_entries", "favorites", "play_events", "wear_selections")) {
                db.query("SELECT COUNT(*) FROM $table").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(table, 0, cursor.getInt(0))
                }
            }
        }
    }

    @Test
    fun `v5 to v6 drops the cast address and keeps the server`() {
        helper.createDatabase(DB_NAME, 5).use { db ->
            db.execSQL(
                "INSERT INTO servers (sourceId, type, name, baseUrl, username, priority, enabled, castBaseUrl) " +
                    "VALUES ('nav', 'SUBSONIC', 'Navidrome', 'https://nav.example/', 'anna', 0, 1, 'http://192.168.0.10:4533/')",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 6, true).use { db ->
            db.query("SELECT name, baseUrl FROM servers WHERE sourceId = 'nav'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Navidrome", cursor.getString(0))
                assertEquals("https://nav.example/", cursor.getString(1))
            }
        }
    }

    @Test
    fun `v7 to v8 keeps progress and adds empty episode downloads`() {
        helper.createDatabase(DB_NAME, 7).use { db ->
            db.execSQL(
                "INSERT INTO book_progress (serverId, remoteId, positionMs, durationMs, finished, speed, updatedAt, dirty) " +
                    "VALUES ('f', 'guid', 1000, 2000, 1, 1.0, 10, 0)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 8, true).use { db ->
            db.query("SELECT finished FROM book_progress WHERE serverId = 'f' AND remoteId = 'guid'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM episode_downloads").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v13 to v14 keeps progress and adds empty bookmarks`() {
        helper.createDatabase(DB_NAME, 13).use { db ->
            db.execSQL(
                "INSERT INTO book_progress (serverId, remoteId, positionMs, durationMs, finished, speed, updatedAt, dirty, hidden) " +
                    "VALUES ('abs', 'item', 1000, 2000, 0, NULL, 10, 1, 0)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 14, true).use { db ->
            db.query("SELECT positionMs, dirty FROM book_progress WHERE serverId = 'abs' AND remoteId = 'item'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1000, cursor.getInt(0))
                assertEquals(1, cursor.getInt(1))
            }
            db.query("SELECT COUNT(*) FROM bookmarks").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL(
                "INSERT INTO bookmarks (serverId, remoteId, positionMs, title, note, createdAt, updatedAt, remoteTime) " +
                    "VALUES ('abs', 'item', 30000, 'Chapter', '', 1, 1, NULL)",
            )
        }
    }

    @Test
    fun `v14 to v15 keeps podcasts with the default number of episodes`() {
        helper.createDatabase(DB_NAME, 14).use { db ->
            db.execSQL(
                "INSERT INTO podcasts (feedId, url, title, author, imageUrl, autoDownload, newestFirst, continuous, notifyNew) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Lage', '', NULL, 1, 0, 1, 1)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 15, true).use { db ->
            db.query("SELECT autoDownload, autoDownloadCount FROM podcasts WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v15 to v16 keeps podcasts and adds empty episode stars`() {
        helper.createDatabase(DB_NAME, 15).use { db ->
            db.execSQL(
                "INSERT INTO podcasts (feedId, url, title, author, imageUrl, autoDownload, newestFirst, continuous, notifyNew) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Lage', '', NULL, 1, 0, 1, 1)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 16, true).use { db ->
            db.query("SELECT title FROM podcasts WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Lage", cursor.getString(0))
            }
            db.query("SELECT COUNT(*) FROM episode_stars").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v16 to v17 keeps spoken servers with all libraries shown`() {
        helper.createDatabase(DB_NAME, 16).use { db ->
            db.execSQL("INSERT INTO spoken_servers (serverId, name, baseUrl, libraryId, enabled, openId) VALUES ('abs', 'ABS', 'https://abs.example', 'lib', 1, 0)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 17, true).use { db ->
            db.query("SELECT libraryId, hiddenLibraries FROM spoken_servers WHERE serverId = 'abs'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("lib", cursor.getString(0))
                assertEquals("", cursor.getString(1))
            }
        }
    }

    @Test
    fun `v17 to v18 keeps progress and adds empty ARD books`() {
        helper.createDatabase(DB_NAME, 17).use { db ->
            db.execSQL(
                "INSERT INTO book_progress (serverId, remoteId, positionMs, durationMs, finished, speed, updatedAt, dirty) " +
                    "VALUES ('ardsounds', 'group:x', 5000, 9000, 0, NULL, 10, 0)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 18, true).use { db ->
            db.query("SELECT positionMs FROM book_progress WHERE remoteId = 'group:x'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(5000, cursor.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM ard_books").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v18 to v19 keeps ARD books without saved parts`() {
        helper.createDatabase(DB_NAME, 18).use { db ->
            db.execSQL("INSERT INTO ard_books (remoteId, addedAt) VALUES ('group:x', 7)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 19, true).use { db ->
            db.query("SELECT addedAt, parts FROM ard_books WHERE remoteId = 'group:x'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(7, cursor.getInt(0))
                assertTrue(cursor.isNull(1))
            }
        }
    }

    @Test
    fun `v19 to v20 keeps music keys with an unknown album year`() {
        helper.createDatabase(DB_NAME, 19).use { db ->
            db.execSQL(
                "INSERT INTO favorites (song_albumArtist, song_album, song_disc, song_track, song_title, changedAt) " +
                    "VALUES ('element of crime', 'damals hinterm mond', 1, 2, 'kaffee', 5)",
            )
            db.execSQL("INSERT INTO collection_favorites (kind, artist, title, changedAt) VALUES ('ALBUM', 'element of crime', 'damals hinterm mond', 6)")
            db.execSQL(
                "INSERT INTO wear_selections (key, kind, albumArtist, album, playlistRef, addedAt) " +
                    "VALUES ('album:x', 'ALBUM', 'element of crime', 'damals hinterm mond', NULL, 7)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 20, true).use { db ->
            for (query in listOf(
                "SELECT song_year FROM favorites",
                "SELECT year FROM collection_favorites",
                "SELECT year FROM wear_selections",
            )) {
                db.query(query).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(0, cursor.getInt(0))
                }
            }
        }
    }

    @Test
    fun `a backup of beta 5 or beta 6 opens at the current version with its data`() {
        // Both releases have user.db 20; a phone updated from either, or a new one restoring their backup, goes through every step since.
        helper.createDatabase(DB_NAME, BETA_5_VERSION).use { db ->
            db.execSQL("INSERT INTO servers (sourceId, type, name, priority, enabled) VALUES ('nd', 'SUBSONIC', 'Navidrome', 0, 1)")
            db.execSQL(
                "INSERT INTO podcasts (feedId, url, title, author, imageUrl, autoDownload, newestFirst, continuous, notifyNew, autoDownloadCount) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Lage', '', NULL, 1, 0, 1, 1, 3)",
            )
            db.execSQL("INSERT INTO spoken_servers (serverId, name, baseUrl, enabled) VALUES ('abs', 'ABS', 'https://abs.example', 1)")
            db.execSQL("INSERT INTO episode_stars (serverId, remoteId, starredAt) VALUES ('f', 'guid-1', 9)")
        }

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.databaseBuilder(context, UserDatabase::class.java, DB_NAME).allowMainThreadQueries().build()
        try {
            runBlocking {
                val dao = database.userDataDao()
                assertEquals(listOf("nd"), dao.servers().map { it.sourceId })
                val podcast = dao.podcasts().single()
                assertEquals(3, podcast.autoDownloadCount)
                assertTrue(podcast.keepUpdated)
                assertEquals(listOf("abs"), dao.spokenServers().map { it.serverId })
                assertEquals(listOf(9L), dao.episodeStars().map { it.starredAt })
                assertTrue(dao.wearBooks().isEmpty())
                assertTrue(dao.downloadExclusions().isEmpty())
                assertTrue(dao.smartPlaylists().isEmpty())
            }
            assertEquals(UserDatabase.VERSION, database.openHelper.readableDatabase.version)
        } finally {
            database.close()
        }
    }

    @Test
    fun `v20 to v21 keeps podcasts up to date`() {
        helper.createDatabase(DB_NAME, 20).use { db ->
            db.execSQL(
                "INSERT INTO podcasts (feedId, url, title, author, imageUrl, autoDownload, newestFirst, continuous, notifyNew, autoDownloadCount) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Lage', '', NULL, 1, 0, 1, 1, 3)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 21, true).use { db ->
            db.query("SELECT title, autoDownloadCount, keepUpdated FROM podcasts WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Lage", cursor.getString(0))
                assertEquals(3, cursor.getInt(1))
                assertEquals(1, cursor.getInt(2))
            }
        }
    }

    @Test
    fun `v21 to v22 keeps starred episodes and adds empty watch books`() {
        helper.createDatabase(DB_NAME, 21).use { db ->
            db.execSQL("INSERT INTO episode_stars (serverId, remoteId, starredAt) VALUES ('f', 'guid-1', 9)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 22, true).use { db ->
            db.query("SELECT starredAt FROM episode_stars WHERE serverId = 'f' AND remoteId = 'guid-1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(9, cursor.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM wear_books").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v22 to v23 keeps the listening days and gives them a source`() {
        helper.createDatabase(DB_NAME, 22).use { db ->
            db.execSQL("INSERT INTO listening_days (day, kind, groupKey, listenedMs, savedMs) VALUES (20000, 'EPISODE', 'https://example.org/feed', 60000, 5000)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 23, true).use { db ->
            db.query("SELECT listenedMs, savedMs, source FROM listening_days WHERE day = 20000").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(60000, cursor.getInt(0))
                assertEquals(5000, cursor.getInt(1))
                assertEquals("app", cursor.getString(2))
            }
            db.execSQL(
                "INSERT INTO listening_days (day, kind, groupKey, listenedMs, savedMs, source) " +
                    "VALUES (20000, 'EPISODE', 'https://example.org/feed', 30000, 0, 'app@abc')",
            )
            db.query("SELECT COUNT(*) FROM listening_days").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(2, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v23 to v24 keeps favorites and adds empty download exclusions`() {
        helper.createDatabase(DB_NAME, 23).use { db ->
            db.execSQL(
                "INSERT INTO favorites (song_albumArtist, song_album, song_disc, song_track, song_title, song_year, changedAt) " +
                    "VALUES ('element of crime', 'damals hinterm mond', 1, 2, 'kaffee', 1991, 5)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 24, true).use { db ->
            db.query("SELECT song_title, song_year, changedAt FROM favorites").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("kaffee", cursor.getString(0))
                assertEquals(1991, cursor.getInt(1))
                assertEquals(5, cursor.getInt(2))
            }
            db.query("SELECT COUNT(*) FROM download_exclusions").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL(
                "INSERT INTO download_exclusions (song_albumArtist, song_album, song_disc, song_track, song_title, song_year, excludedAt) " +
                    "VALUES ('element of crime', 'damals hinterm mond', 1, 2, 'kaffee', 1991, 7)",
            )
            db.query("SELECT excludedAt FROM download_exclusions WHERE song_title = 'kaffee'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(7, cursor.getInt(0))
            }
        }
    }

    @Test
    fun `v24 to v25 keeps playlists and adds empty smart playlists`() {
        helper.createDatabase(DB_NAME, 24).use { db ->
            db.execSQL("INSERT INTO playlists (playlistKey, name, updatedAt) VALUES ('k1', 'Running', 5)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 25, true).use { db ->
            db.query("SELECT name, updatedAt FROM playlists WHERE playlistKey = 'k1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Running", cursor.getString(0))
                assertEquals(5, cursor.getInt(1))
            }
            db.query("SELECT COUNT(*) FROM smart_playlists").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL("INSERT INTO smart_playlists (playlistKey, name, specJson, updatedAt) VALUES ('s1', 'Neu', '{}', 7)")
            db.query("SELECT name, specJson FROM smart_playlists WHERE playlistKey = 's1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Neu", cursor.getString(0))
                assertEquals("{}", cursor.getString(1))
            }
        }
    }

    @Test
    fun `v25 to v26 keeps audiobook servers and adds empty WebDAV book shares`() {
        helper.createDatabase(DB_NAME, 25).use { db ->
            db.execSQL("INSERT INTO spoken_servers (serverId, name, baseUrl, enabled) VALUES ('abs1', 'ABS', 'https://abs.example/', 1)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 26, true).use { db ->
            db.query("SELECT name FROM spoken_servers WHERE serverId = 'abs1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("ABS", cursor.getString(0))
            }
            db.query("SELECT COUNT(*) FROM webdav_book_servers").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            db.execSQL(
                "INSERT INTO webdav_book_servers (serverId, name, baseUrl, username, enabled) VALUES ('dav:1', 'NAS', 'https://nas.example/books/', 'u', 1)",
            )
            db.query("SELECT baseUrl FROM webdav_book_servers WHERE serverId = 'dav:1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("https://nas.example/books/", cursor.getString(0))
            }
        }
    }

    @Test
    fun `v26 to v27 keeps the podcasts with the feed's title`() {
        helper.createDatabase(DB_NAME, 26).use { db ->
            db.execSQL(
                "INSERT INTO podcasts (feedId, url, title, author, imageUrl, autoDownload, newestFirst, continuous, notifyNew) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Lage', '', NULL, 1, 0, 1, 1)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 27, true).use { db ->
            db.query("SELECT title, customTitle, autoDownload FROM podcasts WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Lage", cursor.getString(0))
                assertTrue(cursor.isNull(1))
                assertEquals(1, cursor.getInt(2))
            }
        }
    }

    @Test
    fun `v27 to v28 keeps the podcasts without tags`() {
        helper.createDatabase(DB_NAME, 27).use { db ->
            db.execSQL(
                "INSERT INTO podcasts (feedId, url, title, author, imageUrl, autoDownload, newestFirst, continuous, notifyNew, customTitle) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Lage', '', NULL, 1, 0, 1, 1, 'Mine')",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 28, true).use { db ->
            db.query("SELECT title, customTitle, autoDownload, tags FROM podcasts WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Lage", cursor.getString(0))
                assertEquals("Mine", cursor.getString(1))
                assertEquals(1, cursor.getInt(2))
                assertEquals("", cursor.getString(3))
            }
        }
    }

    @Test
    fun `v28 to v29 keeps the listening history without a device`() {
        helper.createDatabase(DB_NAME, 28).use { db ->
            db.execSQL(
                "INSERT INTO play_events (song_albumArtist, song_album, song_disc, song_track, song_title, song_year, playedAt, listenedMs) " +
                    "VALUES ('band', 'album', 1, 2, 'song', 2001, 1000, 60000)",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 29, true).use { db ->
            db.query("SELECT song_title, song_year, playedAt, listenedMs, deviceId FROM play_events").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("song", cursor.getString(0))
                assertEquals(2001, cursor.getInt(1))
                assertEquals(1000, cursor.getLong(2))
                assertEquals(60000, cursor.getLong(3))
                assertEquals("", cursor.getString(4))
            }
        }
    }

    @Test
    fun `v29 to v30 keeps smart playlists without keeping their songs downloaded`() {
        helper.createDatabase(DB_NAME, 29).use { db ->
            db.execSQL("INSERT INTO smart_playlists (playlistKey, name, specJson, updatedAt) VALUES ('s1', 'Rock', '{}', 7)")
        }

        helper.runMigrationsAndValidate(DB_NAME, 30, true).use { db ->
            db.query("SELECT playlistKey, name, specJson, updatedAt, keepDownloaded FROM smart_playlists").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("s1", cursor.getString(0))
                assertEquals("Rock", cursor.getString(1))
                assertEquals("{}", cursor.getString(2))
                assertEquals(7, cursor.getLong(3))
                assertEquals(0, cursor.getInt(4))
            }
        }
    }

    @Test
    fun `v30 to v31 keeps the podcasts counting every episode as new`() {
        helper.createDatabase(DB_NAME, 30).use { db ->
            db.execSQL(
                "INSERT INTO podcasts (feedId, url, title, author, imageUrl, autoDownload, newestFirst, continuous, notifyNew, tags) " +
                    "VALUES ('f', 'https://example.com/feed.xml', 'Lage', '', NULL, 1, 0, 1, 1, 'Kids')",
            )
        }

        helper.runMigrationsAndValidate(DB_NAME, 31, true).use { db ->
            db.query("SELECT title, tags, newFrom FROM podcasts WHERE feedId = 'f'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Lage", cursor.getString(0))
                assertEquals("Kids", cursor.getString(1))
                assertEquals(0, cursor.getLong(2))
            }
        }
    }

    private companion object {
        const val DB_NAME = "user-migration-test"

        /** `user.db` of the releases 0.1.0-beta05 and beta06. */
        const val BETA_5_VERSION = 20
    }
}
