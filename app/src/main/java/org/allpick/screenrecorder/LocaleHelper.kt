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
        AppLanguage(tag = "hi", shortLabel = "हिन्दी", nativeLabel = "हिन्दी"),
        AppLanguage(tag = "ru", shortLabel = "RU", nativeLabel = "Русский"),
        AppLanguage(tag = "es", shortLabel = "ES", nativeLabel = "Español"),
        AppLanguage(tag = "pt", shortLabel = "PT", nativeLabel = "Português"),
        AppLanguage(tag = "vi", shortLabel = "VI", nativeLabel = "Tiếng Việt"),
        AppLanguage(tag = "th", shortLabel = "ไทย", nativeLabel = "ไทย")
    )

    fun normalizeTag(rawTag: String?): String {
        val normalized = rawTag
            ?.trim()
            ?.replace('_', '-')
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        val primary = normalized.substringBefore('-')
        return SUPPORTED_LANGUAGES.firstOrNull { it.tag == primary }?.tag ?: "en"
    }

    fun currentLanguageTag(context: Context? = null): String {
        val appLocales = AppCompatDelegate.getApplicationLocales()
        val activeLocale: Locale? = if (!appLocales.isEmpty) {
            appLocales[0]
        } else {
            context?.resources?.configuration?.locales?.let {
                if (!it.isEmpty) it[0] else null
            } ?: Locale.getDefault()
        }
        return normalizeTag(activeLocale?.toLanguageTag() ?: activeLocale?.language)
    }

    fun currentLanguage(context: Context? = null): AppLanguage {
        val tag = currentLanguageTag(context)
        return SUPPORTED_LANGUAGES.firstOrNull { it.tag == tag } ?: SUPPORTED_LANGUAGES.first()
    }

    fun formatButtonLabel(context: Context? = null): String {
        return "🌐 ${currentLanguage(context).shortLabel}"
    }

    fun applyLanguage(tag: String) {
        val safeTag = normalizeTag(tag)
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
