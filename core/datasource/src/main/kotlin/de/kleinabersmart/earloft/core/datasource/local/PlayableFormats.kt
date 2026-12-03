package de.kleinabersmart.earloft.core.datasource.local

/**
 * Formats that MediaStore lists but the player can't read: Media3 has no extractor for them and the app ships no decoder
 * extension. Such a file would be a song, book or episode that stops playback with a source error, so the scans leave it
 * out (review6 9.23). A list of what fails rather than of what works: an unknown or missing type is kept, the player may know it.
 */
internal object PlayableFormats {

    private val UNPLAYABLE = setOf(
        "audio/aiff", "audio/x-aiff", "audio/x-aifc",
        "audio/x-ms-wma", "audio/x-ms-wax",
        "audio/ape", "audio/x-ape", "audio/x-monkeys-audio",
        "audio/x-musepack", "audio/musepack",
        "audio/x-wavpack", "audio/wavpack",
        "audio/x-dsf", "audio/dsf", "audio/x-dff", "audio/dff",
        "audio/midi", "audio/x-midi", "audio/mid", "audio/sp-midi",
        "audio/x-pn-realaudio", "audio/vnd.rn-realaudio", "audio/x-realaudio",
    )

    fun isPlayable(mimeType: String?): Boolean =
        mimeType?.substringBefore(';')?.trim()?.lowercase() !in UNPLAYABLE
}
