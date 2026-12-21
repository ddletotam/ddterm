package ru.letotam.ddterm.files

import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.RemoteResourceInfo
import net.schmizz.sshj.sftp.SFTPClient
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.ssh.Connector
import ru.letotam.ddterm.ssh.Sessions

/** Файл или папка на сервере. */
data class RemoteEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val isLink: Boolean,
    val size: Long,
    /** Время изменения, секунды. */
    val mtime: Long,
    /** Права, 9 бит rwxrwxrwx (+ setuid/setgid/sticky). */
    val perms: Int,
    val uid: Int,
    val gid: Int,
) {
    val hidden get() = name.startsWith(".")
}

/**
 * Соединение для работы с файлами. [owned] — своё (закрывается, когда
 * больше не нужно), иначе — соединение открытой сессии терминала.
 */
class Remote(val host: Host, val client: SSHClient, val owned: Boolean) {
    internal var refs = 1
    private var sftp: SFTPClient? = null

    /** Общий SFTP-канал для обзора и мелких операций (под блокировкой). */
    @Synchronized
    fun <T> sftp(block: (SFTPClient) -> T): T {
        val s = sftp ?: client.newSFTPClient().also { sftp = it }
        return try {
            block(s)
        } catch (e: java.io.IOException) {
            // Канал мог закрыться — в следующий раз откроем новый.
            runCatching { s.close() }
            sftp = null
            throw e
        }
    }

    /** Отдельный канал для передачи — чтобы обзор не ждал больших файлов. */
    fun newSftp(): SFTPClient = client.newSFTPClient()

    val alive get() = client.isConnected && client.isAuthenticated

    @Synchronized
    internal fun closeSftp() {
        runCatching { sftp?.close() }
        sftp = null
    }
}

/**
 * Выдаёт соединения для файлов: берёт соединение открытой сессии того же
 * сервера, если она подключена, иначе подключается сам.
 */
class Remotes(private val connector: Connector, private val sessions: Sessions) {
    private val owned = mutableMapOf<String, Remote>()

    /** Блокирующий вызов; status — сообщения о ходе подключения. */
    fun acquire(host: Host, status: (String) -> Unit = {}): Remote {
        synchronized(this) {
            sessions.list.value.firstOrNull { it.host.id == host.id && it.connectedClient != null }
                ?.connectedClient?.let { return Remote(host, it, owned = false) }
            owned[host.id]?.takeIf { it.alive }?.let { it.refs++; return it }
        }
        val c = connector.connect(host, status)
        synchronized(this) {
            val r = Remote(host, c, owned = true)
            owned[host.id] = r
            return r
        }
    }

    private val timer = java.util.Timer("remotes", true)

    /** Последняя открытая папка по серверам — чтобы вернуться туда же. */
    val lastPath = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Своё соединение закрывается не сразу, а через [IDLE_MS] без
     * пользователей: переход «файлы → редактор → файлы» не переподключается.
     */
    fun release(r: Remote) {
        if (!r.owned) { r.closeSftp(); return }
        synchronized(this) {
            if (--r.refs > 0) return
        }
        timer.schedule(object : java.util.TimerTask() {
            override fun run() {
                synchronized(this@Remotes) {
                    if (r.refs > 0) return
                    if (owned[r.host.id] === r) owned.remove(r.host.id)
                }
                r.closeSftp()
                runCatching { r.client.disconnect() }
            }
        }, IDLE_MS)
    }

    companion object {
        const val IDLE_MS = 60_000L
    }
}

object RemoteOps {
    fun home(r: Remote): String = r.sftp { it.canonicalize(".") }

    fun list(r: Remote, path: String): List<RemoteEntry> = r.sftp { s ->
        s.ls(path).map { entry(s, it) }
    }

    private fun entry(s: SFTPClient, i: RemoteResourceInfo): RemoteEntry {
        val a = i.attributes
        val link = a.type == FileMode.Type.SYMLINK
        val target = if (link) runCatching { s.stat(i.path) }.getOrNull() else null
        val t = target ?: a
        return RemoteEntry(
            name = i.name,
            path = i.path,
            isDir = t.type == FileMode.Type.DIRECTORY,
            isLink = link,
            size = t.size,
            mtime = t.mtime,
            perms = t.mode.permissionsMask,
            uid = t.uid,
            gid = t.gid,
        )
    }

    fun stat(r: Remote, path: String): RemoteEntry = r.sftp { s ->
        val a = s.stat(path)
        val l = runCatching { s.lstat(path) }.getOrNull()
        RemoteEntry(
            name = path.substringAfterLast('/'), path = path,
            isDir = a.type == FileMode.Type.DIRECTORY,
            isLink = l?.type == FileMode.Type.SYMLINK,
            size = a.size, mtime = a.mtime, perms = a.mode.permissionsMask, uid = a.uid, gid = a.gid,
        )
    }

    /** null, если файла нет. */
    fun statOrNull(r: Remote, path: String): RemoteEntry? = r.sftp { s ->
        s.statExistence(path)?.let { a ->
            RemoteEntry(
                name = path.substringAfterLast('/'), path = path,
                isDir = a.type == FileMode.Type.DIRECTORY, isLink = false,
                size = a.size, mtime = a.mtime, perms = a.mode.permissionsMask, uid = a.uid, gid = a.gid,
            )
        }
    }

    fun mkdir(r: Remote, path: String) = r.sftp { it.mkdir(path) }

    fun rename(r: Remote, from: String, to: String) = r.sftp { it.rename(from, to) }

    fun chmod(r: Remote, path: String, perms: Int) = r.sftp { it.chmod(path, perms) }

    /** Удаление файла или папки целиком (ссылки не разворачиваются). */
    fun delete(r: Remote, e: RemoteEntry) = r.sftp { s -> deleteRec(s, e.path) }

    private fun deleteRec(s: SFTPClient, path: String) {
        val a = s.lstat(path)
        if (a.type == FileMode.Type.DIRECTORY) {
            for (c in s.ls(path)) deleteRec(s, c.path)
            s.rmdir(path)
        } else s.rm(path)
    }

    /** Имена владельца и группы — через `stat` на сервере (в SFTP v3 их нет). */
    fun ownerNames(r: Remote, path: String): String? = runCatching {
        r.client.startSession().use { ses ->
            val cmd = ses.exec("stat -c '%U:%G' -- " + shellQuote(path))
            val out = cmd.inputStream.bufferedReader().readText().trim()
            cmd.join(5, java.util.concurrent.TimeUnit.SECONDS)
            out.takeIf { cmd.exitStatus == 0 && it.isNotEmpty() && '\n' !in it }
        }
    }.getOrNull()

    fun join(dir: String, name: String) = if (dir.endsWith("/")) dir + name else "$dir/$name"

    fun parent(path: String): String {
        val p = path.trimEnd('/')
        val i = p.lastIndexOf('/')
        return if (i <= 0) "/" else p.substring(0, i)
    }

    fun shellQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
