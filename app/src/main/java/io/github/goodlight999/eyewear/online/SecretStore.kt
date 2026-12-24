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

/** API キーの置き場。試験では暗号化しない置き場に差し替える。 */
interface KeyVault {
    fun get(name: String): String?
    fun has(name: String): Boolean = get(name) != null
    fun put(name: String, value: String?): SecretStore.PutResult
}

/**
 * API キーを端末の鍵（Android Keystore）で暗号化して保存する。
 * 暗号化の鍵は端末の外に出せないので、保存した文字列だけを持ち出しても読めない。
 * アプリのバックアップは切ってある（allowBackup=false）。
 */
class SecretStore(context: Context) : KeyVault {
    private val p = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    /** 保存してあり、しかも読めるか（端末の鍵が失われると、保存した文字列があっても読めない）。 */
    override fun has(name: String): Boolean = get(name) != null

    override fun get(name: String): String? = synchronized(LOCK) { read(name) }

    private fun read(name: String): String? {
        val stored = p.getString(name, null) ?: return null
        return runCatching {
            val raw = Base64.decode(stored, Base64.NO_WRAP)
            val iv = raw.copyOfRange(0, IV_BYTES)
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(c.doFinal(raw, IV_BYTES, raw.size - IV_BYTES), Charsets.UTF_8)
        }.getOrNull()
    }

    /** 保存の結果。 */
    enum class PutResult { OK, FAILED, KEY_RESET }

    /**
     * 保存する（空なら消す）。端末の鍵でうまく暗号化できなければ、まず同じ鍵でもう1回やり直す。
     * それでもだめで、しかも保存済みのほかのキーもどれも読めない（鍵が本当に壊れている）ときだけ、鍵を作り直して保存し、
     * 読めなくなった古いキーを消して [PutResult.KEY_RESET] を返す。ほかのキーが読めるうちは鍵を消さない。
     */
    // 鍵を作る・作り直すのが重ならないように、読み書きは1つずつ（アプリの中で SecretStore はいくつも作られる）
    override fun put(name: String, value: String?): PutResult = synchronized(LOCK) { write(name, value) }

    private fun write(name: String, value: String?): PutResult {
        if (value.isNullOrBlank()) {
            p.edit().remove(name).apply()
            return PutResult.OK
        }
        fun encrypt(): String {
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.ENCRYPT_MODE, key())
            val ct = c.doFinal(value.toByteArray(Charsets.UTF_8))
            return Base64.encodeToString(c.iv + ct, Base64.NO_WRAP)
        }
        runCatching { encrypt() }.recoverCatching { encrypt() }.getOrNull()?.let {
            p.edit().putString(name, it).apply()
            return PutResult.OK
        }
        val others = p.all.keys.filter { it != name }
        if (others.any { read(it) != null }) return PutResult.FAILED
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
        val enc = runCatching { encrypt() }.getOrNull() ?: return PutResult.FAILED
        p.edit().apply { others.forEach { remove(it) } }.putString(name, enc).apply()
        return if (others.isEmpty()) PutResult.OK else PutResult.KEY_RESET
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
        private val LOCK = Any()
        private const val ALIAS = "eyewear-api-keys"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
    }
}
