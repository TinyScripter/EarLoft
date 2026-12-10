package de.kleinabersmart.earloft.core.model

/** Origin of a physical song source. */
enum class SourceType(
    /** A configured music source on the network (streams, cast, watch mirror, sweep gap) – not a device. */
    val isServer: Boolean,
    /**
     * The source keeps user data of its own: favorites, plays and playlists are synced with it. Without it they live only in the
     * app (like music on the device), even if the source is a server ([isServer]) such as a plain file share.
     */
    val hasUserData: Boolean = isServer,
) {
    /** Music on the device (MediaStore). */
    LOCAL(isServer = false),

    /** Navidrome or another (Open)Subsonic server. */
    SUBSONIC(isServer = true),

    /** Jellyfin server (concept 14). */
    JELLYFIN(isServer = true),

    /** Emby server: the same implementation as Jellyfin with its own paths (concept 14). */
    EMBY(isServer = true),

    /** Plex Media Server, signed in via plex.tv or with a token (concept 16). */
    PLEX(isServer = true),

    /**
     * A folder on a WebDAV share (`datasource_webdav_plex.md` section 3): music files whose tags the app reads itself. A source on
     * the network, but without user data – favorites, plays and playlists stay in the app.
     */
    WEBDAV(isServer = true, hasUserData = false),

    /**
     * Only on the watch: the song lives solely on the paired phone and comes via the Data Layer
     * (Wear concept 7.1). There is no data source for it, only the finished download is playable.
     */
    PHONE(isServer = false),
}
