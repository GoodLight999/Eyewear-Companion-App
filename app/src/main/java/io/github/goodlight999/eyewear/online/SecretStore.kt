package io.github.goodlight999.eyewear.online

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API キーを端末の鍵（Android Keystore）で暗号化して保存する。
 * 暗号化の鍵は端末の外に出せないので、保存した文字列だけを持ち出しても読めない。
 * アプリのバックアップは切ってある（allowBackup=false）。
 */
class SecretStore(context: Context) {
    private val p = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    /** 保存してあり、しかも読めるか（端末の鍵が失われると、保存した文字列があっても読めない）。 */
    fun has(name: String): Boolean = get(name) != null

    fun get(name: String): String? {
        val stored = p.getString(name, null) ?: return null
        return runCatching {
            val raw = Base64.decode(stored, Base64.NO_WRAP)
            val iv = raw.copyOfRange(0, IV_BYTES)
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(c.doFinal(raw, IV_BYTES, raw.size - IV_BYTES), Charsets.UTF_8)
        }.getOrNull()
    }

    /** 保存する（空なら消す）。端末の鍵が使えなければ作り直して1回だけやり直し、それでもだめなら false。 */
    fun put(name: String, value: String?): Boolean {
        if (value.isNullOrBlank()) {
            p.edit().remove(name).apply()
            return true
        }
        fun encrypt(): String {
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.ENCRYPT_MODE, key())
            val ct = c.doFinal(value.toByteArray(Charsets.UTF_8))
            return Base64.encodeToString(c.iv + ct, Base64.NO_WRAP)
        }
        val enc = runCatching { encrypt() }.recoverCatching {
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
            encrypt()
        }.getOrNull() ?: return false
        p.edit().putString(name, enc).apply()
        return true
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    companion object {
        private const val ALIAS = "eyewear-api-keys"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
    }
}
