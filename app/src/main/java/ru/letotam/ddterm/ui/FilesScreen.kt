package ru.letotam.ddterm.ui

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.letotam.ddterm.App
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.files.Dest
import ru.letotam.ddterm.files.LocalSource
import ru.letotam.ddterm.files.Remote
import ru.letotam.ddterm.files.RemoteEntry
import ru.letotam.ddterm.files.RemoteOps
import ru.letotam.ddterm.files.TransferSpec
import ru.letotam.ddterm.files.TransferState
import ru.letotam.ddterm.ssh.Connector
import ru.letotam.ddterm.ssh.SshSession
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Что экрану файлов нужно от активности: системные выборы файлов и т. п. */
interface FilesActions {
    fun pickFiles(cb: (List<Uri>) -> Unit)
    fun pickFolder(cb: (Uri) -> Unit)
    fun saveAs(name: String, cb: (Uri) -> Unit)
    fun openExternal(host: Host, entry: RemoteEntry)
    fun openEditor(host: Host, path: String)
    fun describe(uri: Uri): LocalSource
    fun walkTree(uri: Uri): List<LocalSource>
    fun toast(s: String)
    /** Открыть хранилище (если нужно для входа) и выполнить действие. */
    fun unlockFor(host: Host, action: () -> Unit)
}

private enum class Sort { NAME, DATE, SIZE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(
    app: App,
    host: Host,
    session: SshSession?,
    actions: FilesActions,
    onOpenTerminal: () -> Unit,
    onBack: () -> Unit,
    terminal: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var remote by remember { mutableStateOf<Remote?>(null) }
    var path by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var busy by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf("Подключение…") }
    var error by remember { mutableStateOf<String?>(null) }
    var showHidden by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(Sort.NAME) }
    var menuFor by remember { mutableStateOf<RemoteEntry?>(null) }
    var dialog by remember { mutableStateOf<FileDialog?>(null) }
    var overflow by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }

    // Переподключение: заново проходит вход (с отпечатком, если хранилище закрыто).
    fun reconnect() = actions.unlockFor(host) {
        remote = null; error = null; busy = true; status = "Переподключение…"
        generation++
    }

    fun lost() {
        busy = false
        error = "Соединение с сервером потеряно"
        reconnect()
    }

    fun load(p: String) {
        val r = remote ?: return
        if (!r.alive) return lost()
        busy = true
        scope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { RemoteOps.list(r, p) } }
            res.onSuccess { entries = it; path = p; error = null; app.remotes.lastPath[host.id] = p }
                .onFailure {
                    if (!r.alive) return@onFailure lost()
                    // Папка уже показана — оставляем её, ошибку сообщаем.
                    if (path != null && error == null) actions.toast("${p}: ${Connector.describe(it)}")
                    else error = Connector.describe(it)
                }
            busy = false
        }
    }

    fun op(okText: String? = null, block: (Remote) -> Unit) {
        val r = remote ?: return
        if (!r.alive) return lost()
        busy = true
        scope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { block(r) } }
            res.onSuccess { okText?.let(actions::toast) }
                .onFailure {
                    if (!r.alive) return@launch lost()
                    actions.toast("Не выполнено: ${Connector.describe(it)}")
                }
            path?.let { load(it) } ?: run { busy = false }
        }
    }

    // Соединение: на время жизни экрана.
    DisposableEffect(host.id, generation) {
        var acquired: Remote? = null
        val job = scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val r = app.remotes.acquire(host) { status = it }
                    acquired = r
                    val last = app.remotes.lastPath[host.id]?.takeIf { RemoteOps.statOrNull(r, it)?.isDir == true }
                    r to (last ?: RemoteOps.home(r))
                }
            }
            res.onSuccess { (r, home) -> remote = r; load(home) }
                .onFailure { error = Connector.describe(it); busy = false }
        }
        onDispose {
            job.cancel()
            acquired?.let { r -> Thread { app.remotes.release(r) }.start() }
        }
    }

    // Загрузка на сервер закончилась — перечитать папку.
    LaunchedEffect(host.id) {
        app.transfers.remoteChanged.collect { (hostId, dir) ->
            if (hostId == host.id && dir == path) load(dir)
        }
    }

    val current by app.transfers.current.collectAsState()

    fun upload(sources: List<LocalSource>) {
        val dir = path ?: return
        val top = sources.filter { '/' !in it.relPath }.map { it.relPath }
        val clash = entries.filter { it.name in top }
        if (clash.isEmpty()) {
            app.transfers.enqueue(TransferSpec.Upload(host, sources, dir))
        } else {
            dialog = FileDialog.Conflict(sources, clash.map { it.name })
        }
    }

    val wide = LocalConfiguration.current.screenWidthDp >= 600

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(host.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            path ?: "", style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } },
                actions = {
                    IconButton(enabled = path != null && path != "/", onClick = { path?.let { load(RemoteOps.parent(it)) } }) {
                        Icon(Icons.Default.ArrowUpward, "Вверх")
                    }
                    IconButton(onClick = { path?.let { load(it) } }) { Icon(Icons.Default.Refresh, "Обновить") }
                    Box {
                        IconButton(onClick = { overflow = true }) { Icon(Icons.Default.MoreVert, "Ещё") }
                        DropdownMenu(overflow, { overflow = false }) {
                            DropdownMenuItem(text = { Text("Загрузить файлы") }, onClick = {
                                overflow = false
                                actions.pickFiles { uris -> upload(uris.map(actions::describe)) }
                            })
                            DropdownMenuItem(text = { Text("Загрузить папку") }, onClick = {
                                overflow = false
                                actions.pickFolder { uri ->
                                    scope.launch {
                                        val list = withContext(Dispatchers.IO) { runCatching { actions.walkTree(uri) } }
                                        list.onSuccess(::upload).onFailure { actions.toast("Папку не прочитать: ${it.message}") }
                                    }
                                }
                            })
                            DropdownMenuItem(text = { Text("Новая папка") }, onClick = { overflow = false; dialog = FileDialog.Mkdir })
                            DropdownMenuItem(text = { Text("Перейти к папке…") }, onClick = { overflow = false; dialog = FileDialog.GoTo })
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(if (showHidden) "Скрыть скрытые" else "Показать скрытые") },
                                onClick = { showHidden = !showHidden; overflow = false },
                            )
                            DropdownMenuItem(text = { Text("Сортировать по имени") }, onClick = { sort = Sort.NAME; overflow = false })
                            DropdownMenuItem(text = { Text("Сортировать по дате") }, onClick = { sort = Sort.DATE; overflow = false })
                            DropdownMenuItem(text = { Text("Сортировать по размеру") }, onClick = { sort = Sort.SIZE; overflow = false })
                            if (session != null) {
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text("Перейти сюда в терминале") }, onClick = {
                                    overflow = false
                                    path?.let { session.send(("cd -- " + RemoteOps.shellQuote(it) + "\r").toByteArray()) }
                                    if (!wide) onOpenTerminal()
                                })
                            }
                        }
                    }
                },
            )
        },
    ) { pad ->
        Row(Modifier.fillMaxSize().padding(pad)) {
            Column(Modifier.weight(1f).fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val shown = entries.filter { showHidden || !it.hidden }.let { l ->
                        when (sort) {
                            Sort.NAME -> l.sortedWith(compareBy<RemoteEntry>({ !it.isDir }, { it.name.lowercase() }))
                            Sort.DATE -> l.sortedWith(compareBy<RemoteEntry>({ !it.isDir }, { -it.mtime }))
                            Sort.SIZE -> l.sortedWith(compareBy<RemoteEntry>({ !it.isDir }, { -it.size }))
                        }
                    }
                    when {
                        error != null -> Column(
                            Modifier.align(Alignment.Center).padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(error!!, color = MaterialTheme.colorScheme.error)
                            if (remote?.alive == true) Button(onClick = { load(path ?: ".") }) { Text("Повторить") }
                            else Button(onClick = ::reconnect) { Text("Переподключить") }
                        }
                        path == null && busy -> Column(
                            Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            CircularProgressIndicator()
                            Text(status, Modifier.padding(top = 12.dp))
                        }
                        else -> LazyColumn(Modifier.fillMaxSize()) {
                            items(shown, key = { it.path }) { e ->
                                EntryRow(
                                    e,
                                    onClick = { if (e.isDir) load(e.path) else menuFor = e },
                                    onLong = { menuFor = e },
                                )
                            }
                            if (shown.isEmpty()) item {
                                Text("Папка пуста", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (busy && path != null) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                }
                current?.let { (t, st) ->
                    Surface(tonalElevation = 3.dp) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                val verb = if (t.isDownload) "Скачивание" else "Загрузка"
                                val r = st as? TransferState.Running
                                Text(
                                    "$verb: ${r?.current ?: t.spec.title}" +
                                        if (r != null && r.total > 0) " · ${sizeText(r.done)} из ${sizeText(r.total)}" else "",
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (r != null && r.total > 0) LinearProgressIndicator(
                                    progress = { (r.done.toFloat() / r.total).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                ) else LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                            }
                            IconButton(onClick = { app.transfers.cancel(t) }) { Icon(Icons.Default.Close, "Отменить") }
                        }
                    }
                }
            }
            if (wide) {
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxSize()) {
                    if (session != null) terminal()
                    else Column(
                        Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("Терминал не открыт", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = onOpenTerminal, Modifier.padding(top = 12.dp)) { Text("Открыть терминал") }
                    }
                }
            }
        }
    }

    menuFor?.let { e ->
        EntryMenu(
            e,
            onDismiss = { menuFor = null },
            onEdit = { actions.openEditor(host, e.path) },
            onExternal = { actions.openExternal(host, e) },
            onDownload = {
                app.transfers.enqueue(TransferSpec.Download(host, e, Dest.Downloads))
            },
            onSaveAs = {
                actions.saveAs(e.name) { uri -> app.transfers.enqueue(TransferSpec.Download(host, e, Dest.Document(uri))) }
            },
            onRename = { dialog = FileDialog.Rename(e) },
            onProps = { dialog = FileDialog.Props(e) },
            onDelete = { dialog = FileDialog.Delete(e) },
        )
    }

    when (val d = dialog) {
        null -> Unit
        FileDialog.Mkdir -> NameDialog("Новая папка", "", "Создать", { dialog = null }) { name ->
            dialog = null
            val dir = path ?: return@NameDialog
            op { RemoteOps.mkdir(it, RemoteOps.join(dir, name)) }
        }
        FileDialog.GoTo -> {
            val start = path ?: "/"
            var p by remember { mutableStateOf(TextFieldValue(start, TextRange(start.length))) }
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text("Перейти к папке") },
                text = { OutlinedTextField(p, { p = it }, singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)) },
                confirmButton = { TextButton(enabled = p.text.isNotBlank(), onClick = { dialog = null; load(p.text.trim()) }) { Text("Перейти") } },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("Отмена") } },
            )
        }
        is FileDialog.Rename -> NameDialog("Переименовать", d.entry.name, "Переименовать", { dialog = null }) { name ->
            dialog = null
            op { RemoteOps.rename(it, d.entry.path, RemoteOps.join(RemoteOps.parent(d.entry.path), name)) }
        }
        is FileDialog.Delete -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Удалить «${d.entry.name}»?") },
            text = { Text(if (d.entry.isDir) "Папка будет удалена со всем содержимым. Восстановить нельзя." else "Файл будет удалён с сервера. Восстановить нельзя.") },
            confirmButton = { TextButton(onClick = { dialog = null; op("Удалено") { RemoteOps.delete(it, d.entry) } }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text("Отмена") } },
        )
        is FileDialog.Conflict -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Уже есть на сервере") },
            text = { Text(d.names.joinToString("\n")) },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    app.transfers.enqueue(TransferSpec.Upload(host, d.sources, path ?: return@TextButton))
                }) { Text("Заменить") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        dialog = null
                        val skip = d.names.toSet()
                        val rest = d.sources.filter { it.relPath.substringBefore('/') !in skip }
                        if (rest.isNotEmpty()) app.transfers.enqueue(TransferSpec.Upload(host, rest, path ?: return@TextButton))
                    }) { Text("Пропустить") }
                    TextButton(onClick = { dialog = null }) { Text("Отмена") }
                }
            },
        )
        is FileDialog.Props -> PropsDialog(
            entry = d.entry,
            loadOwner = { remote?.let { r -> withContext(Dispatchers.IO) { RemoteOps.ownerNames(r, d.entry.path) } } },
            onDismiss = { dialog = null },
            onApply = { perms -> dialog = null; op("Права изменены") { RemoteOps.chmod(it, d.entry.path, perms) } },
        )
    }
}

private sealed class FileDialog {
    data object Mkdir : FileDialog()
    data object GoTo : FileDialog()
    data class Rename(val entry: RemoteEntry) : FileDialog()
    data class Delete(val entry: RemoteEntry) : FileDialog()
    data class Props(val entry: RemoteEntry) : FileDialog()
    data class Conflict(val sources: List<LocalSource>, val names: List<String>) : FileDialog()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(e: RemoteEntry, onClick: () -> Unit, onLong: () -> Unit) {
    ListItem(
        modifier = Modifier.combinedClickable(onClick = onClick, onLongClick = onLong),
        leadingContent = {
            Icon(
                when {
                    e.isDir -> Icons.Default.Folder
                    e.isLink -> Icons.Default.Link
                    else -> Icons.AutoMirrored.Filled.InsertDriveFile
                },
                null,
                tint = if (e.isDir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        headlineContent = { Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(
                listOfNotNull(
                    if (e.isDir) null else sizeText(e.size),
                    dateText(e.mtime),
                    permsText(e.perms, e.isDir),
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        },
    )
}

@Composable
private fun EntryMenu(
    e: RemoteEntry,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onExternal: () -> Unit,
    onDownload: () -> Unit,
    onSaveAs: () -> Unit,
    onRename: () -> Unit,
    onProps: () -> Unit,
    onDelete: () -> Unit,
) {
    @Composable
    fun item(text: String, action: () -> Unit) = TextButton(
        onClick = { onDismiss(); action() }, modifier = Modifier.fillMaxWidth(),
    ) { Text(text, Modifier.fillMaxWidth()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(e.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                if (!e.isDir) {
                    item("Открыть в редакторе", onEdit)
                    item("Открыть в приложении", onExternal)
                }
                item(if (e.isDir) "Скачать папку" else "Скачать", onDownload)
                if (!e.isDir) item("Сохранить как…", onSaveAs)
                item("Переименовать", onRename)
                item("Права и свойства", onProps)
                item("Удалить", onDelete)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun NameDialog(title: String, initial: String, ok: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val valid = name.isNotBlank() && '/' !in name && name != "." && name != ".."
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, isError = name.isNotEmpty() && !valid) },
        confirmButton = { TextButton(enabled = valid, onClick = { onOk(name.trim()) }) { Text(ok) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun PropsDialog(
    entry: RemoteEntry,
    loadOwner: suspend () -> String?,
    onDismiss: () -> Unit,
    onApply: (Int) -> Unit,
) {
    var perms by remember { mutableStateOf(entry.perms and 0x1FF) }
    var octal by remember { mutableStateOf("%03o".format(entry.perms and 0x1FF)) }
    var owner by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(entry.path) { owner = runCatching { loadOwner() }.getOrNull() }
    val high = entry.perms and 0xE00 // setuid/setgid/sticky не трогаем
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(entry.path, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                if (!entry.isDir) Text("Размер: ${sizeText(entry.size)} (${entry.size} байт)")
                Text("Изменён: ${dateText(entry.mtime)}")
                Text("Владелец: " + (owner ?: "${entry.uid}:${entry.gid}"))
                Row(Modifier.padding(top = 8.dp)) {
                    Text("", Modifier.width(72.dp))
                    listOf("чтение", "запись", "запуск").forEach {
                        Text(it, Modifier.width(64.dp), style = MaterialTheme.typography.labelSmall)
                    }
                }
                listOf("владелец" to 6, "группа" to 3, "прочие" to 0).forEach { (who, shift) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(who, Modifier.width(72.dp), style = MaterialTheme.typography.bodySmall)
                        for (bit in 2 downTo 0) {
                            val mask = 1 shl (shift + bit)
                            Box(Modifier.width(64.dp)) {
                                Checkbox(perms and mask != 0, { on ->
                                    perms = if (on) perms or mask else perms and mask.inv()
                                    octal = "%03o".format(perms)
                                })
                            }
                        }
                    }
                }
                OutlinedTextField(
                    octal,
                    { v ->
                        octal = v.filter { it in '0'..'7' }.take(3)
                        octal.toIntOrNull(8)?.takeIf { octal.length == 3 }?.let { perms = it }
                    },
                    label = { Text("Восьмерично") }, singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = perms != (entry.perms and 0x1FF), onClick = { onApply(high or perms) }) { Text("Применить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

fun sizeText(b: Long): String = when {
    b < 1024 -> "$b Б"
    b < 1024 * 1024 -> "%.1f КБ".format(b / 1024.0)
    b < 1024L * 1024 * 1024 -> "%.1f МБ".format(b / 1024.0 / 1024)
    else -> "%.2f ГБ".format(b / 1024.0 / 1024 / 1024)
}

private val dateFmt = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale("ru"))
fun dateText(sec: Long): String = dateFmt.format(Date(sec * 1000))

fun permsText(p: Int, dir: Boolean): String {
    val sb = StringBuilder(if (dir) "d" else "-")
    for (shift in intArrayOf(6, 3, 0)) {
        sb.append(if (p and (4 shl shift) != 0) 'r' else '-')
        sb.append(if (p and (2 shl shift) != 0) 'w' else '-')
        sb.append(if (p and (1 shl shift) != 0) 'x' else '-')
    }
    return sb.toString()
}
