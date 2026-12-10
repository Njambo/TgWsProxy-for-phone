package org.tgwsproxy.mobile

import android.content.SharedPreferences
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val DNS_KEY = "dns_server"
const val UNLOCK_KEY = "bypass_unlocked"
private const val UNLOCK_HASH_KEY = "unlock_hash"

private fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
private val IPV4 = Regex("""^((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)$""")

private val TERM_BG = Color(0xFF0C0C0C)
private val TERM_FG = Color(0xFFCCCCCC)
private val TERM_PROMPT = Color(0xFFF2F2F2)
private val TERM_ERR = Color(0xFFE74856)

/**
 * Экран «Терминал» в стиле командной строки Windows. Выполняет только команды самого
 * приложения: ничего не запускает на телефоне и не открывает доступ к системе.
 */
@Composable
fun TerminalScreen(prefs: SharedPreferences, onBack: () -> Unit, onUnlockChange: (Boolean) -> Unit) {
    val lines = remember { mutableStateListOf<TermLine>() }
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    var lastCode by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        if (lines.isEmpty()) {
            lines.add(TermLine("TG WS Proxy Mobile [командная строка приложения]"))
            lines.add(TermLine("Введите help, чтобы увидеть список команд."))
            lines.add(TermLine(""))
        }
    }
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.size - 1)
    }

    fun execute(raw: String) {
        val text = raw.trim()
        val parts = if (text.isEmpty()) emptyList() else text.split(Regex("\\s+"))
        val cmd = parts.firstOrNull()?.lowercase().orEmpty()
        val arg = parts.drop(1).joinToString(" ").trim()
        // Кодовое слово в истории экрана не показываем.
        val echoed = if (cmd == "unlock") "unlock ********" else text
        lines.add(TermLine("C:\\TgWsProxy>$echoed", prompt = true))
        if (cmd.isEmpty()) return
        when (cmd) {
            "help" -> {
                lines.add(TermLine("Команды:"))
                lines.add(TermLine("  help            показать эту справку"))
                lines.add(TermLine("  dns             показать сохранённый DNS-сервер"))
                lines.add(TermLine("  dns <адрес>     сохранить DNS-сервер, например dns 1.1.1.1"))
                lines.add(TermLine("  dns off         удалить сохранённый DNS-сервер"))
                lines.add(TermLine("  clear           очистить экран"))
                lines.add(TermLine("  exit            вернуться в приложение"))
            }
            "dns" -> when {
                arg.isEmpty() -> {
                    val saved = prefs.getString(DNS_KEY, null)
                    lines.add(TermLine(if (saved == null) "DNS-сервер не задан." else "DNS-сервер: $saved"))
                }
                arg.equals("off", ignoreCase = true) -> {
                    prefs.edit().remove(DNS_KEY).apply()
                    lines.add(TermLine("DNS-сервер удалён."))
                }
                IPV4.matches(arg) -> {
                    prefs.edit().putString(DNS_KEY, arg).apply()
                    lines.add(TermLine("DNS-сервер сохранён: $arg"))
                    lines.add(TermLine("Важно: системный DNS телефона этим не меняется. Адрес сохранён,"))
                    lines.add(TermLine("но приложение пока нигде его не применяет."))
                }
                else -> lines.add(TermLine("Неверный адрес: $arg. Укажите IPv4, например dns 1.1.1.1", error = true))
            }
            "clear" -> {
                lines.clear()
                lastCode = null
            }
            "exit" -> onBack()
            "newcode" -> {
                val stored = prefs.getString(UNLOCK_HASH_KEY, null)
                val unlocked = prefs.getBoolean(UNLOCK_KEY, false)
                // Создать код можно только один раз (при первом запуске) или сменить его, уже открыв режим.
                if (stored != null && !unlocked) {
                    lines.add(TermLine("'newcode' не является командой. Введите help.", error = true))
                } else {
                    val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
                    val code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
                    prefs.edit().putString(UNLOCK_HASH_KEY, sha256Hex(code)).apply()
                    lastCode = code
                    lines.add(TermLine("Код: $code"))
                    lines.add(TermLine("Запишите его сейчас: он показывается один раз."))
                    lines.add(TermLine("Потом введите clear, чтобы убрать его с экрана."))
                }
            }
            "unlock" -> {
                val stored = prefs.getString(UNLOCK_HASH_KEY, null)
                if (arg.isNotEmpty() && stored != null && sha256Hex(arg) == stored) {
                    prefs.edit().putBoolean(UNLOCK_KEY, true).apply()
                    onUnlockChange(true)
                    lines.add(TermLine("Команда выполнена."))
                } else {
                    lines.add(TermLine("'unlock' не является командой. Введите help.", error = true))
                }
            }
            "lock" -> {
                prefs.edit().putBoolean(UNLOCK_KEY, false).apply()
                onUnlockChange(false)
                lines.add(TermLine("Команда выполнена."))
            }
            else -> lines.add(TermLine("'$cmd' не является командой. Введите help.", error = true))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TERM_BG)
            .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onBack) {
                Text("← Назад", color = TERM_PROMPT)
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            items(lines) { line ->
                Text(
                    text = line.text,
                    color = when {
                        line.error -> TERM_ERR
                        line.prompt -> TERM_PROMPT
                        else -> TERM_FG
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp
                )
            }
        }

        lastCode?.let { code ->
            OutlinedButton(
                onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setSensitiveText("tgws-unlock-code", code)
                    Toast.makeText(context, "Код скопирован", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Копировать код")
            }
        }

        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                "C:\\TgWsProxy>",
                color = TERM_PROMPT,
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp
            )
            BasicTextField(
                value = input,
                onValueChange = { input = it },
                singleLine = true,
                textStyle = TextStyle(
                    color = TERM_PROMPT,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp
                ),
                cursorBrush = SolidColor(TERM_PROMPT),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    execute(input)
                    input = ""
                }),
                modifier = Modifier.weight(1f).padding(start = 4.dp)
            )
        }
    }
}

private class TermLine(
    val text: String,
    val prompt: Boolean = false,
    val error: Boolean = false,
)
