package de.kleinabersmart.earloft.core.download

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var storage: BookStorage

    @Before
    fun setUp() {
        storage = BookStorage(tempFolder.newFolder("books"))
    }

    @Test
    fun `the usual name is kept while no other file of the book holds it`() {
        val file = storage.freeFileFor(7, 0, "audio/mpeg", taken = listOf(storage.fileFor(7, 1, "audio/mpeg").absolutePath))
        assertEquals(storage.fileFor(7, 0, "audio/mpeg"), file)
    }

    @Test
    fun `a name another file of the book still holds is not reused`() {
        // File A was index 0 and moved to index 1 on the server, its path stayed; the new file at index 0 is now downloading.
        val loadedA = storage.fileFor(7, 0, "audio/mpeg").absolutePath
        val loadedB = storage.fileFor(7, 1, "audio/mpeg").absolutePath
        val file = storage.freeFileFor(7, 0, "audio/mpeg", taken = listOf(loadedA, loadedB))
        assertEquals("book-7-0-2.mp3", file.name)

        val third = storage.freeFileFor(7, 0, "audio/mpeg", taken = listOf(loadedA, file.absolutePath))
        assertEquals("book-7-0-3.mp3", third.name)
    }

    @Test
    fun `partial bytes count only the book's partial files`() {
        storage.ensureDirectory()
        storage.partFileFor(7, 0).writeBytes(ByteArray(300))
        storage.phonePartFileFor(7, 1).writeBytes(ByteArray(20))
        storage.metaFileFor(7, 0).writeBytes(ByteArray(5))
        storage.phoneLengthFileFor(7, 1).writeBytes(ByteArray(5))
        storage.fileFor(7, 2, "audio/mpeg").writeBytes(ByteArray(1000))
        storage.partFileFor(70, 0).writeBytes(ByteArray(4000))

        assertEquals(320L, storage.partBytes(7))
    }
}
