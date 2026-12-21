package ru.letotam.ddterm.ssh

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ru.letotam.ddterm.SessionService
import ru.letotam.ddterm.data.Host
import ru.letotam.ddterm.data.Keys
import ru.letotam.ddterm.data.Store
import ru.letotam.ddterm.data.Vault

/**
 * Открытые сессии. Пока есть хоть одна, работает [SessionService] —
 * иначе система убьёт соединения, как только приложение уйдёт в фон.
 */
class Sessions(
    private val context: Context,
    private val store: Store,
    private val vault: Vault,
    private val keys: Keys,
    val prompts: Prompts,
) {
    private val _list = MutableStateFlow<List<SshSession>>(emptyList())
    val list: StateFlow<List<SshSession>> = _list
    private var nextId = 1

    fun open(host: Host): SshSession {
        val s = SshSession(nextId++, host, store, vault, keys, prompts)
        _list.value = _list.value + s
        updateService()
        s.start()
        return s
    }

    fun get(id: Int) = _list.value.firstOrNull { it.id == id }

    fun close(id: Int) {
        val s = get(id) ?: return
        s.dispose()
        _list.value = _list.value.filterNot { it.id == id }
        updateService()
    }

    fun closeAll() {
        _list.value.forEach { it.dispose() }
        _list.value = emptyList()
        updateService()
    }

    private fun updateService() {
        val i = Intent(context, SessionService::class.java)
        if (_list.value.isEmpty()) context.stopService(i)
        else context.startForegroundService(i)
    }
}
