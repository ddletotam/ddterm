package ru.letotam.ddterm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.letotam.ddterm.data.Snippet
import ru.letotam.ddterm.ssh.SshSession
import ru.letotam.ddterm.term.Key
import ru.letotam.ddterm.term.Mods

@Composable
fun TerminalScreen(
    sessions: List<SshSession>,
    current: SshSession,
    fontSize: Float,
    onFontSize: (Float) -> Unit,
    onSelect: (SshSession) -> Unit,
    onClose: (SshSession) -> Unit,
    onReconnect: (SshSession) -> Unit,
    onNew: () -> Unit,
    onFiles: (SshSession) -> Unit,
    snippets: List<Snippet> = emptyList(),
    onManageSnippets: () -> Unit = {},
) {
    Column(Modifier.fillMaxSize().background(Color(Palette.BACKGROUND))) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ScrollableTabRow(
                selectedTabIndex = sessions.indexOf(current).coerceAtLeast(0),
                modifier = Modifier.weight(1f),
                edgePadding = 0.dp,
                containerColor = Color(Palette.BACKGROUND),
                contentColor = Color(0xFFE0E0E0),
            ) {
                sessions.forEach { s ->
                    Tab(
                        selected = s === current,
                        onClick = { onSelect(s) },
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(s.host.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                IconButton(onClick = { onClose(s) }, Modifier.padding(start = 4.dp).height(20.dp)) {
                                    Icon(Icons.Default.Close, "Закрыть сессию")
                                }
                            }
                        },
                    )
                }
            }
            IconButton(onClick = { onFiles(current) }) { Icon(Icons.Default.Folder, "Файлы", tint = Color(0xFFE0E0E0)) }
            IconButton(onClick = onNew) { Icon(Icons.Default.Add, "Новая сессия", tint = Color(0xFFE0E0E0)) }
        }
        TerminalPane(
            current, fontSize, onFontSize, onClose, onReconnect, Modifier.weight(1f),
            snippets = snippets, onManageSnippets = onManageSnippets,
        )
    }
}

/** Терминал одной сессии с панелью клавиш — без вкладок. */
@Composable
fun TerminalPane(
    current: SshSession,
    fontSize: Float,
    onFontSize: (Float) -> Unit,
    onClose: (SshSession) -> Unit,
    onReconnect: (SshSession) -> Unit,
    modifier: Modifier = Modifier,
    autoKeyboard: Boolean = true,
    snippets: List<Snippet> = emptyList(),
    onManageSnippets: () -> Unit = {},
) {
    var picking by remember { mutableStateOf(false) }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<TerminalView?>(null) }
    val state by current.state.collectAsState()

    Column(modifier.background(Color(Palette.BACKGROUND))) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val ctrlState = rememberUpdatedState(ctrl)
            val altState = rememberUpdatedState(alt)
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    TerminalView(ctx).also { v ->
                        v.setFont(fontSize)
                        v.onFontSizeChanged = onFontSize
                        view = v
                    }
                },
                update = { v ->
                    v.stickyMods = {
                        val m = Mods(ctrl = ctrlState.value, alt = altState.value)
                        ctrl = false
                        alt = false
                        m
                    }
                    if (v.session !== current) {
                        v.session = current
                        if (autoKeyboard) v.post { v.showKeyboard() }
                    }
                },
            )
            if (state is SshSession.State.Closed) {
                Row(
                    Modifier.align(Alignment.BottomCenter).padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(onClick = { onReconnect(current) }) { Text("Переподключить") }
                    OutlinedButton(onClick = { onClose(current) }) { Text("Закрыть") }
                }
            }
        }

        ExtraKeys(
            ctrl = ctrl, alt = alt,
            onCtrl = { ctrl = !ctrl }, onAlt = { alt = !alt },
            onKey = { view?.sendKey(it, Mods.NONE) },
            onText = { view?.sendText(it) },
            onPaste = { view?.paste() },
            onKeyboard = { view?.showKeyboard() },
            onSnippets = { picking = true },
        )
    }

    if (picking) SnippetPicker(
        snippets = snippetsFor(snippets, current.host),
        host = current.host,
        onSend = { t, run -> view?.sendSnippet(t, run) },
        onManage = onManageSnippets,
        onDismiss = { picking = false },
    )
}

/** Панель клавиш, которых нет на экранной клавиатуре. */
@Composable
private fun ExtraKeys(
    ctrl: Boolean, alt: Boolean,
    onCtrl: () -> Unit, onAlt: () -> Unit,
    onKey: (Key) -> Unit, onText: (String) -> Unit,
    onPaste: () -> Unit, onKeyboard: () -> Unit,
    onSnippets: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(Color(0xFF1C1C1C))) {
        Row(Modifier.fillMaxWidth()) {
            ExtraKey("ESC") { onKey(Key.ESCAPE) }
            ExtraKey("/") { onText("/") }
            ExtraKey("-") { onText("-") }
            ExtraKey("|") { onText("|") }
            ExtraKey("HOME") { onKey(Key.HOME) }
            ExtraKey("↑", repeat = true) { onKey(Key.UP) }
            ExtraKey("END") { onKey(Key.END) }
            ExtraKey("PGUP", repeat = true) { onKey(Key.PAGE_UP) }
            ExtraKey("≡") { onSnippets() }
            ExtraKey("⎘") { onPaste() }
        }
        Row(Modifier.fillMaxWidth()) {
            ExtraKey("TAB") { onKey(Key.TAB) }
            ExtraKey("CTRL", active = ctrl) { onCtrl() }
            ExtraKey("ALT", active = alt) { onAlt() }
            ExtraKey("~") { onText("~") }
            ExtraKey("←", repeat = true) { onKey(Key.LEFT) }
            ExtraKey("↓", repeat = true) { onKey(Key.DOWN) }
            ExtraKey("→", repeat = true) { onKey(Key.RIGHT) }
            ExtraKey("PGDN", repeat = true) { onKey(Key.PAGE_DOWN) }
            ExtraKey("*") { onText("*") }
            ExtraKey("⌨") { onKeyboard() }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.ExtraKey(
    label: String,
    active: Boolean = false,
    repeat: Boolean = false,
    onPress: () -> Unit,
) {
    val press by rememberUpdatedState(onPress)
    var down by remember { mutableStateOf(false) }
    Box(
        Modifier
            .weight(1f)
            .height(40.dp)
            .background(
                when {
                    active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                    down -> Color(0xFF3A3A3A)
                    else -> Color.Transparent
                },
            )
            .pointerInput(repeat) {
                coroutineScope {
                    val outer = this
                    awaitEachGesture {
                        awaitFirstDown()
                        down = true
                        press()
                        val job = if (repeat) outer.launch {
                            delay(400)
                            while (true) { press(); delay(50) }
                        } else null
                        waitForUpOrCancellation()
                        job?.cancel()
                        down = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color(0xFFE0E0E0), fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1)
    }
}
