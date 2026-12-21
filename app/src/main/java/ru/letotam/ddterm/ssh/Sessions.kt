package ru.letotam.ddterm.ssh

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ru.letotam.ddterm.data.Host

/**
 * Открытые сессии. Пока есть хоть одна, работает SessionService —
 * иначе система убьёт соединения, как только приложение уйдёт в фон.
 */
class Sessions(
    private val context: Context,
    private val connector: Connector,
    val prompts: Prompts,
) {
    private val _list = MutableStateFlow<List<SshSession>>(emptyList())
    val list: StateFlow<List<SshSession>> = _list
    private var nextId = 1

    fun open(host: Host): SshSession {
        val s = SshSession(nextId++, host, connector)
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

    /** Изменился список — App решает, нужен ли foreground-сервис. */
    var onChanged: (() -> Unit)? = null

    private fun updateService() {
        onChanged?.invoke()
    }
}
