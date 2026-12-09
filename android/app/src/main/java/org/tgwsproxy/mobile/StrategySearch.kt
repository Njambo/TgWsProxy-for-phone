package org.tgwsproxy.mobile

import android.content.Context
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Подбор и проверка стратегии обхода (по принципу ByeByeDPI): поднимает движок ByeDPI
 * с выбранными параметрами и проверяет, открывается ли YouTube через него. Проверка идёт
 * тем же путём, что и туннель: через SOCKS5 движка на 127.0.0.1, с TLS-рукопожатием к сайту.
 * Туннель при этом не нужен и не включается.
 */
object StrategySearch {
    private const val TEST_PORT = 10801

    /**
     * Хосты, которые должны открыться: страница YouTube, картинки и сервер видео
     * (googlevideo). Видео идёт с отдельного семейства доменов, поэтому проверка только
     * по странице пропускала бы блокировку именно видео.
     */
    val HOSTS = listOf("www.youtube.com", "i.ytimg.com", "redirector.googlevideo.com")

    /** Наборы параметров движка ByeDPI, от простых к сложным. */
    val PRESETS = listOf(
        "--split 1",
        "--disorder 1",
        "--disorder 3+s",
        "--split 2",
        "--tlsrec 1+s",
        "--mod-http=h,d --tlsrec 1+s",
        "--disorder 1 --auto=torst",
        "--split 1 --disorder 3+s --mod-http=h,d --auto=torst --tlsrec 1+s",
    )

    /** Возвращает лучшую стратегию или null. [log] вызывается для каждого шага (с фонового потока). */
    fun run(context: Context, log: (String) -> Unit): String? {
        val binary = BypassRuntime.binary(context)
        if (!binary.exists()) {
            log("Движок ByeDPI не найден в этой сборке.")
            return null
        }
        var best: Pair<String, Int>? = null
        for ((index, args) in PRESETS.withIndex()) {
            log("${index + 1}/${PRESETS.size}: $args")
            val passed = startAndProbe(binary, args, TEST_PORT, log) ?: continue
            log("   YouTube: открылось $passed из ${HOSTS.size}")
            if (passed > 0 && (best == null || passed > best!!.second)) best = args to passed
            if (passed == HOSTS.size) break
        }
        val result = best
        return if (result != null) {
            log("Лучшая стратегия: ${result.first}")
            result.first
        } else {
            log("Ни одна стратегия не помогла. Скорее всего, блокировка по IP-адресу: нужен VPN.")
            null
        }
    }

    /**
     * Проверяет одну стратегию (например, выбранную вручную). Возвращает число открывшихся
     * сайтов из [HOSTS] или null, если движок не запустился. [log] — с фонового потока.
     */
    fun check(context: Context, args: String, log: (String) -> Unit): Int? {
        val binary = BypassRuntime.binary(context)
        if (!binary.exists()) {
            log("Движок ByeDPI не найден в этой сборке.")
            return null
        }
        log("Проверяем: $args")
        val passed = startAndProbe(binary, args, TEST_PORT, log) ?: return null
        log("YouTube через эту стратегию: открылось $passed из ${HOSTS.size}")
        return passed
    }

    /** Запускает движок с [args], пробует сайты, гасит движок. null — движок не стартовал. */
    private fun startAndProbe(
        binary: java.io.File,
        args: String,
        port: Int,
        log: (String) -> Unit,
    ): Int? {
        val command = listOf(binary.absolutePath, "-i", "127.0.0.1", "-p", port.toString()) +
            args.trim().split(Regex("\\s+"))
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).start()
        } catch (e: IOException) {
            log("   не удалось запустить движок: ${e.message}")
            return null
        }
        return try {
            Thread.sleep(400)
            if (!process.isAlive) {
                log("   движок сразу завершился: параметры не приняты")
                null
            } else {
                HOSTS.count { probe(port, it) }
            }
        } finally {
            process.destroy()
            Thread.sleep(300)
        }
    }

    /** SOCKS5-подключение через движок и TLS-рукопожатие к [host] на порту 443. */
    private fun probe(port: Int, host: String): Boolean {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress("127.0.0.1", port), 3000)
            socket.soTimeout = 6000
            val out = socket.getOutputStream()
            val input = socket.getInputStream()

            out.write(byteArrayOf(5, 1, 0))
            out.flush()
            if (input.readExactly(2)[1] != 0.toByte()) return false

            val name = host.toByteArray(Charsets.US_ASCII)
            val request = byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name + byteArrayOf(1, 0xBB.toByte())
            out.write(request)
            out.flush()
            val head = input.readExactly(4)
            if (head[1] != 0.toByte()) return false
            val addressLength = when (head[3].toInt()) {
                1 -> 4
                4 -> 16
                3 -> input.readExactly(1)[0].toInt() and 0xFF
                else -> return false
            }
            input.readExactly(addressLength + 2)

            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(socket, host, 443, true) as SSLSocket
            ssl.useClientMode = true
            ssl.startHandshake()
            ssl.close()
            true
        } catch (_: Exception) {
            false
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun InputStream.readExactly(count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = read(buffer, offset, count - offset)
            if (read < 0) throw IOException("соединение закрыто")
            offset += read
        }
        return buffer
    }
}
