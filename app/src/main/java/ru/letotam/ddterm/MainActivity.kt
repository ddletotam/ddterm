package ru.letotam.ddterm

import android.Manifest
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import ru.letotam.ddterm.files.ExternalEdits
import ru.letotam.ddterm.files.LocalFiles
import ru.letotam.ddterm.files.RemoteEntry
import ru.letotam.ddterm.files.TextFiles
import ru.letotam.ddterm.ssh.Connector
import ru.letotam.ddterm.data.Snippet
import ru.letotam.ddterm.ui.EditorScreen
import ru.letotam.ddterm.ui.ImportActions
import ru.letotam.ddterm.ui.ImportScreen
import ru.letotam.ddterm.ui.SnippetEditScreen
import ru.letotam.ddterm.ui.SnippetsScreen
import ru.letotam.ddterm.ui.FilesActions
import ru.letotam.ddterm.ui.FilesScreen
import ru.letotam.ddterm.ui.TerminalPane
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.letotam.ddterm.data.AuthKind
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.data.KeyMeta
import ru.letotam.ddterm.ssh.SshSession
import ru.letotam.ddterm.ui.HostEditScreen
import ru.letotam.ddterm.ui.HostsScreen
import ru.letotam.ddterm.ui.KeysScreen
import ru.letotam.ddterm.ui.Palette
import ru.letotam.ddterm.ui.PromptDialog
import ru.letotam.ddterm.ui.TerminalScreen

class MainActivity : ComponentActivity() {

    private sealed class Screen {
        data object Hosts : Screen()
        data class EditHost(val host: Host?) : Screen()
        data object Keys : Screen()
        data class Term(val sessionId: Int) : Screen()
        data class Files(val host: Host, val back: Screen) : Screen()
        data class Snippets(val back: Screen) : Screen()
        data class EditSnippet(val snippet: Snippet?, val back: Screen) : Screen()
        data object Import : Screen()
        data class Editor(val host: Host, val path: String, val back: Screen) : Screen()
    }

    /** Правка во внешнем приложении вернулась изменённой — спросить. */
    private var pendingEdit by mutableStateOf<ExternalEdits.Rec?>(null)
    private var editConflict by mutableStateOf<ExternalEdits.Rec?>(null)

    private var screen by mutableStateOf<Screen>(Screen.Hosts)
    private val scope: CoroutineScope = MainScope()
    private var pickedText: ((String) -> Unit)? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val text = runCatching {
            contentResolver.openInputStream(uri)?.use { it.readBytes().take(64 * 1024).toByteArray() }
                ?.toString(Charsets.UTF_8)
        }.getOrNull()
        if (text != null) pickedText?.invoke(text) else toast("Не удалось прочитать файл")
    }

    private var onPickedFiles: ((List<Uri>) -> Unit)? = null
    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onPickedFiles?.invoke(uris)
    }
    private var onPickedFolder: ((Uri) -> Unit)? = null
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onPickedFolder?.invoke(uri)
    }
    private var onSaveAs: ((Uri) -> Unit)? = null
    private val saveAs = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        if (uri != null) onSaveAs?.invoke(uri)
    }

    private val filesActions = object : FilesActions {
        override fun pickFiles(cb: (List<Uri>) -> Unit) { onPickedFiles = cb; pickFiles.launch(arrayOf("*/*")) }
        override fun pickFolder(cb: (Uri) -> Unit) { onPickedFolder = cb; pickFolder.launch(null) }
        override fun saveAs(name: String, cb: (Uri) -> Unit) { onSaveAs = cb; saveAs.launch(name) }
        override fun openExternal(host: Host, entry: RemoteEntry) = this@MainActivity.openExternal(host, entry)
        override fun openEditor(host: Host, path: String) { screen = Screen.Editor(host, path, screen) }
        override fun describe(uri: Uri) = LocalFiles.describe(this@MainActivity, uri)
        override fun walkTree(uri: Uri) = LocalFiles.walkTree(this@MainActivity, uri)
        override fun toast(s: String) = this@MainActivity.toast(s)
        override fun unlockFor(host: Host, action: () -> Unit) {
            if (needsSecrets(host)) unlockThen(action) else action()
        }
    }

    private val importActions = object : ImportActions {
        override fun pickFolder(cb: (Uri) -> Unit) = filesActions.pickFolder(cb)
        override fun pickText(cb: (String) -> Unit) { pickedText = cb; pickFile.launch(arrayOf("*/*")) }
        override fun clipboardText(): String? =
            getSystemService(ClipboardManager::class.java).primaryClip
                ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString()
        override fun readFolder(uri: Uri): List<Pair<String, String>> =
            LocalFiles.walkTree(this@MainActivity, uri)
                .filter { !it.isDir && it.size in 1..64 * 1024 && !it.relPath.endsWith(".pub") }
                .mapNotNull { src ->
                    runCatching {
                        contentResolver.openInputStream(src.uri)?.use { it.readBytes() }?.toString(Charsets.UTF_8)
                    }.getOrNull()?.let { src.relPath.substringAfterLast('/') to it }
                }
        override fun unlock(action: () -> Unit) = unlockThen(action)
        override fun toast(s: String) = this@MainActivity.toast(s)
    }

    private val prefs by lazy { getSharedPreferences("ui", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        val a = app
        // Вернулись из уведомления при открытых сессиях — сразу в терминал.
        a.sessions.list.value.lastOrNull()?.let { screen = Screen.Term(it.id) }

        scope.launch { a.transfers.events.collect { toast(it.text) } }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF5FD75F),
                background = Color(Palette.BACKGROUND),
                surface = Color(Palette.BACKGROUND),
            )) {
                val hosts by a.store.hosts.collectAsState()
                val keys by a.store.keys.collectAsState()
                val sessions by a.sessions.list.collectAsState()
                val prompt by a.sessions.prompts.current.collectAsState()
                val snippets by a.store.snippets.collectAsState()

                Box(Modifier.fillMaxSize().background(Color(Palette.BACKGROUND)).safeDrawingPadding()) {
                    when (val s = screen) {
                        Screen.Hosts -> HostsScreen(
                            hosts = hosts,
                            sessions = sessions,
                            onConnect = ::connect,
                            onEdit = { screen = Screen.EditHost(it) },
                            onKeys = { screen = Screen.Keys },
                            onSession = { screen = Screen.Term(it.id) },
                            onFiles = { h -> openFiles(h, Screen.Hosts) },
                            onSnippets = { screen = Screen.Snippets(Screen.Hosts) },
                            onImport = { screen = Screen.Import },
                        )
                        is Screen.EditHost -> {
                            BackHandler { screen = Screen.Hosts }
                            HostEditScreen(
                                initial = s.host,
                                keys = keys,
                                hasSavedPassword = s.host?.let { a.vault.has(it.passwordSecret) } ?: false,
                                onSave = { a.store.saveHost(it); screen = Screen.Hosts },
                                onDelete = {
                                    a.vault.remove(it.passwordSecret)
                                    a.store.forgetHostKey(it.host, it.port)
                                    a.store.deleteHost(it.id)
                                    screen = Screen.Hosts
                                },
                                onForgetPassword = { a.vault.remove(it.passwordSecret) },
                                onBack = { screen = Screen.Hosts },
                            )
                        }
                        Screen.Keys -> {
                            BackHandler { screen = Screen.Hosts }
                            KeysScreen(
                                keys = keys,
                                defaultName = run {
                                    val base = "ddterm-" + Build.MODEL.replace(' ', '-')
                                    val names = keys.map { it.name }.toSet()
                                    generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }
                                        .first { it !in names }
                                },
                                usedBy = { k -> hosts.filter { it.auth == AuthKind.KEY && it.keyId == k.id }.map { it.title } },
                                onGenerate = ::generateKey,
                                onImport = ::importKey,
                                onPickFile = { cb -> pickedText = cb; pickFile.launch(arrayOf("*/*")) },
                                onCopy = ::copyPublicKey,
                                onShare = ::sharePublicKey,
                                onDelete = { a.keys.delete(it) },
                                onBack = { screen = Screen.Hosts },
                            )
                        }
                        is Screen.Term -> {
                            val cur = sessions.firstOrNull { it.id == s.sessionId }
                            if (cur == null) {
                                screen = sessions.lastOrNull()?.let { Screen.Term(it.id) } ?: Screen.Hosts
                            } else {
                                BackHandler { screen = Screen.Hosts }
                                TerminalScreen(
                                    sessions = sessions,
                                    current = cur,
                                    fontSize = prefs.getFloat("font", 13f),
                                    onFontSize = { prefs.edit().putFloat("font", it).apply() },
                                    onSelect = { screen = Screen.Term(it.id) },
                                    onClose = { a.sessions.close(it.id) },
                                    onReconnect = { reconnect(it) },
                                    onNew = { screen = Screen.Hosts },
                                    onFiles = { openFiles(it.host, Screen.Term(it.id)) },
                                    snippets = snippets,
                                    onManageSnippets = { screen = Screen.Snippets(Screen.Term(cur.id)) },
                                )
                            }
                        }
                        is Screen.Files -> {
                            BackHandler { screen = s.back }
                            val session = sessions.lastOrNull { it.host.id == s.host.id }
                            FilesScreen(
                                app = a,
                                host = s.host,
                                session = session,
                                actions = filesActions,
                                onOpenTerminal = {
                                    val ses = session ?: a.sessions.open(s.host)
                                    if (resources.configuration.screenWidthDp < 600) screen = Screen.Term(ses.id)
                                },
                                onBack = { screen = s.back },
                                terminal = {
                                    if (session != null) TerminalPane(
                                        current = session,
                                        fontSize = prefs.getFloat("font", 13f),
                                        onFontSize = { prefs.edit().putFloat("font", it).apply() },
                                        onClose = { a.sessions.close(it.id) },
                                        onReconnect = { reconnect(it) },
                                        modifier = Modifier.fillMaxSize(),
                                        autoKeyboard = false,
                                        snippets = snippets,
                                        onManageSnippets = { screen = Screen.Snippets(s) },
                                    )
                                },
                            )
                        }
                        is Screen.Snippets -> {
                            BackHandler { screen = s.back }
                            SnippetsScreen(
                                snippets = snippets, hosts = hosts,
                                onEdit = { screen = Screen.EditSnippet(it, s) },
                                onBack = { screen = s.back },
                            )
                        }
                        is Screen.EditSnippet -> {
                            BackHandler { screen = s.back }
                            SnippetEditScreen(
                                initial = s.snippet, hosts = hosts,
                                knownTags = hosts.flatMap { it.tags }.distinct().sorted(),
                                onSave = { a.store.saveSnippet(it); screen = s.back },
                                onDelete = { a.store.deleteSnippet(it.id); screen = s.back },
                                onBack = { screen = s.back },
                            )
                        }
                        Screen.Import -> {
                            BackHandler { screen = Screen.Hosts }
                            ImportScreen(app = a, actions = importActions, onBack = { screen = Screen.Hosts })
                        }
                        is Screen.Editor -> EditorScreen(
                            app = a, host = s.host, path = s.path, toast = ::toast,
                            unlock = ::unlockEditor,
                            onBack = { screen = s.back },
                        )
                    }
                    pendingEdit?.let { rec ->
                        AlertDialog(
                            onDismissRequest = {},
                            title = { Text("«${rec.name}» изменён") },
                            text = { Text("Загрузить изменения на ${rec.host.title}?\n${rec.remotePath}") },
                            confirmButton = { TextButton(onClick = { pendingEdit = null; uploadEdit(rec, false) }) { Text("Загрузить") } },
                            dismissButton = { TextButton(onClick = { pendingEdit = null; a.edits.dismiss(rec); checkEdits() }) { Text("Не загружать") } },
                        )
                    }
                    editConflict?.let { rec ->
                        AlertDialog(
                            onDismissRequest = {},
                            title = { Text("Файл изменился на сервере") },
                            text = { Text("Пока вы правили «${rec.name}», его изменили на сервере. Записать вашу версию поверх?") },
                            confirmButton = { TextButton(onClick = { editConflict = null; uploadEdit(rec, true) }) { Text("Перезаписать") } },
                            dismissButton = { TextButton(onClick = { editConflict = null; a.edits.dismiss(rec); checkEdits() }) { Text("Отмена") } },
                        )
                    }
                    prompt?.let { PromptDialog(it) }
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        checkEdits()
    }

    // ───────────────────────── Действия ─────────────────────────

    private fun unlockEditor(action: () -> Unit) {
        val h = (screen as? Screen.Editor)?.host ?: return
        filesActions.unlockFor(h, action)
    }

    private fun needsSecrets(h: Host) = h.auth == AuthKind.KEY || app.vault.has(h.passwordSecret)

    private fun openFiles(h: Host, back: Screen) {
        val connected = app.sessions.list.value.any { it.host.id == h.id && it.connectedClient != null }
        val go = { screen = Screen.Files(h, back) }
        if (!connected && needsSecrets(h)) unlockThen(go) else go()
    }

    private fun openExternal(host: Host, entry: RemoteEntry) {
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val r = app.remotes.acquire(host)
                    try { app.edits.prepare(r, entry) } finally { app.remotes.release(r) }
                }
            }
            res.onSuccess { (_, uri) ->
                val ext = entry.name.substringAfterLast('.', "").lowercase()
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "text/plain"
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                val edit = Intent(Intent.ACTION_EDIT).setDataAndType(uri, mime).addFlags(flags)
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(flags)
                // Редакторов может не быть — тогда хотя бы просмотр.
                val canEdit = packageManager.queryIntentActivities(edit, 0).isNotEmpty()
                val canView = packageManager.queryIntentActivities(view, 0).isNotEmpty()
                when {
                    canEdit -> startActivity(Intent.createChooser(edit, "Править «${entry.name}»"))
                    canView -> startActivity(Intent.createChooser(view, "Открыть «${entry.name}»"))
                    else -> toast("Нет приложения для этого файла")
                }
            }.onFailure { toast("Не открыть: ${Connector.describe(it)}") }
        }
    }

    private fun checkEdits() {
        if (pendingEdit != null || editConflict != null) return
        pendingEdit = app.edits.changed().firstOrNull()
    }

    private fun uploadEdit(rec: ExternalEdits.Rec, force: Boolean) {
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val r = app.remotes.acquire(rec.host)
                    try { app.edits.upload(r, rec, force) } finally { app.remotes.release(r) }
                }
            }
            res.onSuccess {
                when (it) {
                    is TextFiles.Saved.Ok -> { toast("«${rec.name}» загружен на сервер"); checkEdits() }
                    is TextFiles.Saved.Conflict -> editConflict = rec
                }
            }.onFailure { toast("Не загружено: ${Connector.describe(it)}"); app.edits.dismiss(rec) }
        }
    }

    private fun connect(h: Host) {
        val go = { screen = Screen.Term(app.sessions.open(h).id) }
        if (needsSecrets(h)) unlockThen(go) else go()
    }

    private fun reconnect(s: SshSession) {
        val needsSecrets = s.host.auth == AuthKind.KEY || app.vault.has(s.host.passwordSecret)
        if (needsSecrets) unlockThen { s.start() } else s.start()
    }

    private fun generateKey(name: String, rsa: Boolean) = unlockThen {
        scope.launch {
            val r = withContext(Dispatchers.Default) {
                runCatching { if (rsa) app.keys.generateRsa(name) else app.keys.generateEd25519(name) }
            }
            r.onSuccess { copyPublicKey(it) }.onFailure { Log.w(TAG, "генерация ключа", it); toast("Ключ не создан: ${it.message}") }
        }
    }

    private fun importKey(name: String, text: String, pass: String?) = unlockThen {
        scope.launch {
            val r = withContext(Dispatchers.Default) { runCatching { app.keys.import(name, text, pass) } }
            r.onSuccess { toast("Ключ «${it.name}» импортирован") }
                .onFailure { Log.w(TAG, "импорт ключа", it); toast("Ключ не импортирован: ${it.message}") }
        }
    }

    private fun copyPublicKey(k: KeyMeta) {
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("ssh public key", k.publicKey))
        toast("Открытый ключ «${k.name}» скопирован")
    }

    private fun sharePublicKey(k: KeyMeta) {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, k.publicKey)
        startActivity(Intent.createChooser(i, "Открытый ключ"))
    }

    /** Подтверждение отпечатком или кодом, если хранилище секретов закрыто. */
    private fun unlockThen(action: () -> Unit) {
        val locked = try {
            app.vault.needsUnlock()
        } catch (e: Exception) {
            Log.w(TAG, "хранилище", e)
            toast("Хранилище ключей недоступно: ${e.message}")
            return
        }
        if (!locked) { action(); return }
        val b = BiometricPrompt.Builder(this)
            .setTitle("ddterm")
            .setSubtitle("Доступ к паролям и ключам")
        if (Build.VERSION.SDK_INT >= 30) {
            b.setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
        }
        b.build().authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = action()
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                    errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                ) toast(errString.toString())
            }
        })
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object { private const val TAG = "ddterm" }
}
