package app.sabbaq.admin

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Why an account is refused, digest by digest (admin_driver_block_info, 0137; audit 14 §8.4). */
data class BlockInfo(val banned: Boolean, val refused: Boolean, val matches: List<BlockMatch>)
data class BlockMatch(val digest: String, val kind: String, val reason: String?, val others: List<LinkedAccount>)

/** The other accounts on the same phone, device, fingerprint or number (admin_linked_accounts, 0137; §8.5). */
data class LinkedAccounts(val fingerprints: Int, val pastCap: Int, val accounts: List<LinkedAccount>)
data class LinkedAccount(val id: String, val name: String?, val status: String?, val plan: String?, val links: List<String>)

object AdminSecurity {
    private fun JsonObject.str(k: String) = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(k: String) = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.intOrNull ?: 0
    private fun JsonObject.bool(k: String) = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull == true

    private fun account(o: JsonObject) = LinkedAccount(
        id = o.str("id").orEmpty(), name = o.str("name"), status = o.str("status"), plan = o.str("plan"),
        links = (o["links"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty().sorted(),
    )

    fun blockInfo(o: JsonObject) = BlockInfo(
        banned = o.bool("banned"), refused = o.bool("refused"),
        matches = (o["matches"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { m ->
            val digest = m.str("digest") ?: return@mapNotNull null
            BlockMatch(digest, m.str("kind").orEmpty(), m.str("reason"),
                (m["others"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::account) })
        },
    )

    fun linked(o: JsonObject) = LinkedAccounts(
        fingerprints = o.int("fingerprints"), pastCap = o.int("fingerprints_past_cap"),
        accounts = (o["accounts"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::account) }.filter { it.id.isNotEmpty() },
    )

    /** What ties two accounts, in words. */
    fun linkLabel(link: String, ar: Boolean): String = when (link) {
        "device" -> if (ar) "الجهاز نفسه" else "same device"
        "trial_device" -> if (ar) "أخذ تجربة على الجهاز نفسه" else "took a trial on the same device"
        "fingerprint" -> if (ar) "بصمة الجوال نفسها" else "same phone fingerprint"
        "phone" -> if (ar) "رقم الجوال نفسه" else "same number"
        "referral" -> if (ar) "دعوة بينهما" else "a referral between them"
        else -> link
    }

    /** A digest's kind in words. */
    fun kindLabel(kind: String, ar: Boolean): String = when (kind) {
        "device" -> if (ar) "جهاز" else "device"
        "fingerprint" -> if (ar) "بصمة جوال" else "phone fingerprint"
        "phone" -> if (ar) "رقم جوال" else "phone number"
        "email" -> if (ar) "بريد" else "e-mail"
        else -> kind
    }

    /** More fingerprints than one phone reports: an account sending made-up ones (0137 H-03). */
    fun fingerprintWarning(l: LinkedAccounts): Boolean = l.pastCap > 0
}
