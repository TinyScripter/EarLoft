package de.kleinabersmart.earloft.core.data.smart

import de.kleinabersmart.earloft.core.database.entity.SourceEntity
import de.kleinabersmart.earloft.core.model.SourceType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerReachabilityTest {
    private var time = 0L
    private val answering = mutableSetOf("nav")
    private val probed = mutableListOf<String>()

    private val reachability = object : ServerReachability({ time }) {
        override suspend fun probe(server: SourceEntity): Boolean {
            synchronized(probed) { probed += server.sourceId }
            return server.sourceId in answering
        }
    }

    private val servers = listOf(
        SourceEntity(sourceId = "nav", type = SourceType.SUBSONIC, name = "Music", baseUrl = "https://music.example.com/"),
        SourceEntity(sourceId = "lan", type = SourceType.JELLYFIN, name = "Home", baseUrl = "http://192.168.0.10:8096/"),
    )

    @Test
    fun `an answer is reused on the same network for a short while`() = runBlocking {
        assertEquals(setOf("nav"), reachability.answers(servers, network = 1))
        time += ServerReachability.MAX_AGE_MS - 1
        answering += "lan"
        assertEquals(setOf("nav"), reachability.answers(servers, network = 1))
        assertEquals(listOf("lan", "nav"), probed.sorted())
    }

    @Test
    fun `another network probes again`() = runBlocking {
        reachability.answers(servers, network = 1)
        answering += "lan"
        // Home Wi-Fi to mobile data: the LAN server's old answer must not carry over, nor a timeout from the road back home.
        assertEquals(setOf("nav", "lan"), reachability.answers(servers, network = 2))
        assertEquals(4, probed.size)
    }

    @Test
    fun `an old answer is probed again`() = runBlocking {
        reachability.answers(servers, network = 1)
        time += ServerReachability.MAX_AGE_MS
        answering.clear()
        assertEquals(emptySet<String>(), reachability.answers(servers, network = 1))
        assertEquals(4, probed.size)
    }
}
