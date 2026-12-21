package ru.letotam.ddterm.data

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Хранилище секретов: пароли и закрытые ключи, каждый зашифрован AES-GCM
 * ключом из Android Keystore. Ключ не покидает Keystore.
 *
 * Если на телефоне есть блокировка экрана, ключ требует подтверждения
 * (отпечаток или код) не старше [UNLOCK_SECONDS] — без него расшифровка
 * невозможна даже при доступе к файлам приложения.
 */
class Vault(context: Context) {
    private val file = File(context.filesDir, "vault.json")
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    fun put(id: String, value: ByteArray) {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(value)
        val blob = c.iv + ct
        val all = load()
        all.put(id, Base64.encodeToString(blob, Base64.NO_WRAP))
        save(all)
    }

    @Synchronized
    fun get(id: String): ByteArray? {
        val s = load().optString(id, "")
        if (s.isEmpty()) return null
        val blob = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, IV_LEN))
        return c.doFinal(blob, IV_LEN, blob.size - IV_LEN)
    }

    @Synchronized
    fun has(id: String): Boolean = load().has(id)

    @Synchronized
    fun remove(id: String) {
        val all = load()
        if (all.remove(id) != null) save(all)
    }

    /** Нужно ли сейчас подтверждение пользователя, чтобы читать секреты. */
    fun needsUnlock(): Boolean = try {
        Cipher.getInstance(TRANSFORM).init(Cipher.ENCRYPT_MODE, key())
        false
    } catch (_: UserNotAuthenticatedException) {
        true
    }

    private fun key(): SecretKey {
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val secure = keyguard.isDeviceSecure
        val spec = KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .apply {
                if (secure) {
                    setUserAuthenticationRequired(true)
                    if (Build.VERSION.SDK_INT >= 30) {
                        setUserAuthenticationParameters(
                            UNLOCK_SECONDS,
                            KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        setUserAuthenticationValidityDurationSeconds(UNLOCK_SECONDS)
                    }
                }
            }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }
            .generateKey()
    }

    private fun load(): JSONObject =
        if (file.exists()) JSONObject(file.readText()) else JSONObject()

    private fun save(o: JSONObject) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file)
    }

    companion object {
        private const val ALIAS = "ddterm-vault"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_LEN = 12
        const val UNLOCK_SECONDS = 300
    }
}
