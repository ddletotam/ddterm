package ru.letotam.ddterm

import android.Manifest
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
    }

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

                Box(Modifier.fillMaxSize().background(Color(Palette.BACKGROUND)).safeDrawingPadding()) {
                    when (val s = screen) {
                        Screen.Hosts -> HostsScreen(
                            hosts = hosts,
                            sessions = sessions,
                            onConnect = ::connect,
                            onEdit = { screen = Screen.EditHost(it) },
                            onKeys = { screen = Screen.Keys },
                            onSession = { screen = Screen.Term(it.id) },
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
                                )
                            }
                        }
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

    // ───────────────────────── Действия ─────────────────────────

    private fun connect(h: Host) {
        val needsSecrets = h.auth == AuthKind.KEY || app.vault.has(h.passwordSecret)
        val go = { screen = Screen.Term(app.sessions.open(h).id) }
        if (needsSecrets) unlockThen(go) else go()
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
