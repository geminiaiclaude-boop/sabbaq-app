package app.sabbaq.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The administration's feature switches (0165): the list, one change, and the words for each. */
object AdminSwitches {
    data class Switch(val key: String, val on: Boolean, val blocked: String?)

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(body: String): List<Switch> = (json.parseToJsonElement(body) as? JsonArray).orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val key = (o["key"] as? JsonPrimitive)?.content ?: return@mapNotNull null
        Switch(key, (o["on"] as? JsonPrimitive)?.content == "true", (o["blocked"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
    }

    suspend fun list(): Result<List<Switch>> = AdminNetwork.adminRpc("admin_feature_switches").mapCatching(::parse)

    suspend fun set(key: String, on: Boolean): Result<List<Switch>> =
        AdminNetwork.adminRpc("admin_set_feature_switch", buildJsonObject { put("p_key", key); put("p_on", on) }).mapCatching(::parse)

    /** Arabic and English: the name, then what it does when on. A key this app does not know shows as it is. */
    private val WORDS: Map<String, List<String>> = mapOf(
        "google_geocode" to listOf("تحديد العناوين بـGoogle", "Google address lookup",
            "يسأل Google (مدفوع) عن مكان وجهة لم تعرفها الجوالات، ضمن الحد الشهري.",
            "Asks Google (paid) where a destination the phones did not know is, within the monthly cap."),
        "google_places" to listOf("أسماء الأماكن من Google Places", "Google Places names",
            "يملأ أسماء المناطق من Google Places (مدفوع) حين تُجهَّز منطقة.",
            "Fills a zone’s place names from Google Places (paid) when a zone is prepared."),
        "payments_sa" to listOf("الدفع بالتحويل — السعودية", "Bank transfer — Saudi Arabia",
            "يظهر «اشترك الآن» بالتحويل البنكي لسائقي السعودية.", "Shows «Subscribe now» by bank transfer to Saudi drivers."),
        "payments_jo" to listOf("الدفع بالتحويل — الأردن", "Bank transfer — Jordan",
            "يظهر «اشترك الآن» بالتحويل أو CliQ لسائقي الأردن.", "Shows «Subscribe now» by transfer or CliQ to Jordanian drivers."),
        "road_alerts" to listOf("تنبيهات الطريق", "Road alerts",
            "يبلّغ السائقون عن نقاط التفتيش والدوريات ويُنبَّه سائقو المدينة.", "Drivers report checkpoints and patrols and the city’s drivers are told."),
        "referrals" to listOf("الإحالات", "Referrals",
            "رمز دعوة لكل سائق ومكافأة أيام لمن دعا.", "A referral code for every driver and days for the one who invited."),
        "maintenance" to listOf("وضع الصيانة", "Maintenance notice",
            "رسالة أعلى «حالة العمل» في كل الجوالات؛ القبول لا يتوقف.", "A message at the top of «Work status» on every phone; accepting does not stop."),
        "timing_autotune" to listOf("الضبط التلقائي لمدد الانتظار", "Automatic wait tuning",
            "يطرح كل يوم مدد انتظار تقيسها الجوالات، والحارس يعتمدها أو يعيد السابقة.",
            "Each day proposes the waits the phones measured; the guard keeps them or restores the last."),
        "geocode_share" to listOf("ذاكرة العناوين من الجوالات", "Addresses shared by phones",
            "عنوان وجده جوالان لسائقين مختلفين في المكان نفسه يُخدَم لكل السائقين.",
            "An address two different drivers’ phones placed in the same spot is served to every driver."),
        "autoheal" to listOf("الإصلاح الذاتي للمحرك", "Engine self-repair",
            "يرصد كل 30 دقيقة نسخة تطبيق رحلات يهبط معها القبول ويطلب إصلاحها.",
            "Every 30 minutes, spots a ride-app version that accepts worse and asks for its repair."),
        "agents" to listOf("وكلاء التسويق", "Marketing agents",
            "روابط الوكلاء وعمولاتهم الجديدة، وطلب الانضمام وكيلًا من صفحة السائق.",
            "The agents' links and new commissions, and joining as an agent from the driver's page."),
        "autoheal_edge_writer" to listOf("كاتب الإصلاح الآلي على الخادم", "Self-repair writer on the server",
            "يكتب ملف الإصلاح بنموذج على الخادم بدل Claude Code؛ يحتاج مفتاح النموذج في أسرار الدوال.",
            "Writes the repair profile with a model on the server instead of Claude Code; needs the model key in the function secrets."),
    )

    fun title(key: String, ar: Boolean): String = WORDS[key]?.let { if (ar) it[0] else it[1] } ?: key
    fun what(key: String, ar: Boolean): String = WORDS[key]?.let { if (ar) it[2] else it[3] } ?: ""
}
