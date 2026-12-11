package de.kleinabersmart.earloft.core.download

import android.annotation.SuppressLint
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import de.kleinabersmart.earloft.core.database.entity.DownloadEntity
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Storage for downloaded files. They live in `noBackupFilesDir` and are therefore neither
 * backed up nor copied by device transfer (concept 10, security).
 */
// `usableSpace` only as the default for tests and for [freeBytes] (shown free space); what a download may use goes through
// `systemAllocatableBytes` (`getAllocatableBytes`, review H7). Suppressed so that real cases stand out (review2 J100).
@SuppressLint("UsableSpace")
@Singleton
class DownloadStorage internal constructor(
    val directory: File,
    private val allocatable: (File) -> Long = { it.usableSpace },
) {

    @Inject
    constructor(@ApplicationContext context: Context) :
        this(File(context.noBackupFilesDir, "downloads"), { directory -> systemAllocatableBytes(context, directory) })

    fun fileFor(sourceUid: String, mimeType: String?): File =
        File(directory, "${safeName(sourceUid)}.${extensionFor(mimeType)}")

    /** Target during the download; only renamed after a complete download. */
    fun partFileFor(sourceUid: String): File = File(directory, "${safeName(sourceUid)}$PART_SUFFIX")

    /**
     * Partial file of a transfer from the phone (watch, Wear concept 8.4). Separate from [partFileFor] because the server may
     * send a different version (Opus); it stays after an interruption so the next attempt can continue.
     */
    fun phonePartFileFor(sourceUid: String): File = phoneFile(sourceUid, PHONE_PART_SUFFIX)

    /** Total length of the file according to the phone, for [phonePartFileFor]. */
    fun phoneLengthFileFor(sourceUid: String): File = phoneFile(sourceUid, PHONE_LENGTH_SUFFIX)

    /**
     * Up to 1.0.0 every ID kept its plain name ([legacyName]); the watch's songs from the phone (`phone:local:39`) and paths now
     * have another one. A transfer the update interrupted is taken over under the new name instead of starting again; [deleteOrphans]
     * asks for these files of every unfinished download first, so it never sees the old name.
     */
    private fun phoneFile(sourceUid: String, suffix: String): File {
        val file = File(directory, safeName(sourceUid) + suffix)
        val legacy = File(directory, legacyName(sourceUid) + suffix)
        if (legacy.name != file.name && !file.exists() && legacy.isFile) legacy.renameTo(file)
        return file
    }

    fun ensureDirectory(): File = directory.apply { mkdirs() }

    fun freeBytes(): Long = ensureDirectory().usableSpace

    /** What a new download may use; see [systemAllocatableBytes]. */
    fun allocatableBytes(): Long = allocatable(ensureDirectory())

    fun delete(download: DownloadEntity) {
        download.filePath?.let { File(it).delete() }
        partFileFor(download.sourceUid).delete()
        phonePartFileFor(download.sourceUid).delete()
        phoneLengthFileFor(download.sourceUid).delete()
    }

    /**
     * Deletes files that no longer have an entry in `downloads`, and started transfers from the phone for
     * entries that have been finished in the meantime. Fresh files stay: the janitor runs after every sync alongside the
     * download worker, and a just-renamed file may not have its path in [downloads] yet. @return count.
     */
    fun deleteOrphans(downloads: List<DownloadEntity>, nowMs: Long = System.currentTimeMillis()): Int {
        val keep = downloads.flatMapTo(HashSet()) { download ->
            val uid = download.sourceUid
            val phoneParts = if (download.filePath == null) listOf(phonePartFileFor(uid).name, phoneLengthFileFor(uid).name) else emptyList()
            listOfNotNull(download.filePath?.let { File(it).name }, partFileFor(uid).name) + phoneParts
        }
        return directory.listFiles().orEmpty()
            .filter { it.isFile && it.name !in keep && nowMs - it.lastModified() > FRESH_FILE_MS }
            .count { it.delete() }
    }

    internal companion object {
        const val FRESH_FILE_MS = 60_000L
        const val PART_SUFFIX = ".part"
        const val PHONE_PART_SUFFIX = ".phone.part"
        const val PHONE_LENGTH_SUFFIX = ".phone.part.len"

        private val UNSAFE_CHARS = Regex("[^A-Za-z0-9._-]")

        /** Room for the extension and the suffixes within the file system's 255 bytes. */
        private const val MAX_PLAIN_NAME = 160
        private const val READABLE_PREFIX = 80
        private const val HASH_BYTES = 12

        /**
         * The file name of [sourceUid]. Server IDs keep their readable name (only the `:` between source and ID is replaced). Paths on
         * a file share (WebDAV) would lose characters that tell files apart (`Bär.mp3` and `Bör.mp3`) or exceed the file system's
         * limit: they get the beginning of the name and a hash of the whole ID.
         */
        fun safeName(sourceUid: String): String {
            val plain = sourceUid.replace(UNSAFE_CHARS, "_")
            if (UNSAFE_CHARS.findAll(sourceUid).count() <= 1 && plain.length <= MAX_PLAIN_NAME) return plain
            val hash = MessageDigest.getInstance("SHA-256").digest(sourceUid.toByteArray(Charsets.UTF_8))
                .take(HASH_BYTES).joinToString("") { "%02x".format(it) }
            return plain.take(READABLE_PREFIX) + "-" + hash
        }

        /** The file name of [sourceUid] up to 1.0.0. */
        private fun legacyName(sourceUid: String): String = sourceUid.replace(UNSAFE_CHARS, "_")

        fun extensionFor(mimeType: String?): String = when (mimeType?.lowercase()) {
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/ogg", "audio/vorbis" -> "ogg"
            "audio/opus" -> "opus"
            "audio/mp4", "audio/aac", "audio/x-m4a", "audio/m4a" -> "m4a"
            "audio/wav", "audio/x-wav" -> "wav"
            else -> "audio"
        }
    }
}
