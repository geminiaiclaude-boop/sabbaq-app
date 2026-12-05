package app.sabbaq.fleet

import android.content.Context
import app.sabbaq.network.SupabaseClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The administration's words for a phone maker's setup step (0151, audit 31-16), fetched with each fleet refresh and
 * kept on the phone; a step without them keeps the app's own words (DeviceSetupUi), so nothing waits for the network.
 */
object OemSetupGuides {
    data class Words(val titleAr: String, val titleEn: String, val howAr: String, val howEn: String)

    private const val PREFS = "sabbaq_oem_guides"
    private const val KEY = "guides"
    @Volatile private var words: Map<String, Words> = emptyMap()
    @Volatile private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let { words = parse(it) }
    }

    suspend fun refresh(): Boolean {
        val body = SupabaseClient.rpcRaw("oem_setup_guides").getOrNull() ?: return false
        words = parse(body)
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY, body)?.apply()
        return true
    }

    fun of(family: String, step: String): Words? = words["$family:$step"]

    internal fun parse(body: String): Map<String, Words> = runCatching {
        (Json.parseToJsonElement(body) as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
            val key = "${s("family") ?: return@mapNotNull null}:${s("step") ?: return@mapNotNull null}"
            key to Words(s("title_ar") ?: return@mapNotNull null, s("title_en") ?: return@mapNotNull null,
                s("how_ar") ?: return@mapNotNull null, s("how_en") ?: return@mapNotNull null)
        }.toMap()
    }.getOrDefault(emptyMap())
}
