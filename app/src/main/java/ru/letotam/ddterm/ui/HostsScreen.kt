package ru.letotam.ddterm.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.ssh.SshSession

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostsScreen(
    hosts: List<Host>,
    sessions: List<SshSession>,
    onConnect: (Host) -> Unit,
    onEdit: (Host?) -> Unit,
    onKeys: () -> Unit,
    onSession: (SshSession) -> Unit,
    onFiles: (Host) -> Unit,
    onSnippets: () -> Unit,
    onImport: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ddterm") },
                actions = {
                    IconButton(onClick = onSnippets) { Icon(Icons.Default.Code, "Сниппеты") }
                    IconButton(onClick = onKeys) { Icon(Icons.Default.Key, "Ключи") }
                    IconButton(onClick = onImport) { Icon(Icons.Default.SystemUpdateAlt, "Импорт") }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { onEdit(null) }) { Icon(Icons.Default.Add, "Добавить сервер") }
        },
    ) { pad ->
        if (hosts.isEmpty() && sessions.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                Text(
                    "Добавьте сервер кнопкой + или импортируйте ~/.ssh/config кнопкой вверху.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(32.dp),
                )
            }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            if (sessions.isNotEmpty()) {
                item { SectionTitle("Открытые сессии") }
                items(sessions, key = { "s" + it.id }) { s ->
                    val st by s.state.collectAsState()
                    ListItem(
                        modifier = Modifier.clickable { onSession(s) },
                        leadingContent = { Icon(Icons.Default.Terminal, null) },
                        headlineContent = { Text(s.host.title) },
                        supportingContent = { Text(stateText(st)) },
                    )
                }
                item { HorizontalDivider() }
                item { SectionTitle("Серверы") }
            }
            items(hosts, key = { it.id }) { h ->
                ListItem(
                    modifier = Modifier.clickable { onConnect(h) },
                    headlineContent = { Text(h.title) },
                    supportingContent = {
                        Text(h.address + if (h.tags.isNotEmpty()) "  " + h.tags.joinToString(" ") { "#$it" } else "")
                    },
                    trailingContent = {
                        Row {
                            IconButton(onClick = { onFiles(h) }) { Icon(Icons.Default.Folder, "Файлы") }
                            IconButton(onClick = { onEdit(h) }) { Icon(Icons.Default.Edit, "Изменить") }
                        }
                    },
                )
            }
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

fun stateText(s: SshSession.State) = when (s) {
    SshSession.State.Connecting -> "Подключение…"
    SshSession.State.Connected -> "Подключено"
    is SshSession.State.Closed -> s.reason?.let { "Закрыто: $it" } ?: "Закрыто"
}
