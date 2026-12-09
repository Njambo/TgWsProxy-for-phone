package org.tgwsproxy.mobile

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import hev.htproxy.TProxyService
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Локальный VPN только для выбранных приложений (Telegram и/или YouTube).
 *
 * Схема: выбранное приложение -> TUN -> hev-socks5-tunnel -> локальный SOCKS5 (ByeDPI) -> сеть.
 * ByeDPI меняет способ отправки первых пакетов соединения, чтобы фильтр не распознал домен.
 * Трафик не шифруется и IP-адрес не скрывается. Соединения самого нашего приложения
 * (включая MTProto-прокси на 127.0.0.1) в туннель не попадают: этого приложения нет в списке VPN.
 */
class BypassVpnService : VpnService() {
    private var process: Process? = null
    private var tun: ParcelFileDescriptor? = null

    @Volatile
    private var epoch = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            epoch++
            stopAll("Отключено")
            stopSelf()
            return START_NOT_STICKY
        }
        val args = intent?.getStringExtra(EXTRA_ARGS)?.takeIf { it.isNotBlank() }
            ?: BypassRuntime.DEFAULT_ARGS
        val selected = intent?.getStringArrayListExtra(EXTRA_PACKAGES)?.toSet().orEmpty()
        val mine = ++epoch
        BypassRuntime.set(BypassPhase.Starting, "Запуск…")
        thread(name = "bypass-start") { startAll(args, selected, mine) }
        return START_NOT_STICKY
    }

    private fun startAll(args: String, selected: Set<String>, mine: Int) {
        try {
            BypassRuntime.missing(this)?.let { return fail(it) }
            val apps = BypassRuntime.installed(this, selected)
            if (apps.isEmpty()) return fail("не выбрано ни одно установленное приложение")

            // 1. Движок обхода: локальный SOCKS5 на 127.0.0.1.
            val command = listOf(
                BypassRuntime.binary(this).absolutePath,
                "-i", "127.0.0.1",
                "-p", BypassRuntime.SOCKS_PORT.toString(),
            ) + args.trim().split(Regex("\\s+"))
            val started = ProcessBuilder(command).redirectErrorStream(true).start()
            process = started
            thread(name = "bypass-engine-log", isDaemon = true) {
                try {
                    started.inputStream.bufferedReader().forEachLine { ProxyRuntime.log("[ciadpi] $it") }
                } catch (_: IOException) {
                }
            }
            Thread.sleep(400)
            if (!started.isAlive) {
                return fail("движок обхода сразу завершился (код ${started.exitValue()}), проверьте параметры")
            }
            if (mine != epoch) return stopAll(null)

            // 2. Конфигурация туннеля: DNS отвечает сам туннель, соединения идут в SOCKS5 по имени.
            val config = File(filesDir, "bypass-tunnel.yml")
            config.writeText(
                """
                tunnel:
                  mtu: 8500
                  ipv4: 198.18.0.1
                  ipv6: 'fc00::1'
                socks5:
                  port: ${BypassRuntime.SOCKS_PORT}
                  address: 127.0.0.1
                  udp: 'udp'
                mapdns:
                  address: 198.18.0.2
                  port: 53
                  # Официальный диапазон по умолчанию из примера конфигурации проекта:
                  # зарезервированный блок, который не пересекается с сетью оператора
                  # (в отличие от 100.64.0.0/10, который реально использует часть
                  # мобильных операторов для CGNAT и из-за которого путались адреса).
                  network: 240.0.0.0
                  netmask: 240.0.0.0
                  cache-size: 10000
                misc:
                  log-level: warn
                """.trimIndent() + "\n"
            )

            // 3. VPN только для выбранных приложений. IPv6 заворачиваем тоже: видео YouTube
            // на многих операторах идёт по IPv6, и без маршрута `::/0` оно уходило бы напрямую,
            // мимо обхода — страница открывалась, а видео нет.
            val builder = Builder()
                .setSession("TG WS Proxy · Обход блокировок")
                .setMtu(8500)
                .addAddress("198.18.0.1", 32)
                .addRoute("0.0.0.0", 0)
                .addAddress("fc00::1", 64)
                .addRoute("::", 0)
                .addDnsServer("198.18.0.2")
            for ((pkg, _) in apps) builder.addAllowedApplication(pkg)
            val pfd = builder.establish() ?: return fail("система не создала VPN (разрешение отозвано?)")
            tun = pfd
            if (mine != epoch) return stopAll(null)

            if (!TProxyService.TProxyStartService(config.absolutePath, pfd.fd)) {
                return fail("туннель не запустился")
            }
            BypassRuntime.set(BypassPhase.On, "Включено для: ${apps.joinToString { it.second }}")
        } catch (e: Throwable) {
            fail("${e.javaClass.simpleName}: ${e.message ?: "без описания"}")
        }
    }

    private fun fail(reason: String) {
        stopAll(null)
        BypassRuntime.set(BypassPhase.Error, "Не удалось подключить: $reason")
        stopSelf()
    }

    private fun stopAll(message: String?) {
        try {
            TProxyService.TProxyStopService()
        } catch (_: Throwable) {
        }
        try {
            tun?.close()
        } catch (_: IOException) {
        }
        tun = null
        process?.destroy()
        process = null
        BypassRuntime.set(BypassPhase.Off, message ?: "")
    }

    override fun onRevoke() {
        epoch++
        stopAll("Разрешение VPN отозвано")
        super.onRevoke()
    }

    override fun onDestroy() {
        epoch++
        stopAll(null)
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "org.tgwsproxy.mobile.BYPASS_STOP"
        const val EXTRA_ARGS = "args"
        const val EXTRA_PACKAGES = "packages"

        fun start(context: Context, args: String, packages: Collection<String>) {
            context.startService(
                Intent(context, BypassVpnService::class.java)
                    .putExtra(EXTRA_ARGS, args)
                    .putStringArrayListExtra(EXTRA_PACKAGES, ArrayList(packages))
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, BypassVpnService::class.java).setAction(ACTION_STOP)
            )
        }
    }
}
