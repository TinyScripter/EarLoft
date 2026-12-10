package de.kleinabersmart.earloft.testing

import dagger.Binds
import dagger.Module
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import de.kleinabersmart.earloft.core.data.security.SecretNotStoredException
import de.kleinabersmart.earloft.core.data.security.SecretStore
import de.kleinabersmart.earloft.core.data.security.SecretStoreModule
import java.security.KeyStoreException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Secrets in memory: Robolectric has no Android Keystore, the real store throws `KeyStoreException` on every write. A coroutine
 * that stores a password (adding a server) would end with it, silently under `viewModelScope`.
 */
@Singleton
class MemorySecretStore @Inject constructor() : SecretStore {
    private val values = ConcurrentHashMap<String, String>()

    /** Like a Keystore that refuses to encrypt. */
    @Volatile
    var refuseWrites = false

    override suspend fun get(key: String): String? = values[key]

    override suspend fun put(key: String, value: String) {
        if (refuseWrites) throw SecretNotStoredException(KeyStoreException("refused"))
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
