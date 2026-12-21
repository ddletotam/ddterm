package ru.letotam.ddterm.ssh

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.direct.Session
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.term.Terminal
import java.io.OutputStream
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Одна SSH-сессия с терминалом. Соединение живёт в своих потоках. */
class SshSession(
    val id: Int,
    val host: Host,
    private val connector: Connector,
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

    /** Соединение, если сессия подключена — для SFTP поверх него. */
    val connectedClient: SSHClient? get() = client?.takeIf { _state.value == State.Connected && it.isConnected && it.isAuthenticated }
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
            val c = connector.connect(host, ::status)
            client = c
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
            reason = if (closedByUser) null else Connector.describe(e)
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

    companion object {
        const val SCROLLBACK = 10_000
    }
}
