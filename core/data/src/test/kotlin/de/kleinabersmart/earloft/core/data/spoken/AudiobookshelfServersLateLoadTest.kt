package de.kleinabersmart.earloft.core.data.spoken

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.database.EarLoftDatabase
import de.kleinabersmart.earloft.core.database.entity.SpokenServerEntity
import de.kleinabersmart.earloft.core.network.audiobookshelf.AbsApi
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AudiobookshelfServersLateLoadTest {

    private class MemorySecrets : SecretStore {
        val values = HashMap<String, String>()
        override suspend fun get(key: String): String? = values[key]
        override suspend fun put(key: String, value: String) { values[key] = value }
        override suspend fun remove(key: String) { values.remove(key) }
    }

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), EarLoftDatabase::class.java)
        .allowMainThreadQueries().build()
    private val secrets = MemorySecrets()
    private val servers = testAudiobookshelfServers(db.bookDao(), secrets, AbsApi(OkHttpClient()))

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `a server restored after the registry was loaded can be used`() = runTest {
        // review6 X51: a refresh loads the registry before the restore into a new main database has inserted the server.
        assertEquals(emptyList<Any>(), servers.all())
        db.bookDao().upsertServer(SpokenServerEntity("abs", "ABS", "https://abs.example"))
        assertNull("without a key it stays unusable", servers.server("abs"))

        secrets.put(AbsSecrets.token("abs"), "key")

        assertEquals("abs", servers.server("abs")?.serverId)
        assertEquals(listOf("abs"), servers.all().map { it.serverId })
        assertEquals(listOf("abs"), servers.allIncludingDisabled().map { it.serverId })
    }
}
