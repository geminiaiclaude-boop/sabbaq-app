package app.sabbaq.ui

import app.sabbaq.LocaleManager

/**
 * Driver-facing text for the engine's decision reason keys (DecisionEngine and ZoneEngine). Unknown keys fall
 * back to a neutral sentence so an older stored reason never shows a raw code; every key the engine writes has its
 * own sentence (UiFullReviewTest reads them from the engine sources).
 */
internal fun reasonLabel(key: String): String {
    val ar = LocaleManager.isArabic()
    val parts = key.removePrefix("failed_").split('_')
    // A long reason shortens "destination" to "dest" (RejectionInsight); both read the same.
    if (key.startsWith("failed_") && parts.all { it in setOf("price", "time", "destination", "dest") }) {
        return parts.joinToString(if (ar) "، " else ", ") { part ->
            when (part) {
                "price" -> if (ar) "السعر خارج الحد الذي حددته" else "The price is outside your limits"
                "time" -> if (ar) "وقت الوصول للراكب خارج الحد الذي حددته" else "The time to the rider is outside your limits"
                else -> if (ar) "الوجهة ليست من الوجهات التي حددتها" else "The destination is not one you chose"
            }
        } + "."
    }
    return when (key) {
        "avoid_band_price" -> if (ar) "الأجرة في نطاق اخترت تجنّبه." else "The fare is in a range you chose to avoid."
        "avoid_band_time" -> if (ar) "وقت الوصول في نطاق اخترت تجنّبه." else "The pickup time is in a range you chose to avoid."
        "failed_profit_km" -> if (ar) "الأجرة لكل كيلومتر أقل من حدّك." else "The fare per km is below your limit."
        "failed_profit_min" -> if (ar) "الأجرة لكل دقيقة أقل من حدّك." else "The fare per minute is below your limit."
        "failed_profit_hour" -> if (ar) "العائد في الساعة أقل من حدّك." else "The hourly return is below your limit."
        "failed_pickup_km" -> if (ar) "الراكب أبعد من أقصى مسافة حددتها." else "The rider is farther than your distance limit."
        "dest_excluded" -> if (ar) "الوجهة من الوجهات التي تتجنبها." else "The destination is one you avoid."
        "exclude_no_dest_safe_reject" -> if (ar) "الوجهة غير ظاهرة وطلبت رفض هذه الحالة." else "The destination is not shown and you chose to reject that case."
        "include_no_dest_safe_reject" -> if (ar) "الوجهة غير ظاهرة وطلبت رفض هذه الحالة." else "The destination is not shown and you chose to reject that case."
        "no_dest_sniping_disabled" -> if (ar) "الوجهة غير ظاهرة وقبول الطلبات بلا وجهة متوقف." else "The destination is not shown and orders without one are off."
        "payment_not_cash" -> if (ar) "الدفع ليس نقدًا." else "The payment is not cash."
        "payment_not_card" -> if (ar) "الدفع ليس بالبطاقة." else "The payment is not by card."
        "payment_unknown_reject" -> if (ar) "طريقة الدفع غير ظاهرة وطلبت رفض هذه الحالة." else "The payment method is not shown and you chose to reject that case."
        "rating_below_min" -> if (ar) "تقييم الراكب أقل من الحد الذي حددته." else "The rider's rating is below your limit."
        "rating_unknown_reject" -> if (ar) "تقييم الراكب غير ظاهر وطلبت رفض هذه الحالة." else "The rider's rating is not shown and you chose to reject that case."
        "wait_save_filtered" -> if (ar) "طلب «انتظر ووفّر» وطلبت استبعاده." else "A wait & save order, which you chose to exclude."
        "no_ride_data_detected" -> if (ar) "لم يظهر سعر ولا وقت وصول." else "Neither a price nor a pickup time was shown."
        "conservative_ocr_reject" -> if (ar) "تعذّر التحقق من الطلب فلم يُقبل." else "The order could not be checked, so it was not accepted."
        // Zones (ZoneEngine).
        "dest_excluded_zone" -> if (ar) "الوجهة داخل منطقة من المناطق التي تتجنبها." else "The destination is inside a zone you avoid."
        "dest_global_excluded_zone" -> if (ar) "الوجهة داخل مكان من المناطق الجاهزة التي شغّلتها." else "The destination is inside a ready place you switched on."
        "dest_exclude_zone_unknown_reject" -> if (ar) "لم يُعرف موقع الوجهة، وطلبت رفض هذه الحالة في المناطق التي تتجنبها." else "The destination's location is unknown, and you chose to reject that case for the zones you avoid."
        "dest_zone_unknown_reject" -> if (ar) "لم يُعرف موقع الوجهة، وطلبت رفض هذه الحالة في المناطق التي تذهب إليها." else "The destination's location is unknown, and you chose to reject that case for the zones you go to."
        "outside_dest_zone" -> if (ar) "الوجهة خارج المناطق التي تذهب إليها." else "The destination is outside the zones you go to."
        "outside_dest_zone_bearing" -> if (ar) "الوجهة ليست في طريق المناطق التي تذهب إليها." else "The destination is not on the way to the zones you go to."
        "dest_too_far" -> if (ar) "الوجهة أبعد من حدّك بالكيلو." else "The destination is farther than your km limit."
        "wrong_direction" -> if (ar) "الوجهة ليست في اتجاه وجهتك الذكية." else "The destination is not in the direction of your smart destination."
        else -> genericReasonLabel(ar)
    }
}

/** The neutral sentence for a reason Sabbaq has no words for (an older stored code). */
internal fun genericReasonLabel(ar: Boolean = LocaleManager.isArabic()): String =
    if (ar) "الطلب لا يطابق شروطك." else "The order does not match your conditions."
