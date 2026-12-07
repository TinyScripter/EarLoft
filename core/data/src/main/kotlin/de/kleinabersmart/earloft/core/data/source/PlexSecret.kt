package de.kleinabersmart.earloft.core.data.source

/**
 * What is stored for a Plex server in the [de.kleinabersmart.earloft.core.data.security.SecretStore] (under
 * [DataSourceRegistry.passwordKey]): the server's machine ID (playlist entries name it) and its access token (concept 16). For an
 * own server the token is the account's token, so it also serves plex.tv (choosing another address later).
 */
data class PlexSecret(val machineId: String, val token: String) {
    override fun toString() = "PlexSecret($machineId)"

    fun encode(): String = "$machineId:$token"

    companion object {
        /** The machine ID is hexadecimal and never contains the separator. */
        fun decode(value: String): PlexSecret? {
            val parts = value.split(':', limit = 2)
            if (parts.size != 2 || parts.any { it.isBlank() }) return null
            return PlexSecret(parts[0], parts[1])
        }
    }
}
