package ru.letotam.ddterm.ssh

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session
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
import ru.letotam.ddterm.term.Terminal
import java.io.OutputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.PublicKey
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Одна SSH-сессия с терминалом. Соединение живёт в своих потоках. */
class SshSession(
    val id: Int,
    val host: Host,
    private val store: Store,
    private val vault: Vault,
    private val keys: Keys,
    private val prompts: Prompts,
) {
    sealed class State {
        data object Connecting : State()
        data object Connected : State()
        data class Closed(val reason: String?) : State()
    }

    private val _state = MutableStateFlow<State>(State.Connecting)
    val state: StateFlow<State> = _state

    val terminal = Terminal(80, 24, SCROLLBACK) { send(it) }

    /** Вызывается из потока чтения после каждого куска вывода. */
    @Volatile var onUpdate: (() -> Unit)? = null

    private val writer = Executors.newSingleThreadExecutor { Thread(it, "ssh-write-$id") }
    @Volatile private var client: SSHClient? = null
    @Volatile private var shell: Session.Shell? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var closedByUser = false

    fun start() {
        closedByUser = false
        _state.value = State.Connecting
        thread(name = "ssh-$id", isDaemon = true) { run() }
    }

    private fun run() {
        var reason: String? = null
        try {
            status("Подключение к ${host.host}:${host.port}…")
            val config = DefaultConfig().apply { keepAliveProvider = KeepAliveProvider.KEEP_ALIVE }
            val c = SSHClient(config)
            client = c
            c.connectTimeout = 15_000
            c.addHostKeyVerifier(verifier())
            c.connect(host.host, host.port)
            c.connection.keepAlive.keepAliveInterval = 30
            authenticate(c)
            val session = c.startSession()
            val (cols, rows) = synchronized(terminal.lock) { terminal.cols to terminal.rows }
            session.allocatePTY("xterm-256color", cols, rows, 0, 0, emptyMap())
            val sh = session.startShell()
            shell = sh
            out = sh.outputStream
            _state.value = State.Connected
            val input = sh.inputStream
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                terminal.feed(buf, 0, n)
                onUpdate?.invoke()
            }
        } catch (e: Throwable) {
            reason = if (closedByUser) null else describe(e)
        } finally {
            runCatching { client?.disconnect() }
            client = null
            shell = null
            out = null
            if (!closedByUser) {
                status(if (reason != null) "Соединение закрыто: $reason" else "Соединение закрыто")
            }
            _state.value = State.Closed(reason)
        }
    }

    private fun authenticate(c: SSHClient) {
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

    private fun verifier() = object : HostKeyVerifier {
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

    fun send(b: ByteArray) {
        val o = out ?: return
        writer.execute {
            runCatching { o.write(b); o.flush() }
        }
    }

    fun resize(cols: Int, rows: Int) {
        terminal.resize(cols, rows)
        val sh = shell ?: return
        writer.execute { runCatching { sh.changeWindowDimensions(cols, rows, 0, 0) } }
    }

    fun close() {
        closedByUser = true
        val c = client
        writer.execute { runCatching { c?.disconnect() } }
    }

    fun dispose() {
        close()
        writer.shutdown()
    }

    /** Служебная строка в терминале, приглушённым цветом. */
    private fun status(text: String) {
        terminal.feed("\r\n\u001b[2m[$text]\u001b[0m\r\n")
        onUpdate?.invoke()
    }

    private fun describe(e: Throwable): String = when (e) {
        is UnknownHostException -> "адрес не найден"
        is ConnectException -> "сервер не отвечает или порт закрыт"
        is SocketTimeoutException -> "истекло время ожидания"
        is UserAuthException -> "вход не выполнен (${e.message})"
        is TransportException -> if (e.message?.contains("verify", true) == true || e.message?.contains("HostKey", true) == true)
            "ключ сервера не принят" else (e.message ?: "ошибка протокола")
        else -> e.message ?: e.javaClass.simpleName
    }

    companion object {
        const val SCROLLBACK = 10_000
    }
}
