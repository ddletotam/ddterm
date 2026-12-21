package ru.letotam.ddterm

import android.app.Application
import android.content.Intent
import org.bouncycastle.jce.provider.BouncyCastleProvider
import ru.letotam.ddterm.data.Keys
import ru.letotam.ddterm.data.Store
import ru.letotam.ddterm.data.Vault
import ru.letotam.ddterm.files.ExternalEdits
import ru.letotam.ddterm.files.Remotes
import ru.letotam.ddterm.files.Transfers
import ru.letotam.ddterm.ssh.Connector
import ru.letotam.ddterm.ssh.Prompts
import ru.letotam.ddterm.ssh.Sessions
import java.security.Security

class App : Application() {
    lateinit var store: Store; private set
    lateinit var vault: Vault; private set
    lateinit var keys: Keys; private set
    lateinit var sessions: Sessions; private set
    lateinit var remotes: Remotes; private set
    lateinit var transfers: Transfers; private set
    lateinit var edits: ExternalEdits; private set

    override fun onCreate() {
        super.onCreate()
        // В Android встроен урезанный BouncyCastle под тем же именем «BC»:
        // в нём нет X25519/Ed25519, нужных SSH. Заменяем полным — последним
        // в списке: sshj просит его по имени, а первым он перехватил бы
        // шифрование ключами Android Keystore (и сломал бы Vault).
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
        Security.addProvider(BouncyCastleProvider())

        store = Store(this)
        vault = Vault(this)
        keys = Keys(store, vault)
        val prompts = Prompts()
        val connector = Connector(store, vault, keys, prompts)
        sessions = Sessions(this, connector, prompts)
        remotes = Remotes(connector, sessions)
        transfers = Transfers(this, remotes)
        edits = ExternalEdits(this)
        sessions.onChanged = ::updateForeground
        transfers.onActiveChanged = ::updateForeground
        // Правки во внешних приложениях прошлого запуска уже не отследить.
        cacheDir.resolve("edit").deleteRecursively()
    }

    /** Сессии или передачи: что-то держит приложение в фоне. */
    val needsForeground get() = sessions.list.value.isNotEmpty() || transfers.active

    /**
     * Запускает foreground-сервис, если он нужен. Останавливается сервис
     * сам ([SessionService.stopIfIdle]): остановка отсюда могла бы прийти
     * раньше его startForeground — и система уронила бы приложение.
     */
    fun updateForeground() {
        if (needsForeground) startForegroundService(Intent(this, SessionService::class.java))
    }
}

val android.content.Context.app: App get() = applicationContext as App
