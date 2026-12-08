package de.kleinabersmart.earloft.wear.ui

import de.kleinabersmart.earloft.wear.download.LocalNetwork
import org.junit.Assert.assertEquals
import org.junit.Test

/** The start screen asks for permissions only once the watch is set up, each once and only if needed (W3). */
class PermissionsToExplainTest {

    private val nothingGranted: (String) -> Boolean = { false }

    @Test
    fun `nothing is asked before the phone has set up the watch`() {
        assertEquals(emptyList<String>(), permissionsToExplain(setUp = false, homeNetworkNeeded = true, explained = emptySet(), granted = nothingGranted))
    }

    @Test
    fun `once set up both are asked when a server is at home`() {
        assertEquals(
            listOf(LocalNetwork.PERMISSION, NOTIFICATION_PERMISSION),
            permissionsToExplain(setUp = true, homeNetworkNeeded = true, explained = emptySet(), granted = nothingGranted),
        )
    }

    @Test
    fun `without a server at home only notifications are asked`() {
        assertEquals(
            listOf(NOTIFICATION_PERMISSION),
            permissionsToExplain(setUp = true, homeNetworkNeeded = false, explained = emptySet(), granted = nothingGranted),
        )
    }

    @Test
    fun `explained or granted permissions are not asked again`() {
        assertEquals(
            listOf(LocalNetwork.PERMISSION),
            permissionsToExplain(setUp = true, homeNetworkNeeded = true, explained = setOf(NOTIFICATION_PERMISSION), granted = nothingGranted),
        )
        assertEquals(
            emptyList<String>(),
            permissionsToExplain(setUp = true, homeNetworkNeeded = true, explained = emptySet(), granted = { true }),
        )
    }
}
