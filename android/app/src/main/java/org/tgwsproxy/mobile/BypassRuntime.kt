package org.tgwsproxy.mobile

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

enum class BypassPhase { Off, Starting, On, Error }

data class BypassState(val phase: BypassPhase = BypassPhase.Off, val message: String = "")

/**
 * Обход блокировки по протоколу для выбранных приложений: локальный VPN-туннель
 * (hev-socks5-tunnel) выводит их трафик на локальный движок ByeDPI, который меняет
 * способ отправки первых пакетов TCP-соединения. Это не VPN в обычном смысле: трафик
 * не шифруется и не уходит на чужой сервер, IP-адрес не меняется. Если сайт заблокирован
 * по IP-адресу, этот способ не поможет.
 */
object BypassRuntime {
    /** Параметры движка по умолчанию; подбираются под провайдера на экране «Обход блокировок». */
    // Образец параметров из собственной конфигурации проекта
    // (dist/linux/byedpi.conf в hufrea/byedpi), а не придуман нами.
    const val DEFAULT_ARGS = "--split 1 --disorder 3+s --mod-http=h,d --auto=torst --tlsrec 1+s"

    /** Порт локального SOCKS5-сервера движка (слушает только 127.0.0.1). */
    const val SOCKS_PORT = 10800

    /**
     * Приложения, чей трафик можно завернуть в туннель, с человекочитаемым названием.
     * Telegram добавлен, чтобы помочь мини-приложениям и играм внутри него (их обычные
     * соединения не проходят через наш MTProto-прокси, тот везёт только трафик самого
     * Telegram). Список неполный: берутся только установленные пакеты.
     */
    val PACKAGES = listOf(
        "org.telegram.messenger" to "Telegram",
        "org.telegram.messenger.web" to "Telegram (веб-версия)",
        "com.google.android.youtube" to "YouTube",
        "com.google.android.apps.youtube.music" to "YouTube Music",
        "app.revanced.android.youtube" to "ReVanced",
        "org.schabi.newpipe" to "NewPipe",
    )

    val state = MutableStateFlow(BypassState())

    fun set(phase: BypassPhase, message: String = "") {
        state.value = BypassState(phase, message)
        if (message.isNotEmpty()) ProxyRuntime.log("[Обход] $message")
    }

    /** Движок обхода лежит среди нативных библиотек приложения под именем libciadpi.so. */
    fun binary(context: Context): File = File(context.applicationInfo.nativeLibraryDir, "libciadpi.so")

    /** null, если всё на месте; иначе причина, по которой модуль недоступен в этой сборке. */
    fun missing(context: Context): String? {
        if (!binary(context).exists()) return "в этой сборке нет движка обхода (ByeDPI)"
        return try {
            Class.forName("hev.htproxy.TProxyService")
            null
        } catch (_: Throwable) {
            "в этой сборке нет библиотеки туннеля (hev-socks5-tunnel)"
        }
    }

    /** Названия установленных приложений из PACKAGES, выбранные пользователем и реально стоящие. */
    fun installed(context: Context, selected: Set<String>): List<Pair<String, String>> =
        PACKAGES.filter { (pkg, _) -> pkg in selected }.filter { (pkg, _) ->
            try {
                context.packageManager.getPackageInfo(pkg, 0)
                true
            } catch (_: Exception) {
                false
            }
        }
}
