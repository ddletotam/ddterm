package ru.letotam.ddterm

import android.app.Application
import org.bouncycastle.jce.provider.BouncyCastleProvider
import ru.letotam.ddterm.data.Keys
import ru.letotam.ddterm.data.Store
import ru.letotam.ddterm.data.Vault
import ru.letotam.ddterm.ssh.Prompts
import ru.letotam.ddterm.ssh.Sessions
import java.security.Security

class App : Application() {
    lateinit var store: Store; private set
    lateinit var vault: Vault; private set
    lateinit var keys: Keys; private set
    lateinit var sessions: Sessions; private set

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
        sessions = Sessions(this, store, vault, keys, Prompts())
    }
}

val android.content.Context.app: App get() = applicationContext as App
