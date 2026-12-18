package de.kleinabersmart.earloft.core.data.pairing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class PairingCryptoTest {

    private fun code(keyPair: java.security.KeyPair, id: ByteArray = ByteArray(PairingCode.ID_BYTES) { it.toByte() }) =
        PairingCode(id, keyPair.public.encoded, PairingCode.accountHash("Someone@Example.org"), "Car on emulator & more")

    @Test
    fun `what the phone seals for the code, the car opens`() {
        val car = PairingCrypto.newKeyPair()
        val code = code(car)
        val plain = "servers and secrets".toByteArray()
        val sealed = PairingCrypto.seal(plain, code)
        assertFalse(sealed.toList().windowed(plain.size).any { it == plain.toList() })
        assertArrayEquals(plain, PairingCrypto.open(sealed, car, code.id))
    }

    @Test
    fun `another key, another pairing or a changed byte can't be opened`() {
        val car = PairingCrypto.newKeyPair()
        val code = code(car)
        val sealed = PairingCrypto.seal(ByteArray(100) { 7 }, code)
        assertThrows(PairingPackageException::class.java) { PairingCrypto.open(sealed, PairingCrypto.newKeyPair(), code.id) }
        assertThrows(PairingPackageException::class.java) { PairingCrypto.open(sealed, car, ByteArray(PairingCode.ID_BYTES)) }
        val changed = sealed.copyOf().also { it[it.size - 5] = (it[it.size - 5] + 1).toByte() }
        assertThrows(PairingPackageException::class.java) { PairingCrypto.open(changed, car, code.id) }
        assertThrows(PairingPackageException::class.java) { PairingCrypto.open(sealed.copyOf(20), car, code.id) }
        assertThrows(PairingPackageException::class.java) { PairingCrypto.open("hello".toByteArray(), car, code.id) }
    }

    @Test
    fun `the code survives the QR text and rejects foreign ones`() {
        val car = PairingCrypto.newKeyPair()
        val id = ByteArray(PairingCode.ID_BYTES).also(SecureRandom()::nextBytes)
        val parsed = PairingCode.parse(code(car, id).toUri())
        assertNotNull(parsed)
        parsed!!
        assertArrayEquals(id, parsed.id)
        assertArrayEquals(car.public.encoded, parsed.publicKey)
        assertEquals("Car on emulator & more", parsed.deviceName)
        assertTrue(parsed.matchesAccount(" someone@example.org"))
        assertFalse(parsed.matchesAccount("other@example.org"))
        assertFalse(parsed.matchesAccount(null))

        assertNull(PairingCode.parse("https://example.org/?v=1"))
        assertNull(PairingCode.parse(code(car, id).toUri().replace("v=1", "v=2")))
        assertNull(PairingCode.parse(code(car, id).toUri().replace(Regex("id=[^&]+"), "id=abc")))
        assertNull(PairingCode.parse("earloft://pair?v=1&id=%%%"))
    }

    @Test
    fun `a car without known account matches any`() {
        val code = PairingCode(ByteArray(PairingCode.ID_BYTES), byteArrayOf(1), null, "")
        assertTrue(PairingCode.parse(code.toUri())!!.matchesAccount(null))
    }

    @Test
    fun `hkdf matches RFC 5869 test case 1`() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val info = ByteArray(10) { (0xf0 + it).toByte() }
        val okm = PairingCrypto.hkdf(ikm, salt, info, 32).joinToString("") { "%02x".format(it) }
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf", okm)
    }
}
