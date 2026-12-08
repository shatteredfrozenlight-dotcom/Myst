package myst.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * A small file in no-backup storage, encrypted with an AES-GCM key that lives in the Android Keystore
 * (non-exportable). Deleting the Keystore key makes every such file undecryptable at once.
 */
class KeystoreFile(private val context: Context, private val name: String) {
    private companion object {
        const val ALIAS = "myst_identity_wrap_v1"
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }

    private val file: File get() = File(context.noBackupFilesDir, name)

    /** Plaintext, or null if missing/corrupt/key invalidated. */
    fun read(): ByteArray? = try {
        val f = file
        if (!f.exists()) null else {
            val blob = f.readBytes()
            val ivLen = blob[0].toInt() and 0xFF
            if (blob.size < 1 + ivLen + 16) null else {
                val iv = blob.copyOfRange(1, 1 + ivLen)
                val ct = blob.copyOfRange(1 + ivLen, blob.size)
                val c = Cipher.getInstance(TRANSFORM)
                c.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
                c.doFinal(ct)
            }
        }
    } catch (_: Exception) { null }

    /** Throws on failure; callers decide whether to carry on in memory. */
    fun write(plain: ByteArray) {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, secretKey())
        val ct = c.doFinal(plain)
        val iv = c.iv
        val tmp = File(file.parentFile, "$name.tmp")
        tmp.writeBytes(byteArrayOf(iv.size.toByte()) + iv + ct)
        if (!tmp.renameTo(file)) { tmp.delete(); throw IllegalStateException("rename failed") }
    }

    fun delete() { try { file.delete() } catch (_: Exception) { } }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        gen.init(spec)
        return gen.generateKey()
    }

    /** Deletes the wrapping key (shared by every KeystoreFile). */
    fun destroyKey() { try { KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(ALIAS) } catch (_: Exception) { } }
}
