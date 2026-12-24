package app.fynlo.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface CorrectionCipher {
    fun seal(id: String, bytes: ByteArray): ByteArray
    fun open(id: String, bytes: ByteArray): ByteArray
}

// Keys never leave the device. Existing digest-protected files remain readable.
internal object DeviceCorrections : CorrectionCipher {
    private const val alias = "app.fynlo.correction.v1"
    private val codec = ProtectedPlan(::key)

    @Synchronized private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "This device no longer has the recovery key." }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    override fun seal(id: String, bytes: ByteArray) = codec.seal(id, bytes)
    override fun open(id: String, bytes: ByteArray) = codec.open(id, bytes)
}

internal class ProtectedPlan(private val key: (Boolean) -> SecretKey) : CorrectionCipher {
    private val algorithm = "AES/GCM/NoPadding"
    override fun seal(id: String, bytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(algorithm)
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(id.toByteArray())
        check(cipher.iv.size == 12)
        return cipher.iv + cipher.doFinal(bytes)
    }

    override fun open(id: String, bytes: ByteArray): ByteArray {
        require(bytes.size >= 28)
        val cipher = Cipher.getInstance(algorithm)
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(id.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }
}
