package org.allpick.screenrecorder

import android.content.Context
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

data class AppLanguage(
    val tag: String,
    val shortLabel: String,
    val nativeLabel: String
)

object LocaleHelper {

    val SUPPORTED_LANGUAGES: List<AppLanguage> = listOf(
        AppLanguage(tag = "en", shortLabel = "EN", nativeLabel = "English"),
        AppLanguage(tag = "ko", shortLabel = "KO", nativeLabel = "한국어"),
        AppLanguage(tag = "zh", shortLabel = "中文", nativeLabel = "中文 (简体)"),
        AppLanguage(tag = "ja", shortLabel = "日本語", nativeLabel = "日本語"),
        AppLanguage(tag = "hi", shortLabel = "हिन्दी", nativeLabel = "हिन्दी")
    )

    fun currentLanguageTag(context: Context? = null): String {
        val appLocales = AppCompatDelegate.getApplicationLocales()
        val activeLocale: Locale? = if (!appLocales.isEmpty) {
            appLocales[0]
        } else {
            context?.resources?.configuration?.locales?.let {
                if (!it.isEmpty) it[0] else null
            } ?: Locale.getDefault()
        }
        val lang = activeLocale?.language?.lowercase(Locale.ROOT).orEmpty()
        return SUPPORTED_LANGUAGES.firstOrNull { it.tag == lang }?.tag ?: "en"
    }

    fun currentLanguage(context: Context? = null): AppLanguage {
        val tag = currentLanguageTag(context)
        return SUPPORTED_LANGUAGES.firstOrNull { it.tag == tag } ?: SUPPORTED_LANGUAGES.first()
    }

    fun formatButtonLabel(context: Context? = null): String {
        return "🌐 ${currentLanguage(context).shortLabel}"
    }

    fun applyLanguage(tag: String) {
        val safeTag = SUPPORTED_LANGUAGES.firstOrNull { it.tag == tag }?.tag ?: "en"
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(safeTag))
    }

    fun showLanguagePicker(context: Context, onSelected: ((AppLanguage) -> Unit)? = null) {
        val currentTag = currentLanguageTag(context)
        val checkedIndex = SUPPORTED_LANGUAGES.indexOfFirst { it.tag == currentTag }.coerceAtLeast(0)
        val items = SUPPORTED_LANGUAGES.map { it.nativeLabel }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle(R.string.lang_dialog_title)
            .setSingleChoiceItems(items, checkedIndex) { dialog, which ->
                val chosen = SUPPORTED_LANGUAGES.getOrNull(which) ?: return@setSingleChoiceItems
                dialog.dismiss()
                if (chosen.tag != currentTag) {
                    applyLanguage(chosen.tag)
                }
                onSelected?.invoke(chosen)
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }
}
