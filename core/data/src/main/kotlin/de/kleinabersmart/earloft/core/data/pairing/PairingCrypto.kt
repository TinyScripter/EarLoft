package de.kleinabersmart.earloft.core.data.pairing

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A pairing package that can't be opened: not one, damaged, or for another pairing. */
class PairingPackageException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Encryption of the pairing package (concept 18.4a): ECDH on P-256 between a one-time key of the phone and the car's key from the
 * QR code, HKDF-SHA256 with the pairing ID as salt, AES-256-GCM with the ID as additional data. P-256 instead of X25519: the
 * platform has X25519 only from API 33 on. Sealed: `ELP1` | length and X.509 key of the phone | 12-byte nonce | ciphertext.
 */
object PairingCrypto {
    private val MAGIC = "ELP1".toByteArray()
    private val INFO = "EarLoft car pairing v1".toByteArray()
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val KEY_BYTES = 32
    private const val MAX_KEY_BYTES = 512

    fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    /** Encrypts [plain] for the car that shows [code]. */
    fun seal(plain: ByteArray, code: PairingCode, random: SecureRandom = SecureRandom()): ByteArray {
        val own = newKeyPair()
        val carKey = try {
            publicKey(code.publicKey)
        } catch (e: GeneralSecurityException) {
            throw PairingPackageException("Not a key", e)
        }
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = cipher(Cipher.ENCRYPT_MODE, key(own, carKey, code.id), nonce, code.id)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            write(MAGIC)
            writeShort(own.public.encoded.size)
            write(own.public.encoded)
            write(nonce)
            write(cipher.doFinal(plain))
        }
        return out.toByteArray()
    }

    /** Decrypts what [seal] made for [keyPair] and the pairing [id]. @throws PairingPackageException */
    fun open(sealed: ByteArray, keyPair: KeyPair, id: ByteArray): ByteArray = try {
        val input = DataInputStream(sealed.inputStream())
        val magic = ByteArray(MAGIC.size).also(input::readFully)
        if (!magic.contentEquals(MAGIC)) throw PairingPackageException("Not a pairing package")
        val keyLength = input.readUnsignedShort()
        if (keyLength !in 1..MAX_KEY_BYTES) throw PairingPackageException("Bad key length")
        val phoneKey = publicKey(ByteArray(keyLength).also(input::readFully))
        val nonce = ByteArray(NONCE_BYTES).also(input::readFully)
        val ciphertext = input.readBytes()
        cipher(Cipher.DECRYPT_MODE, key(keyPair, phoneKey, id), nonce, id).doFinal(ciphertext)
    } catch (e: GeneralSecurityException) {
        // Wrong key or ID, or changed on the way (GCM tag).
        throw PairingPackageException("Not for this pairing", e)
    } catch (e: IOException) {
        if (e is PairingPackageException) throw e
        throw PairingPackageException("Truncated", e)
    }

    private fun publicKey(encoded: ByteArray): PublicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))

    private fun key(own: KeyPair, other: PublicKey, id: ByteArray): ByteArray {
        val shared = KeyAgreement.getInstance("ECDH").run {
            init(own.private)
            doPhase(other, true)
            generateSecret()
        }
        return hkdf(shared, salt = id, info = INFO, length = KEY_BYTES)
    }

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(aad)
        }

    /** HKDF-SHA256 (RFC 5869) for at most one block. */
    internal fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length <= 32)
        val prk = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(salt, "HmacSHA256"))
            doFinal(ikm)
        }
        return Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(prk, "HmacSHA256"))
            update(info)
            update(1)
            doFinal()
        }.copyOf(length)
    }
}
