package de.kleinabersmart.earloft.automotive.testing

import dagger.Binds
import dagger.Module
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.data.security.SecretStoreModule
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Secrets in memory: Robolectric has no Android Keystore, the real store would throw on every write. */
@Singleton
class MemorySecretStore @Inject constructor() : SecretStore {
    private val values = ConcurrentHashMap<String, String>()

    /** Thrown by every write while set. */
    @Volatile
    var failure: RuntimeException? = null

    override suspend fun get(key: String): String? = values[key]

    override suspend fun put(key: String, value: String) {
        failure?.let { throw it }
        values[key] = value
    }

    override suspend fun remove(key: String) {
        values.remove(key)
    }
}

/** Replaces the Keystore with [MemorySecretStore] in the test graph. */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [SecretStoreModule::class])
interface MemorySecretStoreModule {
    @Binds
    fun bindSecretStore(store: MemorySecretStore): SecretStore
}
