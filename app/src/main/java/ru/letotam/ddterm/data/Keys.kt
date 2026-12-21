package ru.letotam.ddterm.data

import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.Ed25519KeyFactory
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.userauth.keyprovider.KeyPairWrapper
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/**
 * Создание, импорт и загрузка SSH-ключей.
 *
 * Закрытая часть хранится в [Vault]: у ed25519 — 32 байта seed, у RSA —
 * PKCS#8, у импортированного — исходный текст файла (и пароль к нему
 * отдельным секретом).
 */
class Keys(private val store: Store, private val vault: Vault) {

    fun generateEd25519(name: String): KeyMeta {
        val priv = Ed25519PrivateKeyParameters(SecureRandom())
        val seed = priv.encoded
        val pub = Ed25519KeyFactory.getPublicKey(priv.generatePublicKey().encoded)
        val meta = KeyMeta(name = name, kind = KeyKind.ED25519, publicKey = openSsh(pub, name))
        vault.put(meta.secret, seed)
        store.saveKey(meta)
        return meta
    }

    fun generateRsa(name: String): KeyMeta {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair()
        val meta = KeyMeta(name = name, kind = KeyKind.RSA, publicKey = openSsh(kp.public, name))
        vault.put(meta.secret, kp.private.encoded)
        store.saveKey(meta)
        return meta
    }

    /**
     * Импорт закрытого ключа (OpenSSH, PEM, PuTTY). Ключ сразу
     * расшифровывается: неверный пароль — исключение здесь, а не при входе.
     */
    fun import(name: String, text: String, passphrase: String?): KeyMeta {
        val provider = SSHClient().loadKeys(text.trim() + "\n", null, finder(passphrase))
        val pub = provider.public
        provider.private // проверка пароля
        val meta = KeyMeta(name = name, kind = KeyKind.IMPORTED, publicKey = openSsh(pub, name))
        vault.put(meta.secret, text.toByteArray(Charsets.UTF_8))
        if (!passphrase.isNullOrEmpty()) vault.put(meta.passphraseSecret, passphrase.toByteArray(Charsets.UTF_8))
        store.saveKey(meta)
        return meta
    }

    fun delete(meta: KeyMeta) {
        vault.remove(meta.secret)
        vault.remove(meta.passphraseSecret)
        store.deleteKey(meta.id)
    }

    /** Ключ для входа. Читает секреты — хранилище должно быть открыто. */
    fun provider(meta: KeyMeta): KeyProvider {
        val secret = vault.get(meta.secret) ?: error("Закрытая часть ключа «${meta.name}» не найдена")
        return when (meta.kind) {
            KeyKind.ED25519 -> {
                val p = Ed25519PrivateKeyParameters(secret, 0)
                KeyPairWrapper(KeyPair(
                    Ed25519KeyFactory.getPublicKey(p.generatePublicKey().encoded),
                    Ed25519KeyFactory.getPrivateKey(secret),
                ))
            }
            KeyKind.RSA -> {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(secret)) as RSAPrivateCrtKey
                val pub = kf.generatePublic(RSAPublicKeySpec(priv.modulus, priv.publicExponent))
                KeyPairWrapper(KeyPair(pub, priv))
            }
            KeyKind.IMPORTED -> {
                val pass = vault.get(meta.passphraseSecret)?.toString(Charsets.UTF_8)
                SSHClient().loadKeys(secret.toString(Charsets.UTF_8).trim() + "\n", null, finder(pass))
            }
        }
    }

    private fun finder(pass: String?) = object : PasswordFinder {
        override fun reqPassword(resource: Resource<*>?): CharArray? =
            pass?.toCharArray() ?: throw IllegalArgumentException("Ключ защищён паролем")
        override fun shouldRetry(resource: Resource<*>?) = false
    }

    companion object {
        /** Открытый ключ строкой OpenSSH для authorized_keys. */
        fun openSsh(key: PublicKey, comment: String): String {
            val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
            val c = comment.replace(Regex("\\s+"), "-")
            return "${KeyType.fromKey(key)} ${Base64.getEncoder().encodeToString(blob)} $c".trim()
        }

        /** Отпечаток как у OpenSSH: «SHA256:…» без выравнивания. */
        fun fingerprint(key: PublicKey): String {
            val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
            val d = MessageDigest.getInstance("SHA-256").digest(blob)
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(d)
        }

        /** Ключ сервера в виде «тип base64» — так он хранится в известных. */
        fun hostKeyString(key: PublicKey): String {
            val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
            return "${KeyType.fromKey(key)} ${Base64.getEncoder().encodeToString(blob)}"
        }
    }
}
