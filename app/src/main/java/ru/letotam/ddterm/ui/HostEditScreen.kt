package ru.letotam.ddterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ru.letotam.ddterm.data.AuthKind
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.data.KeyMeta

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostEditScreen(
    initial: Host?,
    keys: List<KeyMeta>,
    hasSavedPassword: Boolean,
    onSave: (Host) -> Unit,
    onDelete: (Host) -> Unit,
    onForgetPassword: (Host) -> Unit,
    onBack: () -> Unit,
) {
    val base = initial ?: Host()
    var name by remember { mutableStateOf(base.name) }
    var address by remember { mutableStateOf(base.host) }
    var port by remember { mutableStateOf(base.port.toString()) }
    var user by remember { mutableStateOf(base.user) }
    var auth by remember { mutableStateOf(if (initial == null && keys.isNotEmpty()) AuthKind.KEY else base.auth) }
    var keyId by remember { mutableStateOf(base.keyId ?: keys.firstOrNull()?.id) }
    var savedPw by remember { mutableStateOf(hasSavedPassword) }
    var tags by remember { mutableStateOf(base.tags.joinToString(", ")) }

    val portNum = port.toIntOrNull()
    val valid = address.isNotBlank() && user.isNotBlank() && portNum != null && portNum in 1..65535 &&
        (auth == AuthKind.PASSWORD || keyId != null)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (initial == null) "Новый сервер" else "Сервер") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } },
                actions = {
                    if (initial != null) IconButton(onClick = { onDelete(initial) }) { Icon(Icons.Default.Delete, "Удалить") }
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
                address, { address = it.trim() }, Modifier.fillMaxWidth(),
                label = { Text("Адрес") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    user, { user = it.trim() }, Modifier.weight(2f),
                    label = { Text("Пользователь") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    port, { port = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f),
                    label = { Text("Порт") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = portNum == null || portNum !in 1..65535,
                )
            }
            OutlinedTextField(
                tags, { tags = it }, Modifier.fillMaxWidth(),
                label = { Text("Метки (через запятую, необязательно)") }, singleLine = true,
            )
            Text("Вход", style = MaterialTheme.typography.labelLarge)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = auth == AuthKind.KEY, onClick = { auth = AuthKind.KEY },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text("Ключ") }
                SegmentedButton(
                    selected = auth == AuthKind.PASSWORD, onClick = { auth = AuthKind.PASSWORD },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text("Пароль") }
            }
            if (auth == AuthKind.KEY) {
                if (keys.isEmpty()) {
                    Text(
                        "Ключей пока нет. Создайте или импортируйте ключ в разделе «Ключи».",
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    var open by remember { mutableStateOf(false) }
                    ExposedDropdownMenuBox(open, { open = it }) {
                        OutlinedTextField(
                            keys.firstOrNull { it.id == keyId }?.name ?: "Выберите ключ", {},
                            Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
                            readOnly = true, label = { Text("Ключ") },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
                        )
                        ExposedDropdownMenu(open, { open = false }) {
                            keys.forEach { k ->
                                DropdownMenuItem(text = { Text(k.name) }, onClick = { keyId = k.id; open = false })
                            }
                        }
                    }
                }
                Text(
                    "Если сервер не примет ключ, будет запрошен пароль.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    if (savedPw) "Пароль сохранён." else "Пароль спросим при подключении, его можно будет сохранить.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (savedPw && initial != null) {
                OutlinedButton(onClick = { onForgetPassword(initial); savedPw = false }) { Text("Забыть сохранённый пароль") }
            }
            Button(
                enabled = valid,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    onSave(base.copy(
                        name = name.trim(), host = address, port = portNum ?: 22, user = user,
                        auth = auth, keyId = if (auth == AuthKind.KEY) keyId else base.keyId,
                        tags = parseTags(tags),
                        identityHint = if (auth == AuthKind.KEY && keyId != null) null else base.identityHint,
                    ))
                },
            ) { Text("Сохранить") }
        }
    }
}
