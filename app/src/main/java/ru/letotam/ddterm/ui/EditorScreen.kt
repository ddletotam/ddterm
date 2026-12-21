package ru.letotam.ddterm.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.letotam.ddterm.App
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.files.Remote
import ru.letotam.ddterm.files.TextFiles
import ru.letotam.ddterm.ssh.Connector

/** Просмотр и правка текстового файла на сервере. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    app: App,
    host: Host,
    path: String,
    toast: (String) -> Unit,
    unlock: (() -> Unit) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var remote by remember { mutableStateOf<Remote?>(null) }
    var text by remember { mutableStateOf<String?>(null) }
    var original by remember { mutableStateOf("") }
    var mtime by remember { mutableLongStateOf(0L) }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var wrap by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val name = path.substringAfterLast('/')
    val dirty = text != null && text != original

    DisposableEffect(host.id, path) {
        var acquired: Remote? = null
        val job = scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val r = app.remotes.acquire(host)
                    acquired = r
                    r to TextFiles.load(r, path)
                }
            }
            res.onSuccess { (r, loaded) ->
                remote = r
                when (loaded) {
                    is TextFiles.Loaded.Text -> { text = loaded.text; original = loaded.text; mtime = loaded.mtime }
                    is TextFiles.Loaded.TooBig -> error = "Файл слишком большой (${sizeText(loaded.size)}). Редактор открывает файлы до ${sizeText(TextFiles.MAX_SIZE)}."
                    TextFiles.Loaded.Binary -> error = "Это не текстовый файл."
                    TextFiles.Loaded.NotUtf8 -> error = "Файл не в кодировке UTF-8 — редактор его не откроет, чтобы не испортить."
                }
            }.onFailure { error = Connector.describe(it) }
        }
        onDispose {
            job.cancel()
            (remote ?: acquired)?.let { r -> Thread { app.remotes.release(r) }.start() }
        }
    }

    /** Выполнить с живым соединением: при обрыве — переподключиться. */
    fun withLive(block: (Remote) -> Unit) {
        val old = remote ?: return
        if (old.alive) return block(old)
        unlock {
            saving = true
            scope.launch {
                val res = withContext(Dispatchers.IO) { runCatching { app.remotes.acquire(host) } }
                saving = false
                res.onSuccess { n ->
                    Thread { app.remotes.release(old) }.start()
                    remote = n
                    block(n)
                }.onFailure { toast("Не подключиться: ${Connector.describe(it)}") }
            }
        }
    }

    fun doSave(r: Remote, force: Boolean) {
        val t = text ?: return
        saving = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching { TextFiles.save(r, path, t.toByteArray(Charsets.UTF_8), mtime, force) }
            }
            saving = false
            res.onSuccess {
                when (it) {
                    is TextFiles.Saved.Ok -> { mtime = it.mtime; original = t; toast("Сохранено") }
                    is TextFiles.Saved.Conflict -> conflict = true
                }
            }.onFailure { toast("Не сохранено: ${Connector.describe(it)}") }
        }
    }

    fun save(force: Boolean) = withLive { r -> doSave(r, force) }

    BackHandler { if (dirty) leaving = true else onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(name + if (dirty) " •" else "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(host.title, style = MaterialTheme.typography.bodySmall)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (dirty) leaving = true else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад")
                    }
                },
                actions = {
                    IconButton(onClick = { wrap = !wrap }) { Icon(Icons.AutoMirrored.Filled.WrapText, "Перенос строк") }
                    if (text != null && !editing) IconButton(onClick = { editing = true }) { Icon(Icons.Default.Edit, "Править") }
                    if (editing) IconButton(enabled = dirty && !saving, onClick = { save(false) }) { Icon(Icons.Default.Save, "Сохранить") }
                },
            )
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            val t = text
            when {
                error != null -> Text(error!!, Modifier.align(Alignment.Center).padding(24.dp), color = MaterialTheme.colorScheme.error)
                t == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> {
                    val style = TextStyle(
                        fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val mod = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).let {
                        if (wrap) it else it.horizontalScroll(rememberScrollState())
                    }.padding(8.dp)
                    if (editing) {
                        BasicTextField(
                            value = t, onValueChange = { text = it },
                            modifier = mod, textStyle = style,
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        )
                    } else {
                        SelectionContainer(mod) { Text(t, style = style, softWrap = wrap) }
                    }
                }
            }
        }
    }

    if (conflict) AlertDialog(
        onDismissRequest = { conflict = false },
        title = { Text("Файл изменился на сервере") },
        text = { Text("Пока вы правили, файл на сервере изменили. Сохранить вашу версию поверх?") },
        confirmButton = { TextButton(onClick = { conflict = false; save(true) }) { Text("Перезаписать") } },
        dismissButton = { TextButton(onClick = { conflict = false }) { Text("Отмена") } },
    )

    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text("Изменения не сохранены") },
        text = { Text("Выйти без сохранения?") },
        confirmButton = { TextButton(onClick = { leaving = false; onBack() }) { Text("Выйти") } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text("Остаться") } },
    )
}
