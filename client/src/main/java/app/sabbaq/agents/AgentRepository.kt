package app.sabbaq.agents

import app.sabbaq.network.SupabaseClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Money of one currency: pending (not yet payable), payable, paid — in minor units. */
data class AgentMoney(val pending: Long, val payable: Long, val paid: Long)

/** An agent's numbers over a period (0210, private.agent_numbers). */
data class AgentNumbers(val downloads: Int, val installs: Int, val registered: Int, val paid: Int, val money: Map<String, AgentMoney>)

/** What the portal shows the agent; null from the server when the account is no agent (the portal stays hidden). */
data class AgentSummary(
    val status: String,
    val link: String?,
    val pct: Double,
    val all: AgentNumbers,
    val month: AgentNumbers,
    val today: AgentNumbers,
)

/** One of the agent's drivers, in short: never the account, never the full phone. */
data class AgentDriver(val n: Int, val name: String?, val phone: String?, val month: String, val paid: Boolean, val commission: Map<String, Long>)

/**
 * The agency page for a driver who is no agent (0212): whether applying is open, the rate an agent earns, and the
 * driver's latest application ([status] pending, approved, declined, withdrawn or null, with the decline [reason] and
 * when a declined driver may apply again).
 */
/** [why] is why joining is closed (0216): «off» (the administration turned agents off) or «admin» (an administrator's account). */
data class AgentApplication(val open: Boolean, val pct: Double, val status: String?, val reason: String?, val againAt: String?,
    val why: String? = null)

data class AgentPayout(val currency: String, val amountMinor: Long, val method: String, val paidAt: String, val voided: Boolean)

/**
 * The agent's own view (0210: my_agent, my_agent_drivers, my_agent_payouts). The portal's menu entry follows [summary]:
 * shown only while the server answers that this account is an agent. Every number comes from the server.
 */
object AgentRepository {
    private val json = Json { ignoreUnknownKeys = true }
    private val _summary = MutableStateFlow<AgentSummary?>(null)
    val summary: StateFlow<AgentSummary?> = _summary

    /** On every return to the app: the install tied if it waits, then whether this account is an agent. */
    suspend fun refresh(): Result<AgentSummary?> {
        runCatching { SupabaseClient.retryAgentInstall() }
        return SupabaseClient.rpcRaw("my_agent").mapCatching { parseSummary(it) }.onSuccess { _summary.value = it }
    }

    /** The joining side of the page (0212); null for an agent or a blocked account. */
    suspend fun application(): Result<AgentApplication?> =
        SupabaseClient.rpcRaw("my_agent_application").mapCatching { parseApplication(it) }

    /** Applies with an optional message; the server's word on refusal (closed, already_applied, too_soon…). */
    suspend fun apply(message: String): Result<String?> =
        SupabaseClient.rpcRaw("agent_apply", buildJsonObject { put("p_message", message.take(500)) }).mapCatching { body ->
            val o = json.parseToJsonElement(body) as? JsonObject
            if ((o?.get("ok") as? JsonPrimitive)?.booleanOrNull == true) null else o?.s("error") ?: "failed"
        }

    suspend fun withdraw(): Result<Unit> = SupabaseClient.rpcRaw("agent_withdraw_application").map { }

    internal fun parseApplication(body: String): AgentApplication? {
        val e = json.parseToJsonElement(body)
        if (e is JsonNull) return null
        val o = e as? JsonObject ?: return null
        return AgentApplication((o["open"] as? JsonPrimitive)?.booleanOrNull == true, (o["pct"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            o.s("status"), o.s("reason"), o.s("again_at")?.take(10), o.s("why"))
    }

    /** Signed out: nothing of the agency stays on screen. */
    fun clear() { _summary.value = null }

    suspend fun drivers(before: Int? = null): Result<List<AgentDriver>> =
        SupabaseClient.rpcRaw("my_agent_drivers", buildJsonObject { before?.let { put("p_before", it) } }).mapCatching { parseDrivers(it) }

    suspend fun payouts(): Result<List<AgentPayout>> = SupabaseClient.rpcRaw("my_agent_payouts").mapCatching { parsePayouts(it) }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.intOrNull ?: 0
    private fun JsonObject.l(k: String) = (this[k] as? JsonPrimitive)?.longOrNull ?: 0L

    internal fun parseNumbers(e: JsonElement?): AgentNumbers {
        val o = e as? JsonObject ?: return AgentNumbers(0, 0, 0, 0, emptyMap())
        val money = (o["money"] as? JsonObject).orEmpty().mapNotNull { (cur, v) ->
            val m = v as? JsonObject ?: return@mapNotNull null
            cur to AgentMoney(m.l("pending"), m.l("payable"), m.l("paid"))
        }.toMap()
        return AgentNumbers(o.i("downloads"), o.i("installs"), o.i("registered"), o.i("paid"), money)
    }

    internal fun parseSummary(body: String): AgentSummary? {
        val e = json.parseToJsonElement(body)
        if (e is JsonNull) return null
        val o = e as? JsonObject ?: return null
        return AgentSummary(
            status = o.s("status") ?: return null,
            link = o.s("link"),
            pct = (o["pct"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            all = parseNumbers(o["all"]), month = parseNumbers(o["month"]), today = parseNumbers(o["today"]),
        )
    }

    internal fun parseDrivers(body: String): List<AgentDriver> = (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        AgentDriver(o.i("n"), o.s("name"), o.s("phone"), o.s("month").orEmpty(),
            (o["paid"] as? JsonPrimitive)?.booleanOrNull == true,
            (o["commission"] as? JsonObject).orEmpty().mapNotNull { (c, v) -> (v as? JsonPrimitive)?.longOrNull?.let { c to it } }.toMap())
    }

    internal fun parsePayouts(body: String): List<AgentPayout> = (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        AgentPayout(o.s("currency") ?: return@mapNotNull null, o.l("amount_minor"), o.s("method").orEmpty(), o.s("paid_at").orEmpty().take(10),
            (o["voided"] as? JsonPrimitive)?.booleanOrNull == true)
    }

    /** Minor units to the amount as written: SAR in hundredths, JOD in thousandths (three decimals), the currency in words. */
    fun amount(minor: Long, currency: String): String {
        val number = if (currency == "JOD") String.format(java.util.Locale.ROOT, "%.3f", minor / 1000.0)
            else String.format(java.util.Locale.ROOT, "%.2f", minor / 100.0)
        return number + " " + app.sabbaq.ui.Money.label(currency)
    }
}
