package de.kleinabersmart.earloft.core.data.source

/**
 * `serverCapabilities` of a Plex server (free JSON, concept 16): its machine ID, to recognize the same server under another address,
 * and whether the stored address is Plex' relay, which only passes transcoded streams (the original file gets 500, measured
 * 2026-12-07).
 */
object PlexCapabilities {
    private val MACHINE_ID = Regex("\"machineId\":\"([^\"]+)\"")
    private const val RELAY = "\"relay\":true"

    fun of(machineId: String, relay: Boolean = false): String =
        if (relay) "{\"machineId\":\"$machineId\",$RELAY}" else "{\"machineId\":\"$machineId\"}"

    fun machineId(capabilities: String?): String? = capabilities?.let { MACHINE_ID.find(it)?.groupValues?.get(1) }

    fun relay(capabilities: String?): Boolean = capabilities?.contains(RELAY) == true
}
