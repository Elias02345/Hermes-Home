package dev.hermeshome.app.core

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keys live in the Android Keystore. Losing them means pairing again and enrolling voices again. */
object Vault {
    private const val AES = "hermes-home-data"
    private const val EC = "hermes-home-device"
    private val ks: KeyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private fun aes(): SecretKey = (ks.getKey(AES, null) as? SecretKey) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder(AES, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        generateKey()
    }

    @Synchronized fun sealBytes(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aes()) }
        return c.iv + c.doFinal(plain)
    }

    @Synchronized fun openBytes(sealed: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, aes(), GCMParameterSpec(128, sealed, 0, 12))
        return c.doFinal(sealed, 12, sealed.size - 12)
    }

    fun seal(s: String): String = Base64.encodeToString(sealBytes(s.toByteArray()), Base64.NO_WRAP)
    fun open(s: String): String = runCatching { String(openBytes(Base64.decode(s, Base64.NO_WRAP))) }.getOrDefault("")

    @Synchronized private fun ensureEc() {
        if (ks.containsAlias(EC)) return
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(EC, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build())
            generateKeyPair()
        }
    }

    fun publicKey(): String { ensureEc(); return Base64.encodeToString(ks.getCertificate(EC).publicKey.encoded, Base64.NO_WRAP) }

    fun sign(nonce: String): String {
        ensureEc()
        val s = Signature.getInstance("SHA256withECDSA").apply { initSign(ks.getKey(EC, null) as PrivateKey); update("home-display-v1|$nonce".toByteArray()) }
        return Base64.encodeToString(s.sign(), Base64.NO_WRAP)
    }
}
