package ru.letotam.ddterm.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class AuthKind { PASSWORD, KEY }

data class Host(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val host: String = "",
    val port: Int = 22,
    val user: String = "",
    val auth: AuthKind = AuthKind.PASSWORD,
    val keyId: String? = null,
    /** Метки — для привязки сниппетов к группе серверов. */
    val tags: List<String> = emptyList(),
    /**
     * Имя файла ключа из IdentityFile импортированного ssh_config, если
     * такого ключа ещё нет: импорт ключей позже привяжет его по имени.
     */
    val identityHint: String? = null,
) {
    val title get() = name.ifBlank { "$user@$host" }
    val address get() = if (port == 22) "$user@$host" else "$user@$host:$port"
    /** Идентификатор пароля в [Vault]. */
    val passwordSecret get() = "pw:$id"
}

/** Сохранённая команда. */
data class Snippet(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val text: String = "",
    /** Серверы, у которых сниппет показывается первым. */
    val hostIds: List<String> = emptyList(),
    /** Метки серверов, у которых сниппет показывается первым. */
    val tags: List<String> = emptyList(),
) {
    val title get() = name.ifBlank { text.lineSequence().first() }
    fun appliesTo(h: Host) = h.id in hostIds || h.tags.any { it in tags }
}

enum class KeyKind { ED25519, RSA, IMPORTED }

data class KeyMeta(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val kind: KeyKind,
    /** Открытый ключ строкой OpenSSH: «ssh-ed25519 AAAA… имя». */
    val publicKey: String,
    val created: Long = System.currentTimeMillis(),
) {
    val secret get() = "key:$id"
    /** Для импортированного ключа с паролем — пароль к нему. */
    val passphraseSecret get() = "keypass:$id"
}

/**
 * Хосты, ключи (без закрытой части — она в [Vault]) и ключи известных
 * серверов. Один JSON-файл в каталоге приложения.
 */
class Store(context: Context) {
    private val file = File(context.filesDir, "store.json")

    private val _hosts = MutableStateFlow<List<Host>>(emptyList())
    val hosts: StateFlow<List<Host>> = _hosts
    private val _keys = MutableStateFlow<List<KeyMeta>>(emptyList())
    val keys: StateFlow<List<KeyMeta>> = _keys
    private val _snippets = MutableStateFlow<List<Snippet>>(emptyList())
    val snippets: StateFlow<List<Snippet>> = _snippets
    private val known = mutableMapOf<String, String>()

    init {
        load()
    }

    @Synchronized
    fun saveHost(h: Host) {
        val list = _hosts.value.toMutableList()
        val i = list.indexOfFirst { it.id == h.id }
        if (i >= 0) list[i] = h else list.add(h)
        _hosts.value = list
        save()
    }

    @Synchronized
    fun deleteHost(id: String) {
        _hosts.value = _hosts.value.filterNot { it.id == id }
        _snippets.value = _snippets.value.map { it.copy(hostIds = it.hostIds - id) }
        save()
    }

    fun host(id: String) = _hosts.value.firstOrNull { it.id == id }

    /** Несколько серверов одной записью (импорт). */
    @Synchronized
    fun saveHosts(hs: List<Host>) {
        val byId = hs.associateBy { it.id }
        val updated = _hosts.value.map { byId[it.id] ?: it }
        val ids = updated.map { it.id }.toSet()
        _hosts.value = updated + hs.filter { it.id !in ids }
        save()
    }

    @Synchronized
    fun saveSnippet(sn: Snippet) {
        val list = _snippets.value.toMutableList()
        val i = list.indexOfFirst { it.id == sn.id }
        if (i >= 0) list[i] = sn else list.add(sn)
        _snippets.value = list
        save()
    }

    @Synchronized
    fun deleteSnippet(id: String) {
        _snippets.value = _snippets.value.filterNot { it.id == id }
        save()
    }

    @Synchronized
    fun saveKey(k: KeyMeta) {
        _keys.value = _keys.value.filterNot { it.id == k.id } + k
        save()
    }

    @Synchronized
    fun deleteKey(id: String) {
        _keys.value = _keys.value.filterNot { it.id == id }
        save()
    }

    fun key(id: String?) = _keys.value.firstOrNull { it.id == id }

    /** Ключ сервера «тип base64» или null, если сервер ещё не встречался. */
    @Synchronized
    fun knownHostKey(host: String, port: Int): String? = known["$host:$port"]

    @Synchronized
    fun rememberHostKey(host: String, port: Int, key: String) {
        known["$host:$port"] = key
        save()
    }

    @Synchronized
    fun forgetHostKey(host: String, port: Int) {
        known.remove("$host:$port")
        save()
    }

    private fun load() {
        if (!file.exists()) return
        val o = JSONObject(file.readText())
        _hosts.value = o.optJSONArray("hosts").objects().map {
            Host(
                id = it.getString("id"),
                name = it.optString("name"),
                host = it.getString("host"),
                port = it.optInt("port", 22),
                user = it.optString("user"),
                auth = runCatching { AuthKind.valueOf(it.optString("auth")) }.getOrDefault(AuthKind.PASSWORD),
                keyId = it.optString("keyId").ifEmpty { null },
                tags = it.optJSONArray("tags").strings(),
                identityHint = it.optString("identityHint").ifEmpty { null },
            )
        }
        _keys.value = o.optJSONArray("keys").objects().map {
            KeyMeta(
                id = it.getString("id"),
                name = it.optString("name"),
                kind = runCatching { KeyKind.valueOf(it.optString("kind")) }.getOrDefault(KeyKind.IMPORTED),
                publicKey = it.optString("publicKey"),
                created = it.optLong("created"),
            )
        }
        _snippets.value = o.optJSONArray("snippets").objects().map {
            Snippet(
                id = it.getString("id"),
                name = it.optString("name"),
                text = it.optString("text"),
                hostIds = it.optJSONArray("hostIds").strings(),
                tags = it.optJSONArray("tags").strings(),
            )
        }
        o.optJSONObject("knownHosts")?.let { k -> k.keys().forEach { known[it] = k.getString(it) } }
    }

    private fun save() {
        val o = JSONObject()
        o.put("hosts", JSONArray(_hosts.value.map {
            JSONObject()
                .put("id", it.id).put("name", it.name).put("host", it.host)
                .put("port", it.port).put("user", it.user).put("auth", it.auth.name)
                .put("keyId", it.keyId ?: "")
                .put("tags", JSONArray(it.tags)).put("identityHint", it.identityHint ?: "")
        }))
        o.put("snippets", JSONArray(_snippets.value.map {
            JSONObject()
                .put("id", it.id).put("name", it.name).put("text", it.text)
                .put("hostIds", JSONArray(it.hostIds)).put("tags", JSONArray(it.tags))
        }))
        o.put("keys", JSONArray(_keys.value.map {
            JSONObject()
                .put("id", it.id).put("name", it.name).put("kind", it.kind.name)
                .put("publicKey", it.publicKey).put("created", it.created)
        }))
        o.put("knownHosts", JSONObject(known as Map<*, *>))
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(o.toString(2))
        tmp.renameTo(file)
    }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { getString(it) }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
}
