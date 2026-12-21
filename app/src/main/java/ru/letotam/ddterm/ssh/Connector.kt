package ru.letotam.ddterm.ssh

import kotlinx.coroutines.runBlocking
import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.method.AuthKeyboardInteractive
import net.schmizz.sshj.userauth.method.AuthMethod
import net.schmizz.sshj.userauth.method.AuthPassword
import net.schmizz.sshj.userauth.method.AuthPublickey
import net.schmizz.sshj.userauth.method.PasswordResponseProvider
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import ru.letotam.ddterm.data.AuthKind
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.data.Keys
import ru.letotam.ddterm.data.Store
import ru.letotam.ddterm.data.Vault
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.PublicKey

/**
 * Подключение и вход: проверка ключа сервера, ключ или пароль. Общее для
 * терминала и файлов. Блокирующее — вызывать не из главного потока.
 */
class Connector(
    private val store: Store,
    private val vault: Vault,
    private val keys: Keys,
    private val prompts: Prompts,
) {
    /** status — служебные сообщения по ходу (в терминал или в строку состояния). */
    fun connect(host: Host, status: (String) -> Unit): SSHClient {
        val config = DefaultConfig().apply { keepAliveProvider = KeepAliveProvider.KEEP_ALIVE }
        val c = SSHClient(config)
        try {
            c.connectTimeout = 15_000
            c.addHostKeyVerifier(verifier(host))
            c.connect(host.host, host.port)
            c.connection.keepAlive.keepAliveInterval = 30
            authenticate(c, host, status)
            return c
        } catch (e: Throwable) {
            runCatching { c.disconnect() }
            throw e
        }
    }

    private fun authenticate(c: SSHClient, host: Host, status: (String) -> Unit) {
        val user = host.user
        if (host.auth == AuthKind.KEY) {
            val meta = store.key(host.keyId)
            if (meta != null) {
                try {
                    c.auth(user, AuthPublickey(keys.provider(meta)))
                    return
                } catch (e: UserAuthException) {
                    status("Ключ «${meta.name}» не принят, вход по паролю")
                }
            } else status("Ключ не выбран или удалён, вход по паролю")
        }
        val saved = if (vault.has(host.passwordSecret)) vault.get(host.passwordSecret) else null
        if (saved != null) {
            try {
                c.auth(user, passwordMethods(String(saved, Charsets.UTF_8)))
                return
            } catch (e: UserAuthException) {
                status("Сохранённый пароль не подошёл")
            }
        }
        repeat(3) { attempt ->
            val text = if (attempt == 0) "Пароль для ${host.address}" else "Неверный пароль. Ещё раз для ${host.address}"
            val ans = runBlocking {
                prompts.ask(Prompt.Password(host.title, text, canSave = true))
            } ?: throw UserAuthException("вход отменён")
            try {
                c.auth(user, passwordMethods(ans.password))
                if (ans.save) runCatching {
                    vault.put(host.passwordSecret, ans.password.toByteArray(Charsets.UTF_8))
                }.onFailure { status("Пароль не сохранён: хранилище закрыто") }
                return
            } catch (e: UserAuthException) {
                if (attempt == 2) throw e
            }
        }
    }

    private fun passwordMethods(password: String): List<AuthMethod> {
        val finder = object : PasswordFinder {
            override fun reqPassword(resource: Resource<*>?) = password.toCharArray()
            override fun shouldRetry(resource: Resource<*>?) = false
        }
        return listOf(AuthPassword(finder), AuthKeyboardInteractive(PasswordResponseProvider(finder)))
    }

    private fun verifier(host: Host) = object : HostKeyVerifier {
        override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
            val actual = Keys.hostKeyString(key)
            val known = store.knownHostKey(host.host, host.port)
            if (known == actual) return true
            val ok = runBlocking {
                prompts.ask(Prompt.HostKey(
                    sessionTitle = host.title,
                    host = host.host, port = host.port,
                    keyType = actual.substringBefore(' '),
                    fingerprint = Keys.fingerprint(key),
                    changed = known != null,
                ))
            }
            if (ok) store.rememberHostKey(host.host, host.port, actual)
            return ok
        }

        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> {
            val type = store.knownHostKey(host.host, host.port)?.substringBefore(' ') ?: return emptyList()
            return if (type == "ssh-rsa") listOf("rsa-sha2-512", "rsa-sha2-256", "ssh-rsa") else listOf(type)
        }
    }

    companion object {
        /** Причина ошибки соединения по-русски, для пользователя. */
        fun describe(e: Throwable): String = when (e) {
            is UnknownHostException -> "адрес не найден"
            is ConnectException -> "сервер не отвечает или порт закрыт"
            is SocketTimeoutException -> "истекло время ожидания"
            is UserAuthException -> "вход не выполнен (${e.message})"
            is TransportException -> if (e.message?.contains("verify", true) == true || e.message?.contains("HostKey", true) == true)
                "ключ сервера не принят" else (e.message ?: "ошибка протокола")
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}
