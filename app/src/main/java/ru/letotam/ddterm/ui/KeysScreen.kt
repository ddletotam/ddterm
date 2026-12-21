package ru.letotam.ddterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.letotam.ddterm.data.KeyKind
import ru.letotam.ddterm.data.KeyMeta

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeysScreen(
    keys: List<KeyMeta>,
    defaultName: String,
    usedBy: (KeyMeta) -> List<String>,
    onGenerate: (name: String, rsa: Boolean) -> Unit,
    onImport: (name: String, text: String, passphrase: String?) -> Unit,
    onPickFile: (onText: (String) -> Unit) -> Unit,
    onCopy: (KeyMeta) -> Unit,
    onShare: (KeyMeta) -> Unit,
    onDelete: (KeyMeta) -> Unit,
    onBack: () -> Unit,
) {
    var generate by remember { mutableStateOf<Boolean?>(null) } // null — закрыт, true — RSA
    var import by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<KeyMeta?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ключи") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            LazyColumn(Modifier.weight(1f)) {
                if (keys.isEmpty()) item {
                    Text(
                        "Ключей нет. Создайте ключ ed25519 и добавьте его открытую часть " +
                            "в ~/.ssh/authorized_keys на сервере.",
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(keys, key = { it.id }) { k ->
                    ListItem(
                        headlineContent = { Text(k.name) },
                        supportingContent = {
                            Column {
                                Text(kindText(k.kind) + " · " + k.publicKey.substringBefore(' '))
                                Text(
                                    k.publicKey.substringAfter(' ').substringBefore(' '),
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        trailingContent = {
                            Row {
                                IconButton(onClick = { onCopy(k) }) { Icon(Icons.Default.ContentCopy, "Копировать открытый ключ") }
                                IconButton(onClick = { onShare(k) }) { Icon(Icons.Default.Share, "Отправить открытый ключ") }
                                IconButton(onClick = { deleting = k }) { Icon(Icons.Default.Delete, "Удалить") }
                            }
                        },
                    )
                }
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { generate = false }, Modifier.fillMaxWidth()) { Text("Создать ключ ed25519") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { generate = true }, Modifier.weight(1f)) { Text("Создать RSA") }
                    OutlinedButton(onClick = { import = true }, Modifier.weight(1f)) { Text("Импортировать") }
                }
            }
        }
    }

    generate?.let { rsa ->
        var name by remember { mutableStateOf(defaultName) }
        AlertDialog(
            onDismissRequest = { generate = null },
            title = { Text(if (rsa) "Новый ключ RSA 3072" else "Новый ключ ed25519") },
            text = {
                OutlinedTextField(name, { name = it }, label = { Text("Название") }, singleLine = true)
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = { onGenerate(name.trim(), rsa); generate = null }) { Text("Создать") }
            },
            dismissButton = { TextButton(onClick = { generate = null }) { Text("Отмена") } },
        )
    }

    if (import) {
        var name by remember { mutableStateOf("") }
        var text by remember { mutableStateOf("") }
        var pass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { import = false },
            title = { Text("Импорт закрытого ключа") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Название") }, singleLine = true)
                    OutlinedTextField(
                        text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 220.dp),
                        label = { Text("Текст ключа") },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                    OutlinedButton(onClick = { onPickFile { text = it } }) { Text("Выбрать файл") }
                    OutlinedTextField(
                        pass, { pass = it }, label = { Text("Пароль ключа, если есть") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank() && (text.contains("PRIVATE KEY") || text.startsWith("PuTTY")),
                    onClick = { onImport(name.trim(), text, pass.ifEmpty { null }); import = false },
                ) { Text("Импортировать") }
            },
            dismissButton = { TextButton(onClick = { import = false }) { Text("Отмена") } },
        )
    }

    deleting?.let { k ->
        val users = usedBy(k)
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить ключ «${k.name}»?") },
            text = {
                Text(
                    "Закрытая часть будет удалена с телефона, восстановить её нельзя." +
                        if (users.isNotEmpty()) "\n\nКлюч используется: ${users.joinToString()}." else "",
                )
            },
            confirmButton = { TextButton(onClick = { onDelete(k); deleting = null }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } },
        )
    }
}

private fun kindText(k: KeyKind) = when (k) {
    KeyKind.ED25519 -> "Создан на телефоне"
    KeyKind.RSA -> "Создан на телефоне"
    KeyKind.IMPORTED -> "Импортирован"
}
