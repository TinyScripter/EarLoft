package de.kleinabersmart.earloft.core.playback.waveform

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * Computed waveforms as small files (1.6 KB) in the app's cache folder: Android may delete them, they are then computed again.
 * All calls access the disk.
 */
internal class WaveformStore(private val folder: () -> File, private val maxFiles: Int = MAX_FILES) {

    @Inject constructor(@ApplicationContext context: Context) : this({ File(context.cacheDir, "waveforms") })

    /** [key] identifies the audio; `null` if there is nothing (readable) for it. */
    fun read(key: String): Waveform? {
        val bytes = try {
            file(key).takeIf(File::isFile)?.readBytes()
        } catch (_: IOException) {
            null
        }
        if (bytes == null || bytes.size != FILE_BYTES || bytes[0] != VERSION) return null
        val values = ByteBuffer.wrap(bytes, 1, FILE_BYTES - 1)
        fun levels() = FloatArray(Waveform.SECTIONS) { (values.getShort().toInt() and 0xFFFF) / MAX_LEVEL }
        return Waveform(peaks = levels(), rms = levels())
    }

    /** Failures are only logged: the waveform is then computed again next time. */
    fun write(key: String, waveform: Waveform) {
        require(waveform.size == Waveform.SECTIONS) { "${waveform.size} sections" }
        val bytes = ByteBuffer.allocate(FILE_BYTES).put(VERSION)
        for (levels in listOf(waveform.peaks, waveform.rms)) {
            for (level in levels) bytes.putShort((level.coerceIn(0f, 1f) * MAX_LEVEL).roundToInt().toShort())
        }
        val target = file(key)
        val temporary = File(target.path + ".tmp")
        try {
            target.parentFile?.mkdirs()
            temporary.writeBytes(bytes.array())
            if (!temporary.renameTo(target)) throw IOException("Not renamed to $target")
            prune()
        } catch (e: IOException) {
            temporary.delete()
            Log.w(TAG, "Waveform not stored", e)
        }
    }

    /** Deletes the oldest files once there are too many, some more than necessary so it isn't due again right away. */
    private fun prune() {
        val files = folder().listFiles() ?: return
        if (files.size <= maxFiles) return
        val ages = files.associateWith(File::lastModified)
        files.sortedBy(ages::getValue).take(files.size - maxFiles * 3 / 4).forEach(File::delete)
    }

    private fun file(key: String): File =
        File(folder(), MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) })

    private companion object {
        const val TAG = "WaveformStore"

        /** To be raised if the calculation changes. */
        const val VERSION: Byte = 1
        const val MAX_LEVEL = 65_535f
        const val FILE_BYTES = 1 + 2 * Waveform.SECTIONS * Short.SIZE_BYTES
        const val MAX_FILES = 4_000
    }
}
