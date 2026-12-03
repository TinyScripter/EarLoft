package de.kleinabersmart.earloft.core.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import de.kleinabersmart.earloft.core.database.EarLoftDatabase

/**
 * Test seam for races with a write of another part of the app in between (a save of the player, a state of another device): once a
 * statement starting with [after] has run, the next statement starting with [before] first runs [write] directly on the database.
 * Room calls the query callback on the calling thread before each statement, so [write] lands exactly between the two.
 */
class RaceSeam {
    private var after: String? = null
    private var before: String? = null
    private var write: (SupportSQLiteDatabase.() -> Unit)? = null
    private var seen = false

    /** Whether [write] has run since the last [arm]. */
    var raced = false
        private set

    lateinit var db: EarLoftDatabase
        private set

    fun arm(after: String, before: String, write: SupportSQLiteDatabase.() -> Unit) {
        this.after = after
        this.before = before
        this.write = write
        seen = false
        raced = false
    }

    private fun onStatement(sql: String) {
        val write = write ?: return
        val trimmed = sql.trimStart()
        when {
            seen && before?.let(trimmed::startsWith) == true -> {
                this.write = null
                raced = true
                db.openHelper.writableDatabase.write()
            }
            after?.let(trimmed::startsWith) == true -> seen = true
        }
    }

    companion object {
        /** An in-memory database whose statements pass through the returned seam. */
        fun inMemory(context: Context): RaceSeam {
            val seam = RaceSeam()
            seam.db = Room.inMemoryDatabaseBuilder(context, EarLoftDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryCallback({ sql, _ -> seam.onStatement(sql) }, { it.run() })
                .build()
            return seam
        }
    }
}
