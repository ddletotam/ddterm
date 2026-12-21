package ru.letotam.ddterm.data

/**
 * Разбор `~/.ssh/config` для импорта серверов.
 *
 * Как у OpenSSH: для каждого параметра берётся первое найденное значение
 * среди подходящих блоков `Host` по порядку файла, поэтому `Host *` в
 * конце файла задаёт значения по умолчанию. Серверами становятся имена из
 * строк `Host` без шаблонов (`*`, `?`, `!`).
 */
object SshConfig {

    data class Entry(
        /** Имя из строки Host — станет названием сервера. */
        val alias: String,
        val host: String,
        val port: Int,
        val user: String?,
        /** Пути из IdentityFile в порядке файла. */
        val identityFiles: List<String>,
        /** Что из настроек этого сервера ddterm не поддерживает. */
        val unsupported: List<String>,
    ) {
        /** Имя файла первого ключа — по нему ищется импортированный ключ. */
        val identityName get() = identityFiles.firstOrNull()?.substringAfterLast('/')
    }

    data class Result(
        val entries: List<Entry>,
        /** Замечания ко всему файлу: Include, Match и т. п. */
        val notes: List<String>,
    )

    private class Block(val patterns: List<String>, val options: List<Pair<String, String>>)

    /** Параметры, которые меняют способ подключения, а ddterm их не умеет. */
    private val UNSUPPORTED = mapOf(
        "proxyjump" to "ProxyJump",
        "proxycommand" to "ProxyCommand",
        "localforward" to "LocalForward",
        "remoteforward" to "RemoteForward",
        "dynamicforward" to "DynamicForward",
        "forwardagent" to "ForwardAgent",
        "certificatefile" to "CertificateFile",
        "pkcs11provider" to "PKCS11Provider",
    )

    fun parse(text: String): Result {
        val notes = linkedSetOf<String>()
        val blocks = mutableListOf<Block>()
        var patterns: List<String> = listOf("*") // до первого Host — для всех
        var options = mutableListOf<Pair<String, String>>()
        var skipping = false // внутри блока Match

        fun flush() {
            if (!skipping && options.isNotEmpty()) blocks += Block(patterns, options)
            options = mutableListOf()
        }

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val (key, value) = split(line) ?: continue
            when (key.lowercase()) {
                "host" -> {
                    flush()
                    skipping = false
                    patterns = words(value)
                }
                "match" -> {
                    flush()
                    skipping = true
                    notes += "блоки Match пропущены"
                }
                "include" -> notes += "Include не поддерживается — вставьте содержимое файлов в один"
                else -> if (!skipping) options += key.lowercase() to value
            }
        }
        flush()

        val aliases = blocks.flatMap { b -> b.patterns.filter { p -> p.none { it in "*?!" } } }.distinct()
        val entries = aliases.map { alias -> resolve(alias, blocks) }
        return Result(entries, notes.toList())
    }

    private fun resolve(alias: String, blocks: List<Block>): Entry {
        val first = mutableMapOf<String, String>()
        val identities = mutableListOf<String>()
        val unsupported = linkedSetOf<String>()
        for (b in blocks) {
            if (!matches(alias, b.patterns)) continue
            for ((k, v) in b.options) {
                when {
                    k == "identityfile" -> if (v.lowercase() != "none") identities += unquote(v)
                    k in UNSUPPORTED -> {
                        if (!(k == "forwardagent" && v.lowercase() == "no")) unsupported += UNSUPPORTED.getValue(k)
                        first.putIfAbsent(k, v)
                    }
                    else -> first.putIfAbsent(k, unquote(v))
                }
            }
        }
        val host = first["hostname"]?.replace("%h", alias)?.replace("%%", "%") ?: alias
        val port = first["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22
        return Entry(alias, host, port, first["user"], identities, unsupported.toList())
    }

    /** Подходит ли имя под список шаблонов Host (с отрицаниями). */
    fun matches(name: String, patterns: List<String>): Boolean {
        var hit = false
        for (p in patterns) {
            if (p.startsWith("!")) {
                if (glob(p.substring(1), name)) return false
            } else if (glob(p, name)) hit = true
        }
        return hit
    }

    private fun glob(pattern: String, s: String): Boolean {
        val re = buildString {
            for (c in pattern) when (c) {
                '*' -> append(".*")
                '?' -> append('.')
                else -> append(Regex.escape(c.toString()))
            }
        }
        return Regex(re, RegexOption.IGNORE_CASE).matches(s)
    }

    /** «Ключ значение» или «Ключ=значение». */
    private fun split(line: String): Pair<String, String>? {
        val m = Regex("""^(\S+?)(?:\s*=\s*|\s+)(.*)$""").find(line) ?: return null
        val v = m.groupValues[2].trim()
        // Комментарий в конце строки ssh_config не допускает, но значение
        // в кавычках может содержать пробелы.
        return m.groupValues[1] to v
    }

    private fun words(s: String): List<String> =
        Regex(""""([^"]*)"|(\S+)""").findAll(s).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()

    private fun unquote(s: String) = s.trim().removeSurrounding("\"")
}
