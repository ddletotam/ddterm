package ru.letotam.ddterm.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import ru.letotam.ddterm.ssh.PasswordAnswer
import ru.letotam.ddterm.ssh.Prompt

/** Вопросы из потока соединения: ключ сервера и пароль. */
@Composable
fun PromptDialog(p: Prompt) {
    when (p) {
        is Prompt.HostKey -> HostKeyDialog(p)
        is Prompt.Password -> PasswordDialog(p)
    }
}

@Composable
private fun HostKeyDialog(p: Prompt.HostKey) {
    val where = if (p.port == 22) p.host else "${p.host}:${p.port}"
    AlertDialog(
        onDismissRequest = {},
        title = {
            Text(
                if (p.changed) "Ключ сервера изменился" else "Новый сервер",
                color = if (p.changed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (p.changed) {
                    Text(
                        "Сервер $where предъявил не тот ключ, что раньше. Так бывает после " +
                            "переустановки сервера, но так же выглядит и перехват соединения. " +
                            "Если не знаете причины — не подключайтесь.",
                    )
                } else {
                    Text("Первое подключение к $where. Сверьте отпечаток ключа с сервером:")
                }
                Text("${p.keyType}\n${p.fingerprint}", fontFamily = FontFamily.Monospace)
                Text(
                    "На сервере: ssh-keygen -lf /etc/ssh/ssh_host_*_key.pub",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { p.answer.complete(true) }) {
                Text(if (p.changed) "Доверять новому ключу" else "Доверять")
            }
        },
        dismissButton = {
            TextButton(onClick = { p.answer.complete(false) }) { Text("Отмена") }
        },
    )
}

@Composable
private fun PasswordDialog(p: Prompt.Password) {
    var pw by remember { mutableStateOf("") }
    var save by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(p.sessionTitle) },
        text = {
            Column {
                Text(p.text)
                OutlinedTextField(
                    pw, { pw = it },
                    Modifier.focusRequester(focus),
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { p.answer.complete(PasswordAnswer(pw, save)) }),
                )
                if (p.canSave) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(save, { save = it })
                    Text("Сохранить пароль")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { p.answer.complete(PasswordAnswer(pw, save)) }) { Text("Войти") }
        },
        dismissButton = {
            TextButton(onClick = { p.answer.complete(null) }) { Text("Отмена") }
        },
    )
}
