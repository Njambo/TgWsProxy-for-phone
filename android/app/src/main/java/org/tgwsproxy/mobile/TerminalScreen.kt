package org.tgwsproxy.mobile

import android.content.SharedPreferences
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val DNS_KEY = "dns_server"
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
fun TerminalScreen(prefs: SharedPreferences, onBack: () -> Unit) {
    val lines = remember { mutableStateListOf<TermLine>() }
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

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
        lines.add(TermLine("C:\\TgWsProxy>$text", prompt = true))
        if (text.isEmpty()) return
        val parts = text.split(Regex("\\s+"))
        val cmd = parts[0].lowercase()
        val arg = parts.drop(1).joinToString(" ").trim()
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
            "clear" -> lines.clear()
            "exit" -> onBack()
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
