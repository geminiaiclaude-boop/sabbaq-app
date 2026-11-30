package app.sabbaq.fleet

import app.sabbaq.network.SupabaseClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The administration's maintenance notice (0152, audit 31-17), fetched with the fleet refresh and on the push that
 * announces it. Shown on «حالة العمل»; it never stops accepting (rule 1.6).
 */
object MaintenanceNotice {
    data class Notice(val messageAr: String, val messageEn: String, val since: String)

    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice

    suspend fun refresh(): Boolean {
        val body = SupabaseClient.rpcRaw("maintenance_notice").getOrNull() ?: return false
        _notice.value = parse(body)
        return true
    }

    internal fun parse(body: String): Notice? = runCatching {
        val o = Json.parseToJsonElement(body) as JsonObject
        if ((o["on"] as? JsonPrimitive)?.content != "true") return@runCatching null
        fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        Notice(s("message_ar"), s("message_en"), s("since")).takeIf { it.messageAr.isNotEmpty() || it.messageEn.isNotEmpty() }
    }.getOrNull()
}
