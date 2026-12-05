package app.sabbaq.admin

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

data class AgentMoneyRow(val pending: Long, val payable: Long, val paid: Long)
data class AgentNumbersRow(val downloads: Int, val installs: Int, val registered: Int, val paid: Int, val money: Map<String, AgentMoneyRow>)
data class AgentSettingsRow(val enabled: Boolean, val defaultPct: Double, val everyPayment: Boolean, val holdDays: Int, val windowDays: Int, val linkBase: String)
data class AgentRow(val id: Long, val driverId: String, val name: String, val phone: String?, val status: String, val pct: Double?,
                    val effectivePct: Double, val link: String, val statusReason: String?, val numbers: AgentNumbersRow)
data class AgentDriverRow(val driverId: String, val n: Int, val name: String, val phone: String?, val channel: String, val attributedAt: String,
                          val state: String?, val paid: Boolean)
data class AgentCommissionRow(val id: Long, val source: String, val baseMinor: Long, val currency: String, val pct: Double, val amountMinor: Long,
                              val status: String, val createdAt: String, val note: String?)
data class AgentPayoutRow(val id: Long, val currency: String, val amountMinor: Long, val method: String, val reference: String?, val paidAt: String, val voided: Boolean)
data class AgentDetail(val agent: AgentRow, val month: AgentNumbersRow, val drivers: List<AgentDriverRow>,
                       val commissions: List<AgentCommissionRow>, val payouts: List<AgentPayoutRow>)
/** One driver's application to be an agent (0212). */
data class AgentApplicationRow(val id: Long, val driverId: String, val name: String, val phone: String?, val message: String?,
                               val status: String, val createdAt: String, val reason: String?, val paid: Boolean)
data class AgentsPage(val settings: AgentSettingsRow, val agents: List<AgentRow>)

/**
 * «الوكلاء» (0210): the administration's side of the marketing agents. Full administrators and the payments role; every
 * write is the server's (it checks the role, the own-account rule and audits it), this only carries and reads.
 */
object AdminAgents {
    private val json = Json { ignoreUnknownKeys = true }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.intOrNull ?: 0
    private fun JsonObject.l(k: String) = (this[k] as? JsonPrimitive)?.longOrNull ?: 0L
    private fun JsonObject.d(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true

    internal fun numbers(e: JsonElement?): AgentNumbersRow {
        val o = e as? JsonObject ?: return AgentNumbersRow(0, 0, 0, 0, emptyMap())
        val money = (o["money"] as? JsonObject).orEmpty().mapNotNull { (c, v) ->
            val m = v as? JsonObject ?: return@mapNotNull null
            c to AgentMoneyRow(m.l("pending"), m.l("payable"), m.l("paid"))
        }.toMap()
        return AgentNumbersRow(o.i("downloads"), o.i("installs"), o.i("registered"), o.i("paid"), money)
    }

    private fun agent(o: JsonObject) = AgentRow(o.l("id"), o.s("driver_id").orEmpty(), o.s("name").orEmpty(), o.s("phone"), o.s("status").orEmpty(),
        o.d("pct"), o.d("effective_pct") ?: 0.0, o.s("link").orEmpty(), o.s("status_reason"), numbers(o["numbers"]))

    internal fun page(body: String): AgentsPage {
        val root = json.parseToJsonElement(body) as JsonObject
        val s = root["settings"] as? JsonObject ?: JsonObject(emptyMap())
        return AgentsPage(
            AgentSettingsRow(s.b("enabled"), s.d("default_pct") ?: 0.0, s.b("every_payment"), s.i("hold_days"), s.i("window_days"), s.s("link_base").orEmpty()),
            (root["agents"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::agent) })
    }

    internal fun detail(body: String): AgentDetail? {
        val o = json.parseToJsonElement(body)
        if (o is JsonNull) return null
        o as JsonObject
        return AgentDetail(
            agent(o), numbers(o["month"]),
            (o["drivers"] as? JsonArray).orEmpty().mapNotNull { e -> (e as? JsonObject)?.let {
                AgentDriverRow(it.s("driver_id").orEmpty(), it.i("n"), it.s("name").orEmpty(), it.s("phone"), it.s("channel").orEmpty(),
                    it.s("attributed_at").orEmpty().take(10), it.s("state"), it.b("paid")) } },
            (o["commissions"] as? JsonArray).orEmpty().mapNotNull { e -> (e as? JsonObject)?.let {
                AgentCommissionRow(it.l("id"), it.s("source").orEmpty(), it.l("base_minor"), it.s("currency").orEmpty(), it.d("pct") ?: 0.0,
                    it.l("amount_minor"), it.s("status").orEmpty(), it.s("created_at").orEmpty().take(10), it.s("note")) } },
            (o["payouts"] as? JsonArray).orEmpty().mapNotNull { e -> (e as? JsonObject)?.let {
                AgentPayoutRow(it.l("id"), it.s("currency").orEmpty(), it.l("amount_minor"), it.s("method").orEmpty(), it.s("reference"),
                    it.s("paid_at").orEmpty().take(10), it.b("voided")) } })
    }

    /** The server's answer: ok, or its error word. */
    private fun answer(body: String): Result<Unit> {
        val o = json.parseToJsonElement(body) as? JsonObject ?: return Result.failure(IllegalStateException("bad_answer"))
        return if (o.b("ok")) Result.success(Unit) else Result.failure(AgentRefused(o.s("error") ?: "refused"))
    }

    class AgentRefused(val code: String) : Exception(code)

    suspend fun load(): Result<AgentsPage> = AdminNetwork.adminRpc("admin_agents").mapCatching { page(it) }

    internal fun parseApplications(body: String): List<AgentApplicationRow> = (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        AgentApplicationRow(o.l("id"), o.s("driver_id").orEmpty(), o.s("name").orEmpty(), o.s("phone"), o.s("message"),
            o.s("status").orEmpty(), o.s("created_at").orEmpty().take(10), o.s("reason"), o.b("paid"))
    }

    suspend fun applications(status: String = "pending"): Result<List<AgentApplicationRow>> =
        AdminNetwork.adminRpc("admin_agent_applications", buildJsonObject { put("p_status", status) }).mapCatching { parseApplications(it) }

    suspend fun decide(id: Long, approve: Boolean, reason: String?, pct: Double?): Result<Unit> =
        AdminNetwork.adminRpc("admin_agent_application_decide", buildJsonObject {
            put("p_id", id); put("p_approve", approve); reason?.let { put("p_reason", it) }; pct?.let { put("p_pct", it) }
        }).mapCatching { answer(it).getOrThrow() }
    suspend fun detail(id: Long): Result<AgentDetail?> =
        AdminNetwork.adminRpc("admin_agent_detail", buildJsonObject { put("p_agent", id) }).mapCatching { detail(it) }
    suspend fun grant(driverId: String, pct: Double?): Result<Unit> =
        AdminNetwork.adminRpc("admin_agent_grant", buildJsonObject { put("p_driver", driverId); pct?.let { put("p_pct", it) } }).mapCatching { answer(it).getOrThrow() }
    suspend fun setStatus(id: Long, status: String, reason: String): Result<Unit> =
        AdminNetwork.adminRpc("admin_agent_set_status", buildJsonObject { put("p_agent", id); put("p_status", status); put("p_reason", reason) })
            .mapCatching { answer(it).getOrThrow() }
    suspend fun setPct(id: Long, pct: Double?): Result<Unit> =
        AdminNetwork.adminRpc("admin_agent_set_pct", buildJsonObject { put("p_agent", id); if (pct == null) put("p_pct", JsonNull) else put("p_pct", pct) })
            .mapCatching { answer(it).getOrThrow() }
    suspend fun driverPaid(driverId: String, state: String, amountMinor: Long?, currency: String?, reason: String): Result<Unit> =
        AdminNetwork.adminRpc("admin_agent_driver_paid", buildJsonObject {
            put("p_driver", driverId); put("p_state", state); amountMinor?.let { put("p_amount_minor", it) }; currency?.let { put("p_currency", it) }
            put("p_reason", reason)
        }).mapCatching { answer(it).getOrThrow() }
    suspend fun attach(driverId: String, agentId: Long, reason: String): Result<Unit> =
        AdminNetwork.adminRpc("admin_agent_attach", buildJsonObject { put("p_driver", driverId); put("p_agent", agentId); put("p_reason", reason) })
            .mapCatching { answer(it).getOrThrow() }
    suspend fun payout(id: Long, currency: String, method: String, reference: String?): Result<Long> =
        AdminNetwork.adminRpc("admin_agent_payout", buildJsonObject {
            put("p_agent", id); put("p_currency", currency); put("p_method", method); reference?.let { put("p_reference", it) }
        }).mapCatching { body ->
            answer(body).getOrThrow()
            ((json.parseToJsonElement(body) as JsonObject)["amount_minor"] as? JsonPrimitive)?.longOrNull ?: 0L
        }
    suspend fun voidPayout(payoutId: Long, reason: String): Result<Unit> =
        AdminNetwork.adminRpc("admin_agent_payout_void", buildJsonObject { put("p_payout", payoutId); put("p_reason", reason) }).mapCatching { answer(it).getOrThrow() }
    suspend fun saveSettings(s: AgentSettingsRow): Result<Unit> =
        AdminNetwork.adminRpc("admin_agent_settings", buildJsonObject {
            put("p", buildJsonObject {
                put("enabled", s.enabled); put("default_pct", s.defaultPct); put("every_payment", s.everyPayment)
                put("hold_days", s.holdDays); put("window_days", s.windowDays)
            })
        }).mapCatching { answer(it).getOrThrow() }

    /** The server's refusal word in the panel's language; an unknown word is said as it came. */
    fun errorText(code: String, ar: Boolean): String = when (code) {
        "already_agent" -> if (ar) "هذا السائق وكيل بالفعل." else "This driver is already an agent."
        "admin_account" -> if (ar) "حساب المدير لا يكون وكيلًا." else "An administrator's account is never an agent."
        "no_driver" -> if (ar) "لا حساب سائق بهذا المعرّف." else "No driver account with this id."
        "blocked", "account_blocked" -> if (ar) "الحساب محظور أو مرفوض." else "The account is blocked or refused."
        "bad_pct" -> if (ar) "النسبة من 0 إلى 100." else "The rate is 0 to 100."
        "reason_required" -> if (ar) "اكتب السبب." else "Write the reason."
        "revoked_grant_again" -> if (ar) "سُحبت الوكالة؛ امنحها من جديد برابط جديد." else "The agency was revoked; grant it again with a new link."
        "not_found" -> if (ar) "لم يعد موجودًا؛ حدّث الصفحة." else "It no longer exists; refresh the page."
        "not_attributed" -> if (ar) "هذا السائق غير مرتبط بأي وكيل." else "This driver is tied to no agent."
        "amount_required" -> if (ar) "اكتب المبلغ وعملته." else "Write the amount and its currency."
        "nothing_payable" -> if (ar) "لا مستحق بهذه العملة الآن." else "Nothing is payable in this currency now."
        "invalid" -> if (ar) "قيمة غير صالحة." else "A value is not valid."
        "no_account" -> if (ar) "لا حساب سائق لهذا الشخص." else "This person has no driver account."
        "no_agent", "agent_not_active" -> if (ar) "الوكيل غير نشط؛ لا يُربط به أحد." else "The agent is not active; no one is tied to them."
        "self" -> if (ar) "لا يُربط الوكيل بنفسه." else "An agent is never tied to themself."
        "same_person" -> if (ar) "هذا السائق والوكيل الشخص نفسه (الجوال أو البصمة)." else "This driver and the agent are the same person (phone or fingerprint)."
        "already_attributed" -> if (ar) "السائق مرتبط بوكيل من قبل؛ الربط دائم." else "The driver is already tied to an agent; the tie is for good."
        "already_paid" -> if (ar) "السائق دفع قبل الربط؛ لا يُحسب لوكيل." else "The driver paid before the tie; they count for no agent."
        "already_decided" -> if (ar) "بُتّ في هذا الطلب من قبل؛ حدّث الصفحة." else "This application was already decided; refresh the page."
        "closed" -> if (ar) "التقديم متوقف من إعدادات الوكلاء." else "Applications are closed in the agent settings."
        "already_applied" -> if (ar) "لديه طلب ينتظر." else "They already have an application waiting."
        "too_soon" -> if (ar) "رُفض طلبه قبل أقل من 7 أيام." else "Their application was declined less than 7 days ago."
        "bad_state", "bad_status" -> if (ar) "قيمة غير معروفة؛ حدّث تطبيق الإدارة." else "An unknown value; update the administration app."
        "limited" -> if (ar) "بلغ هذا المرسل حدّه اليومي؛ يُحاول لاحقًا." else "This sender reached its daily limit; it is tried later."
        "disabled" -> if (ar) "الوكلاء متوقفون من الإعدادات." else "Agents are switched off in the settings."
        "unknown_install" -> if (ar) "التثبيت غير معروف للخادم." else "The server does not know this install."
        "install_used" -> if (ar) "هذا التثبيت مربوط بحساب آخر." else "This install is tied to another account."
        "account_older_than_install" -> if (ar) "الحساب أقدم من التثبيت من الرابط." else "The account is older than the install from the link."
        else -> AdminErrors.text(code) ?: code
    }

    /** A rate as typed: «20», «12.5», «١٥»; null outside 0–100. */
    fun parsePct(text: String): Double? =
        AdminInputs.normalizeDigits(text).trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..100.0 }

    /** A rate as written: no trailing «.0». */
    fun pctText(v: Double): String = if (v % 1.0 == 0.0) v.toLong().toString() else String.format(java.util.Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')

    /** Every agent with their numbers, one line each (a byte-order mark first so spreadsheets read the Arabic). */
    fun agentsCsv(agents: List<AgentRow>, ar: Boolean): String = buildString {
        append('\uFEFF')
        append(AdminInputs.csvLine(if (ar) listOf("الاسم", "الجوال", "الحالة", "النسبة", "الرابط", "التنزيلات", "التثبيتات", "المسجّلون", "الدافعون", "العملة", "محجوز", "مستحق", "صُرف")
            else listOf("Name", "Phone", "Status", "Rate", "Link", "Downloads", "Installs", "Registered", "Paid", "Currency", "Held", "Payable", "Paid out"))).append('\n')
        agents.forEach { a ->
            val head = listOf(a.name, a.phone, a.status, pctText(a.effectivePct), a.link, a.numbers.downloads, a.numbers.installs, a.numbers.registered, a.numbers.paid)
            if (a.numbers.money.isEmpty()) append(AdminInputs.csvLine(head + listOf("", "", "", ""))).append('\n')
            a.numbers.money.forEach { (cur, m) -> append(AdminInputs.csvLine(head + listOf(cur, amount(m.pending, cur), amount(m.payable, cur), amount(m.paid, cur)))).append('\n') }
        }
    }

    /** One agent's drivers (the administration sees them whole). */
    fun driversCsv(drivers: List<AgentDriverRow>, ar: Boolean): String = buildString {
        append('\uFEFF')
        append(AdminInputs.csvLine(if (ar) listOf("الرقم", "الاسم", "الجوال", "الطريق", "تاريخ الربط", "دفع", "قرار الإدارة")
            else listOf("No.", "Name", "Phone", "Channel", "Tied on", "Paid", "Administration's decision"))).append('\n')
        drivers.forEach { d -> append(AdminInputs.csvLine(listOf(d.n, d.name, d.phone, d.channel, d.attributedAt, if (d.paid) "1" else "0", d.state.orEmpty()))).append('\n') }
    }

    /** Minor units as written: SAR in hundredths, JOD in thousandths (three decimals, as the bank writes it). */
    fun amount(minor: Long, currency: String): String =
        if (currency == "JOD") String.format(java.util.Locale.ROOT, "%.3f %s", minor / 1000.0, currency)
        else String.format(java.util.Locale.ROOT, "%.2f %s", minor / 100.0, currency)

    /** A typed amount («50», «50.5») to minor units of the currency; null when it is no amount. */
    fun minor(text: String, currency: String): Long? {
        val v = AdminInputs.normalizeDigits(text).trim().replace(',', '.').toBigDecimalOrNull() ?: return null
        if (v <= java.math.BigDecimal.ZERO) return null
        return v.movePointRight(if (currency == "JOD") 3 else 2).setScale(0, java.math.RoundingMode.DOWN).toLong()
    }
}
