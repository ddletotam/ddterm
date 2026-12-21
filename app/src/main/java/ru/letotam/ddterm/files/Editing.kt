package ru.letotam.ddterm.files

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import net.schmizz.sshj.sftp.OpenMode
import ru.letotam.ddterm.data.Host
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.EnumSet
import java.util.UUID

/** Чтение и запись текстовых файлов для встроенного редактора. */
object TextFiles {
    const val MAX_SIZE = 2L * 1024 * 1024

    sealed class Loaded {
        data class Text(val text: String, val mtime: Long) : Loaded()
        data class TooBig(val size: Long) : Loaded()
        data object Binary : Loaded()
        data object NotUtf8 : Loaded()
    }

    fun load(r: Remote, path: String): Loaded {
        val st = RemoteOps.stat(r, path)
        if (st.size > MAX_SIZE) return Loaded.TooBig(st.size)
        val bytes = readAll(r, path)
        if (bytes.take(8192).any { it == 0.toByte() }) return Loaded.Binary
        val dec = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = try { dec.decode(ByteBuffer.wrap(bytes)).toString() } catch (_: CharacterCodingException) { return Loaded.NotUtf8 }
        return Loaded.Text(text, st.mtime)
    }

    fun readAll(r: Remote, path: String): ByteArray = r.sftp { s ->
        s.open(path, EnumSet.of(OpenMode.READ)).use { rf ->
            rf.RemoteFileInputStream().use { it.readBytes() }
        }
    }

    sealed class Saved {
        data class Ok(val mtime: Long) : Saved()
        /** Файл на сервере изменился с момента чтения. */
        data class Conflict(val remoteMtime: Long) : Saved()
    }

    /**
     * Запись в тот же файл (права и владелец сохраняются). Без force —
     * отказ, если время изменения на сервере не совпадает с ожидаемым.
     */
    fun save(r: Remote, path: String, bytes: ByteArray, expectedMtime: Long, force: Boolean): Saved {
        val cur = RemoteOps.statOrNull(r, path)
        if (!force && cur != null && cur.mtime != expectedMtime) return Saved.Conflict(cur.mtime)
        r.sftp { s ->
            s.open(path, EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)).use { rf ->
                rf.RemoteFileOutputStream(0, 16).use { it.write(bytes) }
            }
        }
        return Saved.Ok(RemoteOps.stat(r, path).mtime)
    }
}

/**
 * Правка во внешнем приложении: файл скачивается в кэш и отдаётся через
 * FileProvider с правом записи. Когда пользователь вернулся, [changed]
 * показывает файлы, которые изменились, — их предлагаем загрузить обратно.
 */
class ExternalEdits(private val context: Context) {
    data class Rec(
        val id: String,
        val host: Host,
        val remotePath: String,
        val file: File,
        var localMtime: Long,
        var remoteMtime: Long,
    ) {
        val name get() = file.name
    }

    private val recs = mutableListOf<Rec>()
    private val root get() = File(context.cacheDir, "edit")

    /** Скачать и вернуть адрес для внешнего приложения. Блокирующий. */
    @Synchronized
    fun prepare(r: Remote, entry: RemoteEntry): Pair<Rec, Uri> {
        val dir = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
        val f = File(dir, entry.name)
        f.writeBytes(TextFiles.readAll(r, entry.path))
        val rec = Rec(dir.name, r.host, entry.path, f, f.lastModified(), entry.mtime)
        recs += rec
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
        return rec to uri
    }

    @Synchronized
    fun changed(): List<Rec> = recs.filter { it.file.exists() && it.file.lastModified() != it.localMtime }

    /** Загрузить правку обратно. */
    fun upload(r: Remote, rec: Rec, force: Boolean): TextFiles.Saved {
        val res = TextFiles.save(r, rec.remotePath, rec.file.readBytes(), rec.remoteMtime, force)
        if (res is TextFiles.Saved.Ok) synchronized(this) {
            rec.remoteMtime = res.mtime
            rec.localMtime = rec.file.lastModified()
        }
        return res
    }

    /** Правку не загружаем — и больше о ней не спрашиваем. */
    @Synchronized
    fun dismiss(rec: Rec) {
        rec.localMtime = rec.file.lastModified()
    }

    @Synchronized
    fun forget(rec: Rec) {
        recs.remove(rec)
        rec.file.parentFile?.deleteRecursively()
    }
}
