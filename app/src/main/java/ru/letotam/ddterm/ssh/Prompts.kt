package ru.letotam.ddterm.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Вопрос пользователю из потока соединения (ключ сервера, пароль). */
sealed class Prompt {
    abstract val sessionTitle: String

    class HostKey(
        override val sessionTitle: String,
        val host: String,
        val port: Int,
        val keyType: String,
        val fingerprint: String,
        /** Ключ отличается от запомненного — возможна подмена сервера. */
        val changed: Boolean,
        val answer: CompletableDeferred<Boolean> = CompletableDeferred(),
    ) : Prompt()

    class Password(
        override val sessionTitle: String,
        val text: String,
        /** Предложить сохранить пароль. */
        val canSave: Boolean,
        val answer: CompletableDeferred<PasswordAnswer?> = CompletableDeferred(),
    ) : Prompt()
}

class PasswordAnswer(val password: String, val save: Boolean)

/** Очередь вопросов: UI показывает [current] и отвечает через его answer. */
class Prompts {
    private val mutex = Mutex()
    private val _current = MutableStateFlow<Prompt?>(null)
    val current: StateFlow<Prompt?> = _current

    suspend fun ask(p: Prompt.HostKey): Boolean = mutex.withLock {
        _current.value = p
        try { p.answer.await() } finally { _current.value = null }
    }

    suspend fun ask(p: Prompt.Password): PasswordAnswer? = mutex.withLock {
        _current.value = p
        try { p.answer.await() } finally { _current.value = null }
    }
}
