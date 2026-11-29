package app.sabbaq.admin

/** What saving the offer policy changes for every driver, in words, for its confirmation (audit 20 H-04). */
object AdminPolicyDiff {
    fun lines(was: AdminPolicy, next: AdminPolicy, ar: Boolean): List<String> = buildList {
        fun on(b: Boolean) = if (ar) (if (b) "مفعّلة" else "مطفأة") else (if (b) "on" else "off")
        if (was.trialEnabled != next.trialEnabled) add((if (ar) "التجربة: " else "Trial: ") + on(was.trialEnabled) + " ← " + on(next.trialEnabled))
        if (was.trialDays != next.trialDays) add((if (ar) "أيام التجربة: " else "Trial days: ") + "${was.trialDays} ← ${next.trialDays}")
        if (was.priceMinor != next.priceMinor) add((if (ar) "السعر: " else "Price: ") + AdminInputs.minorToSar(was.priceMinor) + " ← " + AdminInputs.minorToSar(next.priceMinor))
        if (was.subscriptionDays != next.subscriptionDays) add((if (ar) "أيام الاشتراك: " else "Subscription days: ") + "${was.subscriptionDays} ← ${next.subscriptionDays}")
        if (was.contactUrl != next.contactUrl) add((if (ar) "رابط الشراء: " else "Purchase link: ") + (was.contactUrl ?: "—") + " ← " + (next.contactUrl ?: "—"))
        if (was.whatsapp != next.whatsapp) add((if (ar) "واتساب: " else "WhatsApp: ") + (was.whatsapp ?: "—") + " ← " + (next.whatsapp ?: "—"))
    }
}
