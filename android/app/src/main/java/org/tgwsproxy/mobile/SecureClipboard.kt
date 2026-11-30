package org.tgwsproxy.mobile

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle

/**
 * Копирует текст, помечая его конфиденциальным: Android 13 и новее не показывает такое
 * содержимое во всплывающей подсказке буфера обмена. На старых версиях пометка игнорируется.
 */
fun ClipboardManager.setSensitiveText(label: String, text: String) {
    val clip = ClipData.newPlainText(label, text)
    clip.description.extras = PersistableBundle().apply {
        // Значение константы ClipDescription.EXTRA_IS_SENSITIVE (добавлена в API 33).
        putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    setPrimaryClip(clip)
}
