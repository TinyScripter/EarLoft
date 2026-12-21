package de.kleinabersmart.earloft.core.data.devicesync

import de.kleinabersmart.earloft.core.database.entity.SyncRecordEntity

/**
 * What syncs between devices (`sync_konzept.md` 3). The name is stored in `sync_records.kind` and in sync files;
 * never rename an entry.
 */
enum class SyncKind {
    /** A subscription with its settings and the archive state; key: [SyncKeys.feedKey]. */
    FEED,

    /** Progress of an episode or of a book from ARD Sounds; key: [SyncKeys.item]. */
    PROGRESS,

    /** The own speed and effects of an Audiobookshelf book (the server keeps the position); key: [SyncKeys.item]. */
    BOOK_EFFECTS,

    /** A starred episode; key: [SyncKeys.item]. */
    STAR,

    /** A bookmark; key: [SyncKeys.bookmark]. */
    BOOKMARK,

    /** The lists of "Continue listening" and "Recently added"; one record, key [SyncKeys.QUEUE]. */
    QUEUE,

    /** A book from ARD Sounds in the library; key: its ID at ARD Sounds. */
    ARD_BOOK,

    /**
     * The listening time of one device in one podcast (`sync_konzept.md` 11); key: [SyncKeys.listening]. A sum, not a state: the
     * statistics add up the records of all devices. Listening only changes the device's own; resetting the statistics or a feed move
     * on one device changes the others' as well (tombstone, new address).
     */
    LISTENING,

    /**
     * The listening time of one device in the audiobooks of one source (2026-12-21): the books on the device, from ARD Sounds or
     * from one WebDAV share; key: [SyncKeys.listening] with [SyncKeys.bookStatsScope]. A sum like [LISTENING]. Not for
     * Audiobookshelf: its server counts the listening time of all devices itself. A kind of its own, so an older version ignores it
     * instead of taking it for a podcast.
     */
    BOOK_LISTENING,

    /**
     * The plays of music of one device in one month (2026-12-21); key: [SyncKeys.musicPlays], payload [MusicPlaysPayload]. Events,
     * not a state: a record only ever gains plays ([MusicPlays.union]), there is no removal. Every device passes on all it knows.
     */
    MUSIC_PLAYS,
    ;

    /**
     * Whether a state that is gone here was removed (a tombstone goes out). Progress and effects stay when their episode drops
     * out of the feed or their book is removed; that is not a decision to forget them.
     */
    val removedWhenAbsent: Boolean
        get() = this == FEED || this == STAR || this == BOOKMARK || this == ARD_BOOK || this == LISTENING || this == BOOK_LISTENING

    /**
     * Whether a state here outlasts a removal of another device passed over in the first exchange (`sync_konzept.md` D4, review6
     * X1). Only for what downloads, episodes and progress hang on: a subscription and a book from ARD Sounds. A star, a bookmark
     * or a listening share here that is older than the removal is a stale copy; the removal is the newer decision and wins with
     * the next exchange. Otherwise a device turning the sync on again would undo a reset of the statistics (review6 XN19).
     */
    val outlastsRemovals: Boolean get() = this == FEED || this == ARD_BOOK

    companion object {
        fun of(name: String): SyncKind? = entries.firstOrNull { it.name == name }
    }
}

/** A state by its cross-device key. */
data class SyncId(val kind: SyncKind, val key: String)

/** A record as a channel transfers it ([SyncRecordEntity] without the local bookkeeping). */
data class SyncRecord(
    val kind: SyncKind,
    val key: String,
    val changedAt: Long,
    val deleted: Boolean,
    val origin: String,
    val payload: String?,
) {
    val id: SyncId get() = SyncId(kind, key)
}

fun SyncRecordEntity.toRecord(): SyncRecord? =
    SyncKind.of(kind)?.let { SyncRecord(it, key, changedAt, deleted, origin, payload) }

val SyncRecordEntity.id: SyncId? get() = SyncKind.of(kind)?.let { SyncId(it, key) }

/** As a row of the ledger; the sequence number is assigned on writing. */
fun SyncRecord.toEntity(pending: Boolean = false, pendingSince: Long? = null) =
    SyncRecordEntity(kind.name, key, changedAt, deleted, origin, payload, seq = 0, pending = pending, pendingSince = pendingSince)
