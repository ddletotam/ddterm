package ru.letotam.ddterm.data

/** Подстановки `{{имя}}` в тексте сниппета. */
object Templates {
    private val VAR = Regex("""\{\{\s*([^{}\s]+)\s*\}\}""")

    /** Имена подстановок в порядке первого появления. */
    fun vars(text: String): List<String> = VAR.findAll(text).map { it.groupValues[1] }.distinct().toList()

    fun fill(text: String, values: Map<String, String>): String =
        VAR.replace(text) { m -> values[m.groupValues[1]] ?: m.value }
}
