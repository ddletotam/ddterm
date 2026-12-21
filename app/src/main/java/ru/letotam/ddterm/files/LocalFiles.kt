package ru.letotam.ddterm.files

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.OutputStream

/** Файл телефона для загрузки на сервер. */
data class LocalSource(
    val uri: Uri,
    /** Путь относительно выбранной папки («a/b.txt») или просто имя. */
    val relPath: String,
    val isDir: Boolean,
    val size: Long,
)

/** Работа с файлами телефона: «Загрузки/ddterm» и выбранные пользователем. */
object LocalFiles {
    const val DOWNLOAD_DIR = "Download/ddterm"

    /** Новый файл в «Загрузки/ddterm/sub»; при совпадении имени — «имя (1)». */
    fun createDownload(ctx: Context, subDir: String, name: String): Pair<Uri, OutputStream> {
        val rel = (DOWNLOAD_DIR + "/" + subDir).trimEnd('/') + "/"
        val (base, ext) = splitExt(name)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.trimStart('.').lowercase())
            ?: "application/octet-stream"
        var n = 0
        while (true) {
            val candidate = if (n == 0) name else "$base ($n)$ext"
            n++
            if (exists(ctx, rel, candidate)) continue
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, candidate)
                put(MediaStore.Downloads.RELATIVE_PATH, rel)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = runCatching {
                ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
            }.getOrNull() ?: if (n < 100) continue else error("Не удалось создать файл в «Загрузках»")
            // Система могла сама поменять имя — тогда так тому и быть.
            val out = ctx.contentResolver.openOutputStream(uri) ?: error("Нет доступа к «Загрузкам»")
            return uri to out
        }
    }

    fun finishDownload(ctx: Context, uri: Uri) {
        val v = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
        ctx.contentResolver.update(uri, v, null, null)
    }

    fun abandonDownload(ctx: Context, uri: Uri) {
        runCatching { ctx.contentResolver.delete(uri, null, null) }
    }

    private fun exists(ctx: Context, rel: String, name: String): Boolean =
        ctx.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.RELATIVE_PATH}=? AND ${MediaStore.Downloads.DISPLAY_NAME}=?",
            arrayOf(rel, name), null,
        )?.use { it.count > 0 } ?: false

    private fun splitExt(name: String): Pair<String, String> {
        val i = name.lastIndexOf('.')
        return if (i > 0) name.substring(0, i) to name.substring(i) else name to ""
    }

    /** Имя и размер выбранного документа. */
    fun describe(ctx: Context, uri: Uri): LocalSource {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size = -1L
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        return LocalSource(uri, name, isDir = false, size = size)
    }

    /** Содержимое выбранной папки целиком, с самой папкой первой. */
    fun walkTree(ctx: Context, treeUri: Uri): List<LocalSource> {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootName = queryName(ctx, DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)) ?: "folder"
        val out = mutableListOf(LocalSource(treeUri, rootName, isDir = true, size = 0))
        fun walk(docId: String, rel: String) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            ctx.contentResolver.query(
                children,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                ),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1)
                    val dir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                    val size = if (c.isNull(3)) 0 else c.getLong(3)
                    val path = "$rel/$name"
                    val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    out += LocalSource(uri, path, dir, size)
                    if (dir) walk(id, path)
                }
            }
        }
        walk(rootId, rootName)
        return out
    }

    private fun queryName(ctx: Context, uri: Uri): String? =
        ctx.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
}
