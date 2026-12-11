package de.kleinabersmart.earloft.core.datasource.local

/**
 * What a book says about itself, from wherever it lies (the device's "Audiobooks" folder, a WebDAV share, `datasource_webdav_plex.md`
 * 5.3). Precedence as with Audiobookshelf, the first one present in each case: `metadata.opf` before `desc.txt` or `reader.txt`
 * before the tags before the folder names.
 */
internal object BookDetailsRanking {

    /**
     * [tags] and [composer] are those of the book's first file, [opf], [description] and [reader] the texts of its companion files
     * (`null` if there are none or they couldn't be read).
     */
    fun details(
        book: LocalBookFiles,
        tracks: List<LocalBookTrack>,
        chapters: List<LocalBookChapter>,
        tags: SpokenTags?,
        composer: String?,
        opf: String?,
        description: String?,
        reader: String?,
        coverUri: String?,
    ): LocalBookDetails {
        val folder = FolderMetadata.parse(book.key)
        val opfMetadata = opf?.let(OpfMetadata::parse)
        val descriptionText = description?.trim()?.ifEmpty { null }
        // One narrator per line or separated by commas.
        val readers = reader?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.joinToString(", ")?.ifEmpty { null }
        val tagSeries = tags?.series?.let { name -> tags.seriesPart?.let { "$name #$it" } ?: name }
        return LocalBookDetails(
            title = opfMetadata?.title ?: LocalBookLayout.bookTitle(book, folder.title),
            author = opfMetadata?.authors?.joinToString(", ")?.ifEmpty { null } ?: LocalBookLayout.bookAuthor(book).ifEmpty { folder.author.orEmpty() },
            narrator = opfMetadata?.narrators?.joinToString(", ")?.ifEmpty { null } ?: readers ?: composer?.trim()?.ifEmpty { null }
                ?: folder.narrator.orEmpty(),
            durationMs = tracks.sumOf { it.durationMs },
            tracks = tracks,
            chapters = chapters,
            subtitle = opfMetadata?.subtitle ?: tags?.subtitle,
            year = opfMetadata?.year ?: tags?.year ?: folder.year,
            description = opfMetadata?.description ?: descriptionText ?: tags?.description,
            series = opfMetadata?.seriesEntry ?: tagSeries ?: folder.seriesEntry,
            publisher = opfMetadata?.publisher,
            language = opfMetadata?.language,
            isbn = opfMetadata?.isbn,
            genres = opfMetadata?.genres.orEmpty(),
            coverUri = coverUri,
        )
    }

    /**
     * Chapters of a file as a position in the book. Embedded MP4 chapters ([marks], m4b) take precedence; a single file uses its
     * ID3 chapters ([id3]); otherwise, for a book made of several files, each file is a chapter, and a single file without chapters
     * has none.
     */
    fun chaptersOf(
        file: AudioFileRow,
        marks: List<Mp4ChapterMark>,
        offsetMs: Long,
        multiFile: Boolean,
        id3: List<LocalBookChapter>,
    ): List<LocalBookChapter> {
        if (marks.isNotEmpty()) return marks.toChapters(file.durationMs, offsetMs)
        if (!multiFile) return id3
        return listOf(LocalBookChapter(LocalBookLayout.chapterTitle(file.title, file.fileName), offsetMs, offsetMs + file.durationMs))
    }

    /** Text of a companion file: UTF-8, otherwise (Windows editors) Windows-1252. */
    fun decodeText(bytes: ByteArray): String {
        val utf8 = String(bytes, Charsets.UTF_8)
        return (if ('\uFFFD' in utf8) String(bytes, charset("windows-1252")) else utf8).removePrefix("\uFEFF")
    }
}
