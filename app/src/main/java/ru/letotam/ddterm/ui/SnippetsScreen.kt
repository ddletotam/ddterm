package ru.letotam.ddterm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.data.Snippet
import ru.letotam.ddterm.data.Templates

/** Метки строкой «a, b» ↔ список. */
fun parseTags(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

/** Сниппеты для сервера: привязанные к нему — первыми. */
fun snippetsFor(all: List<Snippet>, host: Host?): List<Snippet> {
    val byTitle = compareBy<Snippet> { it.title.lowercase() }
    if (host == null) return all.sortedWith(byTitle)
    val (mine, rest) = all.partition { it.appliesTo(host) }
    return mine.sortedWith(byTitle) + rest.sortedWith(byTitle)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnippetsScreen(
    snippets: List<Snippet>,
    hosts: List<Host>,
    onEdit: (Snippet?) -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Сниппеты") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { onEdit(null) }) { Icon(Icons.Default.Add, "Новый сниппет") }
        },
    ) { pad ->
        if (snippets.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad).padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Сохраняйте частые команды и вставляйте их в терминал кнопкой ≡ на панели клавиш.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(snippetsFor(snippets, null), key = { it.id }) { sn ->
                ListItem(
                    modifier = Modifier.clickable { onEdit(sn) },
                    headlineContent = { Text(sn.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column {
                            Text(
                                sn.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                            )
                            scopeText(sn, hosts)?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    },
                )
            }
        }
    }
}

private fun scopeText(sn: Snippet, hosts: List<Host>): String? {
    val names = hosts.filter { it.id in sn.hostIds }.map { it.title } + sn.tags.map { "#$it" }
    return names.takeIf { it.isNotEmpty() }?.joinToString(", ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnippetEditScreen(
    initial: Snippet?,
    hosts: List<Host>,
    knownTags: List<String>,
    onSave: (Snippet) -> Unit,
    onDelete: (Snippet) -> Unit,
    onBack: () -> Unit,
) {
    val base = initial ?: Snippet()
    var name by remember { mutableStateOf(base.name) }
    var text by remember { mutableStateOf(base.text) }
    var tags by remember { mutableStateOf(base.tags.joinToString(", ")) }
    val hostIds = remember { mutableStateMapOf<String, Boolean>().apply { base.hostIds.forEach { put(it, true) } } }
    var confirmDelete by remember { mutableStateOf(false) }
    val vars = Templates.vars(text)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (initial == null) "Новый сниппет" else "Сниппет") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } },
                actions = {
                    if (initial != null) IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, "Удалить") }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Название (необязательно)") }, singleLine = true)
            OutlinedTextField(
                text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp),
                label = { Text("Команда") },
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
            )
            Text(
                if (vars.isEmpty()) "Подстановки: {{имя}} — значение спросим перед отправкой."
                else "Подстановки: " + vars.joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            Text("Показывать первым", style = MaterialTheme.typography.labelLarge)
            OutlinedTextField(
                tags, { tags = it }, Modifier.fillMaxWidth(),
                label = { Text("У серверов с метками (через запятую)") }, singleLine = true,
                supportingText = if (knownTags.isNotEmpty()) ({ Text("Есть метки: " + knownTags.joinToString(", ")) }) else null,
            )
            if (hosts.isNotEmpty()) Text("У серверов:", style = MaterialTheme.typography.bodyMedium)
            hosts.forEach { h ->
                Row(
                    Modifier.fillMaxWidth().clickable { hostIds[h.id] = hostIds[h.id] != true },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(hostIds[h.id] == true, { hostIds[h.id] = it })
                    Text(h.title)
                }
            }
            Button(
                enabled = text.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    onSave(base.copy(
                        name = name.trim(), text = text.trimEnd(),
                        hostIds = hostIds.filterValues { it }.keys.toList(),
                        tags = parseTags(tags),
                    ))
                },
            ) { Text("Сохранить") }
        }
    }

    if (confirmDelete && initial != null) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Удалить сниппет «${initial.title}»?") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete(initial) }) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Отмена") } },
    )
}

/** Последние значения подстановок — подставляются в следующий раз. */
private val lastValues = mutableMapOf<String, String>()

/**
 * Выбор сниппета в терминале. Нажатие — вставить, ▶ — выполнить (с Enter).
 * Подстановки спрашиваются перед отправкой.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnippetPicker(
    snippets: List<Snippet>,
    host: Host,
    onSend: (text: String, run: Boolean) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    var asking by remember { mutableStateOf<Pair<Snippet, Boolean>?>(null) }
    var filter by remember { mutableStateOf("") }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun pick(sn: Snippet, run: Boolean) {
        if (Templates.vars(sn.text).isEmpty()) { onSend(sn.text, run); onDismiss() }
        else asking = sn to run
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Сниппеты", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { onDismiss(); onManage() }) { Icon(Icons.Default.Settings, "Изменить список") }
        }
        if (snippets.size > 6) OutlinedTextField(
            filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            placeholder = { Text("Поиск") }, singleLine = true,
        )
        val shown = snippets.filter {
            filter.isBlank() || it.title.contains(filter, true) || it.text.contains(filter, true)
        }
        if (snippets.isEmpty()) {
            Text(
                "Сниппетов пока нет.",
                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { onDismiss(); onManage() }, Modifier.padding(horizontal = 8.dp)) { Text("Добавить") }
        }
        LazyColumn(Modifier.padding(bottom = 16.dp)) {
            items(shown, key = { it.id }) { sn ->
                ListItem(
                    modifier = Modifier.clickable { pick(sn, false) },
                    headlineContent = {
                        Text(
                            sn.title + if (sn.appliesTo(host)) "  •" else "",
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    },
                    supportingContent = {
                        if (sn.name.isNotBlank()) Text(
                            sn.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                        )
                    },
                    trailingContent = {
                        Row {
                            IconButton(onClick = { pick(sn, false) }) { Icon(Icons.Default.ContentPaste, "Вставить") }
                            IconButton(onClick = { pick(sn, true) }) { Icon(Icons.Default.PlayArrow, "Выполнить") }
                        }
                    },
                )
            }
        }
    }

    asking?.let { (sn, run) ->
        val vars = Templates.vars(sn.text)
        val values = remember(sn.id) { mutableStateMapOf<String, String>().apply { vars.forEach { put(it, lastValues[it] ?: "") } } }
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(sn.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    vars.forEach { v ->
                        OutlinedTextField(
                            values[v] ?: "", { values[v] = it },
                            label = { Text(v) }, singleLine = true,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    lastValues.putAll(values)
                    onSend(Templates.fill(sn.text, values), run)
                    asking = null
                    onDismiss()
                }) { Text(if (run) "Выполнить" else "Вставить") }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("Отмена") } },
        )
    }
}
