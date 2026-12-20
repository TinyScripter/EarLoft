package de.kleinabersmart.earloft.core.network.podcast.directory

import org.junit.Assert.assertEquals
import org.junit.Test

class DirectoryPodcastTest {

    @Test
    fun `feed keys ignore scheme, www and a trailing slash`() {
        assertEquals(feedKey("https://www.example.io/feed/mp3/"), feedKey("http://example.io/feed/mp3"))
        assertEquals("example.io:8080/feed?id=1", feedKey("https://Example.io:8080/feed/?id=1"))
    }

    @Test
    fun `results are interleaved and duplicates merged`() {
        val apple = listOf(hit("Both", "https://www.both.example/feed/", PodcastDirectory.APPLE), hit("A2", "https://a.example/2", PodcastDirectory.APPLE))
        val fyyd = listOf(
            hit("F1", "https://f.example/1", PodcastDirectory.FYYD),
            hit("Both (fyyd)", "http://both.example/feed", PodcastDirectory.FYYD, author = "Author", image = "https://img"),
            hit("F3", "https://f.example/3", PodcastDirectory.FYYD),
        )

        val merged = mergeDirectoryResults(listOf(apple, fyyd))

        assertEquals(listOf("Both", "F1", "A2", "F3"), merged.map { it.title })
        val both = merged[0]
        assertEquals(setOf(PodcastDirectory.APPLE, PodcastDirectory.FYYD), both.directories)
        assertEquals("Author", both.author)
        assertEquals("https://img", both.imageUrl)
        assertEquals("https://www.both.example/feed/", both.feedUrl)
    }

    @Test
    fun `a merged feed keeps the ard sounds alternative from any directory`() {
        val apple = listOf(hit("Talk", "https://www.fritz.de/talk.xml", PodcastDirectory.APPLE))
        val ard = listOf(hit("Talk", "https://fritz.de/talk.xml", PodcastDirectory.ARD_SOUNDS).copy(ardSoundsUrl = "ardsounds:urn:ard:show:5f"))

        val merged = mergeDirectoryResults(listOf(apple, ard)).single()

        assertEquals("ardsounds:urn:ard:show:5f", merged.ardSoundsUrl)
        assertEquals(setOf(PodcastDirectory.APPLE, PodcastDirectory.ARD_SOUNDS), merged.directories)
    }

    @Test
    fun `a merged feed keeps the podcast guid from podcast index, whichever directory came first`() {
        val apple = listOf(hit("Show", "https://show.example/feed", PodcastDirectory.APPLE))
        val index = listOf(hit("Show", "https://show.example/feed", PodcastDirectory.PODCAST_INDEX).copy(podcastGuid = "g-1"))

        assertEquals("g-1", mergeDirectoryResults(listOf(apple, index)).single().podcastGuid)
        assertEquals("guid:g-1", guidKey(" G-1 "))
    }

    @Test
    fun `title keys ignore case, punctuation and dashes`() {
        assertEquals("title:ard crime time der true crime podcast", titleKey("ARD Crime Time – Der True Crime Podcast"))
        assertEquals(titleKey("ARD Crime Time – Der True Crime Podcast"), titleKey(" ard crime time - der true-crime-podcast "))
        assertEquals("title:kein mucks der krimi podcast mit bastian pastewka", titleKey("Kein Mucks! – Der Krimi-Podcast mit Bastian Pastewka"))
        assertEquals("title:11km der tagesschau podcast", titleKey("11KM: der tagesschau-Podcast"))
    }

    private fun hit(title: String, url: String, directory: PodcastDirectory, author: String = "", image: String? = null) =
        DirectoryPodcast(title, author, url, image, setOf(directory))
}
