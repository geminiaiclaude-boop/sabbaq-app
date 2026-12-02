package app.sabbaq.admin

import app.sabbaq.LocaleManager

/**
 * The driver page's «تحليل الرفض» in plain sentences (owner, 2026-11-08: the coded lines were not understood):
 * a title that answers «is something wrong?», one line per kind of rejection with its count, and what to do.
 * Built from the 7-day tally the server keeps without any fare or limit value.
 */
object RejectionExplain {
    data class Text(val title: String, val lines: List<String>, val advice: String)

    private fun t(ar: String, en: String) = if (LocaleManager.isArabic()) ar else en

    fun of(insight: List<AdminReason>): Text {
        val tallies = insight.map { RejectionVerdict.Tally(it.code, it.count) }
        val s = RejectionVerdict.summarize(tallies)
        val lines = buildList {
            if (s.fareBelow > 0) add(t("${s.fareBelow} طلب أجرته أقل من الحد الأدنى الذي وضعه السائق", "${s.fareBelow} offers paid less than the driver's minimum fare"))
            if (s.fareAbove > 0) add(t("${s.fareAbove} طلب أجرته أعلى من الحد الأعلى الذي وضعه", "${s.fareAbove} offers paid more than the driver's maximum fare"))
            if (s.timeAbove > 0) add(t("${s.timeAbove} طلب الراكب فيه أبعد من وقت الوصول الذي يقبله", "${s.timeAbove} offers had the rider farther than the pickup time the driver accepts"))
            if (s.timeBelow > 0) add(t("${s.timeBelow} طلب الراكب فيه أقرب من الحد الأدنى لوقت الوصول", "${s.timeBelow} offers had the rider nearer than the driver's minimum pickup time"))
            if (s.fareUnread > 0) add(t("${s.fareUnread} طلب لم يقرأ سبّاق أجرته", "${s.fareUnread} offers whose fare Sabbaq did not read"))
            if (s.timeUnread > 0) add(t("${s.timeUnread} طلب لم يقرأ سبّاق وقت وصوله", "${s.timeUnread} offers whose pickup time Sabbaq did not read"))
            if (s.nearLimit > 0) add(t("منها ${s.nearLimit} كانت قريبة جدًا من حدّه (بفارق 10% أو أقل)", "${s.nearLimit} of them were very close to the limit (10% or less)"))
            if (s.bareFare > 0) add(t("${s.bareFare} أجرة قُرئت رقمًا بلا رمز عملة، وقد تكون رقمًا آخر على الشاشة", "${s.bareFare} fares were read as a number without a currency sign and may be another number on the screen"))
        }
        return when (RejectionVerdict.verdict(tallies)) {
            RejectionVerdict.Verdict.NOT_ENOUGH -> Text(
                t("تحليل الرفض (7 أيام): لا يكفي للحكم بعد", "Rejection analysis (7 days): not enough to judge yet"), lines,
                t("يحتاج 5 طلبات على الأقل رُفضت بسبب الأجرة أو الوقت. الرفض لأسباب أخرى (الوجهة، الدفع) يظهر في القائمة أعلاه.",
                    "It needs at least 5 offers rejected for fare or time. Rejections for other reasons (destination, payment) are in the list above."))
            RejectionVerdict.Verdict.READING_SUSPECT -> Text(
                t("تحليل الرفض: قد تكون المشكلة في قراءة سبّاق، لا في شروط السائق", "Rejection analysis: the problem may be Sabbaq's reading, not the driver's conditions"), lines,
                t("ربع الطلبات المرفوضة أو أكثر لم تُقرأ أجرتها أو وقتها بشكل مؤكد. اطلب من السائق صورة شاشة لطلب رُفض، وقارن الأجرة فيها بما في «سجل القرارات» على جواله، وأرسلها للمطوّر.",
                    "A quarter or more of the rejected offers had their fare or time read uncertainly. Ask the driver for a screenshot of a rejected offer, compare its fare with the decision log on their phone, and send it to the developer."))
            RejectionVerdict.Verdict.NEAR_LIMIT -> Text(
                t("تحليل الرفض: سبّاق يعمل صحيحًا، وشروط السائق ضيقة قليلًا", "Rejection analysis: Sabbaq works correctly; the driver's conditions are a little tight"), lines,
                t("أغلب الطلبات المرفوضة قريبة جدًا من حدّه. لو خفّض الحد الأدنى للأجرة أو رفع وقت الوصول قليلًا لقبل سبّاق طلبات أكثر. هذا قرار السائق.",
                    "Most rejected offers were very close to the limit. Lowering the minimum fare or raising the pickup time a little would accept more. That is the driver's choice."))
            RejectionVerdict.Verdict.PAYMENT_MOST -> Text(
                t("تحليل الرفض: أغلب الرفض بسبب شرط طريقة الدفع", "Rejection analysis: most rejections are by the payment condition"), lines,
                t("60% أو أكثر من الطلبات المرفوضة رفضها شرط الدفع (نقدًا أو بطاقة). تأكد مع السائق أنه اختاره قاصدًا؛ وإن كانت بطاقات تطبيقه تذكر الطريقتين معًا فالعرض يُعدّ «غير معروف» ولا يُرفض إلا إن فعّل «ارفض إن لم يُعرف».",
                    "60% or more of the rejected offers were turned down by the payment condition (cash or card). Check with the driver that they chose it on purpose; a card that names both methods counts as unknown and is rejected only with «reject if unknown» on."))
            RejectionVerdict.Verdict.NORMAL -> Text(
                t("تحليل الرفض: طبيعي، سبّاق يعمل صحيحًا", "Rejection analysis: normal, Sabbaq works correctly"), lines,
                t("الطلبات المرفوضة كانت فعلًا خارج شروط السائق وبعيدة عنها. إن اشتكى من قلة الطلبات فشروطه هي السبب، لا سبّاق.",
                    "The rejected offers really were outside the driver's conditions, and far from them. If they complain of few offers, their conditions are the reason, not Sabbaq."))
        }
    }
}
