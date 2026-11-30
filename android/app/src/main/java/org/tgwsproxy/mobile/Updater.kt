package org.tgwsproxy.mobile

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.Html
import android.util.Xml
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.xmlpull.v1.XmlPullParser

/** Скачанное обновление не прошло проверку: его нельзя устанавливать. */
class UpdateVerificationException(message: String) : IOException(message)

sealed interface UpdateCheck {
    data object UpToDate : UpdateCheck
    data class Failed(val reason: String) : UpdateCheck
    data class Available(
        val versionCode: Long,
        val title: String,
        val notes: String,
        val apkUrl: String?,
        val pageUrl: String,
    ) : UpdateCheck
}

/** Одна запись списка «Что нового»: версия и её описание (текст коммита). */
data class ReleaseNote(val versionCode: Long?, val title: String, val notes: String)

/**
 * Проверка обновлений через GitHub Releases.
 *
 * CI публикует каждую сборку из main как релиз с тегом `build-<versionCode>`
 * и APK `tgws-mobile-<versionCode>.apk`. Приложение открывает страницу
 * `/releases/latest`, не следует за перенаправлением и берёт номер сборки из
 * адреса, на который она ведёт. API GitHub не используется: у него жёсткий
 * лимит 60 запросов в час на IP, а за одним IP часто сидят тысячи абонентов.
 */
object Updater {
    const val REPO = "Njambo/TgWsProxy-for-phone"

    private val TAG_RE = Regex("""/releases/tag/build-(\d+)""")

    fun currentVersionCode(context: Context): Long {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return PackageInfoCompat.getLongVersionCode(info)
    }

    /** Номер версии вида 0.6.7 по внутреннему номеру (формулу задаёт build.gradle.kts). */
    fun versionLabel(code: Long): String =
        "${BuildConfig.VERSION_BASE}.${code - BuildConfig.CODE_OFFSET}"

    fun currentVersionName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""

    suspend fun check(context: Context): UpdateCheck = withContext(Dispatchers.IO) {
        val conn = URL("https://github.com/$REPO/releases/latest")
            .openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 5_000
            conn.readTimeout = 6_000
            conn.setRequestProperty("User-Agent", "TgWsProxyMobile")

            val code = conn.responseCode
            if (code !in 300..399) {
                return@withContext UpdateCheck.Failed("ответ сервера $code")
            }
            val location = conn.getHeaderField("Location")
                ?: return@withContext UpdateCheck.Failed("нет адреса релиза")
            val remote = TAG_RE.find(location)?.groupValues?.get(1)?.toLongOrNull()
                ?: return@withContext UpdateCheck.Failed("релизов пока нет")

            if (remote <= currentVersionCode(context)) return@withContext UpdateCheck.UpToDate

            val base = "https://github.com/$REPO/releases"
            UpdateCheck.Available(
                versionCode = remote,
                title = versionLabel(remote),
                notes = "",
                apkUrl = "$base/download/build-$remote/tgws-mobile-$remote.apk",
                pageUrl = "$base/tag/build-$remote",
            )
        } catch (e: Exception) {
            val detail = e.message?.take(80) ?: ""
            UpdateCheck.Failed("${e.javaClass.simpleName} $detail".trim())
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Последние релизы с описаниями из ленты `releases.atom`. Это обычная страница
     * github.com, а не API, поэтому лимит 60 запросов в час на неё не действует.
     * null, если список получить не удалось.
     */
    suspend fun loadReleaseNotes(limit: Int = 5): List<ReleaseNote>? = withContext(Dispatchers.IO) {
        val conn = URL("https://github.com/$REPO/releases.atom").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("User-Agent", "TgWsProxyMobile")
            if (conn.responseCode != 200) return@withContext null
            parseReleaseFeed(conn.inputStream, limit)
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun parseReleaseFeed(stream: InputStream, limit: Int): List<ReleaseNote> {
        val parser = Xml.newPullParser()
        parser.setInput(stream, null)
        val result = ArrayList<ReleaseNote>()
        var inEntry = false
        var title = ""
        var content = ""
        var href = ""
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT && result.size < limit) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "entry" -> {
                        inEntry = true
                        title = ""
                        content = ""
                        href = ""
                    }
                    "title" -> if (inEntry) title = parser.nextText()
                    "content" -> if (inEntry) content = parser.nextText()
                    "link" -> if (inEntry && parser.getAttributeValue(null, "rel") == "alternate") {
                        href = parser.getAttributeValue(null, "href") ?: ""
                    }
                }
            } else if (event == XmlPullParser.END_TAG && parser.name == "entry") {
                inEntry = false
                result += ReleaseNote(
                    versionCode = TAG_RE.find(href)?.groupValues?.get(1)?.toLongOrNull(),
                    title = title.trim(),
                    notes = Html.fromHtml(content, Html.FROM_HTML_MODE_COMPACT).toString().trim(),
                )
            }
            event = parser.next()
        }
        return result
    }

    /**
     * Скачивает APK во внутренний кэш и проверяет его перед установкой: сверяет SHA-256 с
     * опубликованной рядом контрольной суммой и убеждается, что подпись та же, что у
     * установленного приложения. Любая неудача: файл удаляется и бросается исключение.
     */
    suspend fun download(
        context: Context,
        url: String,
        onProgress: (Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply {
            mkdirs()
            listFiles()?.forEach { it.delete() }
        }
        val file = File(dir, "update.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.connect()
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            var done = 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val percent = (done * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            if (total > 0 && done != total) throw IOException("Файл скачан не полностью")
        } catch (e: Exception) {
            file.delete()
            throw e
        } finally {
            conn.disconnect()
        }

        try {
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(fetchChecksum("$url.sha256"), ignoreCase = true)) {
                throw UpdateVerificationException("Контрольная сумма обновления не совпала")
            }
            if (!signedWithOurKey(context, file)) {
                throw UpdateVerificationException(
                    "Подпись обновления не совпадает с подписью установленного приложения"
                )
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        file
    }

    private fun fetchChecksum(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            when (val code = conn.responseCode) {
                200 -> Unit
                404 -> throw UpdateVerificationException("Для этого обновления не опубликована контрольная сумма")
                else -> throw IOException("Контрольная сумма: HTTP $code")
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }.take(512)
            return Regex("[0-9a-fA-F]{64}").find(text)?.value
                ?: throw UpdateVerificationException("Файл контрольной суммы повреждён")
        } finally {
            conn.disconnect()
        }
    }

    /** true, если пакет в файле имеет то же имя и ту же подпись, что установленное приложение. */
    private fun signedWithOurKey(context: Context, apk: File): Boolean {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        @Suppress("DEPRECATION")
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags) ?: return false
        if (archive.packageName != context.packageName) return false
        @Suppress("DEPRECATION")
        val installed = pm.getPackageInfo(context.packageName, flags)
        val theirs = signerHashes(archive)
        return theirs.isNotEmpty() && theirs == signerHashes(installed)
    }

    private fun signerHashes(info: PackageInfo): Set<String> {
        @Suppress("DEPRECATION")
        val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        return signatures.orEmpty().map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    fun canInstall(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openInstallSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** Открывает системный установщик. Android всегда просит подтверждение у пользователя. */
    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
