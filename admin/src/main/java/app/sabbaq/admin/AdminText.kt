package app.sabbaq.admin

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.StringRes
import app.sabbaq.LocaleManager
import app.sabbaq.Settings
import java.util.Locale

/**
 * An administration string in the language shown now, for text built outside drawing (a click, a server's answer, a
 * notice). Every text of the panel lives in its strings files, not inline as Arabic and English pairs (Gemini 279 #20).
 */
object AdminText {
    private class Localized(val arabic: Boolean, val context: Context)
    @Volatile private var localized: Localized? = null

    fun get(@StringRes id: Int, vararg args: Any): String {
        val base = Settings.context ?: return ""
        val arabic = LocaleManager.isArabic()
        val context = localized?.takeIf { it.arabic == arabic }?.context ?: base.createConfigurationContext(
            Configuration(base.resources.configuration).apply { setLocale(Locale(if (arabic) "ar" else "en")) },
        ).also { localized = Localized(arabic, it) }
        return if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
    }
}
