package ru.letotam.ddterm.files

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.SFTPClient
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.ssh.Connector
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.atomic.AtomicBoolean

/** Куда скачивать. */
sealed class Dest {
    /** «Загрузки/ddterm». */
    data object Downloads : Dest()
    /** Файл, выбранный пользователем («Сохранить как…»). */
    data class Document(val uri: Uri) : Dest()
}

sealed class TransferSpec {
    abstract val host: Host
    abstract val title: String

    data class Download(override val host: Host, val entry: RemoteEntry, val dest: Dest) : TransferSpec() {
        override val title get() = entry.name
    }

    data class Upload(override val host: Host, val sources: List<LocalSource>, val remoteDir: String) : TransferSpec() {
        override val title get() = sources.firstOrNull()?.relPath?.substringBefore('/')?.let {
            if (sources.count { s -> '/' !in s.relPath } > 1) "$it и ещё ${sources.count { s -> '/' !in s.relPath } - 1}" else it
        } ?: "файлы"
    }
}

sealed class TransferState {
    data object Queued : TransferState()
    data class Running(val done: Long, val total: Long, val current: String) : TransferState()
    data object Done : TransferState()
    data class Failed(val message: String) : TransferState()
    data object Cancelled : TransferState()

    val finished get() = this is Done || this is Failed || this is Cancelled
}

class Transfer(val id: Int, val spec: TransferSpec) {
    val state = MutableStateFlow<TransferState>(TransferState.Queued)
    internal val cancelled = AtomicBoolean(false)
    val isDownload get() = spec is TransferSpec.Download
}

/** Сообщение для пользователя по итогам передачи. */
data class TransferEvent(val transfer: Transfer, val text: String)

/**
 * Очередь передач: по одной, в фоне. Пока очередь не пуста, работает
 * foreground-сервис (через [onActiveChanged]).
 */
class Transfers(private val context: Context, private val remotes: Remotes) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<Transfer>(Channel.UNLIMITED)
    private val _list = MutableStateFlow<List<Transfer>>(emptyList())
    val list: StateFlow<List<Transfer>> = _list
    private val _events = MutableSharedFlow<TransferEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<TransferEvent> = _events
    private var nextId = 1

    var onActiveChanged: (() -> Unit)? = null
    /** Изменились файлы в папке на сервере — экрану стоит перечитать. */
    val remoteChanged = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 16) // hostId, dir

    val active get() = _list.value.any { !it.state.value.finished }

    /** Текущая передача и её состояние — для уведомления и экрана файлов. */
    private val _current = MutableStateFlow<Pair<Transfer, TransferState>?>(null)
    val current: StateFlow<Pair<Transfer, TransferState>?> = _current

    private fun set(t: Transfer, s: TransferState) {
        t.state.value = s
        _current.value = if (s.finished) null else t to s
    }

    init {
        scope.launch { for (t in queue) run(t) }
    }

    fun enqueue(spec: TransferSpec): Transfer {
        val t = Transfer(nextId++, spec)
        // Завершённые держим в списке недолго — только последние 20.
        val kept = _list.value.filter { !it.state.value.finished }.plus(
            _list.value.filter { it.state.value.finished }.takeLast(20),
        ).sortedBy { it.id }
        _list.value = kept + t
        queue.trySend(t)
        onActiveChanged?.invoke()
        return t
    }

    fun cancel(t: Transfer) {
        t.cancelled.set(true)
        if (t.state.value == TransferState.Queued) t.state.value = TransferState.Cancelled
        onActiveChanged?.invoke()
    }

    fun cancelAll() = _list.value.forEach { if (!it.state.value.finished) cancel(it) }

    fun clearFinished() {
        _list.value = _list.value.filter { !it.state.value.finished }
    }

    private fun run(t: Transfer) {
        if (t.cancelled.get()) { finish(t, TransferState.Cancelled); return }
        set(t, TransferState.Running(0, -1, t.spec.title))
        var remote: Remote? = null
        try {
            remote = remotes.acquire(t.spec.host)
            val sftp = remote.newSftp()
            try {
                when (val s = t.spec) {
                    is TransferSpec.Download -> download(t, sftp, s)
                    is TransferSpec.Upload -> upload(t, sftp, s)
                }
            } finally {
                runCatching { sftp.close() }
            }
            if (t.cancelled.get()) finish(t, TransferState.Cancelled)
            else {
                finish(t, TransferState.Done)
                val s = t.spec
                _events.tryEmit(TransferEvent(t, when (s) {
                    is TransferSpec.Download -> if (s.dest is Dest.Downloads) "«${s.entry.name}» — в Загрузках/ddterm" else "«${s.entry.name}» сохранён"
                    is TransferSpec.Upload -> "«${s.title}» загружено на сервер"
                }))
            }
        } catch (e: Cancelled) {
            finish(t, TransferState.Cancelled)
        } catch (e: Throwable) {
            val msg = Connector.describe(e)
            finish(t, TransferState.Failed(msg))
            _events.tryEmit(TransferEvent(t, "«${t.spec.title}»: $msg"))
        } finally {
            remote?.let { remotes.release(it) }
            (t.spec as? TransferSpec.Upload)?.let { remoteChanged.tryEmit(it.host.id to it.remoteDir) }
        }
    }

    private fun finish(t: Transfer, s: TransferState) {
        set(t, s)
        onActiveChanged?.invoke()
    }

    private class Cancelled : Exception()

    private inner class Progress(val t: Transfer, var total: Long) {
        var done = 0L
        private var last = 0L
        fun add(n: Int, current: String) {
            done += n
            val now = System.currentTimeMillis()
            if (now - last > 150) {
                last = now
                set(t, TransferState.Running(done, total, current))
            }
        }
    }

    // ───────────────────────── Скачивание ─────────────────────────

    private fun download(t: Transfer, sftp: SFTPClient, s: TransferSpec.Download) {
        if (!s.entry.isDir) {
            val p = Progress(t, s.entry.size)
            when (val d = s.dest) {
                Dest.Downloads -> downloadToDownloads(t, sftp, s.entry.path, "", s.entry.name, p)
                is Dest.Document -> {
                    val out = context.contentResolver.openOutputStream(d.uri, "wt") ?: error("Нет доступа к файлу")
                    out.use { copyFromRemote(t, sftp, s.entry.path, it, p, s.entry.name) }
                }
            }
            return
        }
        // Папка: сначала обходим, чтобы знать общий объём.
        val files = mutableListOf<Pair<String, Long>>() // путь относительно папки, размер
        fun walk(path: String, rel: String) {
            check(t)
            for (c in sftp.ls(path)) {
                val a = c.attributes
                val r = "$rel/${c.name}"
                when (a.type) {
                    FileMode.Type.DIRECTORY -> walk(c.path, r)
                    FileMode.Type.REGULAR -> files += r to a.size
                    else -> Unit // ссылки и особые файлы не копируем
                }
            }
        }
        walk(s.entry.path, s.entry.name)
        val p = Progress(t, files.sumOf { it.second })
        for ((rel, _) in files) {
            check(t)
            val remotePath = RemoteOps.join(RemoteOps.parent(s.entry.path), rel)
            downloadToDownloads(t, sftp, remotePath, rel.substringBeforeLast('/'), rel.substringAfterLast('/'), p)
        }
    }

    private fun downloadToDownloads(t: Transfer, sftp: SFTPClient, remotePath: String, sub: String, name: String, p: Progress) {
        val (uri, out) = LocalFiles.createDownload(context, sub, name)
        var ok = false
        try {
            out.use { copyFromRemote(t, sftp, remotePath, it, p, name) }
            LocalFiles.finishDownload(context, uri)
            ok = true
        } finally {
            if (!ok) LocalFiles.abandonDownload(context, uri)
        }
    }

    private fun copyFromRemote(t: Transfer, sftp: SFTPClient, path: String, out: OutputStream, p: Progress, name: String) {
        sftp.open(path, EnumSet.of(OpenMode.READ)).use { rf ->
            val input = rf.ReadAheadRemoteFileInputStream(16)
            input.use { copy(t, it, out, p, name) }
        }
    }

    // ───────────────────────── Загрузка ─────────────────────────

    private fun upload(t: Transfer, sftp: SFTPClient, s: TransferSpec.Upload) {
        val p = Progress(t, s.sources.filter { !it.isDir }.sumOf { it.size.coerceAtLeast(0) })
        for (src in s.sources) {
            check(t)
            val dest = RemoteOps.join(s.remoteDir, src.relPath)
            if (src.isDir) {
                if (sftp.statExistence(dest) == null) sftp.mkdir(dest)
                continue
            }
            val input: InputStream = context.contentResolver.openInputStream(src.uri) ?: error("Нет доступа к «${src.relPath}»")
            input.use { inp ->
                sftp.open(dest, EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)).use { rf: RemoteFile ->
                    rf.RemoteFileOutputStream(0, 16).use { copy(t, inp, it, p, src.relPath.substringAfterLast('/')) }
                }
            }
        }
    }

    private fun copy(t: Transfer, input: InputStream, out: OutputStream, p: Progress, name: String) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            check(t)
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            p.add(n, name)
        }
        out.flush()
    }

    private fun check(t: Transfer) {
        if (t.cancelled.get()) throw Cancelled()
    }
}
