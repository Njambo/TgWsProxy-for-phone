package org.tgwsproxy.mobile

/** Прячет секрет прокси в строках журнала: журнал можно скопировать и показать другим. */
object SecretMask {
    private val PATTERN = Regex("""(?i)(secret\s*[=:]\s*)(?:dd|ee)?[0-9a-f]{32,}""")

    fun mask(text: String): String = PATTERN.replace(text) { it.groupValues[1] + "••••" }
}
