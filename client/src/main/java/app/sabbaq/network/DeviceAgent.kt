package app.sabbaq.network

import android.os.Build
import app.sabbaq.BuildConfig

/**
 * The User-Agent every call to the backend carries: «Sabbaq/<version> (Android <release>; <maker> <model>)». The sign-in
 * server keeps it on the session, and «الجوالات المسجّل دخولها» names each phone from it ([deviceName]).
 */
object DeviceAgent {
    val value: String by lazy { build(BuildConfig.VERSION_NAME, Build.VERSION.RELEASE, Build.MANUFACTURER, Build.MODEL) }

    /** A header value is ASCII only: anything else in a maker's or model's name is dropped, never sent broken. */
    fun build(version: String, release: String?, maker: String?, model: String?): String =
        "Sabbaq/${ascii(version)} (Android ${ascii(release)}; ${phone(maker, model)})"

    /** «Samsung SM-A525F»; the maker once when the model already starts with it («Google Pixel 7»). */
    fun phone(maker: String?, model: String?): String {
        val m = ascii(maker).replaceFirstChar { it.uppercase() }
        val d = ascii(model)
        return when {
            d.isEmpty() -> m
            m.isEmpty() || d.lowercase().startsWith(m.lowercase()) -> d
            else -> "$m $d"
        }.ifEmpty { "Android" }
    }

    /**
     * The phone named by a session's stored agent: this app's own («… (Android 14; Samsung SM-A525F)»), Android's
     * («…; SM-A525F Build/…»), or null for one that names no phone («okhttp/4.12.0», sign-ins before this version).
     */
    fun deviceName(agent: String?): String? {
        val a = agent?.trim().orEmpty()
        if (a.isEmpty()) return null
        Regex("^Sabbaq/[^ ]* \\(Android [^;]*; ([^)]+)\\)").find(a)?.let { return it.groupValues[1].trim().takeIf { n -> n.isNotEmpty() } }
        Regex(";\\s*([^;()]+?)\\s+Build/").find(a)?.let { return it.groupValues[1].trim() }
        return null
    }

    private fun ascii(s: String?): String = s.orEmpty().filter { it in ' '..'~' && it != '(' && it != ')' && it != ';' }.trim().take(40)
}
