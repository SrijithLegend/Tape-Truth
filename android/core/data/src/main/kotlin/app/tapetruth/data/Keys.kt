package app.tapetruth.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

private const val KEYSTORE = "AndroidKeyStore"

/** Device signing key (spec §8): EC P-256 in Android Keystore, never leaves the device. */
@Singleton
class DeviceSigner @Inject constructor() {
    private val alias = "tapetruth-device"
    private val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun key(): PrivateKey {
        (ks.getKey(alias, null) as? PrivateKey)?.let { return it }
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).apply {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build())
        }.generateKeyPair()
        return ks.getKey(alias, null) as PrivateKey
    }

    /** SHA256withECDSA, DER — what the backend verifies. */
    fun sign(data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run { initSign(key()); update(data); sign() }

    fun publicKeyPem(): String {
        key()
        val der = ks.getCertificate(alias).publicKey.encoded
        return "-----BEGIN PUBLIC KEY-----\n" + Base64.encodeToString(der, Base64.DEFAULT) + "-----END PUBLIC KEY-----\n"
    }
}

/** Random SQLCipher passphrase, stored wrapped by a Keystore AES key (spec §11). */
@Singleton
class DbKey @Inject constructor(@ApplicationContext private val ctx: Context) {
    private val alias = "tapetruth-db"

    private fun aes(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    fun passphrase(): ByteArray {
        val prefs = ctx.getSharedPreferences("dbkey", Context.MODE_PRIVATE)
        val stored = prefs.getString("wrapped", null)
        if (stored != null) {
            val (iv, ct) = stored.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
            return Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, aes(), GCMParameterSpec(128, iv)); doFinal(ct) }
        }
        val pass = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, aes()) }
        val ct = c.doFinal(pass)
        prefs.edit().putString("wrapped", Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)).apply()
        return pass
    }
}
