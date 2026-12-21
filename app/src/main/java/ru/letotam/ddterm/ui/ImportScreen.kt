package ru.letotam.ddterm.ui

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.letotam.ddterm.App
import ru.letotam.ddterm.data.AuthKind
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.data.Keys
import ru.letotam.ddterm.data.SshConfig

/** Что экрану импорта нужно от активности. */
interface ImportActions {
    fun pickFolder(cb: (Uri) -> Unit)
    fun pickText(cb: (String) -> Unit)
    fun clipboardText(): String?
    /** Файлы папки: (имя файла, содержимое) для небольших файлов. */
    fun readFolder(uri: Uri): List<Pair<String, String>>
    fun unlock(action: () -> Unit)
    fun toast(s: String)
}

/** Ключ из папки и что с ним стало. */
private class FoundKey(val file: String, val text: String) {
    var status by mutableStateOf("")
    var done by mutableStateOf(false)
}

/** Строка импорта ssh_config. */
private class ConfigRow(val e: SshConfig.Entry, val duplicate: Boolean) {
    var checked by mutableStateOf(!duplicate)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(app: App, actions: ImportActions, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val keys by app.store.keys.collectAsState()
    val hosts by app.store.hosts.collectAsState()
    var busy by remember { mutableStateOf(false) }

    // ── ключи ──
    val found = remember { mutableStateListOf<FoundKey>() }
    var askPass by remember { mutableStateOf<FoundKey?>(null) }
    var passError by remember { mutableStateOf<String?>(null) }

    fun saveKey(k: FoundKey, pass: String?) {
        val meta = run {
            val names = app.store.keys.value.map { it.name }.toSet()
            val name = generateSequence(1) { it + 1 }.map { if (it == 1) k.file else "${k.file} ($it)" }.first { it !in names }
            app.keys.import(name, k.text, pass)
        }
        val linked = app.keys.linkHosts(k.file, meta)
        k.status = "импортирован" + if (linked > 0) ", привязан к серверам: $linked" else ""
        k.done = true
    }

    /** Следующий ключ, которому нужна парольная фраза. */
    fun nextPass() {
        askPass = found.firstOrNull { !it.done && it.status == NEED }
        passError = null
    }

    fun scanFolder(uri: Uri) {
        busy = true
        found.clear()
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val files = actions.readFolder(uri).filter { (_, t) -> Keys.looksPrivate(t) }
                    files.map { (name, text) ->
                        FoundKey(name, text).also { k ->
                            when (val p = app.keys.probe(text, null)) {
                                is Keys.Probe.Ok -> {
                                    val same = app.keys.existing(p.publicId)
                                    if (same != null) {
                                        val linked = app.keys.linkHosts(name, same)
                                        k.status = "уже есть («${same.name}»)" + if (linked > 0) ", привязан к серверам: $linked" else ""
                                        k.done = true
                                    } else runCatching { saveKey(k, null) }
                                        .onFailure { k.status = "ошибка: ${it.message}"; k.done = true }
                                }
                                Keys.Probe.NeedPassphrase -> k.status = NEED
                                is Keys.Probe.Invalid -> { k.status = "не прочитан: ${p.reason}"; k.done = true }
                            }
                        }
                    }
                }
            }
            busy = false
            res.onSuccess {
                found.addAll(it)
                if (it.isEmpty()) actions.toast("Закрытых ключей в папке не найдено")
                nextPass()
            }.onFailure { actions.toast("Папку не прочитать: ${it.message}") }
        }
    }

    // ── ssh_config ──
    val rows = remember { mutableStateListOf<ConfigRow>() }
    val notes = remember { mutableStateListOf<String>() }
    var defaultUser by remember { mutableStateOf("") }
    var batchTags by remember { mutableStateOf("") }

    fun loadConfig(text: String) {
        val r = SshConfig.parse(text)
        rows.clear(); notes.clear()
        notes.addAll(r.notes)
        rows.addAll(r.entries.map { e ->
            ConfigRow(e, hosts.any { it.host.equals(e.host, true) && it.port == e.port && (e.user == null || it.user == e.user) })
        })
        if (r.entries.isEmpty()) actions.toast("Серверов в файле не найдено")
    }

    val needUser = rows.any { it.checked && it.e.user == null }
    val chosen = rows.count { it.checked }

    fun importHosts() {
        val tags = parseTags(batchTags)
        val list = rows.filter { it.checked }.map { row ->
            val e = row.e
            val key = e.identityName?.let { n -> keys.firstOrNull { it.name == n } }
            Host(
                name = e.alias, host = e.host, port = e.port,
                user = e.user ?: defaultUser.trim(),
                auth = if (key != null) AuthKind.KEY else AuthKind.PASSWORD,
                keyId = key?.id,
                tags = tags,
                identityHint = if (key == null) e.identityName else null,
            )
        }
        app.store.saveHosts(list)
        actions.toast("Импортировано серверов: ${list.size}")
        rows.clear(); notes.clear()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Импорт") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                SectionTitle("Ключи из папки")
                Text(
                    "Выберите папку с ключами (например, скопированную ~/.ssh). Закрытые ключи будут " +
                        "импортированы, для защищённых спросим парольную фразу. Серверы из ssh_config, " +
                        "ждущие ключ, получат его по имени файла.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    enabled = !busy,
                    onClick = { actions.unlock { actions.pickFolder(::scanFolder) } },
                    modifier = Modifier.padding(top = 8.dp),
                ) { Text("Выбрать папку") }
            }
            items(found, key = { "k" + it.file }) { k ->
                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(k.file, fontFamily = FontFamily.Monospace)
                    Text(
                        k.status, style = MaterialTheme.typography.bodySmall,
                        color = if (k.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (busy) item { CircularProgressIndicator(Modifier.padding(16.dp)) }
            item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
            item {
                SectionTitle("Серверы из ~/.ssh/config")
                Text(
                    "Берутся Host, HostName, User, Port и IdentityFile; «Host *» — значения по умолчанию.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { actions.pickText(::loadConfig) }) { Text("Из файла") }
                    OutlinedButton(onClick = {
                        val t = actions.clipboardText()
                        if (t.isNullOrBlank()) actions.toast("Буфер обмена пуст") else loadConfig(t)
                    }) { Text("Из буфера") }
                }
            }
            items(notes) { n -> Text("• $n", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            items(rows, key = { "h" + it.e.alias }) { row ->
                val e = row.e
                val key = e.identityName?.let { n -> keys.firstOrNull { it.name == n } }
                Row(
                    Modifier.fillMaxWidth().clickable { row.checked = !row.checked },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(row.checked, { row.checked = it })
                    Column(Modifier.weight(1f)) {
                        Text(e.alias)
                        Text(
                            (e.user ?: "?") + "@" + e.host + if (e.port != 22) ":${e.port}" else "",
                            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                        )
                        val info = buildList {
                            if (row.duplicate) add("уже есть")
                            when {
                                e.identityName == null -> add("вход по паролю")
                                key != null -> add("ключ «${key.name}»")
                                else -> add("ключа ${e.identityName} нет — привяжется при импорте ключей")
                            }
                            if (e.unsupported.isNotEmpty()) add("не поддерживается: " + e.unsupported.joinToString(", "))
                        }
                        Text(info.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (rows.isNotEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                    if (needUser) OutlinedTextField(
                        defaultUser, { defaultUser = it }, Modifier.fillMaxWidth(),
                        label = { Text("Пользователь, где он не указан") }, singleLine = true,
                    )
                    OutlinedTextField(
                        batchTags, { batchTags = it }, Modifier.fillMaxWidth(),
                        label = { Text("Метки для импортируемых (необязательно)") }, singleLine = true,
                    )
                    Button(
                        enabled = chosen > 0 && (!needUser || defaultUser.isNotBlank()),
                        onClick = ::importHosts,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                    ) { Text("Импортировать ($chosen)") }
                }
            }
        }
    }

    askPass?.let { k ->
        var pass by remember(k.file) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Парольная фраза") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Ключ «${k.file}» защищён.")
                    OutlinedTextField(
                        pass, { pass = it }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        isError = passError != null,
                        supportingText = passError?.let { { Text(it) } },
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = pass.isNotEmpty() && !busy, onClick = {
                    busy = true
                    scope.launch {
                        val p = pass
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                when (val r = app.keys.probe(k.text, p)) {
                                    is Keys.Probe.Ok -> {
                                        val same = app.keys.existing(r.publicId)
                                        if (same != null) {
                                            app.keys.linkHosts(k.file, same)
                                            k.status = "уже есть («${same.name}»)"; k.done = true
                                        } else saveKey(k, p)
                                        null
                                    }
                                    is Keys.Probe.Invalid -> r.reason
                                    Keys.Probe.NeedPassphrase -> "нужна парольная фраза"
                                }
                            }
                        }
                        busy = false
                        res.onSuccess { err -> if (err == null) nextPass() else passError = err }
                            .onFailure { passError = it.message ?: "ошибка" }
                    }
                }) { Text("Импортировать") }
            },
            dismissButton = {
                TextButton(onClick = { k.status = "пропущен"; k.done = true; nextPass() }) { Text("Пропустить") }
            },
        )
    }
}

private const val NEED = "нужна парольная фраза"
