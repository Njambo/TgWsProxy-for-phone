package org.tgwsproxy.mobile

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer

/**
 * Короткие звуки интерфейса.
 *
 * Держим один проигрыватель на приложение: новый звук обрывает предыдущий, а по
 * окончании файл освобождается — нажатие кнопки не копит ресурсы.
 *
 * Используем поток уведомлений (USAGE_ASSISTANCE_SONIFICATION), поэтому в
 * беззвучном режиме телефона звук не прорвётся, как и положено UI-подсказке.
 */
object FeedbackSound {
    private var player: MediaPlayer? = null

    /** Звук нажатия «Запустить» — подтверждение, что прокси стартует. */
    fun playStart(context: Context) = play(context, R.raw.start_proxy)

    @Synchronized
    private fun play(context: Context, resId: Int) {
        release()
        player = try {
            MediaPlayer.create(
                context.applicationContext,
                resId,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
                0
            )?.apply {
                setOnCompletionListener { done -> done.release(); clear(done) }
                setOnErrorListener { failed, _, _ -> failed.release(); clear(failed); true }
                start()
            }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    private fun clear(done: MediaPlayer) {
        if (player === done) player = null
    }

    @Synchronized
    private fun release() {
        player?.release()
        player = null
    }
}
