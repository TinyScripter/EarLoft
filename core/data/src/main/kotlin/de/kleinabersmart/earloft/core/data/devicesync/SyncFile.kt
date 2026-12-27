package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity
import kotlinx.serialization.Serializable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The file of one device in Google Drive (`sync_konzept.md` 4.2): everything it knows, gzip-compressed JSON. Each device writes only
 * its own file and reads the others. [enc] is reserved for encryption (E8); a file with it can't be read by this version.
 */
@Serializable
data class SyncFile(
    val format: Int = FORMAT,
    val deviceId: String,
    val deviceName: String = "",
    val writtenAt: Long = 0,
    val records: List<SyncFileRecord> = emptyList(),
    val enc: String? = null,
) {
    companion object {
        const val FORMAT = 1
    }
}

@Serializable
data class SyncFileRecord(
    val kind: String,
    val key: String,
    val changedAt: Long,
    val deleted: Boolean = false,
    val origin: String,
    val payload: String? = null,
)

/** The file was written by a newer version of the app (or encrypted); this one can't read it. */
class NewerSyncFileException(format: Int) : IOException("Sync file format $format")

object SyncFiles {

    fun of(records: List<SyncRecordEntity>): List<SyncFileRecord> =
        records.sortedWith(compareBy({ it.kind }, { it.key }))
            .map { SyncFileRecord(it.kind, it.key, it.changedAt, it.deleted, it.origin, it.payload) }

    /** A fingerprint of the records alone (not of the time of writing): unchanged → nothing to upload. */
    fun hash(records: List<SyncFileRecord>): String =
        hash(syncJson.encodeToString(kotlinx.serialization.builtins.ListSerializer(SyncFileRecord.serializer()), records))

    /** A fingerprint of a payload. */
    fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    fun encode(file: SyncFile): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(SyncFile.serializer().encode(file).toByteArray()) }
        return out.toByteArray()
    }

    /** @throws NewerSyncFileException for a newer format or an encrypted file; @throws IOException if damaged. */
    fun decode(bytes: ByteArray): SyncFile {
        val text = try {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { String(it.readBytes()) }
        } catch (e: IOException) {
            throw IOException("Sync file not readable", e)
        }
        val file = SyncFile.serializer().decodeOrNull(text) ?: throw IOException("Sync file not readable")
        if (file.format > SyncFile.FORMAT || file.enc != null) throw NewerSyncFileException(file.format)
        return file
    }

    /** As records of the ledger; kinds of a newer version are left out. */
    fun SyncFile.toRecords(): List<SyncRecord> =
        records.mapNotNull { r -> SyncKind.of(r.kind)?.let { SyncRecord(it, r.key, r.changedAt, r.deleted, r.origin, r.payload) } }
}
