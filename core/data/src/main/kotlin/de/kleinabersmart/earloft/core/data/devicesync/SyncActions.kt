package de.kleinabersmart.earloft.core.data.devicesync

/** The feed of a subscription of another device is protected: it is subscribed here once the user has signed in to it. */
class FeedLoginRequiredException : Exception("The feed needs a login")

/**
 * What applying a synced state does beyond the database (network, files). Implemented where the downloads are
 * (`:core:download`); tests use a fake.
 */
interface SyncActions {
    /**
     * Subscribes to [url] without starting downloads, or turns an existing trial subscription into one. The ID of the subscription,
     * also if it existed (archived too); `null` if it can't be subscribed right now (no connection, no feed).
     * @throws FeedLoginRequiredException if the feed asks for a login, which only the user can enter.
     */
    suspend fun subscribe(url: String): String?

    /**
     * Moves the subscription [feedId] to [newUrl] as another device did (feed move or "Switch source"): same subscription, its
     * episodes keep progress and downloads. `false` if that isn't possible right now (no connection, no feed there, login needed);
     * nothing changed then.
     */
    suspend fun follow(feedId: String, newUrl: String): Boolean = false

    /** Ends the subscription along with its downloads. */
    suspend fun unsubscribe(feedId: String)

    /** The subscription was archived: its downloads go, as when archiving by hand. */
    suspend fun archived(feedId: String)

    /** The subscription was brought back from the archive: it syncs right away. */
    suspend fun reactivated(feedId: String)

    /**
     * Brings the book [key] from ARD Sounds into the library; its `bookId`, `null` if ARD Sounds doesn't list it or the books from ARD
     * Sounds are switched off here. @throws java.io.IOException without a connection.
     */
    suspend fun addArdBook(key: String, addedAt: Long): Long?

    /** Removes the book from ARD Sounds from the library. */
    suspend fun removeArdBook(bookId: Long)
}
